package io.github.kobaaiapps.tsumugi.core;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 0.5.9 ②: 直に繋ぐ受け手の口（設計メモ（非公開） の 2-3）。Android に頼らない（住所は Android の側が網の LinkProperties から渡す）。
 *   - 口は渡された住所にだけ結ぶ（0.0.0.0・IPv6 には結ばない）。LAN の口は許可した LAN（許す網＝Nets・0.5.11 から範囲は組む時の既定）からだけ、
 *     Tailscale の口は 100.64.0.0/10 からだけ受ける（accept の直後に相手の住所を見て、ほかは何も読まずに閉じる）。
 *   - 名乗りの前の線は Gate（直の口だけの数え・中継の J とは別）で数え、同じ住所からは同時に 2 本まで。名乗りは呼ぶ側（RecvLink.accept の NAME_MS）。
 *   - 叩き続け（監査 1〜3巡目で直した）: 札の通らなかった線だけを数える（住所ごとに 1 分 6 本・知らない線の全体で 1 時間 60 本＝LAN の口・
 *     Tailscale の口は別の全体で 1 時間 120 本＝LAN の攻め手が外の回線の電話の直の道を消せない）。越えたら、その住所（全体を越えたらその口の知らない住所ぜんぶ）は
 *     名乗りを読まずに閉じる。札の通った住所は 24 時間「知っている住所」＝失敗を数えないが、1 分 30 本の上限と同時 2 本は残す（住所を乗っ取った機器が席を握り続けない）。
 *   - 時計は呼ぶ側が決める（Door.CLOCK・Android は寝ている間も進む elapsedRealtime・監査 3巡目）。
 *   - 読まずに閉じた時（数え・席の上限）は Say.pressure で知らせる＝受け手は中継にも繋いでおく（直が駄目でも中継へ逃げて鳴る・監査 1巡目の重要）。
 *   - 受け付けの輪が思わぬ失敗で止まったら Say.dead で知らせる（開け直す）。
 */
public final class Door implements Closeable {
    /**
     * 名乗りまで（受け手の RecvLink.accept）。札が通った（連携・届くか・札が通った後の断り busy・off・gone・for も）なら true＝叩き続けに数えない。
     * 通った線の続き（通話）は呼ぶ側が別の糸で。
     */
    public interface Handler {
        boolean hello(Socket raw, String peer) throws IOException;
    }

    /** 口を開ける住所の1つ。ts＝Tailscale の口（受けるのは 100.64.0.0/10 から）・でなければ LAN の口（許可した LAN から）。 */
    public static final class Spot {
        public final String addr;
        public final boolean ts;

        public Spot(String addr, boolean ts) {
            this.addr = addr;
            this.ts = ts;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Spot && ((Spot) o).addr.equals(addr) && ((Spot) o).ts == ts;
        }

        @Override
        public int hashCode() {
            return addr.hashCode() * 2 + (ts ? 1 : 0);
        }

        @Override
        public String toString() {
            return addr;
        }
    }

    /** 試験の口（試験用に組んだ版だけ）: 受ける相手の住所の決まりを足す（エミュレーターの 10.0.2.2）。null＝足さない。 */
    public interface Extra {
        boolean allow(String peer);
    }

    /** 記録と知らせ（受け手の RecvLog へ・名前・札は書かない）。pressure＝読まずに閉じた（中継にも繋いでおく）・dead＝受け付けの輪が止まった。 */
    public interface Say {
        void say(String s);

        default void pressure(String why) {
        }

        /** which＝止まった口（開け直した新しい口を取り違えて閉じない・監査 2巡目）。 */
        default void dead(Door which) {
        }
    }

    /**
     * 数えの時計（ms・時刻の調整で飛ばない・監査 2巡目）。既定は nanoTime（素の Java・試験）。Android は寝ている間も進む
     * SystemClock.elapsedRealtime を入れる（nanoTime は深く寝ている間は止まる＝「1 時間」が延びる・監査 3巡目）。
     */
    public static volatile java.util.function.LongSupplier CLOCK = new java.util.function.LongSupplier() {
        @Override
        public long getAsLong() {
            return System.nanoTime() / 1_000_000L;
        }
    };

    public static long clock() {
        return CLOCK.getAsLong();
    }

    /**
     * 監査 3〜5巡目: 直の受け手が中継をやめてよいか（回線1つ分）＝その回線が今覚えている Tailscale の住所（known＝名乗りの kt を答えの h で縮めた物）の口が今開いている
     * （外の回線の電話から直に届く道がある）。覚えていない・その口が無い（Tailscale が切れた・別の住所になった・起こし直しで上がっていない・結べなかった）なら false
     * ＝中継にも繋いでおく（網の中の回線の電話からは直・外の回線の電話からは中継へ逃げて鳴る）。
     */
    public static boolean tsReachable(java.util.Collection<Spot> bound, java.util.Collection<String> known) {
        if (bound == null || known == null) return false;
        for (Spot s : bound) if (s.ts && known.contains(s.addr)) return true;
        return false;
    }

    /**
     * 監査 5巡目: 回線が名乗りで言った kt のうち、答え（ok・via）の h にも入っている Tailscale の住所だけ（並べ替えて「,」区切り）。
     * 回線は答えの h で直の住所を置き換える＝答えの後に回線が確かに持っているのはこれだけ（h を反映しない回線でも kt 以下＝中継を残す側）。h が空なら kt のまま。
     */
    public static String shrinkTs(String kt, String h) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        java.util.Set<String> inH = new java.util.HashSet<>();
        if (h != null) for (String a : h.split(",")) inH.add(a.trim());
        boolean noH = h == null || h.isEmpty();
        if (kt != null) for (String a : kt.split(",")) if (peerOk(true, a) && (noH || inH.contains(a))) out.add(a);
        return String.join(",", out);
    }

    /**
     * 監査 6巡目: 覚えを減らすだけ（今の覚え cur のうち allow にもある Tailscale の住所・並べ替えて「,」区切り）。
     * 断る名乗り・繋ぎ直しの名乗り・via の答えは、回線が古い写し（着信の時の札）から名乗っている事がある＝覚えを増やさない。
     */
    public static String keepOnly(String cur, String allow) {
        java.util.Set<String> ok = new java.util.HashSet<>();
        if (allow != null) for (String a : allow.split(",")) ok.add(a.trim());
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        if (cur != null) for (String a : cur.split(",")) if (peerOk(true, a) && ok.contains(a)) out.add(a);
        return String.join(",", out);
    }

    /** 叩き続けの数え（時刻は渡す＝試験できる）。口を開け直しても受け手の待ちの係が持ち続ける。 */
    public static final class Strikes {
        static final long MIN = 60_000L, HOUR = 3_600_000L, KNOWN = 24 * HOUR;
        static final int PER_MIN = 6, ALL_HOUR = 60, TS_HOUR = 120, KNOWN_PER_MIN = 30, PER_PEER_OPEN = 2;
        private final Map<String, ArrayDeque<Long>> fails = new HashMap<>();
        private final ArrayDeque<Long> all = new ArrayDeque<>();
        /** Tailscale の口の知らない線の全体（LAN の all とは別・監査 3巡目）。 */
        private final ArrayDeque<Long> allTs = new ArrayDeque<>();
        private final Map<String, Long> known = new HashMap<>();
        private final Map<String, ArrayDeque<Long>> conns = new HashMap<>();
        private final Map<String, Integer> open = new HashMap<>();

        private boolean isKnown(String peer, long now) {
            Long k = known.get(peer);
            return k != null && now - k < KNOWN;
        }

        /** 数えの上で読んでよいか（同時の本数は見ない）。LAN の口の物（全体の締め出しも効く）。 */
        public synchronized boolean allow(String peer, long now) {
            return allow(peer, now, false);
        }

        /** ts＝Tailscale の口（全体の数えは口の種類ごと＝LAN の攻め手が外の回線の電話の直の道を消せない・監査 2・3巡目）。 */
        public synchronized boolean allow(String peer, long now, boolean ts) {
            trim(now);
            if (isKnown(peer, now)) {
                ArrayDeque<Long> q = conns.get(peer);
                return q == null || q.size() < KNOWN_PER_MIN;
            }
            ArrayDeque<Long> q = fails.get(peer);
            if (q != null && q.size() >= PER_MIN) return false;
            return ts ? allTs.size() < TS_HOUR : all.size() < ALL_HOUR;
        }

        /** 線を受けた: 読んでよければ同時の本数を1つ数えて true（必ず leave で返す）。だめなら false（読まずに閉じる）。 */
        public synchronized boolean enter(String peer, long now) {
            return enter(peer, now, false);
        }

        public synchronized boolean enter(String peer, long now, boolean ts) {
            if (!allow(peer, now, ts)) return false;
            Integer o = open.get(peer);
            if (o != null && o >= PER_PEER_OPEN) return false;
            if (open.size() >= 256 && o == null) return false;
            open.put(peer, o == null ? 1 : o + 1);
            if (isKnown(peer, now)) {
                ArrayDeque<Long> q = conns.get(peer);
                if (q == null) {
                    q = new ArrayDeque<>();
                    conns.put(peer, q);
                }
                q.addLast(now);
            }
            return true;
        }

        /** 今その住所から名乗り前の線が何本あるか（試験と記録）。 */
        public synchronized int openCount(String peer) {
            Integer o = open.get(peer);
            return o == null ? 0 : o;
        }

        public synchronized void leave(String peer) {
            Integer o = open.get(peer);
            if (o == null || o <= 1) open.remove(peer);
            else open.put(peer, o - 1);
        }

        public synchronized void fail(String peer, long now) {
            fail(peer, now, true);
        }

        /** 札の通らなかった線。countAll＝LAN の口の全体に数える（false＝Tailscale の口の全体に数える）。知っている住所は数えない。 */
        public synchronized void fail(String peer, long now, boolean countAll) {
            if (isKnown(peer, now)) return;   // 知っている住所の失敗（網の切れ）は数えない
            if (countAll) all.addLast(now);
            else allTs.addLast(now);
            ArrayDeque<Long> q = fails.get(peer);
            if (q == null) {
                if (fails.size() >= 256) return;   // 住所ごとの表は 256 住所まで（全体の数えは上で済ませた）
                q = new ArrayDeque<>();
                fails.put(peer, q);
            }
            q.addLast(now);
        }

        public synchronized void pass(String peer, long now) {
            if (known.size() >= 64 && !known.containsKey(peer)) {
                String old = null;
                long t = Long.MAX_VALUE;
                for (Map.Entry<String, Long> e : known.entrySet()) if (e.getValue() < t) { t = e.getValue(); old = e.getKey(); }
                if (old != null) {
                    known.remove(old);
                    conns.remove(old);
                }
            }
            known.put(peer, now);
            fails.remove(peer);
        }

        /** 知らない住所ぜんぶを閉じている（LAN の口の全体の 1 時間 60 本を越えた）。 */
        public synchronized boolean lockedOut(long now) {
            trim(now);
            return all.size() >= ALL_HOUR;
        }

        /** Tailscale の口の知らない住所ぜんぶを閉じている（Tailscale の口の全体の 1 時間 120 本を越えた・監査 4巡目）。 */
        public synchronized boolean lockedOutTs(long now) {
            trim(now);
            return allTs.size() >= TS_HOUR;
        }

        private void trim(long now) {
            for (Iterator<Map.Entry<String, ArrayDeque<Long>>> it = fails.entrySet().iterator(); it.hasNext(); ) {
                ArrayDeque<Long> q = it.next().getValue();
                while (!q.isEmpty() && now - q.peekFirst() >= MIN) q.pollFirst();
                if (q.isEmpty()) it.remove();
            }
            for (Iterator<Map.Entry<String, ArrayDeque<Long>>> it = conns.entrySet().iterator(); it.hasNext(); ) {
                ArrayDeque<Long> q = it.next().getValue();
                while (!q.isEmpty() && now - q.peekFirst() >= MIN) q.pollFirst();
                if (q.isEmpty()) it.remove();
            }
            while (!all.isEmpty() && now - all.peekFirst() >= HOUR) all.pollFirst();
            while (!allTs.isEmpty() && now - allTs.peekFirst() >= HOUR) allTs.pollFirst();
        }
    }

    /**
     * 相手の住所が口の網か（LAN の口＝許可した LAN・Tailscale の口＝100.64.0.0/10）。自分の住所を知らない形＝公開の既定（同じ Wi-Fi の網）では LAN の相手を断る。
     * 0.5.11: 判定は Nets（範囲は組む時の既定）。
     */
    public static boolean peerOk(boolean tsSpot, String peer) {
        return peerOk(tsSpot, null, peer);
    }

    /** 0.5.11: 自分の住所 own に結んだ口が相手 peer を受けてよいか（公開の既定では LAN の口は own と同じ /24 からだけ・Nets.peerOk）。 */
    public static boolean peerOk(boolean tsSpot, String own, String peer) {
        if (peer == null) return false;
        return Nets.peerOk(tsSpot, own, peer);
    }

    private final List<ServerSocket> socks = new ArrayList<>();
    private final List<Spot> bound = new ArrayList<>();
    private final Handler handler;
    private final RecvLink.Gate gate;
    private final Strikes strikes;
    private final Extra extra;
    private final int port;
    private final Say say;
    private volatile boolean closed;
    /** 網の外から来た線の記録は 1 分に1行まで（叩き続けで記録が回って前の出来事が消えない・監査 1巡目の軽微）。 */
    private long outsideAt;
    private int outsideN;

    /**
     * 口を開ける（spots の住所ぜんぶ・結べなかった住所は飛ばして記録）。1つも結べなければ IOException。
     * extra＝試験の口（null が本番）。gate・strikes は受け手の待ちの係が持つ（口を開け直しても数えは続く）。gate は直の口だけの物を渡す（中継の J と分ける）。
     */
    public Door(List<Spot> spots, int port, Handler handler, RecvLink.Gate gate, Strikes strikes, Extra extra, Say say) throws IOException {
        this.port = port;
        this.handler = handler;
        this.gate = gate;
        this.strikes = strikes;
        this.extra = extra;
        this.say = say;
        IOException last = null;
        for (final Spot s : spots) {
            ServerSocket ss = new ServerSocket();
            try {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(InetAddress.getByName(s.addr), port), 8);
            } catch (IOException | RuntimeException e) {
                try { ss.close(); } catch (IOException ignored) { }
                last = e instanceof IOException ? (IOException) e : new IOException(e);
                say("口を開けられない（" + s + "・" + e.getClass().getSimpleName() + "）");   // 記録
                continue;
            }
            socks.add(ss);
            bound.add(s);
            final ServerSocket fs = ss;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop(fs, s);
                }
            }, "door-" + s.addr);
            t.setDaemon(true);
            t.start();
        }
        if (socks.isEmpty()) throw last != null ? last : new IOException("口を開ける住所が無い");
    }

    /** 結べた口の住所（結べなかった住所は入らない）。 */
    public List<Spot> spots() {
        return new ArrayList<>(bound);
    }

    public int port() {
        return port;
    }

    /** 実際に結んだ口（試験は口 0＝空いている口で開ける）。 */
    public int boundPort() {
        return socks.isEmpty() ? 0 : socks.get(0).getLocalPort();
    }

    private void say(String s) {
        try {
            if (say != null) say.say(s);
        } catch (RuntimeException ignored) {
        }
    }

    private void pressure(String why) {
        try {
            if (say != null) say.pressure(why);
        } catch (RuntimeException ignored) {
        }
    }

    private boolean outsideSaid;

    private synchronized void outside() {
        long now = clock();
        outsideN++;
        if (outsideSaid && now - outsideAt < 60_000L) return;
        say("口の網の外から来た線を閉じた（前の行から " + outsideN + " 本）");   // 記録
        outsideAt = now;
        outsideN = 0;
        outsideSaid = true;
    }

    private void loop(ServerSocket ss, Spot s) {
        while (!closed) {
            final Socket raw;
            try {
                raw = ss.accept();
            } catch (IOException | RuntimeException e) {
                if (!closed) {
                    say("口の受け付けが止まった（" + s + "・" + e.getClass().getSimpleName() + "）＝開け直す");   // 記録
                    try {
                        if (say != null) say.dead(this);
                    } catch (RuntimeException ignored) {
                    }
                }
                return;
            }
            final String peer = raw.getInetAddress() == null ? "" : raw.getInetAddress().getHostAddress();
            long now = clock();
            boolean netOk = peerOk(s.ts, s.addr, peer) || (extra != null && extra.allow(peer));
            if (!netOk) {
                try { raw.close(); } catch (IOException ignored) { }
                outside();
                continue;
            }
            if (!strikes.enter(peer, now, s.ts)) {
                try { raw.close(); } catch (IOException ignored) { }
                pressure((s.ts ? strikes.lockedOutTs(now) : strikes.lockedOut(now)) ? "知らない線が多すぎる" : "同じ住所から多すぎる");   // 記録
                continue;
            }
            if (!gate.enter()) {
                strikes.leave(peer);
                try { raw.close(); } catch (IOException ignored) { }
                pressure("名乗り前の線が多すぎる");   // 記録
                continue;
            }
            final boolean countAll = !s.ts;
            try {   // 糸を作る所から start まで（どこで投げても数えを返す・監査 3巡目）
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = false;
                        try {
                            raw.setTcpNoDelay(true);
                            ok = handler.hello(raw, peer);
                        } catch (IOException | RuntimeException e) {
                            ok = false;
                        } finally {
                            gate.leave();
                            strikes.leave(peer);
                            long t2 = clock();
                            if (ok) {
                                strikes.pass(peer, t2);
                            } else {
                                strikes.fail(peer, t2, countAll);
                                if (countAll ? strikes.lockedOut(t2) : strikes.lockedOutTs(t2)) pressure("知らない線が多すぎる");   // 記録
                            }
                            if (!ok) try { raw.close(); } catch (IOException ignored) { }
                        }
                    }
                }, "door-in");
                t.setDaemon(true);
                t.start();
            } catch (Throwable e) {   // 糸を作れない（監査 2巡目）＝数えを返して閉じ、中継にも繋がせる（輪は止めない）
                gate.leave();
                strikes.leave(peer);
                try { raw.close(); } catch (IOException ignored) { }
                pressure("糸を作れない");   // 記録
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        for (ServerSocket ss : socks) try { ss.close(); } catch (IOException ignored) { }
    }
}
