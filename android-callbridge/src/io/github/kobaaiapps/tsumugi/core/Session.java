package io.github.kobaaiapps.tsumugi.core;

import java.util.Map;

/**
 * 1回の着信の進み方（Android に頼らない・試験 test/CoreTest.java）。手を動かすのは Fx（shell の係が実装）。
 *
 *   RINGING   鳴っている。繋がった PC へ ring。PC の「出る」を待つ。
 *   ANSWERING PC が「出る」を押した。応答して、通話が始まる（OFFHOOK）のを待つ。
 *   BRIDGED   PC と話している（取り出し・送り込み・録音）。
 *   SOLO      PC は居ないが録音は続ける（PC が鳴っている時に電話機で出た／PC が出た後で線が切れた）。通話は切らない。
 *   LINGER    着信は終わった。折り返せる受け手（pcUp の cb）との線だけを KEEP_SEC 残している（PROTOCOL-dial.md）。
 *             **新しい着信を断る理由にしない**: 呼ぶ側は lingering() を見て dropLinger("ring") してから新しい着信を始める。
 *   DIAL      残した線で dial を受けた。呼ぶ側（Fx.wantDial）が確かめて dialGo か dialNo を返すのを待つ（DIAL_ASK_MS）。
 *             ほかの残した線はまだ閉じない（その dial には no wait）。発信の前にやめた時、ほかの線が残っていれば LINGER へ戻る。
 *             新しい着信が来たら yieldRing で譲る（CALLING も同じ・OUT だけは譲らない）。
 *   CALLING   dialing を送った（発信を出した）。電話が通話の様子（OFFHOOK）になるのを待つ（DIAL_WAIT_MS）。
 *   OUT       折り返しの通話。頼んだ受け手とだけ話す（BRIDGED と同じ出し入れ）。終われば残さない。
 *   DONE      終わり。
 *
 * 録音の決まり: **PC が1台でも繋がった着信は、誰が出ても電話つなぎが録る**（最初の PC が繋がった時に fx.guard()＝録音アプリの係を外す）。
 * 1台も繋がらなかった着信には何もしない（今まで通り録音アプリが録る）。
 * fx.guard() を呼んだ後は、どの終わり方でも必ず fx.audioStop() を呼ぶ（係を戻すのは audioStop の仕事）。
 * 折り返しでも同じ: 着信の終わりで audioStop（係を戻した）の後なので、dialGo の時にもう一度 guard → dial の順で呼び、折り返しの終わりで必ず audioStop。
 * 発信は電話が待ち受け（callState で最後に見た様子が IDLE）の時だけ出す。発信を出した後にやめる時は、着信の hangUp ではなく dropDial（その発信だけを切る）。
 * 呼ぶ側は何本の糸からでもよい（全部 synchronized）。Fx の中から Session を呼び返さない（呼ぶなら別の糸へ渡してから）。
 */
public final class Session {
    public enum St { RINGING, ANSWERING, BRIDGED, SOLO, LINGER, DIAL, CALLING, OUT, DONE }

    /** 電話の様子（TelephonyManager の CALL_STATE_* と同じ値）。 */
    public static final int IDLE = 0, RING = 1, OFFHOOK = 2;

    /** 鳴った知らせから、電話の様子が「鳴っている」に変わるまで待つ長さ（その間の IDLE は終わりと見ない）。 */
    public static final long RING_GRACE_MS = 4000;
    /** 応答を実際に出してから（answerSent）通話が始まるまで待つ長さ。 */
    public static final long ANSWER_WAIT_MS = 10000;
    /** PC が「出る」を押してから、応答を出す順番が来るまで待つ長さ（前の通話の後始末が残っている時は順番待ちになる）。 */
    public static final long ANSWER_QUEUE_MS = 30000;
    /** 着信の終わりの後に線を残す長さ（ended の keep）。 */
    public static final int KEEP_SEC = 120;
    /** dial を受けてから発信を出す（dialSent）まで待つ長さ。過ぎたら no fail（受け手は dial の後 10 秒待つ）。 */
    public static final long DIAL_ASK_MS = 8000;
    /** 発信を出してから（dialSent）電話が通話の様子になるまで待つ長さ。過ぎたら ended fail（受け手は dialing の後 15 秒待つ）。 */
    public static final long DIAL_WAIT_MS = 10000;
    /** 折り返しの通話で受け手との線が切れてから、その発信を切る（dropDial）までの長さ。 */
    public static final long DIAL_LOST_MS = 10000;
    /** 受け手が呼んだ発信の線（0.4b・out）で、名乗りの後に dial が来るまで待つ長さ。過ぎたら bye time で閉じる。 */
    public static final long ASK_MS = 10000;

    public interface Fx {
        void send(int pc, Map<String, Object> msg);

        void closePc(int pc);

        /**
         * 録音アプリの係を外す（この通話は電話つなぎが録る）。着信で1回・折り返しの発信の前（dialGo）にもう1回呼ばれる
         * （着信の終わりの audioStop で係を戻した後なので）。呼ばれた後は必ず audioStop が来る。順は guard → dial（発信）→ … → audioStop。
         */
        void guard();

        /** 応答する。 */
        void answer();

        /** 通話を切る（鳴っている時は断る）。着信の間だけ呼ばれる（折り返しの発信は dropDial）。 */
        void hangUp();

        /** 音を始める。pc≧0＝その PC と話す（取り出し・送り込み・録音）／pc＝-1＝PC は居ない・録音だけ。折り返しの通話でも同じ。 */
        void audioStart(int pc);

        /** 話していた PC との線が切れた＝取り出しと送り込みを閉じ、録音だけ続ける。 */
        void audioPcLost();

        /** 切れた受け手の線が繋ぎ直しで戻った（pcBack・LINE だけ）＝その受け手と出し入れを再び始める。既定は何もしない。 */
        default void audioBack(int pc) {
        }

        /** 音と録音を閉じ、録音アプリの係を戻す（音を始めていなくても呼ばれる）。 */
        void audioStop();

        /**
         * 終わった。why＝phone（電話機で出た）・missed・rejected（PC が断った）・end（PC で話して終わった）・
         * gone（出る前に切れた）・answer-failed。pc＝出た PC（無ければ -1）。線を残す（LINGER）時も、着信の終わりとしてここで1回。
         */
        void done(String why, int pc);

        /**
         * 残した線で、受け手 pc が折り返しを頼んだ（dial・印は合っている）。呼ぶ側は**別の糸へ渡してから**
         * 「発信を許す」・番号の決まり（DialRule）・回数（DialRule.Rate）・話し中を確かめ、dialGo(相手の名前) か dialNo(訳) を呼ぶ。
         */
        default void wantDial(int pc) {
        }

        /**
         * 発信を頼む（dialGo の中で guard の後に1回）。呼ぶ側は**別の糸へ渡してから**、実際に発信する直前に dialSent(now) を呼び、
         * false なら発信しない（もう待っていない・電話が鳴っている／話している）。番号は呼ぶ側が覚えている物（着信の番号・2 分で捨てる）。
         * 発信できなければ dialNo("fail")（dialSent の前）か abort("fail")（後）。
         */
        default void dial() {
        }

        /**
         * 発信を頼む（核はこちらを呼ぶ）。ticket＝この頼みの番号札（dialGoTicket の返り値と同じ）。呼ぶ側は札を持って別の糸へ渡し、
         * 発信の直前に電話の様子をもう一度読んで callState に渡してから dialSent(ticket, now)。前の頼みの仕事が次の頼みの分で発信しないように。
         * 既定は今の dial()。
         */
        default void dial(long ticket) {
            dial();
        }

        /**
         * 出した発信**だけ**を切る（受け手が切った・時間切れ・打ち切り・線が切れて DIAL_LOST_MS・発信中に新しい着信が来た）。
         * 呼ぶ側は覚えた通話の印を確かめて切る（鳴っている別の着信・電話機の別の通話を切らない）。
         * byLost＝線が切れて DIAL_LOST_MS 経った分（lostCheck から）だけ true。その時だけ、電話機の鍵が開いた・音の出口が電話機に替わっていれば
         * 切らずに続けてよい。新しい着信・時間切れ・受け手の hangup・打ち切りは false＝必ず切る（線が切れた後でも・監査 2026-11-23 #1）。
         * **既定は無い**（hangUp で代えると鳴っている着信を断る＝必ず書く）。
         */
        void dropDial(boolean byLost);

        /** 折り返しの通話で、頼んだ受け手との線が切れた（知らせだけ。DIAL_LOST_MS の後に核が dropDial を呼ぶ）。 */
        default void dialLost() {
        }

        /** 折り返しが1回終わった（記録の「○○ から発信」用）。why＝end・busy-there・noanswer・lost・fail・busy・dialNo の訳・abort の訳ほか。pc＝頼んだ受け手。 */
        default void dialDone(String why, int pc) {
        }

        /**
         * 0.5.13（2(b)・PROTOCOL-dial.md「段C」）: 受け手が呼んだ発信の線で、回線の電話の連絡先を名前で引く頼み（find・形は核が確かめた q と n）。
         * 呼ぶ側は**別の糸へ渡してから**、受け手ごとの「連絡先を見せる」（既定は切）・回数（BookWire.findRate）を確かめ、
         * 名前と使い捨ての札（BookRefs）だけを found で返す（番号は返さない・記録に名前・番号・q を書かない）。
         * 既定（作っていない呼ぶ側）は deny を返す。
         */
        default void find(int pc, String q, long n) {
            send(pc, BookWire.foundNo(n, BookWire.DENY));
        }
    }

    private final Fx fx;
    private final String name;
    /** 着信の印（受け手が呼んだ発信の線では、受け手が dial で送った印に替わる）。 */
    private String call;
    private final boolean[] up, cb;
    /** 受け手が呼んだ発信の線（0.4b・out）: 着信は無く、受け手 0 の線だけ。dial（印か番号）を1つ受ける。 */
    private boolean free;
    /** out の dial で受け手が送った番号と名前（番号が無ければ ""＝印で回線の控え CallBook から引く）。 */
    private String wantNum = "", wantName = "";
    /** 0.5.13: out の dial の札（回線の電話の連絡先から引いた BookRefs の札・無ければ ""）とアプリ（表の線の印・無ければ ""＝SIM）・この線で受けた find の数。 */
    private String wantRef = "", wantApp = "";
    private int finds;
    private final long born;
    private St st = St.RINGING;
    private int winner = -1, dialer = -1;
    private boolean sawRing, rejected, guarded, byPhone, lostBeforeTalk;
    /** 受け手が出ると決まった時に初めて guard する（LINE の取り次ぎ・設計メモ（非公開） の 8）。既定は false＝今まで通り最初の受け手が繋がった時。 */
    private boolean lateGuard;
    private boolean go, dialGuarded, dialLost, cutAsked, dropped;
    private long answerAt, sentAt, lingerAt, dialAt, dialSentAt, lostAt = -1;
    /** 発信の頼みの番号札（dialGo のたびに増える・今の頼みの札は ticket）。 */
    private long tickets, ticket;
    private int lastCs = IDLE;
    private String dialName = "", endWhy = "end", app = "";
    /** 繋ぎ直しを待つ秒（0＝しない）・一度でも話した（BRIDGED になった）。 */
    private long backSec;
    private boolean wasBridged;

    public Session(Fx fx, String call, String name, int pcs, long now) {
        this.fx = fx;
        this.call = call;
        this.name = name;
        this.up = new boolean[pcs];
        this.cb = new boolean[pcs];
        this.born = now;
    }

    /**
     * 受け手が呼んだ発信の線（0.4b・PROTOCOL-dial.md「段B」）。名乗りの通った受け手の線（番号 0）が1本だけ繋がった所から始める。
     * 様子は LINGER（着信は無い・話し中に数えない＝新しい着信が来たら yieldRing で bye ring）。受けるのは dial（印か番号）1つと pong だけ。
     * ASK_MS の内に dial が来なければ bye time。dial の後は 0.4a の折り返しと同じ（wantDial → dialGo → dial → dialSent → …）。
     * 呼ぶ側は wantDial の中で wantNum()・wantName()・call() を読み、番号を決める（番号が無ければ印で CallBook を引く）。
     * 録音アプリの係は dialGo の時に初めて外す（guard）。
     */
    public static Session out(Fx fx, long now) {
        Session s = new Session(fx, "", "", 1, now);
        s.free = true;
        s.up[0] = true;
        s.cb[0] = true;
        s.st = St.LINGER;
        s.lingerAt = now;
        return s;
    }

    /**
     * LINE の取り次ぎ（設計メモ（非公開） の 8）: guard を「受け手が出る」と決まった時（answer の直前）まで遅らせる。始める前（pcUp の前）に1回呼ぶ。
     * guard しないまま電話機（回線の電話）で出た・終わった時は、audioStart も audioStop も呼ばない（finish("phone") など・録音アプリに任せる）。
     */
    public synchronized Session lateGuard() {
        lateGuard = true;
        return this;
    }

    /**
     * 着信のアプリの印（PROTOCOL.md の ring の app・11/25 Q3）。"" 以外なら ring に "app" を足す（今は LINE の取り次ぎの "line" だけ）。
     * 足すだけの欄＝古い受け手は読み飛ばして名前（「LINE・山田」）だけ出す。始める前（pcUp の前）に1回呼ぶ。
     */
    public synchronized Session app(String app) {
        this.app = app == null ? "" : app;
        return this;
    }

    /**
     * 繋ぎ直しの待ち（11/25 Q6・LINE の取り次ぎだけ）: 話している間に出た受け手との線が切れたら、受け手は sec 秒（＋余裕）通話を残して
     * 同じ call の繋ぎ直しを待つ（ring に "back":sec）。回線は pcBack でその受け手の線を戻す。0＝今まで通り（SIM）。始める前に1回呼ぶ。
     */
    public synchronized Session back(long sec) {
        this.backSec = Math.max(0, sec);
        return this;
    }

    /**
     * 話している間に切れた受け手（winner）の線が繋ぎ直しで戻った（呼ぶ側は線を links に置いてから呼ぶ）。
     * SOLO（話した後に線が切れた）の時だけ効く（true）: BRIDGED に戻し、受け手へ active を送り、audioBack を呼ぶ。
     */
    public synchronized boolean pcBack(int i) {
        if (backSec <= 0 || st != St.SOLO || !wasBridged || i != winner || up[i]) return false;
        up[i] = true;
        st = St.BRIDGED;
        fx.send(i, Json.obj("t", "active", "call", call));
        fx.audioBack(i);
        return true;
    }

    /** 話している間に受け手との線が切れて、繋ぎ直しを待てる様子か（SOLO・話した後・back を付けた取り次ぎ）。 */
    public synchronized boolean awaitingBack() {
        return backSec > 0 && st == St.SOLO && wasBridged;
    }

    /** letGo で受け手へ送る終わりの訳（受け手の音は切った・回線の電話の通話は回線の電話で切ってもらう・0.5.14）。 */
    public static final String WHY_F7CUT = "f7cut";

    /** abort で受け手へ送る終わりの訳（0.5.16）: 出た後にビデオ通話と分かった＝取り次ぎを止めて回線の電話へ戻した（アプリの通話は切っていない）。 */
    public static final String WHY_F7VIDEO = "f7video";

    /** abort で受け手へ送る終わりの訳（0.5.18）: ［応答］を押す前にビデオ通話と分かった＝出ずに取り次ぎを止めた（回線の電話では鳴ったまま・カメラの守りは止めていない）。 */
    public static final String WHY_F7RING = "f7ring";

    /**
     * 0.5.14（通話中の知らせに［終了］の無いアプリ＝Telegram）: 受け手の［切る］で、出た受け手との線だけ終える。受け手へ ended（why）を送って閉じ、
     * 取り次ぎは SOLO（受け手なし・繋ぎ直しは待たない）のまま回線の電話の通話が終わる（callState の IDLE）のを待つ＝終われば今まで通り後始末（audioStop・done）。
     * 混ぜ場をどうするか（無音のまま残す）は呼ぶ側。応答の途中（ANSWERING）・話している（BRIDGED）・線の切れた後（SOLO）の時だけ効く（true）。
     */
    public synchronized boolean letGo(String why) {
        if (winner < 0 || (st != St.ANSWERING && st != St.BRIDGED && st != St.SOLO)) return false;
        if (up[winner]) {
            fx.send(winner, Json.obj("t", "ended", "call", call, "why", why));
            fx.closePc(winner);
            up[winner] = false;
        }
        backSec = 0;   // 受け手が自分で終えた＝繋ぎ直しを待たない（awaitingBack も偽）
        st = St.SOLO;
        return true;
    }

    /** 受け手が呼んだ発信の線か。 */
    public synchronized boolean isOut() {
        return free;
    }

    /** 今の印（out では受け手が dial で送った印・dial の前は ""）。 */
    public synchronized String call() {
        return call;
    }

    /** out の dial の番号（無ければ ""）。番号そのもの＝記録に出さない。 */
    public synchronized String wantNum() {
        return wantNum;
    }

    /** out の dial の名前（受け手の連絡先の名前・表示できる字だけ・無ければ ""）。 */
    public synchronized String wantName() {
        return wantName;
    }

    /** 0.5.13: out の dial の札（回線の電話の連絡先の札＝番号は回線の BookRefs から引く・無ければ ""）。 */
    public synchronized String wantRef() {
        return wantRef;
    }

    /** 0.5.13: out の dial のアプリ（表 VoipApps の線の印・無ければ ""＝SIM）。呼ぶ側はアプリの発信の許し・回数で確かめる（SIM の許しとは別）。 */
    public synchronized String wantApp() {
        return wantApp;
    }

    public synchronized St state() {
        return st;
    }

    public synchronized int winner() {
        return winner;
    }

    public synchronized boolean guarded() {
        return guarded;
    }

    /** 折り返しを頼んだ受け手（無ければ -1）。 */
    public synchronized int dialer() {
        return dialer;
    }

    /** 着信は終わり、折り返せる線を残しているだけ（新しい着信を断る理由にしない）。 */
    public synchronized boolean lingering() {
        return st == St.LINGER;
    }

    /** 受け手 i から来た音の枠を通話へ送り込んでよい（着信で出た PC と話している／折り返しの通話で頼んだ受け手と話している）。 */
    public synchronized boolean hears(int i) {
        return (st == St.BRIDGED && i == winner) || (st == St.OUT && i == dialer && !dialLost && up[i]);
    }

    /** PC への線が名乗りまで通った（今まで通り・折り返しの印は付けない）。 */
    public synchronized void pcUp(int i) {
        pcUp(i, false);
    }

    /**
     * 受け手への線が名乗りまで通った。cb＝この着信をこの受け手から折り返せる（呼ぶ側が決める:
     * 線の相手が折り返しを扱える Link.cb()・着信の番号がある・その受け手は「発信を許す」の全部）。true なら ring に cb を付け、終わりで線を残す。
     * 約束: 1つの番号 i には線を1本（pcDown の前に同じ i で2回呼ばない）。破った時は何もせず false（古い線を守る・新しい線は呼ぶ側が閉じる）。
     */
    public synchronized boolean pcUp(int i, boolean cb) {
        return pcUp(i, cb, false);
    }

    /** toll＝折り返すと通話料がかかる番号（DialRule の toll）。cb の時だけ ring に "toll":true を付ける（PROTOCOL-dial.md）。 */
    public synchronized boolean pcUp(int i, boolean cb, boolean toll) {
        if (up[i]) return false;
        if (st == St.RINGING) {
            up[i] = true;
            this.cb[i] = cb;
            if (!guarded && !lateGuard) {
                guarded = true;
                fx.guard();
            }
            Map<String, Object> ring = !cb ? Json.obj("t", "ring", "call", call, "name", name)
                    : toll ? Json.obj("t", "ring", "call", call, "name", name, "cb", true, "toll", true)
                    : Json.obj("t", "ring", "call", call, "name", name, "cb", true);
            if (!app.isEmpty()) ring.put("app", app);
            if (backSec > 0) ring.put("back", backSec);
            fx.send(i, ring);
        } else {
            // もう誰かが出た・終わった後に繋がった PC は鳴らさない
            boolean talk = st == St.ANSWERING || st == St.BRIDGED || st == St.SOLO;
            fx.send(i, Json.obj("t", "taken", "call", call, "by", !talk ? "end" : byPhone ? "phone" : "pc"));
            fx.closePc(i);
        }
        return true;
    }

    public synchronized void pcDown(int i) {
        if (!up[i]) return;
        up[i] = false;
        switch (st) {
            case LINGER:
                if (!anyUp()) st = St.DONE;
                return;
            case DIAL:
                if (i == dialer) dialFail(null, "lost");   // まだ発信していない＝やめる（後で来る dialSent は false）
                return;
            case CALLING:
            case OUT:
                if (i != dialer) return;
                dialLost = true;
                lostAt = -1;   // 次の callState の時刻から数える
                if (st == St.OUT) fx.audioPcLost();
                fx.dialLost();
                return;
            default:
                break;
        }
        if (i != winner) return;
        if (st == St.ANSWERING) {
            lostBeforeTalk = true;
        } else if (st == St.BRIDGED) {
            st = St.SOLO;
            fx.audioPcLost();
        }
    }

    /** PC から届いた制御（t＝answer・reject・hangup。ほかは捨てる）。残している線の上では dial を受けない（pcJson を使う）。 */
    public synchronized void pcMsg(int i, String t, long now) {
        ctl(i, t, null, null, now);
    }

    /**
     * 受け手から届いた制御（JSON の枠そのまま・pong も渡してよい）。着信の間は pcMsg と同じ（answer・reject・hangup）。
     * 残している線の上では dial（この着信の印ちょうど）と pong だけ受け、ほかは線を閉じる。折り返しの通話の間は hangup。
     */
    public synchronized void pcJson(int i, Map<String, Object> m, long now) {
        ctl(i, Json.str(m, "t"), Json.str(m, "call"), m, now);
    }

    private void ctl(int i, String t, String c, Map<String, Object> m, long now) {
        if (st == St.DONE || !up[i]) return;
        switch (st) {
            case RINGING:
                if (t.equals("answer") && !rejected) {
                    winner = i;
                    for (int k = 0; k < up.length; k++) {
                        if (k != i && up[k]) {
                            fx.send(k, Json.obj("t", "taken", "call", call, "by", "pc"));
                            fx.closePc(k);
                            up[k] = false;
                        }
                    }
                    st = St.ANSWERING;
                    answerAt = now;
                    if (lateGuard && !guarded) {
                        guarded = true;
                        fx.guard();   // 順は guard → answer（呼ぶ側の1本の糸で、係を外してから応答する）
                    }
                    fx.answer();
                } else if (t.equals("reject") && !rejected) {
                    rejected = true;
                    fx.hangUp();
                }
                break;
            case ANSWERING:
            case BRIDGED:
            case SOLO:
                if (i == winner && t.equals("hangup")) fx.hangUp();
                break;
            case LINGER:
                if (free) askMsg(i, t, c, m, now);
                else lingerMsg(i, t, c, now);
                break;
            case DIAL:
                if (i != dialer) {   // ほかの残した線（まだ閉じない）
                    if (t.equals("pong")) break;
                    if (t.equals("dial")) {
                        fx.send(i, Json.obj("t", "no", "why", "wait"));   // 線は閉じない＝少し待てば頼める
                    } else {
                        fx.closePc(i);
                        up[i] = false;
                    }
                } else if (t.equals("hangup")) {
                    dialFail(Json.obj("t", "ended", "call", call, "why", "end"), "end");
                }
                break;
            default:   // CALLING・OUT（ほかの線はもう閉じてある）
                if (i == dialer && t.equals("hangup")) {
                    cutAsked = true;
                    dropCall();
                }
                break;
        }
    }

    private void lingerMsg(int i, String t, String c, long now) {
        if (t.equals("pong")) return;
        if (!t.equals("dial") || c == null || !c.equals(call)) {
            if (t.equals("dial")) fx.send(i, Json.obj("t", "no", "why", "gone"));
            drop(i);
            return;
        }
        if (lastCs != IDLE) {
            // 電話が鳴っている・話している（応答できなかった着信がまだ鳴っている・電話機でかけている）＝線は閉じずに no wait
            fx.send(i, Json.obj("t", "no", "why", "wait"));
            return;
        }
        dialer = i;
        st = St.DIAL;
        dialAt = now;
        fx.wantDial(i);
    }

    /**
     * 受け手が呼んだ発信の線（out）の dial: call＝受け手の付けた印（16 進 1〜32 桁・履歴からなら着信の印）・num＝番号（任意・字と数字と + - ( ) 空白だけ・40 字まで）・
     * name＝相手の名前（任意・表示できる字だけ 40 字）。形が違えば no gone で閉じる。電話が待ち受けでなければ no busy で閉じる
     * （out は線が1本＝0.4a の no wait は使わない）。番号の決まり・許し・回数は呼ぶ側（wantDial）が確かめる。
     */
    private void askMsg(int i, String t, String c, Map<String, Object> m, long now) {
        if (t.equals("pong")) return;
        if (t.equals("find")) {
            // 0.5.13（段C）: 回線の電話の連絡先を名前で引く。線は閉じない（found の後に dial か次の find）。待ちは find のたびに ASK_MS から数え直す
            // （線そのものは BookWire.LINE_MAX_MS まで）。1 本の線で FINDS_PER_LINE を越えたら rate
            long n = BookWire.seq(m);
            String q = BookWire.query(m);
            if (++finds > BookWire.FINDS_PER_LINE) {
                fx.send(i, BookWire.foundNo(Math.max(0, n), BookWire.RATE));
                return;
            }
            if (n < 0 || q == null) {
                fx.send(i, BookWire.foundNo(Math.max(0, n), BookWire.FORM));
                return;
            }
            lingerAt = now;
            fx.find(i, q, n);
            return;
        }
        String n = m == null ? "" : Json.str(m, "num");
        String ref = BookWire.ref(m), app = BookWire.app(m);
        // ref（札）と num（番号）は片方だけ。app は表の線の印だけ（パッケージ名・URI・型は受け取らない＝5 の守り）
        if (!t.equals("dial") || !CallBook.idOk(c) || n.length() > 40 || !n.matches("[0-9+()\\- ]*") || ref == null || app == null
                || (!ref.isEmpty() && !n.trim().isEmpty())) {
            if (t.equals("dial")) fx.send(i, Json.obj("t", "no", "why", "gone"));
            drop(i);
            return;
        }
        wantRef = ref;
        wantApp = app;
        if (lastCs != IDLE) {
            fx.send(i, Json.obj("t", "no", "why", "busy"));
            drop(i);
            return;
        }
        call = c;
        wantNum = n.trim();
        wantName = Line.clean(m == null ? "" : Json.str(m, "name"), 40);
        dialer = i;
        st = St.DIAL;
        dialAt = now;
        fx.wantDial(i);
    }

    /** 残している線を1本閉じる（最後の1本なら終わり）。 */
    private void drop(int i) {
        fx.closePc(i);
        up[i] = false;
        if (!anyUp()) st = St.DONE;
    }

    /**
     * 残している線を全部 bye（why）で閉じて終わる（新しい着信が来た＝why "ring"）。残していなければ何もしない（false）。
     * 新しい着信の頭では yieldRing を使う（確かめ待ち・発信直後も譲る）。
     */
    public synchronized boolean dropLinger(String why) {
        if (st != St.LINGER) return false;
        all(Json.obj("t", "bye", "why", why));
        closeAll();
        st = St.DONE;
        return true;
    }

    /**
     * 新しい着信へ譲る（PROTOCOL-dial.md「新しい着信へ譲る」）。呼ぶ側は新しい着信の頭で
     * `if (old != null && !old.yieldRing()) return "busy";` とし、true なら古いのは終わり＝新しい着信を普通に始める。
     *   LINGER＝残した線を bye ring で閉じて終わり（dropLinger("ring") と同じ）／
     *   DIAL＝頼んだ受け手へ no busy・ほかの残した線は bye ring・終わり（発信は出していない）／
     *   CALLING＝出した発信だけ切る（dropDial）・ended busy・終わり／DONE＝true（もう終わっている）／
     *   OUT（折り返しの通話中）・着信の取り次ぎ中（RINGING〜SOLO）＝false（譲らない）。guard を呼んだ後なら audioStop も必ず。
     */
    public synchronized boolean yieldRing() {
        switch (st) {
            case DONE:
                return true;
            case LINGER:
                return dropLinger("ring");
            case DIAL:
                toDialer(Json.obj("t", "no", "why", "busy"));
                for (int k = 0; k < up.length; k++) if (k != dialer && up[k]) fx.send(k, Json.obj("t", "bye", "why", "ring"));
                finishDial("busy");
                return true;
            case CALLING:
                toDialer(Json.obj("t", "ended", "call", call, "why", "busy"));
                dropCall();
                finishDial("busy");
                return true;
            default:
                return false;
        }
    }

    /**
     * 呼ぶ側の確かめが通った（wantDial への答え）。guard → dial の順で頼む。who＝受け手に出す相手の名前か下4桁。
     * 待っていない・電話が待ち受けでない（最後に見た様子が IDLE 以外）なら false（その時は callState が no busy で終える）。
     * 札を確かめたい呼ぶ側は dialGoTicket を使う。
     */
    public synchronized boolean dialGo(String who) {
        return dialGoTicket(who) != 0;
    }

    /** dialGo の番号札つきの形。通れば 1 以上の札（Fx.dial(ticket) にも同じ札が渡る・dialSent(ticket, now) で確かめる）、通らなければ 0。 */
    public synchronized long dialGoTicket(String who) {
        if (st != St.DIAL || go || lastCs != IDLE) return 0;
        go = true;
        ticket = ++tickets;
        String n = Line.clean(who, 40);
        dialName = n.isEmpty() ? "相手" : n;   // 印（受け手へ送る名前・画面は Words.whoShow）
        dialGuarded = true;
        fx.guard();
        fx.dial(ticket);
        return ticket;
    }

    /** 札つきの dialSent: 今の頼みの札と違えば false（前の頼みの仕事が、次の頼みの分で発信しない）。 */
    public synchronized boolean dialSent(long ticket, long now) {
        if (ticket != this.ticket || ticket == 0) return false;
        return dialSent(now);
    }

    /** 折り返さない（wantDial への答え・または dial の仕事が発信の前に失敗した）。why＝deny・rule・busy・gone・rate・fail。発信の前だけ効く（true）。 */
    public synchronized boolean dialNo(String why) {
        if (st != St.DIAL) return false;
        dialFail(Json.obj("t", "no", "why", why), why);
        return true;
    }

    /**
     * 発信を出す順番が来た（Fx.dial の仕事が実際に発信する直前に呼ぶ）。true＝発信してよい（ほかの残した線を bye other で閉じ、dialing を送った）。
     * 待っていない・電話が待ち受けでない時は false＝発信しない。待ちの長さ DIAL_WAIT_MS はここから数える。
     * 呼ぶ側は直前に電話の様子をもう一度読んで callState に渡してから呼ぶ（0.25 秒ごとの見回りの値は古いことがある）。
     * 札を確かめないので、新しく書く呼ぶ側は dialSent(ticket, now) を使う。
     */
    public synchronized boolean dialSent(long now) {
        if (st != St.DIAL || !go || lastCs != IDLE) return false;
        for (int k = 0; k < up.length; k++) {
            if (k != dialer && up[k]) {
                fx.send(k, Json.obj("t", "bye", "why", "other"));
                fx.closePc(k);
                up[k] = false;
            }
        }
        st = St.CALLING;
        dialSentAt = now;
        fx.send(dialer, Json.obj("t", "dialing", "call", call, "name", dialName));
        return true;
    }

    /** 折り返しの細かい様子（取れた時だけ）: alerting＝呼び出し中・answered＝相手が出た。ほかの字は捨てる。 */
    public synchronized void dialState(String s) {
        if ((st != St.CALLING && st != St.OUT) || !up[dialer]) return;
        if (s.equals("alerting") || s.equals("answered")) fx.send(dialer, Json.obj("t", "state", "call", call, "s", s));
    }

    /** 折り返しの終わりの訳（取れた時だけ・通話が終わる前に呼ぶ）: busy-there・noanswer ほか。呼ばなければ end。 */
    public synchronized void outWhy(String why) {
        if (st != St.CALLING && st != St.OUT) return;
        String w = Line.clean(why, 24);
        endWhy = w.isEmpty() ? "end" : w;
    }

    /**
     * 応答を出す順番が来た（Fx.answer の仕事が実際に応答する直前に呼ぶ）。まだ待っていれば true＝応答してよい。
     * false＝もう待っていない（時間切れ・相手が切った）＝応答しない。待ちの長さ ANSWER_WAIT_MS はここから数える。
     */
    public synchronized boolean answerSent(long now) {
        if (st != St.ANSWERING) return false;
        sentAt = now;
        return true;
    }

    /** 電話の様子（0.25 秒おきに見た値をそのまま渡す）。残している間・折り返しの締め切りもここで見る。 */
    public synchronized void callState(int s, long now) {
        if (st == St.DONE) return;
        if (s == RING) sawRing = true;
        lastCs = s;
        if (dialLost && lostAt < 0) lostAt = now;
        switch (st) {
            case RINGING:
                if (s == OFFHOOK) {
                    // 電話機で出た。PC は鳴り止む。係を外していたら、この通話は電話つなぎが録る
                    byPhone = true;
                    all(Json.obj("t", "taken", "call", call, "by", "phone"));
                    closeAll();
                    if (guarded) {
                        st = St.SOLO;
                        fx.audioStart(-1);
                    } else {
                        finish("phone");
                    }
                } else if (s == IDLE && (sawRing || now - born > RING_GRACE_MS)) {
                    over(rejected ? "rejected" : "missed", rejected ? "rejected" : "missed", now);
                }
                break;
            case ANSWERING:
                if (s == OFFHOOK) {
                    if (lostBeforeTalk) {
                        st = St.SOLO;
                        fx.audioStart(-1);
                    } else {
                        st = St.BRIDGED;
                        wasBridged = true;
                        fx.audioStart(winner);
                        fx.send(winner, Json.obj("t", "active", "call", call));
                    }
                } else if (s == IDLE && now - answerAt > 1500) {
                    // 応答を頼んだ直後の IDLE は、応答の途中の揺れかもしれないので少し待つ
                    over("gone", "gone", now);
                } else if (sentAt > 0 ? now - sentAt > ANSWER_WAIT_MS : now - answerAt > ANSWER_QUEUE_MS) {
                    // 電話はまだ鳴っているかもしれない（lastCs＝RING）＝残しても、IDLE になるまで dial は no busy
                    over("answer-failed", "answer-failed", now);
                }
                break;
            case BRIDGED:
            case SOLO:
                if (s == IDLE) over("end", byPhone ? "phone" : "end", now);
                break;
            case LINGER:
                if (now - lingerAt > (free ? ASK_MS : KEEP_SEC * 1000L) || (free && finds > 0 && now - born > BookWire.LINE_MAX_MS)) dropLinger("time");
                break;
            case DIAL:
                if (s != IDLE) {
                    // 確かめ・発信の準備の間に電話が鳴った・話し始めた＝発信しない（その通話を受け手へつながない）
                    dialFail(Json.obj("t", "no", "why", "busy"), "busy");
                } else if (now - dialAt > DIAL_ASK_MS) {
                    dialFail(Json.obj("t", "no", "why", "fail"), "fail");
                }
                break;
            case CALLING:
                if (s == OFFHOOK) {
                    st = St.OUT;
                    if (dialLost) {
                        fx.audioStart(-1);
                    } else {
                        fx.audioStart(dialer);
                        fx.send(dialer, Json.obj("t", "active", "call", call));
                    }
                    lostCheck(now);
                } else if (s == RING) {
                    // 発信中に着信が鳴った＝その着信は断らず、出した発信だけ切って終える
                    toDialer(Json.obj("t", "ended", "call", call, "why", "busy"));
                    dropCall();
                    finishDial("busy");
                } else if (now - dialSentAt > DIAL_WAIT_MS) {
                    String why = cutAsked ? "end" : dialLost ? "lost" : "fail";
                    toDialer(Json.obj("t", "ended", "call", call, "why", why));
                    dropCall();
                    finishDial(why);
                } else {
                    lostCheck(now);
                }
                break;
            case OUT:
                if (s == IDLE) {
                    toDialer(Json.obj("t", "ended", "call", call, "why", endWhy));
                    finishDial(dialLost ? "lost" : endWhy);
                } else {
                    lostCheck(now);
                }
                break;
            default:
                break;
        }
    }

    /** 外からの打ち切り（係が止まる時など）。残している線は bye（why）・折り返しは発信だけ切って終わる。 */
    public synchronized void abort(String why) {
        if (st == St.DONE) return;
        if (st == St.LINGER) {
            dropLinger(why);
            return;
        }
        if (st == St.DIAL) {
            toDialer(Json.obj("t", "no", "why", "fail"));
            for (int k = 0; k < up.length; k++) if (k != dialer && up[k]) fx.send(k, Json.obj("t", "bye", "why", why));
            finishDial(why);
            return;
        }
        if (st == St.CALLING || st == St.OUT) {
            toDialer(Json.obj("t", "ended", "call", call, "why", why));
            dropCall();
            finishDial(why);
            return;
        }
        all(Json.obj("t", "ended", "call", call, "why", why));
        finish(why);
    }

    private boolean anyUp() {
        for (boolean u : up) if (u) return true;
        return false;
    }

    private void all(Map<String, Object> m) {
        for (int k = 0; k < up.length; k++) if (up[k]) fx.send(k, m);
    }

    private void toDialer(Map<String, Object> m) {
        if (dialer >= 0 && up[dialer]) fx.send(dialer, m);
    }

    private void closeAll() {
        for (int k = 0; k < up.length; k++) {
            if (up[k]) fx.closePc(k);
            up[k] = false;
        }
    }

    /** 出した発信だけを切る（1回だけ）。 */
    private void dropCall() {
        dropCall(false);
    }

    /** byLost＝線が切れて DIAL_LOST_MS 経った分（lostCheck）だけ true。 */
    private void dropCall(boolean byLost) {
        if (dropped) return;
        dropped = true;
        fx.dropDial(byLost);
    }

    /** 線が切れて DIAL_LOST_MS 経ったら、出した発信を切る。 */
    private void lostCheck(long now) {
        if (dialLost && lostAt >= 0 && now - lostAt > DIAL_LOST_MS) dropCall(true);
    }

    /**
     * 着信の終わり。wire＝ended の why・why＝done の訳。残せる終わり方なら cb の受け手の線を残す（ended に keep）:
     * missed・gone・answer-failed＝繋がっている受け手ぜんぶ／end＝出ていた受け手だけ。rejected・phone・打ち切りでは残さない。
     * 電話の様子（lastCs）は callState で見た今の物のまま（answer-failed の時は鳴っているかもしれない）。
     */
    private void over(String wire, String why, long now) {
        boolean every = wire.equals("missed") || wire.equals("gone") || wire.equals("answer-failed");
        boolean[] keep = new boolean[up.length];
        boolean any = false;
        for (int k = 0; k < up.length; k++) {
            if (!up[k]) continue;
            keep[k] = cb[k] && (every || (wire.equals("end") && k == winner));
            any |= keep[k];
            fx.send(k, keep[k] ? Json.obj("t", "ended", "call", call, "why", wire, "keep", (long) KEEP_SEC)
                    : Json.obj("t", "ended", "call", call, "why", wire));
        }
        if (!any) {
            finish(why);
            return;
        }
        st = St.LINGER;
        lingerAt = now;
        if (guarded) fx.audioStop();
        for (int k = 0; k < up.length; k++) {
            if (up[k] && !keep[k]) {
                fx.closePc(k);
                up[k] = false;
            }
        }
        fx.done(why, winner);
    }

    private void finish(String why) {
        st = St.DONE;
        if (guarded) fx.audioStop();
        closeAll();
        fx.done(why, winner);
    }

    /** 発信の前（DIAL）にやめる。頼んだ線は m を送って閉じる（m＝null なら送らない）。ほかの残した線があれば LINGER へ戻る。 */
    private void dialFail(Map<String, Object> m, String why) {
        int d = dialer;
        if (m != null) toDialer(m);
        if (dialGuarded) fx.audioStop();
        if (up[d]) {
            fx.closePc(d);
            up[d] = false;
        }
        dialer = -1;
        go = false;
        ticket = 0;
        dialGuarded = false;
        st = anyUp() ? St.LINGER : St.DONE;
        fx.dialDone(why, d);
    }

    /** 発信を出した後（CALLING・OUT）か打ち切りの終わり。 */
    private void finishDial(String why) {
        st = St.DONE;
        if (dialGuarded) fx.audioStop();
        closeAll();
        fx.dialDone(why, dialer);
    }
}
