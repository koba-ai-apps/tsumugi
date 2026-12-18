package io.github.kobaaiapps.tsumugi.core;

/**
 * 録音のファイル名の中ほど（2026-11-25「録音の名前に相手を」）。録音アプリ（ShizuCallRecorder）の型にそろえる:
 * {@code YYYY-MM-DD_HHMMSS_<アプリ>_<相手の名前>_<番号>_in.ogg}（発信は _out）。頭が日付のままなので、古い録音を消す台本・文字起こしはそのまま動く。
 * 電話＝アプリ "phone"・名前は連絡先の名前（無ければ空）・番号。LINE＝パッケージ名・名前は知らせの名前・番号は空。
 */
public final class RecName {
    private RecName() { }

    /** 電話（SIM）の録音のアプリの欄。録音アプリが入れるパッケージ名は実物で確かめられなかった（11/25）＝決め打ちの短い名前にした。 */
    public static final String PHONE = "phone";
    /** 名前の欄の上限（字）。 */
    public static final int NAME_MAX = 40;

    /** アプリ・名前・番号の3つを "_" で並べた物（日付と in／out の間に入る）。空の欄は空のまま（録音アプリと同じく __ になる）。 */
    public static String mid(String app, String name, String number) {
        return part(app, NAME_MAX) + "_" + part(name, NAME_MAX) + "_" + number(number);
    }

    /**
     * 記録（log.txt）・最近の通話の控えに書く録音の名前（査読 重要1）: 相手の名前と番号の所を「…」にする
     * （「番号・相手は記録に書かない」決まりのまま。ファイルそのものの名前には入る＝使う人の決め）。
     * 2026-11-25_165200_phone_山田_090…_in.ogg → 2026-11-25_165200_…_in.ogg。中ほどの無い古い形はそのまま。
     */
    public static String safe(String file) {
        if (file == null || file.length() < 18 || !file.matches("20[0-9]{2}-[0-9]{2}-[0-9]{2}_[0-9]{6}_.*")) return file == null ? "" : file;
        int end = file.lastIndexOf('_');
        if (end <= 17) return file;   // 2026-11-25_165200_in.ogg（中ほどが無い）
        return file.substring(0, 18) + "…" + file.substring(end);
    }

    /** 画面向けの代わりの名前（下4桁・着信・非通知・相手）と番号らしい名前は空にする＝連絡先の名前だけ残す。 */
    public static String contactOnly(String who) {
        String n = Words.nameOnly(who);
        return n.startsWith("下4桁 ") || n.equals("着信") || n.equals("非通知") || n.equals("相手") ? "" : n;   // 印
    }

    /** ファイル名に使えない字（/ \ : * ? " < > | と制御・書式の字）を除いて置き換え、n 字までに切る。 */
    static String part(String s, int n) {
        String t = Line.clean(s, n);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            // 「_」は欄の区切りなので名前の中では全角の「＿」に（後でアプリ・名前・番号を分け直せるように・査読 軽微5）
            b.append(c == '_' ? '＿' : "/\\:*?\"<>|".indexOf(c) >= 0 ? '_' : c);   // 印（録音のファイル名の字）
        }
        // 頭と終わりの「.」は Windows で扱いにくい（写した先で崩れる）＝置き換える
        String r = b.toString();
        if (r.startsWith(".")) r = "_" + r.substring(1);
        if (r.endsWith(".")) r = r.substring(0, r.length() - 1) + "_";
        return r;
    }

    /** 番号は数字と + だけ（32 字まで）。 */
    static String number(String s) {
        if (s == null) return "";
        String d = s.replaceAll("[^0-9+]", "");
        return d.length() > 32 ? d.substring(0, 32) : d;
    }
}
