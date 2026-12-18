package io.github.kobaaiapps.tsumugi.core;

import java.io.Closeable;
import java.io.IOException;
import java.net.Socket;

/**
 * 合計の締め切り: ms の内に clear() されなければ線（socks）を閉じる（読みの時間切れは1回ごとなので、少しずつ送る相手に居座られないように）。
 * 核の中だけで使う。閉じたかは fired()。
 */
final class Deadline implements Closeable {
    private final Socket[] socks;
    private boolean cleared, fired;

    Deadline(long ms, Socket... socks) {
        this.socks = socks;
        final long end = System.nanoTime() + ms * 1000000L;   // 壁の時計が動いても（時刻合わせ）ずれない
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (Deadline.this) {
                    while (!cleared) {
                        long r = (end - System.nanoTime()) / 1000000L;
                        if (r <= 0) break;
                        try {
                            Deadline.this.wait(r);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (cleared) return;
                    fired = true;
                }
                for (Socket s : Deadline.this.socks) {
                    if (s != null) try { s.close(); } catch (IOException ignored) { }
                }
            }
        }, "deadline");
        t.setDaemon(true);
        t.start();
    }

    /** 間に合った（見張りを外す）。 */
    synchronized void clear() {
        cleared = true;
        notifyAll();
    }

    synchronized boolean fired() {
        return fired;
    }

    @Override
    public void close() {
        clear();
    }
}
