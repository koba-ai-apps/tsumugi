package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.Door;
import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.RecvLink;
import io.github.kobaaiapps.tsumugi.core.Where;

/**
 * 0.5.9 ②: 直に繋ぐ受け手の口の係（設計メモ（非公開） の 2-3・2-5・2-9）。待ちの係（RecvService）が持つ。
 *   - 見張る網: Wi-Fi か有線（VPN でない）＝許可した LAN の住所、VPN＝Tailscale の住所（100.64/10）。どちらも LinkProperties から取る
 *     （NetworkInterface の一覧は見ない＝テザリングの口・モバイル通信の CGNAT を取り違えない・査読 J2・J3）。住所の替わりは onLinkPropertiesChanged。
 *   - 口を開けるのは、直の回線がある（か直の QR を出している）間だけ。開ける住所が無ければ閉じる。
 *   - 自分の LAN の住所が替わったら（網ごとに覚えた最後の住所と違う）直の回線を確かめ前へ戻す＝回線の電話が新しい住所で繋いでくるまで中継にも繋ぐ（2-7）。
 */
final class DirectDoor {
    /** 口を開けた・閉じた・住所が替わった（待ちの係が中継の要る・要らないを見直す）。 */
    interface Changed {
        void changed(String why);
    }

    private static volatile DirectDoor live;
    /** 口が叩かれて読まずに閉じた時から、この長さは中継にも繋いでおく（直が駄目でも中継へ逃げて鳴る・監査 1巡目の重要）。 */
    static final long BACKUP_MS = 60 * 60_000L;

    private final Context app;
    private final Door.Handler handler;
    private final RecvLink.Gate gate;
    private final Door.Strikes strikes = new Door.Strikes();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    /** 中継にも繋いでおく期限（elapsedRealtime・0＝無し）。 */
    private volatile long backupUntil;
    private final Changed changed;
    private final Object lock = new Object();
    private final Map<Network, List<String>> lan = new HashMap<>(), ts = new HashMap<>();
    private ConnectivityManager.NetworkCallback cbLan, cbVpn;
    private Door door;
    private List<Door.Spot> openSpots = new ArrayList<>();
    /** 口を開ける時に頼んだ住所（結べなかった住所も入る＝開け直すかの比べに使う）。openSpots は結べた住所（画面）。 */
    private List<Door.Spot> asked = new ArrayList<>();
    private volatile boolean stopped;

    DirectDoor(Context c, Door.Handler handler, RecvLink.Gate gate, Changed changed) {
        this.app = c.getApplicationContext();
        this.handler = handler;
        this.gate = gate;
        this.changed = changed;
    }

    void start() {
        live = this;
        // 叩き続けの数えの時計は寝ている間も進む時計に（nanoTime は深く寝ている間は止まる＝1 時間の締め出しが延びる・監査 3巡目）
        Door.CLOCK = new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return android.os.SystemClock.elapsedRealtime();
            }
        };
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        // 既定の NOT_VPN のまま＝VPN の網は来ない（VPN は下の網の Wi-Fi も名乗る）
        NetworkRequest wifi = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build();
        cbLan = callback(lan, false);
        cm.registerNetworkCallback(wifi, cbLan);
        NetworkRequest vpn = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
        cbVpn = callback(ts, true);
        try {
            cm.registerNetworkCallback(vpn, cbVpn);
        } catch (RuntimeException e) {   // VPN の網を見張れない（機種）＝Tailscale の口は開けない
            cbVpn = null;
            RecvLog.add(app, "VPN の網を見張れない（" + e.getClass().getSimpleName() + "）＝Tailscale の口は開けない");
        }
    }

    void stop() {
        stopped = true;
        if (live == this) live = null;
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (ConnectivityManager.NetworkCallback cb : new ConnectivityManager.NetworkCallback[]{cbLan, cbVpn}) {
            if (cb == null) continue;
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (RuntimeException ignored) {
            }
        }
        closeDoor("待ち受けを止めた");   // 記録
    }

    private ConnectivityManager.NetworkCallback callback(final Map<Network, List<String>> into, final boolean tsNet) {
        return new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
                // その網の IPv4 を全部覚え、口を開ける住所は spotsNow で選ぶ（試験の口を後から入れても効くように）
                List<String> got = new ArrayList<>();
                for (LinkAddress a : lp.getLinkAddresses()) {
                    if (a.getAddress() instanceof Inet4Address) got.add(a.getAddress().getHostAddress());
                }
                synchronized (lock) {
                    into.put(n, got);
                }
                if (!tsNet) for (String s : got) if (RecvStore.setOwn(app, s)) ownChanged(s);
                refresh("網の住所が替わった");   // 記録
            }

            @Override
            public void onLost(Network n) {
                synchronized (lock) {
                    into.remove(n);
                }
                refresh("網が無くなった");   // 記録
            }
        };
    }

    /** 自分の許可した LAN の住所が替わった＝直の回線を確かめ前へ（回線の電話が新しい住所で繋いでくるまで中継にも繋ぐ）。 */
    private void ownChanged(String s) {
        if (RecvStore.setUnsure(app, null, true)) {
            RecvLog.add(app, "自分の住所が替わった（" + io.github.kobaaiapps.tsumugi.core.Nets.label(s) + "）＝回線が直に繋いでくるまで中継にも繋ぐ");
            Recv.changed();
        }
    }

    /** 試験の口（試験用に組んだ版だけ）: 載せる住所（空＝本番）。 */
    private String testAdv() {
        return io.github.kobaaiapps.tsumugi.TestBuild.ON ? RecvStore.testDirect(app) : "";
    }

    /** 口を開けるべきか（直の回線がある・か直の QR を出している）。 */
    static boolean wanted(Context c) {
        if (Recv.directPairOpen()) return true;
        for (Line l : RecvStore.lines(c)) if (l.direct) return true;
        return false;
    }

    /** 今の網で口を開ける住所（LAN が先・Tailscale が後）。 */
    private List<Door.Spot> spotsNow() {
        List<Door.Spot> out = new ArrayList<>();
        boolean test = !testAdv().isEmpty();
        synchronized (lock) {
            // LAN の口＝Wi-Fi（か有線）の網の許可した LAN の住所／Tailscale の口＝VPN の網の 100.64/10 の住所（モバイル通信の CGNAT は VPN の網に無い）
            for (List<String> l : lan.values()) {
                for (String s : l) if ((Where.homeLan(s) || test) && !out.contains(new Door.Spot(s, false))) out.add(new Door.Spot(s, false));
            }
            for (List<String> l : ts.values()) {
                for (String s : l) if (Door.peerOk(true, s) && !out.contains(new Door.Spot(s, true))) out.add(new Door.Spot(s, true));
            }
        }
        // 試験の口（試験用に組んだ版だけ）: エミュレーターへは adb forward（端末の 127.0.0.1）で入る
        if (!out.isEmpty() && test) out.add(new Door.Spot("127.0.0.1", false));
        return out;
    }

    /** 網・回線の繋ぎ方が替わった: 口を開ける・結び直す・閉じる。 */
    void refresh(String why) {
        if (stopped) return;
        List<Door.Spot> want = wanted(app) ? spotsNow() : new ArrayList<Door.Spot>();
        boolean opened = false, closed = false;
        synchronized (lock) {
            if (stopped) return;   // 止める（stop）と入れ違って、止めた後に口を開けない（監査 1巡目の軽微）
            // 比べるのは頼んだ住所（結べなかった住所が1つあっても、網の知らせのたびに開け直さない・監査 2巡目）
            if (door != null && want.containsAll(asked) && asked.containsAll(want)) return;
            if (door == null && want.isEmpty()) return;
            if (door != null) {
                door.close();
                door = null;
                closed = true;
            }
            openSpots = new ArrayList<>();
            asked = new ArrayList<>(want);
            if (!want.isEmpty()) {
                final String adv = testAdv();
                Door.Extra extra = adv.isEmpty() ? null : new Door.Extra() {
                    @Override
                    public boolean allow(String peer) {
                        // エミュレーターの道と adb forward（試験用に組んだ版だけ）
                        return peer.startsWith("10.0.2.") || peer.equals("127.0.0.1");
                    }
                };
                try {
                    door = new Door(want, Pc.DIRECT_PORT, handler, gate, strikes, extra, new Door.Say() {
                        @Override
                        public void say(String s) {
                            RecvLog.add(app, s);
                        }

                        @Override
                        public void pressure(String why) {
                            onPressure(why);
                        }

                        @Override
                        public void dead(Door which) {
                            onDead(which);
                        }
                    });
                    openSpots = door.spots();
                    opened = true;
                } catch (IOException e) {
                    RecvLog.add(app, "直の口を開けられない（" + e.getClass().getSimpleName() + "）");
                }
            }
        }
        if (opened) RecvLog.add(app, "直の口を開けた（" + openSpots.size() + " か所・口 " + Pc.DIRECT_PORT + "・" + why + "）");
        else if (closed) RecvLog.add(app, "直の口を閉じた（" + why + "）");
        // 口の種類が減った・一部が結べなかった時の扱いは、監査 3〜5巡目で tsReachable（直の回線が覚えている Tailscale の住所の口が開いているか）に一本化した
        if (opened || closed) {
            changed.changed(why);
            Recv.changed();
        }
    }

    /**
     * 口が叩かれて読まずに閉じた（数え・席の上限）: これから BACKUP_MS は中継にも繋いでおく（全部の回線が直で確かめ済みでも）。
     * 始まった時だけ記録して待ちの係に見直させ、期限が来たらもう一度見直させる。
     */
    private void onPressure(String why) {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean was = now < backupUntil;
        backupUntil = now + BACKUP_MS;
        if (was) return;
        // 中継へ繋ぎ始めるまで眠り直さない（数秒だけ CPU の鍵・監査 2巡目の軽微）
        try {
            android.os.PowerManager pm = (android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:doorpressure").acquire(10_000L);
        } catch (RuntimeException ignored) {
        }
        RecvLog.add(app, "直の口が叩かれている（" + why + "）＝1 時間は中継にも繋いでおく");
        changed.changed("口が叩かれている");   // 記録
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!stopped && android.os.SystemClock.elapsedRealtime() >= backupUntil) RecvService.rewire("口の守りの期限");   // 記録
                else if (!stopped) main.postDelayed(this, Math.max(1000L, backupUntil - android.os.SystemClock.elapsedRealtime()));
            }
        }, BACKUP_MS + 1000);
    }

    /** 受け付けの輪が止まった: 口を捨てて開け直す（開けられなければ、口が閉じている＝中継にも繋ぐ）。続けて止まる時は開け直さない（次の網の替わりまで）。 */
    private void onDead(Door which) {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean again = now - lastDead > 10_000L;
        synchronized (lock) {
            if (door != which) return;   // もう開け直した後の古い口の知らせ（新しい口を閉じない・監査 2巡目）
            lastDead = now;
            door.close();
            door = null;
            openSpots = new ArrayList<>();
            asked = new ArrayList<>();
        }
        // 先に開け直し、開けられなかった時だけ待ちの係へ（口が閉じている＝中継にも繋ぐ）。開けられた時は refresh が知らせる（監査 2巡目）
        if (again) refresh("口の受け付けが止まった");   // 記録
        if (!open()) {
            changed.changed("口の受け付けが止まった");   // 記録
            Recv.changed();   // 画面の口の住所も消す（監査 3巡目の軽微）
        }
    }

    private volatile long lastDead;

    /**
     * 監査 3・4巡目: 全部の直の回線について、その回線が名乗りで言った（今覚えている）Tailscale の住所の口が今開いているか（外の回線から直に届く道がある）。
     * どれか1つでも無ければ直の受け手も中継にも繋いでおく（Tailscale が無い・切れた・別の住所になった・起こし直しで上がっていない・結べなかった・
     * 回線が古い住所しか知らない・古い回線で何も言わない、のどれでも同じに倒れる）。直の回線が無ければ false（中継の要る要らないは needRelay の前の条件が決める）。
     * 試験用に組んだ版で試験の口の住所に Tailscale の住所が入っていれば、それを開いている口とみなす（エミュレーターに Tailscale が無い）。
     */
    static boolean tsReachable(Context c) {
        List<Door.Spot> bound = boundTs();
        if (bound == null) return false;
        boolean any = false;
        for (Line l : RecvStore.lines(c)) {
            if (!l.direct) continue;
            any = true;
            if (!Door.tsReachable(bound, RecvStore.knownTs(c, l.dev))) return false;
        }
        return any;
    }

    /** 監査 6巡目: 回線 dev 1つについて、外の回線から直に届くか（画面の回線の行に「中継にも繋いでいる訳」を出す）。 */
    static boolean tsReachable(Context c, String dev) {
        List<Door.Spot> bound = boundTs();
        return bound != null && Door.tsReachable(bound, RecvStore.knownTs(c, dev));
    }

    /** 今結べている口（試験用の版は試験の口の Tailscale の住所も開いている口とみなす）。口の係が居なければ null。 */
    private static List<Door.Spot> boundTs() {
        DirectDoor d = live;
        if (d == null) return null;
        List<Door.Spot> bound;
        synchronized (d.lock) {
            bound = d.door != null ? new ArrayList<>(d.openSpots) : new ArrayList<Door.Spot>();
        }
        String adv = d.testAdv();
        if (!adv.isEmpty() && !bound.isEmpty()) for (String a : adv.split(",")) if (Door.peerOk(true, a)) bound.add(new Door.Spot(a, true));
        return bound;
    }

    /** 中継にも繋いでおく間か（口が叩かれた後の 1 時間）。 */
    static boolean backup() {
        DirectDoor d = live;
        return d != null && android.os.SystemClock.elapsedRealtime() < d.backupUntil;
    }

    private void closeDoor(String why) {
        boolean closed;
        synchronized (lock) {
            closed = door != null;
            if (door != null) door.close();
            door = null;
            openSpots = new ArrayList<>();
            asked = new ArrayList<>();
        }
        if (closed) RecvLog.add(app, "直の口を閉じた（" + why + "）");
    }

    /** 口が開いているか（待ちの係の様子・画面）。 */
    static boolean open() {
        DirectDoor d = live;
        if (d == null) return false;
        synchronized (d.lock) {
            return d.door != null;
        }
    }

    /** 今の網で直に待てるか（via の答え・足す時の QR）＝許可した LAN か Tailscale の住所がある。 */
    static boolean canListen() {
        DirectDoor d = live;
        return d != null && !d.spotsNow().isEmpty();
    }

    /**
     * 回線へ伝える住所（ok・via・QR の h）: 今の住所＋網ごとに覚えた許可した LAN の住所（重なりは除く・6 個まで）。無ければ ""。
     * 試験用に組んだ版で試験の口が入っていれば、その住所だけ。
     */
    static String hosts(Context c) {
        DirectDoor d = live;
        if (d != null && !d.testAdv().isEmpty()) return d.testAdv();
        List<String> out = new ArrayList<>();
        if (d != null) {
            // 口が開いていれば結べた住所だけ（結べなかった住所を回線に伝えない・監査 2巡目）・開く前（直の QR を出した直後）は今の網の住所
            List<Door.Spot> from;
            synchronized (d.lock) {
                from = d.door != null ? new ArrayList<>(d.openSpots) : null;
            }
            if (from == null) from = d.spotsNow();
            for (Door.Spot s : from) if (!out.contains(s.addr) && !s.addr.equals("127.0.0.1")) out.add(s.addr);
        }
        for (String s : RecvStore.own(c)) if (!out.contains(s)) out.add(s);
        while (out.size() > 6) out.remove(out.size() - 1);
        String h = String.join(",", out);
        return Pc.hostsOk(h) ? h : "";
    }

    /** 画面に出す今の口の住所（「LAN の住所・Tailscale の住所」を「・」で・無ければ ""）。 */
    static String shown() {
        DirectDoor d = live;
        if (d == null) return "";
        synchronized (d.lock) {
            if (d.door == null) return "";
            List<String> a = new ArrayList<>();
            for (Door.Spot s : d.openSpots) a.add(s.addr);
            return String.join("・", a);   // 印（RecvTestReceiver がこの区切りで読む）
        }
    }
}
