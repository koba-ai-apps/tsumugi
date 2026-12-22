package io.github.kobaaiapps.tsumugi;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.ContactsContract;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.AutoStart;
import io.github.kobaaiapps.tsumugi.core.History;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Layouts;
import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.Link;
import io.github.kobaaiapps.tsumugi.core.PairCode;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.Words;
import io.github.kobaaiapps.tsumugi.recv.Recv;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;
import io.github.kobaaiapps.style.BandLook;
import io.github.kobaaiapps.style.Kit;
import io.github.kobaaiapps.style.Note;
import io.github.kobaaiapps.style.Press;
import io.github.kobaaiapps.style.SettingsKit;
import io.github.kobaaiapps.style.Sheet;
import io.github.kobaaiapps.style.StatusBand;
import io.github.kobaaiapps.style.Tokens;
import io.github.kobaaiapps.update.Feedback;
import io.github.kobaaiapps.update.Update;
import io.github.kobaaiapps.update.Updater;
import rikka.shizuku.Shizuku;

import static io.github.kobaaiapps.tsumugi.Style.*;

/**
 * 「電話つなぎ」: 回線の電話にかかってきた電話を、繋いだ PC で鳴らして出て話す（2026-11-21）。
 * この画面は 繋ぐ PC の一覧（開いている間だけ届くかを見る）・最近の通話・⚙（PC を外す・試し・直してほしい・このアプリ）と、QR で PC を足す頁。
 * 着信の時の仕事はここではしない（RingReceiver が shell の係を起こし、係が全部する）＝このアプリは裏で動かない。
 * 0.3 から役が2つ: 回線の役（上の札・Android 14 以上で Shizuku が入っている電話だけ出す）と、受け手の役「この端末で取る」（下の札・どの電話でも・
 * 中身は recv/＝入にした時だけ待ち受けの係が裏で動く）。回線の役の「繋ぐ先」には PC（直接）と受け手の電話（中継ごし）が並ぶ。
 * 画面の決まり（和紙・明暗・⚙ は同じ画面の右から・押した反応・Toast を使わない・消す釦は2回押し）。部品は android-common。
 * 2026-11-28（設計メモ（非公開））: 普段の画面は部品（Parts.make）＋並べ方の表（res/raw/layouts.json・core/Layouts）で組む（組み立ては Home）。
 * 見た目は Looks（Material・和紙・暗い）・字は res/values（英語）と res/values-ja（日本語）・言語は Lang。初めての支度の頁（案 10）。
 */
public class MainActivity extends Activity {
    static final String KEY_SET_OPEN = "set_open", KEY_FB_TEXT = "fb_text", KEY_OPEN_PC = "set_pc_open", KEY_OPEN_TRY = "set_try_open",
            KEY_OPEN_FB = "set_fb_open", KEY_OPEN_APP = "set_app_open", KEY_UP_AUTO = "up_auto", KEY_SETUP = "setup_done",
            KEY_OPEN_RECV = "set_recv_open", KEY_OPEN_HOSTS = "set_hosts_open";
    static final int REQ_CAMERA = 11, REQ_PHONE = 12, REQ_SHIZUKU = 13, REQ_RECV = 14, REQ_RECV_FIX = 15;
    static final long PROBE_MS = 30_000L;
    /** 届くかの様子（reach の値）。 */
    static final String R_OK = "ok", R_NO = "no", R_FAR = "far";
    /** 0.5.9: 直の受け手に直では届かないが、中継に待っている（着信は中継へ逃げて鳴る）。 */
    static final String R_VIA_RELAY = "relay";
    /** 0.5.9: 直の受け手へ前に届いた住所（届くかは1本ずつ・そこから試す・査読 K1）。 */
    private final Map<String, String> reachHost = new java.util.concurrent.ConcurrentHashMap<>();

    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout root, settings, qrPage, pairPage;
    private LinearLayout setBody, pcBox, callBox, setPcBox, setupCard;
    private int setBottom;
    // 2026-12-18（つむぎの画面刷新・計画 3.1）: 全画面の上の状態の帯。outer＝縦に 帯＋中身（root）。帯は並びの外の固定の枠＝設定などの全面ページが開いても残る
    private LinearLayout outer;
    private StatusBand band;
    private String bandKey = "";
    // 操作バー（recv_switch の見た目・計画 7.1）: この端末で受信［スイッチ］［発信］
    private TextView barSub;
    private Button barDial;
    private View barBox;
    // 2026-11-28: 部品＋並べ方の表（Home が組む）
    private Home home;
    private Layouts.Table table;
    private Layouts.Layout layout;
    private TextView linkState;
    private LinearLayout linksBox;
    private Button fab;
    private View dialContent, dockView;
    private FrameLayout setupPage;
    static final String KEY_SETUP_SEEN = "setup_seen", KEY_SETUP_ROLE = "setup_role", KEY_OPEN_LOOK = "set_look_open";
    private TextView state, setupText, diagText, qrNote;
    private Button setupBtn;
    private TextureView qrView;
    private QrCam qrCam;
    private boolean pairing, setupRunning, started;
    private final Map<String, String> reach = new HashMap<>();   // 証明書の指紋 → 届くか（R_OK・R_NO・R_FAR。まだ見ていなければ無い）
    private static MainActivity live;
    /** 回線の役の札を出すか（Android 14 以上で Shizuku が入っている・か繋ぐ先がもうある）。 */
    private boolean lineRole;

    // 受け手の役「この端末で取る」（recv/Recv）
    private SettingsKit.SwitchView recvToggle;
    private Button pairAgain;
    private TextView pairLeft;
    private LinearLayout histCard, histBox;   // 受け手の履歴
    private TextView autoWarn, diagAuto;   // 自動起動が切れている時の赤い1行（上の様子の下・⚙ の点検の下）
    private LinearLayout setRecvReady, setRecvLines;
    private SettingsKit.SwitchView setRecvToggle;
    private EditText setRecvName, setRecvHosts;
    private ImageView pairImg;
    private long pairUntil;
    private int pairCount;
    private String fixWant;   // 「用意」で許しを求めた物（断られたら設定の画面を開く）

    // 受け手からかける（0.4b・かける頁＝同じ画面の全面の頁・右から）
    static final int REQ_CONTACTS = 16, REQ_DIAL_MIC = 17, REQ_PICK_CONTACT = 18;
    private FrameLayout dialPage;
    private LinearLayout dialBody, dialFound, dialHist, dialCheck;
    private EditText dialNum, dialFind;
    private TextView dialReach, dialLineText, chkWho, chkNum, chkNote, chkLine;
    private TextView dialRow;
    private Button chkGo;
    private Line dialLine;
    private String chkCall, chkNumber, chkName;
    /** 共有・選んだ文字から開いた時に、許しの後で開き直す物。 */
    private String[] dialWant;

    // ⚙ のまとまり（5 つ以上＝一覧→頁・4 つ以下＝セクション見出し＋開いたカード・画面の決まり 7本柱）
    private boolean pageMode;
    private final List<Grp> groups = new ArrayList<>();
    private Grp recvGrp, pcGrp, tryGrp, fbGrp, appGrp, nameGrp, readyGrp;
    static final String KEY_OPEN_NAME = "set_name_open", KEY_OPEN_READY = "set_ready_open";
    private Grp openGrp;

    /**
     * 0.5.11: 新しい版の確かめ・直してほしいの配り口があるか（組む時の既定 core/Defaults.UPDATE_HOSTS＝私たちの組み方は中継サーバー・公開の組み方は無し）。
     * 無ければ更新の係は切（起動時に聞きに行かない・⚙ に「直してほしい」と確かめの釦を出さない＝よその網の住所へ聞きに行かない）。
     */
    private static final boolean UPDATES = io.github.kobaaiapps.tsumugi.core.Defaults.UPDATE_HOSTS.length > 0;

    // 直してほしい
    private EditText fbEdit;
    private Button fbSend;
    private TextView fbNote;
    private static boolean fbSending, fbOk, fbClear;
    private static String fbResult;
    private boolean imeShown;

    // 新しい版（android-common/update）
    private TextView updateBand, updateNote;
    private Button updateCheck;
    private static Update.Info upInfo;
    private boolean upChecking, upRunning;
    private String upMsg, upErr;

    /** 通話が済んだ知らせが届いた（DoneReceiver）＝開いていれば描き直す。 */
    static void poke() {
        final MainActivity a = live;
        if (a != null) a.h.post(new Runnable() {
            public void run() {
                a.drawCalls();
            }
        });
    }

    /** 0.5.9: 係が受け手の繋ぎ方の替わりを伝えた（DoneReceiver）＝繋ぐ先の一覧と ⚙ を描き直す。 */
    static void pokePcs() {
        final MainActivity a = live;
        if (a != null) a.h.post(new Runnable() {
            public void run() {
                a.drawPcs();
                a.drawSetPcs();
            }
        });
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        Style.init(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        lineRole = lineRole();
        // 2026-11-28: 普段の画面は並べ方の表の今の並び（壊れた並びは使わず 1 つ目・表が読めなければ SAFE）
        table = Layouts.parse(readLayouts());
        for (String why : table.bad) android.util.Log.w("Tsumugi", "並べ方の表: " + why);
        layout = table.get(Looks.layout(this));
        dialPage = buildDialPage();   // かける頁の中身（nav の並びでは「かける」の中身に付け替える）
        home = new Home(this, layout, parts);
        root = new FrameLayout(this);
        root.setBackground(ground());
        root.addView(home.root, new FrameLayout.LayoutParams(-1, -1));
        settings = buildSettings();
        settings.setVisibility(View.GONE);
        root.addView(settings, new FrameLayout.LayoutParams(-1, -1));
        qrPage = buildQrPage();
        qrPage.setVisibility(View.GONE);
        root.addView(qrPage, new FrameLayout.LayoutParams(-1, -1));
        pairPage = buildPairPage();
        pairPage.setVisibility(View.GONE);
        root.addView(pairPage, new FrameLayout.LayoutParams(-1, -1));
        dialPage.setVisibility(View.GONE);
        root.addView(dialPage, new FrameLayout.LayoutParams(-1, -1));
        setupPage = buildSetupPage();
        setupPage.setVisibility(View.GONE);
        root.addView(setupPage, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        dl.bottomMargin = home.bottomHeight();   // 新しい版の帯は下の帯（操作バーと nav）の上
        dockView = buildDock();
        root.addView(dockView, dl);
        Sheet.toCutout(this);   // 和紙は切り欠きまで・字と釦は切り欠きの幅だけ避ける
        // 状態の帯（計画 3.1・7.2）: root の上の縦の枠。キーボードで画面が縮んでも帯は残る（縮むのは root だけ）。帯にも root と同じ切り欠きの余白
        band = new StatusBand(this, Style.colors(), Looks.type());
        band.setSpeakPrefix(s(R.string.m_band_speak) + " ");
        outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG);
        outer.addView(band, new LinearLayout.LayoutParams(-1, -2));
        outer.addView(root, new LinearLayout.LayoutParams(-1, 0, 1));
        outer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                android.graphics.Insets cut = ins.getInsets(WindowInsets.Type.displayCutout());
                if (root.getPaddingLeft() != cut.left || root.getPaddingRight() != cut.right) root.setPadding(cut.left, 0, cut.right, 0);
                band.setInsets(cut.left, cut.right);
                return v.onApplyWindowInsets(ins);
            }
        });
        home.setBottomListener(new Runnable() {
            public void run() {
                placeDock(false);   // 操作バーの高さが替わったら、新しい版の帯の置き場も合わせる
            }
        });
        setContentView(outer);
        drawBand();
        // 0.4b: 選んだ文字・共有の「つむぎでかける」から開かれた時は、かける頁の確かめの欄を開く（画面が出来てから）
        if (b == null) {
            final Intent first = getIntent();
            h.post(new Runnable() {
                public void run() {
                    dialFromIntent(first);
                }
            });
        }
        root.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            public void onGlobalLayout() {
                WindowInsets wi = root.getRootWindowInsets();
                boolean ime = wi != null && wi.isVisible(WindowInsets.Type.ime());
                if (ime != imeShown) {
                    imeShown = ime;
                    drawUpdate();
                }
            }
        });
        WindowInsetsController wic = getWindow().getInsetsController();
        int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (wic != null) wic.setSystemBarsAppearance(LIGHT ? lightBars : 0, lightBars);
        drawUpdate();
        if (b != null) {
            String fb = b.getString(KEY_FB_TEXT);
            if (fb != null && fbEdit != null) fbEdit.setText(fb);
            if (b.getBoolean(KEY_SET_OPEN)) {
                prepSettings();
                showSettings(true, false);
                // 見た目・並び・言語を替えて作り直した時は「見た目」の所へ戻す
                if (b.getBoolean(KEY_OPEN_LOOK) && lookGrp != null) {
                    if (pageMode) openGroupPage(lookGrp, false);
                    else lookGrp.open(true);
                }
            }
            if (b.getBoolean("setup_open")) showSetup(true, false);
            String t = b.getString("tab", Layouts.T_HISTORY);
            if (home.hasTabs() && (!Layouts.T_DIAL.equals(t) || !dialLines().isEmpty())) home.showTab(t);
        }
        live = this;
        drawFix();
        // 初めての支度（案 10）: まだ何も始めていない電話だけ・最初の描画の前に開いた形で出す（後から被さらない）
        if (b == null && setupFirstTime()) showSetup(true, false);
        Shizuku.addBinderReceivedListenerSticky(onShizuku);
        Shizuku.addBinderDeadListener(onShizukuDead);
        Shizuku.addRequestPermissionResultListener(onGrant);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Shizuku.removeBinderReceivedListener(onShizuku);
        Shizuku.removeBinderDeadListener(onShizukuDead);
        Shizuku.removeRequestPermissionResultListener(onGrant);
        if (live == this) live = null;
    }

    private final Shizuku.OnBinderReceivedListener onShizuku = new Shizuku.OnBinderReceivedListener() {
        public void onBinderReceived() {
            h.post(new Runnable() {
                public void run() {
                    drawState();
                    maybeSetup();
                    drawSetup();   // 監査 1 巡目: 支度の頁の「ワイヤレスデバッグでつなぐ」を遅れて届いたつなぎで済みに
                }
            });
        }
    };
    private final Shizuku.OnBinderDeadListener onShizukuDead = new Shizuku.OnBinderDeadListener() {
        public void onBinderDead() {
            Shell.forget();
            h.post(new Runnable() {
                public void run() {
                    drawState();
                    drawSetup();
                }
            });
        }
    };
    private final Shizuku.OnRequestPermissionResultListener onGrant = new Shizuku.OnRequestPermissionResultListener() {
        public void onRequestPermissionResult(int req, int res) {
            h.post(new Runnable() {
                public void run() {
                    drawState();
                    maybeSetup();
                    drawSetup();
                }
            });
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        if (lineRole != lineRole()) {   // Shizuku を入れた・外した＝札の並びが替わる
            recreate();
            return;
        }
        started = true;
        Updater.setScreen(upScreen);
        if (UPDATES && io.github.kobaaiapps.style.CheckClock.due(this, prefs().getBoolean(KEY_UP_AUTO, true))) checkUpdate(false);
        else drawUpdate();
        drawState();
        drawPcs();
        drawCalls();
        maybeSetup();
        // 自動起動が切れていると覚えている間と、前の点検が今の版より前の時は読み直す（設定の頁で入にして戻った時に赤を消す・
        // 版を上げた時に Xiaomi の OS が切ると MY_PACKAGE_REPLACED も届かないことがある＝開いた時に拾う）
        if (lineRole && Shell.granted() && (autostartOff() || prefs().getLong(UpdatedReceiver.KEY_DIAG_VER, 0) != UpdatedReceiver.installedAt(this))) {
            runShell(false, false);
        }
        Recv.listen(onRecv);
        Recv.ensure(this);   // 入なのに待ち受けの係が居なければ起こす（殺された後に裏から起こせなかった時の戻り道）
        if (lineRole) LineWait.ensure(this, "アプリを開いた");   // 記録  0.4b: 発信を許した受け手があれば、受け手からの発信を待つ
        // 0.5.8: 回線の電話で話した通話もつむぎが録る（入の時・切が係へ届いていない時。係が落ちていたら起こし直す）
        if (lineRole && Shell.granted()) RecMode.ensure(this, false, 1, 0, null);
        drawRecv();
        if (lineRole) h.post(probe);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 電池の例外などの窓（画面の上に重なる窓）から戻った時も「用意」を読み直す
        drawRecv();
        drawSetRecv();
        Recv.renote(this);   // 知らせの許しの窓・設定の画面から戻った時、待ち受けの知らせを出し直す（13 から）
        drawSetup();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        Updater.setScreen(null);
        h.removeCallbacks(probe);
        Recv.unlisten(onRecv);
        closeQr(false);
        closePair(false);
    }

    @Override
    public void onBackPressed() {
        // 2026-11-28（監査 1 巡目）: 一番上に見えている頁から閉じる（root の子を上から見る＝front() で前へ出した順と同じ・画面の決まり）
        View top = topPage();
        if (top != null) {
            if (top == qrPage) closeQr(true);
            else if (top == pairPage) closePair(true);
            else if (top == dialPage) {
                if (dialCheck.getVisibility() == View.VISIBLE) hideCheck();
                else closeDial(true);
            } else if (top == setupPage) showSetup(false, true);
            else if (top == settings) {
                if (openGrp != null && Sheet.isOpen(openGrp.page)) closeGroupPage(true);
                else showSettings(false);
            }
            return;
        }
        // 下の帯の並び: 確かめの欄 → かける → 履歴 → 閉じる（PLAN の 1 の「かける入口の決まり」）
        if (home != null && home.hasTabs() && !Layouts.T_HISTORY.equals(home.tab())) {
            if (Layouts.T_DIAL.equals(home.tab()) && dialCheck.getVisibility() == View.VISIBLE) hideCheck();
            else home.showTab(Layouts.T_HISTORY);
            return;
        }
        super.onBackPressed();
    }

    /** 回線の役を出す電話か: Android 14 以上（通話の音の部品）で、Shizuku が入っているか、繋ぐ先がもうある（Shizuku が止まった・消えた回線の電話で「動いていません」を出す）。 */
    private boolean lineRole() {
        if (Build.VERSION.SDK_INT < 34) return false;
        if (!Store.pcs(this).isEmpty()) return true;
        try {
            getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(KEY_SET_OPEN, settings != null && Sheet.isOpen(settings));
        out.putBoolean(KEY_OPEN_LOOK, lookGrp != null && (pageMode ? openGrp == lookGrp : lookGrp.open));
        out.putBoolean("setup_open", setupPage != null && Sheet.isOpen(setupPage));
        if (home != null) out.putString("tab", home.tab());
        if (fbEdit != null) out.putString(KEY_FB_TEXT, fbEdit.getText().toString());
    }

    /** 12 以下でアプリの中の言語を選んでいれば、その言語の字で画面を作る（13 以上は Android がアプリの言語を合わせる）。 */
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    /** 並べ方の表（res/raw/layouts.json）。読めなければ空＝SAFE の並び。 */
    private String readLayouts() {
        try (java.io.InputStream in = getResources().openRawResource(R.raw.layouts)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0 && o.size() < 65536) o.write(buf, 0, k);
            return o.toString("UTF-8");
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private SharedPreferences prefs() {
        return Store.prefs(this);
    }

    private void note(String s) {
        Note.show(this, s, Style.colors(), Style.regular());
    }

    /** 画面の字（2026-11-28: res/values（英語）・res/values-ja（日本語）。この画面は attachBaseContext で選んだ言語に包んである）。 */
    private String s(int id) {
        return getString(id);
    }

    /** 差し込みのある画面の字（%1$s の形）。 */
    private String s(int id, Object... args) {
        return getString(id, args);
    }

    // ---- 用意の様子と初めの用意

    private boolean has(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    /** 上の2行の様子と、初めの用意の札（回線の役だけ）。 */
    private void drawState() {
        if (!lineRole) return;
        boolean run = Shell.running(), grant = Shell.granted(), phone = has(Manifest.permission.READ_PHONE_STATE);
        int step = Words.setupStep(run, grant, phone);
        // 2026-12-18: 状態の 2 行は帯へ移った（drawBand）。初めの用意の札と自動起動の赤い行だけここ（line_state の中・無ければ null 除け）
        if (setupCard != null) setupCard.setVisibility(step == Words.READY ? View.GONE : View.VISIBLE);
        if (setupText != null) setupText.setText(Words.setupHelp(step));
        if (setupBtn != null) {
            setupBtn.setText(Words.setupButton(step));
            enable(setupBtn, !setupRunning);
        }
        drawAuto();
        drawBand();
    }

    // ---- 状態の帯（2026-12-18・計画 3.1・7.2）

    /** 帯の中身（強さ・ピル・一言・押した時の行き先）。 */
    private static final class BandSpec {
        final BandLook.Level level;
        final String pill, text;
        final Runnable go;

        BandSpec(BandLook.Level level, String pill, String text, Runnable go) {
            this.level = level;
            this.pill = pill;
            this.text = text == null ? "" : text;
            this.go = go;
        }
    }

    /** 設定を開いて、その子ページへ（g が null なら設定の一番上）。すでに設定が開いていれば子ページを入れ替える。 */
    private Runnable goSettings(final Grp g) {
        return new Runnable() {
            public void run() {
                if (!Sheet.isOpen(settings)) {
                    prepSettings();
                    showSettings(true);
                }
                if (g == null) closeGroupPage(true);
                else if (pageMode) openGroupPage(g, true);
                else g.open(true);
            }
        };
    }

    private BandSpec bandSpec() {
        if (setupPage != null && Sheet.isOpen(setupPage)) {   // 初めの支度の最中は、未連携の赤を出さない
            return new BandSpec(BandLook.Level.MUTED, s(R.string.m_band_setup), "", null);
        }
        if (lineRole) {
            int step = Words.setupStep(Shell.running(), Shell.granted(), has(Manifest.permission.READ_PHONE_STATE));
            int n = Store.pcs(this).size();
            Runnable toTargets = goSettings(pcGrp);
            if (step != Words.READY) {
                return new BandSpec(BandLook.Level.BAD, s(step == Words.NO_SHIZUKU ? R.string.m_band_no_shizuku
                        : step == Words.NO_GRANT ? R.string.m_band_no_grant : R.string.m_band_no_phone), s(R.string.m_band_see_card), null);
            }
            if (n == 0) return new BandSpec(BandLook.Level.BAD, s(R.string.m_band_no_targets), s(R.string.m_band_add_in_settings), toTargets);
            int away = io.github.kobaaiapps.tsumugi.core.Where.away(Away.place(this)) ? Away.filter(this, Store.pcsText(this)).dropped : 0;
            if (away > 0) return new BandSpec(BandLook.Level.WARN, s(R.string.m_band_away), Txt.n("m_band_away_n", n - away), toTargets);
            int bad = 0;
            for (Pc p : Store.pcs(this)) {
                String r = reach.get(p.fp);
                if (R_NO.equals(r) || R_FAR.equals(r)) bad++;
            }
            if (bad > 0) return new BandSpec(BandLook.Level.WARN, s(R.string.m_band_partial, n - bad, bad), "", toTargets);
            return new BandSpec(BandLook.Level.CALM, Txt.n("m_band_line_ready", n), s(R.string.m_band_power, battery()), toTargets);
        }
        boolean on = Recv.enabled(this);
        List<Line> ls = Recv.lines(this);
        String st = Recv.state(this);
        int miss = on ? recvMissing() : 0;
        String parent = ls.isEmpty() ? "" : ls.size() == 1 ? ls.get(0).name : s(R.string.m_parent_many, ls.get(0).name, ls.size() - 1);
        if (!on) return new BandSpec(BandLook.Level.WARN, s(R.string.m_band_off), s(R.string.m_band_off_hint), goSettings(null));
        if (ls.isEmpty()) return new BandSpec(BandLook.Level.BAD, s(R.string.m_band_unpaired), s(R.string.m_band_add_in_settings), goSettings(recvGrp));
        if (miss > 0) {
            return new BandSpec(BandLook.Level.WARN, Txt.n("m_band_ready_left", miss),
                    Build.VERSION.SDK_INT >= 31 && !Recv.batteryOk(this) ? s(R.string.m_band_battery) : "", goSettings(readyGrp));
        }
        if (Recv.UP.equals(st)) return new BandSpec(BandLook.Level.CALM, s(R.string.m_band_standby), s(R.string.m_band_via, parent), goSettings(recvGrp));
        if (Recv.DIRECT.equals(st)) return new BandSpec(BandLook.Level.CALM, s(R.string.m_band_standby), s(R.string.m_band_direct, parent), goSettings(recvGrp));
        if (Recv.WAIT.equals(st)) return new BandSpec(BandLook.Level.WARN, s(R.string.m_band_wifi_wait), "", goSettings(recvGrp));
        return new BandSpec(BandLook.Level.BAD, s(R.string.m_band_down), s(R.string.m_band_down_hint), goSettings(recvGrp));
    }

    /**
     * 状態の帯を今の様子に。設定と子ページの上では押せる（該当の子ページへ入れ替え）・初めの支度・QR・組み合わせ・発信の頁の上では押せない
     * （「›」も出さない）。同じ中身なら描き直さない（読み上げが騒がしくならない）。
     */
    private void drawBand() {
        if (band == null) return;
        BandSpec b = bandSpec();
        View top = topPage();
        // 発信の入力（下の帯の「発信」・全面の頁のどちらも）の間も押せない
        boolean dialTab = home != null && home.hasTabs() && Layouts.T_DIAL.equals(home.tab());
        boolean pageLocked = (top != null && top != settings) || dialTab;
        Runnable go = pageLocked ? null : b.go;
        String key = b.level + "|" + b.pill + "|" + b.text + "|" + (go != null);
        if (key.equals(bandKey)) return;
        bandKey = key;
        band.set(b.level, b.pill, b.text, go);
    }

    /** 係の点検で覚えた自動起動（Xiaomi）が切れているか。読めない機種・まだ点検していない時は false。 */
    private boolean autostartOff() {
        return AutoStart.OFF.equals(AutoStart.fromDiag(prefs().getString("diag", "")));
    }

    /** 赤い1行（押すと自動起動の設定の頁）。 */
    private TextView autoLink() {
        TextView t = text(Words.autostartOff(), T_SMALL, HOT_TEXT);
        t.setMinHeight(dp(SET_ROW_H));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    startActivity(UpdatedReceiver.settings(MainActivity.this));
                } catch (ActivityNotFoundException | SecurityException e) {
                    note(s(R.string.m_autostart_cant_open, app()));
                }
            }
        });
        Press.on(t);
        t.setVisibility(View.GONE);
        return t;
    }

    private void drawAuto() {
        boolean off = lineRole && autostartOff();
        if (autoWarn != null) autoWarn.setVisibility(off ? View.VISIBLE : View.GONE);
        if (diagAuto != null) diagAuto.setVisibility(off ? View.VISIBLE : View.GONE);
    }

    private View buildSetupCard() {
        setupCard = card(s(R.string.m_setup_card), null);
        setupText = text("", T_SMALL, MUTED);
        setupText.setLineSpacing(0, LEADING);
        setupCard.addView(setupText);
        setupBtn = smallButton("");
        setupBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int step = Words.setupStep(Shell.running(), Shell.granted(), has(Manifest.permission.READ_PHONE_STATE));
                if (step == Words.NO_SHIZUKU) {
                    Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                    try {
                        if (i != null) startActivity(i);
                        else note(s(R.string.m_shizuku_missing));
                    } catch (ActivityNotFoundException e) {
                        note(s(R.string.m_shizuku_cant_open));
                    }
                } else if (step == Words.NO_GRANT) {
                    askShizuku();
                } else if (step == Words.NO_PHONE) {
                    // 係が権限を付けられなかった時の道＝Android の許しの窓
                    requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
                            Manifest.permission.READ_CONTACTS}, REQ_PHONE);
                }
            }
        });
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        l.topMargin = dp(GAP_S);
        setupCard.addView(setupBtn, l);
        setupCard.setVisibility(View.GONE);
        return setupCard;
    }

    /** Shizuku に許しを頼む（初めの用意の札と初めての支度の頁）。 */
    private void askShizuku() {
        try {
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            note(s(R.string.m_shizuku_cant_ask));
        }
    }

    /** Shizuku の許しがあれば、係に下ごしらえ（権限・自動起動・電池の例外）を1回させる。電話の権限が欠けている間は開くたびに試す。 */
    private void maybeSetup() {
        if (!lineRole || setupRunning || !Shell.granted()) return;
        // 0.4 で足した許し（ANSWER_PHONE_CALLS＝見張りの最後の手・POST_NOTIFICATIONS＝発信中の知らせ）が無ければ、用意済みでももう一度
        if (prefs().getBoolean(KEY_SETUP, false) && has(Manifest.permission.READ_PHONE_STATE)
                && has(Manifest.permission.ANSWER_PHONE_CALLS)
                && (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS))) return;
        runShell(true, false);
    }

    /** 係を結んで、下ごしらえ（setup）と点検（diag）をさせ、溜まっている「済んだ通話」も受け取る。 */
    private void runShell(final boolean setup, final boolean showDiag) {
        if (setupRunning) return;
        setupRunning = true;
        drawState();
        Shell.bind(this, 8000, new Shell.Got() {
            public void on(final IBinder b, final String why) {
                if (b == null) {
                    setupRunning = false;
                    drawState();
                    if (showDiag) diagText.setText(shellWhy(why));   // 係の訳（印）を今の言語の字に
                    return;
                }
                new Thread(new Runnable() {
                    public void run() {
                        String res = "", diag = "", err = null;
                        try {
                            if (setup) res = Shell.call(b, BridgeService.T_SETUP);
                            diag = Shell.call(b, BridgeService.T_DIAG);
                            for (String s : Shell.call(b, BridgeService.T_DRAIN).split("\n")) Store.addCall(getApplicationContext(), s);
                        } catch (Exception e) {
                            err = Shell.NO_BIND;
                        }
                        final String fr = res, fd = diag, fe = err;
                        h.post(new Runnable() {
                            public void run() {
                                setupRunning = false;
                                if (setup && fe == null) prefs().edit().putBoolean(KEY_SETUP, true).putString("setup_res", fr).apply();
                                if (fe == null) prefs().edit().putString("diag", fd)
                                        .putLong(UpdatedReceiver.KEY_DIAG_VER, UpdatedReceiver.installedAt(MainActivity.this)).apply();
                                drawState();
                                drawCalls();
                                drawDiag(fe);
                            }
                        });
                    }
                }, "shell-setup").start();
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_CAMERA) {
            if (has(Manifest.permission.CAMERA)) openQr();
            else note(s(R.string.m_no_camera));
        } else if (req == REQ_PHONE) {
            drawState();
        } else if (req == REQ_RECV) {
            askBattery();
            drawRecv();
            drawSetRecv();
        } else if (req == REQ_CONTACTS) {
            if (dialFind != null) findContacts(dialFind.getText().toString().trim());
        } else if (req == REQ_DIAL_MIC) {
            if (has(Manifest.permission.RECORD_AUDIO)) goDial();
            else note(s(R.string.m_no_mic_dial));
        } else if (req == REQ_RECV_FIX) {
            // 断られて、もう窓が出ない（2回断った）なら、その設定の画面を開く
            String p = fixWant;
            fixWant = null;
            if (p != null && !has(p) && !shouldShowRequestPermissionRationale(p)) {
                for (Recv.Check k : Recv.checks(this)) {
                    if (k.key.equals(Manifest.permission.RECORD_AUDIO.equals(p) ? "mic" : "notif")) openCheck(k);
                }
            }
            drawRecv();
            drawSetRecv();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK_CONTACT || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String num = "", name = "";
        Cursor cur = null;
        try {
            cur = getContentResolver().query(uri,
                    new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int ni = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                int pi = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                if (ni >= 0 && !cur.isNull(ni)) name = cur.getString(ni);
                if (pi >= 0 && !cur.isNull(pi)) num = cur.getString(pi);
            }
        } catch (RuntimeException e) {
            num = "";
        } finally {
            if (cur != null) cur.close();
        }
        num = num == null ? "" : num.trim();
        if (num.isEmpty()) {
            note(s(R.string.m_contacts_pick_fail));
            return;
        }
        if (dialNum != null) dialNum.setText(num);
        if (dialLine != null && !dialLines().isEmpty() && (home.hasTabs() ? Layouts.T_DIAL.equals(home.tab()) : Sheet.isOpen(dialPage))) {
            showCheck(null, num, name);
        } else {
            openDial(num, name);
        }
    }

    // ---- 本体の画面

    /** このアプリの名前（正本は ../brand.json → res/values/brand.xml・画面の字に名前を直に書かない）。 */
    private String app() {
        return getString(R.string.app_name);
    }

    /** アプリの印（井桁）。字でなく絵（文字の記号は端末で形が替わる）。色は朱の字の色。 */
    private static final class HashIcon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        HashIcon(Context c, int color) {
            super(c);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float u = Math.min(getWidth(), getHeight()) / 24f;
            float ox = (getWidth() - 24f * u) / 2f, oy = (getHeight() - 24f * u) / 2f;
            p.setStrokeWidth(2.6f * u);
            canvas.drawLine(ox + 9f * u, oy + 3f * u, ox + 9f * u, oy + 21f * u, p);
            canvas.drawLine(ox + 15f * u, oy + 3f * u, ox + 15f * u, oy + 21f * u, p);
            canvas.drawLine(ox + 3f * u, oy + 9f * u, ox + 21f * u, oy + 9f * u, p);
            canvas.drawLine(ox + 3f * u, oy + 15f * u, ox + 21f * u, oy + 15f * u, p);
        }
    }

    /** 頭の帯: 左に「井桁の印 アプリの名前」（回線の役は「（親機）」を添える）・右の端に ⚙。 */
    private View buildHead() {
        FrameLayout head = new FrameLayout(this);
        LinearLayout t = row();
        t.addView(new HashIcon(this, ACCENT_TEXT), new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView tt = text(lineRole ? s(R.string.m_head_parent_title, app()) : app(), T_HEADING, FG);
        tt.setTypeface(Style.bold());
        tt.setSingleLine(true);
        tt.setPadding(dp(10), 0, 0, 0);
        t.addView(tt, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, dp(TOUCH), Gravity.START | Gravity.TOP);
        tl.topMargin = dp(6);   // ⚙ と同じ高さの段の真ん中
        head.addView(t, tl);
        Button gear = button("⚙");
        gear.setTextSize(T_HEADING + 4);
        gear.setMinHeight(0);
        gear.setMinimumHeight(0);
        gear.setMinWidth(0);
        gear.setMinimumWidth(0);
        gear.setPadding(0, 0, 0, 0);
        gear.setContentDescription(s(R.string.m_settings));
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prepSettings();
                showSettings(true);
            }
        });
        // 2026-11-28: 高さは TOUCH ちょうど（-1 だと FrameLayout が測り直さず字の高さ＝33dp に縮んでいた・uicheck が見つけた）
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(dp(TOUCH), dp(TOUCH), Gravity.END | Gravity.TOP);
        gl.topMargin = dp(6);   // 題の字の真ん中にそろえる（題は上に PAD）
        head.addView(gear, gl);
        return head;
    }

    private LinearLayout card(String title, View right) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(PAD - 4), dp(PAD - 8), dp(PAD - 4), dp(PAD - 6));
        box.setBackground(round(PANEL, LINE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(GAP_S);
        box.setLayoutParams(lp);
        LinearLayout hd = row();
        TextView t = text(title, T_BODY, FG);
        t.setTypeface(Style.bold());
        hd.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (right != null) hd.addView(right, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        hd.setMinimumHeight(dp(SET_CTL_H));
        box.addView(hd);
        return box;
    }

    /** カードの上の小見出し（14 Bold・muted）。 */
    private TextView sectionHead(String s) {
        TextView t = text(s, T_SMALL, MUTED);
        t.setTypeface(Style.bold());
        t.setPadding(dp(4), dp(GAP), dp(4), dp(6));
        return t;
    }

    /** 回線の役の「接続先（N 台）」: 小見出し＋2 列のタイル（drawPcs が描く）。 */
    private TextView pcHead;

    private View buildPcCard() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        pcHead = sectionHead(s(R.string.m_targets));
        w.addView(pcHead);
        pcBox = new LinearLayout(this);
        pcBox.setOrientation(LinearLayout.VERTICAL);
        w.addView(pcBox);
        return w;
    }

    /** 「最近の通話」: 小見出し＋カード（行は drawCalls・drawHist が入れる）。 */
    private View buildCallCard() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.addView(sectionHead(s(R.string.m_calls)));
        LinearLayout card = SettingsKit.cardBox(this, PANEL, LINE);
        callBox = new LinearLayout(this);
        callBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(callBox, new LinearLayout.LayoutParams(-1, -2));
        w.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return w;
    }

    /** 今日なら時刻だけ・それ以外は月日つき。 */
    private String whenText(long at) {
        boolean today = android.text.format.DateUtils.isToday(at);
        return new SimpleDateFormat(today ? "HH:mm" : "M/d HH:mm", Locale.JAPAN).format(new Date(at));
    }

    /**
     * 最近の通話の 1 行（2026-12-18・C 案）: 左に丸バッジ 36・1 行目＝名前と時刻・2 行目＝結果と回線（補足を 1 行に）。行の高さは 64 以上。
     * where＝右下の字（回線の名前など・空なら出さない）。action＝右端の操作（📞 など・無ければ null）。
     */
    private LinearLayout recentRow(View badge, String name, String time, String result, int resultColor, String where, int whereColor, View action) {
        LinearLayout outerRow = row();
        outerRow.setMinimumHeight(dp(Tokens.Dims.listRowMin));
        outerRow.setPadding(dp(14), dp(8), dp(action != null ? 8 : 14), dp(8));
        if (badge != null) {
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(Tokens.Dims.badge), dp(Tokens.Dims.badge));
            al.rightMargin = dp(12);
            outerRow.addView(badge, al);
        }
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout r1 = row();
        TextView n = text(name, T_BODY, FG);
        n.setTypeface(Style.bold());
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setTag(CUT_OK);
        r1.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
        if (time != null && !time.isEmpty()) {
            TextView tm = text(time, T_TINY, MUTED);
            tm.setSingleLine(true);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
            tl.leftMargin = dp(8);
            r1.addView(tm, tl);
        }
        col.addView(r1);
        LinearLayout r2 = row();
        r2.setPadding(0, dp(2), 0, 0);
        TextView res = text(result == null ? "" : result, T_TINY, resultColor);
        res.setMaxLines(3);   // 2 行目は結果と補足（長い回線の名前でも 3 行までは全部見せる）
        res.setEllipsize(TextUtils.TruncateAt.END);
        r2.addView(res, new LinearLayout.LayoutParams(0, -2, 1));
        if (where != null && !where.isEmpty()) {
            TextView wh = text(where, T_TINY, whereColor);
            wh.setSingleLine(true);
            wh.setEllipsize(TextUtils.TruncateAt.END);
            wh.setMaxWidth(dp(110));
            wh.setGravity(Gravity.END);
            wh.setTag(CUT_OK);
            LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
            wl.leftMargin = dp(8);
            r2.addView(wh, wl);
        }
        col.addView(r2);
        outerRow.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(dp(48), dp(48));
            xl.leftMargin = dp(6);
            outerRow.addView(action, xl);
        }
        return outerRow;
    }

    /** 字が …で詰まってよい欄の印（名前の欄だけ・決まった言葉は詰めない＝試験の uicheck が見る）。 */
    static final String CUT_OK = UiCheck.CUT_OK;
    /** 行の 2 段目の字の印（色を替える時に探す）。 */
    static final String SUB = "sub";

    /** 1行: 左に名前・右に様子。添えがあれば下の段に幅いっぱいで。 */
    private LinearLayout line(String name, String sub, String right, int rightColor) {
        return line(name, sub, right, rightColor, null, null, null);
    }

    /**
     * 1行: 左に 40dp 丸バッジ（アプリ種別・通話状態）・中央に名前と補足・右に状態ピルまたは様子文字・右端に操作釦（📞）。
     */
    private LinearLayout line(String name, String sub, String right, int rightColor,
                              View badge, View rightView, View action) {
        LinearLayout outer = row();
        outer.setMinimumHeight(dp(SET_ROW_H));
        if (badge != null) {
            LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(dp(40), dp(40));
            al.rightMargin = dp(12);
            outer.addView(badge, al);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(0, dp(6), 0, dp(6));
        LinearLayout r = row();
        TextView n = text(name, T_BODY, FG);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setTag(CUT_OK);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
        if (rightView != null) {
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
            rl.leftMargin = dp(8);
            r.addView(rightView, rl);
        } else if (!right.isEmpty()) {
            TextView rt = text(right, T_SMALL, rightColor);
            rt.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            rt.setMaxWidth(dp(badge != null || action != null ? 130 : 160));
            rt.setMaxLines(3);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
            rl.leftMargin = dp(8);
            r.addView(rt, rl);
        }
        box.addView(r);
        if (sub != null) {
            TextView s = text(sub, T_SMALL, MUTED);
            s.setMaxLines(3);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(0, dp(3), 0, dp(2));
            s.setTag(SUB);
            box.addView(s);
        }
        outer.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) {
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(dp(48), dp(48));
            xl.leftMargin = dp(8);
            outer.addView(action, xl);
        }
        return outer;
    }

    /** アプリ別カラー＆ベクターアイコン＋右下ミニ状態丸の 40dp バッジを作る（clickable=false・CUT_OK 非付与）。 */
    private AppBadgeView appBadge(String appId, boolean out, boolean bad) {
        return new AppBadgeView(this, appId, out, bad, LIGHT, PANEL, GOOD, ACCENT, HOT, Style.bold());
    }

    /** アプリ別アイコン（34dp 円）＋右下ミニ状態丸（16dp 円・PANEL 縁取り）を描く 40dp バッジ。 */
    private static final class AppBadgeView extends View {
        private final String appId;
        private final boolean out, bad, light;
        private final int panel, good, accent, hot;
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        AppBadgeView(Context c, String appId, boolean out, boolean bad,
                     boolean light, int panel, int good, int accent, int hot, Typeface bold) {
            super(c);
            this.appId = appId == null ? "" : appId;
            this.out = out;
            this.bad = bad;
            this.light = light;
            this.panel = panel;
            this.good = good;
            this.accent = accent;
            this.hot = hot;
            this.d = c.getResources().getDisplayMetrics().density;
            tp.setTypeface(bold);
            tp.setTextAlign(Paint.Align.CENTER);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        // 未知・将来追加アプリ用の高コントラスト UD パレット（明色・暗色ペア）
        private static final int[] AUTO_LIGHT = {
            0xFF6D4C9E, 0xFFB84A39, 0xFF1E7B6A, 0xFF2B6CB0,
            0xFF9C5A14, 0xFF9E3B6C, 0xFF4B6B2E, 0xFF3E5C8A
        };
        private static final int[] AUTO_DARK = {
            0xFFB497E8, 0xFFF08B78, 0xFF56C9B3, 0xFF72B4F5,
            0xFFE8A856, 0xFFEA82B3, 0xFF95C468, 0xFF88AEE0
        };

        private static int appColor(String id, boolean light) {
            if (id == null || id.isEmpty()) return light ? 0xFF24637A : 0xFF68B8D6;
            if ("line".equals(id)) return light ? 0xFF05A847 : 0xFF2EE070;
            if ("whatsapp".equals(id) || "wabiz".equals(id)) return light ? 0xFF128C7E : 0xFF38C49E;
            if ("telegram".equals(id)) return light ? 0xFF0088CC : 0xFF4DB8F0;
            if ("messenger".equals(id)) return light ? 0xFF0070E0 : 0xFF66ADFF;
            if (id.contains("rakuten")) return light ? 0xFFBF005F : 0xFFF266A7;
            if (id.contains("discord")) return light ? 0xFF5865F2 : 0xFF8B95FF;
            if (id.contains("viber")) return light ? 0xFF7360F2 : 0xFFA799FF;
            if (id.contains("signal")) return light ? 0xFF2C6BED : 0xFF70A1FF;
            if (id.contains("slack")) return light ? 0xFF611F69 : 0xFFC47ACC;
            if (id.contains("teams")) return light ? 0xFF505AC9 : 0xFF8F98F5;
            if (id.contains("meet")) return light ? 0xFF00897B : 0xFF4DB6AC;
            if (id.contains("kakao")) return light ? 0xFFA37800 : 0xFFF2C94C;
            if (id.contains("wechat")) return light ? 0xFF07A853 : 0xFF4AE08C;
            int idx = (id.hashCode() & 0x7FFFFFFF) % AUTO_LIGHT.length;
            return light ? AUTO_LIGHT[idx] : AUTO_DARK[idx];
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            int sz = Math.round(Tokens.Dims.badge * d);   // 2026-12-18: 丸バッジは 36（絵は 40 の座標で描いて縮める）
            setMeasuredDimension(resolveSize(sz, ws), resolveSize(sz, hs));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.scale(Tokens.Dims.badge / 40f, Tokens.Dims.badge / 40f);
            float cx = 17f * d, cy = 17f * d, r = 16.25f * d;
            int ac = appColor(appId, light);
            int fill = (ac & 0x00FFFFFF) | ((light ? 0x26 : 0x2D) << 24);
            // メイン円（左上寄せ 34dp 径）
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            canvas.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f * d);
            p.setColor(ac);
            canvas.drawCircle(cx, cy, r, p);

            // 中央のベクター図形
            if ("line".equals(appId)) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(ac);
                rect.set(cx - 8.2f * d, cy - 6.6f * d, cx + 8.2f * d, cy + 4.8f * d);
                canvas.drawRoundRect(rect, 4.0f * d, 4.0f * d, p);
                path.reset();
                path.moveTo(cx - 4.0f * d, cy + 4.2f * d);
                path.lineTo(cx - 5.4f * d, cy + 7.4f * d);
                path.lineTo(cx - 1.0f * d, cy + 4.2f * d);
                path.close();
                canvas.drawPath(path, p);
                tp.setColor(panel);
                tp.setTextSize(8.8f * d);
                float by = (rect.top + rect.bottom) * 0.5f - (tp.ascent() + tp.descent()) * 0.5f;
                canvas.drawText("L", cx, by, tp);
            } else if ("whatsapp".equals(appId) || "wabiz".equals(appId)) {
                float by = cy - 0.6f * d;
                p.setStyle(Paint.Style.FILL);
                p.setColor(ac);
                canvas.drawCircle(cx, by, 7.4f * d, p);
                path.reset();
                path.moveTo(cx - 5.2f * d, cy + 3.6f * d);
                path.lineTo(cx - 7.3f * d, cy + 7.2f * d);
                path.lineTo(cx - 2.0f * d, cy + 5.8f * d);
                path.close();
                canvas.drawPath(path, p);
                tp.setColor(panel);
                tp.setTextSize(8.2f * d);
                float ty = by - (tp.ascent() + tp.descent()) * 0.5f;
                canvas.drawText("W", cx, ty, tp);
            } else if ("telegram".equals(appId)) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(ac);
                path.reset();
                path.moveTo(cx + 7.4f * d, cy - 5.8f * d);
                path.lineTo(cx - 7.6f * d, cy - 0.3f * d);
                path.lineTo(cx - 2.2f * d, cy + 1.8f * d);
                path.lineTo(cx - 1.2f * d, cy + 5.6f * d);
                path.lineTo(cx + 1.1f * d, cy + 3.2f * d);
                path.lineTo(cx + 4.4f * d, cy + 6.2f * d);
                path.close();
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(panel);
                p.setStrokeWidth(1.2f * d);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                canvas.drawLine(cx + 7.0f * d, cy - 5.4f * d, cx - 2.2f * d, cy + 1.8f * d, p);
                canvas.drawLine(cx - 2.2f * d, cy + 1.8f * d, cx + 1.1f * d, cy + 3.2f * d, p);
            } else if ("messenger".equals(appId)) {
                float ly = cy - 0.6f * d;
                p.setStyle(Paint.Style.FILL);
                p.setColor(ac);
                canvas.drawCircle(cx, ly, 7.4f * d, p);
                path.reset();
                path.moveTo(cx - 4.8f * d, cy + 3.8f * d);
                path.lineTo(cx - 6.6f * d, cy + 7.2f * d);
                path.lineTo(cx - 1.6f * d, cy + 5.8f * d);
                path.close();
                canvas.drawPath(path, p);
                p.setColor(panel);
                path.reset();
                path.moveTo(cx - 4.4f * d, ly + 1.8f * d);
                path.lineTo(cx - 0.8f * d, ly - 2.9f * d);
                path.lineTo(cx + 0.9f * d, ly - 0.6f * d);
                path.lineTo(cx + 4.4f * d, ly - 1.8f * d);
                path.lineTo(cx + 0.8f * d, ly + 2.9f * d);
                path.lineTo(cx - 0.9f * d, ly + 0.6f * d);
                path.close();
                canvas.drawPath(path, p);
            } else if (!appId.isEmpty()) {
                // 汎用 VoIP アプリ（将来追加・未知アプリも角丸吹き出し＋自動頭文字で統一表示）
                p.setStyle(Paint.Style.FILL);
                p.setColor(ac);
                rect.set(cx - 8.2f * d, cy - 6.6f * d, cx + 8.2f * d, cy + 4.8f * d);
                canvas.drawRoundRect(rect, 4.0f * d, 4.0f * d, p);
                path.reset();
                path.moveTo(cx - 4.0f * d, cy + 4.2f * d);
                path.lineTo(cx - 5.4f * d, cy + 7.4f * d);
                path.lineTo(cx - 1.0f * d, cy + 4.2f * d);
                path.close();
                canvas.drawPath(path, p);
                tp.setColor(panel);
                tp.setTextSize(8.6f * d);
                float by = (rect.top + rect.bottom) * 0.5f - (tp.ascent() + tp.descent()) * 0.5f;
                canvas.drawText(VoipApps.badgeTag(appId), cx, by, tp);
            } else {
                canvas.save();
                canvas.translate(cx, cy);
                canvas.rotate(-42f);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(ac);
                p.setStrokeWidth(2.4f * d);
                p.setStrokeCap(Paint.Cap.ROUND);
                rect.set(-6.4f * d, -2.8f * d, 6.4f * d, 5.8f * d);
                canvas.drawArc(rect, 195f, 150f, false, p);
                p.setStyle(Paint.Style.FILL);
                rect.set(-7.6f * d, -0.4f * d, -3.8f * d, 3.4f * d);
                canvas.drawRoundRect(rect, 1.2f * d, 1.2f * d, p);
                rect.set(3.8f * d, -0.4f * d, 7.6f * d, 3.4f * d);
                canvas.drawRoundRect(rect, 1.2f * d, 1.2f * d, p);
                canvas.restore();
            }

            // 右下のミニ状態丸（16dp 径・PANEL 色の 1.5dp 縁取り付き）
            float mx = 30.5f * d, my = 30.5f * d, mr = 8.0f * d;
            p.setStyle(Paint.Style.FILL);
            p.setColor(panel);
            canvas.drawCircle(mx, my, mr + 1.5f * d, p);
            p.setColor(bad ? hot : out ? accent : good);
            canvas.drawCircle(mx, my, mr, p);

            p.setStyle(Paint.Style.STROKE);
            p.setColor(0xFFFFFFFF);
            p.setStrokeWidth(1.7f * d);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            if (bad) {
                float s = 2.6f * d;
                canvas.drawLine(mx - s, my - s, mx + s, my + s, p);
                canvas.drawLine(mx + s, my - s, mx - s, my + s, p);
            } else if (out) {
                float s = 2.7f * d, ah = 3.2f * d;
                canvas.drawLine(mx - s, my + s, mx + s, my - s, p);
                canvas.drawLine(mx + s - ah, my - s, mx + s, my - s, p);
                canvas.drawLine(mx + s, my - s, mx + s, my - s + ah, p);
            } else {
                float s = 2.7f * d, ah = 3.2f * d;
                canvas.drawLine(mx + s, my - s, mx - s, my + s, p);
                canvas.drawLine(mx - s, my + s, mx - s + ah, my + s, p);
                canvas.drawLine(mx - s, my + s, mx - s, my + s - ah, p);
            }
        }
    }

    /** 接続状態を表す角丸ピル（8dp 色ドット＋短文）。uiCheck() 対策で clickable=false・CUT_OK 非付与。 */
    private LinearLayout statusPill(String label, int color) {
        return statusPill(label, color, false);
    }

    /** multi＝文字が長ければ 2 行に折る（半分の幅のタイルの中・英語の「Relay unreachable」など）。 */
    private LinearLayout statusPill(String label, int color, boolean multi) {
        LinearLayout p = row();
        p.setClickable(false);
        p.setFocusable(false);
        p.setPadding(dp(8), dp(4), dp(10), dp(4));
        p.setBackground(SettingsKit.roundRect(this, PAD_BG, color == HOT_TEXT ? HOT_TEXT : LINE, 99f, 1f));
        View dot = new View(this);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(color);
        dot.setBackground(dg);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(8), dp(8));
        dl.rightMargin = dp(6);
        p.addView(dot, dl);
        TextView tv = text(label, T_TINY, color);
        tv.setTypeface(Style.bold());
        if (multi) tv.setMaxLines(2);
        else tv.setSingleLine(true);
        p.addView(tv, new LinearLayout.LayoutParams(-2, -2));
        return p;
    }

    /** カード内の一覧行間区切り線（1dp LINE・左インセット）。 */
    private View listDivider(int leftInsetDp) {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.leftMargin = dp(leftInsetDp);
        v.setLayoutParams(lp);
        return v;
    }

    /**
     * 名前の欄に決まった言葉（着信・相手・通話・whoShow が訳した印）を出した行は、…で詰めるのを許さない（試験の uicheck が数える・監査 1 巡目）。
     * fixed＝名前が決まった言葉か。
     */
    private static LinearLayout fixedName(LinearLayout row, boolean fixed) {
        if (fixed) {
            View n = row.findViewWithTag(CUT_OK);
            if (n != null) n.setTag(null);
        }
        return row;
    }

    /** 名前が決まった言葉か（空・印を訳した物）。 */
    private static boolean fixedWho(String who) {
        return Words.isMark(who);   // 監査 2 巡目: 日本語の画面でも印を見分ける（whoShow の結果との比べは日本語で同じ字になる）
    }

    /** 部品を出す・隠す（まとまりの行なら区切りの線とカードも合わせる＝Home.shown）。 */
    private void show(View v, boolean on) {
        if (v == null) return;
        if (home != null) home.shown(v, on);
        else v.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** 受け手の「履歴」（この端末が受けた着信・新しい順に 10 件まで）。まとまりの中なら行だけ（見出しは表のまとまりの字）。 */
    private boolean histCall;

    private View buildHist(Layouts.Item it, boolean inGroup) {
        histCall = it.flag("call");
        histBox = new LinearLayout(this);
        histBox.setOrientation(LinearLayout.VERTICAL);
        if (inGroup) {
            histCard = histBox;
        } else {
            // 2026-12-18（C 案）: 小見出し「最近の通話」＋カード（行の最小 64・丸バッジ 36）
            LinearLayout w = new LinearLayout(this);
            w.setOrientation(LinearLayout.VERTICAL);
            w.addView(sectionHead(s(R.string.m_calls)));
            LinearLayout cardBox = SettingsKit.cardBox(this, PANEL, LINE);
            cardBox.addView(histBox, new LinearLayout.LayoutParams(-1, -2));
            w.addView(cardBox, new LinearLayout.LayoutParams(-1, -2));
            histCard = w;
        }
        drawHist();
        return histCard;
    }

    private void drawHist() {
        if (histBox == null) return;
        boolean on = Recv.enabled(this);
        show(histCard, on);
        if (!on) return;
        histBox.removeAllViews();
        List<String> all = Recv.history(this);
        if (all.isEmpty()) {
            TextView t = text(s(R.string.m_none_yet), T_SMALL, MUTED);
            t.setMinHeight(dp(Tokens.Dims.setRowMin));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(14), 0, dp(14), 0);
            histBox.addView(t);
            return;
        }
        boolean redial = Recv.canRedial();
        boolean manyLines = Recv.lines(this).size() > 1;   // 組んだ親機が 1 台だけなら、行ごとの回線の名前は毎回同じ＝出さない（2 行目が折れない）
        int n = 0;
        for (String j : all) {
            Map<String, Object> m = History.read(j);
            if (m == null) continue;
            if (histBox.getChildCount() > 0) histBox.addView(listDivider(62));
            String k = Json.str(m, "k"), who = Json.str(m, "who"), ln = Json.str(m, "line");
            String appId = VoipApps.idFromCall(Json.str(m, "app"), who);
            boolean missed = k.equals(History.MISSED);
            boolean bad = missed || k.equals(History.REJECTED) || k.equals(History.REJ_OTHER);
            boolean out = k.equals(History.OUT);
            View badge = appBadge(appId, out, bad);
            // 2026-12-18（C 案）: 1 行目＝名前と時刻・2 行目＝結果（どうなった・長さ・録音）と回線の名前
            String result = Words.historyRight(k, Json.num(m, "s", 0));
            String when = whenText(Json.num(m, "at", 0));
            // 一番上の着信の線がまだ残っていれば、押すと［折り返す］のある画面（回線が番号を覚えているのは終わりから 2 分）
            boolean tap = n == 0 && redial && !out;
            final View.OnClickListener ring = new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        startActivity(Recv.ringScreen(MainActivity.this));
                    } catch (RuntimeException e) {
                        note(s(R.string.m_ring_cant_open));
                    }
                }
            };
            Button call = null;
            if (tap && histCall) {   // 案 3: 行の右の 📞 で折り返す（今の「折り返す ›」と同じ道）
                call = smallButton("📞");
                call.setPadding(0, 0, 0, 0);
                call.setContentDescription(s(R.string.m_call_back));
                call.setOnClickListener(ring);
            }
            String name = who.isEmpty() ? s(R.string.m_incoming) : Words.whoShow(who);
            boolean backRow = tap && call == null;
            LinearLayout row = fixedName(recentRow(badge, name, when, result, bad || tap ? HOT_TEXT : MUTED,
                    backRow ? s(R.string.m_call_back_row) : manyLines ? ln : "", backRow ? HOT_TEXT : MUTED, call), fixedWho(who));
            if (tap) {
                row.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
                row.setOnClickListener(ring);
                Press.on(row);
            }
            histBox.addView(row);
            if (++n >= 10) break;
        }
    }

    /** 繋ぐ先の 1 台分のタイル（2 列・端末名＋色の点つきのピル）。 */
    private View pcTile(String name, String reachLabel, int color) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setMinimumHeight(dp(72));
        t.setPadding(dp(12), dp(10), dp(12), dp(10));
        t.setBackground(SettingsKit.roundRect(this, PANEL, LINE, Math.min(RADIUS, 14), 1f));
        TextView n = text(name, T_SMALL, FG);
        n.setTypeface(Style.bold());
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setTag(CUT_OK);
        t.addView(n, new LinearLayout.LayoutParams(-1, -2));
        if (!reachLabel.isEmpty()) {
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
            pl.topMargin = dp(8);
            t.addView(statusPill(reachLabel, color, true), pl);
        }
        return t;
    }

    private void drawPcs() {
        drawLinks();   // 監査 1 巡目: 繋ぐ先が 0 件になった時も「つなぐ先」を描き直す（下の早い戻りの前に）
        drawBand();
        if (pcBox == null) return;
        pcBox.removeAllViews();
        List<Pc> pcs = Store.pcs(this);
        if (pcHead != null) pcHead.setText(pcs.isEmpty() ? s(R.string.m_targets) : Txt.n("m_targets_n", pcs.size()));
        if (pcs.isEmpty()) {
            LinearLayout box = SettingsKit.cardBox(this, PANEL, LINE);
            TextView t = text(s(R.string.m_targets_none), T_SMALL, MUTED);
            t.setLineSpacing(0, LEADING);
            t.setPadding(dp(14), dp(10), dp(14), dp(10));
            box.addView(t);
            pcBox.addView(box, new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        for (int i = 0; i < pcs.size(); i += 2) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
                if (c == 0) lp.rightMargin = dp(5);
                else lp.leftMargin = dp(5);
                if (i + c < pcs.size()) {
                    Pc p = pcs.get(i + c);
                    String rr = reach.get(p.fp);
                    String rt = reachText(rr);
                    if (rt.isEmpty()) rt = s(R.string.m_reach_checking);
                    r.addView(pcTile(p.name, rt, rt.equals(s(R.string.m_reach_checking)) ? MUTED : reachColor(rr)), lp);
                } else {
                    r.addView(new View(this), lp);
                }
            }
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rl.topMargin = dp(10);
            pcBox.addView(r, rl);
        }
    }

    /** 繋ぐ先の届くかの字。 */
    private String reachText(String r) {
        return r == null ? "" : r.equals(R_OK) ? s(R.string.m_reach_ok) : r.equals(R_FAR) ? s(R.string.m_reach_far)
                : r.equals(R_VIA_RELAY) ? s(R.string.m_reach_via_relay) : s(R.string.m_reach_no);
    }

    /** 接続状態の色（接続中＝GOOD_TEXT・中継可＝WARN・中継未到達＝HOT_TEXT・未接続＝MUTED）。 */
    private int reachColor(String r) {
        if (R_OK.equals(r)) return GOOD_TEXT;
        if (R_VIA_RELAY.equals(r)) return WARN;
        if (R_FAR.equals(r)) return HOT_TEXT;
        return MUTED;
    }

    /** 繋ぐ先の種類の字（PC・電話（直に）・電話（中継ごし））。 */
    private String pcKind(Pc p) {
        return p.relay ? (p.direct ? s(R.string.m_kind_phone_direct) : s(R.string.m_kind_phone_relay)) : s(R.string.m_kind_pc);
    }

    private void drawCalls() {
        if (callBox == null) return;
        callBox.removeAllViews();
        List<String> calls = Store.calls(this);
        if (calls.isEmpty()) {
            TextView t = text(s(R.string.m_none_yet), T_SMALL, MUTED);
            t.setMinHeight(dp(Tokens.Dims.setRowMin));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(14), 0, dp(14), 0);
            callBox.addView(t);
            return;
        }
        int n = 0;
        String sep = s(R.string.m_sep);
        for (String j : calls) {
            if (n++ >= 10) break;
            try {
                Map<String, Object> m = Json.read(j);
                String name = Json.str(m, "name");
                String why = Json.str(m, "why");
                String when = whenText(Json.num(m, "at", 0));
                if (Boolean.TRUE.equals(m.get("out"))) {
                    // 受け手からかけた折り返し（0.4）: 1 行目＝相手と時刻／2 行目＝どうなった・長さ・録音と「○○ から発信」
                    long sec = Json.num(m, "sec", 0);
                    String file = Json.str(m, "file");
                    List<String> parts = new ArrayList<>();
                    parts.add(Words.outRight(why));
                    if (sec > 0) parts.add(Words.dur(sec));
                    if (!file.isEmpty()) parts.add(Json.num(m, "peak", -1) == 0 ? s(R.string.m_rec_silent) : s(R.string.m_rec_ok));
                    boolean badRec = why.equals("end") && sec > 0 && (file.isEmpty() || Json.num(m, "peak", -1) == 0) && !Words.recSkipped(Json.str(m, "guard"));
                    boolean failOut = !"end".equals(why);
                    String appId = VoipApps.idFromCall(Json.str(m, "app"), name);
                    if (callBox.getChildCount() > 0) callBox.addView(listDivider(62));
                    callBox.addView(fixedName(recentRow(appBadge(appId, true, failOut), name.isEmpty() ? s(R.string.m_peer) : Words.whoShow(name), when,
                            TextUtils.join(sep, parts), badRec || failOut ? HOT_TEXT : MUTED, Words.outLine(Json.str(m, "pc")), MUTED, null),
                            fixedWho(name)));
                    continue;
                }
                if (why.equals("f7")) {
                    // 0.5.8: 回線の電話で話した通話（回線の電話で出た・かけた SIM と LINE）＝つむぎが録ったか・録音アプリに任せたか・録音の出来
                    String v = Json.str(m, "v"), app = Json.str(m, "app"), dir = Json.str(m, "dir");
                    String sub = Words.f7Sub(app, dir, Json.num(m, "sec", 0), v, Json.str(m, "left"));
                    boolean isOut = "out".equals(dir);
                    String appId = VoipApps.idFromCall(app, name);
                    if (callBox.getChildCount() > 0) callBox.addView(listDivider(62));
                    callBox.addView(fixedName(recentRow(appBadge(appId, isOut, false),
                            name.isEmpty() ? ("line".equals(app) ? "LINE" : s(R.string.m_call_generic)) : Words.whoShow(name), when,
                            sub, io.github.kobaaiapps.tsumugi.core.LineRec.bad(v) ? HOT_TEXT : MUTED, s(R.string.m_talked_on_base), MUTED, null), fixedWho(name)));
                    continue;
                }
                boolean ours = Boolean.TRUE.equals(m.get("ours"));
                long peak = Json.num(m, "peak", -1);
                boolean bad = Words.callBad(why, Json.str(m, "file"), Json.str(m, "guard"), ours, peak);
                boolean badBadge = "missed".equals(why) || "rejected".equals(why) || "gone".equals(why)
                        || "answer-failed".equals(why) || "nopc".equals(why);
                String appId = VoipApps.idFromCall(Json.str(m, "app"), name);
                // 2 行目＝どうなった・どの PC で何秒・録音（補足も同じ 1 つの字に）
                String sub = Words.callSub(why, Json.str(m, "pc"), Json.num(m, "sec", 0), Json.str(m, "file"), Json.str(m, "guard"), ours, peak,
                        Boolean.TRUE.equals(m.get("f7")));
                String result = sub == null ? Words.callRight(why) : TextUtils.join(sep, new String[]{Words.callRight(why), sub});
                if (callBox.getChildCount() > 0) callBox.addView(listDivider(62));
                callBox.addView(fixedName(recentRow(appBadge(appId, false, badBadge), name.isEmpty() ? s(R.string.m_incoming) : Words.whoShow(name), when,
                        result, bad || badBadge ? HOT_TEXT : MUTED, "", MUTED, null), fixedWho(name)));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    /**
     * 開いている間、30 秒おきに繋ぐ先へ届くかを見る。PC は繋いで名乗って probe → すぐ閉じる。
     * 中継ごしの受け手（電話）は中継に「待っているか」を聞くだけ（W＝ほぼ起こさない・中継は受け手の最後の pong が 75 秒より古い時だけ ping を1つ送って確かめる＝
     * この 30 秒おきより十分長い・relay.py の probe_fresh）。
     */
    private final Runnable probe = new Runnable() {
        public void run() {
            if (!started) return;
            drawState();   // 0.5.9: 中・外の行を見直す
            for (final Pc p : Store.pcs(MainActivity.this)) {
                new Thread(new Runnable() {
                    public void run() {
                        String r = R_NO;
                        if (p.relay && p.direct) {
                            // 0.5.9 ②: 直の受け手＝前に届いた住所から1本ずつ・名乗りに for:probe（受け手は席を取らない）。答えの繋ぎ方・住所で札を合わせる
                            try (Link l = Link.probeDirect(p, Store.phoneName(), 2500, reachHost.get(p.fp))) {
                                reachHost.put(p.fp, l.host);
                                // 監査 6巡目: 写し（p）でなく今の札に合わせる（並行の反映を行ごと上書きで戻さない）
                                if (!l.peerVia().isEmpty() && Store.applyPeer(MainActivity.this, p.fp, l.peerVia(), l.peerH(), l.peerQ())) pokePcs();   // 替わったら一覧と ⚙ を描き直す（古い写しで頼まない）
                                l.send(Json.obj("t", "probe"));
                                if ("pong".equals(Json.str(l.read(2500).json(), "t"))) r = R_OK;
                            } catch (IOException e) {
                                // 直に届かない＝中継に待っていれば、着信は中継へ逃げて鳴る
                                try {
                                    if (Link.waiting(p, 2500)) r = R_VIA_RELAY;
                                } catch (IOException ignored) {
                                }
                            }
                        } else if (p.relay) {
                            try {
                                r = Link.waiting(p, 2500) ? R_OK : R_NO;
                            } catch (IOException e) {
                                r = R_FAR;
                            }
                        } else {
                            try (Link l = Link.connect(p, Store.phoneName(), 2500)) {
                                l.send(Json.obj("t", "probe"));
                                if ("pong".equals(Json.str(l.read(2500).json(), "t"))) r = R_OK;
                            } catch (IOException ignored) {
                            }
                        }
                        final String fo = r;
                        h.post(new Runnable() {
                            public void run() {
                                String was = reach.put(p.fp, fo);
                                if (!fo.equals(was)) drawPcs();
                            }
                        });
                    }
                }, "probe").start();
            }
            h.postDelayed(this, PROBE_MS);
        }
    };

    // ---- QR で PC を足す（全面の頁・右から）

    private FrameLayout buildQrPage() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(ground());
        f.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Button back = smallButton(s(R.string.m_back));
        back.setContentDescription(s(R.string.m_qr_close));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeQr(true);
            }
        });
        head.addView(back, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(s(R.string.m_qr_title), T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        TextView help = text(s(R.string.m_qr_help, app()), T_SMALL, MUTED);
        help.setLineSpacing(0, LEADING);
        help.setPadding(dp(PAD), 0, dp(PAD), dp(GAP_S));
        col.addView(help);
        qrView = new TextureView(this);
        LinearLayout.LayoutParams ql = new LinearLayout.LayoutParams(-1, 0, 1);
        ql.leftMargin = ql.rightMargin = dp(PAD);
        col.addView(qrView, ql);
        qrNote = text("", T_BODY, FG);
        qrNote.setLines(2);
        qrNote.setEllipsize(TextUtils.TruncateAt.END);
        qrNote.setPadding(dp(PAD), dp(GAP_S), dp(PAD), dp(PAD));
        col.addView(qrNote);
        return f;
    }

    private void askQr() {
        if (has(Manifest.permission.CAMERA)) openQr();
        else requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
    }

    private void openQr() {
        if (Sheet.isOpen(qrPage)) return;
        qrNote.setTextColor(FG);
        qrNote.setText("");
        front(qrPage);
        Sheet.show(qrPage, true);
        qrCam = new QrCam(this, qrView, new QrCam.Got() {
            public void onText(String s) {
                gotQr(s);
            }

            public void onFail(String why) {
                qrNote.setTextColor(HOT_TEXT);
                qrNote.setText(why);
            }
        });
        qrCam.start();
    }

    private void closeQr(boolean slide) {
        if (qrCam != null) qrCam.close();
        qrCam = null;
        if (qrPage == null || !Sheet.isOpen(qrPage)) return;
        if (slide) Sheet.show(qrPage, false);
        else Sheet.set(qrPage, false);
        placeDock(false);
    }

    /** QR が読めた: 形を確かめ、PC へ繋いで連携する（証明書は QR の指紋ちょうどの時だけ信じる）。 */
    private void gotQr(String s) {
        if (pairing) return;
        final Pc pc = Pc.fromQr(s);
        if (pc == null) {
            qrNote.setTextColor(HOT_TEXT);
            qrNote.setText(s(R.string.m_qr_not_ours, app()));
            h.postDelayed(new Runnable() {
                public void run() {
                    if (qrCam != null) qrCam.again();
                }
            }, 1500);
            return;
        }
        pairing = true;
        qrNote.setTextColor(FG);
        qrNote.setText(s(R.string.m_adding, pc.name));
        new Thread(new Runnable() {
            public void run() {
                Pc done = null;
                String err = null;
                try (Link l = Link.connect(pc, Store.phoneName(), 4000)) {
                    done = l.pc;
                } catch (Link.Refused e) {
                    err = pc.relay ? recvRefused(e.why) : Words.pairRefused(e.why);
                } catch (Relay.No e) {
                    err = relayNo(e.why);
                } catch (IOException e) {
                    // 0.5.9: 直に繋ぐ受け手（KCB3）は直の口へ（届かなければ中継の D へ逃げる）＝言葉は受け手そのものへ届かない
                    err = pc.relay && pc.direct ? s(R.string.m_pair_no_handset)
                            : pc.relay ? s(R.string.m_pair_no_relay)
                            : s(R.string.m_pair_no_pc);
                }
                final Pc fd = done;
                final String fe = err;
                h.post(new Runnable() {
                    public void run() {
                        pairing = false;
                        if (fd != null && fd.paired()) {
                            Store.addPc(MainActivity.this, fd);
                            reach.put(fd.fp, R_OK);
                            closeQr(true);
                            drawState();
                            drawPcs();
                            drawSetPcs();
                            note(s(R.string.m_added, fd.name));
                        } else {
                            qrNote.setTextColor(HOT_TEXT);
                            qrNote.setText(fe != null ? fe : s(R.string.m_add_failed));
                            if (qrCam != null) qrCam.again();
                        }
                    }
                });
            }
        }, "pair").start();
    }

    /** 中継に断られた（受け手の電話を足す時）。why は核の Relay.No／Link の late の訳。 */
    private String relayNo(String why) {
        switch (why) {
            case "offline": return s(R.string.m_relay_offline, app());
            case "timeout": return s(R.string.m_relay_timeout);
            case "busy": return s(R.string.m_handset_busy);
            case "rate": return s(R.string.m_relay_rate);
            case "full": return s(R.string.m_relay_full);
            default: return s(R.string.m_relay_other);
        }
    }

    /** 受け手の電話に断られた（名乗り）。 */
    private String recvRefused(String why) {
        switch (why) {
            case "code": return s(R.string.m_refused_code);
            case "version": return s(R.string.m_refused_version);
            case "busy": return s(R.string.m_handset_busy);
            default: return s(R.string.m_refused_other);
        }
    }

    // ---- 受け手の役「この端末で取る」（本体の下の札・recv/Recv）

    private final Recv.Listener onRecv = new Recv.Listener() {
        public void changed() {
            drawRecv();
            drawSetRecv();
            drawSummaries();
            drawLinks();
            drawSetup();
            pairedYet();
        }
    };

    // ---- 部品（2026-11-28・設計メモ（非公開） の 1）。Home が並べ方の表の順に make を呼ぶ。1 つの並びに同じ部品は 1 回だけ（Layouts.check）

    private final Home.Parts parts = new Home.Parts() {
        public View make(Layouts.Item it, boolean inGroup) {
            switch (it.part) {
                case Layouts.P_PARENT: return hidden();   // 2026-12-18: 中身は状態の帯へ移った（並びの決まりのため見えない置き場だけ残す）
                case Layouts.P_RECV_SWITCH: return lineRole && layout.bottom.contains(it) ? null : buildRecvSwitch(it, inGroup);   // 親機は下の操作バーを出さない（⚙ ›「この端末で受信」）
                case Layouts.P_LINK_STATE: return hidden();   // 同じく帯へ
                case Layouts.P_HISTORY: return buildHist(it, inGroup);
                case Layouts.P_DIAL_ROW: return buildDialRow(inGroup);
                case Layouts.P_FAB: return buildFab();
                case Layouts.P_LINKS: return buildLinks();
                case Layouts.P_DIAL: return dialContent;
                case Layouts.P_LINE_STATE: return lineRole ? buildLineState() : null;
                case Layouts.P_TARGETS: return lineRole ? buildPcCard() : null;
                case Layouts.P_CALLS: return lineRole ? buildCallCard() : null;
                default: return null;   // nav は Home が作る
            }
        }

        public View head() {
            return buildHead();
        }

        public void tabShown(String tab) {
            if (Layouts.T_DIAL.equals(tab)) prepDial(null, null);
            else hideKeyboard();
            drawBand();
        }

        public boolean tabAllowed(String tab) {
            if (!Layouts.T_DIAL.equals(tab) || !dialLines().isEmpty()) return true;
            note(dialWhyNot());
            return false;
        }
    };

    /** 見えない置き場（親機の札・つながりの様子の行は状態の帯に移った）。 */
    private View hidden() {
        View v = new View(this);
        v.setVisibility(View.GONE);
        return v;
    }

    /** 回線の様子（回線役だけ）: 自動起動の赤い1行・初めの用意の札（2 行の様子は状態の帯へ移った）。用意が済んでいない時だけ見える。 */
    private View buildLineState() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        autoWarn = autoLink();
        box.addView(autoWarn, new LinearLayout.LayoutParams(-1, -2));
        box.addView(buildSetupCard());
        return box;
    }

    /** この電話の電池（%・読めなければ —）。 */
    private String battery() {
        Intent b = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return "—";
        int lv = b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
        return lv < 0 || sc <= 0 ? "—" : (lv * 100 / sc) + "%";
    }

    /**
     * 受けるの切り替え（今の「この端末で取る」の行）。まとまりの中は今の行（ピル型スイッチ＋行全体タップ）。
     * まとまりの外は「操作バー」（2026-12-18・C 案）: この端末で受信［スイッチ］（行全体タップ）＋ 表の dial が true なら［発信］。
     * 下の物（bottom）の時は上に線を引いた平らなバー・それ以外（並び 3）は角丸のカード。
     */
    private View buildRecvSwitch(Layouts.Item it, boolean inGroup) {
        recvToggle = switchView(Recv.enabled(this));
        Runnable toggle = new Runnable() {
            public void run() {
                setRecv(!Recv.enabled(MainActivity.this));
            }
        };
        if (inGroup) return switchRow(s(R.string.m_recv_switch), recvToggle, 0, toggle);
        boolean bottom = layout.bottom.contains(it);
        LinearLayout bar = row();
        bar.setMinimumHeight(dp(Tokens.Dims.primary));
        bar.setPadding(dp(16), dp(6), dp(it.flag("dial") ? 12 : 16), dp(6));
        LinearLayout left = row();
        left.setMinimumHeight(dp(Tokens.Dims.quiet));
        left.setBackground(SettingsKit.pressable(this, 0x00000000, 0x00000000, PRESSED, ACCENT, Math.min(RADIUS, 12), 0f));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(s(R.string.m_recv_switch), T_BODY, FG);
        title.setTypeface(Style.bold());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTag(CUT_OK);
        col.addView(title);
        barSub = text("", T_TINY, MUTED);
        barSub.setMaxLines(2);
        col.addView(barSub);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1);
        cl.rightMargin = dp(12);
        left.addView(col, cl);
        left.addView(recvToggle, new LinearLayout.LayoutParams(-2, -2));
        left.setPadding(dp(4), dp(4), dp(4), dp(4));
        left.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                setRecv(!Recv.enabled(MainActivity.this));
            }
        });
        Press.on(left);
        bar.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        if (it.flag("dial")) {
            barDial = button(s(R.string.m_dial));
            barDial.setTextSize(T_SMALL);
            barDial.setTypeface(Style.bold());
            barDial.setTextColor(ON_ACCENT);
            barDial.setMinHeight(dp(Tokens.Dims.quiet));
            barDial.setMinimumHeight(dp(Tokens.Dims.quiet));
            barDial.setMinWidth(dp(72));
            barDial.setMinimumWidth(dp(72));
            barDial.setBackground(pressBg(ACCENT, ACCENT));
            barDial.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    openDial(null, null);
                }
            });
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, dp(Tokens.Dims.quiet));
            dl.leftMargin = dp(8);
            bar.addView(barDial, dl);
        }
        barBox = bar;
        drawRecvBar();
        if (bottom) {
            LinearLayout w = new LinearLayout(this);
            w.setOrientation(LinearLayout.VERTICAL);
            View line = new View(this);
            line.setBackgroundColor(LINE);
            w.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
            w.addView(bar, new LinearLayout.LayoutParams(-1, -2));
            barBox = w;
            return w;
        }
        LinearLayout box = SettingsKit.cardBox(this, PANEL, LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(GAP_S);
        box.setLayoutParams(lp);
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        barBox = box;
        return box;
    }

    /** 操作バーの字とスイッチ・［発信］を今の様子に。 */
    private void drawRecvBar() {
        boolean on = Recv.enabled(this);
        if (barSub != null) barSub.setText(on ? s(R.string.m_bar_on) : s(R.string.m_bar_off));
        if (barDial != null) {
            barDial.setVisibility(on ? View.VISIBLE : View.GONE);
            barDial.setAlpha(dialLines().isEmpty() ? 0.45f : 1f);
        }
    }

    /** かける ›（今の行・かける頁を右から）。受けるが切の電話では出さない・かけられない時は薄く（押すと訳）。 */
    private View buildDialRow(boolean inGroup) {
        dialRow = text(s(R.string.m_dial_row), T_BODY, ACCENT_TEXT);
        dialRow.setMinHeight(dp(SET_ROW_H));
        dialRow.setGravity(Gravity.CENTER_VERTICAL);
        dialRow.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
        dialRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openDial(null, null);
            }
        });
        Press.on(dialRow);
        if (!inGroup) dialRow.setPadding(dp(4), 0, dp(4), 0);
        return dialRow;
    }

    /** 右下の丸（案 3・かける）。 */
    private View buildFab() {
        fab = button("📞");
        fab.setTextSize(T_HEADING);
        fab.setPadding(0, 0, 0, 0);
        fab.setMinWidth(0);
        fab.setMinimumWidth(0);
        fab.setContentDescription(s(R.string.m_dial));
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(ACCENT);
        fab.setBackground(g);
        fab.setTextColor(ON_ACCENT);
        fab.setElevation(dp(4));
        fab.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openDial(null, null);
            }
        });
        return fab;
    }

    /** つなぐ先（下の帯の 3 つ目・見るだけ）: 受け手は組んだ回線とつながり、回線役は繋ぐ先と届くか。足す・直すは ⚙（11/23 の決め）。 */
    private View buildLinks() {
        LinearLayout c = card(s(R.string.m_tab_links), null);
        linksBox = new LinearLayout(this);
        linksBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(linksBox);
        TextView go = text(s(R.string.m_links_edit), T_BODY, ACCENT_TEXT);
        go.setMinHeight(dp(SET_ROW_H));
        go.setGravity(Gravity.CENTER_VERTICAL);
        go.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prepSettings();
                showSettings(true);
                Grp g = lineRole ? pcGrp : recvGrp;
                if (g == null) return;
                if (pageMode) openGroupPage(g, false);
                else g.open(true);
            }
        });
        Press.on(go);
        c.addView(go, new LinearLayout.LayoutParams(-1, -2));
        drawLinks();
        return c;
    }

    private void drawLinks() {
        if (linksBox == null) return;
        linksBox.removeAllViews();
        int n = 0;
        if (lineRole) {
            for (Pc p : Store.pcs(this)) {
                if (linksBox.getChildCount() > 0) linksBox.addView(listDivider(0));
                String r = reach.get(p.fp);
                String rt = reachText(r);
                int rc = reachColor(r);
                linksBox.addView(line(p.name, pcKind(p), "", rc, null, rt.isEmpty() ? null : statusPill(rt, rc), null));
                n++;
            }
        }
        if (Recv.enabled(this) || !lineRole) {
            String st = Recv.state(this);
            boolean up = Recv.enabled(this) && (Recv.UP.equals(st) || Recv.DIRECT.equals(st));
            for (Line l : Recv.lines(this)) {
                if (linksBox.getChildCount() > 0) linksBox.addView(listDivider(0));
                boolean ringOk = up && l.ring;
                String lbl = !l.ring ? s(R.string.m_ring_off) : up ? s(R.string.m_reach_ok) : s(R.string.m_reach_no);
                int col = ringOk ? GOOD_TEXT : MUTED;
                linksBox.addView(line(l.name, s(l.direct ? R.string.m_kind_line_direct : R.string.m_kind_line_relay),
                        "", col, null, statusPill(lbl, col), null));
                n++;
            }
        }
        if (n == 0) {
            TextView t = text(s(R.string.m_links_none), T_SMALL, MUTED);
            t.setLineSpacing(0, LEADING);
            linksBox.addView(t);
        }
    }

    /** 「用意」の足りない物の数（Android が答えを読める物だけ）。 */
    private int recvMissing() {
        int n = 0;
        for (Recv.Check k : Recv.checks(this)) if (k.known && !k.done) n++;
        return n;
    }

    private void drawRecv() {
        drawHist();   // 入り切り・着信の終わり（Recv.changed）で一緒に描き直す
        boolean on = Recv.enabled(this);
        if (recvToggle != null) recvToggle.setChecked(on);
        drawRecvBar();
        drawBand();
        // かける入口（受けるが切の電話では出さない・かけられない時は薄く＝押すと訳・PLAN の 1）
        boolean can = !dialLines().isEmpty();
        if (dialRow != null) {
            show(dialRow, on);
            dialRow.setAlpha(can ? 1f : 0.45f);
        }
        if (home != null) {
            home.fabState(on, can);
            home.navState(Layouts.T_DIAL, on, can);
            // 監査 1 巡目: かけられなくなった（受けるを切った・回線が許しを外した）のに「かける」の中身が出たままにしない
            if (home.hasTabs() && Layouts.T_DIAL.equals(home.tab()) && (!on || !can)) home.showTab(Layouts.T_HISTORY);
        }
        Recv.syncDialEntry(this);   // 選んだ文字・共有の「つむぎでかける」は、かけられる回線がある時だけ出す
    }

    /** 入り切り。初めて入にした時は、マイクと知らせの許しをその場で求める。 */
    private void setRecv(boolean on) {
        Recv.setEnabled(this, on);
        if (lineRole) LineWait.ensure(this, LineWait.REWIRE);   // 受け手の役が入の電話では回線の待ちは止める（同じ宛先で追い出し合う）
        if (on) {
            List<String> ask = new ArrayList<>();
            if (!has(Manifest.permission.RECORD_AUDIO)) ask.add(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) ask.add(Manifest.permission.POST_NOTIFICATIONS);
            if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), REQ_RECV);
            else askBattery();
        }
        drawRecv();
        drawSetRecv();
        drawSummaries();
    }

    /**
     * Android 12 以上は、電池の最適化から外していないと、殺された後に裏から待ち受けを起こせない（戻れない）＝入にした時にその場で求める。
     * 断られても入のまま（札に赤で「止まる事があります」）。
     */
    private void askBattery() {
        if (Build.VERSION.SDK_INT < 31 || !Recv.enabled(this) || Recv.batteryOk(this)) return;
        try {
            startActivity(Recv.batteryAsk(this));
        } catch (ActivityNotFoundException | SecurityException e) {
            note(s(R.string.m_battery_cant_open, app()));
        }
    }

    // ---- QR を出す頁（回線の電話に足す・全面の頁・右から・左上 ✕）

    private FrameLayout buildPairPage() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(ground());
        f.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Button close = smallButton("✕");
        close.setContentDescription(s(R.string.m_close));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closePair(true);
            }
        });
        head.addView(close, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(s(R.string.m_pair_title), T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        TextView help = text(s(R.string.m_pair_help, app()), T_SMALL, MUTED);
        help.setLineSpacing(0, LEADING);
        help.setPadding(dp(PAD), 0, dp(PAD), dp(GAP_S));
        col.addView(help);
        // 0.5.9 ②: 繋ぎ方（中継ごし＝今まで通り／直に＝中継を使わない・この端末が許可した Wi-Fi で待つ）。押すと QR を出し直す
        pairMode = smallButton("");
        pairMode.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pairDirectWant = !pairDirectWant;
                startPair();
            }
        });
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2);
        ml.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(pairMode, ml);
        pairImg = new ImageView(this);
        pairImg.setContentDescription(s(R.string.m_pair_qr));
        int px = qrPx();
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(px, px);
        il.gravity = Gravity.CENTER_HORIZONTAL;
        il.topMargin = dp(GAP_S);
        col.addView(pairImg, il);
        pairLeft = text("", T_BODY, FG);
        pairLeft.setLines(1);
        pairLeft.setGravity(Gravity.CENTER_HORIZONTAL);
        pairLeft.setPadding(dp(PAD), dp(GAP), dp(PAD), 0);
        col.addView(pairLeft, new LinearLayout.LayoutParams(-1, -2));
        pairAgain = smallButton(s(R.string.m_pair_again));
        pairAgain.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startPair();
            }
        });
        pairAgain.setVisibility(View.INVISIBLE);   // 時間が切れた時だけ（場所は取っておく）
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        al.gravity = Gravity.CENTER_HORIZONTAL;
        al.topMargin = dp(GAP_S);
        col.addView(pairAgain, al);
        return f;
    }

    /** QR の大きさ（画面の幅から余白を引いて・大きすぎない）。描いた絵を縮めない＝ぼけない。 */
    private int qrPx() {
        int w = getResources().getDisplayMetrics().widthPixels - dp(PAD * 2 + 16);
        return Math.max(dp(200), Math.min(w, dp(340)));
    }

    /** QR の絵（白い地に黒・周りに 4 升の余白）。色は QR の決まり（読み取り機が読める形）なので Tokens から取らない。 */
    private Bitmap qrBitmap(String s, int px) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.MARGIN, 4);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            BitMatrix m = new QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, px, px, hints);
            int w = m.getWidth(), hh = m.getHeight();
            int[] p = new int[w * hh];
            for (int y = 0; y < hh; y++) for (int x = 0; x < w; x++) p[y * w + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            return Bitmap.createBitmap(p, w, hh, Bitmap.Config.ARGB_8888);
        } catch (WriterException | IllegalArgumentException e) {
            return null;
        }
    }

    private void openPair() {
        if (Sheet.isOpen(pairPage)) return;
        if (!startPair()) return;
        front(pairPage);
        Sheet.show(pairPage, true);
    }

    /** 0.5.9 ②: 足す時の繋ぎ方（true＝直に・既定は中継ごし）と、その切り替えの釦。 */
    private boolean pairDirectWant;
    private Button pairMode;

    /** 合言葉を開いて QR を描く（5 分）。 */
    private boolean startPair() {
        // 0.5.11: 中継の住所が無い（公開の組み方の既定）＝どちらの QR も載せる中継が無い（直の QR も予備の中継を載せる）＝訳を出して止める
        if (Recv.relayHosts(this).length == 0) {
            note(s(R.string.m_pair_no_relay_host));
            return false;
        }
        String t = Recv.openPair(this, pairDirectWant);
        if (t == null && pairDirectWant) {
            // 直に待てる住所が無い（許可した Wi-Fi・Tailscale に居ない）＝中継ごしの QR に戻す
            note(s(R.string.m_pair_no_direct));
            pairDirectWant = false;
            t = Recv.openPair(this, false);
        }
        if (pairMode != null) pairMode.setText(pairDirectWant ? s(R.string.m_pair_mode_direct) : s(R.string.m_pair_mode_relay));
        Bitmap b = t != null ? qrBitmap(t, qrPx()) : null;
        if (b == null) {
            Recv.closePair(this);
            note(s(R.string.m_pair_qr_failed));
            return false;
        }
        pairImg.setImageBitmap(b);
        pairImg.setAlpha(1f);
        pairUntil = SystemClock.elapsedRealtime() + PairCode.LIFE_MS;
        pairCount = Recv.lines(this).size();
        pairAgain.setVisibility(View.INVISIBLE);
        h.removeCallbacks(pairTick);
        h.post(pairTick);
        return true;
    }

    private final Runnable pairTick = new Runnable() {
        public void run() {
            long left = pairUntil - SystemClock.elapsedRealtime();
            if (left <= 0) {
                Recv.closePair(MainActivity.this);
                pairImg.setAlpha(0.12f);
                pairLeft.setText(s(R.string.m_pair_expired));
                pairAgain.setVisibility(View.VISIBLE);
                return;
            }
            long s = (left + 999) / 1000;
            pairLeft.setText(s(R.string.m_pair_left, s / 60, s % 60));
            h.postDelayed(this, 500);
        }
    };

    /** 回線が足された（受け手の一覧が増えた）＝頁を閉じて下の札で知らせる。 */
    private void pairedYet() {
        if (pairPage == null || !Sheet.isOpen(pairPage)) return;
        List<Line> lines = Recv.lines(this);
        if (lines.size() <= pairCount) return;
        String name = lines.get(lines.size() - 1).name;
        closePair(true);
        note(s(R.string.m_added, name));
    }

    private void closePair(boolean slide) {
        h.removeCallbacks(pairTick);
        Recv.closePair(this);   // 閉じたら合言葉は使えない
        if (pairPage == null || !Sheet.isOpen(pairPage)) return;
        if (slide) Sheet.show(pairPage, false);
        else Sheet.set(pairPage, false);
        pairImg.setImageBitmap(null);
        placeDock(false);
    }

    // ---- かける（0.4b・受け手からいつでもかける・設計メモ（非公開） の 3・6 の①②・7 の受け手の側）
    // 同じ画面の全面の頁（右から・左上の ✕）。番号を打つ・連絡先を名前で探す・着信の記録から。押すと確かめの欄（相手・番号・回線・通話料）→［かける］。
    // 鍵を開けた状態でだけ開ける（この画面は鍵の上に出ない）。番号の決まりは回線が確かめる（ここで見るのは案内のためだけ）。

    /** かけられる回線（回線が宛先と許しを伝えた物）。 */
    private List<Line> dialLines() {
        List<Line> out = new ArrayList<>();
        if (!Recv.enabled(this)) return out;
        for (Line l : Recv.lines(this)) if (l.canDial()) out.add(l);
        return out;
    }

    private FrameLayout buildDialPage() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(ground());
        f.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Button close = smallButton("✕");
        close.setContentDescription(s(R.string.m_close));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (dialCheck.getVisibility() == View.VISIBLE) hideCheck();
                else closeDial(true);
            }
        });
        head.addView(close, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(s(R.string.m_dial), T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        ScrollView sv = new ScrollView(this);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        // 2026-11-28: 下の帯（nav）の並びでは、この中身を「かける」の中身に付け替える（右からの頁は使わない・余白は帯の側）
        boolean inTab = layout.tabs != null;
        inner.setPadding(inTab ? 0 : dp(PAD), inTab ? dp(GAP_S) : 0, inTab ? 0 : dp(PAD), dp(PAD));
        if (!inTab) sv.addView(inner, maxScrollLp());
        dialContent = inner;
        // 回線と、届くか（場所は2行取っておく＝字が替わっても下が動かない）
        // 2026-11-28: 英語は長い＝回線は 2 行・届くかは 3 行の場所を取っておく（字が替わっても下が動かない・…で詰めない）
        dialLineText = text("", T_SMALL, MUTED);
        dialLineText.setLines(2);
        inner.addView(dialLineText);
        dialReach = text("", T_SMALL, MUTED);
        dialReach.setLines(3);
        inner.addView(dialReach);
        // ---- 選ぶ欄
        dialBody = new LinearLayout(this);
        dialBody.setOrientation(LinearLayout.VERTICAL);
        inner.addView(dialBody);
        LinearLayout numCard = card(s(R.string.m_dial_number), null);
        LinearLayout nr = row();
        dialNum = edit("");
        dialNum.setHint(s(R.string.m_dial_number_hint));   // 0.5.11: 番号の形の例を書かない（公開用の写しに電話番号の形を残さない）
        dialNum.setInputType(InputType.TYPE_CLASS_PHONE);
        nr.addView(dialNum, new LinearLayout.LayoutParams(0, -2, 1));
        Button next = smallButton(s(R.string.m_next));
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String n = dialNum.getText().toString().trim();
                if (n.isEmpty()) {
                    note(s(R.string.m_dial_number_empty));
                    return;
                }
                hideKeyboard();
                showCheck(null, n, "");
            }
        });
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        nl.leftMargin = dp(GAP_S);
        nr.addView(next, nl);
        numCard.addView(nr);
        dialBody.addView(numCard);
        LinearLayout findCard = card(s(R.string.m_dial_contacts), null);
        Button pickContact = smallButton(s(R.string.m_dial_pick_contact));
        pickContact.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                hideKeyboard();
                Intent i = new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI);
                try {
                    startActivityForResult(i, REQ_PICK_CONTACT);
                } catch (ActivityNotFoundException e) {
                    note(s(R.string.m_contacts_picker_none));
                }
            }
        });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
        pl.bottomMargin = dp(GAP_S);
        findCard.addView(pickContact, pl);
        dialFind = edit("");
        dialFind.setHint(s(R.string.m_dial_find_hint));
        dialFind.setInputType(InputType.TYPE_CLASS_TEXT);
        dialFind.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(android.text.Editable s) {
                findContacts(s.toString().trim());
            }
        });
        dialFind.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has && !has(Manifest.permission.READ_CONTACTS)) requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS);
            }
        });
        findCard.addView(dialFind, new LinearLayout.LayoutParams(-1, -2));
        dialFound = new LinearLayout(this);
        dialFound.setOrientation(LinearLayout.VERTICAL);
        findCard.addView(dialFound);
        dialBody.addView(findCard);
        LinearLayout histC = card(s(R.string.m_dial_from_history), null);
        dialHist = new LinearLayout(this);
        dialHist.setOrientation(LinearLayout.VERTICAL);
        histC.addView(dialHist);
        dialBody.addView(histC);
        // ---- 確かめの欄（選んだら選ぶ欄と入れ替わる）
        dialCheck = card(s(R.string.m_check_title), null);
        chkWho = text("", T_HEADING, FG);
        chkWho.setTypeface(Style.bold());
        chkWho.setPadding(0, dp(GAP_S), 0, 0);
        dialCheck.addView(chkWho);
        chkNum = text("", T_BODY, FG);
        dialCheck.addView(chkNum);
        chkLine = text("", T_SMALL, MUTED);
        chkLine.setPadding(0, dp(6), 0, 0);
        dialCheck.addView(chkLine);
        chkNote = text("", T_SMALL, HOT_TEXT);
        chkNote.setLineSpacing(0, LEADING);
        chkNote.setPadding(0, dp(6), 0, dp(6));
        dialCheck.addView(chkNote);
        TextView money = text(Words.outMoney(), T_SMALL, MUTED);
        money.setLineSpacing(0, LEADING);
        dialCheck.addView(money);
        LinearLayout br = row();
        br.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        br.setPadding(0, dp(GAP), 0, 0);
        Button back = smallButton(s(R.string.m_cancel));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                hideCheck();
            }
        });
        br.addView(back, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        chkGo = smallButton(s(R.string.m_dial_go));
        chkGo.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                goDial();
            }
        });
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        gl.leftMargin = dp(GAP_S);
        br.addView(chkGo, gl);
        dialCheck.addView(br);
        dialCheck.setVisibility(View.GONE);
        inner.addView(dialCheck);
        return f;
    }

    /** かけられない訳（下の札に出す）。 */
    private String dialWhyNot() {
        return Recv.enabled(this) ? s(R.string.m_dial_not_allowed) : s(R.string.m_dial_need_recv);
    }

    /**
     * かける頁を開く。num が来ていれば（共有・選んだ文字から）すぐ確かめの欄（どの並びでも確かめの欄を通らずにはかからない）。
     * 下の帯（nav）の並びは「かける」の中身へ替える・ほかは右からの頁。
     */
    private void openDial(String num, String name) {
        if (!prepDial(num, name)) return;
        if (home.hasTabs()) {
            dialPrepped = true;
            home.showTab(Layouts.T_DIAL);
        } else if (!Sheet.isOpen(dialPage)) {
            front(dialPage);
            Sheet.show(dialPage, true);
        }
    }

    /** openDial が中身を用意したので、帯の「かける」に替えた時に用意し直さない（確かめの欄を消さない）。 */
    private boolean dialPrepped;

    /** かける中身を今の回線で用意する（かけられなければ訳を下の札に出して false）。 */
    private boolean prepDial(String num, String name) {
        if (dialPrepped) {
            dialPrepped = false;
            return true;
        }
        List<Line> ls = dialLines();
        if (ls.isEmpty()) {
            note(dialWhyNot());
            return false;
        }
        if (dialLine == null || !ls.contains(dialLine)) dialLine = ls.get(0);
        dialLineText.setText(s(R.string.m_dial_line, dialLine.name));
        dialReach.setText(s(R.string.m_dial_reach_wait));
        dialReach.setTextColor(MUTED);
        checkReach(dialLine);
        drawDialHist();
        findContacts(dialFind.getText().toString().trim());
        if (num != null) showCheck(null, num, name == null ? "" : name);
        else hideCheck();
        return true;
    }

    private void closeDial(boolean slide) {
        hideKeyboard();
        if (home != null && home.hasTabs()) {
            if (Layouts.T_DIAL.equals(home.tab())) home.showTab(Layouts.T_HISTORY);
            return;
        }
        if (dialPage == null || !Sheet.isOpen(dialPage)) return;
        if (slide) Sheet.show(dialPage, false);
        else Sheet.set(dialPage, false);
        placeDock(false);
    }

    /** 回線が中継に待っているか（W・回線は起こさない）。 */
    private void checkReach(final Line l) {
        final String[] hosts = Recv.dialHosts(this);
        new Thread(new Runnable() {
            public void run() {
                String t;
                boolean ok = false;
                try {
                    ok = io.github.kobaaiapps.tsumugi.core.RecvLink.waiting(hosts, Relay.PORT, l.fp, 3000);
                    t = ok ? s(R.string.m_dial_reach_ok) : Words.outOffline();
                } catch (IOException e) {
                    t = s(R.string.m_dial_reach_far);
                }
                final String ft = t;
                final boolean fo = ok;
                h.post(new Runnable() {
                    public void run() {
                        if (dialLine != l) return;
                        dialReach.setText(ft);
                        dialReach.setTextColor(fo ? GOOD_TEXT : HOT_TEXT);
                    }
                });
            }
        }, "dial-reach").start();
    }

    /** 着信の記録（この端末の履歴のうち、印のある 24 時間の内の行・その回線の物だけ）。 */
    private void drawDialHist() {
        dialHist.removeAllViews();
        SimpleDateFormat f = new SimpleDateFormat("M/d HH:mm", Locale.JAPAN);
        long now = System.currentTimeMillis();
        int n = 0;
        for (String j : Recv.history(this)) {
            final Map<String, Object> m = History.read(j);
            if (!History.redialable(m, now) || dialLine == null || !Json.str(m, "l").equals(dialLine.dev)) continue;
            final String who = Json.str(m, "who");
            LinearLayout r = fixedName(line(who.isEmpty() ? s(R.string.m_incoming) : Words.whoShow(who), f.format(new Date(Json.num(m, "at", 0))),
                    s(R.string.m_call_back_row), ACCENT_TEXT), fixedWho(who));
            r.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
            r.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    showCheck(Json.str(m, "c"), null, who);
                }
            });
            Press.on(r);
            dialHist.addView(r);
            if (++n >= 10) break;
        }
        if (n == 0) dialHist.addView(text(s(R.string.m_dial_history_none), T_SMALL, MUTED));
    }

    /** 連絡先を名前で探す（この端末の連絡先・許しが無ければ案内だけ）。 */
    private void findContacts(String q) {
        dialFound.removeAllViews();
        if (!has(Manifest.permission.READ_CONTACTS)) {
            TextView t = text(s(R.string.m_contacts_no_perm), T_SMALL, MUTED);
            t.setMinHeight(dp(SET_ROW_H));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS);
                }
            });
            dialFound.addView(t);
            return;
        }
        if (q.isEmpty()) return;
        int n = 0;
        try {
            // 0.5.13（2(a)）: 候補は core/ContactPick（WhatsApp 等アプリのアカウントの行を外す・同じ人の同じ番号を 1 行に・使うアカウント＝既定は全部）。
            // 見え方（名前・番号・›）は今のまま（アカウントの印は画面の作り直しの時）
            for (io.github.kobaaiapps.tsumugi.core.ContactPick.Cand cand : Book.find(this, q, Store.bookUse(this), 20, Book.ANY)) {
                final String name = cand.name;
                final String num = cand.number;
                if (num.isEmpty()) continue;
                LinearLayout r = line(name.isEmpty() ? num : name, num, "›", MUTED);
                r.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
                r.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        hideKeyboard();
                        showCheck(null, num, name);
                    }
                });
                Press.on(r);
                dialFound.addView(r);
                n++;
            }
        } catch (RuntimeException e) {
            dialFound.addView(text(s(R.string.m_contacts_cant_read), T_SMALL, MUTED));
            return;
        }
        if (n == 0) dialFound.addView(text(s(R.string.m_contacts_none), T_SMALL, MUTED));
    }

    /**
     * 確かめの欄（相手・番号・回線・通話料）。call＝履歴の行の印（番号は回線の控え＝ここでは番号を出さない）・num＝番号（打った・連絡先・共有）。
     * 番号の形は DialRule で先に見て、通らない番号は訳を出して［かける］を押せなくする（最後に確かめるのは回線）。
     */
    private void showCheck(String call, String num, String name) {
        chkCall = call;
        chkNumber = num;
        chkName = Words.nameOnly(name);   // 名前の無い連絡先は名前が番号そのもの＝送らない（回線の記録に番号を残さない）
        boolean ok = true;
        String warn = "";
        if (call == null) {
            io.github.kobaaiapps.tsumugi.core.DialRule.Result r = io.github.kobaaiapps.tsumugi.core.DialRule.check(num == null ? "" : num);
            ok = r.ok();
            warn = !r.ok() ? Words.dialRefused(r.why) : r.toll ? Words.toll() : "";
            chkNum.setText(num);
        } else {
            chkNum.setText(s(R.string.m_check_from_history));
        }
        chkWho.setText(chkName.isEmpty() ? (num != null ? num : s(R.string.m_incoming)) : Words.whoShow(chkName));
        chkLine.setText(s(R.string.m_check_line, dialLine != null ? dialLine.name : ""));
        chkNote.setText(warn);
        chkNote.setVisibility(warn.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        chkGo.setEnabled(ok);
        chkGo.setAlpha(ok ? 1f : 0.5f);
        dialBody.setVisibility(View.GONE);
        dialCheck.setVisibility(View.VISIBLE);
    }

    private void hideCheck() {
        dialCheck.setVisibility(View.GONE);
        dialBody.setVisibility(View.VISIBLE);
    }

    /** ［かける］: マイクの許しを確かめてから、発信の画面へ（Call.dialOut）。 */
    private void goDial() {
        if (dialLine == null) return;
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_DIAL_MIC);
            return;
        }
        String err = Recv.dialOut(this, dialLine, chkCall, chkNumber, chkName);
        if (err != null) {
            note(err);
            return;
        }
        hideCheck();
        closeDial(false);
    }

    /** 選んだ文字・共有から開かれた（「つむぎでかける」）。番号を取り出して、かける頁の確かめの欄を開く。 */
    private void dialFromIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        String text = null, name = null;
        if (Intent.ACTION_PROCESS_TEXT.equals(a)) {
            CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            text = t == null ? null : t.toString();
        } else if (Intent.ACTION_SEND.equals(a)) {
            String type = i.getType() == null ? "" : i.getType();
            if (type.contains("vcard")) {
                String[] v = readVcard(i);
                if (v != null) {
                    name = v[0];
                    text = v[1];
                }
            } else {
                CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
                text = t == null ? null : t.toString();
            }
        } else {
            return;
        }
        String num = io.github.kobaaiapps.tsumugi.core.DialRule.pick(text);
        if (num.isEmpty()) {
            note(s(R.string.m_no_number_found));
            return;
        }
        openDial(num, name);
    }

    /** 共有された連絡先（vCard）から名前と最初の電話番号（読めなければ null）。 */
    private String[] readVcard(Intent i) {
        android.net.Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
        // 0.6.5: 読むのは content:// だけ。file:// や、このアプリ自身の provider（authority が自分のパッケージ名の物）は、ほかのアプリに指されても読まない
        if (u != null) {
            String auth = u.getAuthority();
            String pkg = getPackageName();
            if (!"content".equals(u.getScheme()) || auth == null || auth.equals(pkg) || auth.startsWith(pkg + ".")) u = null;
        }
        String body = null;
        if (u != null) {
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                if (in != null) {
                    byte[] b = new byte[16 * 1024];
                    int n = 0, k;
                    while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
                    body = new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        } else {
            CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
            body = t == null ? null : t.toString();
        }
        return body == null ? null : io.github.kobaaiapps.tsumugi.core.DialRule.vcard(body);
    }

    // ---- ⚙（同じ画面の全面の頁・右から滑る・まとまりは見出しで開け閉め）

    private View buildDock() {
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(dp(PAD), 0, dp(PAD), dp(PAD));
        updateBand = text("", T_SMALL, ON_ACCENT);
        updateBand.setPadding(dp(14), dp(10), dp(14), dp(10));
        updateBand.setMinHeight(dp(SET_ROW_H));
        updateBand.setGravity(Gravity.CENTER_VERTICAL);
        updateBand.setVisibility(View.GONE);
        updateBand.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (Update.newer(upInfo, Updater.current(MainActivity.this))) startUpdate();
                else {
                    upErr = null;
                    drawUpdate();
                }
            }
        });
        Press.on(updateBand);
        updateBand.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                fitDock();
            }
        });
        dock.addView(updateBand, new LinearLayout.LayoutParams(-1, -2));
        return dock;
    }

    private FrameLayout buildSettings() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(ground());
        f.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Button back = smallButton(s(R.string.m_back));   // Kit.Pages の一番下の段の字（日本語）は使わない
        back.setContentDescription(s(R.string.m_settings_close));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSettings(false);
            }
        });
        head.addView(back, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(s(R.string.m_settings), T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        ScrollView ss = new ScrollView(this);
        col.addView(ss, new LinearLayout.LayoutParams(-1, 0, 1));
        setBody = new LinearLayout(this);
        setBody.setOrientation(LinearLayout.VERTICAL);
        setBody.setPadding(dp(PAD), 0, dp(PAD), dp(PAD));
        setBottom = setBody.getPaddingBottom();
        ss.addView(setBody, maxScrollLp());
        // まとまりは 回線の役（繋ぐ先・録音と試し）→ この端末で取る → 見た目 → 直してほしい → このアプリ（一番下）。
        // 5 つ以上なら 2 段構成の目次行→頁、4 つ以下ならセクション見出し＋開いた角丸カード（画面の決まり 7本柱）
        boolean[] made = {lineRole, lineRole, true, true, UPDATES, true};
        int count = 0;
        for (boolean m : made) if (m) count++;
        // 2026-12-18（計画 3.4）: 受信端末の設定は親機と同じ「目次＋子ページ」の形（この端末で受信のスイッチは目次の一番上の行・
        // 表示名・受信の準備・接続先の親機は子ページ）＝まとまりが 3 つ増える
        if (!lineRole) count += 2;
        pageMode = lineRole ? count >= 5 : true;
        LinearLayout callCard = pageMode ? addSectionCard(s(lineRole ? R.string.m_set_sec_call : R.string.m_set_sec_recv), true) : null;
        LinearLayout appCard = pageMode ? addSectionCard(s(R.string.m_set_sec_app), false) : null;
        if (made[0]) {
            pcGrp = group(f, callCard, s(R.string.m_targets), KEY_OPEN_PC);
            setPcBox = new LinearLayout(this);
            setPcBox.setOrientation(LinearLayout.VERTICAL);
            pcGrp.body.addView(setPcBox);
            Button add = smallButton(s(R.string.m_qr_add));   // 足すのは ⚙ だけ（表は繋ぐ先とつながるかを見るだけ・11/23）
            add.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    askQr();
                }
            });
            pcGrp.body.addView(add, paddedBtnLp());
        }
        if (made[1]) {
            tryGrp = group(f, callCard, s(R.string.m_grp_try), KEY_OPEN_TRY);
            buildTry(tryGrp.body);
        }
        if (lineRole) {
            recvGrp = group(f, callCard, s(R.string.m_grp_recv), KEY_OPEN_RECV);
            buildSetRecv(recvGrp.body);
        } else {
            setRecvToggle = switchView(Recv.enabled(this));
            callCard.addView(switchRow(s(R.string.m_set_recv_row), s(R.string.m_set_recv_sub), setRecvToggle, 16, new Runnable() {
                public void run() {
                    setRecv(!Recv.enabled(MainActivity.this));
                }
            }), new LinearLayout.LayoutParams(-1, -2));
            nameGrp = group(f, callCard, s(R.string.m_grp_name), KEY_OPEN_NAME);
            buildSetRecvName(nameGrp.body);
            readyGrp = group(f, callCard, s(R.string.m_grp_ready), KEY_OPEN_READY);
            buildSetRecvReady(readyGrp.body);
            recvGrp = group(f, callCard, s(R.string.m_grp_parent), KEY_OPEN_RECV);
            buildSetRecvLines(recvGrp.body);
        }
        lookGrp = group(f, appCard, s(R.string.m_grp_look), KEY_OPEN_LOOK);
        buildLook(lookGrp.body);
        if (made[4]) {
            fbGrp = group(f, appCard, s(R.string.m_grp_fix), KEY_OPEN_FB);
            buildFix(fbGrp.body);
        }
        appGrp = group(f, appCard, s(R.string.m_grp_app), KEY_OPEN_APP);
        buildApp(appGrp.body);
        if (groups.size() != count) android.util.Log.w("Tsumugi", "⚙ のまとまりの数が表と違う: " + groups.size() + "・" + count);
        return f;
    }

    // ---- ⚙ の「見た目」（2026-11-28・PLAN の 2〜4）: 並び（表の並びが全部）・見た目・言語・初めての支度を開く

    private Grp lookGrp;

    private void buildLook(LinearLayout c) {
        c.addView(subHead(s(R.string.m_look_layout)));
        String cur = layout.id;
        LinearLayout tray = new LinearLayout(this);
        tray.setOrientation(LinearLayout.VERTICAL);
        int tp = dp(3);
        tray.setPadding(tp, tp, tp, tp);
        tray.setBackground(SettingsKit.roundRect(this, PAD_BG, LINE, 12f, 1f));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.leftMargin = tl.rightMargin = dp(16);
        tl.bottomMargin = dp(10);
        c.addView(tray, tl);
        for (int i = 0; i < table.layouts.size(); i++) {
            final Layouts.Layout l = table.layouts.get(i);
            boolean on = l.id.equals(cur);
            LinearLayout r = row();
            r.setMinimumHeight(dp(SettingsKit.ROW_MIN_H_DP));
            r.setPadding(dp(12), dp(8), dp(12), dp(8));
            r.setBackground(on
                    ? SettingsKit.roundRect(this, PANEL, CONTROL_LINE, 9f, 1.5f)
                    : SettingsKit.pressable(this, 0x00000000, 0x00000000, PRESSED, CONTROL_LINE, 9f, 0f));
            TextView tv = text(Layouts.title(table, l, hasKey), T_BODY, on ? FG : MUTED);
            if (on) tv.setTypeface(Style.bold());
            r.addView(tv, new LinearLayout.LayoutParams(0, -2, 1));
            if (on) {
                TextView chk = text("✓", T_BODY, ACCENT_TEXT);
                chk.setTypeface(Style.bold());
                chk.setPadding(dp(8), 0, 0, 0);
                r.addView(chk);
            } else {
                Press.on(r);
                r.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        Looks.chooseLayout(MainActivity.this, l.id);
                        recreate();
                    }
                });
            }
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) rl.topMargin = dp(2);
            tray.addView(r, rl);
        }

        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_look_look)));
        String look = Looks.chosen(this);
        String[] lookLabels = {s(R.string.m_look_material), s(R.string.m_look_washi), s(R.string.m_look_dark)};
        int lookIdx = 1;
        for (int i = 0; i < Looks.ALL.length; i++) if (Looks.ALL[i].equals(look)) lookIdx = i;
        LinearLayout lookSeg = SettingsKit.segmented(this, lookLabels, lookIdx, PANEL, PAD_BG, LINE, CONTROL_LINE, PRESSED, ACCENT, FG, MUTED,
                T_SMALL, Style.regular(), Style.bold(), new SettingsKit.SegmentListener() {
                    public void onSelect(int index) {
                        if (index >= 0 && index < Looks.ALL.length && !Looks.ALL[index].equals(Looks.chosen(MainActivity.this))) {
                            Looks.choose(MainActivity.this, Looks.ALL[index]);
                            recreate();
                        }
                    }
                });
        tallSegments(lookSeg, 48);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.leftMargin = sl.rightMargin = dp(16);
        sl.bottomMargin = dp(10);
        c.addView(lookSeg, sl);

        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_look_lang)));
        String lang = Lang.chosen(this);
        final String[] tags = {Lang.AUTO, Lang.JA, Lang.EN};
        String[] langLabels = {s(R.string.m_lang_auto), s(R.string.m_lang_ja_endonym), s(R.string.m_lang_en_endonym)};
        int langIdx = 0;
        for (int i = 0; i < tags.length; i++) if (tags[i].equals(lang)) langIdx = i;
        LinearLayout langSeg = SettingsKit.segmented(this, langLabels, langIdx, PANEL, PAD_BG, LINE, CONTROL_LINE, PRESSED, ACCENT, FG, MUTED,
                T_SMALL, Style.regular(), Style.bold(), new SettingsKit.SegmentListener() {
                    public void onSelect(int index) {
                        if (index >= 0 && index < tags.length && !tags[index].equals(Lang.chosen(MainActivity.this))) {
                            Lang.choose(MainActivity.this, tags[index]);
                            if (!io.github.kobaaiapps.tsumugi.recv.Ver.appLocales()) recreate();   // 13 以上は Android が作り直す
                        }
                    }
                });
        tallSegments(langSeg, 48);
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.leftMargin = ll.rightMargin = dp(16);
        ll.bottomMargin = dp(10);
        c.addView(langSeg, ll);

        c.addView(SettingsKit.divider(this, LINE));
        TextView open = text(s(R.string.m_setup_open), T_BODY, ACCENT_TEXT);
        open.setMinHeight(dp(SettingsKit.ROW_MIN_H_DP));
        open.setPadding(dp(16), dp(8), dp(16), dp(8));
        open.setGravity(Gravity.CENTER_VERTICAL);
        open.setBackground(SettingsKit.pressable(this, 0x00000000, 0x00000000, PRESSED, ACCENT, Math.min(RADIUS, 12), 0f));
        open.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSetup(true, true);
            }
        });
        Press.on(open);
        c.addView(open, new LinearLayout.LayoutParams(-1, -2));
    }

    // ---- 初めての支度（案 10・PLAN の 5）: 全面の頁（右から・左上 ✕＝あとで）。済んだかは今の点検の結果から（覚えるのは「見た」と「どちらの段か」だけ）

    private LinearLayout setupSteps;
    private TextView setupDone;
    private FrameLayout roleWrap;
    private int roleDrawn = -1;

    /** 自分で開くのは、まだ何も始めていない電話だけ（一度も見ていない・繋ぐ先も組んだ回線も無い・受けるが切）。どれも手元の値＝待たない。 */
    private boolean setupFirstTime() {
        return !prefs().getBoolean(KEY_SETUP_SEEN, false) && Store.pcs(this).isEmpty() && Recv.lines(this).isEmpty() && !Recv.enabled(this);
    }

    /** 頁に出す段（受け手／回線の電話）。回線の電話は Android 14 以上だけ（通話の音の部品）。lineRole() と係の動きには効かない。 */
    private boolean setupLine() {
        if (Build.VERSION.SDK_INT < 34) return false;
        String r = prefs().getString(KEY_SETUP_ROLE, "");
        return r.isEmpty() ? lineRole : r.equals("line");
    }

    private FrameLayout buildSetupPage() {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(ground());
        f.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        f.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Button close = smallButton("✕");
        close.setContentDescription(s(R.string.m_su_later));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSetup(false, true);
            }
        });
        head.addView(close, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(s(R.string.m_su_title, app()), T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        ScrollView sv = new ScrollView(this);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(PAD), 0, dp(PAD), dp(PAD));
        sv.addView(inner, maxScrollLp());
        TextView lead = text(s(R.string.m_su_lead), T_SMALL, MUTED);
        lead.setLineSpacing(0, LEADING);
        inner.addView(lead);
        if (Build.VERSION.SDK_INT >= 34) {   // 役の選び（頁に出す段だけ）。窪み枠セグメント選択
            TextView rh = subHead(s(R.string.m_su_role));
            rh.setPadding(dp(4), dp(GAP), dp(4), dp(6));
            inner.addView(rh);
            roleWrap = new FrameLayout(this);
            inner.addView(roleWrap, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout card = SettingsKit.cardBox(this, PANEL, LINE);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = dp(GAP_S);
        inner.addView(card, cl);
        setupSteps = card;
        setupDone = text(s(R.string.m_su_done), T_BODY, ACCENT_TEXT);
        setupDone.setMinHeight(dp(SET_ROW_H));
        setupDone.setGravity(Gravity.CENTER_VERTICAL);
        setupDone.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
        setupDone.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSetup(false, true);
            }
        });
        Press.on(setupDone);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, -2);
        dl.topMargin = dp(GAP_S);
        inner.addView(setupDone, dl);
        return f;
    }

    /** 1 つの段: 済んだか（今の点検の結果）・字・押す釦（今の段だけ）。 */
    private static final class Step {
        final boolean done;
        final String title, sub, act;
        final Runnable go;

        Step(boolean done, String title, String sub, String act, Runnable go) {
            this.done = done;
            this.title = title;
            this.sub = sub;
            this.act = act;
            this.go = go;
        }
    }

    private Recv.Check check(String key) {
        for (Recv.Check k : Recv.checks(this)) if (k.key.equals(key)) return k;
        return null;
    }

    private boolean checkDone(String key) {
        Recv.Check k = check(key);
        return k == null || k.done;
    }

    private void fixKey(String key) {
        Recv.Check k = check(key);
        if (k != null) fixCheck(k);
    }

    private List<Step> setupStepsNow() {
        List<Step> out = new ArrayList<>();
        if (setupLine()) {
            boolean installed;
            try {
                getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
                installed = true;
            } catch (PackageManager.NameNotFoundException e) {
                installed = false;
            }
            out.add(new Step(installed, s(R.string.m_su_shizuku), s(R.string.m_su_shizuku_sub), s(R.string.m_su_shizuku_go), new Runnable() {
                public void run() {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://shizuku.rikka.app/download/")));
                    } catch (ActivityNotFoundException e) {
                        note(s(R.string.m_su_no_browser));
                    }
                }
            }));
            out.add(new Step(Shell.running(), s(R.string.m_su_adb), s(R.string.m_su_adb_sub), s(R.string.m_su_adb_go), new Runnable() {
                public void run() {
                    Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                    try {
                        if (i != null) startActivity(i);
                        else note(s(R.string.m_shizuku_missing));
                    } catch (ActivityNotFoundException e) {
                        note(s(R.string.m_shizuku_cant_open));
                    }
                }
            }));
            boolean grant = Shell.granted();
            boolean ready = Words.setupStep(Shell.running(), grant, has(Manifest.permission.READ_PHONE_STATE)) == Words.READY;
            out.add(new Step(ready, s(R.string.m_su_perm), s(R.string.m_su_perm_sub), s(R.string.m_su_perm_go), new Runnable() {
                public void run() {
                    if (!Shell.granted()) askShizuku();
                    else requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
                            Manifest.permission.READ_CONTACTS}, REQ_PHONE);
                }
            }));
            int n = Store.pcs(this).size();
            out.add(new Step(n > 0, s(R.string.m_su_targets), n > 0 ? Txt.n("m_su_targets_n", n) : s(R.string.m_su_targets_sub),
                    s(R.string.m_qr_add), new Runnable() {
                public void run() {
                    askQr();
                }
            }));
            return out;
        }
        List<Line> ls = Recv.lines(this);
        out.add(new Step(!ls.isEmpty(), s(R.string.m_su_pair), ls.isEmpty() ? s(R.string.m_su_pair_sub) : s(R.string.m_su_pair_done, ls.get(0).name),
                s(R.string.m_su_pair_go), new Runnable() {
            public void run() {
                if (!Recv.enabled(MainActivity.this)) setRecv(true);
                openPair();
            }
        }));
        out.add(new Step(checkDone("notif") && checkDone("full"), s(R.string.m_su_notif), s(R.string.m_su_notif_sub), s(R.string.m_su_fix),
                new Runnable() {
            public void run() {
                fixKey(!checkDone("notif") ? "notif" : "full");
            }
        }));
        out.add(new Step(checkDone("mic"), s(R.string.m_su_mic), s(R.string.m_su_mic_sub), s(R.string.m_su_fix), new Runnable() {
            public void run() {
                fixKey("mic");
            }
        }));
        out.add(new Step(checkDone("battery"), s(R.string.m_su_battery), s(R.string.m_su_battery_sub), s(R.string.m_su_fix), new Runnable() {
            public void run() {
                fixKey("battery");
            }
        }));
        out.add(new Step(!Recv.history(this).isEmpty(), s(R.string.m_su_try), s(R.string.m_su_try_sub), null, null));
        return out;
    }

    /** 段を今の点検の結果で描き直す（開いている時だけ）。 */
    private void drawSetup() {
        if (setupPage == null || setupSteps == null || !Sheet.isOpen(setupPage)) return;
        boolean line = setupLine();
        if (roleWrap != null && roleDrawn != (line ? 1 : 0)) {
            roleDrawn = line ? 1 : 0;
            roleWrap.removeAllViews();
            String[] roleLabels = {s(R.string.m_su_role_recv), s(R.string.m_su_role_line)};
            LinearLayout seg = SettingsKit.segmented(this, roleLabels, roleDrawn, PANEL, PAD_BG, LINE, CONTROL_LINE, PRESSED, ACCENT, FG, MUTED,
                    T_SMALL, Style.regular(), Style.bold(), new SettingsKit.SegmentListener() {
                        public void onSelect(int index) {
                            prefs().edit().putString(KEY_SETUP_ROLE, index == 1 ? "line" : "recv").apply();
                            roleDrawn = index;
                            drawSetup();
                        }
                    });
            tallSegments(seg, 48);
            roleWrap.addView(seg, new FrameLayout.LayoutParams(-1, -2));
        }
        setupSteps.removeAllViews();
        List<Step> steps = setupStepsNow();
        boolean first = true, all = true;
        int i = 0;
        for (final Step st : steps) {
            if (i > 0) setupSteps.addView(SettingsKit.divider(this, LINE));
            i++;
            LinearLayout r = row();
            r.setMinimumHeight(dp(SET_ROW_H + 8));
            r.setPadding(dp(16), dp(8), dp(16), dp(8));
            TextView num = text(st.done ? "✓" : String.valueOf(i), T_SMALL, st.done ? io.github.kobaaiapps.style.Tokens.ON_STATUS : FG);   // 済んだ丸＝成功の帯＋白い字
            num.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(st.done ? GOOD : PAD_BG);
            g.setStroke(dp(STROKE), st.done ? GOOD : !st.done && first ? ACCENT : CONTROL_LINE);
            num.setBackground(g);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(dp(32), dp(32));
            nl.rightMargin = dp(12);
            r.addView(num, nl);
            LinearLayout tx = new LinearLayout(this);
            tx.setOrientation(LinearLayout.VERTICAL);
            TextView t = text(st.title, T_BODY, FG);
            t.setTypeface(st.done || !first ? Style.regular() : Style.bold());
            tx.addView(t);
            TextView sub = text(st.done ? s(R.string.m_su_step_done) : st.sub, T_SMALL, st.done ? GOOD_TEXT : MUTED);
            sub.setLineSpacing(0, LEADING);
            tx.addView(sub);
            r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
            if (!st.done && first && st.go != null) {   // 今の段だけ釦（今ある道を呼ぶだけ）
                Button b = smallButton(st.act);
                b.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        st.go.run();
                    }
                });
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2);
                bl.leftMargin = dp(8);
                r.addView(b, bl);
            }
            if (!st.done) {
                all = false;
                first = false;
            }
            setupSteps.addView(r, new LinearLayout.LayoutParams(-1, -2));
        }
        setupDone.setText(all ? s(R.string.m_su_done) : s(R.string.m_su_later_row));
    }

    /** 支度の頁を出す・閉じる（閉じたら「見た」を覚える＝もう自分では開かない・⚙ ›「見た目」からは何度でも）。 */
    private void showSetup(boolean on, boolean slide) {
        if (setupPage == null) return;
        if (on) {
            front(setupPage);
            if (slide) Sheet.show(setupPage, true);
            else Sheet.set(setupPage, true);
            drawSetup();
        } else {
            prefs().edit().putBoolean(KEY_SETUP_SEEN, true).apply();
            if (!Sheet.isOpen(setupPage)) return;
            if (slide) Sheet.show(setupPage, false);
            else Sheet.set(setupPage, false);
            placeDock(false);
        }
    }

    // ---- 試験の口（試験用に組んだ版だけ・recv/RecvTestReceiver から・PLAN の 6）。本番の版は bad:not-test-build

    /**
     * ui＝v「layout=1,look=material,lang=en,setup=seen」で並び・見た目・言語・支度を見た事にして画面を作り直す／fakepc＝仮の繋ぐ先と最近の通話／
     * open＝v の頁を開く（settings・look・dial・setup・pair・home）／scroll＝v（top・end）まで送る／band＝新しい版の帯を出す／uicheck＝画面の木を歩いた結果。
     */
    public static String testHook(Context c, String cmd, String v) {
        if (!TestBuild.ON) return "bad:not-test-build";
        Context app = c.getApplicationContext();
        MainActivity a = live;
        if (v == null) v = "";
        switch (cmd) {
            case "ui":
                for (String kv : v.split(",")) {
                    String[] p = kv.split("=", 2);
                    if (p.length < 2) continue;
                    if (p[0].equals("layout")) Looks.chooseLayout(app, p[1]);
                    else if (p[0].equals("look")) Looks.choose(app, p[1]);
                    else if (p[0].equals("lang")) Lang.choose(app, p[1].equals("auto") ? Lang.AUTO : p[1]);
                    else if (p[0].equals("setup")) {
                        Store.prefs(app).edit().putBoolean(KEY_SETUP_SEEN, p[1].equals("seen")).apply();
                        if (a != null && p[1].equals("seen")) a.showSetup(false, false);   // 作り直しで開き直さない
                    }
                }
                if (a != null) a.recreate();
                return "ui=ok layout=" + Looks.layout(app) + " look=" + Looks.chosen(app) + " lang=" + Lang.chosen(app);
            case "fakepc":
                String fp = "f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7";
                // 札の決まり（Pc.load）: 名前は英数字と空白 32 字まで・dev は 16 桁・token は 64 桁
                // 住所は Tailscale の範囲の作り物（許可した網の住所を書かない＝公開用の写しの決まり）
                Store.addPc(app, new Pc("Office PC with a long name 1234", new String[]{"100.64.0.25"}, 18781, fp, "0123456789abcdef", fp, "", false));
                Store.addPc(app, new Pc("Kitchen tablet", new String[]{"100.64.0.2"}, 18782, fp.replace('f', 'e'), "fedcba9876543210", fp, "", true));
                Store.addCall(app, Json.write(Json.obj("name", "山田 太郎", "why", "end", "pc", "Office PC", "sec", 41L, "file", "a.ogg", "ours", true, "peak", 900L,   // 記録（試験の仮の中身）
                        "at", System.currentTimeMillis() - 600_000L)));
                Store.addCall(app, Json.write(Json.obj("name", "", "why", "missed", "pc", "", "sec", 0L, "file", "", "ours", false,
                        "at", System.currentTimeMillis() - 3_600_000L)));
                return "fakepc=" + Store.pcs(app).size();
            case "open":
                if (a == null) return "nolive";
                a.testOpen(v);
                return "open=" + v;
            case "scroll":
                // 一番上に開いている頁（⚙・⚙ の中の頁・支度・かける）の送れる所、無ければ普段の画面（監査 1 巡目: 前は普段の画面だけ送っていた）
                if (a == null || a.home == null) return "nolive";
                View top = a.topPage();
                if (top == a.settings && a.openGrp != null && a.openGrp.page != null && Sheet.isOpen(a.openGrp.page)) top = a.openGrp.page;
                ScrollView sv = top == null ? a.home.scrollNow() : firstScroll(top);
                if (sv != null) sv.scrollTo(0, v.equals("end") ? Integer.MAX_VALUE / 2 : 0);
                return "scroll=" + v + (sv == null ? " none" : "");
            case "band":
                if (a == null) return "nolive";
                a.upErr = a.s(R.string.m_test_band);
                a.drawUpdate();
                return "band=on";
            case "uicheck":
                return a == null ? "nolive" : a.uiCheck();
            case "status":   // 2026-12-18: 今の状態の帯の中身（強さ・読み上げの名前・押せるか）を JSON で
                if (a == null) return "nolive";
                CharSequence desc = a.band.getContentDescription();
                return Json.write(Json.obj("shown", a.band.isShown(), "level", a.band.level().name(), "click", a.band.isClickable(),
                        "desc", desc == null ? "" : desc.toString()));
            default:
                return "bad:cmd";
        }
    }

    private void testOpen(String what) {
        showSetup(false, false);
        if (Sheet.isOpen(settings)) showSettings(false, false);
        closeDial(false);
        closePair(false);
        closeQr(false);
        switch (what) {
            case "settings": prepSettings(); showSettings(true, false); break;
            case "look":
                prepSettings();
                showSettings(true, false);
                if (pageMode) openGroupPage(lookGrp, false);
                else lookGrp.open(true);
                break;
            case "dial": openDial(null, null); break;
            case "links": if (home.hasTabs()) home.showTab(Layouts.T_LINKS); break;   // 下の帯の「つなぐ先」（並び 1）
            case "check": openDial("1234567", "山田 太郎"); break;   // 記録（試験の仮の中身・電話番号の形を書かない＝市外局番なしの訳も出る）
            case "setup": showSetup(true, false); break;
            case "pair": openPair(); break;
            case "qr":   // QR の頁（カメラは付けない）・一番下の案内に字を入れて帯の下に隠れないかを見る（監査 2 巡目の確かめ）
                qrNote.setTextColor(HOT_TEXT);
                qrNote.setText(s(R.string.m_qr_not_ours, app()));
                front(qrPage);
                Sheet.set(qrPage, true);
                break;
            default: break;   // home
        }
    }

    /**
     * 画面の形の見張り（判定は UiCheck＝着信の画面と共通・2026-12-18）。状態の帯も歩く。上に重なる物＝右下の丸・常駐の操作バー・新しい版の帯。
     * JSON の 1 行で返す（役・並び・見た目・言語・件数・見つけた物）。
     */
    private String uiCheck() {
        View top = topPage();
        View layer = top != null ? top : home.root;
        if (layer == settings && openGrp != null && openGrp.page != null && Sheet.isOpen(openGrp.page)) layer = openGrp.page;   // ⚙ の中の頁（一覧の上に重なる）
        // 上に重なる物＝右下の丸・常駐の操作バー・新しい版の帯（右からの頁が開いている時は帯だけ）
        List<View> over = new ArrayList<>();
        if (layer == home.root && fab != null && fab.isShown()) over.add(fab);
        if (layer == home.root && barBox != null && barBox.isShown()) over.add(barBox);
        if (updateBand != null && updateBand.isShown()) over.add(updateBand);
        List<View> layers = new ArrayList<>();
        layers.add(band);
        layers.add(layer);
        List<String> bad = UiCheck.run(outer, layers, over, new UiCheck.Rules() {
            public boolean skip(View v) {
                return v == fab || v == updateBand;   // 上に重なる物は別に見る（操作バーは下の物の中＝そのまま歩く）
            }

            public boolean cutOk(View v) {
                return UiCheck.isInside(v, band);   // 帯の一言は末尾を省略して出す決まり（StatusBand）
            }
        });
        StringBuilder b = new StringBuilder("{\"role\":\"" + (lineRole ? "line" : "recv") + "\",\"layout\":\"" + layout.id + "\",\"look\":\"" + Looks.chosen(this) + "\",\"lang\":\""
                + getResources().getConfiguration().getLocales().get(0).getLanguage() + "\",\"n\":" + bad.size() + ",\"bad\":[");
        for (int i = 0; i < bad.size(); i++) b.append(i > 0 ? "," : "").append(Json.write(Json.obj("v", bad.get(i))));
        return b.append("]}").toString();
    }

    private static ScrollView firstScroll(View v) {
        return UiCheck.firstScroll(v);
    }

    /** 全面の頁を一番上へ（支度の頁から QR の頁・組み合わせの頁を開くため）。新しい版の帯はいつもその上。 */
    private void front(View page) {
        page.bringToFront();
        if (dockView != null) dockView.bringToFront();
        placeDock(true);
        h.post(new Runnable() {   // 頁の「開いた」の印は呼び元がこの後に付ける＝その後で帯を見直す
            public void run() {
                drawBand();
            }
        });
    }

    /** 一番上に開いている全面の頁（root の子を上から・無ければ null＝普段の画面）。戻るキー・試験の uicheck と同じ見方。 */
    private View topPage() {
        if (root == null) return null;
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View ch = root.getChildAt(i);
            if (ch == dockView || (home != null && ch == home.root) || ch.getVisibility() != View.VISIBLE) continue;
            if (ch instanceof FrameLayout && Sheet.isOpen((FrameLayout) ch)) return ch;
        }
        return null;
    }

    /**
     * 新しい版の帯の置き場（監査 1 巡目）: 普段の画面の時は下の帯（nav）の上・全面の頁が開いている時は画面の一番下
     * （頁には下の帯が無い＝浮いて一番下の行を塞いでいた）。pageOpen＝今開いた（閉じる時は topPage() で見る）。
     */
    private void placeDock(boolean pageOpen) {
        drawBand();   // 頁が開いた・閉じた＝帯が押せるかも替わる（初めの支度・QR・組み合わせ・発信の頁の上では押せない）
        if (dockView == null || home == null) return;
        FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) dockView.getLayoutParams();
        int want = pageOpen || topPage() != null ? 0 : home.bottomHeight();
        if (l.bottomMargin != want) {
            l.bottomMargin = want;
            dockView.setLayoutParams(l);
        }
    }

    /** 字の置き場にその鍵があるか（並びの名前の鍵）。 */
    private final java.util.function.Predicate<String> hasKey = new java.util.function.Predicate<String>() {
        public boolean test(String k) {
            return getResources().getIdentifier(k, "string", getPackageName()) != 0;
        }
    };

    /** ⚙ を開く前に中身を今の様子に。 */
    private void prepSettings() {
        if (!fbSending) {
            fbResult = null;
            drawFix();
        }
        drawSetPcs();
        drawDiag(null);
        drawSetRecv();
        drawSummaries();
    }

    private void showSettings(boolean on) {
        showSettings(on, true);
    }

    private void showSettings(boolean on, boolean slide) {
        home.root.setVisibility(View.VISIBLE);
        if (!on) closeGroupPage(false);   // 開き直すといつも一覧から
        if (slide) Sheet.show(settings, on);
        else Sheet.set(settings, on);
        placeDock(on);
        h.removeCallbacks(hideBelow);
        if (on) h.postDelayed(hideBelow, slide ? Kit.SLIDE_MS + 50 : 0);
        View f = getCurrentFocus();
        if (!on && f != null) {
            InputMethodManager im = getSystemService(InputMethodManager.class);
            if (im != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
            f.clearFocus();
        }
    }

    private final Runnable hideBelow = new Runnable() {
        public void run() {
            if (Sheet.isOpen(settings)) home.root.setVisibility(View.INVISIBLE);
        }
    };

    /** ⚙ のまとまり1つ。一覧→頁の形なら sum（今の値の要約）・page（頁）。 */
    private final class Grp {
        final String name, key;
        LinearLayout body;
        TextView sum;
        FrameLayout page;
        boolean open = true;

        Grp(String name, String key) {
            this.name = name;
            this.key = key;
        }

        void open(boolean on) {
            open = true;
        }
    }

    private LinearLayout addSectionCard(String title, boolean first) {
        setBody.addView(SettingsKit.sectionHeader(this, title, MUTED, T_SMALL, Style.bold(), first));
        LinearLayout box = SettingsKit.cardBox(this, PANEL, LINE);
        setBody.addView(box, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    /**
     * まとまり。4 つ以下: カード外セクション見出し＋最初から開いた角丸カード（画面の決まり 柱1）。
     * 5 つ以上: セクションカード内の 2 段構成目次行（SettingsKit.indexRow）→ 子ページ。
     */
    private Grp group(FrameLayout sheet, LinearLayout secCard, final String name, final String key) {
        final Grp g = new Grp(name, key);
        groups.add(g);
        g.body = new LinearLayout(this);
        g.body.setOrientation(LinearLayout.VERTICAL);
        if (!pageMode) {
            boolean first = groups.size() == 1;
            setBody.addView(SettingsKit.sectionHeader(this, name, MUTED, T_SMALL, Style.bold(), first));
            LinearLayout box = SettingsKit.cardBox(this, PANEL, LINE);
            setBody.addView(box, new LinearLayout.LayoutParams(-1, -2));
            box.addView(g.body, new LinearLayout.LayoutParams(-1, -2));
            return g;
        }
        if (secCard.getChildCount() > 0) secCard.addView(SettingsKit.divider(this, LINE));
        g.sum = new TextView(this);
        LinearLayout r = SettingsKit.indexRow(this, name, g.sum, PANEL, PRESSED, ACCENT, FG, MUTED,
                T_BODY, T_SMALL, Style.regular(), Style.bold(), new View.OnClickListener() {
                    public void onClick(View v) {
                        openGroupPage(g, true);
                    }
                });
        Press.on(r);
        r.setContentDescription(s(R.string.m_set_open_desc, name));
        secCard.addView(r, new LinearLayout.LayoutParams(-1, -2));
        // 頁（⚙ の上に重ねる全面の頁・右から）
        FrameLayout page = new FrameLayout(this);
        page.setBackground(ground());
        page.setClickable(true);
        page.setVisibility(View.GONE);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        page.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout head = row();
        head.setPadding(dp(PAD), dp(PAD - 4), dp(PAD), dp(6));
        Kit.Pages pages = new Kit.Pages(s(R.string.m_settings));
        pages.push(name);
        Button back = smallButton(pages.back());
        back.setContentDescription(s(R.string.m_set_back_desc, name));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeGroupPage(true);
            }
        });
        head.addView(back, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
        TextView title = text(name, T_HEADING, FG);
        title.setTypeface(Style.bold());
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(14), 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0, dp(SET_ROW_H), 1));
        col.addView(head);
        ScrollView ps = new ScrollView(this);
        col.addView(ps, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(PAD), 0, dp(PAD), dp(PAD));
        ps.addView(inner, maxScrollLp());
        LinearLayout box = SettingsKit.cardBox(this, PANEL, LINE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.topMargin = dp(10);
        inner.addView(box, bl);
        box.addView(g.body, new LinearLayout.LayoutParams(-1, -2));
        sheet.addView(page, new FrameLayout.LayoutParams(-1, -1));
        g.page = page;
        return g;
    }

    /** 一覧→頁の形: まとまりの頁を出す（slide＝右から滑らせる）。 */
    private void openGroupPage(Grp g, boolean slide) {
        if (g == null || g.page == null) return;
        if (openGrp != null && openGrp != g) Sheet.set(openGrp.page, false);
        openGrp = g;
        if (g == recvGrp || g == readyGrp) drawSetRecv();
        if (slide) Sheet.show(g.page, true);
        else Sheet.set(g.page, true);
    }

    private void closeGroupPage(boolean slide) {
        Grp g = openGrp;
        openGrp = null;
        if (g == null || g.page == null) return;
        if (slide) Sheet.show(g.page, false);
        else Sheet.set(g.page, false);
        hideKeyboard();
        drawSummaries();
    }

    private void hideKeyboard() {
        View f = getCurrentFocus();
        if (f == null) return;
        InputMethodManager im = getSystemService(InputMethodManager.class);
        if (im != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
        f.clearFocus();
    }

    /** 一覧の行の右の要約（一覧→頁の形の時だけ）。 */
    private void drawSummaries() {
        if (!pageMode) return;
        for (Grp g : groups) {
            if (g.sum == null) continue;
            String s = "";
            boolean hot = false;   // 用意が残っている（赤）＝字を比べずに決める
            if (g == pcGrp) {
                int n = Store.pcs(this).size();
                s = n == 0 ? s(R.string.m_set_sum_none) : s(n == 1 ? R.string.m_set_sum_count_one : R.string.m_set_sum_count_other, n);
            } else if (g == tryGrp) {
                s = s(R.string.m_set_sum_try, s(Store.recAll(this) || Store.recFwd(this) ? R.string.m_set_sum_on : R.string.m_set_sum_off));
            } else if (g == nameGrp) {
                s = Recv.name(this);
            } else if (g == readyGrp) {
                int m = recvMissing();
                hot = m > 0;
                s = m == 0 ? s(R.string.m_set_done) : Txt.n("m_set_ready_left", m);
            } else if (g == recvGrp && !lineRole) {
                List<Line> ls = Recv.lines(this);
                String stt = Recv.state(this);
                boolean up = Recv.enabled(this) && (Recv.UP.equals(stt) || Recv.DIRECT.equals(stt));
                s = ls.isEmpty() ? s(R.string.m_set_sum_none)
                        : s(R.string.m_set_sum_parent, ls.size() == 1 ? ls.get(0).name : s(R.string.m_parent_many, ls.get(0).name, ls.size() - 1),
                                s(up ? R.string.m_reach_ok : R.string.m_reach_no));
            } else if (g == recvGrp) {
                boolean on = Recv.enabled(this);
                int m = on ? recvMissing() : 0;
                hot = on && m > 0;
                s = !on ? s(R.string.m_set_sum_off)
                        : m > 0 ? s(m == 1 ? R.string.m_set_sum_setup_left_one : R.string.m_set_sum_setup_left_other, m)
                        : Recv.UP.equals(Recv.state(this)) ? s(R.string.m_set_sum_up)
                        : Recv.DIRECT.equals(Recv.state(this)) ? s(R.string.m_set_sum_direct) : s(R.string.m_set_sum_on);
            } else if (g == lookGrp) {
                String lk = Looks.chosen(this);
                int lkId = Looks.MATERIAL.equals(lk) ? R.string.m_look_material
                        : Looks.DARK.equals(lk) ? R.string.m_look_dark : R.string.m_look_washi;
                String lg = Lang.chosen(this);
                int lgId = Lang.JA.equals(lg) ? R.string.m_lang_ja_endonym
                        : Lang.EN.equals(lg) ? R.string.m_lang_en_endonym : R.string.m_lang_auto;
                s = s(R.string.m_set_sum_look, s(lkId), s(lgId));
            } else if (g == fbGrp) {
                s = s(R.string.m_set_sum_fix);
            } else if (g == appGrp) {
                s = Updater.currentName(this);
            }
            g.sum.setText(s);
            g.sum.setTextColor(hot ? HOT_TEXT : MUTED);
        }
    }

    private void settingRow(LinearLayout card, String name, View ctl) {
        LinearLayout r = row();
        r.setMinimumHeight(dp(SettingsKit.ROW_MIN_H_DP));
        r.setPadding(dp(16), dp(6), dp(16), dp(6));
        TextView n = text(name, T_BODY, FG);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, -2, 1);
        nl.rightMargin = dp(12);
        r.addView(n, nl);
        r.addView(ctl, new LinearLayout.LayoutParams(-2, -2));
        card.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }

    private SettingsKit.SwitchView switchView(boolean on) {
        SettingsKit.SwitchView sw = new SettingsKit.SwitchView(this, ACCENT, PAD_BG, PANEL, CONTROL_LINE, ON_ACCENT);
        sw.setChecked(on);
        sw.setClickable(false);
        sw.setFocusable(false);
        sw.setOnTouchListener(null);
        return sw;
    }

    private LinearLayout switchRow(String name, SettingsKit.SwitchView sw, int leftPadDp, final Runnable act) {
        return switchRow(name, null, sw, leftPadDp, act);
    }

    /** sub があれば、名前の下に薄い補足（14・muted）。行の最小の高さは設定の行の 56。 */
    private LinearLayout switchRow(String name, String sub, SettingsKit.SwitchView sw, int leftPadDp, final Runnable act) {
        LinearLayout r = row();
        r.setMinimumHeight(dp(sub == null ? SettingsKit.ROW_MIN_H_DP : Tokens.Dims.setRowMin));
        r.setPadding(dp(leftPadDp), dp(8), dp(leftPadDp > 0 ? 16 : 0), dp(8));
        r.setBackground(SettingsKit.pressable(this, 0x00000000, 0x00000000, PRESSED, ACCENT, Math.min(RADIUS, 12), 0f));
        TextView n = text(name, T_BODY, FG);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, -2, 1);
        nl.rightMargin = dp(12);
        if (sub == null) {
            r.addView(n, nl);
        } else {
            n.setTypeface(Style.bold());
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(n);
            TextView sm = text(sub, T_TINY, MUTED);
            sm.setLineSpacing(0, LEADING);
            col.addView(sm);
            r.addView(col, nl);
        }
        r.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        if (act != null) {
            r.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.run();
                }
            });
            Press.on(r);
        }
        return r;
    }

    private LinearLayout.LayoutParams paddedBtnLp() {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
        l.topMargin = dp(GAP_S);
        l.bottomMargin = dp(GAP_S);
        l.leftMargin = dp(16);
        return l;
    }

    private FrameLayout.LayoutParams maxScrollLp() {
        int w = SettingsKit.contentWidthPx(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w > 0 ? w : -1, -2);
        if (w > 0) lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    private void tallSegments(LinearLayout seg, int heightDp) {
        int hPx = dp(heightDp);
        for (int i = 0; i < seg.getChildCount(); i++) {
            View ch = seg.getChildAt(i);
            if (ch instanceof Button) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) ch.getLayoutParams();
                lp.height = hPx;
                ch.setLayoutParams(lp);
            } else if (ch instanceof LinearLayout) {
                tallSegments((LinearLayout) ch, heightDp);
            }
        }
    }

    /** 下げる幅（dp・字 1 つほど）。 */
    private static final int INDENT = 16;

    /** ⚙ の「繋ぐ先」: 1台ずつ「削除」（2回押し）。PC と受け手の電話（中継ごし）が並ぶ。 */
    private void drawSetPcs() {
        if (setPcBox == null) return;
        setPcBox.removeAllViews();
        List<Pc> pcs = Store.pcs(this);
        if (pcs.isEmpty()) {
            TextView t = text(s(R.string.m_set_pcs_none, app()), T_SMALL, MUTED);
            t.setLineSpacing(0, LEADING);
            t.setPadding(dp(16), dp(8), dp(16), dp(6));
            setPcBox.addView(t);
            return;
        }
        TextView d = text(s(R.string.m_set_pcs_desc), T_SMALL, MUTED);
        d.setLineSpacing(0, LEADING);
        d.setPadding(dp(16), dp(8), dp(16), dp(8));
        setPcBox.addView(d);
        for (final Pc p : pcs) {
            setPcBox.addView(SettingsKit.divider(this, LINE));
            final Button off = smallButton(s(R.string.m_set_remove));
            final Kit.TwoPress two = new Kit.TwoPress();
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    long now = SystemClock.uptimeMillis();
                    if (two.press(now)) {
                        Store.removePc(MainActivity.this, p.fp);
                        reach.remove(p.fp);
                        drawSetPcs();
                        drawPcs();
                        drawState();
                        drawSummaries();
                        note(s(p.relay ? R.string.m_set_removed_handset : R.string.m_set_removed_pcwin, p.name));
                    } else if (two.armed(now)) {
                        off.setText(s(R.string.m_set_remove_again));
                        h.postDelayed(new Runnable() {
                            public void run() {
                                if (!two.armed(SystemClock.uptimeMillis())) off.setText(s(R.string.m_set_remove));
                            }
                        }, Kit.TWO_PRESS_MS + 50);
                    }
                }
            });
            settingRow(setPcBox, s(p.relay ? R.string.m_set_row_phone : R.string.m_set_row_pc, p.name), off);
            setPcBox.addView(SettingsKit.divider(this, LINE));
            // 0.5.9 ①: 「回線の電話が外の時も鳴らす」（既定は切＝この電話が許可した Wi-Fi に居ない時は鳴らさない）
            final SettingsKit.SwitchView away = switchView(Store.awayRing(this).contains(p.fp));
            setPcBox.addView(switchRow(s(R.string.m_set_away_row), away, 16 + INDENT, new Runnable() {
                public void run() {
                    boolean on = !Store.awayRing(MainActivity.this).contains(p.fp);
                    Store.setAwayRing(MainActivity.this, p.fp, on);
                    away.setChecked(on);
                    // 監査 3巡目: 直の受け手も、外の回線の電話から直に届かない間（Tailscale の口が無い等）は中継にも繋いでいる＝外でも鳴る
                    note(s(on ? R.string.m_set_away_on : R.string.m_set_away_off, p.name));
                    LineWait.ensure(MainActivity.this, LineWait.REWIRE);   // 段B の待ちも見直す（よその Wi-Fi で待つか）
                    drawState();
                }
            }));
            if (p.relay) {
                setPcBox.addView(SettingsKit.divider(this, LINE));
                // 0.5.9 ②: 繋ぎ方（直に繋ぐ＝中継を使わない・既定は中継ごし）。受け手へ頼み、受け手が答えた時だけ替える
                final SettingsKit.SwitchView via = switchView(p.direct);
                final LinearLayout viaRow = switchRow(s(R.string.m_set_via_row), via, 16 + INDENT, null);
                viaRow.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        askVia(p, !p.direct, viaRow);
                    }
                });
                Press.on(viaRow);
                setPcBox.addView(viaRow);

                setPcBox.addView(SettingsKit.divider(this, LINE));
                // 受け手（電話）ごとの「この端末からの発信を許す」（既定は切・0.4 の折り返し）。PC（直接）の行には出さない
                final SettingsKit.SwitchView dial = switchView(Store.dialAllowed(this).contains(p.fp));
                setPcBox.addView(switchRow(s(R.string.m_set_dial_row), dial, 16 + INDENT, new Runnable() {
                    public void run() {
                        boolean on = !Store.dialAllowed(MainActivity.this).contains(p.fp);
                        Store.setDialAllowed(MainActivity.this, p.fp, on);
                        dial.setChecked(on);
                        note(s(on ? R.string.m_set_dial_on : R.string.m_set_dial_off, p.name));
                        // 0.4b: 待ちの係を起こす・止める／その受け手へ宛先と許しを伝える（「かける」を出す・消す）
                        LineWait.ensure(MainActivity.this, "発信の許しを替えた");   // 記録
                        tell(p.fp);
                        drawSetPcs();
                    }
                }));
            }
        }
        // 0.4b: 受け手からいつでもかける＝待ちの係の様子と「受け手へ伝える」（発信を許した受け手がある時だけ）
        if (LineWait.wanted(this)) {
            setPcBox.addView(SettingsKit.divider(this, LINE));
            Button tellAll = smallButton(s(R.string.m_set_tell));
            tellAll.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    tell("");
                }
            });
            settingRow(setPcBox, Words.lineWait(LineWait.state(this)), tellAll);
        } else if (LineWait.blockedByRecv(this)) {
            setPcBox.addView(SettingsKit.divider(this, LINE));
            TextView t = text(Words.lineWait("recv"), T_SMALL, MUTED);
            t.setPadding(dp(16), dp(8), dp(16), dp(8));
            setPcBox.addView(t);
        }
    }

    /**
     * 0.5.9 ②: 受け手へ繋ぎ方を頼む（設計メモ（非公開） の 2-7）。今の道 → 駄目ならもう一方の道で繋いで名乗り（Link.connect が逃げる）、via を送って答えを待つ。
     * 受け手が ok を返した時だけ札を替える。届かない・断られた（net）・古い受け手は替えずに一言。受け手は鳴らない（ring を送らない）。
     */
    private void askVia(final Pc p, final boolean direct, final View row) {
        row.setEnabled(false);
        row.setAlpha(0.5f);
        note(s(R.string.m_set_telling));
        new Thread(new Runnable() {
            public void run() {
                Pc got = null;
                String err;
                try (Link l = Link.connect(p, Store.phoneName(), 3000)) {
                    // 監査 7巡目: 受け手はこの名乗りの答えの h で覚えを決める＝via の答えが来なくても、名乗りの答えは札に合わせる（着信の tell と同じ）
                    if (!l.peerVia().isEmpty()) Store.applyPeer(MainActivity.this, p.fp, l.peerVia(), l.peerH(), l.peerQ());
                    if (!l.viaCap()) {
                        err = s(R.string.m_set_via_old, p.name, app());
                    } else {
                        got = l.askVia(direct, 5000);
                        // 監査 6巡目: 答えは写し（p）でなく今の札に合わせる（行ごと上書きで並行の反映を戻さない）
                        Store.applyPeer(MainActivity.this, p.fp, l.peerVia(), l.peerH(), l.peerQ());
                        err = null;
                    }
                } catch (Link.Refused e) {
                    err = "net".equals(e.why) ? s(R.string.m_set_via_net, p.name)
                            : "busy".equals(e.why) ? s(R.string.m_set_via_busy, p.name)
                            : s(R.string.m_set_via_refused, p.name, e.why);
                } catch (IOException e) {
                    err = s(R.string.m_set_via_unreach, p.name, app());
                }
                final Pc fg = got;
                final String fe = err;
                h.post(new Runnable() {
                    public void run() {
                        if (fg != null) {
                            reach.remove(p.fp);
                            reachHost.remove(p.fp);
                            boolean ts = false;
                            for (String dh : fg.dhosts) ts |= io.github.kobaaiapps.tsumugi.core.Nets.ts(dh);   // 0.5.11: 0.5.10 の「192.168. でない」と同じ
                            // 監査 3巡目: Tailscale の無い受け手は、中継を予備に残す（網の中からは直・外からは中継）
                            note(s(!fg.direct ? R.string.m_set_via_relay : ts ? R.string.m_set_via_direct : R.string.m_set_via_direct_backup, p.name));
                        } else {
                            note(fe);
                        }
                        drawSetPcs();
                        drawPcs();
                    }
                });
            }
        }, "via").start();
    }

    /**
     * 受け手へ回線の宛先と発信の許しを伝える（0.4b・係の T_TELL）。to＝その受け手の指紋（"" なら全部）。受け手は鳴らない（名乗りの後に me だけ送って閉じる）。
     * 結果は下の札に1行。
     */
    private void tell(final String to) {
        if (Build.VERSION.SDK_INT < 34 || !Shell.granted()) return;
        final String conf = Json.write(Json.obj("me", LineWait.myFp(this), "dial", String.join(",", Store.dialAllowed(this)),
                "book", String.join(",", Store.bookShow(this)), "phone", Store.phoneName(), "to", to));
        final String pcs = Store.pcsText(this);
        Shell.bind(this, 8000, new Shell.Got() {
            public void on(final IBinder b, final String why) {
                if (b == null) {
                    if (to.isEmpty()) note(s(R.string.m_set_tell_fail, shellWhy(why)));
                    return;
                }
                new Thread(new Runnable() {
                    public void run() {
                        String r;
                        try {
                            r = Shell.call(b, BridgeService.T_TELL, conf, pcs);
                        } catch (Exception e) {
                            r = "error";
                        }
                        int ok = 0, all = 0;
                        for (String line : r.split("\n")) {
                            if (line.isEmpty() || line.startsWith("error") || line.equals("busy")) continue;
                            all++;
                            if (line.endsWith(" ok")) ok++;
                        }
                        final String msg = r.equals("busy") ? s(R.string.m_set_tell_busy)
                                : all == 0 ? s(R.string.m_set_tell_none)
                                : ok == all ? s(ok == 1 ? R.string.m_set_tell_ok_one : R.string.m_set_tell_ok_other, ok)
                                : s(R.string.m_set_tell_some, all, ok);
                        h.post(new Runnable() {
                            public void run() {
                                note(msg);
                            }
                        });
                    }
                }, "shell-tell").start();
            }
        });
    }

    // ---- ⚙ の「この端末で受信」: 入り切り・表示名・準備状況・連携済みの親機・中継アドレス

    /** 回線の役の「この端末で受信」の頁（今のまま 1 枚）: 入り切り・表示名・準備状況・連携済みの親機・中継アドレス。 */
    private void buildSetRecv(LinearLayout c) {
        TextView d = text(s(R.string.m_set_recv_desc), T_SMALL, MUTED);
        d.setLineSpacing(0, LEADING);
        d.setPadding(dp(16), dp(8), dp(16), dp(8));
        c.addView(d);
        c.addView(SettingsKit.divider(this, LINE));
        setRecvToggle = switchView(Recv.enabled(this));
        c.addView(switchRow(s(R.string.m_set_recv_row), setRecvToggle, 16, new Runnable() {
            public void run() {
                setRecv(!Recv.enabled(MainActivity.this));
            }
        }));
        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_set_name_head)));
        buildSetRecvName(c);
        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_set_ready_head)));
        buildSetRecvReady(c);
        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_set_lines_head)));
        buildSetRecvLines(c);
    }

    /** 名前の入力と［設定］（回線の電話の一覧に出る・英数字と空白・_.- だけ）。 */
    private void buildSetRecvName(LinearLayout c) {
        LinearLayout nr = row();
        nr.setPadding(dp(16), 0, dp(16), dp(10));
        setRecvName = edit(Recv.name(this));
        setRecvName.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nr.addView(setRecvName, new LinearLayout.LayoutParams(0, -2, 1));
        Button nameOk = smallButton(s(R.string.m_set_set));
        nameOk.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = setRecvName.getText().toString().trim();
                Recv.setName(MainActivity.this, s);
                String got = Recv.name(MainActivity.this);
                setRecvName.setText(got);
                hideKeyboard();
                note(got.equals(s) ? s(R.string.m_set_name_done, got) : s(R.string.m_set_name_fixed));
                drawSummaries();
            }
        });
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        ol.leftMargin = dp(GAP_S);
        nr.addView(nameOk, ol);
        c.addView(nr);
    }

    /** 準備状況の欄（中身は drawSetRecv が描く）。 */
    private void buildSetRecvReady(LinearLayout c) {
        setRecvReady = new LinearLayout(this);
        setRecvReady.setOrientation(LinearLayout.VERTICAL);
        c.addView(setRecvReady);
    }

    /** 連携済みの親機の欄・［＋ 追加］・中継サーバーアドレス。 */
    private void buildSetRecvLines(LinearLayout c) {
        setRecvLines = new LinearLayout(this);
        setRecvLines.setOrientation(LinearLayout.VERTICAL);
        c.addView(setRecvLines);
        Button add = smallButton(s(R.string.m_set_add_line));
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openPair();
            }
        });
        c.addView(add, paddedBtnLp());

        // 中継サーバーアドレス（裸のアコーディオンを廃止し常時表示・画面の決まり 柱1）
        c.addView(SettingsKit.divider(this, LINE));
        c.addView(subHead(s(R.string.m_set_hosts_head)));
        String[] defHosts = io.github.kobaaiapps.tsumugi.core.Defaults.RELAY_HOSTS;
        TextView hd = text(defHosts.length > 0 ? s(R.string.m_set_hosts_desc_def, String.join(",", defHosts)) : s(R.string.m_set_hosts_desc_none),
                T_SMALL, MUTED);
        hd.setLineSpacing(0, LEADING);
        hd.setPadding(dp(16), 0, dp(16), dp(6));
        c.addView(hd);
        LinearLayout hr = row();
        hr.setPadding(dp(16), 0, dp(16), dp(10));
        setRecvHosts = edit(String.join(",", Recv.relayHosts(this)));
        setRecvHosts.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hr.addView(setRecvHosts, new LinearLayout.LayoutParams(0, -2, 1));
        Button hostOk = smallButton(s(R.string.m_set_set));
        hostOk.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Recv.setRelayHosts(MainActivity.this, setRecvHosts.getText().toString().split(","));
                    note(s(R.string.m_set_hosts_done));
                } catch (IllegalArgumentException e) {
                    note(s(R.string.m_set_hosts_bad, io.github.kobaaiapps.tsumugi.core.Nets.describe()));
                }
                setRecvHosts.setText(String.join(",", Recv.relayHosts(MainActivity.this)));
                hideKeyboard();
            }
        });
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
        hl.leftMargin = dp(GAP_S);
        hr.addView(hostOk, hl);
        c.addView(hr);
    }

    private TextView subHead(String s) {
        TextView t = text(s, T_SMALL, MUTED);
        t.setTypeface(Style.bold());
        t.setPadding(dp(16), dp(12), dp(16), dp(6));
        return t;
    }

    private EditText edit(String s) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(s);
        e.setTextColor(FG);
        e.setHintTextColor(MUTED);
        e.setTextSize(T_BODY);
        if (Style.regular() != null) e.setTypeface(Style.regular());
        e.setBackground(SettingsKit.roundRect(this, PAD_BG, CONTROL_LINE, Math.min(RADIUS, 12), 1.5f));
        e.setPadding(dp(12), dp(8), dp(12), dp(8));
        e.setMinHeight(dp(SET_CTL_H));
        return e;
    }

    /** 中身の替わる所（用意の一覧・組み合わせた回線）だけ描き直す（打ちかけの名前と住所は消さない）。 */
    private void drawSetRecv() {
        if (setRecvReady == null) return;
        setRecvToggle.setChecked(Recv.enabled(this));
        setRecvReady.removeAllViews();
        for (final Recv.Check k : Recv.checks(this)) {
            if (setRecvReady.getChildCount() > 0) setRecvReady.addView(SettingsKit.divider(this, LINE));
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setMinimumHeight(dp(SettingsKit.ROW_MIN_H_DP));
            box.setGravity(Gravity.CENTER_VERTICAL);
            if (k.known) {
                LinearLayout r = row();
                r.setPadding(dp(16), dp(8), dp(16), dp(8));
                TextView n = text((k.done ? "✓ " : "✕ ") + k.name, T_BODY, k.done ? FG : HOT_TEXT);
                r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
                if (k.done) {
                    TextView ok = text(s(R.string.m_set_done), T_SMALL, GOOD_TEXT);
                    ok.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    r.addView(ok, new LinearLayout.LayoutParams(-2, -2));
                } else {
                    Button fix = smallButton(s(R.string.m_set_fix));
                    fix.setTextColor(HOT_TEXT);
                    fix.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            fixCheck(k);
                        }
                    });
                    r.addView(fix, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
                }
                box.addView(r, new LinearLayout.LayoutParams(-1, -2));
            } else {
                // 機種の設定＝済んだかは Android から読めない＝ピル型スイッチ＋行全体タップで印を付ける
                SettingsKit.SwitchView markSw = switchView(k.done);
                box.addView(switchRow(k.name, markSw, 16, new Runnable() {
                    public void run() {
                        Recv.markCheck(MainActivity.this, k.key, !k.done);
                    }
                }), new LinearLayout.LayoutParams(-1, -2));
                if (k.open != null) {
                    LinearLayout cr = row();
                    cr.setPadding(dp(16), 0, dp(16), dp(8));
                    cr.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    Button go = smallButton(s(R.string.m_set_open_go));
                    go.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            openCheck(k);
                        }
                    });
                    cr.addView(go, new LinearLayout.LayoutParams(-2, dp(SET_CTL_H)));
                    box.addView(cr, new LinearLayout.LayoutParams(-1, -2));
                }
            }
            setRecvReady.addView(box, new LinearLayout.LayoutParams(-1, -2));
        }
        setRecvLines.removeAllViews();
        List<Line> lines = Recv.lines(this);
        if (lines.isEmpty()) {
            TextView t = text(s(R.string.m_set_lines_none, app()), T_SMALL, MUTED);
            t.setLineSpacing(0, LEADING);
            t.setPadding(dp(16), dp(4), dp(16), dp(8));
            setRecvLines.addView(t);
        }
        for (final Line l : lines) {
            if (setRecvLines.getChildCount() > 0) setRecvLines.addView(SettingsKit.divider(this, LINE));
            LinearLayout r = row();
            r.setMinimumHeight(dp(SettingsKit.ROW_MIN_H_DP));
            r.setPadding(dp(16), dp(6), dp(16), dp(4));
            TextView n = text(l.name, T_BODY, FG);
            n.setTypeface(Style.bold());
            n.setSingleLine(true);
            n.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
            final Button off = smallButton(s(R.string.m_set_remove));
            final Kit.TwoPress two = new Kit.TwoPress();
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    long now = SystemClock.uptimeMillis();
                    if (two.press(now)) {
                        Recv.remove(MainActivity.this, l.dev);
                        note(s(R.string.m_set_removed_line, l.name));
                    } else if (two.armed(now)) {
                        off.setText(s(R.string.m_set_remove_again));
                        h.postDelayed(new Runnable() {
                            public void run() {
                                if (!two.armed(SystemClock.uptimeMillis())) off.setText(s(R.string.m_set_remove));
                            }
                        }, Kit.TWO_PRESS_MS + 50);
                    }
                }
            });
            LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, dp(SET_CTL_H));
            fl.leftMargin = dp(GAP_S);
            r.addView(off, fl);
            setRecvLines.addView(r, new LinearLayout.LayoutParams(-1, -2));

            setRecvLines.addView(SettingsKit.divider(this, LINE));
            final SettingsKit.SwitchView ringSw = switchView(l.ring);
            setRecvLines.addView(switchRow(s(R.string.m_set_ring_row), ringSw, 16 + INDENT, new Runnable() {
                public void run() {
                    Recv.setRing(MainActivity.this, l.dev, !l.ring);
                }
            }));

            setRecvLines.addView(SettingsKit.divider(this, LINE));
            // 0.5.9 ②: 繋ぎ方（直に＝中継を使わない）。この端末で替えると、回線の電話は次に繋がった時に合わせる（設計メモ（非公開） の 2-7）
            final SettingsKit.SwitchView viaSw = switchView(l.direct);
            setRecvLines.addView(switchRow(s(R.string.m_set_via_row), viaSw, 16 + INDENT, new Runnable() {
                public void run() {
                    if (!Recv.setDirect(MainActivity.this, l.dev, !l.direct)) {
                        note(s(R.string.m_set_direct_no_wifi));
                    } else {
                        note(s(!l.direct ? R.string.m_set_direct_on : R.string.m_set_direct_off));
                    }
                }
            }));
            if (l.direct) {
                String where = Recv.directShown();
                int port = io.github.kobaaiapps.tsumugi.core.Pc.DIRECT_PORT;
                TextView t = text(where.isEmpty() ? s(R.string.m_set_direct_not_waiting)
                        : (l.unsure ? s(R.string.m_set_direct_wait_unsure, where, port)
                        // 監査 6巡目: 中継にも繋いでいる訳＝外の回線から直に届く Tailscale の住所を、回線の電話がまだ覚えていない（Tailscale が無い時も）
                        : !Recv.tsReachable(MainActivity.this, l.dev) ? s(R.string.m_set_direct_wait_nots, where, port)
                        : s(R.string.m_set_direct_wait, where, port)),
                        T_SMALL, where.isEmpty() ? HOT_TEXT : MUTED);
                t.setPadding(dp(16 + INDENT), dp(2), dp(16), dp(8));
                t.setLineSpacing(0, LEADING);
                setRecvLines.addView(t);
            }
        }
    }

    /** 「設定する」: マイクと知らせはその場で許しを求める（もう窓が出ない時は設定の画面）。ほかは設定の画面を開く。 */
    private void fixCheck(Recv.Check k) {
        String p = k.key.equals("mic") ? Manifest.permission.RECORD_AUDIO
                : k.key.equals("notif") && Build.VERSION.SDK_INT >= 33 ? Manifest.permission.POST_NOTIFICATIONS : null;
        if (p != null && !has(p)) {
            fixWant = p;
            requestPermissions(new String[]{p}, REQ_RECV_FIX);
            return;
        }
        openCheck(k);
    }

    private void openCheck(Recv.Check k) {
        if (k.open == null) return;
        try {
            startActivity(k.open);
        } catch (ActivityNotFoundException | SecurityException e) {
            note(s(R.string.m_set_cant_open_setting, app()));
        }
    }

    /** ⚙ の「録音とテスト」: 録り方の説明・試しの切り替え・診断。 */
    private void buildTry(LinearLayout c) {
        TextView t = text(s(R.string.m_set_try_desc, app()), T_SMALL, MUTED);
        t.setLineSpacing(0, LEADING);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        c.addView(t);
        c.addView(SettingsKit.divider(this, LINE));
        // 0.6.5: 受け手（PC・スマホ）に繋がって話した通話も録るか（既定は Defaults.REC_DEFAULT＝private/defaults.properties の rec.default・無ければ切）。係へは着信ごとに conf で伝わる
        final SettingsKit.SwitchView fwd = switchView(Store.recFwd(this));
        c.addView(switchRow(s(R.string.m_set_rec_fwd, app()), fwd, 16, new Runnable() {
            public void run() {
                final boolean on = !Store.recFwd(MainActivity.this);
                Store.recFwd(MainActivity.this, on);
                fwd.setChecked(on);
            }
        }));
        c.addView(SettingsKit.divider(this, LINE));
        // 0.5.8: 回線の電話で話した通話も つむぎ が録る（既定は Defaults.REC_DEFAULT＝rec.default・無ければ切）。切り替えたら係へ伝える（入＝録音アプリを休ませる・切＝録音アプリを戻す）
        final SettingsKit.SwitchView all = switchView(Store.recAll(this));
        c.addView(switchRow(s(R.string.m_set_rec_all, app()), all, 16, new Runnable() {
            public void run() {
                final boolean on = !Store.recAll(MainActivity.this);
                Store.recAll(MainActivity.this, on);
                all.setChecked(on);
                RecMode.ensure(MainActivity.this, true, 1, 0, new Shell.Said() {
                    @Override
                    public void on(final String s) {
                        runOnUiThread(new Runnable() {
                            public void run() {
                                if (!s.startsWith("ok")) note(s(R.string.m_set_rec_tell_fail, shellWhy(s)));
                            }
                        });
                    }
                });
            }
        }));
        c.addView(SettingsKit.divider(this, LINE));
        toggleRow(c, s(R.string.m_set_rec_vc), "rec_vc");
        c.addView(SettingsKit.divider(this, LINE));
        toggleRow(c, s(R.string.m_set_mute_mic), "mute_mic");
        c.addView(SettingsKit.divider(this, LINE));
        // LINE の着信も回す（設計メモ（非公開）・既定は切）。入れると知らせを読む係（LineSpy）が LINE の通話の知らせだけを見る
        final SettingsKit.SwitchView voip = switchView(Store.voipOn(this));
        c.addView(switchRow(s(R.string.m_set_line_row), voip, 16, new Runnable() {
            public void run() {
                final boolean on = !Store.voipOn(MainActivity.this);
                Runnable go = new Runnable() {
                    public void run() {
                        voip.setChecked(on);
                        LineSpy.apply(MainActivity.this, on, new Shell.Said() {
                            @Override
                            public void on(final String s) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (!s.equals("ok")) {
                                            note(s(on ? R.string.m_set_line_perm_on : R.string.m_set_line_perm_off, shellWhy(s)));
                                            voip.setChecked(Store.voipOn(MainActivity.this));   // 見送りで切にしなかった時は入のまま描く（3巡目）
                                        }
                                    }
                                });
                            }
                        });
                    }
                };
                if (on) confirmFwd("line", "LINE", go);   // 入にする時だけ、規約の注意を一度見せて OK の後に進める
                else go.run();
            }
        }));
        // 0.5.14: WhatsApp・Telegram の着信も回す（試し・既定は切）。行を足すだけ（LINE の行と同じ部品）
        c.addView(SettingsKit.divider(this, LINE));
        voipRow(c, "whatsapp");
        c.addView(SettingsKit.divider(this, LINE));
        voipRow(c, "telegram");
        c.addView(SettingsKit.divider(this, LINE));
        Button check = smallButton(s(R.string.m_set_check));
        check.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!Shell.granted()) {
                    diagText.setText(Shell.running() ? Shell.noGrant() : Shell.noShizuku());
                    return;
                }
                runShell(false, true);
            }
        });
        c.addView(check, paddedBtnLp());
        diagText = text("", T_SMALL, MUTED);
        diagText.setLines(9);   // 字が入っても下のまとまりを動かさない（0.5.8 で回線の電話の通話・カメラの守りの2行が増えた）
        diagText.setLineSpacing(0, LEADING);
        diagText.setPadding(dp(16), dp(8), dp(16), dp(4));
        c.addView(diagText);
        diagAuto = autoLink();
        diagAuto.setPadding(dp(16), 0, dp(16), dp(8));
        c.addView(diagAuto, new LinearLayout.LayoutParams(-1, -2));
        drawAuto();
    }

    /** 0.5.14: 表の行（id）の「〇〇 の着信も転送（テスト）」の行。 */
    private void voipRow(LinearLayout c, final String id) {
        final io.github.kobaaiapps.tsumugi.core.VoipApps.App a = io.github.kobaaiapps.tsumugi.core.VoipApps.byId(id);
        if (a == null) return;
        final SettingsKit.SwitchView b = switchView(Store.voipApp(this, id));
        c.addView(switchRow(s(R.string.m_set_app_row, a.label), b, 16, new Runnable() {
            public void run() {
                final boolean on = !Store.voipApp(MainActivity.this, id);
                Runnable go = new Runnable() {
                    public void run() {
                        b.setChecked(on);
                        LineSpy.apply(MainActivity.this, id, on, new Shell.Said() {
                            @Override
                            public void on(final String s) {
                                runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (!s.equals("ok")) {
                                            note(s(on ? R.string.m_set_app_perm_on : R.string.m_set_app_perm_off, a.label, shellWhy(s)));
                                            b.setChecked(Store.voipApp(MainActivity.this, id));
                                        }
                                    }
                                });
                            }
                        });
                    }
                };
                if (on) confirmFwd(id, a.label, go);   // 入にする時だけ、規約の注意を一度見せて OK の後に進める
                else go.run();
            }
        }));
    }

    /**
     * 他のアプリ（LINE・WhatsApp・Telegram）の着信の転送を入にする前の確認。そのアプリの利用規約に触れるおそれがあるテスト段階の機能だと伝え、
     * OK を押した後だけ go を走らせる（アプリごとに一度承知すれば以後は聞かない・やめるなら何も変えない）。
     */
    private void confirmFwd(final String id, String label, final Runnable go) {
        final String key = "fwd_warned_" + id;
        if (prefs().getBoolean(key, false)) {
            go.run();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(s(R.string.m_set_app_warn_title, label))
                .setMessage(s(R.string.m_set_app_warn_body, label))
                .setNegativeButton(s(R.string.m_cancel), null)
                .setPositiveButton(s(R.string.m_set_app_warn_ok), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        prefs().edit().putBoolean(key, true).apply();
                        go.run();
                    }
                })
                .show();
    }

    private void toggleRow(LinearLayout c, String name, final String key) {
        final SettingsKit.SwitchView b = switchView(prefs().getBoolean(key, false));
        c.addView(switchRow(name, b, 16, new Runnable() {
            public void run() {
                boolean on = !prefs().getBoolean(key, false);
                prefs().edit().putBoolean(key, on).apply();
                b.setChecked(on);
            }
        }));
    }

    /** 係の答えの訳（Shell.NO_* の印）を今の言語の画面の字に。印でなければそのまま（係の答えの字など）。 */
    private static String shellWhy(String why) {
        if (Shell.NO_SHIZUKU.equals(why)) return Shell.noShizuku();
        if (Shell.NO_GRANT.equals(why)) return Shell.noGrant();
        if (Shell.NO_BIND.equals(why)) return Shell.noBind();
        if (Shell.NO_HOLD.equals(why)) return Shell.noHold();
        return why;
    }

    /**
     * 前の着信の控え（Store.lastRing）の中の係の訳の印（Shell.NO_*・「LINE: 」付きも）を今の言語の字に（控えそのものは印のまま・監査 1 巡目）。
     */
    private String lastRingShow() {
        String v = Store.lastRing(this);
        for (String mark : new String[]{Shell.NO_SHIZUKU, Shell.NO_GRANT, Shell.NO_BIND, Shell.NO_HOLD}) {
            if (v.contains(mark)) v = v.replace(mark, shellWhy(mark));
        }
        return v;
    }

    private void drawDiag(String err) {
        if (diagText == null) return;
        diagText.setText(err != null ? shellWhy(err) : Words.diag(prefs().getString("diag", ""), prefs().getString("setup_res", ""), lastRingShow())
                + "\n" + Words.place(Away.diag(this)));   // 0.5.9 ①: 回線の電話の居場所（中・外・分からない）
        drawAuto();
    }

    private void buildFix(LinearLayout c) {
        TextView d = text(s(R.string.m_set_fix_desc), T_SMALL, MUTED);
        d.setPadding(dp(16), dp(8), dp(16), dp(8));
        c.addView(d);
        fbEdit = new EditText(this);
        fbEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        fbEdit.setLines(4);
        fbEdit.setGravity(Gravity.TOP | Gravity.START);
        fbEdit.setTextColor(FG);
        fbEdit.setHintTextColor(MUTED);
        fbEdit.setHint(s(R.string.m_set_fix_hint));
        fbEdit.setTextSize(T_BODY);
        if (Style.regular() != null) fbEdit.setTypeface(Style.regular());
        fbEdit.setBackground(SettingsKit.roundRect(this, PAD_BG, CONTROL_LINE, Math.min(RADIUS, 12), 1.5f));
        fbEdit.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(-1, -2);
        el.leftMargin = el.rightMargin = dp(16);
        c.addView(fbEdit, el);
        fbSend = smallButton(s(R.string.m_set_send));
        fbSend.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sendFix();
            }
        });
        c.addView(fbSend, paddedBtnLp());
        fbNote = text("", T_SMALL, MUTED);
        fbNote.setLines(2);
        fbNote.setEllipsize(TextUtils.TruncateAt.END);
        fbNote.setPadding(dp(16), dp(6), dp(16), dp(8));
        c.addView(fbNote);
    }

    private void sendFix() {
        if (fbSending) return;
        final String body = fbEdit.getText().toString();
        String bad = Feedback.check(body);
        if (bad != null) {
            fbOk = false;
            fbResult = bad;
            drawFix();
            return;
        }
        fbSending = true;
        fbResult = null;
        drawFix();
        final String ver = Updater.currentName(this);
        final String pkg = getPackageName();
        new Thread(new Runnable() {
            public void run() {
                final String err = Feedback.send(pkg, body, ver, Build.MODEL);
                h.post(new Runnable() {
                    public void run() {
                        fbSending = false;
                        fbOk = err == null;
                        fbResult = err == null ? s(R.string.m_set_sent) : err;
                        if (err == null) fbClear = true;
                        MainActivity a = live;
                        if (a != null) a.drawFix();
                    }
                });
            }
        }, "feedback-send").start();
    }

    private void drawFix() {
        if (fbSend == null) return;
        if (fbClear) {
            fbEdit.setText("");
            fbClear = false;
        }
        enable(fbSend, !fbSending);
        fbNote.setTextColor(fbOk ? GOOD_TEXT : HOT_TEXT);
        fbNote.setText(fbResult != null ? fbResult : "");
    }

    private void buildApp(LinearLayout c) {
        TextView ver = text(Updater.currentName(this), T_BODY, FG);
        ver.setGravity(Gravity.CENTER_VERTICAL);
        settingRow(c, s(R.string.m_set_version), ver);
        c.addView(SettingsKit.divider(this, LINE));
        TextView lic = text(s(R.string.m_set_license), T_SMALL, MUTED);
        lic.setLineSpacing(0, LEADING);
        lic.setPadding(dp(16), dp(8), dp(16), dp(8));
        c.addView(lic);
        if (!UPDATES) return;   // 0.5.11: 公開の組み方（配り口なし）＝確かめの釦を出さない
        c.addView(SettingsKit.divider(this, LINE));
        final SettingsKit.SwitchView auto = switchView(prefs().getBoolean(KEY_UP_AUTO, true));
        c.addView(switchRow(s(R.string.m_set_up_auto), auto, 16, new Runnable() {
            public void run() {
                boolean on = !prefs().getBoolean(KEY_UP_AUTO, true);
                prefs().edit().putBoolean(KEY_UP_AUTO, on).apply();
                auto.setChecked(on);
            }
        }));
        c.addView(SettingsKit.divider(this, LINE));
        updateCheck = smallButton(s(R.string.m_set_up_check));
        updateCheck.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                checkUpdate(true);
            }
        });
        c.addView(updateCheck, paddedBtnLp());
        updateNote = text("", T_SMALL, MUTED);
        updateNote.setPadding(dp(16), dp(6), dp(16), dp(8));
        updateNote.setLineSpacing(0, LEADING);
        c.addView(updateNote);
    }

    // ---- 新しい版

    private void checkUpdate(final boolean manual) {
        if (!UPDATES || upChecking) return;
        upChecking = true;
        if (manual) upMsg = null;
        drawUpdate();
        new Thread(new Runnable() {
            public void run() {
                Update.Info got = null;
                String err = null;
                try {
                    got = Updater.check(MainActivity.this);
                } catch (IOException e) {
                    err = Updater.why(e);
                }
                final Update.Info fi = got;
                final String fe = err;
                h.post(new Runnable() {
                    public void run() {
                        upChecking = false;
                        io.github.kobaaiapps.style.CheckClock.mark(MainActivity.this);
                        if (fe == null) upInfo = fi;
                        boolean nw = Update.newer(fi, Updater.current(MainActivity.this));
                        if (manual) upMsg = Updater.AWAY.equals(fe) ? fe
                                : fe != null ? s(R.string.m_set_up_cant, fe)
                                : nw ? s(R.string.m_set_up_new, fi.name)
                                : s(R.string.m_set_up_latest, Updater.currentName(MainActivity.this));
                        drawUpdate();
                    }
                });
            }
        }, "update-check").start();
    }

    private void startUpdate() {
        if (!UPDATES || upRunning || Updater.running()) return;
        if (!Updater.canInstall(this)) {
            upErr = s(R.string.m_set_up_allow);
            drawUpdate();
            try {
                startActivity(Updater.allowInstall(this));
            } catch (ActivityNotFoundException ignored) {
            }
            return;
        }
        upRunning = true;
        upErr = null;
        drawUpdate();
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    Updater.update(app, new Updater.Progress() {
                        public void found(final Update.Info i) {
                            h.post(new Runnable() {
                                public void run() {
                                    upInfo = i;
                                    drawUpdate();
                                }
                            });
                        }

                        public void at(final int pc) {
                            h.post(new Runnable() {
                                public void run() {
                                    drawUpdate();
                                }
                            });
                        }
                    });
                } catch (IOException e) {
                    err = Updater.why(e);
                }
                final String fe = err;
                h.post(new Runnable() {
                    public void run() {
                        upRunning = false;
                        upErr = fe;
                        if ("このアプリは最新です".equals(fe)) upInfo = null;   // 印（android-common の Updater が返す字と比べる）
                        drawUpdate();
                    }
                });
            }
        }, "update-get").start();
    }

    private final Updater.Screen upScreen = new Updater.Screen() {
        public void installResult(final String msg) {
            h.post(new Runnable() {
                public void run() {
                    upErr = msg;
                    drawUpdate();
                }
            });
        }
    };

    private void fitDock() {
        if (home == null || setBody == null) return;
        int extra = updateBand.getVisibility() == View.VISIBLE ? updateBand.getHeight() + dp(PAD) : 0;
        home.setInset(extra);   // 2026-11-28: 普段の画面の中身の下の余白と右下の丸の高さ（Home）
        if (setBody.getPaddingBottom() != setBottom + extra)
            setBody.setPadding(setBody.getPaddingLeft(), setBody.getPaddingTop(), setBody.getPaddingRight(), setBottom + extra);
        // 監査 2 巡目: 全面の頁（root の上の頁と ⚙ の中の頁・手で並べると漏れる＝QR・組み合わせが漏れた）の中身にも帯の高さを足す
        //（一番下の行が帯の下に隠れない）。送れる所があればその中身、無ければ頁の中の縦の並び（QR・組み合わせ）
        List<View> pages = new ArrayList<>();
        for (Grp g : groups) if (g.page != null) pages.add(g.page);
        for (int i = 0; i < root.getChildCount(); i++) {
            View p = root.getChildAt(i);
            if (p != home.root && p != settings && p != dockView) pages.add(p);   // ⚙ の一覧は setBody（上）・普段の画面は home.setInset
        }
        for (View p : pages) {
            ScrollView sv = firstScroll(p);
            View in;
            if (sv != null) in = sv.getChildCount() == 0 ? null : sv.getChildAt(0);   // 空＝かける頁の中身を下の帯へ付け替えた時
            else in = p instanceof android.view.ViewGroup && ((android.view.ViewGroup) p).getChildCount() > 0 ? ((android.view.ViewGroup) p).getChildAt(0) : null;
            if (in == null) continue;
            Integer base = padBase.get(in);
            if (base == null) {
                base = in.getPaddingBottom();
                padBase.put(in, base);
            }
            if (in.getPaddingBottom() != base + extra) in.setPadding(in.getPaddingLeft(), in.getPaddingTop(), in.getPaddingRight(), base + extra);
        }
    }

    /** 頁の中身の元の下の余白（帯の高さを足す前）。 */
    private final Map<View, Integer> padBase = new HashMap<>();

    private void drawUpdate() {
        if (updateBand == null || updateCheck == null) return;
        boolean nw = Update.newer(upInfo, Updater.current(this));
        boolean running = upRunning || Updater.running();
        int pct = Updater.percent();
        if (running) {
            updateBand.setText(Updater.confirming() ? s(R.string.m_set_up_confirm) : s(R.string.m_set_up_downloading, pct));
            updateBand.setTextColor(ON_ACCENT);
            updateBand.setBackground(pressBg(ACCENT, ACCENT));
        } else if (upErr != null) {
            updateBand.setText(nw ? s(R.string.m_set_up_retry, upErr) : upErr);
            updateBand.setTextColor(HOT_TEXT);
            updateBand.setBackground(pressBg(PANEL, HOT));
        } else if (nw) {
            updateBand.setText(s(R.string.m_set_up_band, upInfo.name));
            updateBand.setTextColor(ON_ACCENT);
            updateBand.setBackground(pressBg(ACCENT, ACCENT));
        }
        updateBand.setVisibility((running || upErr != null || nw) && !imeShown ? View.VISIBLE : View.GONE);
        fitDock();
        enable(updateCheck, !upChecking && !running);
        updateNote.setText(upMsg != null ? upMsg : s(R.string.m_set_up_note));
    }

    // ---- 小物

    private Button smallButton(String s) {
        Button b = button(s);
        b.setTextSize(T_SMALL + 1);
        b.setMinHeight(dp(SET_CTL_H));
        b.setMinimumHeight(dp(SET_CTL_H));
        b.setMinWidth(dp(SET_CTL_H));
        b.setMinimumWidth(dp(SET_CTL_H));
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (Style.regular() != null) t.setTypeface(Style.regular());
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(T_BODY);
        b.setTextColor(FG);
        if (Style.regular() != null) b.setTypeface(Style.regular());
        b.setMinHeight(dp(TOUCH));
        b.setMinimumHeight(dp(TOUCH));
        b.setMinWidth(dp(SET_CTL_H));
        b.setMinimumWidth(dp(SET_CTL_H));
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setBackground(SettingsKit.pressable(this, PAD_BG, CONTROL_LINE, PRESSED, ACCENT, Math.min(RADIUS, 12), 1.5f));
        b.setStateListAnimator(null);
        Press.on(b);
        return b;
    }

    private Drawable pressBg(int fill, int stroke) {
        boolean plain = fill == PANEL;
        return Press.bg(fill, stroke, plain ? PRESSED : fill, plain ? ACCENT : FG, dp(RADIUS), dp(STROKE));
    }

    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setTextColor(on ? FG : MUTED);
    }

    /** 明るい画面の地＝和紙。 */
    private Drawable washi() {
        BitmapDrawable d = (BitmapDrawable) getResources().getDrawable(R.drawable.washi, null);
        d.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return d;
    }

    private Drawable ground() {
        return WASHI ? washi() : new ColorDrawable(BG);   // 2026-11-28: 和紙の絵は見た目が和紙で明るい時だけ（Looks）
    }

    private GradientDrawable round(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(STROKE), stroke);
        g.setCornerRadius(dp(RADIUS));
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
