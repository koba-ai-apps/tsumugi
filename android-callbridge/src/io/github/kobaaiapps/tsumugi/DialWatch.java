package io.github.kobaaiapps.tsumugi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.telecom.TelecomManager;
import android.util.Log;

import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;

/**
 * 折り返しの見張り（回線の電話・0.4）: 受け手からかけた通話の間だけ動く短い前面のサービス（specialUse・知らせ「つむぎ発信中（○○ から）」）。
 * shell の係が発信したら DialReceiver が起こす。係（Shizuku の UserService）の binder の死を見張り、係が消えたら
 * ①起こし直して「かけた通話（印）を切る」を頼む ②それも駄目ならアプリ自身が TelecomManager.endCall（ANSWER_PHONE_CALLS・用意の時に係が許しを付ける）。
 * 係が死んだ時は、係が切っていたかもしれないマイクも戻す。通話が終わったら（係の「済んだ通話」か、電話が通話中でなくなったら）止まる。
 * 前面にする前に止めると Android がアプリごと落とす＝止める側は want を下ろすだけ（TalkService と同じ形）。
 */
public final class DialWatch extends Service {
    static final String TAG = "BatonDial";
    private static final String CH = "dial";
    private static final int NOTE = 51, DONE_NOTE = 52;
    private static volatile boolean want;
    private static volatile DialWatch live;

    private final Handler h = new Handler(Looper.getMainLooper());
    private String id = "", pc = "", who = "";
    private IBinder bound;
    private boolean ended;
    private int idle;
    private final IBinder.DeathRecipient death = new IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            h.post(new Runnable() {
                @Override
                public void run() {
                    shellDied();
                }
            });
        }
    };

    static void start(Context c, String id, String pc, String who) {
        want = true;
        try {
            c.startForegroundService(new Intent(c, DialWatch.class).putExtra("id", id).putExtra("pc", pc).putExtra("who", who));
        } catch (RuntimeException e) {
            Log.w(TAG, "見張りを起こせない（" + e.getClass().getSimpleName() + "）");
        }
    }

    static void stop(Context c) {
        want = false;
        DialWatch s = live;
        if (s != null) s.stopSelf();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    private static void channel(Context c) {
        NotificationChannel ch = new NotificationChannel(CH, Txt.t("n_ch_dial"), NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.setShowBadge(false);
        ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
    }

    /** 発信中の知らせ（前面の知らせ・押すとアプリ）。 */
    private Notification note() {
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        Notification.Builder b = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_recv_note)
                .setContentTitle(Txt.f("n_dial_title", Lang.res(this).getString(R.string.app_name), pc))
                .setContentText(Words.outNote(pc, who))
                .setOngoing(true)
                .setLocalOnly(true);
        if (open != null) b.setContentIntent(PendingIntent.getActivity(this, 30, open, PendingIntent.FLAG_IMMUTABLE));
        return b.build();
    }

    /**
     * 言語が替わった（LineWait.langChanged から・主の糸）: 知らせの種類の名前を付け直し（作ってあった時だけ）、
     * 発信中の知らせが出ていれば今の言語で出し直す。見張り（係の binder・通話の様子）は替えない。
     */
    static void langChanged(Context c) {
        try {
            Context app = c.getApplicationContext();
            NotificationManager m = (NotificationManager) app.getSystemService(NOTIFICATION_SERVICE);
            if (m.getNotificationChannel(CH) != null) channel(app);
            DialWatch s = live;
            if (s != null && want) m.notify(NOTE, s.note());
        } catch (RuntimeException ignored) {
            // 出し直せなくても落とさない
        }
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null) {
            id = nz(i.getStringExtra("id"));
            pc = nz(i.getStringExtra("pc"));
            who = nz(i.getStringExtra("who"));
        }
        channel(this);
        Notification n = note();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTE, n);
        } catch (RuntimeException e) {
            Log.w(TAG, "見張りを前面にできない（" + e.getClass().getSimpleName() + "）");
            stopSelf();
            return START_NOT_STICKY;
        }
        live = this;
        if (!want) {   // 前面になる前に「止まって」が来ていた（通話がもう終わった）
            stopSelf();
            return START_NOT_STICKY;
        }
        bind(false);
        h.removeCallbacks(poll);
        h.postDelayed(poll, 3000);
        return START_NOT_STICKY;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** 係（Shizuku の UserService）を結んで、binder の死を見張る。again＝死んだ後の起こし直し（結べたら「かけた通話を切る」を頼む）。 */
    private void bind(final boolean again) {
        Shell.bind(this, 8000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    Log.w(TAG, "係を結べない（" + why + "）");
                    if (again) selfEnd();
                    return;
                }
                if (again) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            String r;
                            try {
                                r = Shell.call(b, BridgeService.T_ENDCALL, id);
                            } catch (Exception e) {
                                r = "error";
                            }
                            Log.i(TAG, "起こし直した係に切ってもらった: " + r);
                            if (r.equals("error")) h.post(new Runnable() {
                                @Override
                                public void run() {
                                    selfEnd();
                                }
                            });
                            else h.post(new Runnable() {
                                @Override
                                public void run() {
                                    stopSelf();
                                }
                            });
                        }
                    }, "dial-end").start();
                    return;
                }
                try {
                    b.linkToDeath(death, 0);
                    bound = b;
                } catch (Exception e) {
                    shellDied();   // 結んだ時にはもう死んでいた
                }
            }
        });
    }

    /** 係が死んだ（Shizuku が止まった・係が落ちた）＝置き去りの通話を作らない。 */
    private void shellDied() {
        if (ended || live != this) return;
        ended = true;
        Log.w(TAG, "係が消えた＝起こし直して、かけた通話を切ってもらう");
        Shell.forget();
        // 係が切っていたかもしれないマイクを戻す（このアプリの立場でも戻せる）
        try {
            ((AudioManager) getSystemService(AUDIO_SERVICE)).setMicrophoneMute(false);
        } catch (RuntimeException ignored) {
        }
        // もう通話中でない（係の 60 秒の用済みの終わりと重なった等）＝切る物が無い。起こし直さない
        if (!inCall()) {
            Log.i(TAG, "係が消えたが、もう通話中でない＝何もしない");
            stopSelf();
            return;
        }
        // 印が無い＝係に頼んでも「1つだけの通話」で見分けるしかない＝係に頼まず、話している時だけアプリが切る（selfEnd）
        if (id.isEmpty()) {
            selfEnd();
            return;
        }
        bind(true);
    }

    private boolean inCall() {
        try {
            TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
            return tm == null || tm.isInCall();
        } catch (RuntimeException e) {
            return true;   // 読めない時は「通話中かもしれない」で進む（切るかは selfEnd・係がもう一度確かめる）
        }
    }

    /**
     * 係に頼めない時の最後の手: アプリ自身が切る（Android 16 で効くかは実機で見る・失敗は記録だけ）。
     * TelecomManager.endCall は鳴っている着信を断る＝電話が話している（OFFHOOK＝鳴っている着信が無い）時だけ切る。
     */
    @SuppressWarnings("deprecation")
    private void selfEnd() {
        try {
            android.telephony.TelephonyManager t = (android.telephony.TelephonyManager) getSystemService(TELEPHONY_SERVICE);
            if (t == null || t.getCallState() != android.telephony.TelephonyManager.CALL_STATE_OFFHOOK) {
                Log.w(TAG, "アプリ自身は切らない（話している様子でない＝鳴っている着信を断らない）");
                stopSelf();
                return;
            }
            TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
            boolean ok = tm != null && tm.endCall();
            Log.w(TAG, "アプリ自身が切った: " + ok);
        } catch (RuntimeException e) {
            Log.w(TAG, "アプリ自身も切れない（" + e.getClass().getSimpleName() + "）");
        }
        stopSelf();
    }

    /** 電話が通話中でなくなったら止まる（係の「済んだ通話」が届かない時の逃げ道）。 */
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            boolean in;
            try {
                TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
                in = tm != null && tm.isInCall();
            } catch (RuntimeException e) {
                in = true;   // 読めない時は止まらない（係の知らせを待つ）
            }
            idle = in ? 0 : idle + 1;
            if (idle >= 2 && !ended) {
                stopSelf();
                return;
            }
            h.postDelayed(this, 3000);
        }
    };

    @Override
    public void onDestroy() {
        if (live == this) live = null;
        h.removeCallbacksAndMessages(null);
        IBinder b = bound;
        if (b != null) {
            try {
                b.unlinkToDeath(death, 0);
            } catch (RuntimeException ignored) {
            }
        }
        super.onDestroy();
    }

    /** 折り返しが終わった時の知らせ（Words.outNote・押すとアプリ）。DoneReceiver から。 */
    static void doneNote(Context c, String pc, String who, String right) {
        try {
            channel(c);
            Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            Notification.Builder b = new Notification.Builder(c, CH)
                    .setSmallIcon(R.drawable.ic_recv_note)
                    .setContentTitle(Words.outNote(pc, who))
                    .setContentText(right)
                    .setAutoCancel(true)
                    .setLocalOnly(true);
            if (open != null) b.setContentIntent(PendingIntent.getActivity(c, 31, open, PendingIntent.FLAG_IMMUTABLE));
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(DONE_NOTE, b.build());
        } catch (RuntimeException ignored) {
        }
    }
}
