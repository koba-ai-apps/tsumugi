package io.github.kobaaiapps.tsumugi;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.OwnStart;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;
import io.github.kobaaiapps.tsumugi.shell.Starter;
import rikka.shizuku.Shizuku;

/**
 * アプリ → shell の係（Shizuku の UserService＝shell/BridgeService）への口。
 * 結ぶのは Shizuku 任せ（Shizuku が binder を渡してくるのを待つ → 許しを確かめる → 係を起こして結ぶ）。答えは主の糸へ1回だけ。
 * 主の糸で待たない（待つと固まる）＝呼ぶ側は答えの中で別の糸を起こして call する。
 */
public final class Shell {
    private Shell() { }

    interface Got {
        /** b＝係（だめなら null）・why＝だめな訳（画面の言葉）。 */
        void on(IBinder b, String why);
    }

    // 訳の印（Got の why・比べる・Store.lastRing に書いて後で読む＝訳さない）。画面に出す時は noShizuku() など
    static final String NO_SHIZUKU = "Shizuku が動いていません";   // 印
    static final String NO_GRANT = "Shizuku の許しがありません";   // 印
    static final String NO_BIND = "係を起こせません";   // 印
    static final String NO_HOLD = "LINE の通話中は新しい版の係を起こしません（通話の後に起こします）";   // 印

    /** 画面に出す訳（今の言語）。 */
    static String noShizuku() {
        return io.github.kobaaiapps.tsumugi.core.Txt.t("a_no_shizuku");
    }

    static String noGrant() {
        return io.github.kobaaiapps.tsumugi.core.Txt.t("a_no_grant");
    }

    static String noBind() {
        return io.github.kobaaiapps.tsumugi.core.Txt.t("a_no_bind");
    }

    static String noHold() {
        return io.github.kobaaiapps.tsumugi.core.Txt.t("a_no_hold");
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile IBinder cached;

    static boolean running() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean granted() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 係の版（apk を入れ替えたら古い係を起こし直す＝入れた時刻を版にする）。 */
    private static int ver(Context c) {
        try {
            return (int) (c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime / 1000 % Integer.MAX_VALUE);
        } catch (PackageManager.NameNotFoundException ignored) {
            return 1;
        }
    }

    private static Shizuku.UserServiceArgs args(Context c) {
        return new Shizuku.UserServiceArgs(new ComponentName(c.getPackageName(), BridgeService.class.getName()))
                .daemon(true)                 // アプリが落ちても通話の途中で係を道連れにしない（係は用が済めば自分で終わる）
                .processNameSuffix("shell")
                .debuggable(false)
                .version(ver(c));
    }

    /**
     * 結ぶのを見送るか: 版が最後に結べた係と違い（＝動いている係は前の版かもしれない）、LINE の通話中の知らせがある時。
     * 版の違う係を結ぶと Shizuku が前の係を止め、取り次いでいる LINE の混ぜ場が外れて LINE が回線の電話のマイクで続く（周りの音が相手へ流れる・監査 2026-11-25）。
     * 通話が終わって知らせが消えれば結ぶ（消えたのを渡す時に結び直す）。SIM の通話中は UpdatedReceiver が見送る（今まで通り）。
     */
    private static boolean hold(Context c) {
        // 0.5.8: 回線の電話で話した LINE を係が録っている間も同じ（版の違う係を結ぶと録音が途中で切れる）
        if (ver(c) == Store.shellVer(c) || !LineSpy.watching(c)) return false;
        // 0.5.8: 回線の電話で話した SIM の通話を係が録っている間（電話の様子が待ち受けでない）も見送る＝通話の後の知らせ（IDLE）で結ぶ
        if (RecMode.on(c)) {
            try {
                android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null && tm.getCallState() == android.telephony.TelephonyManager.CALL_STATE_OFFHOOK) return true;
            } catch (RuntimeException ignored) {
            }
        }
        if (LineSpy.live() != null) return LineSpy.callNow(c);   // 見張りが繋がっていれば知らせで決める（ほかのアプリの通話では止めない・3巡目）
        // 入れ替えの直後は見張りの繋ぎ直しより先に結びに来る事がある（版を上げた知らせ・画面）＝入れてから HOLD_BLIND_MS の間だけ、
        // 通話の音の形（LINE が話している間）でも見送る（再検査）。見張りが戻らない時に止まり続けない（3巡目）
        long since;
        try {
            since = System.currentTimeMillis() - c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        if (since > HOLD_BLIND_MS) return false;
        try {
            android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.getMode() == android.media.AudioManager.MODE_IN_COMMUNICATION;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 見張りが繋ぎ直す前に音の形だけで見送ってよい、入れてからの長さ。 */
    private static final long HOLD_BLIND_MS = 5 * 60_000L;

    /** 係を結ぶ。timeoutMs の内に結べなければ why つきで null。 */
    static void bind(final Context ctx, final long timeoutMs, final Got got) {
        final Context app = ctx.getApplicationContext();
        final boolean[] done = new boolean[1];
        final Runnable[] cleanup = new Runnable[1];
        final boolean[] fellBack = new boolean[1];
        final Got once = new Got() {
            @Override
            public void on(final IBinder b, final String why) {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (done[0]) return;
                        done[0] = true;
                        if (cleanup[0] != null) cleanup[0].run();
                        got.on(b, why);
                    }
                });
            }
        };
        IBinder c = cached;
        if (c != null && c.pingBinder()) {
            once.on(c, null);
            return;
        }
        final ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName n, IBinder b) {
                if (b != null && b.pingBinder()) {
                    cached = b;
                    Store.shellVer(app, ver(app));
                    if (fellBack[0] && !Store.ownStart(app)) {
                        Store.ownStart(app, true);
                        android.util.Log.w("callbridge", "自分で起こす道で係が起きた＝この端末は次から自分で起こす");
                    }
                    once.on(b, null);
                } else {
                    once.on(null, NO_BIND);
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName n) {
                cached = null;
                // 0.5.8: 回線の電話で話した通話も録る間に係が死んだ＝すぐ起こし直す（新しい係が前の回の印を見て録音アプリを戻し、静かになったら外し直す。
                // 起こさないと次の通話か 15 分の点検まで、通話の途中でも誰も録らない・監査1巡目）
                if (RecMode.on(app) && !RecMode.bootFailed) {
                    MAIN.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            RecMode.ensure(app, false, 3, 30_000, null);
                        }
                    }, 2000);
                }
            }
        };
        final Shizuku.OnBinderReceivedListener onBinder = new Shizuku.OnBinderReceivedListener() {
            @Override
            public void onBinderReceived() {
                try {
                    if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                        once.on(null, NO_GRANT);
                        return;
                    }
                    if (hold(app)) {
                        once.on(null, NO_HOLD);
                        return;
                    }
                    if (Starter.needed() || Store.ownStart(app)) ownBind(app, conn);
                    else if (!Store.testUsFail(app)) Shizuku.bindUserService(args(app), conn);   // 試しのふりの時は呼ばない＝時間切れで逃げ道へ
                } catch (Throwable t) {
                    once.on(null, NO_BIND);
                }
            }
        };
        cleanup[0] = new Runnable() {
            @Override
            public void run() {
                Shizuku.removeBinderReceivedListener(onBinder);
            }
        };
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (done[0]) return;
                boolean own = Starter.needed() || Store.ownStart(app);
                // 1.1.4 逃げ道: Shizuku は動いて許しもあるのに UserService で係が起きない（MediaTek 以外でも Android の更新で起きうる）
                // ＝自分で起こす道を1回試す。起きればこの端末は次から自分で起こす（Store.ownStart）。
                if (!own && granted() && !hold(app)) {
                    android.util.Log.w("callbridge", "UserService で係が起きない＝自分で起こす道を試す");
                    fellBack[0] = true;
                    ownBind(app, conn);
                    MAIN.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!done[0]) once.on(null, NO_BIND);
                        }
                    }, OWN_WAIT_MS + 2000);
                    return;
                }
                // 自分で起こす道に切り替えた端末で、それでも起きない＝印を消す（次は UserService から試し直す）
                if (own && !Starter.needed() && granted()) Store.ownStart(app, false);
                once.on(null, running() ? NO_BIND : NO_SHIZUKU);
            }
        }, timeoutMs);
        // もう届いていればすぐ・まだなら届いた時に呼ばれる（アプリが起きた直後は少し遅れて届く）
        Shizuku.addBinderReceivedListenerSticky(onBinder);
    }

    // ---- 1.1.2: MediaTek の端末では UserService が必ず落ちる＝係を自分で起こす（core/OwnStart・shell/Starter）

    /** 起こした係が渡しに来るのを待つ長さ。この間に来た次の結びは、同じ1回に相乗りする（係を2つ起こさない）。 */
    private static final long OWN_WAIT_MS = 6000;
    private static final Object OWN = new Object();
    private static final List<ServiceConnection> ownWait = new ArrayList<>();
    private static String ownToken;
    private static long ownAt;
    private static IBinder ownLinked;

    private static void ownBind(final Context app, ServiceConnection conn) {
        final String token;
        synchronized (OWN) {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean waiting = ownToken != null && now - ownAt < OWN_WAIT_MS;
            if (!waiting) ownWait.clear();   // 前の回は来なかった（待っていた側は時間切れで答え済み）
            ownWait.add(conn);
            if (waiting) return;
            byte[] r = new byte[16];
            new SecureRandom().nextBytes(r);
            StringBuilder h = new StringBuilder();
            for (byte x : r) h.append(String.format(java.util.Locale.ROOT, "%02x", x));
            token = ownToken = h.toString();
            ownAt = now;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String cmd = OwnStart.command(app.getApplicationInfo().sourceDir, app.getPackageName(), Starter.class.getName(), token, ver(app));
                    // newProcess は部品の中で private（Shizuku の本体は今も受ける）＝名前で呼ぶ
                    java.lang.reflect.Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                    m.setAccessible(true);
                    ((Process) m.invoke(null, new String[]{"/system/bin/sh", "-c", cmd}, null, null)).waitFor();
                } catch (Throwable t) {
                    android.util.Log.w("callbridge", "係を自分で起こせない", t);   // 結びは時間切れで NO_BIND になる
                    synchronized (OWN) {
                        if (token.equals(ownToken)) ownToken = null;   // 次の結びはすぐ起こし直せる
                    }
                }
            }
        }, "cb-ownstart").start();
    }

    /** 自分で起こした係が binder を渡しに来た（OwnProvider から・送り主は shell と確かめ済み）。今待っている合い言葉の時だけ受け取る。 */
    static boolean arrived(String token, final IBinder b) {
        final List<ServiceConnection> got;
        synchronized (OWN) {
            if (b == null || ownToken == null || !ownToken.equals(token)) return false;
            ownToken = null;
            got = new ArrayList<>(ownWait);
            ownWait.clear();
        }
        final ComponentName n = new ComponentName(BridgeService.PKG, BridgeService.class.getName());
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (ServiceConnection c : got) c.onServiceConnected(n, b);
                if (got.isEmpty() || ownLinked == b) return;
                final ServiceConnection first = got.get(0);
                try {
                    b.linkToDeath(new IBinder.DeathRecipient() {
                        @Override
                        public void binderDied() {
                            MAIN.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (ownLinked != b) return;   // もう次の係に替わっている
                                    ownLinked = null;
                                    first.onServiceDisconnected(n);
                                }
                            });
                        }
                    }, 0);
                    ownLinked = b;
                } catch (RemoteException e) {
                    first.onServiceDisconnected(n);
                }
            }
        });
        return true;
    }

    /** 係を呼ぶ（別の糸から）。答えの字を返す。係が死んでいれば RemoteException。 */
    static String call(IBinder b, int code, String... args) throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BridgeService.DESCRIPTOR);
            for (String a : args) data.writeString(a);
            if (!b.transact(code, data, reply, 0)) throw new RemoteException("係が知らない呼び出し");
            reply.readException();
            String s = reply.readString();
            return s == null ? "" : s;
        } catch (RuntimeException e) {
            cached = null;
            throw new RemoteException(String.valueOf(e.getMessage()));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 0.5.13: 受け手の頼みの線へ入る（T_JOIN）。book＝回線の電話の連絡先を引く窓口（BookBinder・null なら渡さない＝係は検索に deny）。 */
    static String callJoin(IBinder b, String conf, String pcs, IBinder book) throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BridgeService.DESCRIPTOR);
            data.writeString(conf);
            data.writeString(pcs);
            data.writeStrongBinder(book);
            if (!b.transact(BridgeService.T_JOIN, data, reply, 0)) throw new RemoteException("係が知らない呼び出し");
            reply.readException();
            String s = reply.readString();
            return s == null ? "" : s;
        } catch (RuntimeException e) {
            cached = null;
            throw new RemoteException(String.valueOf(e.getMessage()));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** LINE の見張りから係へ知らせの写しと釦（T_VNOTE）。PendingIntent は null でよい。 */
    static String callNote(IBinder b, String json, android.app.PendingIntent answer, android.app.PendingIntent decline,
                           android.app.PendingIntent hangup) throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BridgeService.DESCRIPTOR);
            data.writeString(json);
            android.app.PendingIntent.writePendingIntentOrNullToParcel(answer, data);
            android.app.PendingIntent.writePendingIntentOrNullToParcel(decline, data);
            android.app.PendingIntent.writePendingIntentOrNullToParcel(hangup, data);
            if (!b.transact(BridgeService.T_VNOTE, data, reply, 0)) throw new RemoteException("係が知らない呼び出し");
            reply.readException();
            String s = reply.readString();
            return s == null ? "" : s;
        } catch (RuntimeException e) {
            cached = null;
            throw new RemoteException(String.valueOf(e.getMessage()));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public interface Said {
        void on(String s);
    }

    /** 試し（RecvTestReceiver の f7wav からだけ）: 係に「今の通話の相手へ path の WAV を混ぜて送る」を頼む。答えは別の糸から said へ。 */
    public static void testWav(Context c, final String path, final Said said) {
        bind(c, 8000, new Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    said.on("nobind:" + why);
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        try {
                            r = call(b, BridgeService.T_TESTWAV, path);
                        } catch (Exception e) {
                            r = "error:" + e.getMessage();
                        }
                        said.on(r);
                    }
                }, "cb-testwav").start();
            }
        });
    }

    /** 試し（RecvTestReceiver の ownstart からだけ）: 自分で起こす印と、UserService が起きない端末のふり。 */
    public static String testOwn(Context c, String v) {
        if ("on".equals(v) || "off".equals(v)) Store.ownStart(c, "on".equals(v));
        if ("usfail".equals(v) || "usok".equals(v)) Store.testUsFail(c, "usfail".equals(v));
        return "own=" + Store.ownStart(c) + " usfail=" + Store.testUsFail(c);
    }

    /** このアプリが今、生きている係と結んでいるか（起こさずに見る）。 */
    static boolean bound() {
        IBinder c = cached;
        return c != null && c.pingBinder();
    }

    static void forget() {
        cached = null;
    }
}
