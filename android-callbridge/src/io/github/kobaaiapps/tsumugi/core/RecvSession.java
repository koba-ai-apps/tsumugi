package io.github.kobaaiapps.tsumugi.core;

import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 受け手の側の1本の線の着信の進み方（Session の受け手版・PC の受け手 pc/callbridge_pc.py と同じ振る舞い）。Android に頼らない。
 *
 *   NAMED     名乗りが通った。ring を待つ（probe・ping には pong・10 秒で ring が来なければ閉じて席を空ける）。
 *   RINGING   鳴っている。使う人の「出る」「切る」を待つ。
 *   ANSWERING 「出る」を押した（answer を送った）。回線の active を待つ。
 *   ACTIVE    話している（音の枠を流す）。
 *   REJECTING 鳴っている時に「切る」を押した（reject を送った）。回線の ended を待つ。
 *   HANGING   話している時に「切る」を押した（hangup を送った）。回線の ended を待つ。
 *   LINGER    着信は終わった（keep の付いた ended）。席は空けて、線だけ残して「折り返せる」（PROTOCOL-dial.md）。
 *             ping に pong・bye で閉じる・keep＋5 秒で自分から閉じる。席は取らない（新しい着信は普通に受ける）。
 *   DIAL      ［折り返す］を押した（redial・席を取り直して dial を送った）。回線の dialing か no を待つ（DIAL_MS）。
 *   CALLING   dialing が来た（回線が発信した）。active を待つ（CALLING_MS）。
 *   OUT       折り返しの通話（音の枠を流す）。切る＝hangup で HANGING へ。
 *   DONE      終わり（線は閉じる）。
 *
 * 状態ごとの締め切り（PC の受け手と同じ）: 鳴っている 3 分・answer の後 45 秒・reject／hangup の後 10 秒。過ぎたら片付けて線を閉じる。
 * 受け手だけの締め切り: 名乗りの後 ring まで 10 秒（NAMED_MS・席を取るので）。
 * 受け手は1度に1つの着信だけ（Slot）。名乗りが通って ring を待っている線も席を取る（Slot.busy＝2本目の回線の名乗りは no busy）。
 * ほかが鳴っている・話している時の ring には no busy。
 * 手を動かすのは Fx（Android 側が実装・塞がない事）。全部 synchronized。Fx の中から RecvSession を呼び返さない。
 * Fx が例外を投げても進み方は止めない（1つずつ拾って捨てる）。終わる時は先に席を空ける。
 */
public final class RecvSession {
    public enum St { NAMED, RINGING, ANSWERING, ACTIVE, REJECTING, HANGING, LINGER, DIAL, CALLING, OUT, DONE }

    public static final long RING_MS = 180000, ANSWER_MS = 45000, CUT_MS = 10000;
    /** 折り返し: dial を送ってから dialing か no まで・dialing から active まで・残している線を keep から更に待つ長さ。 */
    public static final long DIAL_MS = 10000, CALLING_MS = 15000, LINGER_SLACK_MS = 5000;
    /**
     * 受け手からかける（0.4b・out）: ［かける］を押してから dialing か no まで。中継が回線を探して呼ぶ間（D の答え・最長 15 秒）と、
     * 回線が確かめて発信するまで（最長 8 秒ほど）を足した長さ。
     */
    public static final long OUT_DIAL_MS = 30000;
    /** 回線の言う keep（秒）の上限（変な値で線を長く残さない）。 */
    public static final long KEEP_MAX_SEC = 600;
    /** 名乗りが通ってから ring が来るまでの締め切り（ping・probe だけ流し続けて席を取り続けられないように）。 */
    public static final long NAMED_MS = 10000;
    /** これだけ何も来なければ線が切れたと見る（回線は 5 秒ごとに ping）。 */
    public static final int DEAD_MS = 15000;
    /** 繋ぎ直しを待つ長さの上限（ring の back・秒）と、回線の待ち（back）に足す余裕（回線が切れたと気づくのは受け手より最大 DEAD_MS 遅い）。 */
    public static final long BACK_MAX_SEC = 120, BACK_SLACK_MS = 20000;

    public interface Fx {
        /** 回線へ送る（RecvLink.send＝積むだけ）。 */
        void send(Map<String, Object> msg);

        /** 鳴らす（着信の画面・呼び出し音・振動）。who＝誰から（連絡先の名前か「下4桁 1234」・表示できる字だけ）・line＝回線の名前。 */
        void ring(String who, String line);

        /** 鳴らす（核はこちらを呼ぶ）。cb＝この着信は折り返せる（ring の cb）。既定は今の ring(who, line)。 */
        default void ring(String who, String line, boolean cb) {
            ring(who, line);
        }

        /** 鳴り止む。 */
        void ringStop();

        /** 話し始め（active が来た＝音の枠を流し始める）。 */
        void audioStart();

        /**
         * 話し終わり（音とマイクを止める）。**「出る」（answer）の後は、どの終わり方でも必ず1回呼ぶ**
         * （active の前に終わった時＝audioStart が来ていなくても呼ぶ。Android 側は［出る］の時点でマイクの係を始めるため）。
         */
        void audioStop();

        /** 線を閉じる（RecvLink.close）。 */
        void close();

        /**
         * 鳴った着信が終わった（画面の言葉）。how と why:
         * ended＝回線が終わりと言った（why＝end・missed・rejected・gone・answer-failed ほか・表示できる字だけ）／taken＝ほかが出た（why＝pc・phone・end）／
         * lost＝線が切れた／timeout＝締め切りを過ぎた（why＝その時の状態）／stop＝外から止めた（why＝訳）。
         */
        void done(String how, String why);

        /**
         * 着信は終わったが、線を残して折り返せる（keep の付いた ended）。why＝ended の why（missed・gone・answer-failed・end）・sec＝残す秒。
         * 席はもう空いている・ringStop／audioStop は済み。画面は「出られませんでした ○○」と［折り返す］（残りは lingerLeft）。
         * 既定は今の done("ended", why)（折り返しを知らない Android 側でも画面は今まで通り閉じる）。
         */
        default void linger(String why, long sec) {
            done("ended", why);
        }

        /** 残していた線が終わった（［折り返す］を消す）。how＝bye（why＝ring・time・other ほか）・timeout（why＝linger）・lost・stop（why＝訳）。 */
        default void lingerEnd(String how, String why) {
        }

        /**
         * ［折り返す］の後に回線が no wait（今は出来ないが少し待てば折り返せる）と言った。線は閉じず、席は空け、audioStop は済み。
         * why＝最初の linger の why・sec＝残りの秒。画面は「折り返せる」に戻し、Words.dialRefused("wait") を添える。既定は linger(why, sec)。
         */
        default void dialWait(String why, long sec) {
            linger(why, sec);
        }

        /** 回線が発信した（dialing）。who＝相手の名前か下4桁。画面は「○○ へ発信中」。 */
        default void dialing(String who) {
        }

        /** 折り返しの細かい様子（state・取れる回線だけ）: alerting＝呼び出し中・answered＝相手が出た。 */
        default void dialState(String s) {
        }

        /**
         * 折り返しが終わった。how と why: no＝回線が断った（why＝deny・rule・busy・gone・rate・fail）／ended＝回線が終わりと言った（why＝end・busy-there・noanswer・lost・fail ほか）／
         * bye（why）／lost＝線が切れた／timeout（why＝dial・calling・hanging）／stop（why＝訳）。言葉は Words.dialEnded。
         */
        default void dialEnd(String how, String why) {
        }

        /**
         * 回線が自分の待ちの宛先とこの受け手からの発信の許しを伝えた（me・0.4b）。out＝許している（fp＝回線の宛先 64 桁）／false（fp は ""＝忘れる）。
         * Android 側は覚えて「かける」を出す・消す（Line.withMe）。
         */
        default void me(String fp, boolean out) {
        }

        /**
         * 0.5.13（段C）: 回線がこの受け手に連絡先を見せるか（me の book）。on なら fp＝回線の宛先（受け手は検索の線を呼べる）・切なら fp は ""。
         * 既定は何もしない（検索の画面は画面の作り直しの時）。
         */
        default void book(String fp, boolean on) {
        }

        /**
         * 0.5.9 ②: 回線が繋ぎ方を頼んだ（direct＝直に・false＝中継ごし）。替えて答え（{"t":"via","ok":true,"via":…,"h":…,"q":…} か
         * {"t":"via","ok":false,"why":"net"}）を返す。鍵の中から呼ばれる＝塞がない（待ちの係の組み直しは裏で）。既定は古い受け手と同じ（替えない）。
         */
        default Map<String, Object> via(boolean direct) {
            return Json.obj("t", "via", "ok", false, "why", "old");
        }

        /** 話している間に線が切れ、回線からの繋ぎ直しを待ち始めた（0.5.4）。今の線は使わない（送る物は捨てる）。画面は「つなぎ直しています」。 */
        default void away() {
        }

        /** 繋ぎ直しの線で話すに戻った（0.5.4）。呼ぶ側が新しい線を送り先にする。 */
        default void back() {
        }
    }

    /**
     * 受け手の1度に1つの着信（全部の線で1つを分け合う）。Book.busy() もこれを見る。
     * 席は3種類: 鳴っている・話している着信（current）／名乗りが通って ring を待っている線（RecvSession を作った時に座る）／
     * 名乗りの途中で前もって取った席（reserve＝RecvLink.Book.seat から・次に作る RecvSession の席に替わる・使わなければ release）。
     */
    public static final class Slot {
        private RecvSession cur;
        private final Set<RecvSession> named = new HashSet<>();
        private int held;

        /** 鳴っている・話している着信があるか、名乗りの通った線が ring を待っているか、前もって取った席がある。 */
        public synchronized boolean busy() {
            return cur != null || !named.isEmpty() || held > 0;
        }

        /** 今の着信（無ければ null）。画面の「出る」「切る」はこれへ。 */
        public synchronized RecvSession current() {
            return cur;
        }

        /** 空いていれば前もって席を取る（true）。RecvLink.Book.seat の中身に使う。 */
        public synchronized boolean reserve() {
            if (busy()) return false;
            held++;
            return true;
        }

        /** reserve で取った席を返す（RecvLink.Book.unseat の中身に使う）。 */
        public synchronized void release() {
            if (held > 0) held--;
        }

        /** 受け手からかける線（out）: 前もって取った席（reserve）をこの発信の席に替える。取っていなければ空いている時だけ。 */
        synchronized boolean seatOut(RecvSession s) {
            if (held > 0) {
                held--;
            } else if (busy()) {
                return false;
            }
            if (cur != null && cur != s) {
                return false;
            }
            cur = s;
            return true;
        }

        synchronized void sit(RecvSession s) {
            if (held > 0) held--;   // 前もって取った席は、この線の席に替わる
            named.add(s);
        }

        synchronized boolean take(RecvSession s) {
            if (cur != null && cur != s) return false;
            named.remove(s);
            cur = s;
            return true;
        }

        /** 折り返しで席を取り直す（どの席も空いている時だけ＝別の着信が鳴っている・名乗りの途中なら取れない）。 */
        synchronized boolean retake(RecvSession s) {
            if (busy()) return false;
            cur = s;
            return true;
        }

        synchronized void free(RecvSession s) {
            named.remove(s);
            if (cur == s) cur = null;
        }
    }

    private final Fx fx;
    private final Slot slot;
    public final Line line;
    private St st = St.NAMED;
    private long at;
    private String call = "", who = "", app = "";
    /**
     * 繋ぎ直し（0.5.4・ring の back）: 話している間に線が切れたら、backMs＋BACK_SLACK_MS の間は終わらずに回線からの繋ぎ直しを待つ（away）。
     * 0＝今まで通りすぐ終わる（SIM・古い回線）。
     */
    private long backMs, awayAt;
    private boolean away;
    private boolean ringing, talk, rang, cb, toll, lingered, redialed;
    /** 受け手からかけた発信（0.4b・out）。 */
    private boolean out;
    private long keepMs, lingerStart;
    private String lingerWhy = "end";

    public RecvSession(Fx fx, Slot slot, Line line, long now) {
        this.fx = fx;
        this.slot = slot;
        this.line = line;
        this.at = now;
        slot.sit(this);
    }

    private RecvSession(Fx fx, Slot slot, Line line, long now, boolean out) {
        this.fx = fx;
        this.slot = slot;
        this.line = line;
        this.at = now;
        this.out = out;
    }

    /**
     * 受け手からかける（0.4b・PROTOCOL-dial.md「段B」）。席（呼ぶ側が reserve で取った物）をこの発信に替えて、dial を送る
     * （線がまだ無ければ Fx.send は呼ぶ側が溜めておき、線が出来たら流す）。席が取れなければ null。
     * call＝この頼みの印（16 進 1〜32 桁＝履歴の行からなら着信の印・番号を打った時は呼ぶ側が新しく作る）・num＝番号（履歴の行からなら ""）・
     * name＝相手の名前（画面と回線の記録に出す・無ければ ""）。この後は 0.4a の折り返しと同じ（dialing → active → ended）で、終わる時に必ず audioStop・dialEnd。
     * 回線へ届かなかった時（中継の NO・名乗りを断った）は呼ぶ側が failed(訳) で閉じる。
     */
    public static RecvSession out(Fx fx, Slot slot, Line line, String call, String num, String name, long now) {
        RecvSession s = new RecvSession(fx, slot, line, now, true);
        if (!slot.seatOut(s)) return null;
        synchronized (s) {
            s.call = call == null ? "" : call;
            String n = Line.clean(name, 40);
            s.who = n;
            s.redialed = true;
            s.talk = true;
            s.set(St.DIAL, now);
            Map<String, Object> m = Json.obj("t", "dial", "call", s.call);
            if (num != null && !num.isEmpty()) m.put("num", num);
            if (!n.isEmpty()) m.put("name", n);
            s.send(m);
        }
        return s;
    }

    /** 受け手からかけた発信で、回線との線が出来た（dial を流した）。締め切り OUT_DIAL_MS はここから数え直す（中継に届くまでの時間で食わない・査読 軽微 g）。 */
    public synchronized void linked(long now) {
        if (out && st == St.DIAL) at = now;
    }

    /** 受け手からかけた発信（out）か。 */
    public synchronized boolean isOut() {
        return out;
    }

    /** 受け手からかけた発信で、回線へ届かなかった（中継の NO・名乗りを断った・線が出来ない）。why は Words.dialRefused の訳。 */
    public synchronized void failed(String why) {
        if (st == St.DONE) return;
        finish("no", why == null || why.isEmpty() ? "fail" : why);
    }

    public synchronized St state() {
        return st;
    }

    /** 話している（音の枠を受けて鳴らしてよい）。折り返しの通話も含む。 */
    public synchronized boolean talking() {
        return (st == St.ACTIVE && !away) || st == St.OUT;
    }

    /** この着信は折り返せる（ring に cb があった）。 */
    public synchronized boolean cb() {
        return cb;
    }

    /**
     * 着信のアプリの印（ring の app・11/25）: "line"＝LINE の通話（画面に LINE の札）。無い・知らない値は ""（SIM の電話と同じ見え方）。
     * ring を受けた時（fx.ring の前）に決まる。
     */
    public synchronized String app() {
        return app;
    }

    /**
     * ring の app から知っている値だけ残す（古い回線は送らない・知らない値は読み飛ばす＝PROTOCOL.md）。
     * 段4-0: 知っている値＝表 VoipApps の線の印（line・whatsapp・wabiz・telegram・messenger）。画面の札は今は LINE だけ（ほかは画面の作り直しの時）。
     */
    public static String appOf(Map<String, Object> m) {
        String a = Json.str(m, "app");
        return VoipApps.byId(a) != null ? a : "";
    }

    /** 折り返すと通話料がかかる番号（ring に cb と toll があった・PROTOCOL-dial.md）。［折り返す］の所に Words.toll()。 */
    public synchronized boolean toll() {
        return toll;
    }

    /** 折り返せる残りの秒（残していなければ 0）。画面の「折り返せます（あと N 秒）」。 */
    public synchronized long lingerLeft(long now) {
        if (st != St.LINGER) return 0;
        return Math.max(0, (at + keepMs - now + 999) / 1000);
    }

    /** この着信の印（ring の call・受け手からかけた発信では送った印）。 */
    public synchronized String call() {
        return call;
    }

    /** 誰から（ring の name）。 */
    public synchronized String who() {
        return who;
    }

    private void set(St s, long now) {
        st = s;
        at = now;
    }

    // ---- Fx を1つずつ包む（Android 側の失敗で進み方・席を止めない）

    private void send(Map<String, Object> m) {
        try { fx.send(m); } catch (RuntimeException ignored) { }
    }

    private void close() {
        try { fx.close(); } catch (RuntimeException ignored) { }
    }

    /** 回線から届いた制御。 */
    public synchronized void msg(Map<String, Object> m, long now) {
        if (st == St.DONE) return;
        String t = Json.str(m, "t");
        if (t.equals("ping") || t.equals("probe")) {
            send(Json.obj("t", "pong"));
            return;
        }
        if (t.equals("via")) {   // 0.5.9: 繋ぎ方を頼まれた（直・中継ごし・どの様子でも受ける・札の通った線の中だけ）＝替えてすぐ答える
            String to = Json.str(m, "to");
            if (!to.equals("d") && !to.equals("r")) return;
            Map<String, Object> a = null;
            try { a = fx.via(to.equals("d")); } catch (RuntimeException ignored) { }
            send(a != null ? a : Json.obj("t", "via", "ok", false, "why", "old"));
            return;
        }
        if (t.equals("me")) {   // 回線の宛先と、この受け手からの発信の許し（0.4b・どの様子でも受ける・札の通った線の中だけ）
            boolean ok = Boolean.TRUE.equals(m.get("out")), book = Boolean.TRUE.equals(m.get("book"));
            String fp = Json.str(m, "fp");
            if ((ok || book) && !fp.matches("[0-9a-f]{64}")) return;   // 形の違う宛先は覚えない
            try { fx.me(ok ? fp : "", ok); } catch (RuntimeException ignored) { }
            try { fx.book(book ? fp : "", book); } catch (RuntimeException ignored) { }   // 0.5.13: 連絡先を見せるか（無ければ切）
            return;
        }
        if (st == St.LINGER) {   // 残している線: bye だけ見る（ほかは読み飛ばす）
            if (t.equals("bye")) finish("bye", why(m));
            return;
        }
        if (redialed) {
            outMsg(t, m, now);
            return;
        }
        if (t.equals("ring")) {
            if (st != St.NAMED) return;   // 同じ線の2つ目の ring は捨てる
            if (!slot.take(this)) {
                // ほかの着信が鳴っている・話している＝この着信は断る（回線はこの受け手抜きで続く・画面には出さない）
                send(Json.obj("t", "no", "why", "busy"));
                finish("busy", "busy");
                return;
            }
            call = cut(Json.str(m, "call"), 64);
            String n = Line.clean(Json.str(m, "name"), 40);
            who = n.isEmpty() ? "着信" : n;   // 印（画面は Words.whoShow）
            cb = Boolean.TRUE.equals(m.get("cb"));
            toll = cb && Boolean.TRUE.equals(m.get("toll"));
            app = appOf(m);
            backMs = Math.min(Math.max(Json.num(m, "back", 0), 0), BACK_MAX_SEC) * 1000L;
            set(St.RINGING, now);
            rang = true;
            ringing = true;
            try { fx.ring(who, line.name, cb); } catch (RuntimeException ignored) { }
            return;
        }
        if (!t.equals("active") && !t.equals("taken") && !t.equals("ended")) return;
        if (rang && m.containsKey("call") && !Json.str(m, "call").equals(call)) return;   // ほかの着信の言葉
        if (t.equals("active")) {
            if (st != St.ANSWERING) return;   // 「出る」の後だけ（「切る」の後の active で話すに戻らない）
            set(St.ACTIVE, now);
            try { fx.audioStart(); } catch (RuntimeException ignored) { }
        } else if (t.equals("taken")) {
            String by = Json.str(m, "by");
            finish("taken", by.equals("pc") || by.equals("phone") ? by : "end");
        } else {
            String why = why(m);
            long keep = Json.num(m, "keep", 0);
            if (rang && cb && keep > 0 && st != St.REJECTING) linger(why, Math.min(keep, KEEP_MAX_SEC), now);   // 断った着信は残さない
            else finish("ended", why.isEmpty() ? "end" : why);
        }
    }

    private static String why(Map<String, Object> m) {
        return Line.clean(Json.str(m, "why"), 24);
    }

    /** 着信の終わりの片付け（席を空ける・鳴り止む・音を止める）をして、線を閉じずに「折り返せる」へ。 */
    private void linger(String why, long sec, long now) {
        slot.free(this);
        stopRing();
        stopAudio();
        set(St.LINGER, now);
        lingerStart = now;
        lingerWhy = why.isEmpty() ? "end" : why;
        keepMs = sec * 1000;
        lingered = true;
        try { fx.linger(lingerWhy, sec); } catch (RuntimeException ignored) { }
    }

    /** 回線の no wait: 線は閉じず、席を空けて「折り返せる」へ戻る（残りの秒はそのまま・redial の後なので audioStop を1回）。 */
    private void backToLinger(long now) {
        slot.free(this);
        stopAudio();
        redialed = false;
        st = St.LINGER;
        at = lingerStart;
        try { fx.dialWait(lingerWhy, lingerLeft(now)); } catch (RuntimeException ignored) { }
    }

    /** 折り返しの間に回線から届いた言葉。dialing・active・state・ended は印（call）がちょうど合う物だけ受ける（no・bye は印を持たない）。 */
    private void outMsg(String t, Map<String, Object> m, long now) {
        boolean needCall = t.equals("dialing") || t.equals("active") || t.equals("state") || t.equals("ended");
        if (needCall && !Json.str(m, "call").equals(call)) return;
        if (t.equals("dialing")) {
            if (st != St.DIAL) return;
            String n = Line.clean(Json.str(m, "name"), 40);
            set(St.CALLING, now);
            try { fx.dialing(n.isEmpty() ? who : n); } catch (RuntimeException ignored) { }
        } else if (t.equals("no")) {
            if (st != St.DIAL) return;
            String why = why(m);
            if (why.equals("wait") && !out) backToLinger(now);
            else if (why.equals("wait")) finish("no", "busy");   // 受け手からかけた発信には戻る所が無い
            else finish("no", why);
        } else if (t.equals("active")) {
            if (st != St.CALLING) return;
            set(St.OUT, now);
            try { fx.audioStart(); } catch (RuntimeException ignored) { }
        } else if (t.equals("state")) {
            if (st != St.CALLING && st != St.OUT) return;
            String s = Json.str(m, "s");
            if (s.equals("alerting") || s.equals("answered")) try { fx.dialState(s); } catch (RuntimeException ignored) { }
        } else if (t.equals("ended")) {
            String why = why(m);
            finish("ended", why.isEmpty() ? "end" : why);
        } else if (t.equals("bye")) {
            finish("bye", why(m));
        }
    }

    /**
     * 使う人が［折り返す］を押した。残している時だけ・席が取れた時だけ効く（true）＝取れなければ何もしない（別の着信が来ている）。
     * dial（同じ印）を送る。この後は終わる時に必ず audioStop が来る（Android 側は［折り返す］の時点でマイクの係を起こしてよい）。
     */
    public synchronized boolean redial(long now) {
        if (st != St.LINGER) return false;
        if (!slot.retake(this)) return false;
        redialed = true;
        talk = true;
        set(St.DIAL, now);
        send(Json.obj("t", "dial", "call", call));
        return true;
    }

    /** 使う人が「出る」を押した。鳴っている時だけ効く（true）。この後は終わる時に必ず audioStop が来る。 */
    public synchronized boolean answer(long now) {
        if (st != St.RINGING) return false;
        set(St.ANSWERING, now);
        talk = true;
        stopRing();
        send(Json.obj("t", "answer"));
        return true;
    }

    /** 使う人が「切る」を押した（鳴っている時＝着信を断る・出た後＝切る）。効いたら true。 */
    public synchronized boolean cut(long now) {
        if (st == St.RINGING) {
            set(St.REJECTING, now);
            stopRing();
            send(Json.obj("t", "reject"));
            return true;
        }
        if (away) {
            // 線の無い間の［切る］＝この受け手は終える（回線は繋ぎ直しに来ても gone で断られて LINE を切る）
            finish("ended", "end");
            return true;
        }
        if (st == St.ANSWERING || st == St.ACTIVE || st == St.DIAL || st == St.CALLING || st == St.OUT) {
            set(St.HANGING, now);
            stopAudio();
            send(Json.obj("t", "hangup"));
            return true;
        }
        return false;
    }

    /**
     * 線が切れた（読めない・閉じた・15 秒なにも来ない）。話している着信で回線が繋ぎ直しを扱う（ring の back）なら、終わらずに待つ（away・0.5.4）:
     * 音の出し入れは止め（talking＝false）、fx.away。backMs＋BACK_SLACK_MS の内に back が来なければ tick が lost で終える。
     */
    public synchronized void lost() {
        if (st == St.DONE || away) return;
        if (st == St.ACTIVE && backMs > 0 && !out && !redialed) {
            away = true;
            awayAt = System.currentTimeMillis();
            try { fx.away(); } catch (RuntimeException ignored) { }
            return;
        }
        finish("lost", "");
    }

    /**
     * 回線 dev の着信 c へ繋ぎ直しを受けてよいか（RecvLink.Book.awaiting の中身）: 繋ぎ直しを扱う着信（ring の back）を話している時。
     * 受け手がまだ線切れに気づいていない（away でない）時も通す＝回線が先に気づいた（回線の電話の Wi-Fi が落ちた等・受け手には FIN が届かない・査読 致命1）。
     * 回線が resume を出すのは自分で線が切れたと決めた後だけ＝今の線はもう使えない。
     */
    public synchronized boolean awaiting(String c, String dev) {
        return resumable() && !call.isEmpty() && call.equals(c) && line.dev.equals(dev);
    }

    /** 繋ぎ直しを扱う着信を話している（待っている間も含む）。受け手の knock の席の確かめはこの間 resume の名乗りに任せる。 */
    public synchronized boolean resumable() {
        return st == St.ACTIVE && backMs > 0 && !out && !redialed;
    }

    /** 線が切れて繋ぎ直しを待っている（画面の「つなぎ直しています」）。 */
    public synchronized boolean away() {
        return away;
    }

    /**
     * 繋ぎ直しの線 link が来た（RecvLink.resume が合った）。その回線 dev のその着信 c を、繋ぎ直しを扱って話している時だけ効く（true・awaiting と同じ）:
     * 待っていたなら話すに戻し fx.back。まだ線切れに気づいていなかった時（回線が先に気づいた）は、今の線から link へ替える
     * （呼ぶ側が前の線を閉じる＝前の線の読む糸は lost を呼ばない）。呼ぶ側はこの後、link で run を回す。待ちを過ぎた・終わった後なら false（呼ぶ側は線を閉じる）。
     */
    public synchronized boolean back(RecvLink link, String c, String dev, long now) {
        if (!awaiting(c, dev)) return false;   // 名乗りの後に着信が入れ替わった・終わった（査読 軽微6）
        boolean was = away;
        away = false;
        at = now;
        reader = link;   // 前の線の読む糸は、終わっても lost を呼ばない（替わった線）
        if (was) {
            try { fx.back(); } catch (RuntimeException ignored) { }
        }
        return true;
    }

    /** 今この着信を読んでいる線（繋ぎ直しで替わる）。替わった前の線の読む糸が終わっても lost にしない。 */
    private RecvLink reader;

    /** 線 l の読む糸が終わった: それが今の線の時だけ lost（比べるのと lost を1つの鍵の中で・back との競り合いを塞ぐ＝再検査の軽微B）。 */
    private synchronized void lostFrom(RecvLink l) {
        if (reader == null || reader == l) lost();
    }

    /** 外から止める（係が止まる時など）。 */
    public synchronized void stop(String why) {
        if (st == St.DONE) return;
        finish("stop", why);
    }

    /** 締め切りの見張り（1 秒より細かく呼ぶ）。 */
    public synchronized void tick(long now) {
        if (away) {
            if (now - awayAt > backMs + BACK_SLACK_MS) finish("lost", "");   // 繋ぎ直しが来ない
            return;
        }
        long limit;
        switch (st) {
            case NAMED: limit = NAMED_MS; break;
            case RINGING: limit = RING_MS; break;
            case ANSWERING: limit = ANSWER_MS; break;
            case REJECTING:
            case HANGING: limit = CUT_MS; break;
            case LINGER: limit = keepMs + LINGER_SLACK_MS; break;
            case DIAL: limit = out ? OUT_DIAL_MS : DIAL_MS; break;
            case CALLING: limit = CALLING_MS; break;
            default: return;
        }
        if (now - at > limit) finish("timeout", st.name().toLowerCase(java.util.Locale.ROOT));
    }

    private void stopRing() {
        if (ringing) {
            ringing = false;
            try { fx.ringStop(); } catch (RuntimeException ignored) { }
        }
    }

    private void stopAudio() {
        if (talk) {
            talk = false;
            try { fx.audioStop(); } catch (RuntimeException ignored) { }
        }
    }

    private void finish(String how, String why) {
        st = St.DONE;
        away = false;
        slot.free(this);   // 先に席を空ける（後の Fx が何をしても、次の着信を受けられる）
        stopRing();
        stopAudio();
        close();
        if (redialed) {
            try { fx.dialEnd(how, why); } catch (RuntimeException ignored) { }
        } else if (lingered) {
            try { fx.lingerEnd(how, why); } catch (RuntimeException ignored) { }
        } else if (rang) {   // 鳴る前に終わった線（probe・断った ring）は画面に出さない
            try { fx.done(how, why); } catch (RuntimeException ignored) { }
        }
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    /**
     * 1本の線を読み回す（塞ぐ・終わるまで）: 制御は msg へ・音の枠は話している間だけ jit へ（ほかは捨てる）。
     * 15 秒なにも来なければ切れたと見る。締め切りは小さな糸が 0.5 秒ごとに見る。jit＝null なら音は捨てる。
     * どちらの糸も、思わぬ失敗（RuntimeException）は「線が切れた」として片付ける。
     */
    public void run(RecvLink link, final Jitter jit) {
        synchronized (this) {
            if (reader == null) reader = link;   // 最初の線（繋ぎ直しの線は back が先に決める）
        }
        final java.util.concurrent.atomic.AtomicBoolean reading = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread w = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 読む糸が終わっても、繋ぎ直しを待つ間は締め切りを見続ける（戻った後は新しい run の糸が見る）
                    while (state() != St.DONE && (reading.get() || away())) {
                        tick(System.currentTimeMillis());
                        Thread.sleep(500);
                    }
                } catch (InterruptedException e) {
                    // 読む糸が終わった
                } catch (RuntimeException e) {
                    lost();
                }
            }
        }, "recv-tick");
        w.setDaemon(true);
        w.start();
        try {
            while (state() != St.DONE && !link.isClosed()) {
                Wire.Frame f = link.read(DEAD_MS);
                if (f.type == Wire.AUDIO) {
                    if (jit != null && talking()) jit.put(f.body);
                } else {
                    msg(f.json(), System.currentTimeMillis());
                }
            }
        } catch (IOException | RuntimeException e) {
            // 切れた・読めない枠・15 秒なにも来ない・思わぬ失敗
        } finally {
            reading.set(false);
            lostFrom(link);   // 繋ぎ直しで替わった前の線の終わりは、今の線の切れではない
            if (!away()) w.interrupt();
        }
    }
}
