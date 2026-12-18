package io.github.kobaaiapps.tsumugi.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocket;

/**
 * 受け手の待ちの線（PROTOCOL-relay.md の A）の1本の一生。Android に頼らない。
 *   中継へ TCP → "A" → TLS の受ける側（中継が繋ぐ側・この証明書の fp が宛先になる）→ hi（合図の間隔）→ ping に pong・knock を呼び戻しへ。
 * run() は線が閉じるまで塞ぐ（閉じた・切れた・合図が 間隔×2 来ない＝IOException）。繋ぎ直しの時機・目覚まし・網の見張りは Android 側の仕事
 * （間隔は backoff()）。止める＝close()。1つの RelayClient は1回だけ run する（繋ぎ直す時は作り直す）。
 */
public final class RelayClient {
    /** 呼ばれた。host＝この待ちの線の中継の住所・tun＝管の番号（32 桁）。新しい線で RecvLink.join する。塞がない事（すぐ返る）。 */
    public interface Knock {
        void knock(String host, String tun);
    }

    /** 中継が hi で間隔を言わない時の既定（秒）。 */
    public static final int PING_SEC = 300;
    /** 受け入れる合図の間隔の上限（秒・これより長いと言われても 1 時間として扱う＝切れた線に気づくのが遅れすぎない）。 */
    public static final int PING_MAX_SEC = 3600;
    /** 繋ぎ直しの間隔の上限。 */
    public static final long BACKOFF_MAX_MS = 15 * 60 * 1000L;

    static final Pattern TUN = Pattern.compile("[0-9a-f]{32}");

    private final SelfCert me;
    private final String[] hosts;
    private final int port;
    private final Knock knock;
    private volatile Socket raw;
    private volatile SSLSocket sock;
    private volatile OutputStream out;
    private volatile boolean closed, stalled;
    private volatile long lastSeen;
    private volatile int pingSec;
    private volatile String host = "";
    private final javax.net.SocketFactory via;

    public RelayClient(SelfCert me, String[] hosts, int port, Knock knock) {
        this(me, hosts, port, knock, null);
    }

    /** via＝線を作る物（回線の待ちの線を Wi-Fi に結ぶ・0.4b）。null なら普通の線（受け手の待ち）。 */
    public RelayClient(SelfCert me, String[] hosts, int port, Knock knock, javax.net.SocketFactory via) {
        this.me = me;
        this.hosts = hosts;
        this.port = port;
        this.knock = knock;
        this.via = via;
    }

    /** 繋ぎ直しの間隔（失敗が続いた回数 n＝1 から）: 1 秒から倍々・上限 15 分。n≦0 は 0（すぐ）。 */
    public static long backoff(int n) {
        if (n <= 0) return 0;
        if (n > 20) return BACKOFF_MAX_MS;
        return Math.min(BACKOFF_MAX_MS, 1000L << (n - 1));
    }

    /** 最後に中継から何か届いた時（握手の済んだ時・合図・knock・System.currentTimeMillis）。まだなら 0。 */
    public long lastSeen() {
        return lastSeen;
    }

    /** 中継の言う合図の間隔（秒）。hi の前は 0。 */
    public int pingSec() {
        return pingSec;
    }

    /** 繋がった中継の住所（繋がる前は ""）。 */
    public String host() {
        return host;
    }

    public boolean isClosed() {
        return closed;
    }

    /**
     * 線の一生を回す（塞ぐ）。住所は並びの順に試し、TCP が繋がった最初の1つを使う。timeoutMs＝TCP・握手・hi を待つ長さ。
     * 返るのは close() で止めた時だけ。それ以外の終わり（stall() で止めた時も）は IOException（呼ぶ側は backoff して作り直す）。
     */
    public void run(int timeoutMs) throws IOException {
        try {
            life(timeoutMs);
        } catch (IOException e) {
            if (stalled) throw new java.net.SocketTimeoutException("繋ぎ始めで止まった");
            throw e;
        }
        if (stalled) throw new java.net.SocketTimeoutException("繋ぎ始めで止まった");
    }

    private void life(int timeoutMs) throws IOException {
        IOException last = new IOException("中継の住所が無い");
        for (String h : hosts) {
            if (closed) return;
            try {
                raw = Relay.open(h, port, timeoutMs, via);
                host = h;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (raw == null) throw last;
        // 握手＋hi の合計を timeoutMs×2 で縛る（少しずつ送る相手に居座られない）
        Deadline dl = new Deadline(timeoutMs * 2L, raw);
        try {
            if (closed) return;
            Relay.say(raw, "A");
            SSLSocket s = me.serve(raw);
            sock = s;
            out = s.getOutputStream();
            if (closed) return;
            lastSeen = System.currentTimeMillis();
            InputStream in = s.getInputStream();
            Map<String, Object> hi = frame(in);
            dl.clear();
            if (dl.fired()) throw new java.net.SocketTimeoutException("中継の握手が遅い");
            if (!"hi".equals(Json.str(hi, "t"))) throw new IOException("中継の最初の言葉が hi でない");
            long p = Json.num(hi, "ping", PING_SEC);
            pingSec = (int) Math.max(1, Math.min(p, PING_MAX_SEC));
            s.setSoTimeout(pingSec * 2000);   // 合図が 間隔×2 来なければ切れたと見る（SocketTimeoutException）
            while (!closed) {
                Map<String, Object> m = frame(in);
                String t = Json.str(m, "t");
                if (t.equals("ping")) {
                    send(Json.obj("t", "pong"));
                } else if (t.equals("knock")) {
                    String tun = Json.str(m, "tun");
                    if (!TUN.matcher(tun).matches()) throw new IOException("knock の管の番号が変");
                    try {
                        knock.knock(host, tun);
                    } catch (RuntimeException ignored) {
                        // 呼び戻しの失敗で待ちの線を落とさない
                    }
                }
                // ほかの t は読み飛ばす（中継が後で言葉を足しても、古い受け手が繋ぎ直しを繰り返さない）
            }
        } catch (IOException e) {
            if (closed) return;
            if (dl.fired()) throw new java.net.SocketTimeoutException("中継の握手が遅い");
            throw e;
        } finally {
            dl.clear();
            close();
        }
    }

    /** 1枠読む（J だけ・音の枠や読めない枠は切る）。 */
    private Map<String, Object> frame(InputStream in) throws IOException {
        Wire.Frame f = Wire.read(in);
        if (f.type != Wire.JSON) throw new IOException("待ちの線に音の枠");
        lastSeen = System.currentTimeMillis();
        Runnable r = seen;
        if (r != null) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
                // 呼び戻しの失敗で待ちの線を落とさない
            }
        }
        return f.json();
    }

    private volatile Runnable seen;

    /**
     * 中継から枠（hi・合図・knock）を受けるたびに呼ぶ物を決める（読む糸の上で呼ぶ＝すぐ返す事）。
     * Android 側はここで目覚ましを置き直す（合図が来続けている間は目覚ましが鳴らない＝起きる回数を増やさない）。run の前に決める。
     */
    public void onSeen(Runnable r) {
        seen = r;
    }

    private void send(Map<String, Object> m) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("まだ繋がっていない");
        synchronized (this) {
            Wire.writeJson(o, m);
        }
    }

    /**
     * 線が生きているかを突く（頼まれていない pong を1枠送る＝中継は pong をいつでも受ける）。
     * 半分死んだ線（相手に届かない・相手がもう居ない）なら、書けないか、少し後に RST が返って run が IOException で終わる。
     * Android 側が目覚ましで呼ぶ（寝ている間は読みの時間切れの時計が進まないので、合図が途絶えた事を自分から確かめる）。
     */
    public void poke() throws IOException {
        send(Json.obj("t", "pong"));
    }

    /** 今は出られない（話し中・呼び出しが続きすぎ）＝中継が回線へ NO busy を返す。 */
    public void deny(String tun) throws IOException {
        if (!TUN.matcher(tun).matches()) throw new IllegalArgumentException("管の番号が変");
        send(Json.obj("t", "deny", "tun", tun));
    }

    /**
     * 繋ぎ始めで止まった線を閉じる（Android の見張りの目覚ましが hi を待ちきれない時）。close と違い、run は SocketTimeoutException で返る
     * ＝呼ぶ側は「つながらない」として間を空ける（close の「こちらから閉じた＝すぐ繋ぎ直す」に混ぜない・監査 2026-11-23 #7）。
     */
    public void stall() {
        stalled = true;
        close();
    }

    /** 止める（どの糸から呼んでもよい・run は返る）。 */
    public void close() {
        closed = true;
        Socket s = sock != null ? sock : raw;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
        Socket r = raw;
        if (r != null) try { r.close(); } catch (IOException ignored) { }
    }
}
