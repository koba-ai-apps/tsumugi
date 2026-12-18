package io.github.kobaaiapps.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 「直してほしい」の一言を配り口のサーバーへ送る（共通の部品）。
 *
 * 送り先は新しい版と同じ配り口のサーバー（{@link Update#HOSTS} の住所）の {@code POST /app/<パッケージ名>/feedback}。
 * 許可した網の住所に届かない時だけ次の住所（Tailscale）へ。受け側のサーバーが一言を溜める作り（この部品は送るだけ）。
 *
 * Android に頼らない（java.net だけ・Android 5 でも動く）。画面の糸では呼ばない（裏の thread で）。
 */
public final class Feedback {
    private Feedback() {}

    /** 一言の字数（配り口のサーバーの FB_MAX と同じ）。 */
    public static final int MAX = 300;

    /**
     * 改行と制御の字（Cc・Cf）と一人だけのサロゲート（Cs）を空白に替え、前後の空白（全角空白・NBSP も＝Python の str.strip と同じ）を
     * 落とす（配り口のサーバーの app_dist_lan.clean と同じ決まり・査読 11/11 の 5・6）。
     */
    public static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int t = Character.getType(cp);
            if (t == Character.CONTROL || t == Character.FORMAT || t == Character.SURROGATE) b.append(' ');
            else b.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        int st = 0, en = b.length();
        while (st < en && space(b.charAt(st))) st++;
        while (en > st && space(b.charAt(en - 1))) en--;
        return b.substring(st, en);
    }

    private static boolean space(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /** 字数（Python の len＝符号点の数で数える）。 */
    public static int length(String s) {
        return s.codePointCount(0, s.length());
    }

    /** 送る前の確かめ。送れるなら null・送れないなら画面の言葉。 */
    public static String check(String body) {
        String c = clean(body);
        if (c.isEmpty()) return "一言を書いてください";
        if (length(c) > MAX) return "長すぎます（" + MAX + "字まで）";
        return null;
    }

    /** 送る本文（JSON）。 */
    public static String json(String body, String ver, String dev) {
        return "{\"body\":" + quote(clean(body)) + ",\"ver\":" + quote(cut(clean(ver), 20)) + ",\"dev\":" + quote(cut(clean(dev), 40)) + "}";
    }

    private static String cut(String s, int n) {
        return length(s) <= n ? s : s.substring(0, s.offsetByCodePoints(0, n));
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }

    /** 配り口のサーバーの答えの番号を画面の言葉に（200 は null）。 */
    public static String why(int code) {
        switch (code) {
            case 200: return null;
            case 403: return AWAY;
            case 429: return "少し待ってから送ってください";
            case 507: return "受け口がいっぱいです（作った人に知らせてください）";
            case 400: case 413: return "送れませんでした（長さか形）";
            default: return "送れませんでした（" + code + "）";
        }
    }

    /** 届かなかった時の言葉（網の外で Tailscale の無いスマホ）。Updater.AWAY と同じ言い方（ここは Android に頼らない＝写す）。 */
    public static final String AWAY = "Wi-Fi につないでから送ってください（外では送れません）";
    /** 書けた後に答えが来なかった（届いたかもしれない）。最悪の待ちは (5＋15 秒)×2 住所＝40 秒＝画面は送っている間 釦を押せなくする。 */
    public static final String UNSURE = "届いたか分かりません（少しして同じ事を送るなら一度だけ）";

    /**
     * 送る。送れたら null・送れなければ画面の言葉。裏の thread で呼ぶ。
     * pkg＝このアプリのパッケージ名・ver＝版の名前・dev＝端末の名前（Build.MODEL など）。
     */
    public static String send(String pkg, String body, String ver, String dev) {
        return send(Update.hosts(), pkg, body, ver, dev, 5000);
    }

    /** 送る先を選べる形（試験が偽の配り口のサーバーを渡す）。 */
    public static String send(String[] hosts, final String pkg, String body, String ver, String dev, final int connectMs) {
        String bad = check(body);
        if (bad != null) return bad;
        final byte[] data = json(body, ver, dev).getBytes(StandardCharsets.UTF_8);
        try {
            Update.Got<Integer> code = Update.firstReached(hosts, new Update.At<Integer>() {
                public Integer at(String host) throws IOException {
                    HttpURLConnection h = (HttpURLConnection) new URL(Update.url(host, pkg, "feedback")).openConnection();
                    try {
                        h.setConnectTimeout(connectMs);
                        h.setReadTimeout(15000);
                        h.setInstanceFollowRedirects(false);
                        h.setRequestMethod("POST");
                        h.setDoOutput(true);
                        h.setFixedLengthStreamingMode(data.length);
                        h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        h.setRequestProperty("Connection", "close");
                        try (OutputStream o = h.getOutputStream()) {
                            o.write(data);
                        }
                        int c;
                        try {
                            c = h.getResponseCode();
                        } catch (IOException ex) {
                            // 査読 9: 書けた後の失敗は届いたかもしれない＝次の住所で二度送らない
                            throw new Update.Answered(UNSURE);
                        }
                        drain(c >= 400 ? h.getErrorStream() : h.getInputStream());
                        return c;   // 届いた＝次の住所は試さない
                    } finally {
                        h.disconnect();
                    }
                }
            });
            return why(code.value);
        } catch (Update.Answered ex) {
            return ex.getMessage();
        } catch (IOException ex) {
            return AWAY;
        } catch (RuntimeException ex) {   // 査読 10: 権限・画面の糸から呼んだ等でアプリごと落とさない
            return "送れませんでした（" + ex.getClass().getSimpleName() + "）";
        }
    }

    private static void drain(InputStream in) {
        if (in == null) return;
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = i.read(buf)) > 0 && b.size() < 4096) b.write(buf, 0, n);
        } catch (IOException ignored) {
        }
    }
}
