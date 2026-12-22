package io.github.kobaaiapps.tsumugi.core;

import java.util.Locale;

/**
 * shell の係を Shizuku の UserService に任せず、自分で起こす道（1.1.2・2026-12-22）の、Android に頼らない部分。
 * 訳: MediaTek の端末では UserService が必ず落ちる（LoadedApk.makeApplicationInner の MediaTek 向けの先読みが、
 * 名前の無いプロセスで NullPointerException・Shizuku #2800 #2871）。MediaTek の実機（Android 16）で確かめた。
 * それ以外の端末（Snapdragon の回線の電話）は今までの UserService のまま。
 */
public final class OwnStart {
    private OwnStart() { }

    /** 自分で起こす端末か（soc＝Build.SOC_MANUFACTURER・hw＝Build.HARDWARE）。 */
    public static boolean needed(String soc, String hw) {
        if (soc != null && soc.trim().equalsIgnoreCase("mediatek")) return true;
        return hw != null && hw.trim().toLowerCase(Locale.ROOT).matches("mt[0-9]{4}.*");
    }

    /** 合い言葉（アプリが1回ごとに作る乱数）の形か。 */
    public static boolean tokenOk(String t) {
        return t != null && t.matches("[0-9a-f]{32}");
    }

    /**
     * sh -c に渡す命令。裏へ回して親から離す＝アプリが落ちて Shizuku が親の命令を片付けても、通話の途中の係は残る。
     * プロセスの名前は UserService の時と同じ「パッケージ名:shell」（古い係の見分け ShellTwin がそのまま効く）。
     * 字が決まりの形でなければ IllegalArgumentException（シェルの字として読まれる物を通さない）。
     */
    public static String command(String apk, String pkg, String mainClass, String token, int ver) {
        if (apk == null || !apk.matches("/[A-Za-z0-9/._=~+-]+")) throw new IllegalArgumentException("apk");
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) throw new IllegalArgumentException("pkg");
        if (mainClass == null || !mainClass.matches("[A-Za-z0-9_.]+")) throw new IllegalArgumentException("class");
        if (!tokenOk(token)) throw new IllegalArgumentException("token");
        return "(CLASSPATH='" + apk + "' exec /system/bin/app_process /system/bin --nice-name=" + pkg + ":shell "
                + mainClass + " " + token + " " + ver + ") </dev/null >/dev/null 2>&1 &";
    }

    /** 生きている係への問い（1行）: 版と合い言葉。 */
    public static String ask(int ver, String token) {
        return ver + " " + token;
    }

    /** 問いを読む。同じ版への正しい問いなら合い言葉・それ以外は null（＝新しい係に入れ替わる）。 */
    public static String tokenFor(String line, int myVer) {
        if (line == null) return null;
        String[] f = line.split(" ", -1);
        return f.length == 2 && f[0].equals(String.valueOf(myVer)) && tokenOk(f[1]) ? f[1] : null;
    }
}
