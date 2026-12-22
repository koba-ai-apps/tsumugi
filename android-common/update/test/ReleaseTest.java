import io.github.kobaaiapps.update.Release;
import io.github.kobaaiapps.update.Update;

/**
 * 共通の部品 io.github.kobaaiapps.update.Release（公開アプリの GitHub の Releases の道・2026-12-18）の試験。Android に頼らない所:
 * タグの版・版の比べ・Release の本文の sha256 の行の読み・apk の名前の型・releases/latest の答えの確かめ・リダイレクトの行き先・
 * 取った apk の確かめ（Update.verifyWhy）。javac と java だけ（android-amp/test.sh が回す）。
 * 比べは Java の中で行う（Windows の java の出力の行末の \r に頼らない）。本文の行末の \r は読みの側で落とす事を試す。
 */
public class ReleaseTest {
    static int fails = 0;
    static int count = 0;

    static void eq(String what, Object want, Object got) {
        count++;
        if (want == null ? got != null : !want.equals(got)) {
            System.out.println("落ちた: " + what + " 欲しい=" + want + " 実際=" + got);
            fails++;
        }
    }

    static String pickWhy(String json) {
        try {
            Release.pick(json, REPO, APP);
            return null;
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
    }

    static final String REPO = "example-org/sample-app";
    static final String APP = "sample";
    static final String SHA = "0123456789abcdef".repeat(4);

    /** releases/latest の答えの形（GitHub の本物の答えから要る所だけ・本文は CRLF＝JSON の \r\n）。 */
    static String latest(String tag, String name, String size, String url, String body, String extra) {
        return "{\"url\":\"https://api.github.com/repos/" + REPO + "/releases/1\",\"tag_name\":\"" + tag + "\",\"draft\":false,\"prerelease\":false,"
                + "\"author\":{\"login\":\"x\",\"id\":1},\"assets\":[{\"name\":\"notes.txt\",\"size\":3,\"state\":\"uploaded\","
                + "\"browser_download_url\":\"https://github.com/" + REPO + "/releases/download/" + tag + "/notes.txt\"},"
                + "{\"name\":\"" + name + "\",\"size\":" + size + ",\"state\":\"uploaded\",\"content_type\":\"application/vnd.android.package-archive\","
                + "\"browser_download_url\":\"" + url + "\",\"uploader\":{\"login\":\"x\"}}],\"body\":\"" + body + "\"" + extra + "}";
    }

    static String okUrl(String tag, String name) { return "https://github.com/" + REPO + "/releases/download/" + tag + "/" + name; }

    public static void main(String[] a) {
        // ---- 設定
        eq("既定は切（配り口の道）", false, Release.on());
        Release.use(REPO, APP);
        eq("設定で入る", true, Release.on());
        eq("repo", REPO, Release.repo());
        Release.use("", "");
        eq("空は切", false, Release.on());
        Release.use(null, APP);
        eq("null は切", false, Release.on());
        for (String[] bad : new String[][]{{"no-slash", APP}, {"a/b/c", APP}, {"../x/y", APP}, {"a/b?x=1", APP}, {REPO, "Sample"}, {REPO, "a/b"}, {REPO, "-x"}}) {
            boolean th = false;
            try {
                Release.use(bad[0], bad[1]);
            } catch (IllegalArgumentException ex) {
                th = true;
            }
            eq("形の違う設定は断る: " + bad[0] + " " + bad[1], true, th);
            eq("断った後も切のまま", false, Release.on());
        }
        eq("聞く先", "https://api.github.com/repos/" + REPO + "/releases/latest", Release.latestUrl(REPO));

        // ---- タグと版
        eq("タグ v1.2.0", "1.2.0", Release.version("v1.2.0"));
        eq("タグ v1.2（2つ組）", "1.2", Release.version("v1.2"));
        eq("v の無いタグは断る", null, Release.version("1.2.0"));
        eq("V（大文字）は断る", null, Release.version("V1.2.0"));
        eq("行末に \\r のタグは断る", null, Release.version("v1.2.0\r"));
        eq("4つ組は断る", null, Release.version("v1.2.0.1"));
        eq("名前付きのタグは断る", null, Release.version("v1.2.0-beta"));
        eq("1.0.10 は 1.0.9 より新しい（字の順でない）", true, Release.newer("1.0.10", "1.0.9"));
        eq("1.10 は 1.9 より新しい", true, Release.newer("1.10", "1.9"));
        eq("2.0.0 は 1.99.99 より新しい", true, Release.newer("2.0.0", "1.99.99"));
        eq("同じ版は新しくない", false, Release.newer("1.2.0", "1.2.0"));
        eq("1.2 と 1.2.0 は同じ", false, Release.newer("1.2", "1.2.0"));
        eq("1.2.1 は 1.2 より新しい", true, Release.newer("1.2.1", "1.2"));
        eq("古い版は新しくない", false, Release.newer("1.1.9", "1.2.0"));
        eq("今の名前の行末の \\r は落として比べる", false, Release.newer("1.2.0", "1.2.0\r"));
        eq("今の名前の形が違えば新しいと見ない", false, Release.newer("9.9.9", "1.2-dev"));
        eq("今の名前が null", false, Release.newer("1.0", null));
        eq("比べ（小さい）", -1, Release.compare("1.2.3", "1.2.4"));
        eq("比べ（同じ）", 0, Release.compare("1.2", "1.2.0"));

        // ---- apk の名前と本文の sha256 の行
        eq("apk の名前の型", "sample-1.2.0.apk", Release.apkName(APP, "1.2.0"));
        String body = "## 変更\r\n- 直した\r\n\r\n```\r\n" + SHA + "  sample-1.2.0.apk\r\n```\r\n";
        eq("CRLF の本文から読む（``` の中）", SHA, Release.sha256For(body, "sample-1.2.0.apk"));
        eq("LF の本文", SHA, Release.sha256For(SHA + "  sample-1.2.0.apk\n", "sample-1.2.0.apk"));
        eq("行の前後の空白は落とす", SHA, Release.sha256For("   " + SHA + "  sample-1.2.0.apk  \r", "sample-1.2.0.apk"));
        eq("sha256sum -b の \" *\" も読む", SHA, Release.sha256For(SHA + " *sample-1.2.0.apk", "sample-1.2.0.apk"));
        eq("名前の違う行は使わない", null, Release.sha256For(SHA + "  sample-1.1.0.apk", "sample-1.2.0.apk"));
        eq("名前の頭だけ合う行は使わない", null, Release.sha256For(SHA + "  sample-1.2.0.apk.bak", "sample-1.2.0.apk"));
        eq("大文字の16進は断る（書式は1つ）", null, Release.sha256For(SHA.toUpperCase() + "  sample-1.2.0.apk", "sample-1.2.0.apk"));
        eq("63字は断る", null, Release.sha256For(SHA.substring(1) + "  sample-1.2.0.apk", "sample-1.2.0.apk"));
        eq("「sha256: 」の頭付きは断る（書式は1つ）", null, Release.sha256For("sha256: " + SHA + "  sample-1.2.0.apk", "sample-1.2.0.apk"));
        String other = "fedcba9876543210".repeat(4);
        eq("同じ名前で値が2つは断る", null, Release.sha256For(SHA + "  sample-1.2.0.apk\n" + other + "  sample-1.2.0.apk", "sample-1.2.0.apk"));
        eq("同じ名前で同じ値が2つは読む", SHA, Release.sha256For(SHA + "  sample-1.2.0.apk\n" + SHA + "  sample-1.2.0.apk", "sample-1.2.0.apk"));
        eq("本文が無い", null, Release.sha256For(null, "sample-1.2.0.apk"));

        // ---- releases/latest の答え
        String jb = "## 変更\\r\\n```\\r\\n" + SHA + "  sample-1.2.0.apk\\r\\n```\\r\\n";
        String ok = latest("v1.2.0", "sample-1.2.0.apk", "81234", okUrl("v1.2.0", "sample-1.2.0.apk"), jb, "");
        Update.Info i = Release.pick(ok, REPO, APP);
        eq("版の名前（タグから）", "1.2.0", i.name);
        eq("sha256（本文から）", SHA, i.sha256);
        eq("大きさ（assets から）", 81234L, i.size);
        eq("取る先", okUrl("v1.2.0", "sample-1.2.0.apk"), i.url);
        eq("版の番号は取るまで分からない（名前で新しいと確かめた物だけ返す）", Update.Info.BY_NAME, i.code);
        eq("Update.newer は名前で返した物を新しいと見る", true, Update.newer(i, 22));

        eq("タグの形が違えば断る", "タグの形（v<版>）", pickWhy(latest("1.2.0", "sample-1.2.0.apk", "1", okUrl("1.2.0", "sample-1.2.0.apk"), jb, "")));
        eq("apk の名前がタグの版と違えば断る", "apk が無い（sample-1.2.0.apk）",
                pickWhy(latest("v1.2.0", "sample-1.2.1.apk", "1", okUrl("v1.2.0", "sample-1.2.1.apk"), jb, "")));
        eq("別のアプリの apk は断る", "apk が無い（sample-1.2.0.apk）",
                pickWhy(latest("v1.2.0", "other-1.2.0.apk", "1", okUrl("v1.2.0", "other-1.2.0.apk"), jb, "")));
        eq("大きさ 0 は断る", "大きさ", pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "0", okUrl("v1.2.0", "sample-1.2.0.apk"), jb, "")));
        eq("大きさ 64MB＋1 は断る", "大きさ", pickWhy(latest("v1.2.0", "sample-1.2.0.apk", String.valueOf(Update.MAX_SIZE + 1), okUrl("v1.2.0", "sample-1.2.0.apk"), jb, "")));
        eq("大きさが文字なら断る", "大きさ", pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "\"1\"", okUrl("v1.2.0", "sample-1.2.0.apk"), jb, "")));
        eq("別のリポジトリの取る先は断る", "取る先が違う",
                pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "1", "https://github.com/evil/sample-app/releases/download/v1.2.0/sample-1.2.0.apk", jb, "")));
        eq("http の取る先は断る", "取る先が違う",
                pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "1", okUrl("v1.2.0", "sample-1.2.0.apk").replace("https:", "http:"), jb, "")));
        eq("本文に sha256 の行が無ければ断る", "本文に sha256 の行が無い",
                pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "1", okUrl("v1.2.0", "sample-1.2.0.apk"), "直した", "")));
        eq("本文の行が別の版の apk なら断る", "本文に sha256 の行が無い",
                pickWhy(latest("v1.2.0", "sample-1.2.0.apk", "1", okUrl("v1.2.0", "sample-1.2.0.apk"), SHA + "  sample-1.1.0.apk", "")));
        eq("本文が null なら断る", "本文に sha256 の行が無い",
                pickWhy(ok.replace("\"body\":\"" + jb + "\"", "\"body\":null")));
        eq("下書きは断る", "下書き・試しの版", pickWhy(ok.replace("\"draft\":false", "\"draft\":true")));
        eq("試しの版は断る", "下書き・試しの版", pickWhy(ok.replace("\"prerelease\":false", "\"prerelease\":true")));
        eq("置き終わっていない apk は断る", "apk が置き終わっていない", pickWhy(ok.replace("\"size\":81234,\"state\":\"uploaded\"", "\"size\":81234,\"state\":\"new\"")));
        String dup = ok.replace("{\"name\":\"notes.txt\"", "{\"name\":\"sample-1.2.0.apk\"");
        eq("同じ名前の apk が2つなら断る", "同じ名前の apk が2つ", pickWhy(dup));
        eq("assets が無ければ断る", "assets が無い", pickWhy("{\"tag_name\":\"v1.2.0\",\"body\":\"" + jb + "\"}"));
        eq("形が違えば断る（並び）", "形", pickWhy("[]"));
        eq("壊れた JSON は断る", true, pickWhy(ok.substring(0, ok.length() - 1)) != null);
        eq("後ろに余りがあれば断る", "後ろに余り", pickWhy(ok + "x"));
        StringBuilder deep = new StringBuilder();
        for (int k = 0; k < 40; k++) deep.append('[');
        eq("入れ子が深すぎれば断る", "入れ子が深すぎる", pickWhy(deep.toString()));

        // ---- リダイレクトの行き先（https だけ）
        String from = okUrl("v1.2.0", "sample-1.2.0.apk");
        String to = "https://objects.githubusercontent.com/github-production-release-asset/1/2?X-Amz-Signature=ab&response-content-type=application%2Fvnd.android.package-archive";
        eq("objects.githubusercontent.com へ付いていく", to, Release.next(from, to));
        eq("相対の行き先を解く", "https://github.com/x/y", Release.next(from, "/x/y"));
        for (String bad : new String[]{"http://objects.githubusercontent.com/a", "ftp://x/y", "file:///etc/passwd", "", null, "https://"}) {
            boolean th = false;
            try {
                Release.next(from, bad);
            } catch (IllegalArgumentException ex) {
                th = true;
            }
            eq("https でない・空の行き先は断る: " + bad, true, th);
        }

        // ---- 取った apk の確かめ（Updater.verify が使う決まり・1つでも合わなければ入れない）
        byte[] c1 = {1, 2, 3}, c2 = {4, 5};
        byte[][] mine = {c1};
        String pkg = "io.github.example.sample";
        eq("全部合えば入れる", null, Update.verifyWhy(pkg, pkg, 23, "1.2.0", i, 22, mine, new byte[][]{{1, 2, 3}}));
        eq("別のアプリは入れない", "別のアプリのファイルです", Update.verifyWhy(pkg, "io.github.example.other", 23, "1.2.0", i, 22, mine, mine));
        eq("パッケージ名が null なら入れない", "別のアプリのファイルです", Update.verifyWhy(pkg, null, 23, "1.2.0", i, 22, mine, mine));
        eq("版の名前がタグと違えば入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 23, "1.2.1", i, 22, mine, mine));
        eq("版の名前の行末の \\r も違いとみる", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 23, "1.2.0\r", i, 22, mine, mine));
        eq("版の名前が無ければ入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 23, null, i, 22, mine, mine));
        eq("版の番号が今と同じなら入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 22, "1.2.0", i, 22, mine, mine));
        eq("版の番号が今より下なら入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 21, "1.2.0", i, 22, mine, mine));
        eq("署名が違えば入れない", "署名がいつもと違うため、更新しません", Update.verifyWhy(pkg, pkg, 23, "1.2.0", i, 22, mine, new byte[][]{c2}));
        eq("署名が読めなければ入れない", "署名がいつもと違うため、更新しません", Update.verifyWhy(pkg, pkg, 23, "1.2.0", i, 22, mine, null));
        // 配り口の道（url なし）は前と同じ: 版の番号が答えと同じで今より上（名前は見ない）
        Update.Info home = new Update.Info(23, "1.18", SHA, 1);
        eq("配り口の道: 合えば入れる（名前は見ない）", null, Update.verifyWhy(pkg, pkg, 23, "別の名前", home, 22, mine, mine));
        eq("配り口の道: 番号が答えと違えば入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 24, "1.18", home, 22, mine, mine));
        eq("配り口の道: 今より上でなければ入れない", "バージョンが合いません", Update.verifyWhy(pkg, pkg, 23, "1.18", home, 23, mine, mine));
        // 大きさ・sha256（Release の値で照合）
        byte[] apk = "PK-sample".getBytes();
        byte[] dg = Update.digest().digest(apk);
        Update.Info j = Release.pick(latest("v1.2.0", "sample-1.2.0.apk", String.valueOf(apk.length), okUrl("v1.2.0", "sample-1.2.0.apk"),
                Update.hex(dg) + "  sample-1.2.0.apk", ""), REPO, APP);
        eq("取った中身が本文の sha256 と合う", true, Update.matches(j, apk.length, dg));
        eq("sha256 が違えば入れない", false, Update.matches(j, apk.length, Update.digest().digest("x".getBytes())));
        eq("大きさが違えば入れない", false, Update.matches(j, apk.length + 1, dg));

        System.out.println("ReleaseTest: " + (count - fails) + "/" + count + " 通った");
        if (fails > 0) System.exit(1);
    }
}
