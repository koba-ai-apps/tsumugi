package io.github.kobaaiapps.tsumugi.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.Map;

/**
 * 送る側の待ち行列（受け手の側が使う・書く糸は1本＝take して線へ書く）。Android に頼らない。
 * 音の枠が上限を越えたら**古い音の枠から**捨てる（溜めて遅らせない）。制御（J）の枠は捨てない。
 * close() の後も、積んであった枠は take で出し切る（最後の no・pong を落とさない）。
 */
public final class SendQueue {
    /** 音の枠の上限の既定（20ms×10＝200ms）。 */
    public static final int MAX_AUDIO = 10;

    private final int maxAudio;
    private final LinkedList<byte[]> q = new LinkedList<>();
    private int audio, dropped;
    private boolean closed;

    public SendQueue(int maxAudio) {
        this.maxAudio = Math.max(1, maxAudio);
    }

    public synchronized void json(Map<String, Object> m) throws IOException {
        if (closed) return;
        q.add(Wire.pack(Wire.JSON, Json.write(m).getBytes(StandardCharsets.UTF_8)));
        notifyAll();
    }

    public synchronized void audio(byte[] ulaw) throws IOException {
        if (closed) return;
        q.add(Wire.pack(Wire.AUDIO, ulaw));
        audio++;
        if (audio > maxAudio) {
            for (Iterator<byte[]> it = q.iterator(); it.hasNext(); ) {
                if (it.next()[0] == Wire.AUDIO) {
                    it.remove();
                    audio--;
                    dropped++;
                    break;
                }
            }
        }
        notifyAll();
    }

    /** 次の枠（線へそのまま書ける形）。ms 待っても無ければ null・閉じて出し切った後も null。ms≦0＝来るまで待つ。 */
    public synchronized byte[] take(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (q.isEmpty()) {
            if (closed) return null;
            long left = ms <= 0 ? 0 : end - System.currentTimeMillis();
            if (ms > 0 && left <= 0) return null;
            wait(left);
        }
        byte[] f = q.removeFirst();
        if (f[0] == Wire.AUDIO) audio--;
        return f;
    }

    /** これ以上積まない（積んであった物は出し切る）。 */
    public synchronized void close() {
        closed = true;
        notifyAll();
    }

    public synchronized boolean closedAndEmpty() {
        return closed && q.isEmpty();
    }

    /** 捨てた音の枠の数。 */
    public synchronized int dropped() {
        return dropped;
    }

    public synchronized int size() {
        return q.size();
    }
}
