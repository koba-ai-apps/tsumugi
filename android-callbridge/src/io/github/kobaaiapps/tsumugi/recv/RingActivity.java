package io.github.kobaaiapps.tsumugi.recv;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.widget.TextView;

import io.github.kobaaiapps.tsumugi.R;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.RingTap;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.style.Kit;
import io.github.kobaaiapps.style.Note;
import io.github.kobaaiapps.style.Press;
import io.github.kobaaiapps.style.Tokens;

/**
 * 着信と通話中の画面（鍵がかかっていても点いて出る）。出すのは「誰から」と回線の名前だけ。
 *   鳴っている: 大きな［切る］［出る］。［出る］はマイクの許しを確かめてから、通話の係（TalkService）を始めて answer。
 *   話している: 経過の時間・［スピーカー］［消音］・［切る］。耳に当てたら画面を消す（受話口の時だけ）。
 *   残している間（折り返し待ち）: ［閉じる］［折り返す］。［折り返す］は2回押し（出てから 0.8 秒は数えない・1回目で橙の「もう一度押すと発信」・3 秒内の2回目で発信）。
 *     通知の［折り返す］は1回で発信（画面だけ2回押し）。判断は core/RingTap（CoreTest で見る）。
 *   終わった: 画面内の複数行表示で全文を見せて閉じる（長文は 6 秒・通常は 2.5 秒）。
 * 画面の決まり（和紙・Tokens の UD・押したら縮む・知らせは下の札・待ちの字を出さない・字の出入りで釦を動かさない）。
 */
public final class RingActivity extends Activity {
    static final String EXTRA_ANSWER = "answer", EXTRA_REDIAL = "redial";
    private static final int REQ_MIC = 31, REQ_MIC_REDIAL = 32;

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView appTag, lineText, whoText, timeText, endText;
    private View endSpacer;
    private Button cutBtn, answerBtn, spkBtn, muteBtn;
    private LinearLayout toggles, big;
    private PowerManager.WakeLock prox;
    private boolean closing, troubleShown;
    private int shownSeq, btnVisual = -1;
    /** 閉じるまでの時間と［折り返す］の2回押しの判断（Android に依らない・CoreTest で見る）。 */
    private final RingTap tap = new RingTap(Kit.TWO_PRESS_MS, Kit.TWO_PRESS_MIN_MS);
    private Call.Ses shown;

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
        setContentView(build());
        Call.listen(draw);
        handle(getIntent());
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
        // 折り返し（SIM でかける）になった時・終わりの札を出す時は外す（PC の受け手と同じ・査読 軽微7）
        // 外す時も場所は取っておく（INVISIBLE＝下の名前と釦を動かさない・画面の決まり）
        boolean line = "line".equals(x.s.app());
        appTag.setVisibility(!line ? View.GONE : !x.redialed && x.end == null ? View.VISIBLE : View.INVISIBLE);
        // 出た後は［出る］の場所を空けて［切る］を真ん中へ・［スピーカー］［消音］を出す（出る前も場所は取っておく）
        // 残している間（と、その後に閉じた時）は［閉じる］［折り返す］（［出る］の場所・字が替わるだけで釦は動かない）
        boolean back = live && x.lingered && !x.redialed;
        tap.setBack(back, SystemClock.elapsedRealtime());
        if (!back) h.removeCallbacks(redialReset);
        if (live) {
            closing = false;
            endText.setVisibility(View.GONE);
            endSpacer.setVisibility(View.GONE);
            big.setVisibility(View.VISIBLE);
            boolean twoBig = back || !x.answered;
            answerBtn.setVisibility(twoBig ? View.VISIBLE : View.GONE);
            toggles.setVisibility(twoBig ? View.INVISIBLE : View.VISIBLE);
        } else {
            endText.setText(x.end);
            endText.setVisibility(View.VISIBLE);
            endSpacer.setVisibility(View.VISIBLE);
            toggles.setVisibility(View.GONE);
            big.setVisibility(View.GONE);
        }
        int visual = !back ? 0 : tap.armed(SystemClock.elapsedRealtime()) ? 2 : 1;
        answerBtn.setText(getString(visual == 2 ? R.string.ring_call_back_again : back ? R.string.r_call_back : R.string.r_answer));
        // ［切る］は鳴っている間は断る（英語は Decline）・出た後は切る（Hang up）。日本語はどちらも「切る」
        cutBtn.setText(getString(back ? R.string.r_close : x.answered ? R.string.r_hang_up : R.string.r_decline));
        if (visual != btnVisual) {   // 通常着信（緑）⇔折り返し待機（カード色）⇔2回押し確認（橙＝warn・［切る］の赤とぶつけない）を確実に塗り替える
            btnVisual = visual;
            if (visual == 0) {
                paint(cutBtn, Look.k.bad, io.github.kobaaiapps.style.Tokens.ON_STATUS);   // 状態の帯の字は白（Material の暗い組の onAccent は紺＝読めない）
                paint(answerBtn, Look.k.good, io.github.kobaaiapps.style.Tokens.ON_STATUS);
            } else if (visual == 1) {
                paint(cutBtn, Look.k.card, Look.k.fg);
                paint(answerBtn, Look.k.card, Look.k.fg);
            } else {
                paint(cutBtn, Look.k.card, Look.k.fg);
                int w = Look.k.warn;   // 橙の上の字: 明るい橙（暗い組）は墨・濃い橙（明るい組）は白
                int lum = ((w >> 16 & 255) * 299 + (w >> 8 & 255) * 587 + (w & 255) * 114) / 1000;
                paint(answerBtn, w, lum > 140 ? 0xFF1A1A1E : io.github.kobaaiapps.style.Tokens.ON_STATUS);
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

    /** 押せない釦は消さずに薄く。 */
    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.5f);
    }

    private void drawTime() {
        Call.Ses x = Call.current();
        if (x != null && x.end == null && x.lingered && !x.redialed && x.s.state() == RecvSession.St.LINGER) {
            // 残している間は、時間の場所に「折り返せます（あと N 秒）」（場所は取ってある＝下の釦は動かない）
            String left = Words.redialLeft(x.s.lingerLeft(System.currentTimeMillis()));
            timeText.setText(x.s.toll() ? getString(R.string.r_left_toll, left, Words.toll()) : left);
            timeText.setVisibility(View.VISIBLE);
            return;
        }
        if (x == null || x.activeAt == 0) {
            timeText.setVisibility(View.INVISIBLE);   // 場所は取っておく（話し始めで下の釦が動かない）
            return;
        }
        long s = (SystemClock.elapsedRealtime() - x.activeAt) / 1000;
        if (x.end == null) timeText.setText(String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60));
        timeText.setVisibility(View.VISIBLE);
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
        FrameLayout root = new FrameLayout(this);
        root.setBackground(ground());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(Look.PAD), dp(Look.PAD * 3), dp(Look.PAD), dp(Look.PAD * 2));
        // 上の段: ［LINE］の札（LINE の通話の時だけ・11/25 Q3）＋ 回線の名前。札は公式の絵でなく字の札（緑の地に白い字）
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        appTag = text("LINE", Look.t.sum, io.github.kobaaiapps.style.Tokens.ON_STATUS);
        appTag.setTypeface(Look.bold());
        appTag.setSingleLine(true);
        appTag.setIncludeFontPadding(false);
        appTag.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable tag = new GradientDrawable();
        tag.setColor(Look.k.good);
        tag.setCornerRadius(dp(6));
        appTag.setBackground(tag);
        appTag.setVisibility(View.GONE);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, -2);
        al.rightMargin = dp(8);
        top.addView(appTag, al);
        lineText = text("", Look.t.sum, Look.k.muted);
        lineText.setSingleLine(true);
        lineText.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(lineText, new LinearLayout.LayoutParams(0, -2, 1));
        col.addView(top);
        whoText = text("", Look.t.result * 2, Look.k.fg);
        whoText.setTypeface(Look.bold());
        whoText.setMaxLines(2);
        whoText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-1, -2);
        wl.topMargin = dp(Look.GAP / 2);
        col.addView(whoText, wl);
        timeText = text("0:00", Look.t.head, Look.k.muted);
        timeText.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = dp(Look.GAP);
        col.addView(timeText, tl);
        col.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));

        endText = text("", Look.t.head, Look.k.fg);
        endText.setGravity(Gravity.CENTER);
        endText.setLineSpacing(0, 1.35f);
        endText.setPadding(dp(Look.PAD / 2), dp(Look.GAP), dp(Look.PAD / 2), dp(Look.GAP));
        endText.setVisibility(View.GONE);
        col.addView(endText, new LinearLayout.LayoutParams(-1, -2));
        endSpacer = new View(this);
        endSpacer.setVisibility(View.GONE);
        col.addView(endSpacer, new LinearLayout.LayoutParams(-1, 0, 1));

        toggles = new LinearLayout(this);
        toggles.setOrientation(LinearLayout.HORIZONTAL);
        spkBtn = button(getString(R.string.r_speaker), Look.k.card, Look.k.fg);
        muteBtn = button(getString(R.string.r_mute), Look.k.card, Look.k.fg);
        spkBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Route.setSpeaker(RingActivity.this, !Route.speaker());
                draw();
            }
        });
        muteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TalkService.mute = !TalkService.mute;
                RecvLog.add(RingActivity.this, TalkService.mute ? "消音にした" : "消音を解いた");
                draw();
            }
        });
        toggles.addView(spkBtn, weighted(dp(Look.TOUCH), 0, dp(Look.GAP / 2)));
        toggles.addView(muteBtn, weighted(dp(Look.TOUCH), dp(Look.GAP / 2), 0));
        toggles.setVisibility(View.INVISIBLE);
        col.addView(toggles, new LinearLayout.LayoutParams(-1, -2));

        big = new LinearLayout(this);
        big.setOrientation(LinearLayout.HORIZONTAL);
        big.setGravity(Gravity.CENTER_HORIZONTAL);
        big.setWeightSum(2);   // ［出る］が消えても［切る］は同じ幅のまま真ん中へ
        cutBtn = button(getString(R.string.r_decline), Look.k.bad, io.github.kobaaiapps.style.Tokens.ON_STATUS);
        answerBtn = button(getString(R.string.r_answer), Look.k.good, io.github.kobaaiapps.style.Tokens.ON_STATUS);
        for (Button b : new Button[]{cutBtn, answerBtn}) {
            b.setTextSize(Look.t.button);
            b.setTypeface(Look.bold());
        }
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
        big.addView(cutBtn, weighted(dp(Look.BIG), 0, dp(Look.GAP / 2)));
        big.addView(answerBtn, weighted(dp(Look.BIG), dp(Look.GAP / 2), 0));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = dp(Look.GAP);
        col.addView(big, bl);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        return root;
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
        b.setMinHeight(dp(Look.TOUCH));
        b.setMinimumHeight(dp(Look.TOUCH));
        b.setStateListAnimator(null);
        paint(b, fill, fg);
        Press.on(b);
        return b;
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
