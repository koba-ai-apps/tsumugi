package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.media.AudioManager;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

import io.github.kobaaiapps.tsumugi.core.CamKeep;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Link;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.RecName;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.Session;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.VoipAfter;
import io.github.kobaaiapps.tsumugi.core.VoipNote;
import io.github.kobaaiapps.tsumugi.core.VoipState;
import io.github.kobaaiapps.tsumugi.core.Wire;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * ほかのアプリ（LINE）の着信1本の取り次ぎ（設計メモ（非公開））。核の Session（lateGuard）を使い、手（Session.Fx）と様子の元だけ LINE 用にした物。
 * SIM の着信の手（BridgeService.Hands）とは分けた（SIM の道を触らない）。
 *   様子の元: VoipState（LINE の知らせ・音の形と LINE の取り込み＝0.5 秒おき・知らせが消えたと届いたらすぐ＝0.5.7）。
 *   出る: guard（録音アプリの係を外す）→ answer（混ぜ場を登録 → answerSent → LINE の［応答］を押す）。順は係の1本の糸が守る。
 *   切る: 鳴っている間は［拒否］（押せなければ abort＝ほかの受け手も鳴り止む）・話している間は［終了］（押せない時は混ぜ場を残して無音・回線の電話に知らせ）。
 *   受け手との線が切れた（0.5.4・Q6）: 混ぜ場を残して無音を流し、出た受け手へ繋ぎ直す（rejoin）。60 秒で戻らなければ［終了］。話す前の線切れは［終了］。
 *   回線の電話で SIM の電話に出た: 混ぜ場を外して LINE を回線の電話へ戻す（回線の電話の前に人が居る）。
 *   Session の鍵の中から呼ばれる audioPcLost は Session の読むだけの物（winner・awaitingBack）を同じ糸で読む（入り直せる鍵）。
 *   終わった後: 知らせが消えるまで鍵を覚え（鳴らし直さない）、応答を押したのに話さないまま終わった通話が遅れて繋がったら［終了］を押す（VoipAfter）。
 *   ビデオで回線の電話へ戻した後（0.5.17）: カメラの守りは外さず、そのアプリの通話が終わるまで残して見張り、終わったら戻す（CamKeep・afterWatch・restoreKept）。
 *   見張り: 見回りの拍が 30 秒止まったら、録音アプリの係を戻して係ごと落ちる（混ぜ場は Android が外す）。1本は最長 MAX_CALL_MS。
 * Session の鍵の中から呼ばれる手は、鍵を取らずに host.work（係の1本の糸）へ渡す（BridgeService の鍵の決まりと同じ）。
 */
final class VoipCall implements Session.Fx {
    /** 係（BridgeService）から借りる物。 */
    interface Host {
        void log(String s);

        void work(String what, Runnable r);

        void sendLater(Link l, Map<String, Object> m);

        void closeLater(Link l);

        /** 終わりの知らせ（最近の通話・アプリへ）。 */
        void finished(String json);

        long el();

        /** 回線の電話に知らせを1つ出す（shell の名前で）。 */
        void note(String text);

        /** 終わった後の見張りも済んだ（係はこの鍵を忘れてよい）。 */
        void forget(VoipCall c);
    }

    static final long POLL_MS = 500, NOTE_MS = 1500;
    /** 見回りの拍が止まったと見る長さ（係が固まった＝落ちて Android に混ぜ場を外させる）。 */
    static final long STUCK_MS = 30_000;
    /** 1本の取り次ぎの最長（越えたら LINE を切って打ち切る・設計メモ（非公開） の 9）。 */
    static final long MAX_CALL_MS = 4 * 3600_000L;
    /** 鳴っている間の最長（写しが古いまま残っても受け手を鳴らし続けない・コードの査読 重要5）。 */
    static final long MAX_RING_MS = 120_000;
    /** 釦を押してから知らせが替わるのを待つ長さ（押せたかの確かめ・コードの査読 重要1）。 */
    static final long PRESS_CHECK_MS = 4000;
    /**
     * 受け手との線が切れた時に繋ぎ直しを待つ長さ（使う人の決め Q6＝C・11/25）。その間 LINE へは無音を流し（回線の電話の周りの音を相手へ流さない）、
     * 出た受け手へ REJOIN_EVERY_MS おきに繋ぎ直す。戻らなければ LINE の［終了］を押す。
     */
    static final long REJOIN_MS = 60_000, REJOIN_EVERY_MS = 3000;

    final Session session;
    final String target, name;
    private final Host host;
    private final Context ctx;
    private final AudioManager am;
    private final int uid;
    private final List<Pc> list;
    private final AtomicReferenceArray<Link> links;
    private final long startMs, born;
    /** 様子の決め方（0.5.14: 通話中の知らせを出さないアプリは音の形で＝VoipState(audioTalk)）。 */
    private final VoipState vs;

    volatile String key;
    private volatile VoipAudio audio;
    /** 録音アプリの係（none・off・skip＝外せなかった・ok・ng）。worker の中だけで書く。 */
    private volatile String guard = "none";
    /** 0.6.5: 受け手に繋がった通話を録るか（BridgeService が conf の recfwd から入れる・false＝録音アプリの係にも触らず自分も録らない）。 */
    volatile boolean recFwd = true;
    private volatile boolean guardTaken, pressed, talked, ended;
    /** カメラの守り（0.5.8）をかけにいった（後始末で必ず戻しにいく）。 */
    private volatile boolean camTaken;
    /**
     * 0.5.17 ビデオ通話と分かって回線の電話へ戻した（videoBack・videoBeforeAnswer）＝カメラの守りを取り次ぎの終わり（audioStop）で戻さず、そのアプリの通話が終わるまで残す
     * （afterWatch が CamKeep で終わりを見て restoreKept で戻す）。守りをかけられていた時（CamGuard.on）だけ。camTaken・camKeep・ended の上げ下げは camLock の中で
     * （audioStop の戻しと restoreKept が重ならない・二重に戻さない）。
     */
    private volatile boolean camKeep;
    private final Object camLock = new Object();
    /**
     * 0.5.18 この着信に［応答］を一度でも送りにいった（送れたか分からない時も）。camLock の中で立てる。立っていなければ、その後も送らない（gaveBack）＝
     * アプリの通話は回線の電話の人が出る以外に繋がらない＝ビデオと分かっても守りを残さない（回線の電話で出ればカメラを使える）。立っていれば遅れて繋がるかもしれない＝0.5.17 のまま残す。
     */
    private volatile boolean answerPressed;
    /**
     * 0.5.16 カメラの見張り（回線の電話でこのアプリがカメラを開いたか・logcat）。camSign＝当たった印「カメラ（camera ID n）」（見回りの糸が読む）・
     * endWhy＝この取り次ぎの終わりを待っている受け手へ伝える訳（ふつう end・ビデオで回線の電話へ戻した時は f7video・0.5.18 から［応答］を押す前に止めた時は f7ring）。
     */
    private volatile CamWatch camWatch;
    private volatile String camSign;
    private volatile String endWhy = "end";
    /** 応答を押した時刻（起動からの ms・-1＝押していない／後で切らない）。押す前に書く（コードの査読 重要7）。 */
    private volatile long pressedAt = -1;
    /** 応答を押そうとした（押せたか分からない時も）。回線の電話で SIM に出たら外す。 */
    private volatile boolean tried;
    /**
     * 混ぜ場を外す前に LINE を切る（監査 2026-11-25: 係が止まる・⚙ を切った時に、混ぜ場だけ外れて LINE が回線の電話のマイクで続き、周りの音が相手へ流れた）。
     * lastOwn＝最後に見えた自分の知らせ（控えが消えた後も［終了］を送れる）・gaveBack＝LINE を回線の電話の人へ戻した（切らない）・
     * cutTried＝［終了］・［拒否］をもう押した（押せなかった時の知らせも出した）。
     */
    private volatile VoipNotes.Got lastOwn;
    private volatile boolean gaveBack, cutTried;
    /** 話している間に LINE の音の手がかり（mode が通話・LINE の取り込み）を一度でも見た（見ていなければ「話していない」を音で決めない）。 */
    private volatile boolean sawBusy;
    /** 取り次ぎを始めた時の控えの消し回数（VoipNotes.wipes）。違えば控えが途中で消された＝知らせが無くても LINE は続いているかもしれない。 */
    private final long wipesAtStart = VoipNotes.wipes();
    private volatile long beat;
    private long talkStart, talkEnd;
    private CallAudio.Result result;

    /** 取り次いでいるアプリ（表 VoipApps の行・段4-0）。target はそのパッケージ名。 */
    final io.github.kobaaiapps.tsumugi.core.VoipApps.App app;
    /**
     * 記録と回線の電話への知らせの頭（アプリの名前・0.5.14）。LINE の行は「LINE」＝0.5.13 までと同じ字（test/emu/voip.sh・rec.sh が見ている）。
     * LH＝「<名前>: 」（記録の行の頭）。
     */
    private final String L, LH;
    /** 0.5.14: 通話中の知らせに［終了］が無いアプリ（Telegram）で、受け手との線だけ終えて回線の電話の通話の終わりを待っている（letGo の後）。 */
    private volatile boolean letGone;

    VoipCall(Host host, Context ctx, AudioManager am, io.github.kobaaiapps.tsumugi.core.VoipApps.App app, String key, int uid, String name, List<Pc> list,
             long startMs) {
        this.host = host;
        this.ctx = ctx;
        this.am = am;
        this.app = app;
        this.L = app.label;
        this.LH = app.label + ": ";
        this.vs = new VoipState(app.audioTalk());
        this.target = app.pkg;
        this.key = key;
        this.uid = uid;
        this.name = name;
        this.list = list;
        this.links = new AtomicReferenceArray<>(list.size());
        this.startMs = startMs;
        this.born = host.el();
        this.beat = born;
        // 受け手の画面に LINE の印（11/25 Q3）。試しのエミュレーターでは偽の通話アプリが LINE の行＝同じく "line"。段4-0: 表の行の印
        this.session = new Session(this, Long.toHexString(startMs), name, list.size(), born).lateGuard().app(app.id)
                .back(REJOIN_MS / 1000);
    }

    /** 回線の名前（名乗りの pair・繋ぎ直しの線に使う）。 */
    private volatile String phone = "";

    /** 受け手ぜんぶへの線と、様子の見回り・固まりの見張りを始める。 */
    void begin(String phone) {
        this.phone = phone;
        AtomicInteger left = new AtomicInteger(list.size());
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            Thread t = new Thread(() -> pcLoop(idx, list.get(idx), phone, left), "cb-voip-pc" + i);
            t.setDaemon(true);
            t.start();
        }
        Thread poll = new Thread(this::pollLoop, "cb-voip-poll");
        poll.setDaemon(true);
        poll.start();
        Thread dog = new Thread(this::watchdog, "cb-voip-dog");
        dog.setDaemon(true);
        dog.start();
    }

    // ---- 線（BridgeService.pcLoop から折り返し・宛先の伝えを除いた物）

    private void pcLoop(int i, Pc pc, String phone, AtomicInteger left) {
        Session s = session;
        Link l = null;
        try {
            for (int attempt = 1; l == null; attempt++) {
                try {
                    l = Link.connect(pc, phone, 3000);
                } catch (Link.Refused e) {
                    if (!busyAgain(e.why, attempt)) throw e;
                } catch (Relay.No e) {
                    if (!busyAgain(e.why, attempt)) throw e;
                } catch (IOException e) {
                    if (attempt >= 3 || s.state() != Session.St.RINGING) throw e;
                    ShellEnv.sleep(1500);
                }
            }
            links.set(i, l);
            host.log(LH + "受け手 " + (i + 1) + "（" + pc.name + "）に繋がった");
            if (!s.pcUp(i, false)) {
                host.log(LH + "受け手 " + (i + 1) + " は同じ線がもうある＝閉じる");
                return;
            }
            while (!l.isClosed() && s.state() != Session.St.DONE) {
                Wire.Frame f = l.read(15000);
                if (f.type == Wire.AUDIO) {
                    VoipAudio a = audio;
                    if (a != null && s.hears(i)) a.up(f.body);
                } else {
                    Map<String, Object> m = f.json();
                    String t = Json.str(m, "t");
                    if (!t.equals("pong")) host.log(LH + "受け手 " + (i + 1) + " から: " + t);
                    s.pcJson(i, m, host.el());
                }
            }
        } catch (Link.Refused e) {
            host.log(LH + "受け手 " + (i + 1) + "（" + pc.name + "）に断られた: " + e.why);
        } catch (Relay.No e) {
            host.log(LH + "受け手 " + (i + 1) + "（" + pc.name + "）は中継に断られた: " + e.why);
        } catch (SocketTimeoutException e) {
            host.log(LH + "受け手 " + (i + 1) + " から 15 秒なにも来ない＝切れたと見る");
        } catch (IOException e) {
            if (l == null) host.log(LH + "受け手 " + (i + 1) + "（" + pc.name + "）に繋がらない");
            else if (s.state() != Session.St.DONE && !l.isClosed()) host.log(LH + "受け手 " + (i + 1) + " との線が切れた");
        } catch (Throwable t) {
            host.log(LH + "受け手 " + (i + 1) + " の線で失敗: " + ShellEnv.cause(t));
        } finally {
            if (l != null) closeAfterSends(s, l);
            s.pcDown(i);
            if (left.decrementAndGet() == 0 && s.state() == Session.St.RINGING) s.abort("nopc");   // 誰にも繋がらない＝手を引く（LINE は回線の電話で鳴るだけ）
        }
    }

    private boolean busyAgain(String why, int attempt) {
        if (!"busy".equals(why) || attempt > 4 || session.state() != Session.St.RINGING) return false;
        ShellEnv.sleep(800);
        return session.state() == Session.St.RINGING;
    }

    /**
     * 今のこの取り次ぎの知らせ。鍵ちょうどの物だけ（応答を押した後に限り、鍵の違う通話中を自分の物と見て鍵を追う＝鍵を替えるアプリ）。
     * 鍵の違う着信は決して拾わない（コードの査読 致命2）。
     */
    private VoipNotes.Got read() {
        VoipNotes.Got g = VoipNotes.find(target, key, pressedAt >= 0);
        if (g != null) {
            key = g.note.key;
            lastOwn = g;
        }
        return g;
    }

    /**
     * 釦を押して、釦の役目どおりに替わったか（VoipNote.pressDone）を PRESS_CHECK_MS 待って確かめる。替わらなければ係が直に送って、もう一度待つ
     * （見えない画面が押せなかった時の予備・コードの査読 重要1／再検査の重要1＝応答は通話中が現れた時・拒否と終了は知らせが消えて通話中も無い時だけ）。
     */
    private boolean pressChecked(VoipNotes.Got g, int role) {
        String k = g.note.key;
        // ［終了］は、押す前に LINE が話していて（音の形・取り込み）押した後にそれが止んだ時も「切れた」と見る（見張りの「消えた」が届かない時＝
        // ⚙ を切った・入れ替えの見送りの間も、切れたのを確かめられる・再検査）
        boolean wasBusy = role == VoipNotes.HANGUP && lineBusy();
        for (int round = 0; round < 2; round++) {
            if (gaveBack && role == VoipNotes.ANSWER) return false;   // 0.5.16: 回線の電話へ戻した後に［応答］を送らない
            // 0.5.16（最後の査読 重要1）: 押す前にカメラの当たり（ビデオ通話）＝［応答］を送らない（呼ぶ側の answer() が出ずに止める）
            if (round == 0 && camSign != null && role == VoipNotes.ANSWER) return false;
            boolean sent;
            if (round == 1 && role == VoipNotes.ANSWER) {
                // 予備の直送りの前に今の写しで確かめ直す（押す間に文がビデオに替わった着信へ出ない・0.5.7 監査）。まだ鳴っていて出てよくない時だけやめる。
                // 着信の知らせが消えた・通話中に替わった＝1回目が効いて LINE が遅れている＝送らずにもう一度待つ（遅れて繋がる応答を取り逃がさない・再検査 重要）
                VoipNotes.Got now = VoipNotes.exact(k);
                boolean ringingNow = now != null && now.note.kind() == VoipNote.Kind.RINGING;
                if (ringingNow && !now.note.bridgeable(app)) return false;
                if (gaveBack) return false;   // 0.5.16: 待つ間に回線の電話へ戻した（直送りの直前にもう一度）
                if (ringingNow && camSign != null) return false;   // 0.5.16: まだ鳴っているのにカメラを開いた＝ビデオ通話＝もう一度は押さない
                if (ringingNow) {
                    // round 0 で立っているので今の呼び方では効かない保険（round 0 を飛ばす呼び方が増えた時のため）
                    if (!markAnswerPressed()) return false;
                    sent = VoipNotes.pressDirect(ctx, now, role);
                } else {
                    sent = true;
                }
            } else {
                if (round == 0 && role == VoipNotes.ANSWER && !markAnswerPressed()) return false;
                sent = round == 0 ? VoipNotes.press(ctx, g, role) : VoipNotes.pressDirect(ctx, g, role);
            }
            if (!sent) continue;
            long until = host.el() + PRESS_CHECK_MS, quietSince = -1;
            while (host.el() < until) {
                VoipNotes.Got now = VoipNotes.exact(k);
                VoipNote.Kind kind = now == null ? VoipNote.Kind.NONE : now.note.kind();
                // 0.5.14: 通話中の知らせを出さないアプリ（Telegram）は音の形も見る（応答＝着信の知らせが消えて mode が通話に）
                if (VoipNote.pressDone(role, kind, VoipNotes.anyOngoing(target), app.audioTalk(), modeTalk())) return true;
                if (wasBusy && !lineBusy()) {
                    // 止んだのが QUIET_MS の半分（1 秒）続いたら切れたと見る（経路の切り替えの一瞬の戻りで早合点しない・3巡目）
                    if (quietSince < 0) quietSince = host.el();
                    if (host.el() - quietSince >= VoipState.QUIET_MS / 2) return true;
                } else {
                    quietSince = -1;
                }
                ShellEnv.sleep(200);
            }
        }
        return false;
    }

    /** LINE が回線の電話で話している様子（音の形が通話か、LINE の取り込みが開いている）。 */
    private boolean lineBusy() {
        return modeTalk() || VoipAudio.recording(am, uid);
    }

    /** 音の形が VoIP の通話（MODE_IN_COMMUNICATION）。通話中の知らせを出さないアプリ（Telegram）の通話中の印（0.5.14）。 */
    private boolean modeTalk() {
        return am.getMode() == AudioManager.MODE_IN_COMMUNICATION;
    }

    /**
     * 0.5.14: 切る釦の無いアプリ（Telegram）で、つむぎから切れない時の回線の電話への知らせ（受け手には呼ぶ側が伝える）。混ぜ場は残して無音のまま
     * （回線の電話のマイクへ戻すと周りの音が相手へ流れる＝Q6 と同じ考え）。回線の電話の人が切るか相手が切れば音の形が戻り、取り次ぎが終わって混ぜ場が外れる。
     */
    private void cantCut(String whyKey) {
        cutTried = true;   // 混ぜ場を外す前にもう一度押さない（押す釦が無い）
        VoipAudio a = audio;
        if (a != null) a.hush(true);
        txLink = null;
        String why = Txt.ja(whyKey);
        host.log(LH + why + "＝" + L + " の通話には切る釦が無い＝混ぜ場は残して無音（回線の電話で切ってもらう）");
        host.note(Txt.f("v_note_cant_cut", L, Txt.t(whyKey)));
    }

    /** ms の内に LINE の音が QUIET_MS の半分（1 秒）続けて止んだか（直に送った［終了］が効いたかの確かめ・0.5.7 監査）。 */
    private boolean quietWithin(long ms) {
        long until = host.el() + ms, quietSince = -1;
        while (host.el() < until) {
            if (lineBusy()) {
                quietSince = -1;
            } else {
                if (quietSince < 0) quietSince = host.el();
                if (host.el() - quietSince >= VoipState.QUIET_MS / 2) return true;
            }
            ShellEnv.sleep(200);
        }
        return false;
    }

    /** LINE の通話を切る（打ち切り・見張りの失敗）。回線の電話へ戻した通話（SIM に出た・ビデオ＝videoBack）は切らない。切れなければ回線の電話に知らせる（コードの査読 重要2）。切れたら true。 */
    private boolean endLine(String why) {
        if (gaveBack) return false;   // 0.5.16: 回線の電話の人へ戻した通話を切りにいかない
        VoipNotes.Got g = read();
        if (g == null) {
            // 0.5.14: 切る釦の無いアプリ（Telegram）がつむぎの出た通話をまだ話している＝回線の電話で切ってもらう
            if (app.audioTalk() && ours() && !cutTried && modeTalk()) {
                host.log(L + " を切る（" + why + "）: 切る釦が無い");   // 通知には訳（why）を出さない＝記録にだけ残す
                cantCut("v_why_stop");
            }
            return false;
        }
        boolean ringing = g.note.kind() == VoipNote.Kind.RINGING;
        if (!ringing || pressedAt >= 0) cutTried = true;
        boolean ok = (ringing && pressedAt < 0) ? false : pressChecked(g, ringing ? VoipNotes.DECLINE : VoipNotes.HANGUP);
        host.log(L + " を切る（" + why + "）: " + ok);
        if (!ok && !ringing) host.note(Txt.f("v_note_cut_stop", L));
        return ok;
    }

    /** つむぎが［応答］を押した LINE で、回線の電話の人へ戻していない（＝混ぜ場を外す前につむぎが切る物）。 */
    private boolean ours() {
        return !gaveBack && (pressed || pressedAt >= 0);
    }

    /**
     * 混ぜ場を外す直前（audioStop）: つむぎが出た LINE がまだ続いていそうなら、先に［終了］を押す（押せなければ回線の電話に知らせる）。
     * 外してから続くと LINE は回線の電話のマイクに戻り、そばに誰も居なくても周りの音が相手へ流れる（Q6 と同じ考え・監査 2026-11-25）。
     * もう押した（cutTried）・相手が切って知らせが消え LINE の取り込みも無い時は何もしない。
     */
    private void cutBeforeUnbridge() {
        if (cutTried || !ours()) return;
        // LINE はもう話していない（音の形が戻り、取り込みも無い）＝控えが古いまま残っていても押さない（再検査）。
        // ただしこの取り次ぎで音の手がかりを一度でも見た時だけ信じる（実機の LINE が mode を替えない・取り込みが見えない時は知らせの判定のまま・3巡目）
        if (sawBusy) {
            // 相手が切った直後は音の形が戻るのが少し遅れる＝QUIET_MS の内に 1 秒静かになれば押さない（終わった通話へ［終了］と知らせを出さない・監査の通し）。
            // 知らせが消えた所で終わりにした時（0.5.7・受け手へはもう伝えた）は、音の形を待たずに来ている＝少し長めに待つ（混ぜ場は残して無音のまま・
            // 係の1本の糸を塞ぐので 4 秒まで＝SIM の応答を遅らせ過ぎない・監査）
            long until = host.el() + (vs.goneEnd() ? VoipState.QUIET_MS * 2 : VoipState.QUIET_MS * 3 / 2), quietSince = -1;
            while (host.el() < until) {
                if (lineBusy()) {
                    quietSince = -1;
                } else {
                    if (quietSince < 0) quietSince = host.el();
                    if (host.el() - quietSince >= VoipState.QUIET_MS / 2) return;
                }
                ShellEnv.sleep(200);
            }
        }
        VoipNotes.Got g = VoipNotes.exact(key);
        if (g != null && g.note.kind() == VoipNote.Kind.NONE) g = null;
        if (g == null && vs.goneEnd()) {
            // 鍵を替えて出し直した同じアプリの通話中の知らせも自分の物として拾う（早い終わりの後に LINE が別の鍵で続いていた時に、
            // 確かめながら［終了］を押せる・0.5.7 監査 重要）。早い終わりの時だけ（ほかの終わり方の後に回線の電話の人が手で出た別の LINE を拾わない・再検査）
            VoipNotes.Got other = VoipNotes.find(target, key, true);
            if (other != null && other.note.kind() == VoipNote.Kind.ONGOING) g = other;
        }
        boolean wiped = VoipNotes.wipes() != wipesAtStart;
        if (g == null && app.audioTalk()) {
            // 0.5.14: 通話中の知らせを出さないアプリ（Telegram）＝音の形で見る。もう話していなければ何もしない・話していれば切る釦が無い＝回線の電話に知らせる
            // （この後で混ぜ場は外れる＝「終わった後に必ず外す」）
            if (!lineBusy()) return;
            cutTried = true;
            host.log(LH + "混ぜ場を外す前に終了を押せない（切る釦が無い・まだ話している）");
            host.note(Txt.f("v_note_end_cant", L));
            return;
        }
        if (g == null && !wiped && !VoipAudio.recording(am, uid)) return;   // 相手が切った（知らせが消えた）・LINE もマイクを放した
        cutTried = true;
        boolean ok;
        if (g != null) {
            boolean ringing = g.note.kind() == VoipNote.Kind.RINGING;
            ok = pressChecked(g, ringing && g.pis[VoipNotes.HANGUP] == null ? VoipNotes.DECLINE : VoipNotes.HANGUP);
        } else {
            // 控えが消された（⚙・見張りの繋ぎ直し）か、知らせより先に取り込みが残っている＝最後に見えた釦を直に送る。
            // 送れたかしか分からない＝LINE の音が止んだかで確かめる（止まなければ「回線の電話で切ってください」と出す・0.5.7 監査）
            VoipNotes.Got last = lastOwn;
            boolean busy = lineBusy();
            ok = last != null && VoipNotes.pressDirect(ctx, last, VoipNotes.HANGUP);
            if (ok && busy) ok = quietWithin(PRESS_CHECK_MS);
        }
        host.log(LH + "混ぜ場を外す前に終了を押した: " + ok);
        host.note(ok ? Txt.f("v_note_end_cut", L) : Txt.f("v_note_end_fail", L));
    }

    /**
     * 係が落ちる直前（見回りが固まった・思わぬ例外）: つむぎが出た LINE なら、最後に見えた［終了］を直に送る（待つのは 3 秒まで）。
     * 落ちると混ぜ場は Android が外す＝LINE が回線の電話のマイクで続く（監査 2026-11-25）。kill -9 は係の中から何もできない（設計メモ（非公開） の 9）。
     */
    void lastGasp(final String why) {
        if (cutTried || !ours()) return;
        // もう終わって混ぜ場も外した取り次ぎ（後の見張りの間）には送らない。Session の鍵は取らない（鍵を持ったまま固まった時も落ちられるように・3巡目）
        if (ended && audio == null) return;
        final VoipNotes.Got g = lastOwn;
        if (g == null) return;
        if (app.audioTalk() && g.note.kind() != VoipNote.Kind.ONGOING) {
            // 0.5.14（監査1巡目 班A 軽微）: 切る釦の無い行（Telegram）で最後に見えたのは鳴っていた時の知らせ＝話している最中にその［拒否］を送ると
            // 何が起きるか確かめていない＝送らずに回線の電話へ知らせるだけ
            cutTried = true;
            host.note(Txt.f("v_note_down_cant", L));
            host.log(LH + "係が落ちる前: 切る釦が無いので知らせだけ（" + why + "）");
            return;
        }
        cutTried = true;
        Thread t = new Thread(() -> {
            boolean ok = VoipNotes.pressDirect(ctx, g, g.pis[VoipNotes.HANGUP] != null ? VoipNotes.HANGUP : VoipNotes.DECLINE);
            host.note(Txt.f(ok ? "v_note_down_sent" : "v_note_down_fail", L));
            host.log(LH + "係が落ちる前に終了を送った（" + why + "）: " + ok);
        }, "cb-voip-gasp");
        t.setDaemon(true);
        t.start();
        try {
            t.join(6000);   // 知らせ（cmd notification・最長 5 秒）まで待つ
        } catch (InterruptedException ignored) {
        }
    }

    /**
     * ⚙ の「LINE の着信も回す」を切った（T_SPY off）: 取り次いでいる最中なら、控えを消す前に LINE を［終了］して取り次ぎを終える
     * （控えだけ消すと様子の見張りが「終わった」と見て混ぜ場を外し、LINE が回線の電話のマイクで続いた・監査 2026-11-25）。鳴っている間は鳴らすのをやめるだけ。
     */
    void offNow() {
        if (ours() && app.audioTalk() && !cutTried && modeTalk() && read() == null) {
            // 0.5.14（監査1巡目 班B 軽微）: 切る釦の無い行（Telegram）は、受け手の［切る］と同じく受け手との線だけ終え、混ぜ場は無音で残す
            // （外すと回線の電話のマイクに戻って周りの音が相手へ流れる）。回線の電話で切るか相手が切れば音の形が戻って取り次ぎが終わる
            letGone = true;
            cantCut("v_why_settings");
            if (!session.letGo(Session.WHY_F7CUT)) session.abort("off");   // 受け手にも「回線の電話で切ってください」（監査2巡目）
            return;
        }
        if (ours()) endLine("⚙ で切った");
        session.abort("off");
    }

    /** 見回りを起こす印（見張りから「消えた」が届いた時・0.5.7）。 */
    private final Object tick = new Object();
    private boolean poked;
    private volatile boolean videoSaid;
    /** 0.5.16: ビデオで止める手（videoBack・videoBeforeAnswer）を1回だけにする（見回りの糸と係の糸が同時に見た時に知らせを二重に出さない・再検査）。 */
    private final java.util.concurrent.atomic.AtomicBoolean videoOnce = new java.util.concurrent.atomic.AtomicBoolean();

    /** 見張りから自分の知らせが消えたと届いた＝見回りを今すぐ起こす（相手が先に切った時に受け手へ早く終わりを伝える・0.5.7）。 */
    void poke() {
        synchronized (tick) {
            poked = true;
            tick.notifyAll();
        }
    }

    /** ms 待つ（poke で早く起きる）。 */
    private void nap(long ms) {
        synchronized (tick) {
            if (!poked) {
                try {
                    tick.wait(Math.max(1, ms));
                } catch (InterruptedException ignored) {
                }
            }
            poked = false;
        }
    }

    /**
     * 見回り: 知らせ（見張りが渡した控え）・音の形・LINE の取り込みを 0.5 秒おきに読んで Session へ（0.5.6 までは知らせだけ 1.5 秒おき）。
     * 自分の知らせが消えたと届いたら、その場で起きて読む（poke）。5 秒ごとに受け手へ ping・
     * 録音アプリの係を外している間は 30 秒ごとに印を新しく。Session が終わったら、知らせが消えるまでの後の見張り（VoipAfter）。
     */
    private void pollLoop() {
        Session s = session;
        long lastPing = 0, lastMark = host.el(), wipes = VoipNotes.wipes(), wipedAt = -1;
        String lastBrief = "";
        VoipNote.Kind k;
        try {
            while (s.state() != Session.St.DONE) {
                long now = host.el();
                beat = now;
                VoipNotes.Got g = read();
                k = g == null ? VoipNote.Kind.NONE : g.note.kind();
                String b = g == null ? "無い" : g.note.brief();
                if (!b.equals(lastBrief)) host.log(L + " の知らせ: " + b);
                lastBrief = b;
                long w = VoipNotes.wipes();
                if (w != wipes) {
                    wipes = w;
                    wipedAt = now;
                }
                if (wipedAt >= 0) {
                    // 控えを丸ごと消して作り直している所（見張りの繋ぎ直し・送り直しは最長で数秒）＝自分の知らせがまた見えるか HALF_MS までは
                    // 「無い」を読めなかった扱いにする（無いを「相手が切った」と見ない・0.5.7 監査）
                    if (k == VoipNote.Kind.NONE && now - wipedAt < VoipState.HALF_MS) k = null;
                    else wipedAt = -1;
                }
                int mode = am.getMode();
                boolean rec = VoipAudio.recording(am, uid);
                Session.St st = s.state();
                // ビデオの印（0.5.16）: ①カメラの見張りの当たり（回線の電話でこのアプリがカメラを開いた）②通話中の知らせのビデオの印（0.5.7・LINE・WhatsApp）。
                // 0.5.15 までは②で LINE を［終了］して終えたが、0.5.16 は切らずに取り次ぎだけ止めて回線の電話へ戻す（videoBack）。
                // つむぎが［応答］を押した通話か（ours）だけ・応答の直後の最初の通話中の知らせ（まだ ANSWERING の回）も含む。回線の電話の人が出た通話は記録だけ
                String vsign = camSign;
                if (vsign == null && k == VoipNote.Kind.ONGOING && g != null && g.note.videoSign()) vsign = "通話中の知らせ（" + g.note.brief() + "）";
                if (!videoSaid && vsign != null) {
                    if (ours()) {
                        if (st == Session.St.ANSWERING || st == Session.St.BRIDGED || st == Session.St.SOLO) {
                            videoSaid = true;
                            videoBack(vsign);
                            continue;
                        }
                    } else if (camSign == null) {
                        videoSaid = true;
                        host.log(LH + "通話中の知らせにビデオの印（" + g.note.brief() + "）＝回線の電話の人が出た通話なので何もしない");
                    }
                }
                if (st == Session.St.BRIDGED) talked = true;   // 話し始めたかは Session の様子で決める（worker の後回しに左右されない・重要7）
                if (st == Session.St.BRIDGED && (mode == AudioManager.MODE_IN_COMMUNICATION || rec)) sawBusy = true;
                // 0.5.14: 受け手との線だけ終えて回線の電話の通話の終わりを待っている間（letGone）に SIM に出た時も回線の電話へ戻す
                if (mode == AudioManager.MODE_IN_CALL && (st == Session.St.ANSWERING || st == Session.St.BRIDGED || s.awaitingBack() || letGone)) {
                    simTook();
                } else if (now - born > MAX_CALL_MS) {
                    host.log(L + " の取り次ぎが " + MAX_CALL_MS / 3600_000 + " 時間を越えた＝" + L + " を切って打ち切る");
                    endLine("4 時間");
                    s.abort("long");
                } else if (st == Session.St.RINGING && now - born > MAX_RING_MS) {
                    host.log(L + " が " + MAX_RING_MS / 1000 + " 秒鳴り続けた＝受け手を鳴らすのをやめる（" + L + " は 回線の電話で鳴るだけ）");
                    s.abort("missed");
                } else {
                    int cs = vs.feed(k, mode, rec, now);
                    if (cs == Session.IDLE && vs.goneEnd() && st == Session.St.BRIDGED) {
                        // 相手が先に切った（0.5.7）: 受け手へ先に終わりを伝える（Session が ended を送る）。LINE のマイク・［終了］の確かめは後始末で。
                        // つむぎが［終了］を押した後（受け手の［切る］等）は「相手が切った」と書かない（実機の記録を読み違えない・監査）
                        host.log(LH + "通話中の知らせが消えた＝" + (cutTried ? "終わり（Tsumugi が［終了］を押した後）" : "相手が切ったと見て受け手へ先に終わりを伝える")
                                + "（mode=" + mode + "・取り込み " + (rec ? "あり" : "なし") + "）");
                    }
                    s.callState(cs, now);
                }
                if (now - lastPing >= 5000) {
                    lastPing = now;
                    for (int i = 0; i < links.length(); i++) {
                        Link l = links.get(i);
                        if (l != null && !l.isClosed()) host.sendLater(l, Json.obj("t", "ping"));
                    }
                }
                if (guardTaken && now - lastMark >= 30_000) {
                    lastMark = now;
                    RecGuard.touch();
                    if (RecGuard.slipped()) host.log("録音アプリの係が戻っていたので、もう一度外した");
                }
                nap(vs.goneWaiting() ? VoipState.GONE_MS / 5 : POLL_MS);   // 相手が切ったかを見ている間は細かく（受け手へ早く伝える）
            }
        } catch (Throwable t) {
            host.log(L + " の様子の見張りで失敗: " + ShellEnv.cause(t));
            try {
                if (talked || s.state() == Session.St.ANSWERING) endLine("見張りの失敗");
            } catch (Throwable ignored) {
            }
            s.abort("error");
        }
        afterWatch();
    }

    /** 取り次いでいる最中に回線の電話で SIM の電話に出た（mode＝通話）＝回線の電話の前に人が居る。LINE を回線の電話へ戻して取り次ぎを終える（設計メモ（非公開） の 10）。 */
    private void simTook() {
        host.log(L + " の取り次ぎ中に SIM の通話が始まった＝" + L + " を 回線の電話へ戻して終える");
        pressedAt = -1;   // 回線の電話の前に人が居る＝後の見張りは LINE を切らない（コードの査読 重要8）
        tried = false;
        gaveBack = true;   // 混ぜ場を外す前に切らない（回線の電話の人が話す）
        host.work(LH + "SIM の通話", () -> {
            VoipAudio a = audio;
            if (a != null) a.unbridge("SIM の通話に出た");
        });
        host.note(Txt.f("v_note_sim_took", L));
        session.abort("sim");
    }

    /**
     * 0.5.16 出た後にビデオ通話と分かった（カメラの見張りの当たり・通話中の知らせのビデオの印）: 取り次ぎを止めて回線の電話へ戻す。**アプリの通話は切らない・釦を押さない**
     * （相手との通話は続く＝回線の電話で話せる）。simTook と同じ形: 混ぜ場を外す（回線の電話のマイクに戻る・相手の声の取り出しも止まる）→ 受け手へ ended f7video（0.5.18: 押す前なら f7ring）
     * （abort＝後始末で録音を閉じる・それまでの分は残る）→回線の電話に知らせ。abort を知らせ（最長 5 秒）より先にする。
     * 0.5.17: **カメラの守りは外さない**（abort の後始末 audioStop でも戻さない）。外すと回線の電話のカメラが相手に映る（実機 11/28・Telegram のビデオ）＝
     * そのアプリの通話が終わるまで残し（afterWatch が CamKeep で終わりを見る）、終わったら restoreKept で戻す（使う人の決め 11/28「通話の終わりまで残す」）。
     * 残すのは守りをかけられている時（camKeep）だけ・abort より前に決める（abort の後始末が先に走っても戻さない）。
     * 受け手が［切る］を押した後（letGone）は残さない＝今まで通り取り次ぎの終わりで戻す。
     * 0.5.18: **［応答］を一度も送りにいっていない**（見回りが押す直前にカメラの当たりを見た道）は、守りを残さず・出ずに止める（受け手へ f7ring・回線の電話の知らせは「回線の電話で出てください」）。
     */
    private void videoBack(String sign) {
        if (session.state() == Session.St.DONE) return;   // 読んだ後に終わった（相手が切った等）＝終わった通話に知らせない（最後の査読 軽微3）
        if (!videoOnce.compareAndSet(false, true)) return;   // もう片方（videoBeforeAnswer）が先に止めた
        if (letGone) {
            // 受け手はもう［切る］を押した（Telegram・混ぜ場は無音で残して回線の電話で切ってもらう所＝0.5.14 の Q6）。混ぜ場は外さない
            // （外すと誰も居ない回線の電話の周りの音が相手へ流れる）＝知らせだけ（最後の査読 軽微2）
            host.log(LH + "ビデオの印（" + sign + "）＝受け手はもう切った＝混ぜ場は無音のまま（" + L + " は 回線の電話で切ってもらう）");
            host.note(LH + Txt.f("v_note_video_gone", L));
            return;
        }
        pressedAt = -1;   // 回線の電話の前に人が居る＝後の見張りは切らない
        tried = false;
        gaveBack = true;   // 混ぜ場を外す前に［終了］を押さない
        final boolean kept = keepCam();   // abort より前（後始末の audioStop がこの印を読む）
        final boolean before = !answerPressed;   // 0.5.18 keepCam の後は替わらない（gaveBack が立っていて［応答］はもう送られない）
        if (before) {
            host.log(LH + "ビデオの印（" + sign + "）＝［応答］を押す前に分かった＝出ずに取り次ぎを止める（" + L + " は 回線の電話で鳴ったまま・カメラの守りは残さない）");
        } else {
            host.log(LH + "ビデオの印（" + sign + "）＝取り次ぎを止めて 回線の電話へ戻す（" + L + " の通話は切らない）");
        }
        final String why = before ? Session.WHY_F7RING : Session.WHY_F7VIDEO;
        endWhy = why;   // 繋ぎ直しを待っていた受け手へ伝える訳（farewell）
        // 混ぜ場は係の糸に積まず、その場で外す（answer() の確かめ＝最長 8 秒を待たない）。VoipAudio の release は synchronized で1回きり・
        // start は released なら何もしない＝answer() の途中でも安全
        VoipAudio a = audio;
        if (a != null) a.unbridge("ビデオ通話");
        session.abort(why);
        host.note(LH + Txt.t(before ? "v_note_video_ring" : kept ? "v_note_video_cam" : "v_note_video_cont"));
        stopCamWatch();
    }

    /**
     * 0.5.16（最後の査読 重要1）: つむぎが［応答］を押す前（か、押せたか分からないまま まだ鳴っている間）にカメラの当たり＝ビデオ通話。
     * **出ない**（回線の電話では鳴ったまま＝回線の電話の人が出られる・誰も居なければ不在）。受け手へ ended f7video（0.5.18: 押す前なら f7ring）・混ぜ場は後始末で外れる（押していない＝
     * アプリは回線の電話のマイクで話していない）。押した後の枝だけ tried を残す（押そうとして遅れて繋がった時は後の見張りが回線の電話に知らせる・0.5.18 で押す前の枝は外す）。answer() の係の糸から呼ぶ。
     * 0.5.17: videoBack と同じく、カメラの守りは外さず通話（着信）が終わるまで残す（keepCam・abort より前に決める）。
     * 0.5.18: ただし**［応答］を一度も送りにいっていない**（answerPressed が立っていない）時は残さない＝出ないと決めた後も送らない＝回線の電話の人が回線の電話で出る以外に繋がらない
     * （回線の電話で出ればカメラを使える）。受け手へは f7ring・回線の電話の知らせは「回線の電話で出てください」。送りにいった後（替わらないまま鳴っている）は 0.5.17 のまま残す。
     */
    private void videoBeforeAnswer(String sign) {
        videoSaid = true;
        if (session.state() == Session.St.DONE) {
            host.log(LH + "ビデオの印（" + sign + "）＝もう終わった着信＝知らせない");   // 確かめの最中に終わった（再検査 軽微2）
            stopCamWatch();
            return;
        }
        if (!videoOnce.compareAndSet(false, true)) return;   // 見回りの videoBack が先に止めた（知らせを二重に出さない）
        pressedAt = -1;   // 後の見張りは切らない
        gaveBack = true;   // 混ぜ場を外す前に［終了］［拒否］を押さない
        final boolean kept = keepCam();   // abort より前（後始末の audioStop がこの印を読む）
        final boolean before = !answerPressed;   // 0.5.18 keepCam の後は替わらない
        if (before) {
            tried = false;   // 送っていない＝遅れて繋がる事は無い＝回線の電話の人が自分で出た時に後の見張り（VoipAfter の NOTIFY）が「受け手には繋がっていません」を重ねて出さない（videoBack の before と同じ）
            host.log(LH + "ビデオの印（" + sign + "）＝［応答］を押す前に分かった＝出ずに取り次ぎを止める（" + L + " は 回線の電話で鳴ったまま・カメラの守りは残さない）");
        } else {
            host.log(LH + "ビデオの印（" + sign + "）＝［応答］を送ったが替わらないうちに分かった＝もう押さずに取り次ぎを止める（" + L + " は 回線の電話で鳴っているかもしれない）");
        }
        final String why = before ? Session.WHY_F7RING : Session.WHY_F7VIDEO;
        endWhy = why;
        session.abort(why);
        // 押せたか分からない道からも来る＝「出ていない」とは言い切らない（再検査 軽微3）
        host.note(LH + Txt.t(before ? "v_note_video_ring" : kept ? "v_note_video_cam" : "v_note_video_cont"));
        stopCamWatch();
    }

    /**
     * 0.5.17: ビデオで回線の電話へ戻す時、カメラの守りを通話の終わりまで残すと決める（守りをかけられている時だけ＝camTaken かつ CamGuard.on）。
     * 後の見張り（afterWatch）が始まった後は決めない（回す糸が無い＝残さず今まで通り取り次ぎの終わりで戻す）。決めたか（残すか）を返す。
     * 0.5.18: ［応答］を一度も送りにいっていない（answerPressed が立っていない）時も残さない。
     */
    private boolean keepCam() {
        synchronized (camLock) {
            camKeep = camTaken && !ended && answerPressed && CamGuard.on();
            if (camTaken && !camKeep) {
                host.log(L + " のカメラの守り: 残さない（" + (!answerPressed ? "［応答］を押す前に分かった＝回線の電話で出ればカメラを使える"
                        : ended ? "もう後の見張り" : "守りがかかっていない") + "）");
            }
            return camKeep;
        }
    }

    /**
     * 0.5.18 ［応答］を送りにいく直前（pressChecked）に呼ぶ。videoBack は gaveBack を立ててから keepCam（camLock）で残すかを決める＝同じ鍵の中で gaveBack を見て
     * answerPressed を立てれば、「残さないと決めた後に押す」「押したのに残さない」が起きない。送れたか分からない時（press が false）も立てる＝安全な側（残す）。
     * 戻りが false＝回線の電話へ戻した後＝送らない。
     */
    private boolean markAnswerPressed() {
        synchronized (camLock) {
            if (gaveBack) return false;
            answerPressed = true;
            return true;
        }
    }

    /** BridgeService から: ビデオで回線の電話へ戻した後、カメラの守りを残している間か（その間は同じアプリの新しい着信を取り次がない）。 */
    boolean camKept() {
        return camKeep;
    }

    /** 残している間に断った着信の鍵を1回だけ記録する（記録を鍵ごとに1行にする）。 */
    private final java.util.Set<String> keptRefused = java.util.concurrent.ConcurrentHashMap.newKeySet();

    boolean firstKeptRefusal(String key) {
        return keptRefused.add(key);
    }

    /**
     * 0.5.17: 残していたカメラの守りを戻す（通話の終わり・上限・後の見張りの失敗）。残していなければ何もしない・二重に戻さない。
     * 戻し終えてから camKeep・camTaken を降ろす（戻している間は watchdog が camTaken で見張る）。ng でも降りる（on は restore が降ろす＝見回りの recover がもう一度）。
     */
    private void restoreKept(String why) {
        synchronized (camLock) {
            if (!camKeep) return;
            try {
                beat = host.el();   // restore は十数秒かかる＝watchdog が固まりと見ない
                host.log(L + " のカメラの守り: " + CamGuard.restore(why));
                beat = host.el();
            } finally {
                camKeep = false;
                camTaken = false;
            }
        }
    }

    /** audioStop の最後: カメラの守りを戻す。ビデオで回線の電話へ戻して残している時（camKeep）は戻さず記録だけ（afterWatch が通話の終わりで戻す）。 */
    private void camAfterStop() {
        synchronized (camLock) {
            if (!camTaken) return;
            if (camKeep) {
                host.log(L + " のカメラの守り: 残す（ビデオ通話を 回線の電話へ戻した・" + L + " の通話が終わるまで）");
                return;
            }
            try {
                host.log(L + " のカメラの守り: " + CamGuard.restore("取り次ぎの終わり"));
            } finally {
                camTaken = false;
            }
        }
    }

    /** カメラの見張りを始める（始められなくても取り次ぎは続ける）。 */
    private void startCamWatch(long since) {
        CamWatch w = new CamWatch(target, uid, L, host::log, sign -> {
            camSign = sign;
            poke();
        });
        String r = w.start(since);
        if (r.isEmpty()) {
            camWatch = w;
            host.log(LH + "カメラの見張りを始めた（logcat）");
        } else {
            host.log(LH + "カメラの見張りを始められない（" + r + "）");
        }
    }

    private void stopCamWatch() {
        CamWatch w = camWatch;
        camWatch = null;
        if (w != null) w.stop();
    }

    /**
     * Session が終わった後: 知らせが消えるまで鍵を覚えておく（同じ鍵で受け手を鳴らし直さない）。応答を押したのに話さないまま終わった
     * （answer-failed・打ち切り）通話が遅れて繋がったら、［終了］を1回押す（回線の電話のマイクで誰も居ない通話を続けない）。
     * 0.5.17: ビデオで回線の電話へ戻してカメラの守りを残している間（camKeep）は、知らせが消えた（VoipAfter の FORGET）後も回り続け（拍 beat を書き続ける＝
     * watchdog が固まりを見る）、CamKeep で「知らせと音の形の両方が消えた」のを見たら restoreKept で守りを戻して抜ける（上限 4 時間）。
     * FORGET を過ぎた後は VoipAfter を読まない（HANGUP・NOTIFY は今まで通り FORGET の前だけ）。両方終わってから host.forget。
     * 例外で抜けた時も、かかったまま残さない（finally で restoreKept）。
     */
    private void afterWatch() {
        synchronized (camLock) {
            ended = true;   // これ以後 keepCam は残さない（回す糸がこの後に始まらない）
        }
        // 応答を押したのに話さないまま終わった時だけ、押してから 15 秒の内に繋がったら切る（それより後は回線の電話の人が手で出た物・コードの査読 致命1）
        VoipAfter after = new VoipAfter(talked ? -1 : pressedAt, tried && !talked, host.el());
        long keepStart = host.el();
        CamKeep keep = camKeep ? new CamKeep(keepStart) : null;
        long keepWipes = VoipNotes.wipes(), keepWipedAt = -1;
        boolean forgot = false;
        try {
            while (true) {
                beat = host.el();
                if (!forgot && afterStep(after)) forgot = true;   // FORGET を過ぎた後は VoipAfter を読まない
                if (camKeep) {
                    // 残している間: 知らせと音の形の両方が消えたら（CamKeep）守りを戻す。控えを丸ごと消して作り直している間（wipes が替わって HALF_MS）は
                    // 知らせを読めなかった扱い（null＝残す・無いを「終わった」と見ない）。ここで失敗しても係ごと落とさず、戻して続ける
                    try {
                        long now = host.el();
                        long w = VoipNotes.wipes();
                        if (w != keepWipes) {
                            keepWipes = w;
                            keepWipedAt = now;
                        }
                        boolean unread = keepWipedAt >= 0 && now - keepWipedAt < VoipState.HALF_MS;
                        Boolean ring = unread ? null : VoipNotes.anyRinging(target), ong = unread ? null : VoipNotes.anyOngoing(target);
                        int mode = am.getMode();
                        boolean rec = VoipAudio.recording(am, uid);
                        CamKeep.Act ka = keep.feed(ring, ong, mode, rec, now);
                        if (ka != CamKeep.Act.KEEP) {
                            // 実機で Telegram の mode 3 までの秒を測る手がかり（名前・番号は書かない）
                            host.log(L + " のカメラの守り: 戻す前の様子（残して " + (now - keepStart) / 1000 + " 秒・通話の印を" + (keep.seen() ? "見た" : "見ていない")
                                    + "・mode=" + mode + "・知らせ 着信" + triState(ring) + " 通話中" + triState(ong) + "・取り込み " + (rec ? "あり" : "なし") + "）");
                        }
                        if (ka == CamKeep.Act.END) restoreKept("ビデオ通話の終わり");
                        else if (ka == CamKeep.Act.CAP) restoreKept("ビデオ通話が " + CamKeep.MAX_MS / 3600_000 + " 時間を越えた");
                    } catch (Throwable t) {
                        host.log(L + " のカメラの守りの見張りで失敗: " + ShellEnv.cause(t));
                        try {
                            restoreKept("後の見張りの失敗");
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (forgot && !camKeep) break;
                ShellEnv.sleep(NOTE_MS);
            }
        } finally {
            try {
                if (camKeep) restoreKept("後の見張りの失敗");
            } catch (Throwable ignored) {
            } finally {
                host.forget(this);
            }
        }
    }

    /** 記録用: 知らせの有無（null＝読めない）。 */
    private static String triState(Boolean b) {
        return b == null ? "不明" : b ? "あり" : "なし";
    }

    /** afterWatch の1回分（VoipAfter の見張り）。FORGET（知らせが消えた・長く待った）なら true。 */
    private boolean afterStep(VoipAfter after) {
        // 自分の鍵だけを見る（ほかの着信の知らせを自分の物と見ると、いつまでも忘れない・2026-11-25 エミュレーター）。
        // 応答の後に鍵を替えて通話中を出すアプリで遅れて繋がった時は見つけられない（設計メモ（非公開） の 15）
        VoipNotes.Got g = VoipNotes.exact(key);
        VoipNote.Kind k = g == null ? VoipNote.Kind.NONE : g.note.kind();
        // 0.5.14: 通話中の知らせを出さないアプリ（Telegram）は、着信の知らせが消えた後の音の形の通話を「通話中」と見る（遅れて繋がったのを見つける）
        // 押そうとしたのに話さなかった時だけ（ほかのアプリの通話の mode を Telegram と見て誤って知らせない・監査1巡目 班B 軽微）
        boolean byMode = app.audioTalk() && tried && !talked && k == VoipNote.Kind.NONE && modeTalk();
        if (byMode) k = VoipNote.Kind.ONGOING;
        VoipAfter.Act act = after.feed(k, host.el());
        if (act == VoipAfter.Act.FORGET) return true;
        if (act == VoipAfter.Act.HANGUP && (byMode || g == null || g.pis[VoipNotes.HANGUP] == null)) {
            // 切る釦が無い（Telegram）＝切れない。回線の電話に知らせる（混ぜ場はもう外れている）
            host.log(LH + "出られなかった通話が後から繋がった＝切る釦が無いので 回線の電話に知らせる");
            host.note(Txt.f("v_note_late_cant", L));
        } else if (act == VoipAfter.Act.HANGUP) {
            boolean ok = pressChecked(g, VoipNotes.HANGUP);
            host.log(LH + "出られなかった通話が後から繋がった＝終了を押した: " + ok);
            if (!ok) host.note(Txt.f("v_note_late_fail", L));
        } else if (act == VoipAfter.Act.NOTIFY) {
            // 押せたか分からない・窓の外で繋がった＝回線の電話の人が出たかもしれないので切らない。黙らずに知らせる（再検査の重要3）
            host.log(LH + "取り次げなかった通話が 回線の電話で繋がった＝切らずに知らせる");
            host.note(Txt.f("v_note_late_notify", L));
        }
        return false;
    }

    /** 見回りの拍が止まったら（係が固まった）、録音アプリの係を戻して係ごと落ちる＝混ぜ場は Android が外す（査読 致命5）。 */
    private void watchdog() {
        while (true) {
            ShellEnv.sleep(5000);
            if (ended && audio == null && !guardTaken && !camTaken) return;
            if (host.el() - beat > STUCK_MS && (audio != null || guardTaken || camTaken)) {
                host.log(L + " の見回りが " + STUCK_MS / 1000 + " 秒止まった＝録音アプリの係を戻して係ごと落ちる");
                try {
                    try {
                        lastGasp("見回りが止まった");
                    } catch (Throwable ignored) {
                    }
                    RecGuard.restore(true);
                    CamGuard.restore("見回りが止まった");
                    CamWatch.stopAll();
                } finally {
                    Runtime.getRuntime().halt(1);
                }
            }
        }
    }

    // ---- Session.Fx

    @Override
    public void send(int pc, Map<String, Object> msg) {
        Link l = links.get(pc);
        if (l != null) host.sendLater(l, msg);
    }

    @Override
    public void closePc(int pc) {
        Link l = links.get(pc);
        if (l != null) host.closeLater(l);
    }

    /** 受け手が出ると決まった（lateGuard＝answer の直前に1回）。録音アプリの係を外す。 */
    @Override
    public void guard() {
        if (!recFwd) {   // 0.6.5: 録音しない設定＝録音アプリの係も外さない・自分も録らない（記録は norec）
            guard = Words.NOREC;
            host.log(LH + "録音: 受け手に繋がった通話を録らない設定＝録音アプリの係には触らない");
            return;
        }
        host.work(LH + "録音アプリの係を外す", () -> {
            String r = RecGuard.off();
            guard = r.equals("ng") ? "skip" : r;
            guardTaken = r.equals("off");
            host.log("録音アプリの係: " + (r.equals("off") ? "外した（この " + L + " は Tsumugi が録る）"
                    : r.equals("none") ? "触っていない（入っていない／元から外してある）" : "外せなかった（録音は録音アプリに任せる）"));
        });
    }

    /** 0.5.18 試験用の版だけ: ［応答］の前に待つ所（pre＝answerSent の後・カメラの確かめの前／mid＝pressedAt を立てた後・押す前）と待つ ms。 */
    private static final class TestWait {
        final boolean pre;
        final long ms;

        TestWait(boolean pre, long ms) {
            this.pre = pre;
            this.ms = ms;
        }
    }

    /**
     * 0.5.18 試験用の版（TestBuild.ON）だけ: 係の置き場 STATE/test-answer-wait（1 行「pre <ms>」か「mid <ms>」）を読んで**すぐ消す**（1 回きり）。
     * エミュレーターで「押す前にカメラが当たる」を作る口。ms は 0〜8000 に丸める（Session の ANSWER_WAIT_MS 10 秒より短く）。字が違えば無視。本番の版では読まない。
     */
    private TestWait testAnswerWait() {
        if (!io.github.kobaaiapps.tsumugi.TestBuild.ON) return null;
        java.io.File f = new java.io.File(BridgeService.STATE, "test-answer-wait");
        if (!f.isFile() || f.length() > 100) return null;
        String t;
        try {
            t = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return null;
        } finally {
            f.delete();
        }
        String[] p = t.split("\\s+");
        if (p.length != 2 || !(p[0].equals("pre") || p[0].equals("mid"))) return null;
        long ms;
        try {
            ms = Math.max(0, Math.min(8000, Long.parseLong(p[1])));
        } catch (NumberFormatException e) {
            return null;
        }
        host.log(LH + "試し: ［応答］の前に " + p[0] + " で " + ms + " ms 待つ");
        return new TestWait(p[0].equals("pre"), ms);
    }

    /**
     * 混ぜ場を登録 → answerSent → ［応答］を押して、知らせが通話中に替わるのを確かめる（重要7: 係を外す時間で応答の待ちを食わない）。
     * 押さないと決めた・押しても替わらない時は、その場で取り次ぎを終える（受け手を 30 秒待たせない・押せたか分からない通話を後で切らない＝コードの査読 重要4・致命1）。
     */
    @Override
    public void answer() {
        host.work(L + " の応答", () -> {
            Session s = session;
            final TestWait tw = testAnswerWait();   // 0.5.18 試験用の版だけ（本番の版では null）
            VoipNotes.Got g = read();
            if (g == null || g.note.kind() != VoipNote.Kind.RINGING || !g.note.bridgeable(app) || g.uid != uid) {
                host.log(L + " の応答: " + (g == null ? "着信の知らせが無い" : g.uid != uid ? "持ち主が替わった" : "もう出てよい着信でない") + "＝押さない");
                s.abort(g != null && g.note.kind() == VoipNote.Kind.ONGOING ? "phone" : "answer-failed");   // 先に回線の電話で出ていた時は phone
                return;
            }
            // 録音の名前（11/25）: アプリ＝名指しのパッケージ（本番は jp.naver.line.android）・名前＝知らせの題・番号は無い
            // 0.5.14: WhatsApp・Telegram も同じ（…_com.whatsapp_<名前>__in.ogg・…_org.telegram.messenger_<名前>__in.ogg）
            VoipAudio a = new VoipAudio(ctx, am, host::log, L, uid, startMs, !Words.recSkipped(guard),
                    RecName.mid(target, Words.nameOnly(g.note.title), ""));
            audio = a;   // 先に覚える＝登録の途中で失敗しても後始末（audioStop）が閉じる
            if (!a.register()) {
                host.log(L + " の応答: 混ぜ場を登録できない＝押さない");
                s.abort("answer-failed");
                return;
            }
            // カメラの守り（0.5.8・文での見分けに重ねる二重の守り）: 押す前に LINE のカメラの許しを止める（ビデオ通話でも回線の電話のカメラが相手へ出ない）。
            // 戻すのは後始末（audioStop）＝押さずに終わった時も Session が後始末を呼ぶ（lateGuard の guard の後）。かけられなくても取り次ぎは続ける（文の見分けが一の守り）
            camTaken = true;   // 先に立てる（途中で失敗しても後始末が戻しにいく・戻す物が無ければ何もしない）
            long t0 = System.currentTimeMillis();   // 0.5.16: カメラの見張りは、守りをかける直前より後の行から見る
            host.log(L + " のカメラの守り: " + CamGuard.take(target));
            startCamWatch(t0);
            if (!s.answerSent(host.el())) {
                host.log(L + " の応答は取りやめた（もう待っていない）");
                return;
            }
            if (gaveBack) return;   // 0.5.16: 押す前に回線の電話へ戻した（SIM に出た時）＝押さない
            if (tw != null && tw.pre) ShellEnv.sleep(tw.ms);   // 0.5.18 試験用の版だけ（testAnswerWait）
            if (camSign != null) {
                // 0.5.16（最後の査読 重要1）: 押す前にカメラの当たり（鳴っている間に下見を開くアプリ等）＝ビデオ通話。出ずに取り次ぎを止める（回線の電話では鳴ったまま）
                videoBeforeAnswer(camSign);
                return;
            }
            tried = true;
            pressedAt = host.el();   // 押す前に書く（押している間に Session が終わっても後の見張りが知る・重要7）
            vs.answered(pressedAt);   // 0.5.14: 通話中の知らせを出さないアプリは、着信の知らせが消えてから音の形が通話になるまで鳴っている扱い
            if (tw != null && !tw.pre) ShellEnv.sleep(tw.ms);   // 0.5.18 試験用の版だけ
            pressed = pressChecked(g, VoipNotes.ANSWER);
            host.log(L + " の応答を押した: " + (pressed ? "通話中に替わった" : gaveBack ? "回線の電話へ戻したので確かめをやめた" : "替わらない"));
            if (!pressed) {
                pressedAt = -1;   // 押せたか分からない＝後で通話中になっても回線の電話の人が出た物と見て切らない
                // 0.5.16: 確かめの最中に回線の電話へ戻した（videoBack が混ぜ場を外している間）＝終わりの訳は videoBack の f7video に任せる（answer-failed で先に終えない・監査2巡目）。
                // 押せたか分からない間にカメラの当たり（まだ鳴っている＝2 巡目を送らなかった）＝出ずに止めた扱い（押した後なら tried は残す＝遅れて繋がったら回線の電話に知らせる・0.5.18: 一度も送っていなければ videoBeforeAnswer が外す）
                if (gaveBack) {
                    // videoBack に任せる
                } else if (camSign != null) {
                    videoBeforeAnswer(camSign);
                } else {
                    s.abort("answer-failed");
                }
            }
        });
    }

    @Override
    public void hangUp() {
        host.work(L + " を切る", () -> {
            if (session.state() == Session.St.DONE) return;   // もう終わった＝後の見張り・混ぜ場を外す前の終了に任せる（二重に押さない・監査 2026-11-25 軽微）
            if (gaveBack) return;   // 0.5.16: 回線の電話へ戻した（ビデオ・SIM）＝押さない・終わりの訳は戻した側が決める（phone に化けない・監査2巡目）
            VoipNotes.Got g = read();
            if (g == null) {
                if (app.audioTalk() && ours() && modeTalk()) {
                    // 0.5.14（Telegram）: 出た後は通話の知らせが消える＝［終了］が無い。受け手との音だけ切って、回線の電話の Telegram は回線の電話で切ってもらう。
                    // 応答の確かめ（answer）と同じ1本の糸＝ここに来るのは押せた（話している）か終わった後。音の形が戻っていれば終わった所（下の記録だけ）
                    letGoF7();
                    return;
                }
                host.log(L + " を切る: 知らせが無い（もう終わった）");
                return;
            }
            boolean ringing = g.note.kind() == VoipNote.Kind.RINGING;
            if (!ringing && pressedAt < 0) {
                // つむぎが出ていない通話（回線の電話の人が手で出た）は切らない。取り次ぎだけ終える（コードの査読 重要3）
                host.log(L + " を切る: Tsumugi が出た通話でない＝切らずに取り次ぎだけ終える");
                session.abort("phone");
                return;
            }
            // 応答を押した後・通話中になる前は［終了］（無ければ［拒否］）＝繋がりかけにも効く方（コードの査読 重要11）
            int role = !ringing ? VoipNotes.HANGUP : pressedAt >= 0 && g.pis[VoipNotes.HANGUP] != null ? VoipNotes.HANGUP : VoipNotes.DECLINE;
            if (!ringing || pressedAt >= 0) cutTried = true;   // 押せなければ下で知らせる＝混ぜ場を外す前にもう一度押さない
            boolean ok = pressChecked(g, role);
            host.log(L + " の" + (role == VoipNotes.DECLINE ? "拒否" : "終了") + "を押した: " + (ok ? "知らせが替わった" : "替わらない"));
            if (ok) return;
            if (ringing && pressedAt < 0) {
                // 断れなかった: Session は「断った」のまま IDLE を待ち、ほかの受け手が鳴り続ける＝ここで終える（LINE は回線の電話で鳴り続ける・重要2）
                session.abort("rejected");
                return;
            }
            if (app.audioTalk()) {
                // 0.5.14（Telegram）: 繋がりかけに［拒否］が効かなかった（応答が効いて話し始めた）＝切る釦は無い＝受け手との音だけ切る
                letGoF7();
                return;
            }
            // 切れなかった: 混ぜ場は残して無音にする（回線の電話へ戻すと回線の電話の周りの音が相手へ流れる＝Q6 と同じ考え・査読 軽微5）
            VoipAudio a = audio;
            if (a != null) a.hush(true);
            txLink = null;
            host.note(Txt.f("v_note_hush_fail", L));
        });
    }

    /**
     * 0.5.14（通話中の知らせに［終了］の無いアプリ＝Telegram）: 受け手の［切る］。受け手との音を切り（受け手へ ended f7cut＝受け手の画面に
     * 「回線の電話の通話は回線の電話で切ってください」）、混ぜ場は残して無音（回線の電話のマイクへ戻さない）。回線の電話の人が切るか相手が切って音の形が戻ったら、
     * 取り次ぎが終わって混ぜ場が外れ、録音が閉じる（Session.letGo の後の IDLE）。係の1本の糸の中で呼ぶ。
     */
    private void letGoF7() {
        letGone = true;
        cantCut("v_why_recv_cut");
        if (!session.letGo(Session.WHY_F7CUT)) host.log(LH + "受け手との線を終えられない（もう終わった様子）");
    }

    @Override
    public void audioStart(final int pc) {
        host.work(L + " の音を始める", () -> {
            VoipAudio a = audio;
            if (pc < 0) {
                if (!pressed) {
                    // つむぎが押していない（回線の電話の人が手で出た）＝今まで通り混ぜ場を外して回線の電話で話してもらう
                    if (a != null) a.unbridge("受け手が居ない");
                    host.log(L + " は 回線の電話で話す（混ぜ場を外した）");
                    return;
                }
                // 応答を押した後・話す前に受け手との線が切れた（lostBeforeTalk）。回線の電話へは戻さない（周りの音を相手へ流さない・Q6）＝
                // 混ぜ場は残して無音のまま LINE の［終了］を押す
                if (a != null) a.hush(true);
                host.log(LH + "話す前に受け手との線が切れた＝" + L + " を切る");
                hangUpLost("話す前に受け手との線が切れた");
                return;
            }
            final Link l = links.get(pc);
            if (a == null || l == null || !pressed) {
                // つむぎが押していないのに通話中になった（回線の電話の人が手で出た）・線が無い＝取り次がずに終える（受け手を無音で待たせない・重要3）
                host.log(L + " の音を始めない（" + (a == null || !pressed ? "Tsumugi が出た通話でない" : "線が無い") + "）＝取り次ぎを終える");
                session.abort(a == null || !pressed ? "phone" : "lost");
                return;
            }
            talked = true;
            talkStart = System.currentTimeMillis();
            startTx(l);
            a.start(txQ::offer);
        });
    }

    /** 相手の声を受け手へ送る待ち行列（取り出しは1本・線は繋ぎ直しで替わる）と、今それを送っている線（null＝送らない＝溜まった分は捨てる）。 */
    private final ArrayBlockingQueue<byte[]> txQ = new ArrayBlockingQueue<>(25);
    private volatile Link txLink;

    /** 相手の声を線 l へ送る糸を始める（前の糸は txLink が替わった所で終わる）。 */
    private void startTx(final Link l) {
        if (txLink == l) return;   // 同じ線で2本目の糸を起こさない（遅れた audioStart と繋ぎ直しの audioBack が重なった時・監査 2026-11-25 軽微）
        txQ.clear();
        txLink = l;
        Thread tx = new Thread(() -> {
            try {
                while (txLink == l && !l.isClosed()) {
                    byte[] b = txQ.poll(300, TimeUnit.MILLISECONDS);
                    if (b != null && txLink == l) l.sendAudio(b);
                }
            } catch (IOException e) {
                l.close();
            } catch (Throwable ignored) {
            }
        }, "cb-voip-tx");
        tx.setDaemon(true);
        tx.start();
    }

    /**
     * 話していた受け手との線が切れた（Q6＝C・11/25）: 混ぜ場は外さない（回線の電話へ戻すと回線の電話の周りの音が相手へ流れる）。受け手の声が来ない間、
     * すり替えの口は無音を書く。出た受け手へ繋ぎ直し（rejoin）、REJOIN_MS で戻らなければ LINE の［終了］。
     */
    @Override
    public void audioPcLost() {
        txLink = null;
        txQ.clear();
        VoipAudio a = audio;
        if (a != null) a.hush(true);
        final int i = session.winner();
        if (!session.awaitingBack() || i < 0) {
            // 話す前（ANSWERING）の線切れは audioStart(-1) が切る。それ以外（思わぬ道）も無音のまま切る
            host.log(LH + "受け手との線が切れた（繋ぎ直せない様子）＝" + L + " を切る");
            hangUpLost("受け手との線が切れた");
            return;
        }
        host.log(LH + "受け手 " + (i + 1) + " との線が切れた＝無音を流して " + REJOIN_MS / 1000 + " 秒繋ぎ直す");
        Thread t = new Thread(() -> rejoin(i), "cb-voip-rejoin");
        t.setDaemon(true);
        t.start();
    }

    /** 繋ぎ直しの線（pcBack）が戻った＝その線へ相手の声を送り直す。受け手の声はその線の読む糸（serveBack）が渡す。 */
    @Override
    public void audioBack(int pc) {
        Link l = links.get(pc);
        if (l != null) startTx(l);
        VoipAudio a = audio;
        if (a != null) a.hush(false);
    }

    /**
     * 出た受け手（i）へ REJOIN_EVERY_MS おきに繋ぎ直す（hello に resume＝この着信の印）。戻ったらこの糸がその線を読み回す（serveBack）。
     * 古い受け手（old）・もう待っていない受け手（gone）・REJOIN_MS を過ぎた → LINE の［終了］を押す。
     */
    private void rejoin(int i) {
        Session s = session;
        Link was = links.get(i);
        Pc pc = was != null ? was.pc : list.get(i);   // 線が持つ受け手（連携の直後でも札つき・査読 軽微9）
        String prefer = was != null ? was.host : null;
        long until = host.el() + REJOIN_MS;
        String why = "戻らない";
        while (s.awaitingBack() && host.el() < until) {
            long next = host.el() + REJOIN_EVERY_MS;
            Link l = null;
            try {
                l = Link.connect(pc, phone, 3000, s.call(), prefer);   // 住所は1つずつ・前の住所から（査読 再検査の致命A）
                links.set(i, l);
                if (!s.pcBack(i)) {   // 待つのをやめた後（LINE が終わった等）に繋がった＝受け手は戻ったと思っている＝終わりを伝えて閉じる
                    links.compareAndSet(i, l, null);
                    sayEnded(l, s.call());
                    l = null;
                    return;
                }
                host.log(LH + "受け手 " + (i + 1) + "（" + pc.name + "）が繋ぎ直しで戻った");
                Link served = l;
                l = null;
                serveBack(i, served);   // また切れたら pcDown → audioPcLost が新しい rejoin を始める
                return;
            } catch (Link.Refused e) {
                if ("old".equals(e.why) || "gone".equals(e.why) || "token".equals(e.why) || "off".equals(e.why)) {
                    why = "old".equals(e.why) ? "受け手が繋ぎ直しを扱えない（古い版）" : "受け手がもう待っていない（" + e.why + "）";
                    break;
                }
            } catch (Relay.No e) {
                // offline＝受け手がまだ中継に戻っていない・ほか＝次の回でもう一度
            } catch (IOException e) {
                // まだ届かない
            } finally {
                if (l != null) l.close();
            }
            while (host.el() < next && s.awaitingBack()) ShellEnv.sleep(200);
        }
        boolean reachable = why.equals("戻らない");   // 古い受け手・もう待っていない受け手には伝えなくてよい
        if (s.awaitingBack()) {
            host.log(LH + "受け手 " + (i + 1) + " が " + why + "＝" + L + " を切る");
            hangUpLost("受け手との線が戻らない");
            // LINE が終わって取り次ぎが終わるのを待つ（押せなかった時は待ちを打ち切る＝受け手は自分の待ちで閉じる）
            long end = host.el() + 20_000;
            while (s.state() != Session.St.DONE && host.el() < end) ShellEnv.sleep(300);
        }
        // 待っている間に取り次ぎが終わった（相手が切った・SIM に出た・上の［終了］）＝待っている受け手へ終わりを伝える（査読 重要3）。
        // 届かなければ受け手は自分の待ち（back＋20 秒）で閉じる
        if (reachable && s.state() == Session.St.DONE) farewell(pc, s.call(), prefer);
    }

    /** 待っている受け手へ繋ぎ直しの線で ended を送って閉じる（2 回まで・届かなければそのまま）。 */
    private void farewell(Pc pc, String call, String prefer) {
        for (int k = 0; k < 2; k++) {
            try {
                sayEnded(Link.connect(pc, phone, 3000, call, prefer), call);
                host.log(LH + "待っていた受け手に終わりを伝えた");
                return;
            } catch (IOException e) {
                ShellEnv.sleep(1000);
            }
        }
    }

    private void sayEnded(Link l, String call) {
        try {
            l.send(Json.obj("t", "ended", "call", call, "why", endWhy));
        } catch (IOException ignored) {
        } finally {
            ShellEnv.sleep(300);
            l.close();
        }
    }

    /** 繋ぎ直しで戻った線を読み回す（pcLoop の読む所と同じ）。終わったら閉じて pcDown。 */
    private void serveBack(int i, Link l) {
        Session s = session;
        try {
            while (!l.isClosed() && s.state() != Session.St.DONE) {
                Wire.Frame f = l.read(15000);
                if (f.type == Wire.AUDIO) {
                    VoipAudio a = audio;
                    if (a != null && s.hears(i)) a.up(f.body);
                } else {
                    Map<String, Object> m = f.json();
                    String t = Json.str(m, "t");
                    if (!t.equals("pong")) host.log(LH + "受け手 " + (i + 1) + " から: " + t);
                    s.pcJson(i, m, host.el());
                }
            }
        } catch (SocketTimeoutException e) {
            host.log(LH + "受け手 " + (i + 1) + " から 15 秒なにも来ない＝切れたと見る");
        } catch (IOException e) {
            if (s.state() != Session.St.DONE && !l.isClosed()) host.log(LH + "受け手 " + (i + 1) + " との線が切れた");
        } catch (Throwable t) {
            host.log(LH + "受け手 " + (i + 1) + " の線で失敗: " + ShellEnv.cause(t));
        } finally {
            closeAfterSends(s, l);
            s.pcDown(i);
        }
    }

    /**
     * 線を読む糸が抜ける時の閉じ方。取り次ぎが終わった（DONE）なら、Session が送りの糸へ先に積んだ ended を送ってから閉じる（host.closeLater）。
     * 直に閉じると、受け手が音を送り続けている間（相手が先に切った時）は読む糸が先に抜けて ended より先に閉じ、受け手は「線が切れた」と見て
     * 繋ぎ直しを 60 秒待ち、その間の次の着信を busy で断った（0.5.7 のエミュレーター・11/26）。線が切れて抜けた時は今まで通りすぐ閉じる。
     */
    private void closeAfterSends(Session s, Link l) {
        if (s.state() == Session.St.DONE && !l.isClosed()) {
            host.closeLater(l);
            // 送りの糸が詰まった線（受け手が黙って消え、書き込みが返らない）でも閉じる＝少し後に直に閉じる。閉じれば止まっていた書き込みが例外で抜け、
            // 1本の送りの糸（ほかの受け手・SIM の道と共用）が動き出す（0.5.6 までは読む糸がここで直に閉じていた・3巡目）。ふつうは ended はもう出ている
            Thread t = new Thread(() -> {
                ShellEnv.sleep(CLOSE_GRACE_MS);
                l.close();
            }, "cb-voip-close");
            t.setDaemon(true);
            t.start();
        } else {
            l.close();
        }
    }

    /** closeAfterSends が送りの糸の ended を待つ長さ（その後は直に閉じる）。 */
    static final long CLOSE_GRACE_MS = 2000;

    /**
     * 受け手が居ないまま LINE の［終了］を押す（係の1本の糸で・押せたかを確かめる）。押せなければ混ぜ場は残したまま（無音）回線の電話に知らせる＝
     * 回線の電話の周りの音を相手へ流さない。LINE が終われば Session が終わり、混ぜ場は後始末で外れる。
     */
    private void hangUpLost(String why) {
        host.work(L + " を切る（" + why + "）", () -> {
            if (session.state() == Session.St.DONE) return;   // もう終わった＝混ぜ場を外す前の終了に任せる（二重に押さない）
            VoipNotes.Got g = read();
            if (g == null) {
                if (app.audioTalk() && ours() && modeTalk()) {
                    // 0.5.14（Telegram）: 話している＝切る釦は無い。混ぜ場は残して無音のまま回線の電話で切ってもらう（相手が切れば取り次ぎは終わる）
                    if (!cutTried) cantCut("v_why_link_lost");
                    return;
                }
                host.log(L + " を切る（" + why + "）: 知らせが無い（もう終わった）");
                return;
            }
            cutTried = true;
            boolean ok = pressChecked(g, g.note.kind() == VoipNote.Kind.RINGING ? VoipNotes.DECLINE : VoipNotes.HANGUP);
            host.log(L + " の終了を押した（" + why + "）: " + (ok ? "知らせが替わった" : "替わらない"));
            if (!ok) host.note(Txt.f("v_note_link_fail", L));
            else host.note(Txt.f("v_note_link_cut", L));
        });
    }

    @Override
    public void audioStop() {
        host.work(L + " の後始末", () -> {
            stopCamWatch();   // 0.5.16: どの終わり方でもカメラの見張りを止める
            talkEnd = System.currentTimeMillis();
            txLink = null;
            VoipAudio a = audio;
            if (a != null) {
                try {
                    a.hush(true);   // 押している間も受け手の声を流さない
                    cutBeforeUnbridge();
                } catch (Throwable t) {
                    host.log(LH + "混ぜ場を外す前の終了で失敗: " + ShellEnv.cause(t));
                }
            }
            audio = null;
            try {
                if (a != null) result = a.stop("通話の終わり");
            } catch (Throwable t) {
                host.log(L + " の録音を閉じる所で失敗: " + ShellEnv.cause(t));
            } finally {
                // カメラの守り（0.5.8）: 混ぜ場を外した後（LINE を切った・回線の電話へ戻した後）に必ず戻す。
                // 0.5.17: ビデオで回線の電話へ戻した時（camKeep）だけは戻さない＝回線の電話のカメラが相手に映る。afterWatch が通話の終わりで戻す（restoreKept）
                camAfterStop();
                if (guardTaken) {
                    guardTaken = false;
                    String r = RecGuard.restore();
                    if (r.equals("kept")) {
                        host.log("録音アプリの係は外したまま（回線の電話で話した通話も Tsumugi が録る）");
                    } else {
                        guard = r.equals("ok") ? "ok" : r.equals("none") ? guard : "ng";
                        host.log("録音アプリの係を戻した: " + (r.equals("ok") ? "つながった" : r.equals("none") ? "戻す物が無い" : "つながらない（15分の点検が結び直す）"));
                    }
                }
            }
        });
    }

    @Override
    public void done(final String why, final int pc) {
        host.work(L + " の終わりの知らせ", () -> {
            long sec = talkStart == 0 ? 0 : (Math.max(talkEnd, talkStart) - talkStart + 500) / 1000;   // 音を始めていなければ 0（再検査の重要2）
            String file = result != null && result.file != null ? RecName.safe(result.file.getName()) : "";   // 記録・控えに相手を書かない
            boolean ours = !guard.equals("none") && !guard.equals("skip");
            String sum = Json.write(Json.obj("at", startMs, "name", name, "why", why, "pc", pc >= 0 ? list.get(pc).name : "",
                    "sec", sec, "file", file, "guard", guard, "ours", ours,
                    "peak", (long) (result == null ? 0 : result.recPeak),
                    "down", (long) (result == null ? 0 : result.downPeak), "up", (long) (result == null ? 0 : result.upPeak), "app", app.id,
                    "f7", RecGuard.keeping()));   // 0.5.8: 回線の電話で出た LINE は「回線の電話で話した」の行が録音（録音アプリと書かない）
            host.log(L + " の終わり: " + why + (pc >= 0 ? "・受け手 " + (pc + 1) : "") + "・話した " + sec + " 秒" + (file.isEmpty() ? "" : "・録音 " + file));
            host.finished(sum);
        });
    }

    private final java.util.concurrent.atomic.AtomicBoolean reposted = new java.util.concurrent.atomic.AtomicBoolean();

    /** 終わった後に同じ知らせが届き直した1回目か（記録を1行だけにする）。 */
    boolean firstRepost() {
        return reposted.compareAndSet(false, true);
    }

    /** 試し（T_TESTWAV）: LINE へ流し込む受け手の声に WAV を混ぜる。話していなければ false。 */
    boolean testWav(io.github.kobaaiapps.tsumugi.core.WavFeed f) {
        VoipAudio a = audio;
        return a != null && a.testWav(f);
    }

    /** 折り返しの発信は LINE では無い（Session が呼ぶ事は無い）。 */
    @Override
    public void dropDial(boolean byLost) {
    }
}
