package io.github.kobaaiapps.tsumugi.core;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 電話 → PC の1本の線（TLS・相手は QR で覚えた証明書の指紋ちょうどの時だけ信じる）。Android に頼らない（javax.net.ssl だけ）。
 * 名乗り（hello＝覚えた札／pair＝QR の合言葉）まで済んだ線を返す。書く側は何本の糸から呼んでもよい（枠ごとに鍵）。
 * 中継ごしの受け手（Pc.relay）も同じ connect で開ける（中継に D で呼んでもらい、素通しの線の上で同じ TLS・同じ言葉）。
 */
public final class Link implements Closeable {
    public final Pc pc;
    public final String host;
    private final SSLSocket sock;
    private final DataInputStream in;
    private final OutputStream out;
    private volatile boolean closed;
    /** 名乗りの答え（ok）に "cap":"cb" があった＝相手は折り返しを扱える（PROTOCOL-dial.md）。版1の PC・連携の線は false。 */
    private volatile boolean cb;
    /** 名乗りの答え（ok）に "cap" の out があった＝相手は 0.4b（受け手からかける・me を受ける）を扱える。 */
    private volatile boolean outCap;
    /**
     * 0.5.9 ②: 受け手（Android・0.5.9 から）が名乗りの答え（ok）で言った、この回線の繋ぎ方（"d"＝直・"r"＝中継ごし・""＝言っていない＝古い受け手か PC）と、
     * 直に待っている住所（h の字）と口（q）。cap の via＝繋ぎ方を頼める（{"t":"via"}）。
     */
    private volatile String peerVia = "", peerH = "";
    private volatile long peerQ;
    private volatile boolean viaCap;
    /** 試験だけ（test/…/core/TestHook.java が入れる・アプリには入らない）: 実際に繋ぐ先をにせの PC（127.0.0.1）へ替える。 */
    static volatile String testHost;

    /** 名乗りを断られた（札が違う・合言葉が違う・古い等）。繋がらないのとは別＝やり直しても通らない。 */
    public static final class Refused extends IOException {
        public final String why;

        public Refused(String why) {
            super("PC に断られた: " + why);   // 記録
            this.why = why;
        }
    }

    private Link(Pc pc, String host, SSLSocket sock) throws IOException {
        this.pc = pc;
        this.host = host;
        this.sock = sock;
        this.in = new DataInputStream(sock.getInputStream());
        this.out = sock.getOutputStream();
    }

    /**
     * 0.5.9: 同じ線を、呼んだ側の札（直の受け手の元の札）で持ち直す（直の道は住所と口を替えた写しで繋ぐ＝線の pc を元へ戻す）。
     * 連携（pair）の直後は、写しが受け取った dev・token を元の札へ移す。読む前に呼ぶ（DataInputStream は溜めない＝持ち直しても読み落とさない）。
     */
    private Link rebase(Pc orig) throws IOException {
        Pc p = orig.paired() ? orig : orig.withToken(pc.dev, pc.token);
        Link l = new Link(p, host, sock);
        l.cb = cb;
        l.outCap = outCap;
        l.peerVia = peerVia;
        l.peerH = peerH;
        l.peerQ = peerQ;
        l.viaCap = viaCap;
        return l;
    }

    /** 指紋ちょうどの証明書だけ通す（証明書の持ち主の名前や期限は見ない＝自前の証明書を指紋で留める）。 */
    static final class Pin implements X509TrustManager {
        private final String fp;

        Pin(String fp) {
            this.fp = fp;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
            throw new CertificateException("使わない");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
            if (c == null || c.length == 0) throw new CertificateException("証明書が無い");
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded());
                if (!MessageDigest.isEqual(d, unhex(fp))) throw new CertificateException("覚えた PC の証明書と違う");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new CertificateException(e);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /** 受け手からかける線（out）: 組んだ受け手のどれかの指紋ちょうどの時だけ信じ、どの受け手だったかを覚える（名乗りの名前は使わない）。 */
    static final class AnyPin implements X509TrustManager {
        private final java.util.List<String> fps;
        volatile String hit = "";

        AnyPin(java.util.List<String> fps) {
            this.fps = fps;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
            throw new CertificateException("使わない");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
            if (c == null || c.length == 0) throw new CertificateException("証明書が無い");
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded());
                for (String fp : fps) {
                    if (MessageDigest.isEqual(d, unhex(fp))) {
                        hit = fp;
                        return;
                    }
                }
                throw new CertificateException("組んだ受け手の証明書でない");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new CertificateException(e);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    public static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    public static String hex(byte[] d) {
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format("%02x", x));
        return b.toString();
    }

    /** 1つの住所へ: TCP → TLS（指紋留め）。名乗りはまだ。 */
    private static Link open(Pc pc, String host, int timeoutMs) throws IOException {
        if (!Pc.allowedHost(host)) throw new IOException("繋がない住所");
        String dial = testHost != null ? testHost : host;
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(dial, pc.port), timeoutMs);
            raw.setSoTimeout(timeoutMs);
            raw.setTcpNoDelay(true);
        } catch (IOException | RuntimeException e) {
            try { raw.close(); } catch (IOException ignored) { }
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
        return tls(pc, host, raw);
    }

    /** 繋いだ線（時間切れ・TCP_NODELAY は掛けてある）の上で TLS の繋ぐ側（指紋留め）。失敗したら線を閉じる。 */
    private static Link tls(Pc pc, String host, Socket raw) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new Pin(pc.fp)}, new SecureRandom());
            SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, pc.port, true);
            s.setUseClientMode(true);
            s.startHandshake();
            return new Link(pc, host, s);
        } catch (IOException | RuntimeException e) {
            try { raw.close(); } catch (IOException ignored) { }
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        } catch (java.security.GeneralSecurityException e) {
            try { raw.close(); } catch (IOException ignored) { }
            throw new IOException(e);
        }
    }

    /**
     * 中継ごしの受け手へ: 中継の住所ぜんぶへ TCP だけを並行に繋ぎ、先に繋がった1本にだけ D <fp> を送る
     * （knock は1回＝受け手を2回起こさない・呼び出しの回数を食わない）。OK ならその線の上で TLS と名乗り。
     * 答えの前に線が切れた・答えが読めない時だけ、残りの住所でもう1回だけやり直す。
     * Relay.No（offline・timeout・busy・rate・full ほか）と、答えの待ちの時間切れはやり直さない（中継はもう呼んだかもしれない）。
     * **D を送った後の失敗は、全部 Relay.No に包んで返す**（呼ぶ側が繋ぎ直して knock を重ねないように）:
     *   late＝答えが時間内に来ない／lost＝答えの前に線が切れた・答えが読めない（やり直しの後も）／
     *   tls＝OK の後の TLS が通らない（指紋が違うも含む）／name＝名乗りの答えが来ない・読めない（Refused はそのまま Refused）。
     * D を送る前の失敗（どの住所にも TCP が繋がらない）は今まで通りの IOException（繋ぎ直してよい）。
     */
    private static Link connectRelay(Pc pc, String phoneName, int timeoutMs, String resume) throws IOException {
        java.util.List<String> hosts = new java.util.ArrayList<>(java.util.Arrays.asList(pc.hosts));
        boolean sent = false;
        for (int attempt = 0; ; attempt++) {
            Relay.Dialed d;
            try {
                d = Relay.first(hosts, pc.port, timeoutMs);
            } catch (IOException e) {
                throw sent ? late("lost", e) : e;
            }
            Socket raw = d.sock;
            try {
                raw.setSoTimeout(Relay.ANSWER_MS);
                Relay.say(raw, "D " + pc.fp);
                sent = true;
                Relay.expectOk(raw, Relay.ANSWER_MS);
            } catch (Relay.No e) {
                try { raw.close(); } catch (IOException ignored) { }
                throw e;
            } catch (java.net.SocketTimeoutException e) {
                try { raw.close(); } catch (IOException ignored) { }
                throw late("late", e);
            } catch (IOException e) {
                try { raw.close(); } catch (IOException ignored) { }
                hosts.remove(d.host);
                if (attempt >= 1 || hosts.isEmpty()) throw sent ? late("lost", e) : e;
                continue;
            }
            raw.setSoTimeout(timeoutMs);
            Link l;
            try {
                l = tls(pc, d.host, raw);
            } catch (IOException e) {
                throw late("tls", e);
            }
            try {
                l = l.greet(phoneName, resume);
                l.sock.setSoTimeout(0);
                return l;
            } catch (Refused e) {
                l.close();
                throw e;
            } catch (IOException e) {
                l.close();
                throw late("name", e);
            }
        }
    }

    private static Relay.No late(String why, IOException cause) {
        Relay.No n = new Relay.No(why);
        n.initCause(cause);
        return n;
    }

    /**
     * PC の住所ぜんぶへ並行に繋ぎ、名乗りまで先に通った1本を返す（残りは閉じる）。
     * 札を持っていれば hello、無ければ（QR を読んだ直後）pair。pair の時は返った線の pc が札つきになる。
     * どれも繋がらなければ IOException、名乗りを断られたら Refused。
     * pc.relay（中継ごしの受け手）なら connectRelay（D は1本だけ・その上で同じ TLS と名乗り）。
     * 中継に断られたら Relay.No（offline・timeout・busy・rate・full ほか＝その受け手は飛ばす）。
     */
    public static Link connect(final Pc pc, final String phoneName, final int timeoutMs) throws IOException {
        return connect(pc, phoneName, timeoutMs, null);
    }

    /**
     * 繋ぎ直し（0.5.4・PROTOCOL.md の「繋ぎ直し」）: resume＝戻りたい着信の印（call）。hello に "resume" を付け、受け手の ok に cap の back が
     * 無ければ（古い受け手）Refused("old")。受け手が「もう待っていない」なら Refused("gone")。null なら今まで通り。
     */
    public static Link connect(final Pc pc, final String phoneName, final int timeoutMs, final String resume) throws IOException {
        return connect(pc, phoneName, timeoutMs, resume, null);
    }

    /**
     * 繋ぎ直しは住所を1つずつ試す（prefer＝前に繋がっていた住所を先に）。並行に名乗ると、受け手（PC）は両方の線を受けて後の線へ替え、
     * こちらは先の線を取る＝戻ってはまた切れるを繰り返す（査読 再検査の致命A）。断られたら（Refused）すぐ返す。
     */
    public static Link connect(final Pc pc, final String phoneName, final int timeoutMs, final String resume, final String prefer) throws IOException {
        if (pc.relay) return connectPhone(pc, phoneName, timeoutMs, resume, prefer);
        return connectPlain(pc, phoneName, timeoutMs, resume, prefer);
    }

    /**
     * 0.5.9 ②（設計メモ（非公開） の 2-7）: 受け手の Android へ。直（pc.direct）なら直の住所へ PC と同じ道で繋ぎ、届かなければ（断られた時でなく）中継の D を1回。
     * 中継ごしなら中継へ繋ぎ、受け手が中継に居ない（NO offline）か中継に届かない時、覚えた直の住所があれば直を1回（受け手の側だけ直に替わっていた時の戻り道）。
     * 返る線の pc は元の札（直の写しで繋いでも持ち直す）。中継の D の後の失敗（late・lost・tls・name・busy・timeout ほか）は直へ逃げない（受け手はもう呼ばれたかもしれない）。
     */
    private static Link connectPhone(Pc pc, String phoneName, int timeoutMs, String resume, String prefer) throws IOException {
        Pc d = pc.asDirect();
        if (pc.direct && d != null) {
            IOException first;
            try {
                return connectPlain(d, phoneName, timeoutMs, resume, prefer).rebase(pc);
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                first = e;
            }
            if (pc.hosts.length == 0) throw first;
            try {
                return connectRelay(pc, phoneName, timeoutMs, resume);
            } catch (Refused e) {
                throw e;
            } catch (Relay.No e) {
                // 監査 1巡目: 受け手が中継に居ない（offline）なら、直の失敗をそのまま返す＝係は PC と同じく繋ぎ直す（一時の失敗で飛ばさない）。
                // それ以外の NO（busy・timeout・late ほか＝中継は受け手を呼んだ）はその NO を返す
                if (!"offline".equals(e.why)) throw e;
                first.addSuppressed(e);
                throw first;
            } catch (IOException e) {   // 中継にも届かない（D を送る前）
                first.addSuppressed(e);
                throw first;
            }
        }
        try {
            return connectRelay(pc, phoneName, timeoutMs, resume);
        } catch (Relay.No e) {
            if (d == null || !"offline".equals(e.why)) throw e;
            try {
                return connectPlain(d, phoneName, timeoutMs, resume, prefer).rebase(pc);
            } catch (Refused r) {
                throw r;
            } catch (IOException r) {   // 直にも届かない＝中継の答え（offline）を返す（0.5.8 と同じ＝係は飛ばす）
                e.addSuppressed(r);
                throw e;
            }
        } catch (Refused e) {
            throw e;
        } catch (IOException e) {   // 中継のどの住所にも届かない（D を送る前）
            if (d == null) throw e;
            try {
                return connectPlain(d, phoneName, timeoutMs, resume, prefer).rebase(pc);
            } catch (Refused r) {
                throw r;
            } catch (IOException r) {   // 直にも届かない＝中継の失敗を返す（0.5.8 と同じ＝係は繋ぎ直す）
                e.addSuppressed(r);
                throw e;
            }
        }
    }

    /**
     * 0.5.9: 画面の「届くか」（直の受け手）。前に通った住所（prefer）から1つずつ、名乗りに for:probe（受け手は席を取らずに pong を返す・査読 K1）。
     * 返る線は名乗りまで済んだ物（呼ぶ側が probe を送って pong を読み、閉じる）。直の住所を覚えていない札は IOException。
     */
    public static Link probeDirect(Pc pc, String phoneName, int timeoutMs, String prefer) throws IOException {
        Pc d = pc.asDirect();
        if (d == null) throw new IOException("直の住所を覚えていない");
        java.util.List<String> order = new java.util.ArrayList<>();
        if (prefer != null && java.util.Arrays.asList(d.hosts).contains(prefer)) order.add(prefer);
        for (String h : d.hosts) if (!order.contains(h)) order.add(h);
        IOException last = new IOException("受け手に繋がらない");
        for (String h : order) {
            Link l = null;
            try {
                l = open(d, h, timeoutMs);
                l = l.greet(phoneName, null, "probe");
                l.sock.setSoTimeout(0);
                Link got = l.rebase(pc);
                l = null;
                return got;
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                last = e;
            } finally {
                if (l != null) l.close();
            }
        }
        throw last;
    }

    /** PC（と直の受け手の写し）へ: 住所ぜんぶへ並行（繋ぎ直しは1つずつ）。 */
    private static Link connectPlain(final Pc pc, final String phoneName, final int timeoutMs, final String resume, final String prefer) throws IOException {
        if (resume != null) {
            java.util.List<String> order = new java.util.ArrayList<>();
            if (prefer != null && java.util.Arrays.asList(pc.hosts).contains(prefer)) order.add(prefer);
            for (String h : pc.hosts) if (!order.contains(h)) order.add(h);
            IOException last = new IOException("PC に繋がらない");
            for (String h : order) {
                Link l = null;
                try {
                    l = open(pc, h, timeoutMs);
                    l = l.greet(phoneName, resume);
                    l.sock.setSoTimeout(0);
                    Link got = l;
                    l = null;
                    return got;
                } catch (Refused e) {
                    throw e;
                } catch (IOException e) {
                    last = e;
                } finally {
                    if (l != null) l.close();
                }
            }
            throw last;
        }
        final Link[] won = new Link[1];
        final boolean[] over = new boolean[1];   // 待つのをやめた後に通った線は持ち主が居ない＝その場で閉じる
        final Object lock = new Object();
        final AtomicReference<IOException> err = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(pc.hosts.length);
        final CountDownLatch first = new CountDownLatch(1);
        for (final String h : pc.hosts) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    Link l = null;
                    try {
                        l = open(pc, h, timeoutMs);
                        l = l.greet(phoneName, resume);
                        l.sock.setSoTimeout(0);
                        synchronized (lock) {
                            if (!over[0] && won[0] == null) {
                                won[0] = l;
                                l = null;
                            }
                        }
                        if (l == null) first.countDown();
                    } catch (IOException e) {
                        // 断られた（Refused）方を、繋がらないより先に伝える
                        if (e instanceof Refused || err.get() == null) err.set(e);
                    } finally {
                        if (l != null) l.close();
                        done.countDown();
                        if (done.getCount() == 0) first.countDown();
                    }
                }
            }, "link-" + h);
            t.setDaemon(true);
            t.start();
        }
        try {
            first.await(timeoutMs * 2L + 1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Link l;
        synchronized (lock) {
            over[0] = true;
            l = won[0];
        }
        if (l != null) return l;
        IOException e = err.get();
        throw e != null ? e : new IOException("PC に繋がらない（時間切れ）");
    }

    /**
     * 中継ごしの受け手が今、中継に待っているか（W <fp>・受け手は起こさない・TLS も張らない）。画面の「届くか」用。
     * true＝待っている（つながる）／false＝中継は居ないと言う（NO offline ほか）／IOException＝どの中継の住所にも届かない。
     * 住所は1つずつ試す（先に答えた中継の言う事を使う）。
     */
    public static boolean waiting(Pc pc, int timeoutMs) throws IOException {
        if (!pc.relay) throw new IllegalArgumentException("中継ごしの受け手ではない");
        IOException last = new IOException("中継の住所が無い");
        for (String h : pc.hosts) {
            try (Socket s = Relay.open(h, pc.port, timeoutMs)) {
                Relay.say(s, "W " + pc.fp);
                Relay.expectOk(s, timeoutMs);
                return true;
            } catch (Relay.No e) {
                return false;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /**
     * 受け手が呼んだ発信の線へ入る（0.4b・PROTOCOL-dial.md「段B」・回線の係が呼ぶ）。中継へ J <tun> → OK → TLS の繋ぐ側
     * （receivers＝組んだ中継ごしの受け手・札つき。そのどれかの証明書の指紋ちょうどの時だけ信じ、どの受け手かは証明書で決める）
     * → hello に "for":"out"（着信の線へつなぎ替えられても受け手が断る）。受け手の ok に cap の out が無ければ IOException。
     * 返る線の pc はその受け手。断られたら Refused・中継に断られたら Relay.No・それ以外は IOException。
     */
    public static Link join(java.util.List<Pc> receivers, String host, int port, String tun, int timeoutMs) throws IOException {
        if (!RelayClient.TUN.matcher(tun).matches()) throw new IOException("管の番号が変");
        java.util.List<String> fps = new java.util.ArrayList<>();
        for (Pc p : receivers) if (p.relay && p.paired() && !fps.contains(p.fp)) fps.add(p.fp);
        if (fps.isEmpty()) throw new IOException("組んだ受け手が無い");
        Socket raw = Relay.open(host, port, timeoutMs);
        boolean keep = false;
        try {
            raw.setSoTimeout(timeoutMs);
            Relay.say(raw, "J " + tun);
            Relay.expectOk(raw, timeoutMs);
            AnyPin pin = new AnyPin(fps);
            SSLSocket s;
            try {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[]{pin}, new SecureRandom());
                s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
                s.setUseClientMode(true);
                s.startHandshake();
            } catch (java.security.GeneralSecurityException e) {
                throw new IOException(e);
            }
            Pc who = null;
            for (Pc p : receivers) if (p.relay && p.paired() && p.fp.equals(pin.hit)) who = p;
            if (who == null) {
                s.close();
                throw new IOException("受け手を見分けられない");
            }
            Link l = new Link(who, host, s);
            try {
                l.send(Json.obj("t", "hello", "v", (long) Wire.VERSION, "dev", who.dev, "token", who.token, "cap", Wire.CAPS, "for", "out"));
                Wire.Frame f = Wire.read(l.in);
                if (f.type != Wire.JSON) throw new IOException("名乗りの答えが変");
                Map<String, Object> a = f.json();
                String t = Json.str(a, "t");
                if (t.equals("no")) throw new Refused(Json.str(a, "why"));
                if (!t.equals("ok") || !Wire.hasCap(a, "out")) throw new IOException("名乗りの答えが変");
                l.cb = Wire.hasCap(a, "cb");
                l.outCap = true;
                s.setSoTimeout(0);
                keep = true;
                return l;
            } finally {
                if (!keep) l.close();
            }
        } finally {
            if (!keep) try { raw.close(); } catch (IOException ignored) { }
        }
    }

    private Link greet(String phoneName, String resume) throws IOException {
        return greet(phoneName, resume, "");
    }

    /** forWhat＝名乗りの for（"" か 0.5.9 の "probe"＝直の受け手の「届くか」・受け手は席を取らない）。 */
    private Link greet(String phoneName, String resume, String forWhat) throws IOException {
        Map<String, Object> m = pc.paired()
                ? Json.obj("t", "hello", "v", (long) Wire.VERSION, "dev", pc.dev, "token", pc.token, "cap", Wire.CAPS)
                : Json.obj("t", "pair", "v", (long) Wire.VERSION, "code", pc.code, "name", phoneName);
        // 0.5.9（監査 4巡目）: この回線が今覚えている受け手の Tailscale の住所（kt）。受け手はこれで「外の回線から直に届くか」を決める
        // （受け手が書いた住所でなく、回線が持っている住所を正にする）。直の写し（asDirect）は hosts が直の住所。PC は読み飛ばす
        m.put("kt", knownTs(pc.relay ? pc.dhosts : pc.hosts));
        if (resume != null) {
            if (!pc.paired()) throw new IOException("連携していない受け手へは繋ぎ直さない");
            m.put("resume", resume);
        }
        if (!forWhat.isEmpty()) {
            if (!pc.paired()) throw new IOException("連携していない受け手へは for を付けない");
            m.put("for", forWhat);
        }
        send(m);
        Wire.Frame f = Wire.read(in);
        if (f.type != Wire.JSON) throw new IOException("名乗りの答えが変");
        Map<String, Object> a = f.json();
        String t = Json.str(a, "t");
        if (t.equals("no")) throw new Refused(Json.str(a, "why"));
        peer(a);
        if (pc.paired()) {
            if (!t.equals("ok")) throw new IOException("名乗りの答えが変");
            cb = Wire.hasCap(a, "cb");
            outCap = Wire.hasCap(a, "out");
            if (resume != null && !Wire.hasCap(a, "back")) throw new Refused("old");   // 古い受け手は resume を読み飛ばして新しい線と見る＝戻れない
            return this;
        }
        String dev = Json.str(a, "dev"), token = Json.str(a, "token");
        if (!t.equals("paired") || !dev.matches("[0-9a-f]{16}") || !token.matches("[0-9a-f]{64}")) throw new IOException("連携の答えが変");
        Link l = new Link(pc.withToken(dev, token), host, sock);
        l.peer(a);
        return l;
    }

    /** 0.5.9: 住所の並びのうち Tailscale の住所（100.64/10）を「,」で（名乗りの kt）。 */
    public static String knownTs(String[] hosts) {
        StringBuilder b = new StringBuilder();
        if (hosts != null) {
            for (String h : hosts) {
                if (!Nets.ts(h)) continue;   // 0.5.11: 0.5.10 の「192.168. でなく許す住所」と同じ（許す LAN は私用の網の中＝Tailscale と重ならない）
                if (b.length() > 0) b.append(',');
                b.append(h);
            }
        }
        return b.toString();
    }

    /** 0.5.9: 名乗りの答えの繋ぎ方（via）・直の住所（h・q）・cap の via を覚える（無い・形が違う値は空のまま）。 */
    private void peer(Map<String, Object> a) {
        String v = Json.str(a, "via");
        peerVia = v.equals("d") || v.equals("r") ? v : "";
        String h = Json.str(a, "h");
        peerH = h.length() <= 200 ? h : "";
        peerQ = Json.num(a, "q", 0);
        viaCap = Wire.hasCap(a, "via");
    }

    /**
     * 0.5.9（監査 6巡目）: 受け手が言った繋ぎ方・直の住所・口そのもの（via が空なら何も言っていない）。アプリは写しでなく今の札にこれを合わせる
     * （Store.applyPeer・写しと比べて反映を飛ばさない）。
     */
    public String peerVia() {
        return peerVia;
    }

    public String peerH() {
        return peerH;
    }

    public long peerQ() {
        return peerQ;
    }

    /** 0.5.9: 受け手が言った繋ぎ方に合わせた札（Pc.withPeer）。言っていなければ今の札のまま。 */
    public Pc peerPc() {
        return pc.withPeer(peerVia, peerH, peerQ);
    }

    /** 0.5.9: 受け手へ繋ぎ方を頼める（名乗りの ok の cap に via があった）。 */
    public boolean viaCap() {
        return viaCap;
    }

    /**
     * 0.5.9: 受け手へ繋ぎ方を頼む（{"t":"via","to":"d"|"r"}）。答え（{"t":"via","ok":…}）を timeoutMs まで待ち、合わせた札を返す。
     * 断られた（ok が false）時は Refused（why＝net ほか）。間に来た ping・pong などは読み飛ばす。
     */
    public Pc askVia(boolean direct, int timeoutMs) throws IOException {
        if (!viaCap) throw new Refused("old");
        send(Json.obj("t", "via", "to", direct ? "d" : "r"));
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) throw new java.net.SocketTimeoutException("繋ぎ方の答えが来ない");
            Wire.Frame f = read((int) left);
            if (f.type != Wire.JSON) continue;
            Map<String, Object> a = f.json();
            if (!Json.str(a, "t").equals("via")) continue;
            if (!Boolean.TRUE.equals(a.get("ok"))) throw new Refused(Json.str(a, "why").isEmpty() ? "via" : Json.str(a, "why"));
            boolean cap = viaCap;   // 答えに cap は無い＝頼める印は名乗りの時の物のまま（監査 1巡目の軽微）
            peer(a);
            viaCap = cap;
            return peerPc();
        }
    }

    public void send(Map<String, Object> m) throws IOException {
        byte[] f = Wire.pack(Wire.JSON, Json.write(m).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        synchronized (out) {
            out.write(f);
            out.flush();
        }
    }

    public void sendAudio(byte[] ulaw) throws IOException {
        byte[] f = Wire.pack(Wire.AUDIO, ulaw);
        synchronized (out) {
            out.write(f);
            out.flush();
        }
    }

    /** 1枠読む（読む糸は1本）。ms＝待つ長さ（0＝いつまでも）。時間切れは SocketTimeoutException。 */
    public Wire.Frame read(int ms) throws IOException {
        sock.setSoTimeout(ms);
        return Wire.read(in);
    }

    public InputStream rawIn() {
        return in;
    }

    public boolean isClosed() {
        return closed;
    }

    /** 相手（受け手）が折り返しを扱える（名乗りの ok に cap の cb があった）。 */
    public boolean cb() {
        return cb;
    }

    /** 相手（受け手）が 0.4b を扱える（名乗りの ok に cap の out があった）＝me を送ってよい。 */
    public boolean out() {
        return outCap;
    }

    @Override
    public void close() {
        closed = true;
        try { sock.close(); } catch (IOException ignored) { }
    }
}
