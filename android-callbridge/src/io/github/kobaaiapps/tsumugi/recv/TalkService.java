package io.github.kobaaiapps.tsumugi.recv;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.NoiseSuppressor;
import android.os.IBinder;

import java.util.Arrays;

import io.github.kobaaiapps.tsumugi.core.Pcm;

/**
 * 通話の係（前面のサービス・種類 microphone）。着信の画面の［出る］から answer と同じ時に始める
 * （Android 11 から「裏で始めた係はマイクを使えない」＝待ち受けの係に足しても効かない・audioStart は active の後なので、そこからでは遅い）。
 * 20ms ごとに: マイク → μ-law → 回線（話している間だけ・消音なら無音の枠）／溜まり → 16bit → 通話の出口。10 秒ごとに音の様子を記録へ。
 * 着信が終わる（Call の done）か「切る」で止まる。
 */
public final class TalkService extends Service {
    private static final byte[] SILENCE = new byte[Pcm.FRAME];

    static {
        Arrays.fill(SILENCE, (byte) 0xFF);   // μ-law の 0
    }

    static volatile boolean mute;
    /** 試し（RecvTestReceiver の sendwav からだけ）: この通話の間だけマイクの代わりに送る WAV。通話が変わる・係が止まると効かない。 */
    private static volatile io.github.kobaaiapps.tsumugi.core.WavFeed testFeed;
    private static volatile Call.Ses testFor;

    /** 試し: 今の通話の間、マイクの代わりに f を送る。今の通話が無ければ false。 */
    static boolean testWav(io.github.kobaaiapps.tsumugi.core.WavFeed f) {
        Call.Ses x = Call.current();
        if (x == null || x.end != null || live == null) return false;
        testFor = x;
        testFeed = f;
        return true;
    }
    /** 係に居てほしいか（start で true・stop で false）。係は前面になった後にこれを見て、false なら自分で止まる。 */
    private static volatile boolean want;
    private static volatile TalkService live;
    private volatile boolean running;
    private Thread rec, play;
    private boolean fg;

    static void start(Context c) {
        mute = false;
        want = true;
        c.startForegroundService(new Intent(c, TalkService.class));
    }

    /**
     * 止める。係がまだ前面になっていなければ stopService を直に打たない（前面になる前に止めると Android がアプリごと落とす）
     * ＝want を下ろすだけにして、係が前面になった後に自分で止まる。
     */
    static void stop(Context c) {
        want = false;
        TalkService s = live;
        if (s != null) s.stopSelf();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        Call.Ses x = Call.current();
        Notes.channels(this);
        try {
            Ver.startMicFg(this, Notes.TALK, Notes.talk(this, x != null ? x.who : ""));
            fg = true;
        } catch (RuntimeException e) {
            // マイクの許しが無い等（Android 14 以上は SecurityException）。前面にせずに止まると落ちる＝種類なし（14 以上は specialUse）で前面にしてから止まる
            RecvLog.add(this, "通話の係を始められない（" + e.getClass().getSimpleName() + "）");
            try {
                Ver.startPlainFg(this, Notes.TALK, Notes.talk(this, ""));
            } catch (RuntimeException ignored) {
            }
            // 音の無い通話を黙って続けない＝切って、画面の下の札で一言
            Call.cutBecause(this, "r_mic_unusable_cut");
            stopSelf();
            return START_NOT_STICKY;
        }
        live = this;
        if (!want || x == null || x.end != null) {   // 前面になる前に「止まって」が来ていた（出た瞬間に相手が切った等）
            RecvLog.add(this, "通話の係を始めてすぐ止めた（着信がもう終わっていた）");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            // 通話の形（MODE_IN_COMMUNICATION）にしてからマイクを開く（通話用の取り込み・こだま消しがこの形を前提にする）
            Route.begin(this);
            rec = new Thread(new Runnable() {
                @Override
                public void run() {
                    recLoop();
                }
            }, "recv-mic");
            rec.start();
            play = new Thread(new Runnable() {
                @Override
                public void run() {
                    playLoop();
                }
            }, "recv-play");
            play.start();
            RecvLog.add(this, "通話の係を始めた（種類 microphone" + sinceAnswer(x) + "）");
        }
        return START_NOT_STICKY;
    }

    /** 記録の添え「・出る → N ms」（実機で「出る → マイク」を測る）。 */
    private static String sinceAnswer(Call.Ses x) {
        if (x == null || x.answerAt <= 0) return "";
        return "・出る → " + (android.os.SystemClock.elapsedRealtime() - x.answerAt) + " ms";   // 記録
    }

    @Override
    public void onDestroy() {
        if (live == this) live = null;
        running = false;
        testFeed = null;   // 試しの WAV は通話が終われば外す（元のマイクに戻る）
        testFor = null;
        if (rec != null) rec.interrupt();
        if (play != null) play.interrupt();
        try {
            if (rec != null) rec.join(500);
            if (play != null) play.join(500);
        } catch (InterruptedException ignored) {
        }
        Route.end(this);
        if (fg) RecvLog.add(this, "通話の係を止めた");
        super.onDestroy();
    }

    /** 通話中の困りごとを画面へ（下の札で1回）。 */
    private static void trouble(String s) {
        Call.Ses x = Call.current();
        if (x != null && x.trouble == null) {
            x.trouble = s;
            Call.poke();
        }
    }

    /** マイク: 途中で止まったら1回だけ開き直す。駄目なら下の札で知らせ、話している間は無音の枠を送り続ける（相手の方の線は生かす）。 */
    private void recLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        for (int i = 0; i < 2 && running; i++) {
            if (recOnce()) return;
            if (running && i == 0) RecvLog.add(this, "マイクを開き直す");
        }
        if (!running) return;
        trouble(io.github.kobaaiapps.tsumugi.core.Txt.t("r_mic_trouble"));
        while (running) {
            Call.Ses x = Call.current();
            if (x != null && x.end == null && x.s.talking()) x.l.sendAudio(SILENCE.clone());
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** マイクを1回開いて回す。止める合図で終わったら true・開けない／途中で止まったら false。 */
    private boolean recOnce() {
        int min = AudioRecord.getMinBufferSize(Pcm.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord r;
        try {
            r = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Pcm.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Pcm.FRAME * 2 * 4));
        } catch (RuntimeException e) {
            RecvLog.add(this, "マイクを開けない（" + e.getClass().getSimpleName() + "）");
            return false;
        }
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            RecvLog.add(this, "マイクを開けない（state " + r.getState() + "）");
            r.release();
            return false;
        }
        AudioEffect aec = null, ns = null;
        try {
            if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(r.getAudioSessionId());
            if (aec != null) aec.setEnabled(true);
            if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(r.getAudioSessionId());
            if (ns != null) ns.setEnabled(true);
        } catch (RuntimeException ignored) {
            // こだま消し・雑音消しが無くても話せる
        }
        short[] buf = new short[Pcm.FRAME];
        long frames = 0, sent = 0;
        int peak = 0;
        boolean ok = true;
        try {
            r.startRecording();
            RecvLog.add(this, "マイクを開いた（こだま消し " + (aec != null ? "あり" : "なし") + "・雑音消し " + (ns != null ? "あり" : "なし")
                    + sinceAnswer(Call.current()) + "）");
            while (running) {
                int n = 0;
                while (n < buf.length && running) {
                    int k = r.read(buf, n, buf.length - n);
                    if (k <= 0) throw new IllegalStateException("read " + k);
                    n += k;
                }
                if (!running) break;
                frames++;
                Call.Ses x = Call.current();
                io.github.kobaaiapps.tsumugi.core.WavFeed tf = testFeed;
                boolean talk = x != null && x.end == null && x.s.talking();
                if (talk && tf != null && x == testFor) tf.put(buf, n);   // 試しの WAV（話している間だけ進む・終わった後は無音）
                peak = Math.max(peak, Pcm.peak(buf, n));
                io.github.kobaaiapps.tsumugi.core.RecvLink xl = x != null ? x.l : null;   // 受け手からかける時は、回線へつながるまで線が無い
                if (talk && xl != null) {
                    xl.sendAudio(mute ? SILENCE.clone() : Pcm.ulaw(buf, n));
                    sent++;
                }
                if (frames % 500 == 0) {   // 10 秒ごと
                    String j = x != null ? "・溜まり " + x.jit.size() + "・受けた " + x.jit.got() + "・追いつきで捨てた " + x.jit.dropped()   // 記録
                            + "・足りない " + x.jit.shortage() + "・送りで捨てた " + (xl != null ? xl.dropped() : 0) : "";   // 記録
                    RecvLog.add(this, "音の様子: マイクの振れ " + peak + "・読んだ " + frames + "・送った " + sent + j + (mute ? "・消音" : ""));
                    peak = 0;
                }
            }
        } catch (RuntimeException e) {
            RecvLog.add(this, "マイクが止まった（" + e.getMessage() + "）");
            ok = false;
        } finally {
            try {
                r.stop();
            } catch (RuntimeException ignored) {
            }
            r.release();
            if (aec != null) aec.release();
            if (ns != null) ns.release();
            RecvLog.add(this, "マイクを閉じた（読んだ " + frames + "・送った " + sent + "）");
        }
        return ok;
    }

    /** 音の出口: 途中で止まったら1回だけ開き直す。駄目なら下の札で知らせる。 */
    private void playLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        for (int i = 0; i < 2 && running; i++) {
            if (playOnce()) return;
            if (running && i == 0) RecvLog.add(this, "音の出口を開き直す");
        }
        if (running) trouble(io.github.kobaaiapps.tsumugi.core.Txt.t("r_out_trouble"));
    }

    /** 音の出口を1回開いて回す。止める合図で終わったら true・開けない／途中で止まったら false。 */
    private boolean playOnce() {
        int min = AudioTrack.getMinBufferSize(Pcm.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t;
        try {
            t = new AudioTrack.Builder()
                    .setAudioAttributes(Route.VOICE)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Pcm.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(Math.max(min, Pcm.FRAME * 2 * 3))   // 小さい溜まり（遅れは Jitter の 60ms が主）
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
        } catch (RuntimeException e) {
            RecvLog.add(this, "音の出口を開けない（" + e.getClass().getSimpleName() + "）");
            return false;
        }
        boolean ok = true;
        try {
            t.play();
            while (running) {
                Call.Ses x = Call.current();
                byte[] u = x != null && x.end == null && x.s.talking() ? x.jit.take() : SILENCE;
                short[] p = Pcm.unulaw(u);
                int w = t.write(p, 0, p.length);   // 塞いで、鳴らす速さで進む
                if (w < 0) {
                    RecvLog.add(this, "音の出口が止まった（write " + w + "）");
                    ok = false;
                    break;
                }
            }
        } catch (RuntimeException e) {
            RecvLog.add(this, "音の出口が止まった（" + e.getClass().getSimpleName() + "）");
            ok = false;
        } finally {
            try {
                t.stop();
            } catch (RuntimeException ignored) {
            }
            t.release();
        }
        return ok;
    }
}
