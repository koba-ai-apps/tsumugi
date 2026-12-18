package io.github.kobaaiapps.tsumugi.core;

/**
 * 0.5.17 カメラの守りを「通話の終わりまで残す」間の決め（Android に頼らない・試験 test/VoipTest.java・設計メモ（非公開））。
 * ビデオ通話と分かって回線の電話へ戻した時（VoipCall.videoBack・videoBeforeAnswer）、守りを外すと回線の電話のカメラが相手に映る（実機 11/28・Telegram）。
 * そのアプリの通話が終わるまで守りを残し、終わったら戻す。**終わりの見分けは「知らせ」と「音の形」の両方が消えて初めて**＝片方でも残れば残す（安全な側）。
 *
 * 続いている（KEEP）＝次のどれか。
 *   - ongoing＝そのアプリの通話中の知らせがある
 *   - ringing＝そのアプリの着信の知らせがある（残し始めから RING_MS の内だけ数える＝鳴りっぱなしの古い写しで残し続けない）
 *   - mode が 2（MODE_IN_CALL＝SIM で保留）か 3（MODE_IN_COMMUNICATION＝VoIP の通話）
 *   - rec＝そのアプリの取り込みが開いている
 *   - ringing か ongoing が null（読めない回＝控えを作り直している間など）
 * 全部消えた状態が QUIET_MS 続いたら END（それまでは KEEP・途中で1つでも戻ったら数え直し）。
 *
 * 猶予（GRACE_MS）: Telegram は出てから mode が 3 になるまで最長 8 秒（VoipState.CONNECT_MS）かかり、その間は知らせも音の形も無い。
 * 「通話の印」＝ongoing・mode 2/3・rec（ringing は含めない＝鳴っているだけでは通話とは言えない・回線の電話の人が出て着信の知らせが消えても、
 * Telegram は mode 3 までこの隙間がある）。通話の印を一度も見ていない間は、残し始めと最後に窓の内の ringing を見た時刻（lastRing）の
 * 遅い方から GRACE_MS（CONNECT_MS＋QUIET_MS）までは END にしない（早く戻すと回線の電話のカメラが映る）。
 * 上限（MAX_MS）: 残し始めから 4 時間で CAP（戻す）＝見分けが壊れた時の逃げ道（VoipCall.MAX_CALL_MS と同じ長さ）。
 * END・CAP の後の feed は同じ答えを返し続ける（戻すのは1回）。
 */
public final class CamKeep {
    public enum Act { KEEP, END, CAP }

    /** 全部の印が消えてから終わりと見るまで。 */
    public static final long QUIET_MS = 3000;
    /** 印を一度も見ていない間に END にしない長さ（Telegram の出てから mode 3 まで＋静けさ）。 */
    public static final long GRACE_MS = VoipState.CONNECT_MS + QUIET_MS;
    /** 鳴っているだけの印を数える長さ（残し始めから・VoipCall.MAX_RING_MS と同じ）。 */
    public static final long RING_MS = 120_000;
    /** 残す最長（残し始めから・VoipCall.MAX_CALL_MS と同じ）。 */
    public static final long MAX_MS = 4 * 3600_000L;

    private static final int MODE_IN_CALL = 2, MODE_IN_COMMUNICATION = 3;

    private final long born;
    private long quietSince = -1;
    private boolean seen;   // 通話の印（ongoing・mode 2/3・rec）を見たか（ringing では立てない）
    private long lastRing = -1;   // 窓の内の ringing を最後に見た時刻
    private Act last;   // END か CAP（決まった後は変えない）

    /** now＝残し始めた時刻（ms）。 */
    public CamKeep(long now) {
        this.born = now;
    }

    /** 通話の印（ongoing・mode 2/3・rec）を一度でも見たか（記録用・ringing では立たない）。 */
    public synchronized boolean seen() {
        return seen;
    }

    /**
     * ringing・ongoing＝そのアプリ（パッケージ）の着信・通話中の知らせがあるか（null＝読めない回＝残す）。
     * mode＝AudioManager の mode・rec＝そのアプリの uid の取り込み。
     */
    public synchronized Act feed(Boolean ringing, Boolean ongoing, int mode, boolean rec, long now) {
        if (last != null) return last;
        if (now - born >= MAX_MS) return last = Act.CAP;
        boolean ringSign = Boolean.TRUE.equals(ringing) && now - born < RING_MS;
        boolean callSign = Boolean.TRUE.equals(ongoing) || mode == MODE_IN_CALL || mode == MODE_IN_COMMUNICATION || rec;
        if (callSign) seen = true;
        if (ringSign) lastRing = now;
        if (callSign || ringSign || ringing == null || ongoing == null) {
            quietSince = -1;
            return Act.KEEP;
        }
        if (quietSince < 0) quietSince = now;
        if (now - quietSince >= QUIET_MS && (seen || now - Math.max(born, lastRing) >= GRACE_MS)) return last = Act.END;
        return Act.KEEP;
    }
}
