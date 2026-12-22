import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

import io.github.kobaaiapps.tsumugi.core.Layouts;
import io.github.kobaaiapps.tsumugi.core.Txt;

/**
 * 並べ方の表の試験（2026-11-28・設計メモ（非公開） の 2・6）: 本物の res/raw/layouts.json の 3 つの並びが決まりを通る・親機の札が一番上・
 * 必ず出す部品がどの並びにもある・壊れた並びを断る・4 つ目を表に足すだけで出る（名前の鍵が無ければ「並び 4」）。javac と java だけ。
 *   java -cp … LayoutsTest <res/raw/layouts.json>
 */
public class LayoutsTest {
    static int n;

    static void ok(boolean b, String what) {
        n++;
        if (!b) throw new AssertionError(what);
    }

    static java.util.List<String> names(java.util.List<Layouts.Item> l) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Layouts.Item i : l) {
            if (i.isGroup()) out.addAll(names(i.parts));
            else out.add(i.part);
        }
        return out;
    }

    public static void main(String[] a) throws Exception {
        String json = new String(Files.readAllBytes(Paths.get(a[0])), StandardCharsets.UTF_8);
        Layouts.Table t = Layouts.parse(json);
        ok(t.bad.isEmpty(), "本物の表に断った並びが無い: " + t.bad);
        ok(t.layouts.size() == 3, "並びは 3 つ（1・2・3）");
        for (String id : Arrays.asList("1", "2", "3")) ok(t.get(id).id.equals(id), "並び " + id + " がある");
        for (Layouts.Layout l : t.layouts) {
            ok(Layouts.check(l) == null, l.id + ": 決まりを通る");
            ok(Layouts.P_PARENT.equals(l.top.get(0).part), l.id + ": 親機の札が一番上（案 5）");
            for (String p : Layouts.MUST) ok(l.has(p), l.id + ": 必ず出す部品 " + p);
            ok(l.has(Layouts.P_DIAL_ROW) || l.has(Layouts.P_FAB) || l.has(Layouts.P_NAV), l.id + ": かける入口");
        }
        ok(t.get("1").tabs != null && t.get("1").has(Layouts.P_NAV), "1: 下の帯（案 1）");
        // 2026-12-18（つむぎの画面刷新・計画 7.1）: 並び 1 は bottom=[recv_switch(dial:true), nav]＝操作バーが下の帯の上・発信も操作バーから
        Layouts.Layout l1 = t.get("1");
        ok(l1.bottom.size() == 2 && Layouts.P_RECV_SWITCH.equals(l1.bottom.get(0).part) && Layouts.P_NAV.equals(l1.bottom.get(1).part),
                "1: bottom は recv_switch・nav の順");
        ok(l1.bottom.get(0).flag("dial"), "1: 操作バーに［発信］（opts の dial）");
        ok(!names(l1.tabs.get(Layouts.T_HISTORY)).contains(Layouts.P_RECV_SWITCH), "1: recv_switch は履歴の中に重ねて置かない（bottom に 1 回だけ）");
        ok(Layouts.P_PARENT.equals(l1.top.get(0).part), "1: parent は top の先頭のまま（見えない置き場）");
        ok(t.get("2").has(Layouts.P_RECV_SWITCH) && t.get("3").has(Layouts.P_RECV_SWITCH), "2・3: recv_switch は今の置き場");
        ok(t.get("2").bottom.isEmpty() && t.get("3").bottom.isEmpty(), "2・3: bottom は空のまま");
        ok(t.get("2").body.get(1).isGroup(), "2: まとまり（案 2）");
        ok(t.get("3").has(Layouts.P_FAB), "3: 右下の丸（案 3）");
        ok(t.get("1").parts().contains(Layouts.P_HISTORY), "1: 履歴");
        boolean avatar = false;
        for (Layouts.Item i : t.get("1").tabs.get(Layouts.T_HISTORY)) if (Layouts.P_HISTORY.equals(i.part)) avatar = i.flag("avatar") && i.flag("call");
        ok(avatar, "1: 履歴の行に丸い頭文字と 📞（案 1・3）");
        ok(t.get("9").id.equals("1"), "知らない id は 1 つ目");

        // 4 つ目を表に足すだけで出る（名前の鍵が無い＝「並び 4」）
        String four = json.replaceFirst("\\]\\s*\\}\\s*$", ",{\"id\":\"t4\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"dial_row\","
                + "\"history\",\"line_state\",\"targets\",\"calls\"]}]}");
        Layouts.Table t4 = Layouts.parse(four);
        ok(t4.layouts.size() == 4 && t4.bad.isEmpty(), "4 つ目を足すと 4 つ: " + t4.bad);
        ok(t4.get("t4").id.equals("t4"), "4 つ目が選べる");
        Txt.use(null);
        ok(Layouts.title(t4, t4.get("t4"), k -> false).equals("並び 4"), "名前の鍵が無ければ「並び 4」: " + Layouts.title(t4, t4.get("t4"), k -> false));
        ok(Layouts.title(t4, t4.get("1"), k -> true).startsWith("1 "), "名前の鍵の字");

        // 決まりを破った並びは使わない（ほかの並びは使える）
        // 3 つ目の欄＝断る訳に入っているはずの字（別の決まりで断られても通る、を防ぐ・監査 1 巡目）
        String tabsOk = "\"history\":[\"recv_switch\",\"link_state\",\"history\",\"line_state\",\"targets\",\"calls\"],\"links\":[\"links\"]";
        String tabsNoSwitch = "\"history\":[\"link_state\",\"history\",\"line_state\",\"targets\",\"calls\"],\"links\":[\"links\"]";
        String[][] bad = {
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "かける入口が無い", "かける入口"},
                {"{\"id\":\"x\",\"top\":[\"recv_switch\"],\"body\":[\"parent\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "親機の札が一番上でない", "一番上"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "必ず出す部品が無い", "必ず出す部品が無い link_state"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "同じ部品が2回", "同じ部品が2回"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"magic\",\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "知らない部品", "知らない部品"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"history\",\"line_state\",\"targets\",\"calls\"],\"bottom\":[\"nav\"]}", "nav に tabs が無い", "組で使う"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"nav\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "nav が body に", "nav は top"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[{\"group\":\"g\",\"parts\":[{\"group\":\"h\",\"parts\":[\"history\"]}]},\"recv_switch\",\"link_state\",\"dial_row\",\"line_state\",\"targets\",\"calls\"]}", "まとまりの入れ子", "まとまり"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{\"history\":[\"recv_switch\",\"link_state\",\"history\",\"line_state\",\"targets\",\"calls\"],\"dial\":[\"dial\"]},\"bottom\":[\"nav\"]}", "tabs の鍵が 3 つでない", "3 つちょうど"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\",\"dial\"]}", "dial が tabs.dial の外", "dial は"},
                {"{\"id\":\"X Y\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "id の形", "id"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"body\":[{\"part\":\"history\",\"avatar\":\"yes\"},\"recv_switch\",\"link_state\",\"dial_row\",\"line_state\",\"targets\",\"calls\"]}", "指定が true/false でない", "true か false"},
                {"{\"id\":\"1\",\"top\":[\"parent\"],\"body\":[\"recv_switch\",\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"]}", "同じ id", "同じ id"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsOk.replace("\"calls\"]", "\"calls\",\"fab\"]") + ",\"dial\":[\"dial\"]},\"bottom\":[\"nav\"]}", "fab が tabs.history に", "fab は top"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsOk + ",\"dial\":[{\"group\":\"g\",\"parts\":[\"dial\"]}]},\"bottom\":[\"nav\"]}", "tabs.dial がまとまり", "tabs.dial は dial だけ"},
                // 2026-12-18: bottom に置けるのは recv_switch と nav だけ・recv_switch が先
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsNoSwitch + ",\"dial\":[\"dial\"]},\"bottom\":[\"nav\",\"recv_switch\"]}", "bottom の順が nav・recv_switch", "recv_switch が先"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsNoSwitch + ",\"dial\":[\"dial\"]},\"bottom\":[\"recv_switch\",\"dial_row\",\"nav\"]}", "bottom に dial_row", "bottom に置けるのは recv_switch と nav だけ"},
                {"{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsNoSwitch + ",\"dial\":[\"dial\"]},\"bottom\":[\"recv_switch\",{\"part\":\"nav\",\"dial\":true},\"fab\"]}", "bottom に fab", "bottom に置けるのは recv_switch と nav だけ"},
        };
        for (String[] b : bad) {
            Layouts.Table tb = Layouts.parse(json.replaceFirst("\\]\\s*\\}\\s*$", "," + b[0] + "]}"));
            ok(tb.layouts.size() == 3 && tb.bad.size() == 1 && tb.bad.get(0).contains(b[2]), "断る: " + b[1] + "（" + tb.bad + "）");
        }
        // 足した決まりの見張りの元: 正しい tabs の並び（同じ形で fab・まとまりの無い物）は通る
        Layouts.Table tg = Layouts.parse(json.replaceFirst("\\]\\s*\\}\\s*$", ",{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsOk
                + ",\"dial\":[\"dial\"]},\"bottom\":[\"nav\"]}]}"));
        ok(tg.layouts.size() == 4 && tg.bad.isEmpty(), "正しい tabs の並びは通る: " + tg.bad);
        // 操作バー（recv_switch）を bottom に置く並び: nav の前なら通る・nav 無し（body の並び）の bottom=[recv_switch] も通る
        Layouts.Table tb2 = Layouts.parse(json.replaceFirst("\\]\\s*\\}\\s*$", ",{\"id\":\"x\",\"top\":[\"parent\"],\"tabs\":{" + tabsNoSwitch
                + ",\"dial\":[\"dial\"]},\"bottom\":[{\"part\":\"recv_switch\",\"dial\":true},\"nav\"]},"
                + "{\"id\":\"y\",\"top\":[\"parent\"],\"body\":[\"link_state\",\"dial_row\",\"history\",\"line_state\",\"targets\",\"calls\"],\"bottom\":[\"recv_switch\"]}]}"));
        ok(tb2.layouts.size() == 5 && tb2.bad.isEmpty(), "bottom に recv_switch を置ける: " + tb2.bad);
        ok(tb2.get("x").bottom.get(0).flag("dial") && tb2.get("y").bottom.size() == 1, "bottom の opts と nav 無しの bottom");
        // 表そのものが読めない＝SAFE の並びだけ（全部の部品・かける入口は行）
        for (String broken : new String[]{"", "{", "{\"layouts\":3}", "[]", "{\"layouts\":[]}"}) {
            Layouts.Table ts = Layouts.parse(broken);
            ok(ts.layouts.size() == 1 && ts.layouts.get(0).id.equals("safe") && Layouts.check(ts.layouts.get(0)) == null, "壊れた表は SAFE: " + broken);
        }
        System.out.println("ok   並べ方の表: " + n + " 項目");
    }
}
