package io.github.kobaaiapps.tsumugi.core;

import java.util.Locale;

/**
 * ほかのアプリ（LINE）の通話の知らせを読む（設計メモ（非公開） の 2・Android に頼らない・試験 test/VoipTest.java）。
 * 係（shell/VoipNotes）とアプリ（LineSpy）が Android の知らせ（StatusBarNotification）から写した字と印だけを渡す。題・本文は記録に書かない。
 *
 * 見分け方:
 *   1. Android の通話の型（CallStyle・extras の android.template）なら、その種類（android.callType: 1＝着信・2＝通話中・3＝取り次ぎ前の確かめ）で決める。
 *      釦は型が extras に持つ PendingIntent（android.answerIntent・declineIntent・hangUpIntent）を先に使う。
 *   2. 型が無い時は、分類が call で、全画面の知らせを持ち、釦が2つ以上＝着信。分類が call で「続いている」（ongoing）・全画面を持たない＝通話中。
 *   3. どちらでもない＝見ない（NONE）。
 * 釦（型の PendingIntent が無い時）: 釦の字で選ぶ（応答・出る・Answer・Accept／拒否・Decline・Reject／終了・切る・End・Hang up）。
 * 音声かビデオか（0.5.7・回線の電話の実機 11/26）: LINE 26.19.0 はビデオ通話の着信でも callIsVideo=false を出す＝知らせの文（android.text・tickerText）の言葉で決める（mediaOf）。
 */
public final class VoipNote {
    public enum Kind { NONE, RINGING, ONGOING }

    /** 知らせの文から見た通話の種類（mediaOf）。音声と確かに分かる時だけ VOICE。 */
    public static final int MEDIA_UNKNOWN = 0, MEDIA_VOICE = 1, MEDIA_VIDEO = 2;

    /** LINE のパッケージ名（取り次ぐアプリの表は VoipApps・段4-0）。 */
    public static final String LINE = "jp.naver.line.android";

    public static final String CALL_STYLE = "android.app.Notification$CallStyle";
    public static final int TYPE_INCOMING = 1, TYPE_ONGOING = 2, TYPE_SCREENING = 3;

    /** 押す釦の在りか: 型の PendingIntent（X_*）か、釦の並びの番号（0 以上）。無ければ NO。 */
    public static final int NO = -1, X_ANSWER = -2, X_DECLINE = -3, X_HANGUP = -4;

    public final String pkg, key, category, template, title;
    public final int callType;
    public final boolean ongoing, fullScreen, video, videoKnown;
    /** 型が extras に持つ釦（answerIntent・declineIntent・hangUpIntent）があるか。 */
    public final boolean xAnswer, xDecline, xHangup;
    /** 釦の字（並びの順）。 */
    public final String[] acts;
    /** 知らせの文から見た種類（MEDIA_*）と、記録に書いてよい文の形（相手の名前を伏せた android.text・shapeOf）。 */
    public final int media;
    public final String shape;

    public VoipNote(String pkg, String key, String category, String template, int callType, boolean ongoing, boolean fullScreen,
                    boolean video, boolean videoKnown, boolean xAnswer, boolean xDecline, boolean xHangup, String title, String[] acts,
                    int media, String shape) {
        this.pkg = pkg == null ? "" : pkg;
        this.key = key == null ? "" : key;
        this.category = category == null ? "" : category;
        this.template = template == null ? "" : template;
        this.callType = callType;
        this.ongoing = ongoing;
        this.fullScreen = fullScreen;
        this.video = video;
        this.videoKnown = videoKnown;
        this.xAnswer = xAnswer;
        this.xDecline = xDecline;
        this.xHangup = xHangup;
        this.title = title == null ? "" : title;
        this.acts = acts == null ? new String[0] : acts;
        this.media = media == MEDIA_VOICE || media == MEDIA_VIDEO ? media : MEDIA_UNKNOWN;
        this.shape = shape == null ? "" : shape;
    }

    // ---- 音声かビデオか（0.5.7）

    /** 一つでもあればビデオ（取り次がない）。NFKC で全角・半角をそろえ、英字は小文字にしてから含むかを見る。 */
    private static final String[] VIDEO_WORDS = {"ビデオ", "動画", "video"};   // 印
    /** 音声通話と確かに分かる言葉（LINE の日本語「LINE音声通話を着信中…」・英語表示の voice call 等）。 */
    private static final String[] VOICE_WORDS = {"音声通話", "voice call", "audio call"};   // 印

    /**
     * 知らせの文（android.text・tickerText など）から、音声通話か・ビデオ通話か・分からないかを決める。
     * 相手の名前（題）は先に除く（ticker は「<相手> : …」・名前に「ビデオ」等があっても文の言葉だけで決める）。
     * ビデオの言葉が一つでもあればビデオ。無くて音声通話の言葉があれば音声。どちらも無ければ分からない（取り次がない側）。
     */
    public static int mediaOf(String title, String... texts) {
        boolean voice = false;
        String name = title == null ? "" : title.trim();
        for (String raw : texts) {
            if (raw == null || raw.isEmpty()) continue;
            String t = name.isEmpty() ? raw : raw.replace(name, " ");
            t = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            for (String w : VIDEO_WORDS) if (t.contains(w)) return MEDIA_VIDEO;
            for (String w : VOICE_WORDS) if (t.contains(w)) voice = true;
        }
        return voice ? MEDIA_VOICE : MEDIA_UNKNOWN;
    }

    /**
     * 記録に書いてよい文の形（実機で LINE の文を見るため・0.5.7）: android.text の相手の名前（題）を「＊」に、数字を「#」にして 24 字まで。
     * text が空なら ticker の「 : 」より後ろだけ（区切りが無い ticker は名前が混ざる恐れ＝使わない）。
     */
    public static String shapeOf(String title, String text, String ticker) {
        String name = title == null ? "" : title.trim();
        String t = text == null ? "" : text;
        if (t.trim().isEmpty() && ticker != null) {
            String k = name.isEmpty() ? ticker : ticker.replace(name, "＊");   // 印（記録の伏せ字）・先に名前を伏せてから区切る（名前に「 : 」がある相手・監査）
            int i = k.indexOf(" : ");
            t = i >= 0 ? k.substring(i + 3) : "";
        }
        if (!name.isEmpty()) t = t.replace(name, "＊");   // 印（記録の伏せ字）
        t = t.replaceAll("[0-9０-９]", "#");   // 印
        return Line.clean(t, 24);
    }

    /**
     * ticker（「<相手> : 文」）の文の所だけ（音声かビデオかを決める時に、題と形の違う名前＝あだ名等に「音声通話」があっても数えない・0.5.7 監査）。
     * 名前を伏せてから最初の「 : 」の後ろ。区切りが無ければ名前を伏せた ticker のまま。
     */
    public static String tickerTail(String title, String ticker) {
        if (ticker == null) return "";
        String name = title == null ? "" : title.trim();
        String k = name.isEmpty() ? ticker : ticker.replace(name, "＊");   // 印
        int i = k.indexOf(" : ");
        return i >= 0 ? k.substring(i + 3) : k;
    }

    private static String mediaWord(int m) {
        return m == MEDIA_VOICE ? "voice" : m == MEDIA_VIDEO ? "video" : "?";
    }

    /** ビデオ通話の印（型の callIsVideo か、文の言葉）があるか。 */
    public boolean videoSign() {
        return (videoKnown && video) || media == MEDIA_VIDEO;
    }

    /** 取り次ぐアプリか（target＝名指しのパッケージ。本番は LINE・試し口だけ偽の通話アプリへ替える）。 */
    public boolean from(String target) {
        return target != null && !target.isEmpty() && pkg.equals(target);
    }

    public boolean callStyle() {
        return template.equals(CALL_STYLE);
    }

    public Kind kind() {
        if (callStyle()) {
            if (callType == TYPE_INCOMING) return Kind.RINGING;
            if (callType == TYPE_ONGOING) return Kind.ONGOING;
            return Kind.NONE;   // 取り次ぎ前の確かめ（3）・分からない種類は見ない
        }
        if (!category.equals("call")) return Kind.NONE;
        if (fullScreen && acts.length >= 2) return Kind.RINGING;
        if (ongoing && !fullScreen) return Kind.ONGOING;
        return Kind.NONE;
    }

    public int answer() {
        if (xAnswer) return X_ANSWER;
        return find(ANSWER);
    }

    public int decline() {
        if (xDecline) return X_DECLINE;
        return find(DECLINE);
    }

    /**
     * 受け手が出てよい着信か（設計メモ（非公開） の Q9・査読 致命3）: 通話の型の着信で、音声通話だと確かに分かる（型が callIsVideo を持ち false・
     * **かつ知らせの文に音声通話の言葉があり、ビデオの言葉が無い**＝0.5.7）・応答の釦がある。
     * 型でない知らせ・ビデオ・ビデオか分からない・文が音声と分からない着信は取り次がない（出てしまうと回線の電話のカメラが相手へ出る恐れ）。
     * LINE 26.19.0 はビデオ通話でも callIsVideo=false（回線の電話・11/26）＝文で見分ける。
     */
    public boolean bridgeable() {
        return bridgeable(VoipApps.LINE);
    }

    /**
     * 行ごとの出てよい着信か（0.5.14）: ビデオの見分け方が文の言葉（HOW_TEXT＝LINE）の行は上の bridgeable と同じ（文に音声通話の言葉が要る）。
     * HOW_FLAG の行（WhatsApp・Telegram）は、型が callIsVideo を持ち false・文にビデオの言葉が無い・応答の釦がある時だけ（文に音声の言葉は要らない）。
     * app が null（表に無い）は一番きつい LINE の決まり。
     */
    public boolean bridgeable(VoipApps.App app) {
        return kind() == Kind.RINGING && callStyle() && videoKnown && !video && voiceOk(app) && answer() != NO;
    }

    /** 文の決まり: HOW_TEXT（と表に無い）＝音声通話の言葉が要る／HOW_FLAG＝ビデオの言葉が無ければよい。 */
    private boolean voiceOk(VoipApps.App app) {
        return byText(app) ? media == MEDIA_VOICE : media != MEDIA_VIDEO;
    }

    private static boolean byText(VoipApps.App app) {
        return app == null || !VoipApps.HOW_FLAG.equals(app.video.how);
    }

    /** 取り次がない訳（bridgeable が false の時・記録と ⚙ の「前の着信」用）: video・video?（ビデオか分からない）・voice?（文が音声と分からない）・style・button・kind。 */
    public String skipWhy() {
        return skipWhy(VoipApps.LINE);
    }

    /** 行ごとの取り次がない訳（bridgeable(app) が false の時・0.5.14）。voice? は文で見分ける行だけ。 */
    public String skipWhy(VoipApps.App app) {
        if (kind() != Kind.RINGING) return "kind";
        if (!callStyle()) return "style";
        if (videoSign()) return "video";
        if (!videoKnown) return "video?";
        if (byText(app) && media != MEDIA_VOICE) return "voice?";
        return answer() == NO ? "button" : "";
    }

    public int hangup() {
        if (xHangup) return X_HANGUP;
        return find(HANGUP);
    }

    /** 受け手に出す名前（頭にアプリの名前・40 字まで）。題が空なら「LINE」だけ。 */
    public String name() {
        String head = label(pkg);
        String t = Words.nameOnly(title);   // 数字の多い題（番号らしい物）は出さない
        return Line.clean(t.isEmpty() ? head : head + "・" + t, 40);   // 印（受け手へ送る名前・画面は Words.whoShow）
    }

    /** 受け手に出すアプリの名前（表 VoipApps の行の名前・表に無いアプリは「通話」）。印＝線で送る名前の頭（画面は Words.whoShow）。 */
    public static String label(String pkg) {
        return VoipApps.labelOf(pkg);
    }

    // ---- 釦の字

    private static final String[] ANSWER = {"応答", "出る", "応じる", "answer", "accept"};   // 印
    private static final String[] DECLINE = {"拒否", "断る", "decline", "reject", "dismiss"};   // 印
    private static final String[] HANGUP = {"終了", "切る", "通話を終了", "end", "end call", "hang up", "hangup"};   // 印

    private int find(String[] words) {
        for (int i = 0; i < acts.length; i++) if (matches(acts[i], words)) return i;
        return NO;
    }

    /** 釦の字が words のどれかか。日本語は含めば、英字は単語として一致すれば（「Send」を End と読まない）。 */
    static boolean matches(String title, String[] words) {
        if (title == null) return false;
        String t = title.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return false;
        for (String w : words) {
            if (w.charAt(0) < 0x80) {
                if (t.equals(w) || t.matches("(^|.*[^a-z])" + java.util.regex.Pattern.quote(w) + "([^a-z].*|$)")) return true;
            } else if (t.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** 記録に書いてよい形（題・釦の字は書かない。文は相手の名前を伏せた形＝shape だけ・0.5.7）。 */
    public String brief() {
        return "kind=" + kind() + " style=" + (callStyle() ? callType : "-") + " cat=" + category + " ongoing=" + ongoing + " fs=" + fullScreen
                + " video=" + (videoKnown ? video : "?") + " media=" + mediaWord(media) + " acts=" + acts.length + " answer=" + answer()
                + " decline=" + decline() + " hangup=" + hangup() + " text=「" + shape + "」";   // 記録
    }

    /**
     * アプリの見張り（LineSpy）から係へ渡す形（1行の JSON・係の binder の中だけ・記録には書かない）。
     * Android 16 の shell は知らせの一覧を読めない（ACCESS_NOTIFICATIONS を持たない・2026-11-25 baton36 で確かめた）＝写しは見張りが作って渡す。
     * uid＝知らせを出したアプリの uid（混ぜ場を掛ける先）。
     */
    public String toJson(int uid) {
        return Json.write(Json.obj("pkg", pkg, "key", key, "cat", category, "tpl", template, "type", (long) callType, "ongoing", ongoing,
                "fs", fullScreen, "video", video, "vk", videoKnown, "xa", xAnswer, "xd", xDecline, "xh", xHangup, "title", Line.clean(title, 80),
                "acts", String.join("\n", cleanActs()), "uid", (long) uid, "media", (long) media, "shape", shape));
    }

    private String[] cleanActs() {
        String[] a = new String[Math.min(acts.length, 8)];
        for (int i = 0; i < a.length; i++) a[i] = Line.clean(acts[i], 40);
        return a;
    }

    /**
     * 控えの中から、この取り次ぎの知らせを選ぶ（コードの査読 致命2）: 鍵ちょうどの物が通話中ならそれ。adoptOngoing（応答を押した後）の時だけ、
     * 鍵の違う同じアプリの通話中を自分の物と見る（応答の後に鍵を替えて通話中を出すアプリ）。それ以外は鍵ちょうどの物（着信）か null。
     * **鍵の違う着信は決して自分の物と見ない**（A の後に B から鳴った時、B を A として出る・断る事が無いように）。
     */
    public static VoipNote choose(Iterable<VoipNote> all, String target, String key, boolean adoptOngoing) {
        VoipNote exact = null, other = null;
        for (VoipNote n : all) {
            if (!n.from(target) || n.kind() == Kind.NONE) continue;
            if (key != null && key.equals(n.key)) exact = n;
            else if (adoptOngoing && n.kind() == Kind.ONGOING && other == null) other = n;
        }
        if (exact != null && exact.kind() == Kind.ONGOING) return exact;
        if (other != null) return other;
        return exact;
    }

    public static final int ROLE_ANSWER = 0, ROLE_DECLINE = 1, ROLE_HANGUP = 2;

    /**
     * 釦を押した後、押せたと見てよいか（再検査の重要1）。exactNow＝押した知らせの鍵ちょうどの今の種類（無ければ NONE）・anyOngoing＝同じアプリの通話中があるか。
     *   応答＝通話中が現れた（着信の知らせが消えただけ＝相手がやめた、とは分ける）。
     *   拒否・終了＝鍵ちょうどの知らせが消えた（か通話でない知らせに替わった）、かつ通話中がどこにも無い（応答が効いて通話中に替わったのを「切れた」と見ない）。
     */
    public static boolean pressDone(int role, Kind exactNow, boolean anyOngoing) {
        if (role == ROLE_ANSWER) return exactNow == Kind.ONGOING || anyOngoing;
        return exactNow != Kind.RINGING && exactNow != Kind.ONGOING && !anyOngoing;
    }

    /**
     * 通話中の知らせを出さないアプリ（audioTalk＝Telegram・0.5.14）の押せたかの確かめ。audioBusy＝音の形が通話（MODE_IN_COMMUNICATION）。
     *   応答＝着信の知らせが消えた（か通話中の知らせ）・かつ音の形が通話になった（知らせが消えただけ＝相手がやめた、とは分ける）。
     *   拒否・終了＝上の決まりに「音の形も通話でない」を足す（応答が効いて話し始めたのを「断れた」と見ない）。
     * audioTalk でない行は 3 つの引数の pressDone と同じ（音は見ない）。
     */
    public static boolean pressDone(int role, Kind exactNow, boolean anyOngoing, boolean audioTalk, boolean audioBusy) {
        if (!audioTalk) return pressDone(role, exactNow, anyOngoing);
        if (role == ROLE_ANSWER) return exactNow == Kind.ONGOING || anyOngoing || (exactNow != Kind.RINGING && audioBusy);
        return pressDone(role, exactNow, anyOngoing) && !audioBusy;
    }

    /** 同じアプリの通話中の知らせがあるか（鳴らす前の確かめ＝回線の電話でもう話している）。 */
    public static boolean anyOngoing(Iterable<VoipNote> all, String target) {
        for (VoipNote n : all) if (n.from(target) && n.kind() == Kind.ONGOING) return true;
        return false;
    }

    /**
     * 表のどれかのアプリの通話中の知らせがあるか（段4-0 の重なりの決まり＝1 度に 1 本: 回線の電話が WhatsApp で話している間に LINE を取り次がない）。
     * pkgs＝見ているアプリのパッケージ名（表の行）。
     */
    public static boolean anyOngoing(Iterable<VoipNote> all, java.util.Collection<String> pkgs) {
        return firstOngoing(all, pkgs) != null;
    }

    /** 表のアプリの通話中の知らせの最初の1つ（無ければ null）。係の重なりの決まり（VoipNotes.ongoingAny）はこれを使う＝試験が係の実物を見る。 */
    public static VoipNote firstOngoing(Iterable<VoipNote> all, java.util.Collection<String> pkgs) {
        for (VoipNote n : all) if (pkgs.contains(n.pkg) && n.kind() == Kind.ONGOING) return n;
        return null;
    }

    /** toJson の逆（形の違う物は IllegalArgumentException）。 */
    public static VoipNote fromJson(java.util.Map<String, Object> m) {
        String key = Json.str(m, "key");
        if (key.isEmpty() || key.length() > 300) throw new IllegalArgumentException("key");
        String a = Json.str(m, "acts");
        String[] acts = a.isEmpty() ? new String[0] : a.split("\n", 9);
        if (acts.length > 8) throw new IllegalArgumentException("acts");
        return new VoipNote(Json.str(m, "pkg"), key, Json.str(m, "cat"), Json.str(m, "tpl"), (int) Json.num(m, "type", 0),
                Boolean.TRUE.equals(m.get("ongoing")), Boolean.TRUE.equals(m.get("fs")), Boolean.TRUE.equals(m.get("video")),
                Boolean.TRUE.equals(m.get("vk")), Boolean.TRUE.equals(m.get("xa")), Boolean.TRUE.equals(m.get("xd")),
                Boolean.TRUE.equals(m.get("xh")), Json.str(m, "title"), acts,
                (int) Json.num(m, "media", MEDIA_UNKNOWN), Line.clean(Json.str(m, "shape"), 24));   // media の無い古い写し＝分からない＝取り次がない
    }
}
