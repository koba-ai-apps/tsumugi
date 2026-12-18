package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

/**
 * 呼び出し音（既定の着信音・音の種類は着信＝マナーモードなら鳴らない）と振動（消音のモードなら震えない）。主の糸から呼ぶ。
 * 鳴らす所はここだけ（後で Android の自前の通話の仕組みへ差し込む時も、ここを替える）。
 */
final class Ringer {
    private Ringer() { }

    private static final AudioAttributes RING = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();
    private static Ringtone tone;
    private static Vibrator vib;

    @SuppressWarnings("deprecation")
    static void start(Context c) {
        stop();
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try {
            Ringtone r = RingtoneManager.getRingtone(c, Settings.System.DEFAULT_RINGTONE_URI);
            if (r != null) {
                r.setAudioAttributes(RING);
                r.setLooping(true);
                r.play();
                tone = r;
            }
        } catch (RuntimeException e) {
            RecvLog.add(c, "呼び出し音を鳴らせない（" + e.getClass().getSimpleName() + "）");
        }
        if (am != null && am.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return;
        Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
        if (v != null && v.hasVibrator()) {
            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 900, 700}, 1), RING);
            vib = v;
        }
    }

    static void stop() {
        if (tone != null) {
            try {
                tone.stop();
            } catch (RuntimeException ignored) {
            }
            tone = null;
        }
        if (vib != null) {
            vib.cancel();
            vib = null;
        }
    }
}
