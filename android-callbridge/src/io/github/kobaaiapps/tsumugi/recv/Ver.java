package io.github.kobaaiapps.tsumugi.recv;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * 版で分ける呼び出しは全部ここ（アプリの最低の版は 30＝Android 11。Gradle の検査が無いので、新しい部品を古い電話で呼ぶと落ちて初めて分かる）。
 * 受け手の役のほかの部品は、ここを通さずに 31 以上の部品を呼ばない。
 */
public final class Ver {
    private Ver() { }

    /** LINE の釦を押す見えない画面（PressActivity）の「裏から開いてよい」の印（14 から・13 以下は null＝印なしで送る）。 */
    public static android.os.Bundle balAllowed() {
        if (SDK < 34) return null;
        android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
        o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        return o.toBundle();
    }

    /**
     * SIM のどれかが鳴っているか（0.5.6・電話の着信の知らせの見分け）。電話網の側の様子（TelephonyManager.getCallStateForSubscription・31 から）で、
     * LINE など Telecom に自前の口を持つアプリの通話は数えない。読めない（30 以下・許しが無い・SIM の一覧が取れない）時は null。
     */
    public static Boolean simRinging(Context c) {
        if (SDK < 31) return null;
        try {
            android.telephony.SubscriptionManager sm = c.getSystemService(android.telephony.SubscriptionManager.class);
            android.telephony.TelephonyManager tm = c.getSystemService(android.telephony.TelephonyManager.class);
            if (sm == null || tm == null) return null;
            java.util.List<android.telephony.SubscriptionInfo> l = sm.getActiveSubscriptionInfoList();
            if (l == null || l.isEmpty()) return null;
            for (android.telephony.SubscriptionInfo s : l) {
                if (tm.createForSubscriptionId(s.getSubscriptionId()).getCallStateForSubscription()
                        == android.telephony.TelephonyManager.CALL_STATE_RINGING) return true;
            }
            return false;
        } catch (RuntimeException e) {   // 許しが無い（SecurityException）など
            return null;
        }
    }

    static final int SDK = Build.VERSION.SDK_INT;
    /** NetworkCapabilities.TRANSPORT_USB（31 で名前が付いた・値は 30 でも同じ）。 */
    private static final int TRANSPORT_USB = 8;

    /** 待ち受けの前面のサービス（14 以上は種類 specialUse・11〜13 は種類なし）。 */
    static void startWaitFg(Service s, int id, Notification n) {
        if (SDK >= 34) s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else s.startForeground(id, n);
    }

    /** 通話の前面のサービス（種類 microphone・Android 11 から）。 */
    static void startMicFg(Service s, int id, Notification n) {
        s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
    }

    /** 通話の係をマイクの種類で前面にできなかった時の逃げ道（前面にしてから止まる＝落ちない）。14 以上は specialUse・13 以下は種類なし。 */
    static void startPlainFg(Service s, int id, Notification n) {
        if (SDK >= 34) s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else s.startForeground(id, n);
    }

    /** 知らせを出せるか（13 以上は POST_NOTIFICATIONS の許しも）。 */
    static boolean notifAllowed(Context c) {
        if (SDK >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** 全画面の着信に使う人の切り替えがある（14 以上）。 */
    static boolean hasFullScreenSwitch() {
        return SDK >= 34;
    }

    static boolean fullScreenAllowed(Context c) {
        if (SDK < 34) return true;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.canUseFullScreenIntent();
    }

    static Intent fullScreenSettings(Context c) {
        if (SDK < 34) return null;
        return new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + c.getPackageName()));
    }

    /** 音の出口: true＝スピーカー・false＝受話口（31 以上は setCommunicationDevice・30 は setSpeakerphoneOn）。 */
    static void speaker(AudioManager am, boolean on) {
        if (SDK >= 31) {
            if (!on) {
                am.clearCommunicationDevice();
                return;
            }
            for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    am.setCommunicationDevice(d);
                    return;
                }
            }
        } else {
            setSpeakerOld(am, on);
        }
    }

    @SuppressWarnings("deprecation")
    private static void setSpeakerOld(AudioManager am, boolean on) {
        am.setSpeakerphoneOn(on);
    }

    // ---- アプリの言語（2026-11-28・設計メモ（非公開） の 4）: 13 から Android のアプリごとの言語（LocaleManager）・12 以下はアプリの中（Lang）

    /** アプリごとの言語の仕組みがあるか（33＝Android 13 から）。 */
    public static boolean appLocales() {
        return SDK >= 33;
    }

    /** 13 以上: 今のアプリの言語（"ja"・"en"・自動は ""）。電話の設定から替えられても、ここが正。12 以下は ""。 */
    public static String appLang(Context c) {
        if (SDK < 33) return "";
        try {
            android.os.LocaleList l = c.getSystemService(android.app.LocaleManager.class).getApplicationLocales();
            return l.isEmpty() ? "" : l.get(0).getLanguage();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 13 以上: アプリの言語を替える（"" で自動に戻す）。Android が覚えて、画面を作り直す。替えられなければ false。 */
    public static boolean setAppLang(Context c, String tag) {
        if (SDK < 33) return false;
        try {
            c.getSystemService(android.app.LocaleManager.class).setApplicationLocales(
                    tag.isEmpty() ? android.os.LocaleList.getEmptyLocaleList() : android.os.LocaleList.forLanguageTags(tag));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 今の既定の網で中継へ繋いでよいか（Wi-Fi・有線・VPN・USB の網は可・モバイル通信だけは不可）。 */
    static boolean okNet(NetworkCapabilities nc) {
        if (nc == null) return false;
        return nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || nc.hasTransport(TRANSPORT_USB);
    }
}
