package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.telecom.TelecomManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

import io.github.kobaaiapps.tsumugi.core.AutoStart;
import io.github.kobaaiapps.tsumugi.core.DialRule;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Link;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.Session;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.VoipNote;
import io.github.kobaaiapps.tsumugi.core.VoipState;
import io.github.kobaaiapps.tsumugi.core.Wire;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * shell の係（Shizuku の UserService・uid 2000）。アプリ（Shell.java）が binder で呼ぶ。
 * 着信のたびにアプリの受け口（RingReceiver）が起こし、通話が終わって 60 秒で自分で終わる＝普段は動いていない
 * （折り返しのために線を残している 2 分の間と、折り返しの通話の間は終わらない＝Session が DONE でない間）。
 * 通話中の仕事（PC へ繋ぐ・応答／切る・音の出し入れ・録音・録音アプリの係の出し入れ）と、0.4 の折り返し（受け手の［折り返す］で
 * 覚えた番号へ自分の SIM で発信・Dialer）は全部ここ。
 * AIDL の道具を使わず、番号で呼び分ける小さな binder（下の T_*）。呼べるのは自分のアプリ（uid を確かめる）だけ。
 *
 * 鍵の決まり（査読 2026-11-21 の致命1＝取り順が逆でデッドロックした）:
 *   - lock は session・pending・lastTouch を守るだけ。**lock を持ったまま Session を呼ばない**（Session の鍵 → Fx の順しか無いようにする）。
 *   - Session の鍵の中から呼ばれる Fx（Hands）は、鍵を取らずに済む物（AtomicReferenceArray・糸への受け渡し）しか触らない。
 *   - 時間のかかる事は worker（1本の糸＝係を外す → 応答 → 音 → 後始末 の順を守る）へ。どの仕事も例外で糸を巻き込まない（work）。
 */
public final class BridgeService extends Binder {
    public static final String DESCRIPTOR = "io.github.kobaaiapps.tsumugi.shell.IBridge";
    public static final String PKG = "io.github.kobaaiapps.tsumugi";
    public static final int T_RING = 1, T_STATUS = 2, T_SETUP = 3, T_DRAIN = 4, T_DIAG = 5;
    /** 折り返しの見張り（アプリの DialWatch）から: 係が死んで起こし直した時に「かけた通話（印）を切る」。答え: ok・gone・other・unknown・error。 */
    public static final int T_ENDCALL = 6;
    /** 試し（RecvTestReceiver の f7wav からだけ）: 今の通話の相手へ WAV（16kHz・16bit・モノラル）を混ぜて送る。答え: ok 秒・nocall・bad:… */
    public static final int T_TESTWAV = 7;
    /**
     * 0.4b（受け手からいつでもかける）: アプリの待ちの係（LineWait）が中継の knock を受けた＝この管へ入って受け手の頼みを受ける。
     * 引数 conf（1行の JSON: host・port・tun・phone・rec・mute・dial（発信を許した受け手の指紋の並び）・me（回線の宛先））・pcText（繋ぐ先の札）。
     * 答え: started・nopc・error:…（入った後の事は記録と「最近の通話」で見る）。
     */
    public static final int T_JOIN = 8;
    /** 0.4b: 待ちの係が待っている間は終わらない（引数＝持たせる長さ ms・最長 30 分・待ちの係が合図のたびに伸ばす）。答え: ok。 */
    public static final int T_HOLD = 9;
    /**
     * 0.4b: 受け手へ回線の宛先と発信の許しを伝える（me・⚙ の「受け手へ伝える」と、発信の許しを替えた時）。引数 conf（me・dial・phone・to＝伝える受け手の指紋の並び・空なら全部）・pcText。
     * 答え: 受け手ごとに「名前 結果」の行（ok・old＝0.4b を知らない受け手・no:訳）。
     */
    public static final int T_TELL = 10;
    /**
     * LINE の着信（設計メモ（非公開）・アプリの LineSpy から）。引数 conf（1行の JSON: key＝知らせの鍵・phone・rec）・pcText（繋ぐ先の札）。
     * 係は渡された鍵の知らせを自分で読み直して確かめる（名前も知らせから取る）。
     * 答え: started・busy（取り次ぎ中・回線の電話がもう話している）・done（その知らせはもう扱った）・idle（鳴っている知らせが無い）・
     * skip:<訳>（ビデオ・型でない・応答の釦が無い・ユーザー 0 でない）・nopc・error:…
     */
    public static final int T_VOIP = 11;
    /** LINE の見張り（LineSpy）に知らせを読む許しを入れる／外す。引数 on|off。答え: ok・ng。 */
    public static final int T_SPY = 12;
    /**
     * LINE の見張りから知らせの写し（Android 16 の shell は知らせの一覧を読めない＝見張りが渡す）。引数: 字（VoipNote.toJson か {"key":…,"gone":true}）、
     * 続けて PendingIntent 3つ（応答・拒否・終了・無ければ null・PendingIntent.writePendingIntentOrNullToParcel）。答え: ok・skip・bad。
     */
    public static final int T_VNOTE = 13;
    /**
     * 0.5.6（監査 重要1）: 電話の着信の知らせが SIM でない通話アプリ（LINE 等）の物で、電話の道を見送った（アプリの RingReceiver）。
     * そのアプリが鳴っている間に SIM が鳴っても、Telecom の様子は「鳴っている」のままで知らせがもう来ない＝係が Telecom の一覧を見て、
     * SIM の口の着信が並んだら電話の道で鳴らす（名前は「着信」・番号は分からない＝折り返せない）。引数は T_RING と同じ（conf に num・cname は無い）。
     * 見るのは Telecom が鳴っている間だけ・最長 RINGWAIT_MS。答え: watching・already（もう見ている）・error:…
     */
    public static final int T_RINGWAIT = 14;
    private static final long RINGWAIT_MS = 180_000;
    /**
     * 0.5.8: 「回線の電話で話した通話もつむぎが録る」（⚙・既定は入）の入り切り（RecAll）。引数 conf（1行の JSON: on・spy＝LINE の見張りの許しを入れておくか）。
     * 入の間は係が起きたままで録音アプリの係を外しておく。答え: ok <RecAll の様子>・error:…
     */
    public static final int T_RECALL = 15;
    /**
     * 0.5.8: 電話の様子の知らせ（アプリの RingReceiver から・入の間だけ）。引数 conf（1行の JSON: on・state＝ringing|offhook|idle・
     * num・cname・name（鳴った時とかけた時だけ・記録に書かない）・other＝SIM でない通話アプリの物）。答え: ok・error:…
     */
    public static final int T_REC = 16;
    /** Shizuku が係を終わらせる時に呼ぶ番号（Shizuku の決まり）。 */
    private static final int T_DESTROY = 16777115;
    private static final long IDLE_EXIT_MS = 60_000;
    private static final File LOG = new File("/sdcard/Documents/callbridge/log.txt");

    private Context ctx;
    private AudioManager am;
    private TelecomManager telecom;
    private String bootError = "";
    private int appUid = -1;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();   // 係・応答・音の順を守る1本の糸
    private final ExecutorService net = Executors.newSingleThreadExecutor();      // PC への制御の送り（詰まっても通話の進みを止めない）
    private final AtomicInteger working = new AtomicInteger();                    // worker に積んである仕事の数（残っている間は終わらない）
    private final AtomicInteger joining = new AtomicInteger();                    // 受け手の頼みの線（0.4b）へ入る途中・伝える途中の数
    private final java.util.concurrent.atomic.AtomicBoolean ringWaiting = new java.util.concurrent.atomic.AtomicBoolean();   // T_RINGWAIT の見張りが動いている（0.5.6）
    private final List<String> pending = new ArrayList<>();                       // アプリへ渡す「済んだ通話」
    private final Object lock = new Object();
    private Session session;
    /** 録音アプリの係を外す役を最後に引き受けた着信（guard を呼んだ Hands）。後始末はこれが自分でなければ戻さない（次の着信が戻す）。 */
    private volatile Hands guardOwner;
    private long lastTouch = System.currentTimeMillis();
    private volatile CallAudio audio;
    private volatile boolean telecomBroken;
    private volatile String lastNote = "";
    /**
     * 係が終わっても残す物の置き場（shell だけ・0700／0600・core/Keep）と起動の識別子。
     * rate＝発信の回数の縛り（受け手ごとに 1 分 3 回・1 時間 20 回・0.4b から係が終わっても残す＝監査 2026-11-23 #4）／
     * calls＝着信の印 → 番号の控え（24 時間・受け手が履歴の行から折り返す時に引く・設計メモ（非公開） の 3）。
     */
    static final File STATE = new File("/data/local/tmp/callbridge-state");
    private static final File BOOT_ID = new File("/proc/sys/kernel/random/boot_id");
    private final String boot = io.github.kobaaiapps.tsumugi.core.Keep.bootId(BOOT_ID);
    private final DialRule.Rate rate = DialRule.Rate.load(io.github.kobaaiapps.tsumugi.core.Keep.read(new File(STATE, "rate")), boot);
    private final io.github.kobaaiapps.tsumugi.core.CallBook book =
            io.github.kobaaiapps.tsumugi.core.CallBook.load(io.github.kobaaiapps.tsumugi.core.Keep.read(new File(STATE, "calls")), System.currentTimeMillis());
    /**
     * 0.5.13（2(b)・段C）: 回線の電話の連絡先の使い捨ての札（係のメモリだけ）・検索の回数・アプリでの発信の回数（受け手ごと・SIM の rate とは別・係が生きている間）・
     * 検索の仕事の糸（連絡先を引くのは通話の仕事の worker と分ける）。
     */
    private final io.github.kobaaiapps.tsumugi.core.BookRefs refs = new io.github.kobaaiapps.tsumugi.core.BookRefs();
    // 回数は SIM の rate と同じく係が終わっても残す（監査1巡目 班A 軽微2: 係が起き直すと 0 に戻らない）
    private final DialRule.Rate findRate = DialRule.Rate.load(io.github.kobaaiapps.tsumugi.core.Keep.read(new File(STATE, "rate-find")), boot,
            io.github.kobaaiapps.tsumugi.core.BookWire.FIND_PER_MIN, io.github.kobaaiapps.tsumugi.core.BookWire.FIND_PER_HOUR),
            appRate = DialRule.Rate.load(io.github.kobaaiapps.tsumugi.core.Keep.read(new File(STATE, "rate-app")), boot,
                    io.github.kobaaiapps.tsumugi.core.BookWire.APP_PER_MIN, io.github.kobaaiapps.tsumugi.core.BookWire.APP_PER_HOUR);
    private final java.util.concurrent.ExecutorService bookWork = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "cb-book");
        t.setDaemon(true);
        return t;
    });
    /** 待ちの係（LineWait）が頼んだ「終わらない」の期限（起動からの時間・0＝頼まれていない）。 */
    private volatile long holdUntil;
    /** 0.5.8: 回線の電話で話した通話も録る係（下ごしらえに失敗した時は null）。 */
    private volatile RecAll recAll;

    private final RecAll.Host recHost = new RecAll.Host() {
        @Override
        public void log(String s) {
            BridgeService.this.log(s);
        }

        @Override
        public void work(String what, Runnable r) {
            BridgeService.this.work(what, r);
        }

        @Override
        public long el() {
            return BridgeService.el();
        }

        @Override
        public int callState() {
            return BridgeService.this.callState();
        }

        @Override
        public boolean slow() {
            return telecomBroken;
        }

        @Override
        public boolean bridgeBusy() {
            if (audio != null) return true;
            Session s = current();
            VoipCall v = voipNow;
            if (s == null || (v != null && s == v.session)) return false;   // LINE の取り次ぎは voipBusy
            Session.St st = s.state();
            return st != Session.St.DONE && st != Session.St.LINGER;   // 残している線（折り返しの待ち）は通話を録らない
        }

        @Override
        public boolean voipBusy() {
            VoipCall v = voipNow;
            return VoipAudio.live() || (v != null && v.session.state() != Session.St.DONE);
        }

        @Override
        public void finished(String json) {
            voipHost.finished(json);
        }
    };

    public BridgeService() {
        this(null);
    }

    public BridgeService(Context unused) {
        attachInterface(null, DESCRIPTOR);
        try {
            ctx = ShellEnv.shellContext();
            am = ShellEnv.audioManager(ctx);
            telecom = ShellEnv.telecom(ctx);
            appUid = ctx.getPackageManager().getPackageUid(PKG, 0);
        } catch (Throwable t) {
            bootError = ShellEnv.cause(t);
        }
        CamGuard.init(ctx);
        RecGuard.note = this::log;
        Dialer.callState = this::callState;
        log("起きた pid=" + android.os.Process.myPid() + " uid=" + android.os.Process.myUid() + (bootError.isEmpty() ? "" : " 下ごしらえの失敗: " + bootError));
        // 0.6.4: 自分より古い同じ名前の係が生きていたら止める（2つ生きると取り合いよけの印を奪い合い通話を2本録った・2026-12-15）。待ちがあるので別の糸で
        Thread twin = new Thread(() -> {
            try {
                String t = TwinStop.run();
                if (!t.isEmpty()) log(t);
            } catch (Throwable e) {
                log("古い係の確かめで失敗: " + ShellEnv.cause(e));
            }
        }, "twin-stop");
        twin.setDaemon(true);
        twin.start();
        // 思わぬ例外で落ちる時も、録音アプリの係は戻してから終わる（app_process の既定の扱いは即死＝後始末が走らない）
        Thread.setDefaultUncaughtExceptionHandler((th, e) -> {
            try {
                log("思わぬ失敗で終わる（" + th.getName() + "）: " + ShellEnv.cause(e));
                try {
                    VoipCall v = voipNow;
                    if (v != null) v.lastGasp("思わぬ失敗");   // 落ちると混ぜ場が外れて LINE が回線の電話のマイクで続く＝先に終了を送る（監査 2026-11-25）
                } catch (Throwable ignored) {
                }
                CamWatch.stopAll();   // 0.5.16: カメラの見張りの logcat（halt では子が残る＝戻す手より先に止める）
                RecGuard.restore(true);   // 0.5.8: 録音を一本化していても戻す（係が居ない間は録音アプリが録る）
                CamGuard.restore("思わぬ失敗");
            } finally {
                Runtime.getRuntime().halt(1);
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            VoipAudio.releaseLive("係が終わる");   // LINE の混ぜ場が残っていれば先に外す（思わぬ例外の halt はプロセスが消える＝Android が外す）
            String lk = RecGuard.lockOwner();
            String r = RecGuard.restore(true);
            if (!r.equals("none")) log("終わる時に録音アプリの係を戻した: " + r + "（印の持ち主 " + lk + "・自分 " + android.os.Process.myPid() + "）");
            String c = CamGuard.restore("係が終わる");
            if (!c.equals("none")) log("終わる時に LINE のカメラの守りを戻した: " + c);
            CamWatch.stopAll();   // 0.5.16: カメラの見張りの logcat
        }));
        if (bootError.isEmpty()) recAll = new RecAll(recHost, ctx, am);   // 片付けが済むまで録音アプリは外さない（ready）
        work("起きた時の片付け", () -> {
            try {
                if (new File(STATE, "calls").isFile()) saveBook();   // 24 時間を過ぎた控えは起きるたびに置き場からも消す（査読 軽微 c）
                String r = RecGuard.recoverStale();
                if (!r.equals("none")) log("前の回が外したままの係を戻した: " + r);
                String c = CamGuard.recover("起きた時");   // kill・電話の再起動で戻し損ねたカメラの守り（0.5.8）
                if (!c.equals("none")) log("前の回の LINE のカメラの守りを戻した: " + c);
                String cw = CamWatch.sweep();   // 0.5.16: 係が消えて残ったカメラの見張りの logcat
                if (!cw.isEmpty()) log(cw);
                int n = Recorder.adoptParts();
                if (n > 0) log("書きかけで残っていた録音 " + n + " 本の名前を直した");
            } finally {
                RecAll ra = recAll;
                if (ra != null) ra.ready();
            }
        });
        Thread idle = new Thread(this::idleLoop, "cb-idle");
        idle.setDaemon(true);
        idle.start();
    }

    /** worker に仕事を積む。例外は記録して飲む（1つの失敗で後ろの後始末を止めない）。 */
    private void work(final String what, final Runnable r) {
        working.incrementAndGet();
        worker.execute(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                log(what + " で失敗: " + ShellEnv.cause(t));
            } finally {
                working.decrementAndGet();
            }
        });
    }

    // ---- binder

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags);
        int caller = Binder.getCallingUid();
        boolean shell = caller == android.os.Process.myUid() || caller == 0;   // Shizuku の本体（shell か root）
        if (code == T_DESTROY) {
            if (!shell) return false;
            log("Shizuku から終わりの合図（pid=" + android.os.Process.myPid() + "）");
            shutdown("stop");
            return true;
        }
        data.enforceInterface(DESCRIPTOR);
        if (caller != appUid && !shell) {
            reply.writeException(new SecurityException("呼べるのはつむぎのアプリだけ"));
            return true;
        }
        touch();
        String out;
        switch (code) {
            case T_RING: out = ring(data.readString(), data.readString()); break;
            case T_RINGWAIT: out = ringWait(data.readString(), data.readString()); break;
            case T_STATUS: out = status(); break;
            case T_SETUP: out = setup(); break;
            case T_DRAIN: out = drain(); break;
            case T_DIAG: out = diag(); break;
            case T_ENDCALL: out = endCall(data.readString()); break;
            case T_TESTWAV: out = testWav(data.readString()); break;
            case T_JOIN: {
                String conf = data.readString(), pcs = data.readString();
                // 0.5.13: 回線の電話の連絡先を引く窓口（アプリの BookBinder・古いアプリは送らない＝null）
                IBinder bk = data.dataAvail() > 0 ? data.readStrongBinder() : null;
                out = join(conf, pcs, bk);
                break;
            }
            case T_HOLD: out = hold(data.readString()); break;
            case T_TELL: out = tell(data.readString(), data.readString()); break;
            case T_VOIP: out = voip(data.readString(), data.readString()); break;
            case T_SPY: out = spy(data.readString()); break;
            case T_RECALL: out = recall(data.readString()); break;
            case T_REC: out = rec(data.readString()); break;
            case T_VNOTE: {
                String j = data.readString();
                android.app.PendingIntent a = android.app.PendingIntent.readPendingIntentOrNullFromParcel(data);
                android.app.PendingIntent d = android.app.PendingIntent.readPendingIntentOrNullFromParcel(data);
                android.app.PendingIntent h = android.app.PendingIntent.readPendingIntentOrNullFromParcel(data);
                out = vnote(j, a, d, h);
                break;
            }
            default: return super.onTransact(code, data, reply, flags);
        }
        reply.writeNoException();
        reply.writeString(out);
        return true;
    }

    /** 試し: 今の通話の相手へ path の WAV を混ぜて送る（受け手から届く声に足す・この通話の間だけ）。 */
    private String testWav(String path) {
        CallAudio a = audio;
        VoipCall v = voipNow;
        if (a == null && v == null) return "nocall";
        try {
            io.github.kobaaiapps.tsumugi.core.WavFeed f = io.github.kobaaiapps.tsumugi.core.WavFeed.read(new File(path));   // 大きすぎる物は読まない
            if (a != null ? !a.testWav(f) : !v.testWav(f)) return "nocall";   // LINE の取り次ぎ中は LINE へ流し込む声に混ぜる
            log("試し: 相手へ WAV を混ぜる（" + String.format(Locale.US, "%.1f", f.seconds()) + " 秒）");
            return String.format(Locale.US, "ok %.1f", f.seconds());
        } catch (IOException | IllegalArgumentException e) {
            return "bad:" + e.getMessage();
        }
    }

    private void touch() {
        synchronized (lock) {
            lastTouch = System.currentTimeMillis();
        }
    }

    private Session current() {
        synchronized (lock) {
            return session;
        }
    }

    /** 用が無くなって 60 秒で自分で終わる（裏で動き続けない）。 */
    private void idleLoop() {
        while (true) {
            ShellEnv.sleep(5000);
            Session s = current();
            boolean busy = (s != null && s.state() != Session.St.DONE) || working.get() > 0   // Session は lock の外で呼ぶ
                    || el() < holdUntil || joining.get() > 0   // 待ちの係が待っている間・受け手の頼みの線へ入る途中は終わらない（0.4b）
                    || !voipKeys.isEmpty()   // LINE の終わった後の見張り（知らせが消えるまで）の間も終わらない
                    || ringWaiting.get()   // ほかのアプリの着信の間に SIM が来ないかの見張り（0.5.6）
                    || (recAll != null && recAll.busy());   // 0.5.8: 回線の電話で話した通話も録る間は起きたまま（録音アプリの係を外している）
            synchronized (lock) {
                long now = System.currentTimeMillis();
                if (busy || session != s) {
                    lastTouch = now;
                } else if (now - lastTouch > IDLE_EXIT_MS) {
                    // 決めたその場で終わる（lock を持ったまま＝この間に ring が割り込んで道連れにならない。割り込んだ側は係が死んだと知って起こし直す）
                    log("用が無いので終わる");
                    System.exit(0);
                }
            }
        }
    }

    private void shutdown(String why) {
        Session s = current();
        if (s != null) s.abort(why);
        RecAll ra = recAll;
        if (ra != null) ra.stopNow("係が終わる");   // 回線の電話の通話の録音を閉じる仕事を、終わる仕事より先に積む（0.5.8）
        // 取り合いよけの印の持ち主から降りる（版の入れ替えで起きた新しい係の印を、終わるまでの間に書き直さない。戻すのは終わる時の後始末＝印がまだ自分の物の時だけ）
        RecGuard.letGo();
        work("終わり", () -> System.exit(0));   // 積んである後始末（係を戻す等）の後で終わる
    }

    /** 見張り（アプリ）から: 覚えた通話（印）を、残っていて前に立っている時だけ切る。 */
    private String endCall(String id) {
        try {
            String may = mayCutOut(id);   // 折り返しの発信を切る時（cutOurs の strict）と同じ判断
            log("見張りから「かけた通話を切る」: " + may);
            if (!may.equals("ok")) return may;
            return telecom.endCall() ? "ok" : "unknown";
        } catch (Throwable t) {
            return "error";
        }
    }

    /**
     * 折り返しの発信（印 id）を切ってよいか: ok・gone・other・unknown。印が無い時は「通話が1つだけで鳴っている着信でない」時だけ ok。
     * dumpsys を読めない時は、電話が話している（OFFHOOK）時だけ ok（鳴っている着信があれば OFFHOOK にならない＝割り込みの着信を断らない）。
     */
    private String mayCutOut(String id) {
        String may;
        if (id == null || id.isEmpty()) {
            Dialer.Snap sn = Dialer.snap();
            may = !sn.ok ? "unknown" : sn.calls.isEmpty() ? "gone"
                    : sn.calls.size() == 1 && !sn.calls.get(0)[1].startsWith("RINGING") ? "ok" : "other";
        } else {
            may = Dialer.mayEnd(id);
        }
        if (may.equals("unknown") && callState() == Session.OFFHOOK) return "ok";
        return may;
    }

    // ---- 着信

    /**
     * 鳴った。conf＝1行の JSON（name＝画面に出す名前・phone＝この電話の名前・rec＝mix|vc・mute＝true|false・
     * num＝着信の番号（無い・非通知なら無し＝折り返せない・記録に書かない）・dial＝発信を許した受け手の指紋の並び（「,」区切り））、
     * pcText＝繋ぐ PC の札（Pc.saveAll）。
     * 答え: started・busy（もう扱っている＝2回目の知らせ）・nopc・idle（本当は鳴っていない）・error:…
     */
    private String ring(String conf, String pcText) {
        if (!bootError.isEmpty()) return "error:" + bootError;
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        final List<Pc> list = Pc.loadAll(pcText);
        if (list.isEmpty()) return "nopc";
        final Session old = current();
        // 新しい着信へ譲る（PROTOCOL-dial.md）: 残している線・折り返しの確かめ待ち・発信直後なら、折り返しをやめて普通に全部鳴らす。
        // 折り返しの通話中と、着信の取り次ぎ中は譲らない（busy）
        if (old != null) {
            Session.St was = old.state();
            if (!old.yieldRing()) return "busy";
            if (was != Session.St.DONE) log("新しい着信＝折り返しをやめて譲った（" + was + "）");
        }
        if (callState() == Session.OFFHOOK) return "idle";   // もう話している（かけた電話など）＝鳴っている着信ではない
        final String name = cut(Json.str(c, "name"), 40);
        final String phone = cut(Json.str(c, "phone"), 32);
        final long now = System.currentTimeMillis();
        final Hands h = new Hands(list, name, now, "vc".equals(Json.str(c, "rec")), Boolean.TRUE.equals(c.get("mute")));
        h.recFwd = !Boolean.FALSE.equals(c.get("recfwd"));
        String num = Json.str(c, "num");
        h.num = num.isEmpty() ? null : num;
        // 録音の名前（11/25）: 連絡先の名前（cname・無ければ空）と番号。古いアプリは cname を送らない＝名前は空
        // 名前の無い連絡先は名前の所に番号そのものが入る＝折り返しと同じく連絡先の名前だけ残す（査読 軽微2）
        h.inMid = io.github.kobaaiapps.tsumugi.core.RecName.mid(io.github.kobaaiapps.tsumugi.core.RecName.PHONE,
                io.github.kobaaiapps.tsumugi.core.RecName.contactOnly(Json.str(c, "cname")), num);
        for (String fp : Json.str(c, "dial").split(",")) if (!fp.isEmpty()) h.allowed.add(fp);
        fps(c, "book", h.bookShow);   // 0.5.13: me の book（受け手が回線の電話の連絡先を引ける）
        h.me = meOf(c);
        final String callId = Long.toHexString(now);
        // Session へ渡す時刻は起動からの時間（壁の時計が動いても締め切りが狂わない）。録音の名前・最近の通話は壁の時計（now）
        final Session s = new Session(h, callId, name.isEmpty() ? "着信" : name, list.size(), el());
        h.session = s;
        synchronized (lock) {
            if (session != old) return "busy";   // 同じ時に来たもう1つの知らせが先に始めた
            session = s;
            lastTouch = now;
        }
        log("着信: 繋ぐ PC " + list.size() + " 台" + (h.num == null ? "（番号なし＝折り返せない）" : ""));
        // 0.4b: 印 → 番号を 24 時間の控えへ（受け手が後で履歴の行から折り返す時に引く・番号は shell だけの置き場）。
        // 通さない番号（国際・特番の字ほか）は控えない＝履歴の行に［折り返す］は出ない（ring に cb が付かない）
        final String keepNum = h.num;
        if (keepNum != null && !h.allowed.isEmpty() && DialRule.check(keepNum).ok()) {
            work("着信の控え", () -> {
                book.add(callId, keepNum, name, System.currentTimeMillis());
                saveBook();
            });
        }
        // 鳴っている通話の印を覚える（切る時の守り＝相手が先に切った直後に鳴っている割り込みの着信を断らない）
        Thread mark = new Thread(() -> {
            for (int k = 0; k < 10 && h.inId.isEmpty() && s.state() != Session.St.DONE; k++) {
                h.inId = Dialer.ringing(Dialer.snap());
                if (h.inId.isEmpty()) ShellEnv.sleep(300);
            }
        }, "cb-mark");
        mark.setDaemon(true);
        mark.start();
        final AtomicInteger left = new AtomicInteger(list.size());
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            Thread t = new Thread(() -> pcLoop(s, h, idx, list.get(idx), phone, left), "cb-pc" + i);
            t.setDaemon(true);
            t.start();
        }
        Thread poll = new Thread(() -> pollLoop(s, h), "cb-poll");
        poll.setDaemon(true);
        poll.start();
        return "started";
    }

    /**
     * T_RINGWAIT（0.5.6・監査 重要1）: ほかのアプリ（LINE 等）が鳴っている間に SIM の口の着信が Telecom の一覧に並んだら、そのアプリが鳴り止んで
     * SIM だけが鳴っている形になった時に電話の道で鳴らす（ring に渡す）。
     * 見るのは Telecom が鳴っている間だけ・最長 RINGWAIT_MS。isInManagedCall（軽い）が true の時だけ一覧（dumpsys）を読む。
     * ring が started・nopc・idle・error を返したら終わる。busy（LINE の取り次ぎがまだ片付いていない・LINE を取り次いで話している）の間は見続ける
     * （LINE が鳴り止んでも LINE の取り次ぎは数秒 RINGING のまま＝1回目は busy になる・再検査 重要1）。一覧を読めない・SIM の口の形が違う時は何もしない＝今までと同じ。
     */
    private String ringWait(final String conf, final String pcText) {
        if (!bootError.isEmpty()) return "error:" + bootError;
        if (!ringWaiting.compareAndSet(false, true)) return "already";
        Thread t = new Thread(() -> {
            try {
                long end = el() + RINGWAIT_MS;
                boolean saidBusy = false;
                while (el() < end && callState() == Session.RING) {
                    boolean managed = true;   // 聞けない時は一覧を読む
                    try {
                        managed = telecom.isInManagedCall();
                    } catch (Throwable ignored) {
                    }
                    // SIM の口の着信だけが鳴っている時に渡す（そのアプリと一緒に鳴っている間は待つ＝Telecom の応答が先に鳴ったそのアプリに出るため）
                    if (managed && Dialer.simRingingAlone(Dialer.snap())) {
                        String r = ring(conf, pcText);
                        if (!r.equals("busy")) {
                            log("ほかのアプリの着信の間に SIM の着信: " + r);
                            return;
                        }
                        if (!saidBusy) log("ほかのアプリの着信の間に SIM の着信: busy（前の取り次ぎが終わるまで見る）");
                        saidBusy = true;
                    }
                    ShellEnv.sleep(managed ? 1000 : 500);
                }
            } catch (Throwable e) {
                log("ほかのアプリの着信の間の見張りで失敗: " + ShellEnv.cause(e));
            } finally {
                ringWaiting.set(false);
            }
        }, "cb-ringwait");
        t.setDaemon(true);
        t.start();
        return "watching";
    }

    // ---- LINE の着信（設計メモ（非公開））

    /** 扱っている・扱い終えた LINE の知らせの鍵（知らせが消えるまで覚える＝同じ鍵で受け手を鳴らし直さない・査読 致命1）。 */
    private final java.util.concurrent.ConcurrentHashMap<String, VoipCall> voipKeys = new java.util.concurrent.ConcurrentHashMap<>();
    /** 今の LINE の取り次ぎ（試しの T_TESTWAV 用）。 */
    private volatile VoipCall voipNow;

    private final VoipCall.Host voipHost = new VoipCall.Host() {
        @Override
        public void log(String s) {
            BridgeService.this.log(s);
        }

        @Override
        public void work(String what, Runnable r) {
            BridgeService.this.work(what, r);
        }

        @Override
        public void sendLater(Link l, Map<String, Object> m) {
            BridgeService.this.sendLater(l, m);
        }

        @Override
        public void closeLater(Link l) {
            net.execute(l::close);   // 先に積んだ送りの後で閉じる
        }

        @Override
        public void finished(String json) {
            synchronized (lock) {
                pending.add(json);
                lastTouch = System.currentTimeMillis();
            }
            working.incrementAndGet();
            Thread t = new Thread(() -> {
                try {
                    ShellEnv.run(10, "am", "broadcast", "--user", "0", "-n", PKG + "/.DoneReceiver", "-a", PKG + ".DONE", "--es", "json", json);
                } finally {
                    working.decrementAndGet();
                }
            }, "cb-voip-done");
            t.setDaemon(true);
            t.start();
        }

        @Override
        public long el() {
            return BridgeService.el();
        }

        @Override
        public void note(String text) {
            log("回線の電話への知らせ: " + text);   // 決まった文だけ（相手の名前は入らない）＝試験が記録で知らせを確かめられる（3巡目）
            ShellEnv.run(5, "cmd", "notification", "post", "-t", Txt.t("v_note_title"), "callbridge-line", text);
        }

        @Override
        public void forget(VoipCall c) {
            voipKeys.values().removeIf(v -> v == c);
            if (voipNow == c) voipNow = null;
        }
    };

    /**
     * LINE の着信（T_VOIP）。conf＝1行の JSON（key＝知らせの鍵・phone＝この電話の名前・rec）。鳴らす前に確かめる（設計メモ（非公開） の 3・10・査読 致命1〜3）:
     * 扱い終えた鍵でない・係が読み直した知らせがその鍵の着信・出てよい着信（音声と分かる通話の型・応答の釦）・ユーザー 0 の LINE・
     * 回線の電話がもう話していない（LINE の通話中の知らせ・LINE の取り込み・mode・Telecom）。
     */
    private String voip(String conf, String pcText) {
        if (!bootError.isEmpty()) return "error:" + bootError;
        if (spyOff) return "off";   // ⚙ で切っている所（3巡目）
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        final List<Pc> list = Pc.loadAll(pcText);
        if (list.isEmpty()) return "nopc";
        String key = Json.str(c, "key");
        if (key.isEmpty()) return "error:key";
        if (voipKeys.containsKey(key)) {
            VoipCall was = voipKeys.get(key);
            // 同じ着信の知らせの出し直しは多い（鳴っている間の更新）＝扱い中は書かない。扱い終えた後の見張り中だけ1行
            if (was != null && was.session.state() == Session.St.DONE && was.firstRepost()) log("LINE の着信: 扱い終えた知らせ（消えるまで鳴らし直さない）");
            return "done";
        }
        VoipNotes.Got g = VoipNotes.exact(key);
        final VoipApps.App app = g == null ? null : VoipNotes.app(g.note.pkg);
        // 段4-0: 重なりの決まり（1 度に 1 本）＝表のどれかのアプリで回線の電話が話していれば取り次がない（見ているのは入にしたアプリだけ・既定は LINE だけ）。
        // 通話中の知らせを出さないアプリ（Telegram）で話している時は、下の音の形（canRing）で断る
        VoipNotes.Got talking = VoipNotes.ongoingAny();
        if (talking != null) {
            VoipApps.App ta = VoipNotes.app(talking.note.pkg);
            // 記録の字は LINE の時は 0.5.11 と同じ（test/emu/voip.sh の 2本目の場面が見ている）
            log((app == null ? "LINE" : app.label) + " の着信: 回線の電話で " + (ta == null ? "通話アプリ" : ta.label) + " をもう話している＝取り次がない");
            return "busy";
        }
        if (g == null || g.note.kind() != VoipNote.Kind.RINGING || app == null) return "idle";
        // 0.5.17: ビデオ通話を回線の電話へ戻してカメラの守りを残している間は、新しい着信を取り次がない（1 度に 1 本＝段4-0 の決まりに、回線の電話のビデオ通話が終わるまでを足す）。
        // 残している間に別の取り次ぎが take/restore すると、控え（1 行・1 アプリ）が上書きされて前のアプリの守りが戻らない・同じアプリなら新しい取り次ぎの後始末が
        // 残している守りを外す。見分けた後（表の行の着信と分かった後）・⚙ の確かめより前。記録は鍵ごとに 1 回
        VoipCall kept = voipNow;
        if (kept != null && kept.camKept()) {
            if (kept.firstKeptRefusal(key)) log(app.label + " の着信: 回線の電話でビデオ通話を続けている（カメラの守りを残している）＝取り次がない");
            return "busy";
        }
        final String target = app.pkg;
        final String L = app.label;   // 記録の頭（LINE の行は 0.5.11 と同じ「LINE」・test/emu/voip.sh が見ている）
        if (!VoipNotes.bridgeOn(app)) {
            // 0.5.14: ⚙ でこのアプリの取り次ぎを切った所（切る間に届いた着信）
            log(L + " の着信: ⚙ で取り次ぎを切ってある＝取り次がない");
            return "off";
        }
        if (!app.ready()) {
            // 段4-0: 知らせ・釦の見分け方を実機で確かめていないアプリ（WhatsApp Business・Messenger）＝⚙ で入でも鳴らさない
            log(L + " の着信: 見分け方が未確かめ（" + String.join("・", app.notReady()) + "）＝取り次がない");
            return "skip:app?";
        }
        if (g.user != 0) {
            log(L + " の着信: ユーザー " + g.user + " の " + L + "（デュアルアプリ等）＝取り次がない");
            return "skip:user";
        }
        if (!g.note.bridgeable(app)) {
            String why = g.note.skipWhy(app);
            // 訳は日本語で記録へ（0.5.7: ビデオ通話・文が音声と分からない着信を分けて残す）。⚙ の「前の着信」は Words.diag が skip:… を訳す
            // 0.5.14: WhatsApp・Telegram（HOW_FLAG）は callIsVideo が無い・true・文にビデオの言葉＝取り次がない（文に音声の言葉は要らない）
            log(L + " の着信: 出てよい着信でない（" + Words.lineSkip(why) + "）＝取り次がない（" + g.note.brief() + "）");
            return "skip:" + why;
        }
        if (!VoipState.canRing(false, am.getMode(), VoipAudio.recording(am, g.uid), callState())) {
            log(L + " の着信: 回線の電話がもう話している（mode=" + am.getMode() + "）＝取り次がない");
            return "busy";
        }
        // 0.5.14（監査1巡目 班A 軽微）: 通話中の知らせを出さない行（Telegram）で回線の電話が話している（そのアプリのマイクが開いている）時も取り次がない
        // （ほかのアプリの呼び出し音で mode が替わっても 1 度に 1 本を守る）
        for (VoipApps.App a : VoipNotes.apps()) {
            if (!a.audioTalk() || !VoipNotes.allowed(a)) continue;
            int u = VoipAudio.uidOfPackage(ctx, a.pkg);
            if (u >= 0 && u != g.uid && VoipAudio.recording(am, u)) {
                log(L + " の着信: 回線の電話で " + a.label + " をもう話している（マイク）＝取り次がない");
                return "busy";
            }
        }
        final Session old = current();
        // 前の LINE の着信がまだ鳴っている扱いでも、その知らせがもう消えていれば（A が鳴り止んだ直後に B から）、前を終えて新しい着信を鳴らす
        VoipCall prev = voipNow;
        if (prev != null && old == prev.session && old.state() == Session.St.RINGING && VoipNotes.exact(prev.key) == null) {
            log(L + " の着信: 前の着信の知らせはもう無い＝前を終えて新しい着信を鳴らす");
            old.abort("missed");
        }
        if (old != null) {
            Session.St was = old.state();
            if (!old.yieldRing()) return "busy";
            if (was != Session.St.DONE) log(L + " の着信＝折り返しをやめて譲った（" + was + "）");
        }
        long now = System.currentTimeMillis();
        VoipCall vc = new VoipCall(voipHost, ctx, am, app, key, g.uid, g.note.name(), list, now);
        vc.recFwd = !Boolean.FALSE.equals(c.get("recfwd"));   // 0.6.5: 録音しない設定なら録音アプリの係にも触らない
        synchronized (lock) {
            if (session != old) return "busy";
            if (voipKeys.putIfAbsent(key, vc) != null) return "done";
            session = vc.session;
            lastTouch = now;
        }
        voipNow = vc;
        log(L + " の着信: 繋ぐ先 " + list.size() + " 台（" + g.note.brief() + "）");
        vc.begin(cut(Json.str(c, "phone"), 32));
        return "started";
    }

    /** 見張りからの知らせの写し（T_VNOTE）。 */
    private String vnote(String j, android.app.PendingIntent a, android.app.PendingIntent d, android.app.PendingIntent h) {
        final Map<String, Object> m;
        try {
            m = Json.read(j == null ? "" : j);
        } catch (IllegalArgumentException e) {
            return "bad";
        }
        if (Boolean.TRUE.equals(m.get("reset"))) {
            VoipNotes.clear();   // 見張りが繋ぎ直した＝続けて今の知らせが届く
            return "ok";
        }
        RecAll ra = recAll;
        if (Boolean.TRUE.equals(m.get("gone"))) {
            if (VoipNotes.gone(Json.str(m, "key"))) {
                log("LINE の知らせが消えた");
                VoipCall v = voipNow;
                if (v != null) v.poke();   // 見回りをすぐ起こす（相手が先に切った時に受け手へ早く伝える・0.5.7）
                if (ra != null) ra.poke();   // 回線の電話で話している LINE の録音を閉じる（0.5.8）
            }
            return "ok";
        }
        String r = VoipNotes.put(m, a, d, h);
        if (ra != null) {
            VoipNotes.Got g = VoipNotes.exact(Json.str(m, "key"));
            ra.lineNote(g == null ? null : g.note);   // 鳴り（回線の電話で出た LINE か・かけた LINE か）と、通話中の知らせ（録り始め）
        }
        return r;
    }

    /** 0.5.8: 「回線の電話で話した通話もつむぎが録る」の入り切り（T_RECALL）。LINE の見張りの許しは、録る・取り次ぐのどちらかが入の間だけ入れる。 */
    private String recall(String conf) {
        if (!bootError.isEmpty() || recAll == null) return "error:" + bootError;
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        recAll.set(Boolean.TRUE.equals(c.get("on")));
        // 0.5.14（監査1巡目 班B 重要2）: 入の行の印。係がまだ T_SPY を受けていない（起き直した）時だけ覚える（T_SPY の後は T_SPY が正）
        if (c.containsKey("apps")) VoipNotes.enableIfUnknown(VoipApps.ids(Json.str(c, "apps")));
        String spy = "";
        if (c.containsKey("spy")) spy = " spy=" + listen(Boolean.TRUE.equals(c.get("spy")));
        return "ok " + recAll.diag() + spy;
    }

    /** 0.5.8: 電話の様子の知らせ（T_REC）。 */
    private String rec(String conf) {
        if (!bootError.isEmpty() || recAll == null) return "error:" + bootError;
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        if (c.containsKey("on")) recAll.setFromRec(Boolean.TRUE.equals(c.get("on")));   // T_RECALL を受け取った後は使わない（監査2巡目）
        recAll.phone(c);
        return "ok";
    }

    /** LINE の見張り（LineSpy）の知らせを読む許し。今と同じなら何もしない（入れ直すと見張りが繋ぎ直して控えを作り直す）。答え: ok・same・ng。 */
    private String listen(boolean yes) {
        String comp = PKG + "/" + PKG + ".LineSpy";
        ShellEnv.Out s = ShellEnv.run(10, "settings", "get", "secure", "enabled_notification_listeners");
        if (s.ok() && s.text.contains(comp) == yes) return "same";
        ShellEnv.Out o = ShellEnv.run(10, "cmd", "notification", yes ? "allow_listener" : "disallow_listener", comp);
        if (!yes) VoipNotes.clear();
        log("LINE の見張りの許しを" + (yes ? "入れた" : "外した") + "（回線の電話で話した通話の録音）: " + (o.ok() ? "ok" : "ng " + o.text.trim()));
        return o.ok() ? "ok" : "ng";
    }

    /** LINE の見張りの許し（⚙ の「LINE の着信も回す」）。決まった部品の名前だけ（引数は on か off）。 */
    /** ⚙ の「LINE の着信も回す」を切っている所（切る間に届いた LINE の新しい着信を取り次がない・3巡目）。 */
    private volatile boolean spyOff;

    /**
     * 引数: on（全部の行＝0.5.13 までの形）・on:<印,…>（0.5.14: 取り次ぎを入にした表の行だけ）・keep（取り次ぎは全部切・知らせを読む許しは残す）・off。
     * 入の行から外れたアプリを取り次いでいる最中なら、先にそのアプリの通話を［終了］して取り次ぎを終える（下の 0.5.5 の決まりを行ごとに）。
     */
    private String spy(String on) {
        String arg = on == null ? "" : on;
        boolean yes = arg.equals("on") || arg.startsWith("on:");
        // 0.5.8: keep＝取り次ぎは切るが、知らせを読む許しは残す（回線の電話で話した LINE の録音に要る＝「回線の電話で話した通話もつむぎが録る」が入の時）
        boolean listen = yes || "keep".equals(arg);
        final java.util.Set<String> ids = !yes ? java.util.Collections.<String>emptySet()
                : arg.startsWith("on:") ? VoipApps.ids(arg.substring(3)) : VoipApps.allIds();
        spyOff = !yes || ids.isEmpty();
        // 先に入の行を伝える（外した行の新しい着信を取り次がない）。外した行の控えを消すのは下で通話を終えてから（［終了］は控えの釦で押す）
        VoipNotes.bridging(ids);
        final VoipCall v = voipNow;
        if (v != null && !ids.contains(v.app.id) && v.session.state() != Session.St.DONE) {
            // 取り次いでいる最中に切った＝先に LINE を［終了］して取り次ぎを終えてから控えを消す（控えだけ消すと混ぜ場が外れて
            // LINE が回線の電話のマイクで続き、周りの音が相手へ流れた・監査 2026-11-25）。係の1本の糸で（応答の途中なら終わってから・後始末より先に）。
            // 終わるまで答えない＝アプリは答えの後に見張りを止める（見張りが「消えた」を渡せる内に切れたのを確かめる・再検査）
            final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            work("⚙ で " + v.app.label + " を切った", () -> {
                try {
                    v.offNow();
                } finally {
                    done.countDown();
                }
            });
            try {
                done.await(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }
        VoipNotes.enable(ids);   // 外した行（LINE の行は除く＝回線の電話で話した LINE の録音が見る）の控えを消す
        if (listen && !yes) {
            log("LINE の取り次ぎを切った（知らせを読む許しは残す＝回線の電話で話した LINE を録る）");
            return "ok";
        }
        String comp = PKG + "/" + PKG + ".LineSpy";
        String tail = yes && !ids.equals(java.util.Collections.singleton(VoipApps.LINE.id)) ? "（取り次ぐ: " + String.join("・", ids) + "）" : "";
        // 入は 0.5.13 と同じく毎回許しを打つ（監査2巡目: 打ち直しを省くと、Xiaomi の OS が見張りを外して許しだけ残った時に戻す道が無くなる恐れ）
        ShellEnv.Out o = ShellEnv.run(10, "cmd", "notification", yes ? "allow_listener" : "disallow_listener", comp);
        // 切った＝見張りから「消えた」が届かなくなる＝控えも消す（再検査の軽微4）。許しを外した後に消す（外す前に出し直された知らせが残らない・3巡目）
        if (!yes) VoipNotes.clear();
        log("LINE の見張りの許しを" + (yes ? "入れた" : "外した") + tail + ": " + (o.ok() ? "ok" : "ng " + o.text.trim()));
        return o.ok() ? "ok" : "ng";
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    // ---- 0.4b: 受け手からいつでもかける（PROTOCOL-dial.md「段B」）

    /** conf の me（回線の宛先＝アプリの証明書の指紋 64 桁）。形が違えば ""（伝えない）。 */
    private static String meOf(Map<String, Object> c) {
        String me = Json.str(c, "me");
        return me.matches("[0-9a-f]{64}") ? me : "";
    }

    /**
     * 受け手へ伝える me（許している時だけ宛先を付ける・許していなければ out:false＝受け手は「かける」を消す）。
     * 0.5.13（段C）: 連絡先を見せる受け手には book:true（SIM の発信を許していなくても宛先を付ける＝受け手が検索の線を呼べる。古い受け手は out:false を見て宛先を覚えない）。
     */
    private static Map<String, Object> meMsg(String me, boolean allowed, boolean book) {
        if (!allowed && !book) return Json.obj("t", "me", "out", false);
        Map<String, Object> m = Json.obj("t", "me", "fp", me, "out", allowed);
        if (book) m.put("book", true);
        return m;
    }

    /** conf の指紋の並び（"," 区切り・64 桁の物だけ）を to へ。 */
    private static void fps(Map<String, Object> c, String key, java.util.Set<String> to) {
        for (String fp : Json.str(c, key).split(",")) if (fp.matches("[0-9a-f]{64}")) to.add(fp);
    }

    private void saveRate() {
        saveRate(rate, "rate");
    }

    /** 回数の数えを置き場へ（rate＝SIM の発信・rate-find＝連絡先の検索・rate-app＝アプリでの発信）。 */
    private void saveRate(DialRule.Rate r, String file) {
        try {
            String t = r.save(boot);
            if (t.isEmpty()) return;   // 起動を見分けられない＝残さない（係が生きている間だけ数える）
            io.github.kobaaiapps.tsumugi.core.Keep.dir(STATE);
            io.github.kobaaiapps.tsumugi.core.Keep.write(new File(STATE, file), t);
        } catch (IOException | RuntimeException e) {
            log("回数の記録を残せない: " + ShellEnv.cause(e));
        }
    }

    private void saveBook() {
        try {
            io.github.kobaaiapps.tsumugi.core.Keep.dir(STATE);
            io.github.kobaaiapps.tsumugi.core.Keep.write(new File(STATE, "calls"), book.save(System.currentTimeMillis()));
        } catch (IOException | RuntimeException e) {
            log("着信の控えを残せない: " + ShellEnv.cause(e));
        }
    }

    /** 待ちの係から: 待っている間は終わらない（ms・最長 30 分）。 */
    private String hold(String ms) {
        long v;
        try {
            v = Long.parseLong(ms == null ? "0" : ms.trim());
        } catch (NumberFormatException e) {
            v = 0;
        }
        v = Math.max(0, Math.min(v, 30 * 60_000L));
        holdUntil = v == 0 ? 0 : el() + v;
        return "ok";
    }

    /** 受け手の頼みの線へ入る（待ちの係が knock を受けた）。中へ入る仕事は別の糸（binder の糸を待たせない）。 */
    private String join(String conf, String pcText, final IBinder bookAsk) {
        if (!bootError.isEmpty()) return "error:" + bootError;
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        final String host = Json.str(c, "host"), tun = Json.str(c, "tun");
        final long port = Json.num(c, "port", -1);
        if (!Pc.allowedHost(host) || !tun.matches("[0-9a-f]{32}") || port < 1024 || port > 65535) return "error:conf";
        final List<Pc> list = new ArrayList<>();
        for (Pc p : Pc.loadAll(pcText)) if (p.relay && p.paired()) list.add(p);
        if (list.isEmpty()) return "nopc";
        joining.incrementAndGet();
        Thread t = new Thread(() -> {
            try {
                outLine(c, list, host, (int) port, tun, bookAsk);
            } catch (Throwable e) {
                log("受け手の頼みの線で失敗: " + ShellEnv.cause(e));
            } finally {
                joining.decrementAndGet();
                touch();
            }
        }, "cb-out");
        t.setDaemon(true);
        t.start();
        return "started";
    }

    /**
     * 受け手の頼みの線の一生: J → TLS（組んだ受け手のどれかの指紋ちょうど）→ hello（for out）→ Session.out（dial を1つ受ける）→ 0.4a と同じ発信。
     * 回線が着信を取り次いでいる・ほかの受け手の発信の途中なら、名乗りの後に no busy で閉じる（5-2）。0.4a の残した線だけなら、それを閉じて受ける。
     */
    private void outLine(Map<String, Object> c, List<Pc> list, String host, int port, String tun, IBinder bookAsk) {
        Link l;
        try {
            l = Link.join(list, host, port, tun, 5000);
        } catch (Link.Refused e) {
            log("受け手の頼み: 名乗りを断られた: " + e.why);
            return;
        } catch (IOException e) {
            log("受け手の頼み: 線に入れない: " + ShellEnv.cause(e));
            return;
        }
        final Pc pc = l.pc;
        final long now = System.currentTimeMillis();
        final Hands h = new Hands(java.util.Collections.singletonList(pc), "", now, "vc".equals(Json.str(c, "rec")), Boolean.TRUE.equals(c.get("mute")));
        h.recFwd = !Boolean.FALSE.equals(c.get("recfwd"));
        for (String fp : Json.str(c, "dial").split(",")) if (!fp.isEmpty()) h.allowed.add(fp);
        fps(c, "book", h.bookShow);
        fps(c, "appdial", h.appDial);
        h.bookAsk = bookAsk;
        h.me = meOf(c);
        h.outPhase = true;
        h.outLine = true;
        h.links.set(0, l);
        final Session s = Session.out(h, el());
        h.session = s;
        // 話し中の確かめ（lock の外で Session を呼ぶ）
        Session old = current();
        String busyWhy = null;
        if (old != null && old.state() != Session.St.DONE) {
            if (old.lingering() && !old.isOut()) {
                old.dropLinger("other");   // 0.4a の残した線だけ＝閉じて、この頼みを受ける
                log("受け手の頼み＝残していた線を閉じた");
            } else {
                busyWhy = "busy";
            }
        }
        if (busyWhy == null && callState() != Session.IDLE) busyWhy = "busy";
        if (busyWhy == null) {
            synchronized (lock) {
                if (session != old) busyWhy = "busy";   // 同じ時に着信か別の頼みが先に始めた
                else {
                    session = s;
                    lastTouch = System.currentTimeMillis();
                }
            }
        }
        if (busyWhy != null) {
            log("受け手の頼み（" + pc.name + "）: 話し中で断る");
            try {
                l.send(Json.obj("t", "no", "why", busyWhy));
            } catch (IOException ignored) {
            }
            l.close();
            return;
        }
        log("受け手の頼みの線に入った（" + pc.name + (h.allowed.contains(pc.fp) ? "" : "・発信を許していない")
                + (h.bookShow.contains(pc.fp) ? "・連絡先を見せる" : "") + "）");
        if (!h.me.isEmpty()) h.send(0, meMsg(h.me, h.allowed.contains(pc.fp), h.bookShow.contains(pc.fp)));
        Thread poll = new Thread(() -> pollLoop(s, h), "cb-poll");
        poll.setDaemon(true);
        poll.start();
        try {
            while (!l.isClosed() && s.state() != Session.St.DONE) {
                Wire.Frame f = l.read(15000);
                if (f.type == Wire.AUDIO) {
                    CallAudio a = audio;
                    if (a != null && s.hears(0)) a.up(f.body);
                } else {
                    Map<String, Object> m = f.json();
                    String t = Json.str(m, "t");
                    if (!t.equals("pong")) log("受け手（頼み）から: " + t);
                    s.pcJson(0, m, el());
                }
            }
        } catch (SocketTimeoutException e) {
            log("受け手（頼み）から 15 秒なにも来ない＝切れたと見る");
        } catch (IOException e) {
            if (s.state() != Session.St.DONE && !l.isClosed()) log("受け手（頼み）との線が切れた");
        } catch (Throwable e) {
            log("受け手（頼み）の線で失敗: " + ShellEnv.cause(e));
        } finally {
            l.close();
            s.pcDown(0);
        }
    }

    /**
     * 受け手へ回線の宛先と発信の許しを伝える（me）。受け手を中継ごしに1台ずつ呼び（受け手は鳴らない＝ring を送らない）、名乗りの後に me を送って閉じる。
     * 着信の取り次ぎ・発信の最中は伝えない（busy）。
     */
    private String tell(String conf, String pcText) {
        if (!bootError.isEmpty()) return "error:" + bootError;
        final Map<String, Object> c;
        try {
            c = Json.read(conf);
        } catch (IllegalArgumentException e) {
            return "error:conf";
        }
        String me = meOf(c);
        if (me.isEmpty()) return "error:me";
        Session cur = current();
        if (cur != null && cur.state() != Session.St.DONE) return "busy";
        java.util.Set<String> allowed = new java.util.HashSet<>(java.util.Arrays.asList(Json.str(c, "dial").split(",")));
        java.util.Set<String> bookOk = new java.util.HashSet<>();
        fps(c, "book", bookOk);
        java.util.Set<String> to = new java.util.HashSet<>();
        for (String fp : Json.str(c, "to").split(",")) if (!fp.isEmpty()) to.add(fp);
        String phone = cut(Json.str(c, "phone"), 32);
        StringBuilder b = new StringBuilder();
        joining.incrementAndGet();
        try {
            for (Pc p : Pc.loadAll(pcText)) {
                if (!p.relay || !p.paired() || (!to.isEmpty() && !to.contains(p.fp))) continue;
                String r;
                try (Link l = Link.connect(p, phone, 3000)) {
                    reportPeer(p, l);
                    if (!l.out()) {
                        r = "old";
                    } else {
                        l.send(meMsg(me, allowed.contains(p.fp), bookOk.contains(p.fp)));
                        ShellEnv.sleep(300);   // 閉じる前に届くように少し待つ
                        r = "ok";
                    }
                } catch (Link.Refused e) {
                    r = "no:" + e.why;
                } catch (Relay.No e) {
                    r = "no:" + e.why;
                } catch (IOException e) {
                    r = "no:net";
                }
                b.append(p.name).append(' ').append(r).append('\n');
            }
        } finally {
            joining.decrementAndGet();
            touch();
        }
        log("受け手へ伝えた: " + b.toString().replace('\n', ' '));
        return b.toString();
    }

    /**
     * 0.5.9 ②: 受け手（Android）が名乗りの答えで言った繋ぎ方・直の住所が、アプリの覚えた札と違えばアプリへ伝える（設計メモ（非公開） の 2-7）。
     * 送るのは指紋・繋ぎ方・直の住所と口だけ（札・名前は送らない）。アプリの DoneReceiver が覚えた札に合わせる。
     */
    private void reportPeer(Pc pc, Link l) {
        if (!pc.relay || l.peerVia().isEmpty()) return;
        Pc np = l.peerPc();
        // 監査 6巡目: 写し（着信の時の札）と同じでも、直の住所を言われたら送る＝アプリの今の札と比べるのは Store.applyPeer
        // （写しが古い時に反映を飛ばすと、受け手が覚えた Tailscale の住所をアプリが持たない＝外から黙って鳴らない）。住所は言われたままを送る
        if (np == pc && l.peerH().isEmpty()) return;
        final String json = Json.write(Json.obj("upd", "via", "fp", pc.fp, "via", l.peerVia(), "h", l.peerH(), "q", l.peerQ()));
        if (np != pc) log("受け手の繋ぎ方・直の住所が替わった（" + (np.direct ? "直" : "中継ごし") + "）＝アプリへ伝える");
        working.incrementAndGet();
        Thread t = new Thread(() -> {
            try {
                ShellEnv.run(10, "am", "broadcast", "--user", "0", "-n", PKG + "/.DoneReceiver", "-a", PKG + ".DONE", "--es", "json", json);
            } finally {
                working.decrementAndGet();
            }
        }, "cb-peer");
        t.setDaemon(true);
        t.start();
    }

    /** 鳴っている間の busy なら 0.8 秒置いて呼び直す（true・4回まで＝受け手が前の通話の片付けの途中で断る間をまたぐ）。 */
    private static boolean busyAgain(String why, int attempt, Session s) {
        if (!"busy".equals(why) || attempt > 4 || s.state() != Session.St.RINGING) return false;
        ShellEnv.sleep(800);
        return s.state() == Session.St.RINGING;
    }

    /** 1台の PC との線: 繋ぐ → 名乗る → 鳴らす → PC の押した釦と声を読む。 */
    private void pcLoop(Session s, Hands h, int i, Pc pc, String phone, AtomicInteger left) {
        Link l = null;
        try {
            // 鳴り始めは網がまだ起きていないことがある（眠りから覚めた直後）＝鳴っている間、3回まで繋ぎ直す
            for (int attempt = 1; l == null; attempt++) {
                try {
                    l = Link.connect(pc, phone, 3000);
                } catch (Link.Refused e) {
                    if (!busyAgain(e.why, attempt, s)) throw e;
                } catch (Relay.No e) {
                    // 中継の NO（受け手が居ない・話し中・呼び出しの縛り）は繋ぎ直さず、この受け手を飛ばす。
                    // ただし鳴っている間の busy は 0.8 秒おきに4回まで呼び直す（折り返しを譲った直後は、受け手が前の線の片付けの途中で断ることがある）
                    if (!busyAgain(e.why, attempt, s)) throw e;
                } catch (IOException e) {
                    if (attempt >= 3 || s.state() != Session.St.RINGING) throw e;
                    ShellEnv.sleep(1500);
                }
            }
            h.links.set(i, l);
            reportPeer(pc, l);
            // 折り返せる＝相手が折り返しを扱える・着信の番号がある・その受け手は「発信を許す」（中継ごしの受け手だけ・PC は今回やらない）
            // 番号の決まり（DialRule）で断る番号（国際・特番の字ほか）には［折り返す］を出さない。通話料がかかる番号は受け手に一言（toll）
            DialRule.Result rule = pc.relay && l.cb() && h.allowed.contains(pc.fp) ? h.rule() : null;
            boolean cb = rule != null && rule.ok();
            log("PC " + (i + 1) + "（" + pc.name + "）に繋がった" + (cb ? "（折り返せる）" : ""));
            if (!s.pcUp(i, cb, cb && rule.toll)) {   // 同じ番号の線がもうある＝この線は自分で閉じる
                log("PC " + (i + 1) + " は同じ線がもうある＝閉じる");
                return;
            }
            // 0.4b: 0.4b を扱える受け手には、回線の宛先と「この端末からの発信を許す」を伝える（受け手の「かける」を出す・消す）
            if (pc.relay && l.out() && !h.me.isEmpty()) h.send(i, meMsg(h.me, h.allowed.contains(pc.fp), h.bookShow.contains(pc.fp)));
            // 残している間・折り返しの通話の間も読み続ける（制御は全部 pcJson へ・音は hears の時だけ送り込む）
            while (!l.isClosed() && s.state() != Session.St.DONE) {
                Wire.Frame f = l.read(15000);
                if (f.type == Wire.AUDIO) {
                    CallAudio a = audio;
                    if (a != null && s.hears(i)) a.up(f.body);
                } else {
                    Map<String, Object> m = f.json();
                    String t = Json.str(m, "t");
                    if (!t.equals("pong")) log("PC " + (i + 1) + " から: " + t);
                    s.pcJson(i, m, el());
                }
            }
        } catch (Link.Refused e) {
            log("PC " + (i + 1) + "（" + pc.name + "）に断られた: " + e.why);
        } catch (Relay.No e) {
            log("PC " + (i + 1) + "（" + pc.name + "）は中継に断られた: " + e.why);
        } catch (SocketTimeoutException e) {
            log("PC " + (i + 1) + " から 15 秒なにも来ない＝切れたと見る");
        } catch (IOException e) {
            if (l == null) log("PC " + (i + 1) + "（" + pc.name + "）に繋がらない");
            else if (s.state() != Session.St.DONE && !l.isClosed()) log("PC " + (i + 1) + " との線が切れた");   // 自分で閉じた時は書かない
        } catch (Throwable t) {
            log("PC " + (i + 1) + " の線で失敗: " + ShellEnv.cause(t));
        } finally {
            if (l != null) l.close();
            s.pcDown(i);
            // どの PC にも繋がらなかった着信は、ここで手を引く（通話が終わるまで見張り続けない＝今まで通り通話録音アプリに任せる）
            if (left.decrementAndGet() == 0 && !s.guarded()) s.abort("nopc");
        }
    }

    /** 電話の様子を 0.25 秒おきに見て進める。5 秒ごとに PC へ ping。係を外している間は 30 秒ごとに印の時刻を新しくする。 */
    private void pollLoop(Session s, Hands h) {
        long lastPing = 0, lastMark = el();
        try {
            // 電話の様子の変化は、残している間・折り返しの確かめ待ち（DIAL）・発信中（CALLING）も全部 Session へ渡す
            while (s.state() != Session.St.DONE) {
                long now = el();
                s.callState(callState(), now);
                if (now - lastPing >= 5000) {
                    lastPing = now;
                    for (int i = 0; i < h.links.length(); i++) {
                        Link l = h.links.get(i);
                        if (l != null && !l.isClosed()) sendLater(l, Json.obj("t", "ping"));
                    }
                }
                if (now - lastMark >= 30_000) {
                    lastMark = now;
                    RecGuard.touch();   // 15分の点検は 90 秒より古い印を信じない＝係が固まっても外れたままにならない
                    if (RecGuard.slipped()) log("録音アプリの係が戻っていたので、もう一度外した");   // 15分の点検と入れ違った時
                }
                ShellEnv.sleep(telecomBroken ? 1000 : 250);
            }
        } catch (Throwable t) {
            log("電話の様子の見張りで失敗: " + ShellEnv.cause(t));
            s.abort("error");
        } finally {
            // 着信が終わった（残していた線も閉じた＝通話の終わりから 2 分・折り返しも終わった）＝番号を捨てる
            h.num = null;
        }
    }

    private void sendLater(final Link l, final Map<String, Object> m) {
        net.execute(() -> {
            try {
                l.send(m);
            } catch (IOException e) {
                l.close();
            } catch (Throwable ignored) {
            }
        });
    }

    /** 電話の様子（0＝何もない・1＝鳴っている・2＝話している）。Telecom に聞けない時は dumpsys を読む。 */
    private int callState() {
        if (!telecomBroken) {
            try {
                // TelecomManager.getCallState は表に出ていない入口（shell の立場なら呼べる）
                return (Integer) TelecomManager.class.getMethod("getCallState").invoke(telecom);
            } catch (Throwable t) {
                telecomBroken = true;
                log("Telecom に聞けないので dumpsys で見る: " + ShellEnv.cause(t));
            }
        }
        ShellEnv.Out o = ShellEnv.run(5, "dumpsys", "telephony.registry");
        int best = 0;
        if (o.ok()) {
            for (String l : o.text.split("\n")) {
                int k = l.indexOf("mCallState=");
                if (k >= 0 && k + 11 < l.length()) {
                    char ch = l.charAt(k + 11);
                    if (ch == '1' && best == 0) best = 1;
                    if (ch == '2') best = 2;
                }
            }
        }
        return best;
    }

    /**
     * Session の手。Session の鍵の中から呼ばれるので、鍵は取らず、時間のかかる事は全部 worker へ渡す。
     * worker の中だけで触る物（guard・talkStart・result…）は鍵が要らない（糸は1本）。
     */
    private final class Hands implements Session.Fx {
        final AtomicReferenceArray<Link> links;
        volatile Session session;
        private final List<Pc> list;
        private final String name;
        private final long startMs;
        private final boolean vc, mute;
        private volatile boolean ours;   // PC が1台でも繋がった＝この着信は電話つなぎが録る
        /** 0.6.5: 受け手に繋がった通話を録るか（conf の recfwd が false の時だけ偽＝録音アプリの係も外さず自分も録らない・公開版の既定）。 */
        volatile boolean recFwd = true;
        private volatile boolean txRun;
        private String guard = "none";
        private long talkStart, talkEnd;
        private CallAudio.Result result;
        // ---- 折り返し（PROTOCOL-dial.md）。着信の記録（guard・talkStart・result）とは分けて持つ
        /** 着信の番号（折り返しに使う・記録や例外の字に出さない・着信が終わったら捨てる）。null＝無い（非通知など）。 */
        volatile String num;
        /** 発信を許した受け手の指紋。 */
        final java.util.Set<String> allowed = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** 0.5.13: 連絡先を見せる受け手（段C・既定は空）・アプリでの発信を許した受け手（5 の守り・SIM の allowed とは別・既定は空）。 */
        final java.util.Set<String> bookShow = java.util.concurrent.ConcurrentHashMap.newKeySet(), appDial = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** 0.5.13: 回線の電話の連絡先を引く窓口（アプリの BookBinder・頼みの線だけ・無ければ null＝検索は fail）。 */
        volatile IBinder bookAsk;
        /** askBook の答え「アプリの今の設定ではこの受け手に見せていない」の印（中身は使わない）。 */
        private final List<String[]> DENIED = new ArrayList<>();
        /** 回線の宛先（0.4b の me・アプリの証明書の指紋）。"" なら伝えない。 */
        volatile String me = "";
        /** 受け手が呼んだ発信の線（0.4b・Session.out）。番号は dial の num か、印で控え（CallBook）から引く。 */
        volatile boolean outLine;
        /** 鳴っていた着信・折り返しでかけた通話の印（dumpsys telecom の TC@N・切る時の守り）。 */
        volatile String inId = "", outId = "";
        /** 折り返しに入った（wantDial から）＝ここからの guard・音・後始末は折り返しの分として持つ。 */
        private volatile boolean outPhase;
        private String outGuard = "none", dialWho = "";
        /** 録音の名前の中ほど（RecName.mid）。着信は鳴った時の連絡先の名前と番号・折り返しはかけた先。 */
        volatile String inMid = io.github.kobaaiapps.tsumugi.core.RecName.mid(io.github.kobaaiapps.tsumugi.core.RecName.PHONE, "", "");
        private volatile String outMid = inMid;
        /** 発信した時の電話機の鍵・スピーカー（dropDial で「そばで続けている」を見分ける）。 */
        private volatile boolean dialLocked, dialSpk, lostSeen, placed;
        private long outTalkStart, outTalkEnd, dialStartMs;
        private CallAudio.Result outResult;
        private DialRule.Result rule;

        /** 着信の番号の決まりの答え（1回だけ確かめて覚える・番号が無ければ null）。PC ごとの線の糸から呼ぶ。 */
        synchronized DialRule.Result rule() {
            String n = num;
            if (n == null) return null;
            if (rule == null) rule = DialRule.check(n, BridgeService.this::emergency);
            return rule;
        }

        Hands(List<Pc> list, String name, long startMs, boolean vc, boolean mute) {
            this.list = list;
            this.links = new AtomicReferenceArray<>(list.size());
            this.name = name;
            this.startMs = startMs;
            this.vc = vc;
            this.mute = mute;
        }

        @Override
        public void send(int pc, Map<String, Object> msg) {
            Link l = links.get(pc);
            if (l != null) sendLater(l, msg);
        }

        @Override
        public void closePc(int pc) {
            final Link l = links.get(pc);
            if (l != null) net.execute(l::close);   // 先に積んだ送りの後で閉じる
        }

        @Override
        public void guard() {
            ours = true;
            guardOwner = this;   // 係を外す役はこの着信（前の着信の後始末は、これを見て戻さずに渡す）
            final boolean out = outPhase;
            if (!recFwd) {   // 0.6.5: 録音しない設定＝録音アプリの係も外さない・自分も録らない（記録は norec）
                if (out) outGuard = Words.NOREC;
                else guard = Words.NOREC;
                log("録音: 受け手に繋がった通話を録らない設定＝録音アプリの係には触らない");
                return;
            }
            work("録音アプリの係を外す", () -> {
                String r = RecGuard.off();
                String g = r.equals("ng") ? "skip" : r;   // skip＝外せなかった（録音アプリが録る）。後で出る ng＝戻せなかった、とは別の印
                if (out) outGuard = g;
                else guard = g;
                log("録音アプリの係: " + (r.equals("off") ? "外した（この" + (out ? "発信" : "着信") + "は電話つなぎが録る）"
                        : r.equals("none") ? "触っていない（入っていない／元から外してある）" : "外せなかった（録音は録音アプリに任せる）"));
            });
        }

        @Override
        public void answer() {
            work("応答", () -> {
                // 前の仕事が長引いて、待ちの時間切れ（PC へ「出られなかった」を返した）の後に順番が来た時は、応答しない
                // （応答を出してからの待ちは、ここから数え直す＝順番待ちの分で時間切れにしない）
                Session s = session;
                if (s == null || !s.answerSent(el())) {
                    log("応答は取りやめた（もう待っていない）");
                    return;
                }
                // 0.5.6（監査 重要2）: Telecom の応答は鳴っている通話のうち前に立つ物（先に鳴った物）に出る＝ほかの通話（LINE など）も鳴っていて、
                // 覚えた着信がもう鳴っていない・前に立っていない時は出ない（SIM の相手が先にやめても LINE が鳴っている間は様子が鳴っているのまま）。
                // 読めない・覚えていない・ほかに鳴っている通話が無い時は今まで通り出る
                if (Dialer.answerMisses(Dialer.snap(), inId)) {
                    log("応答しない: ほかの通話も鳴っていて、Telecom の応答が覚えた着信に出ると言えない＝やめる");
                    s.abort("missed");
                    return;
                }
                try {
                    telecom.acceptRingingCall();
                    log("応答した");
                } catch (Throwable t) {
                    ShellEnv.Out o = ShellEnv.run(5, "input", "keyevent", "5");
                    log("応答（Telecom は失敗 " + ShellEnv.cause(t) + "）→ 釦の合図 " + (o.ok() ? "を送った" : "も失敗"));
                }
            });
        }

        @Override
        public void hangUp() {
            final boolean out = outPhase;
            work("切る", () -> cutOurs(out ? outId : inId, out ? "折り返し" : "着信", out));
        }

        /**
         * 核の「この発信だけを切る」（折り返しの発信の打ち切り・10 秒切れ・受け手の hangup・線の切れ）。着信の hangUp とは別。
         * 発信の直後に覚えた通話（dumpsys telecom の TC@N）が残っていて前に立っている時だけ切る。無ければ何もしない（鳴っている別の着信を断らない）。
         */
        @Override
        public void dropDial(final boolean byLost) {
            work("折り返しの発信を切る", () -> {
                // 受け手との線が切れた分（核の lostCheck から＝byLost）だけ: 発信の時（dial の仕事が覚えた値）から電話機の鍵が開いた・音の出口が電話機に替わった
                // ＝そばの人が電話機で続けている＝切らない。受け手が切った・新しい着信が来た・時間切れでは、線が切れた後でも必ず切る
                // （新しい着信が鳴るとスピーカーの値が変わるので、その時は見ない・監査 2026-11-23 #1）
                if (byLost && lostSeen && ((dialLocked && !keyguardLocked()) || dialSpk != am.isSpeakerphoneOn())) {
                    log("折り返しの発信は切らない（電話機の鍵が開いた・音の出口が替わった＝そばで続けている）");
                    return;
                }
                cutOurs(outId, "折り返し", true);
            });
        }

        /**
         * 自分の通話（印 id）だけを切る。endCall は前に立つ通話を切る＝自分の通話がもう無い・ほかの通話が前に立っている時は呼ばない
         * （相手が先に切った直後に鳴っている割り込みの着信を断らない）。strict＝折り返しの発信＝印が無い・dumpsys を読めない時も切らない。
         * 着信（strict でない）は dumpsys を読めない時だけ今まで通り切る。
         */
        void cutOurs(String id, String what, boolean strict) {
            if (strict && !placed) {   // 発信を出していない（発信の直前で取りやめた）＝切る物が無い
                log("切らない（" + what + "の発信は出していない）");
                return;
            }
            String may = strict ? mayCutOut(id) : Dialer.mayEnd(id);
            if (!may.equals("ok") && (strict || !may.equals("unknown"))) {
                log("切らない（" + what + "の通話が" + (may.equals("gone") ? "もう無い" : may.equals("other") ? "前に立っていない" : "見分けられない") + "）");
                return;
            }
            try {
                boolean ok = telecom.endCall();
                log("切った: " + ok);
                if (ok) return;
            } catch (Throwable t) {
                log("切る（Telecom は失敗 " + ShellEnv.cause(t) + "）");
            }
            ShellEnv.run(5, "input", "keyevent", "6");
        }

        @Override
        public void audioStart(final int pc) {
            final boolean out = outPhase;
            work("音を始める", () -> {
                if (out) outTalkStart = System.currentTimeMillis();
                else talkStart = System.currentTimeMillis();
                // 外した係を誰かが戻していたら（15分の点検と入れ違った時）、もう一度外す＝取り合いにしない
                if (RecGuard.slipped()) log("録音アプリの係が戻っていたので、もう一度外した");
                // 通話の音の向きが変わるのを少し待つ（鳴っている → 話している）
                for (int k = 0; k < 20 && am.getMode() != AudioManager.MODE_IN_CALL; k++) ShellEnv.sleep(100);
                log("音を始める: mode=" + am.getMode() + (pc >= 0 ? "・PC と話す" : "・録音だけ") + (out ? "（折り返し）" : ""));
                // 係を外せなかった時は自前では録らない（録音アプリが録る・同じ名前のファイルを作らない）。折り返しの録音は名前の終わりが _out
                // 回線の電話のマイクは今の「回線の電話のマイクを切る」の試しの切り替えに従うだけ（受け手からかけた通話で切っても声が届くかは実機でまだ見ていない）
                CallAudio a = new CallAudio(ctx, am, BridgeService.this::log, vc, mute, out ? dialStartMs : startMs,
                        !Words.recSkipped(out ? outGuard : guard), out ? outMid : inMid, out ? "out" : "in");
                audio = a;   // 先に覚える＝始める途中で失敗しても、後始末（audioStop）が閉じられる
                final Link l = pc >= 0 ? links.get(pc) : null;
                if (l == null) {
                    a.start(null);
                } else {
                    // 相手の声を PC へ送るのは別の糸（網が詰まっても、取り出しと録音を待たせない。溢れた分は捨てる）
                    final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<>(25);
                    txRun = true;
                    Thread tx = new Thread(() -> {
                        try {
                            while (txRun && !l.isClosed()) {
                                byte[] b = q.poll(300, TimeUnit.MILLISECONDS);
                                if (b != null) l.sendAudio(b);
                            }
                        } catch (IOException e) {
                            l.close();
                        } catch (Throwable ignored) {
                        }
                    }, "cb-tx");
                    tx.setDaemon(true);
                    tx.start();
                    a.start(q::offer);
                }
            });
        }

        @Override
        public void audioPcLost() {
            work("PC が切れた後の切り替え", () -> {
                txRun = false;
                CallAudio a = audio;
                if (a != null) a.pcLost();
                log("PC との線が切れた＝通話は切らずに録音だけ続ける");
            });
        }

        @Override
        public void audioStop() {
            final boolean out = outPhase;
            work("後始末", () -> {
                if (out) outTalkEnd = System.currentTimeMillis();
                else talkEnd = System.currentTimeMillis();
                txRun = false;
                CallAudio a = audio;
                audio = null;
                try {
                    if (a != null) {
                        CallAudio.Result r = a.stop();
                        if (out) outResult = r;
                        else result = r;
                    }
                } catch (Throwable t) {
                    log("録音を閉じる所で失敗: " + ShellEnv.cause(t));
                } finally {
                    // 通話の知らせが消えてから戻す（戻した係がまだ残っている通話を拾って録り始めないように）。
                    // 次の着信が係を外す役を引き受けていたら（guard を呼んだ＝その着信の audioStop が必ず戻す）、待たずに戻さず渡す
                    // （次の着信の係・応答を 5〜9 秒遅らせない・戻した録音アプリが次の着信を先に拾わない・監査 2026-11-23 #3）。
                    // 次の着信が引き受けていない（PC が1台も繋がらない＝電話機で出る）時は今まで通り戻す＝録音アプリが録る
                    String r = "none";
                    for (int k = 0; k < 20 && guardOwner == this; k++) ShellEnv.sleep(100);
                    if (guardOwner != this) log("録音アプリの係は戻さずに次の着信へ渡した");
                    else r = RecGuard.restore();
                    if (r.equals("kept")) {
                        log("録音アプリの係は外したまま（回線の電話で話した通話も Tsumugi が録る）");
                    } else if (!r.equals("none")) {
                        String g = r.equals("ok") ? "ok" : "ng";
                        if (out) outGuard = g;
                        else guard = g;
                        log("録音アプリの係を戻した: " + (r.equals("ok") ? "つながった" : "つながらない（15分の点検が結び直す）"));
                    }
                }
            });
        }

        @Override
        public void done(final String why, final int pc) {
            work("終わりの知らせ", () -> {
                long sec = talkStart == 0 ? 0 : (Math.max(talkEnd, talkStart) - talkStart + 500) / 1000;
                String file = result != null && result.file != null ? io.github.kobaaiapps.tsumugi.core.RecName.safe(result.file.getName()) : "";   // 記録・控えに相手を書かない
                String sum = Json.write(Json.obj("at", startMs, "name", name, "why", why, "pc", pc >= 0 ? list.get(pc).name : "",
                        "sec", sec, "file", file, "guard", guard, "ours", ours, "peak", (long) (result == null ? 0 : result.recPeak),
                        "down", (long) (result == null ? 0 : result.downPeak), "up", (long) (result == null ? 0 : result.upPeak),
                        "f7", RecGuard.keeping()));   // 0.5.8: 繋がらずに回線の電話で出た着信は「回線の電話で話した」の行が録音（録音アプリと書かない）
                synchronized (lock) {
                    pending.add(sum);
                    lastTouch = System.currentTimeMillis();
                }
                log("終わり: " + why + (pc >= 0 ? "・PC " + (pc + 1) : "") + "・話した " + sec + " 秒" + (file.isEmpty() ? "" : "・録音 " + file));
                // アプリへ知らせる（最近の通話に載せる）。届かなくても、次にアプリを開いた時に drain が渡す。
                // worker の外で送る（最大 10 秒かかる＝続けてかかってきた次の着信の「係を外す・応答」を待たせない）
                final String fs = sum;
                working.incrementAndGet();
                Thread t = new Thread(() -> {
                    try {
                        ShellEnv.run(10, "am", "broadcast", "--user", "0", "-n", PKG + "/.DoneReceiver", "-a", PKG + ".DONE", "--es", "json", fs);
                    } finally {
                        working.decrementAndGet();
                    }
                }, "cb-done");
                t.setDaemon(true);
                t.start();
            });
        }

        // ---- 折り返し（PROTOCOL-dial.md・設計メモ（非公開） の 5・5-2・7）

        @Override
        public void wantDial(final int pc) {
            outPhase = true;
            work("折り返しの確かめ", () -> {
                Session s = session;
                if (s == null) return;
                Pc p = list.get(pc);
                if (outLine && !s.wantApp().isEmpty()) {
                    // 0.5.13（5 の守り）: アプリ（LINE・WhatsApp 等）での発信の頼み。許しは受け手ごと・SIM の「発信を許す」とは別・既定は切。
                    // 回数は SIM と別に数える。発信そのもの（各アプリに発信させる所）は段0-b の後＝今は no app で断る（**SIM の発信へは決して落とさない**）。
                    // 発信の頼みを組むのは決めた表（VoipApps の行）からだけ＝受け手から URI・型・パッケージ名は受け取らない（核が app を表の印だけに絞った）
                    if (!appDial.contains(p.fp)) {
                        no(s, "deny", p);
                        return;
                    }
                    if (!appRate.take(p.fp, el())) {
                        no(s, "rate", p);
                        return;
                    }
                    saveRate(appRate, "rate-app");
                    no(s, "app", p);
                    return;
                }
                if (!allowed.contains(p.fp)) {
                    no(s, "deny", p);
                    return;
                }
                String who = name;
                if (outLine) {
                    // 0.4b: 受け手が打った番号（連絡先・番号を打つ）か、履歴の行の印（番号は回線の控えから・24 時間）
                    // 0.5.13（段C）: か、回線の電話の連絡先の札（番号は回線の BookRefs から・出した受け手だけ・1 回きり）。連絡先を見せるのを切った受け手の札は使わない
                    String want = s.wantNum(), ref = s.wantRef();
                    if (!ref.isEmpty()) {
                        if (!bookShow.contains(p.fp)) refs.forget(p.fp);   // 見せるのを切った受け手の札は捨てる
                        io.github.kobaaiapps.tsumugi.core.BookRefs.Entry e = bookShow.contains(p.fp) ? refs.take(p.fp, ref, el()) : null;
                        if (e == null) {
                            no(s, "gone", p);
                            return;
                        }
                        num = e.number;
                        who = io.github.kobaaiapps.tsumugi.core.Words.nameOnly(e.name);
                    } else if (!want.isEmpty()) {
                        num = want;
                        who = io.github.kobaaiapps.tsumugi.core.Words.nameOnly(s.wantName());   // 番号らしい名前は記録・知らせに出さない（下4桁にする）
                    } else {
                        io.github.kobaaiapps.tsumugi.core.CallBook.Entry e = book.find(s.call(), System.currentTimeMillis());
                        if (e == null) {
                            no(s, "gone", p);
                            return;
                        }
                        num = e.number;
                        who = e.name;
                    }
                }
                String n = num;
                if (n == null) {
                    no(s, "gone", p);
                    return;
                }
                DialRule.Result r = DialRule.check(n, BridgeService.this::emergency);
                if (!r.ok()) {
                    log("折り返さない（" + r + "）");
                    no(s, "rule", p);
                    return;
                }
                if (callState() != Session.IDLE) {
                    no(s, "busy", p);
                    return;
                }
                if (!rate.take(p.fp, el())) {   // 回数は受け手（その端末の id＝証明書の指紋）ごと・起動からの時間で数える
                    no(s, "rate", p);
                    return;
                }
                saveRate();   // 係が終わっても残す（0.4b・監査 2026-11-23 #4）
                dialWho = who.isEmpty() || who.equals("着信") || who.equals("非通知") ? (r.tail().isEmpty() ? "相手" : r.tail()) : who;
                outMid = io.github.kobaaiapps.tsumugi.core.RecName.mid(io.github.kobaaiapps.tsumugi.core.RecName.PHONE,
                        io.github.kobaaiapps.tsumugi.core.RecName.contactOnly(who), n);
                if (!s.dialGo(dialWho)) log("折り返しの確かめの後、もう待っていなかった");
            });
        }

        private void no(Session s, String why, Pc p) {
            log("折り返さない: " + why + "（" + p.name + "）");
            s.dialNo(why);
        }

        /**
         * 0.5.13（2(b)・段C）: 受け手が回線の電話の連絡先を名前で引く（核が q と n の形を確かめた後）。検索の糸（bookWork）で:
         * 連絡先を見せる受け手か（既定は切）→ 回数（受け手ごと・1 分 10 回・1 時間 60 回）→ アプリの窓口（BookBinder）で引く →
         * 番号を使い捨ての札に替え、名前と札だけを返す。記録には件数と訳だけ（名前・番号・検索の字は書かない）。
         */
        @Override
        public void find(final int pc, final String q, final long n) {
            final Pc p = list.get(pc);
            final IBinder ask = bookAsk;
            bookWork.execute(() -> {
                Map<String, Object> ans;
                String what;
                if (!outLine || !bookShow.contains(p.fp)) {
                    ans = io.github.kobaaiapps.tsumugi.core.BookWire.foundNo(n, io.github.kobaaiapps.tsumugi.core.BookWire.DENY);
                    what = "見せていない";
                } else if (!findRate.take(p.fp, el())) {
                    ans = io.github.kobaaiapps.tsumugi.core.BookWire.foundNo(n, io.github.kobaaiapps.tsumugi.core.BookWire.RATE);
                    what = "回数の上限";
                } else {
                    saveRate(findRate, "rate-find");
                    // 窓口はアプリの今の「連絡先を見せる」を見直す（線を結んだ後に切った受け手には、線の途中でも返さない＝監査1巡目 班A 軽微3）
                    List<String[]> got = askBook(ask, p.fp, q, io.github.kobaaiapps.tsumugi.core.BookWire.HITS_MAX);
                    if (got == DENIED) {
                        // アプリの今の設定で見せていない＝この線の写しと出した札も捨てる（札でかける道も閉じる・監査2巡目 軽微2）
                        bookShow.remove(p.fp);
                        refs.forget(p.fp);
                        ans = io.github.kobaaiapps.tsumugi.core.BookWire.foundNo(n, io.github.kobaaiapps.tsumugi.core.BookWire.DENY);
                        what = "見せていない（アプリの今の設定）";
                    } else if (got == null) {
                        ans = io.github.kobaaiapps.tsumugi.core.BookWire.foundNo(n, io.github.kobaaiapps.tsumugi.core.BookWire.FAIL);
                        what = "連絡先を読めない";
                    } else {
                        List<String[]> hits = new ArrayList<>();
                        for (String[] g : got) {
                            String r = refs.issue(p.fp, g[1], g[0], el());
                            if (r != null) hits.add(new String[]{g[0], r});
                        }
                        ans = io.github.kobaaiapps.tsumugi.core.BookWire.found(n, hits);
                        what = hits.size() + " 件";
                    }
                }
                log("受け手（頼み）の連絡先の検索（" + p.name + "）: " + what);
                send(pc, ans);
            });
        }

        /**
         * アプリの窓口（BookBinder）で回線の電話の連絡先を引く。fp＝頼んだ受け手（窓口がアプリの今の「連絡先を見せる」で見直す）。
         * 答え: {名前, 番号} の並び（max 件まで）・DENIED（今は見せていない）・読めない・窓口が無い・死んでいる時は null。名前・番号は記録に書かない。
         */
        private List<String[]> askBook(IBinder ask, String fp, String q, int max) {
            if (ask == null || !ask.isBinderAlive()) return null;
            android.os.Parcel data = android.os.Parcel.obtain(), reply = android.os.Parcel.obtain();
            try {
                data.writeInterfaceToken("io.github.kobaaiapps.tsumugi.Book");   // BookBinder.DESCRIPTOR と同じ
                data.writeString(fp);
                data.writeString(q);
                data.writeInt(max);
                if (!ask.transact(1, data, reply, 0)) return null;   // BookBinder.FIND
                reply.readException();
                int k = reply.readInt();
                if (k == -2) return DENIED;   // BookBinder.DENY
                if (k < 0 || k > max) return null;
                List<String[]> out = new ArrayList<>();
                for (int i = 0; i < k; i++) {
                    String name = reply.readString(), num = reply.readString();
                    if (name == null || num == null) return null;
                    out.add(new String[]{io.github.kobaaiapps.tsumugi.core.Line.clean(name, 40), num});
                }
                return out;
            } catch (Exception e) {
                return null;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public void dial(final long ticket) {
            work("発信", () -> {
                Session s = session;
                if (s == null) return;
                if (callState() != Session.IDLE) {   // 発信の直前にもう一度（割り込み・電話機でかけ始めた）
                    s.dialNo("busy");
                    return;
                }
                // 時間のかかる下ごしらえ（回線・今ある通話の読み＝最大 5 秒）は dialSent の前に済ませる（dialSent から発信までに間を作らない）
                android.telecom.PhoneAccountHandle acct = Dialer.account(telecom);
                Dialer.Snap before = Dialer.snap();
                if (!before.ok) {   // 今ある通話を読めない＝かけた通話を見分けて切れない＝発信しない
                    log("発信しない（通話の様子を読めない＝切れない発信はかけない）");
                    s.dialNo("fail");
                    return;
                }
                // 先に「発信してよいか」を Session に聞く（もう待っていない・電話が待ち受けでない＝出さない）。
                // 見回り（0.25 秒おき）の値は少し古い＝発信の直前に電話の様子を読み直して渡してから聞く
                s.callState(callState(), el());
                if (!s.dialSent(ticket, el())) {   // 札が今の頼みの物か（前の頼みの仕事が次の頼みの分で発信しない）
                    log("発信は取りやめた（もう待っていない・電話が待ち受けでない）");
                    return;
                }
                String n = num;
                DialRule.Result r = n == null ? null : DialRule.check(n, BridgeService.this::emergency);
                if (r == null || !r.ok()) {   // 確かめの後に番号を捨てた（残す間が過ぎた）
                    log("発信できなかった（番号がもう無い）");
                    s.abort("fail");
                    return;
                }
                // 発信の直前にもう一度（この間に新しい着信が来て譲った＝DONE・電話が待ち受けでなくなった＝出さない）
                if (s.state() != Session.St.CALLING) {
                    log("発信は取りやめた（もう発信の順番でない）");
                    return;
                }
                if (callState() != Session.IDLE) {
                    log("発信は取りやめた（電話が待ち受けでなくなった）");
                    s.abort("busy");
                    return;
                }
                long at = System.currentTimeMillis();   // 実際に発信する時から（録音の名前・最近の通話）
                String how = Dialer.place(telecom, r.number, acct);
                // 予備の口（am start）が時間切れ＝出たか分からない: 新しい通話が出来ていれば出たとして扱う（切れるように印も覚える）
                String found = "unsure".equals(how) ? Dialer.findNew(before, 3000) : null;
                if (how == null || (found != null && found.isEmpty())) {
                    // 出せなかった＝placed も dialStartMs も立てない（別の通話を切らない・「発信した」と記録しない・監査 2026-11-23 #2）
                    log("発信できなかった");
                    s.abort("fail");
                    return;
                }
                dialStartMs = at;
                placed = true;
                dialLocked = keyguardLocked();
                dialSpk = am.isSpeakerphoneOn();
                outId = found != null ? found : Dialer.findNew(before, 3000);
                int d = s.dialer();
                String pcName = d >= 0 ? list.get(d).name : "";
                log("発信した（" + r.tail() + "・" + (acct != null ? "回線を名指し" : "名指しなし") + "・" + how
                        + (outId.isEmpty() ? "・通話の印が取れない" : "・" + outId) + "・" + pcName + " から）");
                // アプリへ「発信した」（係が死んだ時の見張りを起こす・発信中の知らせ）。worker を待たせない
                final String id = outId, who = dialWho;
                Thread t = new Thread(() -> ShellEnv.run(10, "am", "broadcast", "--user", "0", "-n", PKG + "/.DialReceiver",
                        "-a", PKG + ".DIAL", "--es", "id", id, "--es", "pc", pcName, "--es", "who", who), "cb-dial");
                t.setDaemon(true);
                t.start();
                watchOut(s);
            });
        }

        /** 折り返しの通話の細かい様子（dumpsys telecom の状態）: ACTIVE になったら「相手が出た」。終わったら終わりの訳は今は取らない（end）。 */
        private void watchOut(final Session s) {
            Thread w = new Thread(() -> {
                boolean answered = false;
                while (s.state() == Session.St.CALLING || s.state() == Session.St.OUT) {
                    if (!answered && !outId.isEmpty()) {
                        Dialer.Snap sn = Dialer.snap();
                        String st = sn.state(outId);
                        if (st != null && st.startsWith("ACTIVE")) {
                            answered = true;
                            s.dialState("answered");
                            log("折り返し: 相手が出た");
                        }
                    }
                    ShellEnv.sleep(1000);
                }
            }, "cb-out");
            w.setDaemon(true);
            w.start();
        }

        @Override
        public void dialLost() {
            // 知らせだけ（Session.DIAL_LOST_MS の後に核が dropDial を呼ぶ＝鍵・音の出口の見分けは dropDial の中）
            lostSeen = true;
            log("折り返しの通話で受け手との線が切れた＝" + Session.DIAL_LOST_MS / 1000 + " 秒で切る");
        }

        @Override
        public void dialDone(final String why, final int pc) {
            work("折り返しの終わりの知らせ", () -> {
                // dialDone は1着信で何度か来る事がある（確かめ待ちでやめて LINGER へ戻り、ほかの受け手がまた押す）
                if (dialStartMs == 0) {   // 確かめで断った（発信していない）＝番号は残す・最近の通話には残さず記録だけ
                    log("折り返しの終わり: " + why);
                    return;
                }
                num = null;   // 発信した折り返しは1回きり（番号はもう要らない）
                long sec = outTalkStart == 0 ? 0 : (Math.max(outTalkEnd, outTalkStart) - outTalkStart + 500) / 1000;
                String file = outResult != null && outResult.file != null ? io.github.kobaaiapps.tsumugi.core.RecName.safe(outResult.file.getName()) : "";
                String pcName = pc >= 0 ? list.get(pc).name : "";
                String sum = Json.write(Json.obj("at", dialStartMs, "out", true, "name", dialWho, "why", why, "pc", pcName,
                        "sec", sec, "file", file, "guard", outGuard, "ours", true, "peak", (long) (outResult == null ? 0 : outResult.recPeak),
                        "id", outId));
                synchronized (lock) {
                    pending.add(sum);
                    lastTouch = System.currentTimeMillis();
                }
                log("折り返しの終わり: " + why + "・" + pcName + "・話した " + sec + " 秒" + (file.isEmpty() ? "" : "・録音 " + file));
                final String fs = sum;
                working.incrementAndGet();
                Thread t = new Thread(() -> {
                    try {
                        ShellEnv.run(10, "am", "broadcast", "--user", "0", "-n", PKG + "/.DoneReceiver", "-a", PKG + ".DONE", "--es", "json", fs);
                    } finally {
                        working.decrementAndGet();
                    }
                }, "cb-done");
                t.setDaemon(true);
                t.start();
            });
        }
    }

    /** Session へ渡す時刻（起動からの時間）。 */
    private static long el() {
        return android.os.SystemClock.elapsedRealtime();
    }

    /** 電話機の鍵がかかっているか（読めなければ false）。 */
    private boolean keyguardLocked() {
        try {
            android.app.KeyguardManager k = (android.app.KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return k != null && k.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    private volatile boolean mainline;

    /** Android が緊急と見る番号か（DialRule の 110・118・119 に重ねる）。shell の立場で電話の係に聞けなければ false（DialRule の決まりだけ）。 */
    private boolean emergency(String number) {
        try {
            if (!mainline) {
                mainline = true;
                try {
                    Class.forName("android.app.ActivityThread").getMethod("initializeMainlineModules").invoke(null);
                } catch (Throwable ignored) {
                }
            }
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            return tm != null && tm.isEmergencyNumber(number);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 画面から

    private String status() {
        Session s = current();
        return Json.write(Json.obj("state", s == null ? "IDLE" : s.state().name(), "boot", bootError, "note", lastNote,
                "pid", (long) android.os.Process.myPid()));
    }

    private String drain() {
        synchronized (lock) {
            StringBuilder b = new StringBuilder();
            for (String p : pending) b.append(p).append('\n');
            pending.clear();
            return b.toString();
        }
    }

    /** 初めの下ごしらえ（Shizuku の許しをもらった後に画面が1回呼ぶ）: 権限・自動起動・電池の例外。結果を1行ずつ。 */
    private String setup() {
        StringBuilder b = new StringBuilder();
        // ANSWER_PHONE_CALLS＝折り返しで係が死んだ時に、アプリの見張り（DialWatch）が自分で通話を切るため
        // POST_NOTIFICATIONS＝折り返しの「発信中」「○○ から △△ へ発信」の知らせ（0.4 から回線の電話も知らせを出す）
        for (String p : new String[]{"READ_PHONE_STATE", "READ_CALL_LOG", "READ_CONTACTS", "CAMERA", "ANSWER_PHONE_CALLS", "POST_NOTIFICATIONS"}) {
            ShellEnv.Out o = ShellEnv.run(10, "pm", "grant", PKG, "android.permission." + p);
            b.append(p).append(o.ok() ? " ok" : " ng").append('\n');
        }
        // Xiaomi の「自動起動」（ほかの機種には無い番号）。今の回線の電話は set が効かない（Failed transaction）＝set の後に読み直した結果を書く
        // ok＝入・ng＝切れている（画面が赤で出す）・na＝読めない機種（関係なし）
        ShellEnv.run(10, "appops", "set", PKG, AutoStart.OP, "allow");
        String auto = autostart();
        b.append("AUTOSTART ").append(auto.equals(AutoStart.ALLOW) ? "ok" : auto.equals(AutoStart.OFF) ? "ng" : "na").append('\n');
        ShellEnv.Out w = ShellEnv.run(10, "dumpsys", "deviceidle", "whitelist", "+" + PKG);
        b.append("BATTERY").append(w.ok() ? " ok" : " ng").append('\n');
        log("下ごしらえ: " + b.toString().replace('\n', ' '));
        return b.toString();
    }

    /** 動ける状態かの点検（画面の ⚙ と、Termux から記録で読む用）。 */
    private String diag() {
        StringBuilder b = new StringBuilder();
        b.append("uid ").append(android.os.Process.myUid()).append(" sdk ").append(android.os.Build.VERSION.SDK_INT).append('\n');
        if (!bootError.isEmpty()) b.append("boot ").append(bootError).append('\n');
        try {
            Object ok = AudioManager.class.getMethod("isPstnCallAudioInterceptable").invoke(am);
            b.append("intercept ").append(ok).append('\n');
        } catch (Throwable t) {
            b.append("intercept ? ").append(ShellEnv.cause(t)).append('\n');
        }
        for (String p : new String[]{"CALL_AUDIO_INTERCEPTION", "MODIFY_AUDIO_ROUTING", "CAPTURE_AUDIO_OUTPUT", "ANSWER_PHONE_CALLS", "READ_PHONE_STATE"}) {
            boolean has = ctx != null && ctx.checkPermission("android.permission." + p, android.os.Process.myPid(), android.os.Process.myUid()) == 0;
            b.append(p).append(has ? " ok" : " ng").append('\n');
        }
        b.append("callstate ").append(callState()).append(telecomBroken ? " (dumpsys)" : "").append('\n');
        b.append("telecom ").append(Dialer.diag()).append('\n');   // 通話の一覧の読み（印と状態だけ）
        boolean inst = RecGuard.installed();
        b.append("recorder ").append(!inst ? "none" : !RecGuard.enabled() ? "disabled" : RecGuard.live() ? "live" : "not-live").append('\n');
        b.append("lock ").append(RecGuard.LOCK.exists() ? "yes" : "no").append('\n');
        // 0.5.8: 回線の電話で話した通話もつむぎが録る（on|off・外している訳・録っている物）と、LINE のカメラの守り（off|on|left・LINE の今の値）
        RecAll ra = recAll;
        b.append("recall ").append(ra == null ? "none" : ra.diag()).append('\n');
        b.append("camguard ").append(CamGuard.diag(VoipNotes.line())).append('\n');
        b.append("autostart ").append(autostart()).append('\n');   // allow・off・na（Xiaomi 以外）
        // LINE の取り次ぎ（設計メモ（非公開） の 14 A-L 2）: 見張り（LineSpy）から控えた知らせの数・見張りがつながっているか
        b.append("voipnotes ").append(VoipNotes.size()).append('\n');
        ShellEnv.Out nd = ShellEnv.run(20, "dumpsys", "notification");
        b.append("linespy ").append(nd.ok() && nd.text.contains("ComponentInfo{" + PKG + "/" + PKG + ".LineSpy}") ? "live" : "not-live").append('\n');
        log("点検: " + b.toString().replace('\n', ' '));
        return b.toString();
    }

    /** Xiaomi の自動起動を読む（AutoStart.parse）。版を上げた時に Xiaomi の OS が切ることがある。 */
    private static String autostart() {
        ShellEnv.Out o = ShellEnv.run(5, "cmd", "appops", "get", PKG, AutoStart.OP);
        return AutoStart.parse(o.code, o.text);
    }

    // ---- 記録（番号・名前・札は書かない）

    private synchronized void log(String s) {
        lastNote = s;
        try {
            File dir = LOG.getParentFile();
            if (!dir.isDirectory()) dir.mkdirs();
            if (LOG.length() > 512 * 1024) {
                File old = new File(dir, "log.1.txt");
                old.delete();
                LOG.renameTo(old);
            }
            try (FileOutputStream f = new FileOutputStream(LOG, true)) {
                f.write((new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }
}
