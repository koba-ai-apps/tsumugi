package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;

/**
 * 0.5.8: ⚙ の「回線の電話で話した通話もつむぎが録る」（Store.recAll・既定は入）を shell の係へ伝える（T_RECALL）。
 * 入の間は係が起きたままで録音アプリの係を外しておく（shell/RecAll）。係が居ない（Shizuku が止まった・係が落ちた）間は、
 * 取り合いよけの印が古くなり、15 分の点検が録音アプリを戻す＝その間の通話は録音アプリが録る（係が無い時の既定）。
 * 係を起こすのは: アプリを開いた時・⚙ で切り替えた時・版を上げた時・LINE の見張りが繋がった時（再起動の後も）・電話の様子が替わった時（RingReceiver）。
 */
public final class RecMode {
    private RecMode() { }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 最後の T_RECALL が error（係の下ごしらえに失敗）を返した。係が切れた時の起こし直しをしない（60 秒で終わる係を起こし続けない）。 */
    static volatile boolean bootFailed;

    /** 回線の役の電話か（Android 14 以上で Shizuku が入っている＝UpdatedReceiver と同じ見方）。 */
    static boolean lineRole(Context c) {
        if (Build.VERSION.SDK_INT < 34) return false;
        try {
            c.getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** 入で回線の役の電話か（RingReceiver・LineSpy が係へ知らせを渡すか）。 */
    static boolean on(Context c) {
        return Store.recAll(c) && lineRole(c);
    }

    /**
     * T_RECALL の中身（on・spy＝知らせを読む許しを入れておくか＝録る・どれかの行を取り次ぐのどれかが入）。
     * 0.5.14: 取り次ぐのは LINE だけでなく表の入の行（WhatsApp だけ入でも許しを外さない＝0.5.13 の監査の残り 1）。
     */
    static String conf(Context c) {
        boolean on = Store.recAll(c);
        java.util.List<String> ids = Store.voipIds(c);
        // apps＝取り次ぎを入にした行の印（監査1巡目 班B 重要2: 係が起き直すと入の行を忘れ、回線の電話で話した WhatsApp・Telegram を録らなくなる＝起こすたびに伝える）
        return Json.write(Json.obj("on", on, "spy", on || !ids.isEmpty(), "apps", String.join(",", ids)));
    }

    /**
     * 係へ入り切りを伝える（別の糸で・答えは said へ・null 可）。force でない時は、切で係も起こす用が無ければ何もしない。
     * 結べない時は tries 回まで retryMs おきに結び直す（再起動の直後は Shizuku がまだ起きていない）。
     */
    /** 再起動の後（recv/BootReceiver から）: 入なら係を起こして伝える（Shizuku が遅れて起きる＝2 分おきに 10 回まで）。 */
    public static void afterBoot(Context c) {
        if (on(c)) ensure(c, false, 10, 120_000, null);
    }

    /** 試し口（recv/RecvTestReceiver・shell からだけ）: 入り切りを替えて係へ伝える。 */
    public static void setFromTest(Context c, boolean yes, Shell.Said said) {
        Store.recAll(c.getApplicationContext(), yes);
        ensure(c, true, 1, 0, said);
    }

    static void ensure(final Context ctx, final boolean force, final int tries, final long retryMs, final Shell.Said said) {
        final Context c = ctx.getApplicationContext();
        if (!lineRole(c)) {
            if (said != null) said.on("not-line");
            return;
        }
        // 切で、係も切を受け取り済みなら起こす用は無い（切が届いていなければ伝え直す＝録音アプリが外れたまま残らない・監査1巡目）
        if (!force && !Store.recAll(c) && Store.recAllSent(c) == 0) {
            if (said != null) said.on("off");
            return;
        }
        LineSpy.sync(c);   // 見張りの部品を入にする（録る・取り次ぐのどちらかが入の間）
        Shell.bind(c, 8000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    if (tries > 1 && !Shell.NO_GRANT.equals(why)) {
                        MAIN.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                ensure(c, force, tries - 1, retryMs, said);
                            }
                        }, retryMs);
                    } else if (said != null) {
                        said.on("nobind:" + why);
                    }
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        try {
                            boolean on = Store.recAll(c);
                            r = Shell.call(b, BridgeService.T_RECALL, conf(c));
                            if (r.startsWith("ok")) Store.recAllSent(c, on);
                            bootFailed = r.startsWith("error");   // 係の下ごしらえの失敗＝切れても起こし直し続けない（監査2巡目）
                        } catch (Exception e) {
                            Shell.forget();
                            r = "error:" + e.getMessage();
                        }
                        if (said != null) said.on(r);
                    }
                }, "rec-mode").start();
            }
        });
    }
}
