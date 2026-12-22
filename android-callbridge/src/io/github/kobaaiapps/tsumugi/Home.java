package io.github.kobaaiapps.tsumugi;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.Layouts;
import io.github.kobaaiapps.style.Press;

import static io.github.kobaaiapps.tsumugi.Style.*;

/**
 * 普段の画面の組み立て（2026-11-28・設計メモ（非公開） の 1・2）: 並べ方の表の 1 つの並び（Layouts.Layout）を、
 * 頭の帯 → top（動かない）→ body か tabs（送れる）→ bottom（下の帯 nav）・float（右下の丸）の形に組む。
 * 部品そのもの（親機の札・受けるの切り替え…）は MainActivity が Parts.make で作る＝ここは「どこに・どの順で」だけ。
 * まとまり（group）は iOS の設定風の 1 枚の角丸のカードに、中の部品を行として並べる（見出しは表の字の鍵）。
 */
final class Home {
    interface Parts {
        /** 部品の View（役に合わない部品は null＝出さない）。inGroup＝まとまりの行として作る。 */
        View make(Layouts.Item item, boolean inGroup);

        /** 頭の帯（題と ⚙）。 */
        View head();

        /** 下の帯で中身を替えた（かける＝確かめの欄を閉じる等）。 */
        void tabShown(String tab);

        /** 下の帯の釦が押されたが、その中身へ行けない（かけられない）＝訳を下の札に。 */
        boolean tabAllowed(String tab);
    }

    static final int NAV_H = 64, FAB = 60;

    final Layouts.Layout layout;
    final FrameLayout root;
    private final Activity a;
    private final Parts parts;
    private final Map<String, ScrollView> tabViews = new HashMap<>();
    private final Map<String, LinearLayout> tabBodies = new HashMap<>();
    private final Map<String, TextView> navBtns = new HashMap<>();
    private final LinearLayout nav;
    private final LinearLayout bottomBox;
    private Runnable onBottom;
    private final Button fab;
    private LinearLayout body;
    private String tab = Layouts.T_HISTORY;
    private int inset;

    Home(Activity a, Layouts.Layout layout, Parts parts) {
        this.a = a;
        this.layout = layout;
        this.parts = parts;
        root = new FrameLayout(a);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        // 頭の帯と top（動かない・並びを替えても同じ所）
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(dp(PAD), 0, dp(PAD), dp(GAP_S / 2));
        top.addView(parts.head());
        fill(top, layout.top);
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));
        // 中身（送れる）: tabs の並びは 3 つの中身を重ねて 1 つだけ見せる
        if (layout.tabs != null) {
            FrameLayout stack = new FrameLayout(a);
            for (String t : Layouts.TABS) {
                ScrollView sv = scroller();
                LinearLayout b = column();
                sv.addView(b);
                fill(b, layout.tabs.get(t));
                tabViews.put(t, sv);
                tabBodies.put(t, b);
                stack.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            }
            col.addView(stack, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            ScrollView sv = scroller();
            body = column();
            sv.addView(body);
            fill(body, layout.body);
            tabViews.put(Layouts.T_HISTORY, sv);
            tabBodies.put(Layouts.T_HISTORY, body);
            col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        // 下の物（2026-12-18・計画 7.1）: bottom の並び＝操作バー（recv_switch）が先・下の帯（nav）が後。縦に重ねて 1 つの箱（bottomBox）に入れる
        LinearLayout bb = null;
        LinearLayout navBox = null;
        for (Layouts.Item it : layout.bottom) {
            if (bb == null) {
                bb = new LinearLayout(a);
                bb.setOrientation(LinearLayout.VERTICAL);
            }
            if (Layouts.P_NAV.equals(it.part)) {
                navBox = buildNav();
                bb.addView(navBox, new LinearLayout.LayoutParams(-1, dp(NAV_H)));
            } else {
                View v = parts.make(it, false);   // 操作バー（役に合わなければ null）
                if (v != null) bb.addView(v, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        nav = navBox;
        bottomBox = bb != null && bb.getChildCount() > 0 ? bb : null;
        if (bottomBox != null) {
            bottomBox.setBackgroundColor(PANEL);
            bottomBox.setElevation(dp(2));
            col.addView(bottomBox, new LinearLayout.LayoutParams(-1, -2));
            bottomBox.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (b - t != ob - ot && onBottom != null) onBottom.run();
                }
            });
        }
        // 右下の丸（float）
        View f = layout.floating.isEmpty() ? null : parts.make(layout.floating.get(0), false);
        if (f instanceof Button) {
            fab = (Button) f;
            FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(dp(FAB), dp(FAB), Gravity.BOTTOM | Gravity.END);
            fl.rightMargin = dp(PAD);
            fl.bottomMargin = dp(PAD);
            root.addView(fab, fl);
        } else {
            fab = null;
        }
        showTab(Layouts.T_HISTORY);
        setInset(0);
    }

    /** 下の帯（履歴・発信・接続先）。 */
    private LinearLayout buildNav() {
        LinearLayout n = new LinearLayout(a);
        n.setOrientation(LinearLayout.HORIZONTAL);
        n.setBackgroundColor(PANEL);
        for (final String t : Layouts.TABS) {
            TextView b = new TextView(a);
            b.setGravity(Gravity.CENTER);
            b.setTextSize(T_SMALL);
            if (Style.regular() != null) b.setTypeface(Style.regular());
            b.setText(a.getString(t.equals(Layouts.T_HISTORY) ? R.string.m_tab_history : t.equals(Layouts.T_DIAL) ? R.string.m_tab_dial : R.string.m_tab_links));
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setBackground(Press.bg(0, 0, PRESSED, 0, dp(RADIUS), 0));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (Home.this.parts.tabAllowed(t)) showTab(t);
                }
            });
            Press.on(b);
            n.addView(b, new LinearLayout.LayoutParams(0, -1, 1));
            navBtns.put(t, b);
        }
        return n;
    }

    private ScrollView scroller() {
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        return sv;
    }

    private LinearLayout column() {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(PAD), 0, dp(PAD), dp(PAD));
        return b;
    }

    /** 並びの部品を上から入れる（まとまりは角丸のカードの行に）。 */
    private void fill(LinearLayout box, List<Layouts.Item> items) {
        if (items == null) return;
        for (Layouts.Item it : items) {
            if (it.isGroup()) {
                group(box, it);
                continue;
            }
            View v = parts.make(it, false);
            if (v != null) box.addView(v);
        }
    }

    private void group(LinearLayout box, Layouts.Item g) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(2), dp(14), dp(2));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PANEL);
        bg.setStroke(dp(STROKE), LINE);
        bg.setCornerRadius(dp(RADIUS));
        card.setBackground(bg);
        List<View> rows = new java.util.ArrayList<>();
        for (Layouts.Item it : g.parts) {
            View v = parts.make(it, true);
            if (v == null) continue;
            if (!rows.isEmpty()) {
                View line = new View(a);
                line.setBackgroundColor(LINE);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
                dlp.leftMargin = dp(2);
                card.addView(line, dlp);
                divider.put(v, line);
            }
            card.addView(v, new LinearLayout.LayoutParams(-1, -2));
            rows.add(v);
            cardOf.put(v, card);
        }
        if (rows.isEmpty()) return;   // 中身が全部役に合わない（受け手でない電話の…）＝見出しも出さない
        rowsOf.put(card, rows);
        int id = a.getResources().getIdentifier(g.group, "string", a.getPackageName());
        if (id != 0) {
            TextView cap = new TextView(a);
            cap.setText(a.getString(id));
            cap.setTextSize(T_SMALL);
            cap.setTextColor(MUTED);
            if (Style.regular() != null) cap.setTypeface(Style.bold());
            cap.setPadding(dp(4), dp(GAP), dp(4), dp(6));
            box.addView(cap);
            captionOf.put(card, cap);
        }
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        if (id == 0) l.topMargin = dp(GAP_S);
        box.addView(card, l);
        relayout(card);
    }

    private final Map<View, View> divider = new HashMap<>();
    private final Map<View, LinearLayout> cardOf = new HashMap<>();
    private final Map<LinearLayout, List<View>> rowsOf = new HashMap<>();
    private final Map<LinearLayout, View> captionOf = new HashMap<>();

    /**
     * 部品を出す・隠す。まとまりの行なら、区切りの線は「前に見えている行がある時だけ」・行が全部隠れたらカードと見出しも隠す
     * （履歴が受けるの切で隠れた時に、空のカードや線だけが残らない）。
     */
    void shown(View v, boolean on) {
        if (v == null) return;
        v.setVisibility(on ? View.VISIBLE : View.GONE);
        LinearLayout card = cardOf.get(v);
        if (card != null) relayout(card);
    }

    private void relayout(LinearLayout card) {
        boolean any = false;
        for (View r : rowsOf.get(card)) {
            View d = divider.get(r);
            boolean vis = r.getVisibility() == View.VISIBLE;
            if (d != null) d.setVisibility(vis && any ? View.VISIBLE : View.GONE);
            any |= vis;
        }
        card.setVisibility(any ? View.VISIBLE : View.GONE);
        View cap = captionOf.get(card);
        if (cap != null) cap.setVisibility(any ? View.VISIBLE : View.GONE);
    }

    boolean hasTabs() {
        return layout.tabs != null;
    }

    String tab() {
        return tab;
    }

    /** 下の帯の中身を替える（tabs の無い並びでは何もしない）。 */
    void showTab(String t) {
        if (layout.tabs == null) return;
        tab = t;
        for (String k : Layouts.TABS) {
            tabViews.get(k).setVisibility(k.equals(t) ? View.VISIBLE : View.GONE);
            TextView b = navBtns.get(k);
            if (b == null) continue;
            boolean on = k.equals(t);
            b.setTextColor(on ? ACCENT_TEXT : MUTED);
            b.setTypeface(on ? Style.bold() : Style.regular());
            b.setContentDescription(b.getText() + (on ? a.getString(R.string.m_tab_now) : ""));
        }
        parts.tabShown(t);
    }

    /** 下の帯の釦を出す・薄くする（かけられない時は薄く・受けるが切の電話は出さない）。 */
    void navState(String t, boolean shown, boolean usable) {
        TextView b = navBtns.get(t);
        if (b == null) return;
        b.setVisibility(shown ? View.VISIBLE : View.GONE);
        b.setAlpha(usable ? 1f : 0.45f);
    }

    /** 右下の丸を出す・薄くする。 */
    void fabState(boolean shown, boolean usable) {
        if (fab == null) return;
        fab.setVisibility(shown ? View.VISIBLE : View.GONE);
        fab.setAlpha(usable ? 1f : 0.45f);
    }

    /**
     * 下に重なる物（新しい版の帯など）の高さ。中身の下の余白（一番下の行まで送れば重なる物の上に出る）と右下の丸の高さを合わせる。
     */
    void setInset(int px) {
        inset = px;
        int fabSpace = fab != null ? dp(FAB + PAD) : 0;
        for (LinearLayout b : tabBodies.values()) b.setPadding(b.getPaddingLeft(), b.getPaddingTop(), b.getPaddingRight(), dp(PAD) + px + fabSpace);
        if (fab != null) {
            FrameLayout.LayoutParams fl = (FrameLayout.LayoutParams) fab.getLayoutParams();
            fl.bottomMargin = dp(PAD) + px;
            fab.setLayoutParams(fl);
        }
    }

    /** 下の物（操作バーと下の帯）の高さ（新しい版の帯をその上に出す）。まだ測っていなければ下の帯の分。 */
    int bottomHeight() {
        if (bottomBox == null) return 0;
        int hh = bottomBox.getHeight();
        return hh > 0 ? hh : nav == null ? 0 : dp(NAV_H);
    }

    /** 下の物の高さが替わった時に呼ぶ物（新しい版の帯の置き場を合わせる）。 */
    void setBottomListener(Runnable r) {
        onBottom = r;
    }

    /** 今見えている送れる所（試験の「一番下まで送る」）。 */
    ScrollView scrollNow() {
        return tabViews.get(layout.tabs == null ? Layouts.T_HISTORY : tab);
    }

    private int dp(int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
