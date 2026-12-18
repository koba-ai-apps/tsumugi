import com.sun.net.httpserver.HttpServer;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.kobaaiapps.update.Feedback;

/** 「直してほしい」の共通の部品（android-common/update の Feedback・11/11）の試験。javac と java だけ（偽の配り口のサーバーは JDK の HttpServer）。 */
public class FeedbackTest {
    static int n;

    static void eq(Object want, Object got, String what) {
        n++;
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": " + want + " != " + got);
    }

    public static void main(String[] a) throws Exception {
        eq("字が 小さい", Feedback.clean(" 字が\n小さい​ "), "改行・ゼロ幅は空白に・前後は落とす");
        eq("", Feedback.clean(null), "null は空");
        eq("", Feedback.clean("　  "), "全角空白・NBSP だけは空（Python の strip と同じ）");
        eq("a", Feedback.clean("a\ud83d"), "一人だけのサロゲートは空白に（配り口のサーバー と同じ）");
        eq("あ　い", Feedback.clean("　あ　い　"), "間の全角空白は残す");
        eq("一言を書いてください", Feedback.check(" \n\t "), "空は送らない");
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 300; i++) s.append("😀");   // 絵文字は2つの char＝符号点で数える（配り口のサーバーの len と同じ）
        eq(null, Feedback.check(s.toString()), "300 字までは送る");
        eq("長すぎます（300字まで）", Feedback.check(s + "あ"), "301 字は送らない");
        eq("{\"body\":\"a\\\"b\\\\c\",\"ver\":\"1.10\",\"dev\":\"X7 Pro\"}", Feedback.json("a\"b\\c", "1.10", "X7 Pro"), "JSON の引用");
        eq("{\"body\":\"x\",\"ver\":\"\",\"dev\":\"" + "d".repeat(40) + "\"}", Feedback.json("x", null, "d".repeat(50)), "端末の名前は 40 字まで");
        eq(null, Feedback.why(200), "200 は送れた");
        eq("少し待ってから送ってください", Feedback.why(429), "429");

        // 偽の配り口のサーバー
        AtomicReference<String> got = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicInteger answer = new AtomicInteger(200);
        HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hs.createContext("/", ex -> {
            path.set(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            try (InputStream in = ex.getRequestBody()) {
                got.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            byte[] b = "{\"ok\": true}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(answer.get(), b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        hs.start();
        try {
            String host = "http://127.0.0.1:" + hs.getAddress().getPort();
            String dead = "http://127.0.0.1:1";   // 届かない（つながらない）＝次の住所
            eq(null, Feedback.send(new String[]{dead, host}, "com.example.amp", "音量の字が\n小さい", "1.10", "X7 Pro", 2000), "届いた先で送れた");
            eq("POST /app/com.example.amp/feedback", path.get(), "道");
            eq("{\"body\":\"音量の字が 小さい\",\"ver\":\"1.10\",\"dev\":\"X7 Pro\"}", got.get(), "送った本文");
            answer.set(429);
            eq("少し待ってから送ってください", Feedback.send(new String[]{host, dead}, "com.example.amp", "もう一つ", "1.10", "X7", 2000), "429 の言葉");
            answer.set(403);
            eq(Feedback.AWAY, Feedback.send(new String[]{host}, "com.example.amp", "x", "1", "X7", 2000), "403＝網の外");
            got.set(null);
            eq("一言を書いてください", Feedback.send(new String[]{host}, "com.example.amp", "  ", "1", "X7", 2000), "空は送らない");
            eq(null, got.get(), "空の時は 配り口のサーバー へ行かない");
            eq(Feedback.AWAY, Feedback.send(new String[]{dead}, "com.example.amp", "x", "1", "X7", 2000), "どこにも届かない");
        } finally {
            hs.stop(0);
        }
        System.out.println("FeedbackTest ok（" + n + "）");
    }
}
