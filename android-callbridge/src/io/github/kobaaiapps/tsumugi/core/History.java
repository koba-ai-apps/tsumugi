package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 受け手の端末の「履歴」（2026-11-22「各端末で履歴を見れる様にして」）。各端末が自分で受けた着信を自分で覚える（中継は持たない・回線の言葉は変えない）。
 * 1件＝1行の JSON {at（壁の時計 ms）, who（連絡先の名前・下4桁・非通知＝PC の窓と同じ・番号そのものは来ない）, line（回線の名前）, k（どうなったか）, s（話した秒）}。
 * 新しい順に MAX 件・KEEP_MS より古い物は消す。録音の有無は k から決まる（どこかで出た着信は回線の電話のつむぎが録る＝README の「録音は今まで通り回線の電話」）。
 * PC の受け手（pc/callbridge_pc.py の History）も同じ決まり。
 */
public final class History {
    private History() { }

    public static final int MAX = 100;
    public static final long KEEP_MS = 30L * 24 * 3600 * 1000;

    /** この端末で出た・ほかの端末で出た・回線の電話（電話機）で出た・出られなかった・断った・折り返した。 */
    public static final String ME = "me", OTHER = "other", PHONE = "phone", MISSED = "missed", REJECTED = "rejected", OUT = "out";
    /** ほかの端末が断った（ended rejected は断った端末以外にも全部へ届く）。 */
    public static final String REJ_OTHER = "rejected-other";

    /**
     * 着信の終わり方（RecvSession.Fx.done の how・why）から。talked＝この端末で話した（active が来た）・cutHere＝この端末で［切る］を押した。
     * 線が切れた（lost）・締め切り（timeout）・止めた（stop）は、話していればこの端末で出た、でなければ出られなかった。
     * 0.5.16: 出た直後に回線の電話へ戻した（ended f7video・ビデオ通話）着信は、話していなくても回線の電話で出た（PHONE）。
     * 0.5.18: ［応答］を押す前にビデオ通話と分かった（ended f7ring）も同じ（回線の電話で鳴ったまま＝回線の電話の人が出る）。
     */
    public static String kind(String how, String why, boolean talked, boolean cutHere) {
        if (talked) return ME;
        if ("ended".equals(how) && ("f7video".equals(why) || "f7ring".equals(why))) return PHONE;
        if ("taken".equals(how)) return "pc".equals(why) ? OTHER : "phone".equals(why) ? PHONE : MISSED;
        if ("ended".equals(how) && "rejected".equals(why)) return cutHere ? REJECTED : REJ_OTHER;
        return MISSED;
    }

    /** どこかで出た＝回線の電話が録った。 */
    public static boolean recorded(String k, long secs) {
        return ME.equals(k) || OTHER.equals(k) || PHONE.equals(k) || (OUT.equals(k) && secs > 0);
    }

    public static String entry(long at, String who, String line, String k, long secs) {
        return Json.write(Json.obj("at", at, "who", who == null ? "" : who, "line", line == null ? "" : line, "k", k, "s", Math.max(0, secs)));
    }

    /**
     * 0.4b: 折り返せた着信（ring の cb）には、着信の印 c と回線の id l（Line.dev）も書く＝後から「かける」の頁で、この行から折り返せる
     * （受け手は印だけを送り、番号は回線の控え CallBook から引く・24 時間まで）。番号そのものは書かない。
     */
    public static String entry(long at, String who, String line, String k, long secs, String call, String lineDev) {
        if (!CallBook.idOk(call) || lineDev == null || !lineDev.matches("[0-9a-f]{16}")) return entry(at, who, line, k, secs);
        return Json.write(Json.obj("at", at, "who", who == null ? "" : who, "line", line == null ? "" : line, "k", k, "s", Math.max(0, secs),
                "c", call, "l", lineDev));
    }

    /** この行から折り返せるか（印と回線があり、24 時間より新しい・折り返した行ではない）。回線が今もかけられるかは呼ぶ側が見る。 */
    public static boolean redialable(Map<String, Object> m, long now) {
        if (m == null || OUT.equals(Json.str(m, "k"))) return false;
        long at = Json.num(m, "at", 0);
        return CallBook.idOk(Json.str(m, "c")) && Json.str(m, "l").matches("[0-9a-f]{16}") && now - at < CallBook.KEEP_MS && at - now < 60_000L;
    }

    /** 足した後の一覧（新しい順・古い物と多すぎる物は落とす・読めない行も落とす）。 */
    public static List<String> add(List<String> old, String e, long now) {
        List<String> out = new ArrayList<>();
        out.add(e);
        for (String s : old) {
            if (out.size() >= MAX) break;
            Map<String, Object> m = read(s);
            if (m == null || now - Json.num(m, "at", 0) > KEEP_MS) continue;
            out.add(s);
        }
        return out;
    }

    /** 1行を読む（読めなければ null）。 */
    public static Map<String, Object> read(String s) {
        try {
            Map<String, Object> m = Json.read(s);
            return Json.str(m, "k").isEmpty() ? null : m;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
