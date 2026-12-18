package io.github.kobaaiapps.tsumugi;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 試し: 「QR で PC を足す」の頁で、カメラが読んだ物として字を入れる（adb・shell からだけ＝manifest で DUMP の許し）。
 *   am broadcast -n io.github.kobaaiapps.tsumugi/.QrTextReceiver --es b64 <QR の字の base64url>
 * 写している最中（カメラの頁が開いている）だけ効く＝結果 -1。写していなければ 0。入れた後は読めた時と同じ道。
 */
public final class QrTextReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!io.github.kobaaiapps.tsumugi.core.FromShell.ok(i.getFlags())) return;   // DUMP を持つ別のアプリからは受けない（監査 2026-11-23 #5）
        if (!TestBuild.ON && !io.github.kobaaiapps.tsumugi.core.Defaults.TEST_RECEIVERS) return;   // 試験用に組んだ版だけ（private/defaults.properties の test.receivers＝on の組み方は、そうでない版でも通す）
        String b = i.getStringExtra("b64");
        String s = null;
        try {
            if (b != null && b.length() <= 600) s = new String(Base64.getUrlDecoder().decode(b), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            s = null;
        }
        boolean took = s != null && QrCam.inject(s);
        setResultCode(took ? Activity.RESULT_OK : 0);
        setResultData(took ? "ok" : "noscan");
    }
}
