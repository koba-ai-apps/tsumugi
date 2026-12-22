import io.github.kobaaiapps.style.BandLook;
import io.github.kobaaiapps.style.BandLook.Level;
import io.github.kobaaiapps.style.Tokens;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 状態の帯（StatusBand）の色の組の試験（2026-12-18 つむぎの画面刷新・段 A）。Android に頼らない所（BandLook）だけ。javac と java だけ。
 * NOW を除く全テーマ（UD・UD_BOLD・MATERIAL）×明暗×6 つの強さで、ピルの字と地は 4.5 以上・枠と地は 3.0 以上。
 * 白と塗りが 4.5 に届かない組は枠の形に落ちる（判定は Tokens.contrast＝決め打ちの表は無い）。落ちた組の一覧を出す。
 * 引数に kit.css（中継サーバー/dashboard/scripts/ui/kit.css）を渡すと、Web の写しが UD の判定と同じ形かも確かめる。
 */
public class StatusBandTest {
    static int n;

    static void ok(boolean b, String what) {
        n++;
        if (!b) throw new AssertionError(what);
    }

    static void atLeast(double want, int a, int b, String what) {
        double c = Tokens.contrast(a, b);
        ok(c >= want, what + String.format("（%.2f・%.1f 以上）", c, want));
    }

    static String hex(int c) {
        return String.format("#%06x", c & 0xFFFFFF);
    }

    public static void main(String[] args) throws Exception {
        // 寸法（計画 7.2・段 A の表）
        ok(Tokens.Dims.band == 44 && Tokens.Dims.band >= 44, "帯は 44（押せるので 44 以上）");
        ok(Tokens.Dims.pill == 28 && Tokens.Dims.dot == 8, "ピル 28・点 8");
        ok(Tokens.Dims.listRowMin == 64 && Tokens.Dims.badge == 36 && Tokens.Dims.setRowMin == 56, "一覧 64・バッジ 36・設定の行 56");
        ok(Tokens.Dims.primary == 56 && Tokens.Dims.primaryTall == 64 && Tokens.Dims.secondary == 48, "主 56・主（大）64・副 48");
        ok(Tokens.Dims.quiet >= 44 && Tokens.Dims.toastH >= 44 && Tokens.Dims.gapBig == 16, "控えめ 44 以上・通知 44 以上・大きな間 16");

        ok(BandLook.Level.values().length == 6, "強さは 6 つ");
        ok(!BandLook.strong(Level.CALM) && !BandLook.strong(Level.MUTED), "静かな 2 つは塗らない");
        for (Level l : new Level[]{Level.RING, Level.TALK, Level.WARN, Level.BAD}) ok(BandLook.strong(l), l + " は強い");

        List<Tokens.Theme> themes = new ArrayList<>(Arrays.asList(Tokens.UD, Tokens.UD_BOLD, Tokens.MATERIAL));   // NOW は試験の対象外（TokensTest と同じ）
        List<String> fell = new ArrayList<>();
        List<String> faint = new ArrayList<>();
        int combos = 0;
        for (Tokens.Theme t : themes) {
            for (Tokens.Colors c : new Tokens.Colors[]{t.light, t.dark}) {
                String mode = c == t.light ? "明" : "暗";
                for (Level l : Level.values()) {
                    String w = t.name + "・" + mode + "・" + l + ": ";
                    BandLook.Look k = BandLook.pick(l, c);
                    combos++;
                    if (!BandLook.strong(l)) {
                        ok(!k.filled && !k.outlined && k.dot, w + "静かな強さは塗りも枠も無く点と字だけ");
                        atLeast(4.5, k.text, c.pad, w + "字と地（点も同じ色）");
                        continue;
                    }
                    int fill = fillOf(l, c);
                    boolean whiteReaches = Tokens.contrast(Tokens.ON_STATUS, fill) >= 4.5;
                    ok(k.filled == whiteReaches && k.outlined == !whiteReaches, w + "塗りか枠かは白とのコントラスト 4.5 で決まる");
                    ok(!k.dot, w + "強い強さに点は付けない");
                    if (k.filled) {
                        ok(k.text == Tokens.ON_STATUS && k.fill == fill, w + "塗りの上は白（ON_STATUS）");
                        atLeast(4.5, k.text, k.fill, w + "字と塗り");
                        double fp = Tokens.contrast(k.fill, c.pad);
                        if (fp < 3.0) faint.add(String.format("%s%s %.2f", t.name + "・" + mode + "・", l, fp));
                    } else {
                        atLeast(4.5, k.text, c.pad, w + "枠の形の字と地（pad）");
                        atLeast(3.0, k.stroke, c.pad, w + "枠と地（pad）");
                        ok(k.stroke == c.controlLine, w + "枠は controlLine");
                        fell.add(t.name + "・" + mode + "・" + l + " 白/塗り " + String.format("%.2f", Tokens.contrast(Tokens.ON_STATUS, fill))
                                + " → 字 " + hex(k.text) + " 枠 " + hex(k.stroke));
                    }
                }
            }
        }
        ok(combos == 36, "3 テーマ × 明暗 × 6 つの強さ = 36 組");

        // 字の役の色の選び方（計画 7.2）: CALM/TALK＝goodText・BAD＝badText・RING＝accentText・WARN＝warn（pad に届かなければ fg）
        Tokens.Colors ud = Tokens.UD.dark;
        ok(BandLook.pick(Level.CALM, ud).text == ud.goodText, "CALM の字は goodText");
        ok(BandLook.pick(Level.MUTED, ud).text == ud.muted, "MUTED の字は muted");
        ok(BandLook.pick(Level.WARN, ud).outlined && BandLook.pick(Level.WARN, ud).text == ud.warn, "暗い UD の注意は枠・字は warn");
        ok(BandLook.pick(Level.RING, Tokens.MATERIAL.dark).outlined && BandLook.pick(Level.RING, Tokens.MATERIAL.dark).text == Tokens.MATERIAL.dark.accentText,
                "暗い Material の着信は枠・字は accentText");
        // warn が pad に 4.5 届かない色なら fg に落とす（作り物の色で確かめる・試験だけ）
        Tokens.Colors fake = new Tokens.Colors(0xFFF3EFE7, 0xFFFBF8F2, 0xFFD8D0C0, 0xFF222226, 0xFF5C574D, 0xFFB4472F, 0xFFA8402A, 0xFFFFFFFF,
                0xFF2D7A35, 0xFF9E1F2A, 0xFFB0A090, 0xFFEAE4D8, 0xFFE6DCCB, 0xFF9E1F2A, 0xFF1B6026, 0xFFC0392B, 0xFF2F6DB5);
        BandLook.Look fw = BandLook.pick(Level.WARN, fake);
        ok(fw.outlined && fw.text == fake.fg && Tokens.contrast(fw.text, fake.pad) >= 4.5, "warn が pad に届かなければ fg");

        // 読み上げの名前
        ok("状態: 待ち受け中、事務所の親機と接続中".equals(BandLook.describe(BandLook.SPEAK_PREFIX, "待ち受け中", "事務所の親機と接続中")), "読み上げ");
        ok("状態: 受信オフ".equals(BandLook.describe(BandLook.SPEAK_PREFIX, "受信オフ", "")), "一言が無ければピルだけ");
        ok(!BandLook.describe(BandLook.SPEAK_PREFIX, "親機と未連携", "設定から追加").contains("›"), "› は読み上げに入れない");

        // Web の写し（kit.css）が UD の判定と同じ形か
        if (args.length > 0) {
            String css = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
            ok(css.contains(".kit-band"), "kit.css に .kit-band がある");
            for (String lv : new String[]{"calm", "muted", "ring", "talk", "warn", "bad"})
                ok(css.contains("data-level=\"" + lv + "\""), "kit.css に data-level=" + lv);
            ok(css.contains("--band-good-text:var(--good-text," + hex(Tokens.UD.light.goodText) + ")"), "CSS の明るい画面の goodText が UD と同じ");
            ok(css.contains("--band-good-text:" + hex(Tokens.UD.dark.goodText)), "CSS の暗い画面の goodText が UD と同じ");
            ok(css.contains("--band-on:" + hex(Tokens.ON_STATUS)), "CSS の塗りの上の字が ON_STATUS と同じ");
            // UD で枠に落ちるのは暗い画面の注意だけ（CSS はそれを固定で持つ）
            List<String> udFell = new ArrayList<>();
            for (Tokens.Colors c : new Tokens.Colors[]{Tokens.UD.light, Tokens.UD.dark})
                for (Level l : Level.values()) if (BandLook.pick(l, c).outlined) udFell.add((c == Tokens.UD.light ? "明" : "暗") + l);
            ok(udFell.equals(Arrays.asList("暗WARN")), "UD で枠に落ちるのは暗い画面の注意だけ（CSS の固定と同じ）: " + udFell);
            ok(css.contains("--band-warn-bg:transparent"), "CSS の暗い画面の注意は枠の形");
        }

        System.out.println("StatusBandTest ok（" + n + "）");
        System.out.println("白が届かず枠に落ちた組（" + fell.size() + "）:");
        for (String s : fell) System.out.println("  " + s);
        System.out.println("塗りと pad が 3.0 未満の組（塗りの形・字は白で 4.5 以上＝試験の対象外・参考）:");
        for (String s : faint) System.out.println("  " + s);
    }

    static int fillOf(Level l, Tokens.Colors c) {
        switch (l) {
            case RING:
                return c.accent;
            case TALK:
                return c.good;
            case WARN:
                return c.warn;
            default:
                return c.bad;
        }
    }
}
