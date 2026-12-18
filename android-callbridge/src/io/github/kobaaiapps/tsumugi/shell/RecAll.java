package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioManager;

import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.LineRec;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.RecName;
import io.github.kobaaiapps.tsumugi.core.Session;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.VoipNote;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * 0.5.8: 回線の電話で話した通話（回線の電話で出た・回線の電話からかけた SIM と LINE）もつむぎが録る係（⚙ の「回線の電話で話した通話もつむぎが録る」・既定は入）。
 * 2026-11-26「録音アプリも自前で作れる？」→「始める」。受け手で出た通話は今まで通り取り次ぎ（Session・VoipCall）が録る＝ここは録らない。
 *
 * 入の間:
 *   - 係（shell）は起きたまま（BridgeService.idleLoop が終わらない）。通話の無い時に録音アプリの係を外し（RecGuard.hold）、外せた時だけ
 *     keep（通話の終わりにも戻さない）を立てる＝armed。通話の最中に入になった・係が起きた時は、その通話は録音アプリに任せ、終わってから外す。
 *   - 取り合いよけの印（/data/local/tmp/callbridge.lock）は起きている間 20 秒ごとと、電話が寝て起きた直後（1 秒の見回りの間が空いた時）に書き直す
 *     ＝15 分の点検（印が 90 秒より古いと録音アプリを戻す）に戻されない。係が死ねば印が古くなり、録音アプリが戻る（係が無い時の既定）。
 *   - 通話の種類は電話の様子と音の形で決める（core/LineRec.kind）。SIM は CallAudio の録音だけの形（VOICE_CALL）、LINE は VoipRec。
 *     受け手が繋がっていた着信は取り次ぎが録るか決めるのを少し待つ（SETTLE_MS）。名前・番号は RingReceiver の T_REC（届いた時刻で今の通話の物か見る）。
 *   - 取りこぼしよけ: 通話らしいのに誰も録っていない（SIM とも LINE とも分からない・録り始めの仕事が進まない・SIM の音が入らない・LINE の口がどちらも開かない）
 *     が続いたら、録音アプリへ戻す（give＝その通話は録音アプリが拾えれば録る）。通話が終わって静かになったら、また外す。
 *   - 終わったら「済んだ通話」（why=f7・by・出来）をアプリへ＝最近の通話と ⚙ の「前の通話」に出る。
 * 切の間は何もしない（0.5.7 と同じ＝録音アプリに任せる）。入から切にしたら、録っている通話が終わってから録音アプリを戻す。
 */
final class RecAll {
    interface Host {
        void log(String s);

        void work(String what, Runnable r);

        long el();

        int callState();

        /** 電話の様子を Telecom で読めず dumpsys で読んでいる（重い＝静かな時は見回りを間引く）。 */
        boolean slow();

        /** 取り次ぎ（SIM の Session）がこの通話を扱っている（鳴らしている・話している・音を開いている）。 */
        boolean bridgeBusy();

        /** LINE の取り次ぎ（VoipCall）が扱っている・混ぜ場を持っている。 */
        boolean voipBusy();

        void finished(String json);
    }

    private final Host host;
    private final Context ctx;
    private final AudioManager am;

    private volatile boolean on, ready;
    /** 録音アプリの係を外して印を書いている（RecGuard.hold の off か、録音アプリが無い none）＝この係が録る。keep もこの間だけ。 */
    private volatile boolean armed;
    private volatile String armWhy = "-";
    /** 名前・番号（T_REC・記録に書かない）と届いた時（起動からの ms）。 */
    private volatile String ringNum = "", ringCname = "", ringName = "", outNum = "", outCname = "", outName = "";
    private volatile long ringInfoAt = -1, outInfoAt = -1;
    /** 最後に鳴った・待ち受けに戻った・通話になった時（見回りと T_REC・起動からの ms）。 */
    private volatile long ringAt = -1, idleAt = -1, offAt = -1;
    private int lastCs;
    /** 今の録音（1本だけ）。始めるのも閉じるのも worker の1本の糸。 */
    private volatile Rec cur;
    /** 今の通話を録音アプリに任せた（記録は1回）・その訳。 */
    private volatile boolean leftToApp;
    private volatile String appWhy;
    /** 通話らしいのに誰も録っていない状態が始まった時（負＝今は違う）。 */
    private long nobodySince = -1;
    /** 取り次ぎ（Session）が最後に動いていた時＝その通話は取り次ぎが録るか決めるのを待つ。 */
    private long bridgeSeen = -1, voipSeen = -1;
    /** 段4-0: 通話アプリの uid（パッケージ名 → uid・見回りの糸だけ）と、最後に見分けた通話のアプリ（表の行）とその uid。 */
    private final Map<String, Integer> uids = new java.util.HashMap<>();
    private volatile VoipApps.App seenApp = VoipApps.LINE;
    private volatile int seenUid = -1;
    /** 最後に見分けた印（cs・mode・知らせ・LINE のマイク＝記録用）。 */
    private volatile String seenNow = "";
    private final Object tick = new Object();
    private boolean poked;

    /** 録音アプリへ戻してほしい訳（fallBack が立て、見回りの糸が give する＝外す・戻すは見回りの糸だけ・監査2巡目）。 */
    private volatile String giveWhy;
    /** 閉じる仕事の数（積んだ・まだ終わっていない）と、閉じる仕事が詰まったと見た時（負＝詰まっていない）。詰まっている間は外し直さない。 */
    private final java.util.concurrent.atomic.AtomicInteger stopsPending = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long stuckSince = -1;
    /** 閉じる仕事がこれより長く終わらない＝worker が詰まった（その通話から先は録音アプリに任せる）。 */
    private static final long STOP_MAX_MS = 15_000;
    /** T_RECALL で入り切りを受け取った（T_REC の on は、係が起き直した直後で T_RECALL がまだ来ていない時だけ使う・監査2巡目）。 */
    private volatile boolean known;

    private static final class Rec {
        final boolean line;
        /** 通話アプリの録音の時の、表の行（段4-0・SIM は null）。 */
        final VoipApps.App app;
        final long startMs, startEl, offAt, idleBefore;
        final String dir;
        volatile String name, mid;
        volatile CallAudio sim;
        volatile VoipRec voip;
        volatile long recAt = -1, stopAt = -1;   // 録り始めの仕事が動いた時（音が入るかの確かめはここから）・閉じる仕事を積んだ時
        volatile boolean stopping, checked, failed;
        long goneAt = -1;

        Rec(VoipApps.App app, long startMs, long startEl, long offAt, long idleBefore, String dir, String name, String mid) {
            this.line = app != null;
            this.app = app;
            this.startMs = startMs;
            this.startEl = startEl;
            this.offAt = offAt;
            this.idleBefore = idleBefore;
            this.dir = dir;
            this.name = name;
            this.mid = mid;
        }
    }

    RecAll(Host host, Context ctx, AudioManager am) {
        this.host = host;
        this.ctx = ctx;
        this.am = am;
        Thread t = new Thread(this::loop, "cb-recall");
        t.setDaemon(true);
        t.start();
    }

    /** 起きた時の片付け（前の回の印・カメラの戻し残し）が済んだ（BridgeService の worker から）。済むまで録音アプリを外さない（片付けと入れ違わない・監査1巡目）。 */
    void ready() {
        ready = true;
        poke();
    }

    /** 係が生きている間（入の間・録っている間・外している間）は終わらない。 */
    boolean busy() {
        return on || cur != null || armed;
    }

    /** アプリから（T_RECALL）: 入り切り。keep は外せた時だけ（take）立てる。 */
    void set(boolean yes) {
        known = true;
        if (on != yes) host.log("回線の電話で話した通話も Tsumugi が録る: " + (yes ? "入" : "切"));
        on = yes;
        poke();
    }

    /** T_REC の on（係が起き直した直後で、まだ T_RECALL を受け取っていない時だけ使う＝⚙ で切った後に遅れて届いた T_REC で入に戻らない）。 */
    void setFromRec(boolean yes) {
        if (known) return;
        if (on != yes) host.log("回線の電話で話した通話も Tsumugi が録る: " + (yes ? "入" : "切") + "（電話の様子の知らせから）");
        on = yes;
        poke();
    }

    /** アプリの RingReceiver から（T_REC）: 電話の様子の知らせ。state＝ringing・offhook・idle。名前・番号は鳴った時とかけた時だけ（記録に書かない）。 */
    void phone(Map<String, Object> m) {
        String st = Json.str(m, "state");
        boolean other = Boolean.TRUE.equals(m.get("other"));
        long now = host.el();
        if (st.equals("ringing") && !other) {
            ringNum = Json.str(m, "num");
            ringCname = Json.str(m, "cname");
            ringName = Json.str(m, "name");
            ringInfoAt = now;
            ringAt = Math.max(ringAt, now);
        } else if (st.equals("offhook") && !other) {
            String n = Json.str(m, "num");
            if (!n.isEmpty()) {   // 番号つきと番号なしの2回届く＝番号つきを残す
                outNum = n;
                outCname = Json.str(m, "cname");
                outName = Json.str(m, "name");
                outInfoAt = now;
            }
        } else if (st.equals("idle")) {
            idleAt = Math.max(idleAt, now);
        }
        poke();
    }

    /** 見張り（LineSpy）から知らせが届いた・消えた。 */
    void poke() {
        synchronized (tick) {
            poked = true;
            tick.notifyAll();
        }
    }

    /** ms 待つ（知らせで早く起きる）。知らせで起きたら true。 */
    private boolean nap(long ms) {
        synchronized (tick) {
            if (!poked) {
                try {
                    tick.wait(Math.max(1, ms));
                } catch (InterruptedException ignored) {
                }
            }
            boolean was = poked;
            poked = false;
            return was;
        }
    }

    /** 見回り（1 秒おき・録っている間と通話の間は 0.5 秒）。どの失敗でも止まらない。 */
    private void loop() {
        long lastEl = host.el(), lastTouch = 0, lastTake = -10_000, lastSlip = host.el(), lastCam = 0, lastAdopt = host.el(), lastRead = -10_000;
        int cs = 0, mode = 0;
        String kind = "none";
        boolean poke = true;
        while (true) {
            try {
                long now = host.el();
                boolean slept = now - lastEl > LineRec.SLEPT_MS;   // 見回りの間が空いた＝電話が寝ていた（15 分の点検が来ている）＝印をすぐ書き直す
                lastEl = now;
                if (RecGuard.held() && (slept || now - lastTouch >= LineRec.TOUCH_MS)) {
                    RecGuard.touch();
                    lastTouch = now;
                }
                // 電話の様子を dumpsys でしか読めない機種は、静かな時は 5 秒おきに読む（印の書き直しは毎秒のまま・知らせが来たらすぐ読む）
                if (!host.slow() || poke || cur != null || !kind.equals("none") || now - lastRead >= 5000) {
                    lastRead = now;
                    cs = host.callState();
                    mode = am.getMode();
                    kind = read(cs, mode, now);
                }
                boolean quiet = cs == Session.IDLE && kind.equals("none") && mode == AudioManager.MODE_NORMAL && cur == null;
                if (quiet) {
                    leftToApp = false;
                    appWhy = null;
                    nobodySince = -1;
                }
                if (host.bridgeBusy()) bridgeSeen = now;
                if (host.voipBusy()) voipSeen = now;
                // 録音アプリへ戻す頼み（fallBack）。外す・戻すはこの糸だけ（worker の取り次ぎと並んで RecGuard を触らない）
                String gw = giveWhy;
                if (gw != null) {
                    giveWhy = null;
                    if (armed) give(LineRec.whyApp(gw));
                }
                if (stopsPending.get() == 0) stuckSince = -1;
                // 入り切り（外す・戻す）は通話の無い時だけ（通話の途中で外すと録音アプリの録音が途切れ、戻すと録音アプリが拾い直して取り合う）。
                // 閉じる仕事が詰まっている間（worker が止まっている）は外し直さない（録り始めも進まない＝録音アプリに任せたまま）
                if (on && ready && !closing && !armed && quiet && stuckSince < 0 && now - lastTake >= 5000) {
                    take();
                    lastTake = armWhy.equals("ng") ? now + 55_000 : now;   // 外せない時は 1 分おき（毎回 pm を起こさない）
                    // 外した直後は 10 秒で一度見直す（版の入れ替えで、終わっていく前の係の後始末が録音アプリを入れ直す事がある）
                    if (armed) lastSlip = now - 20_000;
                } else if (!on && armed && cur == null && !host.bridgeBusy() && !host.voipBusy()) {
                    give("⚙ で切った");
                }
                // 外したはずの印が無くなった（誰かが戻した）＝外していない扱いへ（静かになったら取り直す）。録音アプリと二重に録らない（監査1巡目）
                if (armed && armWhy.equals("off") && !RecGuard.held()) {
                    armed = false;
                    RecGuard.keep(false);
                    host.log("録音アプリの係が戻されていた＝回線の電話の通話は録音アプリに任せ、静かになったら外し直す（pid=" + android.os.Process.myPid() + "）");
                }
                if (armed && quiet && now - lastSlip >= 30_000) {
                    lastSlip = now;
                    if (RecGuard.slipped()) host.log("録音アプリの係が戻っていたので、もう一度外した（回線の電話で話した通話も Tsumugi が録る）");
                }
                // カメラの守りの戻し残し（kill・再起動の後・戻すのに失敗した）を直す。取り次ぎの最中は触らない
                if (now - lastCam >= 60_000 && !host.voipBusy()) {
                    lastCam = now;
                    // 0.5.17: ビデオで回線の電話へ戻して残している間（on）は戻さない・「戻し残し: none」も書かない
                    if (CamGuard.NOTE.exists() && !CamGuard.on()) host.log("LINE のカメラの守りの戻し残し: " + CamGuard.recover("見回り"));
                }
                // 前の係が書きかけで残した録音の名前を直す（係が起きたままなので、起きた時だけでは足りない）。静かな時だけ（書いている途中の物に触らない）
                if (now - lastAdopt >= 600_000 && quiet && !host.bridgeBusy() && !host.voipBusy()) {
                    lastAdopt = now;
                    int n = Recorder.adoptParts();
                    if (n > 0) host.log("書きかけで残っていた録音 " + n + " 本の名前を直した");
                }
                Rec r = cur;
                // 手を引いた回は次を録り始めない（録音アプリへ戻すのは次の回＝まだ外したままの間に新しい録音を積まない・監査3巡目）
                if (r != null && watchRec(r, now)) {
                    // 何もしない
                } else if (r == null) {
                    maybeStart(kind, now);
                } else {
                    maybeStop(r, kind, cs, now);
                }
                watchNobody(kind, now);
                poke = nap(cur != null || cs != Session.IDLE || !kind.equals("none") ? 500 : 1000);
            } catch (Throwable t) {
                host.log("回線の電話の通話の見回りで失敗: " + ShellEnv.cause(t));
                ShellEnv.sleep(2000);
            }
        }
    }

    /** 電話の様子の移り変わりを覚え、今の通話の種類を返す（LineRec.kind）。 */
    private String read(int cs, int mode, long now) {
        if (cs == Session.RING && lastCs != Session.RING) ringAt = Math.max(ringAt, now);
        if (cs == Session.IDLE && lastCs != Session.IDLE) idleAt = Math.max(idleAt, now);
        if (cs == Session.OFFHOOK && lastCs != Session.OFFHOOK) offAt = now;
        lastCs = cs;
        // 段4-0: 表の取り次いでよい行（知らせ・釦の見分けを確かめた行）を順に見て、通話中の知らせかマイクのある
        // アプリを今の通話のアプリにする（1 度に 1 本＝先に見つけた1つ）。どれも無ければ鳴っているアプリ、それも無ければ表の最初の行。
        // 0.5.14: 見るのは LINE の行と、取り次ぎを入にした行だけ（WhatsApp・Telegram は既定で切＝入にするまで回線の電話で話した通話も録らない＝0.5.13 と同じ）。
        // Telegram（通話中の知らせを出さない）は「そのアプリのマイク」で見つける（m）
        VoipApps.App pick = null, ringApp = null, first = null;
        boolean note = false, lineRec = false, rang = false;
        int pickUid = -1;
        for (VoipApps.App a : VoipNotes.recApps()) {
            if (!a.ready()) continue;
            if (first == null) first = a;
            int u = uidOf(a.pkg);
            boolean n = VoipNotes.anyOngoing(a.pkg);
            // そのアプリのマイク（取り込みの一覧を読むのは通話らしい時だけ＝静かな時は読まない）
            boolean m = u >= 0 && (mode == AudioManager.MODE_IN_COMMUNICATION || cs == Session.OFFHOOK || n) && VoipAudio.recording(am, u);
            if (VoipNotes.anyRinging(a.pkg)) {
                rang = true;
                if (ringApp == null) ringApp = a;
            }
            if (pick == null && (n || m)) {
                pick = a;
                note = n;
                lineRec = m;
                pickUid = u;
            }
        }
        if (pick == null) {
            pick = ringApp != null ? ringApp : first;
            pickUid = pick == null ? -1 : uidOf(pick.pkg);
        }
        if (pick != null) {
            seenApp = pick;
            seenUid = pickUid;
        }
        boolean ringing = cs == Session.RING || rang;
        String k = LineRec.kind(cs, mode, note, lineRec, ringing, cs == Session.OFFHOOK && offAt >= 0 ? now - offAt : 0);
        // 見分けた印（記録用・実機で回線の電話の LINE が音の形を VoIP にするか・マイクが見えるかを記録から読む＝設計メモ（非公開） 15 の ⑨・監査3巡目）
        seenNow = "cs=" + cs + " mode=" + mode + " note=" + (note ? 1 : 0) + " mic=" + (lineRec ? 1 : 0);
        // LINE の鳴り（着信の知らせ）と通話の始まり・終わり（回線の電話で出たか・かけたかの見分け）
        boolean line = k.equals("line");
        if (rang) lineRangAt = now;
        if (line && lineSince < 0) lineSince = now;
        if (!line && lineSince >= 0) {
            lineSince = -1;
            lineEndAt = now;
        }
        // LINE の鳴りが通話にならずに消えた（出なかった・相手がやめた）＝その後の通話は「かけた」（3 秒＝鳴り → 通話中の入れ替わりをまたぐ）
        if (!line && !rang && lineRangAt >= 0 && now - lineRangAt > 3000 && lineEndAt < lineRangAt) lineEndAt = now;
        return k;
    }

    /** アプリの uid（見つかった物だけ覚える＝入れ直した・まだ入っていないアプリは次の見回りで引き直す）。 */
    private int uidOf(String pkg) {
        Integer u = uids.get(pkg);
        if (u != null) return u;
        int v = VoipAudio.uidOfPackage(ctx, pkg);
        if (v >= 0) uids.put(pkg, v);
        return v;
    }

    private void take() {
        String r = RecGuard.hold();
        armWhy = r;
        armed = r.equals("off") || r.equals("none");
        RecGuard.keep(armed);
        host.log("録音アプリの係: " + (r.equals("off") ? "外したままにした（回線の電話で話した通話も Tsumugi が録る）"
                : r.equals("none") ? "録音アプリが入っていない（回線の電話で話した通話は Tsumugi だけが録る）" : "外せない（録音アプリに任せる・1 分後にもう一度）"));
    }

    /** 録音アプリへ戻す（keep を降ろして戻す）。 */
    private void give(String why) {
        armed = false;
        armWhy = "-";
        RecGuard.keep(false);
        String r = RecGuard.restore(true);
        host.log("録音アプリの係を戻した（" + why + "）: " + (r.equals("ok") ? "つながった" : r.equals("none") ? "戻す物が無い" : "つながらない（15分の点検が結び直す）"));
    }

    private void maybeStart(String kind, long now) {
        boolean sim = kind.equals("sim"), line = kind.equals("line");
        if (!sim && !line) return;
        // 受け手を鳴らしていた着信は、取り次ぎ（Session）が録るか決め終わるのを待つ（鳴らしていなければ待たない＝名乗りを落とさない）。
        // LINE はいつも少し待つ（取り次ぎが回線の電話へ戻す・切るのを待つ＋SIM に出た直後で音の形がまだ通話になっていない間を LINE と見ない・監査2巡目）
        if (sim && now - bridgeSeen < 3000 && offAt >= 0 && now - offAt < LineRec.SETTLE_MS) return;
        if (line && lineSince >= 0 && now - lineSince < LineRec.SETTLE_MS) return;
        if (sim ? host.bridgeBusy() : host.voipBusy()) return;   // 受け手で出た・取り次いでいる通話は取り次ぎが録る
        if (!on || !armed) {
            leaveToApp(line ? seenApp.id : null, appWhy != null ? appWhy : armWhy.equals("ng") ? "ng" : "mid");
            return;
        }
        if (sim) {
            String dir = LineRec.dir(ringAt, idleAt, offAt >= 0 ? offAt : now);
            final Rec r = new Rec(null, System.currentTimeMillis(), now, offAt, idleBefore(), dir, "", "");
            nameSim(r);
            cur = r;
            host.work("回線の電話の通話を録る（電話）", () -> {
                if (r.stopping) return;
                if (host.bridgeBusy()) {   // 決める間に取り次ぎが始めた（受け手で出た等）＝そちらに任せる
                    if (cur == r) cur = null;
                    return;
                }
                CallAudio a = new CallAudio(ctx, am, host::log, false, false, r.startMs, true, r.mid, r.dir);
                r.sim = a;
                r.recAt = host.el();
                a.start(null);
                host.log("回線の電話の通話（電話・" + (r.dir.equals("in") ? "出た" : "かけた") + "）: Tsumugi が録る（" + a.how + "）");
            });
            return;
        }
        final VoipApps.App app = seenApp;   // 段4-0: 見回りが見分けた通話のアプリ（今は LINE の行だけ）
        String target = app.pkg;
        VoipNotes.Got g = VoipNotes.ongoing(target);
        String dir = LineRec.dir(lineRangAt, lineEndAt, lineSince >= 0 ? lineSince : now);
        final Rec r = new Rec(app, System.currentTimeMillis(), now, lineSince, lineEndAt, dir, "", "");
        nameLine(r, g, target);
        final int uid = g != null && g.uid >= 0 ? g.uid : seenUid;
        final String media = g == null ? "知らせなし（音で見つけた）" : g.note.videoSign() ? "ビデオ（音だけ録る）" : "音声";
        final String seen = seenNow;
        cur = r;
        host.work("回線の電話の通話を録る（" + app.label + "）", () -> {
            if (r.stopping) return;
            if (host.voipBusy()) {
                if (cur == r) cur = null;
                return;
            }
            VoipRec v = new VoipRec(ctx, am, host::log, uid, r.startMs, r.mid, r.dir);
            r.recAt = host.el();
            boolean ok = v.start();
            // 口を開けてから覚える（開く途中で詰まったら、見張り watchRec が「録り始めが動かない」と見て閉じる仕事を後ろに積む・監査3巡目）
            if (ok) r.voip = v;
            host.log("回線の電話の通話（" + app.label + "・" + media + "・" + (r.dir.equals("in") ? "出た" : "かけた") + "）: " + (ok ? "Tsumugi が録る" : "録れない（録音の口を開けない）")
                    + "（見分け " + seen + "）");
            if (!ok) {
                v.stop();
                if (cur == r) cur = null;
                fallBack("fail");
                leaveToApp(app.id, "fail", true);
            }
        });
    }

    /** この通話の前に待ち受けに戻った時（今の通話の始まりより前の物）。 */
    private long idleBefore() {
        long i = idleAt;
        return offAt >= 0 && i > offAt ? -1 : i;
    }

    /** SIM の録音の名前（今の通話に届いた名前・番号だけを使う＝前の通話の相手を付けない）。 */
    private void nameSim(Rec r) {
        boolean in = r.dir.equals("in");
        boolean use = LineRec.useInfo(r.dir, in ? ringInfoAt : outInfoAt, r.idleBefore, r.offAt);
        String num = use ? (in ? ringNum : outNum) : "", cname = use ? (in ? ringCname : outCname) : "", name = use ? (in ? ringName : outName) : "";
        r.mid = RecName.mid(RecName.PHONE, RecName.contactOnly(cname), num);
        r.name = name.isEmpty() ? (in ? "着信" : "相手") : name;
    }

    /** LINE の録音の名前（知らせの題・番号は空）。知らせがまだ無い（見張りが遅い・落ちている）時は名前の欄が空。 */
    private void nameLine(Rec r, VoipNotes.Got g, String target) {
        String title = g == null ? "" : Words.nameOnly(g.note.title);
        r.mid = RecName.mid(target, title, "");
        r.name = g == null ? "" : g.note.name();
    }

    /** 録音アプリに任せた（この通話で1回だけ記録）。録音アプリの係がつながっていなければ「誰も録っていない」（赤）。 */
    private void leaveToApp(String app, String why) {
        leaveToApp(app, why, false);
    }

    /** giving＝これから録音アプリへ戻す所（係がまだつながっていなくても「録音アプリ」と数える）。見回りと worker の両方から呼ぶ＝1行だけ（synchronized）。 */
    private synchronized void leaveToApp(String app, String why, boolean giving) {
        if (!on || leftToApp) return;
        leftToApp = true;
        boolean recOn = giving || RecGuard.enabled();
        VoipApps.App a = VoipApps.byId(app);
        host.log("回線の電話の通話（" + (app == null ? "電話" : a == null ? "通話アプリ" : a.label) + "）: 録音は通話録音アプリに任せた（" + LineRec.whyApp(why) + "）" + (recOn ? "" : "・録音アプリの係がつながっていない"));
        summary(app, "", System.currentTimeMillis(), recOn ? "app" : "none", why, null);
    }

    /**
     * 取りこぼしよけ（監査1巡目 重要）: 通話の様子なのに SIM とも LINE とも分からない（ほかの通話アプリ・印の見えない LINE）が NOBODY_MS 続き、
     * つむぎが外したまま誰も録っていない＝録音アプリへ戻す（鳴っている間・通話の様子でない VoIP の形は数えない＝LineRec.kind の other）。
     */
    private void watchNobody(String kind, long now) {
        boolean nobody = armed && cur == null && kind.equals("other") && !host.bridgeBusy() && !host.voipBusy();
        if (!nobody) {
            nobodySince = -1;
            return;
        }
        if (nobodySince < 0) nobodySince = now;
        if (now - nobodySince < LineRec.NOBODY_MS) return;
        nobodySince = -1;
        host.log("回線の電話の通話: SIM とも LINE とも分からない通話が " + LineRec.NOBODY_MS / 1000 + " 秒続いた＝通話録音アプリへ戻す（見分け " + seenNow + "）");
        fallBack("other");
        leaveToApp(null, "other", true);
    }

    /**
     * 録音の見張り（監査2巡目 重要＝録り始め・閉じる仕事の中で worker が詰まると、録音が残る・誰も録らない）。手を引いたら true（cur を空にした）。
     *   - 録り始めの仕事が SETTLE＋CHECK の間に動かない＝閉じる仕事を後ろに積んで（後から動いて始めても必ず閉じる）手を引き、録音アプリへ戻す。
     *   - 閉じる仕事が STOP_MAX_MS 終わらない＝worker が詰まった＝手を引き、閉じる仕事が終わるまで外し直さない（録音アプリに任せる）。
     */
    private boolean watchRec(Rec r, long now) {
        if (!r.stopping && r.sim == null && r.voip == null && now - r.startEl > LineRec.SETTLE_MS + LineRec.CHECK_MS) {
            host.log("回線の電話の通話: 録り始めの仕事が " + (LineRec.SETTLE_MS + LineRec.CHECK_MS) / 1000 + " 秒動かない＝通話録音アプリへ戻す");
            r.failed = true;
            stop(r, "録り始めが進まない");
            if (cur == r) cur = null;
            stuckSince = now;   // worker が詰まっている＝閉じる仕事が終わるまで外し直さない（通話ごとに外して戻すを繰り返さない・監査3巡目）
            fallBack("fail");
            leaveToApp(r.line ? r.app.id : null, "fail", true);
            return true;
        }
        if (r.stopping && r.stopAt >= 0 && now - r.stopAt > STOP_MAX_MS) {
            host.log("回線の電話の通話: 録音を閉じる仕事が " + STOP_MAX_MS / 1000 + " 秒終わらない＝手を引き、通話録音アプリへ戻す");
            if (cur == r) cur = null;
            stuckSince = now;
            fallBack("fail");
            return true;
        }
        return false;
    }

    /**
     * つむぎが録れない＝取りこぼさないよう、その通話の残りは録音アプリへ戻す（見回りの糸が give する＝係を戻す＝録音アプリが拾い直せれば録る）。
     * 通話が終わって静かになったら、また外す（take）。どの糸から呼んでもよい。
     */
    private void fallBack(String why) {
        appWhy = why;
        giveWhy = why;
        poke();
    }

    /** LINE の鳴り（RINGING の知らせ）を最後に見た時・通話になった時・終わった時（in／out の見分け・起動からの ms・負＝見ていない）。 */
    private volatile long lineRangAt = -1, lineSince = -1, lineEndAt = -1;

    /** 見張りから知らせの写しが届いた時（BridgeService.vnote）: LINE の鳴りを覚えて、見回りを起こす。 */
    void lineNote(VoipNote n) {
        if (n != null && n.kind() == VoipNote.Kind.RINGING) lineRangAt = host.el();
        poke();
    }

    private void maybeStop(Rec r, String kind, int cs, long now) {
        if (r.stopping) return;
        // SIM の音が入らない（VOICE_CALL を開けない）＝閉じて、その通話の残りは録音アプリへ（録り始めの仕事が動いた時から数える）
        if (!r.line && !r.checked && r.recAt >= 0 && now - r.recAt > LineRec.CHECK_MS) {
            r.checked = true;
            CallAudio a = r.sim;
            if (a != null && cs != Session.IDLE && a.recSeconds() < 1.0) {
                host.log("回線の電話の通話（電話）: 録り始めて " + LineRec.CHECK_MS / 1000 + " 秒、音が入らない＝閉じて、残りは通話録音アプリへ戻す");
                r.failed = true;
                stop(r, "Tsumugi が録れない");
                return;
            }
        }
        boolean end;
        String why;
        if (!r.line) {
            end = cs == Session.IDLE;
            why = "通話の終わり";
        } else {
            // 録り始めに知らせ（相手の名前）がまだ無かった＝届いたら名前を付ける（閉じる時に付く）
            if (r.name.isEmpty()) {
                String t = r.app.pkg;
                VoipNotes.Got g = VoipNotes.ongoing(t);
                if (g != null) {
                    nameLine(r, g, t);
                    VoipRec v = r.voip;
                    if (v != null) v.retitle(r.mid);
                }
            }
            // LINE＝音の形と LINE のマイク・知らせで見る（知らせだけで決めない＝古い知らせで録り続けない）。SIM の通話が始まった（LINE は保留）も終わり
            boolean still = kind.equals("line");
            if (still) r.goneAt = -1;
            else if (r.goneAt < 0) r.goneAt = now;
            end = !still && now - r.goneAt >= LineRec.LINE_GONE_MS;
            why = kind.equals("sim") ? "SIM の通話が始まった" : r.app.label + " の通話が終わった";
        }
        if (!end && now - r.startEl > LineRec.MAX_MS) {
            end = true;
            why = LineRec.MAX_MS / 3600_000 + " 時間を越えた";
        }
        if (!end && !r.line && host.bridgeBusy()) {
            // 録っている間に取り次ぎが同じ通話を録り始めることは無い（通話中は鳴らさない）が、念のため二重に録らない
            end = true;
            why = "取り次ぎが録り始めた";
        }
        if (end) stop(r, why);
    }

    private void stop(final Rec r, final String why) {
        r.stopping = true;
        r.stopAt = host.el();
        stopsPending.incrementAndGet();
        host.work("回線の電話の通話の録音を閉じる", () -> {
            try {
                close(r, why);
            } finally {
                stopsPending.decrementAndGet();
                poke();
            }
        });
    }

    /** 閉じる仕事の中身（worker）。 */
    private void close(final Rec r, final String why) {
        {
            // 録り始めより後に届いた名前・番号（アプリが寝ていて T_REC が遅れた・見張りの知らせが遅れた）で名前を付け直す
            try {
                String was = r.mid;
                if (r.line) {
                    String t = r.app.pkg;
                    VoipNotes.Got g = VoipNotes.ongoing(t);
                    if (g != null && !Words.nameOnly(g.note.title).isEmpty()) nameLine(r, g, t);   // 知らせが消えた後・題が無い時は付け直さない
                } else {
                    nameSim(r);
                }
                if (!r.mid.equals(was)) {
                    if (r.sim != null) r.sim.retitle(r.mid);
                    if (r.voip != null) r.voip.retitle(r.mid);
                }
            } catch (Throwable ignored) {
            }
            CallAudio.Result res = null;
            try {
                if (r.sim != null) res = r.sim.stop();
                else if (r.voip != null) res = r.voip.stop();
            } catch (Throwable t) {
                host.log("回線の電話の通話の録音を閉じる所で失敗: " + ShellEnv.cause(t));
            } finally {
                if (cur == r) cur = null;
                poke();
            }
            if (r.sim == null && r.voip == null) return;   // 始める前に取り次ぎへ譲った・録り始めが動かずに手を引いた
            host.log("回線の電話の通話の終わり（" + why + "）");
            if (r.failed) {
                // 録れなかった分は「録音アプリに任せた・つむぎが録れなかった」の1行にまとめる（ここで出す＝閉じる間に通話が終わっても0件にしない）
                fallBack("fail");
                leaveToApp(r.line ? r.app.id : null, "fail", true);
                return;
            }
            summary(r.line ? r.app.id : null, r.name, r.startMs, "baton", r.dir, res);
        }
    }

    /** 係が終わる時（shutdown・版の入れ替え）: 録っている物を閉じる（係の1本の糸で・終わる仕事より先に積む）。もう外し直さない。 */
    void stopNow(String why) {
        closing = true;
        Rec r = cur;
        if (r != null && !r.stopping) stop(r, why);
    }

    /** 終わる所（stopNow の後）＝録音アプリを外し直さない・録り始めない（新しい版の係と取り合わない）。 */
    private volatile boolean closing;

    /** 「済んだ通話」（why=f7）をアプリへ。by＝baton・app・none。録音の名前は相手を伏せた形（RecName.safe）。 */
    private void summary(String app, String name, long at, String by, String dirOrWhy, CallAudio.Result res) {
        String file = res != null && res.file != null ? RecName.safe(res.file.getName()) : "";
        double sec = res == null ? 0 : res.seconds;
        long peak = res == null ? -1 : res.recPeak;
        boolean line = app != null;
        long far = res == null || !line ? -1 : res.downPeak, near = res == null || !line ? -1 : res.upPeak;
        String v = LineRec.verdict(by, file, sec, peak, line, far, near);
        Map<String, Object> m = Json.obj("at", at, "name", name, "why", "f7", "by", by, "sec", (long) Math.round(sec), "file", file,
                "peak", peak, "v", v, "ours", by.equals("baton"));
        if (by.equals("baton")) m.put("dir", dirOrWhy);
        else m.put("left", dirOrWhy == null ? "" : dirOrWhy);
        if (line) {
            m.put("app", app);
            m.put("down", far);
            m.put("up", near);
        }
        host.finished(Json.write(m));
    }

    /** 点検の1行（on|off・外している訳＝off|none・wait（静かになったら外す）・ng（外せない）・録っている物）。 */
    String diag() {
        Rec r = cur;
        String a = armed ? armWhy : !on ? "-" : armWhy.equals("ng") ? "ng" : "wait";
        return (on ? "on" : "off") + " " + a + (r == null ? "" : r.line ? " rec-line" : " rec-phone");
    }
}
