package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.5.11: 許す網（許可した LAN と Tailscale）。Android に頼らない。0.5.10 まで Pc.allowedHost・Where・Door・Link に書いてあった判定の正。
 * 範囲は組む時の既定（Defaults.LAN_NETS＝defaults.sh が private/defaults.properties から書く・試験は use で替える）:
 *   「,」区切りの CIDR（a.b.c.0/24・記録の名前を付けるなら a.b.c.0/24=事務所）＝その範囲の住所だけ（口はどの範囲の相手からも受ける＝網をつなぐ VPN）。
 *   "wifi"（公開の組み方の既定）＝私用の網（10/8・172.16/12・192.168/16）の住所。口は自分の住所と同じ /24 の相手からだけ受ける
 *   （よその許可した網でも使える・外の網からは受けない）。
 *   Tailscale（100.64.0.0/10）はどちらでも許す（今までと同じ）。
 * 緩める道を作らない: 範囲は私用の網の中・/16〜/30 だけ（defaults.sh が組む時に止める・ここでも読めない範囲は LAN 無し＝Tailscale だけ）。
 * LAN の住所は終わりの桁が 0・255 の物を入れない（0.5.10 と同じ）。字は 0 始まりの桁・256 以上・空の桁を断る。
 */
public final class Nets {
    private Nets() { }

    /** 範囲の1つ（base・len＝網の頭と長さ・name＝記録の言葉・空なら「LAN」）。 */
    private static final class Range {
        final int base, len;
        final String name;

        Range(int base, int len, String name) {
            this.base = base;
            this.len = len;
            this.name = name;
        }

        boolean has(int ip) {
            return inside(ip, base, len);
        }
    }

    /** 今の決まり（wifi＝同じ Wi-Fi の網・でなければ ranges）。 */
    private static final class Rule {
        final String spec;
        final boolean wifi;
        final Range[] ranges;

        Rule(String spec, boolean wifi, Range[] ranges) {
            this.spec = spec;
            this.wifi = wifi;
            this.ranges = ranges;
        }
    }

    public static final String WIFI = "wifi";
    private static volatile Rule rule = parseOrNone(Defaults.LAN_NETS);

    /** 決まりを替える（試験・読めない字なら替えずに false）。 */
    public static boolean use(String spec) {
        Rule r = parse(spec);
        if (r == null) return false;
        rule = r;
        return true;
    }

    /** 組む時の既定へ戻す（試験の後始末）。 */
    public static void reset() {
        rule = parseOrNone(Defaults.LAN_NETS);
    }

    /** 今の決まりの字（試験・記録）。 */
    public static String spec() {
        return rule.spec;
    }

    /** 公開の組み方の既定（同じ Wi-Fi の網）か。 */
    public static boolean wifi() {
        return rule.wifi;
    }

    /** 字が決まりとして読めるか（defaults.sh と同じ決まり・試験）。 */
    public static boolean valid(String spec) {
        return parse(spec) != null;
    }

    private static Rule parseOrNone(String spec) {
        Rule r = parse(spec);
        return r != null ? r : new Rule("", false, new Range[0]);   // 読めない＝LAN 無し（Tailscale だけ・一番狭い側）
    }

    private static Rule parse(String spec) {
        if (spec == null) return null;
        if (spec.equals(WIFI)) return new Rule(spec, true, new Range[0]);
        String[] parts = spec.split(",", -1);
        if (parts.length < 1 || parts.length > 8) return null;
        List<Range> out = new ArrayList<>();
        for (String p : parts) {
            String name = "";
            int eq = p.indexOf('=');
            if (eq >= 0) {
                name = p.substring(eq + 1);
                p = p.substring(0, eq);
                if (name.isEmpty() || name.length() > 16 || name.indexOf('=') >= 0 || name.indexOf('"') >= 0 || name.indexOf('\\') >= 0) return null;
            }
            int slash = p.indexOf('/');
            if (slash < 0) return null;
            long b = ip(p.substring(0, slash));
            String l = p.substring(slash + 1);
            if (b < 0 || !l.matches("[1-9][0-9]?")) return null;
            int len = Integer.parseInt(l);
            if (len < 16 || len > 30) return null;
            int base = (int) b;
            if ((base & ((1 << (32 - len)) - 1)) != 0) return null;   // 網の頭でない
            int last = base | ((1 << (32 - len)) - 1);
            if (!privateNet(base) || !privateNet(last)) return null;   // 私用の網の中だけ
            out.add(new Range(base, len, name));
        }
        return new Rule(spec, false, out.toArray(new Range[0]));
    }

    /** IPv4 の字 → 数（0〜2^32-1）。形が違えば -1（0 始まりの桁・256 以上・空の桁・桁の数の違い）。 */
    static long ip(String h) {
        if (h == null) return -1;
        String[] p = h.split("\\.", -1);
        if (p.length != 4) return -1;
        long v = 0;
        for (String s : p) {
            if (s.isEmpty() || s.length() > 3) return -1;
            for (int k = 0; k < s.length(); k++) if (s.charAt(k) < '0' || s.charAt(k) > '9') return -1;
            if (s.length() > 1 && s.charAt(0) == '0') return -1;
            int o = Integer.parseInt(s);
            if (o > 255) return -1;
            v = (v << 8) | o;
        }
        return v;
    }

    private static boolean inside(int ip, int base, int len) {
        return ((ip ^ base) >>> (32 - len)) == 0;
    }

    /** 私用の網（10/8・172.16/12・192.168/16）。 */
    private static boolean privateNet(int ip) {
        return inside(ip, 10 << 24, 8) || inside(ip, (172 << 24) | (16 << 16), 12) || inside(ip, (192 << 24) | (168 << 16), 16);
    }

    /** Tailscale の住所（100.64.0.0/10）。 */
    public static boolean ts(String h) {
        long v = ip(h);
        return v >= 0 && inside((int) v, (100 << 24) | (64 << 16), 10);
    }

    /** 許す LAN の住所（範囲の中・wifi なら私用の網・終わりの桁 0・255 は入れない）。 */
    public static boolean lan(String h) {
        return range(h) != null;
    }

    /** 住所が入る範囲（wifi なら名前の無い仮の範囲＝その /24）。許す LAN でなければ null。 */
    private static Range range(String h) {
        long v = ip(h);
        if (v < 0) return null;
        int a = (int) v;
        if ((a & 255) == 0 || (a & 255) == 255) return null;
        Rule r = rule;
        if (r.wifi) return privateNet(a) ? new Range(a & 0xffffff00, 24, "") : null;
        for (Range g : r.ranges) if (g.has(a)) return g;
        return null;
    }

    /** 繋ぎにいってよい・QR・覚える住所（許す LAN か Tailscale）。0.5.10 までの Pc.allowedHost。 */
    public static boolean allowed(String h) {
        return lan(h) || ts(h);
    }

    /**
     * 口（自分の住所 own に結んだ口）が相手 peer を受けてよいか。Tailscale の口は Tailscale の相手だけ。
     * LAN の口は許す LAN の相手（範囲の決まりならどの範囲からも＝網をつなぐ VPN・wifi なら own と同じ /24 からだけ）。
     */
    public static boolean peerOk(boolean tsSpot, String own, String peer) {
        if (tsSpot) return ts(peer);
        if (!lan(peer)) return false;
        if (!rule.wifi) return true;
        Range o = range(own);
        return o != null && o.has((int) ip(peer));
    }

    /** 受け手が網ごとに覚える自分の住所の鍵（範囲ごと・/24 の 192.168.x.0 は 0.5.10 と同じ own＋3つ目の桁）。許す LAN でなければ null。 */
    public static String ownKey(String h) {
        if (rule.wifi) return lan(h) ? "own_wifi" : null;   // 同じ Wi-Fi の網＝最後の1つだけ（よその網の住所を溜めない）
        Range g = range(h);
        return g == null ? null : key(g);
    }

    /** 覚える鍵の並び（範囲の順）。 */
    public static String[] ownKeys() {
        Rule r = rule;
        if (r.wifi) return new String[]{"own_wifi"};
        String[] out = new String[r.ranges.length];
        for (int i = 0; i < out.length; i++) out[i] = key(r.ranges[i]);
        return out;
    }

    private static String key(Range g) {
        int b = g.base;
        if (g.len == 24 && (b >>> 16) == ((192 << 8) | 168)) return "own" + ((b >>> 8) & 255);
        return "own_" + dotted(b) + "_" + g.len;
    }

    /** 記録の言葉（「事務所の LAN」のように名前を付けた範囲・名前の無い範囲と wifi は「LAN」）。 */
    public static String label(String h) {
        Range g = range(h);
        return g == null || g.name.isEmpty() ? "LAN" : g.name + "の LAN";   // 記録
    }

    /** 画面の言葉（「a.b.c.x・d.e.f.x」・/24 でない範囲は CIDR・wifi は「この電話と同じ Wi-Fi の網」・字は c_nets_…）。 */
    public static String describe() {
        Rule r = rule;
        if (r.wifi) return Txt.t("c_nets_wifi");
        List<String> p = new ArrayList<>();
        for (Range g : r.ranges) {
            if (g.len == 24) p.add(dotted(g.base).substring(0, dotted(g.base).length() - 1) + "x");
            else p.add(dotted(g.base) + "/" + g.len);
        }
        return p.isEmpty() ? Txt.t("c_nets_none") : Words.join(p);
    }

    private static String dotted(int v) {
        return ((v >>> 24) & 255) + "." + ((v >>> 16) & 255) + "." + ((v >>> 8) & 255) + "." + (v & 255);
    }
}
