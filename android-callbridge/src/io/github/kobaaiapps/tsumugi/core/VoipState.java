package io.github.kobaaiapps.tsumugi.core;

/**
 * ほかのアプリ（LINE）の通話の様子を、Session に渡す電話の様子（Session.IDLE・RING・OFFHOOK）へ直す（設計メモ（非公開） の 6・Android に頼らない・試験 test/VoipTest.java）。
 * 係が見回りのたびに3つを読んで feed する:
 *   note＝その通話の知らせ（VoipNote.Kind・読めなかった回は null）／mode＝AudioManager の mode（3＝MODE_IN_COMMUNICATION）／
 *   rec＝そのアプリの uid の取り込みが開いているか（こちらの取り出しは数えない）。
 * 決め方:
 *   - 着信の知らせがある間は RING（アプリが鳴っている間に先回りしてマイクを開く・mode を 3 にしても「回線の電話で出た」と見ない＝査読 重要5）。
 *   - そうでなく、通話中の知らせ、または「mode＝3 かつ取り込みあり」→ OFFHOOK。どれも無い → IDLE。
 *   - IDLE は QUIET_MS 続いてから返す（知らせの差し替え・mode の一瞬の戻りで終わりにしない）。それまでは前の値。
 *   - 話している間に「知らせ」と「音（mode＝3 かつ取り込み）」の両方を1度でも見た後は、片方だけが HALF_MS 続いたら終わり（片方だけ見ていると取りこぼす）。
 *     0.5.7 からは、この決まりが効くのは「知らせは残り音だけ消えた」時だけ（知らせが消えた時は下の GONE_MS で終わる）。
 *     両方を見ていない通話（アプリが mode を替えない等）は、片方でもあれば話している（勝手に終わらせない）。
 *   - 知らせを読めない回（null）は、前に読めた物が続いていると見る。HALF_MS 続けて読めなければ知らせは無い物とし、音だけで決める。
 *   - 0.5.7（回線の電話の実機 11/26: 相手が切ってから受け手が閉じるまで 4〜7 秒）: 話している間に通話中の知らせを見た後、その知らせが消えて
 *     （note＝NONE を読めた回・同じアプリの通話中もどこにも無い）GONE_MS 続いたら、音の様子・QUIET_MS を待たずに IDLE（相手が先に切った）。
 *     音がまだ残っていても終わりと見る（LINE が切れた後もしばらく mode・マイクを持つ・残っていた時の［終了］は後始末が確かめる）。
 *   - 0.5.14（audioTalk＝通話中の知らせを出さないアプリ・Telegram＝段0-b）: 出た後は通話の知らせが消える＝音の形だけで決める。
 *     mode＝3 の間は OFFHOOK（そのアプリの取り込み rec は要らない＝実機で shell から uid つきで見えるか確かめていない）・普通に戻ったら QUIET_MS で IDLE。
 *     鳴らす前に回線の電話が話していない事（canRing＝mode が普通か呼び出し音）を確かめてから取り次ぐ＝取り次ぎの間に mode が 3 になったのはそのアプリの物と見る。
 *     応答を押した（answered）後、着信の知らせが消えてから mode が 3 になるまで CONNECT_MS は鳴っている扱い（繋がりかけを「相手がやめた」と見ない）。
 */
public final class VoipState {
    public static final int MODE_NORMAL = 0, MODE_RINGTONE = 1, MODE_IN_COMMUNICATION = 3;
    public static final long QUIET_MS = 2000, HALF_MS = 8000;
    /** 通話中の知らせが消えてから「相手が切った」と見るまで（知らせの出し直しの一瞬で終わりにしない・0.5.7）。 */
    public static final long GONE_MS = 500;
    /** audioTalk: 応答を押してから音の形が通話になるのを待つ長さ（押せたかの確かめ 2 回分＝VoipCall.PRESS_CHECK_MS×2・0.5.14）。 */
    public static final long CONNECT_MS = 8000;

    private final boolean audioTalk;
    private VoipNote.Kind lastNote = VoipNote.Kind.NONE;
    private long unreadSince = -1, halfSince = -1, idleSince = -1, goneSince = -1, answeredAt = -1;
    private boolean bothSeen, sawOngoing, goneEnd;
    private int out = Session.IDLE;

    public VoipState() {
        this(false);
    }

    /** audioTalk＝通話中の知らせを出さないアプリ（表 VoipApps の TALK_AUDIO・0.5.14）。 */
    public VoipState(boolean audioTalk) {
        this.audioTalk = audioTalk;
    }

    /** 応答を押した（押す前に呼ぶ・audioTalk の時だけ効く）。now＝起動からの ms。 */
    public synchronized void answered(long now) {
        answeredAt = now;
    }

    /**
     * 鳴らしてよいか（鳴らす前の確かめ・査読 致命2）: 回線の電話がもう話している（そのアプリの通話中の知らせ・そのアプリの取り込み・
     * mode が普通でも呼び出し音でもない＝ほかのアプリの通話や SIM の通話・Telecom が話している）なら取り次がない
     * （混ぜ場は uid で掛かる＝回線の電話で話している方の通話のマイクまですり替わる）。
     */
    public static boolean canRing(boolean ongoingNote, int mode, boolean rec, int telecom) {
        return !ongoingNote && !rec && (mode == MODE_NORMAL || mode == MODE_RINGTONE) && telecom != Session.OFFHOOK;
    }

    /**
     * 電話の着信の知らせ（PHONE_STATE の RINGING）が、電話（SIM）でない通話アプリだけの物か（0.5.6・回線の電話の実機 11/26）。
     * LINE など Telecom に self-managed の口を持つアプリの通話でも RINGING が届く＝電話の道が Telecom の応答で LINE に出てしまい、相手の声が取れなかった。
     * inCall＝TelecomManager.isInCall（self-managed も数える）・managed＝isInManagedCall（SIM など managed の通話だけ）・
     * simRinging＝SIM のどれかが鳴っているか（電話網の側の様子・Ver.simRinging）。読めなかった物は null。
     * SIM でないと言えるのは「通話はある・managed の通話は1本も無い・SIM が鳴っているとは出ていない」時だけ。
     * inCall か managed が読めない・通話が1本も見えない・SIM が鳴っている時は SIM と見る（SIM の着信を落とさない）。
     */
    public static boolean otherAppRing(Boolean inCall, Boolean managed, Boolean simRinging) {
        return Boolean.TRUE.equals(inCall) && Boolean.FALSE.equals(managed) && !Boolean.TRUE.equals(simRinging);
    }

    /** 1回ぶんを渡して、Session へ渡す様子を返す。now＝起動からの時間（ms）。 */
    public synchronized int feed(VoipNote.Kind note, int mode, boolean rec, long now) {
        VoipNote.Kind n;
        if (note == null) {
            if (unreadSince < 0) unreadSince = now;
            n = now - unreadSince >= HALF_MS ? VoipNote.Kind.NONE : lastNote;
        } else {
            unreadSince = -1;
            lastNote = note;
            n = note;
        }
        // 相手が先に切った（0.5.7）: 読めた回で、見ていた通話中の知らせが無い。話している（OFFHOOK）時だけ・GONE_MS 続いたら即 IDLE
        if (note == VoipNote.Kind.ONGOING) sawOngoing = true;
        if (note == VoipNote.Kind.NONE && sawOngoing && out == Session.OFFHOOK) {
            if (goneSince < 0) goneSince = now;
            if (now - goneSince >= GONE_MS) {
                goneEnd = true;
                out = Session.IDLE;
                return out;
            }
        } else if (note != null) {
            goneSince = -1;
        }
        boolean byNote = n == VoipNote.Kind.ONGOING;
        boolean byAudio = mode == MODE_IN_COMMUNICATION && (rec || audioTalk);
        int raw;
        if (n == VoipNote.Kind.RINGING) {
            halfSince = -1;
            raw = Session.RING;
        } else if (audioTalk && !byNote && !byAudio && out == Session.RING && answeredAt >= 0 && now - answeredAt < CONNECT_MS) {
            // 応答を押した後の繋がりかけ（着信の知らせは消えた・音の形はまだ通話でない）＝鳴っている扱いのまま（0.5.14）
            halfSince = -1;
            raw = Session.RING;
        } else if (byNote || byAudio) {
            if (byNote && byAudio) bothSeen = true;
            raw = Session.OFFHOOK;
            if (bothSeen && byNote != byAudio) {
                if (halfSince < 0) halfSince = now;
                if (now - halfSince >= HALF_MS) raw = Session.IDLE;
            } else {
                halfSince = -1;
            }
        } else {
            halfSince = -1;
            raw = Session.IDLE;
        }
        if (raw == Session.IDLE && out != Session.IDLE) {
            if (idleSince < 0) idleSince = now;
            if (now - idleSince < QUIET_MS) return out;
        } else {
            idleSince = -1;
        }
        out = raw;
        return out;
    }

    /** 話している間に、知らせと音の両方を見たか（記録用）。 */
    public synchronized boolean bothSeen() {
        return bothSeen;
    }

    /** 終わりを「通話中の知らせが消えた（相手が先に切った）」で決めたか（0.5.7・後始末が LINE のマイクを放すのを長めに待つ）。 */
    public synchronized boolean goneEnd() {
        return goneEnd;
    }

    /** 通話中の知らせが消えて、相手が切ったと見るのを待っている所か（見回りが GONE_MS で起き直す・0.5.7）。 */
    public synchronized boolean goneWaiting() {
        return goneSince >= 0 && out == Session.OFFHOOK;
    }
}
