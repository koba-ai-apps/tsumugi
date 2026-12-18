package io.github.kobaaiapps.tsumugi.shell;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioManager;
import android.telecom.TelecomManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * shell の立場（uid 2000・Shizuku の UserService）で Android の係を使うための下ごしらえ。
 * 音や電話の係は「呼んだ者のパッケージ名」を確かめるので、アプリの名前ではなく com.android.shell を名乗る Context を作る
 * （probe/CallInject.java で回線の電話の実通話で動いた形。考え方は scrcpy・Voice SIP Agent と同じ）。
 */
final class ShellEnv {
    private ShellEnv() { }

    static final String SHELL = "com.android.shell";

    static final class ShellContext extends ContextWrapper {
        private final AttributionSource src = new AttributionSource.Builder(android.os.Process.myUid()).setPackageName(SHELL).build();

        ShellContext(Context base) {
            super(base);
        }

        @Override public String getPackageName() { return SHELL; }
        @Override public String getOpPackageName() { return SHELL; }
        @Override public AttributionSource getAttributionSource() { return src; }
        @Override public Context getApplicationContext() { return this; }
        @Override public int getDeviceId() { return 0; }
    }

    /** system の Context（Shizuku が用意した ActivityThread があればそれ・無ければ作る）。 */
    static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("currentActivityThread").invoke(null);
        if (thread == null) {
            Constructor<?> c = at.getDeclaredConstructor();
            c.setAccessible(true);
            thread = c.newInstance();
            java.lang.reflect.Field f = at.getDeclaredField("sCurrentActivityThread");
            f.setAccessible(true);
            f.set(null, thread);
        }
        Method m = at.getDeclaredMethod("getSystemContext");
        m.setAccessible(true);
        return (Context) m.invoke(thread);
    }

    static Context shellContext() throws Exception {
        return new ShellContext(systemContext());
    }

    static AudioManager audioManager(Context ctx) throws Exception {
        Constructor<AudioManager> c = AudioManager.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);
        return c.newInstance(ctx);
    }

    static TelecomManager telecom(Context ctx) throws Exception {
        Constructor<TelecomManager> c = TelecomManager.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);
        return c.newInstance(ctx);
    }

    static final class Out {
        final int code;
        final String text;

        Out(int code, String text) {
            this.code = code;
            this.text = text;
        }

        boolean ok() {
            return code == 0;
        }
    }

    /** 決まった命令を流す（引数は並びで渡す＝シェルの字として組み立てない）。時間切れは code -1。 */
    static Out run(int timeoutSec, String... cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process fp = p;
            final StringBuilder b = new StringBuilder();
            Thread rd = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(fp.getInputStream()))) {
                    String l;
                    while ((l = r.readLine()) != null) {
                        synchronized (b) {
                            if (b.length() < 16_000_000) b.append(l).append('\n');   // dumpsys notification は知らせが多いと長い
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "run-out");
            rd.setDaemon(true);
            rd.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Out(-1, "時間切れ");
            }
            rd.join(1000);
            synchronized (b) {
                return new Out(p.exitValue(), b.toString());
            }
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return new Out(-2, String.valueOf(e));
        }
    }

    static String cause(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        return t.toString();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
