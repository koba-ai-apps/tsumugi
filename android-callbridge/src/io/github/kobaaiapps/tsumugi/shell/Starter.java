package io.github.kobaaiapps.tsumugi.shell;

import android.content.AttributionSource;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import io.github.kobaaiapps.tsumugi.core.OwnStart;

/**
 * 係を自分で起こす時の入口（app_process・uid 2000。訳と使う端末は core/OwnStart）。引数: 合い言葉・版。
 * 同じ版の係がもう生きていれば、その係に「このアプリへ binder を渡し直して」と頼んで終わる（通話の途中の係を止めない）。
 * 居なければ・版が違えば、この場で新しい係になる（古い係は TwinStop が止める＝UserService の時と同じ）。
 */
public final class Starter {
    private Starter() { }

    /** この端末は係を自分で起こし、VOICE_CALL を左右に分けて開くか（MediaTek・Android 12 から＝版の見張りが許す場所に置く）。 */
    public static boolean needed() {
        return android.os.Build.VERSION.SDK_INT >= 31 && OwnStart.needed(android.os.Build.SOC_MANUFACTURER, android.os.Build.HARDWARE);
    }

    private static final String SOCKET = BridgeService.PKG + ".own";
    private static final int HUNG_MS = 10_000;

    public static void main(String[] a) {
        try {
            if (a.length != 2 || !OwnStart.tokenOk(a[0])) throw new IllegalArgumentException("引数");
            int ver = Integer.parseInt(a[1]);
            if (askLiving(ver, a[0])) System.exit(0);
            Looper.prepareMainLooper();
            BridgeService s = new BridgeService();
            Thread t = new Thread(() -> listen(s, ver), "own-listen");   // 渡すより先に待つ＝起きた直後のつなぎ直しで2つ目を起こさない
            t.setDaemon(true);
            t.start();
            deliver(s, a[0]);
            Looper.loop();
        } catch (Throwable t) {
            android.util.Log.w("callbridge", "係を起こせない: " + ShellEnv.cause(t), t);
        }
        System.exit(1);
    }

    /**
     * 生きている係に渡し直しを頼む。true＝新しい係は要らない（渡せた・または係は生きているがアプリが受け取らなかった＝次の結びでまた頼む）。
     * 入れ替えてよいのは、居ない・版が違う（no）・{@link #HUNG_MS} 答えない（固まっている）時だけ＝録音の途中の係を、遅いだけで止めない。
     */
    private static boolean askLiving(int ver, String token) {
        try (LocalSocket c = new LocalSocket()) {
            c.connect(new LocalSocketAddress(SOCKET));
            if (c.getPeerCredentials().getUid() != android.os.Process.myUid()) return false;
            c.setSoTimeout(HUNG_MS);
            c.getOutputStream().write((OwnStart.ask(ver, token) + "\n").getBytes(StandardCharsets.US_ASCII));
            String r = line(c);
            return "ok".equals(r) || "fail".equals(r);
        } catch (IOException e) {
            return false;   // 居ない・答えない
        }
    }

    private static String line(LocalSocket c) throws IOException {
        return new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.US_ASCII), 128).readLine();
    }

    /** 渡し直しの頼みを待つ。名前は古い係が終わるまで取れない＝取れるまで待つ。 */
    private static void listen(IBinder s, int ver) {
        while (true) {
            LocalServerSocket ls = null;
            try {
                ls = new LocalServerSocket(SOCKET);
                while (true) {
                    LocalSocket c = ls.accept();   // ここの失敗は外へ＝待ち口を作り直す
                    try {
                        answer(c, s, ver);
                    } catch (Exception e) {
                        android.util.Log.w("callbridge", "渡し直しの答えで失敗: " + ShellEnv.cause(e));
                    } finally {
                        c.close();
                    }
                }
            } catch (IOException e) {
                try {
                    if (ls != null) ls.close();
                } catch (IOException ignored) {
                }
                ShellEnv.sleep(500);
            }
        }
    }

    private static void answer(LocalSocket c, IBinder s, int ver) throws IOException {
        if (c.getPeerCredentials().getUid() != android.os.Process.myUid()) return;
        c.setSoTimeout(2000);
        String token = OwnStart.tokenFor(line(c), ver);
        String r = "no";
        if (token != null) {
            try {
                deliver(s, token);
                r = "ok";
            } catch (Exception e) {
                android.util.Log.w("callbridge", "渡し直しで失敗: " + ShellEnv.cause(e));
                r = "fail";
            }
        }
        c.getOutputStream().write((r + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    /** アプリの口（OwnProvider）へ係の binder を渡す。shell は provider を直に開ける（Shizuku が自分の binder を渡すのと同じ道）。 */
    private static void deliver(IBinder s, String token) throws Exception {
        String authority = BridgeService.PKG + ".own";
        Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Class<?> iam = Class.forName("android.app.IActivityManager");
        IBinder hold = new Binder();
        Object holder = iam.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(am, authority, 0, hold, "callbridge");
        if (holder == null) throw new IllegalStateException("アプリの口が無い");
        try {
            java.lang.reflect.Field f = holder.getClass().getField("provider");
            Object provider = f.get(holder);
            if (provider == null) throw new IllegalStateException("アプリの口が開かない");
            Bundle b = new Bundle();
            b.putBinder("binder", s);
            AttributionSource src = new AttributionSource.Builder(android.os.Process.myUid()).setPackageName(ShellEnv.SHELL).build();
            Method call = Class.forName("android.content.IContentProvider")
                    .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            Bundle r = (Bundle) call.invoke(provider, src, authority, "own", token, b);
            if (r == null || !r.getBoolean("ok")) throw new IllegalStateException("アプリが受け取らない");
        } finally {
            iam.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class).invoke(am, authority, hold, 0);
        }
    }
}
