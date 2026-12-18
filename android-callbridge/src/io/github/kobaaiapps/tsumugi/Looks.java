package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import io.github.kobaaiapps.style.Tokens;

/**
 * 見た目と並びの選び（2026-11-28・設計メモ（非公開） の 2・3）。見た目の組（色＋角丸＋地の絵＋明暗）はここ 1 か所で決め、
 * 本体（Style）と着信の画面（recv/Look）が同じ所から読む。字の段と書体は 3 つとも UD すっきり（Tokens.UD.type）。
 *   Material＝Tokens.MATERIAL（地の絵なし・角丸 20）・電話が暗い時は Material の暗い組
 *   和紙＝Tokens.UD（明るい地は和紙の絵・朱＝案 9）・電話が暗い時は UD.dark
 *   暗い＝いつも UD.dark
 * 既定: 私たちの版は和紙・公開版は Material（組む時の既定 core/Defaults.PUBLIC）。並びの既定は表の「1」。
 */
public final class Looks {
    private Looks() { }

    public static final String MATERIAL = "material", WASHI = "washi", DARK = "dark";
    public static final String[] ALL = {MATERIAL, WASHI, DARK};
    static final String KEY_LOOK = "look", KEY_LAYOUT = "layout";
    public static final String DEFAULT_LAYOUT = "1";

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("callbridge", Context.MODE_PRIVATE);
    }

    public static String chosen(Context c) {
        String v = prefs(c).getString(KEY_LOOK, "");
        for (String a : ALL) if (a.equals(v)) return v;
        return io.github.kobaaiapps.tsumugi.core.Defaults.PUBLIC ? MATERIAL : WASHI;
    }

    public static void choose(Context c, String look) {
        prefs(c).edit().putString(KEY_LOOK, look).apply();
    }

    public static String layout(Context c) {
        return prefs(c).getString(KEY_LAYOUT, DEFAULT_LAYOUT);
    }

    public static void chooseLayout(Context c, String id) {
        prefs(c).edit().putString(KEY_LAYOUT, id).apply();
    }

    private static boolean phoneDark(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 見た目が暗いか（暗いを選んだ・電話が暗い）。状態の帯・下の帯の明暗もこれに合わせる。 */
    public static boolean dark(Context c) {
        return DARK.equals(chosen(c)) || phoneDark(c);
    }

    /** 今の色の組。 */
    public static Tokens.Colors colors(Context c) {
        String l = chosen(c);
        boolean d = dark(c);
        if (MATERIAL.equals(l)) return d ? Tokens.MATERIAL.dark : Tokens.MATERIAL.light;
        return d ? Tokens.UD.dark : Tokens.UD.light;
    }

    /** 地に和紙の絵を敷くか（和紙を選んでいて明るい時だけ）。 */
    public static boolean washiGround(Context c) {
        return WASHI.equals(chosen(c)) && !dark(c);
    }

    /** 角丸（dp）。 */
    public static int radius(Context c) {
        return MATERIAL.equals(chosen(c)) ? 20 : 16;
    }

    public static Tokens.Type type() {
        return Tokens.UD.type;
    }
}
