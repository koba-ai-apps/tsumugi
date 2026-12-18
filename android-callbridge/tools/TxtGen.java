import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 画面の字の置き場（res/values-ja/strings.xml＝日本語・res/values/strings.xml＝英語）を読み、
 * 核（core/Txt）が Resources の無い所（Shizuku の係・試験・初期化の前）で引く表の Java を書き出す（2026-11-28・設計メモ（非公開） の 4）。
 * 字の書き方は aapt2 と同じに読める形だけに限る（逃がしは \' \" \n \\ だけ・頭が @ ? でない・頭と終わりに空白なし・半角の空白を2つ続けない・
 * 差し込みが2つ以上なら %1$s の形・差し込みの無い字に % を書かない）。破った字・日本語と英語で鍵や差し込みが合わない時は止める（終了 1）。
 *   java tools/TxtGen.java <res の置き場> <gen の置き場> [--en]
 * 書く物: <gen>/io/github/kobaaiapps/tsumugi/core/TxtJa.java（--en の時は TxtEn.java も＝試験だけで使う）。JDK だけで動く（Android は要らない）。
 */
public final class TxtGen {
    private TxtGen() { }

    static final Pattern SPEC = Pattern.compile("%(?:(\\d+)\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?([a-zA-Z%])");
    static final Pattern JP = Pattern.compile("[\\u3000-\\u30ff\\u3400-\\u9fff\\uff01-\\uff9f]");   // I18nCheck と同じ（全角の空白と記号・半角カナも）
    static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*");

    static final List<String> errs = new ArrayList<>();

    public static void main(String[] a) throws Exception {
        if (a.length < 2) {
            System.err.println("使い方: java tools/TxtGen.java <res の置き場> <gen の置き場> [--en]");
            System.exit(2);
        }
        File res = new File(a[0]);
        boolean en = a.length > 2 && a[2].equals("--en");
        Map<String, String> ja = readAll(new File(res, "values-ja"));
        Map<String, String> def = readAll(new File(res, "values"));
        // 日本語と英語（何も付かない置き場）の鍵と差し込みが同じか
        for (String k : ja.keySet()) {
            if (!def.containsKey(k)) err("英語（values）に無い鍵: " + k);
            else if (!specs(ja.get(k)).equals(specs(def.get(k)))) err("差し込みが合わない: " + k + "（日本語 " + specs(ja.get(k)) + "・英語 " + specs(def.get(k)) + "）");
        }
        for (String k : def.keySet()) if (!ja.containsKey(k)) err("日本語（values-ja）に無い鍵: " + k);
        for (Map.Entry<String, String> e : def.entrySet()) {
            // 鍵が _endonym で終わる字（言語の名前「日本語」）はその言語の字のまま＝除く
            if (!e.getKey().endsWith("_endonym") && JP.matcher(e.getValue()).find()) err("英語に日本語の字: " + e.getKey() + " = " + e.getValue());
        }
        if (!errs.isEmpty()) {
            for (String s : errs) System.err.println("TxtGen: " + s);
            System.exit(1);
        }
        File dir = new File(a[1], "io/github/kobaaiapps/tsumugi/core");
        dir.mkdirs();
        write(new File(dir, "TxtJa.java"), "TxtJa", "日本語（res/values-ja/strings.xml）", ja);
        if (en) write(new File(dir, "TxtEn.java"), "TxtEn", "英語（res/values/strings.xml・試験だけで使う）", def);
        System.out.println("   （画面の字: " + ja.size() + " 個・日本語と英語の鍵と差し込みが同じ）");
    }

    static void err(String s) {
        errs.add(s);
    }

    /** 置き場の strings*.xml を全部読む（作っている間は分けて書いてよい・同じ鍵が2つあれば止める）。brand.xml など別のファイルは読まない。 */
    static Map<String, String> readAll(File dir) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        File[] fs = dir.listFiles((d, n) -> n.startsWith("strings") && n.endsWith(".xml"));
        if (fs == null || fs.length == 0) {
            err("無い: " + dir + "/strings.xml");
            return out;
        }
        java.util.Arrays.sort(fs);
        for (File f : fs) {
            for (Map.Entry<String, String> e : read(f).entrySet()) {
                if (out.containsKey(e.getKey())) err(dir.getName() + ": 同じ鍵が2つのファイルに: " + e.getKey());
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** strings.xml の string を読み、aapt2 と同じに逃がしを解く。 */
    static Map<String, String> read(File f) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        if (!f.isFile()) {
            err("無い: " + f);
            return out;
        }
        DocumentBuilderFactory fac = DocumentBuilderFactory.newInstance();
        fac.setExpandEntityReferences(false);
        fac.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document d = fac.newDocumentBuilder().parse(f);
        NodeList ns = d.getDocumentElement().getChildNodes();
        for (int i = 0; i < ns.getLength(); i++) {
            Node n = ns.item(i);
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            Element e = (Element) n;
            String where = f.getParentFile().getName() + "/" + f.getName();
            if (!e.getTagName().equals("string")) {
                err(where + ": string 以外の要素は使わない（" + e.getTagName() + "）");
                continue;
            }
            String k = e.getAttribute("name");
            if (!KEY.matcher(k).matches()) err(where + ": 鍵の形が違う（英小文字・数字・_ だけ）: " + k);
            if (out.containsKey(k)) err(where + ": 同じ鍵が2つ: " + k);
            for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                if (c.getNodeType() == Node.ELEMENT_NODE) err(where + ": " + k + " の中に要素（<b> など）は使わない");
            }
            String raw = e.getTextContent();
            out.put(k, unescape(where, k, raw));
        }
        return out;
    }

    /** 書き方の決まりを確かめて、逃がしを解いた字を返す。 */
    static String unescape(String where, String k, String raw) {
        String at = where + ": " + k + ": ";
        if (raw.isEmpty()) err(at + "空の字");
        if (raw.startsWith("@") || raw.startsWith("?")) err(at + "頭が @ か ?（aapt2 が参照と読む）");
        if (!raw.equals(raw.trim())) err(at + "頭か終わりに空白");
        if (raw.contains("  ")) err(at + "半角の空白が2つ続く（aapt2 が1つに詰める）");
        if (raw.contains("\n") || raw.contains("\t") || raw.contains("\r")) err(at + "生の改行・タブ（\\n と書く）");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\') {
                char x = i + 1 < raw.length() ? raw.charAt(i + 1) : 0;
                if (x == '\'' || x == '"' || x == '\\') b.append(x);
                else if (x == 'n') b.append('\n');
                else err(at + "使えない逃がし \\" + x);
                i++;
            } else if (c == '\'' || c == '"') {
                err(at + "逃がしていない " + c + "（\\" + c + " と書く）");
                b.append(c);
            } else {
                b.append(c);
            }
        }
        String s = b.toString();
        // 差し込み: 2つ以上なら全部 %1$s の形・差し込みの無い字に % を書かない
        List<String> sp = new ArrayList<>();
        int plain = 0;
        Matcher m = SPEC.matcher(s);
        while (m.find()) {
            if (m.group(2).equals("%")) continue;
            sp.add(m.group(0));
            if (m.group(1) == null) plain++;
            if ("sdfxXc".indexOf(m.group(2).charAt(0)) < 0) err(at + "使えない差し込み " + m.group(0));
        }
        if (sp.size() >= 2 && plain > 0) err(at + "差し込みが2つ以上なら %1$s の形");
        // 番号は 1 から飛ばずに並ぶ（%1$s %3$s の様に飛ぶと、渡す数を数え違える・監査 1 巡目）
        java.util.TreeSet<Integer> idx = new java.util.TreeSet<>();
        int seq = 0;
        for (String x : sp) {
            seq++;
            Matcher mi = SPEC.matcher(x);
            if (mi.find()) idx.add(mi.group(1) != null ? Integer.parseInt(mi.group(1)) : seq);
        }
        if (!idx.isEmpty() && (idx.first() != 1 || idx.last() != idx.size())) err(at + "差し込みの番号が 1 から飛ばずに並んでいない " + idx);
        if (sp.isEmpty() && s.contains("%")) err(at + "差し込みの無い字に % を書かない");
        String rest = SPEC.matcher(s).replaceAll("");
        if (rest.contains("%")) err(at + "形の違う %（地の % は %% と書く）");
        return s;
    }

    /** 差し込みの印（番号と型）の組。番号の無い物は出た順に 1・2… と数える。 */
    static TreeSet<String> specs(String s) {
        TreeSet<String> out = new TreeSet<>();
        Matcher m = SPEC.matcher(s);
        int n = 0;
        while (m.find()) {
            if (m.group(2).equals("%")) continue;
            n++;
            out.add((m.group(1) != null ? m.group(1) : String.valueOf(n)) + m.group(2));
        }
        return out;
    }

    static void write(File f, String cls, String what, Map<String, String> m) throws IOException {
        StringBuilder b = new StringBuilder();
        b.append("package io.github.kobaaiapps.tsumugi.core;\n\n");
        b.append("/** tools/TxtGen.java が書く（手で直さない）: 画面の字の").append(what).append("。core/Txt が Resources の無い所で引く。 */\n");
        b.append("public final class ").append(cls).append(" {\n    private ").append(cls).append("() { }\n\n");
        b.append("    private static final java.util.Map<String, String> M = new java.util.HashMap<>(").append(m.size() * 2).append(");\n\n");
        // 1 つの static の塊は 64KB まで＝ 400 個ずつの塊に分ける
        int i = 0, part = 0;
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (i % 400 == 0) {
                if (i > 0) b.append("    }\n\n");
                b.append("    private static void put").append(part++).append("() {\n");
            }
            b.append("        M.put(\"").append(e.getKey()).append("\", \"").append(java(e.getValue())).append("\");\n");
            i++;
        }
        if (i > 0) b.append("    }\n\n");
        b.append("    static {\n");
        for (int p = 0; p < part; p++) b.append("        put").append(p).append("();\n");
        b.append("    }\n\n");
        b.append("    public static String get(String k) {\n        return M.get(k);\n    }\n\n");
        b.append("    public static java.util.Set<String> keys() {\n        return java.util.Collections.unmodifiableSet(M.keySet());\n    }\n}\n");
        Files.write(f.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String java(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '\\') b.append("\\\\");
            else if (c == '"') b.append("\\\"");
            else if (c == '\n') b.append("\\n");
            else if (c < 0x20 || c > 0x7e) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }
}
