package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.kobaaiapps.tsumugi.core.History;
import io.github.kobaaiapps.tsumugi.core.Jitter;
import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.RecvLink;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * 今の着信1つ（鳴る・出る・話す・終わる）。名乗りの通った線ごとに RecvSession を作り、その Fx をここで持つ。
 * 着信の画面（RingActivity）と通話の係（TalkService）は current() を見る。Fx は RecvSession の鍵の中から呼ばれる＝塞がず、主の糸へ回す。
 * CPU を起こし続ける鍵は、鳴ってから終わるまでだけ持つ（knock から鳴るまでは RecvService が短く持つ）。
 */
final class Call {
    private Call() { }

    /** 1つの着信。 */
    static final class Ses {
        final RecvSession s;
        /** 線（受け手からかける時は、中継が回線を呼び終わるまで null＝話している間だけ使う）。 */
        volatile RecvLink l;
        final Jitter jit;
        /** 受け手からかけた発信（0.4b・かける頁から）。 */
        volatile boolean out;
        /** 回線への送り（繋ぎ直しで線を替える・0.5.4）。 */
        volatile Pipe pipe;
        volatile String who = "", line = "";
        /** 話し始めた時（SystemClock.elapsedRealtime・0＝まだ）。 */
        volatile long activeAt;
        /** この電話で［出る］を押した。 */
        volatile boolean answered;
        /** ［出る］を押した時（SystemClock.elapsedRealtime・0＝まだ）。「出る → マイク」「出る → active」を記録で測る。 */
        volatile long answerAt;
        /** 通話中の音の困りごと（マイク・音の出口が使えない・null＝無い）。画面が下の札で1回出す。 */
        volatile String trouble;
        /** 困りごとで切った時の終わりの言葉（null＝回線の言う終わり方から作る）。 */
        volatile String endNote;
        // ---- 折り返し（0.4・PROTOCOL-dial.md）
        /** この着信は折り返せる（ring の cb＝回線が番号を持ち、この端末からの発信を許している）。 */
        volatile boolean cb;
        /** 線が残された（出られなかった・話した後・［折り返す］が出た）。lingerWhy＝着信の終わり方（missed・gone・end ほか・見出しの言葉 Words.lingerHead）。 */
        volatile boolean lingered;
        volatile String lingerWhy = "";
        /** ［折り返す］を押した（ここからは折り返しの通話）。 */
        volatile boolean redialed;
        /** ［折り返す］を押した時（elapsedRealtime）・回線が発信した時の相手の名前・細かい様子（answered など）。 */
        volatile long redialAt;
        volatile String dialWho = "", dialState = "";
        /** ［折り返す］を押す前の画面の様子（no wait で戻す）。 */
        volatile boolean answeredBefore;
        volatile long activeBefore;
        /** 画面の下の札へ1回だけ出す一言（noteSeq が増えたら出す）。 */
        volatile String noteText;
        volatile int noteSeq;

        void say(String s) {
            noteText = s;
            noteSeq++;
        }
        /** 終わった時の言葉（null＝まだ）。 */
        volatile String end;
        /** 鳴った時（壁の時計・履歴の時刻）・履歴へ書いた（着信と折り返しで1回ずつ）。 */
        volatile long ringWall;
        volatile boolean histRing, histOut, cutHere;

        Ses(RecvSession s, RecvLink l, Jitter jit) {
            this.s = s;
            this.l = l;
            this.jit = jit;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> UI = new CopyOnWriteArrayList<>();
    private static volatile Ses cur;
    private static PowerManager.WakeLock lock;

    /** 鳴った着信（鳴る前・何も無ければ null。終わった後も次が鳴るまでは end の入った物が残る）。 */
    static Ses current() {
        return cur;
    }

    /**
     * 名乗りの通った線を読み回す（塞ぐ・終わるまで）。knockAt＝呼ばれた時（elapsedRealtime・記録の「knock → ring」）。
     * 受け手の役が切になった・係が止まりかけなら鳴らさずに席を返して閉じる（join の前に取った席はこの線の物＝作らずに捨てる時は release）。
     */
    static void run(final Context app, final RecvLink l, final long knockAt) {
        if (RecvService.closing(app)) {
            Recv.SLOT.release();
            l.close();
            RecvLog.add(app, "鳴らさずに閉じた（待ち受けを止めるところ）");
            return;
        }
        final Jitter jit = new Jitter();
        final Ses[] box = new Ses[1];
        final Pipe pipe = new Pipe();
        pipe.attach(l);
        RecvSession s = new RecvSession(fx(app, box, pipe, knockAt), Recv.SLOT, l.line, System.currentTimeMillis());
        box[0] = new Ses(s, l, jit);
        box[0].pipe = pipe;
        s.run(l, jit);
    }

    /** 線への送り（受け手からかける時は、線が出来るまで溜めておき、出来たら流す）。 */
    private static final class Pipe {
        private RecvLink l;
        private boolean closed;
        private final java.util.ArrayList<Map<String, Object>> pend = new java.util.ArrayList<>();

        synchronized void send(Map<String, Object> m) {
            if (closed) return;
            if (l != null) l.send(m);
            else if (!waiting && pend.size() < 8) pend.add(m);
        }

        /** 線が出来た。閉じた後なら線も閉じて false。 */
        synchronized boolean attach(RecvLink link) {
            if (closed) {
                link.close();
                return false;
            }
            if (l != null && l != link) l.close();   // 繋ぎ直しで替わった前の線（回線が先に切れたと決めた）
            l = link;
            waiting = false;
            for (Map<String, Object> m : pend) link.send(m);
            pend.clear();
            return true;
        }

        synchronized void close() {
            closed = true;
            pend.clear();
            if (l != null) l.close();
        }

        /** 線が切れた（繋ぎ直しを待つ・0.5.4）: 古い線を閉じて外す。送る物は次の attach まで溜めない（音・制御とも捨てる）。 */
        synchronized void detach() {
            if (l != null) l.close();
            l = null;
            pend.clear();
            waiting = true;
        }

        /** detach の後は溜めずに捨てる（古い制御を新しい線へ流さない）。 */
        private boolean waiting;
    }

    /** RecvSession の手（着信と受け手からかける発信で同じ）。Fx は RecvSession の鍵の中から呼ばれる＝塞がず、主の糸へ回す。 */
    private static RecvSession.Fx fx(final Context app, final Ses[] box, final Pipe pipe, final long knockAt) {
        return new RecvSession.Fx() {
            @Override
            public void send(Map<String, Object> m) {
                pipe.send(m);
            }

            @Override
            public void close() {
                pipe.close();
            }

            @Override
            public void me(final String fp, final boolean out) {
                final String dev = box[0] != null ? box[0].s.line.dev : null;
                if (dev == null) return;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (RecvStore.setMe(app, dev, fp, out)) {
                            RecvLog.add(app, out ? "回線の宛先を覚えた（この端末からかけられる）" : "回線がこの端末からの発信を許していない＝かける を消した");
                            Recv.syncDialEntry(app);
                            Recv.changed();
                        }
                    }
                });
            }

            /** 0.5.9 ②: 回線が繋ぎ方を頼んだ（設計メモ（非公開） の 2-2・2-7）。替えてすぐ答える（口・中継の組み直しは裏で）。 */
            @Override
            public Map<String, Object> via(final boolean direct) {
                final String dev = box[0] != null ? box[0].s.line.dev : null;
                if (dev == null) return null;
                if (direct && !DirectDoor.canListen()) {
                    RecvLog.add(app, "回線が直を頼んだが、許可した Wi-Fi にも Tailscale にも居ない＝断った");
                    return io.github.kobaaiapps.tsumugi.core.Json.obj("t", "via", "ok", false, "why", "net");
                }
                final boolean changed = RecvStore.setDirect(app, dev, direct);
                Map<String, Object> m = io.github.kobaaiapps.tsumugi.core.Json.obj("t", "via", "ok", true, "via", direct ? "d" : "r");
                String h = DirectDoor.hosts(app);
                boolean shrank = false;
                if (!h.isEmpty()) {
                    m.put("h", h);
                    m.put("q", (long) io.github.kobaaiapps.tsumugi.core.Pc.DIRECT_PORT);
                    // 監査 5・6巡目: 回線はこの h で直の住所を置き換える＝覚えている kt を h と交わらせる（読んで書くのを一度に・縮んだら中継の要る要らないを見直す）
                    shrank = RecvStore.shrinkKnownTs(app, dev, h);
                }
                if (changed || shrank) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (changed) RecvLog.add(app, direct ? "回線の頼みで直に繋ぐにした（確かめ前＝回線が直に繋いでくるまで中継にも繋ぐ）" : "回線の頼みで中継ごしにした");
                            else RecvLog.add(app, "回線が覚えている Tailscale の住所が替わった（繋ぎ方の答えの住所で）");
                            RecvService.rewire("回線が繋ぎ方を替えた");   // 記録
                            Recv.changed();
                        }
                    });
                }
                return m;
            }

            @Override
            public void ring(final String who, final String line) {
                onRing(app, box[0], who, line, knockAt);
            }

            @Override
            public void ring(String who, String line, boolean cb) {
                box[0].cb = cb;   // 折り返せない着信（cb 無し）には［折り返す］を出さない（核も残さない）
                onRing(app, box[0], who, line, knockAt);
            }

            @Override
            public void linger(String why, long sec) {
                onLinger(app, box[0], why, sec);
            }

            @Override
            public void lingerEnd(String how, String why) {
                onLingerEnd(app, box[0], how, why);
            }

            @Override
            public void dialWait(String why, long sec) {
                onDialWait(app, box[0], why, sec);
            }

            @Override
            public void dialing(String who) {
                Ses x = box[0];
                x.dialWho = who;
                RecvLog.add(app, "dialing（回線が発信した・押してから " + since(x.redialAt) + " ms）");
                poke();
            }

            @Override
            public void dialState(String s) {
                box[0].dialState = s;
                RecvLog.add(app, "折り返しの様子: " + s);
                poke();
            }

            @Override
            public void dialEnd(String how, String why) {
                onDialEnd(app, box[0], how, why);
            }

            @Override
            public void ringStop() {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        Ringer.stop();
                        Notes.cancelRing(app);
                    }
                });
            }

            @Override
            public void audioStart() {
                Ses x = box[0];
                x.activeAt = SystemClock.elapsedRealtime();
                RecvLog.add(app, "active（話し始めた" + (x.redialed ? "・折り返しを押してから " + (x.activeAt - x.redialAt) + " ms"
                        : x.answerAt > 0 ? "・出る → active " + (x.activeAt - x.answerAt) + " ms" : "") + "）");
                poke();
            }

            @Override
            public void audioStop() {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        TalkService.stop(app);
                    }
                });
            }

            @Override
            public void done(String how, String why) {
                onDone(app, box[0], how, why);
            }

            @Override
            public void away() {
                pipe.detach();   // 切れた線へは送らない（新しい線が来たら attach）
                RecvLog.add(app, "話している間に線が切れた＝回線からの繋ぎ直しを待つ");
                poke();
            }

            @Override
            public void back() {
                RecvLog.add(app, "繋ぎ直しで話すに戻った");
                poke();
            }
        };
    }

    /**
     * 繋ぎ直しの線（0.5.4・RecvLink.resume が今の着信に合った）: 待っている着信へ線を戻して読み回す（塞ぐ・終わるまで）。
     * 待ちを過ぎた・終わった後なら線を閉じる。
     */
    static void resume(final Context app, final RecvLink l) {
        Ses x = cur;
        if (x == null || x.pipe == null || !x.s.back(l, l.resume, l.line.dev, System.currentTimeMillis())) {
            RecvLog.add(app, "繋ぎ直しの線を閉じた（もう待っていない）");
            l.close();
            return;
        }
        x.l = l;   // 先に替える（通話の係が閉じた前の線へ送らない・査読 軽微7）
        if (!x.pipe.attach(l)) {   // 前の線（まだ気づいていなかった時）は attach が閉じる
            l.close();
            return;
        }
        poke();
        x.s.run(l, x.jit);
    }

    /**
     * 受け手からかける（0.4b・かける頁の［かける］から・主の糸で・鍵を開けてマイクの許しを確かめてから呼ぶ）。
     * line＝かける回線（canDial）・histCall＝履歴の行の印（番号は回線の控えから）か null・num＝番号（履歴の行からなら null）・name＝相手の名前。
     * 席を取って発信の画面（RingActivity）を出し、通話の係を起こしてから、別の糸で中継ごしに回線を呼ぶ（RecvLink.call）。
     * 返り値: null＝始めた／字＝始められなかった訳（画面の下の札）。
     */
    static String dialOut(Context c, final io.github.kobaaiapps.tsumugi.core.Line line, String histCall, String num, String name) {
        final Context app = c.getApplicationContext();
        if (line == null || !line.canDial()) return Words.outOffline();
        if (RecvService.phoneBusy(app) || !Recv.SLOT.reserve()) return Words.dialRefused("seat");
        String call = histCall != null ? histCall : newCall();
        final Pipe pipe = new Pipe();
        final Ses[] box = new Ses[1];
        String who = Words.nameOnly(name);
        RecvSession s = RecvSession.out(fx(app, box, pipe, 0), Recv.SLOT, line, call, num, who, System.currentTimeMillis());
        if (s == null) return Words.dialRefused("seat");
        final Ses x = new Ses(s, null, new Jitter());
        x.out = true;
        // x.who は履歴に書く（印のまま・画面と知らせは Words.whoShow で出す）
        x.who = !who.isEmpty() ? who : num != null && !num.isEmpty() ? Words.tail4(num.replaceAll("[^0-9]", "")) : "相手";   // 印
        if (x.who.isEmpty()) x.who = "相手";   // 印
        x.dialWho = x.who;
        x.line = line.name;
        x.redialed = true;
        x.answered = true;   // 画面は通話の形（［切る］・スピーカー・消音）
        x.redialAt = SystemClock.elapsedRealtime();
        box[0] = x;
        cur = x;
        try {
            TalkService.start(app);
        } catch (RuntimeException e) {
            RecvLog.add(app, "通話の係を起こせない（" + e.getClass().getSimpleName() + "）");
            x.endNote = Txt.t("r_mic_fail_no_call");
            s.failed("fail");
            return x.endNote;
        }
        hold(app, 4 * 3600 * 1000L);
        RecvLog.add(app, "かける（" + (histCall != null ? "履歴の行から" : "番号から") + "・" + line.name + "）");
        try {
            app.startActivity(new Intent(app, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            RecvLog.add(app, "発信の画面を開けない（" + e.getClass().getSimpleName() + "）");
        }
        final RecvSession fs = s;
        new Thread(new Runnable() {
            @Override
            public void run() {
                io.github.kobaaiapps.tsumugi.core.RecvLink l;
                try {
                    l = io.github.kobaaiapps.tsumugi.core.RecvLink.call(RecvStore.cert(app), RecvService.dialHosts(Recv.relayHosts(app)),
                            io.github.kobaaiapps.tsumugi.core.Relay.PORT, line, book(app), 5000);
                } catch (io.github.kobaaiapps.tsumugi.core.RecvLink.Denied e) {
                    RecvLog.add(app, "回線の名乗りを断った（" + e.why + "）");
                    fs.failed(e.why);
                    return;
                } catch (io.github.kobaaiapps.tsumugi.core.Relay.No e) {
                    RecvLog.add(app, "中継に断られた（" + e.why + "）");
                    fs.failed(e.why);
                    return;
                } catch (java.io.IOException | RuntimeException e) {
                    RecvLog.add(app, "回線に届かない（" + e.getClass().getSimpleName() + "）");
                    fs.failed("net");
                    return;
                }
                if (fs.state() != RecvSession.St.DIAL || !pipe.attach(l)) {   // 繋ぐ間に［切る］を押した
                    l.close();
                    fs.failed("cut");
                    return;
                }
                x.l = l;
                fs.linked(System.currentTimeMillis());
                RecvLog.add(app, "回線へつながった（押してから " + since(x.redialAt) + " ms）");
                fs.run(l, x.jit);
            }
        }, "recv-dial").start();
        poke();
        return null;
    }

    /** 番号を打った発信の印（16 進 16 桁・回線の控えの印とは被らない作り＝回線は num があれば印で引かない）。 */
    private static String newCall() {
        byte[] b = new byte[8];
        new java.security.SecureRandom().nextBytes(b);
        return io.github.kobaaiapps.tsumugi.core.Link.hex(b);
    }

    /** 回線の名乗りの確かめ（受け手の待ち受けの Book と同じ札の確かめ・席は dialOut が取ってある）。 */
    private static io.github.kobaaiapps.tsumugi.core.RecvLink.Book book(final Context app) {
        return new io.github.kobaaiapps.tsumugi.core.RecvLink.Book() {
            @Override
            public String myName() {
                return Recv.name(app);
            }

            @Override
            public io.github.kobaaiapps.tsumugi.core.Line find(String dev) {
                for (io.github.kobaaiapps.tsumugi.core.Line l : RecvStore.lines(app)) if (l.dev.equals(dev)) return l;
                return null;
            }

            @Override
            public boolean busy() {
                return false;
            }

            @Override
            public boolean takeCode(String code) {
                return false;   // 発信の線では組み合わせない
            }

            @Override
            public void add(io.github.kobaaiapps.tsumugi.core.Line line) {
            }
        };
    }

    private static void onRing(final Context app, final Ses x, final String who, final String line, long knockAt) {
        x.who = who;
        x.line = line;
        x.ringWall = System.currentTimeMillis();
        cur = x;
        hold(app, RecvSession.RING_MS + 60000);
        final boolean noteOk = Ver.notifAllowed(app);
        RecvLog.add(app, "ring（鳴らす・knock → ring " + (SystemClock.elapsedRealtime() - knockAt) + " ms"
                + (noteOk ? "" : "・知らせの許しが無い＝画面を直に開いてみる") + "）");
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                Notes.showRing(app, who, line);
                if (!noteOk) {
                    // 知らせが出ないと全画面も出ない＝せめて画面を直に開いてみる（裏からは Android が止める事がある）
                    try {
                        app.startActivity(new Intent(app, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException e) {
                        RecvLog.add(app, "画面を開けない（" + e.getClass().getSimpleName() + "）");
                    }
                }
                Ringer.start(app);
                poke();
            }
        });
    }

    private static void onDone(final Context app, final Ses x, String how, String why) {
        x.end = x.endNote != null ? x.endNote : endText(how, why);
        long talk = x.activeAt > 0 ? (SystemClock.elapsedRealtime() - x.activeAt) / 1000 : 0;
        RecvLog.add(app, "ended（" + how + "・" + why + (talk > 0 ? "・話した " + talk + " 秒" : "") + "）");
        remember(app, x, History.kind(how, why, x.activeAt > 0, x.cutHere), talk);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                // 新しい着信が来て cur が替わっていたら、その着信の呼び出し音・知らせ・通話の係には触らない
                if (cur == x) {
                    Ringer.stop();
                    Notes.cancelRing(app);
                    TalkService.stop(app);
                    release();
                }
                poke();
            }
        });
    }

    /** 鳴った着信を履歴へ1回だけ（終わり方が決まった所＝done か linger）。折り返しの通話の終わりは onDialEnd が別の行で書く。 */
    private static void remember(Context app, Ses x, String k, long secs) {
        if (x.histRing || x.redialed || x.ringWall == 0) return;   // 鳴る前に終わった線（busy など）は書かない
        x.histRing = true;
        // 折り返せた着信（cb）は印と回線も書く＝かける頁の「着信の記録」から 24 時間まで折り返せる（番号は回線の控え・0.4b）
        addHist(app, x.cb ? History.entry(x.ringWall, x.who, x.line, k, secs, x.s.call(), x.s.line.dev)
                : History.entry(x.ringWall, x.who, x.line, k, secs));
    }

    /** 書くのは主の糸で（着信の処理の鍵の中で RecvStore の鍵を待たない＝Fx は塞がない）。 */
    private static void addHist(final Context app, final String e) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                RecvStore.addHistory(app, e);
                Recv.changed();
            }
        });
    }

    /** 履歴の［折り返す］: 今の着信の線が残っていて折り返せる時だけ（回線が番号を覚えているのは終わりから 2 分）。 */
    static boolean canRedial() {
        Ses x = cur;
        return x != null && x.end == null && x.cb && !x.redialed && x.s.state() == RecvSession.St.LINGER;
    }

    private static long since(long t) {
        return t > 0 ? SystemClock.elapsedRealtime() - t : -1;
    }

    /** 着信は終わったが線が残っている（2 分・［折り返す］）。CPU の鍵は残す間ずっと持つ（眠ると合図が途切れて 15 秒で切れたと見られる）。 */
    private static void onLinger(final Context app, final Ses x, final String why, final long sec) {
        x.lingerWhy = why;
        x.lingered = true;
        RecvLog.add(app, "残した（" + why + "・" + sec + " 秒・折り返せる）");
        remember(app, x, History.kind("ended", why, x.activeAt > 0, x.cutHere),x.activeAt > 0 ? (SystemClock.elapsedRealtime() - x.activeAt) / 1000 : 0);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (cur == x) {
                    hold(app, sec * 1000 + 15000);   // 今の着信の分だけ（古い着信の残しで、新しい着信の鍵の長さを縮めない）
                    Ringer.stop();
                    Notes.cancelRing(app);
                    Notes.showMissed(app, Words.lingerHead(why, x.who), x.line, sec);
                }
                poke();
            }
        });
    }

    /** 残していた線が閉じた（［折り返す］を消す）。古い着信の分なら、新しい着信の画面・知らせには触らない。 */
    private static void onLingerEnd(final Context app, final Ses x, String how, String why) {
        x.end = how.equals("bye") ? Words.byeText(why) : how.equals("timeout") ? Words.byeText("time")
                : how.equals("lost") ? Txt.t("r_lost") : how.equals("stop") ? Txt.t("r_stopped") : Words.byeText(why);
        RecvLog.add(app, "残した線を閉じた（" + how + "・" + why + "）");
        Recv.changed();   // 履歴の一番上の「折り返す ›」を消す
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (cur == x) {
                    Notes.cancelMissed(app);
                    release();
                }
                poke();
            }
        });
    }

    /** ［折り返す］の後に回線が「少し待ってから」（no wait）＝線は残ったまま「折り返せる」へ戻る（［折り返す］はまた押せる）。 */
    private static void onDialWait(final Context app, final Ses x, String why, final long sec) {
        x.redialed = false;
        x.answered = x.answeredBefore;
        x.activeAt = x.activeBefore;
        x.dialWho = "";
        x.dialState = "";
        x.say(Words.dialRefused("wait"));
        RecvLog.add(app, "折り返せる様子へ戻った（回線が少し待ってと言った・残り " + sec + " 秒）");
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (cur == x) {
                    hold(app, sec * 1000 + 15000);   // 残す間の鍵に戻す（［折り返す］で 4 時間にしていた・今の着信の分だけ）
                    TalkService.stop(app);
                    if (sec > 0) Notes.showMissed(app, Words.lingerHead(x.lingerWhy, x.who), x.line, sec);
                }
                poke();
            }
        });
    }

    private static void onDialEnd(final Context app, final Ses x, String how, String why) {
        x.end = x.endNote != null ? x.endNote : Words.dialEnded(how, why);
        long talk = x.activeAt > 0 ? (SystemClock.elapsedRealtime() - x.activeAt) / 1000 : 0;
        RecvLog.add(app, "ended（折り返し・" + how + "・" + why + (talk > 0 ? "・話した " + talk + " 秒" : "") + "）");
        if (!x.histOut) {
            x.histOut = true;
            addHist(app, History.entry(System.currentTimeMillis(), x.dialWho.isEmpty() ? x.who : x.dialWho, x.line, History.OUT, talk));
        }
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (cur == x) {
                    TalkService.stop(app);
                    Notes.cancelMissed(app);
                    release();
                }
                poke();
            }
        });
    }

    /**
     * 画面の［折り返す］（鍵を開けてから・マイクの許しは呼ぶ前に確かめる）。残している時だけ・席が取れた時だけ効く。
     * redial が通った時だけ通話の係を起こす（answer と同じ順＝前面になる前に止めない）。
     */
    static boolean redial(Context c) {
        Ses x = cur;
        if (x == null || x.end != null || !x.cb || x.s.state() != RecvSession.St.LINGER) return false;
        long now = SystemClock.elapsedRealtime();
        x.answeredBefore = x.answered;   // 回線が「少し待って」（no wait）と言ったら元へ戻す
        x.activeBefore = x.activeAt;
        if (!x.s.redial(System.currentTimeMillis())) return false;
        x.redialAt = now;
        x.redialed = true;
        x.answered = true;   // 画面は通話の形（［切る］・スピーカー・消音）
        x.activeAt = 0;
        Notes.cancelMissed(c);
        try {
            TalkService.start(c);
        } catch (RuntimeException e) {
            RecvLog.add(c, "通話の係を起こせない（" + e.getClass().getSimpleName() + "）");
            cutBecause(c, "r_mic_fail_cut");
            return false;
        }
        hold(c, 4 * 3600 * 1000L);
        RecvLog.add(c, "折り返しを押した");
        poke();
        return true;
    }

    /** 画面の［出る］（マイクの許しは呼ぶ前に確かめる）。通話の係を画面から始め、同じ時に answer。鳴っていなければ false。 */
    static boolean answer(Context c) {
        Ses x = cur;
        if (x == null || x.end != null || x.s.state() != RecvSession.St.RINGING) return false;
        x.answerAt = SystemClock.elapsedRealtime();
        // answer が通った時だけマイクの係を起こす（起こしてすぐ止めると、前面になる前に止まって Android がアプリごと落とす）
        boolean ok = x.s.answer(System.currentTimeMillis());
        if (!ok) {
            x.answerAt = 0;
            return false;
        }
        x.answered = true;
        try {
            TalkService.start(c);
        } catch (RuntimeException e) {
            // 係を起こせない（Android が断った等）＝画面の釦の中で落とさず、切って一言
            RecvLog.add(c, "通話の係を起こせない（" + e.getClass().getSimpleName() + "）");
            cutBecause(c, "r_mic_fail_cut");
            return false;
        }
        hold(c, 4 * 3600 * 1000L);   // 素通しは最長 3 時間（中継が切る）
        RecvLog.add(c, "answer（出た）");
        poke();
        return true;
    }

    /** 画面・知らせの［切る］（鳴っている時＝断る・出た後＝切る）。 */
    static boolean cut(Context c) {
        Ses x = cur;
        if (x == null || x.end != null) return false;
        boolean ok = x.s.cut(System.currentTimeMillis());
        if (ok) {
            x.cutHere = true;   // 履歴: 「この端末で断った」と「ほかの端末で断った」を分ける
            RecvLog.add(c, "cut（切った）");
        }
        poke();
        return ok;
    }

    /** 困りごとで切る（マイクを使えない等）。終わりの下の札は字の鍵 key の今の言語の字にする（記録は日本語の字）。 */
    static void cutBecause(Context c, String key) {
        Ses x = cur;
        if (x == null || x.end != null) return;
        x.endNote = Txt.t(key);
        if (x.s.cut(System.currentTimeMillis())) RecvLog.add(c, "cut（" + Txt.ja(key) + "）");
        poke();
    }

    /** 外から止める（受け手の役を切にした時など）。 */
    static void stop(String why) {
        Ses x = cur;
        if (x != null && x.end == null) x.s.stop(why);
    }

    /** 終わりの言葉（画面の下の札）。PC の着信の小窓（pc/ui/ring.js）と同じ流儀。 */
    static String endText(String how, String why) {
        if (how.equals("taken")) return Txt.t(why.equals("phone") ? "r_end_phone" : why.equals("pc") ? "r_end_other" : "r_end_done");
        if (how.equals("lost")) return Txt.t("r_lost");
        if (how.equals("ended")) {
            switch (why) {
                case "missed": return Txt.t("r_end_missed");
                case "answer-failed": return Txt.t("r_end_answer_failed");
                case "gone": return Txt.t("r_lost");
                case "video": return Txt.t("r_end_video");   // 0.5.7: 回線が LINE を切った（回線の電話のカメラが相手へ出ないように）
                case "f7cut": return Txt.t("r_end_f7cut");   // 0.5.14: Telegram はつむぎから切れない
                case "f7video": return Txt.t("r_end_f7video");   // 0.5.16: 出た後にビデオ通話と分かった＝取り次ぎを止めて回線の電話へ戻した（通話は切っていない）
                case "f7ring": return Txt.t("r_end_f7ring");   // 0.5.18: ［応答］を押す前にビデオ通話と分かった＝出ずに取り次ぎを止めた（回線の電話では鳴ったまま）
                default: return Txt.t("r_end_done");
            }
        }
        if (how.equals("stop")) return Txt.t("r_stopped");
        return Txt.t("r_end_done");
    }

    static void listen(Runnable r) {
        if (!UI.contains(r)) UI.add(r);
    }

    static void unlisten(Runnable r) {
        UI.remove(r);
    }

    /** 画面へ「描き直して」（主の糸で）。 */
    static void poke() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (Runnable r : UI) r.run();
            }
        });
    }

    private static synchronized void hold(Context c, long ms) {
        if (lock == null) {
            PowerManager pm = (PowerManager) c.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tsumugi:call");
            lock.setReferenceCounted(false);
        }
        lock.acquire(ms);
    }

    private static synchronized void release() {
        if (lock != null && lock.isHeld()) lock.release();
    }
}
