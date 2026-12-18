package io.github.kobaaiapps.tsumugi.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * 連携の合言葉（受け手の「足す」の画面が QR を出している間だけ・5 分・1 回きり・128bit）。Android に頼らない。
 * 画面が QR を出す時に open、閉じる時に close。名乗りの pair は take で確かめる（合えば使い切る）。全部 synchronized。
 */
public final class PairCode {
    public static final long LIFE_MS = 5 * 60 * 1000L;

    private String code;
    private long until;

    /** 新しい合言葉（32 桁）を作って返す（前の物は使えなくなる）。 */
    public synchronized String open(long now) {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        code = Link.hex(b);
        until = now + LIFE_MS;
        return code;
    }

    public synchronized void close() {
        code = null;
    }

    public synchronized boolean live(long now) {
        return code != null && now < until;
    }

    /** 合っていて期限の内なら使い切って true（比べ方は一定の時間）。 */
    public synchronized boolean take(String c, long now) {
        if (c == null) return false;
        String want = code != null ? code : "00000000000000000000000000000000";
        boolean same = MessageDigest.isEqual(want.getBytes(StandardCharsets.UTF_8), c.getBytes(StandardCharsets.UTF_8));
        if (!same || code == null || now >= until) return false;
        code = null;
        return true;
    }
}
