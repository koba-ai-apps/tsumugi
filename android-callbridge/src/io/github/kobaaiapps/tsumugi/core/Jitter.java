package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * 鳴らす側の溜まり（受け手が回線の声を鳴らす前に通す）。Android に頼らない。
 * 20ms の枠を受け、start 枠（既定 3＝60ms）溜まってから出し始める。max 枠（既定 10＝200ms）を越えて溜まったら、
 * start 枠まで古い枠を捨てて追いつく（遅れを溜めない）。足りない時は無音（μ-law の 0）を返し、また start 枠まで溜める。
 * 鳴らす糸が 20ms ごとに take、読む糸が届くたびに put（全部 synchronized）。
 */
public final class Jitter {
    public static final int START = 3, MAX = 10;
    private static final byte[] SILENCE = new byte[Pcm.FRAME];   // μ-law は 1 標本 1 バイト＝20ms は 320 バイト

    static {
        Arrays.fill(SILENCE, (byte) 0xFF);   // μ-law の 0
    }

    private final int start, max;
    private final ArrayDeque<byte[]> q = new ArrayDeque<>();
    private boolean filling = true, started;
    private long got, dropped, shortage;

    public Jitter() {
        this(START, MAX);
    }

    public Jitter(int start, int max) {
        this.start = Math.max(1, start);
        this.max = Math.max(this.start, max);
    }

    /** 届いた音（20ms＝320 バイトずつに割って入れる。端数・0 バイトは捨てる＝溜まりは枠の数で数えるので長さをそろえる）。 */
    public synchronized void put(byte[] ulaw) {
        for (int off = 0; ulaw != null && off + Pcm.FRAME <= ulaw.length; off += Pcm.FRAME) {
            got++;
            q.addLast(off == 0 && ulaw.length == Pcm.FRAME ? ulaw : Arrays.copyOfRange(ulaw, off, off + Pcm.FRAME));
            if (q.size() > max) {
                while (q.size() > start) {
                    q.removeFirst();
                    dropped++;
                }
            }
        }
        if (filling && q.size() >= start) filling = false;
    }

    /** 次に鳴らす枠（足りない時は 20ms の無音）。 */
    public synchronized byte[] take() {
        if (filling || q.isEmpty()) {
            filling = true;   // 切れた＝また start 枠まで溜める
            if (started) shortage++;
            return SILENCE.clone();
        }
        started = true;
        return q.removeFirst();
    }

    /** 今溜まっている枠の数。 */
    public synchronized int size() {
        return q.size();
    }

    /** 受けた枠の数（20ms に割った後の数）。 */
    public synchronized long got() {
        return got;
    }

    /** 追いつくために捨てた枠の数。 */
    public synchronized long dropped() {
        return dropped;
    }

    /** 足りずに無音を返した数（鳴らし始める前の溜めは数えない）。 */
    public synchronized long shortage() {
        return shortage;
    }
}
