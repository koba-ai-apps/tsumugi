package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;

import java.io.File;

import io.github.kobaaiapps.tsumugi.core.Pcm;
import io.github.kobaaiapps.tsumugi.core.RecName;

/**
 * 通話の音の出し入れと録音（shell の立場）。回線の電話の実通話で確かめた形（probe/CallInject.java・README「分かった事」）:
 *   送り込み（PC の声 → 相手）: Direct の道＝USAGE_VOICE_COMMUNICATION の AudioTrack を TYPE_TELEPHONY の出口へ。
 *   取り出し（相手の声 → PC）: 公式の通話の取り出し（VOICE_DOWNLINK の取り込み＋通話の振り替え PSTN・16kHz）。送り込んだ音は混ざらない。
 *   録音:
 *     MIX（既定）  … 取り出した相手の声と送り込んだ声を自前で足す（もう1本開かない＝取り合わない）。
 *     VOICE_CALL   … 音源 VOICE_CALL(4)・48kHz を別に開いて両側を録る（試し。取り出しと同時に開けるかは実通話で確かめる）。
 *     PC が居ない時（電話機で出た・線が切れた）は VOICE_CALL だけを開いて録る。
 *       0.5.10: この「録音だけ」（電話機で出た・重ね録りの途中で PC が切れた・取り出しが止まった）は録音アプリ（ShizuCallRecorder・音源 Voice call・
 *       16kHz・持ち上げなし）と同じ 16kHz で開き（録り始められなければ 48kHz → 16kHz）、小さい声を持ち上げる（Pcm.Level・最大 8 倍・割れない上限）。
 *       11/26 の回線の電話の 48kHz の録音だけが録音アプリより約 18dB 小さかった。PC と話している間（重ね録り・取り出せない時・同時に開く試し）は今まで通り。
 *       取り出せない時・同時に開く試しで開いた VOICE_CALL は、PC が切れた後もそのまま（48kHz・持ち上げなし）で続く。
 * 音の中身は記録に書かない（大きさと数だけ）。
 */
final class CallAudio {
    interface Sink {
        /** 相手の声 1 枠（μ-law）を PC へ。 */
        void down(byte[] ulaw);
    }

    interface Log {
        void log(String s);
    }

    private static final int VOICE_DOWNLINK = 3, VOICE_CALL = 4, CALL_REDIRECT_PSTN = 1;
    private static final int CALL_RATE = 48000;
    /** 0.5.10: 録音だけの VOICE_CALL の持ち上げの上限（+18dB＝11/26 の小ささを録音アプリの大きさへ戻せる幅）。 */
    static final double CALL_GAIN_MAX = 8;

    private final Context ctx;
    private final AudioManager am;
    private final Log log;
    private final boolean recVoiceCall, muteMic;
    private final Recorder rec;
    private final Pcm.Mixer mixer = new Pcm.Mixer();
    private final long t0 = System.currentTimeMillis();

    private volatile boolean running;
    private volatile Sink sink;
    private volatile AudioTrack track;
    private volatile boolean mixing;      // 相手の声の糸が録音にも書く（MIX）
    private Thread downThread, callThread;
    private boolean micWasMuted, micTouched;
    private volatile int downPeak, upPeak, upWin;   // upWin＝10 秒ごとの PC の声の大きさ（upPeak は通話の中の最大＝記録の窓には使わない）
    private volatile io.github.kobaaiapps.tsumugi.core.WavFeed testFeed;   // 試し（T_TESTWAV からだけ）: 相手へ送る声に足す WAV
    private volatile long downFrames, upFrames, upDropped;
    String how = "";

    /**
     * record＝false の時は録らない（録音アプリの係を外せなかった＝録音アプリが録る。PC との出し入れだけする）。
     * mid＝録音の名前の中ほど（RecName.mid）・kind＝録音の名前の終わり（in＝着信・out＝受け手からかけた折り返し）。
     */
    CallAudio(Context ctx, AudioManager am, Log log, boolean recVoiceCall, boolean muteMic, long startMs, boolean record, String mid, String kind) {
        this.ctx = ctx;
        this.am = am;
        this.log = log;
        this.recVoiceCall = recVoiceCall && record;
        this.muteMic = muteMic;
        this.rec = record ? new Recorder(startMs, mid, kind) : null;
        if (rec != null && !rec.note.isEmpty()) log.log("録音: " + rec.note);
    }

    private static AudioFormat fmt(int rate, int mask) {
        return new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build();
    }

    /** 始める。sink があれば PC と話す（取り出し・送り込み・録音）、null なら録音だけ。 */
    synchronized void start(Sink s) {
        running = true;
        if (s == null) {
            how = rec == null ? "録らない（録音アプリに任せた）" : "録音だけ（VOICE_CALL）";
            if (rec != null) startCallRecord(true);
            return;
        }
        sink = s;
        try {
            track = openTrack();
        } catch (Throwable t) {
            log.log("送り込みを開けない: " + ShellEnv.cause(t));
        }
        AudioRecord down = null;
        try {
            down = openDownlink();
        } catch (Throwable t) {
            log.log("取り出しを開けない: " + ShellEnv.cause(t));
        }
        if (muteMic) {
            try {
                micWasMuted = am.isMicrophoneMute();
                am.setMicrophoneMute(true);
                micTouched = true;
            } catch (Throwable t) {
                log.log("回線の電話のマイクを切れない: " + ShellEnv.cause(t));
            }
        }
        if (down == null) {
            // 相手の声を PC へ送れない。録音だけは VOICE_CALL で続ける
            how = "取り出し不可・録音は VOICE_CALL";
            if (rec != null) startCallRecord(false);
            return;
        }
        mixing = !recVoiceCall && rec != null;
        how = rec == null ? "録らない（録音アプリに任せた）" : recVoiceCall ? "取り出し＋VOICE_CALL 同時（試し）" : "重ね録り";
        final AudioRecord d = down;
        downThread = new Thread(() -> downLoop(d), "cb-down");
        downThread.setPriority(Thread.MAX_PRIORITY);
        downThread.start();
        if (recVoiceCall) startCallRecord(false);
    }

    private AudioTrack openTrack() throws Exception {
        int min = AudioTrack.getMinBufferSize(Pcm.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack tr = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(fmt(Pcm.RATE, AudioFormat.CHANNEL_OUT_MONO))
                .setBufferSizeInBytes(Math.max(min, Pcm.FRAME * 2 * 10))   // 0.2 秒ぶん＝揺れの緩衝。溢れた分は捨てる
                .setTransferMode(AudioTrack.MODE_STREAM).setContext(ctx).build();
        AudioDeviceInfo tx = null;
        for (AudioDeviceInfo dv : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (dv.getType() == AudioDeviceInfo.TYPE_TELEPHONY) tx = dv;
        boolean pref = tx != null && tr.setPreferredDevice(tx);
        tr.write(new short[Pcm.FRAME * 2], 0, Pcm.FRAME * 2, AudioTrack.WRITE_NON_BLOCKING);   // 2 枠の無音＝出だしの揺れを吸う
        tr.play();
        ShellEnv.sleep(200);
        AudioDeviceInfo rd = tr.getRoutedDevice();
        log.log("送り込み: 通話の出口へ=" + pref + " 実際の行き先=" + (rd == null ? "なし" : String.valueOf(rd.getType())));
        return tr;
    }

    /** 公式の通話の取り出しと同じ物を、shell を名乗る Context を付けて組む（だめなら AudioManager の公式の入口）。 */
    private AudioRecord openDownlink() throws Exception {
        AudioFormat f = fmt(Pcm.RATE, AudioFormat.CHANNEL_IN_MONO);
        try {
            AudioAttributes.Builder ab = new AudioAttributes.Builder();
            AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(ab, VOICE_DOWNLINK);
            AudioRecord.Builder rb = new AudioRecord.Builder().setAudioFormat(f).setContext(ctx);
            AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(rb, ab.build());
            AudioRecord.Builder.class.getMethod("setCallRedirectionMode", int.class).invoke(rb, CALL_REDIRECT_PSTN);
            AudioRecord r = rb.build();
            if (r.getState() == AudioRecord.STATE_INITIALIZED) {
                log.log("取り出し: 通話の振り替え（Context つき）");
                return r;
            }
            r.release();
        } catch (Throwable t) {
            log.log("取り出し（Context つき）は開けない: " + ShellEnv.cause(t));
        }
        AudioRecord r = (AudioRecord) AudioManager.class.getMethod("getCallDownlinkExtractionAudioRecord", AudioFormat.class).invoke(am, f);
        if (r == null || r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("公式の入口も開けない");
        log.log("取り出し: 公式の入口");
        return r;
    }

    private void downLoop(AudioRecord r) {
        short[] buf = new short[Pcm.FRAME];
        long lastLog = System.currentTimeMillis();
        int win = 0;
        boolean failed = false;
        try {
            r.startRecording();
            while (running && sink != null) {
                int got = 0;
                while (got < Pcm.FRAME) {
                    int k = r.read(buf, got, Pcm.FRAME - got);
                    if (k <= 0) throw new IllegalStateException("read=" + k);
                    got += k;
                }
                int p = Pcm.peak(buf, got);
                if (p > downPeak) downPeak = p;
                if (p > win) win = p;
                downFrames++;
                if (mixing) rec.write(mixer.down(buf, got), got);
                Sink s = sink;
                if (s != null) s.down(Pcm.ulaw(buf, got));
                long now = System.currentTimeMillis();
                if (now - lastLog >= 10_000) {
                    log.log("音の様子 " + (now - t0) / 1000 + " 秒: 相手の声の大きさ(10秒)=" + win + " 受けた枠=" + downFrames
                            + " PC から=" + upFrames + " 捨てた=" + upDropped + " PC の声の大きさ(10秒)=" + upWin);
                    lastLog = now;
                    win = 0;
                    upWin = 0;
                }
            }
        } catch (Throwable t) {
            if (running && sink != null) {
                log.log("取り出しが止まった: " + ShellEnv.cause(t) + " → 録音だけ VOICE_CALL で続ける");
                failed = true;
            }
        } finally {
            try { r.stop(); } catch (Throwable ignored) { }
            r.release();
        }
        if (failed) closeBridge();   // 取り出しを閉じ終えてから（同時に開かない）
    }

    /** PC から届いた声 1 枠（μ-law）を相手へ送り込む。 */
    void up(byte[] ulaw) {
        AudioTrack tr = track;
        if (!running || tr == null || sink == null) return;
        short[] pcm = Pcm.unulaw(ulaw);
        io.github.kobaaiapps.tsumugi.core.WavFeed tf = testFeed;
        if (tf != null) tf.mix(pcm, pcm.length);
        int p = Pcm.peak(pcm, pcm.length);
        if (p > upPeak) upPeak = p;
        if (p > upWin) upWin = p;
        upFrames++;
        try {
            int w = tr.write(pcm, 0, pcm.length, AudioTrack.WRITE_NON_BLOCKING);
            if (w < pcm.length) upDropped++;   // 溜まりすぎ＝遅れを溜めないよう捨てる
            if (mixing && w > 0) mixer.up(pcm, w);   // 録音には実際に送り込んだ分を重ねる
        } catch (Throwable t) {
            upDropped++;
        }
    }

    /** 試し: 相手へ送る声に f を足す（受け手の声が届いている間だけ進む）。送り込みが開いていなければ false。 */
    boolean testWav(io.github.kobaaiapps.tsumugi.core.WavFeed f) {
        if (!running || track == null || sink == null) return false;
        testFeed = f;
        return true;
    }

    /** 話していた PC との線が切れた＝取り出しと送り込みを閉じ、録音だけ VOICE_CALL で続ける。 */
    synchronized void pcLost() {
        if (!running || sink == null) return;
        closeBridge();
    }

    private synchronized void closeBridge() {
        boolean wasMixing = mixing;
        sink = null;      // 相手の声の糸はここで抜ける
        mixing = false;
        AudioTrack tr = track;
        track = null;
        if (tr != null) {
            try { tr.stop(); } catch (Throwable ignored) { }
            tr.release();
        }
        restoreMic();
        if (running && wasMixing && callThread == null && rec != null) {
            // 取り出しを閉じ終えてから VOICE_CALL を開く（同時に開かない）
            Thread dt = downThread;
            if (dt != null && dt != Thread.currentThread()) {
                try { dt.join(1500); } catch (InterruptedException ignored) { }
            }
            startCallRecord(true);   // ここからは録音だけ（PC がもう居ない）
        }
    }

    /**
     * 1.1.3: MediaTek の端末は VOICE_CALL を 2ch で開く＝左に相手の声・右に自分の声が分かれて入る（1ch で開くと左だけ＝自分の声が録れない。
     * 2026-12-22 MediaTek の実機の実通話で確かめた）。ほかの端末は今まで通り 1ch（両側が混ざって入る）。
     */
    private static final boolean SPLIT = Starter.needed();

    private AudioRecord openCall(int rate) {
        if (SPLIT) {
            try {
                return openCall(rate, true);
            } catch (Throwable t) {
                log.log("VOICE_CALL を左右に分けて開けない: " + ShellEnv.cause(t) + " → 1ch で開く");
            }
        }
        return openCall(rate, false);
    }

    private AudioRecord openCall(int rate, boolean split) {
        AudioRecord r = new AudioRecord.Builder().setAudioSource(VOICE_CALL)
                .setAudioFormat(fmt(rate, split ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO))
                .setBufferSizeInBytes(rate * (split ? 4 : 2)).setContext(ctx).build();
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            r.release();
            throw new IllegalStateException("VOICE_CALL を開けない（" + rate / 1000 + "kHz）");
        }
        return r;
    }

    /** 黙らされているか（Android が無音を渡している・記録用）。読めなければ "?"。 */
    private static String silenced(AudioRecord r) {
        try {
            android.media.AudioRecordingConfiguration c = r.getActiveRecordingConfiguration();
            return c == null ? "?" : String.valueOf(c.isClientSilenced());
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 音源 VOICE_CALL（両側の声）を録る。
     * only＝録音だけ（0.5.10）: 録音アプリと同じ 16kHz で開き（開く・録り始める・最初の1回を読む、のどこかで駄目なら 48kHz で開いて 16kHz に間引く）、
     * 小さい声を持ち上げ、30 秒ごとに大きさを記録に書く。
     * それ以外（PC と話している間に開く＝取り出せない時・同時に開く試し）は今まで通り 48kHz で開いて 16kHz に間引くだけ。
     */
    private void startCallRecord(final boolean only) {
        callThread = new Thread(() -> {
            AudioRecord r = null;
            try {
                int rate = CALL_RATE;
                long real0 = 0;   // 実時間は録り始めた時から（開く・開き直す時間を速さの比に入れない・監査2巡目）
                short[] first = null;
                int firstK = 0;
                if (only) {
                    // 16kHz は開く・録り始める・最初の1回を読む、までを確かめる（どこかで駄目なら閉じて 48kHz へ・監査1巡目）
                    AudioRecord a = null;
                    try {
                        a = openCall(Pcm.RATE);
                        a.startRecording();
                        real0 = System.currentTimeMillis();
                        if (a.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("録り始められない");
                        first = new short[Pcm.RATE / 50 * a.getChannelCount()];
                        firstK = a.read(first, 0, first.length);
                        if (firstK <= 0) throw new IllegalStateException("read=" + firstK);
                        r = a;
                        rate = Pcm.RATE;
                    } catch (Throwable t) {
                        if (a != null) {
                            try { a.stop(); } catch (Throwable ignored) { }
                            try { a.release(); } catch (Throwable ignored) { }
                        }
                        first = null;
                        log.log("VOICE_CALL を 16kHz で録れない: " + ShellEnv.cause(t) + " → 48kHz で開く");
                    }
                }
                if (r == null) {
                    r = openCall(CALL_RATE);
                    r.startRecording();
                    real0 = System.currentTimeMillis();
                }
                Pcm.Level lv = only ? new Pcm.Level(CALL_GAIN_MAX) : null;
                if (only) log.log("VOICE_CALL を開いた: " + rate / 1000 + "kHz・小さい声は持ち上げる（最大 " + (int) CALL_GAIN_MAX + " 倍・割れない上限）");
                Pcm.Down3 d3 = rate == Pcm.RATE ? null : new Pcm.Down3();
                final int ch = r.getChannelCount();
                final boolean split = ch == 2;
                // 右（自分の声）は左と別に間引き・持ち上げる（大きさが違う）
                Pcm.Down3 d3b = split && d3 != null ? new Pcm.Down3() : null;
                Pcm.Level lvb = split && only ? new Pcm.Level(CALL_GAIN_MAX) : null;
                int rawB = 0;
                short[] buf = new short[rate / 50 * ch];
                long n = 0, lastLog = real0;
                int raw = 0, win = 0;
                while (running) {
                    int k;
                    if (first != null) {   // 16kHz の確かめで読んだ最初の1回
                        System.arraycopy(first, 0, buf, 0, firstK);
                        k = firstK;
                        first = null;
                    } else {
                        k = r.read(buf, 0, buf.length);
                    }
                    if (k <= 0) throw new IllegalStateException("read=" + k);
                    n += k / ch;
                    short[] in = split ? Pcm.side(buf, k, 0) : java.util.Arrays.copyOf(buf, k);
                    short[] o = d3 == null ? in : d3.feed(in, in.length);
                    short[] own = null;
                    if (split) {
                        own = Pcm.side(buf, k, 1);
                        if (java.util.Arrays.equals(in, own)) own = new short[own.length];   // 左右が同じ音の端末（1ch の写し）では二重に足さない
                        if (d3b != null) own = d3b.feed(own, own.length);
                        rawB = Math.max(rawB, Pcm.peak(own, own.length));
                    }
                    if (lv != null) {
                        int p = Math.max(Pcm.peak(o, o.length), own == null ? 0 : Pcm.peak(own, own.length));
                        if (p > raw) raw = p;
                        if (p > win) win = p;
                        o = lv.apply(o, o.length);
                        if (own != null) own = lvb.apply(own, own.length);
                    }
                    if (own != null) o = Pcm.add(o, own);
                    rec.write(o, o.length);
                    long now = System.currentTimeMillis();
                    if (lv != null && now - lastLog >= 30_000) {
                        log.log(String.format(java.util.Locale.US, "録音だけの音の様子 %d 秒: 大きさ(30秒・持ち上げ前)=%d・持ち上げ %.1f 倍%s",
                                (now - t0) / 1000, win, lv.gain(), win == 0 ? "・無音（Android が黙らせている=" + silenced(r) + "）" : ""));
                        lastLog = now;
                        win = 0;
                    }
                }
                double sec = n / (double) rate, real = (System.currentTimeMillis() - real0) / 1000.0;
                log.log(String.format(java.util.Locale.US, "VOICE_CALL の録音: 音 %.1f 秒・実時間 %.1f 秒（比 %.2f＝1 から外れていれば速さが狂っている）・%dkHz%s",
                        sec, real, real > 0 ? sec / real : 0, rate / 1000,
                        lv == null ? "" : String.format(java.util.Locale.US, "・持ち上げ前の大きさ 最大 %d・持ち上げ 最大 %.1f 倍%s", raw, lv.top(),
                                raw == 0 ? "・無音（Android が黙らせている=" + silenced(r) + "）" : ""))
                        + (split ? "・左右に分けて録った（こちらの声の最大 " + rawB + "）" : ""));
            } catch (Throwable t) {
                if (running) log.log("VOICE_CALL の録音が止まった: " + ShellEnv.cause(t));
            } finally {
                if (r != null) {
                    try { r.stop(); } catch (Throwable ignored) { }
                    r.release();
                }
            }
        }, "cb-call");
        callThread.start();
    }

    private void restoreMic() {
        if (!micTouched) return;
        micTouched = false;
        try {
            am.setMicrophoneMute(micWasMuted);
        } catch (Throwable t) {
            log.log("回線の電話のマイクを戻せない: " + ShellEnv.cause(t));
        }
    }

    static final class Result {
        File file;
        double seconds;
        int recPeak, downPeak, upPeak;
        String how, note;
    }

    /** 0.5.8（RecAll）: 今までに録れた長さ（秒）。録らない形なら 0。 */
    double recSeconds() {
        return rec == null ? 0 : rec.seconds();
    }

    /** 0.5.8（RecAll）: 閉じる時の名前の中ほどを替える（相手の名前・番号が録り始めより後に届いた時）。 */
    void retitle(String mid) {
        if (rec != null) rec.retitle(mid);
    }

    /** 全部閉じて、録音を仕上げる。 */
    Result stop() {
        Thread dt, ct;
        synchronized (this) {
            running = false;
            sink = null;
            mixing = false;
            AudioTrack tr = track;
            track = null;
            if (tr != null) {
                try { tr.stop(); } catch (Throwable ignored) { }
                tr.release();
            }
            restoreMic();
            dt = downThread;
            ct = callThread;
        }
        try {
            if (dt != null) dt.join(2000);
            if (ct != null) ct.join(2000);
        } catch (InterruptedException ignored) {
        }
        Result res = new Result();
        if (rec != null) {
            res.seconds = rec.seconds();
            res.recPeak = rec.peak();
            res.file = rec.close();
        }
        res.downPeak = downPeak;
        res.upPeak = upPeak;
        res.how = how;
        res.note = rec == null ? "" : rec.note;
        log.log(String.format(java.util.Locale.US, "録音を閉じた: %s・%.1f 秒・大きさ 最大 %d・相手 %d・PC %d・取り方「%s」%s",
                res.file == null ? "ファイルなし" : RecName.safe(res.file.getName()), res.seconds, res.recPeak, res.downPeak, res.upPeak, how,
                res.note.isEmpty() ? "" : "・" + res.note));
        return res;
    }
}
