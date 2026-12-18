package io.github.kobaaiapps.update;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * アプリの新しい版を配り口のサーバーから取って入れる（共通の部品）。
 *
 * 1.12: 登録・鍵をやめ、許可した網の中だけ鍵なしで読む。
 * 道は配り口のサーバーの小さな口（Update.HOSTS の住所）の /app/<このアプリ>/latest|apk。
 * 通すのは許可した網・Tailscale からだけ＝許可した Wi-Fi か Tailscale の時だけ取れる。
 * 1.26.1: 許可した網の配り口のサーバーに届かない時だけ配り口のサーバーの Tailscale の住所（Update.HOSTS の2つ目）で取り直す
 * （apk は latest を答えた同じ住所から・確かめは同じ）。どちらにも届かない（外で Tailscale の無いスマホ）＝{@link #AWAY}。
 * Tailscale の住所は apk に固定＝配り口のサーバーを Tailscale に登録し直して住所が変わったら Update.HOSTS を直して配り直す。
 * http を許す相手を network security config で絞る時は、Tailscale の住所も入れる（入れないと黙って AWAY になる）。
 *
 * 鍵が無い分、守りはここの確かめ: 取った apk は 大きさ・sha256 → パッケージ名・版・署名（今のアプリと同じ証明書か）を確かめてから
 * Android のインストールの画面（「インストール」を押すのは人）。各アプリの build.sh がこの部品のフォルダを javac に足して組み込む。
 */
public final class Updater {
    private Updater() {}

    private static final String PREFS = "update";

    /** 1.11 の登録の札と鍵が残っていれば消す（もう使わない・ほかの利用者のスマホに残さない）。開いた時に1回呼ぶ。 */
    public static void forgetOldKey(Context c) {
        SharedPreferences s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!s.getAll().isEmpty()) s.edit().clear().apply();
    }

    // ---- 版

    public static int current(Context c) {
        try {
            return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException ex) {
            return Integer.MAX_VALUE;
        }
    }

    public static String currentName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ex) {
            return "?";
        }
    }

    /** 訳を画面の言葉で持つ失敗（それ以外の IOException はつながらなかった物）。1.26.1: 届いた上での失敗＝次の住所は試さない（Update.Answered）。 */
    public static final class Fail extends Update.Answered {
        public Fail(String why) { super(why); }
    }

    /** 許可した網の中の配り口のサーバーに届かない時の訳（網の外で Tailscale の無いスマホ＝ほかの利用者の電話にも分かる言葉で）。 */
    public static final String AWAY = "Wi-Fi につないでから押してください（外では取れません）";

    /** 画面に出す訳。 */
    public static String why(Exception ex) { return ex instanceof Fail ? ex.getMessage() : AWAY; }

    /** 届かなかった（網の外・配り口のサーバーが止まっている等）か。開いた時の確かめでは黙っている。 */
    public static boolean away(Exception ex) { return !(ex instanceof Fail) || AWAY.equals(ex.getMessage()); }

    /** 配り口のサーバーに最新版を聞く（置いていなければ null）。届かない・断られたら IOException（訳は文で・届かない時は Fail でない IOException か AWAY）。 */
    public static Update.Info check(Context c) throws IOException {
        return checkAt(c).value;
    }

    /**
     * 1.26.1: 許可した網の配り口のサーバーに届かない（つながらない・時間切れ）時だけ Tailscale の配り口のサーバーへ聞き直す。
     * 答えた住所も返す＝apk は同じ住所から取る。届いて断られた（403・404・形）時は次を試さない（Fail）。
     */
    private static Update.Got<Update.Info> checkAt(final Context c) throws IOException {
        return Update.firstReached(Update.hosts(), new Update.At<Update.Info>() {
            public Update.Info at(String host) throws IOException {
                HttpURLConnection h = open(host, c, "latest");
                try {
                    int code = h.getResponseCode();
                    // 取ってきた apk の片付けは update() の頭と Done だけ（ここで消すと、取り込み中の物と重なることがある・査読 10/31）
                    if (code == 404) return null;
                    if (code == 403) throw new Fail(AWAY);      // 配り口のサーバーが許可した網の中の送り元と見なかった（中継を挟んだ場合など）
                    if (code != 200) throw new Fail("取得エラー（" + code + "）");
                    try {   // 配り口のサーバーは "package" を付けて名乗る＝無い・違うなら別の物の答え
                        return Update.parseFor(new String(readAll(h.getInputStream(), 64 * 1024), StandardCharsets.UTF_8), c.getPackageName());
                    } catch (RuntimeException ex) {
                        throw new Fail("取得エラー（形）");
                    }
                } finally {
                    h.disconnect();
                }
            }
        });   // 届かなかった（つながらない・時間切れ）時だけ次の住所（Fail＝Update.Answered は次を試さない）
    }

    private static HttpURLConnection open(String host, Context c, String what) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(Update.url(host, c.getPackageName(), what)).openConnection();
        h.setConnectTimeout(5000);          // 許可した網の中の道＝届くならすぐ（外で待たせない）
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(false);
        h.setRequestProperty("Connection", "close");
        return h;
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > max) throw new Fail("大きすぎる");
            }
            return b.toByteArray();
        }
    }

    // ---- 取って確かめて入れる

    public interface Progress {
        void found(Update.Info i);
        void at(int percent);
    }

    /** 画面（インストールの確かめを出せる時だけ・Done が使う）。各アプリの画面が onStart で入れ、onStop で外す。 */
    public interface Screen {
        /** 入れ終わった・断られた・失敗した時の一言。 */
        void installResult(String msg);
    }

    static volatile Screen screen;

    public static void setScreen(Screen s) { screen = s; }

    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static volatile int percent;
    /**
     * 1.28（査読 R6 軽微7）: インストールへ渡した番号（-1＝無し）と時刻。Done が答え（入った・断られた・やめた）を受けるまで「取り込み中」＝
     * 確かめの画面が出ている間に「更新」をもう一度押して二つ目を作らない。答えが来ないまま WAIT_MAX_MS たったら下ろす（ずっと押せなくしない）。
     */
    private static volatile int waiting = -1;
    private static volatile long waitingAt;
    static final long WAIT_MAX_MS = 10 * 60 * 1000;

    /** 取り込み中か（画面を作り直しても分かるように・査読 10/31）。1.28: インストールの確かめの答えを待つ間も。 */
    public static boolean running() {
        return RUNNING.get() || (waiting >= 0 && android.os.SystemClock.elapsedRealtime() - waitingAt < WAIT_MAX_MS);
    }

    /** 1.28: 取り込みは済んで、インストールの確かめの答えを待っている（帯を「100%」のままにせず、確かめを待っていると出すため）。 */
    public static boolean confirming() {
        return !RUNNING.get() && waiting >= 0 && android.os.SystemClock.elapsedRealtime() - waitingAt < WAIT_MAX_MS;
    }

    /** 1.28: Done から: インストールの答えが来た（sid＝その番号・分からなければ -1＝待ちを下ろす）。 */
    static void answered(int sid) {
        if (sid < 0 || sid == waiting) waiting = -1;
    }

    /** 取り込み中の進み（%）。 */
    public static int percent() { return percent; }

    private static File dir(Context c) { return new File(c.getCacheDir(), "update"); }

    public static void clean(Context c) {
        if (RUNNING.get()) return;
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    /** 他のアプリを入れてよいか（「不明なアプリのインストール」の許可）。 */
    public static boolean canInstall(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    /** 「この提供元のアプリを許可」の設定の画面。 */
    public static Intent allowInstall(Context c) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
    }

    /** 更新する: 配り口のサーバーに聞き直す → 取って確かめる → インストールの画面。合わなければ IOException（訳は文で）。裏の thread で呼ぶ。 */
    public static void update(Context c, Progress p) throws IOException {
        if (running() || !RUNNING.compareAndSet(false, true)) throw new Fail("更新しています");   // 1.28: 確かめの答え待ちの間も
        percent = 0;
        try {
            Update.Got<Update.Info> g = checkAt(c);
            Update.Info i = g.value;
            if (!Update.newer(i, current(c))) throw new Fail("このアプリは最新です");
            p.found(i);
            File[] old = dir(c).listFiles();
            if (old != null) for (File x : old) x.delete();
            install(c, download(g.host, c, i, p));   // 1.26.1: 最新を答えた住所から取る（確かめは今まで通り）
        } catch (RuntimeException ex) {
            throw new Fail("更新できません（" + ex.getClass().getSimpleName() + "）");
        } finally {
            RUNNING.set(false);
        }
    }

    /** 1.28（査読 R6 重要1）: 取り込みの途中の失敗を画面の言葉に包む（届いた上の失敗＝Fail はそのまま・訳は Update.cutWhy＝UpdateTest で縛る）。 */
    static IOException asFail(IOException ex) {
        String why = Update.cutWhy(ex);
        return why == null ? ex : new Fail(why);
    }

    private static File download(String host, Context c, Update.Info i, Progress p) throws IOException {
        File d = dir(c);
        if (!d.isDirectory() && !d.mkdirs()) throw new Fail("保存できません");
        String space = Update.spaceWhy(d.getUsableSpace(), i.size);   // 1.28（査読 R6 重要1）: 前は書けずに「許可した Wi-Fi に…」と出ていた
        if (space != null) throw new Fail(space);
        File f;
        try {
            f = File.createTempFile("app-" + i.code + "-", ".apk", d);
        } catch (IOException ex) {
            throw new Fail("保存できません");
        }
        HttpURLConnection h = open(host, c, "apk");
        try {
            int code = h.getResponseCode();
            if (code == 403) throw new Fail(AWAY);
            if (code != 200) throw new Fail("取得エラー（" + code + "）");
            MessageDigest md = Update.digest();
            long got = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                byte[] buf = new byte[65536];
                int n, last = -1;
                while ((n = in.read(buf)) > 0) {
                    got += n;
                    if (got > i.size) throw new Fail("ダウンロードしたファイルが壊れています（大きさ）");
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                    int pc = (int) (got * 100 / i.size);
                    if (pc != last) p.at(percent = last = pc);
                }
            }
            if (!Update.matches(i, got, md.digest())) throw new Fail("ダウンロードしたファイルが壊れています（sha256）");
            verify(c, f, i);
            return f;
        } catch (IOException ex) {
            f.delete();
            throw asFail(ex);   // 1.28（査読 R6 重要1）: 切れた・時間切れ・書けない＝「途中で切れた」（前は「許可した Wi-Fi に…」）
        } finally {
            h.disconnect();
        }
    }

    /** 取ってきた apk が このアプリの・その版の・いつもの鍵で署名された物か。 */
    static void verify(Context c, File f, Update.Info i) throws IOException {
        PackageManager pm = c.getPackageManager();
        PackageInfo got = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (got == null) throw new Fail("アプリのファイルとして読み込めません");
        if (!c.getPackageName().equals(got.packageName)) throw new Fail("別のアプリのファイルです");
        if (got.getLongVersionCode() != i.code || got.getLongVersionCode() <= current(c)) throw new Fail("バージョンが合いません");
        PackageInfo me;
        try {
            me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException ex) {
            throw new Fail("今のアプリの署名を読めません");
        }
        if (!Update.sameSigners(certs(me.signingInfo), certs(got.signingInfo))) throw new Fail("署名がいつもと違うため、更新しません");
    }

    private static byte[][] certs(SigningInfo s) {
        Signature[] ss = s == null ? null : s.getApkContentsSigners();
        if (ss == null) return null;
        byte[][] out = new byte[ss.length][];
        for (int k = 0; k < ss.length; k++) out[k] = ss[k].toByteArray();
        return out;
    }

    private static void install(Context c, File f) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(f.length());
        int sid;
        try {
            sid = pi.createSession(sp);
        } catch (IOException | RuntimeException ex) {
            throw new Fail("インストールを始められません");
        }
        try (PackageInstaller.Session s = pi.openSession(sid)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("app.apk", 0, f.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent done = new Intent(c, Done.class).setAction(Done.action(c));
            PendingIntent cb = PendingIntent.getBroadcast(c, sid, done, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            waitingAt = android.os.SystemClock.elapsedRealtime();
            waiting = sid;   // 1.28（査読 R6 軽微7）: commit より先（Done が先に来ても下ろせる）
            s.commit(cb.getIntentSender());
        } catch (IOException | RuntimeException ex) {
            waiting = -1;
            try {
                pi.abandonSession(sid);
            } catch (RuntimeException ignored) {
            }
            // 1.28（査読 R6 重要1）: 書けない（空きが無い等）も画面の言葉で（前は Fail でない IOException＝「許可した Wi-Fi に…」と出ていた）
            throw ex instanceof Fail ? (Fail) ex : new Fail("インストールを始められません" + (ex instanceof IOException ? "（" + ex.getClass().getSimpleName() + "）" : ""));
        }
    }
}
