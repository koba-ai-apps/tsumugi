package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 回線の電話の連絡先を受け手・PC から名前で引く言葉（2(b)・PROTOCOL-dial.md「段C」）と、アプリでの発信の頼みの形（5 の守り）。Android に頼らない。
 * 受け手の発信の線（段B の out）の上で、dial の前に find を何回か送れる。回線は名前と使い捨ての札（BookRefs）だけを返す（番号は出さない）。
 * 受け手は札で dial を頼む（num の代わりに ref）。**受け手から送るのは札（か番号）とアプリ名（表の線の印）だけ**＝回線は決めた表からだけ発信の頼みを組む
 * （URI・型・パッケージ名は受け取らない＝shell の am start に渡す口を作らない）。
 * 線の JSON は入れ子が無い（Json）＝見つけた名前は w0・r0・w1・r1… の平らな欄に並べる（HITS_MAX まで）。
 */
public final class BookWire {
    private BookWire() { }

    /** 検索の字の上限（コードポイント）・1 回に返す名前の数・1 本の線で受ける find の数・検索のある線を残す上限。 */
    public static final int Q_MAX = 20, HITS_MAX = 8, FINDS_PER_LINE = 20;
    public static final long LINE_MAX_MS = 120_000;
    /** 検索の回数（受け手ごと・1 分・1 時間）。「あ」「い」…と打てば全員分を抜けるため（PLAN の 2(b)）。 */
    public static final int FIND_PER_MIN = 10, FIND_PER_HOUR = 60;
    /** アプリでの発信の回数（受け手ごと・SIM の数えとは別）。 */
    public static final int APP_PER_MIN = 3, APP_PER_HOUR = 20;

    /** found の why（見つけた名前が無い訳）: deny＝この受け手には連絡先を見せていない・rate＝回数の上限・form＝字の形が違う・fail＝回線が連絡先を読めない。 */
    public static final String DENY = "deny", RATE = "rate", FORM = "form", FAIL = "fail";

    public static DialRule.Rate findRate() {
        return new DialRule.Rate(FIND_PER_MIN, FIND_PER_HOUR);
    }

    public static DialRule.Rate appRate() {
        return new DialRule.Rate(APP_PER_MIN, APP_PER_HOUR);
    }

    // ---- 受け手 → 回線

    /** find を作る（受け手の核・PC の受け手と同じ形）。 */
    public static Map<String, Object> find(String q, long n) {
        return Json.obj("t", "find", "q", q == null ? "" : q, "n", n);
    }

    /**
     * find の q（回線が読む）: 表示できる字だけにして 1〜Q_MAX 字。送られた字が長すぎる（Q_MAX の 2 倍を越える）・空・名前の字が無い・
     * **数字が1つでもある**（全角・ほかの書き方の数字も＝Character.isDigit）は null。
     * 番号で人を当てる口にしない（受け手が番号を打って、その番号の持ち主の名前を回線の電話の連絡先から知る・字に番号を混ぜて 1 桁ずつ割り出すのを防ぐ・
     * 監査1巡目 班A 重要1。Android の Phone の絞り込みは字の中の数字を拾って番号の前方一致も見る）。回線の電話の窓口は番号で当てない引き方もする（Book.NAMES）。
     */
    public static String query(Map<String, Object> m) {
        String raw = m == null ? "" : Json.str(m, "q");
        if (raw.codePointCount(0, raw.length()) > Q_MAX * 2) return null;
        for (int i = 0; i < raw.length(); ) {   // 切る前の字で数字と + を見る（Q_MAX の後ろに隠しても通らない）
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp) || cp == '+' || cp == '＋') return null;   // 印（全角の＋も番号の字）
        }
        String q = Line.clean(raw, Q_MAX);
        if (q.isEmpty()) return null;
        boolean letter = false;
        for (int i = 0; i < q.length(); ) {
            int cp = q.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                letter = true;
                break;
            }
        }
        return letter ? q : null;
    }

    /** find・found の n（1〜999999）。無い・違えば -1。 */
    public static long seq(Map<String, Object> m) {
        long n = m == null ? -1 : Json.num(m, "n", -1);
        return n >= 1 && n <= 999_999 ? n : -1;
    }

    /** 札でかける dial を作る（受け手の核・PC）。app は表の線の印か ""（SIM）。 */
    public static Map<String, Object> dialRef(String call, String ref, String app, String name) {
        Map<String, Object> m = Json.obj("t", "dial", "call", call, "ref", ref);
        if (app != null && !app.isEmpty()) m.put("app", app);
        String n = Line.clean(name, 40);
        if (!n.isEmpty()) m.put("name", n);
        return m;
    }

    /** dial の ref（回線が読む）: 無ければ ""・形が違えば null。 */
    public static String ref(Map<String, Object> m) {
        Object v = m == null ? null : m.get("ref");
        if (v == null) return "";
        if (!(v instanceof String)) return null;
        String r = (String) v;
        return r.isEmpty() ? "" : BookRefs.refOk(r) ? r : null;
    }

    /** dial の app（回線が読む）: 無ければ ""・表の線の印なら印・ほか（パッケージ名・URI・数・知らない印）は null（断る）。 */
    public static String app(Map<String, Object> m) {
        Object v = m == null ? null : m.get("app");
        if (v == null) return "";
        if (!(v instanceof String)) return null;
        String a = (String) v;
        if (a.isEmpty()) return "";
        return VoipApps.byId(a) != null ? a : null;
    }

    // ---- 回線 → 受け手

    /** 見つけた名前と札（hits の1つ＝{名前, 札}）。名前は表示できる字 40 字まで・札は BookRefs の形の物だけ並べる。 */
    public static Map<String, Object> found(long n, List<String[]> hits) {
        Map<String, Object> m = Json.obj("t", "found", "n", n);
        int k = 0;
        if (hits != null) {
            for (String[] h : hits) {
                if (k >= HITS_MAX) break;
                if (h == null || h.length < 2 || !BookRefs.refOk(h[1]) || Line.clean(h[0], 40).isEmpty()) continue;   // 名前の無い行は並べない（班C 軽微7）
                m.put("w" + k, Line.clean(h[0], 40));
                m.put("r" + k, h[1]);
                k++;
            }
        }
        m.put("k", (long) k);
        return m;
    }

    /** 見つけた名前が無い訳（DENY・RATE・FORM・FAIL）。 */
    public static Map<String, Object> foundNo(long n, String why) {
        return Json.obj("t", "found", "n", n, "k", 0L, "why", why);
    }

    /** 受け手が読む1件。 */
    public static final class Hit {
        public final String name, ref;

        Hit(String name, String ref) {
            this.name = name;
            this.ref = ref;
        }
    }

    /** found を読む（受け手の核）: k 件まで（HITS_MAX まで）・札の形の違う物は捨てる。 */
    public static List<Hit> hits(Map<String, Object> m) {
        List<Hit> out = new ArrayList<>();
        if (m == null || !"found".equals(Json.str(m, "t"))) return out;
        long k = Math.min(HITS_MAX, Math.max(0, Json.num(m, "k", 0)));
        for (int i = 0; i < k; i++) {
            String r = Json.str(m, "r" + i);
            if (!BookRefs.refOk(r)) continue;
            out.add(new Hit(Line.clean(Json.str(m, "w" + i), 40), r));
        }
        return out;
    }

    /** found の why（知っている値だけ・無ければ ""）。 */
    public static String why(Map<String, Object> m) {
        String w = m == null ? "" : Json.str(m, "why");
        return w.equals(DENY) || w.equals(RATE) || w.equals(FORM) || w.equals(FAIL) ? w : "";
    }
}
