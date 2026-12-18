package io.github.kobaaiapps.tsumugi.shell;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.Context;
import android.os.Bundle;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.VoipNote;

/**
 * ほかのアプリ（LINE・段4-0 から表 VoipApps のアプリ）の通話の知らせの控えと、その釦を押す所（設計メモ（非公開） の 3・4・7）。
 * **Android 16 の shell は知らせの一覧を読めない**（ACCESS_NOTIFICATIONS を持たない・2026-11-25 エミュレーター baton36 で確かめた）＝
 * 知らせはアプリの見張り（LineSpy・Android が知らせを渡す係）が、出た・替わった・消えたのたびに T_VNOTE で写しと釦（PendingIntent 3つ）を渡す。
 * 係はそれを控えて見回りで読み、押す時は控えた PendingIntent を shell の立場（裏から画面を開いてよい許しを持つ）で送る。
 * 見張りは知らせの持ち主（Android が付けるパッケージ名）が入にした表のアプリの時だけ渡す。係も表のアプリの物だけ控える。
 * 押すのは「取り次いでいるアプリの通話の知らせの、応答・拒否・終了」だけ（見張りが VoipNote で選んだ物）。題・本文は記録に書かない。
 */
final class VoipNotes {
    private VoipNotes() { }

    static final int ANSWER = VoipNote.ROLE_ANSWER, DECLINE = VoipNote.ROLE_DECLINE, HANGUP = VoipNote.ROLE_HANGUP;

    /**
     * 試しの札: 表の行のパッケージを替える先（無ければ ""）。試しのエミュレーターだけ、shell だけが書ける置き場の札
     * （/data/local/tmp/callbridge-state/voip-target）で偽の通話アプリへ替える（アプリからは替えられない・adb shell を持つ人だけ）。
     * 形は VoipApps.parseOverride（「パッケージ名」＝LINE の行・0.5.14 から「印:パッケージ名」を「,」で並べてもよい）。
     * 表の本物のパッケージ（WhatsApp 等）を別の行へは当てない（VoipApps.overrideOk）。
     */
    static String override() {
        File f = new File(BridgeService.STATE, "voip-target");
        if (f.isFile() && f.length() < 1000) {
            try {
                String t = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                if (VoipApps.overrideOk(t)) return t;
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    /**
     * 0.5.14: 取り次ぎを入にした表の行の印（アプリの ⚙ が T_SPY の on:<印,…> で伝える）。null＝まだ伝えられていない（アプリが渡す物を全部控える＝
     * 0.5.13 と同じ・アプリの見張りは入にした行の知らせだけ渡す）。LINE の行は取り次ぎが切でも控える（回線の電話で話した LINE の録音＝RecAll が見る）。
     */
    private static volatile java.util.Set<String> enabled, bridging;

    private static java.util.Set<String> copy(java.util.Set<String> ids) {
        return ids == null ? null : java.util.Collections.unmodifiableSet(new java.util.HashSet<>(ids));
    }

    /** 取り次ぎを入にした行の印（新しい着信を取り次ぐか＝bridgeOn）だけ先に替える（T_SPY の頭・外した行の通話を［終了］する前）。 */
    static void bridging(java.util.Set<String> ids) {
        bridging = copy(ids);
    }

    /**
     * 入にした行の印を覚え、外した行（LINE の行は除く）の控えを消す（切った後に古い「通話中」が残って重なりの決まりで LINE を止めない・0.5.13 の監査の残り 2）。
     * T_SPY の終わり（外した行の通話を終えた後）に呼ぶ。bridging も同じ印にそろえる。
     */
    static synchronized void enable(java.util.Set<String> ids) {   // enableIfUnknown と同じ鍵（監査2巡目）
        bridging = copy(ids);
        enabled = copy(ids);
        for (Map.Entry<String, Got> e : NOTES.entrySet()) {
            VoipApps.App a = app(e.getValue().note.pkg);
            if (a == null || !allowed(a)) NOTES.remove(e.getKey(), e.getValue());
        }
    }

    /** まだ T_SPY を受けていない（起き直した直後）時だけ enable する（T_RECALL の apps・監査1巡目 班B 重要2）。 */
    static synchronized void enableIfUnknown(java.util.Set<String> ids) {
        if (enabled == null && ids != null) enable(ids);
    }

    /** その行の知らせを控えてよいか（LINE の行・入にした行・まだ伝えられていない間は全部）。 */
    static boolean allowed(VoipApps.App a) {
        java.util.Set<String> e = enabled;
        return a != null && (a.id.equals(VoipApps.LINE.id) || e == null || e.contains(a.id));
    }

    /** その行の取り次ぎが入か（係の側の見方＝T_SPY の on の印・まだ伝えられていない間は入とみなす＝アプリの見張りが入の行だけ T_VOIP を送る）。 */
    static boolean bridgeOn(VoipApps.App a) {
        java.util.Set<String> e = bridging;
        return a != null && (e == null || e.contains(a.id));
    }

    /** 回線の電話で話した通話の録音（RecAll）が見る行: 見分けを確かめた行のうち、LINE の行と、取り次ぎを入にした行（ほかのアプリは入にした時だけ・既定は切）。 */
    static List<VoipApps.App> recApps() {
        List<VoipApps.App> l = new java.util.ArrayList<>();
        java.util.Set<String> e = enabled;
        for (VoipApps.App a : apps()) {
            if (!a.ready()) continue;
            if (a.id.equals(VoipApps.LINE.id) || (e != null && e.contains(a.id))) l.add(a);
        }
        return l;
    }

    /** 取り次ぐアプリの表（段4-0・試しの札を入れた後）。 */
    static List<VoipApps.App> apps() {
        return VoipApps.table(override());
    }

    /** パッケージ名から表の行（表に無ければ null）。 */
    static VoipApps.App app(String pkg) {
        return VoipApps.of(pkg, override());
    }

    /** LINE の行のパッケージ（本番は LINE・試しの札があれば偽の通話アプリ）。 */
    static String line() {
        return VoipApps.linePkg(override());
    }

    /** 表の行のパッケージ名の並び（重なりの決まり＝どれかのアプリで回線の電話が話していれば取り次がない）。 */
    static List<String> pkgs() {
        List<String> l = new java.util.ArrayList<>();
        for (VoipApps.App a : apps()) l.add(a.pkg);
        return l;
    }

    /** 控えの1件（写し・出したアプリの uid とユーザー・応答／拒否／終了の PendingIntent）。 */
    static final class Got {
        final VoipNote note;
        final int uid, user;
        final PendingIntent[] pis;
        final long at;

        Got(VoipNote note, int uid, PendingIntent[] pis) {
            this.note = note;
            this.uid = uid;
            this.user = uid / 100_000;   // Android の uid＝ユーザー番号×100000＋アプリの番号（UserHandle.PER_USER_RANGE）
            this.pis = pis;
            this.at = System.currentTimeMillis();
        }
    }

    private static final Map<String, Got> NOTES = new ConcurrentHashMap<>();

    /** 見張りから: 出た・替わった（m＝VoipNote.toJson）。表のアプリでなければ控えない。答え: ok・skip・bad。 */
    static String put(Map<String, Object> m, PendingIntent answer, PendingIntent decline, PendingIntent hangup) {
        VoipNote n;
        try {
            n = VoipNote.fromJson(m);
        } catch (IllegalArgumentException e) {
            return "bad";
        }
        VoipApps.App a = app(n.pkg);
        if (a == null) return "skip";
        if (!allowed(a)) {
            NOTES.remove(n.key);   // 切った行の知らせ（切る間に届いた物）は控えない
            return "skip";
        }
        int uid = (int) io.github.kobaaiapps.tsumugi.core.Json.num(m, "uid", -1);
        if (n.kind() == VoipNote.Kind.NONE) {
            NOTES.remove(n.key);
            return "ok";
        }
        if (NOTES.size() > 20 && !NOTES.containsKey(n.key)) return "skip";   // 溜め過ぎない（通話の知らせは普通 1〜2 個）
        NOTES.put(n.key, new Got(n, uid, new PendingIntent[]{answer, decline, hangup}));
        return "ok";
    }

    /** 見張りから: 消えた。 */
    static boolean gone(String key) {
        return key != null && NOTES.remove(key) != null;
    }

    /** 鍵ちょうどの控え（無ければ null）。終わった後の見張りは自分の鍵だけを見る（ほかの着信の知らせを自分の物と見ない）。 */
    static Got exact(String key) {
        return key == null ? null : NOTES.get(key);
    }

    private static final java.util.concurrent.atomic.AtomicLong WIPES = new java.util.concurrent.atomic.AtomicLong();

    static void clear() {
        WIPES.incrementAndGet();
        NOTES.clear();
    }

    /** 控えを丸ごと消した回数（⚙ で切った・見張りが繋ぎ直した）。取り次ぎの途中で増えたら、知らせが無くても LINE は続いているかもしれない。 */
    static long wipes() {
        return WIPES.get();
    }

    static int size() {
        return NOTES.size();
    }

    /**
     * 名指しのアプリの通話の知らせを探す。通話中（key の物 → 同じアプリのほかの物）→ key の着信 → ほかの着信 の順。無ければ null。
     */
    static Got find(String target, String key, boolean adoptOngoing) {
        java.util.List<VoipNote> notes = new java.util.ArrayList<>();
        java.util.Map<VoipNote, Got> by = new java.util.IdentityHashMap<>();
        for (Got g : NOTES.values()) {
            notes.add(g.note);
            by.put(g.note, g);
        }
        VoipNote n = VoipNote.choose(notes, target, key, adoptOngoing);   // 鍵の違う着信は決して選ばない（コードの査読 致命2）
        return n == null ? null : by.get(n);
    }

    /** 同じアプリの通話中の知らせがあるか（回線の電話でもう話している＝取り次がない）。 */
    static boolean anyOngoing(String target) {
        java.util.List<VoipNote> notes = new java.util.ArrayList<>();
        for (Got g : NOTES.values()) notes.add(g.note);
        return VoipNote.anyOngoing(notes, target);
    }

    /** 表のどれかのアプリの通話中の知らせの1つ（段4-0 の重なりの決まり＝1 度に 1 本・無ければ null）。 */
    static Got ongoingAny() {
        java.util.List<VoipNote> notes = new java.util.ArrayList<>();
        java.util.Map<VoipNote, Got> by = new java.util.IdentityHashMap<>();
        for (Got g : NOTES.values()) {
            notes.add(g.note);
            by.put(g.note, g);
        }
        VoipNote n = VoipNote.firstOngoing(notes, pkgs());
        return n == null ? null : by.get(n);
    }

    /** 0.5.8（RecAll）: 同じアプリの通話中の知らせの1つ（無ければ null）。 */
    static Got ongoing(String target) {
        for (Got g : NOTES.values()) if (g.note.from(target) && g.note.kind() == VoipNote.Kind.ONGOING) return g;
        return null;
    }

    /** 0.5.8（RecAll）: 同じアプリの着信の知らせがあるか（回線の電話で出た・かけたの見分け）。 */
    static boolean anyRinging(String target) {
        for (Got g : NOTES.values()) if (g.note.from(target) && g.note.kind() == VoipNote.Kind.RINGING) return true;
        return false;
    }

    /**
     * 釦を押す（role＝ANSWER・DECLINE・HANGUP）。見えない画面を開けたら true（押せたかは呼ぶ側が知らせの替わりで確かめる＝VoipCall.pressChecked）。
     * Android 16 は画面を持たない係が送った「画面を開く釦」を裏から開く縛りで止める（shell の許しも効かない・2026-11-25 baton36）＝
     * つむぎの見えない一瞬の画面（PressActivity）を開いて、そこから押させる。
     */
    static boolean press(Context ctx, Got g, int role) {
        if (g == null || role < 0 || role > 2 || g.pis[role] == null) return false;
        // cmd activity＝am と同じ中身で、別の Java を立ち上げない分だけ速い。待ちは 6 秒（3 秒ではエミュレーターの am が間に合わず押せなかった・2026-11-25）
        ShellEnv.Out viaApp = ShellEnv.run(6, "cmd", "activity", "start", "--user", "0", "-n", BridgeService.PKG + "/.PressActivity",
                "--es", "key", g.note.key, "--es", "role", role == ANSWER ? "answer" : role == DECLINE ? "decline" : "hangup");
        // 「Warning: … brought to front」でも画面は開く＝送れた扱い（押せたかは呼ぶ側が知らせの替わりで確かめる）
        return viaApp.ok() && !viaApp.text.contains("Error");
    }

    /** 係が自分で送る（見えない画面で替わらなかった時の予備・画面を開かない釦なら通る）。 */
    static boolean pressDirect(Context ctx, Got g, int role) {
        if (g == null || role < 0 || role > 2) return false;
        PendingIntent p = g.pis[role];
        if (p == null) return false;
        Bundle opts = null;
        try {
            ActivityOptions o = ActivityOptions.makeBasic();
            o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            opts = o.toBundle();
        } catch (Throwable ignored) {
        }
        try {
            p.send(ctx, 0, null, null, null, null, opts);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
