import io.github.kobaaiapps.style.Tokens;

/** 1.31: 字と色の役の試験（字と地のコントラスト・操作部品の輪郭コントラスト・状態の色と強めの色の見分け・Web 用の CSS）。javac と java だけ。 */
public class TokensTest {
    static int n;
    /**
     * 和紙の絵（washi.jpg）の地の代表＝真ん中の明るさより少し暗い色（相対輝度 0.79・査読が測った真ん中の値は 0.832＝bg の 0.865 より暗い）。
     * 暗い方から 1% の点（0.60）は繊維の小さな点＝字の読みやすさの目安にしない。
     */
    static final int WASHI_DARK = 0xFFEBE5DA;

    static void ok(boolean b, String what) {
        n++;
        if (!b) throw new AssertionError(what);
    }

    static void atLeast(double want, int a, int b, String what) {
        double c = Tokens.contrast(a, b);
        ok(c >= want, what + String.format("（%.2f・%d 以上）", c, (int) want));
    }

    public static void main(String[] a) {
        ok(Math.abs(Tokens.contrast(0xFF000000, 0xFFFFFFFF) - 21) < 0.01, "黒と白は 21");
        ok(Math.abs(Tokens.contrast(0xFF777777, 0xFF777777) - 1) < 0.01, "同じ色は 1");
        // 全テーマ（NOW・UD・UD_BOLD・MATERIAL）で字と操作部品の輪郭のコントラストを検証
        java.util.List<Tokens.Theme> all = new java.util.ArrayList<>(java.util.Arrays.asList(Tokens.THEMES));
        all.add(Tokens.MATERIAL);
        for (Tokens.Theme t : all) {
            for (Tokens.Colors c : new Tokens.Colors[]{t.light, t.dark}) {
                String w = t.name + (c == t.light ? " 明るい" : " 暗い") + ": ";
                if (t != Tokens.NOW) {
                    atLeast(4.5, c.fg, c.bg, w + "字と地");
                    atLeast(4.5, c.fg, c.card, w + "字とカード");
                    atLeast(4.5, c.muted, c.bg, w + "薄い字と地");
                    atLeast(4.5, c.muted, c.card, w + "薄い字とカード");
                    atLeast(4.5, c.muted, c.pad, w + "薄い字と窪み地");
                    atLeast(4.5, c.accentText, c.bg, w + "強めの字と地");
                    atLeast(4.5, c.accentText, c.card, w + "強めの字とカード");
                    atLeast(4.5, c.onAccent, c.accent, w + "強めの帯の白い字");
                    atLeast(4.5, Tokens.ON_STATUS, c.good, w + "成功の帯の字（ON_STATUS）");
                    atLeast(4.5, Tokens.ON_STATUS, c.bad, w + "失敗の帯の字（ON_STATUS）");
                    atLeast(3.0, c.warn, c.card, w + "注意の字（試しの印・小さい印）");
                    atLeast(4.5, c.badText, c.card, w + "失敗の字とカード");
                    atLeast(4.5, c.badText, c.bg, w + "失敗の字と地");
                    atLeast(4.5, c.fg, c.pad, w + "板の上の字");
                    atLeast(4.5, c.goodText, c.bg, w + "成功の字と地");
                    atLeast(4.5, c.goodText, c.card, w + "成功の字とカード");
                    atLeast(4.5, c.sun, c.bg, w + "暦の日祝の赤と地");
                    atLeast(4.5, c.sun, c.card, w + "暦の日祝の赤とカード");
                    atLeast(4.5, c.sat, c.bg, w + "暦の土の青と地");
                    atLeast(4.5, c.sat, c.card, w + "暦の土の青とカード");
                    if (c == t.light && t != Tokens.MATERIAL) {
                        atLeast(4.5, c.goodText, WASHI_DARK, w + "成功の字と和紙");
                        atLeast(4.5, c.badText, WASHI_DARK, w + "失敗の字と和紙");
                        atLeast(4.5, c.accentText, WASHI_DARK, w + "強めの字と和紙");
                        atLeast(4.5, c.muted, WASHI_DARK, w + "薄い字と和紙");
                    }
                    ok(hueGap(c.good, c.bad) > 60, w + "成功と失敗の色合いが離れている");
                    ok(hueGap(c.accent, c.bad) > 12 || Math.abs(Tokens.luminance(c.accent) - Tokens.luminance(c.bad)) > 0.03,
                            w + "強めと失敗が見分けられる（色合いか明るさ）");
                }
                // 2026-12-04（WCAG 1.4.11 非テキストコントラスト 3.0 以上）: 操作部品の輪郭は card・pad・bg のどれとも 3.0 以上
                atLeast(3.0, c.controlLine, c.card, w + "操作部品の輪郭とカード");
                atLeast(3.0, c.controlLine, c.pad, w + "操作部品の輪郭と窪み地");
                atLeast(3.0, c.controlLine, c.bg, w + "操作部品の輪郭と地");
            }
            if (t != Tokens.NOW) {
                ok(t.type.small >= 14 && t.type.sum >= 14, t.name + ": 小さすぎる字を作らない（14sp 以上）");
                ok(t.type.result >= 20, t.name + ": 札の結果は大きく");
            }
        }
        String css = Tokens.css(Tokens.UD);
        ok(css.startsWith(":root{--bg:#f3efe7;"), "CSS の変数（明るい地は和紙）");
        ok(css.contains("--control-line:#787064;") && css.contains("--control-line:#828794;"), "CSS の操作部品の輪郭色");
        ok(css.contains("@media (prefers-color-scheme: dark){:root:not([data-theme=\"light\"]){--bg:#121315;"), "暗い画面（画面の決まりの守り）");
        ok(css.contains(":root[data-theme=\"dark\"]{--bg:#121315;"), "data-theme の暗い画面");
        ok(css.contains("--sun:#c0392b;--sat:#2f6db5;") && css.contains("--sun:#f08f80;--sat:#86b5ec;"), "暦の日祝・土の色（予定表の Web と同じ値）");
        System.out.println("TokensTest ok（" + n + "）");
        if (System.getProperty("css") != null) {
            for (Tokens.Theme t : Tokens.THEMES) System.out.println(t.id + " " + Tokens.css(t));
        }
    }

    /** 色合い（HSV の H）の差（度・0〜180）。 */
    static double hueGap(int a, int b) {
        double d = Math.abs(hue(a) - hue(b));
        return Math.min(d, 360 - d);
    }

    static double hue(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, bl = c & 0xFF;
        int max = Math.max(r, Math.max(g, bl)), min = Math.min(r, Math.min(g, bl));
        if (max == min) return 0;
        double h;
        if (max == r) h = 60.0 * (g - bl) / (max - min);
        else if (max == g) h = 60.0 * (bl - r) / (max - min) + 120;
        else h = 60.0 * (r - g) / (max - min) + 240;
        return h < 0 ? h + 360 : h;
    }
}
