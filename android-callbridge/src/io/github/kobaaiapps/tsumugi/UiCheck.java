package io.github.kobaaiapps.tsumugi;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.TextureView;

import java.util.ArrayList;
import java.util.List;

/**
 * 画面の形の見張り（2026-12-18・計画 7.5）。MainActivity にあった uicheck の判定を、着信の画面（RingActivity）からも呼べるように共通の組へ移した。
 * 画面の木を歩いて、字のはみ出し（切れ・…で詰めた＝名前の欄の印 CUT_OK だけ許す）・重なり（見えている字・釦の四角）・押せない釦（36dp より小さい・
 * 一番下まで送っても右下の丸や操作バー・新しい版の帯の下）・画面外（横にはみ出す・送れない所で縦にはみ出す）を数える。
 * 試験用に組んだ版だけが呼ぶ（試し口 RecvTestReceiver の uicheck・ringcheck）。
 */
public final class UiCheck {
    private UiCheck() { }

    /** 字が …で詰まってよい欄の印（名前の欄だけ・決まった言葉は詰めない）。 */
    public static final String CUT_OK = "cut-ok";

    /** 歩きから外す物・…で詰めてよい物を決める使う側の見方。 */
    public interface Rules {
        /** 歩かない物（上に重なる物は別に見る）。 */
        boolean skip(View v);

        /** …で詰めてよい物（印 CUT_OK のほかに、使う側が決める）。 */
        boolean cutOk(View v);
    }

    /**
     * 数える。frame＝座標の元になる画面の枠（幅・高さ・位置の基準）・layers＝歩く枝（帯と中身など）・over＝上に重なる物（右下の丸・操作バー・新しい版の帯）。
     * 見つけた物を「種類:名前」の字の並びで返す（0 件なら空）。
     */
    public static List<String> run(View frame, List<View> layers, List<View> over, Rules rules) {
        List<View> leaves = new ArrayList<>();
        for (View l : layers) walk(l, leaves, rules);
        int sw = frame.getWidth(), shh = frame.getHeight();
        float d = frame.getResources().getDisplayMetrics().density;
        List<String> bad = new ArrayList<>();
        Rect q = new Rect();
        // 送れる所（ScrollView）の中は、画面に映っていない行も中身の中の位置で見る（一番上と一番下の間の行を見落とさない）。
        // 重なり・横のはみ出しは同じ入れ物（同じ ScrollView か、送れない所）の中だけで比べる
        List<Rect> rects = new ArrayList<>();
        List<View> boxes = new ArrayList<>();
        int[] ra = new int[2];
        frame.getLocationOnScreen(ra);
        for (View v : leaves) {
            ScrollView sv = scrollOf(v);
            Rect vr = new Rect(0, 0, v.getWidth(), v.getHeight());
            if (sv != null) {
                v.getDrawingRect(vr);   // 自分の送り（1 行で右寄せの字は横に送られている）を含めた見えている四角から＝offset が自分の送りを引くので
                sv.offsetDescendantRectToMyCoords(v, vr);
            } else {
                int[] at = new int[2];
                v.getLocationOnScreen(at);
                vr.offset(at[0] - ra[0], at[1] - ra[1]);
            }
            rects.add(vr);
            boxes.add(sv);
        }
        for (int i = 0; i < leaves.size(); i++) {
            View v = leaves.get(i);
            Rect vr = rects.get(i);
            ScrollView box = (ScrollView) boxes.get(i);
            String name = label(v);
            // 押し出されて幅が無い字（隣の字が長くて名前が消える）: 字 3 つ（短い字は全部）の幅より狭い
            if (v instanceof TextView && ((TextView) v).getText().length() > 0) {
                TextView t = (TextView) v;
                String s3 = t.getText().toString();
                s3 = s3.substring(0, Math.min(3, s3.length()));
                if (v.getWidth() + 1 < t.getPaint().measureText(s3) * 0.9f) bad.add("squeezed:" + name);
            }
            if (vr.isEmpty()) continue;
            // 字のはみ出し
            if (v instanceof TextView) {
                TextView t = (TextView) v;
                android.text.Layout l = t.getLayout();
                if (l != null && t.getText().length() > 0) {
                    String cut = null;   // e＝…で詰めた・n＝行の数を越えた・w＝横にはみ出す・h＝縦に入り切らない
                    for (int k = 0; k < l.getLineCount(); k++) if (l.getEllipsisCount(k) > 0) cut = "e";
                    if (cut == null && t.getMaxLines() > 0 && l.getLineCount() > t.getMaxLines()) cut = "n";
                    int room = t.getWidth() - t.getTotalPaddingLeft() - t.getTotalPaddingRight();
                    for (int k = 0; k < l.getLineCount() && cut == null; k++) if (l.getLineMax(k) > room + 1) cut = "w";   // 行の終わりの空白は数えない
                    int roomH = t.getHeight() - t.getTotalPaddingTop() - t.getTotalPaddingBottom();
                    if (cut == null && l.getLineBottom(Math.max(0, Math.min(l.getLineCount(), t.getMaxLines()) - 1)) > roomH + 1) cut = "h";
                    if (cut != null && !CUT_OK.equals(t.getTag()) && !(cut.equals("e") && rules != null && rules.cutOk(t))) bad.add("cut(" + cut + "):" + name);
                }
            }
            // 画面外（横は入れ物の幅・縦は送れない所だけ）
            int cw = box != null ? box.getWidth() : sw;
            if (vr.left < -1 || vr.right > cw + 1) bad.add("offscreen-x:" + name);
            if (box == null && (vr.top < -1 || vr.bottom > shh + 1)) bad.add("offscreen-y:" + name);
            // 押せない釦（36dp より小さい）
            if (v.isClickable() && v.isEnabled() && v.getHeight() > 0 && (v.getHeight() < 36 * d - 0.5f || v.getWidth() < 36 * d - 0.5f)) {
                bad.add("small:" + name + " " + Math.round(v.getWidth() / d) + "x" + Math.round(v.getHeight() / d));
            }
            // 重なり（同じ入れ物の中・親子は除く）
            for (int j = i + 1; j < leaves.size(); j++) {
                if (boxes.get(j) != box) continue;
                Rect wr = rects.get(j);
                if (wr.isEmpty() || !q.setIntersect(vr, wr)) continue;
                if (isInside(leaves.get(j), v) || isInside(v, leaves.get(j))) continue;   // 押せる行とその中の字
                if (q.width() < 2 * d || q.height() < 2 * d) continue;
                bad.add("overlap:" + name + "|" + label(leaves.get(j)));
            }
            // 上に重なる物の下（一番下まで送っても塞がれる・画面に映っている物だけ）
            Rect gr = new Rect();
            // 押せる物と、字の入った字の欄（QR の頁の一番下の案内のような押せない字も、帯の下に隠れたら読めない）
            boolean seen = v.isClickable() || (v instanceof TextView && ((TextView) v).getText().length() > 0);
            if (seen && v.isShown() && v.getGlobalVisibleRect(gr)) {
                for (View o : over) {
                    if (o == v || isInside(v, o)) continue;
                    Rect or = new Rect();
                    if (!o.getGlobalVisibleRect(or) || !or.contains(gr.centerX(), gr.centerY())) continue;
                    ScrollView sv = scrollOf(v);
                    if (sv == null || !sv.canScrollVertically(1)) bad.add("covered:" + name);
                }
            }
        }
        return bad;
    }

    /** 見えている葉の部品（字・釦・絵・カメラの絵）。重なる物は別に見る。 */
    private static void walk(View v, List<View> out, Rules rules) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() == 0f) return;
        if (rules != null && rules.skip(v)) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), out, rules);
            if (v.isClickable() && v instanceof LinearLayout && g.getChildCount() > 0 && !(v.getParent() instanceof ScrollView)) out.add(v);
            return;
        }
        if (v instanceof TextView && ((TextView) v).getText().length() == 0 && !v.isClickable()) return;
        if (v instanceof TextView || v instanceof ImageView || v instanceof TextureView) out.add(v);
    }

    /** 頁の中の最初の送れる所（無ければ null）。 */
    public static ScrollView firstScroll(View v) {
        if (v instanceof ScrollView) return (ScrollView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (g.getChildAt(i).getVisibility() != View.VISIBLE) continue;
                ScrollView s = firstScroll(g.getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    public static boolean isInside(View v, View o) {
        for (android.view.ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) if (p == o) return true;
        return false;
    }

    public static ScrollView scrollOf(View v) {
        for (android.view.ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) if (p instanceof ScrollView) return (ScrollView) p;
        return null;
    }

    public static String label(View v) {
        CharSequence t = v instanceof TextView ? ((TextView) v).getText() : v.getContentDescription();
        if ((t == null || t.length() == 0) && v instanceof TextView) t = ((TextView) v).getHint();
        String s = t == null || t.length() == 0 ? v.getClass().getSimpleName() : t.toString().replace('\n', ' ');
        return s.length() > 30 ? s.substring(0, 30) : s;
    }
}
