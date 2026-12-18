package io.github.kobaaiapps.tsumugi.shell;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 通話録音アプリ（ShizuCallRecorder）と通話の音を取り合わないための見張り。
 * 電話つなぎが録る着信の間だけ、録音アプリの「知らせを読む係」を外し、終わったら必ず戻す（戻ったかも確かめる）。
 *
 * 印 /data/local/tmp/callbridge.lock（shell だけが書ける所）に「pid 起動の時刻 UNIX秒」を書いてから外す。
 *   - 15分の点検（録音アプリ側の15分の点検）は、この印が生きている間は係を戻さない（戻すと録音アプリが録り始めて取り合いになる）。
 *     生きている＝持ち主の pid・名前・起動の時刻が合い、**印の時刻が 90 秒より新しい**。
 *   - 外している間、係は 30 秒ごとに印の時刻を書き直す（touch）。係が固まった・死んだ時は 90 秒で印が古くなり、次の点検が今まで通り結び直す（Slack に ⚠️）。
 *   - 途中で死んでも、次に起きた時（recoverStale）・終わる時の後始末・15分の点検 のどれかが戻す。
 * 録音アプリが入っていない・係が元から外してある時は何もしない（外していない物を入れない）。
 *
 * 0.5.8（回線の電話で話した通話もつむぎが録る・既定は入）: keep の間は、通話が終わっても係を戻さない（外したまま＝録音アプリは録らない）。
 * 戻すのは ⚙ で切った時・係が終わる時（終わる時の後始末・思わぬ失敗＝force）だけ。係が死ねば印が古くなり、15 分の点検が録音アプリを戻す
 * （係が無い時の既定は録音アプリが生きている形）。印の時刻は shell/RecAll が起きている間 20 秒ごとと、電話が寝て起きた直後に書き直す。
 */
final class RecGuard {
    private RecGuard() { }

    static final String REC = "com.kitsumed.shizucallrecorder";
    static final String LISTENER = REC + "/.services.callDetection.notification.CallNotificationListenerService";
    static final File LOCK = new File("/data/local/tmp/callbridge.lock");
    private static final Object FILE = new Object();   // 印の読み書きだけを守る（長い仕事の間は持たない）
    private static boolean held;                        // 今この係が外している
    private static volatile boolean keep;               // 0.5.8: 通話の終わりに戻さない（回線の電話で話した通話もつむぎが録る）

    /** 0.5.8: 通話の終わりに戻さない（true）／今まで通り戻す（false）。切り替えるだけ（戻すのは呼ぶ側）。 */
    static void keep(boolean k) {
        keep = k;
    }

    static boolean keeping() {
        return keep;
    }

    /** 今この係が外しているか（印を書いている）。 */
    static boolean held() {
        synchronized (FILE) {
            return held;
        }
    }

    /**
     * 0.5.8: 外したままにする（keep の間・通話の無い時に RecAll が呼ぶ）。off と違い、係が元から外してあっても印を書いて外す
     * （15 分の点検が戻さないように）。返す言葉: off（外した）・none（録音アプリが入っていない＝取り合う相手が居ない）・ng（外せない＝録音アプリに任せる）。
     * 録音アプリが入っていない時も印は書く（15 分の点検が「つむぎが録っている」と分かる＝録音アプリを消した端末で ❌ を出さない・監査1巡目）。
     * 後で録音アプリを入れ直しても、見回りの slipped が係を外す。
     */
    static String hold() {
        synchronized (FILE) {
            if (held && writeLock()) return "off";
        }
        ShellEnv.Out p = ShellEnv.run(10, "pm", "path", REC);
        if (p.code < 0) return "ng";
        boolean inst = p.text.contains("package:");
        synchronized (FILE) {
            if (!writeLock(true)) return inst ? "ng" : "none";
            held = true;
        }
        if (!inst) return "none";
        ShellEnv.Out o = ShellEnv.run(10, "cmd", "notification", "disallow_listener", LISTENER);
        if (!o.ok() && enabled()) {
            synchronized (FILE) {
                held = false;
                LOCK.delete();
            }
            return "ng";
        }
        return "off";
    }

    static boolean installed() {
        ShellEnv.Out o = ShellEnv.run(10, "pm", "path", REC);
        return o.ok() && o.text.contains("package:");
    }

    /** 入っていないと確かに言える（pm が答えて、パッケージが無い）。時間切れ・失敗は「入っている」側（戻しにいく・監査2巡目）。 */
    static boolean absent() {
        ShellEnv.Out o = ShellEnv.run(10, "pm", "path", REC);
        return o.code >= 0 && !o.text.contains("package:") && !o.text.contains("時間切れ") && (o.ok() || o.code == 1);
    }

    /** 係が「許されている」か（設定の一覧）。 */
    static boolean enabled() {
        ShellEnv.Out o = ShellEnv.run(10, "settings", "get", "secure", "enabled_notification_listeners");
        return o.ok() && o.text.contains(REC + "/");
    }

    /** 係が「つながっている」か（check.sh の live と同じ読み方）。 */
    static boolean live() {
        ShellEnv.Out o = ShellEnv.run(20, "dumpsys", "notification");
        return o.ok() && liveIn(o.text);
    }

    static boolean liveIn(String dump) {
        int i = dump.indexOf("Live notification listeners");
        if (i < 0) return false;
        String[] lines = dump.substring(i).split("\n");
        for (int k = 1; k < lines.length; k++) {
            String l = lines[k];
            if (l.startsWith("    ") && !l.startsWith("     ")) break;   // 次の欄
            if (l.contains("ComponentInfo{" + REC + "/")) return true;
        }
        return false;
    }

    /** 起動の時刻（/proc/<pid>/stat の 22 番目）。pid の使い回しと見分けるため。 */
    static String startTime(String pid) {
        try {
            String s = new String(Files.readAllBytes(new File("/proc/" + pid + "/stat").toPath()), StandardCharsets.UTF_8);
            String[] f = s.substring(s.lastIndexOf(')') + 2).split(" ");
            return f[19];
        } catch (Exception e) {
            return "";
        }
    }

    /** 印を書き直す（今持っている印の時刻を新しくする）。FILE を持って呼ぶ。 */
    private static boolean writeLock() {
        return writeLock(false);
    }

    /** 記録（BridgeService.log）。印の持ち主が替わった時だけ書く（版の入れ替えの受け渡しを記録で追える）。 */
    static volatile java.util.function.Consumer<String> note;

    /**
     * 印を書く。隣に書いてから名前を替える＝15分の点検が書きかけ（空）を読まない。FILE を持って呼ぶ。
     * takeover＝新しく外す時（hold・off）＝ほかの係の印でも上書きする。書き直し（touch・slipped 等）は、ほかの生きている係（版を入れ替えた直後の新しい係）の
     * 印なら書かずに手を引く（held を降ろす・戻さない）＝古い係が新しい係の印を上書きして、終わる時に録音アプリを戻さない（0.5.8 エミュレーター）。
     */
    private static boolean writeLock(boolean takeover) {
        if (!takeover && othersLock()) {
            held = false;
            java.util.function.Consumer<String> n = note;
            if (n != null) n.accept("取り合いよけの印はほかの係（新しい版）の物＝書き直さずに手を引く（pid=" + android.os.Process.myPid() + "）");
            return false;
        }
        String was = ownerPid(), me = String.valueOf(android.os.Process.myPid());
        if (takeover || (!was.equals(me) && !was.equals("-"))) {
            java.util.function.Consumer<String> n = note;
            StackTraceElement[] st = new Throwable().getStackTrace();
            if (n != null) n.accept("取り合いよけの印を書く（" + (takeover ? "外す" : "書き直し") + "・前の持ち主 " + was + "・pid=" + me
                    + "・" + (st.length > 2 ? st[2].getMethodName() : "?") + "）");
        }
        String pid = String.valueOf(android.os.Process.myPid());
        File tmp = new File(LOCK.getPath() + "." + pid + ".tmp");   // 係ごとに別の書きかけ（2つの係が同じ書きかけを取り合わない）
        try (FileOutputStream f = new FileOutputStream(tmp)) {
            f.write((pid + " " + startTime("self") + " " + System.currentTimeMillis() / 1000 + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
        return tmp.renameTo(LOCK);
    }

    /**
     * 係を外す。返す言葉: off（外した）・none（録音アプリが無い／元から外してある＝何もしていない）・
     * ng（外せなかった・確かめられなかった＝録音アプリが録るかもしれないので、自前では録らない）。
     */
    static String off() {
        boolean was;
        synchronized (FILE) {   // 前の着信が外したまま渡した（BridgeService の後始末が戻さずに次の着信へ渡した）＝引き継いで外しているまま
            if (held && writeLock()) return "off";
            was = held;
        }
        // 引き継いだのに印を書けない＝一度戻してから、いつもの道で外し直す（外れたまま「触っていない」と数えない）
        if (was) restore(true);
        ShellEnv.Out p = ShellEnv.run(10, "pm", "path", REC);
        if (p.code < 0) return "ng";                       // 時間切れ・起こせない＝入っているか分からない
        if (!p.text.contains("package:")) return "none";
        ShellEnv.Out s = ShellEnv.run(10, "settings", "get", "secure", "enabled_notification_listeners");
        if (!s.ok()) return "ng";
        if (!s.text.contains(REC + "/")) return "none";
        synchronized (FILE) {
            if (!writeLock(true)) return "ng";   // 印を書けないなら外さない（点検に戻されて取り合いになるより、録音アプリに任せる）
            held = true;
        }
        ShellEnv.Out o = ShellEnv.run(10, "cmd", "notification", "disallow_listener", LISTENER);
        if (!o.ok()) {
            synchronized (FILE) {
                held = false;
                LOCK.delete();
            }
            return "ng";
        }
        return "off";
    }

    /**
     * 外している間、印の時刻を新しくする（30 秒ごと）。外していなければ何もしない＝戻した後に印を作り直さない。
     * 印をほかの生きている係（版を入れ替えた直後の新しい係）が書いていたら、上書きせずに手を引く（戻さない＝新しい係が外したまま持つ・
     * 0.5.8 エミュレーター: 古い係が終わるまでの 7 秒に自分の印で上書きし、終わる時に録音アプリを戻していた）。
     */
    static void touch() {
        synchronized (FILE) {
            if (held) writeLock();   // ほかの生きている係の印なら書かずに手を引く（writeLock）
        }
    }

    /** 0.5.8: 係が終わる所（Shizuku の終わりの合図）＝印の持ち主から降りる（書き直さない・戻すのは終わる時の後始末＝印がまだ自分の物の時だけ）。 */
    static void letGo() {
        synchronized (FILE) {
            held = false;
        }
    }

    /**
     * 外したはずの係が、誰か（15分の点検との入れ違い）に戻されていたら、もう一度外す。外し直したら true。
     * 戻す側（restore）と入れ違った時に外したままにしないよう、打った後で held を見直す。
     */
    static boolean slipped() {
        synchronized (FILE) {
            if (!held) return false;
        }
        if (!enabled()) return false;
        synchronized (FILE) {
            if (!held || !writeLock()) return false;   // ほかの生きている係の印＝その係に任せる（外し直さない）
        }
        ShellEnv.run(10, "cmd", "notification", "disallow_listener", LISTENER);
        synchronized (FILE) {
            if (held) return true;
        }
        ShellEnv.run(10, "cmd", "notification", "allow_listener", LISTENER);   // ちょうど戻す所だった＝外したままにしない
        return false;
    }

    /**
     * 通話の終わりの後始末から: 外していたら戻す。0.5.8 の keep の間は戻さずに kept（外したまま・印はそのまま書き直す）。
     * 返す言葉: ok（戻ってつながった）・ng（戻したがつながらない＝15分の点検が拾う）・none（外していなかった）・kept。
     */
    static String restore() {
        return restore(false);
    }

    /** force＝keep の間も戻す（係が終わる時・思わぬ失敗・固まった時・起きた時の戻し残し・⚙ で切った時）。 */
    static String restore(boolean force) {
        synchronized (FILE) {
            if (keep && !force) {
                if (!held) return "none";
                writeLock();
                return "kept";
            }
            held = false;   // ここから先は印の時刻を新しくしない
            if (!LOCK.exists()) return "none";
            // 印の持ち主がほかの生きている係（版を入れ替えた直後の新しい係）なら触らない＝古い係の終わりの後始末が、新しい係の外した録音アプリを
            // 戻さない（0.5.8 エミュレーター: 入れ替えの 7 秒後に古い係が戻し、新しい係が 30 秒後に外し直すまで二重に録れた）
            if (othersLock()) return "none";
        }
        if (absent()) {   // 0.5.8: 録音アプリが入っていない（印は 15 分の点検への合図だけ）＝消すだけ
            synchronized (FILE) {
                if (!held && !othersLock()) LOCK.delete();
            }
            return "none";
        }
        boolean ok = false;
        try {
            ShellEnv.run(10, "cmd", "notification", "allow_listener", LISTENER);
            ShellEnv.sleep(3000);
            ok = live();
            // 戻している間に、ほかの係（版を入れ替えた直後の新しい係）が外して印を書いた＝もう入れ直さない（新しい係の外したのを戻さない・0.5.8 エミュレーター）
            // 戻している間に同じ係の取り次ぎが外した（off＝held）時も入れ直さない（⚙ で切った直後の着信・監査3巡目）
            if (!ok && !held() && !othersLockNow()) {
                ShellEnv.run(10, "cmd", "notification", "disallow_listener", LISTENER);
                ShellEnv.sleep(1000);
                if (!held() && !othersLockNow()) ShellEnv.run(10, "cmd", "notification", "allow_listener", LISTENER);
                ShellEnv.sleep(3000);
                ok = live();
            }
        } finally {
            synchronized (FILE) {
                // だめでも印は消す＝次の15分の点検が結び直し、だめなら Slack に出る。戻している間に外し直した（hold・off）印と、
                // ほかの係が書いた印は消さない（監査1巡目・0.5.8 エミュレーター: 古い係の終わりの後始末が、新しい係の印を消していた）
                if (!held && !othersLock()) LOCK.delete();
            }
        }
        return ok ? "ok" : "ng";
    }

    private static boolean othersLockNow() {
        synchronized (FILE) {
            return othersLock();
        }
    }

    /** 起きた時: 前の回が外したまま死んでいたら戻す（印の持ち主が生きている間は触らない＝restore が見る）。 */
    static String recoverStale() {
        if (!LOCK.exists()) return "none";
        return restore(true);
    }

    private static String ownerPid() {
        try {
            return LOCK.exists() ? new String(Files.readAllBytes(LOCK.toPath()), StandardCharsets.UTF_8).trim().split(" ")[0] : "-";
        } catch (Exception e) {
            return "?";
        }
    }

    /** 記録用: 印の持ち主の pid（無ければ -・ほかの生きている係なら +other）。 */
    static String lockOwner() {
        synchronized (FILE) {
            if (!LOCK.exists()) return "-";
            try {
                String p = new String(Files.readAllBytes(LOCK.toPath()), StandardCharsets.UTF_8).trim().split(" ")[0];
                return p + (othersLock() ? "+other" : "");
            } catch (Exception e) {
                return "?";
            }
        }
    }

    /** 印の持ち主が、この係でない生きている係か（pid・起動の時刻が合う）。FILE を持って呼ぶ。 */
    private static boolean othersLock() {
        try {
            String[] f = new String(Files.readAllBytes(LOCK.toPath()), StandardCharsets.UTF_8).trim().split(" ");
            return f.length >= 2 && f[0].matches("[0-9]{1,9}") && !f[1].isEmpty() && f[1].equals(startTime(f[0]))
                    && !f[0].equals(String.valueOf(android.os.Process.myPid()));
        } catch (Exception e) {
            return false;
        }
    }
}
