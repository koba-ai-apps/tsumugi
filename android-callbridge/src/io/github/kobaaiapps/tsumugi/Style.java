package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.graphics.Typeface;

import io.github.kobaaiapps.style.Tokens;
import io.github.kobaaiapps.style.UdFont;

/**
 * 画面の色と大きさ（ここだけで決める）。色と字の段は android-common の役（Tokens.UD・UD すっきり）
 * から作る（値を書き写さない）。端末の明暗に従い、明るい時は Tokens.UD.light（地は和紙）・暗い時は dark。和文は BIZ UDPGothic（UdFont）。
 * init は onCreate の頭で（明暗を替えると画面が作り直される＝その時も）。
 */
final class Style {
    private Style() {}

    static boolean LIGHT;
    static int BG, PANEL, LINE, CONTROL_LINE, PAD_BG, FG, MUTED, ACCENT, ACCENT_TEXT, ON_ACCENT, HOT, HOT_TEXT, GOOD_TEXT, GOOD, WARN, PRESSED;

    // 字（sp）。役から来る物
    static int T_HEADING;   // 頭の題・⚙ の「設定」＝head
    static int T_BODY;      // 行の名前・カードの見出し＝name
    static int T_SMALL;     // 説明・添え＝sum
    static int T_TINY;      // グラフの目盛り＝small
    static int T_BIG;       // 大きな数（%/時）＝result の倍ほど
    static float LEADING = 1f;

    private static Typeface regular, bold;

    static {
        apply(Tokens.UD.dark, false);
    }

    /** 和紙の絵を地に敷くか（2026-11-28: 見た目が和紙で明るい時だけ・Looks）。LIGHT は見た目の明暗（状態の帯の字の色もこれ）。 */
    static boolean WASHI;
    /** 角丸（dp・見た目で替わる＝Material は 20）。 */
    static int RADIUS = 16;

    static void init(Context c) {
        // 2026-11-28: 色の組・明暗・地の絵・角丸は見た目の選び（Looks）から。字の段と書体は UD すっきりのまま
        boolean dark = Looks.dark(c);
        apply(Looks.colors(c), !dark);
        WASHI = Looks.washiGround(c);
        RADIUS = Looks.radius(c);
        if (Tokens.UD.type.udFont) {
            regular = UdFont.regular(c);
            bold = UdFont.bold(c);
        }
    }

    private static Tokens.Colors cur;

    /** 今の明暗の色の組（下の札 Note に渡す）。 */
    static Tokens.Colors colors() {
        return cur;
    }

    private static void apply(Tokens.Colors k, boolean light) {
        cur = k;
        LIGHT = light;
        BG = k.bg;
        PANEL = k.card;
        LINE = k.line;
        CONTROL_LINE = k.controlLine;
        PAD_BG = k.pad;
        FG = k.fg;
        MUTED = k.muted;
        ACCENT = k.accent;
        ACCENT_TEXT = k.accentText;
        ON_ACCENT = k.onAccent;
        HOT = k.bad;
        HOT_TEXT = k.badText;
        GOOD_TEXT = k.goodText;
        GOOD = k.good;
        WARN = k.warn;
        PRESSED = k.pressed;
        Tokens.Type t = Tokens.UD.type;
        T_HEADING = t.head;
        T_BODY = t.name;
        T_SMALL = t.sum;
        T_TINY = t.small;
        T_BIG = t.result * 2;
        LEADING = t.leading;
    }

    static Typeface regular() {
        return regular;
    }

    static Typeface bold() {
        return bold != null ? bold : Typeface.DEFAULT_BOLD;
    }

    // 大きさ（dp）
    static final int TOUCH = 56;      // 押せる所の最低の高さ（頭の帯の ⚙）
    static final int PAD = 20;        // 画面の端・カードの中の余白
    static final int GAP = 16;        // カードとカードの間
    static final int GAP_S = 10;
    static final int STROKE = 2;
    static final int SET_CTL_H = 48;  // ⚙ の中の釦・入力欄等の最小高さ（48dp 以上）
    static final int SET_ROW_H = 48;  // ⚙ の行・まとまりの見出しの段の最低の高さ
}
