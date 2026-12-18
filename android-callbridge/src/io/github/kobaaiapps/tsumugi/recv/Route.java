package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;

/**
 * 通話の音の道（ここだけで切り替える）: 通話の形（MODE_IN_COMMUNICATION）・音の持ち主（audio focus）・出口（受話口／スピーカー）。
 * 始めは受話口。終わったら必ず元へ戻す。Bluetooth の耳当ては次の版でここに足す（今は Android の既定の道に任せる）。
 */
final class Route {
    private Route() { }

    static final AudioAttributes VOICE = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();
    private static AudioFocusRequest focus;
    private static boolean on, speaker;

    private static AudioManager am(Context c) {
        return (AudioManager) c.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
    }

    static synchronized void begin(Context c) {
        if (on) return;
        AudioManager a = am(c);
        on = true;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(VOICE).build();
        a.requestAudioFocus(focus);
        a.setMode(AudioManager.MODE_IN_COMMUNICATION);
        speaker = false;
        Ver.speaker(a, false);
    }

    /** 出口: true＝スピーカー・false＝受話口。 */
    static synchronized void setSpeaker(Context c, boolean s) {
        if (!on) return;
        speaker = s;
        Ver.speaker(am(c), s);
        RecvLog.add(c, s ? "スピーカーにした" : "受話口にした");
    }

    static synchronized boolean speaker() {
        return speaker;
    }

    /** 自分（通話の係）が通話の形にしている間（＝MODE_IN_COMMUNICATION は自分の物＝話し中かは席で見る）。 */
    static synchronized boolean active() {
        return on;
    }

    static synchronized void end(Context c) {
        if (!on) return;
        on = false;
        AudioManager a = am(c);
        Ver.speaker(a, false);
        if (focus != null) a.abandonAudioFocusRequest(focus);
        focus = null;
        a.setMode(AudioManager.MODE_NORMAL);
        speaker = false;
    }
}
