package io.github.kobaaiapps.tsumugi.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * 中継（relay/relay.py・PROTOCOL-relay.md）との線の頭の1行（A・D・J・W）と、その答え（OK・NO <why>）。Android に頼らない。
 * 回線の側（Link）と受け手の側（RelayClient・RecvLink）の両方が使う。
 */
public final class Relay {
    private Relay() { }

    /** 中継の口の既定。 */
    public static final int PORT = 18782;
    /** D の答えを待つ長さ: 中継は居ない受け手を 3 秒待ち、knock の後は J を 10 秒待つ＋余裕。 */
    public static final int ANSWER_MS = 3000 + 10000 + 2000;
    /** 線の頭の1行・答えの1行の上限（LF を含む）。 */
    static final int LINE_MAX = 100;

    /**
     * 中継に断られた（NO offline・timeout・busy・rate・gone・full）。why＝その訳。
     * Link は D を送った後の失敗もこれに包む（late・lost・tls・name＝中継はもう受け手を呼んだかもしれない）。
     * 繋がらないのと同じ仲間（Link.Refused＝札が違う、とは別）＝呼ぶ側はその受け手を飛ばす（繋ぎ直さない）。
     */
    public static final class No extends IOException {
        public final String why;

        public No(String why) {
            super("中継に断られた: " + why);   // 記録
            this.why = why;
        }
    }

    /** 住所の決まり（Pc.allowedHost）を見てから TCP で繋ぐ。試験の時だけ、実際に繋ぐ先を Link.testHost へ替える。 */
    static Socket open(String host, int port, int timeoutMs) throws IOException {
        return open(host, port, timeoutMs, null);
    }

    /** via＝線を作る物（回線の待ちの線は Wi-Fi に結んだ物・Android の Network.getSocketFactory）。null なら普通の線。 */
    static Socket open(String host, int port, int timeoutMs, javax.net.SocketFactory via) throws IOException {
        if (!Pc.allowedHost(host)) throw new IOException("繋がない住所");
        String dial = Link.testHost != null ? Link.testHost : host;
        Socket raw;
        if (via == null) raw = new Socket();
        else {
            try {
                raw = via.createSocket();
            } catch (java.net.SocketException e) {   // 0.5.1: 結ぶのを断られた（外し道の無い VPN の EPERM）＝普通の切断と分ける
                throw new Unbound(e);
            }
        }
        try {
            raw.connect(new InetSocketAddress(dial, port), timeoutMs);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(timeoutMs);
            return raw;
        } catch (IOException | RuntimeException e) {
            try { raw.close(); } catch (IOException ignored) { }
            if (via != null && e instanceof java.net.SocketException && String.valueOf(e.getMessage()).contains("EPERM")) throw new Unbound(e);
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    /** 線を決まった網（Wi-Fi）に結べなかった（0.5.1・回線の電話の Tailscale は bypassable=false で EPERM）。呼ぶ側は普通の線で繋ぎ直す。 */
    public static final class Unbound extends java.net.SocketException {
        public Unbound(Exception cause) {
            super("網に結べない: " + cause.getMessage());   // 記録
            initCause(cause);
        }
    }

    /** first の答え: 先に TCP が繋がった線と、その住所。 */
    static final class Dialed {
        final Socket sock;
        final String host;

        Dialed(Socket sock, String host) {
            this.sock = sock;
            this.host = host;
        }
    }

    /**
     * 住所ぜんぶへ TCP だけを並行に繋ぎ、先に繋がった1本を返す（ほかは何も送らずに閉じる・遅れて繋がった物も閉じる）。
     * 頭の1行はまだ送らない＝呼ぶ側が1本にだけ D を送る（knock を住所の数だけ出さない）。どれも繋がらなければ IOException。
     */
    static Dialed first(java.util.List<String> hosts, final int port, final int timeoutMs) throws IOException {
        if (hosts.size() == 1) return new Dialed(open(hosts.get(0), port, timeoutMs), hosts.get(0));
        final Object lock = new Object();
        final Dialed[] won = new Dialed[1];
        final IOException[] err = new IOException[1];
        final int[] left = {hosts.size()};
        final boolean[] over = new boolean[1];
        for (final String h : hosts) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    Socket s = null;
                    try {
                        s = open(h, port, timeoutMs);
                        synchronized (lock) {
                            if (won[0] == null && !over[0]) {
                                won[0] = new Dialed(s, h);
                                s = null;
                            }
                        }
                    } catch (IOException e) {
                        synchronized (lock) {
                            if (err[0] == null) err[0] = e;
                        }
                    } finally {
                        if (s != null) try { s.close(); } catch (IOException ignored) { }
                        synchronized (lock) {
                            left[0]--;
                            lock.notifyAll();
                        }
                    }
                }
            }, "relay-tcp-" + h);
            t.setDaemon(true);
            t.start();
        }
        long end = System.currentTimeMillis() + timeoutMs + 1000L;
        synchronized (lock) {
            while (won[0] == null && left[0] > 0) {
                long r = end - System.currentTimeMillis();
                if (r <= 0) break;
                try {
                    lock.wait(r);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            over[0] = true;
            if (won[0] != null) return won[0];
            throw err[0] != null ? err[0] : new IOException("中継に繋がらない（時間切れ）");
        }
    }

    /** 頭の1行を送る（LF を足す）。 */
    static void say(Socket s, String line) throws IOException {
        OutputStream o = s.getOutputStream();
        o.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
        o.flush();
    }

    /**
     * 答えの1行を読む（1 バイトずつ＝行の後ろの TLS の握手を読み込まない）。LF は含めない。
     * totalMs＝行ぜんぶの締め切り（少しずつ送る相手に居座られない）。過ぎたら線を閉じて SocketTimeoutException。
     */
    static String line(Socket s, long totalMs) throws IOException {
        InputStream in = s.getInputStream();
        StringBuilder b = new StringBuilder();
        Deadline dl = new Deadline(totalMs, s);
        try {
            while (true) {
                int c = in.read();
                if (c < 0) throw new IOException("中継が答えずに閉じた");
                if (c == '\n') break;
                if (c < 0x20 || c > 0x7e || b.length() >= LINE_MAX - 1) throw new IOException("中継の答えが変");
                b.append((char) c);
            }
        } catch (IOException e) {
            if (dl.fired()) throw new SocketTimeoutException("中継の答えが遅い");
            throw e;
        } finally {
            dl.clear();
        }
        if (dl.fired()) throw new SocketTimeoutException("中継の答えが遅い");
        return b.toString();
    }

    /** 答えが OK ならそのまま返る。NO <why> なら No、それ以外は IOException（時間切れは SocketTimeoutException）。 */
    static void expectOk(Socket s, long totalMs) throws IOException {
        String a = line(s, totalMs);
        if (a.equals("OK")) return;
        if (a.startsWith("NO ") && a.length() > 3) throw new No(a.substring(3));
        throw new IOException("中継の答えが変");
    }
}
