package io.github.kobaaiapps.tsumugi.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 繋ぎの言葉（PROTOCOL.md）に使う、入れ子の無い小さな JSON の読み書き。Android に頼らない。
 * 値は 文字列・整数（long）・true/false だけ。それ以外（入れ子・配列・小数・null）は読まずに断る＝相手の変な物を通さない。
 */
public final class Json {
    private Json() { }

    public static final int MAX = 4096;

    public static String write(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first) b.append(',');
            first = false;
            quote(b, e.getKey());
            b.append(':');
            Object v = e.getValue();
            if (v instanceof Boolean || v instanceof Long || v instanceof Integer) b.append(v);
            else quote(b, String.valueOf(v));
        }
        return b.append('}').toString();
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    /** 読めなければ IllegalArgumentException。 */
    public static Map<String, Object> read(String s) {
        if (s == null || s.length() > MAX) throw bad("長すぎる");   // 記録
        int[] p = {0};
        Map<String, Object> m = new LinkedHashMap<>();
        ws(s, p);
        need(s, p, '{');
        ws(s, p);
        if (peek(s, p) == '}') {
            p[0]++;
        } else {
            while (true) {
                ws(s, p);
                String k = str(s, p);
                ws(s, p);
                need(s, p, ':');
                ws(s, p);
                m.put(k, value(s, p));
                ws(s, p);
                char c = peek(s, p);
                p[0]++;
                if (c == '}') break;
                if (c != ',') throw bad("区切り");   // 記録
            }
        }
        ws(s, p);
        if (p[0] != s.length()) throw bad("後ろに余り");   // 記録
        return m;
    }

    private static IllegalArgumentException bad(String why) {
        return new IllegalArgumentException("JSON を読めない: " + why);
    }

    private static char peek(String s, int[] p) {
        if (p[0] >= s.length()) throw bad("途中で終わり");   // 記録
        return s.charAt(p[0]);
    }

    private static void ws(String s, int[] p) {
        while (p[0] < s.length() && " \t\r\n".indexOf(s.charAt(p[0])) >= 0) p[0]++;
    }

    private static void need(String s, int[] p, char c) {
        if (peek(s, p) != c) throw bad(c + " が無い");   // 記録
        p[0]++;
    }

    private static Object value(String s, int[] p) {
        char c = peek(s, p);
        if (c == '"') return str(s, p);
        if (s.startsWith("true", p[0])) { p[0] += 4; return Boolean.TRUE; }
        if (s.startsWith("false", p[0])) { p[0] += 5; return Boolean.FALSE; }
        int a = p[0];
        if (c == '-') p[0]++;
        while (p[0] < s.length() && s.charAt(p[0]) >= '0' && s.charAt(p[0]) <= '9') p[0]++;
        String n = s.substring(a, p[0]);
        if (n.isEmpty() || n.equals("-") || n.length() > 18) throw bad("値");   // 記録
        return Long.parseLong(n);
    }

    private static String str(String s, int[] p) {
        need(s, p, '"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = peek(s, p);
            p[0]++;
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            char e = peek(s, p);
            p[0]++;
            switch (e) {
                case '"': case '\\': case '/': b.append(e); break;
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    if (p[0] + 4 > s.length()) throw bad("\\u");
                    try {
                        b.append((char) Integer.parseInt(s.substring(p[0], p[0] + 4), 16));
                    } catch (NumberFormatException x) {
                        throw bad("\\u");
                    }
                    p[0] += 4;
                    break;
                default: throw bad("\\" + e);
            }
        }
    }

    public static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof String ? (String) v : "";
    }

    public static long num(Map<String, Object> m, String k, long def) {
        Object v = m.get(k);
        return v instanceof Long ? (Long) v : def;
    }

    /** 送る物を手早く作る: obj("t","ring","name","…")。 */
    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
