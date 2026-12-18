package io.github.kobaaiapps.tsumugi.recv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;

import io.github.kobaaiapps.tsumugi.Lang;
import io.github.kobaaiapps.tsumugi.R;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * 受け手の役の知らせ（3つの通り道）: 待ち受け（静か）・着信（重要度 高・全画面）・通話中（静か）。
 * 着信の知らせは通話の形（CallStyle・CATEGORY_CALL）にしない（回線の電話の通話録音アプリが通話と見て録り始めるのを避ける）。
 * 知らせの［出る］は必ず画面を開く形（PendingIntent.getActivity）＝マイクの係は画面から始める（Android 11 から裏で始めた係はマイクを使えない）。
 * 字は今の言語（Txt・Lang.res）。言語が替わったら langChanged（Lang.changed から）。
 */
public final class Notes {
    private Notes() { }

    static final int WAIT = 41, RING = 42, TALK = 43, STOPPED = 44, MISSED = 45;
    private static final String CH_WAIT = "recv_wait", CH_RING = "recv_ring", CH_TALK = "recv_talk", CH_ALERT = "recv_alert",
            CH_MISSED = "recv_missed";
    private static final int IMM = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;

    static NotificationManager nm(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    static void channels(Context c) {
        NotificationManager m = nm(c);
        NotificationChannel w = new NotificationChannel(CH_WAIT, Txt.t("n_ch_wait"), NotificationManager.IMPORTANCE_LOW);
        w.setShowBadge(false);
        w.setSound(null, null);
        w.enableVibration(false);
        NotificationChannel r = new NotificationChannel(CH_RING, Txt.t("n_ch_ring"), NotificationManager.IMPORTANCE_HIGH);
        r.setSound(null, null);           // 呼び出し音と振動は Ringer が鳴らす（止める時機をこちらで持つ）
        r.enableVibration(false);
        r.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        r.setShowBadge(false);
        NotificationChannel t = new NotificationChannel(CH_TALK, Txt.t("n_ch_talk"), NotificationManager.IMPORTANCE_LOW);
        t.setShowBadge(false);
        t.setSound(null, null);
        t.enableVibration(false);
        NotificationChannel a = new NotificationChannel(CH_ALERT, Txt.t("n_ch_alert"), NotificationManager.IMPORTANCE_DEFAULT);
        a.setShowBadge(true);
        // 出られなかった着信（2 分だけ［折り返す］）。鳴り止んだ後に出す＝音も振動も鳴らさない（見えるだけ）
        NotificationChannel mi = new NotificationChannel(CH_MISSED, Txt.t("n_ch_missed"), NotificationManager.IMPORTANCE_DEFAULT);
        mi.setSound(null, null);
        mi.enableVibration(false);
        mi.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        m.createNotificationChannel(w);
        m.createNotificationChannel(r);
        m.createNotificationChannel(t);
        m.createNotificationChannel(a);
        m.createNotificationChannel(mi);
    }

    /**
     * 言語が替わった（Lang.changed から・主の糸）: 知らせの種類の名前を今の言語で付け直し（作ってあった時だけ＝受け手の役を使っていない電話に種類を増やさない）、
     * 出ている待ち受けの知らせを今の言語で出し直す（係が動いていなければ何もしない）。係は止めない・繋ぎ直さない。
     */
    public static void langChanged(Context c) {
        try {
            Context app = c.getApplicationContext();
            if (nm(app).getNotificationChannel(CH_WAIT) != null) channels(app);
            RecvService.noteState(Recv.state(app));
        } catch (RuntimeException ignored) {
            // 出し直せなくても落とさない（次に出す時に今の言語になる）
        }
    }

    /** 出られなかった着信（話した後も）の知らせ（head＝Words.lingerHead・［折り返す］＝必ず画面を開く形・sec で自分で消える）。通話の形にはしない。 */
    static void showMissed(Context c, String head, String line, long sec) {
        Intent i = new Intent(c, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent r = new Intent(c, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(RingActivity.EXTRA_REDIAL, true);
        Notification n = new Notification.Builder(c, CH_MISSED)
                .setSmallIcon(R.drawable.ic_recv_note)
                .setContentTitle(head)
                .setContentText(Txt.f("n_missed_text", line, sec / 60))
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .setTimeoutAfter(sec * 1000)
                .setContentIntent(PendingIntent.getActivity(c, 15, i, IMM))
                .addAction(new Notification.Action.Builder((Icon) null, Txt.t("r_call_back"), PendingIntent.getActivity(c, 16, r, IMM)).build())
                .build();
        nm(c).notify(MISSED, n);
    }

    static void cancelMissed(Context c) {
        nm(c).cancel(MISSED);
    }

    /** 待ち受けの係を裏から起こせなかった（Android 12 以上で電池の最適化の内にいる時など）＝普通の知らせで「開いて」と頼む（押すとアプリが開いて起こし直す）。 */
    static void showStopped(Context c) {
        try {
            channels(c);
            Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            Notification.Builder b = new Notification.Builder(c, CH_ALERT)
                    .setSmallIcon(R.drawable.ic_recv_alert)
                    .setContentTitle(Txt.f("n_stopped_title", app(c)))
                    .setContentText(Txt.t("n_stopped_text"))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)   // 15 分ごとに出し直しても、音は最初の1回だけ
                    .setLocalOnly(true);
            if (open != null) b.setContentIntent(PendingIntent.getActivity(c, 14, open, IMM));
            nm(c).notify(STOPPED, b.build());
        } catch (RuntimeException ignored) {
            // 知らせを出せない（許しが無い）時は記録だけ
        }
    }

    static void cancelStopped(Context c) {
        nm(c).cancel(STOPPED);
    }

    private static String app(Context c) {
        return Lang.res(c).getString(R.string.app_name);
    }

    /** 待ち受けの知らせ（押すとアプリの画面）。 */
    static Notification waiting(Context c, String state) {
        String text;
        if (Recv.UP.equals(state) || Recv.DIRECT.equals(state)) text = Txt.t("n_wait_up");
        else if (Recv.WAIT.equals(state)) text = Txt.t("n_wait_wifi");
        else text = Txt.t("n_wait_down");
        Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        Notification.Builder b = new Notification.Builder(c, CH_WAIT)
                .setSmallIcon(R.drawable.ic_recv_wait)   // 受話器にすると着歴に見える（2026-11-25）＝受話器は鳴る・通話中・出られなかった・発信だけ
                .setContentTitle(Txt.f("n_wait_title", app(c)))
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)   // 0.5.12: 出し直し（Recv.renote・状態の替わり）で鳴らさない（「待ち受け」の通り道の音を人が上げていても・監査）
                .setLocalOnly(true);
        if (open != null) b.setContentIntent(PendingIntent.getActivity(c, 10, open, IMM));
        return b.build();
    }

    private static PendingIntent ringScreen(Context c, boolean answer) {
        Intent i = new Intent(c, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (answer) i.putExtra(RingActivity.EXTRA_ANSWER, true);
        return PendingIntent.getActivity(c, answer ? 12 : 11, i, IMM);
    }

    private static PendingIntent cut(Context c) {
        return PendingIntent.getBroadcast(c, 13, new Intent(c, RecvReceiver.class).setAction(RecvReceiver.CUT), IMM);
    }

    /** 着信の知らせ（全画面・鍵がかかっていても画面が点いて出る）。who＝誰から・line＝回線の名前。 */
    static void showRing(Context c, String who, String line) {
        PendingIntent full = ringScreen(c, false);
        Notification n = new Notification.Builder(c, CH_RING)
                .setSmallIcon(R.drawable.ic_recv_note)
                .setContentTitle(Words.whoShow(who))
                .setContentText(Txt.f("r_call_to", line))
                .setOngoing(true)
                .setAutoCancel(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .setContentIntent(full)
                .setFullScreenIntent(full, true)
                .addAction(new Notification.Action.Builder((Icon) null, Txt.t("r_decline"), cut(c)).build())
                .addAction(new Notification.Action.Builder((Icon) null, Txt.t("r_answer"), ringScreen(c, true)).build())
                .build();
        nm(c).notify(RING, n);
    }

    static void cancelRing(Context c) {
        nm(c).cancel(RING);
    }

    /** 通話中の知らせ（通話の係の前面の知らせ・押すと通話中の画面）。 */
    static Notification talk(Context c, String who) {
        return new Notification.Builder(c, CH_TALK)
                .setSmallIcon(R.drawable.ic_recv_note)
                .setContentTitle(who == null || who.isEmpty() ? Txt.t("n_talk_title") : Words.whoShow(who))
                .setContentText(Txt.f("n_talk_text", app(c)))
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .setContentIntent(ringScreen(c, false))
                .addAction(new Notification.Action.Builder((Icon) null, Txt.t("r_hang_up"), cut(c)).build())
                .build();
    }
}
