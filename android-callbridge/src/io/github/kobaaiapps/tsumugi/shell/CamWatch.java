package io.github.kobaaiapps.tsumugi.shell;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.github.kobaaiapps.tsumugi.core.CamOps;
import io.github.kobaaiapps.tsumugi.core.Keep;

/**
 * 0.5.16 カメラの見張り（PLAN: 出た後にビデオ通話と分かったら取り次ぎを止めて回線の電話へ戻す）。取り次ぎを始める時（VoipCall.answer）から後始末まで、
 * 回線の電話でその通話アプリがカメラを開いたかを logcat の CameraService の行で見る:
 *   logcat -v epoch,uid -T <始めた時刻> -s CameraService:I の1本を起こし、読む糸1本で1行ずつ core/CamOps.connectLine で読む。
 *   当たり（CamOps.camHit）＝書き手が cameraserver（アプリは好きな札で logcat に書ける＝偽の行を拾わない）・取り次ぎ先のパッケージ・始めた後の時刻・
 *   /proc/<PID>/status の Uid が取り次ぎ先の uid と同じ。当たったら onHit に印を渡す（VoipCall が印を立てて見回りを起こす＝判断は見回りの糸）。
 * logcat の pid は shell だけの置き場（STATE/camwatch）に1行ずつ書く＝係が kill -9・halt で消えて子の logcat が残っても、
 * 次に係が起きた時と見張りを始める時に sweep() が止める（/proc/<pid>/cmdline が logcat の物だけ・ほかの logcat は触らない）。
 * 始められない・すぐ終わった時は記録に1行だけで取り次ぎは続ける（知らせのビデオの印は今まで通り見る）。名前・番号は記録に書かない。
 */
final class CamWatch {
    static final File NOTE = new File(BridgeService.STATE, "camwatch");
    private static final Object LOCK = new Object();
    /** この係が今起こしている logcat の pid（置き場へ書く物・sweep が触らない物）。 */
    private static final Set<Integer> LIVE = new HashSet<>();

    private final String target, LH;
    private final int uid;
    private final Consumer<String> log, onHit;
    private final Set<String> said = new HashSet<>();
    private volatile Process proc;
    private volatile int pid = -1;
    private volatile boolean stopped, hit, summed;
    private long since;
    /** 読んだ CameraService の行と、そのうち connect の行の数（実機で行が来ているかを記録で分けるため・最後の査読 軽微4）。 */
    private volatile int lines, connects;

    /** target＝見るパッケージ・uid＝その uid・label＝記録の頭に付けるアプリの名前・log＝記録・onHit＝当たった時（印の字を渡す）。 */
    CamWatch(String target, int uid, String label, Consumer<String> log, Consumer<String> onHit) {
        this.target = target;
        this.uid = uid;
        this.LH = label + ": ";
        this.log = log;
        this.onHit = onHit;
    }

    /** since（epoch ms）より後の行から見張りを始める。答え: "" なら始めた・字があれば始められない訳（取り次ぎは続ける）。 */
    String start(long sinceMs) {
        since = sinceMs;
        try {
            sweep();   // 前の回の取り残しがあれば先に止める
            // 先に pid を1行出してから logcat に替わる（exec）＝pid は logcat の pid。Process.pid() が無い版でも確かめられる
            Process p = new ProcessBuilder("sh", "-c", "echo $$; exec logcat -v epoch,uid -T " + CamOps.sinceArg(sinceMs) + " -s CameraService:I")
                    .redirectErrorStream(true).start();
            proc = p;
            Thread t = new Thread(() -> readLoop(p), "cb-camwatch");
            t.setDaemon(true);
            t.start();
            return "";
        } catch (Throwable t) {
            return ShellEnv.cause(t);
        }
    }

    /** 止める（logcat を終わらせる・控えを消す）。何回呼んでもよい。 */
    void stop() {
        stopped = true;
        Process p = proc;
        if (p != null) p.destroy();
        forget();
        if (!summed && !hit) {
            // 当たらなかった時だけ1行（「カメラを開かなかった」と「行が来ていない（機種が CameraService の記録を出さない等）」を記録で分ける）
            summed = true;
            log.accept(LH + "カメラの見張りを止めた（CameraService の行 " + lines + "・connect " + connects + "・当たり無し）");
        }
    }

    private void forget() {
        int q = pid;
        if (q < 0) return;
        pid = -1;
        synchronized (LOCK) {
            LIVE.remove(q);
            writeNote();
        }
    }

    private void readLoop(Process p) {
        String stray = "";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String first = r.readLine();
            int q = CamOps.pidOf(first);
            if (q > 0) {
                synchronized (LOCK) {
                    pid = q;
                    LIVE.add(q);
                    writeNote();
                }
                if (stopped) {   // 読み始める前に止められた（pid を書く前に stop が来た）
                    p.destroy();
                    forget();
                }
            } else if (first != null) {
                stray = first.matches("^\\s*\\d+\\.\\d+\\s.*") ? "" : first;
            }
            String line;
            while (!stopped && (line = r.readLine()) != null) {
                if (line.startsWith("-----")) continue;   // 「--------- beginning of …」
                handle(line);
                if (stray.isEmpty() && !line.matches("^\\s*\\d+\\.\\d+\\s.*")) stray = line;   // 時刻で始まらない行＝logcat 自身の知らせ（引数の誤り等）
            }
        } catch (Throwable ignored) {
            // 読む口が閉じた（止めた）・logcat が落ちた
        }
        if (!stopped) {
            String code = "";
            try {
                code = p.waitFor(1, TimeUnit.SECONDS) ? "・終わりの値 " + p.exitValue() : "";
            } catch (Throwable ignored) {
            }
            log.accept(LH + "カメラの見張りが終わった（logcat が止まった" + code + (stray.isEmpty() ? "" : "・" + clip(stray)) + "）＝取り次ぎは続ける");
        }
        p.destroy();   // 例外で抜けた時も logcat を残さない
        forget();
    }

    private static String clip(String s) {
        String t = s.trim();
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    private void handle(String line) {
        lines++;
        if (line.contains("CameraService::connect call")) connects++;
        CamOps.Conn c = CamOps.connectLine(line);
        if (c == null) {
            // connect 以外の行（開く・閉じる・失敗など）は見ない。connect の行なのに読めない形は、見落とさないよう訳を1回だけ記録（名前・番号は書かない）
            if (line.contains("CameraService::connect call")) {
                String why = "形の違う connect の行（読めない）";
                boolean firstOdd;
                synchronized (said) {
                    firstOdd = said.add(why);
                }
                if (firstOdd) log.accept(LH + "カメラの行を捨てた（" + why + "）");
            }
            return;
        }
        int pu = -1;
        if (CamOps.needProc(c, target, since)) {
            pu = CamOps.procUid(Keep.read(new File("/proc/" + c.pid + "/status")));
        }
        String why = CamOps.camWhy(c, target, uid, since, pu);
        if (why == null) {
            if (hit) return;
            hit = true;
            log.accept(LH + "カメラを開いた（camera ID " + c.cam + "）＝ビデオと見る");
            onHit.accept("カメラ（camera ID " + c.cam + "）");
            return;
        }
        boolean first;
        synchronized (said) {
            first = said.add(why);
        }
        if (first) log.accept(LH + "カメラの行を捨てた（" + why + "）");
    }

    // ---- 取り残しの始末（係が kill -9・halt で消えて、子の logcat が残った時）

    /** 置き場の書き直し（呼ぶ側が LOCK を持つ）。起こしている物が無ければ消す。書けなくても見張りは続ける。 */
    private static void writeNote() {
        try {
            if (LIVE.isEmpty()) {
                NOTE.delete();
                return;
            }
            StringBuilder b = new StringBuilder();
            for (int q : LIVE) b.append(q).append('\n');
            Keep.dir(BridgeService.STATE);
            Keep.write(NOTE, b.toString());
        } catch (Throwable ignored) {
        }
    }

    /**
     * 前の回が残した logcat を止める（置き場の pid が今も logcat の時だけ・ほかの logcat・この係が今起こしている物は触らない）。
     * 係が起きた時と見張りを始める時に呼ぶ。答え（記録用）: ""＝何もなかった・字＝止めた本数。
     */
    static String sweep() {
        synchronized (LOCK) {
            if (!NOTE.exists()) return "";
            int killed = 0;
            for (String ln : Keep.read(NOTE).split("\n")) {
                int q = CamOps.pidOf(ln);
                if (q < 0 || LIVE.contains(q)) continue;
                if (CamOps.isLogcat(Keep.read(new File("/proc/" + q + "/cmdline")))) {
                    android.os.Process.killProcess(q);
                    killed++;
                }
            }
            writeNote();   // 今起こしている物だけ残す（無ければ消す）
            return killed > 0 ? "前の回の logcat を " + killed + " 本止めた" : "";
        }
    }

    /** この係が起こした logcat を全部止める（係が終わる・落ちる時）。 */
    static void stopAll() {
        Integer[] all;
        synchronized (LOCK) {
            all = LIVE.toArray(new Integer[0]);
        }
        // 殺す前に今も見張りの logcat かを確かめる（終わって pid が使い回された物を止めない・最後の査読 軽微5）
        for (int q : all) {
            if (CamOps.isLogcat(Keep.read(new File("/proc/" + q + "/cmdline")))) android.os.Process.killProcess(q);
        }
    }
}
