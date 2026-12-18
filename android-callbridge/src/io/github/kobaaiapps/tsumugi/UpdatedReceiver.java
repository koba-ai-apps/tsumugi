package io.github.kobaaiapps.tsumugi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import io.github.kobaaiapps.tsumugi.core.AutoStart;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;

/**
 * 版を上げた直後（MY_PACKAGE_REPLACED＝システムだけが送る知らせ）に、回線の役なら shell の係を1回起こして点検させる。
 * Xiaomi の OS は版を上げた時に「自動起動」を切ることがあり（2026-11-22 回線の電話）、切れると着信で起きられない＝その時だけ知らせを1つ出す。
 * 常駐はしない（係は点検の後 60 秒で自分で終わる）。点検の答えは画面と同じ所（prefs の diag）に残す＝画面を開くと赤で出る。
 * 受け手の役の起こし直しは recv/BootReceiver（同じ知らせを別に受ける）。
 */
public final class UpdatedReceiver extends BroadcastReceiver {
    private static final String CH = "autostart";
    private static final int NOTE = 40;
    private static final long BIND_WAIT_MS = 8000;   // 起きた直後は Shizuku の binder が少し遅れて届く

    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
        final Context app = c.getApplicationContext();
        if (Build.VERSION.SDK_INT < 34 || !shizukuInstalled(app)) return;   // 回線の役でない電話（MainActivity.lineRole と同じ見方）
        // 通話中は結ばない（結ぶと版の違う古い係を Shizuku が止める＝話している通話を切ってしまう）。分からない時も見送る＝画面を開いた時に点検する
        if (!idle(app)) return;
        final PendingResult pr = goAsync();
        Shell.bind(app, BIND_WAIT_MS, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {   // Shizuku が動いていない・許しが無い＝点検できない（画面を開いた時に用意の札が出る）
                    pr.finish();
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            // 0.5.8: 新しい版の係へ「回線の電話で話した通話もつむぎが録る」を伝える（入なら録音アプリを休ませたままにする）
                            if (RecMode.on(app)) {
                                LineSpy.sync(app);
                                Shell.call(b, BridgeService.T_RECALL, RecMode.conf(app));
                            }
                            String d = Shell.call(b, BridgeService.T_DIAG);
                            Store.prefs(app).edit().putString("diag", d).putLong(KEY_DIAG_VER, installedAt(app)).apply();
                            if (AutoStart.OFF.equals(AutoStart.fromDiag(d))) note(app);
                        } catch (Exception ignored) {
                            Shell.forget();
                        } finally {
                            pr.finish();
                        }
                    }
                }, "updated").start();
            }
        });
    }

    /** 点検した時の版（入れた時刻）を覚える印。画面を開いた時に今の版と違えば点検し直す（この知らせが届かない機種の戻り道）。 */
    static final String KEY_DIAG_VER = "diag_ver";

    static long installedAt(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    private static boolean idle(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            return tm != null && tm.getCallState() == TelephonyManager.CALL_STATE_IDLE;
        } catch (RuntimeException e) {   // 電話の状態の許しが無い等
            return false;
        }
    }

    private static boolean shizukuInstalled(Context c) {
        try {
            c.getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** 自動起動の設定の頁（Xiaomi の自動起動の画面・開けない機種はアプリ情報）。 */
    static Intent settings(Context c) {
        Intent auto = new Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity");
        if (auto.resolveActivity(c.getPackageManager()) != null) return auto;
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    private static void channel(NotificationManager m) {
        m.createNotificationChannel(new NotificationChannel(CH, Txt.t("n_ch_autostart"), NotificationManager.IMPORTANCE_DEFAULT));
    }

    /** 言語が替わった（LineWait.langChanged から）: 知らせの種類の名前を今の言語で付け直す（作ってあった時だけ）。 */
    static void langChanged(Context c) {
        try {
            NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (m.getNotificationChannel(CH) != null) channel(m);
        } catch (RuntimeException ignored) {
        }
    }

    /** 「新しくした時に自動起動が切れました」の知らせ（押すとアプリ情報の頁＝Xiaomi の画面は外から開けない機種があり、知らせからは失敗が見えない）。 */
    static void note(Context c) {
        try {
            NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            channel(m);
            Intent open = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Notification n = new Notification.Builder(c, CH)
                    .setSmallIcon(R.drawable.ic_recv_alert)
                    .setContentTitle(Words.autostartNoteTitle(Lang.res(c).getString(R.string.app_name)))
                    .setContentText(Words.autostartNoteText())
                    .setContentIntent(PendingIntent.getActivity(c, 40, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                    .setAutoCancel(true)
                    .setLocalOnly(true)
                    .build();
            m.notify(NOTE, n);
        } catch (RuntimeException ignored) {   // 知らせの許しが無い等（画面を開けば赤で出る）
        }
    }
}
