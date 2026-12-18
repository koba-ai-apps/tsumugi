package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;

import java.lang.reflect.Method;

import io.github.kobaaiapps.tsumugi.core.Pcm;
import io.github.kobaaiapps.tsumugi.core.RecName;

/**
 * 0.5.8: 回線の電話で話している LINE の通話を録る（受け手へは回さない・回線の電話の受話口とマイクはそのまま）。shell/RecAll が使う。
 * 道は通話録音アプリ（ShizuCallRecorder 2.0 の VoIP の道・AudioPlaybackCapture.kt）と同じ:
 *   相手の声 … 混ぜ場（MIX_ROLE_PLAYERS・決まり＝LINE の uid かつ用途 VOICE_COMMUNICATION・LOOP_BACK|RENDER）＝回線の電話で鳴らしながら写しを取る
 *              （取り次ぎの VoipAudio は LOOP_BACK だけ＝回線の電話で鳴らさない。こちらは鳴らす）。
 *   自分の声 … マイク（音源 VOICE_COMMUNICATION）。shell は CAPTURE_AUDIO_OUTPUT を持つ＝LINE が話している間も無音にされない（同時の取り込みの縛りの外）。
 *   録音 … 相手の声を時計にして自分の声を足す（Pcm.Mixer＝SIM の重ね録りと同じ）。相手の声の口が開けない時はマイクだけを録る（録れないよりまし・記録に残す）。
 *   0.5.10: 自分の声（マイク）は小さい時に持ち上げてから足す（Pcm.Level・最大 4 倍・自分の声1本の割れない上限）。11/27 の回線の電話の LINE で自分の声の最大 1838・
 *          相手 14287 だった。相手の声（写し）は元から大きい＝そのまま。2人が同時に大きな声を出した時の和は今まで通り Pcm.Mixer が上限で止める。
 * LINE のマイクにも再生にも流し込まない（すり替えの混ぜ場は使わない）。カメラにも触らない（ビデオ通話でも音だけ）。
 * 混ぜ場は録る間だけ。係が死ねば Android が外す（取り次ぎの混ぜ場と同じ）。音の中身は記録に書かない（大きさと数だけ）。
 */
final class VoipRec {
    interface Log {
        void log(String s);
    }

    // 鳴らしながら写す（LOOP_BACK|RENDER）取り込みは、Android が 16kHz・1ch までしか許さない（"Privileged audio capture sample rate 48000 can not be over 16000kHz"・
    // "channel count 2 can not be over 1"・2026-11-26 baton36 で確かめた＝取り次ぎの VoipAudio の 48kHz・2ch は LOOP_BACK だけなので通る）＝録音と同じ 16kHz・1ch で写す
    private static final int RATE = Pcm.RATE, CH_MONO = 16, CHUNK = RATE / 50;
    private static final int MIX_ROLE_PLAYERS = 0, RULE_MATCH_ATTRIBUTE_USAGE = 1, RULE_MATCH_UID = 4;
    private static final int ROUTE_FLAG_RENDER = 1, ROUTE_FLAG_LOOP_BACK = 2;
    private static final int SRC_REMOTE_SUBMIX_PRESET = 8, SRC_VOICE_COMMUNICATION = 7;

    private final Context ctx;
    private final AudioManager am;
    private final Log log;
    private final int uid;
    private final Recorder rec;
    private final Pcm.Mixer mixer = new Pcm.Mixer();
    /** 0.5.10: 自分の声の持ち上げ（マイクの糸だけが使う）。上限は VOICE_CALL より控えめ（こだまの残りを持ち上げすぎない）。 */
    static final double NEAR_GAIN_MAX = 4;
    private final Pcm.Level nearLevel = new Pcm.Level(NEAR_GAIN_MAX);
    private final long t0 = System.currentTimeMillis();

    private Object policy;
    private AudioRecord tap, mic;
    private Thread tapper, micer;
    private volatile boolean running, released, tapOk, tapLost, micLost;
    private volatile int farPeak, nearPeak;
    String how = "";

    VoipRec(Context ctx, AudioManager am, Log log, int uid, long startMs, String mid, String dir) {
        this.ctx = ctx;
        this.am = am;
        this.log = log;
        this.uid = uid;
        this.rec = new Recorder(startMs, mid, dir);
        if (!rec.note.isEmpty()) log.log("録音: " + rec.note);
    }

    private static AudioFormat mono() {
        return new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(CH_MONO).build();
    }

    /** 相手の声の混ぜ場（鳴らしながら写す）。録音アプリと同じく、通話の声を写す印と、写しを断るアプリの音も写す印を立てる（無い版は飛ばす）。 */
    private Object tapMix() throws Exception {
        Class<?> rb = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object b = rb.getConstructor().newInstance();
        rb.getMethod("setTargetMixRole", int.class).invoke(b, MIX_ROLE_PLAYERS);
        Method add = rb.getMethod("addMixRule", int.class, Object.class);
        add.invoke(b, RULE_MATCH_UID, Integer.valueOf(uid));
        add.invoke(b, RULE_MATCH_ATTRIBUTE_USAGE, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build());
        for (String m : new String[]{"voiceCommunicationCaptureAllowed", "allowPrivilegedPlaybackCapture"}) {
            try {
                rb.getMethod(m, boolean.class).invoke(b, true);
            } catch (Throwable ignored) {
            }
        }
        Object rule = rb.getMethod("build").invoke(b);
        Class<?> mb = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object x = mb.getConstructor(rule.getClass()).newInstance(rule);
        mb.getMethod("setFormat", AudioFormat.class).invoke(x, mono());
        mb.getMethod("setRouteFlags", int.class).invoke(x, ROUTE_FLAG_LOOP_BACK | ROUTE_FLAG_RENDER);
        return mb.getMethod("build").invoke(x);
    }

    private static AudioAttributes.Builder tag(AudioAttributes.Builder b, String t) throws Exception {
        Method m = AudioAttributes.Builder.class.getDeclaredMethod("addTag", String.class);
        m.setAccessible(true);
        m.invoke(b, t);
        return b;
    }

    private AudioRecord tapRecord(Object mix) throws Exception {
        Method g = mix.getClass().getDeclaredMethod("getRegistration");
        g.setAccessible(true);
        AudioAttributes.Builder ab = new AudioAttributes.Builder();
        AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(ab, SRC_REMOTE_SUBMIX_PRESET);
        tag(ab, "addr=" + g.invoke(mix));
        tag(ab, "fixedVolume");
        AudioRecord.Builder rb = new AudioRecord.Builder().setAudioFormat(mono()).setBufferSizeInBytes(RATE * 2).setContext(ctx);
        AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(rb, ab.build());
        return rb.build();
    }

    /** 始める。相手の声とマイクのどちらかでも開けたら true（両方だめなら false＝録れない・記録に残す）。 */
    synchronized boolean start() {
        running = true;
        String farWhy = "", nearWhy = "";
        if (uid < 0) {
            farWhy = "アプリの uid が引けない";
        } else {
            try {
                Object mix = tapMix();
                Class<?> pb = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
                Object b = pb.getConstructor(Context.class).newInstance(ctx);
                pb.getMethod("addMix", Class.forName("android.media.audiopolicy.AudioMix")).invoke(b, mix);
                Object p = pb.getMethod("build").invoke(b);
                int r = (Integer) AudioManager.class.getMethod("registerAudioPolicy", p.getClass()).invoke(am, p);
                if (r != 0) throw new IllegalStateException("登録 結果=" + r);
                policy = p;
                tap = tapRecord(mix);
                if (tap.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("口を開けない state " + tap.getState());
                tapOk = true;
            } catch (Throwable t) {
                farWhy = ShellEnv.cause(t);
                unregister();
            }
        }
        try {
            AudioRecord m = new AudioRecord.Builder().setAudioSource(SRC_VOICE_COMMUNICATION)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Pcm.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(Pcm.RATE * 2).setContext(ctx).build();
            if (m.getState() != AudioRecord.STATE_INITIALIZED) {
                m.release();
                throw new IllegalStateException("マイクを開けない");
            }
            mic = m;
        } catch (Throwable t) {
            nearWhy = ShellEnv.cause(t);
        }
        how = tapOk && mic != null ? "相手の声（写し）＋マイク" : tapOk ? "相手の声だけ（マイクを開けない）" : mic != null ? "マイクだけ（相手の声を写せない）" : "録れない";
        log.log("LINE（回線の電話で話す）の録音: " + how + (farWhy.isEmpty() ? "" : "・相手の声: " + farWhy) + (nearWhy.isEmpty() ? "" : "・マイク: " + nearWhy));
        if (!tapOk && mic == null) {
            running = false;
            return false;
        }
        if (tapOk) {
            final AudioRecord tr = tap;
            tapper = new Thread(() -> tapLoop(tr), "cb-rec-far");
            tapper.setPriority(Thread.MAX_PRIORITY);
            tapper.start();
        }
        if (mic != null) {
            final AudioRecord mr = mic;
            micer = new Thread(() -> micLoop(mr), "cb-rec-near");
            micer.setPriority(Thread.MAX_PRIORITY);
            micer.start();
        }
        return true;
    }

    /** 相手の声（16kHz・1ch）。録音の時計＝ここで自分の声を足して書く。 */
    private void tapLoop(AudioRecord r) {
        short[] buf = new short[CHUNK];
        long lastLog = System.currentTimeMillis();
        int win = 0;
        try {
            r.startRecording();
            while (running) {
                int got = 0;
                while (got < buf.length && running) {
                    int k = r.read(buf, got, buf.length - got);
                    if (k < 0) throw new IllegalStateException("read=" + k);
                    if (k == 0) ShellEnv.sleep(5);
                    got += k;
                }
                if (got < buf.length) continue;
                short[] o = buf.clone();
                int p = Pcm.peak(o, o.length);
                if (p > farPeak) farPeak = p;
                if (p > win) win = p;
                rec.write(mixer.down(o, o.length), o.length);
                long now = System.currentTimeMillis();
                if (now - lastLog >= 30_000) {
                    log.log("LINE（回線の電話で話す）の録音 " + (now - t0) / 1000 + " 秒: 相手の声の大きさ(30秒)=" + win + " 自分の声の最大=" + nearPeak
                            + String.format(java.util.Locale.US, "（持ち上げ %.1f 倍）", nearLevel.gain()));
                    lastLog = now;
                    win = 0;
                }
            }
        } catch (Throwable e) {
            if (running) {
                log.log("LINE（回線の電話で話す）の相手の声の写しが止まった: " + ShellEnv.cause(e) + "＝マイクだけで続ける");
                tapLost = true;
                tapOk = false;   // ここからはマイクの糸が自分で書く
            }
        }
    }

    /** 自分の声（16kHz・1ch）。相手の声の写しが動いている間は足すだけ、無い時は自分で書く。 */
    private void micLoop(AudioRecord r) {
        short[] buf = new short[Pcm.FRAME];
        try {
            r.startRecording();
            while (running) {
                int k = r.read(buf, 0, buf.length);
                if (k < 0) throw new IllegalStateException("read=" + k);
                if (k == 0) {
                    ShellEnv.sleep(5);
                    continue;
                }
                int p = Pcm.peak(buf, k);
                if (p > nearPeak) nearPeak = p;   // 記録と出来（near0）は持ち上げる前の大きさ
                short[] o = nearLevel.apply(buf, k);
                if (tapOk) mixer.up(o, k);
                else rec.write(o, k);
            }
        } catch (Throwable e) {
            if (running) {
                log.log("LINE（回線の電話で話す）のマイクが止まった: " + ShellEnv.cause(e));
                micLost = true;
            }
        }
    }

    private void unregister() {
        Object p = policy;
        policy = null;
        if (p == null) return;
        try {
            AudioManager.class.getMethod("unregisterAudioPolicy", p.getClass()).invoke(am, p);
        } catch (Throwable e) {
            try {
                AudioManager.class.getMethod("unregisterAudioPolicyAsync", p.getClass()).invoke(am, p);
            } catch (Throwable e2) {
                // 鳴らしながら写す混ぜ場＝外し損ねても LINE の音は回線の電話で鳴り続ける（取り次ぎの混ぜ場と違い回線の電話から消えない）。係が終われば Android が外す
                log.log("LINE（回線の電話で話す）の混ぜ場を外せない: " + ShellEnv.cause(e2));
            }
        }
    }

    /** 閉じる時の名前の中ほどを替える（相手の名前＝知らせの題が録り始めより後に届いた時）。 */
    void retitle(String mid) {
        rec.retitle(mid);
    }

    /** 閉じて録音を仕上げる（何度呼ばれても1回）。 */
    CallAudio.Result stop() {
        AudioRecord tr, mr;
        Thread t1, t2;
        synchronized (this) {
            if (released) return null;
            released = true;
            running = false;
            tr = tap;
            mr = mic;
            t1 = tapper;
            t2 = micer;
            tap = null;
            mic = null;
        }
        try { if (tr != null) tr.stop(); } catch (Throwable ignored) { }
        try { if (mr != null) mr.stop(); } catch (Throwable ignored) { }
        try {
            if (t1 != null) t1.join(1500);
            if (t2 != null) t2.join(1500);
        } catch (InterruptedException ignored) {
        }
        if (tr != null) tr.release();
        if (mr != null) mr.release();
        unregister();
        CallAudio.Result res = new CallAudio.Result();
        res.seconds = rec.seconds();
        res.recPeak = rec.peak();
        res.file = rec.close();
        res.downPeak = t1 != null && !tapLost ? farPeak : -1;   // 写しを開けなかった・途中で止まった＝相手の声を写せていない（負・出来は赤）
        res.upPeak = t2 != null && !micLost ? nearPeak : -1;
        res.how = how;
        res.note = rec.note;
        log.log(String.format(java.util.Locale.US, "LINE（回線の電話で話す）の録音を閉じた: %s・%.1f 秒・大きさ 最大 %d・相手 %d・自分 %d（持ち上げ 最大 %.1f 倍）・取り方「%s」%s",
                res.file == null ? "ファイルなし" : RecName.safe(res.file.getName()), res.seconds, res.recPeak, res.downPeak, res.upPeak, nearLevel.top(), how,
                res.note.isEmpty() ? "" : "・" + res.note));
        return res;
    }
}
