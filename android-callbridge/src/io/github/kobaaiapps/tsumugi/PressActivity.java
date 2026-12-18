package io.github.kobaaiapps.tsumugi;

import android.app.Activity;
import android.app.PendingIntent;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import io.github.kobaaiapps.tsumugi.core.VoipNote;

/**
 * LINE の［応答］を押すためだけの、見えない一瞬の画面（設計メモ（非公開） の 4）。
 * Android 16 は、画面を持たない係（shell）が送った「画面を開く釦」（LINE の応答は通話の画面を開く事がある）を、裏から開く縛りで止める
 * （shell の START_ACTIVITIES_FROM_BACKGROUND も効かない・2026-11-25 エミュレーター baton36 で確かめた）。
 * そこで係が `am start` でこの画面を開き、画面を持ったつむぎが、見張り（LineSpy）の今の知らせから釦を選んで「裏から開いてよい」の印を付けて押し、すぐ閉じる。
 * 開けるのは DUMP を持つ者（shell）だけ（manifest）。押すのは表（core/VoipApps）の取り次いでよいアプリの通話の知らせの、応答・拒否・終了だけ。
 */
public final class PressActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String key = getIntent().getStringExtra("key");
        String role = getIntent().getStringExtra("role");
        press(key, role);   // 押せたかは係が知らせの替わりで確かめる（ここの結果は画面の「最後の着信」に書かない）
        finish();
        overridePendingTransition(0, 0);
    }

    private String press(String key, String role) {
        LineSpy spy = LineSpy.live();
        if (spy == null || key == null || role == null) return "nospy";
        StatusBarNotification[] all;
        try {
            all = spy.getActiveNotifications();
        } catch (Throwable t) {
            return "noread";
        }
        if (all == null) return "noread";
        for (StatusBarNotification sbn : all) {
            if (sbn == null || !key.equals(sbn.getKey())) continue;
            // 段4-0: 表の行で、見分け方を確かめた（取り次いでよい）アプリの知らせだけ押す（LINE・0.5.14 から WhatsApp・Telegram・試しは表の行の偽の通話アプリ）
            io.github.kobaaiapps.tsumugi.core.VoipApps.App app = LineSpy.appOf(this, sbn.getPackageName());
            if (app == null || !app.ready() || !LineSpy.watch(this, app)) continue;   // 0.5.14（監査1巡目 班A 軽微）: 入にした行だけ
            VoipNote v = LineSpy.of(sbn);
            // 押す直前の今の知らせでもう一度（文がビデオに替わった・音声と分からなくなった着信へは出ない・0.5.7 監査・0.5.14 から行ごとの決まり）
            if ("answer".equals(role) && !v.bridgeable(app)) return "notvoice";
            PendingIntent[] p = LineSpy.pisOf(sbn.getNotification(), v);
            int i = "answer".equals(role) ? 0 : "decline".equals(role) ? 1 : "hangup".equals(role) ? 2 : -1;
            if (i < 0 || p[i] == null) return "nobutton";
            try {
                p[i].send(this, 0, null, null, null, null, io.github.kobaaiapps.tsumugi.recv.Ver.balAllowed());
                return "ok";
            } catch (Throwable t) {
                return "fail";
            }
        }
        return "nonote";
    }
}
