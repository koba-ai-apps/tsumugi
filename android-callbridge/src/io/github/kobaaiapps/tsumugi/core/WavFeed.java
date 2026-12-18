package io.github.kobaaiapps.tsumugi.core;

/**
 * 試しの音（WAV）を通話の音へ流す部品（試しの入口からだけ使う・Android に頼らない）。
 * 16kHz・16bit・モノラルの PCM の WAV だけ読む（線の上と同じ速さ＝間引き・変換をしない）。
 * 終わった後は無音（put）か何も足さない（mix）。
 */
public final class WavFeed {
    private final short[] pcm;
    private int pos;

    private WavFeed(short[] pcm) {
        this.pcm = pcm;
    }

    /** 試しの入口から読む WAV の大きさの上限（16kHz・16bit・モノラルで約 5 分）。 */
    public static final long MAX_BYTES = 10L << 20;

    /** 道の WAV を読む。上限（MAX_BYTES）より大きければ読まずに IllegalArgumentException（監査 2026-11-23 #5）。 */
    public static WavFeed read(java.io.File f) throws java.io.IOException {
        if (f.length() > MAX_BYTES) throw new IllegalArgumentException("WAV が大きすぎる（" + (MAX_BYTES >> 20) + "MB まで）");
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            // 確かめた後に伸びた物も上限で止める（readNBytes は Android 13 から＝Android 11 でも動くよう手で読む）
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream((int) Math.min(f.length(), MAX_BYTES));
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (o.size() + n > MAX_BYTES) throw new IllegalArgumentException("WAV が大きすぎる（" + (MAX_BYTES >> 20) + "MB まで）");
                o.write(buf, 0, n);
            }
            return parse(o.toByteArray());
        }
    }

    /** WAV のバイト列から作る。形が違えば IllegalArgumentException（理由つき）。 */
    public static WavFeed parse(byte[] b) {
        if (b.length < 12 || !tag(b, 0, "RIFF") || !tag(b, 8, "WAVE")) throw new IllegalArgumentException("WAV でない");
        long p = 12;
        int fmt = -1, data = -1, dataLen = 0;
        while (p + 8 <= b.length) {
            int at = (int) p;
            long len = le32(b, at + 4) & 0xFFFFFFFFL;
            if (tag(b, at, "data")) {
                data = at + 8;
                dataLen = (int) Math.min(len, b.length - data);   // 長さが大きすぎる（パイプで書いた WAV）なら残り全部
                break;
            }
            if (tag(b, at, "fmt ")) fmt = at + 8;
            p += 8 + len + (len & 1);
        }
        if (fmt < 0 || fmt + 16 > b.length || data < 0) throw new IllegalArgumentException("fmt か data が無い");
        int kind = le16(b, fmt), ch = le16(b, fmt + 2), rate = le32(b, fmt + 4), bits = le16(b, fmt + 14);
        if (kind != 1 || ch != 1 || rate != Pcm.RATE || bits != 16)
            throw new IllegalArgumentException("16kHz・16bit・モノラルの PCM だけ（今は 形" + kind + "・" + ch + "ch・" + rate + "Hz・" + bits + "bit）");
        short[] s = new short[dataLen / 2];
        for (int i = 0; i < s.length; i++) s[i] = (short) le16(b, data + 2 * i);
        return new WavFeed(s);
    }

    /** buf の頭 n 個を WAV の続きで置き換える（終わった後は無音）。 */
    public synchronized void put(short[] buf, int n) {
        for (int i = 0; i < n; i++) buf[i] = pos < pcm.length ? pcm[pos++] : 0;
    }

    /** buf の頭 n 個へ WAV の続きを足す（はみ出しは切る・終わった後は何も足さない）。 */
    public synchronized void mix(short[] buf, int n) {
        for (int i = 0; i < n && pos < pcm.length; i++) buf[i] = Pcm.clip(buf[i] + pcm[pos++]);
    }

    public synchronized boolean done() {
        return pos >= pcm.length;
    }

    public double seconds() {
        return pcm.length / (double) Pcm.RATE;
    }

    private static boolean tag(byte[] b, int at, String t) {
        if (at + 4 > b.length) return false;
        for (int i = 0; i < 4; i++) if (b[at + i] != t.charAt(i)) return false;
        return true;
    }

    private static int le16(byte[] b, int at) {
        return (short) ((b[at] & 0xFF) | (b[at + 1] << 8));
    }

    private static int le32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }
}
