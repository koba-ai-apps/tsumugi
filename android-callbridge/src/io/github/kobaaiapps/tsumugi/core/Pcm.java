package io.github.kobaaiapps.tsumugi.core;

/**
 * 音の小さな部品（Android に頼らない）。線の上は 16kHz・モノラル・μ-law（G.711 の符号を 16kHz で使う＝1 秒 16KB）。
 *   ulaw / unulaw … 16bit ⇔ μ-law
 *   Down3 … 48kHz → 16kHz（VOICE_CALL を 48kHz で開いた時に録音の 16kHz へ間引く）
 *   Mixer … 相手の声（取り出し）と送り込んだ声を足して1本にする（録音用・相手の声の時計で進む）
 */
public final class Pcm {
    private Pcm() { }

    public static final int RATE = 16000;
    /** 1枠＝20ms。 */
    public static final int FRAME = RATE / 50;

    private static final int BIAS = 0x84, CLIP = 32635;
    private static final short[] UN = new short[256];

    static {
        for (int i = 0; i < 256; i++) {
            int u = ~i & 0xFF;
            int t = (((u & 0x0F) << 3) + BIAS) << ((u & 0x70) >> 4);
            UN[i] = (short) ((u & 0x80) != 0 ? BIAS - t : t - BIAS);
        }
    }

    public static byte ulaw1(short pcm) {
        int s = pcm;
        int sign = 0;
        if (s < 0) { s = -s; sign = 0x80; }
        if (s > CLIP) s = CLIP;
        s += BIAS;
        int exp = 7;
        for (int mask = 0x4000; (s & mask) == 0 && exp > 0; mask >>= 1) exp--;
        int man = (s >> (exp + 3)) & 0x0F;
        return (byte) ~(sign | (exp << 4) | man);
    }

    public static byte[] ulaw(short[] pcm, int n) {
        byte[] o = new byte[n];
        for (int i = 0; i < n; i++) o[i] = ulaw1(pcm[i]);
        return o;
    }

    public static short[] unulaw(byte[] u) {
        short[] o = new short[u.length];
        for (int i = 0; i < u.length; i++) o[i] = UN[u[i] & 0xFF];
        return o;
    }

    public static short clip(int v) {
        return (short) (v > 32767 ? 32767 : v < -32768 ? -32768 : v);
    }

    /** 一番大きな振れ（無音かどうかを記録に書く）。 */
    public static int peak(short[] b, int n) {
        int p = 0;
        for (int i = 0; i < n; i++) {
            int a = Math.abs((int) b[i]);
            if (a > p) p = a;
        }
        return p;
    }

    /** 48kHz → 16kHz。窓を掛けた sinc（45 本・6.5kHz あたりで切る）で低い方だけ通してから 3 つに 1 つ取る。続けて呼べる。 */
    public static final class Down3 {
        private static final int TAPS = 45;
        private static final double[] H = new double[TAPS];

        static {
            double sum = 0;
            for (int i = 0; i < TAPS; i++) {
                double x = i - (TAPS - 1) / 2.0;
                double sinc = x == 0 ? 1 : Math.sin(Math.PI * x / 3.7) / (Math.PI * x / 3.7);
                double win = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (TAPS - 1));
                H[i] = sinc * win;
                sum += H[i];
            }
            for (int i = 0; i < TAPS; i++) H[i] /= sum;
        }

        private final short[] hist = new short[TAPS];
        private int phase;

        public short[] feed(short[] in, int n) {
            short[] out = new short[(n + phase) / 3];
            int o = 0;
            for (int i = 0; i < n; i++) {
                System.arraycopy(hist, 1, hist, 0, TAPS - 1);
                hist[TAPS - 1] = in[i];
                if (++phase == 3) {
                    phase = 0;
                    double acc = 0;
                    for (int k = 0; k < TAPS; k++) acc += hist[k] * H[k];
                    out[o++] = clip((int) Math.round(acc));
                }
            }
            return out;
        }
    }

    /**
     * 16kHz → 48kHz（Down3 と対・ほかのアプリの通話へ流し込む時＝設計メモ（非公開） の 5）。標本の間に 0 を2つ挟み、Down3 と同じ形の低い方だけ通す
     * 濾しで滑らかにする（大きさは3倍して戻す）。続けて呼べる。
     */
    public static final class Up3 {
        private static final int TAPS = 45;
        private static final double[] H = new double[TAPS];

        static {
            double sum = 0;
            for (int i = 0; i < TAPS; i++) {
                double x = i - (TAPS - 1) / 2.0;
                double sinc = x == 0 ? 1 : Math.sin(Math.PI * x / 3.7) / (Math.PI * x / 3.7);
                double win = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (TAPS - 1));
                H[i] = sinc * win;
                sum += H[i];
            }
            for (int i = 0; i < TAPS; i++) H[i] = H[i] / sum * 3;
        }

        private final short[] hist = new short[TAPS];

        public short[] feed(short[] in, int n) {
            short[] out = new short[n * 3];
            int o = 0;
            for (int i = 0; i < n; i++) {
                for (int z = 0; z < 3; z++) {
                    System.arraycopy(hist, 1, hist, 0, TAPS - 1);
                    hist[TAPS - 1] = z == 0 ? in[i] : 0;
                    double acc = 0;
                    for (int k = 0; k < TAPS; k++) if (hist[k] != 0) acc += hist[k] * H[k];
                    out[o++] = clip((int) Math.round(acc));
                }
            }
            return out;
        }
    }

    /** 1ch → 2ch（同じ値を左右に）。 */
    public static short[] stereo(short[] mono, int n) {
        short[] s = new short[n * 2];
        for (int i = 0; i < n; i++) {
            s[2 * i] = mono[i];
            s[2 * i + 1] = mono[i];
        }
        return s;
    }

    /** 2ch の片側（ch＝0 左・1 右）を取り出す。n＝16bit の数（2ch の枠の2倍）。 */
    public static short[] side(short[] st, int n, int ch) {
        short[] m = new short[n / 2];
        for (int i = 0; i < m.length; i++) m[i] = st[2 * i + ch];
        return m;
    }

    /** 2つの声を足す（割れる所は天井で止める）。長さは短い方。 */
    public static short[] add(short[] a, short[] b) {
        short[] m = new short[Math.min(a.length, b.length)];
        for (int i = 0; i < m.length; i++) m[i] = clip(a[i] + b[i]);
        return m;
    }

    /** 2ch → 1ch（左右の平均）。n＝16bit の数（2ch の枠の2倍）。 */
    public static short[] mono(short[] st, int n) {
        short[] m = new short[n / 2];
        for (int i = 0; i < m.length; i++) m[i] = (short) ((st[2 * i] + st[2 * i + 1]) / 2);
        return m;
    }

    /**
     * 0.5.10: 小さい録音の声を持ち上げる（録音だけの道の VOICE_CALL と、回線の電話で話す LINE のマイク。PC と話した時の重ね録りには使わない）。
     * 2026-11-26 回線の電話の録音だけ（VOICE_CALL）が録音アプリより約 18dB 小さかった（mean -43.7 dB・録音アプリ -26 dB）。
     *   - 声らしい枠（RMS が FLOOR より上で、雑音の床＝直前 1.5 秒の枠の RMS の一番小さい値の 2 倍より上）だけを見て、
     *     RMS が TARGET に届くよう倍率をゆっくり上げる（毎秒 6dB まで）。大きすぎる時は毎秒 20dB で下げる。
     *     声の無い間は倍率を替えない（息継ぎ・無音の雑音・一定のブーンという音を持ち上げに行かない＝床がその音の大きさになる）。
     *     限り: 大きさが揺れる雑音（風・車の音）しか無い通話は声と見分けられず、最大 max 倍まで上がりうる。
     *   - 倍率は 1〜max（小さくはしない・0 は 0 のまま＝無音の判定は変わらない）。元から大きい録音はほぼそのまま（小さめの音節に引かれて少し上がる）。
     *   - 割れない上限: 枠の一番大きな振れ×倍率が CEIL を越えないよう、その枠だけ頭から倍率を抑える（元が CEIL を越える振れは元のまま）。
     *     抑えた倍率は次の枠へ持ち越さず、1 枠 3dB までで戻す（一瞬のカチッという音で数秒小さくならない・枠ごとに大きく上下しない）。
     *     CEIL は Opus に変えた時の振れの増えを見込んで -2 dBFS。
     *     限り2: 途切れ（全部 0 の枠）の後 1.5 秒は床が下がり、一定の雑音（-55 dBFS より大きい物）も声と見て上がりうる（声が来れば声に合わせて戻る）。
     * 枠（20ms 前後）ごとに続けて呼ぶ（1本の録音に1つ・apply は1本の糸から。gain()・top() はほかの糸から記録用に読んでよい）。
     */
    public static final class Level {
        /** 声の RMS の目当て（-22 dBFS・録音アプリが2つの口を混ぜる時〈LINE 等の VoIP の通話〉の揃え TARGET_RMS と同じ）。 */
        public static final int TARGET = 2500;
        /** 割れない上限（-2 dBFS）。 */
        public static final int CEIL = 26000;
        /** これより静かな枠は声と見ない（-55 dBFS）。 */
        static final int FLOOR = 60;
        /** 雑音の床を見る枠の数（20ms の枠で 1.5 秒）。 */
        static final int WIN = 75;
        private static final double UP = Math.pow(10, 6.0 / 20 / 50), DOWN = Math.pow(10, -20.0 / 20 / 50), BACK = Math.pow(10, 3.0 / 20);

        private final double max;
        private final double[] hist = new double[WIN];
        private int filled, pos;
        private double gain = 1;
        private volatile double last = 1, top = 1;

        /** max＝倍率の上限（1 以上）。 */
        public Level(double max) {
            this.max = Math.max(1, max);
        }

        /** n 個を持ち上げた写しを返す（in は替えない）。 */
        public short[] apply(short[] in, int n) {
            if (n <= 0) return new short[0];
            short[] out = new short[n];
            long ss = 0;
            int pk = 0;
            for (int i = 0; i < n; i++) {
                int v = in[i];
                ss += (long) v * v;
                int a = Math.abs(v);
                if (a > pk) pk = a;
            }
            double rms = Math.sqrt(ss / (double) n);
            // 雑音の床＝直前 WIN 枠の RMS の一番小さい値（最初の枠は床が分からない＝声と見ない）
            boolean voice = false;
            if (filled > 0) {
                double floor = Double.MAX_VALUE;
                for (int i = 0; i < filled; i++) floor = Math.min(floor, hist[i]);
                floor = Math.max(floor, FLOOR / 2.0);
                voice = rms > FLOOR && rms > floor * 2;
            }
            // 全部 0 の枠（息継ぎが無音・途切れ）も床に数える（数えないと、息継ぎが無音の話し声で床が声そのものになり声と見なくなる・監査2巡目に試して戻した）
            hist[pos] = rms;
            pos = (pos + 1) % WIN;
            if (filled < WIN) filled++;
            if (voice) {
                double want = Math.min(max, Math.max(1, TARGET / rms));
                gain = want > gain ? Math.min(want, gain * UP) : Math.max(want, gain * DOWN);
            }
            double lim = pk > 0 ? Math.max(1, (double) CEIL / pk) : max;
            // 上限はこの枠だけ（gain には残さない）。抑えた後に戻すのは 1 枠 3dB まで（約 0.1 秒で戻る＝枠ごとに大きく上下しない・監査2巡目）
            double from = Math.min(last, lim), to = Math.min(Math.min(gain, lim), last * BACK);
            for (int i = 0; i < n; i++) {
                double g = from + (to - from) * (i + 1) / n;
                out[i] = clip((int) Math.round(in[i] * g));
            }
            last = to;
            if (to > top) top = to;
            return out;
        }

        /** 今の倍率（最後の枠で使った物）。 */
        public double gain() {
            return last;
        }

        /** この録音で使った一番大きな倍率（記録用）。 */
        public double top() {
            return top;
        }
    }

    /**
     * 録音用の重ね合わせ。進むのは相手の声（down）が来た時だけ＝録音の長さは相手の声の時計と同じ。
     * 送り込んだ声（up）は溜めておき、来た down と同じ数だけ取り出して足す。足りなければ無音・溜まりすぎ（0.5 秒）は古い方を捨てる。
     */
    public static final class Mixer {
        private static final int MAX_UP = RATE / 2;
        private final short[] up = new short[MAX_UP];
        private int head, size;

        public synchronized void up(short[] s, int n) {
            for (int i = 0; i < n; i++) {
                if (size == MAX_UP) { head = (head + 1) % MAX_UP; size--; }
                up[(head + size) % MAX_UP] = s[i];
                size++;
            }
        }

        public synchronized short[] down(short[] s, int n) {
            short[] o = new short[n];
            for (int i = 0; i < n; i++) {
                int v = s[i];
                if (size > 0) { v += up[head]; head = (head + 1) % MAX_UP; size--; }
                o[i] = clip(v);
            }
            return o;
        }
    }
}
