package io.github.kobaaiapps.tsumugi.recv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.RecvLink;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.RelayClient;
import io.github.kobaaiapps.tsumugi.core.SelfCert;

/**
 * 待ち受けの係（前面のサービス・知らせ「つむぎ待ち受け中」）。中継への待ちの線を1本持ち、knock が来たら新しい線で素通しへ入って名乗りを確かめ、
 * 通った線を Call へ渡す（PROTOCOL-relay.md の A・J）。
 *   繋ぐのは今の既定の網がモバイル通信そのものではない時だけ（Wi-Fi・VPN・有線・USB の網）。モバイル通信だけ・網が無い時は "wait" で止まり、叩かない。
 *   線が切れたら RelayClient.backoff の間だけ待って繋ぎ直す。網が替わったらすぐ繋ぎ直す。
 *   寝ている間も、精密でない目覚まし（setAndAllowWhileIdle）で起きる: つながっている時は「最後の合図＋間隔＋70 秒」に置き、鳴ったら線を突く（poke）。
 *   突いた後も間隔の内に合図が来なければ閉じて繋ぎ直す（半分死んだ線で「つながっている」のまま鳴らない、を最長でも 間隔×2＋α に縮める）。
 *   繋ぎ直しの待ちにも目覚ましを置く（寝ていると待ちの糸の時計が進まない）。
 *   CPU を起こし続ける鍵は常には持たない（knock から鳴るまで・目覚ましで起きた直後だけ短く持つ。鳴ってから後は Call が持つ）。
 * 前面にする前に止めると Android がアプリごと落とす＝onStartCommand の頭で必ず startForeground してから、要らなければ自分で止まる。
 * 止める側（stop）も、係がまだ前面になっていない時は止めず、係が前面になってから「切」を見て自分で止まる。
 */
public final class RecvService extends Service {
    private static final int TIMEOUT_MS = 5000;
    /** 「最後の合図＋間隔＋この秒」で目覚ましを置き、線を突く（中継は 間隔＋60 秒で待ちを切る）。 */
    private static final int POKE_SLACK_SEC = 70;
    /** 起こせなかった時に、次に試す目覚まし（Android 12 以上で裏から起こせない時）。 */
    private static final long RETRY_MS = 15 * 60 * 1000L;
    /** 繋ぎ始めの見張り（この間に hi まで来なければ閉じて間を空ける）。繋ぎ中の CPU の鍵もこの長さまで。 */
    private static final long CONNECT_WATCH_MS = 30 * 1000L;
    /** Wi-Fi 待ちの間の長い見張り（目覚ましの鎖を切らない＝殺されても目覚ましから戻る）。 */
    private static final long WAIT_WATCH_MS = 45 * 60 * 1000L;

    private static volatile RecvService live;
    private static volatile long seen;

    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    /** 名乗り前の素通しの線の数え口（同時に RecvLink.Gate の既定の本数まで・越えた knock は deny）。 */
    private final RecvLink.Gate gate = new RecvLink.Gate();
    private volatile boolean stopping, kick;
    /** 繋ぎ直しの待ちが明ける時（elapsedRealtime）。 */
    private volatile long backoffEnd;
    private volatile RelayClient rc;
    private Network net;
    private boolean netOk;
    private Thread loop;
    private ConnectivityManager.NetworkCallback cb;
    private PowerManager pm;
    private PowerManager.WakeLock alarmLock, connectLock;
    private RecvLink.Book book;
    private SelfCert cert;
    /** 0.5.9 ②: 直に繋ぐ口の係（直の回線がある間だけ口を開ける）。 */
    private DirectDoor door;
    // 最後に中継から枠を受けた時（elapsedRealtime＝壁の時計が動いても狂わない・rc.onSeen で読む糸の上から）・突いた時・繋ぎ始めた時
    private volatile long seenEl, pokeEl, connectEl;

    static void start(Context c, String why) {
        if (!RecvStore.enabled(c)) return;
        try {
            c.startForegroundService(new Intent(c, RecvService.class).putExtra("why", why));
        } catch (RuntimeException e) {
            // Android 12 から、裏からは前面の係を起こせない時がある（電池の最適化から外すと起こせる）。
            // 黙って止まらない: 普通の知らせで「開いて」と出し、目覚ましも置き直して後でもう一度試す
            RecvLog.add(c, "待ち受けを起こせない（" + why + "・" + e.getClass().getSimpleName() + "）");
            Notes.showStopped(c);
            alarmIn(c, RETRY_MS);
        }
    }

    /** 止める。係がまだ前面になっていなければ何もしない（係が前面になってから「切」を見て自分で止まる）。 */
    static void stop(Context c) {
        RecvService s = live;
        if (s != null) s.stopSelf();
        cancelAlarm(c);
        Notes.cancelStopped(c);
    }

    /** 係が動いているか（アプリを開いた時に、入なのに居なければ起こす）。 */
    static boolean running() {
        return live != null;
    }

    /** 最後に中継から何か届いた時（ms・無ければ 0）。 */
    static long lastSeen() {
        RecvService s = live;
        RelayClient r = s != null ? s.rc : null;
        long t = r != null ? r.lastSeen() : 0;
        return Math.max(seen, t);
    }

    /** 中継の住所を替えた時など: 今の線を閉じて繋ぎ直す。 */
    static void reconnect() {
        RecvService s = live;
        if (s != null) s.restart("住所を替えた");   // 記録
    }

    /**
     * 0.5.9 ②: 回線の繋ぎ方・QR・確かめが替わった: 直の口を開ける／閉じる、中継へ繋ぐ／やめるを見直す（設計メモ（非公開） の 2-5）。
     * 中継が要らなくなったら今の線を閉じる（輪は「直に待っている」で止まる）。どの糸から呼んでもよい。
     */
    static void rewire(final String why) {
        final RecvService s = live;
        if (s == null) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                DirectDoor d = s.door;
                if (d != null) d.refresh(why);
                boolean need = Recv.needRelay(s);
                synchronized (s.lock) {
                    s.kick = true;
                    s.lock.notifyAll();
                }
                RelayClient r = s.rc;
                if (!need && r != null) s.laterClose(r);   // 呼ばれていない・話していない時だけ閉じる（監査 4巡目）
            }
        }, "recv-rewire").start();
    }

    /**
     * 状態が替わった（待ち受けの知らせの言葉を替える）。0.5.12: 言葉は出す時の状態で作る（主の糸で積んだ順が入れ替わっても古い状態の字を残さない・
     * Recv.renote と網の糸の setState が同時の時・監査）。切になっていれば出さない（止める途中）。引数 st は使わない（呼ぶ側の形を残しただけ）。
     */
    static void noteState(final String st) {
        final RecvService s = live;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override
            public void run() {
                String now = Recv.state(s);
                if (live == s && !s.stopping && !Recv.OFF.equals(now)) Notes.nm(s).notify(Notes.WAIT, Notes.waiting(s, now));
            }
        });
    }

    /** 目覚まし（RecvReceiver から・主の糸）。線を突く・閉じるのは網の仕事なので小さな糸で。 */
    static void alarm(Context c) {
        final RecvService s = live;
        if (s == null) {
            start(c, "目覚まし");   // 記録
            return;
        }
        s.alarmLock.acquire(15000);   // 起きた直後に突く・繋ぎ直す間だけ
        new Thread(new Runnable() {
            @Override
            public void run() {
                s.onAlarm();
            }
        }, "recv-alarm").start();
    }

    /** 受け手の役が切になった・係が止まりかけ（Call.run がこれを見て、名乗りの済んだ線を鳴らさずに返す）。 */
    static boolean closing(Context c) {
        RecvService s = live;
        return s == null || s.stopping || !RecvStore.enabled(c);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        final Context app = getApplicationContext();
        Notes.channels(this);
        Notes.cancelRing(this);   // 鳴っている最中に落ちた時の、消せない「着信」の知らせを残さない
        pm = (PowerManager) getSystemService(POWER_SERVICE);
        alarmLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:alarm");
        alarmLock.setReferenceCounted(false);
        connectLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:connect");
        connectLock.setReferenceCounted(false);
        book = new RecvLink.Book() {
            @Override
            public String myName() {
                return Recv.name(app);
            }

            @Override
            public Line find(String dev) {
                for (Line l : RecvStore.lines(app)) if (l.dev.equals(dev)) return l;
                return null;
            }

            @Override
            public boolean busy() {
                return Recv.SLOT.busy() || phoneBusy(app);
            }

            /** 名乗りを通す前に席を取る（話し中の隙間を塞ぐ）。join が線を返したら Call.run が必ずその線で RecvSession を作るか、席を返す。 */
            @Override
            public boolean seat() {
                return !phoneBusy(app) && Recv.SLOT.reserve();
            }

            @Override
            public void unseat() {
                Recv.SLOT.release();
            }

            /** 繋ぎ直し（0.5.4）: 今の着信がその回線の同じ着信で、線を待っている時だけ。 */
            @Override
            public boolean awaiting(String call, Line line) {
                RecvSession cur = Recv.SLOT.current();
                // この端末で SIM・ほかのアプリの通話に出ている間は戻さない（その通話の声を LINE の相手へ送らない・査読 重要4）
                return cur != null && cur.awaiting(call, line.dev) && !phoneBusy(app);
            }

            @Override
            public boolean takeCode(String c) {
                return Recv.PAIR.take(c, System.currentTimeMillis());
            }

            @Override
            public void add(Line line) {
                RecvStore.addLine(app, line);
                RecvLog.add(app, "連携した（回線を1つ覚えた" + (line.direct ? "・直" : "") + "）");
                Recv.changed();
                rewire("連携した");   // 記録
            }

            /** 0.5.9: 名乗りの答えに繋ぎ方（via）と、直の口を開けていればその住所・口（設計メモ（非公開） の 2-2）。 */
            @Override
            public java.util.Map<String, Object> okExtra(Line line) {
                Line now = find(line.dev);
                java.util.Map<String, Object> m = io.github.kobaaiapps.tsumugi.core.Json.obj("via", now != null && now.direct ? "d" : "r");
                if (DirectDoor.open()) {
                    String h = DirectDoor.hosts(app);
                    if (!h.isEmpty()) {
                        m.put("h", h);
                        m.put("q", (long) io.github.kobaaiapps.tsumugi.core.Pc.DIRECT_PORT);
                    }
                }
                return m;
            }

            /** 0.5.9（監査 4巡目）: 回線が覚えている Tailscale の住所（名乗りの kt）。替わったら中継の要る要らないを見直す。 */
            @Override
            public void peerTs(Line line, String kt) {
                if (RecvStore.setKnownTs(app, line.dev, kt)) {
                    RecvLog.add(app, "回線が覚えている Tailscale の住所が替わった（" + (kt.isEmpty() ? "無し" : "あり") + "）");
                    rewire("回線の Tailscale の住所");   // 記録
                    Recv.changed();   // ⚙ の回線の行（中継にも繋いでいる訳）を描き直す
                }
            }

            /** 0.5.9（監査 6巡目）: 断る名乗り・繋ぎ直しの名乗りでは覚えを減らすだけ。 */
            @Override
            public void peerTsShrink(Line line, String allow) {
                if (RecvStore.shrinkKnownTs(app, line.dev, allow)) {
                    RecvLog.add(app, "回線が覚えている Tailscale の住所が替わった（" + (RecvStore.knownTs(app, line.dev).isEmpty() ? "無し" : "あり") + "・減らした）");
                    rewire("回線の Tailscale の住所");   // 記録
                    Recv.changed();
                }
            }

            /** 0.5.9: 直の線でその回線の札が通った＝確かめ済み（全部済めば中継をやめる）。 */
            @Override
            public void directSeen(Line line) {
                if (RecvStore.setUnsure(app, line.dev, false)) {
                    RecvLog.add(app, "回線が直に繋いできた（確かめ済み）");
                    Recv.changed();
                    rewire("確かめ済み");   // 記録
                }
            }
        };
    }

    private final java.util.concurrent.atomic.AtomicBoolean closePosted = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile long knockEl;   // 最後に knock を受けた時（elapsedRealtime）＝閉じる見直しの猶予はここから 3 秒（監査 6巡目）
    private PowerManager.WakeLock closeLock;   // 閉じる見直しの 1 秒の先送りの間だけ（主の糸だけが触る）

    /**
     * 0.5.9（監査 4巡目）: 中継の待ちの線を「もう要らない」で閉じるのは、呼ばれていない・話していない時だけ。3 秒置いて見直す
     * （knock の枠の直後は、まだ名乗り前の数え・席が立っていない＝その場で閉じると deny を書けない）。合図・口の知らせ・rewire の3か所から使う。
     * 監査 5巡目: 見直しは「中継の最後の枠から 3 秒」まで待つ（まとめた見直しで knock の猶予を削らない）・呼ばれている／話している間は 30 秒ごとに見直す
     * （通話が終わった後に次の合図まで線が残らない）・その時の線を見る（間に線が替わっても見送らない）。
     * 監査 6巡目: 猶予は knock から 3 秒だけ（合図の枠ごとに置き直すと、寝ていて合図の窓でしか起きない時に閉じるのが延び続ける）・立てるのは compareAndSet で1本。
     */
    private void laterClose(RelayClient r) {
        if (r == null || !closePosted.compareAndSet(false, true)) return;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                RelayClient cur = rc;
                if (stopping || cur == null || cur.isClosed() || Recv.needRelay(RecvService.this)) {
                    closePosted.set(false);
                    return;
                }
                long now = SystemClock.elapsedRealtime();
                long since = now - knockEl;
                if (since >= 0 && since < 3000) {
                    main.postDelayed(this, 3000 - since);
                    return;
                }
                // 監査 7巡目: 枠を読んだ直後（onSeen の後・knock を渡す前の数 ms）は閉じない＝1 秒だけ CPU の鍵を持って見直す（寝て延び続けない）
                long seenAgo = now - seenEl;
                if (seenAgo >= 0 && seenAgo < 1000) {
                    if (closeLock == null) {
                        closeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:close");
                        closeLock.setReferenceCounted(false);
                    }
                    closeLock.acquire(2500);
                    main.postDelayed(this, 1000);
                    return;
                }
                if (gate.count() > 0 || Recv.SLOT.busy()) {
                    main.postDelayed(this, 30000);
                    return;
                }
                closePosted.set(false);
                RecvLog.add(RecvService.this, "中継はもう要らない（全部の回線が直で確かめ済み・外の回線からも直に届く）＝待ちの線を閉じる");
                closeAsync(cur);
            }
        }, 3000);
    }

    private long quietAt;
    private int quietN;

    /** 札の通らない直の線の記録は 1 分に1行まで（叩き続けで記録が回って前の出来事が消えない・監査 2巡目の軽微）。 */
    private synchronized void quiet(Context app, String s) {
        long now = SystemClock.elapsedRealtime();
        quietN++;
        if (quietAt != 0 && now - quietAt < 60_000L) return;
        RecvLog.add(app, s + (quietN > 1 ? "（前の行から " + quietN + " 本）" : ""));
        quietAt = now;
        quietN = 0;
    }

    /**
     * 0.5.9 ②: 直の口で受けた線（Door の糸の上・名乗り前の数は Door が数えている）。名乗りまで確かめ、通った線は knock と同じく CPU の鍵を持って Call へ。
     * 名乗りが通った（連携・届くかも）なら true。
     */
    private boolean directHello(java.net.Socket raw) {
        final Context app = getApplicationContext();
        final long at = SystemClock.elapsedRealtime();
        final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:direct");
        wl.setReferenceCounted(false);
        wl.acquire(30000);
        final RecvLink l;
        try {
            l = RecvLink.accept(cert, raw, book, true);
        } catch (RecvLink.Denied e) {
            if (e.named) RecvLog.add(app, "直の線の名乗りを断った（" + e.why + "）");
            else quiet(app, "直の線の名乗りを断った（" + e.why + "）");   // 記録
            release(wl);
            return e.named;   // 札は通った後の断り（busy・off・gone・for）＝本物の回線＝叩き続けに数えない（監査 1巡目）
        } catch (IOException | RuntimeException e) {
            quiet(app, "直の線の名乗りが通らない（" + e.getClass().getSimpleName() + "）");   // 記録
            release(wl);
            return false;
        }
        if (l == null) {   // 連携・届くか（済んで閉じた）
            release(wl);
            return true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (l.resume != null) {
                        RecvLog.add(app, "直の線で繋ぎ直しの名乗りが通った");
                        Call.resume(app, l);
                    } else {
                        RecvLog.add(app, "直の線で名乗りが通った");
                        Call.run(app, l, at);
                    }
                } finally {
                    release(wl);
                }
            }
        }, "recv-direct");
        t.start();
        return true;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        // 先に必ず前面にする（前面にする前に止めると Android がアプリごと落とす）
        try {
            Ver.startWaitFg(this, Notes.WAIT, Notes.waiting(this, Recv.state(this)));
        } catch (RuntimeException e) {
            // 起こし直しで前面にできなかった（Android 12 以上で裏から等）＝黙って止まらない: 知らせと、後でもう一度試す目覚まし
            RecvLog.add(this, "待ち受けの知らせを出せない（" + e.getClass().getSimpleName() + "）");
            if (RecvStore.enabled(this)) {
                Notes.showStopped(this);
                alarmIn(this, RETRY_MS);
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        live = this;
        Notes.cancelStopped(this);
        if (!RecvStore.enabled(this)) {   // 入→切が、係が前面になる前に来た
            stopSelf();
            return START_NOT_STICKY;
        }
        String why = i != null ? i.getStringExtra("why") : null;
        if (loop == null) {
            stopping = false;
            try {
                cert = RecvStore.cert(this);
            } catch (IllegalStateException e) {
                RecvLog.add(this, "証明書が無いので待ち受けられない");
                stopSelf();
                return START_NOT_STICKY;
            }
            RecvLog.add(this, "待ち受けを始めた（" + (why != null ? why : "Android が起こし直した") + "）");
            listenNet();
            // 0.5.9 ②: 直の口の係（網の住所を見張り、直の回線がある間だけ口を開ける）
            door = new DirectDoor(this, new io.github.kobaaiapps.tsumugi.core.Door.Handler() {
                @Override
                public boolean hello(java.net.Socket raw, String peer) {
                    return directHello(raw);
                }
            }, new RecvLink.Gate(), new DirectDoor.Changed() {   // 直の口の名乗り前の数は中継の J と分ける（叩かれても中継の道は残る・監査 1巡目）
                @Override
                public void changed(String w) {
                    synchronized (lock) {
                        kick = true;
                        lock.notifyAll();
                    }
                    // 口が開いて全部が直で確かめ済みになった＝中継の線は要らない（閉じる・輪は「直に待っている」へ。呼ばれていない時だけ・監査 4巡目）
                    RelayClient r = rc;
                    if (r != null && !Recv.needRelay(RecvService.this)) laterClose(r);
                }
            });
            try {
                door.start();
            } catch (RuntimeException e) {
                RecvLog.add(this, "直の口の網を見張れない（" + e.getClass().getSimpleName() + "）");
            }
            loop = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "recv-wait");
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
        closeAsync(rc);
        if (door != null) door.stop();
        cancelAlarm(this);
        Call.stop("off");
        if (alarmLock.isHeld()) alarmLock.release();
        if (connectLock.isHeld()) connectLock.release();
        Recv.setState(Recv.DOWN);
        RecvLog.add(this, "待ち受けを止めた");
        // 0.5.12: 止める途中に出し直した待ち受けの知らせ（noteState・Recv.renote）が、前面の係から外れて残らないように消す（監査・片付けの後）
        Notes.nm(this).cancel(Notes.WAIT);
        super.onDestroy();
    }

    /** TLS の線を閉じる（閉じの合図を書くので主の糸ではしない）。 */
    private static void closeAsync(final RelayClient r) {
        if (r == null) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                r.close();
            }
        }, "recv-close").start();
    }

    // ---- 網の見張り

    private void listenNet() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        cb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                setNet(n, Ver.okNet(nc));
            }

            @Override
            public void onLost(Network n) {
                synchronized (lock) {
                    if (!n.equals(net)) return;
                }
                setNet(null, false);
            }
        };
        cm.registerDefaultNetworkCallback(cb);
    }

    private void setNet(Network n, boolean ok) {
        synchronized (lock) {
            boolean same = n == null ? net == null : n.equals(net);
            if (same && ok == netOk) return;   // 電波の強さなどの細かい替わりは見ない
            net = n;
            netOk = ok;
            kick = true;
            lock.notifyAll();
        }
        RecvLog.add(this, "網が替わった（" + (n == null ? "網なし" : ok ? "Wi-Fi など＝繋ぐ" : "モバイル通信だけ＝待つ") + "）");
        closeAsync(rc);   // 新しい網で繋ぎ直す（モバイル通信だけになったら閉じて待つ）
    }

    private void restart(String why) {
        RecvLog.add(this, "繋ぎ直す（" + why + "）");
        synchronized (lock) {
            kick = true;
            lock.notifyAll();
        }
        closeAsync(rc);
    }

    // ---- 待ちの線の輪

    private void loop() {
        int fails = 0;
        while (!stopping) {
            String why;
            boolean wasUp;
            try {
                // 0.5.9 ②: 全部の回線が直で確かめ済み（QR も出していない）＝中継へは繋がない。直の口で待つ（口が開けていなければ Wi-Fi 待ちと同じ）
                if (!Recv.needRelay(this)) {
                    Recv.setState(DirectDoor.open() ? Recv.DIRECT : Recv.WAIT);
                    alarmIn(this, WAIT_WATCH_MS);   // 目覚ましの鎖を切らない
                    if (connectLock.isHeld()) connectLock.release();
                    synchronized (lock) {
                        while (!stopping && !kick) lock.wait();
                        kick = false;
                    }
                    fails = 0;
                    continue;
                }
                boolean kicked = false;
                synchronized (lock) {
                    if (!netOk) {
                        Recv.setState(Recv.WAIT);
                        alarmIn(this, WAIT_WATCH_MS);   // 目覚ましの鎖を切らない（殺されても戻れる）・叩かないので長く
                        if (connectLock.isHeld()) connectLock.release();
                        // 0.5.9（監査 3巡目の軽微）: 網の待ちの間の口の開け閉め（kick）でも起きて、頭で中継の要る要らないを見直す（様子の字を正しく）。
                        // 待つ前に kick を消さない（頭の見直しの後に来た口の知らせを落とさない・監査 4巡目）＝古い kick なら輪が1回余分に回るだけ
                        while (!stopping && !netOk && !kick) lock.wait();
                        kicked = !netOk;
                        fails = 0;
                    }
                    kick = false;
                }
                if (kicked) continue;
                if (stopping) break;
                // 監査 2巡目: 網を待つ間に口が開いて中継が要らなくなっていた（網に戻った）＝その合図は上で消えた＝ここで見直す
                if (!Recv.needRelay(this)) continue;
                Recv.setState(Recv.DOWN);
                final RelayClient[] me = new RelayClient[1];
                RelayClient r = new RelayClient(cert, dialHosts(Recv.relayHosts(this)), Relay.PORT, new RelayClient.Knock() {
                    @Override
                    public void knock(String host, String tun) {
                        onKnock(me[0], host, tun);
                    }
                });
                me[0] = r;
                // 中継から枠を受けるたび（読む糸の上・すぐ返す）: 受けた時を覚え、確かめの目覚ましを「今＋間隔＋70 秒」へ送る
                // ＝合図が来続けている間は目覚ましが鳴らない（起きる回数を増やさない）
                r.onSeen(new Runnable() {
                    @Override
                    public void run() {
                        seenEl = SystemClock.elapsedRealtime();
                        pokeEl = 0;
                        int p = me[0].pingSec();
                        if (p > 0) alarmIn(RecvService.this, (p + POKE_SLACK_SEC) * 1000L);
                        // 監査 2巡目: 中継の合図は寝ていても実の時間で来る＝ここで「もう要らない」（口が叩かれた後の 1 時間が過ぎた等）を見て閉じる。
                        // knock の枠でも呼ばれる（knock を渡す前）＝その場では閉じず、3 秒後に見直して閉じる（呼ばれた線の deny・join を済ませてから・監査 3・4巡目）
                        if (p > 0 && rc == me[0] && !Recv.needRelay(RecvService.this)) laterClose(me[0]);
                    }
                });
                synchronized (lock) {
                    // 止める・網が替わった・繋ぎ直しの合図が、作る間に来ていたら使わない（幽霊の線を残さない）
                    if (stopping || !netOk || kick) continue;
                    rc = r;
                }
                // 繋ぎ始め: hi が来るか失敗するまで CPU の鍵（上限 30 秒）と見張りの目覚まし（寝ていて時間切れの時計が進まない時の起こし役）
                connectEl = SystemClock.elapsedRealtime();
                connectLock.acquire(CONNECT_WATCH_MS);
                alarmIn(this, CONNECT_WATCH_MS);
                watchUp(r, connectEl);
                why = null;
                try {
                    r.run(TIMEOUT_MS);
                } catch (IOException e) {
                    why = e.getClass().getSimpleName();
                }
                wasUp = r.pingSec() > 0;
                seen = Math.max(seen, r.lastSeen());
                rc = null;
                pokeEl = 0;
                // CPU の鍵はまだ返さない: すぐ繋ぎ直すならそのまま持ち、間を空けるなら目覚ましを置いてから返す
                Recv.setState(Recv.DOWN);
                if (stopping) break;
                if (why == null) {   // こちらから閉じた（網が替わった・合図が途絶えた・住所を替えた）＝すぐ繋ぎ直す
                    if (wasUp) RecvLog.add(this, "待ちの線を閉じた");
                    fails = 0;
                    continue;
                }
                RecvLog.add(this, wasUp ? "切れた（" + why + "）" : "つながらない（" + why + "）");
                fails = wasUp ? 1 : fails + 1;
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // 思わぬ失敗で輪を止めない（つながらない時と同じく間を空けて続ける・記録には型だけ）
                rc = null;
                RecvLog.add(this, "待ちの輪で失敗（" + e.getClass().getSimpleName() + "）");
                fails++;
            }
            long wait = RelayClient.backoff(fails);
            long end = SystemClock.elapsedRealtime() + wait;
            backoffEnd = end;
            alarmIn(this, wait);
            if (connectLock.isHeld()) connectLock.release();   // 待つ間は寝てよい（目覚ましが起こす）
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
    }

    /** 握手と hi が済んだら「つながった」（RelayClient は知らせを持たないので、繋ぎ始めの少しの間だけ見る）。 */
    private void watchUp(final RelayClient r, final long t0) {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (stopping || rc != r || r.isClosed()) return;
                if (r.pingSec() > 0) {
                    seenEl = SystemClock.elapsedRealtime();
                    pokeEl = 0;
                    if (rc != r) return;
                    Recv.setState(Recv.UP);
                    RecvLog.add(RecvService.this, "つながった（中継 " + r.host() + "・合図 " + r.pingSec() + " 秒ごと・繋ぎに "
                            + (seenEl - t0) + " ms）");
                    alarmIn(RecvService.this, (r.pingSec() + POKE_SLACK_SEC) * 1000L);   // 繋ぎ始めの見張りを、確かめの目覚ましへ置き直す
                    if (connectLock.isHeld()) connectLock.release();
                    return;
                }
                if (SystemClock.elapsedRealtime() - t0 < CONNECT_WATCH_MS) main.postDelayed(this, 200);
            }
        }, 200);
    }

    /** 自分が繋ぎにいく住所: LAN が先。Tailscale（100.64.0.0/10）はこの電話に Tailscale の住所がある時だけ。 */
    static String[] dialHosts(String[] all) {
        List<String> lan = new ArrayList<>(), ts = new ArrayList<>();
        for (String h : all) (isTs(h) ? ts : lan).add(h);
        if (!ts.isEmpty() && hasTsAddress()) lan.addAll(ts);
        return lan.toArray(new String[0]);
    }

    static boolean isTs(String h) {
        String[] p = h.split("\\.");
        if (p.length != 4 || !p[0].equals("100")) return false;
        try {
            int b = Integer.parseInt(p[1]);
            return b >= 64 && b <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean hasTsAddress() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && isTs(a.getHostAddress())) return true;
                }
            }
        } catch (SocketException | RuntimeException ignored) {
        }
        return false;
    }

    /** 鳴っている・話している（自分の SIM・ほかの通話のアプリを含む）＝名乗りに busy。許しの要らない音の様子で見る。 */
    static boolean phoneBusy(Context c) {
        int m = audioMode(c);
        // 自分の通話の係が付けた MODE_IN_COMMUNICATION は数えない（折り返しをやめた直後の新しい着信を、片付けの途中の自分の形で断らない・話し中かは席が見る）
        if (m == AudioManager.MODE_IN_COMMUNICATION && Route.active()) return false;
        return m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
                || m == AudioManager.MODE_CALL_SCREENING;
    }

    private static int audioMode(Context c) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        return am == null ? AudioManager.MODE_NORMAL : am.getMode();
    }

    // ---- 呼ばれた

    private void onKnock(final RelayClient from, final String host, final String tun) {
        final long knockAt = SystemClock.elapsedRealtime();
        knockEl = knockAt;
        // 鳴るまでの CPU の鍵は knock ごとに別（重なった knock が相手の鍵まで返さない）。鳴ったら Call が持つ・鳴らなければ時間で外れる
        final PowerManager.WakeLock knockLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:knock");
        knockLock.setReferenceCounted(false);
        knockLock.acquire(30000);
        RecvLog.add(this, "knock（呼ばれた）");
        boolean seat = Recv.SLOT.busy(), sound = phoneBusy(this);
        // 繋ぎ直しを扱う着信を話している（0.5.4）＝その回線の繋ぎ直しかもしれないので席では断らない（名乗りの resume で確かめ、違えば no busy）。
        // 回線が先に線切れに気づいた時は受け手はまだ away でない（査読 致命1・重要2）。電話の様子（自分の通話の係の分は除く）は今まで通り見る（重要4）
        RecvSession cur = Recv.SLOT.current();
        if (cur != null && cur.resumable()) seat = false;
        if (seat || sound || !gate.enter()) {
            try {
                from.deny(tun);
                RecvLog.add(this, seat ? "deny（席あり）" : sound ? "deny（音の形＝" + audioMode(this) + "）" : "deny（名乗り前の線が多すぎる）");
            } catch (IOException | RuntimeException e) {
                RecvLog.add(this, "deny を送れない（" + e.getClass().getSimpleName() + "）");
            }
            release(knockLock);
            return;
        }
        final Context app = getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                RecvLink l;
                try {
                    l = RecvLink.join(cert, host, Relay.PORT, tun, book, TIMEOUT_MS);
                } catch (RecvLink.Denied e) {
                    RecvLog.add(app, "名乗りを断った（" + e.why + "）");
                    release(knockLock);
                    return;
                } catch (Relay.No e) {
                    RecvLog.add(app, "中継に断られた（" + e.why + "）");
                    release(knockLock);
                    return;
                } catch (IOException | RuntimeException e) {
                    RecvLog.add(app, "素通しへ入れない（" + e.getClass().getSimpleName() + "）");
                    release(knockLock);
                    return;
                } finally {
                    gate.leave();   // 名乗りが済んだら数えない（通話の間は数えない）
                }
                if (l == null) {   // 連携が済んだ（book.add で記録済み）
                    release(knockLock);
                    return;
                }
                if (l.resume != null) {
                    RecvLog.add(app, "繋ぎ直しの名乗りが通った");
                    Call.resume(app, l);
                    release(knockLock);
                    return;
                }
                RecvLog.add(app, "名乗りが通った");
                Call.run(app, l, knockAt);
                release(knockLock);
            }
        }, "recv-join");
        t.start();
    }

    private static void release(PowerManager.WakeLock w) {
        if (w.isHeld()) w.release();
    }

    // ---- 目覚まし

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, RecvReceiver.class).setAction(RecvReceiver.ALARM);
        return PendingIntent.getBroadcast(c, 20, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void alarmIn(Context c, long ms) {
        AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + Math.max(1000, ms), alarmIntent(c));
    }

    private static void cancelAlarm(Context c) {
        ((AlarmManager) c.getSystemService(ALARM_SERVICE)).cancel(alarmIntent(c));
    }

    /**
     * 目覚まし（小さな糸で）。つながっている＝合図が遅ければ線を突き、突いても来なければ閉じる／繋ぎ始め＝見張りの時間を過ぎていれば閉じる／
     * Wi-Fi 待ち＝長い見張りを置き直す／繋ぎ直しの待ち＝待ちを明ける。閉じた・待ちを明けた時は、CPU の鍵（15 秒）を持ったまま返す
     * （繋ぎ直しの間は輪の側が繋ぎの鍵も持つ）。
     */
    private void onAlarm() {
        boolean keep = false;
        try {
            RelayClient r = rc;
            long now = SystemClock.elapsedRealtime();
            boolean ok;
            synchronized (lock) {
                ok = netOk;
            }
            if (!ok) {   // Wi-Fi 待ち（叩かない・鎖だけ切らない）
                alarmIn(this, WAIT_WATCH_MS);
                return;
            }
            if (r != null && !r.isClosed()) {
                if (r.pingSec() <= 0) {   // 繋ぎ始め: 見張りの時間を過ぎても hi が来ない＝閉じて間を空ける
                    if (now - connectEl >= CONNECT_WATCH_MS - 1000) {
                        RecvLog.add(this, "繋ぎ始めで止まっている＝閉じる");
                        r.stall();   // run が失敗で返る＝輪は「つながらない」として間を空ける（すぐ繋ぎ直しを繰り返さない・監査 2026-11-23 #7）
                        keep = true;
                    } else {
                        alarmIn(this, connectEl + CONNECT_WATCH_MS - now);
                    }
                    return;
                }
                long ping = r.pingSec() * 1000L, sEl = seenEl, pEl = pokeEl;
                if (pEl > 0) {   // 前に突いた（その後に枠が来ていれば onSeen が 0 に戻している）
                    RecvLog.add(this, "突いても合図が来ない＝繋ぎ直す");
                    r.close();
                    keep = true;
                    return;
                }
                if (now - sEl >= ping + 60000) {   // 合図が遅い＝線を突く（死んでいれば書けないか RST で run が終わる）
                    try {
                        r.poke();
                        pokeEl = now;
                        RecvLog.add(this, "合図が遅い＝線を突いた");
                        alarmIn(this, ping + 5000);
                    } catch (IOException | RuntimeException e) {
                        RecvLog.add(this, "突けない＝繋ぎ直す（" + e.getClass().getSimpleName() + "）");
                        r.close();
                        keep = true;
                    }
                } else {
                    alarmIn(this, sEl + ping + POKE_SLACK_SEC * 1000L - now);   // 合図は来ている＝次の時機に置き直す
                }
                return;
            }
            if (r != null) return;   // 閉じたところ（輪が次を繋ぐ）
            // 繋ぎ直しの待ちの時機が来た（寝ていて待ちの糸が起きない時の起こし役）。待ちが自分で明けた後の遅れた目覚ましは数えない（二重に叩かない）
            if (now < backoffEnd - 500) return;
            synchronized (lock) {
                kick = true;
                lock.notifyAll();
            }
            keep = true;
        } finally {
            if (!keep) release(alarmLock);   // 閉じた・待ちを明けた時は 15 秒の間持ったまま（繋ぎ直しの間に寝ない）
        }
    }
}
