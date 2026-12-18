package io.github.kobaaiapps.tsumugi.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** アプリの中だけの受け口（manifest で exported=false）: 待ち受けの目覚まし・知らせの［切る］。 */
public final class RecvReceiver extends BroadcastReceiver {
    static final String ALARM = "io.github.kobaaiapps.tsumugi.recv.ALARM", CUT = "io.github.kobaaiapps.tsumugi.recv.CUT";

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (ALARM.equals(a)) RecvService.alarm(c.getApplicationContext());
        else if (CUT.equals(a)) Call.cut(c.getApplicationContext());
    }
}
