package io.github.kobaaiapps.tsumugi;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * shell の係から「受け手からの折り返しで発信した」を受けて、折り返しの見張り（DialWatch）を起こす（0.4）。
 * manifest で DUMP の許しを求めている＝送れるのは shell（係）だけ。extras: id＝通話の印（TC@N）・pc＝受け手の名前・who＝相手の名前か下4桁（番号は来ない）。
 */
public final class DialReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!io.github.kobaaiapps.tsumugi.core.FromShell.ok(i.getFlags())) return;   // DUMP を持つ別のアプリからは受けない（監査 2026-11-23 #5）
        String id = i.getStringExtra("id"), pc = i.getStringExtra("pc"), who = i.getStringExtra("who");
        DialWatch.start(c.getApplicationContext(), cut(id, 32), cut(pc, 32), cut(who, 40));
        setResultCode(Activity.RESULT_OK);
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }
}
