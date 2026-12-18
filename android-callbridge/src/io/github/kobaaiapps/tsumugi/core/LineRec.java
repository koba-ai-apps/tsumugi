package io.github.kobaaiapps.tsumugi.core;

/**
 * 0.5.8: 回線の電話で話した通話（回線の電話で出た・回線の電話からかけた SIM と LINE）をつむぎが録る時の決め事（shell/RecAll が使う・Android に依らない＝試験できる）。
 * 2026-11-26「録音アプリも自前で作れる？」→ 録音をつむぎに一本化（⚙ の「回線の電話で話した通話もつむぎが録る」・既定は入）。
 */
public final class LineRec {
    private LineRec() { }

    /** 鳴ってから出るまでをこの長さまでは「出た着信」と見る（これより前の鳴りは別の通話）。 */
    public static final long RING_TO_ANSWER_MS = 120_000;
    /** 通話が始まってから、回線の取り次ぎ（Session）が録るかを決め終わるのを待つ長さ（Session の見回りは 0.25 秒おき）。 */
    public static final long SETTLE_MS = 1200;
    /** LINE の通話中の知らせが消えてから「終わった」と見る長さ（鍵を替えて出し直す間をまたぐ）。 */
    public static final long LINE_GONE_MS = 1500;
    /** 1本の録音の最長（越えたら閉じる＝置き場を埋めない）。 */
    public static final long MAX_MS = 4 * 3600_000L;
    /** SIM の録音を始めてから、音が1秒も入っていなければ「録れない」と見る長さ（その通話の残りは録音アプリへ戻す）。 */
    public static final long CHECK_MS = 5000;
    /** 取り合いよけの印を書き直す間（起きている時間で・15 分の点検は 90 秒より古い印を信じない）。 */
    public static final long TOUCH_MS = 20_000;
    /** 前の見回りからこれより長く空いた＝電話が寝ていた（起きてすぐ印を書き直す）。 */
    public static final long SLEPT_MS = 4000;

    /** 音の形（AudioManager.MODE_*）。core は Android に依らない＝値をここに写す。 */
    public static final int MODE_NORMAL = 0, MODE_IN_CALL = 2, MODE_IN_COMMUNICATION = 3;
    /** 電話の様子（Session.IDLE・RING・OFFHOOK と同じ値）。 */
    static final int CS_OFFHOOK = 2;
    /** 通話らしいのにつむぎも取り次ぎも録っていない（分からない通話・録り始められない）がこの長さ続いたら、録音アプリへ戻す。 */
    public static final long NOBODY_MS = 5000;
    /** SIM の通話と見る前に、音の形が読めない（通話の形にならない）時に待つ長さ。 */
    public static final long SIM_LATE_MS = 3000;

    /**
     * 今の通話の種類（0.5.8 監査1巡目: LINE を知らせだけで決めると、見張りが落ちた時に誰も録らず、古い知らせでマイクを録り続けた＝ほかの印と突き合わせる。
     * 2巡目: 回線の電話の LINE が音の形を VoIP にするかは実機で確かめていない＝音の形だけにも頼らない）。
     * cs＝電話の様子・mode＝音の形・note＝LINE の通話中の知らせがある・lineRec＝LINE がマイクを開いている（こちらの写しは数えない）・
     * ringing＝鳴っている（電話の様子か LINE の着信の知らせ）・offFor＝通話の様子になってからの ms。
     * 答え: sim・line・other（通話の様子なのに SIM とも LINE とも言えない＝ほかの通話アプリ等）・none。
     * LINE＝知らせに、生きている印（音の形が VoIP・LINE のマイク・通話の様子＝回線の電話の LINE は Telecom に載る）が1つでもある、
     *      か、知らせが無くても LINE のマイクに音の形 VoIP か通話の様子が重なる（見張りが落ちている）。古い知らせだけ（印が何も無い）は通話でない。
     * SIM＝通話の様子で音の形が通話（IN_CALL）か、音の形が読めない機種の分は LINE でも VoIP でもなく SIM_LATE_MS 続いた時。
     * other は通話の様子の時だけ・鳴っている間は数えない（声のアシスタント等の VoIP の形・鳴っている間の先回りで録音アプリへ戻さない）。
     */
    public static String kind(int cs, int mode, boolean note, boolean lineRec, boolean ringing, long offFor) {
        boolean voip = mode == MODE_IN_COMMUNICATION, off = cs == CS_OFFHOOK;
        if (off && mode == MODE_IN_CALL) return "sim";
        boolean line = (note && (voip || lineRec || off)) || (lineRec && (voip || off));
        if (line) return "line";
        if (off && !voip && offFor >= SIM_LATE_MS) return "sim";
        if (off && !ringing) return "other";
        return "none";
    }

    /**
     * 届いた名前・番号（アプリの RingReceiver の T_REC）をこの通話に使ってよいか（0.5.8 監査1巡目: 前の通話の相手が次の録音の名前に入った）。
     * infoAt＝届いた時・idleBefore＝この通話の前に待ち受けに戻った時・offAt＝この通話が始まった時（どれも起動からの ms・負＝見ていない）。
     * in（鳴った時の名前）＝前の待ち受けより後で、始まりより RING_TO_ANSWER_MS 内。out（かけた時の番号）＝前の待ち受けより後で、始まりの 5 秒前より後。
     * どちらも始まりから INFO_LATE_MS より後に届いた物は使わない（話している最中の割り込みの着信＝キャッチホンの相手を付けない・監査2巡目）。
     */
    public static boolean useInfo(String dir, long infoAt, long idleBefore, long offAt) {
        if (infoAt < 0 || infoAt <= idleBefore) return false;
        if (offAt >= 0 && infoAt - offAt > INFO_LATE_MS) return false;
        if ("in".equals(dir)) return offAt < 0 || offAt - infoAt <= RING_TO_ANSWER_MS;
        return offAt < 0 || infoAt >= offAt - 5000;
    }

    /** 名前・番号が通話の始まりより遅れて届いてよい長さ（アプリが寝ていて T_REC が遅れる分）。 */
    public static final long INFO_LATE_MS = 10_000;

    /**
     * 着信か発信か: 鳴りを見てから RING_TO_ANSWER_MS の内に、鳴りのまま通話になった＝in（回線の電話で出た着信）・それ以外＝out（回線の電話からかけた）。
     * ringAt＝最後に鳴りを見た時（起動からの ms・見ていなければ負）・endAt＝最後に待ち受け（IDLE）に戻った時（同じ・負＝見ていない）。
     */
    public static String dir(long ringAt, long endAt, long now) {
        if (ringAt < 0 || now - ringAt > RING_TO_ANSWER_MS) return "out";
        return endAt > ringAt ? "out" : "in";   // 鳴った後に一度終わっていれば、その後の通話はかけた物
    }

    /**
     * 録音の出来（⚙ の「前の着信」・最近の通話の赤）。受け手で出た通話の判定（Words.callBad＝ファイルが無い・大きさ 0）と同じ考えに、0 秒と片側の無音を足した。
     * by＝baton（つむぎが録った）・app（録音アプリに任せた）・none（誰も録っていない＝録音アプリが無い）。
     * far・near＝LINE の相手の声・回線の電話のマイクの一番大きな振れ（LINE で負＝その口を開けなかった・途中で止まった）。line＝LINE の録音（SIM は片側を分けて取れない）。
     * 答え: app・none・empty（ファイルが無い）・zero（1 秒に満たない）・silent（大きさ 0）・farx（相手の声を写せない）・nearx（マイクを開けない）・
     * far0（相手の声が 0）・near0（自分の声が 0）・ok。
     */
    public static String verdict(String by, String file, double sec, long peak, boolean line, long far, long near) {
        if ("app".equals(by)) return "app";
        if (!"baton".equals(by)) return "none";
        if (file == null || file.isEmpty()) return "empty";
        if (sec < 1.0) return "zero";
        if (peak == 0) return "silent";
        if (line && far < 0) return "farx";
        if (line && near < 0) return "nearx";
        if (line && far == 0) return "far0";
        if (line && near == 0) return "near0";
        return "ok";
    }

    /** 赤で出す出来か（つむぎが録って、ファイルが無い・0 秒・無音・片側が無音／誰も録っていない）。 */
    public static boolean bad(String verdict) {
        return !"ok".equals(verdict) && !"app".equals(verdict);
    }

    /**
     * 出来の言葉（前の着信・最近の通話の添え）。字は字の置き場の c_f7_…（2026-11-28）。
     * 係（shell/）が記録に書く時は係のプロセス＝Txt に字の元が無い＝日本語の表から引く（記録は日本語のまま）。
     */
    public static String say(String verdict) {
        switch (verdict == null ? "" : verdict) {
            case "ok": return Txt.t("c_f7_ok");
            case "app": return Txt.t("c_f7_app");
            case "none": return Txt.t("c_f7_none");
            case "empty": return Txt.t("c_f7_empty");
            case "zero": return Txt.t("c_f7_zero");
            case "silent": return Txt.t("c_f7_silent");
            case "far0": return Txt.t("c_f7_far0");
            case "near0": return Txt.t("c_f7_near0");
            case "farx": return Txt.t("c_f7_farx");
            case "nearx": return Txt.t("c_f7_nearx");
            default: return verdict == null ? "" : verdict;
        }
    }

    /**
     * 録音アプリに任せた訳（記録・最近の通話）: mid＝係が起きた時にはもう通話中だった・ng＝録音アプリを休ませられなかった・off＝⚙ で切ってある。
     * 字は c_why_…（2026-11-28）。係（shell/RecAll）の記録は係のプロセス＝日本語の表から引く。
     */
    public static String whyApp(String why) {
        switch (why == null ? "" : why) {
            case "mid": return Txt.t("c_why_mid");
            case "ng": return Txt.t("c_why_ng");
            case "off": return Txt.t("c_why_off");
            case "busy": return Txt.t("c_why_busy");
            case "fail": return Txt.t("c_why_fail");
            case "other": return Txt.t("c_why_other");
            default: return why == null ? "" : why;
        }
    }
}
