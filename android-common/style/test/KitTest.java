import io.github.kobaaiapps.style.Kit;

/**
 * 開き方・閉じ方の共通の決まり（2026-11-18 画面の決まり「開き方・閉じ方」）の試験。Android に頼らない所だけ。javac と java だけ。
 * ⚙ の頁の積み重ね（‹ 前の名前）・2回押し・起動時の新しい版の確認の間隔・言葉と時間の値。
 */
public class KitTest {
    static int n;

    static void ok(boolean b, String what) {
        n++;
        if (!b) throw new AssertionError(what);
    }

    public static void main(String[] a) {
        // 言葉と時間（11/18 の使う人の答え）
        ok("新しいバージョンを確認".equals(Kit.CHECK), "版の確認の言葉は手元の形");
        ok(Kit.NOTE_MS == 3000, "下の札は 3 秒");
        ok(Kit.SLIDE_MS >= 180 && Kit.SLIDE_MS <= 250, "右から滑る速さは 0.2 秒前後");
        ok(Math.abs(Kit.PRESS_SCALE - 0.95f) < 1e-6, "押したら 0.95 倍");
        ok(Kit.START_CHECK_MS == 6L * 3600 * 1000, "起動時の確認は 6 時間に 1 回まで");

        // ⚙ の頁の積み重ね: 一番下は「設定」・次の頁へ送ると左上は「‹ 前の名前」
        Kit.Pages p = new Kit.Pages("設定");
        ok(p.depth() == 1 && "設定".equals(p.top()), "開いた時は設定の一覧");
        ok("‹ 戻る".equals(p.back()), "一覧の左上は ‹ 戻る（⚙ を閉じる）");
        p.push("通知");
        ok("通知".equals(p.top()) && "‹ 設定".equals(p.back()), "次の頁の左上は ‹ 前の名前");
        p.push("時刻");
        ok("‹ 通知".equals(p.back()), "もう1段でも前の名前");
        ok(p.pop() && "通知".equals(p.top()), "戻るで1段");
        ok(p.pop() && "設定".equals(p.top()), "もう1回で一覧");
        ok(!p.pop() && p.depth() == 1, "一覧で戻ると false（⚙ を閉じる合図）");
        p.push("A");
        p.reset();
        ok(p.depth() == 1 && "設定".equals(p.top()), "開き直すといつも一覧");
        boolean threw = false;
        try { p.push(""); } catch (IllegalArgumentException e) { threw = true; }
        ok(threw, "名前の無い頁は積まない");

        // 2回押し: 1回目は構える（字が替わる）・時間の内の2回目で実行・過ぎたら構え直し
        Kit.TwoPress t = new Kit.TwoPress(3000);
        ok(!t.press(1000), "1回目は実行しない");
        ok(t.armed(1500), "構えている間は字を替える");
        ok(t.press(3999), "3 秒の内の2回目で実行");
        ok(!t.armed(4000), "実行したら構えを解く");
        ok(!t.press(10000), "また1回目");
        ok(!t.armed(13001), "3 秒過ぎたら戻る");
        ok(!t.press(13001), "過ぎた後の押しは1回目に数える");
        t.cancel();
        ok(!t.armed(13002), "取り消せる");
        ok(!t.press(13003) && t.press(13500), "取り消した後はまた2回");
        ok(!t.press(20000) && !t.press(20100), "0.4 秒より早い2回目は数えない（ダブルタップで消さない）");
        ok(t.armed(20200) && t.press(20450), "構えは残り、0.4 秒過ぎた2回目で実行");
        ok(Kit.TWO_PRESS_MIN_MS == 400, "最短の間は 0.4 秒");

        // 起動時の確認: 入りで、前の確認から 6 時間過ぎた時だけ・時計が戻っていたら確かめる
        long h = 3600L * 1000;
        ok(Kit.dueOnStart(true, 0, 100 * h), "まだ一度も見ていなければ見る");
        ok(!Kit.dueOnStart(true, 100 * h, 105 * h), "6 時間の内は見ない");
        ok(Kit.dueOnStart(true, 100 * h, 106 * h), "6 時間で見る");
        ok(!Kit.dueOnStart(false, 0, 100 * h), "切りなら見ない");
        ok(Kit.dueOnStart(true, 200 * h, 100 * h), "時計が戻っていたら見る");

        System.out.println("KitTest ok " + n);
    }
}
