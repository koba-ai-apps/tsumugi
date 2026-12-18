package io.github.kobaaiapps.tsumugi.core;

/**
 * 受け手の着信画面（RingActivity）の「判断」だけを Android から切り離した物（JVM の試験 CoreTest で見る・0.5.19 の査読で切り出し）。
 *   終わりの文を閉じるまでの時間: 長い案内（15 文字以上）は読み切れるよう 6 秒・短い文は 2.5 秒。
 *   ［折り返す］の2回押し: 折り返し待ちの画面が出てから 0.8 秒は押しを数えない（遷移直後の誤タップ）・1回目で構え・時間の内の2回目で発信・早すぎる2回目は数えず構えたまま。
 * 時刻は呼ぶ側が渡す（Android では SystemClock.elapsedRealtime）。Android に依らないので core に置く。
 */
public final class RingTap {
    public static final long CLOSE_MS = 2500, CLOSE_LONG_MS = 6000, GUARD_MS = 800;
    /** この文字数を超える終わりの文は長い案内として長く出す（f7video・f7cut・f7ring 等）。 */
    public static final int LONG_END_CHARS = 14;

    /** tap の答え。 */
    public static final int IGNORED = 0, ARMED = 1, EARLY = 2, FIRE = 3;

    private final long window, minGap;
    private long backSince = -1, armedAt = -1;

    /** @param windowMs 構えが続く時間（Kit.TWO_PRESS_MS）・@param minGapMs これより早い2回目は数えない（Kit.TWO_PRESS_MIN_MS） */
    public RingTap(long windowMs, long minGapMs) {
        window = windowMs;
        minGap = minGapMs;
    }

    /** 終わりの文を出してから閉じるまでの ms。 */
    public static long closeMs(String end) {
        return end != null && end.length() > LONG_END_CHARS ? CLOSE_LONG_MS : CLOSE_MS;
    }

    /** 画面を描く度に呼ぶ: 折り返し待ちの間 true。最初に true になった時刻から GUARD_MS を数える・false に戻ったら構えも消す。 */
    public void setBack(boolean back, long now) {
        if (back) {
            if (backSince < 0) backSince = now;
        } else {
            reset();
        }
    }

    /** 別の通話の画面へ替わった時・折り返し待ちを離れた時。 */
    public void reset() {
        backSince = -1;
        armedAt = -1;
    }

    /** 構え中か（釦の字を「もう一度押すと発信」にする間）。 */
    public boolean armed(long now) {
        return armedAt >= 0 && now >= armedAt && now - armedAt < window;
    }

    /** ［折り返す］を押した。FIRE の時だけ発信する。ARMED の時だけ「構えが解ける時」の描き直しを予約する（EARLY では予約し直さない）。 */
    public int tap(long now) {
        if (backSince < 0 || now - backSince < GUARD_MS) return IGNORED;
        if (armed(now)) {
            if (now - armedAt < minGap) return EARLY;
            armedAt = -1;
            return FIRE;
        }
        armedAt = now;
        return ARMED;
    }
}
