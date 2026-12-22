package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 並べ方の表（2026-11-28・設計メモ（非公開） の 2）: res/raw/layouts.json を読み、決まりを確かめる（Android に頼らない＝試験 test/LayoutsTest.java）。
 * 画面は部品（下の P_* の名前）を、表の並びの「どこに（top・body・tabs・bottom・float）・どの順で」に置くだけ＝新しい並びは表に 1 つ足すだけで出る。
 * 決まりを破った並びは使わない（bad に訳を残す・画面は 1 つ目の並びか SAFE に戻る）。表そのものが読めない時は SAFE（全部の部品を上から並べる）だけ。
 */
public final class Layouts {
    private Layouts() { }

    // 部品の名前（表に書く名前）
    public static final String P_PARENT = "parent", P_RECV_SWITCH = "recv_switch", P_LINK_STATE = "link_state", P_HISTORY = "history",
            P_DIAL_ROW = "dial_row", P_NAV = "nav", P_FAB = "fab", P_LINKS = "links", P_DIAL = "dial",
            P_LINE_STATE = "line_state", P_TARGETS = "targets", P_CALLS = "calls";
    public static final List<String> PARTS = Collections.unmodifiableList(Arrays.asList(P_PARENT, P_RECV_SWITCH, P_LINK_STATE, P_HISTORY,
            P_DIAL_ROW, P_NAV, P_FAB, P_LINKS, P_DIAL, P_LINE_STATE, P_TARGETS, P_CALLS));
    /** どの並びにも必ず出す部品（並びを替えても物が消えない）。かける入口は DIAL_DOORS のどれか 1 つ。 */
    public static final List<String> MUST = Collections.unmodifiableList(Arrays.asList(P_PARENT, P_RECV_SWITCH, P_LINK_STATE, P_HISTORY,
            P_LINE_STATE, P_TARGETS, P_CALLS));
    public static final List<String> DIAL_DOORS = Collections.unmodifiableList(Arrays.asList(P_DIAL_ROW, P_FAB, P_NAV));
    /** 下の帯の 3 つの中身（nav の並びの tabs の鍵）。 */
    public static final String T_HISTORY = "history", T_DIAL = "dial", T_LINKS = "links";
    public static final List<String> TABS = Collections.unmodifiableList(Arrays.asList(T_HISTORY, T_DIAL, T_LINKS));

    /** 部品 1 つの置き方。まとまり（group）の時は part が null で、見出しの鍵と中の部品を持つ。 */
    public static final class Item {
        public final String part, group;
        public final List<Item> parts;
        private final Map<String, Object> opts;

        Item(String part, String group, List<Item> parts, Map<String, Object> opts) {
            this.part = part;
            this.group = group;
            this.parts = parts;
            this.opts = opts;
        }

        /** 表の指定（avatar・call など）。無ければ false。 */
        public boolean flag(String k) {
            return Boolean.TRUE.equals(opts.get(k));
        }

        public boolean isGroup() {
            return part == null;
        }
    }

    /** 並び 1 つ。name は字の置き場の鍵（無ければ null＝「並び N」と自動で付ける）。tabs は nav の並びだけ（ほかは null）。 */
    public static final class Layout {
        public final String id, name;
        public final List<Item> top, body, bottom, floating;
        public final Map<String, List<Item>> tabs;

        Layout(String id, String name, List<Item> top, List<Item> body, Map<String, List<Item>> tabs, List<Item> bottom, List<Item> floating) {
            this.id = id;
            this.name = name;
            this.top = top;
            this.body = body;
            this.tabs = tabs;
            this.bottom = bottom;
            this.floating = floating;
        }

        /** この並びにある部品の名前（まとまりの中も・出た順）。 */
        public List<String> parts() {
            List<String> out = new ArrayList<>();
            for (List<Item> l : slots()) collect(l, out);
            return out;
        }

        List<List<Item>> slots() {
            List<List<Item>> out = new ArrayList<>(Arrays.asList(top, body, bottom, floating));
            if (tabs != null) for (String t : TABS) if (tabs.get(t) != null) out.add(tabs.get(t));
            return out;
        }

        public boolean has(String part) {
            return parts().contains(part);
        }
    }

    private static void collect(List<Item> l, List<String> out) {
        for (Item i : l) {
            if (i.isGroup()) collect(i.parts, out);
            else out.add(i.part);
        }
    }

    /** 読んだ表: 使える並び（表の順）と、使わなかった並びの訳（記録へ）。 */
    public static final class Table {
        public final List<Layout> layouts;
        public final List<String> bad;

        Table(List<Layout> layouts, List<String> bad) {
            this.layouts = Collections.unmodifiableList(layouts);
            this.bad = Collections.unmodifiableList(bad);
        }

        /** id の並び（無い・使えない時は 1 つ目）。 */
        public Layout get(String id) {
            for (Layout l : layouts) if (l.id.equals(id)) return l;
            return layouts.get(0);
        }

        /** 表の何番目か（1 から・無ければ 0）。 */
        public int number(Layout l) {
            return layouts.indexOf(l) + 1;
        }
    }

    /** 表そのものが読めない・使える並びが 1 つも無い時の並び（全部の部品を上から・かける入口は行）。 */
    public static final String SAFE_JSON = "{\"layouts\":[{\"id\":\"safe\",\"top\":[\"parent\"],"
            + "\"body\":[\"line_state\",\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"targets\",\"calls\"]}]}";

    /** 表を読む（落ちない）。使える並びが無ければ SAFE だけの表。 */
    public static Table parse(String json) {
        List<Layout> ok = new ArrayList<>();
        List<String> bad = new ArrayList<>();
        try {
            Object root = new Reader(json).all();
            Object ls = root instanceof Map ? ((Map<?, ?>) root).get("layouts") : null;
            if (!(ls instanceof List)) throw new IllegalArgumentException("layouts の並びが無い");   // 記録
            Set<String> ids = new HashSet<>();
            int n = 0;
            for (Object o : (List<?>) ls) {
                n++;
                try {
                    Layout l = layout(o);
                    String why = check(l);
                    if (why == null && !ids.add(l.id)) why = "同じ id が2つ";   // 記録
                    if (why != null) bad.add(n + " 番目（" + l.id + "）: " + why);   // 記録
                    else ok.add(l);
                } catch (IllegalArgumentException e) {
                    bad.add(n + " 番目: " + e.getMessage());   // 記録
                }
            }
        } catch (IllegalArgumentException e) {
            bad.add("表を読めない: " + e.getMessage());   // 記録
        }
        if (ok.isEmpty()) {
            Layout safe = layout(((List<?>) ((Map<?, ?>) new Reader(SAFE_JSON).all()).get("layouts")).get(0));
            ok.add(safe);
        }
        return new Table(ok, bad);
    }

    private static Layout layout(Object o) {
        if (!(o instanceof Map)) throw new IllegalArgumentException("並びが {…} でない");   // 記録
        Map<?, ?> m = (Map<?, ?>) o;
        for (Object k : m.keySet()) {
            if (!Arrays.asList("id", "name", "top", "body", "tabs", "bottom", "float").contains(k)) {
                throw new IllegalArgumentException("知らない欄 " + k);   // 記録
            }
        }
        Object id = m.get("id");
        if (!(id instanceof String) || !((String) id).matches("[a-z0-9_]{1,24}")) throw new IllegalArgumentException("id が無い・形が違う");   // 記録
        Object name = m.get("name");
        if (name != null && !(name instanceof String && ((String) name).matches("[a-z][a-z0-9_]*"))) {
            throw new IllegalArgumentException("name の鍵の形が違う");   // 記録
        }
        Map<String, List<Item>> tabs = null;
        if (m.get("tabs") != null) {
            if (!(m.get("tabs") instanceof Map)) throw new IllegalArgumentException("tabs が {…} でない");   // 記録
            tabs = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("tabs")).entrySet()) tabs.put(String.valueOf(e.getKey()), items(e.getValue(), true));
        }
        return new Layout((String) id, (String) name, items(m.get("top"), false), items(m.get("body"), true), tabs,
                items(m.get("bottom"), false), items(m.get("float"), false));
    }

    private static List<Item> items(Object o, boolean groups) {
        List<Item> out = new ArrayList<>();
        if (o == null) return out;
        if (!(o instanceof List)) throw new IllegalArgumentException("部品の並びが […] でない");   // 記録
        for (Object x : (List<?>) o) out.add(item(x, groups));
        return out;
    }

    private static Item item(Object x, boolean groups) {
        if (x instanceof String) return new Item((String) x, null, null, Collections.<String, Object>emptyMap());
        if (!(x instanceof Map)) throw new IllegalArgumentException("部品が名前か {…} でない");   // 記録
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) x).entrySet()) m.put(String.valueOf(e.getKey()), e.getValue());
        if (m.containsKey("group")) {
            if (!groups) throw new IllegalArgumentException("まとまりは body と tabs の中だけ");   // 記録
            Object g = m.get("group");
            if (!(g instanceof String) || !((String) g).matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("group の鍵の形が違う");   // 記録
            List<Item> in = items(m.get("parts"), false);   // 入れ子は禁じる（中は部品だけ）
            if (in.isEmpty()) throw new IllegalArgumentException("中の部品が無いまとまり");   // 記録
            return new Item(null, (String) g, in, Collections.<String, Object>emptyMap());
        }
        Object p = m.get("part");
        if (!(p instanceof String)) throw new IllegalArgumentException("part が無い");   // 記録
        m.remove("part");
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!(e.getValue() instanceof Boolean)) throw new IllegalArgumentException("部品の指定は true か false だけ: " + e.getKey());   // 記録
        }
        return new Item((String) p, null, null, m);
    }

    /** 並びの決まり（PLAN の 2）。守っていれば null・破っていれば訳（記録へ）。 */
    public static String check(Layout l) {
        List<String> all = l.parts();
        Set<String> seen = new HashSet<>();
        for (String p : all) {
            if (!PARTS.contains(p)) return "知らない部品 " + p;   // 記録
            if (!seen.add(p)) return "同じ部品が2回 " + p;   // 記録
        }
        // 2026-12-18（つむぎの画面刷新・計画 7.1）: bottom に置けるのは操作バー（recv_switch）と nav だけ・recv_switch が先（操作バーが下の帯の上）
        boolean sawNav = false;
        for (Item i : l.bottom) {
            if (!P_NAV.equals(i.part) && !P_RECV_SWITCH.equals(i.part)) return "bottom に置けるのは recv_switch と nav だけ";   // 記録
            if (P_NAV.equals(i.part)) sawNav = true;
            else if (sawNav) return "bottom は recv_switch が先（nav の上に置く）";   // 記録
        }
        for (Item i : l.floating) if (!P_FAB.equals(i.part)) return "float に置けるのは fab だけ";   // 記録
        // nav・fab・dial は決まった所だけ（top・body と、tabs の history・links にも置けない・監査 1 巡目）
        List<List<Item>> inner = new java.util.ArrayList<>(Arrays.asList(l.top, l.body));
        if (l.tabs != null) for (String t : Arrays.asList(T_HISTORY, T_LINKS)) if (l.tabs.get(t) != null) inner.add(l.tabs.get(t));
        for (List<Item> s : inner) {
            for (String p : names(s)) if (p.equals(P_NAV) || p.equals(P_FAB) || p.equals(P_DIAL)) return p + " は top・body・tabs の history と links に置けない";   // 記録
        }
        boolean nav = sawNav;
        if (nav != (l.tabs != null)) return "tabs と nav は組で使う";   // 記録
        if (l.tabs != null) {
            if (!l.tabs.keySet().equals(new HashSet<>(TABS))) return "tabs の鍵は history・dial・links の 3 つちょうど";   // 記録
            if (!l.body.isEmpty()) return "tabs と body は一緒に使わない";   // 記録
            List<Item> d = l.tabs.get(T_DIAL);
            if (d.size() != 1 || d.get(0).isGroup() || !P_DIAL.equals(d.get(0).part)) return "tabs.dial は dial だけ（まとまりにしない）";   // 記録
        } else if (all.contains(P_DIAL)) {
            return "dial は tabs.dial の中だけ";   // 記録
        }
        for (String p : MUST) if (!all.contains(p)) return "必ず出す部品が無い " + p;   // 記録
        boolean door = false;
        for (String p : DIAL_DOORS) door |= all.contains(p);
        if (!door) return "かける入口（dial_row・fab・nav）が無い";   // 記録
        if (l.top.isEmpty() || !P_PARENT.equals(l.top.get(0).part)) return "親機の札（parent）は top の一番上";   // 記録
        return null;
    }

    private static List<String> names(List<Item> l) {
        List<String> out = new ArrayList<>();
        if (l != null) collect(l, out);
        return out;
    }

    /** 並びの名前: 鍵の字があればそれ・無ければ「並び N」（N＝表の何番目）。has＝その鍵の字があるか（アプリは Resources で見る）。 */
    public static String title(Table t, Layout l, java.util.function.Predicate<String> has) {
        if (l.name != null && has.test(l.name)) return Txt.t(l.name);
        return Txt.f("lay_auto_name", t.number(l));
    }

    // ---- 小さな JSON の読み手（入れ子の {…} と […]・字・true/false・数）。表は apk の中の物だけ＝大きさは 64KB まで

    static final class Reader {
        private final String s;
        private int p;

        Reader(String s) {
            if (s == null || s.length() > 65536) throw new IllegalArgumentException("表が大きすぎる");   // 記録
            this.s = s;
        }

        Object all() {
            Object v = value(0);
            ws();
            if (p != s.length()) throw new IllegalArgumentException("後ろに余り");   // 記録
            return v;
        }

        private void ws() {
            while (p < s.length() && " \t\r\n".indexOf(s.charAt(p)) >= 0) p++;
        }

        private char peek() {
            if (p >= s.length()) throw new IllegalArgumentException("途中で終わり");   // 記録
            return s.charAt(p);
        }

        private Object value(int depth) {
            if (depth > 16) throw new IllegalArgumentException("入れ子が深すぎる");   // 記録
            ws();
            char c = peek();
            if (c == '{') {
                p++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (peek() == '}') { p++; return m; }
                while (true) {
                    ws();
                    String k = str();
                    ws();
                    if (peek() != ':') throw new IllegalArgumentException(": が無い");   // 記録
                    p++;
                    if (m.put(k, value(depth + 1)) != null) throw new IllegalArgumentException("同じ鍵が2つ " + k);   // 記録
                    ws();
                    char d = peek();
                    p++;
                    if (d == '}') return m;
                    if (d != ',') throw new IllegalArgumentException("区切り");   // 記録
                }
            }
            if (c == '[') {
                p++;
                List<Object> l = new ArrayList<>();
                ws();
                if (peek() == ']') { p++; return l; }
                while (true) {
                    l.add(value(depth + 1));
                    ws();
                    char d = peek();
                    p++;
                    if (d == ']') return l;
                    if (d != ',') throw new IllegalArgumentException("区切り");   // 記録
                }
            }
            if (c == '"') return str();
            if (s.startsWith("true", p)) { p += 4; return Boolean.TRUE; }
            if (s.startsWith("false", p)) { p += 5; return Boolean.FALSE; }
            int a = p;
            if (c == '-') p++;
            while (p < s.length() && Character.isDigit(s.charAt(p))) p++;
            String n = s.substring(a, p);
            if (n.isEmpty() || n.equals("-") || n.length() > 12) throw new IllegalArgumentException("値");   // 記録
            return Long.parseLong(n);
        }

        private String str() {
            if (peek() != '"') throw new IllegalArgumentException("\" が無い");   // 記録
            p++;
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = peek();
                p++;
                if (c == '"') return b.toString();
                if (c == '\\') {
                    char e = peek();
                    p++;
                    if (e == '"' || e == '\\' || e == '/') b.append(e);
                    else if (e == 'n') b.append('\n');
                    else throw new IllegalArgumentException("使えない逃がし");   // 記録
                } else {
                    b.append(c);
                }
            }
        }
    }
}
