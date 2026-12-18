package io.github.kobaaiapps.style;

import android.content.Context;

/**
 * 起動時に新しい版を見に行った時刻を端末に覚える（{@link Kit#dueOnStart} に渡す・11/18 査読 重要5）。
 * アプリの中の static だと、Android がアプリを片付けた後に開くたびに聞きに行った。壁の時計（currentTimeMillis）で持つ
 * ＝時計が戻った時は dueOnStart が「見る」に倒す。
 */
public final class CheckClock {
    private CheckClock() {}

    private static final String PREFS = "tsumugi_kit", KEY = "up_checked_at";

    public static long last(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY, 0);
    }

    public static void mark(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, System.currentTimeMillis()).apply();
    }

    /** 今、起動時の確認をするか。 */
    public static boolean due(Context c, boolean enabled) {
        return Kit.dueOnStart(enabled, last(c), System.currentTimeMillis());
    }
}
