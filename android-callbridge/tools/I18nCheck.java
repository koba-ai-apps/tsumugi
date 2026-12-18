import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 画面の字の見張り（2026-11-28・設計メモ（非公開） の 4 の「見張り」）。JDK だけ。test.sh が流す。
 *   java tools/I18nCheck.java <android-callbridge の置き場>
 * 1. src/ の文字列・文字に日本語の字（かな・漢字・全角の記号と空白・半角カナ）が直に無い。\\u の逃がしも解いて見る。除く: 記録の呼び出しの中（LOGS）・
 *    例外を作る所（new …Exception( / new …Error(＝記録にだけ行く）・行の終わりの注釈に「// 記録」か「// 印」・
 *    shell/（Shizuku の係・別のプロセス）は記録の字が大半＝全部は見ず、画面に出る所だけ見る: 通知を出す呼び出し（note・host.note・cantCut・ShellEnv.run）の中に
 *    日本語が直に無い（字は res の v_ の鍵＝Txt.f／Txt.t で引く・2026-12-18）。
 *    AndroidManifest.xml の android:label・android:description の値も見る（注釈と property は見ない）。
 * 2. Activity の外で getString(R.string.…) を使わない（12 以下のアプリの中の言語が付いてこない＝Lang.res(c).getString か Txt で引く）。
 * 3. コード・manifest・res/raw/layouts.json の鍵が字の置き場（res/values-ja）に全部ある・どこからも使わない鍵が無い・
 *    差し込みの数が渡す数と合う（Txt.t/ja・getString(id)・s(id)＝0／Txt.f/jaf・getString(id, …)・s(id, …)＝一番大きい番号ちょうど）。
 * 見つけたら全部書いて終了 1。
 */
public final class I18nCheck {
    private I18nCheck() { }

    /** かな・カタカナ・漢字・CJK の記号と全角の空白（U+3000〜）・全角の英数と記号・半角カナ。 */
    static final Pattern JP = Pattern.compile("[\\u3000-\\u30ff\\u3400-\\u9fff\\uff01-\\uff9f]");
    static final Pattern SPEC = Pattern.compile("%(?:(\\d+)\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?([a-zA-Z%])");
    /** 記録の呼び出し（この中の字は日本語のまま＝記録は私たちが読む）。 */
    static final Set<String> LOGS = new HashSet<>(Arrays.asList(
            "log", "host.log", "log.log", "RecvLog.add", "Recv.log", "Log.add", "Log.i", "Log.w", "Log.e", "Log.d", "Log.v",
            "work", "host.work", "BridgeService.this.log", "vnote", "Txt.ja", "Txt.jaf"));
    /** shell/ の中で、渡した字が画面（通知）に出る呼び出し。 */
    static final Set<String> SHOWS = new HashSet<>(Arrays.asList("note", "host.note", "cantCut", "ShellEnv.run"));
    static final List<String> errs = new ArrayList<>();

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        Map<String, Integer> keys = keys(new File(root, "res/values-ja"));   // 鍵 → 差し込みの一番大きい番号（無ければ 0）
        Set<String> used = new HashSet<>();
        List<File> java = new ArrayList<>();
        walk(new File(root, "src"), java);
        for (File f : java) {
            String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
            String src = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            scanLiterals(rel, src, rel.contains("/shell/"));   // 包みの名前に依らない（公開用の写しは …/tsumugi/shell/）
            scanGetString(rel, src);
            scanKeys(rel, src, keys, used);
        }
        // manifest: label と description の値だけ（" と ' のどちらでも・= の前後の空白も）
        String man = new String(Files.readAllBytes(new File(root, "AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        String noComments = man.replaceAll("(?s)<!--.*?-->", "");
        Matcher m = Pattern.compile("android:(label|description)\\s*=\\s*([\"'])(.*?)\\2", Pattern.DOTALL).matcher(noComments);
        while (m.find()) if (JP.matcher(m.group(3)).find()) err("AndroidManifest.xml: 日本語の字が直に（@string にする）: " + m.group(3));
        Matcher ms = Pattern.compile("@string/([a-z0-9_]+)").matcher(noComments);
        while (ms.find()) useKey("AndroidManifest.xml", ms.group(1), keys, used);
        // 並べ方の表の名前・まとまりの見出しの鍵
        File lay = new File(root, "res/raw/layouts.json");
        if (lay.isFile()) {
            String j = new String(Files.readAllBytes(lay.toPath()), StandardCharsets.UTF_8);
            Matcher mj = Pattern.compile("\"(name|group)\"\\s*:\\s*\"([a-z0-9_]+)\"").matcher(j);
            while (mj.find()) {
                if (!keys.containsKey(mj.group(2))) err("res/raw/layouts.json: 字の置き場に無い鍵: " + mj.group(2));
                used.add(mj.group(2));
            }
        }
        for (String k : new TreeSet<>(keys.keySet())) {
            if (k.equals("app_name")) continue;
            if (!used.contains(k)) err("どこからも使わない鍵: " + k);
        }
        if (!errs.isEmpty()) {
            for (String s : errs) System.err.println("I18nCheck: " + s);
            System.err.println("I18nCheck: " + errs.size() + " 件");
            System.exit(1);
        }
        System.out.println("ok   画面の字の見張り: Java " + java.size() + " ファイル・鍵 " + keys.size() + " 個（日本語の直書き・鍵の抜けと余り・引き方と差し込みの数）");
    }

    static void err(String s) {
        errs.add(s);
    }

    static void walk(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        Arrays.sort(fs);
        for (File f : fs) {
            if (f.isDirectory()) walk(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
            else if (f.getName().endsWith(".kt")) err(f + ": Kotlin のファイルは見張っていない（Java で書く）");
        }
    }

    /** values-ja の strings*.xml の鍵と、差し込みの一番大きい番号（番号の無い物は出た順に数える）。 */
    static Map<String, Integer> keys(File dir) throws Exception {
        Map<String, Integer> out = new HashMap<>();
        File[] fs = dir.listFiles((d, n) -> n.startsWith("strings") && n.endsWith(".xml"));
        if (fs == null) return out;
        for (File f : fs) {
            DocumentBuilderFactory fac = DocumentBuilderFactory.newInstance();
            fac.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            NodeList ns = fac.newDocumentBuilder().parse(f).getDocumentElement().getChildNodes();
            for (int i = 0; i < ns.getLength(); i++) {
                Node n = ns.item(i);
                if (n.getNodeType() != Node.ELEMENT_NODE) continue;
                Element e = (Element) n;
                int max = 0, seq = 0;
                Matcher m = SPEC.matcher(e.getTextContent());
                while (m.find()) {
                    if (m.group(2).equals("%")) continue;
                    seq++;
                    max = Math.max(max, m.group(1) != null ? Integer.parseInt(m.group(1)) : seq);
                }
                out.put(e.getAttribute("name"), max);
            }
        }
        return out;
    }

    // ---- 1. 日本語の直書き

    /** 字句の粗い読み手（注釈を飛ばし、文字列・文字と呼び出しの名前を拾う）。呼び出しの名前は「new 名前」の形も覚える。 */
    static void scanLiterals(String rel, String src, boolean shell) {
        String[] lines = src.split("\n", -1);
        List<String> stack = new ArrayList<>();
        String p1 = "", p2 = "", p3 = "";   // 直前の3つの字句（呼び出しの名前を作る）
        boolean newPending = false;   // new の後で、まだ ( が来ていない（new java.net.X( の様に名前に . が入っても new と分かる）
        int i = 0, n = src.length(), line = 1;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (c == ' ' || c == '\t' || c == '\r') { i++; continue; }
            if (src.startsWith("//", i)) { int j = src.indexOf('\n', i); i = j < 0 ? n : j; continue; }
            if (src.startsWith("/*", i)) {
                int j = src.indexOf("*/", i + 2);
                for (int k = i; k < j; k++) if (src.charAt(k) == '\n') line++;
                i = j + 2;
                continue;
            }
            if (c == '"' || c == '\'') {
                int start = line;
                int j = i + 1;
                while (src.charAt(j) != c) {
                    if (src.charAt(j) == '\n') line++;
                    j += src.charAt(j) == '\\' ? 2 : 1;
                }
                String lit = unescape(src.substring(i + 1, j));
                if (JP.matcher(lit).find() && (shell ? shows(stack) : !allowed(stack, lines[start - 1]))) {
                    err(rel + ":" + start + ": 日本語の字が直に（字の置き場へ・記録なら記録の呼び出しか「// 記録」・印なら「// 印」）: "
                            + (c == '"' ? "\"" : "'") + cut(lit) + (c == '"' ? "\"" : "'"));
                }
                p3 = p2; p2 = p1; p1 = String.valueOf(c);
                i = j + 1;
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(src.charAt(j))) j++;
                p3 = p2; p2 = p1; p1 = src.substring(i, j);
                if (p1.equals("new")) newPending = true;
                i = j;
                continue;
            }
            if (c != '.' && c != '(') newPending = false;
            if (c == '(') {
                String name = "";
                if (isId(p1)) {
                    if (newPending) name = "new " + p1;
                    else if (p2.equals(".") && isId(p3)) name = p3 + "." + p1;
                    else name = p1;
                }
                newPending = false;
                stack.add(name);
            } else if (c == ')') {
                if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            } else if (c == ';' || c == '{' || c == '}') {
                stack.clear();
            }
            p3 = p2; p2 = p1; p1 = String.valueOf(c);
            i++;
        }
    }

    /** Java の逃がしを解く（\\uXXXX・\\n など）。日本語を逃がしで書いても見つける。 */
    static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char x = s.charAt(i + 1);
                if (x == 'u') {
                    int k = i + 1;
                    while (k < s.length() && s.charAt(k) == 'u') k++;
                    if (k + 4 <= s.length()) {
                        try {
                            b.append((char) Integer.parseInt(s.substring(k, k + 4), 16));
                            i = k + 3;
                            continue;
                        } catch (NumberFormatException ignored) {
                            // 形の違う逃がしはそのまま
                        }
                    }
                }
                b.append(x);
                i++;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    static boolean isId(String s) {
        return !s.isEmpty() && Character.isJavaIdentifierStart(s.charAt(0));
    }

    /** shell/ で画面に出る呼び出し（通知）の中か。 */
    static boolean shows(List<String> stack) {
        for (String s : stack) if (SHOWS.contains(s)) return true;
        return false;
    }

    /** 印は行の終わりの注釈の中だけ（文字列の中の「// 記録」では許さない）。記録の呼び出し・例外を作る所の中も許す。 */
    static boolean allowed(List<String> stack, String lineText) {
        int q = lineText.lastIndexOf('"');
        for (String mark : new String[]{"// 記録", "// 印"}) {
            int at = lineText.lastIndexOf(mark);
            if (at > q) return true;
        }
        for (String s : stack) {
            if (LOGS.contains(s)) return true;
            if (s.startsWith("new ") && (s.endsWith("Exception") || s.endsWith("Error"))) return true;   // 例外を作る所の訳＝記録にだけ行く
        }
        return false;
    }

    static String cut(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    // ---- 2. Activity の外の getString

    static void scanGetString(String rel, String src) {
        String name = rel.substring(rel.lastIndexOf('/') + 1);
        if (name.endsWith("Activity.java") || name.equals("Home.java")) return;   // Activity は attachBaseContext で言語を包んである
        Matcher m = Pattern.compile("getString\\(\\s*R\\.string\\.").matcher(src);
        while (m.find()) {
            String before = src.substring(Math.max(0, m.start() - 60), m.start());
            if (!before.contains("Lang.res(")) err(rel + ":" + lineOf(src, m.start()) + ": Activity の外で getString(R.string.…)（Lang.res(c).getString か Txt で引く）");
        }
    }

    static int lineOf(String s, int at) {
        int l = 1;
        for (int i = 0; i < at; i++) if (s.charAt(i) == '\n') l++;
        return l;
    }

    // ---- 3. 鍵と差し込みの数

    /** getString( と s( の頭（s は MainActivity の字を引く小物）。 */
    static final Pattern GET = Pattern.compile("(?:\\bgetString|\\bs)\\(\\s*R\\.string\\.([a-z0-9_]+)");
    static final Pattern R_STR = Pattern.compile("R\\.string\\.([a-z0-9_]+)");
    static final Pattern TXT = Pattern.compile("Txt\\.(t|ja|f|jaf|n)\\(\\s*\"([a-z0-9_]+)\"");
    static final Pattern QUOTED_KEY = Pattern.compile("\"([a-z][a-z0-9_]*)\"");

    static void scanKeys(String rel, String src, Map<String, Integer> keys, Set<String> used) {
        String code = stripComments(src);
        Matcher m = R_STR.matcher(code);
        while (m.find()) useKey(rel, m.group(1), keys, used);
        // getString(R.string.k …) と s(R.string.k …): 渡す数＝差し込みの一番大きい番号
        Matcher g = GET.matcher(code);
        while (g.find()) {
            String k = g.group(1);
            if (!keys.containsKey(k)) continue;
            int args = argsAfter(code, g.end());
            if (args < 0) continue;
            if (args != keys.get(k)) err(rel + ":" + lineOf(code, g.start()) + ": " + k + " は差し込みが " + keys.get(k) + " つ・渡しているのは " + args + " つ");
        }
        Matcher t = TXT.matcher(code);
        while (t.find()) {
            String how = t.group(1), k = t.group(2);
            int args = argsAfter(code, t.end());
            if (how.equals("n")) {
                for (String suf : new String[]{"_one", "_other"}) {
                    String kk = k + suf;
                    useKey(rel, kk, keys, used);
                    if (!keys.containsKey(kk) || args < 0) continue;
                    int give = args <= 1 ? 1 : args - 1;   // 数だけ＝数を差し込む・数の後に並べた時はそれを差し込む
                    if (give != keys.get(kk)) err(rel + ":" + lineOf(code, t.start()) + ": " + kk + " は差し込みが " + keys.get(kk) + " つ・渡しているのは " + give + " つ");
                }
                continue;
            }
            useKey(rel, k, keys, used);
            if (!keys.containsKey(k) || args < 0) continue;
            if (args != keys.get(k)) err(rel + ":" + lineOf(code, t.start()) + ": " + k + " は差し込みが " + keys.get(k) + " つ・Txt." + how + " で渡しているのは " + args + " つ");
        }
        // 表の中に鍵を書いて後で引く形（switch の戻り値など）も「使う」に数える
        Matcher q = QUOTED_KEY.matcher(code);
        while (q.find()) if (keys.containsKey(q.group(1))) used.add(q.group(1));
    }

    /** 鍵の後ろから閉じ括弧までの、一番上の段のカンマの数（＝後ろに渡す値の数）。読めなければ -1。 */
    static int argsAfter(String code, int at) {
        int depth = 0, commas = 0;
        for (int i = at; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < code.length() && code.charAt(j) != c) j += code.charAt(j) == '\\' ? 2 : 1;
                i = j;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) return commas;
                depth--;
            } else if (c == ',' && depth == 0) commas++;
            else if (c == ';' && depth == 0) return -1;
        }
        return -1;
    }

    /** 注釈を消す（文字列の中の // は残す）。 */
    static String stripComments(String s) {
        StringBuilder b = new StringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < n && s.charAt(j) != c) j += s.charAt(j) == '\\' ? 2 : 1;
                b.append(s, i, Math.min(n, j + 1));
                i = j + 1;
            } else if (s.startsWith("//", i)) {
                int j = s.indexOf('\n', i);
                i = j < 0 ? n : j;
            } else if (s.startsWith("/*", i)) {
                int j = s.indexOf("*/", i + 2);
                for (int k = i; k < j; k++) if (s.charAt(k) == '\n') b.append('\n');
                i = j + 2;
            } else {
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }

    static void useKey(String rel, String k, Map<String, Integer> keys, Set<String> used) {
        used.add(k);
        if (!keys.containsKey(k) && !k.equals("app_name")) err(rel + ": 字の置き場に無い鍵: " + k);
    }
}
