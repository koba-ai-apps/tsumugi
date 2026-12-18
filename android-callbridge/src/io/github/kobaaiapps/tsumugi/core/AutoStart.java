package io.github.kobaaiapps.tsumugi.core;

/**
 * Xiaomi（Xiaomi の OS ・MIUI）の「自動起動」（appops の 10008）の読み方。切れていると、着信の知らせでアプリが起こしてもらえない
 * （2026-11-22 回線の電話: 版を上げた後に Xiaomi の OS が切り、つむぎを開いている時しか鳴らなくなった）。
 * shell の係が `cmd appops get <pkg> 10008` を流し、その答えをここで3つに分ける。
 *   ALLOW＝入・OFF＝切れている（ignore・deny）・NA＝読めない（Xiaomi 以外の機種＝関係なし／命令の失敗／default など分からない値）。
 * shell から `appops set … allow` は今の回線の電話では効かない（Failed transaction）＝set の後も必ず読み直して確かめる。
 */
public final class AutoStart {
    private AutoStart() { }

    public static final String OP = "10008";
    public static final String ALLOW = "allow", OFF = "off", NA = "na";

    /** `cmd appops get` の終わりの番号と出力から。例「MIUIOP(10008): ignore; rejectTime=+5m」→ OFF。 */
    public static String parse(int rc, String out) {
        if (rc != 0 || out == null) return NA;
        for (String l : out.split("\n")) {
            int i = l.indexOf("(" + OP + "):");
            if (i < 0) continue;
            String v = l.substring(i + OP.length() + 3).trim();
            int end = 0;
            while (end < v.length() && Character.isLetter(v.charAt(end))) end++;
            v = v.substring(0, end);
            // 切と読むのは ignore・deny だけ（default・foreground などは動けることがある＝赤を出し続けない）
            return v.equals("allow") ? ALLOW : v.equals("ignore") || v.equals("deny") ? OFF : NA;
        }
        return NA;
    }

    /** 係の点検の答え（1行ずつ「印 値」）から autostart の値。無ければ NA（古い係・Xiaomi 以外）。 */
    public static String fromDiag(String diag) {
        if (diag == null) return NA;
        for (String l : diag.split("\n")) {
            String[] f = l.trim().split(" ");
            if (f.length == 2 && f[0].equals("autostart")) {
                return f[1].equals(ALLOW) || f[1].equals(OFF) ? f[1] : NA;
            }
        }
        return NA;
    }
}
