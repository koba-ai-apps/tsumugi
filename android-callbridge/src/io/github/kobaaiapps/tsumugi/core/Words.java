package io.github.kobaaiapps.tsumugi.core;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 画面に出す言葉（Android に頼らない・試験 test/CoreTest.java）。係の答え（英字の印）を日常の言葉に替える所もここ。
 * 字は字の置き場（res/values-ja・res/values の strings_core.xml の w_…）から Txt で引く（2026-11-28・設計メモ（非公開） の 4）。
 * 印の字（線で送る・比べる名前の「着信」「非通知」「相手」「下4桁 」）は訳さない＝画面に出す時は whoShow。
 */
public final class Words {
    private Words() { }

    /** 初めの用意の段。 */
    public static final int READY = 0, NO_SHIZUKU = 1, NO_GRANT = 2, NO_PHONE = 3;

    public static int setupStep(boolean shizukuRunning, boolean granted, boolean phonePerm) {
        if (!shizukuRunning) return NO_SHIZUKU;
        if (!granted) return NO_GRANT;
        return phonePerm ? READY : NO_PHONE;
    }

    /** 字を区切り（日本語は「・」）でつなぐ（言語ごとの語順・区切りは w_join）。空の並びは ""。 */
    static String join(List<String> parts) {
        String s = null;
        for (String x : parts) s = s == null ? x : Txt.f("w_join", s, x);
        return s == null ? "" : s;
    }

    static String join(String... parts) {
        return join(Arrays.asList(parts));
    }

    public static String stateLine(int step, int pcs) {
        switch (step) {
            case NO_SHIZUKU: return Txt.t("w_state_no_shizuku");
            case NO_GRANT: return Txt.t("w_state_no_grant");
            case NO_PHONE: return Txt.t("w_state_no_phone");
            default: return pcs == 0 ? Txt.t("w_state_no_devices") : Txt.n("w_state_ready", pcs);
        }
    }

    public static String setupHelp(int step) {
        switch (step) {
            case NO_SHIZUKU: return Txt.t("w_help_no_shizuku");
            case NO_GRANT: return Txt.t("w_help_no_grant");
            case NO_PHONE: return Txt.t("w_help_no_phone");
            default: return "";
        }
    }

    public static String setupButton(int step) {
        switch (step) {
            case NO_SHIZUKU: return Txt.t("w_btn_open_shizuku");
            case NO_GRANT: return Txt.t("w_btn_grant_shizuku");
            case NO_PHONE: return Txt.t("w_btn_phone_perm");
            default: return "";
        }
    }

    public static String dur(long sec) {
        if (sec < 60) return Txt.f("w_dur_s", sec);
        return Txt.f("w_dur_ms", sec / 60, sec % 60);
    }

    /** 最近の通話の右の字。 */
    public static String callRight(String why) {
        switch (why) {
            case "end": return Txt.t("w_cr_end");
            case "phone": return Txt.t("w_cr_phone");
            case "missed": return Txt.t("w_cr_missed");
            case "rejected": return Txt.t("w_cr_rejected");
            case "gone": return Txt.t("w_cr_gone");
            case "answer-failed": return Txt.t("w_cr_answer_failed");
            case "nopc": return Txt.t("w_cr_nopc");
            case "video": return Txt.t("w_cr_video");   // 0.5.7: LINE が話している最中にビデオ通話に替わった
            case "f7video": return Txt.t("w_cr_f7video");   // 0.5.16: 出た後にビデオ通話と分かった＝切らずに回線の電話へ戻した
            case "f7ring": return Txt.t("w_cr_f7ring");   // 0.5.18: ［応答］を押す前にビデオ通話と分かった＝出ずに回線の電話で鳴らしたまま
            default: return Txt.t("w_cr_other");
        }
    }

    /** 0.6.5: 記録の guard の印「録音しない設定」（⚙ で受け手に繋がった通話の録音を切にしていた＝録音アプリの係にも触っていない）。 */
    public static final String NOREC = "norec";

    /** 0.6.5: つむぎが録らなかった通話の guard か（skip＝外せなかった・録音アプリが録る／norec＝録音しない設定）。赤い字にしない・自分では録らない。 */
    public static boolean recSkipped(String guard) {
        return guard.equals("skip") || guard.equals(NOREC);
    }

    /** 最近の通話の添えの行（無ければ null）。ours＝電話つなぎが録る着信だった（PC が1台でも繋がった）。 */
    public static String callSub(String why, String pc, long sec, String file, String guard, boolean ours, long peak) {
        return callSub(why, pc, sec, file, guard, ours, peak, false);
    }

    /** f7＝0.5.8 の「回線の電話で話した通話もつむぎが録る」が効いていた（繋がらずに回線の電話で出た着信は「回線の電話で話した」の行が録音）。 */
    public static String callSub(String why, String pc, long sec, String file, String guard, boolean ours, long peak, boolean f7) {
        List<String> p = new ArrayList<>();
        boolean talked = why.equals("end") || why.equals("phone");
        String rec = f7 ? Txt.t("w_cs_rec_f7") : Txt.t("w_cs_rec_app");
        if (!pc.isEmpty()) p.add(sec > 0 ? Txt.f("w_cs_on_pc_for", pc, dur(sec)) : pc);
        else if (talked && sec > 0) p.add(dur(sec));
        if (why.equals("nopc")) p.add(rec);
        else if (!ours) p.add(talked ? Txt.f("w_cs_no_device_rec", rec) : Txt.t("w_cs_no_device"));
        else if (guard.equals(NOREC)) { if (talked) p.add(Txt.t("w_cs_rec_off")); }
        else if (guard.equals("skip")) { if (talked) p.add(Txt.t("w_cs_rec_app_skip")); }
        else if (!file.isEmpty()) p.add(peak == 0 ? Txt.t("w_cs_silent") : Txt.t("w_cs_recorded"));
        else if (talked) p.add(Txt.t("w_cs_not_recorded"));
        if (guard.equals("ng")) p.add(Txt.t("w_cs_guard_ng"));
        return p.isEmpty() ? null : join(p);
    }

    /**
     * 0.5.8: 回線の電話で話した通話（why=f7）の最近の通話の添え（いつの後ろ）。app＝line か空（電話）・dir＝in|out（つむぎが録った時）・
     * v＝録音の出来（LineRec.verdict）・left＝録音アプリに任せた訳（LineRec.whyApp）。
     */
    public static String f7Sub(String app, String dir, long sec, String v, String left) {
        VoipApps.App a = VoipApps.byId(app);   // 0.5.14: line・whatsapp・telegram 等（表に無い・空は電話）
        List<String> p = new ArrayList<>();
        p.add(a != null ? a.label : Txt.t("w_f7_app_phone"));
        p.add("out".equals(dir) ? Txt.t("w_f7_out") : "in".equals(dir) ? Txt.t("w_f7_in") : Txt.t("w_f7_talk"));
        if (sec > 0) p.add(dur(sec));
        p.add(LineRec.say(v));
        String s = join(p);
        if ("app".equals(v) && left != null && !left.isEmpty()) s = Txt.f("w_paren", s, LineRec.whyApp(left));
        return s;
    }

    /** 赤い字で出す通話か（録れなかった・録音が無音・出られなかった・録音アプリが戻っていない）。peak＝録音の一番大きな振れ（分からなければ負の数）。 */
    public static boolean callBad(String why, String file, String guard, boolean ours, long peak) {
        boolean talked = why.equals("end") || why.equals("phone");
        // guard: ng＝戻せなかった／skip＝外せなかった（録音アプリが録った＝電話つなぎの録音が無いのは当たり前）
        return guard.equals("ng") || why.equals("answer-failed") || (ours && talked && !recSkipped(guard) && (file.isEmpty() || peak == 0));
    }

    // ---- 折り返す（PROTOCOL-dial.md）

    /**
     * 番号の下4桁（記録・画面に番号そのものを出さない時の形）。4 桁より短い番号（104 など）は空。
     * 印の字（回線が受け手・PC へ送る名前・nameOnly と RecName が比べる）＝言語で替えない。画面に出す時は whoShow。
     */
    public static String tail4(String number) {
        if (number == null || number.length() < 4) return "";
        return "下4桁 " + number.substring(number.length() - 4);   // 印
    }

    /**
     * 名前の印（着信・非通知・相手・下4桁 1234・頭の「通話・」「LINE・」）を今の言語の画面の字に（2026-11-28）。ほかの名前はそのまま。
     * 印そのものは線で送る・比べる＝言語で替えない。相手の名前を画面に出す所はこれを通す（設計メモ（非公開） の 4）。
     */
    public static String whoShow(String who) {
        if (who == null) return "";
        switch (who) {
            case "着信": return Txt.t("w_who_ring");   // 印
            case "非通知": return Txt.t("w_who_private");   // 印
            case "相手": return Txt.t("w_who_other");   // 印
            case "通話": return Txt.t("w_who_call");   // 印
            default: break;
        }
        if (who.matches("下4桁 [0-9]{1,4}")) return Txt.f("w_who_tail4", who.substring(4));   // 印（4 桁より短い番号の時も・監査 1 巡目）
        if (who.startsWith("通話・") && who.length() > 3) return join(Txt.t("w_who_call"), who.substring(3));   // 印
        // アプリの名前の頭（VoipApps の表の名前＝LINE・WhatsApp・Telegram・Messenger）は名前のまま・区切りだけ今の言語に（ほかの名前の「・」は替えない・監査 2 巡目）
        String head = appHead(who);
        if (head != null) return join(head, who.substring(head.length() + 1));
        return who;
    }

    /** 名前の頭が通話アプリの表の名前＋「・」なら、その名前（無ければ null）。 */
    private static String appHead(String who) {
        for (VoipApps.App a : VoipApps.all()) {
            if (who.length() > a.label.length() + 1 && who.startsWith(a.label + "・")) return a.label;   // 印
        }
        return null;
    }

    /** 名前が印（着信・非通知・相手・通話・下4桁 N・頭が「通話・」かアプリの名前＋「・」）か＝画面では whoShow が訳す決まった言葉（監査 2 巡目）。 */
    public static boolean isMark(String who) {
        if (who == null || who.isEmpty()) return true;
        switch (who) {
            case "着信": case "非通知": case "相手": case "通話": return true;   // 印
            default: break;
        }
        return who.matches("下4桁 [0-9]{1,4}") || who.startsWith("通話・") || appHead(who) != null;   // 印
    }

    /** 受け手: 着信が終わって折り返せる時の見出し（who＝着信の名前）。 */
    public static String missedHead(String who) {
        return who.isEmpty() ? Txt.t("w_missed") : Txt.f("w_missed_who", whoShow(who));
    }

    /** 受け手: 話して終わった後に折り返せる時の見出し（linger の why＝end）。 */
    public static String endedHead(String who) {
        return who.isEmpty() ? Txt.t("w_ended") : Txt.f("w_ended_who", whoShow(who));
    }

    /** 受け手: 折り返せる時の見出しを linger の why で選ぶ（end＝話した後・ほか＝出られなかった）。 */
    public static String lingerHead(String why, String who) {
        return why.equals("end") ? endedHead(who) : missedHead(who);
    }

    /** 受け手: ［折り返す］の添え（残りの秒）。 */
    public static String redialLeft(long sec) {
        return Txt.n("w_redial_left", sec);
    }

    /** 受け手: 回線が発信した（dialing）。 */
    public static String dialingTo(String who) {
        return Txt.f("w_dialing", whoShow(who));
    }

    /** 受け手: 発信の確かめの画面に出す一言（0570・0180・0990・DialRule の toll）。2026-11-28: 定数 TOLL から（言語で替わる）。 */
    public static String toll() {
        return Txt.t("w_toll");
    }

    /** 話している間に回線との線が切れ、繋ぎ直しを待っている（0.5.4・LINE の取り次ぎ）。2026-11-28: 定数 AWAY から。 */
    public static String away() {
        return Txt.t("w_away");
    }

    /** 受け手: 残していた線が閉じた訳（bye の why）。 */
    public static String byeText(String why) {
        switch (why) {
            case "other": return Txt.t("w_bye_other");
            case "ring": return Txt.t("w_bye_ring");
            case "time": return Txt.t("w_bye_time");
            default: return Txt.t("w_bye_gone");
        }
    }

    /** 受け手: 折り返せなかった訳（線の no の why と、DialRule の訳）。 */
    public static String dialRefused(String why) {
        switch (why) {
            case "deny": return Txt.t("w_dr_deny");
            case "rule": return Txt.t("w_dr_rule");
            case DialRule.EMERGENCY: return Txt.t("w_dr_emergency");
            case DialRule.INTL: return Txt.t("w_dr_intl");
            case DialRule.CODE: return Txt.t("w_dr_code");
            case DialRule.FORM: return Txt.t("w_dr_form");
            case "busy": return Txt.t("w_dr_busy");
            case "wait": return Txt.t("w_dr_wait");
            case "gone": return Txt.t("w_dr_gone");
            case "rate": return Txt.t("w_dr_rate");
            case "fail": return Txt.t("w_dr_fail");
            case "app": return Txt.t("w_dr_app");   // 0.5.13（5 の守り）: アプリでの発信は段0-b の後
            // 受け手からかける（0.4b）: 中継の NO と、線を作る所の失敗（RecvLink.call）
            case "offline": return outOffline();
            case "timeout": return Txt.t("w_dr_timeout");
            case "full": return Txt.t("w_dr_full");
            case "token": case "for": case "version": return Txt.t("w_dr_repair");
            case "net": case "late": case "lost": case "tls": case "name": return Txt.t("w_dr_unreach");
            case "seat": return Txt.t("w_dr_seat");
            case "cut": return Txt.t("w_dr_cut");
            default: return Txt.t("w_dr_other");
        }
    }

    /**
     * 相手の名前として出してよい字か（0.4b・番号を記録に残さない）。Android は名前の無い連絡先の名前に番号そのものを入れる・vCard の FN も番号の事がある
     * ＝数字が 5 桁以上ある名前は番号と見て ""（呼ぶ側は下4桁などにする）。受け手が送る時と、回線の係が記録・知らせに出す時の両方で通す。
     */
    public static String nameOnly(String name) {
        String n = Line.clean(name, 40);
        if (n.matches("下4桁 [0-9]{4}")) return n;   // 印（回線が付けた「下4桁」の名前はそのまま・番号そのものではない）
        int digits = 0;
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if ((ch >= '0' && ch <= '9') || (ch >= '０' && ch <= '９')) digits++;   // 印（全角の数字も数える）
        }
        return digits >= 5 ? "" : n;
    }

    /** 受け手: 回線が中継に待っていない時（かける頁・押す前に分かる）。2026-11-28: 定数 OUT_OFFLINE から。 */
    public static String outOffline() {
        return Txt.t("w_out_offline");
    }

    /** 受け手: かける頁の通話料の一言（いつも出す）。2026-11-28: 定数 OUT_MONEY から。 */
    public static String outMoney() {
        return Txt.t("w_out_money");
    }

    /** 回線: 受け手からの発信を待つ係の様子（⚙ の行・知らせ）。st＝LineWait の様子。 */
    public static String lineWait(String st) {
        switch (st) {
            case "up": return Txt.t("w_lw_up");
            case "down": return Txt.t("w_lw_down");
            case "wifi": return Txt.t("w_lw_wifi");
            case "away": return Txt.t("w_lw_away");
            case "shizuku": return Txt.t("w_lw_shizuku");
            case "none": return Txt.t("w_lw_none");
            case "recv": return Txt.t("w_lw_recv");
            default: return Txt.t("w_lw_off");
        }
    }

    /** 受け手: 折り返しの終わり（RecvSession.Fx.dialEnd の how・why）。 */
    public static String dialEnded(String how, String why) {
        switch (how) {
            case "no": return dialRefused(why);
            case "bye": return byeText(why);
            case "lost": return Txt.t("w_de_lost");
            case "timeout": return why.equals("hanging") ? Txt.t("w_de_done") : Txt.t("w_de_no_reply");
            case "stop": return Txt.t("w_de_stop");
            default: break;
        }
        switch (why) {
            case "busy-there": return Txt.t("w_de_busy_there");
            case "noanswer": return Txt.t("w_de_noanswer");
            case "lost": return Txt.t("w_de_line_lost");
            case "fail": return Txt.t("w_dr_fail");
            default: return Txt.t("w_de_done");
        }
    }

    /** 回線: 最近の通話の、受け手からかけた通話の行（pc＝受け手の名前）。 */
    public static String outLine(String pc) {
        return Txt.f("w_out_line", pc);
    }

    /** 回線: 発信のたびの知らせ（who＝相手の名前か下4桁）。 */
    public static String outNote(String pc, String who) {
        return Txt.f("w_out_note", pc, whoShow(who));
    }

    /** 回線: 最近の通話の、受け手からかけた通話の右の字（Session.Fx.dialDone の why）。 */
    public static String outRight(String why) {
        switch (why) {
            case "end": return Txt.t("w_or_end");
            case "busy-there": return Txt.t("w_or_busy_there");
            case "noanswer": return Txt.t("w_or_noanswer");
            case "lost": return Txt.t("w_or_lost");
            case "fail": return Txt.t("w_or_fail");
            case "deny": return Txt.t("w_or_deny");
            case "rule": return Txt.t("w_or_rule");
            case "busy": return Txt.t("w_or_busy");
            case "rate": return Txt.t("w_or_rate");
            case "gone": return Txt.t("w_or_gone");
            default: return Txt.t("w_cr_other");
        }
    }

    public static String pairRefused(String why) {
        switch (why) {
            case "code": return Txt.t("w_pr_code");
            case "version": return Txt.t("w_pr_version");
            case "busy": return Txt.t("w_pr_busy");
            case "off": return Txt.t("w_pr_off");
            default: return Txt.t("w_pr_other");
        }
    }

    private static String permName(String k) {
        switch (k) {
            case "READ_PHONE_STATE": return Txt.t("w_perm_phone_state");
            case "READ_CALL_LOG": return Txt.t("w_perm_call_log");
            case "READ_CONTACTS": return Txt.t("w_perm_contacts");
            case "CAMERA": return Txt.t("w_perm_camera");
            case "AUTOSTART": return Txt.t("w_perm_autostart");
            case "BATTERY": return Txt.t("w_perm_battery");
            default: return k;
        }
    }

    /** 回線の役で自動起動が切れている時の赤い1行（上の様子の下と ⚙ の点検の下・押すと設定の頁）。2026-11-28: 定数 AUTOSTART_OFF から。 */
    public static String autostartOff() {
        return Txt.t("w_autostart_off");
    }

    /** 版を上げた直後に自動起動が切れていた時の知らせ（題・本文）。 */
    public static String autostartNoteTitle(String app) {
        return Txt.f("w_autostart_note_title", app);
    }

    /** 2026-11-28: 定数 AUTOSTART_NOTE_TEXT から。 */
    public static String autostartNoteText() {
        return Txt.t("w_autostart_note_text");
    }

    /** 受け手の「履歴」の1行の右（どうなったか・話した長さ・録音）。k は History の ME〜OUT。 */
    public static String historyRight(String k, long secs) {
        String s;
        switch (k) {
            case History.ME: s = secs > 0 ? join(Txt.t("w_hr_me"), dur(secs)) : Txt.t("w_hr_me"); break;
            case History.OTHER: s = Txt.t("w_cr_end"); break;
            case History.PHONE: s = Txt.t("w_f7_in"); break;
            case History.REJECTED: s = Txt.t("w_hr_rejected"); break;
            case History.REJ_OTHER: s = Txt.t("w_cr_rejected"); break;
            case History.OUT: s = secs > 0 ? join(Txt.t("w_hr_out"), dur(secs)) : Txt.t("w_hr_out_fail"); break;
            default: s = Txt.t("w_hr_missed"); break;
        }
        return History.recorded(k, secs) ? join(s, Txt.t("w_cs_recorded")) : s;
    }

    /** ⚙ の点検の字。diag・setup＝係の答え（1行ずつ「印 値」）・lastRing＝「時刻ms 結果」。 */
    public static String diag(String diag, String setup, String lastRing) {
        if (diag.isEmpty()) return Txt.t("w_diag_hint");
        List<String> out = new ArrayList<>();
        List<String> miss = new ArrayList<>();
        // 0.5.8: 回線の電話で話した通話もつむぎが録る（recall on で外せている＝録音アプリを休ませている・印があるのが当たり前）
        boolean keep = false;
        for (String l : diag.split("\n")) if (l.startsWith("recall on off") || l.startsWith("recall on none")) keep = true;
        for (String l : diag.split("\n")) {
            String[] f = l.trim().split(" ", 2);
            if (f.length < 2) continue;
            String v = f[1];
            switch (f[0]) {
                case "boot": out.add(Txt.f("w_diag_boot", v)); break;
                case "intercept": out.add(Txt.f("w_diag_intercept", v.startsWith("true") ? Txt.t("w_diag_can") : Txt.t("w_diag_cannot"))); break;
                case "recorder":
                    out.add(Txt.f("w_diag_recorder", v.equals("none") ? (keep ? Txt.t("w_diag_rec_none_keep") : Txt.t("w_diag_rec_none"))
                            : keep ? (v.equals("live") ? Txt.t("w_diag_rec_live_keep") : Txt.t("w_diag_rec_paused"))
                            : v.equals("live") ? Txt.t("w_diag_rec_live") : v.equals("disabled") ? Txt.t("w_diag_rec_disabled") : Txt.t("w_diag_rec_off")));
                    break;
                case "lock": if (v.equals("yes") && !keep) out.add(Txt.t("w_diag_lock")); break;
                case "recall": out.add(Txt.f("w_diag_recall", recall(v))); break;
                case "camguard": out.add(Txt.f("w_diag_cam", v.startsWith("on") ? Txt.t("w_diag_cam_on") : v.startsWith("left") ? Txt.t("w_diag_cam_left")
                        : v.contains("uid=ignore") ? Txt.t("w_diag_cam_ignore") : Txt.t("w_diag_cam_off"))); break;
                case "callstate": if (v.contains("dumpsys")) out.add(Txt.t("w_diag_callstate")); break;
                case "autostart":
                    if (v.equals(AutoStart.ALLOW)) out.add(Txt.t("w_diag_autostart_on"));
                    else if (v.equals(AutoStart.OFF)) out.add(Txt.t("w_diag_autostart_off"));
                    break;   // na＝Xiaomi 以外の機種（関係なし）
                case "uid": case "sdk": break;
                default: if (v.equals("ng")) miss.add(f[0]); break;
            }
        }
        out.add(miss.isEmpty() ? Txt.t("w_diag_perms_ok") : Txt.f("w_diag_perms_miss", join(miss)));
        List<String> ng = new ArrayList<>();
        for (String l : setup.split("\n")) {
            String[] f = l.trim().split(" ");
            if (f.length == 2 && f[1].equals("ng")) ng.add(permName(f[0]));
        }
        if (!ng.isEmpty()) out.add(Txt.f("w_diag_setup_ng", join(ng)));
        String[] r = lastRing.split(" ", 2);
        if (r.length == 2) {
            String t;
            try {
                t = new SimpleDateFormat("M/d HH:mm", Locale.JAPAN).format(new Date(Long.parseLong(r[0])));
            } catch (NumberFormatException e) {
                t = "";
            }
            String v = r[1];
            out.add(Txt.f(v.startsWith("ln: ") ? "w_diag_last_call" : "w_diag_last_ring", t, lastRing(v)));
        }
        return String.join("\n", out);
    }

    /** 0.5.9 ①: 点検の「回線の電話の居場所」（Away.diag の in・out・unknown）。 */
    public static String place(String v) {
        return Txt.f("w_place", "in".equals(v) ? Txt.t("w_place_in")
                : "out".equals(v) ? Txt.t("w_place_out")
                : Txt.t("w_place_unknown"));
    }

    /** 外で抜いた数の印（0.5.9 ①・前の着信の字の後ろの " away=N"）。 */
    private static final java.util.regex.Pattern AWAY_TAIL = java.util.regex.Pattern.compile(" away=([0-9]{1,3})$");

    /**
     * 前の着信の字（Store.lastRing の時刻の後ろ）を画面の言葉に。
     * 0.5.9 ①: away＝回線の電話が外で全部抜いた（LINE は "LINE: away"）・後ろの " away=N"＝外で N 台だけ抜いた。
     */
    static String lastRing(String v) {
        int away = -1;
        java.util.regex.Matcher m = AWAY_TAIL.matcher(v);
        if (m.find()) {
            away = Integer.parseInt(m.group(1));
            v = v.substring(0, m.start());
        }
        if (v.equals("away")) return Txt.t("w_lr_away");
        // 0.5.14（0.5.13 の監査の残り 3）: 頭は表の行の名前（LINE・WhatsApp・Telegram 等＝LineSpy が書く「<名前>: 」）。名前を外してから訳す
        for (VoipApps.App a : VoipApps.all()) {
            String head = a.label + ": ";   // 印
            if (!v.startsWith(head)) continue;
            String r = v.substring(head.length());
            String n = a.label;
            String s = r.equals("away") ? join(n, Txt.t("w_lr_away"))
                    : r.startsWith("skip:") ? Txt.f("w_lr_app_skip", n, lineSkip(r.substring(5)))
                    : r.equals("started") ? join(n, Txt.t("w_lr_started"))
                    : r.equals("off") ? Txt.f("w_lr_app_off", n)
                    : r.equals("idle") ? join(n, Txt.t("w_lr_app_idle"))   // 係が読み直した時に鳴っていなかった（監査1巡目 班B 軽微）
                    : join(n, lastRing(r));
            return awayTail(s, away);
        }
        String s = v.equals("started") || v.equals("busy") ? Txt.t("w_lr_started") : v.equals("nopc") ? Txt.t("w_lr_nopc")
                : v.equals("idle") ? Txt.t("w_lr_idle") : v.startsWith("error") ? Txt.t("w_lr_error")
                : v.startsWith("ln: ") ? f7Ring(v.substring(4)) : v;
        return awayTail(s, away);
    }

    /** 外で N 台だけ抜いた時の後ろの添え（N が無ければそのまま）。 */
    private static String awayTail(String s, int away) {
        return away >= 0 ? Txt.n("w_lr_tail", away, s, away) : s;
    }

    /** 前の着信の「回線の電話で話した・出来」（赤の出来は「（要確認）」を添える）。 */
    private static String f7Ring(String verdict) {
        String s = join(Txt.t("w_f7_talk"), LineRec.say(verdict));
        return LineRec.bad(verdict) ? Txt.f("w_lr_check", s) : s;
    }

    /** 点検の recall の行（RecAll.diag: on|off・off|none|ng|wait|-・rec-phone|rec-line）を画面の言葉に（0.5.8）。 */
    static String recall(String v) {
        String[] f = v.split(" ");
        if (f[0].equals("none")) return Txt.t("w_rc_none");
        if (!f[0].equals("on")) return Txt.t("w_rc_app");
        String a = f.length > 1 ? f[1] : "";
        String s = a.equals("off") || a.equals("none") ? Txt.t("w_rc_baton") : a.equals("ng") ? Txt.t("w_rc_ng")
                : Txt.t("w_rc_wait");
        if (f.length > 2) s = join(s, f[2].equals("rec-line") ? Txt.t("w_rc_rec_line") : Txt.t("w_rc_rec_phone"));
        return s;
    }

    /**
     * LINE の着信を取り次がない訳（VoipNote.skipWhy・係の T_VOIP の skip:…）を言葉に（0.5.7）。
     * 係（shell/BridgeService）が記録に書く時は係のプロセス＝Txt に字の元が無い＝日本語の表から引く（記録は日本語のまま）。
     */
    public static String lineSkip(String why) {
        switch (why == null ? "" : why) {
            case "video": return Txt.t("w_ls_video");
            case "video?": return Txt.t("w_ls_video_q");
            case "voice?": return Txt.t("w_ls_voice_q");
            case "style": return Txt.t("w_ls_style");
            case "button": return Txt.t("w_ls_button");
            case "user": return Txt.t("w_ls_user");
            case "app?": return Txt.t("w_ls_app_q");   // 段4-0: LINE 以外の表のアプリ（段0-b の前）
            default: return why == null ? "" : why;
        }
    }
}
