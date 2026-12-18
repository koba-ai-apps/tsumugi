package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;

/**
 * dumpsys telecom の字から「今ある通話」（mCalls の [Call id=TC@N, state=…]）と「前に立つ通話」（Foreground call）を読む（Android に頼らない・試験できる）。
 * 機種で字下げが違っても読めるよう、mCalls: の見出しより深く下げた行（か [Call で始まる行）を続きと見る。
 * 読めない形（見出しが無い・印か状態の無い [Call 行）は ok=false＝呼ぶ側は「見分けられない」として扱う。
 * 「読めたが通話0件」が本当かは字だけでは分からない＝呼ぶ側（shell の Dialer）が電話の様子（IDLE か）と突き合わせる。
 */
public final class TelecomDump {
    /** SIM の通話の口の持ち主（tpac=ComponentInfo{com.android.phone/…TelephonyConnectionService}・AOSP とエミュレーターの Android 16 で見た形）。 */
    public static final String SIM_PKG = "com.android.phone";
    public final boolean ok;
    /** [印, 状態, 口の持ち主のパッケージ（tpac・読めなければ ""）] の並び。 */
    public final List<String[]> calls = new ArrayList<>();
    public String fg = "";

    private TelecomDump(boolean ok) {
        this.ok = ok;
    }

    public static TelecomDump parse(String text) {
        TelecomDump no = new TelecomDump(false);
        if (text == null) return no;
        String[] lines = text.replace("\r", "").split("\n");
        int head = -1, ind = 0;
        for (int k = 0; k < lines.length; k++) {
            if (lines[k].trim().equals("mCalls:")) {
                head = k;
                ind = indent(lines[k]);
                break;
            }
        }
        if (head < 0) return no;
        TelecomDump d = new TelecomDump(true);
        for (int k = head + 1; k < lines.length; k++) {
            String l = lines[k], t = l.trim();
            if (t.isEmpty()) continue;
            boolean call = t.startsWith("[Call");
            if (indent(l) <= ind && !call) break;
            if (!call) continue;
            String id = pick(t, "id="), st = pick(t, "state=");
            if (id.isEmpty() || st.isEmpty()) return no;   // 印か状態の無い行＝形が違う
            String acct = pick(t, "tpac=ComponentInfo{");
            int slash = acct.indexOf('/');
            d.calls.add(new String[]{id, st, slash > 0 ? acct.substring(0, slash) : ""});
        }
        for (int k = 0; k < lines.length; k++) {
            int f = lines[k].indexOf("Foreground call:");
            if (f < 0) continue;
            String l = lines[k].substring(f + 16);
            if (!l.contains("[Call id=") && k + 1 < lines.length) l = lines[k + 1];
            if (l.contains("[Call id=")) d.fg = pick(l, "id=");
            break;
        }
        return d;
    }

    private static int indent(String l) {
        int n = 0;
        while (n < l.length() && (l.charAt(n) == ' ' || l.charAt(n) == '\t')) n++;
        return n;
    }

    private static String pick(String l, String key) {
        int a = l.indexOf(key);
        if (a < 0) return "";
        a += key.length();
        int b = a;
        while (b < l.length() && ",] ".indexOf(l.charAt(b)) < 0) b++;
        return l.substring(a, b).trim();
    }

    /**
     * 応答の前の確かめ（0.5.6・監査 重要2）: Telecom の応答（acceptRingingCall）が覚えた着信 id でなくほかの通話（LINE など）に出てしまう形か。
     * Telecom は鳴っている通話のうち前に立つ物（先に鳴った物）に出る（エミュレーターの Android 16 で、先に鳴った偽の LINE に出た）。
     * true になるのは、ほかの通話が鳴っていて、覚えた着信がもう鳴っていない時か、両方鳴っていて前に立つのが覚えた着信と言えない時（fg＝前に立つ通話の印・分からなければ ""）。
     * id が空（覚えられなかった）・ほかに鳴っている通話が無いなら false＝今まで通り応答する。
     */
    public static boolean answerMisses(List<String[]> calls, String fg, String id) {
        if (id == null || id.isEmpty()) return false;
        boolean mine = false, other = false;
        for (String[] c : calls) {
            boolean ringing = c[1].startsWith("RINGING");
            if (c[0].equals(id)) mine = ringing;
            else if (ringing) other = true;
        }
        return other && (!mine || !id.equals(fg));
    }

    /**
     * 鳴っているのが SIM の口（SIM_PKG）の通話だけか（0.5.6・ほかのアプリの着信の間に来た SIM を、そのアプリが鳴り止んでから電話の道へ渡す）。
     * ほかの通話が一緒に鳴っている間は false（Telecom の応答がそちらに出る）。口を読めない行は SIM と見ない。
     */
    public static boolean simRingingAlone(List<String[]> calls) {
        boolean sim = false;
        for (String[] c : calls) {
            if (!c[1].startsWith("RINGING")) continue;
            if (c.length > 2 && SIM_PKG.equals(c[2])) sim = true;
            else return false;
        }
        return sim;
    }

    /** 記録・点検に出せる要約（印と状態だけ・番号は出さない）。 */
    public String summary() {
        if (!ok) return "読めない形";   // 記録
        StringBuilder b = new StringBuilder();
        for (String[] c : calls) b.append(c[0]).append(' ').append(c[1]).append(' ');
        return (b.length() == 0 ? "通話なし" : b.toString().trim()) + (fg.isEmpty() ? "" : "・前=" + fg);   // 記録
    }
}
