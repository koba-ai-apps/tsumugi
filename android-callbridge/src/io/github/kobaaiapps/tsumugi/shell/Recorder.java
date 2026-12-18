package io.github.kobaaiapps.tsumugi.shell;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import io.github.kobaaiapps.tsumugi.core.Pcm;

/**
 * 録音を1本のファイルに書く（16kHz・モノラル → Opus 32kbps の OGG＝今の通話録音アプリと同じ形）。
 * 置き場は今までと同じ /sdcard/Recordings/Calls/。名前は YYYY-MM-DD_HHMMSS_<アプリ>_<相手の名前>_<番号>_in.ogg（録音アプリの型・core/RecName）。
 * 11/25 までは名前も番号も入れなかった（使う人の決めで相手を入れた）。頭が日付のまま＝古い録音を消す台本・文字起こしがそのまま使える。
 * 書いている間は名前の後ろに .part を付け、閉じてから外す（文字起こしが書きかけを拾わない）。
 * Opus の部品を開けない時は WAV で書く（録れないよりまし・記録に残す）。
 */
final class Recorder {
    static final File DIR = new File("/sdcard/Recordings/Calls");
    private static final int BITRATE = 32000;

    private final File part;
    private File done;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;
    private boolean muxing;
    private RandomAccessFile wav;
    private long samples;
    private int peak;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    String note = "";

    /** 失敗の字（道を含むことがある）から名前と番号の所を除く（記録に番号・相手を書かない・査読 重要1）。 */
    private String scrub(String s) {
        return s == null || mid.isEmpty() ? s : s.replace(mid, "…");
    }

    private volatile String mid;
    private final String stamp, dir;

    /** mid＝RecName.mid（アプリ・名前・番号）。dir＝in／out。 */
    Recorder(long startMs, String mid, String dir) {
        this.mid = mid == null ? "" : mid;
        this.dir = dir;
        this.stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(new Date(startMs));
        DIR.mkdirs();
        String base = stamp + "_" + this.mid + "_" + dir;
        File f;
        try {
            MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, Pcm.RATE, 1);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Pcm.FRAME * 2 * 4);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            done = new File(DIR, base + ".ogg");
            f = new File(DIR, base + ".ogg.part");
            muxer = new MediaMuxer(f.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG);
        } catch (Throwable t) {
            note = "Opus で書けないので WAV にした: " + scrub(ShellEnv.cause(t));
            release();
            done = new File(DIR, base + ".wav");
            f = new File(DIR, base + ".wav.part");
            try {
                wav = new RandomAccessFile(f, "rw");
                wav.setLength(0);
                wav.write(new byte[44]);
            } catch (Throwable t2) {
                note += "・WAV も開けない: " + scrub(ShellEnv.cause(t2));
                wav = null;
            }
        }
        part = f;
    }

    synchronized void write(short[] pcm, int n) {
        int p = Pcm.peak(pcm, n);
        if (p > peak) peak = p;
        try {
            if (wav != null) {
                ByteBuffer b = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
                b.asShortBuffer().put(pcm, 0, n);
                wav.write(b.array());
                samples += n;
                return;
            }
            if (codec == null) return;
            int off = 0, spins = 0;
            while (off < n && spins++ < 200) {
                int idx = codec.dequeueInputBuffer(10_000);
                if (idx >= 0) {
                    ByteBuffer b = codec.getInputBuffer(idx);
                    b.clear();
                    int k = Math.min(n - off, b.remaining() / 2);
                    b.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, off, k);
                    codec.queueInputBuffer(idx, 0, k * 2, samples * 1_000_000L / Pcm.RATE, 0);
                    off += k;
                    samples += k;
                }
                drain(false);
            }
        } catch (Throwable t) {
            if (note.isEmpty()) note = "書いている途中で失敗: " + scrub(ShellEnv.cause(t));
        }
    }

    private void drain(boolean end) {
        int waits = 0;
        while (true) {
            int idx = codec.dequeueOutputBuffer(info, end ? 20_000 : 0);
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxing) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxing = true;
                }
            } else if (idx >= 0) {
                ByteBuffer b = codec.getOutputBuffer(idx);
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (!config && info.size > 0 && muxing) muxer.writeSampleData(track, b, info);
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(idx, false);
                if (eos) return;
            } else if (!end || ++waits > 100) {
                return;
            }
        }
    }

    /**
     * 0.5.8（RecAll）: 閉じた時に付ける名前の中ほどを替える（録り始めに相手の名前・番号がまだ届いていなかった時）。日付・in／out・形は替えない。
     * 書いている間の名前（.part）は替えない（閉じる時にこの名前で付ける）。
     */
    synchronized void retitle(String newMid) {
        if (newMid == null || newMid.equals(mid) || done == null) return;
        String n = done.getName();
        String ext = n.substring(n.lastIndexOf('.'));
        done = new File(DIR, stamp + "_" + newMid + "_" + dir + ext);
        mid = newMid;
    }

    /** 閉じて名前を付け直す。録れた物が無ければ消して null。返すのは出来たファイル。 */
    synchronized File close() {
        try {
            if (wav != null) {
                wavHead(wav, samples * 2);
                wav.close();
                wav = null;
            } else if (codec != null) {
                for (int i = 0; i < 50; i++) {
                    int idx = codec.dequeueInputBuffer(20_000);
                    if (idx >= 0) {
                        codec.queueInputBuffer(idx, 0, 0, samples * 1_000_000L / Pcm.RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        break;
                    }
                    drain(false);
                }
                drain(true);
                if (muxing) muxer.stop();
            }
        } catch (Throwable t) {
            if (note.isEmpty()) note = "閉じる時に失敗: " + scrub(ShellEnv.cause(t));
        }
        release();
        if (samples == 0 || !part.exists() || part.length() == 0) {
            part.delete();
            return null;
        }
        File to = free(done);
        return part.renameTo(to) ? to : part;
    }

    /** 同じ名前がもうあれば（録音アプリが同じ秒に作った等）上書きせず、名前の後ろに b・c… を付ける。 */
    private static File free(File want) {
        File f = want;
        String n = want.getName();
        int dot = n.lastIndexOf('.');
        for (char c = 'b'; f.exists() && c <= 'z'; c++) f = new File(DIR, n.substring(0, dot) + c + n.substring(dot));
        return f;
    }

    private static void wavHead(RandomAccessFile w, long bytes) throws java.io.IOException {
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes()).putInt((int) (36 + bytes)).put("WAVE".getBytes()).put("fmt ".getBytes())
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(Pcm.RATE).putInt(Pcm.RATE * 2)
                .putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt((int) bytes);
        w.seek(0);
        w.write(h.array());
    }

    private void release() {
        try { if (codec != null) codec.stop(); } catch (Throwable ignored) { }
        try { if (codec != null) codec.release(); } catch (Throwable ignored) { }
        try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
        codec = null;
        muxer = null;
    }

    synchronized double seconds() {
        return samples / (double) Pcm.RATE;
    }

    synchronized int peak() {
        return peak;
    }

    /** 前の回が書きかけで死んで残した .part を、聞ける名前に直す（OGG は途中までなら聞ける）。 */
    static int adoptParts() {
        int n = 0;
        File[] fs = DIR.listFiles();
        if (fs == null) return 0;
        for (File f : fs) {
            String name = f.getName();
            if (!name.endsWith(".part")) continue;
            // 2 分以内に書かれた物は、版の違う前の係がまだ書いている（閉じている）最中かもしれない＝触らない（次に起きた時に直す・監査 2026-11-25）
            if (System.currentTimeMillis() - f.lastModified() < 120_000) continue;
            if (f.length() <= 44) {
                f.delete();
                continue;
            }
            if (name.endsWith(".wav.part")) {
                // WAV は閉じる時に頭（長さ）を書く作り＝途中で死んだ物は頭が空なので、今の大きさから書き足す
                try (RandomAccessFile w = new RandomAccessFile(f, "rw")) {
                    wavHead(w, f.length() - 44);
                } catch (Exception e) {
                    continue;
                }
            }
            File to = new File(DIR, name.substring(0, name.length() - 5));
            if (!to.exists() && f.renameTo(to)) n++;
        }
        return n;
    }
}
