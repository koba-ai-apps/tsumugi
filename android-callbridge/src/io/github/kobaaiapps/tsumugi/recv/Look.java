package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.graphics.Typeface;

import io.github.kobaaiapps.style.Tokens;
import io.github.kobaaiapps.style.UdFont;

/**
 * 着信の画面の色と字（android-common の Tokens.UD から取る・値を書き写さない）。io.github.kobaaiapps.tsumugi.Style と同じ取り方
 * （Style はパッケージの外から見えないので、要る分だけここで同じ役を読む）。端末の明暗に従う。
 */
final class Look {
    private Look() { }

    static Tokens.Colors k = Tokens.UD.dark;
    static Tokens.Type t = Tokens.UD.type;
    static boolean light;
    private static Typeface regular, bold;

    /** 地に和紙の絵を敷くか（2026-11-28: 見た目の選び io.github.kobaaiapps.tsumugi.Looks・和紙で明るい時だけ）。 */
    static boolean washi;

    static void init(Context c) {
        // 2026-11-28: 色の組・明暗・地の絵・角丸は本体と同じ見た目の選び（Looks）から
        k = io.github.kobaaiapps.tsumugi.Looks.colors(c);
        light = !io.github.kobaaiapps.tsumugi.Looks.dark(c);
        washi = io.github.kobaaiapps.tsumugi.Looks.washiGround(c);
        RADIUS = io.github.kobaaiapps.tsumugi.Looks.radius(c);
        t = io.github.kobaaiapps.tsumugi.Looks.type();
        if (t.udFont) {
            regular = UdFont.regular(c);
            bold = UdFont.bold(c);
        }
    }

    static Typeface regular() {
        return regular;
    }

    static Typeface bold() {
        return bold != null ? bold : Typeface.DEFAULT_BOLD;
    }

    // 大きさ（dp・MainActivity の Style と同じ値）
    static final int PAD = 20, GAP = 16, STROKE = 2, TOUCH = 56;
    /** 角丸（見た目で替わる＝Material は 20）。 */
    static int RADIUS = 16;
    /** 着信の画面の大きな［出る］［切る］の高さ。 */
    static final int BIG = 84;
}
