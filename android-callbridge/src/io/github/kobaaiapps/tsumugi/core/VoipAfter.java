package io.github.kobaaiapps.tsumugi.core;

/**
 * Session が終わった後の見張り（設計メモ（非公開） の 9・査読 致命1・致命4・Android に頼らない・試験 test/VoipTest.java）。
 * Session が DONE になっても、LINE はまだ鳴っている（出られなかった・断れなかった）・遅れて繋がる事がある。係はその知らせが消えるまで:
 *   - その鍵を「扱い終えた」と覚える＝同じ鍵の知らせが届き直しても受け手を鳴らし直さない（feed が FORGET を返すまで）。
 *   - 応答を押したのに話さないまま終わった通話が、**押してから HANG_WINDOW_MS の内に**通話中になったら1回だけ HANGUP
 *     （回線の電話のマイクで誰も居ない通話を続けない）。それより後・押せたか分からない時に通話中になったのは回線の電話の前の人が手で出た物かもしれない＝切らずに
 *     NOTIFY（回線の電話に「LINE が繋がっています」を1回・コードの査読 致命1／再検査の重要3）。
 * 知らせが QUIET_MS 続けて無い・MAX_MS を過ぎた → FORGET。読めない回（null）は待つ。
 */
public final class VoipAfter {
    public enum Act { WAIT, HANGUP, NOTIFY, FORGET }

    public static final long QUIET_MS = 2000, MAX_MS = 10 * 60_000L, HANG_WINDOW_MS = 15_000;

    private final long hangUntil;
    private final boolean tried;
    private final long born;
    private long goneSince = -1;
    private boolean seen;

    /**
     * pressedAt＝応答を押して通話中に替わるのを確かめた時刻（起動からの ms・-1＝押していない／確かめられなかった／後で切らない）。
     * tried＝応答を押そうとした（押せたか分からない時も）＝後で通話中になったら知らせる。
     */
    public VoipAfter(long pressedAt, boolean tried, long now) {
        this.hangUntil = pressedAt < 0 ? -1 : pressedAt + HANG_WINDOW_MS;
        this.tried = tried || pressedAt >= 0;
        this.born = now;
    }

    public synchronized Act feed(VoipNote.Kind k, long now) {
        if (now - born >= MAX_MS) return Act.FORGET;
        if (k == null) return Act.WAIT;
        if (k == VoipNote.Kind.NONE) {
            if (goneSince < 0) goneSince = now;
            return now - goneSince >= QUIET_MS ? Act.FORGET : Act.WAIT;
        }
        goneSince = -1;
        if (k == VoipNote.Kind.ONGOING && !seen) {
            seen = true;   // 1回だけ
            if (hangUntil >= 0 && now <= hangUntil) return Act.HANGUP;
            if (tried) return Act.NOTIFY;
        }
        return Act.WAIT;
    }
}
