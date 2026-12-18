import io.github.kobaaiapps.update.Update;

/** 共通の部品 io.github.kobaaiapps.update.Update の試験（Android に頼らない所: 配り口のサーバーの答えの読み・名乗り・新しいか・取った中身の照合・署名の組）。
 *  明かりの test.sh が javac と java だけで回す。 */
public class UpdateTest {
    static int fails = 0;
    static int count = 0;

    static void eq(String what, Object want, Object got) {
        count++;
        if (want == null ? got != null : !want.equals(got)) {
            System.out.println("落ちた: " + what + " 欲しい=" + want + " 実際=" + got);
            fails++;
        }
    }

    static boolean throwsOn(String body) {
        try {
            Update.parse(body);
            return false;
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    /** http://<住所>:<口> の住所が Tailscale（100.64.0.0/10＝100.64〜100.127）か。 */
    static boolean tsHost(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("http://100\\.([0-9]{1,3})\\.[0-9]{1,3}\\.[0-9]{1,3}:[0-9]+").matcher(url);
        if (!m.matches()) return false;
        int b = Integer.parseInt(m.group(1));
        return b >= 64 && b <= 127;
    }

    public static void main(String[] a) {
        String sha = "ab".repeat(32);
        String ok = "{\"version_code\": 12, \"version_name\": \"1.11\", \"sha256\": \"" + sha + "\", \"size\": 81234}";
        Update.Info i = Update.parse(ok);
        eq("versionCode", 12, i.code);
        eq("版の名前（2つ組）", "1.11", i.name);
        eq("sha256", sha, i.sha256);
        eq("大きさ", 81234L, i.size);
        eq("3つ組の版（予定表と同じ形）", "1.6.2",
                Update.parse("{\"version_code\":13,\"version_name\":\"1.6.2\",\"sha256\":\"" + sha + "\",\"size\":1}").name);
        eq("余分な鍵・空白・\\u は読む", "1.11", Update.parse(" {\"x\":\"a\\u3042\\\"\",\"version_code\":12,\"version_name\":\"1.11\","
                + "\"sha256\":\"" + sha + "\",\"size\":1.0e2,\"n\":null,\"b\":true}\n").name);

        String[] bad = {
            "", "null", "[]", "{", "{}", ok + "x", "{\"version_code\":12}",
            ok.replace("12,", "\"12\","), ok.replace("12,", "12.5,"), ok.replace("12,", "0,"),
            ok.replace("1.11", "1"), ok.replace("1.11", "1.11.0.1"), ok.replace("1.11", "../1.11"),
            ok.replace(sha, sha.toUpperCase()), ok.replace(sha, "ab"), ok.replace("81234", "0"),
            ok.replace("81234", "99999999999"), "{\"version_code\":12,\"version_name\":{\"a\":1},\"sha256\":\"" + sha + "\",\"size\":1}",
            "{\"a\":\"\\q\"}", "{\"a\":tru}", "{\"a\" 1}", "{\"a\":1,}",
        };
        for (String b : bad) eq("形が違えば断る: " + b, true, throwsOn(b));

        eq("新しい版", true, Update.newer(i, 11));
        eq("同じ版", false, Update.newer(i, 12));
        eq("今の方が新しい", false, Update.newer(i, 13));
        eq("置いていない", false, Update.newer(null, 11));

        // そのアプリの答えか（配り口のサーバーの app_dist_lan は "package" を付けて名乗る＝無い・違うなら断る）
        String mine = ok.replace("}", ", \"package\": \"com.example.light\"}");
        eq("名乗りが合う", 12, Update.parseFor(mine, "com.example.light").code);
        boolean th = false;
        try { Update.parseFor(ok, "com.example.light"); } catch (IllegalArgumentException ex) { th = true; }
        eq("名乗りが無い（古い 配り口のサーバー の予定表の答え）は断る", true, th);
        th = false;
        try { Update.parseFor(mine, "com.example.cal"); } catch (IllegalArgumentException ex) { th = true; }
        eq("別のアプリの名乗りは断る", true, th);

        th = false;
        try { Update.parseFor(ok.replace("}", ", \"package\": 1}"), "com.example.light"); } catch (IllegalArgumentException ex) { th = true; }
        eq("名乗りが文字でなければ断る", true, th);
        th = false;
        try { Update.parseFor(mine, null); } catch (IllegalArgumentException ex) { th = true; }
        eq("自分の名前が無ければ断る", true, th);

        // 取った中身の照合
        byte[] body = "PK-light".getBytes();
        byte[] dg = Update.digest().digest(body);
        Update.Info j = new Update.Info(12, "1.11", Update.hex(dg), body.length);
        eq("大きさと sha256 が合う", true, Update.matches(j, body.length, dg));
        eq("大きさが違う", false, Update.matches(j, body.length + 1, dg));
        eq("sha256 が違う", false, Update.matches(j, body.length, Update.digest().digest("x".getBytes())));

        // 署名の組
        byte[] c1 = {1, 2, 3}, c2 = {4, 5};
        eq("同じ証明書", true, Update.sameSigners(new byte[][]{c1}, new byte[][]{{1, 2, 3}}));
        eq("順は問わない", true, Update.sameSigners(new byte[][]{c1, c2}, new byte[][]{c2, c1}));
        eq("違う証明書", false, Update.sameSigners(new byte[][]{c1}, new byte[][]{c2}));
        eq("数が違う", false, Update.sameSigners(new byte[][]{c1}, new byte[][]{c1, c2}));
        eq("空", false, Update.sameSigners(new byte[][]{}, new byte[][]{}));
        eq("null", false, Update.sameSigners(null, new byte[][]{c1}));
        eq("空の証明書", false, Update.sameSigners(new byte[][]{{}}, new byte[][]{{}}));

        // 1.26.1（使う人 11/7「B 配り口とアプリ」）: 許可した網の配り口のサーバーに届かない時だけ Tailscale の配り口のサーバーへ
        // 本物の住所（Update.HOSTS の中身）の一致は private の試験が見る＝ここは形だけ・順の試験は試しの並びで
        for (String h : Update.HOSTS) eq("HOSTS は http:// で始まり口が付く", true, h.matches("http://[^/:]+:[1-9][0-9]{0,4}"));
        if (Update.HOSTS.length >= 2) {
            eq("HOSTS の最後は Tailscale", true, tsHost(Update.HOSTS[Update.HOSTS.length - 1]));
            eq("HOSTS の最初は Tailscale でない（先に許可した網）", false, tsHost(Update.HOSTS[0]));
        }
        // 2026-12-17（段1a）: 実際に読む先は hosts()。既定は HOSTS（他のアプリは今のまま）・useHosts で替える（Tact は組む時の既定へ）・null は無視・空は読む先なし
        eq("既定の読む先は HOSTS", java.util.Arrays.asList(Update.HOSTS).toString(), java.util.Arrays.asList(Update.hosts()).toString());
        Update.useHosts(new String[]{"http://172.16.10.5:8791"});
        eq("useHosts で替わる", "[http://172.16.10.5:8791]", java.util.Arrays.asList(Update.hosts()).toString());
        Update.useHosts(null);
        eq("null は無視", "[http://172.16.10.5:8791]", java.util.Arrays.asList(Update.hosts()).toString());
        String[] given = {"http://172.16.10.6:8791"};
        Update.useHosts(given);
        given[0] = "http://evil:1";
        eq("渡した配列を後から書き換えられても替わらない", "[http://172.16.10.6:8791]", java.util.Arrays.asList(Update.hosts()).toString());
        Update.useHosts(new String[0]);
        eq("空は読む先なし", 0, Update.hosts().length);
        try {
            Update.firstReached(Update.hosts(), h -> "x");
            eq("読む先なしは IOException", "IOException", "投げない");
        } catch (java.io.IOException ex) {
            eq("読む先なしは IOException", true, ex instanceof java.io.IOException && !(ex instanceof Update.Answered));
        }
        Update.useHosts(Update.HOSTS);
        final String[] hosts = {"http://172.16.10.5:8791", "http://100.64.0.67:8791"};
        eq("読む先","http://100.64.0.67:8791/app/com.example.remote/apk", Update.url(hosts[1], "com.example.remote", "apk"));
        final java.util.List<String> tried = new java.util.ArrayList<>();
        try {
            Update.Got<String> g = Update.firstReached(hosts, h -> {
                tried.add(h);
                if (h.contains("172.16")) throw new java.net.ConnectException("unreachable");
                return "latest@" + h;
            });
            eq("届かない時は Tailscale の答え", "latest@http://100.64.0.67:8791", g.value);
            eq("答えた住所（apk も同じ所から）", "http://100.64.0.67:8791", g.host);
            eq("LAN の住所から順に試した", "[http://172.16.10.5:8791, http://100.64.0.67:8791]", tried.toString());
            tried.clear();
            g = Update.firstReached(hosts, h -> {
                tried.add(h);
                return null;   // 置いていない（404）も届いた答え
            });
            eq("LAN の住所で答えたら Tailscale は試さない", 1, tried.size());
            eq("答えが null（置いていない）でも LAN の住所", "http://172.16.10.5:8791", g.host);
        } catch (java.io.IOException ex) {
            eq("投げない筈", null, ex.toString());
        }
        tried.clear();
        String err = null;
        try {
            Update.firstReached(hosts, h -> {
                tried.add(h);
                throw new Update.Answered("answered 403");   // 届いて断られた（Updater.Fail の元）＝次は試さない
            });
        } catch (java.io.IOException ex) {
            err = ex.getMessage();
        }
        eq("届いて断られたらそのまま", "answered 403", err);
        eq("断られたら Tailscale は試さない", 1, tried.size());
        err = null;
        try {
            Update.firstReached(hosts, h -> {
                throw new java.net.SocketTimeoutException("timeout " + h);
            });
        } catch (java.io.IOException ex) {
            err = ex.getMessage();
        }
        eq("どちらにも届かなければ最後の訳", "timeout http://100.64.0.67:8791", err);

        // 1.28（査読 R6 軽微8）: 境目（大きさ 64MB ちょうど・versionCode は配り口のサーバーと同じ 2147483647 まで）・2 つ目の住所の Answered
        String big = "{\"version_code\":12,\"version_name\":\"1.11\",\"sha256\":\"" + sha + "\",\"size\":";
        eq("大きさ 64MB ちょうどは通す", 64L * 1024 * 1024, Update.parse(big + (64 * 1024 * 1024) + "}").size);
        eq("大きさ 64MB＋1 は断る", true, throwsOn(big + (64 * 1024 * 1024 + 1) + "}"));
        String top = "{\"version_name\":\"1.11\",\"sha256\":\"" + sha + "\",\"size\":1,\"version_code\":";
        eq("versionCode 2147483647 は通す（配り口のサーバー の 0 < code < 2**31 と同じ）", Integer.MAX_VALUE, Update.parse(top + "2147483647}").code);
        eq("versionCode 2147483648 は断る", true, throwsOn(top + "2147483648}"));
        tried.clear();
        err = null;
        try {
            Update.firstReached(hosts, h -> {
                tried.add(h);
                if (h.contains("172.16")) throw new java.net.ConnectException("unreachable");
                throw new Update.Answered("answered 404 at ts");   // 2 つ目で届いて断られた
            });
        } catch (Update.Answered ex) {
            err = "Answered: " + ex.getMessage();
        } catch (java.io.IOException ex) {
            err = "IOException: " + ex.getMessage();
        }
        eq("2 つ目から Answered が出たらそのまま投げる", "Answered: answered 404 at ts", err);
        eq("2 つとも試した", 2, tried.size());

        // 1.28（査読 R6 重要1）: 取り込みの途中で切れた・空きが無い＝画面の言葉（前は「許可した Wi-Fi に…」＝Updater.asFail が使う）
        eq("時間切れは「途中で切れた」に包む", "ダウンロードが途中で切れました（SocketTimeoutException）",
                Update.cutWhy(new java.net.SocketTimeoutException("Read timed out")));
        eq("接続のリセットも", "ダウンロードが途中で切れました（SocketException）", Update.cutWhy(new java.net.SocketException("reset")));
        eq("届いた上の失敗（Answered＝Fail）はそのまま", null, Update.cutWhy(new Update.Answered("ダウンロードしたファイルが壊れています（sha256）")));
        eq("空きが足りていれば何も言わない", null, Update.spaceWhy(64L * 1024 * 1024, 64L * 1024 * 1024));
        eq("空きが足りない（MB は切り上げ）", "空きが足りません（2 MB 要ります）", Update.spaceWhy(1048576, 1048577));
        eq("空きが 0", "空きが足りません（1 MB 要ります）", Update.spaceWhy(0, 81234));

        System.out.println("UpdateTest: " + (count - fails) + "/" + count + " 通った");
        if (fails > 0) System.exit(1);
    }
}
