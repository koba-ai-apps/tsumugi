package io.github.kobaaiapps.tsumugi.core;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Map;

import javax.net.ssl.SSLSocket;

/**
 * 受け手の側の素通しの線（PROTOCOL-relay.md の J）。Android に頼らない。
 *   中継へ TCP → "J <tun>" → OK → TLS の受ける側（待ちの線と同じ証明書）→ 5 秒以内に回線の名乗り（hello／pair）を確かめる。
 * その上は PROTOCOL.md 版1 のまま（受け手が「PC」の役）。名乗りが通った線を返す（書くのは待ち行列から1本の糸・読むのは呼ぶ側の1本の糸）。
 */
public final class RecvLink implements Closeable {
    /** 名乗りまでの長さ（J の OK から数える）。 */
    public static final int NAME_MS = 5000;

    /** 名乗りを確かめる相手（Android 側が持つ）。どの糸から呼ばれてもよいように作る。 */
    public interface Book {
        /** この受け手の名前（ok・paired の pc）。 */
        String myName();

        /** dev の回線（無ければ null）。 */
        Line find(String dev);

        /** 鳴っている・話している（自分の SIM の通話を含む）＝名乗りに no busy。 */
        boolean busy();

        /** 連携の合言葉が合えば使い切って true（PairCode.take）。 */
        boolean takeCode(String code);

        /** 連携が通った（覚える）。 */
        void add(Line line);

        /**
         * 札が通った線に ok を返す**前**に席を取る（取れなければ false＝no busy）。
         * 既定は busy() を見るだけ（席は取らない＝確かめてから RecvSession が座るまでに隙間がある）。
         * 隙間を塞ぐなら `return !自分の SIM が話し中 && slot.reserve();` を実装し、unseat で `slot.release()`。
         * 取った席は、join が返した線で RecvSession を作った時にその線の席に替わる（作らない時は unseat を呼ぶ）。
         */
        default boolean seat() {
            return !busy();
        }

        /** seat で取った席を返す（join が ok を送れずに終わった時に呼ばれる）。既定は何もしない。 */
        default void unseat() {
        }

        /** 回線 line の着信 call が、切れた線の繋ぎ直しを待っているか（0.5.4・RecvSession.awaiting）。既定は false（no gone）。 */
        default boolean awaiting(String call, Line line) {
            return false;
        }

        /**
         * 0.5.9 ②: 名乗りの答え（ok）に足す欄（設計メモ（非公開） の 2-2）。via＝この回線の繋ぎ方（"d"・"r"）・直に待っている時は h（住所の字）と q（口）。
         * 既定は何も足さない（古い作りと同じ）。
         */
        default Map<String, Object> okExtra(Line line) {
            return null;
        }

        /** 0.5.9: 直の線（自分の口で受けた線）で回線 line の札が通った（確かめ前を確かめ済みへ）。既定は何もしない。 */
        default void directSeen(Line line) {
        }

        /**
         * 0.5.9（監査 4巡目）: 回線 line が名乗り（hello・pair）で言った、今覚えている受け手の Tailscale の住所（kt・「,」区切り・無い／古い回線は ""）。
         * 受け手は回線ごとに覚え、外の回線から直に届くか（中継をやめてよいか）をこれで決める。既定は何もしない。
         */
        default void peerTs(Line line, String kt) {
        }

        /**
         * 0.5.9（監査 6巡目）: 覚えを減らすだけ＝今覚えている値のうち allow にもある住所だけ残す（Door.keepOnly）。
         * 断る名乗り・繋ぎ直しの名乗りは、回線が古い写しから名乗っている事がある＝これで覚えを増やさない。既定は何もしない。
         */
        default void peerTsShrink(Line line, String allow) {
        }
    }

    /** 回線の名乗りを断った（no を返して閉じた）。why＝token・off・busy・code・version。 */
    public static final class Denied extends IOException {
        public final String why;
        /** 0.5.9: 札は通った後の断り（busy・off・gone・for）＝本物の回線（直の口の叩き続けに数えない・監査 1巡目）。 */
        public final boolean named;

        public Denied(String why) {
            this(why, false);
        }

        public Denied(String why, boolean named) {
            super("名乗りを断った: " + why);   // 記録
            this.why = why;
            this.named = named;
        }
    }

    /**
     * 名乗り前の join の数え口（同時に MAX 本まで）。knock を受けたら enter() し、false なら RelayClient.deny で断る。
     * join が返ったら（通っても断っても）必ず leave()。通話の間は数えない。
     */
    public static final class Gate {
        public static final int MAX = 4;
        private final int max;
        private int n;

        public Gate() {
            this(MAX);
        }

        public Gate(int max) {
            this.max = Math.max(1, max);
        }

        public synchronized boolean enter() {
            if (n >= max) return false;
            n++;
            return true;
        }

        public synchronized void leave() {
            if (n > 0) n--;
        }

        public synchronized int count() {
            return n;
        }
    }

    public final Line line;
    /** 繋ぎ直しの線（hello の resume が今の着信に合った・0.5.4）＝新しい着信の線ではない。呼ぶ側は今の RecvSession へ戻す。null＝普通の線。 */
    public volatile String resume;
    private final SSLSocket sock;
    private final Socket raw;   // 下の TCP の線（書き込みで詰まった糸が居ても、これを閉じれば切れる）
    private final DataInputStream in;
    private final SendQueue q = new SendQueue(SendQueue.MAX_AUDIO);
    private final boolean cb;
    private volatile boolean closed;

    private RecvLink(Line line, SSLSocket sock, Socket raw, boolean cb) throws IOException {
        this.line = line;
        this.sock = sock;
        this.raw = raw;
        this.cb = cb;
        this.in = new DataInputStream(sock.getInputStream());
        final OutputStream out = sock.getOutputStream();
        Thread w = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        byte[] f = q.take(0);
                        if (f == null) break;
                        out.write(f);   // 1回の write で1枠（割れて混ざらない）
                        out.flush();
                    }
                } catch (IOException | InterruptedException ignored) {
                    // 線が切れた
                } finally {
                    hardClose(false);
                }
            }
        }, "recv-send");
        w.setDaemon(true);
        w.start();
    }

    /**
     * 呼ばれた管へ入って、回線の名乗りを確かめる。
     * 返り値: hello が通った線（line＝その回線）／null＝pair が通った（paired を返して閉じた・book.add は済み）。
     * 断った時は Denied（no を返して閉じた）、中継に断られたら Relay.No、それ以外は IOException。
     */
    public static RecvLink join(SelfCert me, String host, int port, String tun, Book book, int timeoutMs) throws IOException {
        if (!RelayClient.TUN.matcher(tun).matches()) throw new IOException("管の番号が変");
        Socket raw = Relay.open(host, port, timeoutMs);
        boolean keep = false;
        try {
            Relay.say(raw, "J " + tun);
            Relay.expectOk(raw, timeoutMs);
            RecvLink l = accept(me, raw, book, false);
            keep = true;
            return l;
        } finally {
            if (!keep) try { raw.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * 0.5.9 ②: 受けた線（中継の J の OK の後か、直の口で受けた線）の上で TLS の受ける側 → 回線の名乗りを確かめる（中身は 0.5.8 の join の後半）。
     * direct＝直の口で受けた線（連携ならその回線を直で覚える・札が通れば確かめ済みへ・book.directSeen）。
     * 返り値: hello が通った線／null＝pair が通った（paired を返して閉じた）か、届くか（for:probe）に pong を返して閉じた。
     * 断った時は Denied、それ以外は IOException（どれも線は閉じてある）。
     */
    public static RecvLink accept(SelfCert me, Socket raw, Book book, boolean direct) throws IOException {
        SSLSocket s = null;
        boolean keep = false;
        Deadline dl = null;
        try {
            // 握手＋名乗りの合計を NAME_MS で縛る（読みの時間切れは1回ごと＝少しずつ送る相手は、見張りが線を閉じて切る）
            long end = System.currentTimeMillis() + NAME_MS;
            dl = new Deadline(NAME_MS, raw);
            raw.setSoTimeout(left(end));
            s = me.serve(raw);
            s.setSoTimeout(left(end));
            Wire.Frame f = Wire.read(s.getInputStream());
            dl.clear();
            if (dl.fired()) throw new java.net.SocketTimeoutException("名乗りが遅い");
            if (f.type != Wire.JSON) throw new IOException("最初の枠が名乗りでない");
            Map<String, Object> m = f.json();
            String t = Json.str(m, "t");
            if (!t.equals("hello") && !t.equals("pair")) throw new IOException("最初の枠が名乗りでない");
            OutputStream out = s.getOutputStream();
            if (Json.num(m, "v", -1) != Wire.VERSION) throw refuse(out, "version");
            if (t.equals("pair")) {
                if (!book.takeCode(Json.str(m, "code"))) throw refuse(out, "code");
                byte[] d = new byte[8], k = new byte[32];
                SecureRandom r = new SecureRandom();
                r.nextBytes(d);
                r.nextBytes(k);
                String dev = Link.hex(d), token = Link.hex(k);
                // 0.5.9: 直の口で組んだ（KCB3）回線は直で覚える（直で組めた＝確かめ済み）
                Line nl = new Line(dev, sha(token), Line.cleanName(Json.str(m, "name")), true);
                Line added = direct ? nl.withDirect(true).withUnsure(false) : nl;
                book.add(added);
                tsOf(book, added, m);   // QR で覚えた受け手の Tailscale の住所（回線が言った物）
                Wire.writeJson(out, Json.obj("t", "paired", "dev", dev, "token", token, "pc", book.myName()));
                return null;
            }
            Line l = check(book, Json.str(m, "dev"), Json.str(m, "token"));
            if (l == null) throw refuse(out, "token");
            // 札が通った名乗りの kt（古い回線は ""＝中継を残す側）。監査 5巡目: ok を返す名乗りは、ok の h で縮めてから覚える（okKt）。
            // 監査 6巡目: 覚えを増やすのは新しい着信・届くかの名乗りだけ。断る名乗り（off・gone・busy）と繋ぎ直し（resume＝LINE の線は着信の時の写しのまま
            // 名乗り直す）は減らすだけ（tsNow・okKt の grow=false）。for（段B の線）は kt を言わないので覚えない
            final String kt = Json.str(m, "kt").length() <= 200 ? Json.str(m, "kt") : "";
            String why = Json.str(m, "for");
            if (why.equals("probe")) {
                // 0.5.9: 画面の「届くか」（直の受け手）＝席を取らず ok を返し、probe に pong で閉じる（査読 K1）
                if (direct) seen(book, l);
                Wire.writeJson(out, okKt(book, l, kt));
                s.setSoTimeout(left(System.currentTimeMillis() + NAME_MS));
                Wire.Frame p = Wire.read(s.getInputStream());
                if (p.type == Wire.JSON && Json.str(p.json(), "t").equals("probe")) Wire.writeJson(out, Json.obj("t", "pong"));
                return null;
            }
            // 受け手が呼んだ発信の線（for out）は call の線だけで受ける＝着信の線へつなぎ替えられた物は断る（PROTOCOL-dial.md「段B」）
            if (!why.isEmpty()) throw refuse(out, "for", true);
            if (!l.ring) {
                tsNow(book, l, kt);
                throw refuse(out, "off", true);
            }
            String resume = Json.str(m, "resume");
            if (!resume.isEmpty()) {
                // 繋ぎ直し（0.5.4）: 今その回線の同じ着信が線を待っている時だけ通す（席は今の着信の物＝取らない）
                if (!book.awaiting(resume, l)) {
                    tsNow(book, l, kt);
                    throw refuse(out, "gone", true);
                }
                if (direct) seen(book, l);
                Wire.writeJson(out, okKt(book, l, kt, false));   // 繋ぎ直しは着信の時の写しから名乗る＝減らすだけ（監査 6巡目）
                s.setSoTimeout(0);
                RecvLink link = new RecvLink(l, s, raw, Wire.hasCap(m, "cb"));
                link.resume = resume;
                keep = true;
                return link;
            }
            if (direct) seen(book, l);   // 席が無くても、直で届いた事は確か（busy で断っても確かめ済みへ）
            if (!book.seat()) {
                tsNow(book, l, kt);
                throw refuse(out, "busy", true);
            }
            try {
                Wire.writeJson(out, okKt(book, l, kt));
                s.setSoTimeout(0);
                RecvLink link = new RecvLink(l, s, raw, Wire.hasCap(m, "cb"));
                keep = true;
                return link;
            } finally {
                if (!keep) try { book.unseat(); } catch (RuntimeException ignored) { }
            }
        } catch (IOException e) {
            if (dl != null && dl.fired() && !(e instanceof Denied)) throw new java.net.SocketTimeoutException("名乗りが遅い");
            throw e;
        } finally {
            if (dl != null) dl.clear();
            if (!keep) {
                if (s != null) try { s.close(); } catch (IOException ignored) { }
                try { raw.close(); } catch (IOException ignored) { }
            }
        }
    }

    /**
     * 受け手からかける（0.4b・PROTOCOL-dial.md「段B」）: 中継に D <回線の宛先> を送って回線を呼び、OK の後は TLS の受ける側（着信と同じ向き＝
     * 回線が繋ぐ側）。回線の名乗り hello が「for":"out"」で、want の回線の札（dev・token）ちょうどの時だけ ok を返して線を返す。
     * 席は呼ぶ側が先に取っておく（Slot.reserve）。断った時は Denied（no を返して閉じた）・中継に断られたら Relay.No（offline・timeout・busy・rate ほか）・
     * それ以外は IOException。D の答えは Relay.ANSWER_MS まで待つ（中継は回線を 3 秒探し、knock の後 J を 10 秒待つ）。
     * 住所は並びの順に1つずつ TCP を試し、繋がった最初の1つにだけ D を送る（knock を2回出さない）。
     */
    public static RecvLink call(SelfCert me, String[] hosts, int port, Line want, Book book, int timeoutMs) throws IOException {
        if (want == null || !want.canDial()) throw new IOException("この回線へはかけられない");
        Socket raw = null;
        IOException last = new IOException("中継の住所が無い");
        for (String h : hosts) {
            try {
                raw = Relay.open(h, port, timeoutMs);
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (raw == null) throw last;
        SSLSocket s = null;
        boolean keep = false;
        Deadline dl = null;
        try {
            raw.setSoTimeout(Relay.ANSWER_MS);
            Relay.say(raw, "D " + want.fp);
            Relay.expectOk(raw, Relay.ANSWER_MS);
            long end = System.currentTimeMillis() + NAME_MS;
            dl = new Deadline(NAME_MS, raw);
            raw.setSoTimeout(left(end));
            s = me.serve(raw);
            s.setSoTimeout(left(end));
            Wire.Frame f = Wire.read(s.getInputStream());
            dl.clear();
            if (dl.fired()) throw new java.net.SocketTimeoutException("名乗りが遅い");
            if (f.type != Wire.JSON) throw new IOException("最初の枠が名乗りでない");
            Map<String, Object> m = f.json();
            OutputStream out = s.getOutputStream();
            if (!Json.str(m, "t").equals("hello")) throw refuse(out, "for");
            if (Json.num(m, "v", -1) != Wire.VERSION) throw refuse(out, "version");
            if (!Json.str(m, "for").equals("out")) throw refuse(out, "for");
            Line l = check(book, Json.str(m, "dev"), Json.str(m, "token"));
            if (l == null || !l.dev.equals(want.dev)) throw refuse(out, "token");
            Wire.writeJson(out, Json.obj("t", "ok", "pc", book.myName(), "cap", Wire.CAPS));
            s.setSoTimeout(0);
            RecvLink link = new RecvLink(l, s, raw, Wire.hasCap(m, "cb"));
            keep = true;
            return link;
        } catch (IOException e) {
            if (dl != null && dl.fired() && !(e instanceof Denied)) throw new java.net.SocketTimeoutException("名乗りが遅い");
            throw e;
        } finally {
            if (dl != null) dl.clear();
            if (!keep) {
                if (s != null) try { s.close(); } catch (IOException ignored) { }
                try { raw.close(); } catch (IOException ignored) { }
            }
        }
    }

    /**
     * 回線が今、中継に待っているか（W <宛先>・回線は起こさない・TLS も張らない）。「かける」の頁を開いた時に見る。
     * true＝待っている／false＝居ない（NO offline ほか）／IOException＝どの中継の住所にも届かない。
     */
    public static boolean waiting(String[] hosts, int port, String fp, int timeoutMs) throws IOException {
        if (fp == null || !Line.HEX64.matcher(fp).matches()) return false;
        IOException last = new IOException("中継の住所が無い");
        for (String h : hosts) {
            try (Socket s = Relay.open(h, port, timeoutMs)) {
                Relay.say(s, "W " + fp);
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

    /** 名乗りの答え ok（0.5.9: Book.okExtra の via・h・q を足す）。 */
    private static Map<String, Object> ok(Book book, Line l) {
        Map<String, Object> m = Json.obj("t", "ok", "pc", book.myName(), "cap", Wire.CAPS);
        Map<String, Object> x = null;
        try {
            x = book.okExtra(l);
        } catch (RuntimeException ignored) {
        }
        if (x != null) for (Map.Entry<String, Object> e : x.entrySet()) if (!m.containsKey(e.getKey())) m.put(e.getKey(), e.getValue());
        return m;
    }

    private static void tsOf(Book book, Line l, Map<String, Object> m) {
        String kt = Json.str(m, "kt");
        tsOf(book, l, kt.length() <= 200 ? kt : "");
    }

    private static void tsOf(Book book, Line l, String kt) {
        try {
            book.peerTs(l, kt);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * 断る名乗りの kt: 回線は何も覚え直さない（no で h を受けない）＝今の覚えのうち kt にもある住所だけ残す（減らすだけ・監査 6巡目）。
     * 並行に名乗った別の線が ok の h を渡していても、その線が覚えた値より多くはならない。
     */
    private static void tsNow(Book book, Line l, String kt) {
        try {
            book.peerTsShrink(l, kt);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * 監査 5巡目: ok を組んでから kt を覚える。回線は ok の h で直の住所を置き換える＝ok の後に回線が確かに持っている Tailscale の住所は
     * 「kt と h の両方にある物」だけ（Door.shrinkTs・h が無ければ kt のまま）。h を反映しない回線（LINE の線）でも kt 以下＝中継を残す側。
     */
    private static Map<String, Object> okKt(Book book, Line l, String kt) {
        return okKt(book, l, kt, true);
    }

    /** grow=false（繋ぎ直し）: 縮めた値を今の覚えと交わらせる＝減らすだけ（監査 6巡目）。 */
    private static Map<String, Object> okKt(Book book, Line l, String kt, boolean grow) {
        Map<String, Object> m = ok(book, l);
        String v = Door.shrinkTs(kt, Json.str(m, "h"));
        if (grow) {
            tsOf(book, l, v);
        } else {
            try {
                book.peerTsShrink(l, v);
            } catch (RuntimeException ignored) {
            }
        }
        return m;
    }

    private static void seen(Book book, Line l) {
        try {
            book.directSeen(l);
        } catch (RuntimeException ignored) {
        }
    }

    private static int left(long end) throws IOException {
        long r = end - System.currentTimeMillis();
        if (r <= 0) throw new java.net.SocketTimeoutException("名乗りが遅い");
        return (int) r;
    }

    /** no を送って（送れなくても）、投げる Denied を返す。 */
    private static Denied refuse(OutputStream out, String why) {
        return refuse(out, why, false);
    }

    /** named＝札は通った後の断り（0.5.9）。 */
    private static Denied refuse(OutputStream out, String why, boolean named) {
        try {
            Wire.writeJson(out, Json.obj("t", "no", "why", why));
        } catch (IOException ignored) {
            // 送れなくても断る
        }
        return new Denied(why, named);
    }

    static String sha(String token) {
        try {
            return Link.hex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 札の確かめ（dev で引き、札の SHA-256 を一定の時間で比べる・無い dev でも同じ手間）。合わなければ null。 */
    static Line check(Book book, String dev, String token) {
        if (!Line.HEX64.matcher(token).matches()) return null;
        byte[] want = sha(token).getBytes(StandardCharsets.US_ASCII);
        Line l = Line.DEV.matcher(dev).matches() ? book.find(dev) : null;
        byte[] have = l != null ? l.sha.getBytes(StandardCharsets.US_ASCII) : want;
        boolean same = MessageDigest.isEqual(want, have);
        return l != null && same ? l : null;
    }

    /** 制御を送る（待ち行列に積むだけ・塞がない）。 */
    public void send(Map<String, Object> m) {
        try {
            q.json(m);
        } catch (IOException ignored) {
            // 大きすぎる枠は送らない（こちらが作る物だけなので起きない）
        }
    }

    /** 音を送る（詰まったら古い音から捨てる）。 */
    public void sendAudio(byte[] ulaw) {
        try {
            q.audio(ulaw);
        } catch (IOException ignored) {
            // 長すぎる枠は送らない
        }
    }

    /** 1枠読む（読む糸は1本）。ms＝待つ長さ（0＝いつまでも）。時間切れは SocketTimeoutException。 */
    public Wire.Frame read(int ms) throws IOException {
        sock.setSoTimeout(ms);
        return Wire.read(in);
    }

    /** 送りで捨てた音の枠の数。 */
    public int dropped() {
        return q.dropped();
    }

    public boolean isClosed() {
        return closed;
    }

    /** 回線が折り返しを扱える（名乗りの hello に cap の cb があった・PROTOCOL-dial.md）。 */
    public boolean cb() {
        return cb;
    }

    /** 積んである枠を出してから閉じる（出し切れなくても 2 秒で閉じる）。どの糸から呼んでもよい。 */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        q.close();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ignored) {
                }
                hardClose(true);
            }
        }, "recv-close");
        t.setDaemon(true);
        t.start();
    }

    /**
     * force＝false（出し切った後・書く糸が終わる時）: TLS を先に閉じる＝回線へ閉じの合図（close_notify）が届く。
     * force＝true（2 秒で出し切れなかった）: 下の TCP を先に閉じる（書き込みで詰まった糸と TLS の閉じが鍵を待って詰まらない）。
     */
    private void hardClose(boolean force) {
        closed = true;
        q.close();
        if (force) try { raw.close(); } catch (IOException ignored) { }
        try { sock.close(); } catch (IOException ignored) { }
        try { raw.close(); } catch (IOException ignored) { }
    }
}
