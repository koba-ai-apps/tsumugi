package io.github.kobaaiapps.tsumugi;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.DialRule;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.RelayClient;
import io.github.kobaaiapps.tsumugi.core.SelfCert;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.tsumugi.recv.Recv;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;
import rikka.shizuku.Shizuku;

/**
 * 回線の電話の待ちの係（0.4b・設計メモ（非公開） の 4・決まった事 2「回線の電話は Wi-Fi の時いつも待つ」）。前面のサービス・知らせ「つむぎ待ち受け中」。
 * 受け手からいつでもかけられるように、中継へ待ちの線（PROTOCOL-relay.md の A＝受け手の待ちと同じ物・宛先はこのアプリの証明書の指紋）を1本持つ。
 *   動くのは: 回線の役（Android 14 以上）・発信を許した中継ごしの受け手が1台以上ある時だけ（無ければ止まる）。
 *   繋ぐのは Wi-Fi に居る時だけ。Wi-Fi そのものを見て、線も Wi-Fi に結ぶ（Tailscale の VPN ごしにモバイル通信へ逃げない）。Wi-Fi に居ない時は待つだけ。
 *   Shizuku が止まっている時は線を閉じる（待っていると受け手に「つながる」と見えて、押してから時間切れになる）。
 *   待っている間は shell の係を起こしたままにする（T_HOLD・中継の合図のたびに 20 分伸ばす）＝呼ばれてから係を起こす時間を無くす。
 *   knock が来たら、係へ「この管へ入れ」（T_JOIN）。係が自分で J を張り、受け手の頼みを確かめて発信する（番号の決まり・許し・回数は係）。
 *   呼ばれる回数はアプリの側でも縛る（1 分 6 回・1 時間 30 回＝網の中の機器が宛先を呼び続けて係を起こし続けない・越えたら deny）。
 *   寝ている間は、受け手の待ちと同じく目覚ましで合図の途絶えを確かめる（最後の合図＋間隔＋70 秒で突く・突いても来なければ繋ぎ直す）。
 * 受け手の役の待ち受け（recv/RecvService）とは別の係（両方入の電話も動く・知らせも別）。
 */
public final class LineWait extends Service {
    /** 様子（Words.lineWait の言葉）。 */
    static final String OFF = "off", UP = "up", DOWN = "down", WIFI = "wifi", SHIZUKU = "shizuku", NONE = "none", AWAY = "away";
    private static final int NOTE = 51;
    private static final String CH = "line_wait";
    private static final int TIMEOUT_MS = 5000;
    private static final int POKE_SLACK_SEC = 70;
    private static final long CONNECT_WATCH_MS = 30_000L;
    private static final long IDLE_WATCH_MS = 15 * 60_000L;
    /** 係に「終わらない」を頼む長さ（中継の合図 5 分ごとに伸ばす）。 */
    private static final long HOLD_MS = 20 * 60_000L;
    static final String ALARM = "io.github.kobaaiapps.tsumugi.LINE_ALARM";
    /** ensure の訳: 発信の許しを替えた（動いていれば繋ぎ直す・待つ中継の住所が替わるかもしれない）。 */
    static final String REWIRE = "発信の許しを替えた";   // 印（ensure で比べる・記録にも書く）

    private static volatile LineWait live;
    private static volatile String state = OFF;

    private final Object lock = new Object();
    /** 呼ばれた回数の縛り（全部の knock で1つ・アプリが動いている間）。 */
    private final DialRule.Rate knocks = new DialRule.Rate(10, 60);
    private volatile boolean stopping, kick;
    private volatile RelayClient rc;
    private volatile Network wifi;
    private volatile long seenEl, pokeEl, connectEl, backoffEnd, holdEl;
    private Thread loop;
    private ConnectivityManager.NetworkCallback cb;
    private PowerManager.WakeLock alarmLock;
    private SelfCert cert;
    private final Shizuku.OnBinderReceivedListener onShizuku = new Shizuku.OnBinderReceivedListener() {
        @Override
        public void onBinderReceived() {
            kickLoop("Shizuku が戻った");   // 印（kickLoop で比べる）
        }
    };
    /** Shizuku が止まったら、すぐ線を閉じる（待っていると受け手に「届きます」と見えて、押してから断られる・査読 軽微 d）。 */
    private final Shizuku.OnBinderDeadListener onShizukuDead = new Shizuku.OnBinderDeadListener() {
        @Override
        public void onBinderDead() {
            Log.add(LineWait.this, "Shizuku が止まった＝待ちの線を閉じる");
            Shell.forget();
            kickLoop("Shizuku が止まった");   // 記録
        }
    };

    // ---- 外から

    /** 動くべきか（回線の役・Android 14 以上・発信を許した中継ごしの受け手がある）。 */
    static boolean wanted(Context c) {
        if (Build.VERSION.SDK_INT < 34) return false;
        // 受け手の役も入の電話では待たない（同じ証明書＝同じ宛先で受け手の待ちと中継の上で追い出し合う・査読 2026-11-24 重要1）
        if (Recv.enabled(c)) return false;
        return !targets(c).isEmpty();
    }

    /** 発信を許した受け手はあるが、受け手の役が入なので待たない（⚙ の行に訳を出す）。 */
    static boolean blockedByRecv(Context c) {
        return Build.VERSION.SDK_INT >= 34 && Recv.enabled(c) && !targets(c).isEmpty();
    }

    /** 待つ受け手（発信を許した・0.5.13 から連絡先を見せる中継ごしの受け手・札つき）。 */
    static List<Pc> targets(Context c) {
        List<String> ok = Store.dialAllowed(c), book = Store.bookShow(c);
        List<Pc> out = new ArrayList<>();
        for (Pc p : Store.pcs(c)) if (p.relay && p.paired() && (ok.contains(p.fp) || book.contains(p.fp))) out.add(p);
        return out;
    }

    /** 動くべきなら起こす・そうでなければ止める（アプリを開いた時・許しを替えた時・再起動の後）。 */
    public static void ensure(Context c, String why) {
        Context app = c.getApplicationContext();
        if (!wanted(app)) {
            LineWait s = live;
            if (s != null) s.stopSelf();
            cancelAlarm(app);
            state = OFF;
            return;
        }
        if (live != null) {
            // 動いている時は、許しを替えた時だけ繋ぎ直す（アプリを開くたびに張り直すと、その間の knock が時間切れになる・査読 軽微 b）
            if (why.equals(REWIRE)) live.kickLoop(why);
            return;
        }
        try {
            app.startForegroundService(new Intent(app, LineWait.class).putExtra("why", why));
        } catch (RuntimeException e) {
            // 裏から前面の係を起こせない（電池の最適化の内にいる時など）＝15 分後にもう一度
            Log.add(app, "待ちの係を起こせない（" + why + "・" + e.getClass().getSimpleName() + "）");
            alarmIn(app, IDLE_WATCH_MS);
        }
    }

    /** 今の様子（⚙ の行）。 */
    static String state(Context c) {
        return wanted(c) ? state : OFF;
    }

    /** このアプリの宛先（証明書の指紋）。作れなければ ""。 */
    static String myFp(Context c) {
        try {
            return Recv.cert(c).fp();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 目覚まし（LineWait.Alarm から・主の糸）。 */
    static void alarm(Context c) {
        final LineWait s = live;
        if (s == null) {
            ensure(c, "目覚まし");   // 記録
            return;
        }
        s.alarmLock.acquire(15000);
        new Thread(new Runnable() {
            @Override
            public void run() {
                s.onAlarm();
            }
        }, "line-alarm").start();
    }

    /** 目覚ましの受け口（アプリの中だけ・exported=false）。 */
    public static final class Alarm extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (ALARM.equals(i.getAction())) alarm(c.getApplicationContext());
        }
    }

    // ---- 一生

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        alarmLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:linealarm");
        alarmLock.setReferenceCounted(false);
        channel(this);
    }

    private static void channel(Context c) {
        NotificationChannel ch = new NotificationChannel(CH, Txt.t("n_ch_line_wait"), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
    }

    /**
     * 言語が替わった（Lang.changed から・主の糸）: 知らせの種類の名前を付け直し（作ってあった時だけ）、待ちの知らせが出ていれば今の言語で出し直す。
     * 待ちの線・係は替えない（繋ぎ直さない）。発信中の知らせ（DialWatch）と自動起動の知らせの種類（UpdatedReceiver）も同じく。
     */
    public static void langChanged(Context c) {
        try {
            Context app = c.getApplicationContext();
            NotificationManager m = (NotificationManager) app.getSystemService(NOTIFICATION_SERVICE);
            if (m.getNotificationChannel(CH) != null) channel(app);
            LineWait s = live;
            if (s != null && !s.stopping) m.notify(NOTE, s.note(state));
        } catch (RuntimeException ignored) {
            // 出し直せなくても落とさない（次に出す時に今の言語になる）
        }
        DialWatch.langChanged(c);
        UpdatedReceiver.langChanged(c);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        try {
            Recv.startWaitFg(this, NOTE, note(state));   // 先に必ず前面にする（前面にする前に止めると Android がアプリごと落とす）
        } catch (RuntimeException e) {
            Log.add(this, "待ちの係の知らせを出せない（" + e.getClass().getSimpleName() + "）");
            alarmIn(this, IDLE_WATCH_MS);
            stopSelf();
            return START_NOT_STICKY;
        }
        live = this;
        if (!wanted(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (loop == null) {
            try {
                cert = Recv.cert(this);
            } catch (RuntimeException e) {
                Log.add(this, "証明書が無いので待てない");
                stopSelf();
                return START_NOT_STICKY;
            }
            String why = i != null ? i.getStringExtra("why") : null;
            Log.add(this, "受け手からの発信を待ち始めた（" + (why != null ? why : "Android が起こし直した") + "）");
            listenWifi();
            try {
                Shizuku.addBinderReceivedListener(onShizuku);
                Shizuku.addBinderDeadListener(onShizukuDead);
            } catch (Throwable ignored) {
            }
            loop = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "line-wait");
            loop.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        synchronized (lock) {
            stopping = true;
            lock.notifyAll();
        }
        if (live == this) live = null;
        if (cb != null) {
            try {
                ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(cb);
            } catch (RuntimeException ignored) {
            }
        }
        try {
            Shizuku.removeBinderReceivedListener(onShizuku);
            Shizuku.removeBinderDeadListener(onShizukuDead);
        } catch (Throwable ignored) {
        }
        closeAsync(rc);
        cancelAlarm(this);
        if (alarmLock.isHeld()) alarmLock.release();
        state = OFF;
        holdAsync(0);   // 係の「終わらない」を外す（係は用が無くなって 60 秒で終わる）
        Log.add(this, "受け手からの発信を待つのをやめた");
        super.onDestroy();
    }

    private void setState(String s) {
        if (s.equals(state)) return;
        state = s;
        if (stopping) return;
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE, note(s));
        } catch (RuntimeException ignored) {
        }
    }

    private Notification note(String st) {
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(Txt.f("n_line_wait_title", Lang.res(this).getString(R.string.app_name)))
                .setContentText(Words.lineWait(st))
                .setOngoing(true)
                .setShowWhen(false)
                .setLocalOnly(true);
        if (open != null) b.setContentIntent(PendingIntent.getActivity(this, 50, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        return b.build();
    }

    private static void closeAsync(final RelayClient r) {
        if (r == null) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                r.close();
            }
        }, "line-close").start();
    }

    private void kickLoop(String why) {
        synchronized (lock) {
            kick = true;
            lock.notifyAll();
        }
        RelayClient r = rc;
        if (r != null && !why.equals("Shizuku が戻った")) {   // 印
            Log.add(this, "繋ぎ直す（" + why + "）");
            closeAsync(r);
        }
    }

    // ---- Wi-Fi の見張り（Wi-Fi そのもの・VPN は数えない）

    private void listenWifi() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        // 既定の NOT_VPN のまま＝VPN（Tailscale）の網は来ない（VPN は下の網の WIFI も名乗る・査読 2026-11-24 重要2）。
        // Wi-Fi の網は集まりで持ち、全部無くなった時だけ「Wi-Fi に居ない」
        NetworkRequest req = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
        final java.util.LinkedHashSet<Network> all = new java.util.LinkedHashSet<>();
        cb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                Network use;
                synchronized (all) {
                    all.add(n);
                    use = wifi != null && all.contains(wifi) ? wifi : n;
                }
                setWifi(use);
            }

            @Override
            public void onLost(Network n) {
                Network use;
                synchronized (all) {
                    all.remove(n);
                    use = all.isEmpty() ? null : n.equals(wifi) ? all.iterator().next() : wifi;
                }
                setWifi(use);
            }

            /** 0.5.9: 住所が付いた・替わった（繋いだ直後は住所がまだ無い）＝許可した LAN かを見直す（査読 J4）。 */
            @Override
            public void onLinkPropertiesChanged(Network n, android.net.LinkProperties lp) {
                if (!n.equals(wifi)) return;
                boolean home = Away.homeNet(LineWait.this, n);
                Boolean was = lastHome;
                lastHome = home;
                if (was != null && was != home) kickLoop(home ? "許可した Wi-Fi になった" : "許可した Wi-Fi でなくなった");   // 記録
            }
        };
        cm.registerNetworkCallback(req, cb);
    }

    /** 0.5.9: 最後に見た Wi-Fi の網が許可した LAN だったか（null＝まだ見ていない）。 */
    private volatile Boolean lastHome;

    /** 0.5.9 ①: この Wi-Fi で待つか＝許可した LAN（か分からない）か、「回線の電話が外の時も鳴らす」にした受け手が発信を許されている（設計メモ（非公開） の 1-4）。 */
    private boolean waitHere(Network n) {
        boolean home = Away.homeNet(this, n);
        lastHome = home;
        if (home) return true;
        List<String> ok = Store.awayRing(this);
        for (Pc p : targets(this)) if (ok.contains(p.fp)) return true;
        return false;
    }

    private void setWifi(Network n) {
        synchronized (lock) {
            if (n == null ? wifi == null : n.equals(wifi)) return;
            wifi = n;
            kick = true;
            lock.notifyAll();
        }
        Log.add(this, n == null ? "Wi-Fi が無くなった＝待つのをやめる" : "Wi-Fi につながった＝待つ");
        closeAsync(rc);
    }

    // ---- 待ちの線の輪

    private void loop() {
        int fails = 0;
        // 0.5.1: Wi-Fi に直に結べない時（外し道の無い VPN＝回線の電話の Tailscale は bypassable=false で、結んだ線は毎回 SocketException・11/25 実機）は
        // 普通の道（VPN ごし）で中継へ繋ぐ。Wi-Fi に居る間だけ待つ決まりは変えない。Wi-Fi が替わったら結ぶ方から試し直す
        boolean plain = false;
        Network plainFor = null;
        while (!stopping) {
            long wait;
            try {
                Network n;
                synchronized (lock) {
                    kick = false;
                    n = wifi;
                }
                List<Pc> ts = targets(this);
                if (ts.isEmpty()) {
                    setState(NONE);
                    stopSelf();
                    return;
                }
                if (n == null) {
                    setState(WIFI);
                    waitKick(IDLE_WATCH_MS);
                    fails = 0;
                    continue;
                }
                if (!waitHere(n)) {   // 0.5.9 ①: よその Wi-Fi（外）＝待たない
                    setState(AWAY);
                    waitKick(IDLE_WATCH_MS);
                    fails = 0;
                    continue;
                }
                if (!Shell.granted() || !hold()) {   // Shizuku が止まっている・係を起こせない＝線を持たない
                    setState(SHIZUKU);
                    waitKick(IDLE_WATCH_MS);
                    continue;
                }
                setState(DOWN);
                if (plain && !n.equals(plainFor)) plain = false;
                final boolean viaPlain = plain;
                final RelayClient[] me = new RelayClient[1];
                RelayClient r = new RelayClient(cert, hosts(ts), Relay.PORT, new RelayClient.Knock() {
                    @Override
                    public void knock(String host, String tun) {
                        onKnock(me[0], host, tun);
                    }
                }, viaPlain ? null : n.getSocketFactory());
                me[0] = r;
                r.onSeen(new Runnable() {
                    @Override
                    public void run() {
                        seenEl = SystemClock.elapsedRealtime();
                        pokeEl = 0;
                        int p = me[0].pingSec();
                        if (p > 0) {
                            setState(UP);
                            alarmIn(LineWait.this, (p + POKE_SLACK_SEC) * 1000L);
                        }
                        if (seenEl - holdEl > 60_000L) holdAsync(HOLD_MS);   // 合図のたびに係の「終わらない」を伸ばす
                    }
                });
                synchronized (lock) {
                    if (stopping || kick || wifi != n) continue;
                    rc = r;
                }
                connectEl = SystemClock.elapsedRealtime();
                alarmIn(this, CONNECT_WATCH_MS);
                String why = null;
                try {
                    r.run(TIMEOUT_MS);
                } catch (IOException e) {
                    why = e.getClass().getSimpleName();
                }
                boolean wasUp = r.pingSec() > 0;
                rc = null;
                pokeEl = 0;
                setState(DOWN);
                if (stopping) break;
                if (why == null) {
                    fails = 0;
                    continue;
                }
                Log.add(this, wasUp ? "待ちの線が切れた（" + why + "）" : "中継につながらない（" + why + (viaPlain ? "・普通の道" : "") + "）");
                if (!wasUp && !viaPlain && "Unbound".equals(why)) {   // Wi-Fi に結べない（Relay.Unbound だけ＝普通の切断とは分ける）＝次は普通の道で（すぐ試す）
                    plain = true;
                    plainFor = n;
                    Log.add(this, "Wi-Fi に直に結べない＝普通の道（VPN ごし）で繋ぐ");
                    continue;
                }
                fails = wasUp ? 1 : fails + 1;
                if (viaPlain && !wasUp && fails >= 3) plain = false;   // 普通の道でも続けて繋がらない＝結ぶ方から試し直す（査読 11/25）
            } catch (RuntimeException e) {
                rc = null;
                Log.add(this, "待ちの輪で失敗（" + e.getClass().getSimpleName() + "）");
                fails++;
            }
            wait = RelayClient.backoff(fails);
            backoffEnd = SystemClock.elapsedRealtime() + wait;
            alarmIn(this, wait);
            waitKick(wait);
        }
    }

    /** kick・止める・ms が過ぎるまで待つ。 */
    private void waitKick(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        if (ms >= IDLE_WATCH_MS) alarmIn(this, ms);   // 目覚ましの鎖を切らない
        synchronized (lock) {
            while (!stopping && !kick) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** 待つ中継の住所（発信を許した受け手の中継の住所・重なりは除く・LAN が先）。 */
    private static String[] hosts(List<Pc> ts) {
        List<String> lan = new ArrayList<>(), tsn = new ArrayList<>();
        for (Pc p : ts) {
            for (String h : p.hosts) {
                List<String> to = h.startsWith("100.") ? tsn : lan;
                if (!lan.contains(h) && !tsn.contains(h)) to.add(h);
            }
        }
        lan.addAll(tsn);
        return lan.toArray(new String[0]);
    }

    /** 係に「待っている間は終わらない」を頼む（塞ぐ・最長 5 秒）。係を結べなければ false。 */
    private boolean hold() {
        final String[] got = new String[1];
        final Object w = new Object();
        Shell.bind(this, 4000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r = null;
                        if (b != null) {
                            try {
                                r = Shell.call(b, BridgeService.T_HOLD, String.valueOf(HOLD_MS));
                            } catch (Exception e) {
                                Shell.forget();
                            }
                        }
                        synchronized (w) {
                            got[0] = r == null ? "" : r;
                            w.notifyAll();
                        }
                    }
                }, "line-hold").start();
            }
        });
        long end = SystemClock.elapsedRealtime() + 5000;
        synchronized (w) {
            while (got[0] == null) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                try {
                    w.wait(left);
                } catch (InterruptedException e) {
                    return false;
                }
            }
        }
        boolean ok = "ok".equals(got[0]);
        if (ok) holdEl = SystemClock.elapsedRealtime();
        return ok;
    }

    /** 係の「終わらない」を伸ばす・外す（塞がない）。結べなかったら線を閉じる（Shizuku が止まった＝輪が SHIZUKU で待つ）。 */
    private void holdAsync(final long ms) {
        final Context app = getApplicationContext();
        Shell.bind(app, 4000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    if (ms > 0 && !stopping) {
                        Log.add(app, "係を結べない（" + why + "）＝待ちの線を閉じる");
                        closeAsync(rc);
                    }
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Shell.call(b, BridgeService.T_HOLD, String.valueOf(ms));
                            if (ms > 0) holdEl = SystemClock.elapsedRealtime();
                        } catch (Exception e) {
                            Shell.forget();
                        }
                    }
                }, "line-hold").start();
            }
        });
    }

    // ---- 呼ばれた

    private void onKnock(final RelayClient from, final String host, final String tun) {
        final Context app = getApplicationContext();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:lineknock");
        wl.setReferenceCounted(false);
        wl.acquire(20000);
        if (!knocks.take("all", SystemClock.elapsedRealtime())) {
            Log.add(app, "knock（呼ばれた）＝続けて呼ばれすぎなので断る");
            deny(from, tun, wl);
            return;
        }
        Log.add(app, "knock（受け手が発信を頼む）");
        // 0.5.9 ①: 回線の電話が外なら「回線の電話が外の時も鳴らす」の受け手だけ（ほかの受け手の頼みは係が「組んだ受け手でない」で断る・設計メモ（非公開） の 1-4）
        final List<Pc> ts = Pc.loadAll(Away.filter(app, Store.pcsText(app)).text);
        if (ts.isEmpty()) {
            Log.add(app, "回線の電話が外なので受け手からの発信は受けない＝断る");
            deny(from, tun, wl);
            return;
        }
        final String conf = Json.write(Json.obj("host", host, "port", (long) Relay.PORT, "tun", tun, "phone", Store.phoneName(),
                "rec", Store.recVoiceCall(app) ? "vc" : "mix", "mute", Store.muteMic(app), "recfwd", Store.recFwd(app),
                "dial", String.join(",", Store.dialAllowed(app)), "me", myFp(app),
                "book", String.join(",", Store.bookShow(app)), "appdial", String.join(",", Store.appDialAllowed(app))));
        Shell.bind(app, 4000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    Log.add(app, "係を結べない（" + why + "）＝断る");
                    deny(from, tun, wl);
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        try {
                            // 0.5.13（2(b)）: 連絡先を見せる受け手が居れば、回線の電話の連絡先を引く窓口（BookBinder・shell からだけ呼べる）を一緒に渡す
                            r = Shell.callJoin(b, conf, Pc.saveAll(ts), Store.bookShow(app).isEmpty() ? null : BookBinder.get(app));
                        } catch (Exception e) {
                            Shell.forget();
                            r = "error";
                        }
                        if (!"started".equals(r)) {
                            Log.add(app, "係が頼みの線に入れない（" + r + "）＝断る");
                            deny(from, tun, wl);
                            return;
                        }
                        // 鍵はここでは放さない: 係（shell）は CPU の鍵を持たない＝J・名乗り・dial・確かめ・発信まで（最長 20 秒）は
                        // この鍵で起こしておく（画面の消えた回線の電話で途中で眠らない・査読 2026-11-24 重要3）。20 秒で自分で外れる
                    }
                }, "line-join").start();
            }
        });
    }

    private static void deny(final RelayClient from, final String tun, final PowerManager.WakeLock wl) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    from.deny(tun);
                } catch (IOException | RuntimeException ignored) {
                }
                if (wl.isHeld()) wl.release();
            }
        }, "line-deny").start();
    }

    // ---- 目覚まし

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, Alarm.class).setAction(ALARM);
        return PendingIntent.getBroadcast(c, 51, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void alarmIn(Context c, long ms) {
        AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + Math.max(1000, ms), alarmIntent(c));
    }

    private static void cancelAlarm(Context c) {
        ((AlarmManager) c.getSystemService(ALARM_SERVICE)).cancel(alarmIntent(c));
    }

    /** 目覚まし（受け手の待ちと同じ形）: つながっている＝合図が遅ければ突く・突いても来なければ閉じる／繋ぎ始めで止まっている＝閉じる／待ち＝輪を起こす。 */
    private void onAlarm() {
        boolean keep = false;
        try {
            RelayClient r = rc;
            long now = SystemClock.elapsedRealtime();
            if (r != null && !r.isClosed()) {
                if (r.pingSec() <= 0) {
                    if (now - connectEl >= CONNECT_WATCH_MS - 1000) {
                        Log.add(this, "繋ぎ始めで止まっている＝閉じる");
                        r.stall();
                        keep = true;
                    } else {
                        alarmIn(this, connectEl + CONNECT_WATCH_MS - now);
                    }
                    return;
                }
                long ping = r.pingSec() * 1000L;
                if (pokeEl > 0) {
                    Log.add(this, "突いても合図が来ない＝繋ぎ直す");
                    r.close();
                    keep = true;
                    return;
                }
                if (now - seenEl >= ping + 60000) {
                    try {
                        r.poke();
                        pokeEl = now;
                        alarmIn(this, ping + 5000);
                    } catch (IOException | RuntimeException e) {
                        r.close();
                        keep = true;
                    }
                } else {
                    alarmIn(this, seenEl + ping + POKE_SLACK_SEC * 1000L - now);
                }
                return;
            }
            if (r != null) return;
            if (now < backoffEnd - 500 && state.equals(DOWN)) return;
            synchronized (lock) {
                kick = true;
                lock.notifyAll();
            }
            keep = true;
        } finally {
            if (!keep && alarmLock.isHeld()) alarmLock.release();
        }
    }

    /** 記録（係の記録と同じ置き場ではなく、受け手の記録 recv-log と並べる＝アプリの外の置き場・番号は書かない）。 */
    static final class Log {
        private Log() { }

        static void add(Context c, String s) {
            Recv.log(c, "[回線の待ち] " + s);
        }
    }
}
