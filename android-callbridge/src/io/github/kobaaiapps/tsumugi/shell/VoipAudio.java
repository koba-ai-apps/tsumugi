package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.AudioTrack;

import java.lang.reflect.Method;

import io.github.kobaaiapps.tsumugi.core.Jitter;
import io.github.kobaaiapps.tsumugi.core.Pcm;

/**
 * ほかのアプリ（LINE）の通話の音の出し入れと録音（shell の立場・設計メモ（非公開） の 5・9）。段L1 の probe/VoipInject.java を係へ移した物。
 *   混ぜ場その1（すり替え・MIX_ROLE_INJECTOR・決まり＝そのアプリの uid・LOOP_BACK）: 受け手の声を、そのアプリのマイクの代わりに流し込む。
 *   混ぜ場その2（取り出し・MIX_ROLE_PLAYERS・決まり＝uid かつ用途 VOICE_COMMUNICATION・LOOP_BACK）: そのアプリの相手の声を受け手へ（回線の電話のスピーカーは鳴らない）。
 *   録音: 取り出した相手の声と流し込んだ受け手の声を足す（Pcm.Mixer＝SIM の重ね録りと同じ）。
 * 混ぜ場はこの係が持つ1つだけ（LIVE）。外すのは何度呼ばれても1回。係が死ねば Android が外す（段L1 のエミュレーターで確かめた）。
 * 決まりは必ず uid（preset＝全部のアプリの取り込みに掛かる物は使わない）。音の中身は記録に書かない（大きさと数だけ）。
 */
final class VoipAudio {
    interface Log {
        void log(String s);
    }

    static final int RATE = 48000;
    private static final int CH_STEREO = 12;
    private static final int MIX_ROLE_PLAYERS = 0, MIX_ROLE_INJECTOR = 1;
    private static final int RULE_MATCH_ATTRIBUTE_USAGE = 1, RULE_MATCH_UID = 4;
    private static final int ROUTE_FLAG_LOOP_BACK = 2;
    private static final int SRC_REMOTE_SUBMIX = 8;
    private static final int CHUNK = RATE / 50;   // 20ms の枠（1ch の標本の数）

    /** 今登録している混ぜ場（係の後始末・思わぬ例外の時に外す）。 */
    private static volatile VoipAudio LIVE;

    private final Context ctx;
    private final AudioManager am;
    private final Log log;
    private final int uid;
    private final Recorder rec;
    private final Pcm.Mixer mixer = new Pcm.Mixer();
    private final Jitter jitter = new Jitter();
    private final long t0 = System.currentTimeMillis();

    private Object policy;
    private AudioTrack inj;
    private AudioRecord tap;
    private Thread feeder, tapper;
    private volatile boolean running, released;
    private volatile CallAudio.Sink sink;
    private volatile boolean mixing;
    private volatile int downPeak, upPeak;
    private volatile long downFrames, upFrames;
    String how = "";

    /** 記録の頭（アプリの名前・LINE の行は「LINE」＝0.5.13 までと同じ字・0.5.14）。 */
    private final String L;

    /**
     * record＝false の時は録らない（録音アプリの係を外せなかった＝録音アプリに任せる）。mid＝録音の名前の中ほど（RecName.mid）。
     * label＝記録の頭（表 VoipApps の行の名前）。混ぜ場の決まりは uid だけ（名指しのアプリ＝知らせを出したアプリの uid）。
     */
    VoipAudio(Context ctx, AudioManager am, Log log, String label, int uid, long startMs, boolean record, String mid) {
        this.ctx = ctx;
        this.am = am;
        this.log = log;
        this.L = label == null || label.isEmpty() ? "LINE" : label;
        this.uid = uid;
        this.rec = record ? new Recorder(startMs, mid, "in") : null;
        if (rec != null && !rec.note.isEmpty()) log.log("録音: " + rec.note);
    }

    private static AudioFormat mixFormat() {
        return new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(CH_STEREO).build();
    }

    private Object rule(int role, boolean usage) throws Exception {
        Class<?> rb = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object b = rb.getConstructor().newInstance();
        rb.getMethod("setTargetMixRole", int.class).invoke(b, role);
        Method add = rb.getMethod("addMixRule", int.class, Object.class);
        add.invoke(b, RULE_MATCH_UID, Integer.valueOf(uid));
        if (usage) add.invoke(b, RULE_MATCH_ATTRIBUTE_USAGE, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build());
        return rb.getMethod("build").invoke(b);
    }

    private static Object mix(Object rule) throws Exception {
        Class<?> mb = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object b = mb.getConstructor(rule.getClass()).newInstance(rule);
        mb.getMethod("setFormat", AudioFormat.class).invoke(b, mixFormat());
        mb.getMethod("setRouteFlags", int.class).invoke(b, ROUTE_FLAG_LOOP_BACK);
        return mb.getMethod("build").invoke(b);
    }

    /**
     * 混ぜ場を登録し、すり替えの口（無音を書き続ける）と取り出しの口（start まで読んで捨てる）を開く。応答を押す前に呼ぶ。
     * 登録できなかった・口を開けなかったら外して false（呼ぶ側は応答を押さない）。
     */
    synchronized boolean register() {
        if (uid < 0) {
            log.log(L + " の混ぜ場: アプリの uid が引けない＝登録しない");
            return false;
        }
        VoipAudio old = LIVE;
        if (old != null && old != this) old.release("前の混ぜ場が残っていた");
        try {
            Object injMix = mix(rule(MIX_ROLE_INJECTOR, false));
            Object tapMix = mix(rule(MIX_ROLE_PLAYERS, true));
            Class<?> pb = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Object b = pb.getConstructor(Context.class).newInstance(ctx);
            Method addMix = pb.getMethod("addMix", Class.forName("android.media.audiopolicy.AudioMix"));
            addMix.invoke(b, injMix);
            addMix.invoke(b, tapMix);
            Object p = pb.getMethod("build").invoke(b);
            long t = System.currentTimeMillis();
            int r = (Integer) AudioManager.class.getMethod("registerAudioPolicy", p.getClass()).invoke(am, p);
            log.log(L + " の混ぜ場: 登録 結果=" + r + "・" + (System.currentTimeMillis() - t) + " ms");
            if (r != 0) return false;
            policy = p;
            LIVE = this;
            running = true;
            // 口は自前で組む（AudioPolicy.createAudioTrackSource・createAudioRecordSink は Context を付けない＝係（Shizuku の UserService）では
            // 名乗りが「Tsumugi のパッケージ名＋uid 2000」になり、AudioFlinger が invalid attr で断る・2026-11-25 に確かめた。
            // 段L1 の app_process では出なかった）。中身は Android の createAudioTrackSource・createAudioRecordSink と同じ（混ぜ場の住所の札＋決まった用途）
            inj = injTrack(injMix);
            tap = tapRecord(tapMix);
            if (inj == null || tap == null || tap.getState() != AudioRecord.STATE_INITIALIZED)
                throw new IllegalStateException("口を開けない（すり替え=" + (inj == null ? "null" : "state " + inj.getState())
                        + "・取り出し=" + (tap == null ? "null" : "state " + tap.getState()) + "）");
            final AudioTrack it = inj;
            final AudioRecord tr = tap;
            feeder = new Thread(() -> feedLoop(it), "cb-voip-feed");
            feeder.setPriority(Thread.MAX_PRIORITY);
            feeder.start();
            tapper = new Thread(() -> tapLoop(tr), "cb-voip-tap");
            tapper.setPriority(Thread.MAX_PRIORITY);
            tapper.start();
            return true;
        } catch (Throwable t) {
            log.log(L + " の混ぜ場: 登録の失敗 " + ShellEnv.cause(t));
            release("登録の失敗");
            return false;
        }
    }

    private static final int USAGE_VIRTUAL_SOURCE = 15, SRC_REMOTE_SUBMIX_PRESET = 8;

    /** 混ぜ場の住所の札（AudioPolicy の addressForTag と同じ「addr=<登録の字>」）。 */
    private static String addrTag(Object mix) throws Exception {
        Method m = mix.getClass().getDeclaredMethod("getRegistration");
        m.setAccessible(true);
        return "addr=" + m.invoke(mix);
    }

    private static AudioAttributes.Builder tag(AudioAttributes.Builder b, String t) throws Exception {
        Method m = AudioAttributes.Builder.class.getDeclaredMethod("addTag", String.class);
        m.setAccessible(true);
        m.invoke(b, t);
        return b;
    }

    /** すり替えの口（混ぜ場その1へ書く AudioTrack・shell を名乗る）。 */
    private AudioTrack injTrack(Object mix) throws Exception {
        AudioAttributes.Builder ab = new AudioAttributes.Builder().setUsage(USAGE_VIRTUAL_SOURCE);   // 表に無い用途（Android の作りと同じ値）
        tag(ab, addrTag(mix));
        return new AudioTrack.Builder().setAudioAttributes(ab.build()).setAudioFormat(mixFormat())
                .setBufferSizeInBytes(RATE / 50 * 4 * 10)   // 0.2 秒ぶん
                .setTransferMode(AudioTrack.MODE_STREAM).setContext(ctx).build();
    }

    /** 取り出しの口（混ぜ場その2から読む AudioRecord・shell を名乗る）。 */
    private AudioRecord tapRecord(Object mix) throws Exception {
        AudioAttributes.Builder ab = new AudioAttributes.Builder();
        AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class).invoke(ab, SRC_REMOTE_SUBMIX_PRESET);
        tag(ab, addrTag(mix));
        tag(ab, "fixedVolume");   // AudioRecord.SUBMIX_FIXED_VOLUME（混ぜ場の音を音量に関わらず取る）
        AudioRecord.Builder rb = new AudioRecord.Builder().setAudioFormat(mixFormat()).setBufferSizeInBytes(RATE * 4).setContext(ctx);
        AudioRecord.Builder.class.getMethod("setAudioAttributes", AudioAttributes.class).invoke(rb, ab.build());
        return rb.build();
    }

    /** 受け手と話し始める（相手の声を sink へ・受け手の声を流し込む・録る）。 */
    synchronized void start(CallAudio.Sink s) {
        if (released || policy == null) return;
        sink = s;
        mixing = rec != null;
        how = rec == null ? "録らない（録音アプリに任せた）" : "重ね録り（LINE）";
        log.log(L + " の音を始める: " + how);
    }

    private volatile io.github.kobaaiapps.tsumugi.core.WavFeed testFeed;   // 試し（T_TESTWAV からだけ）: LINE へ流し込む声に足す WAV

    /** 試し: LINE へ流し込む受け手の声に f を足す（話している間だけ）。 */
    boolean testWav(io.github.kobaaiapps.tsumugi.core.WavFeed f) {
        if (released || sink == null) return false;
        testFeed = f;
        return true;
    }

    /** 受け手から届いた声（μ-law・20ms）。流し込みの糸が 20ms ごとに取る。 */
    void up(byte[] ulaw) {
        if (sink != null && !released && !hushed) jitter.put(ulaw);
    }

    /** 受け手との線が切れている間（繋ぎ直しの待ち・Q6）＝LINE へは無音だけを流す（溜まった受け手の声・試しの WAV も流さない）。 */
    private volatile boolean hushed;

    void hush(boolean on) {
        hushed = on;
    }

    /** すり替えの口へ 20ms ずつ書く（受け手の声が無ければ無音＝口を開いたままにする）。書くのが詰まる（blocking）＝それが時計。 */
    private void feedLoop(AudioTrack t) {
        Pcm.Up3 up3 = new Pcm.Up3();
        try {
            t.play();
            while (running) {
                byte[] u = jitter.take();
                short[] pcm = Pcm.unulaw(u);
                if (hushed) java.util.Arrays.fill(pcm, (short) 0);   // 線が切れている間は無音（溜まっていた声も捨てる）
                io.github.kobaaiapps.tsumugi.core.WavFeed tf = testFeed;
                if (tf != null && sink != null && !hushed) tf.mix(pcm, pcm.length);
                if (sink != null) {
                    int p = Pcm.peak(pcm, pcm.length);
                    if (p > upPeak) upPeak = p;
                    upFrames++;
                    if (mixing) mixer.up(pcm, pcm.length);
                }
                short[] st = Pcm.stereo(up3.feed(pcm, pcm.length), pcm.length * 3);
                int w = t.write(st, 0, st.length);
                if (w < 0) throw new IllegalStateException("write=" + w);
            }
        } catch (Throwable e) {
            if (running) log.log(L + " への流し込みが止まった: " + ShellEnv.cause(e));
        }
    }

    /** 取り出しの口から読み、受け手へ送る・録る（start の前は捨てる）。 */
    private void tapLoop(AudioRecord r) {
        Pcm.Down3 d3 = new Pcm.Down3();
        short[] buf = new short[CHUNK * 2];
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
                CallAudio.Sink s = sink;
                if (s == null || got < buf.length) continue;
                short[] mono = Pcm.mono(buf, got);
                short[] o = d3.feed(mono, mono.length);
                int p = Pcm.peak(o, o.length);
                if (p > downPeak) downPeak = p;
                if (p > win) win = p;
                downFrames++;
                if (mixing) rec.write(mixer.down(o, o.length), o.length);
                s.down(Pcm.ulaw(o, o.length));
                long now = System.currentTimeMillis();
                if (now - lastLog >= 10_000) {
                    log.log(L + " の音の様子 " + (now - t0) / 1000 + " 秒: 相手の声の大きさ(10秒)=" + win + " 受けた枠=" + downFrames
                            + " 受け手から=" + jitter.got() + " 捨てた=" + jitter.dropped() + " 足りない=" + jitter.shortage());
                    lastLog = now;
                    win = 0;
                }
            }
        } catch (Throwable e) {
            if (running) log.log(L + " からの取り出しが止まった: " + ShellEnv.cause(e));
        }
    }

    /** 受け手と話すのをやめて、LINE の音を回線の電話へ戻す（混ぜ場を外す・録音はそこで閉じる）。 */
    void unbridge(String why) {
        release(why);
    }

    /**
     * 混ぜ場を外す（何度呼ばれても1回）。糸を止め、口を閉じ、登録を外し、外した後のそのアプリの取り込みの入口を1行記録する。
     * 録音は閉じない（stop が閉じる）。
     */
    void release(String why) {
        Object p;
        AudioTrack it;
        AudioRecord tr;
        Thread f, t;
        synchronized (this) {
            if (released) return;
            released = true;
            running = false;
            sink = null;
            mixing = false;
            p = policy;
            policy = null;
            it = inj;
            tr = tap;
            f = feeder;
            t = tapper;
            inj = null;
            tap = null;
        }
        if (LIVE == this) LIVE = null;
        try {
            if (it != null) {
                try { it.pause(); it.flush(); } catch (Throwable ignored) { }
            }
            if (tr != null) {
                try { tr.stop(); } catch (Throwable ignored) { }
            }
            if (f != null && f != Thread.currentThread()) f.join(1500);
            if (t != null && t != Thread.currentThread()) t.join(1500);
            if (it != null) it.release();
            if (tr != null) tr.release();
        } catch (Throwable ignored) {
        }
        if (p != null) {
            try {
                AudioManager.class.getMethod("unregisterAudioPolicy", p.getClass()).invoke(am, p);
                log.log(L + " の混ぜ場を外した（" + why + "）");
            } catch (Throwable e) {
                try {
                    AudioManager.class.getMethod("unregisterAudioPolicyAsync", p.getClass()).invoke(am, p);
                    log.log(L + " の混ぜ場を外した（Async・" + why + "）");
                } catch (Throwable e2) {
                    // 外せない混ぜ場を残したまま係を生かさない＝録音アプリの係を戻して係ごと落ちる（プロセスが消えれば Android が外す・査読 重要8）
                    log.log(L + " の混ぜ場を外せない（" + why + "）: " + ShellEnv.cause(e2) + "＝録音アプリの係を戻して係ごと落ちる");
                    try {
                        CamWatch.stopAll();   // 0.5.16: halt では子の logcat が残る＝先に止める
                        RecGuard.restore(true);
                        CamGuard.restore("係ごと落ちる");
                    } finally {
                        Runtime.getRuntime().halt(1);
                    }
                }
            }
            ShellEnv.sleep(300);
            log.log("外した後の " + L + " の取り込みの入口: " + input());
        }
    }

    /** そのアプリの取り込みの入口（本体のマイクへ戻ったか・記録用）。 */
    String input() {
        try {
            for (AudioRecordingConfiguration c : am.getActiveRecordingConfigurations()) {
                if (uidOf(c) != uid || c.getClientAudioSource() == SRC_REMOTE_SUBMIX) continue;
                return c.getAudioDevice() == null ? "なし" : String.valueOf(c.getAudioDevice().getType());
            }
        } catch (Throwable ignored) {
        }
        return "取り込みは無い";
    }

    /** そのアプリの取り込みが開いているか（こちらの取り出し＝REMOTE_SUBMIX は数えない）。VoipState の rec。 */
    static boolean recording(AudioManager am, int uid) {
        try {
            for (AudioRecordingConfiguration c : am.getActiveRecordingConfigurations())
                if (uidOf(c) == uid && c.getClientAudioSource() != SRC_REMOTE_SUBMIX) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int uidOf(AudioRecordingConfiguration c) {
        try {
            return (Integer) c.getClass().getMethod("getClientUid").invoke(c);
        } catch (Throwable t) {
            return -9;
        }
    }

    /** 全部閉じて、録音を仕上げる（混ぜ場も外す）。 */
    CallAudio.Result stop(String why) {
        release(why);
        CallAudio.Result res = new CallAudio.Result();
        if (rec != null) {
            res.seconds = rec.seconds();
            res.recPeak = rec.peak();
            res.file = rec.close();
        }
        res.downPeak = downPeak;
        res.upPeak = upPeak;
        res.how = how;
        res.note = rec == null ? "" : rec.note;
        log.log(String.format(java.util.Locale.US, "%s の録音を閉じた: %s・%.1f 秒・大きさ 最大 %d・相手 %d・受け手 %d・取り方「%s」%s",
                L, res.file == null ? "ファイルなし" : io.github.kobaaiapps.tsumugi.core.RecName.safe(res.file.getName()), res.seconds, res.recPeak, res.downPeak, res.upPeak, how,
                res.note.isEmpty() ? "" : "・" + res.note));   // 書く途中・閉じる時の失敗の訳（Recorder が相手を伏せ済み・CallAudio と同じ形）
        return res;
    }

    /** 係の後始末・思わぬ例外の時: 残っている混ぜ場を外す（録音は閉じない＝次に起きた時に名前を直す）。 */
    static void releaseLive(String why) {
        VoipAudio v = LIVE;
        if (v != null) v.release(why);
    }

    /** 試し: 混ぜ場を持っているか（点検・記録用）。 */
    static boolean live() {
        return LIVE != null;
    }

    static int uidOfPackage(Context ctx, String pkg) {
        try {
            return ctx.getPackageManager().getPackageUid(pkg, 0);
        } catch (Throwable t) {
            return -1;
        }
    }
}
