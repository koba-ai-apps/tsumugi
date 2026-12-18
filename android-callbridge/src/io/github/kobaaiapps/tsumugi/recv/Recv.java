package io.github.kobaaiapps.tsumugi.recv;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.PairCode;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.Txt;

/**
 * 受け手の役（中継ごしに回線の着信を受けて、この電話で鳴らして出て話す・設計メモ（非公開） の 6）の外から呼ぶ顔。画面（MainActivity）はこれだけを呼ぶ。
 * 中身: 待ち受けの常駐 RecvService・今の着信 Call・着信と通話の画面 RingActivity・通話の音 TalkService・覚える物 RecvStore・記録 RecvLog。
 * 既定は切（入れた直後に常駐が勝手に起きない）。入にした時だけ、起動の後・更新の後にも常駐が起きる（BootReceiver）。
 */
public final class Recv {
    private Recv() { }

    public static final String OFF = "off", UP = "up", DOWN = "down", WAIT = "wait";
    /** 0.5.9: 中継へは繋がず、直の口で待っている（全部の回線が直で確かめ済み）。 */
    public static final String DIRECT = "direct";
    /**
     * 中継の住所の既定（私たちの組み方は許可した LAN と Tailscale の中継サーバー＝private/defaults.properties の relay.hosts・公開の組み方は無し）。
     * 0.5.11: 組む時の既定（core/Defaults＝defaults.sh が書く）。無い時は ⚙ の「中継の住所」で入れるか、直に繋ぐ。
     */
    static final String[] DEFAULT_HOSTS = io.github.kobaaiapps.tsumugi.core.Defaults.RELAY_HOSTS.clone();

    /** 状態・回線の一覧が変わった時（画面を描き直す合図・主の糸で呼ぶ）。 */
    public interface Listener {
        void changed();
    }

    /**
     * 「用意」の一覧の1行。done＝済んだか。known＝Android が答えを読める（false＝機種の設定＝済んだかは分からないので、使う人が付けた印を done に入れる）。
     * open＝押した時に開く画面（無ければ null）。
     */
    public static final class Check {
        public final String key, name;
        public final boolean done, known;
        public final Intent open;

        Check(String key, String name, boolean done, boolean known, Intent open) {
            this.key = key;
            this.name = name;
            this.done = done;
            this.known = known;
            this.open = open;
        }
    }

    // 1つのプロセスの中で分け合う物（常駐・着信の線・画面が同じ物を見る）
    static final PairCode PAIR = new PairCode();
    static final RecvSession.Slot SLOT = new RecvSession.Slot();
    private static final List<Listener> LS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile String state = DOWN;

    /** 受け手の役が入か。 */
    public static boolean enabled(Context c) {
        return RecvStore.enabled(c);
    }

    /** 入＝常駐を起こす／切＝止める（知らせも消える）。 */
    public static void setEnabled(Context c, boolean on) {
        if (on == enabled(c)) {
            if (on) RecvService.start(c, "app");   // 入のまま常駐が止まっていた時のため
            return;
        }
        RecvStore.setEnabled(c, on);
        RecvLog.add(c, on ? "受け手の役を入にした" : "受け手の役を切にした");
        if (on) RecvService.start(c, "app");
        else RecvService.stop(c);
        changed();
    }

    /**
     * 待ち受けの知らせを出し直す（Android 13 から・アプリの画面に戻った時）。「入」を押すと係は知らせの許しの窓より先に起きて知らせを出すが、
     * 許しの無い時に出した知らせは Android が見せず、許した後も状態が替わるまで出なかった（2026-11-28 エミュレーターで版を回す試し）。
     */
    public static void renote(Context c) {
        if (Ver.SDK < 33 || !enabled(c) || !Ver.notifAllowed(c)) return;
        RecvService.noteState(state(c));
    }

    /** アプリを開いた時: 入なのに待ち受けの係が居なければ起こす（Android 12 以上で、殺された後に裏から起こせなかった時の戻り道）。 */
    public static void ensure(Context c) {
        if (enabled(c) && !RecvService.running()) RecvService.start(c, "アプリを開いた");   // 記録
    }

    /** 電池の最適化から外してあるか（Android 12 以上は、外していないと殺された後に戻れない事がある＝実質の必須）。 */
    public static boolean batteryOk(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
    }

    /** 電池の最適化から外す窓（Android の窓・押すと出る）。 */
    public static Intent batteryAsk(Context c) {
        return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.getPackageName()));
    }

    /** "off"・"up"（中継につながっている）・"down"（つながっていない）・"wait"（網が無い・モバイル通信だけで待っている）。 */
    public static String state(Context c) {
        return enabled(c) ? state : OFF;
    }

    static void setState(String s) {
        if (s.equals(state)) return;
        state = s;
        RecvService.noteState(s);
        changed();
    }

    /** 最後に中継の合図を受けた時刻（ms・無ければ 0）。 */
    public static long lastSeen(Context c) {
        return RecvService.lastSeen();
    }

    /** 組み合わせた回線。 */
    public static List<Line> lines(Context c) {
        return RecvStore.lines(c);
    }

    /** この端末の履歴（1行の JSON・新しい順・core/History）。 */
    public static List<String> history(Context c) {
        return RecvStore.history(c);
    }

    /** 履歴の一番上の着信を今［折り返す］で折り返せるか（線が残っている 2 分の間・発信を許された受け手だけ）。 */
    public static boolean canRedial() {
        return Call.canRedial();
    }

    /**
     * この端末の証明書（受け手の待ちの線と同じ物）。回線の役でも、0.4b の待ちの線（LineWait）の宛先に使う（指紋＝回線の宛先）。
     * 作れない時は IllegalStateException。
     */
    public static io.github.kobaaiapps.tsumugi.core.SelfCert cert(Context c) {
        return RecvStore.cert(c);
    }

    /** 繋ぎにいく中継の住所（LAN が先・Tailscale はこの電話に Tailscale の住所がある時だけ）。 */
    public static String[] dialHosts(Context c) {
        return RecvService.dialHosts(relayHosts(c));
    }

    /** 受け手からかける（0.4b）。null＝始めた（発信の画面が開く）／字＝始められなかった訳。 */
    public static String dialOut(Context c, Line line, String histCall, String num, String name) {
        return Call.dialOut(c, line, histCall, num, name);
    }

    /**
     * 選んだ文字・共有の「つむぎでかける」（MainActivity の別名 .DialEntry）を、かけられる回線がある時だけ出す
     * （回線の電話や、許されていない受け手のメニューに出さない）。
     */
    public static void syncDialEntry(Context c) {
        boolean on = false;
        if (enabled(c)) for (Line l : lines(c)) on |= l.canDial();
        android.content.ComponentName cn = new android.content.ComponentName(c, "io.github.kobaaiapps.tsumugi.DialEntry");
        android.content.pm.PackageManager pm = c.getPackageManager();
        int want = on ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        try {
            if (pm.getComponentEnabledSetting(cn) != want) pm.setComponentEnabledSetting(cn, want, android.content.pm.PackageManager.DONT_KILL_APP);
        } catch (RuntimeException ignored) {
            // 別名が無い版・読めない時は何もしない
        }
    }

    /** 受け手の記録（recv-log.txt）へ1行（回線の待ちの係 LineWait も同じ置き場に書く・番号・札は書かない）。 */
    public static void log(Context c, String s) {
        RecvLog.add(c, s);
    }

    /** 待ち受けの前面のサービスにする（版で分ける所＝Ver）。回線の待ちの係（LineWait）も使う。 */
    public static void startWaitFg(android.app.Service s, int id, android.app.Notification n) {
        Ver.startWaitFg(s, id, n);
    }

    /** ［折り返す］のある着信の画面。 */
    public static Intent ringScreen(Context c) {
        return new Intent(c, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** その回線の着信で鳴らす／鳴らさない。 */
    public static void setRing(Context c, String dev, boolean on) {
        RecvStore.setRing(c, dev, on);
        changed();
    }

    /** 外す（札を捨てる＝その回線はもう名乗れない）。 */
    public static void remove(Context c, String dev) {
        RecvStore.remove(c, dev);
        RecvLog.add(c, "回線を外した");
        RecvService.rewire("回線を外した");   // 記録・0.5.9: 最後の直の回線なら口を閉じる・中継の要る要らないを見直す
        changed();
    }

    /** QR の字（KCB2|…）を返す。5 分・1 回きりの合言葉を開く（作れなければ null）。 */
    public static String openPair(Context c) {
        return openPair(c, false);
    }

    /** 0.5.9: 出している QR が直（KCB3）か。 */
    private static volatile boolean pairDirect;

    /**
     * QR の字を返す（direct＝直に繋ぐ受け手の KCB3・でなければ中継ごしの KCB2）。5 分・1 回きりの合言葉を開く（作れなければ null）。
     * 0.5.9: 直の QR は口を開けてから（許可した LAN か Tailscale の住所が無ければ出さない）。中継の QR を出す間は中継へも繋ぐ。
     */
    public static String openPair(final Context c, boolean direct) {
        String code = PAIR.open(System.currentTimeMillis());
        pairDirect = direct;
        RecvService.rewire(direct ? "直の QR を出した" : "中継の QR を出した");   // 記録
        String t;
        if (direct) {
            String h = DirectDoor.hosts(c);
            t = h.isEmpty() ? null : Pc.directQr(name(c), h.split(","), Pc.DIRECT_PORT, relayHosts(c), Relay.PORT, RecvStore.cert(c).fp(), code);
        } else {
            t = Pc.relayQr(name(c), relayHosts(c), Relay.PORT, RecvStore.cert(c).fp(), code);
        }
        if (t == null) {
            PAIR.close();
            RecvService.rewire("QR を作れなかった");   // 記録
        } else {
            // 期限で口を閉じる・中継をやめる（見直しのきっかけ）
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    RecvService.rewire("QR の期限");   // 記録
                }
            }, PairCode.LIFE_MS + 1000);
        }
        RecvLog.add(c, t != null ? "連携の合言葉を開いた（5 分・" + (direct ? "直" : "中継ごし") + "）"
                : relayHosts(c).length == 0 ? "中継の住所が無いので QR を出さない（⚙ の中継の住所）"   // 0.5.11: 公開の組み方の既定
                : direct ? "直に待てる住所が無いので QR を出さない" : "QR の字を作れなかった");
        return t;
    }

    public static void closePair(Context c) {
        PAIR.close();
        RecvService.rewire("QR を閉じた");   // 記録
    }

    /** 0.5.9: 直の QR を出している（口を開けておく）。 */
    static boolean directPairOpen() {
        return pairDirect && PAIR.live(System.currentTimeMillis());
    }

    /** 0.5.9: 中継の QR を出している（中継へも繋いでおく）。 */
    static boolean relayPairOpen() {
        return !pairDirect && PAIR.live(System.currentTimeMillis());
    }

    /**
     * 0.5.9: 中継へ繋ぐべきか（設計メモ（非公開） の 2-5）: 回線がまだ無い・中継ごしの回線がある・確かめ前の直の回線がある・中継の QR を出している。
     * 繋がないのは、全部の回線が直で確かめ済み・直の口が開いている・叩かれた後の 1 時間でない・全部の直の回線が覚えている Tailscale の住所の口が開いている時だけ。
     */
    static boolean needRelay(Context c) {
        List<Line> ls = RecvStore.lines(c);
        if (ls.isEmpty() || relayPairOpen()) return true;
        for (Line l : ls) if (!l.direct || l.unsure) return true;
        // 監査 1巡目の重要: 直の口が開いていない（網に住所が無い・結べない・USB の網）・口が叩かれた後の 1 時間は、中継にも繋いでおく
        // ＝回線が直に届かない時に中継へ逃げて鳴る（黙って鳴らない道を残さない）。モバイル通信だけの時は今まで通り網の待ち（電池は増えない）。
        // 監査 3〜5巡目の重要: 直の回線が覚えている Tailscale の住所（名乗りの kt を答えの h で縮めた物）の口が開いていない（Tailscale の無い受け手を含む）間も中継にも繋いでおく
        // ＝外の回線の電話は中継へ逃げて鳴る（網の中の回線の電話からは直・中継が止まっても網の中では鳴る）。中継をやめるのは外の回線の電話から直に届く時だけ
        return !DirectDoor.open() || DirectDoor.backup() || !DirectDoor.tsReachable(c);
    }

    /** 0.5.9: 回線の繋ぎ方を受け手の側で替える（回線の電話は次に繋がった時に名乗りの答えで合わせる）。直は今の網で待てる時だけ（待てなければ false）。 */
    public static boolean setDirect(Context c, String dev, boolean on) {
        if (on && !DirectDoor.canListen()) return false;
        if (RecvStore.setDirect(c, dev, on)) {
            RecvLog.add(c, on ? "回線を直に繋ぐにした（確かめ前＝回線が直に繋いでくるまで中継にも繋ぐ）" : "回線を中継ごしにした");
            RecvService.rewire("繋ぎ方を替えた");   // 記録
            changed();
        }
        return true;
    }

    /** 0.5.9: 直の口を開けている住所（画面・「LAN の住所・Tailscale の住所」）。閉じていれば ""。 */
    public static String directShown() {
        return DirectDoor.shown();
    }

    /** 0.5.9（監査 6巡目）: 回線 dev が覚えている Tailscale の住所の口が開いている＝外の回線からも直に届く（画面の回線の行）。 */
    public static boolean tsReachable(Context c, String dev) {
        return DirectDoor.tsReachable(c, dev);
    }

    /** 0.5.9: 今の網で直に待てるか。 */
    public static boolean canListen() {
        return DirectDoor.canListen();
    }

    /** 受け手の名前（回線の画面に出る・既定は機種名を版1の字の決まりに丸めた物）。 */
    public static String name(Context c) {
        String n = RecvStore.name(c);
        return n != null ? n : clean(Build.MODEL);
    }

    public static void setName(Context c, String s) {
        RecvStore.setName(c, clean(s));
        changed();
    }

    /** 版1の名前の字（英数字・空白・_.-・1〜32 字）に丸める。ほかの字は _ に。 */
    static String clean(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; s != null && i < s.length() && b.length() < 32; i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == ' ' || ch == '_' || ch == '.' || ch == '-';
            b.append(ok ? ch : '_');
        }
        String t = b.toString().trim();
        return t.isEmpty() ? "Tsumugi" : t;
    }

    /** 中継の住所（QR に全部載せる）。既定は DEFAULT_HOSTS（組む時の既定・公開の組み方は空＝中継の QR は出せない）。 */
    public static String[] relayHosts(Context c) {
        return RecvStore.hosts(c);
    }

    /** 中継の住所を替える（許可した LAN と Tailscale だけ・1〜6 個。違えば IllegalArgumentException）。待ちの線は繋ぎ直す。 */
    public static void setRelayHosts(Context c, String[] hosts) {
        List<String> out = new ArrayList<>();
        for (String h : hosts) {
            String t = h == null ? "" : h.trim();
            if (!Pc.allowedHost(t)) throw new IllegalArgumentException("繋がない住所");
            if (!out.contains(t)) out.add(t);
        }
        if (out.isEmpty() || out.size() > 6) throw new IllegalArgumentException("住所は 1〜6 個");
        RecvStore.setHosts(c, out.toArray(new String[0]));
        RecvLog.add(c, "中継の住所を替えた（" + String.join(",", out) + "）");
        RecvService.reconnect();
        changed();
    }

    /** 機種の設定に付けた「済んだ」の印（読み口の無い物だけ使う）。 */
    public static void markCheck(Context c, String key, boolean done) {
        RecvStore.setMark(c, key, done);
        changed();
    }

    /** 「用意」の一覧（足りない物を赤で並べ、押せばその設定が開く）。 */
    public static List<Check> checks(Context c) {
        List<Check> out = new ArrayList<>();
        String pkg = c.getPackageName();
        Intent notif = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg);
        out.add(new Check("notif", Txt.t("r_chk_notif"), Ver.notifAllowed(c), true, notif));
        if (Ver.hasFullScreenSwitch()) out.add(new Check("full", Txt.t("r_chk_full"), Ver.fullScreenAllowed(c), true, Ver.fullScreenSettings(c)));
        out.add(new Check("mic", Txt.t("r_chk_mic"), c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, true, details(c)));
        out.add(new Check("battery", Txt.t("r_chk_battery"), batteryOk(c), true, batteryAsk(c)));
        // 機種の設定（0.5.9・設計メモ（非公開） の原則）: メーカー名でなく、その機種の設定の画面がこの電話にあるかで出す
        // （MIUI・Xiaomi の OS の「セキュリティ」の自動起動の画面が開ければ、同じ係の4つを出す＝名前の違う同じ作りの機種も拾う）
        Intent auto = new Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity");
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT);
        if (auto.resolveActivity(c.getPackageManager()) != null) {
            Intent perm = new Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname", pkg);
            out.add(mark(c, "mi_autostart", Txt.t("r_chk_mi_autostart"), auto));
            out.add(mark(c, "mi_lock", Txt.t("r_chk_mi_lock"), perm));
            out.add(mark(c, "mi_popup", Txt.t("r_chk_mi_popup"), perm));
            out.add(mark(c, "mi_float", Txt.t("r_chk_mi_float"), notif));   // 画面が点いている時に上から出る知らせ（知らせの設定の中）
        } else if (maker.contains("sony")) {
            // STAMINA は開く画面の名前が分からない（電池の省電力の頁はどの機種にもある）＝ここだけメーカー名のまま（設計メモ（非公開） の「残す」）
            out.add(mark(c, "sony_stamina", Txt.t("r_chk_sony_stamina"), new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)));
        }
        return out;
    }

    private static Check mark(Context c, String key, String name, Intent want) {
        Intent open = want.resolveActivity(c.getPackageManager()) != null ? want : details(c);
        return new Check(key, name, RecvStore.mark(c, key), false, open);
    }

    private static Intent details(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    public static void listen(Listener l) {
        if (l != null && !LS.contains(l)) LS.add(l);
    }

    public static void unlisten(Listener l) {
        LS.remove(l);
    }

    /** 画面へ「描き直して」（どの糸から呼んでもよい）。 */
    static void changed() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : LS) l.changed();
            }
        });
    }
}
