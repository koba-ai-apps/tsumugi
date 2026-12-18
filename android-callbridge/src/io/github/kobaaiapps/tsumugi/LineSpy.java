package io.github.kobaaiapps.tsumugi;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.VoipNote;
import io.github.kobaaiapps.tsumugi.core.Where;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;

/**
 * LINE の見張り（設計メモ（非公開） の 2）: Android の「知らせを読む係」。決めたアプリ（LINE）の通話の知らせが出た・替わった・消えたのたびに、
 * 写し（VoipNote）と釦（応答・拒否・終了の PendingIntent）を shell の係へ渡す（T_VNOTE）。着信なら続けて T_VOIP で取り次ぎを頼む。
 * Android 16 の shell は知らせの一覧を読めない（ACCESS_NOTIFICATIONS を持たない・2026-11-25 エミュレーターで確かめた）＝係はこの写しだけを見る。
 * 見るのは決めたアプリの通話の知らせだけ（それ以外は1行目で捨てる）。中身は記録に書かない・係へ渡すだけ（係は受け手へ名前だけ出す）。
 * 段4-0（0.5.13）: 決めたアプリ＝表 core/VoipApps の行のうち入にした物（LINE＝⚙ の「LINE の着信も回す」・ほかは既定で切）。
 * 見分け方を確かめていない行（LINE 以外）は、係へ渡しても係が鳴らさない（重なりの決まり＝回線の電話がそのアプリで話している間は LINE も取り次がない、には使う）。
 * 入れるのは ⚙ の「LINE の着信も回す」（apply）: 部品を有効にして、係が cmd notification allow_listener で許す。切にしたら許しを外し、部品も止める。
 */
public final class LineSpy extends NotificationListenerService {
    private static final long BIND_WAIT_MS = 4000;
    /** 係へ渡す順を守る1本の糸（出た → 消えた の順が入れ替わらない）。 */
    private static final ExecutorService ONE = Executors.newSingleThreadExecutor();

    /**
     * 係へ通話の知らせとして渡した鍵（消えた・通話でない知らせに替わった時だけ「消えた」を渡す＝LINE のメッセージの知らせが消えるたびに係を起こさない・
     * 同じ鍵で不在着信などに差し替わった時も係の控えが古いまま残らない＝コードの査読 重要5・6）。
     */
    private static final java.util.Set<String> SENT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 0.5.9: 鳴っている LINE の知らせの鍵ごとに、最初に決めた繋ぐ先（回線の電話が外の時に絞った字）。知らせが消えたら忘れる。 */
    private static final java.util.Map<String, String> DECIDED = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        final Context c = getApplicationContext();
        if (!mine(c, sbn)) return;
        final Job j = jobOf(c, sbn);
        if (j != null) send(c, j);
    }

    /** 1件の知らせを係へ渡す仕事（通話でない知らせに替わった鍵は「消えた」・受け手が居なければ渡さない＝null）。 */
    private static Job jobOf(final Context c, StatusBarNotification sbn) {
        final VoipNote v = of(sbn);
        final String key = sbn.getKey();
        if (v.kind() == VoipNote.Kind.NONE) {
            DECIDED.remove(key);
            if (!SENT.remove(key)) return null;   // 通話の知らせが通話でない知らせに替わった
            final String json = Json.write(Json.obj("key", key, "gone", true));
            return new Job() {
                @Override
                public void run(IBinder b) throws Exception {
                    Shell.callNote(b, json, null, null, null);
                }
            };
        }
        // 段4-0: 表の行（mine が通した物＝必ずある）。その行の取り次ぎの入り切り
        final VoipApps.App app = appOf(c, sbn.getPackageName());
        if (app == null) return null;
        final boolean on = bridgeOn(c, app);
        // 0.5.9 ①: 回線の電話が外（許可した Wi-Fi に居ない）なら、「回線の電話が外の時も鳴らす」にした繋ぐ先だけへ（SIM の RingReceiver と同じ・設計メモ（非公開） の 1）
        final String all = Store.pcsText(c);
        // 鳴っている間の知らせの出し直しでも、最初に決めた繋ぐ先のまま（途中で外から中に入っても途中から鳴らさない・監査 1巡目の軽微）
        final Where.Kept kept;
        String was = DECIDED.get(key);
        if (!on) kept = new Where.Kept(all, 0);
        else if (was != null) kept = new Where.Kept(was, 0);
        else {
            kept = Away.filter(c, all);
            if (v.kind() == VoipNote.Kind.RINGING) {
                if (DECIDED.size() > 50) DECIDED.clear();
                DECIDED.put(key, kept.text);
            }
        }
        final String pcs = kept.text;
        // 繋ぐ先が無ければ何も渡さない（後で消えた時に係を起こさない・再検査の軽微2）。0.5.8: 回線の電話で話した通話も録る間は、繋ぐ先が無くても渡す（係が録る）
        final boolean bridge = on && !pcs.isEmpty();
        final String head = app.label + ": ";   // 画面の「最後の着信」の頭（LINE は 0.5.11 と同じ「LINE: 」）
        if (kept.dropped > 0 && pcs.isEmpty() && v.kind() == VoipNote.Kind.RINGING) Store.lastRing(c, head + "away");
        // 0.5.8 の回線の電話で話した通話の録音（RecMode）が入なら、繋ぐ先が無くても渡す（係が録る）。見ている行（mine＝watch）だけ＝
        // LINE の行と、取り次ぎを入にした行（0.5.14: WhatsApp・Telegram は入にした時だけ・既定は切）
        if (!bridge && !RecMode.on(c)) return null;
        SENT.add(key);
        final PendingIntent[] p = pis(sbn.getNotification(), v);
        final String json = v.toJson(sbn.getUid());
        final boolean ring = bridge && v.kind() == VoipNote.Kind.RINGING;
        final String conf = ring ? Json.write(Json.obj("key", key, "phone", Store.phoneName(), "rec", Store.recVoiceCall(c) ? "vc" : "mix", "recfwd", Store.recFwd(c))) : null;
        return new Job() {
            @Override
            public void run(IBinder b) throws Exception {
                Shell.callNote(b, json, p[0], p[1], p[2]);
                if (!ring) return;
                String r = Shell.call(b, BridgeService.T_VOIP, conf, pcs);
                // 同じ着信の知らせの出し直しは busy・done で返る＝記録しない
                if (!r.equals("busy") && !r.equals("done")) Store.lastRing(c, head + r + (kept.dropped > 0 ? " away=" + kept.dropped : ""));
            }
        };
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        Context c = getApplicationContext();
        if (sbn != null) DECIDED.remove(sbn.getKey());
        // 0.5.13（監査1巡目 班A 軽微5・班B 軽微1）: LINE 以外の表のアプリは、切った後でも係へ渡した鍵なら「消えた」を渡す
        // （渡さないと係に古い「通話中」が残り、重なりの決まりで LINE の着信までずっと取り次がれない）。LINE の行は 0.5.11 と同じ（切った時は係が控えを消す）
        // 0.5.14（監査1巡目 班B 軽微）: 行を問わず、係へ通話の知らせとして渡した鍵（SENT）なら「消えた」を渡す（WhatsApp だけ入のまま LINE を切った後に、
        // LINE の古い「通話中」が係に残って重なりの決まりで WhatsApp・Telegram を止めない）。渡していない知らせの中身は読まない
        if (sbn == null || appOf(c, sbn.getPackageName()) == null || !SENT.remove(sbn.getKey())) return;
        gone(c, sbn.getKey());
    }

    private static void gone(Context c, String key) {
        final String json = Json.write(Json.obj("key", key, "gone", true));
        send(c, new Job() {
            @Override
            public void run(IBinder b) throws Exception {
                Shell.callNote(b, json, null, null, null);
            }
        });
    }

    private static boolean mine(Context c, StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return false;
        VoipApps.App a = appOf(c, sbn.getPackageName());   // 表のアプリの知らせだけ（ほかのアプリの知らせはここで捨てる＝中身を読まない）
        return a != null && watch(c, a);
    }

    /** 段4-0: 見るアプリの表（試しの札＝voiptarget を入れた後・core/VoipApps）。 */
    static java.util.List<VoipApps.App> apps(Context c) {
        String t = Store.voipTarget(c);
        return VoipApps.table(VoipNote.LINE.equals(t) ? "" : t);
    }

    /** パッケージ名から表の行（無ければ null）。 */
    static VoipApps.App appOf(Context c, String pkg) {
        if (pkg == null) return null;
        for (VoipApps.App a : apps(c)) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    /** その行の取り次ぎが入か（LINE＝⚙ の「LINE の着信も回す」・ほかの行は Store.voipApp＝既定で切）。 */
    static boolean bridgeOn(Context c, VoipApps.App a) {
        return Store.voipOnFor(c, a.id);
    }

    /**
     * その行の知らせを見るか: 取り次ぎが入か、LINE の行だけは 0.5.8 の「回線の電話で話した通話もつむぎが録る」が入でも
     * （ほかのアプリの知らせは、そのアプリを入にした時だけ読む＝録音の入だけで WhatsApp 等の知らせを読み始めない）。
     */
    static boolean watch(Context c, VoipApps.App a) {
        return bridgeOn(c, a) || (a.id.equals(VoipApps.LINE.id) && RecMode.on(c));
    }

    /** 通話中の知らせを出さない行（VoipApps の TALK_AUDIO＝Telegram）のどれかを入にしているか（0.5.14）。 */
    static boolean audioTalkOn(Context c) {
        for (VoipApps.App a : VoipApps.all()) if (a.audioTalk() && bridgeOn(c, a)) return true;
        return false;
    }

    /** 見張る間（表のどれかの行を見る＝LINE の着信も回す・回線の電話で話した通話もつむぎが録る・ほかのアプリを入にした のどれか）。 */
    static boolean watching(Context c) {
        if (Store.voipOn(c) || RecMode.on(c)) return true;
        for (VoipApps.App a : VoipApps.all()) if (!a.id.equals(VoipApps.LINE.id) && Store.voipApp(c, a.id)) return true;
        return false;
    }

    private interface Job {
        void run(IBinder b) throws Exception;
    }

    /**
     * 係を結んで（寝ていれば起こして）job を1本の糸で流す。係がちょうど終わった所だった（覚えていた binder が死んでいた）時は、
     * 起こし直してもう1回だけ試す（消えた知らせを渡し損ねると、係が着信を「扱い終えた」まま覚え続ける＝2026-11-25 エミュレーター）。
     */
    private static void send(final Context c, final Job job) {
        ONE.execute(new Runnable() {
            @Override
            public void run() {
                for (int n = 1; n <= 2; n++) {
                    IBinder b = bindNow(c);
                    if (b == null) return;
                    try {
                        job.run(b);
                        return;
                    } catch (Exception e) {
                        Shell.forget();
                        try {
                            Thread.sleep(500);   // Shizuku が係の死に気づくのを少し待つ
                        } catch (InterruptedException ignored) {
                            return;
                        }
                    }
                }
                Store.lastRing(c, "LINE: " + Shell.NO_BIND);
            }
        });
    }

    private static IBinder bindNow(Context c) {
        final IBinder[] got = new IBinder[1];
        final String[] why = new String[1];
        final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        Shell.bind(c, BIND_WAIT_MS, new Shell.Got() {
            @Override
            public void on(IBinder b, String w) {
                got[0] = b;
                why[0] = w;
                l.countDown();
            }
        });
        try {
            l.await(BIND_WAIT_MS + 1000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            return null;
        }
        if (got[0] == null) Store.lastRing(c, "LINE: " + (why[0] == null ? Shell.NO_BIND : why[0]));
        return got[0];
    }

    /** Android の知らせから写しを作る（題は名前を作るためだけ・記録に書かない）。 */
    @SuppressWarnings("deprecation")
    static VoipNote of(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle x = n.extras == null ? new Bundle() : n.extras;
        String title = str(x.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) {
            try {
                Parcelable p = x.getParcelable("android.callPerson");
                if (p instanceof Person) title = str(((Person) p).getName());
            } catch (Throwable ignored) {
            }
        }
        Notification.Action[] a = n.actions == null ? new Notification.Action[0] : n.actions;
        String[] acts = new String[a.length];
        for (int i = 0; i < a.length; i++) acts[i] = a[i] == null ? "" : str(a[i].title);
        // 音声かビデオか（0.5.7）: LINE 26.19.0 はビデオでも callIsVideo=false＝文で見分ける（本文・長い本文・ticker・下の小さな字）。係へ渡すのは見分けた結果と、名前を伏せた本文の形だけ
        String text = str(x.getCharSequence(Notification.EXTRA_TEXT)), ticker = str(n.tickerText);
        int media = VoipNote.mediaOf(title, text, str(x.getCharSequence(Notification.EXTRA_BIG_TEXT)), VoipNote.tickerTail(title, ticker),
                str(x.getCharSequence(Notification.EXTRA_SUB_TEXT)));
        return new VoipNote(sbn.getPackageName(), sbn.getKey(), n.category, x.getString(Notification.EXTRA_TEMPLATE),
                x.getInt("android.callType", 0), (n.flags & Notification.FLAG_ONGOING_EVENT) != 0, n.fullScreenIntent != null,
                x.getBoolean("android.callIsVideo", false), x.containsKey("android.callIsVideo"), pi(x, "android.answerIntent") != null,
                pi(x, "android.declineIntent") != null, pi(x, "android.hangUpIntent") != null, title, acts,
                media, VoipNote.shapeOf(title, text, ticker));
    }

    private static volatile LineSpy live;

    /** 今つながっている見張り（PressActivity が今の知らせを読む）。無ければ null。 */
    static LineSpy live() {
        return live;
    }

    @Override
    public void onListenerConnected() {
        live = this;
        // 繋ぎ直した（Xiaomi の OS が外した・アプリが起き直した）＝係の控えを今の知らせで作り直す（消えた知らせを渡し損ねていても古いまま残らない・コードの査読 重要5）
        // 控えを消すのと今の知らせを渡すのは1つの仕事（途中で落ちたら丸ごと送り直す＝空の控えのまま残らない・再検査の重要5）
        final Context c = getApplicationContext();
        if (!watching(c)) return;
        // 0.5.8: 繋がった（再起動の後も）＝係を起こして「回線の電話で話した通話もつむぎが録る」を伝える（再起動の直後は Shizuku が遅れて起きる＝2 分おきに 10 回まで）
        if (RecMode.on(c)) RecMode.ensure(c, false, 10, 120_000, null);
        final java.util.List<Job> now = new java.util.ArrayList<>();
        StatusBarNotification[] all;
        try {
            all = getActiveNotifications();
        } catch (Throwable t) {
            all = null;
        }
        // 一覧を読めなかった時は控えを消さない（空の控えで話している LINE を「終わった」と見て混ぜ場を外すと、LINE が回線の電話のマイクで続く・監査 2026-11-25）
        if (all == null) return;
        SENT.clear();
        for (StatusBarNotification s : all) {
            if (!mine(c, s)) continue;
            Job j = jobOf(c, s);
            if (j != null) now.add(j);
        }
        // 係が寝ていれば控えも空＝起こさない。0.5.8: 回線の電話で話した通話も録る間は係が起きたまま＝アプリが起き直した（Shell.bound が偽）時も
        // 空の控えを送り直す（古い「通話中」が係に残らない・監査1巡目）
        if (now.isEmpty() && !Shell.bound() && !RecMode.on(c)) return;
        final String json = Json.write(Json.obj("key", "-", "reset", true));
        send(c, new Job() {
            @Override
            public void run(IBinder b) throws Exception {
                Shell.callNote(b, json, null, null, null);
                for (Job j : now) j.run(b);
            }
        });
    }

    /**
     * 名指しのアプリ（LINE）の通話中の知らせが今あるか（Shell.bind が版の違う係を結ぶのを見送る時に見る）。見張りが繋がっていなければ false（分からない）。
     */
    static boolean callNow(Context c) {
        LineSpy s = live;
        if (s == null || !watching(c)) return false;
        // 0.5.14（監査1巡目 班A・班B 重要1）: 通話中の知らせを出さない行（Telegram）を入にしている時は、音の形が VoIP の通話なら話している扱い
        // （知らせだけで決めると Telegram を取り次いでいる最中に版の違う係を結び、混ぜ場が外れて回線の電話の周りの音が相手へ流れる）
        if (audioTalkOn(c)) {
            try {
                android.media.AudioManager am = (android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                if (am != null && am.getMode() == android.media.AudioManager.MODE_IN_COMMUNICATION) return true;
            } catch (RuntimeException ignored) {
            }
        }
        try {
            StatusBarNotification[] all = s.getActiveNotifications();
            if (all != null) for (StatusBarNotification n : all) {
                if (mine(c, n) && of(n).kind() == VoipNote.Kind.ONGOING) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public void onListenerDisconnected() {
        if (live == this) live = null;
    }

    static PendingIntent[] pisOf(Notification n, VoipNote v) {
        return pis(n, v);
    }

    /** 応答・拒否・終了の PendingIntent（VoipNote が選んだ物・無ければ null）。 */
    private static PendingIntent[] pis(Notification n, VoipNote v) {
        Bundle x = n.extras == null ? new Bundle() : n.extras;
        return new PendingIntent[]{pick(n, x, v.answer(), "android.answerIntent"), pick(n, x, v.decline(), "android.declineIntent"),
                pick(n, x, v.hangup(), "android.hangUpIntent")};
    }

    private static PendingIntent pick(Notification n, Bundle x, int which, String extra) {
        if (which == VoipNote.NO) return null;
        if (which < 0) return pi(x, extra);
        return n.actions != null && which < n.actions.length && n.actions[which] != null ? n.actions[which].actionIntent : null;
    }

    @SuppressWarnings("deprecation")
    private static PendingIntent pi(Bundle x, String k) {
        try {
            Parcelable p = x.getParcelable(k);
            return p instanceof PendingIntent ? (PendingIntent) p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String str(CharSequence c) {
        return c == null ? "" : c.toString();
    }

    /** 試し口（recv/RecvTestReceiver・shell からだけ）の入り切り。id＝表の線の印（line・whatsapp・telegram 等・0.5.14）。 */
    public static void applyFromTest(Context ctx, String id, boolean on, Shell.Said said) {
        apply(ctx, id, on, said);
    }

    /** 試し口だけ: 見るアプリを偽の通話アプリへ替える（空で LINE に戻す）。形は VoipApps.parseOverride（印:パッケージ名 を「,」で並べてもよい）。 */
    public static void targetFromTest(Context ctx, String pkg) {
        Store.voipTarget(ctx.getApplicationContext(), pkg);
    }

    /**
     * 係へ伝える取り次ぎの入り切り（T_SPY の引数・0.5.14）: 入の行があれば on:<印,…>（入の行だけ取り次ぐ）・無くて回線の電話で話した通話も録るなら keep
     * （取り次ぎは全部切・知らせを読む許しは残す）・どちらも無ければ off。id の行を on にした後の形（切る時は id を除いた残り）。
     */
    static String spyArg(Context c, String id, boolean on) {
        java.util.List<String> ids = Store.voipIds(c);
        ids.remove(id);
        if (on) ids.add(id);
        java.util.List<String> sorted = new java.util.ArrayList<>();
        for (VoipApps.App a : VoipApps.all()) if (ids.contains(a.id)) sorted.add(a.id);
        if (!sorted.isEmpty()) return "on:" + String.join(",", sorted);
        return RecMode.on(c) ? "keep" : "off";
    }

    /** LINE の行の ⚙ の切り替え（0.5.13 までの形）。 */
    static void apply(Context ctx, final boolean on, final Shell.Said said) {
        apply(ctx, VoipApps.LINE.id, on, said);
    }

    /**
     * ⚙ の切り替え（行ごと・0.5.14）: 部品の入り切りと、係に知らせを読む許しを入れる／外す（答えは said へ・別の糸から）。
     * 知らせを読む許しは、どれかの行を取り次ぐか回線の電話で話した通話も録る間は入れる（0.5.13 の監査の残り 1＝WhatsApp だけ入でも見張りが黙って止まらない）。
     */
    static void apply(Context ctx, final String id, final boolean on, final Shell.Said said) {
        final Context c = ctx.getApplicationContext();
        if (VoipApps.byId(id) == null) {
            if (said != null) said.on("bad:app");
            return;
        }
        // 入れる時は部品を先に有効にしてから係が許しを入れる。切る時は先に係へ伝え（取り次いでいる LINE を、見張りがまだ知らせを渡せる内に
        // ［終了］して確かめる）、答えが来てから部品を止める（先に止めると「消えた」が届かず、切れたのを確かめられなかった・監査 2026-11-25 再検査）
        // 0.5.8: 回線の電話で話した通話も録る間は、切っても見張りは残す（係へは keep＝取り次ぎだけ切る）
        final String arg = spyArg(c, id, on);
        if (on) local(c, id, true);
        Shell.bind(c, 8000, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    // 見送り（版を上げた直後で前の係が LINE を取り次いでいるかもしれない）の時は切にしない＝切にすると見送りが外れ、
                    // 次の結びで前の係が止められて LINE が回線の電話のマイクで続く（3巡目）。通話の後にもう一度切ってもらう
                    if (!on && !Shell.NO_HOLD.equals(why)) local(c, id, false);
                    if (said != null) said.on("nobind:" + why);
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        try {
                            r = Shell.call(b, BridgeService.T_SPY, arg);
                        } catch (Exception e) {
                            Shell.forget();
                            r = "error:" + e.getMessage();
                        }
                        if (!on) local(c, id, false);
                        if (said != null) said.on(r);
                    }
                }, "line-spy").start();
            }
        });
    }

    /** アプリの側の入り切り（覚え書きと部品）。id＝表の線の印（LINE＝voipOn・ほかは voipApp）。 */
    private static void local(Context c, String id, boolean on) {
        if (VoipApps.LINE.id.equals(id)) Store.voipOn(c, on);
        else Store.voipApp(c, id, on);
        sync(c);
    }

    /** 部品の入り切りを今の設定に合わせる（LINE の着信も回す・回線の電話で話した通話もつむぎが録る のどちらかが入なら有効）。 */
    static void sync(Context c) {
        int want = watching(c) ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        ComponentName n = new ComponentName(c, LineSpy.class);
        try {
            if (c.getPackageManager().getComponentEnabledSetting(n) != want) {
                c.getPackageManager().setComponentEnabledSetting(n, want, PackageManager.DONT_KILL_APP);
            }
        } catch (RuntimeException ignored) {
        }
    }
}
