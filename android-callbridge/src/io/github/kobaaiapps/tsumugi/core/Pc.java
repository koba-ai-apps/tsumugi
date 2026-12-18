package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 繋ぐ PC の札（電話が覚える物）と、連携の QR の字の読み解き。Android に頼らない。
 * QR の字（PC の窓が出す）: KCB1|n=<PC の名前>|h=<住所,住所>|p=<口>|f=<証明書の指紋 64 桁>|c=<使い捨ての合言葉 32 桁>
 * 中継ごしの受け手（受け手の Android が出す・PROTOCOL-relay.md）: KCB2|n=<受け手の名前>|r=<中継の住所,住所>|p=<中継の口>|f=<指紋>|c=<合言葉>
 *   ＝relay が true の札。hosts・port は中継の住所と口（受け手そのものの住所は持たない）。
 * 住所は許可した LAN と Tailscale だけ（許す網＝Nets・それ以外の住所が1つでも入っていれば QR ごと断る＝外の相手へ繋ぎに行かない）。
 */
public final class Pc {
    public final String name;     // PC の名前（画面に出す）
    public final String[] hosts;  // 住所（LAN → Tailscale の順に試す・並行）。中継ごしなら中継の住所
    public final int port;        // 中継ごしなら中継の口
    public final String fp;       // 証明書（葉）の SHA-256・小文字の 16 進 64 桁＝この PC の印（中継ごしなら受け手の宛先も兼ねる）
    public final String dev;      // PC が付けたこの電話の id（連携が済むまで ""）
    public final String token;    // 端末の札（連携が済むまで ""・画面や記録に出さない）
    public final String code;     // QR の使い捨ての合言葉（連携の時だけ・覚えない）
    public final boolean relay;   // 受け手の Android（中継の住所を持つ）。直に繋ぐ受け手も true のまま（段B・発信の許し・表の言葉はこれで分ける）
    /**
     * 0.5.9 ②（設計メモ（非公開） の 2）: 受け手の Android へ直に繋ぐ（中継を使わない）。dhosts・dport＝受け手が待っている住所と口（覚えていなければ空・0）。
     * direct でなくても dhosts を覚えていれば、中継が offline の時に直へ1回だけ逃げる（2-7）。
     */
    public final boolean direct;
    public final String[] dhosts;
    public final int dport;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.\\- ]{1,32}");
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern HEX32 = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern DEV = Pattern.compile("[0-9a-f]{16}");
    /** 0.5.9: 受け手の Android が直に待つ口の既定（このリポジトリの中で空きを確かめた・18780 PC／18781 PC の窓／18782 中継）。 */
    public static final int DIRECT_PORT = 18783;
    private static final String[] NONE = new String[0];

    public Pc(String name, String[] hosts, int port, String fp, String dev, String token, String code) {
        this(name, hosts, port, fp, dev, token, code, false);
    }

    public Pc(String name, String[] hosts, int port, String fp, String dev, String token, String code, boolean relay) {
        this(name, hosts, port, fp, dev, token, code, relay, false, NONE, 0);
    }

    public Pc(String name, String[] hosts, int port, String fp, String dev, String token, String code, boolean relay,
              boolean direct, String[] dhosts, int dport) {
        this.name = name;
        this.hosts = hosts;
        this.port = port;
        this.fp = fp;
        this.dev = dev;
        this.token = token;
        this.code = code;
        this.relay = relay;
        boolean has = relay && dhosts != null && dhosts.length > 0 && dport >= 1024 && dport <= 65535;
        this.dhosts = has ? dhosts : NONE;
        this.dport = has ? dport : 0;
        this.direct = direct && has;
    }

    public boolean paired() {
        return !dev.isEmpty() && !token.isEmpty();
    }

    public Pc withToken(String dev, String token) {
        return new Pc(name, hosts, port, fp, dev, token, "", relay, direct, dhosts, dport);
    }

    /**
     * 0.5.9: 受け手が名乗りの答え（ok）で言った繋ぎ方と住所に合わせた札（via＝"d"・"r"・""＝言っていない／h＝住所の字・q＝口）。
     * 住所は3つの網・6 個までの決まりを通った物だけ（通らなければ前の住所のまま）。直と言ったのに住所が無ければ替えない。替わらなければ同じ物を返す。
     */
    public Pc withPeer(String via, String h, long q) {
        if (!relay || via == null || via.isEmpty()) return this;
        String[] got = h == null || h.isEmpty() ? null : hostList(h);
        int port = q >= 1024 && q <= 65535 ? (int) q : 0;
        String[] dh = got != null && port > 0 ? got : dhosts;
        int dp = got != null && port > 0 ? port : dport;
        boolean d = via.equals("d");
        if (d && dh.length == 0) return this;
        if (d == direct && java.util.Arrays.equals(dh, dhosts) && dp == dport) return this;
        return new Pc(name, hosts, this.port, fp, dev, token, code, relay, d, dh, dp);
    }

    /** 0.5.9: 直の道の写し（住所と口を直の物に・中継へは D しない）。直の住所を覚えていなければ null。 */
    public Pc asDirect() {
        if (!relay || dhosts.length == 0) return null;
        return new Pc(name, dhosts, dport, fp, dev, token, code, false);
    }

    /** 許す網（許可した LAN と Tailscale＝Nets）の IPv4 だけ。0.5.11 から範囲は組む時の既定（Nets.allowed）。 */
    public static boolean allowedHost(String h) {
        return Nets.allowed(h);
    }

    private static String[] hostList(String s) {
        List<String> out = new ArrayList<>();
        for (String h : s.split(",", -1)) {
            if (!allowedHost(h)) return null;
            if (!out.contains(h)) out.add(h);
        }
        return out.isEmpty() || out.size() > 6 ? null : out.toArray(new String[0]);
    }

    /** QR の字 → 連携前の札。KCB1＝PC（直接）・KCB2＝中継ごしの受け手・KCB3＝直に繋ぐ受け手（0.5.9）。形が違えば null。 */
    public static Pc fromQr(String text) {
        if (text == null || text.length() > 400) return null;
        String[] part = text.trim().split("\\|", -1);
        if (part.length == 8 && part[0].equals("KCB3")) return fromQr3(part);
        if (part.length != 6 || !(part[0].equals("KCB1") || part[0].equals("KCB2"))) return null;
        boolean relay = part[0].equals("KCB2");
        char hostKey = relay ? 'r' : 'h';   // 版1＝PC の住所・版2＝中継の住所（欄の名前で取り違えない）
        String n = null, h = null, p = null, f = null, c = null;
        for (int i = 1; i < part.length; i++) {
            String s = part[i];
            if (s.length() < 3 || s.charAt(1) != '=') return null;
            String v = s.substring(2);
            char k = s.charAt(0);
            if (k == hostKey) {
                h = v;
                continue;
            }
            switch (k) {
                case 'n': n = v; break;
                case 'p': p = v; break;
                case 'f': f = v; break;
                case 'c': c = v; break;
                default: return null;
            }
        }
        if (n == null || h == null || p == null || f == null || c == null) return null;
        if (!NAME.matcher(n).matches() || !HEX64.matcher(f).matches() || !HEX32.matcher(c).matches()) return null;
        String[] hosts = hostList(h);
        int port = port(p);
        if (hosts == null || port < 0) return null;
        return new Pc(n, hosts, port, f, "", "", c, relay);
    }

    /**
     * 0.5.9: KCB3|n=<名前>|h=<受け手の住所,…>|q=<受け手の口>|r=<中継の住所,…>|p=<中継の口>|f=<指紋>|c=<合言葉>（欄の順は問わない・どれも1回だけ）。
     * 住所はどれも3つの網だけ（1つでも外れれば QR ごと断る）。
     */
    private static Pc fromQr3(String[] part) {
        java.util.Map<Character, String> v = new java.util.HashMap<>();
        for (int i = 1; i < part.length; i++) {
            String s = part[i];
            if (s.length() < 3 || s.charAt(1) != '=' || "nhqrpfc".indexOf(s.charAt(0)) < 0 || v.containsKey(s.charAt(0))) return null;
            v.put(s.charAt(0), s.substring(2));
        }
        if (v.size() != 7) return null;
        String n = v.get('n'), f = v.get('f'), c = v.get('c');
        if (!NAME.matcher(n).matches() || !HEX64.matcher(f).matches() || !HEX32.matcher(c).matches()) return null;
        String[] dh = hostList(v.get('h')), rh = hostList(v.get('r'));
        int dp = port(v.get('q')), rp = port(v.get('p'));
        if (dh == null || rh == null || dp < 0 || rp < 0) return null;
        return new Pc(n, rh, rp, f, "", "", c, true, true, dh, dp);
    }

    /** 0.5.9: 直に繋ぐ受け手が出す QR の字（版3）。形が違えば null（出さない）。 */
    public static String directQr(String name, String[] own, int ownPort, String[] relays, int relayPort, String fp, String code) {
        String t = "KCB3|n=" + name + "|h=" + String.join(",", new java.util.LinkedHashSet<>(java.util.Arrays.asList(own))) + "|q=" + ownPort
                + "|r=" + String.join(",", new java.util.LinkedHashSet<>(java.util.Arrays.asList(relays))) + "|p=" + relayPort + "|f=" + fp + "|c=" + code;
        Pc back = fromQr(t);
        return back != null && back.direct ? t : null;
    }

    /** 0.5.9: 住所の字（「,」区切り）が3つの網・6 個までの決まりを通るか（受け手が ok の h に載せる前に見る）。 */
    public static boolean hostsOk(String s) {
        return s != null && hostList(s) != null;
    }

    /** 受け手の Android が出す QR の字（版2・中継の住所の重なりは除いて並びの順に）。形が違えば null（出さない）。 */
    public static String relayQr(String name, String[] relays, int port, String fp, String code) {
        String t = "KCB2|n=" + name + "|r=" + String.join(",", new java.util.LinkedHashSet<>(java.util.Arrays.asList(relays))) + "|p=" + port + "|f=" + fp + "|c=" + code;
        Pc back = fromQr(t);
        return back != null && back.relay ? t : null;
    }

    private static int port(String p) {
        if (!p.matches("[1-9][0-9]{3,4}")) return -1;
        int v = Integer.parseInt(p);
        return v >= 1024 && v <= 65535 ? v : -1;
    }

    /**
     * 覚える形（1行の JSON）。合言葉は入れない。中継ごしの受け手だけ "r":true を足す（h・p は中継の住所と口）
     * ＝0.1 で覚えた PC の行はそのまま読め、PC の行の字も 0.1 と同じ。
     */
    public String save() {
        Map<String, Object> m = Json.obj("n", name, "h", String.join(",", hosts), "p", (long) port, "f", fp, "d", dev, "k", token);
        if (relay) m.put("r", true);
        if (dhosts.length > 0) {   // 0.5.9: 直の住所を覚えている受け手だけ（ほかの行の字は 0.5.8 と同じ）
            m.put("dh", String.join(",", dhosts));
            m.put("dp", (long) dport);
            if (direct) m.put("dd", true);
        }
        return Json.write(m);
    }

    public static Pc load(String line) {
        try {
            Map<String, Object> m = Json.read(line);
            String[] hosts = hostList(Json.str(m, "h"));
            long port = Json.num(m, "p", -1);
            String n = Json.str(m, "n"), f = Json.str(m, "f"), d = Json.str(m, "d"), k = Json.str(m, "k");
            if (hosts == null || port < 1024 || port > 65535 || !NAME.matcher(n).matches() || !HEX64.matcher(f).matches()) return null;
            if (!DEV.matcher(d).matches() || !HEX64.matcher(k).matches()) return null;
            boolean relay = Boolean.TRUE.equals(m.get("r"));
            String dhs = Json.str(m, "dh");
            String[] dh = dhs.isEmpty() ? null : hostList(dhs);   // 形の違う直の住所は覚えていない扱い（札そのものは読む）
            long dp = Json.num(m, "dp", 0);
            if (dh == null || dp < 1024 || dp > 65535) return new Pc(n, hosts, (int) port, f, d, k, "", relay);
            return new Pc(n, hosts, (int) port, f, d, k, "", relay, Boolean.TRUE.equals(m.get("dd")), dh, (int) dp);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static List<Pc> loadAll(String lines) {
        List<Pc> out = new ArrayList<>();
        if (lines == null) return out;
        for (String l : lines.split("\n")) {
            Pc p = l.isEmpty() ? null : load(l);
            if (p != null) out.add(p);
        }
        return out;
    }

    public static String saveAll(List<Pc> pcs) {
        StringBuilder b = new StringBuilder();
        for (Pc p : pcs) b.append(p.save()).append('\n');
        return b.toString();
    }
}
