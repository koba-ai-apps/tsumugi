package io.github.kobaaiapps.tsumugi.recv;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.kobaaiapps.tsumugi.R;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.RingTap;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.style.BandLook;
import io.github.kobaaiapps.style.Kit;
import io.github.kobaaiapps.style.Note;
import io.github.kobaaiapps.style.Press;
import io.github.kobaaiapps.style.Sheet;
import io.github.kobaaiapps.style.StatusBand;
import io.github.kobaaiapps.style.Tokens;

/**
 * 着信と通話中の画面（鍵がかかっていても点いて出る）。出すのは「誰から」と回線の名前だけ。
 * 2026-12-18（つむぎの画面刷新・C 案・計画 3.3・7.3）: 上に状態の帯（着信中・通話中 mm:ss・不在着信・つなぎ直し・発信中・通話終了）・中央に回線のピルと相手の名前・
 * 下は上の段＝大きな［出る］（出た後は［スピーカー］［ミュート］・折り返し待ちは［折り返す］）・下の段＝［切る］（折り返し待ちは［閉じる］）。［切る］はいつも下の段＝出た直後に［出る］の場所へ来ない。
 *   鳴っている: ［出る］はマイクの許しを確かめてから、通話の係（TalkService）を始めて answer。
 *   話している: 帯に経過の時間・［スピーカー］［ミュート］・［切る］。耳に当てたら画面を消す（受話口の時だけ）。
 *   残している間（折り返し待ち）: ［閉じる］［折り返す］。［折り返す］は2回押し（出てから 0.8 秒は数えない・1回目で橙の「もう一度押すと発信」・3 秒内の2回目で発信）。
 *     通知の［折り返す］は1回で発信（画面だけ2回押し）。判断は core/RingTap（CoreTest で見る）。
 *   終わった: 画面内の複数行表示で全文を見せて閉じる（長文は 6 秒・通常は 2.5 秒）。釦の場所は空けたまま。
 * 横向きにもできる（AndroidManifest の fullUser と configChanges）: 回しても作り直さず、onConfigurationChanged で部品だけ組み直す＝鳴り止まない・通話が切れない・二重に作られない。
 * 試験用に組んだ版は試し口の ringcheck・ringstatus で形と状態を見られる（UiCheck）。
 * 画面の決まり（和紙・Tokens の UD・押したら縮む・知らせは下の札・待ちの字を出さない・字の出入りで釦を動かさない）。
 */
public final class RingActivity extends Activity {
    static final String EXTRA_ANSWER = "answer", EXTRA_REDIAL = "redial";
    private static final int REQ_MIC = 31, REQ_MIC_REDIAL = 32;

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView appTag, lineText, whoText, timeText, endText;
    private Button cutBtn, answerBtn, spkBtn, muteBtn;
    private LinearLayout toggles, frame;
    private FrameLayout upper;
    /** 状態の帯（2026-12-18・計画 3.3・7.3）。着信中・通話中・不在着信・終わりの 6 つの形を draw() が決める。 */
    private StatusBand band;
    private static RingActivity live;
    private PowerManager.WakeLock prox;
    private boolean closing, troubleShown;
    private int shownSeq, btnVisual = -1;
    /** 閉じるまでの時間と［折り返す］の2回押しの判断（Android に依らない・CoreTest で見る）。 */
    private final RingTap tap = new RingTap(Kit.TWO_PRESS_MS, Kit.TWO_PRESS_MIN_MS);
    private Call.Ses shown;
    /** ［スピーカー］［ミュート］が現れた時刻（elapsedRealtime）。［出る］の2度押しが下の段に当たらないよう、RingTap と同じ時間は無視する。 */
    private long togglesSince;

    private final Runnable draw = new Runnable() {
        @Override
        public void run() {
            draw();
        }
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            drawTime();
            h.postDelayed(this, 500);
        }
    };

    /** 12 以下でアプリの中の言語を選んでいれば、その言語で字を引く（13 以上は Android が合わせる）。 */
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(io.github.kobaaiapps.tsumugi.Lang.wrap(base));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Look.init(this);
        getWindow().setStatusBarColor(Look.k.bg);
        getWindow().setNavigationBarColor(Look.k.bg);
        getWindow().setBackgroundDrawable(ground());   // 横向きの切り欠きの脇（窓の余白）も地の色で（既定の窓の色が筋になって見える）
        Sheet.toCutout(this);   // 横向きの切り欠きまで地を敷く・字と釦は切り欠きの幅だけ避ける（build の中の余白）
        setContentView(build());
        live = this;
        Call.listen(draw);
        handle(getIntent());
    }

    /**
     * 回しても作り直さない（AndroidManifest の configChanges）＝鳴り止まない・通話が切れない・二重に作られない。
     * 向きや大きさが替わったら画面の部品だけ組み直して、折り返し待ち・確認中の色も塗り直す（2026-12-18・計画 7.4）。
     */
    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        btnVisual = -1;
        troubleShown = false;   // 組み直すと一言が消えるので、使えない物があれば draw() が出し直す
        setContentView(build());
        draw();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handle(i);
    }

    @Override
    protected void onStart() {
        super.onStart();
        h.post(tick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        h.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (live == this) live = null;
        Call.unlisten(draw);
        h.removeCallbacksAndMessages(null);
        proximity(false);
    }

    private void handle(Intent i) {
        if (i != null && i.getBooleanExtra(EXTRA_ANSWER, false)) {
            i.removeExtra(EXTRA_ANSWER);
            answer();
        }
        if (i != null && i.getBooleanExtra(EXTRA_REDIAL, false)) {
            i.removeExtra(EXTRA_REDIAL);
            redial();
        }
        draw();
    }

    /**
     * ［折り返す］: 鍵を開けてから（鍵がかかっていれば開けるのを求め、開いたらもう一度）→ マイクの許し → Call.redial。
     * 着信に出るのは鍵のままで出来るが、かけるのは鍵を開けた人だけ（設計メモ（非公開） の 2・7）。
     */
    private void redial() {
        Call.Ses x = Call.current();
        if (x == null || x.end != null || !x.cb || x.s.state() != RecvSession.St.LINGER) {
            draw();
            return;
        }
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardLocked()) {
            km.requestDismissKeyguard(this, new android.app.KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    redial();
                }

                @Override
                public void onDismissCancelled() {
                    draw();
                    note(getString(R.string.r_unlock_to_call_back));
                }
            });
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC_REDIAL);
            return;
        }
        if (!Call.redial(this)) {
            Call.Ses y = Call.current();
            if (y == null || y.endNote == null) note(getString(R.string.r_cannot_call_back));
        }
        draw();
    }

    private void note(String s) {
        Note.show(this, s, Look.k, Look.regular());
    }

    // ---- 押した

    private void answer() {
        Call.Ses x = Call.current();
        if (x == null || x.end != null || x.s.state() != RecvSession.St.RINGING) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (!Call.answer(this)) {
            Call.Ses y = Call.current();
            if (y == null || y.endNote == null) note(getString(R.string.r_not_ringing));   // 困りごとで切った時は、終わりの札がその訳を出す
        }
        draw();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req != REQ_MIC && req != REQ_MIC_REDIAL) return;
        boolean ok = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (req == REQ_MIC) {
            if (ok) answer();
            else note(getString(R.string.r_no_mic_answer));
        } else {
            if (ok) redial();
            else {
                draw();
                note(getString(R.string.r_no_mic_call_back));
            }
        }
    }

    /** 出た直後（［スピーカー］［ミュート］が現れてから GUARD_MS の間）は押しを無視する。 */
    private boolean togglesGuard() {
        return SystemClock.elapsedRealtime() - togglesSince < RingTap.GUARD_MS;
    }

    private void onRedialTap() {
        int r = tap.tap(SystemClock.elapsedRealtime());   // 遷移直後 0.8 秒は IGNORED・早すぎる2回目は EARLY（構えたまま・予約し直さない）
        if (r == RingTap.FIRE) {
            h.removeCallbacks(redialReset);
            redial();
        } else if (r == RingTap.ARMED) {
            h.removeCallbacks(redialReset);
            h.postDelayed(redialReset, Kit.TWO_PRESS_MS + 50L);   // 構えが解ける時に描き直す（構えた時から数える）
            draw();
        }
    }

    // ---- 描く

    private void draw() {
        Call.Ses x = Call.current();
        if (x == null) {
            if (!closing) finish();
            return;
        }
        if (shown != x) {   // 次の着信が来た（前の着信の終わりの札を待たずに入れ替える）
            shown = x;
            closing = false;
            troubleShown = false;
            tap.reset();
            h.removeCallbacks(redialReset);
            shownSeq = x.noteSeq;   // 前に出た一言は出し直さない
            h.removeCallbacks(close);
        }
        RecvSession.St st = x.s.state();
        boolean live = x.end == null;
        boolean ringing = live && st == RecvSession.St.RINGING;
        boolean linger = live && st == RecvSession.St.LINGER && x.cb;   // 出られなかった・［折り返す］（2 分）
        boolean talking = live && (st == RecvSession.St.ANSWERING || st == RecvSession.St.ACTIVE || st == RecvSession.St.HANGING
                || st == RecvSession.St.DIAL || st == RecvSession.St.CALLING || st == RecvSession.St.OUT);
        String dw = x.dialWho.isEmpty() ? x.who : x.dialWho;
        lineText.setText(live && x.s.away() ? Words.away()   // 線が切れて回線からの繋ぎ直しを待っている（0.5.4）
                : x.lingered && !x.redialed ? getString(R.string.r_linger_line, Words.lingerHead(x.lingerWhy, ""), x.line)
                : x.redialed ? (x.activeAt > 0 && "answered".equals(x.dialState) ? getString(R.string.r_talking_on, x.line)
                        : Words.dialingTo(dw))
                : getString(R.string.r_call_to, x.line));
        whoText.setText(Words.whoShow(x.who));
        // 回線の種類のピル（電話・LINE 通話など）は常に場所を取る（折り返し・終わりの札では INVISIBLE＝下の名前と釦を動かさない・計画 7.3）
        io.github.kobaaiapps.tsumugi.core.VoipApps.App app = io.github.kobaaiapps.tsumugi.core.VoipApps.byId(x.s.app());
        appTag.setText(app != null ? getString(R.string.r_kind_app, app.label) : getString(R.string.r_kind_phone));
        appTag.setVisibility(!x.redialed && x.end == null ? View.VISIBLE : View.INVISIBLE);
        // 上の段（大きいボタンの場所）: 鳴っている間は［出る］・出た後は［スピーカー］［ミュート］・残している間は［折り返す］。
        // 下の段は［切る］（残している間は［閉じる］）がいつも同じ場所＝出た直後に［出る］の場所へ［切る］が来ない（二度押しで切れる事故を防ぐ）
        boolean back = live && x.lingered && !x.redialed;
        tap.setBack(back, SystemClock.elapsedRealtime());
        if (!back) h.removeCallbacks(redialReset);
        if (live) {
            closing = false;
            endText.setVisibility(View.GONE);
            boolean twoBig = back || !x.answered;
            upper.setVisibility(View.VISIBLE);
            cutBtn.setVisibility(View.VISIBLE);
            answerBtn.setVisibility(twoBig ? View.VISIBLE : View.GONE);
            if (!twoBig && toggles.getVisibility() != View.VISIBLE) togglesSince = SystemClock.elapsedRealtime();   // 出た直後に現れた＝0.8 秒は押しを受けない
            toggles.setVisibility(twoBig ? View.GONE : View.VISIBLE);
        } else {
            endText.setText(x.end);
            endText.setVisibility(View.VISIBLE);
            upper.setVisibility(View.INVISIBLE);   // 終わりの文の間は空けたまま（場所は取っておく）
            cutBtn.setVisibility(View.INVISIBLE);
        }
        int visual = !back ? 0 : tap.armed(SystemClock.elapsedRealtime()) ? 2 : 1;
        answerBtn.setText(getString(visual == 2 ? R.string.ring_call_back_again : back ? R.string.r_call_back : R.string.r_answer));
        // ［切る］は鳴っている間は断る（英語は Decline）・出た後は切る（Hang up）。日本語はどちらも「切る」
        cutBtn.setText(getString(back ? R.string.r_close : x.answered ? R.string.r_hang_up : R.string.r_decline));
        // ［切る］の形: 0＝鳴っている（失敗の色の枠と字・48）・1＝出た後（失敗の色の塗り・56）・2＝残している間の［閉じる］（枠だけ・48）
        int cutStyle = back ? 2 : x.answered ? 1 : 0;
        int sig = visual + 3 * cutStyle;
        if (sig != btnVisual) {   // 通常着信（緑）⇔折り返し待機（カード色）⇔2回押し確認（橙＝warn・［切る］の赤とぶつけない）を確実に塗り替える
            btnVisual = sig;
            if (visual == 0) {
                paint(answerBtn, Look.k.good, Tokens.ON_STATUS);   // 状態の帯の字は白（Material の暗い組の onAccent は紺＝読めない）
            } else if (visual == 1) {
                paint(answerBtn, Look.k.card, Look.k.fg);
            } else {
                int w = Look.k.warn;   // 橙の上の字: 明るい橙（暗い組）は墨・濃い橙（明るい組）は白
                int lum = ((w >> 16 & 255) * 299 + (w >> 8 & 255) * 587 + (w & 255) * 114) / 1000;
                paint(answerBtn, w, lum > 140 ? 0xFF1A1A1E : Tokens.ON_STATUS);
            }
            if (cutStyle == 1) {
                paint(cutBtn, Look.k.bad, Tokens.ON_STATUS);
            } else if (cutStyle == 0) {
                paintOutline(cutBtn, Look.k.bad, Look.k.badText);
            } else {
                paintOutline(cutBtn, Look.k.controlLine, Look.k.fg);
            }
            LinearLayout.LayoutParams cl = (LinearLayout.LayoutParams) cutBtn.getLayoutParams();
            int want = dp(cutStyle == 1 ? Tokens.Dims.primary : Tokens.Dims.secondary);
            if (cl.height != want) {
                cl.height = want;
                cutBtn.setLayoutParams(cl);
            }
        }
        enable(cutBtn, linger || (live && st != RecvSession.St.REJECTING && st != RecvSession.St.HANGING));
        enable(answerBtn, ringing || linger);
        spkBtn.setActivated(Route.speaker());
        muteBtn.setActivated(TalkService.mute);
        enable(spkBtn, talking);
        enable(muteBtn, talking);
        paintToggle(spkBtn);
        paintToggle(muteBtn);
        drawTime();
        proximity(talking && !Route.speaker());
        if (x.noteSeq != shownSeq) {   // 一言（回線の「少し待ってから」など）
            shownSeq = x.noteSeq;
            if (live && x.noteText != null) note(x.noteText);
        }
        if (live && x.trouble != null && !troubleShown) {   // マイク・音の出口が使えない（通話は続く）
            troubleShown = true;
            note(x.trouble);
        }
        if (!live && !closing) {
            closing = true;
            h.postDelayed(close, RingTap.closeMs(x.end));
        }
    }

    private final Runnable redialReset = new Runnable() {
        @Override
        public void run() {
            draw();
        }
    };

    private final Runnable close = new Runnable() {
        @Override
        public void run() {
            finish();
        }
    };

    /**
     * 試し口（試験用に組んだ版だけ・RecvTestReceiver から・2026-12-18 計画 7.5）: ringcheck＝着信の画面の形の見張り（UiCheck・帯も歩く）／
     * ringstatus＝今の状態の帯（強さ・読み上げの名前）と画面の向き・状態を JSON で。画面が開いていなければ nolive。
     */
    public static String testHook(String cmd) {
        if (!io.github.kobaaiapps.tsumugi.TestBuild.ON) return "bad:not-test-build";
        final RingActivity a = live;
        if (a == null || a.frame == null) return "nolive";
        Call.Ses x = Call.current();
        String st = x == null ? "none" : x.end != null ? "ENDED" : x.s.state().name();
        boolean land = a.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if ("ringstatus".equals(cmd)) {
            CharSequence desc = a.band.getContentDescription();
            return io.github.kobaaiapps.tsumugi.core.Json.write(io.github.kobaaiapps.tsumugi.core.Json.obj("screen", "ring", "orient", land ? "land" : "port", "state", st,
                    "level", a.band.level().name(), "click", a.band.isClickable(), "desc", desc == null ? "" : desc.toString(),
                    "inst", System.identityHashCode(a), "btn", a.btnVisual, "spk", Route.speaker(), "mute", TalkService.mute, "answer", String.valueOf(a.answerBtn.getText()), "cut", String.valueOf(a.cutBtn.getText()),
                    "cutH", Math.round(a.cutBtn.getHeight() / a.getResources().getDisplayMetrics().density)));
        }
        java.util.List<View> layers = new java.util.ArrayList<>();
        layers.add(a.frame);
        java.util.List<String> bad = io.github.kobaaiapps.tsumugi.UiCheck.run(a.frame, layers, new java.util.ArrayList<View>(), new io.github.kobaaiapps.tsumugi.UiCheck.Rules() {
            @Override
            public boolean skip(View v) {
                return false;
            }

            @Override
            public boolean cutOk(View v) {
                return io.github.kobaaiapps.tsumugi.UiCheck.isInside(v, a.band);   // 帯の一言は末尾を省略して出す決まり
            }
        });
        StringBuilder b = new StringBuilder("{\"screen\":\"ring\",\"orient\":\"" + (land ? "land" : "port") + "\",\"state\":\"" + st + "\",\"n\":" + bad.size() + ",\"bad\":[");
        for (int i = 0; i < bad.size(); i++) b.append(i > 0 ? "," : "").append(io.github.kobaaiapps.tsumugi.core.Json.write(io.github.kobaaiapps.tsumugi.core.Json.obj("v", bad.get(i))));
        return b.append("]}").toString();
    }

    /** 押せない釦は消さずに薄く。 */
    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.5f);
    }

    private void drawTime() {
        Call.Ses x = Call.current();
        // 経過の時間と「折り返せます（あと N 秒）」は状態の帯へ移った。中央の場所には通話料の注意だけ（場所は取ってある＝下の釦は動かない）
        boolean lingerNow = x != null && x.end == null && x.lingered && !x.redialed && x.s.state() == RecvSession.St.LINGER;
        if (lingerNow && x.s.toll()) {
            timeText.setText(Words.toll());
            timeText.setVisibility(View.VISIBLE);
        } else {
            timeText.setVisibility(View.INVISIBLE);
        }
        drawBand(x);
    }

    private String bandKey = "", bandStateKey = "";

    /**
     * 状態の帯（計画 7.3 の表）: 鳴っている＝RING「着信中」＋「<親機>から」／通話中＝TALK「通話中 01:24」＋「<親機>」／つなぎ直し中＝WARN／
     * 発信中＝TALK「発信中」＋相手／折り返し待ち＝WARN「不在着信」＋「あと N 秒」／終わりの文＝MUTED「通話終了」。着信の帯は押せない。
     */
    private void drawBand(Call.Ses x) {
        if (band == null || x == null) return;
        RecvSession.St st = x.s.state();
        boolean live = x.end == null;
        BandLook.Level lv;
        String pill, msg = "";
        String speakPill = null, speakMsg = null;   // 読み上げの名前（秒だけが変わる字は入れない＝毎秒読み上げさせない）
        if (!live) {
            lv = BandLook.Level.MUTED;
            pill = getString(R.string.r_band_ended);
        } else if (x.lingered && !x.redialed) {
            lv = BandLook.Level.WARN;
            pill = getString(R.string.r_band_missed);
            msg = Words.redialLeft(x.s.lingerLeft(System.currentTimeMillis()));
            speakMsg = "";   // 「あと N 秒」は読み上げに入れない
        } else if (x.s.away()) {
            lv = BandLook.Level.WARN;
            pill = getString(R.string.r_band_rejoin);
            msg = x.line;
        } else if (st == RecvSession.St.RINGING) {
            lv = BandLook.Level.RING;
            pill = getString(R.string.r_band_ringing);
            msg = getString(R.string.r_band_from, x.line);
        } else if (st == RecvSession.St.DIAL || st == RecvSession.St.CALLING || st == RecvSession.St.OUT) {
            lv = BandLook.Level.TALK;
            pill = getString(R.string.r_band_dialing);
            msg = Words.whoShow(x.dialWho.isEmpty() ? x.who : x.dialWho);
        } else {
            lv = BandLook.Level.TALK;
            long s = x.activeAt == 0 ? -1 : (SystemClock.elapsedRealtime() - x.activeAt) / 1000;
            pill = s < 0 ? getString(R.string.r_band_talking)
                    : getString(R.string.r_band_talking_time, String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60));
            msg = x.line;
            speakPill = getString(R.string.r_band_talking);   // 経過の時間は読み上げに入れない
        }
        String stateKey = lv + "|" + (speakPill == null ? pill : speakPill) + "|" + (speakMsg == null ? msg : speakMsg);
        String key = stateKey + "||" + pill + "|" + msg;
        if (key.equals(bandKey)) return;
        boolean quiet = stateKey.equals(bandStateKey);   // 状態は同じで見える字（秒）だけ替わった
        bandKey = key;
        bandStateKey = stateKey;
        if (quiet) band.setQuiet(pill, msg);
        else band.set(lv, pill, msg, null, speakPill, speakMsg);
    }

    /** 耳に当てたら画面を消す（受話口で話している間だけ）。 */
    private void proximity(boolean on) {
        if (on && prox == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || !pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return;
            prox = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "Tsumugi:ear");
            prox.setReferenceCounted(false);
            prox.acquire(4 * 3600 * 1000L);
        } else if (!on && prox != null) {
            if (prox.isHeld()) prox.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY);
            prox = null;
        }
    }

    // ---- 組む

    private View build() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        bandKey = "";
        bandStateKey = "";
        frame = new LinearLayout(this);
        frame.setOrientation(LinearLayout.VERTICAL);
        frame.setBackground(ground());
        // 切り欠きの余白（横向きでカメラの穴が左右に来る時・MainActivity の Sheet.toCutout と同じ考え）
        frame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets ins) {
                android.graphics.Insets cut = ins.getInsets(android.view.WindowInsets.Type.displayCutout());
                if (v.getPaddingLeft() != cut.left || v.getPaddingRight() != cut.right) v.setPadding(cut.left, 0, cut.right, 0);
                return v.onApplyWindowInsets(ins);
            }
        });
        band = new StatusBand(this, Look.k, Look.t);
        band.setSpeakPrefix(getString(R.string.r_band_speak) + " ");
        frame.addView(band, new LinearLayout.LayoutParams(-1, -2));

        // 中央: 回線の種類のピル・相手の名前（今の大きさのまま）・「<親機>にかかってきた電話」・通話料の注意・終わりの文
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(Look.PAD), dp(Look.GAP), dp(Look.PAD), dp(Look.GAP));
        appTag = text("", Look.t.small, Look.k.fg);
        appTag.setTypeface(Look.bold());
        appTag.setSingleLine(true);
        appTag.setIncludeFontPadding(false);
        appTag.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable tag = new GradientDrawable();
        tag.setColor(Look.k.pad);
        tag.setStroke(Math.max(1, dp(1)), Look.k.controlLine);
        tag.setCornerRadius(dp(999));
        appTag.setBackground(tag);
        appTag.setVisibility(View.INVISIBLE);
        center.addView(appTag, new LinearLayout.LayoutParams(-2, -2));
        whoText = text("", Look.t.result * 2, Look.k.fg);
        whoText.setTypeface(Look.bold());
        whoText.setGravity(Gravity.CENTER);
        whoText.setMaxLines(2);
        whoText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
        wl.topMargin = dp(Look.GAP / 2);
        center.addView(whoText, wl);
        lineText = text("", Look.t.sum, Look.k.muted);
        lineText.setGravity(Gravity.CENTER);
        lineText.setMaxLines(3);
        lineText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = dp(Look.GAP / 2);
        center.addView(lineText, ll);
        timeText = text("", Look.t.sum, Look.k.muted);
        timeText.setGravity(Gravity.CENTER);
        timeText.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = dp(Look.GAP / 2);
        center.addView(timeText, tl);
        endText = text("", Look.t.head, Look.k.fg);
        endText.setGravity(Gravity.CENTER);
        endText.setLineSpacing(0, 1.35f);
        endText.setPadding(dp(Look.PAD / 2), dp(Look.GAP), dp(Look.PAD / 2), dp(Look.GAP));
        endText.setVisibility(View.GONE);
        center.addView(endText, new LinearLayout.LayoutParams(-1, -2));
        ScrollView sv = new ScrollView(this);   // 字が「大きめ」でも中央だけが送れる（釦は動かない）
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(center, new FrameLayout.LayoutParams(-1, -2));

        // 釦の組: 上の段＝［出る］（64・全幅）か［スピーカー］［ミュート］（48）・下の段＝［切る］（48・出た後は 56）。間は 16dp 以上
        spkBtn = button(getString(R.string.r_speaker), Look.k.card, Look.k.fg);
        muteBtn = button(getString(R.string.r_mute), Look.k.card, Look.k.fg);
        spkBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (togglesGuard()) return;
                Route.setSpeaker(RingActivity.this, !Route.speaker());
                draw();
            }
        });
        muteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (togglesGuard()) return;
                TalkService.mute = !TalkService.mute;
                RecvLog.add(RingActivity.this, TalkService.mute ? "消音にした" : "消音を解いた");
                draw();
            }
        });
        toggles = new LinearLayout(this);
        toggles.setOrientation(LinearLayout.HORIZONTAL);
        toggles.setGravity(Gravity.CENTER_VERTICAL);
        toggles.addView(spkBtn, weighted(dp(Tokens.Dims.secondary), 0, dp(Look.GAP / 2)));
        toggles.addView(muteBtn, weighted(dp(Tokens.Dims.secondary), dp(Look.GAP / 2), 0));
        toggles.setVisibility(View.GONE);
        answerBtn = button(getString(R.string.r_answer), Look.k.good, Tokens.ON_STATUS);
        cutBtn = button(getString(R.string.r_decline), Look.k.bad, Tokens.ON_STATUS);
        answerBtn.setTextSize(Look.t.button);
        answerBtn.setTypeface(Look.bold());
        cutBtn.setTextSize(Look.t.button - 2);
        cutBtn.setTypeface(Look.bold());
        cutBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Call.Ses x = Call.current();
                if (x != null && x.lingered && !x.redialed) {   // 残している間の［閉じる］＝この画面だけ閉じる（知らせからまた開ける）
                    finish();
                    return;
                }
                Call.cut(RingActivity.this);
                draw();
            }
        });
        answerBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Call.Ses x = Call.current();
                if (x != null && x.lingered && !x.redialed) onRedialTap();
                else answer();
            }
        });
        upper = new FrameLayout(this);
        upper.setMinimumHeight(dp(Tokens.Dims.primaryTall));
        upper.addView(answerBtn, new FrameLayout.LayoutParams(-1, dp(Tokens.Dims.primaryTall)));
        FrameLayout.LayoutParams tgl = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL);
        upper.addView(toggles, tgl);
        LinearLayout slots = new LinearLayout(this);
        slots.setOrientation(LinearLayout.VERTICAL);
        slots.setGravity(Gravity.CENTER_VERTICAL);
        slots.addView(upper, new LinearLayout.LayoutParams(-1, dp(Tokens.Dims.primaryTall)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, dp(Tokens.Dims.secondary));
        cl.topMargin = dp(Tokens.Dims.gapBig);
        slots.addView(cutBtn, cl);

        if (land) {
            // 横向き: 左に中央の字・右に縦積みの釦
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(sv, new LinearLayout.LayoutParams(0, -1, 1));
            slots.setPadding(dp(Look.PAD), dp(Look.GAP), dp(Look.PAD), dp(Look.GAP));
            row.addView(slots, new LinearLayout.LayoutParams(0, -1, 1));
            frame.addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            frame.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
            slots.setPadding(dp(Look.PAD), dp(Look.GAP), dp(Look.PAD), dp(Look.PAD));
            frame.addView(slots, new LinearLayout.LayoutParams(-1, -2));
        }
        return frame;
    }

    private LinearLayout.LayoutParams weighted(int height, int left, int right) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, height, 1);
        l.leftMargin = left;
        l.rightMargin = right;
        return l;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (Look.regular() != null) t.setTypeface(Look.regular());
        return t;
    }

    private Button button(String s, int fill, int fg) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(Look.t.name);
        b.setTextColor(fg);
        if (Look.regular() != null) b.setTypeface(Look.regular());
        b.setMinHeight(dp(Tokens.Dims.secondary));
        b.setMinimumHeight(dp(Tokens.Dims.secondary));
        b.setStateListAnimator(null);
        paint(b, fill, fg);
        Press.on(b);
        return b;
    }

    /** 枠だけの釦（地はカードの色・枠と字は指定）。鳴っている間の［切る］（失敗の色）と残している間の［閉じる］（ふつうの枠）。 */
    private void paintOutline(Button b, int stroke, int fg) {
        b.setBackground(Press.bg(Look.k.card, stroke, Look.k.pressed, stroke, dp(Look.RADIUS), dp(Look.STROKE)));
        b.setTextColor(fg);
    }

    private void paint(Button b, int fill, int fg) {
        boolean plain = fill == Look.k.card;
        b.setBackground(Press.bg(fill, plain ? Look.k.controlLine : fill, plain ? Look.k.pressed : fill, plain ? Look.k.accent : Look.k.fg,
                dp(Look.RADIUS), dp(Look.STROKE)));
        b.setTextColor(fg);
    }

    /**
     * 切り替えの釦（スピーカー・消音）: 切＝地のまま枠だけ（字は墨＝fg）・入＝墨で塗って地の色の字。
     * 朱・赤は使わない（［切る］の臙脂と紛れない・11/22 の写しの見直し）。
     */
    private void paintToggle(Button b) {
        Tokens.Colors k = Look.k;
        if (b.isActivated()) {
            b.setBackground(Press.bg(k.fg, k.fg, k.muted, k.fg, dp(Look.RADIUS), dp(Look.STROKE)));
            b.setTextColor(k.bg);
        } else {
            b.setBackground(Press.bg(0, k.controlLine, k.pressed, k.fg, dp(Look.RADIUS), dp(Look.STROKE)));
            b.setTextColor(k.fg);
        }
    }

    private Drawable ground() {
        if (!Look.washi) return new ColorDrawable(Look.k.bg);   // 2026-11-28: 地の和紙の絵は見た目が和紙で明るい時だけ（Material は地の色）
        BitmapDrawable d = (BitmapDrawable) getResources().getDrawable(R.drawable.washi, null);
        d.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
