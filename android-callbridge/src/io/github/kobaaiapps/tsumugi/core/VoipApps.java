package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 取り次ぐ通話アプリの表（段4-0・設計メモ（非公開） の 4・2026-11-28）。Android に頼らない（試験 test/VoipTest.java の apps）。
 * 0.5.11 までは「名指しのアプリは LINE 1 つ」の前提がコードの多くの所にあった（係の VoipNotes.target・アプリの Store.voipTarget・録音・カメラの守り）。
 * それをこの表で回す。行の中身は決まった字だけ（受け手や知らせから行を足したり替えたりはできない）。
 *
 * 行ごとの欄: 線の印（ring の app）・パッケージ名・表に出す名前・通話の知らせの見分け・応答と拒否の釦の見分け・ビデオの見分け方・
 * 連絡先の行の型（受け手から「このアプリでかける」を頼まれた時に、回線の電話が組む発信の頼みの型＝段0-b の後）・連絡先のアカウントの型（2(a) で一覧から外す）。
 * 見分けの欄は Check（見分け方の短い言葉と、実機で確かめたか）。**知らせと釦の見分けを実機で確かめ、ビデオは確かめたか「印が無い・true なら
 * 取り次がない」守りの見分け（HOW_FLAG）の行だけ取り次ぐ**（ready）。
 * 確かめていない行は、⚙ で入にしても受け手を鳴らさない（記録に「見分け方が未確かめ」）＝段0-b（実機で各アプリの知らせを写す）で埋めてから。
 * 0.5.14（段0-b の結果・設計メモ（非公開））: WhatsApp と Telegram の知らせ・釦を埋めた。ビデオの時の印は写していない＝HOW_FLAG のまま。
 * 通話中の見分け（talk）: TALK_NOTE＝通話中の知らせ（LINE・WhatsApp）／TALK_AUDIO＝出た後は通話の知らせが消える＝音の形（MODE_IN_COMMUNICATION）で見る
 * （Telegram・知らせに［終了］が無い＝受け手の［切る］は受け手との音だけ切って回線の電話で切ってもらう）。
 *
 * 入り切り: LINE は今まで通り ⚙ の「LINE の着信も回す」（Store.voipOn・既定は切）。ほかのアプリは既定で切（Store.voipApp・⚙ の試しの行）。
 * 試しのエミュレーターだけ、表の行のパッケージを偽の通話アプリへ替えられる（override＝係の札 voip-target とアプリの試し口 voiptarget）。
 * 札の形は「パッケージ名」（LINE の行）か「印:パッケージ名」を「,」で並べた物（例 telegram:io.github.kobaaiapps.fakecall）。替えた先もその行の見分けで扱う
 * （偽の通話アプリはその行の形の知らせを出す）。表の本物のパッケージ（WhatsApp 等）を札にはできない。
 */
public final class VoipApps {
    private VoipApps() { }

    /** 見分けの1欄。how＝見分け方（記録・報告用の短い言葉・空＝無い）・checked＝実機で確かめた。 */
    public static final class Check {
        public final String how;
        public final boolean checked;

        Check(String how, boolean checked) {
            this.how = how == null ? "" : how;
            this.checked = checked;
        }

        @Override
        public String toString() {
            return (how.isEmpty() ? "-" : how) + (checked ? "" : "（未確かめ）");   // 記録
        }
    }

    private static Check ok(String how) {
        return new Check(how, true);
    }

    private static Check guess(String how) {
        return new Check(how, false);
    }

    /** 表の1行。 */
    public static final class App {
        /** 線の印（ring の app・受け手から頼む時のアプリ名）。英小文字だけ。 */
        public final String id;
        public final String pkg, label;
        /** 通話の知らせの見分け（着信・通話中の形）・応答と拒否の釦・ビデオの見分け方・連絡先の行の型。 */
        public final Check note, buttons, video, contactRow;
        /** 連絡先のアカウントの型（Android の RawContacts.ACCOUNT_TYPE・推測を含む＝外すだけに使う）。 */
        public final String account;
        /** 通話中の見分け方（TALK_NOTE・TALK_AUDIO・0.5.14）。 */
        public final String talk;

        App(String id, String pkg, String label, Check note, Check buttons, Check video, Check contactRow, String account, String talk) {
            this.id = id;
            this.pkg = pkg;
            this.label = label;
            this.note = note;
            this.buttons = buttons;
            this.video = video;
            this.contactRow = contactRow;
            this.account = account;
            this.talk = talk;
        }

        /**
         * 取り次いでよい: 知らせと釦の見分けを実機で確かめ、ビデオは確かめたか HOW_FLAG（callIsVideo が false の時だけ取り次ぐ守り＝
         * 印が無い・true の着信は取り次がない・文にビデオの言葉があっても取り次がない）。回線の電話で話した通話の録音（RecAll）とカメラの守りも、この行だけ。
         */
        public boolean ready() {
            return note.checked && buttons.checked && videoOk();
        }

        private boolean videoOk() {
            return video.checked || HOW_FLAG.equals(video.how);
        }

        /** 通話中の知らせを出さないアプリ（出た後は音の形で通話中を見る・Telegram）。 */
        public boolean audioTalk() {
            return TALK_AUDIO.equals(talk);
        }

        /** 通話中の知らせに［終了］がある（受け手の［切る］で回線の電話の通話を切れる）。TALK_AUDIO の行は無い＝回線の電話で切ってもらう。 */
        public boolean canHangUp() {
            return !audioTalk();
        }

        /** 確かめていない見分けの欄の名前（報告用・連絡先の行も含む・ビデオは HOW_FLAG でも実機で確かめていなければ挙げる）。 */
        public List<String> unchecked() {
            List<String> l = new ArrayList<>();
            if (!note.checked) l.add("知らせ");   // 記録
            if (!buttons.checked) l.add("釦");   // 記録
            if (!video.checked) l.add("ビデオ");   // 記録
            if (!contactRow.checked) l.add("連絡先の行");   // 記録
            return l;
        }

        /** 取り次げない訳になる、確かめていない見分けの欄（知らせ・釦・ビデオ＝ready の条件・記録用）。 */
        public List<String> notReady() {
            List<String> l = new ArrayList<>();
            if (!note.checked) l.add("知らせ");   // 記録
            if (!buttons.checked) l.add("釦");   // 記録
            if (!videoOk()) l.add("ビデオ");   // 記録
            return l;
        }

        App withPkg(String p) {
            return new App(id, p, label, note, buttons, video, contactRow, account, talk);
        }

        @Override
        public String toString() {
            return id + " " + pkg + " 「" + label + "」 知らせ=" + note + " 釦=" + buttons + " ビデオ=" + video + " 通話中=" + talk + " 連絡先の行=" + contactRow   // 記録
                    + " アカウント=" + (account.isEmpty() ? "-" : account) + (ready() ? " 取り次ぐ" : " 取り次がない");   // 記録
        }
    }

    // 見分け方の言葉（Check.how）
    /** Android の通話の型（CallStyle・android.callType 1＝着信・2＝通話中）。 */
    public static final String HOW_CALLSTYLE = "callstyle";
    /** 型の PendingIntent（answerIntent・declineIntent・hangUpIntent）→ 無ければ釦の字。 */
    public static final String HOW_STYLE_BUTTONS = "style-buttons";
    /** 知らせの文の言葉（VoipNote.mediaOf）＋型の callIsVideo が偽。 */
    public static final String HOW_TEXT = "text";
    /**
     * 型の callIsVideo（0.5.14 からの意味: 印があり false の時だけ取り次ぐ・印が無い・true・文にビデオの言葉がある着信は取り次がない守り）。
     * 実機でビデオ通話の印を写していない行でも、この守りなら取り次いでよい（ready）。出た後のカメラはカメラの守り（CamGuard）が止める。
     */
    public static final String HOW_FLAG = "flag";
    /** 着信は通話の型（callType=1）・出た後は通話の知らせが消える＝通話中は音の形で見る（Telegram・0.5.14）。 */
    public static final String HOW_CALLSTYLE_AUDIO = "callstyle+audio";
    /** 応答・拒否は型の PendingIntent・出た後の［終了］は無い（Telegram・0.5.14）。 */
    public static final String HOW_STYLE_NOHANG = "style-buttons-no-hangup";

    /** 通話中の見分け: 通話中の知らせ（callType=2 か分類 call の続く知らせ）。 */
    public static final String TALK_NOTE = "note";
    /** 通話中の見分け: 音の形（MODE_IN_COMMUNICATION の間は通話中・普通に戻ったら終わり）。通話中の知らせを出さないアプリ。 */
    public static final String TALK_AUDIO = "audio";

    /** LINE の行（0.5.3〜0.5.11 の動きのまま・回線の電話の実機で 0.5.6〜0.5.7 に確かめた）。 */
    public static final App LINE = new App("line", VoipNote.LINE, "LINE",
            ok(HOW_CALLSTYLE), ok(HOW_STYLE_BUTTONS), ok(HOW_TEXT),
            guess(""),   // LINE は連絡先に通話の行を書かない見込み（推測・段0-b）
            "jp.naver.line.android",   // 推測
            TALK_NOTE);

    /**
     * 表（並びの順に見る）。WhatsApp と Telegram は段0-b（11/28・N6000 →回線の電話・設計メモ（非公開） の「段0-b の結果」）で音声通話の着信・通話中・
     * 終わり・不在を写した＝知らせと釦は確かめた。ビデオの時の印・回線の電話からかけた時の知らせは写していない（ビデオは HOW_FLAG の守り）。
     * WhatsApp Business・Messenger は段0-b の前＝見分けは全部「未確かめ」（型は見込み・推測）。
     * 連絡先の行の型とアカウントの型は、各アプリが連絡先に書くと言われている形（推測）。
     */
    private static final List<App> TABLE = Collections.unmodifiableList(Arrays.asList(
            LINE,
            // 段0-b: 鳴る＝通知の道 voip_notification_5・category=call・CallStyle・callType=1・callIsVideo=false・［拒否］［応答］・全画面の起こしあり／
            // 出た後＝同じ知らせ（鍵も同じ）が通知の道 silent_notifications_3・CallStyle・callType=2・［通話終了］1 つに替わる／不在＝category=missed_call。
            // 音の形は WhatsApp 自身が MODE_RINGTONE → MODE_IN_COMMUNICATION → MODE_NORMAL。Telecom には出ない
            new App("whatsapp", "com.whatsapp", "WhatsApp",
                    ok(HOW_CALLSTYLE), ok(HOW_STYLE_BUTTONS), guess(HOW_FLAG),
                    guess("vnd.android.cursor.item/vnd.com.whatsapp.voip.call"), "com.whatsapp", TALK_NOTE),
            new App("wabiz", "com.whatsapp.w4b", "WhatsApp Business",
                    guess(HOW_CALLSTYLE), guess(HOW_STYLE_BUTTONS), guess(HOW_FLAG),
                    guess("vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call"), "com.whatsapp.w4b", TALK_NOTE),
            // 段0-b: 鳴る＝通知の道 incoming_calls40・category=call・CallStyle・callType=1・callIsVideo=false・［拒否］［応答］／
            // **出た後は通話の知らせが消える**（残るのは通知の道 Other3 の普通の常駐の知らせ＝CallStyle でない・釦なし）＝通話中は Telegram の音の形
            // MODE_IN_COMMUNICATION・終わりは MODE_NORMAL。Telecom には乗らない。［終了］が知らせに無い＝受け手の［切る］は受け手との音だけ切る
            new App("telegram", "org.telegram.messenger", "Telegram",
                    ok(HOW_CALLSTYLE_AUDIO), ok(HOW_STYLE_NOHANG), guess(HOW_FLAG),
                    guess("vnd.android.cursor.item/vnd.org.telegram.messenger.android.call"), "org.telegram.messenger", TALK_AUDIO),
            new App("messenger", "com.facebook.orca", "Messenger",
                    guess(HOW_CALLSTYLE), guess(HOW_STYLE_BUTTONS), guess(HOW_FLAG),
                    guess(""), "", TALK_NOTE)));

    /** 表の行（並びの順）。 */
    public static List<App> all() {
        return TABLE;
    }

    /** 試しの札の形（パッケージ名の形・係の VoipNotes とアプリの試し口と同じ）。 */
    public static boolean pkgOk(String p) {
        return p != null && p.matches("[A-Za-z][A-Za-z0-9_.]{1,100}");
    }

    /** 札に並べてよい数（表の行の数まで）。 */
    private static final int OVERRIDE_MAX = 5;

    /**
     * 試しの札を読む（0.5.14）: 「パッケージ名」（LINE の行）か「印:パッケージ名」を「,」で並べた物。読めなければ null（替えない）。
     * 印は表の行の印・パッケージ名は形が合い、表の本物のパッケージ（その行自身の物は替えない扱い）でない・同じ印・同じパッケージを2度書かない。
     * 返すのは 印 → パッケージ名（その行自身の本物のパッケージは入れない）。空・null は空の表（替えない）。
     */
    static java.util.Map<String, String> parseOverride(String s) {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        if (s == null || s.isEmpty()) return m;
        String[] items = s.split(",", -1);
        if (items.length > OVERRIDE_MAX) return null;
        Set<String> pkgs = new HashSet<>(), seen = new HashSet<>();
        for (String it : items) {
            int c = it.indexOf(':');
            String id = c < 0 ? LINE.id : it.substring(0, c), p = c < 0 ? it : it.substring(c + 1);
            App row = byId(id);
            // 同じ印は「替えない」で済ませた物も数える（監査1巡目 班C 軽微: jp.naver.line.android,io.github.kobaaiapps.fakecall が通っていた）
            if (row == null || !pkgOk(p) || !seen.add(id) || !pkgs.add(p)) return null;
            if (p.equals(row.pkg)) continue;   // その行の本物のまま（替えない）
            for (App a : TABLE) if (a.pkg.equals(p)) return null;   // ほかの行の本物（WhatsApp を LINE の見分けで取り次がない）
            m.put(id, p);
        }
        return m;
    }

    /**
     * 試しの札として使ってよいか: 読めて（parseOverride）、表の本物のパッケージを別の行へ当てない。空・null は「替えない」。
     */
    public static boolean overrideOk(String p) {
        return parseOverride(p) != null;
    }

    /** 表（override＝試しの札・空か形の違う物は替えない）。 */
    public static List<App> table(String override) {
        java.util.Map<String, String> m = parseOverride(override);
        if (m == null || m.isEmpty()) return TABLE;
        List<App> l = new ArrayList<>(TABLE.size());
        for (App a : TABLE) l.add(m.containsKey(a.id) ? a.withPkg(m.get(a.id)) : a);
        return Collections.unmodifiableList(l);
    }

    /** LINE の行のパッケージ（試しの札を入れた後）。 */
    public static String linePkg(String override) {
        return table(override).get(0).pkg;
    }

    /** パッケージ名から行（表に無ければ null）。 */
    public static App of(String pkg, String override) {
        if (pkg == null || pkg.isEmpty()) return null;
        for (App a : table(override)) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    /** 表の印の並び（試し口・T_SPY の on:<印,…> を読む時）。知らない印・形の違う字は捨てる。 */
    public static Set<String> ids(String csv) {
        Set<String> s = new java.util.LinkedHashSet<>();
        if (csv == null) return s;
        for (String id : csv.split(",")) if (byId(id) != null) s.add(id);
        return s;
    }

    /** 表の全部の印（T_SPY の古い形 on＝全部）。 */
    public static Set<String> allIds() {
        Set<String> s = new java.util.LinkedHashSet<>();
        for (App a : TABLE) s.add(a.id);
        return s;
    }

    /** 線の印から行（表に無ければ null）。 */
    public static App byId(String id) {
        if (id == null || id.isEmpty()) return null;
        for (App a : TABLE) if (a.id.equals(id)) return a;
        return null;
    }

    /**
     * 通話のアプリ印（0.6.3: 表のアプリに加えて、将来追加されるアプリや未知のアプリ名「App・相手」にも対応）。
     * 該当なしは ""（通常電話 / SIM）。
     */
    public static String idFromCall(String app, String who) {
        if (app != null) {
            String trimmed = app.trim();
            if (!trimmed.isEmpty()) {
                App by = byId(trimmed);
                if (by != null) return by.id;
                String low = trimmed.toLowerCase(java.util.Locale.ROOT);
                by = byId(low);
                if (by != null) return by.id;
                if (!"phone".equals(low) && !"sim".equals(low)) return low;
                return "";
            }
        }
        if (who != null) {
            for (App a : TABLE) {
                if (who.equals(a.label) || who.startsWith(a.label + "・") || who.startsWith(a.label + " · ")) return a.id;   // 印
            }
            int sep = who.indexOf("・");   // 印
            if (sep < 0) sep = who.indexOf(" · ");
            if (sep > 0 && sep <= 24) {
                String head = who.substring(0, sep).trim();
                if (!head.isEmpty() && !head.equals("通話") && !head.equalsIgnoreCase("Call") && !head.startsWith("下4桁")) {   // 印
                    return head.toLowerCase(java.util.Locale.ROOT);
                }
            }
        }
        return "";
    }

    /** バッジ内に描く 1 文字モノグラム（通常電話 "" は ""。登録済みアプリは label の頭文字、未知アプリは id の頭文字）。 */
    public static String badgeTag(String appId) {
        if (appId == null || appId.trim().isEmpty()) return "";
        App a = byId(appId);
        String src = a != null ? a.label : appId.trim();
        for (int i = 0; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                return String.valueOf(Character.toUpperCase(ch));
            }
        }
        return src.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
    }

    /** 受け手に出すアプリの名前（表に無いパッケージは「通話」）。試しの札は見ない（偽の通話アプリは「通話」＝0.5.11 と同じ）。 */
    public static String labelOf(String pkg) {
        App a = of(pkg, null);
        return a == null ? "通話" : a.label;   // 印（受け手へ送る名前の頭・画面は Words.whoShow）
    }

    /**
     * 連絡先の一覧（2(a)）から外すアカウントの型: 表の行のアカウントと、ほかの通話・やり取りのアプリが連絡先に書くアカウント（推測）。
     * 外すのは「その型のアカウントの行」だけ（同じ人の Google の行は残る）。
     */
    private static final Set<String> APP_ACCOUNTS;

    static {
        Set<String> s = new HashSet<>(Arrays.asList(
                "org.telegram.messenger.web", "org.thunderdog.challegram",   // Telegram の配り方違い・Telegram X
                "com.facebook.auth.login", "com.facebook.messenger",          // Facebook・Messenger
                "org.thoughtcrime.securesms", "com.viber.voip", "com.skype.raider", "com.skype.contacts.sync",
                "com.google.android.apps.tachyon",                            // Google Meet（旧 Duo）
                "com.tencent.mm", "com.kakao.talk", "com.discord", "ch.threema.app", "com.wire"));
        for (App a : TABLE) if (!a.account.isEmpty()) s.add(a.account);
        APP_ACCOUNTS = Collections.unmodifiableSet(s);
    }

    /** アプリのアカウントの型か（連絡先の一覧から外す）。 */
    public static boolean appAccount(String type) {
        return type != null && APP_ACCOUNTS.contains(type);
    }
}
