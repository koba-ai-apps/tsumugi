package io.github.kobaaiapps.tsumugi.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.5.8 カメラの守り（設計メモ（非公開） 15 の ①・2026-11-26「カメラの守りは足す」）の読み分け。shell/CamGuard が使う（Android に依らない＝試験できる）。
 * 受け手で LINE を取り次いでいる間だけ、LINE のカメラの許しを app ops（アプリごとの許しの切り替え）の **uid の段** で ignore にする。
 *   - pm revoke（実行時の許しを取り上げる）は使わない: Android は実行時の許しを取り上げたアプリを止める（kill）＝話している LINE が落ちる。
 *   - パッケージの段（cmd appops set <pkg> CAMERA ignore）は Android 16 では CAMERA に効かない（答えは 0 でも値が allow のまま・2026-11-26 baton36）＝
 *     uid の段（cmd appops set --uid <pkg> CAMERA ignore）を使う。カメラを開こうとすると CAMERA_DISABLED で断られ、アプリは落ちない（エミュレーターの偽の LINE）。
 *   - 戻すのは元の uid の段の値（許しの状態から決まる値＝allow・使っている間だけなら foreground）。書いていなければ default。
 *     許しを替えた時などに Android が uid の段を許しの状態へ戻すことがある＝その時は守りが外れる側（カメラが使える側）へ倒れる。
 */
public final class CamOps {
    private CamOps() { }

    /** 触ってよい値（appops の mode の名前）。 */
    private static final Pattern MODE = Pattern.compile("allow|ignore|deny|default|foreground");
    private static final Pattern UID_LINE = Pattern.compile("(?m)^\\s*Uid mode: CAMERA: ([a-z]+(?:=-?[0-9]+)?)");
    private static final Pattern PKG_LINE = Pattern.compile("(?m)^\\s*CAMERA: ([a-z]+(?:=-?[0-9]+)?)");

    /** appops get <pkg> CAMERA の読み（uid＝uid の段の値・pkg＝パッケージの段の値・どちらも書いていなければ null）。 */
    public static final class Read {
        public final String uid, pkg;

        Read(String uid, String pkg) {
            this.uid = uid;
            this.pkg = pkg;
        }

        /** カメラが今使える値か（どちらの段も allow・foreground・default か無い）。 */
        public boolean open() {
            return openMode(uid) && openMode(pkg);
        }

        /** 守りの値（uid の段が ignore）か。 */
        public boolean guarded() {
            return "ignore".equals(uid);
        }

        @Override
        public String toString() {
            return "uid=" + (uid == null ? "-" : uid) + " pkg=" + (pkg == null ? "-" : pkg);
        }
    }

    private static boolean openMode(String m) {
        return m == null || m.equals("allow") || m.equals("foreground") || m.equals("default");
    }

    /** appops get の出力を読む。読めない（字が無い）時も null の欄で返す（＝使える扱い・呼ぶ側は許し granted も見る）。 */
    public static Read parse(String out) {
        String s = out == null ? "" : out;
        String uid = null, pkg = null;
        Matcher u = UID_LINE.matcher(s);
        if (u.find()) uid = u.group(1);
        Matcher p = PKG_LINE.matcher(s);
        if (p.find()) pkg = p.group(1);   // 「Uid mode: CAMERA: …」の行は当たらない（行の頭が Uid）＝最初に当たった物がパッケージの段
        return new Read(uid, pkg);
    }

    /**
     * 守りをかけてよいか: LINE がカメラの許しを持っていて（granted）、今カメラを使える値の時だけ。
     * 元から許していない・止めてある端末では何もしない（使う人の決め）。
     */
    public static boolean shouldGuard(boolean granted, Read now) {
        return granted && now != null && now.open();
    }

    /** 戻す値（守りをかける前の uid の段の値）。書いていなければ default（uid の段を消す＝パッケージの段と許しの状態に任せる）。 */
    public static String restoreMode(Read before) {
        String m = before == null ? null : before.uid;
        return m != null && MODE.matcher(m).matches() && !m.equals("ignore") ? m : "default";
    }

    /** 戻った（uid の段が戻す値と同じ・default に戻した時は書いていない形も同じ）か。 */
    public static boolean restored(String want, Read now) {
        if (now == null) return false;
        if (now.uid == null) return "default".equals(want);
        return now.uid.equals(want) || ("default".equals(want) && !now.guarded());
    }

    // ---- 0.5.16 カメラの見張り（shell/CamWatch が使う読み分け）

    /**
     * logcat -v epoch,uid の CameraService の1行（実物・Android 16）:
     * `1795841025.747  1047   602   602 I CameraService: CameraService::connect call (PID 3519 "io.github.kobaaiapps.fakecall", camera ID 1) and Camera API version 2`
     * 欄は 時刻（秒.ミリ秒）・書き手の uid（数か名前）・書き手の pid・tid・優先度（I だけ）・札・本文。
     */
    private static final Pattern CONNECT = Pattern.compile("^\\s*(\\d{1,12})\\.(\\d{1,9})\\s+(\\S+)\\s+(\\d+)\\s+(\\d+)\\s+([A-Z])\\s+CameraService:\\s+"
            + "CameraService::connect call \\(PID (\\d+) \"([A-Za-z][A-Za-z0-9_.]{0,150})\", camera ID ([A-Za-z0-9_.:-]{1,40})\\)");
    private static final Pattern PROC_UID = Pattern.compile("(?m)^Uid:[ \\t]+(\\d+)");

    /** CameraService が「アプリがカメラを開いた」と書いた行の読み。writer＝書き手の uid（数か名前）・ms＝時刻（epoch ms）・pid＝開いたアプリの PID。 */
    public static final class Conn {
        public final String writer, pkg, cam;
        public final long ms;
        public final int pid;

        Conn(String writer, long ms, int pid, String pkg, String cam) {
            this.writer = writer;
            this.ms = ms;
            this.pid = pid;
            this.pkg = pkg;
            this.cam = cam;
        }

        /** 書き手が cameraserver（uid 1047・名前で出る時は cameraserver）か。アプリは好きな札で logcat に書ける＝違えば偽の行。 */
        public boolean fromServer() {
            return "1047".equals(writer) || "cameraserver".equals(writer);
        }
    }

    /** connect の行を読む。形が違う（ほかの行・E の行・崩れた行）・null は null。書き手が cameraserver でない行も返す（fromServer() が偽）。 */
    public static Conn connectLine(String line) {
        if (line == null || line.length() > 600) return null;
        Matcher m = CONNECT.matcher(line);
        if (!m.find() || !m.group(6).equals("I")) return null;
        try {
            String frac = (m.group(2) + "000").substring(0, 3);
            long ms = Long.parseLong(m.group(1)) * 1000 + Integer.parseInt(frac);
            return new Conn(m.group(3), ms, Integer.parseInt(m.group(7)), m.group(8), m.group(9));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** /proc/<pid>/status の「Uid:」の最初の数。読めなければ -1。 */
    public static int procUid(String status) {
        if (status == null) return -1;
        Matcher m = PROC_UID.matcher(status);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 書き手・パッケージ・時刻の3つが合い、あとは /proc/<pid>/status の uid を確かめる段か（確かめる前に読む物を決める）。 */
    public static boolean needProc(Conn c, String target, long sinceMs) {
        return c != null && c.fromServer() && c.pkg.equals(target) && c.ms >= sinceMs;
    }

    /**
     * 当たりにならない訳（当たりなら null）。名前・番号は入らない（記録にそのまま書ける）。
     * 当たり＝書き手が cameraserver・パッケージが取り次ぎ先と同じ・時刻が見張りを始めた後・/proc の uid が取り次ぎ先の uid と同じ。
     */
    public static String camWhy(Conn c, String target, int uid, long sinceMs, int procUid) {
        if (c == null) return "形が違う行";   // 記録
        if (!c.fromServer()) return "書き手が cameraserver でない（偽の行）";   // 記録
        if (!c.pkg.equals(target)) return "別のアプリ";   // 記録
        if (c.ms < sinceMs) return "見張りを始める前の行";   // 記録
        if (procUid < 0) return "/proc を読めない（uid を確かめられない）";   // 記録
        if (procUid != uid) return "uid が取り次ぎ先と違う";   // 記録
        return null;
    }

    /** 当たりか（camWhy が null）。 */
    public static boolean camHit(Conn c, String target, int uid, long sinceMs, int procUid) {
        return camWhy(c, target, uid, sinceMs, procUid) == null;
    }

    /** logcat -T に渡す時刻（epoch 秒.ミリ秒）。 */
    public static String sinceArg(long ms) {
        return String.format(java.util.Locale.US, "%d.%03d", Math.max(0, ms) / 1000, Math.max(0, ms) % 1000);
    }

    /** 起こした logcat の pid の1行（数字だけ・2 以上）。違えば -1。 */
    public static int pidOf(String s) {
        String t = s == null ? "" : s.trim();
        if (!t.matches("[0-9]{1,9}")) return -1;
        int p = Integer.parseInt(t);
        return p >= 2 ? p : -1;
    }

    /** /proc/<pid>/cmdline（NUL 区切り）が logcat か（起こした直後の sh -c の間も含む）。ほかの物は止めない。 */
    public static boolean isLogcat(String cmdline) {
        if (cmdline == null) return false;
        String[] a = cmdline.split("\0");
        if (a.length == 0) return false;
        String first = a[0].substring(a[0].lastIndexOf('/') + 1);
        // 見張りが起こした形の logcat だけ＝引数ごとの完全一致（-v の次が epoch,uid・-s の次が CameraService:I の両方）。
        // pid が使い回されて人の logcat に替わっていても止めない（部分一致の CameraService:IV 等も止めない）
        if (first.equals("logcat")) return argAfter(a, "-v", "epoch,uid") && argAfter(a, "-s", "CameraService:I");
        return first.equals("sh") && cmdline.contains("exec logcat -v epoch,uid");
    }

    /** 引数の列に「flag の次が value」の並びがあるか。 */
    private static boolean argAfter(String[] a, String flag, String value) {
        for (int i = 1; i + 1 < a.length; i++) if (a[i].equals(flag) && a[i + 1].equals(value)) return true;
        return false;
    }

    /** 控え（shell だけの置き場の1行「<パッケージ> <戻す値>」）の形を確かめて読む。違えば null。 */
    public static String[] readNote(String line) {
        if (line == null) return null;
        String[] f = line.trim().split(" ");
        if (f.length != 2 || !f[0].matches("[A-Za-z][A-Za-z0-9_.]{1,100}") || !MODE.matcher(f[1]).matches() || f[1].equals("ignore")) return null;
        return f;
    }
}
