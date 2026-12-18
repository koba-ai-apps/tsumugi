package io.github.kobaaiapps.tsumugi.core;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 線の上の枠（PROTOCOL.md）: [種別 1 バイト][長さ 2 バイト・大きい方が先][中身]。TLS の1本の中に制御と音を流す。
 *   'J' ＝ 制御（入れ子の無い JSON・UTF-8・4096 バイトまで）
 *   'A' ＝ 音（μ-law・16kHz・モノラル・1枠 20ms＝320 バイトが基本・1920 バイトまで）
 * 知らない種別・長すぎる枠は IOException＝線を切る。
 */
public final class Wire {
    private Wire() { }

    public static final byte JSON = 'J';
    public static final byte AUDIO = 'A';
    public static final int MAX_JSON = Json.MAX;
    public static final int MAX_AUDIO = 1920;
    public static final int VERSION = 1;
    /**
     * 出来る事の印（PROTOCOL-dial.md）: 名乗りの hello（回線）・ok（受け手）に "cap" で付ける。cb＝折り返しを扱える（0.4a）・
     * out＝受け手からいつでもかける（0.4b・回線の宛先 me を交わす・受け手が呼ぶ発信の線）／
     * back＝話している間に切れた線の繋ぎ直しを扱える（0.5.4・LINE の取り次ぎ・PROTOCOL.md の「繋ぎ直し」）／
     * via＝繋ぎ方（直・中継ごし）を頼める・ok で繋ぎ方を言う（0.5.9・受け手の Android・PROTOCOL-relay.md の「直に繋ぐ」）。
     */
    public static final String CAPS = "cb out back via";

    /** 名乗りの cap（空白で区切った言葉の並び・知らない言葉は読み飛ばす）に word があるか。 */
    public static boolean hasCap(Map<String, Object> m, String word) {
        for (String w : Json.str(m, "cap").split(" ")) if (w.equals(word)) return true;
        return false;
    }

    public static final class Frame {
        public final byte type;
        public final byte[] body;

        Frame(byte type, byte[] body) {
            this.type = type;
            this.body = body;
        }

        public Map<String, Object> json() throws IOException {
            try {
                return Json.read(new String(body, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage());
            }
        }
    }

    public static byte[] pack(byte type, byte[] body) throws IOException {
        int max = type == JSON ? MAX_JSON : type == AUDIO ? MAX_AUDIO : -1;
        if (max < 0 || body.length > max) throw new IOException("送れない枠（種別 " + type + "・" + body.length + " バイト）");
        byte[] f = new byte[3 + body.length];
        f[0] = type;
        f[1] = (byte) (body.length >> 8);
        f[2] = (byte) body.length;
        System.arraycopy(body, 0, f, 3, body.length);
        return f;
    }

    public static void write(OutputStream out, byte type, byte[] body) throws IOException {
        out.write(pack(type, body));   // 1回の write で出す（枠が割れて混ざらない・書く側は呼ぶ所で鍵を取る）
        out.flush();
    }

    public static void writeJson(OutputStream out, Map<String, Object> m) throws IOException {
        write(out, JSON, Json.write(m).getBytes(StandardCharsets.UTF_8));
    }

    /** 1枠読む。線が閉じていれば EOFException。 */
    public static Frame read(InputStream in) throws IOException {
        DataInputStream d = in instanceof DataInputStream ? (DataInputStream) in : new DataInputStream(in);
        int t = d.read();
        if (t < 0) throw new EOFException("線が閉じた");
        int len = d.readUnsignedShort();
        int max = t == JSON ? MAX_JSON : t == AUDIO ? MAX_AUDIO : -1;
        if (max < 0 || len > max) throw new IOException("読めない枠（種別 " + t + "・" + len + " バイト）");
        byte[] b = new byte[len];
        d.readFully(b);
        return new Frame((byte) t, b);
    }
}
