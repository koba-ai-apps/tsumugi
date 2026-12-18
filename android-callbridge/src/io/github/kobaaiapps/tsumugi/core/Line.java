package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 受け手が覚える、組み合わせた回線の1つ（PC の受け手の devices.json の1行と同じ役）。Android に頼らない。
 * 札そのものは持たない（SHA-256 だけ）。ring＝この回線の着信で鳴らす（false＝鳴らさない＝名乗りに no off）。
 */
public final class Line {
    public final String dev;    // 受け手が付けた回線の id（16 桁）
    public final String sha;    // 札の SHA-256（小文字の 16 進 64 桁）
    public final String name;   // 回線の名前（連携の時に回線が名乗った名前）
    public final boolean ring;
    /**
     * 0.4b（受け手からいつでもかける）: 回線が名乗った自分の待ちの宛先（回線の証明書の指紋・64 桁）と、この受け手からの発信を回線が許しているか。
     * 回線が線の中の me で伝える（PROTOCOL-dial.md「段B」）。知らなければ ""・false＝「かける」を出さない。
     */
    public final String fp;
    public final boolean out;
    /**
     * 0.5.9 ②（設計メモ（非公開） の 2）: この回線から直に繋いでもらう（受け手が自分の口 18783 で待つ・中継を使わない）。繋ぎ方の正は受け手（名乗りの ok で回線へ言う）。
     * unsure＝確かめ前（直にした後・自分の住所が替わった後、この回線から直の線で札の通った名乗りがまだ来ていない）＝その間は中継にも繋いでおく。
     */
    public final boolean direct, unsure;

    static final Pattern DEV = Pattern.compile("[0-9a-f]{16}");
    static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");

    public Line(String dev, String sha, String name, boolean ring) {
        this(dev, sha, name, ring, "", false);
    }

    public Line(String dev, String sha, String name, boolean ring, String fp, boolean out) {
        this(dev, sha, name, ring, fp, out, false, false);
    }

    public Line(String dev, String sha, String name, boolean ring, String fp, boolean out, boolean direct, boolean unsure) {
        this.dev = dev;
        this.sha = sha;
        this.name = name;
        this.ring = ring;
        this.fp = fp != null && HEX64.matcher(fp).matches() ? fp : "";
        this.out = out && !this.fp.isEmpty();
        this.direct = direct;
        this.unsure = direct && unsure;
    }

    public Line withRing(boolean on) {
        return new Line(dev, sha, name, on, fp, out, direct, unsure);
    }

    /** me で伝えられた宛先と許し（out が false なら宛先は忘れる＝「かける」を出さない）。 */
    public Line withMe(String fp, boolean out) {
        return out ? new Line(dev, sha, name, ring, fp, true, direct, unsure) : new Line(dev, sha, name, ring, "", false, direct, unsure);
    }

    /** 0.5.9: 繋ぎ方を替える（直にした時は確かめ前から）。 */
    public Line withDirect(boolean on) {
        return new Line(dev, sha, name, ring, fp, out, on, on && (!direct || unsure));
    }

    /** 0.5.9: 確かめ前／確かめ済み（直の回線だけ）。 */
    public Line withUnsure(boolean on) {
        return new Line(dev, sha, name, ring, fp, out, direct, on);
    }

    /** この回線へ受け手からかけられる（宛先を知っていて、回線が許している）。 */
    public boolean canDial() {
        return out && !fp.isEmpty();
    }

    /** 画面に出す名前の形にする（clean で 32 字まで・空なら「回線」）。 */
    public static String cleanName(String s) {
        String t = clean(s, 32);
        return t.isEmpty() ? "回線" : t;   // 印（覚える回線の名前＝控えに書く・言語で替えない）
    }

    /**
     * 画面・記録に出す字だけを残す（PC の受け手の clean_name と同じ形＝表示できる字と普通の空白だけ）。
     * 除く字: 制御・書式（文字の向きを変える U+202A〜202E・2066〜2069 を含む）・私用・未定義・片割れのサロゲート・空白以外の区切り。
     * 前後の空白を除き、n 字（コードポイント）までに切る。null は ""。
     */
    public static String clean(String s, int n) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == ' ' || printable(cp)) b.appendCodePoint(cp);
        }
        String t = b.toString().trim();
        if (t.codePointCount(0, t.length()) > n) t = t.substring(0, t.offsetByCodePoints(0, n)).trim();
        return t;
    }

    private static boolean printable(int cp) {
        switch (Character.getType(cp)) {
            case Character.CONTROL:
            case Character.FORMAT:
            case Character.PRIVATE_USE:
            case Character.SURROGATE:
            case Character.UNASSIGNED:
            case Character.LINE_SEPARATOR:
            case Character.PARAGRAPH_SEPARATOR:
            case Character.SPACE_SEPARATOR:
                return false;
            default:
                return true;
        }
    }

    /** 覚える形（1行の JSON）。 */
    public String save() {
        Map<String, Object> m = Json.obj("d", dev, "s", sha, "n", name, "on", ring);
        if (canDial()) {   // 0.4b の宛先は知っている時だけ書く（0.4a までの行の字は変えない）
            m.put("f", fp);
            m.put("o", true);
        }
        if (direct) {   // 0.5.9: 直の回線だけ書く（中継ごしの行の字は 0.5.8 と同じ）
            m.put("dx", true);
            if (unsure) m.put("du", true);
        }
        return Json.write(m);
    }

    public static Line load(String text) {
        try {
            Map<String, Object> m = Json.read(text);
            String d = Json.str(m, "d"), s = Json.str(m, "s");
            if (!DEV.matcher(d).matches() || !HEX64.matcher(s).matches()) return null;
            return new Line(d, s, cleanName(Json.str(m, "n")), !Boolean.FALSE.equals(m.get("on")), Json.str(m, "f"), Boolean.TRUE.equals(m.get("o")),
                    Boolean.TRUE.equals(m.get("dx")), Boolean.TRUE.equals(m.get("du")));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static List<Line> loadAll(String lines) {
        List<Line> out = new ArrayList<>();
        if (lines == null) return out;
        for (String l : lines.split("\n")) {
            Line p = l.isEmpty() ? null : load(l);
            if (p != null) out.add(p);
        }
        return out;
    }

    public static String saveAll(List<Line> all) {
        StringBuilder b = new StringBuilder();
        for (Line l : all) b.append(l.save()).append('\n');
        return b.toString();
    }
}
