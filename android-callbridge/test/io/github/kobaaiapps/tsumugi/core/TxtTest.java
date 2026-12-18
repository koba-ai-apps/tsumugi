package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 核（core/）の画面の字を字の置き場から引く試験（2026-11-28・設計メモ（非公開） の 4・test.sh が呼ぶ）:
 * (a) Txt が空（係のプロセス・試験・初期化の前）でも落ちず日本語・(b) 英語の表（TxtEn）にすると Words・LineRec・Nets の字が英語・
 * (c) 印の字（RecName・nameOnly・VoipNote の見分け）は言語で替わらない・(d) whoShow。
 * 核の package に置く＝package の中だけの関数（Words.lastRing・recall・VoipNote.matches）も見る。
 */
public final class TxtTest {
    private TxtTest() { }

    static int fails = 0, n = 0;
    /** 日本語の字（ひらがな・カタカナ・漢字・全角の記号）。I18nCheck・TxtGen と同じ範囲。 */
    static final Pattern JP = Pattern.compile("[\\u3040-\\u30ff\\u3400-\\u9fff\\uff01-\\uff60]");

    static void ok(boolean c, String what) {
        n++;
        if (c) System.out.println("ok   " + what);
        else {
            fails++;
            System.out.println("NG   " + what);
        }
    }

    static void eq(String got, String want, String what) {
        ok(want.equals(got), what + (want.equals(got) ? "" : "（「" + got + "」・望み「" + want + "」）"));
    }

    public static void main(String[] args) {
        String nets = Nets.spec();
        try {
            empty();
            english();
            marks();
            who();
        } finally {
            Txt.use(null);
            Nets.use(nets);
        }
        System.out.println();
        System.out.println(fails == 0 ? "画面の字の試験: 全部通った（" + n + "）" : "画面の字の試験: " + fails + " 件落ちた（" + n + " 件中）");
        System.exit(fails > 0 ? 1 : 0);
    }

    // ---- (a) 字の元が無い＝日本語の表

    static void empty() {
        Txt.use(null);
        boolean threw = false;
        String a = "", b = "", c = "", d = "", e = "", f = "", g = "";
        try {
            a = Words.lineSkip("video");
            b = Words.nameOnly("山田 太郎");
            c = Words.tail4("09012345678");
            d = LineRec.whyApp("mid");
            e = LineRec.say("silent");
            f = DialRule.check("09012345678").toString();
            g = DialRule.check("110").toString();
        } catch (RuntimeException x) {
            threw = true;
        }
        ok(!threw, "字の元が無い: lineSkip・nameOnly・tail4・LineRec・DialRule.Result が例外を出さない");
        eq(a, "ビデオ通話なので", "字の元が無い: lineSkip は日本語");
        eq(b, "山田 太郎", "字の元が無い: nameOnly");
        eq(c, "下4桁 5678", "字の元が無い: tail4");
        eq(d, "つむぎの係が起きた時にはもう通話中だった", "字の元が無い: LineRec.whyApp は日本語");
        eq(e, "つむぎの録音が無音（大きさ 0）", "字の元が無い: LineRec.say は日本語");
        eq(f, "通す（下4桁 5678）", "字の元が無い: DialRule.Result.toString（通す）");
        ok(g.startsWith("断る（"), "字の元が無い: DialRule.Result.toString（断る）");
        // Resources が投げる・鍵が無い時も日本語の表へ
        Txt.use(k -> {
            throw new IllegalStateException("x");
        });
        eq(Words.toll(), "通話料がかかります", "字の元が投げても日本語の表へ");
        Txt.use(k -> null);
        eq(Words.away(), "線が切れました・つなぎ直しています…", "字の元に無い鍵は日本語の表へ");
        Txt.use(null);
        eq(Txt.ja("w_toll"), "通話料がかかります", "Txt.ja は日本語の表");
        eq(Words.dur(42) + "/" + Words.dur(192), "42秒/3分12秒", "日本語: 長さ");
        eq(Words.stateLine(Words.READY, 1), "用意できています。着信が 1 台で鳴ります", "日本語: 数の字（1 台）");
        eq(Words.redialLeft(1), "折り返せます（あと 1 秒）", "日本語: 数の字（1 秒）");
        eq(Words.lastRing("started away=2"), "繋ぎにいった（回線の電話が外なので 2 台は鳴らさなかった）", "日本語: 前の着信の外で抜いた数");
    }

    // ---- (b) 英語

    /** 画面の字の関数を代表の引数で全部呼んだ結果（名前など外から来る字は ASCII にしてある）。 */
    static List<String> all() {
        List<String> out = new ArrayList<>();
        for (int st = 0; st <= 3; st++) {
            out.add(Words.stateLine(st, 0));
            out.add(Words.stateLine(st, 1));
            out.add(Words.stateLine(st, 3));
            if (st > 0) {
                out.add(Words.setupHelp(st));
                out.add(Words.setupButton(st));
            }
        }
        out.add(Words.dur(42));
        out.add(Words.dur(192));
        for (String w : new String[]{"end", "phone", "missed", "rejected", "gone", "answer-failed", "nopc", "video", "x"}) out.add(Words.callRight(w));
        for (String w : new String[]{"end", "phone", "missed", "nopc"}) {
            for (String guard : new String[]{"ok", "ng", "skip", "none"}) {
                for (boolean ours : new boolean[]{true, false}) {
                    for (String file : new String[]{"", "a.ogg"}) {
                        String s = Words.callSub(w, "DESK-PC", 30, file, guard, ours, 0, false);
                        if (s != null) out.add(s);
                        s = Words.callSub(w, "", 30, file, guard, ours, 500, true);
                        if (s != null) out.add(s);
                    }
                }
            }
        }
        for (String v : new String[]{"ok", "app", "none", "empty", "zero", "silent", "far0", "near0", "farx", "nearx"}) {
            out.add(Words.f7Sub("", "out", 75, v, ""));
            out.add(Words.f7Sub("line", "in", 0, v, ""));
            out.add(Words.f7Sub("", "", 5, v, "fail"));
            out.add(LineRec.say(v));
        }
        for (String w : new String[]{"mid", "ng", "off", "busy", "fail", "other"}) out.add(LineRec.whyApp(w));
        out.add(Words.missedHead(""));
        out.add(Words.missedHead("Yamada"));
        out.add(Words.endedHead(""));
        out.add(Words.endedHead("Yamada"));
        out.add(Words.lingerHead("end", "Yamada"));
        out.add(Words.lingerHead("missed", ""));
        out.add(Words.redialLeft(1));
        out.add(Words.redialLeft(42));
        out.add(Words.dialingTo("Yamada"));
        out.add(Words.dialingTo("下4桁 5678"));
        out.add(Words.toll());
        out.add(Words.away());
        for (String w : new String[]{"other", "ring", "time", "x"}) out.add(Words.byeText(w));
        for (String w : new String[]{"deny", "rule", DialRule.EMERGENCY, DialRule.INTL, DialRule.CODE, DialRule.FORM, "busy", "wait", "gone", "rate", "fail",
                "offline", "timeout", "full", "token", "for", "version", "net", "late", "lost", "tls", "name", "seat", "cut", "x"}) out.add(Words.dialRefused(w));
        out.add(Words.outOffline());
        out.add(Words.outMoney());
        for (String w : new String[]{"up", "down", "wifi", "away", "shizuku", "none", "recv", "x"}) out.add(Words.lineWait(w));
        for (String how : new String[]{"no", "bye", "lost", "timeout", "stop", "ended"}) {
            for (String why : new String[]{"deny", "other", "hanging", "dial", "busy-there", "noanswer", "lost", "fail", "end"}) out.add(Words.dialEnded(how, why));
        }
        out.add(Words.outLine("Handset"));
        out.add(Words.outNote("Handset", "下4桁 5678"));
        out.add(Words.outNote("Handset", "相手"));
        for (String w : new String[]{"end", "busy-there", "noanswer", "lost", "fail", "deny", "rule", "busy", "rate", "gone", "x"}) out.add(Words.outRight(w));
        for (String w : new String[]{"code", "version", "busy", "off", "x"}) out.add(Words.pairRefused(w));
        out.add(Words.autostartOff());
        out.add(Words.autostartNoteTitle("Tsumugi"));
        out.add(Words.autostartNoteText());
        for (String k : new String[]{History.ME, History.OTHER, History.PHONE, History.REJECTED, History.REJ_OTHER, History.OUT, History.MISSED}) {
            out.add(Words.historyRight(k, 0));
            out.add(Words.historyRight(k, 75));
        }
        out.add(Words.diag("", "", ""));
        out.add(Words.diag("uid 2000 sdk 36\nboot fail\nintercept true\nrecorder live\nlock yes\nrecall on wait rec-line\ncamguard on\ncallstate 0 (dumpsys)\n"
                + "autostart allow\nCAPTURE_AUDIO_OUTPUT ng\nREAD_LOGS ng\n", "READ_PHONE_STATE ng\nREAD_CALL_LOG ng\nREAD_CONTACTS ng\nCAMERA ng\nAUTOSTART ng\nBATTERY ng\n",
                "1764126000000 ln: silent"));
        out.add(Words.diag("intercept false\nrecorder none\nrecall on none\ncamguard left\nautostart off\n", "", "1764126000000 started away=1"));
        out.add(Words.diag("recorder live\nrecall on off rec-phone\ncamguard off uid=ignore\n", "", "1764126000000 LINE: skip:video"));
        out.add(Words.diag("recorder disabled\nrecall on ng\ncamguard off\n", "", "x nopc"));
        out.add(Words.diag("recorder not-live\nrecall off -\n", "", ""));
        out.add(Words.diag("recorder none\nrecall none\n", "", ""));
        for (String v : new String[]{"in", "out", "unknown"}) out.add(Words.place(v));
        for (String v : new String[]{"away", "LINE: away", "started", "busy", "nopc", "idle", "error:x", "ln: ok", "ln: far0", "LINE: skip:voice?", "LINE: started",
                "started away=1", "nopc away=3"}) out.add(Words.lastRing(v));
        for (String v : new String[]{"none", "off -", "on off", "on none rec-line", "on ng", "on wait rec-phone"}) out.add(Words.recall(v));
        for (String w : new String[]{"video", "video?", "voice?", "style", "button", "user"}) out.add(Words.lineSkip(w));
        Nets.use("172.16.10.0/24=A,10.20.0.0/16=B");
        out.add(Nets.describe());
        Nets.use("wifi");
        out.add(Nets.describe());
        return out;
    }

    static void english() {
        Txt.use(TxtEn::get);
        List<String> en = all();
        List<String> bad = new ArrayList<>();
        for (String s : en) if (JP.matcher(s).find()) bad.add(s);
        ok(bad.isEmpty(), "英語: Words・LineRec・Nets の画面の字（" + en.size() + " 本）に日本語の字が無い" + (bad.isEmpty() ? "" : "（" + bad + "）"));
        Txt.use(null);
        List<String> ja = all();
        int same = 0;
        for (int i = 0; i < ja.size(); i++) if (ja.get(i).equals(en.get(i)) && JP.matcher(ja.get(i)).find()) same++;
        ok(ja.size() == en.size() && same == 0, "英語: 日本語の時と字が替わる（同じ数・日本語のまま残る物 " + same + "）");
        Txt.use(TxtEn::get);
        eq(Words.stateLine(Words.READY, 1), "Ready. Calls ring on 1 device", "英語: 数の字（1 device）");
        eq(Words.stateLine(Words.READY, 2), "Ready. Calls ring on 2 devices", "英語: 数の字（2 devices）");
        eq(Words.redialLeft(1) + "/" + Words.redialLeft(42), "You can call back (1 second left)/You can call back (42 seconds left)", "英語: 残りの秒");
        eq(Words.dur(192), "3m 12s", "英語: 長さ");
        eq(Words.callSub("end", "DESK-PC", 192, "a.ogg", "ok", true, 9000), "On DESK-PC for 3m 12s · Recorded", "英語: 区切りと語順（PC で出た通話の添え）");
        eq(Words.f7Sub("", "", 0, "app", "mid"), "Phone · Talked on the base phone · Recorded by the call recorder app (The call had already started when Tsumugi's helper woke up)",
                "英語: 回線の電話で話した通話の添え（括弧）");
        eq(Words.outNote("Handset", "下4桁 5678"), "Handset called Ending in 5678", "英語: 発信の知らせ（名前の印は whoShow で）");
        eq(Words.lastRing("nopc away=1"), "No devices (1 device not rung: the base phone is away)", "英語: 前の着信の外で抜いた数（1 台）");
        ok(Words.dialEnded("no", "offline").equals(Words.outOffline()), "英語: 届かない の言葉は outOffline と同じ");
        Nets.use("172.16.10.0/24=A,10.20.0.0/16=B");
        eq(Nets.describe(), "172.16.10.x · 10.20.0.0/16", "英語: 許す網の並び");
        Txt.use(null);
        eq(Nets.describe(), "172.16.10.x・10.20.0.0/16", "日本語: 許す網の並び（今までと同じ）");
    }

    // ---- (c) 印の字は言語で替わらない

    static String marksOut() {
        StringBuilder b = new StringBuilder();
        b.append(RecName.mid(RecName.PHONE, "山田", "090-1234-5678")).append('|');
        b.append(RecName.mid(VoipNote.LINE, Words.nameOnly("LINE・下4桁 1234"), "")).append('|');
        for (String w : new String[]{"着信", "非通知", "相手", "下4桁 1234", "山田", "090-1234-5678"}) b.append(RecName.contactOnly(w)).append('|');
        for (String w : new String[]{"下4桁 4444", "090-1234-5678", "山田 太郎", "3F 受付"}) b.append(Words.nameOnly(w)).append('|');
        b.append(Words.tail4("09012345678")).append('|');
        b.append(VoipNote.label(VoipNote.LINE)).append(VoipNote.label("x")).append('|');
        VoipNote ring = new VoipNote(VoipNote.LINE, "k1", "call", VoipNote.CALL_STYLE, VoipNote.TYPE_INCOMING, false, true, false, true, false, false, false,
                "山田", new String[]{"拒否", "応答"}, VoipNote.mediaOf("山田", "LINE音声通話を着信中"), "");
        VoipNote video = new VoipNote(VoipNote.LINE, "k2", "call", VoipNote.CALL_STYLE, VoipNote.TYPE_INCOMING, false, true, false, true, false, false, false,
                "山田", new String[]{"拒否", "応答"}, VoipNote.mediaOf("山田", "LINEビデオ通話を着信中"), "");
        VoipNote talk = new VoipNote(VoipNote.LINE, "k3", "call", "", 0, true, false, false, false, false, false, false,
                "", new String[]{"通話を終了"}, VoipNote.MEDIA_UNKNOWN, "");
        for (VoipNote v : new VoipNote[]{ring, video, talk}) {
            b.append(v.name()).append(' ').append(v.kind()).append(' ').append(v.answer()).append(' ').append(v.decline()).append(' ')
                    .append(v.hangup()).append(' ').append(v.bridgeable()).append(' ').append(v.skipWhy()).append('|');
        }
        b.append(VoipNote.mediaOf("", "音声通話")).append(VoipNote.mediaOf("", "動画")).append(VoipNote.mediaOf("", "x")).append('|');
        b.append(VoipNote.shapeOf("山田", "山田 から 090 の着信", "")).append('|');
        b.append(VoipNote.matches("応答", new String[]{"応答"})).append(VoipNote.matches("Send", new String[]{"end"})).append('|');
        return b.toString();
    }

    static void marks() {
        Txt.use(null);
        String ja = marksOut();
        Txt.use(TxtEn::get);
        String en = marksOut();
        Txt.use(null);
        ok(ja.equals(en), "印: RecName.mid・contactOnly・nameOnly・tail4・VoipNote の見分けが英語の時も同じ" + (ja.equals(en) ? "" : "（" + ja + " ／ " + en + "）"));
        ok(ja.contains("下4桁 5678") && ja.contains("LINE・山田") && ja.contains("RINGING 1 0 -1 true"), "印: 日本語の印のまま（" + ja + "）");
    }

    // ---- (d) whoShow

    static void who() {
        Txt.use(null);
        String[] in = {"着信", "非通知", "相手", "下4桁 1234", "通話", "通話・山田", "LINE・山田", "LINE", "山田", "下4桁 12345", ""};
        StringBuilder ja = new StringBuilder();
        for (String w : in) ja.append(Words.whoShow(w)).append('|');
        eq(ja.toString(), String.join("|", in) + "|", "whoShow: 日本語は印のまま");
        eq(Words.whoShow(null), "", "whoShow: null は空");
        Txt.use(TxtEn::get);
        eq(Words.whoShow("着信"), "Unknown caller", "whoShow 英語: 着信");
        eq(Words.whoShow("非通知"), "Private number", "whoShow 英語: 非通知");
        eq(Words.whoShow("相手"), "Other party", "whoShow 英語: 相手");
        eq(Words.whoShow("下4桁 1234"), "Ending in 1234", "whoShow 英語: 下4桁");
        eq(Words.whoShow("通話"), "Call", "whoShow 英語: 通話（名前の無いほかのアプリ）");
        eq(Words.whoShow("通話・山田"), "Call · 山田", "whoShow 英語: 頭の「通話・」");
        eq(Words.whoShow("LINE・山田"), "LINE · 山田", "whoShow 英語: LINE の区切り");
        eq(Words.whoShow("山田"), "山田", "whoShow 英語: ほかの名前はそのまま");
        eq(Words.whoShow("下4桁 12345"), "下4桁 12345", "whoShow 英語: 形の違う名前はそのまま");
        eq(Words.missedHead("着信"), "Missed call from Unknown caller", "whoShow 英語: 見出しも通す");
        Txt.use(null);
    }
}
