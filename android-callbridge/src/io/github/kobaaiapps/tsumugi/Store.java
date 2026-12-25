package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.Pc;

/**
 * 覚える物（アプリの私的な置き場＝ほかのアプリ・shell からは読めない）: 繋ぐ PC の札・最近の通話・設定・最後に係を起こした結果。
 * 札（token）は画面にも記録にも出さない。
 */
final class Store {
    private Store() { }

    private static final int MAX_CALLS = 30;

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("callbridge", Context.MODE_PRIVATE);
    }

    static List<Pc> pcs(Context c) {
        return Pc.loadAll(prefs(c).getString("pcs", ""));
    }

    static String pcsText(Context c) {
        return prefs(c).getString("pcs", "");
    }

    static void savePcs(Context c, List<Pc> pcs) {
        prefs(c).edit().putString("pcs", Pc.saveAll(pcs)).apply();
    }

    /** 足す（同じ証明書の PC は入れ替え）。 */
    static void addPc(Context c, Pc pc) {
        List<Pc> out = new ArrayList<>();
        for (Pc p : pcs(c)) if (!p.fp.equals(pc.fp)) out.add(p);
        out.add(pc);
        savePcs(c, out);
    }

    static void removePc(Context c, String fp) {
        List<Pc> out = new ArrayList<>();
        for (Pc p : pcs(c)) if (!p.fp.equals(fp)) out.add(p);
        savePcs(c, out);
        setDialAllowed(c, fp, false);   // 外した受け手からはもう頼めない
        setAwayRing(c, fp, false);
        setBookShow(c, fp, false);   // 0.5.13: 連絡先を見せる・アプリでの発信の許しも外す
        setAppDial(c, fp, false);
    }

    /**
     * 0.5.9 ②: 受け手が名乗りの答えで言った繋ぎ方・直の住所に、覚えた札を合わせる（Pc.withPeer・住所は3つの網の決まりを通る物だけ）。
     * 替えた時だけ書いて true。知らない指紋は何もしない。
     */
    static synchronized boolean applyPeer(Context c, String fp, String via, String h, long q) {
        List<Pc> all = pcs(c), out = new ArrayList<>();
        boolean changed = false;
        for (Pc p : all) {
            if (p.fp.equals(fp)) {
                Pc np = p.withPeer(via, h, q);
                changed |= np != p;
                out.add(np);
            } else {
                out.add(p);
            }
        }
        if (changed) prefs(c).edit().putString("pcs", Pc.saveAll(out)).commit();
        return changed;
    }

    /** 0.5.9 ①: 「回線の電話が外の時も鳴らす」にした繋ぐ先（PC・受け手の電話）の証明書の指紋。既定は空（外ではどれも鳴らさない）。 */
    static List<String> awayRing(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : prefs(c).getString("away_ok", "").split(",")) if (s.matches("[0-9a-f]{64}") && !out.contains(s)) out.add(s);
        return out;
    }

    static void setAwayRing(Context c, String fp, boolean on) {
        List<String> l = awayRing(c);
        l.remove(fp);
        if (on) l.add(fp);
        prefs(c).edit().putString("away_ok", String.join(",", l)).apply();
    }

    /** 「この端末からの発信を許す」にした受け手（中継ごし）の証明書の指紋。既定は空（どれも許さない）。 */
    static List<String> dialAllowed(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : prefs(c).getString("dial_ok", "").split(",")) if (s.matches("[0-9a-f]{64}") && !out.contains(s)) out.add(s);
        return out;
    }

    static void setDialAllowed(Context c, String fp, boolean on) {
        List<String> l = dialAllowed(c);
        l.remove(fp);
        if (on) l.add(fp);
        prefs(c).edit().putString("dial_ok", String.join(",", l)).apply();
    }

    /**
     * 0.5.13（2(b)）: 回線の電話の連絡先を名前で引かせる受け手の指紋（受け手ごとの「連絡先を見せる」・既定は切＝空）。返すのは名前と使い捨ての札だけ
     * （番号は回線の電話から出さない・PROTOCOL-dial.md「段C」）。切り替えの画面は画面の作り直しの時（⚙ › 繋ぐ先）。
     */
    static List<String> bookShow(Context c) {
        return fps(c, "book_ok");
    }

    static void setBookShow(Context c, String fp, boolean on) {
        setFp(c, "book_ok", fp, on);
    }

    /**
     * 0.5.13（5 の守り）: 受け手からアプリ（LINE・WhatsApp 等）での発信を許す受け手の指紋（受け手ごと・既定は切・SIM の「この端末からの発信を許す」とは別）。
     * アプリでの発信そのものは段0-b の後（今は許しても係が no app で断る）。
     */
    static List<String> appDialAllowed(Context c) {
        return fps(c, "appdial_ok");
    }

    static void setAppDial(Context c, String fp, boolean on) {
        setFp(c, "appdial_ok", fp, on);
    }

    private static List<String> fps(Context c, String key) {
        List<String> out = new ArrayList<>();
        for (String s : prefs(c).getString(key, "").split(",")) if (s.matches("[0-9a-f]{64}") && !out.contains(s)) out.add(s);
        return out;
    }

    private static void setFp(Context c, String key, String fp, boolean on) {
        List<String> l = fps(c, key);
        l.remove(fp);
        if (on && fp != null && fp.matches("[0-9a-f]{64}")) l.add(fp);
        if (l.isEmpty()) prefs(c).edit().remove(key).apply();
        else prefs(c).edit().putString(key, String.join(",", l)).apply();
    }

    /** 試し（adb の RecvTestReceiver の nonum からだけ）: 着信の番号を係へ渡さない＝非通知と同じ扱い。 */
    static boolean testNoNumber(Context c) {
        return prefs(c).getBoolean("test_nonum", false);
    }

    /** 済んだ通話（1行の JSON・新しい順）。同じ at の物は入れ直さない。 */
    static synchronized void addCall(Context c, String json) {
        if (json == null || json.isEmpty() || json.length() > 1000 || json.indexOf('\n') >= 0) return;
        String at = at(json);
        List<String> all = calls(c);
        for (String s : all) if (!at.isEmpty() && at(s).equals(at)) return;
        all.add(0, json);
        while (all.size() > MAX_CALLS) all.remove(all.size() - 1);
        prefs(c).edit().putString("calls", String.join("\n", all)).apply();
    }

    private static String at(String json) {
        int i = json.indexOf("\"at\":");
        if (i < 0) return "";
        int e = i + 5;
        while (e < json.length() && Character.isDigit(json.charAt(e))) e++;
        return json.substring(i + 5, e);
    }

    static List<String> calls(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : prefs(c).getString("calls", "").split("\n")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    /** 録音の取り方: false＝重ね録り（既定）・true＝VOICE_CALL を同時に開く（試し）。 */
    /**
     * 1.1.4: Shizuku の UserService で係が起きなかった時に、係を自分で起こす道へ切り替えた印（MediaTek 以外の端末の逃げ道）。
     * 自分で起こす道でも起きなければ消す（次は UserService から試し直す）。
     */
    static boolean ownStart(Context c) {
        return prefs(c).getBoolean("own_start", false);
    }

    static void ownStart(Context c, boolean on) {
        prefs(c).edit().putBoolean("own_start", on).apply();
    }

    /** 試し（試験用に組んだ版だけ）: UserService が起きない端末のふりをする。 */
    static boolean testUsFail(Context c) {
        return TestBuild.ON && prefs(c).getBoolean("test_us_fail", false);
    }

    static void testUsFail(Context c, boolean on) {
        prefs(c).edit().putBoolean("test_us_fail", on).apply();
    }

    static boolean recVoiceCall(Context c) {
        return prefs(c).getBoolean("rec_vc", false);
    }

    /** つないでいる間回線の電話のマイクを切る（試し・既定は切らない）。 */
    static boolean muteMic(Context c) {
        return prefs(c).getBoolean("mute_mic", false);
    }

    /** LINE の着信も回す（設計メモ（非公開）・既定は切＝実機で確かめてから入）。 */
    static boolean voipOn(Context c) {
        return prefs(c).getBoolean("voip_on", false);
    }

    static void voipOn(Context c, boolean on) {
        prefs(c).edit().putBoolean("voip_on", on).apply();
    }

    /**
     * 0.5.8: 回線の電話で話した通話（出た・かけた SIM と LINE）もつむぎが録る（切ると 0.5.7 と同じ＝録音アプリに任せる）。
     * 既定は組む時の決め（Defaults.REC_DEFAULT＝private/defaults.properties の rec.default・無ければ切）。公開の組み方は切（録音は使う人が自分で入にする）。
     */
    static boolean recAll(Context c) {
        return prefs(c).getBoolean("rec_all", io.github.kobaaiapps.tsumugi.core.Defaults.REC_DEFAULT);
    }

    static void recAll(Context c, boolean on) {
        prefs(c).edit().putBoolean("rec_all", on).apply();
    }

    /**
     * 0.6.5: 受け手（PC・スマホ）に繋がって話した通話をつむぎが録るか。既定は Defaults.REC_DEFAULT（private/defaults.properties の rec.default・無ければ切）。
     * 切の時、係は録音アプリの係も外さない・自分でも録らない（履歴には「録音しない設定」と出る）。
     */
    static boolean recFwd(Context c) {
        return prefs(c).getBoolean("rec_fwd", io.github.kobaaiapps.tsumugi.core.Defaults.REC_DEFAULT);
    }

    static void recFwd(Context c, boolean on) {
        prefs(c).edit().putBoolean("rec_fwd", on).apply();
    }

    /** 係が最後に受け取った入り切り（1＝入・0＝切・-1＝まだ）。⚙ と違えば、アプリを開いた時に伝え直す（切が届かなかった時・監査1巡目）。 */
    static int recAllSent(Context c) {
        return prefs(c).getInt("rec_all_sent", -1);
    }

    static void recAllSent(Context c, boolean on) {
        prefs(c).edit().putInt("rec_all_sent", on ? 1 : 0).apply();
    }

    /** LINE の見張り（LineSpy）が見るアプリ。本番は LINE 固定・試し口（RecvTestReceiver の voiptarget）だけ偽の通話アプリへ替える。 */
    static String voipTarget(Context c) {
        return prefs(c).getString("test_voip_target", io.github.kobaaiapps.tsumugi.core.VoipNote.LINE);
    }

    static void voipTarget(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) prefs(c).edit().remove("test_voip_target").apply();
        else prefs(c).edit().putString("test_voip_target", pkg).apply();
    }

    /**
     * 段4-0: LINE 以外の表のアプリ（WhatsApp・Telegram 等・core/VoipApps）の着信も回すか（既定は切）。0.5.14 から ⚙ ›「録音と試し」の
     * 「WhatsApp の着信も回す（試し）」「Telegram の着信も回す（試し）」と試し口（voip の app）で入り切り（LineSpy.apply）。
     * 入にしても、見分け方を実機で確かめていない行は係が鳴らさない（VoipApps.App.ready）。id は表の線の印。
     */
    static boolean voipApp(Context c, String id) {
        return prefs(c).getBoolean("voip_app_" + id, false);
    }

    /** その行の取り次ぎが入か（LINE＝voipOn・ほかの行＝voipApp・0.5.14）。 */
    static boolean voipOnFor(Context c, String id) {
        return io.github.kobaaiapps.tsumugi.core.VoipApps.LINE.id.equals(id) ? voipOn(c) : voipApp(c, id);
    }

    /** 取り次ぎを入にした行の印（表の並び・0.5.14）。 */
    static java.util.List<String> voipIds(Context c) {
        java.util.List<String> l = new java.util.ArrayList<>();
        for (io.github.kobaaiapps.tsumugi.core.VoipApps.App a : io.github.kobaaiapps.tsumugi.core.VoipApps.all()) if (voipOnFor(c, a.id)) l.add(a.id);
        return l;
    }

    /**
     * 2(a): 連絡先の候補に使うアカウント（core/ContactPick の鍵の集まり・空＝全部＝既定）。切り替えの画面は画面の作り直しの時（⚙ の「使う連絡先のアカウント」）。
     */
    static java.util.Set<String> bookUse(Context c) {
        return io.github.kobaaiapps.tsumugi.core.ContactPick.loadUse(prefs(c).getString("book_use", ""));
    }

    static void bookUse(Context c, java.util.Set<String> use) {
        String s = io.github.kobaaiapps.tsumugi.core.ContactPick.saveUse(use);
        if (s.isEmpty()) prefs(c).edit().remove("book_use").apply();
        else prefs(c).edit().putString("book_use", s).apply();
    }

    static void voipApp(Context c, String id, boolean on) {
        if (on) prefs(c).edit().putBoolean("voip_app_" + id, true).apply();
        else prefs(c).edit().remove("voip_app_" + id).apply();
    }

    /** 最後に結べた係の版（Shell.args の version＝入れた時刻）。今の版と違えば、動いている係は前の版かもしれない（Shell.bind の見送り）。 */
    static int shellVer(Context c) {
        return prefs(c).getInt("shell_ver", 0);
    }

    static void shellVer(Context c, int v) {
        prefs(c).edit().putInt("shell_ver", v).apply();
    }

    /** 最後に着信で係を起こした結果（画面の様子に出す）。 */
    static void lastRing(Context c, String s) {
        prefs(c).edit().putString("last_ring", System.currentTimeMillis() + " " + s).apply();
    }

    static String lastRing(Context c) {
        return prefs(c).getString("last_ring", "");
    }

    /** Android の系の値（android.os.SystemProperties・読めなければ ""）。 */
    private static String sysProp(String key) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, key);
            return v == null ? "" : v.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static String phoneName() {
        String m = android.os.Build.MODEL == null ? "phone" : android.os.Build.MODEL;
        if (TestBuild.ON) {   // 見本の写し（hp-shots/tsumugi）: 試験用に組んだ版だけ、adb の setprop debug.callbridge.model で機種名を仮の名前に替えられる
            String t = sysProp("debug.callbridge.model");
            if (!t.isEmpty()) m = t;
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < m.length() && b.length() < 32; i++) {
            char ch = m.charAt(i);
            b.append(ch >= 0x20 && ch < 0x7f && ch != '"' && ch != '\\' ? ch : '_');
        }
        return b.toString();
    }
}
