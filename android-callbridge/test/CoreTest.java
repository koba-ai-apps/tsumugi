import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import io.github.kobaaiapps.tsumugi.core.AutoStart;
import io.github.kobaaiapps.tsumugi.core.CallBook;
import io.github.kobaaiapps.tsumugi.core.CamOps;
import io.github.kobaaiapps.tsumugi.core.ContactPick;
import io.github.kobaaiapps.tsumugi.core.BookRefs;
import io.github.kobaaiapps.tsumugi.core.BookWire;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.LineRec;
import io.github.kobaaiapps.tsumugi.core.DialRule;
import io.github.kobaaiapps.tsumugi.core.Door;
import io.github.kobaaiapps.tsumugi.core.Keep;
import io.github.kobaaiapps.tsumugi.core.History;
import io.github.kobaaiapps.tsumugi.core.Jitter;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.Link;
import io.github.kobaaiapps.tsumugi.core.Nets;
import io.github.kobaaiapps.tsumugi.core.PairCode;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.Pcm;
import io.github.kobaaiapps.tsumugi.core.RecvLink;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.RingTap;
import io.github.kobaaiapps.tsumugi.core.Relay;
import io.github.kobaaiapps.tsumugi.core.RelayClient;
import io.github.kobaaiapps.tsumugi.core.SelfCert;
import io.github.kobaaiapps.tsumugi.core.SendQueue;
import io.github.kobaaiapps.tsumugi.core.Session;
import io.github.kobaaiapps.tsumugi.core.ShellTwin;
import io.github.kobaaiapps.tsumugi.core.TelecomDump;
import io.github.kobaaiapps.tsumugi.core.TestHook;
import io.github.kobaaiapps.tsumugi.core.Where;
import io.github.kobaaiapps.tsumugi.core.Wire;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * 核（繋ぎの言葉・音の符号・QR の字・着信の進み方・画面の言葉・中継ごしの受け手）の試験。javac と java だけ。
 *   java CoreTest [証明書の入った PKCS12 合言葉]   … 渡すと TLS の線（指紋留め・名乗り・連携）も試す（test.sh が keytool で作って渡す）
 *   java CoreTest --ulaw-table                    … μ-law の符号 65536 個を 1 行 1 個で出す（PC 側の表と diff する）
 *   java CoreTest --pc <住所> <口> <指紋> <合言葉>   … 本物の PC の受け手（Python）に連携 → 名乗り → probe まで通す（test-both.sh の通し）
 *   java CoreTest --relay <口>                     … 本物の中継（relay.py・127.0.0.1）ごしに 回線の核 ⇔ 受け手の核 を通す（test-relay.sh の通し）
 *   java CoreTest --selfcert <置き場>              … 自作の証明書（DER）を書き出す（test.sh が openssl で読めるかを見る）
 */
public class CoreTest {
    static int fails = 0, n = 0;

    /** 1.1.2: 係を自分で起こす端末の見分け・命令・問いの形。 */
    static void ownStart() {
        ok(io.github.kobaaiapps.tsumugi.core.OwnStart.needed("Mediatek", "mt6899") && io.github.kobaaiapps.tsumugi.core.OwnStart.needed(null, "mt6899"),
                "自分で起こす: MediaTek の端末");
        ok(!io.github.kobaaiapps.tsumugi.core.OwnStart.needed("QTI", "qcom") && !io.github.kobaaiapps.tsumugi.core.OwnStart.needed("Google", "tokay")
                && !io.github.kobaaiapps.tsumugi.core.OwnStart.needed(null, null), "自分で起こす: ほかの端末（Snapdragon の回線の電話）は今までの UserService");
        String t = "0123456789abcdef0123456789abcdef";
        String c = io.github.kobaaiapps.tsumugi.core.OwnStart.command("/data/app/~~aB_-==/x.y-Zz==/base.apk", "a.b", "a.b.C", t, 7);
        ok(c.startsWith("(CLASSPATH='/data/app/~~aB_-==/x.y-Zz==/base.apk' exec ") && c.contains("--nice-name=a.b:shell a.b.C " + t + " 7)")
                && c.endsWith("&"), "自分で起こす: 命令の形（名前は UserService と同じ・裏へ回す）");
        String[][] bad = {{"/a'b.apk", "a.b", t}, {"/a b.apk", "a.b", t}, {"/a;b.apk", "a.b", t}, {"/a.apk", "a.b;id", t}, {"/a.apk", "a.b", "xyz"}, {null, "a.b", t}};
        int refused = 0;
        for (String[] b : bad) {
            try {
                io.github.kobaaiapps.tsumugi.core.OwnStart.command(b[0], b[1], "a.b.C", b[2], 7);
            } catch (IllegalArgumentException e) {
                refused++;
            }
        }
        ok(refused == bad.length, "自分で起こす: シェルの字になる物は断る（" + refused + "/" + bad.length + "）");
        ok(t.equals(io.github.kobaaiapps.tsumugi.core.OwnStart.tokenFor(io.github.kobaaiapps.tsumugi.core.OwnStart.ask(7, t), 7))
                && io.github.kobaaiapps.tsumugi.core.OwnStart.tokenFor("6 " + t, 7) == null && io.github.kobaaiapps.tsumugi.core.OwnStart.tokenFor("7 " + t + " x", 7) == null
                && io.github.kobaaiapps.tsumugi.core.OwnStart.tokenFor("7 zz", 7) == null && io.github.kobaaiapps.tsumugi.core.OwnStart.tokenFor(null, 7) == null,
                "自分で起こす: 同じ版への正しい問いだけ渡し直す");
    }

    static void ok(boolean c, String what) {
        n++;
        if (c) System.out.println("ok   " + what);
        else {
            fails++;
            System.out.println("NG   " + what);
        }
    }

    interface Thrower {
        void run() throws Exception;
    }

    static boolean throwsAny(Thrower t) {
        try {
            t.run();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** Link.Refused(why) で落ちるか（線が返ったら閉じる）。 */
    static boolean throwsRefused(Thrower t, String why) {
        try {
            t.run();
            return false;
        } catch (Link.Refused e) {
            return why.equals(e.why);
        } catch (Exception e) {
            return false;
        }
    }

    /** 試しの許す網（本物の許可した網は試験に書かない＝本物の範囲は private/PrivateTest が見る・172.16.10＝試しA・172.16.100＝試しB）。 */
    static final String TEST_NETS = "172.16.10.0/24=試しA,172.16.100.0/24=試しB";

    public static void main(String[] args) throws Exception {
        if (!Nets.use(TEST_NETS)) {   // どの入り方でも試しの網で試す（組む時の既定に頼らない）
            System.out.println("NG   試しの網を決められない: " + TEST_NETS);
            System.exit(1);
        }
        if (args.length == 1 && args[0].equals("--ulaw-table")) {
            StringBuilder b = new StringBuilder();
            for (int v = -32768; v <= 32767; v++) b.append(String.format("%02x\n", Pcm.ulaw1((short) v) & 0xFF));
            System.out.print(b);
            return;
        }
        if (args.length == 5 && args[0].equals("--pc")) {
            againstPc(args[1], Integer.parseInt(args[2]), args[3], args[4]);
            return;
        }
        if (args.length == 2 && args[0].equals("--selfcert")) {
            try (FileOutputStream o = new FileOutputStream(args[1])) {
                o.write(SelfCert.make().der);
            }
            return;
        }
        if (args.length == 2 && args[0].equals("--relay")) {
            relayFlow(Integer.parseInt(args[1]), null);
            System.out.println();
            System.out.println(fails == 0 ? "中継の通し: 全部通った（" + n + "）" : "中継の通し: " + fails + " 件落ちた");
            System.exit(fails > 0 ? 1 : 0);
        }
        LateProbe late = new LateProbe();   // 15 秒かかるので裏で走らせ、最後に受け取る
        ownStart();
        short[] lr = {1, 10, 2, 20, 32000, 32000, -32000, -32000};
        ok(java.util.Arrays.equals(Pcm.side(lr, 6, 0), new short[]{1, 2, 32000}) && java.util.Arrays.equals(Pcm.side(lr, 8, 1), new short[]{10, 20, 32000, -32000}),
                "左右に分ける: 読めた分だけ・左と右");
        ok(java.util.Arrays.equals(Pcm.add(Pcm.side(lr, 8, 0), Pcm.side(lr, 8, 1)), new short[]{11, 22, 32767, -32768}), "2つの声を足す: 割れる所は天井で止める");
        json();
        wire();
        pcm();
        qr();
        session();
        words();
        qr2();
        selfCert();
        recvParts();
        recvSession();
        dialRule();
        telecomDump();
        sessionDial();
        ringTap();
        recvDial();
        outParts();
        sessionOut();
        recvOut();
        recvApp();
        recvBack();
        lineFuzz();
        recvFuzz();
        slowPeers();
        resumeJoin();
        f7Rec();
        camOps();
        shellTwin();
        where();
        pcDirect();
        doorParts();
        nets();
        contactPick();
        bookParts();
        bookLine();
        try (FakeRelay fr = new FakeRelay()) {
            directFlow(fr);
        }
        try (FakeRelay fr = new FakeRelay()) {
            relayFlow(fr.port(), fr);
        }
        late.check();
        if (args.length == 2) tls(args[0], args[1]);
        System.out.println();
        System.out.println(fails == 0 ? "核の試験: 全部通った（" + n + "）" : "核の試験: " + fails + " 件落ちた");
        if (fails > 0) System.exit(1);
    }

    // ---- JSON

    static void json() {
        Map<String, Object> m = Json.obj("t", "ring", "name", "山田 \"太郎\"\\\n", "v", 1L, "mute", true);
        Map<String, Object> r = Json.read(Json.write(m));
        ok(r.equals(m), "JSON: 書いて読むと同じ（引用符・\\・改行・数・真偽）");
        ok(Json.read(" { \"a\" : -12 , \"b\":\"\\u3042\" } ").equals(Json.obj("a", -12L, "b", "あ")), "JSON: 空白・負の数・\\u");
        ok(Json.read("{}").isEmpty(), "JSON: 空");
        for (final String bad : new String[]{"", "[]", "{\"a\":{}}", "{\"a\":[1]}", "{\"a\":1.5}", "{\"a\":null}", "{\"a\":1}x", "{\"a\"}", "{\"a\":\"x}",
                "{\"a\":1,}", "{\"a\":1234567890123456789012}"}) {
            ok(throwsAny(() -> Json.read(bad)), "JSON: 断る " + bad);
        }
        StringBuilder big = new StringBuilder("{\"a\":\"");
        for (int i = 0; i < 5000; i++) big.append('x');
        final String bigS = big.append("\"}").toString();
        ok(throwsAny(() -> Json.read(bigS)), "JSON: 長すぎる物は断る");
        ok(Json.str(r, "nope").isEmpty() && Json.num(r, "nope", 7) == 7 && Json.str(r, "v").isEmpty(), "JSON: 無い欄・型の違う欄は既定の値");
    }

    // ---- 枠

    static void wire() throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Wire.writeJson(o, Json.obj("t", "ping"));
        Wire.write(o, Wire.AUDIO, new byte[320]);
        InputStream in = new ByteArrayInputStream(o.toByteArray());
        Wire.Frame a = Wire.read(in), b = Wire.read(in);
        ok(a.type == Wire.JSON && Json.str(a.json(), "t").equals("ping") && b.type == Wire.AUDIO && b.body.length == 320, "枠: 制御と音を続けて読める");
        ok(throwsAny(() -> Wire.read(in)), "枠: 線が閉じたら例外");
        ok(throwsAny(() -> Wire.read(new ByteArrayInputStream(new byte[]{'X', 0, 0}))), "枠: 知らない種別は断る");
        ok(throwsAny(() -> Wire.read(new ByteArrayInputStream(new byte[]{'A', 0x10, 0}))), "枠: 長すぎる音は断る");
        ok(throwsAny(() -> Wire.read(new ByteArrayInputStream(new byte[]{'J', 0x20, 0}))), "枠: 長すぎる制御は断る");
        ok(throwsAny(() -> Wire.pack(Wire.AUDIO, new byte[Wire.MAX_AUDIO + 1])) && throwsAny(() -> Wire.pack((byte) 'Z', new byte[1])), "枠: 送る側も上限と種別を守る");
        ok(throwsAny(() -> Wire.read(new ByteArrayInputStream(new byte[]{'J', 0, 2, '{'})).json()), "枠: 途中で切れた枠は例外");
    }

    // ---- 音

    static void pcm() throws IOException {
        ok((Pcm.ulaw1((short) 0) & 0xFF) == 0xFF && (Pcm.ulaw1((short) 32767) & 0xFF) == 0x80 && (Pcm.ulaw1((short) -32768) & 0xFF) == 0x00, "μ-law: 0・最大・最小の符号");
        boolean sym = true, close = true;
        for (int v = 1; v <= 32767; v++) {
            int p = Pcm.ulaw1((short) v) & 0xFF, q = Pcm.ulaw1((short) -v) & 0xFF;
            if ((p ^ q) != 0x80) sym = false;
            int back = Pcm.unulaw(new byte[]{(byte) p})[0];
            int tol = Math.max(8, v / 16 + 8);   // 段の幅（大きい音ほど粗い）
            if (Math.abs(back - Math.min(v, 32635)) > tol) close = false;
        }
        ok(sym, "μ-law: 正と負で符号の印だけ違う");
        ok(close, "μ-law: 戻した値が段の幅の内");
        short[] one = new short[Pcm.FRAME];
        for (int i = 0; i < one.length; i++) one[i] = (short) (Math.sin(2 * Math.PI * 440 * i / Pcm.RATE) * 8000);
        ok(Pcm.ulaw(one, one.length).length == 320 && Pcm.peak(one, one.length) > 7900, "μ-law: 20ms は 320 バイト・大きさを測れる");

        // 48k → 16k: 1kHz は通り、12kHz（16k では表せない高さ）は消える
        Pcm.Down3 d = new Pcm.Down3();
        short[] lo = new short[4800], hi = new short[4800];
        for (int i = 0; i < lo.length; i++) {
            lo[i] = (short) (Math.sin(2 * Math.PI * 1000 * i / 48000.0) * 10000);
            hi[i] = (short) (Math.sin(2 * Math.PI * 12000 * i / 48000.0) * 10000);
        }
        short[] lo16 = d.feed(lo, lo.length);
        short[] hi16 = new Pcm.Down3().feed(hi, hi.length);
        ok(lo16.length == 1600 && Pcm.peak(lo16, lo16.length) > 9000, "間引き: 1kHz は通る（" + Pcm.peak(lo16, lo16.length) + "）");
        // 鳴り始めの一瞬（急に始まる音は広い高さを含む）を除いて測る
        short[] hiTail = java.util.Arrays.copyOfRange(hi16, 100, hi16.length);
        ok(Pcm.peak(hiTail, hiTail.length) < 100, "間引き: 12kHz は消える（" + Pcm.peak(hiTail, hiTail.length) + "）");
        Pcm.Down3 d2 = new Pcm.Down3();
        int total = d2.feed(lo, 1000).length + d2.feed(lo, 1001).length + d2.feed(lo, 999).length;
        ok(total == 1000, "間引き: 半端な数で続けて呼んでも 3 つに 1 つ（" + total + "）");

        // 重ね合わせ
        Pcm.Mixer m = new Pcm.Mixer();
        short[] up = {100, 200, 300};
        m.up(up, 3);
        short[] mix = m.down(new short[]{1000, 1000, 1000, 1000, 30000}, 5);
        ok(mix[0] == 1100 && mix[1] == 1200 && mix[2] == 1300 && mix[3] == 1000, "重ね: 送り込んだ声を順に足す・無ければ相手の声だけ");
        m.up(new short[]{30000}, 1);
        ok(m.down(new short[]{30000}, 1)[0] == 32767, "重ね: あふれは上限で止める");
        short[] lots = new short[Pcm.RATE];
        for (int i = 0; i < lots.length; i++) lots[i] = (short) (i % 1000);
        m.up(lots, lots.length);
        short[] got = m.down(new short[1], 1);
        ok(got[0] == (short) ((Pcm.RATE - Pcm.RATE / 2) % 1000), "重ね: 溜まりすぎは古い方を捨てる（遅れを溜めない）");
        level();
        wavFeed();
    }

    /** 0.5.10: 小さい声の持ち上げ（Pcm.Level）。声らしい音＝1 秒のうち 0.6 秒鳴って 0.4 秒は静か（息継ぎ）を 20ms ずつ流す。 */
    static void level() {
        // 11/26 の回線の電話の録音だけの大きさ（mean -43.7 dB）に近い小さな声: 300Hz の振れ 600（RMS 約 424＝-38 dBFS）と、静かな間の雑音（振れ 20）
        Pcm.Level lv = new Pcm.Level(8);
        java.util.Random rnd = new java.util.Random(7);
        double ss = 0, ssIn = 0;
        long cnt = 0;
        int outPk = 0;
        for (int f = 0; f < 50 * 20; f++) {   // 20 秒
            short[] b = new short[Pcm.FRAME];
            boolean talk = (f % 50) < 30;
            for (int i = 0; i < b.length; i++) {
                double t = (f * Pcm.FRAME + i) / (double) Pcm.RATE;
                b[i] = (short) ((talk ? Math.sin(2 * Math.PI * 300 * t) * 600 : 0) + rnd.nextGaussian() * 20 / 3);
            }
            short[] o = lv.apply(b, b.length);
            outPk = Math.max(outPk, Pcm.peak(o, o.length));
            if (f >= 50 * 10 && talk) {   // 後半 10 秒の声の所
                for (int i = 0; i < o.length; i++) {
                    ss += o[i] * (double) o[i];
                    ssIn += b[i] * (double) b[i];
                    cnt++;
                }
            }
        }
        double rms = Math.sqrt(ss / cnt), rmsIn = Math.sqrt(ssIn / cnt);
        ok(rms > Pcm.Level.TARGET * 0.8 && rms < Pcm.Level.TARGET * 1.2, String.format("持ち上げ: 小さな声（RMS %.0f）を目当て %d の近くまで上げる（%.0f・%.1f 倍）",
                rmsIn, Pcm.Level.TARGET, rms, lv.gain()));
        ok(outPk <= Pcm.Level.CEIL, "持ち上げ: 割れない上限を越えない（" + outPk + "）");

        // 静かな間の雑音だけ（声が無い）は持ち上げない
        Pcm.Level q = new Pcm.Level(8);
        for (int f = 0; f < 50 * 10; f++) {
            short[] b = new short[Pcm.FRAME];
            for (int i = 0; i < b.length; i++) b[i] = (short) (rnd.nextGaussian() * 20);
            q.apply(b, b.length);
        }
        ok(q.top() < 1.05, String.format("持ち上げ: 雑音だけ（-64 dBFS）は持ち上げない（%.2f 倍）", q.top()));
        // 監査1巡目: FLOOR より大きい一定の雑音（ブーンという音・RMS 300＝-40 dBFS）だけが続いても持ち上げない（床がその大きさになる）
        Pcm.Level hum = new Pcm.Level(8);
        for (int f = 0; f < 50 * 10; f++) {
            short[] b = new short[Pcm.FRAME];
            for (int i = 0; i < b.length; i++) b[i] = (short) (rnd.nextGaussian() * 300);
            hum.apply(b, b.length);
        }
        ok(hum.top() < 1.3, String.format("持ち上げ: 一定の雑音（-40 dBFS）だけは持ち上げない（%.2f 倍）", hum.top()));
        // 監査1巡目: 持ち上げている最中の一瞬のカチッという音（1 標本だけ 25000）で、その枠は割れず、次の枠からは倍率が戻る
        Pcm.Level click = new Pcm.Level(8);
        int cp = 0;
        double before = 0, after = 0, next = 9;
        for (int f = 0; f < 50 * 8; f++) {
            short[] b = new short[Pcm.FRAME];
            boolean talk = (f % 50) < 30;
            for (int i = 0; i < b.length; i++) b[i] = (short) (talk ? Math.sin(2 * Math.PI * 300 * (f * Pcm.FRAME + i) / (double) Pcm.RATE) * 300 : 0);
            if (f == 50 * 7 + 10) {
                before = click.gain();
                b[Pcm.FRAME - 1] = 25000;
            }
            short[] o = click.apply(b, b.length);
            if (f == 50 * 7 + 10) cp = Pcm.peak(o, o.length);
            if (f == 50 * 7 + 11) next = click.gain();
            if (f == 50 * 7 + 18) after = click.gain();
        }
        ok(cp <= Pcm.Level.CEIL && before > 4 && after > before * 0.9,
                String.format("持ち上げ: 一瞬の大きな音の枠は割れず（%d）、倍率は 0.2 秒で戻る（%.1f → %.1f 倍）", cp, before, after));
        ok(next < 1.5, String.format("持ち上げ: 抑えた次の枠は 1 枠 3dB までしか戻さない（%.2f 倍）", next));

        // 無音（0）は 0 のまま＝⚙ の「大きさ 0」の判定は変わらない
        Pcm.Level z = new Pcm.Level(8);
        int zp = 0;
        for (int f = 0; f < 200; f++) zp = Math.max(zp, Pcm.peak(z.apply(new short[Pcm.FRAME], Pcm.FRAME), Pcm.FRAME));
        ok(zp == 0, "持ち上げ: 無音は無音のまま");

        // 元から大きい声（録音アプリ並み）は替えない（小さくもしない）
        Pcm.Level big = new Pcm.Level(8);
        boolean same = true;
        for (int f = 0; f < 50 * 5; f++) {
            short[] b = new short[Pcm.FRAME];
            for (int i = 0; i < b.length; i++) b[i] = (short) (Math.sin(2 * Math.PI * 300 * (f * Pcm.FRAME + i) / (double) Pcm.RATE) * 12000);
            short[] o = big.apply(b, b.length);
            for (int i = 0; i < b.length; i++) if (o[i] != b[i]) same = false;
        }
        ok(same && big.top() == 1, "持ち上げ: 元から大きい声はそのまま（" + big.top() + " 倍）");
        // 上限いっぱいの振れ（エミュレーターの VOICE_CALL の雑音）も元のまま
        Pcm.Level full = new Pcm.Level(8);
        short[] fb = new short[Pcm.FRAME];
        for (int i = 0; i < fb.length; i++) fb[i] = (short) (i % 2 == 0 ? 32767 : -32768);
        short[] fo = full.apply(fb, fb.length);
        ok(java.util.Arrays.equals(fo, fb), "持ち上げ: 上限いっぱいの振れは元のまま");

        // 持ち上げた後に急に大きな声が来ても、その枠から割れない（すぐ下げる）・倍率の上限を守る
        Pcm.Level jump = new Pcm.Level(8);
        int jp = 0;
        for (int f = 0; f < 50 * 8; f++) {
            short[] b = new short[Pcm.FRAME];
            // 6 秒小さく話す（RMS 106・息継ぎあり＝倍率は上限まで）→ 急に大きな声が続く
            int amp = f < 50 * 6 ? ((f % 50) < 30 ? 150 : 0) : 16000;
            for (int i = 0; i < b.length; i++) b[i] = (short) (Math.sin(2 * Math.PI * 300 * (f * Pcm.FRAME + i) / (double) Pcm.RATE) * amp);
            short[] o = jump.apply(b, b.length);
            if (f == 50 * 6 - 1) ok(jump.gain() > 7.9 && jump.gain() <= 8, String.format("持ち上げ: 倍率は上限 8 倍まで（%.2f）", jump.gain()));
            if (f >= 50 * 6) jp = Math.max(jp, Pcm.peak(o, o.length));
        }
        ok(jp <= Pcm.Level.CEIL && jp > 15000, "持ち上げ: 急に大きな声が来ても割れない（" + jp + "）");
        ok(jump.gain() < 1.3, String.format("持ち上げ: 大きな声が続けば倍率は 1 近くへ戻る（%.2f）", jump.gain()));

        // 20ms でない半端な枠でも動く・入れた配列は替えない
        Pcm.Level odd = new Pcm.Level(4);
        short[] in = {100, -200, 300};
        short[] o3 = odd.apply(in, 3);
        ok(o3.length == 3 && in[0] == 100 && in[1] == -200 && odd.apply(new short[0], 0).length == 0, "持ち上げ: 半端な数・0 個でも動き、元の配列は替えない");
    }

    /** 16kHz・16bit・モノラルの WAV を作る（試しの音の部品の試験用）。extra＝fmt の後に挟む余計な塊の長さ（奇数なら詰め物つき）。 */
    static byte[] wav(short[] s, int rate, int ch, int bits, int extra) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        java.util.function.BiConsumer<Integer, Integer> le = (v, n) -> { for (int k = 0; k < n; k++) o.write((v >> (8 * k)) & 0xFF); };
        int pad = extra > 0 ? 8 + extra + (extra & 1) : 0;
        o.writeBytes("RIFF".getBytes()); le.accept(4 + 24 + pad + 8 + s.length * 2, 4); o.writeBytes("WAVE".getBytes());
        o.writeBytes("fmt ".getBytes()); le.accept(16, 4); le.accept(1, 2); le.accept(ch, 2); le.accept(rate, 4);
        le.accept(rate * ch * bits / 8, 4); le.accept(ch * bits / 8, 2); le.accept(bits, 2);
        if (extra > 0) { o.writeBytes("LIST".getBytes()); le.accept(extra, 4); o.writeBytes(new byte[extra + (extra & 1)]); }
        o.writeBytes("data".getBytes()); le.accept(s.length * 2, 4);
        for (short v : s) le.accept((int) v, 2);
        return o.toByteArray();
    }

    static void wavFeed() throws IOException {
        short[] s = {1000, -2000, 30000, 4};
        io.github.kobaaiapps.tsumugi.core.WavFeed f = io.github.kobaaiapps.tsumugi.core.WavFeed.parse(wav(s, 16000, 1, 16, 3));
        short[] buf = {9, 9, 9};
        f.put(buf, 3);
        ok(buf[0] == 1000 && buf[1] == -2000 && buf[2] == 30000 && !f.done(), "試しの音: 余計な塊を飛ばして WAV の中身で置き換える");
        short[] b2 = {9, 9, 9};
        f.put(b2, 3);
        ok(b2[0] == 4 && b2[1] == 0 && b2[2] == 0 && f.done(), "試しの音: 終わった後は無音");
        io.github.kobaaiapps.tsumugi.core.WavFeed g = io.github.kobaaiapps.tsumugi.core.WavFeed.parse(wav(s, 16000, 1, 16, 0));
        short[] m = {10, 10, 10, 10, 10};
        g.mix(m, 5);
        ok(m[0] == 1010 && m[1] == -1990 && m[2] == 30010 && m[3] == 14 && m[4] == 10, "試しの音: 混ぜる時は足す・終わった後は元のまま");
        short[] big = {32000};
        io.github.kobaaiapps.tsumugi.core.WavFeed.parse(wav(new short[]{32000}, 16000, 1, 16, 0)).mix(big, 1);
        ok(big[0] == 32767, "試しの音: 混ぜたあふれは上限で止める");
        String[][] bad = {{"8000", "1", "16"}, {"16000", "2", "16"}, {"16000", "1", "8"}};
        for (String[] b : bad) {
            boolean threw = false;
            try {
                io.github.kobaaiapps.tsumugi.core.WavFeed.parse(wav(s, Integer.parseInt(b[0]), Integer.parseInt(b[1]), Integer.parseInt(b[2]), 0));
            } catch (IllegalArgumentException e) {
                threw = e.getMessage().contains("16kHz");
            }
            ok(threw, "試しの音: 形の違う WAV は断る（" + b[0] + "Hz・" + b[1] + "ch・" + b[2] + "bit）");
        }
        boolean threw = false;
        try {
            io.github.kobaaiapps.tsumugi.core.WavFeed.parse("not a wav file".getBytes());
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        ok(threw, "試しの音: WAV でない物は断る");
        ok(io.github.kobaaiapps.tsumugi.core.FromShell.ok(0x00400000) && io.github.kobaaiapps.tsumugi.core.FromShell.ok(0x10400000)
                && !io.github.kobaaiapps.tsumugi.core.FromShell.ok(0) && !io.github.kobaaiapps.tsumugi.core.FromShell.ok(0x10000000),
                "送り主: shell・root の印（FLAG_RECEIVER_FROM_SHELL）がある知らせだけ通す（監査 #5）");
        // 試しの入口から渡される道の WAV は、大きすぎれば読まずに断る（監査 2026-11-23 #5＝読み込みで電話の記憶を食わない）
        java.io.File wf = java.io.File.createTempFile("cbwav", ".wav");
        try {
            java.nio.file.Files.write(wf.toPath(), wav(s, 16000, 1, 16, 0));
            ok(io.github.kobaaiapps.tsumugi.core.WavFeed.read(wf).seconds() > 0, "試しの音: 道から読める（上限より小さい）");
            ok(io.github.kobaaiapps.tsumugi.core.WavFeed.MAX_BYTES >= 16000L * 2 * 60 && io.github.kobaaiapps.tsumugi.core.WavFeed.MAX_BYTES <= 16L << 20,
                    "試しの音: 上限は 1 分より長く 16MB 以下");
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(wf, "rw")) {
                raf.setLength(io.github.kobaaiapps.tsumugi.core.WavFeed.MAX_BYTES + 1);
            }
            threw = false;
            try {
                io.github.kobaaiapps.tsumugi.core.WavFeed.read(wf);
            } catch (IllegalArgumentException e) {
                threw = true;
            }
            ok(threw, "試しの音: 上限より大きい WAV は読まずに断る");
        } finally {
            wf.delete();
        }
        byte[] huge = wav(s, 16000, 1, 16, 2);
        huge[40] = (byte) 0xF0; huge[41] = (byte) 0xFF; huge[42] = (byte) 0xFF; huge[43] = (byte) 0x7F;   // 余計な塊の長さを巨大に
        threw = false;
        try {
            io.github.kobaaiapps.tsumugi.core.WavFeed.parse(huge);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        ok(threw, "試しの音: 塊の長さが壊れた WAV は落ちずに断る");
        byte[] pipe = wav(s, 16000, 1, 16, 0);
        for (int k = 40; k < 44; k++) pipe[k] = (byte) 0xFF;   // ffmpeg がパイプへ書いた WAV＝data の長さが不明
        ok(io.github.kobaaiapps.tsumugi.core.WavFeed.parse(pipe).seconds() == 4 / 16000.0, "試しの音: data の長さが不明なら残り全部");
    }

    // ---- QR の字と PC の札

    static final String FP = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
    /** 回線の宛先の代わり（0.4b の me）。 */
    static final String FP2 = "f7f7f7f7445566778899aabbccddeeff00112233445566778899aabbccddeeff";
    static final String CODE = "0123456789abcdef0123456789abcdef";

    static String qrText(String n, String h, String p, String f, String c) {
        return "KCB1|n=" + n + "|h=" + h + "|p=" + p + "|f=" + f + "|c=" + c;
    }

    static void qr() {
        Pc p = Pc.fromQr(qrText("DESK-PC", "172.16.100.4,100.64.0.51", "18778", FP, CODE));
        ok(p != null && p.name.equals("DESK-PC") && p.hosts.length == 2 && p.port == 18778 && p.fp.equals(FP) && p.code.equals(CODE) && !p.paired(), "QR: 正しい字を読める");
        ok(Pc.fromQr(qrText("PC", "172.16.100.4,8.8.8.8", "18778", FP, CODE)) == null, "QR: 外の住所が1つでも入っていれば断る");
        ok(Pc.fromQr(qrText("PC", "192.168.1.4", "18778", FP, CODE)) == null, "QR: 許可した網でない LAN は断る");
        ok(Pc.fromQr(qrText("PC", "example.com", "18778", FP, CODE)) == null, "QR: 名前の住所は断る");
        ok(Pc.fromQr(qrText("PC", "172.16.10.6", "80", FP, CODE)) == null && Pc.fromQr(qrText("PC", "172.16.10.6", "99999", FP, CODE)) == null, "QR: 変な口は断る");
        ok(Pc.fromQr(qrText("PC", "172.16.10.6", "18778", FP.substring(2), CODE)) == null && Pc.fromQr(qrText("PC", "172.16.10.6", "18778", FP.toUpperCase(), CODE)) == null, "QR: 指紋の形が違えば断る");
        ok(Pc.fromQr(qrText("PC", "172.16.10.6", "18778", FP, "short")) == null, "QR: 合言葉の形が違えば断る");
        ok(Pc.fromQr(qrText("P|C", "172.16.10.6", "18778", FP, CODE)) == null && Pc.fromQr(qrText("名前", "172.16.10.6", "18778", FP, CODE)) == null, "QR: 名前に使えない字は断る");
        ok(Pc.fromQr("https://example.com/") == null && Pc.fromQr(null) == null && Pc.fromQr("KCB2|n=a|h=b|p=c|f=d|c=e") == null, "QR: ほかの QR は断る");
        for (String h : new String[]{"172.16.10.2", "172.16.100.4", "100.64.0.1", "100.127.255.254", "100.64.0.61"}) ok(Pc.allowedHost(h), "住所: 許す " + h);
        for (String h : new String[]{"172.16.11.2", "100.63.0.1", "100.128.0.1", "10.0.0.1", "127.0.0.1", "172.16.10.0", "172.16.10.255", "172.16.010.2", "172.16.10",
                "172.16.10.2.3", "1e2.16.10.2", "172.16.10.256", ""}) ok(!Pc.allowedHost(h), "住所: 断る " + h);
        String tok = FP.replace('0', 'a');
        Pc paired = p.withToken("0123456789abcdef", tok);
        Pc back = Pc.load(paired.save());
        ok(back != null && back.paired() && back.token.equals(tok) && back.dev.equals("0123456789abcdef") && back.hosts.length == 2 && back.code.isEmpty(), "札: 覚えて読み直せる（合言葉は覚えない）");
        ok(Pc.load(p.save()) == null, "札: 連携の済んでいない物は読まない");
        List<Pc> two = new ArrayList<>();
        two.add(paired);
        two.add(paired);
        ok(Pc.loadAll(Pc.saveAll(two) + "こわれた行\n").size() == 2 && Pc.loadAll("").isEmpty() && Pc.loadAll(null).isEmpty(), "札: 並びの読み書き・こわれた行は飛ばす");
    }

    // ---- 着信の進み方

    static class Rec implements Session.Fx {
        final List<String> ev = new ArrayList<>();

        public void send(int pc, Map<String, Object> msg) {
            String t = Json.str(msg, "t"), by = Json.str(msg, "by"), why = Json.str(msg, "why");
            StringBuilder b = new StringBuilder("send" + pc + ":" + t + (by.isEmpty() ? "" : "/" + by) + (why.isEmpty() ? "" : "/" + why));
            if (t.equals("dialing")) b.append('/').append(Json.str(msg, "name"));
            if (t.equals("state")) b.append('/').append(Json.str(msg, "s"));
            if (msg.containsKey("keep")) b.append("/keep").append(msg.get("keep"));
            if (Boolean.TRUE.equals(msg.get("cb"))) b.append("/cb");
            ev.add(b.toString());
        }

        public void closePc(int pc) { ev.add("close" + pc); }
        public void guard() { ev.add("guard"); }
        public void answer() { ev.add("answer"); }
        public void hangUp() { ev.add("hangup"); }
        public void audioStart(int pc) { ev.add("audio" + pc); }
        public void audioPcLost() { ev.add("pclost"); }
        public void audioStop() { ev.add("stop"); }
        public void done(String why, int pc) { ev.add("done:" + why + "/" + pc); }
        public void wantDial(int pc) { ev.add("want" + pc); }
        public void dial() { ev.add("dial"); }
        long ticket;
        public void dial(long t) { ticket = t; dial(); }
        public void dialLost() { ev.add("dlost"); }
        public void dropDial(boolean byLost) { ev.add(byLost ? "dropdial:lost" : "dropdial"); }
        public void dialDone(String why, int pc) { ev.add("ddone:" + why + "/" + pc); }

        String take() {
            String s = String.join(" ", ev);
            ev.clear();
            return s;
        }
    }

    static void eq(String got, String want, String what) {
        ok(got.equals(want), what + (got.equals(want) ? "" : "\n       出た: " + got + "\n       欲しい: " + want));
    }

    // ---- 0.5.8: 回線の電話で話した通話もつむぎが録る（core/LineRec）・画面の言葉

    static void f7Rec() {
        // 着信か発信か: 鳴ってから 2 分の内に、間に待ち受けを挟まずに通話になった＝in
        eq(LineRec.dir(1000, 0, 5000), "in", "回線の電話の録音: 鳴った後に通話＝回線の電話で出た（in）");
        eq(LineRec.dir(-1, 0, 5000), "out", "回線の電話の録音: 鳴りを見ていない＝かけた（out）");
        eq(LineRec.dir(1000, 3000, 5000), "out", "回線の電話の録音: 鳴った後に一度終わった（出なかった）＝その後の通話はかけた物");
        eq(LineRec.dir(1000, 0, 1000 + LineRec.RING_TO_ANSWER_MS + 1), "out", "回線の電話の録音: 2 分より前の鳴りは数えない");
        eq(LineRec.dir(5000, 3000, 6000), "in", "回線の電話の録音: 前の通話の終わり → 鳴った → 出た＝in");
        // 出来（受け手で出た通話の判定＝ファイルが無い・大きさ 0 に、0 秒と片側の無音を足した）
        eq(LineRec.verdict("baton", "2026-11-26_120000_…_in.ogg", 30, 9000, false, -1, -1), "ok", "回線の電話の録音の出来: SIM が録れた（片側の大きさは分けて取れない＝見ない）");
        eq(LineRec.verdict("baton", "", 30, 9000, false, -1, -1), "empty", "回線の電話の録音の出来: ファイルが無い");
        eq(LineRec.verdict("baton", "a.ogg", 0.4, 9000, false, -1, -1), "zero", "回線の電話の録音の出来: 1 秒に満たない");
        eq(LineRec.verdict("baton", "a.ogg", 30, 0, false, -1, -1), "silent", "回線の電話の録音の出来: 大きさ 0");
        eq(LineRec.verdict("baton", "a.ogg", 30, 500, true, 0, 800), "far0", "回線の電話の録音の出来: LINE の相手の声が 0");
        eq(LineRec.verdict("baton", "a.ogg", 30, 500, true, 700, 0), "near0", "回線の電話の録音の出来: LINE の自分の声が 0");
        eq(LineRec.verdict("baton", "a.ogg", 30, 500, true, -1, 800), "farx", "回線の電話の録音の出来: LINE の相手の声を写せなかった（監査1巡目＝負を ok にしない）");
        eq(LineRec.verdict("baton", "a.ogg", 30, 500, true, 700, -1), "nearx", "回線の電話の録音の出来: LINE のマイクを開けなかった");
        eq(LineRec.verdict("baton", "a.ogg", 30, 500, true, 700, 800), "ok", "回線の電話の録音の出来: LINE の両側が録れた");
        eq(LineRec.verdict("app", "", 0, -1, false, -1, -1), "app", "回線の電話の録音の出来: 録音アプリに任せた");
        eq(LineRec.verdict("none", "", 0, -1, false, -1, -1), "none", "回線の電話の録音の出来: 誰も録っていない（録音アプリの係もつながっていない）");
        ok(!LineRec.bad("ok") && !LineRec.bad("app") && LineRec.bad("silent") && LineRec.bad("empty") && LineRec.bad("zero") && LineRec.bad("far0")
                && LineRec.bad("near0") && LineRec.bad("farx") && LineRec.bad("nearx") && LineRec.bad("none"),
                "回線の電話の録音の出来: 赤で出すのは Tsumugi の録音の不具合と、誰も録っていない時");
        // 通話の種類（電話の様子と音の形・監査1巡目＝LINE を知らせだけで決めない）
        final int N = LineRec.MODE_NORMAL, C = LineRec.MODE_IN_CALL, V = LineRec.MODE_IN_COMMUNICATION;
        eq(LineRec.kind(2, C, false, false, false, 0), "sim", "通話の種類: 通話の様子で音の形が通話＝SIM");
        eq(LineRec.kind(2, C, true, false, false, 0), "sim", "通話の種類: LINE の知らせが残っていても音の形が通話なら SIM（LINE は保留）");
        eq(LineRec.kind(2, V, true, false, false, 0), "line", "通話の種類: 音の形が VoIP で LINE の知らせ＝LINE");
        eq(LineRec.kind(0, V, false, true, false, 0), "line", "通話の種類: 見張りが落ちていても LINE がマイクを開いていれば LINE（電話の様子に載らない形も）");
        eq(LineRec.kind(2, N, true, false, false, 9000), "line", "通話の種類: 音の形を VoIP にしない LINE（実機で未確認）も、知らせと通話の様子で LINE（監査2巡目＝SIM と見ない）");
        eq(LineRec.kind(2, N, false, true, false, 9000), "line", "通話の種類: 知らせが無くても LINE のマイクと通話の様子で LINE");
        eq(LineRec.kind(0, N, true, false, false, 0), "none", "通話の種類: 古い LINE の知らせだけ（音の形が通常・マイクも通話の様子も無い）は通話でない＝マイクを録り続けない");
        eq(LineRec.kind(0, N, false, true, false, 0), "none", "通話の種類: LINE のマイクだけ（ボイスメッセージ等）は通話でない");
        eq(LineRec.kind(2, V, false, false, false, 9000), "other", "通話の種類: 通話の様子で VoIP の形でも LINE の印が無い＝分からない通話（録音アプリへ戻す）");
        eq(LineRec.kind(0, V, false, false, false, 9000), "none", "通話の種類: 通話の様子でない VoIP の形（声のアシスタント等）は数えない（監査2巡目）");
        eq(LineRec.kind(2, V, false, false, true, 9000), "none", "通話の種類: 鳴っている間の VoIP の形は分からない通話と見ない（監査2巡目）");
        eq(LineRec.kind(2, N, false, false, false, 1000), "other", "通話の種類: 音の形が読めない SIM は 3 秒までは分からない");
        eq(LineRec.kind(2, N, false, false, false, LineRec.SIM_LATE_MS), "sim", "通話の種類: 音の形が読めない機種の SIM は 3 秒続いたら SIM");
        eq(LineRec.kind(1, 1, false, false, true, 0), "none", "通話の種類: 鳴っているだけは通話でない");
        eq(LineRec.kind(0, N, false, false, false, 0), "none", "通話の種類: 何も無い");
        // 名前・番号を今の通話に使ってよいか（監査1巡目＝前の通話の相手を付けない）
        ok(LineRec.useInfo("in", 1000, 500, 3000), "名前: 前の待ち受けの後に鳴った時の名前＝使う");
        ok(!LineRec.useInfo("in", 400, 500, 3000), "名前: 前の待ち受けより前の名前＝使わない（前の通話の相手）");
        ok(!LineRec.useInfo("in", -1, -1, 3000), "名前: 届いていない＝使わない");
        ok(!LineRec.useInfo("in", 1000, -1, 1000 + LineRec.RING_TO_ANSWER_MS + 1), "名前: 2 分より前の鳴りの名前＝使わない");
        ok(LineRec.useInfo("out", 9000, 500, 10000), "番号: かけた時に届いた番号＝使う");
        ok(LineRec.useInfo("out", 12000, 500, 10000), "番号: 録り始めより後に届いた番号（アプリが寝ていた・10 秒の内）＝閉じる時に使う");
        ok(!LineRec.useInfo("in", 40000, 500, 10000), "名前: 話している最中の割り込みの着信（キャッチホン）の名前＝前の録音に付けない（監査2巡目）");
        ok(!LineRec.useInfo("out", 10000 + LineRec.INFO_LATE_MS + 1, 500, 10000), "番号: 始まりから 10 秒より後に届いた番号＝使わない");
        ok(LineRec.useInfo("in", 12000, 500, 10000), "名前: 鳴りの知らせが出た直後に少し遅れて届いた名前（10 秒の内）＝使う");
        ok(!LineRec.useInfo("out", 2000, 500, 10000), "番号: 通話の始まりより 5 秒以上前の番号＝前の通話の物として使わない");
        ok(!LineRec.useInfo("out", 9000, 9500, 10000), "番号: 届いた後に待ち受けに戻っていた＝使わない");
        // ⚙ の「前の着信」（DoneReceiver が回線の電話: <出来> を書く）
        String d = Words.diag("uid 2000 sdk 36\nrecorder disabled\nlock yes\nrecall on off\ncamguard off uid=allow pkg=-\n", "", "1764126000000 ln: silent");
        ok(d.contains("前の通話（") && d.contains("回線の電話で話した・つむぎの録音が無音（大きさ 0）（要確認）"), "前の通話: 無音を赤の言葉で出す\n" + d);
        ok(d.contains("通話録音アプリ: 休ませている（録音はつむぎ）") && !d.contains("休ませた印が残っている"),
                "点検: 入の間は録音アプリを休ませているのが当たり前（印も）\n" + d);
        ok(d.contains("回線の電話で話した通話: つむぎが録る") && d.contains("LINE のカメラの守り: 休み"), "点検: 回線の電話で話した通話・カメラの守りの行\n" + d);
        String d2 = Words.diag("recorder none\nrecall on none\ncamguard left uid=ignore pkg=allow\n", "", "1764126000000 ln: ok");
        ok(Words.diag("camguard off uid=ignore pkg=allow\n", "", "").contains("LINE のカメラは止まっている"), "点検: 控えの無い戻し残し（uid の段が ignore）を出す");
        ok(d2.contains("通話録音アプリ: 入っていない（録音はつむぎだけ）") && d2.contains("戻し残しあり") && d2.contains("回線の電話で話した・つむぎが録った")
                && !d2.contains("要確認"), "点検: 録音アプリを消した端末でも止まらない・戻し残し\n" + d2);
        String d3 = Words.diag("recorder live\nlock no\nrecall on wait\n", "", "");
        ok(d3.contains("通話録音アプリ: 動いている") && d3.contains("通話が終わったらつむぎに替わる"), "点検: 係が起きた時に通話中だった＝今は録音アプリ\n" + d3);
        String d4 = Words.diag("recorder live\nrecall off -\n", "", "");
        ok(d4.contains("録音アプリに任せる（⚙ で切ってある）"), "点検: 切の時は 0.5.7 と同じ\n" + d4);
        ok(Words.diag("recorder disabled\nlock yes\nrecall on ng\n", "", "").contains("休ませた印が残っている"), "点検: 外せていない時は今まで通り印を見せる");
        ok(Words.diag("recorder disabled\nlock yes\nrecall on ng\n", "", "").contains("録音アプリを休ませられない"), "点検: 外せない（ng）を出す");
        ok(Words.diag("recorder live\nlock yes\nrecall on off\n", "", "").contains("二重に録る恐れ"),
                "点検: 外しているはずなのに録音アプリが動いている＝二重に録る恐れを出す（監査1巡目）");
        // 繋がらずに回線の電話で出た着信の行（Session の phone）は、一本化の間は「録音は通話録音アプリ」と書かない（監査1巡目）
        ok(Words.callSub("phone", "", 30, "", "none", false, -1, true).contains("録音は「回線の電話で話した」の行")
                && Words.callSub("phone", "", 30, "", "none", false, -1, false).contains("録音は通話録音アプリ"), "最近の通話: 一本化の間の言葉");
        // 最近の通話の添え
        eq(Words.f7Sub("", "out", 75, "ok", ""), "電話・回線の電話からかけた・1分15秒・つむぎが録った", "最近の通話: 回線の電話からかけた電話");
        eq(Words.f7Sub("line", "in", 0, "far0", ""), "LINE・回線の電話で出た・つむぎの録音で相手の声が無音", "最近の通話: 回線の電話で出た LINE の片側の無音");
        eq(Words.f7Sub("", "", 0, "app", "mid"), "電話・回線の電話で話した・録音は通話録音アプリ（つむぎの係が起きた時にはもう通話中だった）", "最近の通話: 録音アプリに任せた訳");
    }

    // ---- 0.5.8: LINE のカメラの守り（core/CamOps）

    /** 0.5.9 ①: 回線の電話が許可した網に居るか（Where）と、外の時に繋ぐ先を絞る（keepAway）・前の着信の言葉。 */
    static void where() {
        java.util.function.Function<String[], List<String>> v4 = a -> new ArrayList<>(Arrays.asList(a));
        Where.Net home = new Where.Net(true, false, v4.apply(new String[]{"172.16.100.75"}));
        Where.Net factory = new Where.Net(true, false, v4.apply(new String[]{"172.16.10.52"}));
        Where.Net cell = new Where.Net(false, false, v4.apply(new String[]{"100.64.0.81"}));         // モバイル通信（CGNAT の 100.64/10 も LAN ではない）
        Where.Net ts = new Where.Net(true, true, v4.apply(new String[]{"100.64.0.51"}));          // Tailscale（VPN は下の網の Wi-Fi も名乗る）
        Where.Net vpnLan = new Where.Net(true, true, v4.apply(new String[]{"172.16.10.9"}));      // VPN が LAN の住所を持っていても数えない
        Where.Net cafe = new Where.Net(true, false, v4.apply(new String[]{"192.168.0.23"}));
        Where.Net dhcp = new Where.Net(true, false, new ArrayList<String>());                       // 繋がった直後でまだ住所が無い
        ok(Where.decide(Arrays.asList(home)) == Where.Place.IN && Where.decide(Arrays.asList(cell, factory, ts)) == Where.Place.IN,
                "居場所: 許可した Wi-Fi（Tailscale とモバイル通信が並んでいても）＝中");
        Where.Net tsCell = new Where.Net(false, true, v4.apply(new String[]{"100.64.0.51"}));     // モバイル通信の上の Tailscale（下の網は CELLULAR）
        ok(Where.decide(Arrays.asList(cell, tsCell)) == Where.Place.OUT && Where.decide(new ArrayList<Where.Net>()) == Where.Place.OUT,
                "居場所: Wi-Fi が無い（モバイル通信と Tailscale だけ・網なし）＝外");
        ok(Where.decide(Arrays.asList(cafe, ts)) == Where.Place.OUT, "居場所: よその Wi-Fi（192.168.0.x）＝外");
        ok(Where.decide(Arrays.asList(vpnLan, cafe)) == Where.Place.OUT, "居場所: VPN の網の住所は数えない");
        ok(Where.decide(Arrays.asList(ts, cell)) == Where.Place.UNKNOWN && Where.decide(Arrays.asList(new Where.Net(false, true, v4.apply(new String[]{"100.64.0.51"})), cell)) == Where.Place.OUT,
                "居場所: VPN の下に Wi-Fi があるのに Wi-Fi の網が見えない＝分からない（モバイル通信の上の VPN は外）");
        ok(Where.decide(null) == Where.Place.UNKNOWN && Where.decide(Arrays.asList(dhcp, cell)) == Where.Place.UNKNOWN,
                "居場所: 読めない・Wi-Fi の住所がまだ＝分からない");
        ok(!Where.away(Where.Place.UNKNOWN) && !Where.away(Where.Place.IN) && Where.away(Where.Place.OUT), "居場所: 鳴らさないのは外と決まった時だけ");
        ok(Where.decide(Arrays.asList(new Where.Net(true, false, v4.apply(new String[]{"172.16.10.0"})),
                new Where.Net(true, false, v4.apply(new String[]{"172.16.100.255"})))) == Where.Place.OUT
                && Where.homeLan("172.16.100.4") && !Where.homeLan("100.64.0.51") && !Where.homeLan("192.168.1.10") && !Where.homeLan(null),
                "居場所: 許可した LAN の住所の範囲（.0・.255・Tailscale・ほかの私用の網は外）");
        // 繋ぐ先を絞る
        String fa = "aa".repeat(32), fb = "bb".repeat(32), fc = "cc".repeat(32);
        String pa = new Pc("PC1", new String[]{"172.16.10.25"}, 18780, fa, "0123456789abcdef", "11".repeat(32), "").save();
        String pb = new Pc("Handset", new String[]{"172.16.10.5"}, 18782, fb, "0123456789abcdee", "22".repeat(32), "", true).save();
        String pc = new Pc("ZF5", new String[]{"172.16.10.5"}, 18782, fc, "0123456789abcded", "33".repeat(32), "", true).save();
        String all = pa + "\n" + pb + "\n" + pc + "\n";
        Where.Kept k = Where.keepAway(all, Arrays.asList(fb));
        ok(k.text.equals(pb + "\n") && k.dropped == 2, "外の時: 「外でも鳴らす」の先だけ残す・抜いた数");
        ok(Pc.loadAll(k.text).size() == 1 && Pc.loadAll(k.text).get(0).fp.equals(fb), "外の時: 残した字を係がそのまま読める");
        Where.Kept none = Where.keepAway(all, new ArrayList<String>());
        ok(none.text.isEmpty() && none.dropped == 3, "外の時: 既定（どれも選んでいない）は全部抜く");
        Where.Kept junk = Where.keepAway("壊れた行\n" + pa + "\n\n", null);
        ok(junk.text.isEmpty() && junk.dropped == 1, "外の時: 読めない行は数えずに捨てる・null の並びは空と同じ");
        ok(Where.keepAway(null, Arrays.asList(fa)).text.isEmpty(), "外の時: 繋ぐ先が無い");
        // ⚙ の前の着信
        String d1 = Words.diag("intercept true\n", "", "1795500000000 away");
        ok(d1.contains("回線の電話が外なので鳴らさなかった"), "前の着信: 外で全部抜いた（" + d1.replace('\n', '／') + "）");
        String d2 = Words.diag("intercept true\n", "", "1795500000000 started away=2");
        ok(d2.contains("繋ぎにいった（回線の電話が外なので 2 台は鳴らさなかった）") && !d2.contains("away="), "前の着信: 外で一部だけ抜いた（" + d2.replace('\n', '／') + "）");
        String d3 = Words.diag("intercept true\n", "", "1795500000000 LINE: away");
        ok(d3.contains("LINE・回線の電話が外なので鳴らさなかった"), "前の着信: LINE も外で全部抜いた");
        String d4 = Words.diag("intercept true\n", "", "1795500000000 LINE: started away=1");
        ok(d4.contains("LINE・繋ぎにいった（回線の電話が外なので 1 台は鳴らさなかった）"), "前の着信: LINE で一部だけ抜いた（" + d4.replace('\n', '／') + "）");
    }

    static void camOps() {
        // Android 16 はパッケージの段を CAMERA で受け付けない（2026-11-26 baton36）＝守りは uid の段で
        CamOps.Read a = CamOps.parse("Uid mode: CAMERA: foreground\nCAMERA: allow; time=+2h1m ago; duration=+3s\n");
        eq(a.toString(), "uid=foreground pkg=allow", "カメラ: uid の段とパッケージの段を読む");
        ok(a.open() && !a.guarded() && CamOps.shouldGuard(true, a), "カメラ: 使ってよい値・許しあり＝守りをかける");
        eq(CamOps.restoreMode(a), "foreground", "カメラ: 戻す値＝前の uid の段（使っている間だけ＝foreground）");
        CamOps.Read b = CamOps.parse("Uid mode: CAMERA: allow\n");
        eq(b.toString(), "uid=allow pkg=-", "カメラ: パッケージの段が無い");
        eq(CamOps.restoreMode(b), "allow", "カメラ: uid の段が allow なら allow へ戻す");
        eq(CamOps.restoreMode(CamOps.parse("CAMERA: allow\n")), "default", "カメラ: uid の段が無ければ default へ戻す（uid の段を消す）");
        ok(CamOps.restored("allow", b) && CamOps.restored("default", CamOps.parse("CAMERA: allow\n")), "カメラ: 戻した＝同じ値・default は書いていない形も");
        CamOps.Read c = CamOps.parse("Uid mode: CAMERA: ignore\n");
        ok(!CamOps.shouldGuard(true, c) && !CamOps.shouldGuard(false, b), "カメラ: 元から許していない（uid が ignore・許しが無い）端末では何もしない");
        ok(!CamOps.shouldGuard(true, CamOps.parse("Uid mode: CAMERA: allow\nCAMERA: ignore\n")), "カメラ: パッケージの段で止めてある端末でも何もしない");
        CamOps.Read g = CamOps.parse("Uid mode: CAMERA: ignore\nCAMERA: allow\n  null=[\n    Reject: [fg-s]2026-11-26 12:00:00.000 (-1s)\n  ]\n");
        ok(g.guarded() && !g.open() && !CamOps.shouldGuard(true, g), "カメラ: 守り（uid の段が ignore）の最中は open でない・かけ直さない");
        ok(!CamOps.restored("foreground", g) && !CamOps.restored("default", g), "カメラ: ignore のままは戻っていない");
        CamOps.Read f = CamOps.parse("Uid mode: CAMERA: foreground\nCAMERA: allow\n");
        ok(CamOps.restored("foreground", f) && !CamOps.restored("allow", f), "カメラ: 戻った値を比べる");
        eq(CamOps.parse("No operations.\n").toString(), "uid=- pkg=-", "カメラ: 何も書いていない");
        ok(CamOps.parse(null).open(), "カメラ: 読めない字は使える扱い（許しの有無で決める）");
        // 控え（shell だけの置き場の1行）
        ok(CamOps.readNote("jp.naver.line.android allow") != null && CamOps.readNote("jp.naver.line.android foreground\n") != null,
                "カメラの控え: 正しい形を読む");
        for (String bad : new String[]{"", "jp.naver.line.android", "jp.naver.line.android ignore", "jp.naver.line.android allow x",
                "../x allow", "jp.naver.line.android mode=4", "jp.naver.line.android ALLOW"}) {
            ok(CamOps.readNote(bad) == null, "カメラの控え: 断る「" + bad + "」");
        }
    }

    // ---- 0.6.4: shell の係が2つ生きた時、新しい係が古い係だけを止める（core/ShellTwin）
    static void shellTwin() {
        String name = "io.github.kobaaiapps.tsumugi:shell";
        String stat = "7469 (app_process) S 1 7469 0 0 -1 4194560 100 0 0 0 1 1 0 0 20 0 30 0 %d 1000 500 0 0";   // 22 番目＝起動の時刻
        String st2000 = "Name:\tapp_process\nUid:\t2000\t2000\t2000\t2000\n";
        eq(ShellTwin.firstArg(name + "\0--x\0"), name, "古い係: cmdline の先頭は最初の NUL まで");
        ok(ShellTwin.sameName(name, name + "\0") && ShellTwin.sameName(name + "\0a", name), "古い係: 先頭が同じなら同じ名前");
        ok(!ShellTwin.sameName(name, "io.github.kobaaiapps.tsumugi") && !ShellTwin.sameName(name, "") && !ShellTwin.sameName("", "")
                && !ShellTwin.sameName(name, null) && !ShellTwin.sameName(name, name + "2"), "古い係: 違う名前・空・null は同じと見ない");
        ok(ShellTwin.startOf(String.format(stat, 123456L)) == 123456L, "古い係: stat の22番目（起動の時刻）を読む");
        ok(ShellTwin.startOf("7 (a b) c) S 1 7 0 0 -1 4194560 100 0 0 0 1 1 0 0 20 0 30 0 99 1 2") == 99L,
                "古い係: コマンド名に括弧や空白があっても最後の「)」の後から数える");
        ok(ShellTwin.startOf(null) == -1 && ShellTwin.startOf("") == -1 && ShellTwin.startOf("1 (x) S 1 2") == -1
                && ShellTwin.startOf(String.format(stat, 0L).replace(" 0 1000 500", " x 1000 500")) == -1, "古い係: 読めない・欄が足りない・数字でない stat は -1");
        List<ShellTwin.Cand> all = new ArrayList<>();
        all.add(new ShellTwin.Cand(7469, name + "\0", String.format(stat, 5000L), st2000));    // 古い同名・同 uid ＝止める
        all.add(new ShellTwin.Cand(9000, name + "\0", String.format(stat, 9000L), st2000));    // 自分より新しい ＝止めない
        all.add(new ShellTwin.Cand(8000, name + "\0", String.format(stat, 7000L), st2000));    // 自分と同じ時刻 ＝止めない
        all.add(new ShellTwin.Cand(17388, name + "\0", String.format(stat, 7000L), st2000));   // 自分（pid）＝止めない
        all.add(new ShellTwin.Cand(1200, "io.github.kobaaiapps.tsumugi\0", String.format(stat, 100L), st2000));   // 別の名前（アプリ本体）
        all.add(new ShellTwin.Cand(1300, name + "\0", String.format(stat, 100L), "Uid:\t10123\t10123\t10123\t10123\n"));   // 別の uid
        all.add(new ShellTwin.Cand(1400, name + "\0", String.format(stat, 100L), null));      // uid が読めない
        all.add(new ShellTwin.Cand(1500, name + "\0", null, st2000));                         // 時刻が読めない
        all.add(new ShellTwin.Cand(1600, "", String.format(stat, 100L), st2000));             // 消えかけ（cmdline が空）
        all.add(null);
        all.add(new ShellTwin.Cand(1, name + "\0", String.format(stat, 1L), st2000));         // pid 1 は選ばない
        all.add(new ShellTwin.Cand(3000, name + "\0", String.format(stat, 6999L), st2000));   // もう1つ古い同名 ＝止める
        eq(ShellTwin.olderTwins(17388, name + "\0", 7000L, 2000, all).toString(), "[7469, 3000]",
                "古い係: 同じ名前・同じ uid・起動が自分より前の物だけ選ぶ（新しい・同時刻・自分・別名・別 uid・読めない物・pid 1 は選ばない）");
        // 2つが同時に起きても殺し合わない（古い方だけが相手を選ばれる）
        List<ShellTwin.Cand> two = new ArrayList<>();
        two.add(new ShellTwin.Cand(7469, name + "\0", String.format(stat, 5000L), st2000));
        two.add(new ShellTwin.Cand(17388, name + "\0", String.format(stat, 7000L), st2000));
        eq(ShellTwin.olderTwins(17388, name + "\0", 7000L, 2000, two).toString(), "[7469]", "古い係: 新しい方は古い方を止める");
        eq(ShellTwin.olderTwins(7469, name + "\0", 5000L, 2000, two).toString(), "[]", "古い係: 古い方は新しい方を止めない（殺し合わない）");
        ok(ShellTwin.olderTwins(17388, name + "\0", -1, 2000, all).isEmpty() && ShellTwin.olderTwins(17388, name + "\0", 7000L, 2000, null).isEmpty()
                && ShellTwin.olderTwins(17388, name + "\0", 7000L, 2000, new ArrayList<ShellTwin.Cand>()).isEmpty(),
                "古い係: 自分の時刻が読めない・候補が無い時は何も選ばない");
    }

    static void session() {
        final int I = Session.IDLE, R = Session.RING, O = Session.OFFHOOK;
        // PC で出て話して、相手が切る
        Rec f = new Rec();
        Session s = new Session(f, "c1", "山田", 2, 0);
        s.callState(R, 100);
        s.pcUp(0);
        eq(f.take(), "guard send0:ring", "進み: 最初の PC が繋がったら係を外して鳴らす");
        s.pcUp(1);
        eq(f.take(), "send1:ring", "進み: 2台目は鳴らすだけ（係は1回）");
        s.pcMsg(1, "answer", 2000);
        eq(f.take(), "send0:taken/pc close0 answer", "進み: PC が出たら、ほかの PC は鳴り止み、応答する");
        ok(s.state() == Session.St.ANSWERING && s.winner() == 1, "進み: 応答待ち");
        s.pcMsg(0, "answer", 2100);
        eq(f.take(), "", "進み: 鳴り止んだ PC の「出る」は効かない");
        s.callState(O, 2500);
        eq(f.take(), "audio1 send1:active", "進み: 通話が始まったら音を始めて PC へ知らせる");
        s.callState(O, 3000);
        eq(f.take(), "", "進み: 同じ様子が続いても何もしない");
        s.callState(I, 60000);
        eq(f.take(), "send1:ended/end stop close1 done:end/1", "進み: 相手が切ったら 音を閉じ・係を戻し・終わり");
        s.pcMsg(1, "hangup", 61000);
        s.callState(R, 62000);
        eq(f.take(), "", "進み: 終わった後は何も起きない");

        // PC が切る
        f = new Rec();
        s = new Session(f, "c2", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 500);
        s.callState(O, 900);
        f.take();
        s.pcMsg(0, "hangup", 5000);
        eq(f.take(), "hangup", "進み: PC の「切る」で通話を切る");
        s.callState(I, 5300);
        eq(f.take(), "send0:ended/end stop close0 done:end/0", "進み: 切れたら後始末");

        // PC が断る
        f = new Rec();
        s = new Session(f, "c3", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        f.take();
        s.pcMsg(0, "reject", 800);
        s.pcMsg(0, "reject", 900);
        s.pcMsg(0, "answer", 950);
        eq(f.take(), "hangup", "進み: 鳴っている時の「切る」は着信を断る（1回だけ・その後の「出る」は効かない）");
        s.callState(I, 1500);
        eq(f.take(), "send0:ended/rejected stop close0 done:rejected/-1", "進み: 断った後も係を戻す");

        // 電話機で出た（PC が繋がっていた）→ 電話つなぎが録る
        f = new Rec();
        s = new Session(f, "c4", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        f.take();
        s.callState(O, 3000);
        eq(f.take(), "send0:taken/phone close0 audio-1", "進み: 電話機で出たら PC は鳴り止み、録音だけ始める");
        s.pcMsg(0, "answer", 3100);
        eq(f.take(), "", "進み: 鳴り止んだ後の「出る」は効かない");
        s.callState(I, 9000);
        eq(f.take(), "stop done:phone/-1", "進み: 電話機の通話が終わったら録音を閉じて係を戻す");

        // PC が1台も繋がらない → 何も触らない
        f = new Rec();
        s = new Session(f, "c5", "着信", 2, 0);
        s.callState(R, 0);
        s.callState(O, 3000);
        eq(f.take(), "done:phone/-1", "進み: PC が繋がらない着信は係にも音にも触らない");
        s.pcUp(0);
        eq(f.take(), "send0:taken/end close0", "進み: 終わった後に繋がった PC は鳴らさない");

        // 不在
        f = new Rec();
        s = new Session(f, "c6", "着信", 1, 0);
        s.callState(I, 500);
        eq(f.take(), "", "進み: 鳴り始めの知らせの直後の「何もない」は終わりと見ない");
        s.pcUp(0);
        s.callState(R, 800);
        f.take();
        s.callState(I, 20000);
        eq(f.take(), "send0:ended/missed stop close0 done:missed/-1", "進み: 出ないまま切れたら不在・係を戻す");
        f = new Rec();
        s = new Session(f, "c6b", "着信", 1, 0);
        s.callState(I, Session.RING_GRACE_MS + 1);
        eq(f.take(), "done:missed/-1", "進み: 鳴った様子が来ないまま待ちを過ぎたら終わり");

        // 出た PC との線が切れる
        f = new Rec();
        s = new Session(f, "c7", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 500);
        s.callState(O, 900);
        f.take();
        s.pcDown(0);
        eq(f.take(), "pclost", "進み: 話している PC が切れたら、通話は切らずに録音だけ続ける");
        ok(s.state() == Session.St.SOLO, "進み: 録音だけの状態");
        s.pcDown(0);
        eq(f.take(), "", "進み: 同じ PC の切れは1回だけ数える");
        s.callState(I, 30000);
        eq(f.take(), "stop done:end/0", "進み: その後で通話が終われば後始末");

        // 応答の途中で PC が切れる
        f = new Rec();
        s = new Session(f, "c8", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 500);
        f.take();
        s.pcDown(0);
        s.callState(O, 900);
        eq(f.take(), "audio-1", "進み: 応答の途中で PC が切れたら、始まった通話は録音だけ");

        // 応答できなかった
        f = new Rec();
        s = new Session(f, "c9", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 1000);
        f.take();
        s.callState(R, 1000 + Session.ANSWER_WAIT_MS + 1);
        eq(f.take(), "", "進み: 応答を出す順番を待っている間は、応答の待ちを数えない（前の通話の後始末で遅れても時間切れにしない）");
        ok(s.answerSent(15000), "進み: 順番が来たら応答してよい");
        s.callState(R, 15000 + Session.ANSWER_WAIT_MS - 1);
        eq(f.take(), "", "進み: 応答を出してからの待ちの内は待つ");
        s.callState(R, 15000 + Session.ANSWER_WAIT_MS + 1);
        eq(f.take(), "send0:ended/answer-failed stop close0 done:answer-failed/0", "進み: 応答できないまま待ちを過ぎたら PC へ知らせて係を戻す");
        ok(!s.answerSent(40000), "進み: 終わった後に順番が来た応答はしない");

        // 応答を出す順番が来ないまま長く待った
        f = new Rec();
        s = new Session(f, "c9b", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 1000);
        f.take();
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS - 1);
        eq(f.take(), "", "進み: 順番待ちの上限の内は待つ");
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS + 1);
        eq(f.take(), "send0:ended/answer-failed stop close0 done:answer-failed/0", "進み: 順番が来ないまま上限を過ぎたら諦める");

        // 鳴っている時（まだ PC が出ていない）は応答の順番を受け付けない
        f = new Rec();
        s = new Session(f, "c9c", "着信", 1, 0);
        ok(!s.answerSent(100), "進み: PC が出る前の応答はしない");

        // 応答の直後に相手が切った
        f = new Rec();
        s = new Session(f, "c10", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        s.pcMsg(0, "answer", 1000);
        f.take();
        s.callState(I, 1200);
        eq(f.take(), "", "進み: 応答の直後の「何もない」は少し待つ");
        s.callState(I, 2600);
        eq(f.take(), "send0:ended/gone stop close0 done:gone/0", "進み: 出る前に相手が切っていたら終わり");

        // どの PC にも繋がらなかった → 係にも音にも触らずに手を引く
        f = new Rec();
        s = new Session(f, "c12", "着信", 1, 0);
        s.callState(R, 0);
        ok(!s.guarded(), "進み: PC が繋がるまでは係に触らない");
        s.abort("nopc");
        eq(f.take(), "done:nopc/-1", "進み: どの PC にも繋がらなければ何も触らずに終わる");

        // 打ち切り
        f = new Rec();
        s = new Session(f, "c11", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        f.take();
        s.abort("stop");
        eq(f.take(), "send0:ended/stop stop close0 done:stop/-1", "進み: 外からの打ち切りでも係を戻す");
    }

    // ---- 画面の言葉

    static void words() {
        ok(Words.setupStep(false, false, false) == Words.NO_SHIZUKU && Words.setupStep(true, false, true) == Words.NO_GRANT
                && Words.setupStep(true, true, false) == Words.NO_PHONE && Words.setupStep(true, true, true) == Words.READY, "言葉: 初めの用意の段");
        ok(Words.stateLine(Words.READY, 0).contains("繋ぐ先を足す") && Words.stateLine(Words.READY, 2).contains("2 台で鳴ります"), "言葉: 用意ができた時の1行");
        ok(!Words.stateLine(Words.READY, 0).contains("PC") && !Words.stateLine(Words.READY, 2).contains("PC") && !Words.stateLine(Words.NO_SHIZUKU, 0).contains("PC"),
                "言葉: 用意の1行に「PC」を出さない（受け手は PC と電話の両方）");
        for (int st = 1; st <= 3; st++) ok(!Words.setupHelp(st).isEmpty() && !Words.setupButton(st).isEmpty(), "言葉: 用意の段 " + st + " の説明と釦");
        ok(Words.dur(42).equals("42秒") && Words.dur(192).equals("3分12秒"), "言葉: 長さ");
        ok("DESK-PC で 3分12秒・録音あり".equals(Words.callSub("end", "DESK-PC", 192, "a.ogg", "ok", true, 9000)), "言葉: PC で出た通話の添え");
        ok("42秒・録音あり".equals(Words.callSub("phone", "", 42, "a.ogg", "ok", true, -1)), "言葉: 電話機で出て電話つなぎが録った通話（大きさが分からない古い記録も）");
        ok("繋ぐ先に繋がらなかった（録音は通話録音アプリ）".equals(Words.callSub("phone", "", 0, "", "none", false, 0)), "言葉: 繋ぐ先に繋がらなかった通話");
        ok("録音は通話録音アプリ".equals(Words.callSub("nopc", "", 0, "", "none", false, 0)) && Words.callRight("nopc").contains("繋がらず")
                && !Words.callBad("nopc", "", "none", false, 0), "言葉: どの PC にも繋がらなかった着信");
        ok("繋ぐ先に繋がらなかった".equals(Words.callSub("missed", "", 0, "", "none", false, 0)) && Words.callSub("missed", "", 0, "", "ok", true, 0) == null, "言葉: 不在の添え");
        ok(Words.callSub("end", "PC", 10, "", "ng", true, 0).contains("録音できなかった") && Words.callSub("end", "PC", 10, "", "ng", true, 0).contains("戻っていない"), "言葉: 録れなかった・戻っていない");
        ok(Words.callSub("end", "PC", 10, "", "skip", true, 0).contains("録音は通話録音アプリ") && !Words.callBad("end", "", "skip", true, 0)
                && Words.callSub("missed", "", 0, "", "skip", true, 0) == null, "言葉: 録音アプリを休ませられなかった通話は、赤くせず「録音は通話録音アプリ」");
        // 0.6.5: 録音しない設定（公開版の既定）の通話は、赤くせず「録音しない設定」と出す（つむぎは録らない・録音アプリにも触っていない）
        ok(Words.callSub("end", "PC", 10, "", Words.NOREC, true, 0).contains("録音しない設定") && !Words.callBad("end", "", Words.NOREC, true, 0)
                && Words.callSub("missed", "", 0, "", Words.NOREC, true, 0) == null
                && Words.recSkipped(Words.NOREC) && Words.recSkipped("skip") && !Words.recSkipped("ok") && !Words.recSkipped("none"),
                "言葉: 録音しない設定の通話は赤くせず「録音しない設定」");
        ok(Words.callSub("end", "PC", 10, "a.ogg", "ok", true, 0).contains("録音が無音") && Words.callBad("end", "a.ogg", "ok", true, 0)
                && !Words.callBad("end", "a.ogg", "ok", true, -1), "言葉: 録音が無音なら赤い字（大きさが分からない時は赤くしない）");
        ok(Words.callBad("end", "", "ok", true, 0) && Words.callBad("end", "a.ogg", "ng", true, 500) && Words.callBad("answer-failed", "", "ok", true, 0)
                && !Words.callBad("end", "a.ogg", "ok", true, 500) && !Words.callBad("phone", "", "none", false, 0) && !Words.callBad("missed", "", "ok", true, 0), "言葉: 赤い字にする通話");
        for (String w : new String[]{"end", "phone", "missed", "rejected", "gone", "answer-failed", "stop"}) ok(!Words.callRight(w).isEmpty(), "言葉: 終わり方 " + w);
        ok(Words.callRight("end").equals("ほかの端末で出た") && Words.callRight("rejected").equals("ほかの端末で断った") && Words.callRight("nopc").equals("繋ぐ先に繋がらず"),
                "言葉: 最近の通話の右の字は PC と電話の両方に合う言葉");
        ok(Words.pairRefused("code").contains("期限") && Words.pairRefused("code").contains("QR を出し直して") && !Words.pairRefused("x").isEmpty(), "言葉: 連携を断られた訳");
        ok(Words.pairRefused("off").contains("鳴らさない") && Words.pairRefused("version").startsWith("繋ぐ先") && Words.pairRefused("busy").startsWith("繋ぐ先")
                && Words.pairRefused("x").equals("繋ぐ先に断られました"), "言葉: 断りの訳 off・version・busy・ほか");
        boolean noPc = true;
        for (String w : new String[]{"code", "version", "busy", "off", "token", "x"}) if (Words.pairRefused(w).contains("PC")) noPc = false;
        for (String w : new String[]{"end", "phone", "missed", "rejected", "gone", "answer-failed", "nopc", "stop"}) if (Words.callRight(w).contains("PC")) noPc = false;
        ok(noPc, "言葉: 断りの訳・終わり方に「PC」を出さない");
        String d = Words.diag("uid 2000 sdk 36\nintercept true\nCALL_AUDIO_INTERCEPTION ok\nANSWER_PHONE_CALLS ok\ncallstate 0\nrecorder live\nlock no\n",
                "READ_PHONE_STATE ok\nREAD_CALL_LOG ng\nREAD_CONTACTS ok\nCAMERA ok\nAUTOSTART ok\nBATTERY ok\n", "1795263300000 started");
        ok(d.contains("出し入れ: できる") && d.contains("通話録音アプリ: 動いている") && d.contains("そろっている") && d.contains("付けられなかった物: 通話履歴")
                && d.contains("繋ぎにいった") && !d.contains("uid"), "言葉: 点検（そろっている時）");
        String d2 = Words.diag("intercept false\nCAPTURE_AUDIO_OUTPUT ng\ncallstate 0 (dumpsys)\nrecorder not-live\nlock yes\n", "", "");
        ok(d2.contains("できない") && d2.contains("無い権限: CAPTURE_AUDIO_OUTPUT") && d2.contains("予備の道") && d2.contains("つながっていない") && d2.contains("印が残っている"), "言葉: 点検（欠けている時）");
        ok(Words.diag("", "", "").contains("点検する"), "言葉: 点検の前");
        // 受け手の履歴（core/History・PC の hist_kind と同じ決まり）
        eq(History.kind("ended", "end", true, false), History.ME, "履歴: 話して終わった＝この端末で出た");
        eq(History.kind("lost", "", true, false), History.ME, "履歴: 話している間に切れても出た");
        eq(History.kind("taken", "pc", false, false), History.OTHER, "履歴: ほかの端末で出た");
        eq(History.kind("taken", "phone", false, false), History.PHONE, "履歴: 回線の電話で出た");
        eq(History.kind("taken", "end", false, false), History.MISSED, "履歴: 鳴っている間に相手が切った");
        eq(History.kind("ended", "rejected", false, true), History.REJECTED, "履歴: この端末で断った");
        eq(History.kind("ended", "rejected", false, false), History.REJ_OTHER, "履歴: ほかの端末が断った着信を自分が断ったと書かない");
        eq(History.kind("ended", "missed", false, false), History.MISSED, "履歴: 出られなかった");
        eq(History.kind("timeout", "ringing", false, false), History.MISSED, "履歴: 締め切り");
        eq(History.kind("ended", "f7video", false, false), History.PHONE, "履歴: 出た直後にビデオ通話と分かって 回線の電話へ戻した（話していない）＝回線の電話で出た");
        eq(History.kind("ended", "f7video", true, false), History.ME, "履歴: 話してから 回線の電話へ戻した（f7video）はこの端末で出た");
        eq(History.kind("ended", "f7ring", false, false), History.PHONE, "履歴: 0.5.18 ［応答］を押す前にビデオ通話と分かって出なかった（話していない）＝回線の電話で出る（PHONE）");
        eq(History.kind("ended", "f7ring", true, false), History.ME, "履歴: 0.5.18 f7ring でも話していればこの端末で出た");
        java.util.List<String> hl = new java.util.ArrayList<>();
        long hnow = 1_800_000_000_000L;
        hl = History.add(hl, History.entry(hnow - History.KEEP_MS - 1, "古い", "回線の電話", History.MISSED, 0), hnow);
        hl.add("読めない行");
        for (int i = 0; i < History.MAX + 5; i++) hl = History.add(hl, History.entry(hnow, "山田さん", "回線の電話", History.ME, 75), hnow);
        ok(hl.size() == History.MAX, "履歴: 多すぎる物を落とす");
        boolean oldGone = true;
        for (String s : hl) if (s.contains("古い") || s.contains("読めない")) oldGone = false;
        ok(oldGone, "履歴: 30 日より古い物と読めない行を落とす");
        java.util.Map<String, Object> hm = History.read(hl.get(0));
        ok(hm != null && Json.str(hm, "who").equals("山田さん") && Json.num(hm, "s", 0) == 75 && !hm.containsKey("num"), "履歴: 1行の中身（番号は持たない）");
        ok(History.read("{") == null && History.read("{\"at\":1}") == null, "履歴: 読めない行は null");
        eq(Words.historyRight(History.ME, 75), "この端末で出た・1分15秒・録音あり", "言葉: 履歴（この端末で出た）");
        eq(Words.historyRight(History.OTHER, 0), "ほかの端末で出た・録音あり", "言葉: 履歴（ほかで出た）");
        eq(Words.historyRight(History.PHONE, 0), "回線の電話で出た・録音あり", "言葉: 履歴（回線の電話で出た）");
        eq(Words.historyRight(History.MISSED, 0), "出られなかった", "言葉: 履歴（出られなかった・録音なし）");
        eq(Words.historyRight(History.REJECTED, 0), "この端末で断った", "言葉: 履歴（断った）");
        eq(Words.historyRight(History.REJ_OTHER, 0), "ほかの端末で断った", "言葉: 履歴（ほかが断った）");
        eq(Words.historyRight(History.OUT, 0), "折り返した（つながらず）", "言葉: 履歴（折り返し・つながらず）");
        eq(Words.historyRight(History.OUT, 30), "折り返した・30秒・録音あり", "言葉: 履歴（折り返し）");
        // 自動起動（Xiaomi の appops 10008・2026-11-22 回線の電話で版を上げた後に切れていた）
        eq(AutoStart.parse(0, "MIUIOP(10008): ignore; rejectTime=+5m12s ago\n"), AutoStart.OFF, "自動起動: ignore は切れている");
        eq(AutoStart.parse(0, "MIUIOP(10008): allow; time=+1d2h ago\n"), AutoStart.ALLOW, "自動起動: allow");
        eq(AutoStart.parse(0, "MIUIOP(10008): allow\n"), AutoStart.ALLOW, "自動起動: allow（後ろなし）");
        eq(AutoStart.parse(0, "MIUIOP(10008): deny\n"), AutoStart.OFF, "自動起動: deny は切れている");
        eq(AutoStart.parse(0, "MIUIOP(10008): default; \n"), AutoStart.NA, "自動起動: default は分からない（赤を出し続けない）");
        eq(AutoStart.parse(0, "MIUIOP(10008): foreground\n"), AutoStart.NA, "自動起動: foreground も分からない");
        eq(AutoStart.parse(2, "MIUIOP(10008): allow\n"), AutoStart.NA, "自動起動: 命令が失敗したら読めない");
        eq(AutoStart.parse(0, "No operations.\n"), AutoStart.NA, "自動起動: Xiaomi 以外（行が無い）は関係なし");
        eq(AutoStart.parse(255, "Error: Unknown operation string: 10008\n"), AutoStart.NA, "自動起動: 知らない番号の機種は関係なし");
        eq(AutoStart.parse(0, "CAMERA: allow\nMIUIOP(100080): ignore\n"), AutoStart.NA, "自動起動: よく似た別の番号を読まない");
        eq(AutoStart.parse(0, null), AutoStart.NA, "自動起動: 出力なし");
        eq(AutoStart.fromDiag("lock no\nautostart off\n"), AutoStart.OFF, "自動起動: 点検の答えから（切）");
        eq(AutoStart.fromDiag("lock no\nautostart allow\n"), AutoStart.ALLOW, "自動起動: 点検の答えから（入）");
        eq(AutoStart.fromDiag("lock no\n"), AutoStart.NA, "自動起動: 古い係の答え（行なし）");
        eq(AutoStart.fromDiag("autostart weird\n"), AutoStart.NA, "自動起動: 知らない値");
        eq(AutoStart.fromDiag(""), AutoStart.NA, "自動起動: 点検前");
        String da = Words.diag("intercept true\nautostart off\n", "", "");
        ok(da.contains("自動起動: 切れている"), "言葉: 点検に自動起動の切れ");
        ok(Words.diag("intercept true\nautostart allow\n", "", "").contains("自動起動: 入"), "言葉: 点検に自動起動の入");
        ok(!Words.diag("intercept true\nautostart na\n", "", "").contains("自動起動"), "言葉: Xiaomi 以外は自動起動を出さない");
        ok(!Words.diag("intercept true\nautostart off\n", "", "").contains("無い権限"), "言葉: 自動起動の off を権限の欠けに数えない");
        ok(Words.diag("intercept true\n", "AUTOSTART ng\n", "").contains("付けられなかった物: 自動起動"), "言葉: 下ごしらえで入らなかった自動起動");
        ok(!Words.diag("intercept true\n", "AUTOSTART na\n", "").contains("付けられなかった"), "言葉: 読めない機種の自動起動は失敗にしない");
        ok(Words.autostartOff().contains("自動起動が切れています") && Words.autostartOff().contains("入に"), "言葉: 自動起動の赤い1行");
        eq(Words.autostartNoteTitle("Tsumugi") + "。" + Words.autostartNoteText(),"Tsumugi を新しくした時に自動起動が切れました。押して入にしてください", "言葉: 版を上げた後の知らせ");
    }

    // ---- TLS の線（にせの PC を Java で立てる）

    static String fpOf(KeyStore ks) throws Exception {
        return Link.hex(MessageDigest.getInstance("SHA-256").digest(ks.getCertificate(ks.aliases().nextElement()).getEncoded()));
    }

    /** にせの PC: 1本受けて、名乗りに answer で答え、その後は来た枠を覚える。 */
    static final class FakePc implements AutoCloseable {
        final SSLServerSocket ss;
        final List<Map<String, Object>> got = new ArrayList<>();
        volatile Map<String, Object> answer;
        volatile int audio;

        FakePc(KeyStore ks, char[] pass) throws Exception {
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pass);
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(kmf.getKeyManagers(), null, null);
            ss = (SSLServerSocket) c.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept()) {
                        InputStream in = s.getInputStream();
                        OutputStream out = s.getOutputStream();
                        Wire.Frame f = Wire.read(in);
                        synchronized (got) { got.add(f.json()); }
                        Wire.writeJson(out, answer);
                        while (true) {
                            Wire.Frame g = Wire.read(in);
                            if (g.type == Wire.AUDIO) { audio++; Wire.write(out, Wire.AUDIO, g.body); }
                            else {
                                synchronized (got) { got.add(g.json()); }
                                if (Json.str(g.json(), "t").equals("probe")) Wire.writeJson(out, Json.obj("t", "pong"));
                            }
                        }
                    } catch (IOException e) {
                        // 線が閉じた＝次を待つ
                    }
                }
            }, "fake-pc");
            t.setDaemon(true);
            t.start();
        }

        int port() { return ss.getLocalPort(); }

        @Override public void close() throws IOException { ss.close(); }
    }

    /** 札の住所は許す網の物（172.16.10.6）のまま、実際に繋ぐ先だけを試験の裏口（TestHook）でにせの PC（127.0.0.1）へ替える。 */
    static void tls(String p12, String pass) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream f = new FileInputStream(p12)) {
            ks.load(f, pass.toCharArray());
        }
        String fp = fpOf(ks);
        String tok = FP.replace('0', 'b');
        try (FakePc pc = new FakePc(ks, pass.toCharArray())) {
            TestHook.dial("127.0.0.1");
            // 連携
            pc.answer = Json.obj("t", "paired", "dev", "0123456789abcdef", "token", tok, "pc", "TEST");
            Pc fresh = new Pc("TEST", new String[]{"172.16.10.6"}, pc.port(), fp, "", "", CODE);
            Pc paired;
            try (Link l = Link.connect(fresh, "回線の電話", 3000)) {
                paired = l.pc;
            }
            Map<String, Object> hello = pc.got.get(0);
            ok(paired.paired() && paired.token.equals(tok) && Json.str(hello, "t").equals("pair") && Json.str(hello, "code").equals(CODE) && Json.str(hello, "name").equals("回線の電話"), "線: 連携（合言葉を送り、札を受け取る）");
            // 名乗り → probe → 音の行き来
            pc.answer = Json.obj("t", "ok", "pc", "TEST");
            try (Link l = Link.connect(paired, "回線の電話", 3000)) {
                ok(!l.cb(), "線: 印の無い ok（版1の PC）は折り返しを扱えない相手");
                l.send(Json.obj("t", "probe"));
                ok(Json.str(l.read(3000).json(), "t").equals("pong"), "線: 名乗って probe に pong が返る");
                l.sendAudio(new byte[320]);
                Wire.Frame a = l.read(3000);
                ok(a.type == Wire.AUDIO && a.body.length == 320, "線: 音の枠が行って戻る");
            }
            Map<String, Object> h2 = pc.got.get(1);
            ok(Json.str(h2, "t").equals("hello") && Json.str(h2, "token").equals(tok) && Json.str(h2, "dev").equals("0123456789abcdef"), "線: 2回目からは札で名乗る");
            ok(Json.str(h2, "cap").equals("cb out back via") && !hello.containsKey("cap") && !h2.containsKey("for") && !h2.containsKey("resume"),
                    "線: hello に cap cb out back via を付ける（連携の pair には付けない・着信の hello に for・resume は付けない）");
            // 繋ぎ直し（0.5.4）: 住所は1つずつ・前の住所から。ok に back が無ければ old・no gone は gone
            Pc two = new Pc("TEST", new String[]{"172.16.10.6", "172.16.10.7"}, pc.port(), fp, "0123456789abcdef", tok, "");
            pc.answer = Json.obj("t", "ok", "pc", "TEST", "cap", "back");
            int from;
            synchronized (pc.got) { from = pc.got.size(); }
            try (Link l = Link.connect(two, "回線の電話", 3000, "c1", "172.16.10.7")) {
                Thread.sleep(300);
                int hellos = 0;
                synchronized (pc.got) {
                    for (int k = from; k < pc.got.size(); k++) if (Json.str(pc.got.get(k), "resume").equals("c1")) hellos++;
                }
                ok(l.host.equals("172.16.10.7") && hellos == 1, "繋ぎ直し: 住所は1つずつ・前に繋がっていた住所から（並行に名乗らない・" + hellos + " 回）");
            }
            pc.answer = Json.obj("t", "ok", "pc", "TEST");
            ok(throwsRefused(() -> Link.connect(two, "回線の電話", 3000, "c1", null), "old"), "繋ぎ直し: ok に cap back の無い受け手（古い版）は Refused old");
            pc.answer = Json.obj("t", "no", "why", "gone");
            ok(throwsRefused(() -> Link.connect(two, "回線の電話", 3000, "c1", null), "gone"), "繋ぎ直し: 待っていない受け手は Refused gone（次の住所は試さない）");
            pc.answer = Json.obj("t", "ok", "pc", "TEST", "cap", "x cb y");
            try (Link l = Link.connect(paired, "回線の電話", 3000)) {
                ok(l.cb(), "線: ok の cap に cb があれば折り返しを扱える相手（知らない言葉は読み飛ばす）");
            }
            // 断られる
            pc.answer = Json.obj("t", "no", "why", "token");
            boolean refused = false;
            try (Link l = Link.connect(paired, "回線の電話", 3000)) {
                refused = false;
            } catch (Link.Refused e) {
                refused = e.why.equals("token");
            }
            ok(refused, "線: 断られたら Refused（訳つき）");
            // 証明書の指紋が違う
            Pc wrong = new Pc("TEST", new String[]{"172.16.10.6"}, pc.port(), FP, "0123456789abcdef", tok, "");
            int before = pc.got.size();
            ok(throwsAny(() -> Link.connect(wrong, "回線の電話", 3000).close()) && pc.got.size() == before, "線: 覚えた指紋と違う証明書には名乗らない（札を渡さない）");
            // 変な答え
            pc.answer = Json.obj("t", "paired", "dev", "x", "token", "y");
            ok(throwsAny(() -> Link.connect(fresh, "回線の電話", 3000).close()), "線: 連携の答えの形が違えば断る");
        } finally {
            TestHook.dial(null);
        }
        // 繋がらない
        Pc dead = new Pc("TEST", new String[]{"172.16.10.6"}, 1, fp, "0123456789abcdef", tok, "");
        TestHook.dial("127.0.0.1");
        long t0 = System.currentTimeMillis();
        boolean io = throwsAny(() -> Link.connect(dead, "回線の電話", 1500).close());
        TestHook.dial(null);
        ok(io && System.currentTimeMillis() - t0 < 6000, "線: 繋がらない時は待ちの内に諦める");
    }

    /** 本物の PC の受け手（Python）へ: 連携 → 名乗り → probe。結果を1行ずつ出す（test.sh が読む）。 */
    static void againstPc(String host, int port, String fp, String code) throws Exception {
        TestHook.dial(host);
        Pc fresh = new Pc("PC",new String[]{"172.16.10.6"}, port, fp, "", "", code);
        Pc paired;
        try (Link l = Link.connect(fresh, "CoreTest", 4000)) {
            paired = l.pc;
        }
        System.out.println("paired " + paired.paired());
        try (Link l = Link.connect(paired, "CoreTest", 4000)) {
            l.send(Json.obj("t", "probe"));
            System.out.println("probe " + Json.str(l.read(4000).json(), "t"));
        }
        Pc bad = paired.withToken(paired.dev, FP);
        try (Link l = Link.connect(bad, "CoreTest", 4000)) {
            System.out.println("badtoken accepted");
        } catch (Link.Refused e) {
            System.out.println("badtoken refused " + e.why);
        }
        Pc again = new Pc("PC", new String[]{"172.16.10.6"}, port, fp, "", "", code);
        try (Link l = Link.connect(again, "CoreTest", 4000)) {
            System.out.println("reuse accepted");
        } catch (Link.Refused e) {
            System.out.println("reuse refused " + e.why);
        }
    }

    // ---- QR 版2（中継ごしの受け手）と覚える字

    static String qr2Text(String n, String r, String p, String f, String c) {
        return "KCB2|n=" + n + "|r=" + r + "|p=" + p + "|f=" + f + "|c=" + c;
    }

    static void qr2() {
        Pc p = Pc.fromQr(qr2Text("Handset", "172.16.10.5,100.64.0.67", "18782", FP, CODE));
        ok(p != null && p.relay && p.name.equals("Handset") && p.hosts.length == 2 && p.hosts[0].equals("172.16.10.5") && p.port == 18782
                && p.fp.equals(FP) && p.code.equals(CODE) && !p.paired(), "QR2: 中継ごしの受け手の字を読める（住所は中継の住所）");
        ok(!Pc.fromQr(qrText("PC", "172.16.10.6", "18778", FP, CODE)).relay, "QR2: 版1は今まで通り PC（直接）");
        ok(Pc.fromQr(qr2Text("X", "172.16.10.5,8.8.8.8", "18782", FP, CODE)) == null, "QR2: 外の住所が1つでも入っていれば断る");
        ok(Pc.fromQr(qr2Text("X", "127.0.0.1", "18782", FP, CODE)) == null && Pc.fromQr(qr2Text("X", "10.0.2.2", "18782", FP, CODE)) == null,
                "QR2: 試しの住所（127.0.0.1・10.0.2.2）も QR では断る");
        ok(Pc.fromQr("KCB2|n=X|h=172.16.10.5|p=18782|f=" + FP + "|c=" + CODE) == null
                && Pc.fromQr("KCB1|n=X|r=172.16.10.5|p=18782|f=" + FP + "|c=" + CODE) == null, "QR2: 版2の住所は r=・版1は h=（取り違えた字は断る）");
        ok(Pc.fromQr(qr2Text("X", "172.16.10.5", "80", FP, CODE)) == null && Pc.fromQr(qr2Text("X", "172.16.10.5", "18782x", FP, CODE)) == null, "QR2: 変な口は断る");
        ok(Pc.fromQr(qr2Text("X", "172.16.10.5", "18782", FP.toUpperCase(), CODE)) == null && Pc.fromQr(qr2Text("X", "172.16.10.5", "18782", FP, "abc")) == null
                && Pc.fromQr(qr2Text("名前", "172.16.10.5", "18782", FP, CODE)) == null, "QR2: 指紋・合言葉・名前の形が違えば断る");
        ok(Pc.fromQr(qr2Text("X", "172.16.10.5", "18782", FP, CODE) + "|x=1") == null && Pc.fromQr("KCB2|n=X|n=Y|p=18782|f=" + FP + "|c=" + CODE) == null,
                "QR2: 欄が多い・欠けている字は断る");
        String t = Pc.relayQr("Handset", new String[]{"172.16.10.5", "100.64.0.67"}, 18782, FP, CODE);
        ok(qr2Text("Handset", "172.16.10.5,100.64.0.67", "18782", FP, CODE).equals(t), "QR2: 受け手が出す字を作れる");
        ok(qr2Text("Handset", "172.16.10.5,100.64.0.67", "18782", FP, CODE).equals(
                Pc.relayQr("Handset", new String[]{"172.16.10.5", "100.64.0.67", "172.16.10.5"}, 18782, FP, CODE)), "QR2: 受け手が出す字は住所の重なりを除く");
        ok(Pc.relayQr("X", new String[]{"8.8.8.8"}, 18782, FP, CODE) == null && Pc.relayQr("名前", new String[]{"172.16.10.5"}, 18782, FP, CODE) == null,
                "QR2: 読めない字は作らない");
        String tok = FP.replace('0', 'c');
        Pc paired = p.withToken("0123456789abcdef", tok);
        Pc back = Pc.load(paired.save());
        ok(back != null && back.relay && back.paired() && back.port == 18782 && back.hosts.length == 2 && back.token.equals(tok) && paired.relay,
                "覚える字: 中継ごしの印と中継の住所・口を覚えて読み直せる");
        String old = "{\"n\":\"DESK-PC\",\"h\":\"172.16.100.4,100.64.0.51\",\"p\":18780,\"f\":\"" + FP + "\",\"d\":\"0123456789abcdef\",\"k\":\"" + tok + "\"}";
        Pc o = Pc.load(old);
        ok(o != null && !o.relay && o.port == 18780 && o.paired(), "覚える字: 0.1 で覚えた PC の行はそのまま読める（直接）");
        ok(o != null && o.save().equals(old) && paired.save().contains("\"r\":true"), "覚える字: PC の行の字は 0.1 と同じ・中継ごしの行だけ r が付く");
        List<Pc> mix = Pc.loadAll(old + "\n" + paired.save() + "\n");
        ok(mix.size() == 2 && !mix.get(0).relay && mix.get(1).relay, "覚える字: PC と中継ごしの受け手を混ぜて並べられる");
    }

    // ---- 受け手の自前の証明書

    static String sha256(byte[] b) throws Exception {
        return Link.hex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    static void selfCert() throws Exception {
        SelfCert c = SelfCert.make();
        X509Certificate x = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(c.der));
        ok(!throwsAny(() -> x.verify(x.getPublicKey())) && !throwsAny(x::checkValidity), "証明書: 自作の DER を読み戻せて、自分の鍵で署名が確かめられ、今は有効");
        ok(x.getVersion() == 3 && x.getSigAlgName().equals("SHA256withECDSA") && x.getSubjectX500Principal().getName().equals("CN=Tsumugi")
                && x.getIssuerX500Principal().equals(x.getSubjectX500Principal()), "証明書: 版3・ecdsa-with-SHA256・発行者＝主体 CN=Tsumugi");
        ok(x.getNotAfter().getTime() > 4102444800000L && x.getSerialNumber().signum() > 0 && x.getPublicKey().getAlgorithm().equals("EC"), "証明書: 期限は長く・通し番号は正・鍵は EC");
        ok(c.fp().equals(sha256(c.der)) && c.fp().matches("[0-9a-f]{64}"), "証明書: fp は DER の SHA-256（小文字 64 桁）");
        SelfCert back = SelfCert.load(c.keyBytes(), c.der);
        ok(back.fp().equals(c.fp()) && Arrays.equals(back.keyBytes(), c.keyBytes()), "証明書: 秘密鍵（PKCS#8）と DER から戻せる");
        final SelfCert other = SelfCert.make();
        ok(!other.fp().equals(c.fp()) && throwsAny(() -> SelfCert.load(other.keyBytes(), c.der)), "証明書: 毎回違う・組でない鍵と証明書は断る");
        ok(throwsAny(() -> SelfCert.load(c.keyBytes(), new byte[]{0x30, 0})), "証明書: 壊れた DER は断る");
        // 自作の証明書で TLS の受ける側 ⇔ 回線の Link（指紋留め）
        final SSLServerSocket ss = (SSLServerSocket) c.server().getServerSocketFactory().createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final String[] proto = {""};
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) ss.accept()) {
                s.startHandshake();
                proto[0] = s.getSession().getProtocol();
                Wire.read(s.getInputStream());
                Wire.writeJson(s.getOutputStream(), Json.obj("t", "ok", "pc", "Handset"));
                Wire.read(s.getInputStream());
            } catch (IOException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        TestHook.dial("127.0.0.1");
        try (Link l = Link.connect(new Pc("X", new String[]{"172.16.10.6"}, ss.getLocalPort(), c.fp(), "0123456789abcdef", FP, ""), "回線の電話", 3000)) {
            ok(l != null, "証明書: 回線が自作の証明書を指紋で留めて繋がる");
        } finally {
            TestHook.dial(null);
            ss.close();
        }
        t.join(3000);
        ok(proto[0].equals("TLSv1.3"), "証明書: TLS 1.3 で握手した（" + proto[0] + "）");
    }

    // ---- 受け手の小さな部品（回線の一覧・合言葉・溜まり・待ち行列・繋ぎ直しの間隔）

    static byte[] fr(int v) {
        byte[] b = new byte[320];
        Arrays.fill(b, (byte) v);
        return b;
    }

    static void recvParts() throws Exception {
        Line l = new Line("0123456789abcdef", FP, "回線の電話", true);
        Line b = Line.load(l.save());
        ok(b != null && b.dev.equals(l.dev) && b.sha.equals(FP) && b.name.equals("回線の電話") && b.ring, "回線の一覧: 覚えて読み直せる");
        ok(!Line.load(l.withRing(false).save()).ring, "回線の一覧: 鳴らさないも覚える");
        List<Line> two = new ArrayList<>();
        two.add(l);
        two.add(l);
        ok(Line.load("{\"d\":\"x\",\"s\":\"" + FP + "\"}") == null && Line.load("{\"d\":\"0123456789abcdef\",\"s\":\"x\"}") == null && Line.load("こわれた") == null
                && Line.loadAll(Line.saveAll(two) + "こわれた\n").size() == 2 && Line.loadAll(null).isEmpty(), "回線の一覧: 形の違う行は読まない");
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 40; i++) longName.append('x');
        ok(Line.cleanName("a\u0001b\n").equals("ab") && Line.cleanName("").equals("回線") && Line.cleanName(null).equals("回線")
                && Line.cleanName(longName.toString()).length() == 32, "回線の一覧: 名前の形（制御の字を除く・32 字まで）");

        PairCode pc = new PairCode();
        ok(!pc.take(CODE, 0) && !pc.take(null, 0), "合言葉: 開く前は通らない");
        String c = pc.open(1000);
        ok(c.matches("[0-9a-f]{32}") && pc.live(1000), "合言葉: 128bit・32 桁");
        ok(!pc.take(CODE, 2000) && pc.take(c, 2000) && !pc.take(c, 2001), "合言葉: 違えば通らず、合えば1回きり");
        c = pc.open(0);
        ok(!pc.take(c, PairCode.LIFE_MS) && !pc.live(PairCode.LIFE_MS), "合言葉: 5 分を過ぎたら通らない");
        c = pc.open(0);
        pc.close();
        ok(!pc.take(c, 1), "合言葉: 画面が閉じたら通らない");
        String c1 = pc.open(0), c2 = pc.open(0);
        ok(!c1.equals(c2) && !pc.take(c1, 1) && pc.take(c2, 1), "合言葉: 開き直したら前の物は使えない");

        Jitter j = new Jitter();
        byte[] s0 = j.take();
        ok(s0.length == 320 && s0[0] == (byte) 0xFF && j.shortage() == 0, "溜まり: 始まる前は 20ms の無音（足りないには数えない）");
        j.put(fr(1));
        j.put(fr(2));
        ok(j.take()[0] == (byte) 0xFF && j.shortage() == 0, "溜まり: 60ms 溜まるまでは無音");
        j.put(fr(3));
        ok(j.take()[0] == 1 && j.take()[0] == 2 && j.take()[0] == 3, "溜まり: 3 枠溜まったら順に出す");
        ok(j.take()[0] == (byte) 0xFF && j.shortage() == 1, "溜まり: 切れたら無音・足りないを数える");
        j.put(fr(4));
        ok(j.take()[0] == (byte) 0xFF, "溜まり: 切れた後はまた 60ms 溜める");
        for (int i = 5; i <= 14; i++) j.put(fr(i));
        ok(j.size() == 3 && j.dropped() == 8 && j.take()[0] == 12, "溜まり: 200ms を越えたら古い枠を捨てて 60ms まで追いつく");
        ok(j.got() == 14 && j.shortage() == 2, "溜まり: 受けた・足りなかった数を読める");
        Jitter j2 = new Jitter();
        byte[] three = new byte[960];
        for (int i = 0; i < three.length; i++) three[i] = (byte) (i / 320 + 1);
        j2.put(three);
        ok(j2.size() == 3 && j2.got() == 3 && j2.take()[0] == 1 && j2.take()[0] == 2 && j2.take()[0] == 3, "溜まり: 60ms の枠は 20ms ずつ3つに割って入れる");
        j2.put(new byte[330]);
        j2.put(new byte[0]);
        j2.put(new byte[100]);
        j2.put(null);
        ok(j2.got() == 4, "溜まり: 端数・0 バイト・短い枠は捨てる（数えるのは 320 バイトの枠だけ）");
        byte[] t320 = j2.take();
        ok(t320.length == 320, "溜まり: 出す枠はいつも 320 バイト");

        RecvLink.Gate g = new RecvLink.Gate();
        int in = 0;
        while (g.enter()) in++;
        ok(in == RecvLink.Gate.MAX && g.count() == 4, "名乗り前の数え口: 同時に 4 本まで");
        g.leave();
        ok(g.enter() && !g.enter(), "名乗り前の数え口: 1 本返せば 1 本入れる");
        for (int i = 0; i < 10; i++) g.leave();
        ok(g.count() == 0, "名乗り前の数え口: 返しすぎても 0 より下がらない");

        SendQueue q = new SendQueue(3);
        q.json(Json.obj("t", "a"));
        for (int i = 1; i <= 5; i++) q.audio(fr(i));
        q.json(Json.obj("t", "b"));
        List<String> seen = new ArrayList<>();
        byte[] f;
        while ((f = q.take(10)) != null) seen.add(f[0] == 'J' ? "J" : "A" + f[3]);
        eq(String.join(" ", seen), "J A3 A4 A5 J", "待ち行列: 詰まったら古い音の枠から捨て、制御の枠は捨てない");
        ok(q.dropped() == 2, "待ち行列: 捨てた数を読める");
        q.json(Json.obj("t", "c"));
        q.close();
        q.json(Json.obj("t", "d"));
        ok(q.take(10) != null && q.take(10) == null && q.closedAndEmpty(), "待ち行列: 閉じた後は積まず、積んであった物は出し切る");
        long t0 = System.currentTimeMillis();
        ok(new SendQueue(1).take(50) == null && System.currentTimeMillis() - t0 >= 40, "待ち行列: 何も無ければ待って null");

        ok(RelayClient.backoff(0) == 0 && RelayClient.backoff(1) == 1000 && RelayClient.backoff(2) == 2000 && RelayClient.backoff(4) == 8000
                && RelayClient.backoff(11) == 900000 && RelayClient.backoff(1000) == 900000, "繋ぎ直し: 1 秒から倍々・上限 15 分");

        // 繋ぎ始めで止まった線を閉じる時（Android の見張りの目覚まし）は、run が失敗で返る＝輪が間を空ける（監査 2026-11-23 #7）。
        // 普通の close は今まで通り何も投げずに返る（網が替わった・住所を替えた＝すぐ繋ぎ直す）
        TestHook.dial("127.0.0.1");
        try (java.net.ServerSocket mute = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            mute.setSoTimeout(5000);
            for (int k = 0; k < 2; k++) {
                final boolean stall = k == 0;
                final RelayClient rc = new RelayClient(SelfCert.make(), new String[]{"172.16.10.5"}, mute.getLocalPort(), (h, t) -> { });
                final String[] got = {null};
                Thread th = new Thread(() -> {
                    try {
                        rc.run(20000);
                        got[0] = "returned";
                    } catch (IOException e) {
                        got[0] = "threw:" + e.getClass().getSimpleName();
                    }
                }, "stall-test");
                th.setDaemon(true);
                th.start();
                java.net.Socket peer = mute.accept();   // 繋がるが何も言わない中継
                Thread.sleep(300);
                if (stall) rc.stall();
                else rc.close();
                th.join(5000);
                peer.close();
                if (stall) {
                    ok(got[0] != null && got[0].startsWith("threw:") && rc.isClosed(), "繋ぎ直し: 繋ぎ始めで止まって閉じた線は、失敗として返る（" + got[0] + "）");
                } else {
                    ok("returned".equals(got[0]), "繋ぎ直し: 普通に閉じた線は何も投げずに返る（" + got[0] + "）");
                }
            }
        } finally {
            TestHook.dial(null);
        }
    }

    // ---- 受け手の着信の進み方

    static final class RRec implements RecvSession.Fx {
        final List<String> ev = new ArrayList<>();

        public void send(Map<String, Object> m) {
            String why = Json.str(m, "why");
            ev.add("send:" + Json.str(m, "t") + (why.isEmpty() ? "" : "/" + why));
        }

        public void ring(String who, String line) { ev.add("ring:" + who + "/" + line); }
        public void ring(String who, String line, boolean cb) { ev.add("ring:" + who + "/" + line + (cb ? "/cb" : "")); }
        public void ringStop() { ev.add("ringstop"); }
        public void audioStart() { ev.add("audio"); }
        public void audioStop() { ev.add("audiostop"); }
        public void close() { ev.add("close"); }
        public void done(String how, String why) { ev.add("done:" + how + "/" + why); }
        public void linger(String why, long sec) { ev.add("linger:" + why + "/" + sec); }
        public void lingerEnd(String how, String why) { ev.add("lingerend:" + how + "/" + why); }
        public void dialing(String who) { ev.add("dialing:" + who); }
        public void dialState(String s) { ev.add("dstate:" + s); }
        public void dialEnd(String how, String why) { ev.add("dialend:" + how + "/" + why); }
        public void dialWait(String why, long sec) { ev.add("dialwait:" + why + "/" + sec); }
        public void me(String fp, boolean out) { ev.add("me:" + (out ? fp.substring(0, 4) : "off")); }
        int bookOff;   // 0.5.13: book の切（me のたびに来る＝今までの試験の並びを替えないように数えるだけ）
        public void book(String fp, boolean on) { if (on) ev.add("book:" + fp.substring(0, 4)); else bookOff++; }
        public void away() { ev.add("away"); }
        public void back() { ev.add("back"); }

        String take() {
            String s = String.join(" ", ev);
            ev.clear();
            return s;
        }
    }

    static Map<String, Object> ring(String call) {
        return Json.obj("t", "ring", "call", call, "name", "山田");
    }

    // ---- 0.4b（受け手からいつでもかける）の部品

    static void outParts() throws Exception {
        // 回数の縛りを係が終わっても残す（監査 2026-11-23 #4）
        DialRule.Rate r = new DialRule.Rate();
        ok(r.take("aa", 1000) && r.take("aa", 2000), "残す回数: 2回数えた");
        String saved = r.save("boot-1");
        ok(saved.startsWith("boot boot-1\naa 1000,2000"), "残す回数: 起動の識別子と時刻の字（" + saved.replace("\n", "|") + "）");
        DialRule.Rate back = DialRule.Rate.load(saved, "boot-1");
        ok(back.take("aa", 3000) && !back.take("aa", 4000), "残す回数: 読み戻すと続きから数える（1 分 3 回の 4 回目は断る）");
        DialRule.Rate other = DialRule.Rate.load(saved, "boot-2");
        ok(other.take("aa", 3000) && other.take("aa", 3100) && other.take("aa", 3200), "残す回数: 起動が違う記録は読まない（入れ直した後は 0 から）");
        ok(r.save("").isEmpty() && r.save("a\nb").isEmpty(), "残す回数: 起動を見分けられない時は残さない");
        DialRule.Rate junk = DialRule.Rate.load("boot b\nx y z\n../.. 1\naa 9,8,7\nbb 1,a,3\n", "b");
        ok(junk.take("aa", 10) && junk.take("bb", 10), "残す回数: 崩れた行・並びの崩れた時刻・変な名前は読み飛ばす");
        DialRule.Rate h = new DialRule.Rate();
        boolean all = true;
        for (int i = 0; i < 20; i++) all &= h.take("x", i * 61000L);
        DialRule.Rate hr = DialRule.Rate.load(h.save("b"), "b");
        ok(all && !hr.take("x", 20 * 61000L), "残す回数: 1 時間 20 回の上限も読み戻した後に効く（係が終わって起き直しても抜けない）");
        DialRule.Rate k = new DialRule.Rate(6, 30);
        int got = 0;
        for (int i = 0; i < 10; i++) if (k.take("all", i * 100L)) got++;
        ok(got == 6, "残す回数: 上限を替えられる（アプリの側の呼ばれた回数＝1 分 6 回・" + got + "）");

        // Keep: 置き場は 0700・ファイルは 0600・名前を替えて書く
        java.io.File base = java.nio.file.Files.createTempDirectory("keep").toFile();
        java.io.File d = Keep.dir(new java.io.File(base, "state"));
        java.io.File f = new java.io.File(d, "rate");
        Keep.write(f, "boot x\n");
        Keep.write(f, "boot y\n");
        ok(Keep.read(f).equals("boot y\n"), "置き場: 書いて読める（上書きも）");
        java.io.File[] left = d.listFiles();
        ok(left != null && left.length == 1, "置き場: 一時ファイルは残らない");
        try {
            String pf = java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(f.toPath()));
            String pd = java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(d.toPath()));
            ok(pf.equals("rw-------") && pd.equals("rwx------"), "置き場: ファイル 0600・置き場 0700（" + pf + "・" + pd + "）");
        } catch (UnsupportedOperationException e) {
            System.out.println("飛ばす 置き場の権限（この台は Posix の権限が無い）");
        }
        ok(Keep.read(new java.io.File(d, "none")).isEmpty(), "置き場: 無いファイルは \"\"");
        java.io.File bid = new java.io.File(base, "boot_id");
        Keep.write(bid, "1b2c3d4e-aaaa-bbbb-cccc-0123456789ab\n");
        ok(Keep.bootId(bid).equals("1b2c3d4e-aaaa-bbbb-cccc-0123456789ab") && Keep.bootId(new java.io.File(base, "x")).isEmpty(), "置き場: 起動の識別子を読む（無ければ \"\"）");

        // CallBook: 印 → 番号（24 時間）
        CallBook b = new CallBook();
        long t0 = 1_700_000_000_000L;
        ok(b.add("19a2b3", "09012345678", "山田", t0) && !b.add("XYZ", "090", "x", t0) && !b.add("ab", "", "x", t0), "控え: 印の形と番号が無い物は足さない");
        CallBook.Entry e = b.find("19a2b3", t0 + 3600_000L);
        ok(e != null && e.number.equals("09012345678") && e.name.equals("山田"), "控え: 印で番号を引ける");
        ok(!e.toString().contains("12345678") && e.toString().contains("5678"), "控え: 字にした時は下4桁だけ");
        ok(b.find("19a2b3", t0 + CallBook.KEEP_MS + 1) == null, "控え: 24 時間を過ぎた物は引けない");
        CallBook b2 = new CallBook();
        b2.add("aa", "0312345678", "佐藤", t0);
        b2.add("bb", "0612345678", "‮鈴木", t0 + 1);
        CallBook b3 = CallBook.load(b2.save(t0 + 2) + "{\"i\":\"zz\",\"n\":\"1\",\"t\":1}\nこわれた\n", t0 + 3);
        ok(b3.size() == 2 && b3.find("aa", t0 + 3).number.equals("0312345678") && b3.find("bb", t0 + 3).name.equals("鈴木"),
                "控え: 残す字から読み戻す（読めない行は捨てる・名前は表示できる字だけ）");
        CallBook many = new CallBook();
        for (int i = 0; i < CallBook.MAX + 5; i++) many.add(Integer.toHexString(i + 16), "0312345678", "", t0 + i);
        ok(many.size() == CallBook.MAX && many.find("10", t0 + 100) == null, "控え: 多すぎたら古い物から捨てる");

        // Line の宛先（me）
        Line l = new Line("0123456789abcdef", FP, "回線の電話", true);
        ok(!l.canDial() && l.save().equals(new Line("0123456789abcdef", FP, "回線の電話", true).save()) && !l.save().contains("\"f\""), "回線: 宛先を知らない間は「かける」を出さない・行の字は 0.4a のまま");
        Line m2 = l.withMe(FP2, true);
        Line m3 = Line.load(m2.save());
        ok(m2.canDial() && m3 != null && m3.canDial() && m3.fp.equals(FP2) && m3.ring, "回線: me で覚えた宛先は残る（読み戻しても）");
        ok(!m2.withMe("", false).canDial() && m2.withMe("", false).fp.isEmpty(), "回線: 許していないと言われたら宛先も忘れる");
        ok(!l.withMe("zz", true).canDial(), "回線: 形の違う宛先は覚えない");
        ok(m2.withRing(false).canDial(), "回線: 鳴らすの入り切りで宛先は消えない");

        // 履歴の行から折り返す（印と回線）
        long now = t0;
        Map<String, Object> h1 = History.read(History.entry(now - 1000, "山田", "回線の電話", History.MISSED, 0, "19a2b3", "0123456789abcdef"));
        Map<String, Object> h2 = History.read(History.entry(now - 1000, "山田", "回線の電話", History.MISSED, 0));
        Map<String, Object> h3 = History.read(History.entry(now - CallBook.KEEP_MS - 1, "山田", "回線の電話", History.MISSED, 0, "19a2b3", "0123456789abcdef"));
        Map<String, Object> h4 = History.read(History.entry(now - 1000, "山田", "回線の電話", History.OUT, 3, "19a2b3", "0123456789abcdef"));
        ok(History.redialable(h1, now) && !History.redialable(h2, now) && !History.redialable(h3, now) && !History.redialable(h4, now),
                "履歴: 印のある 24 時間の内の着信だけ折り返せる（印の無い行・古い行・折り返した行は出さない）");
        ok(!History.entry(now, "a", "b", History.MISSED, 0, "../x", "0123456789abcdef").contains("\"c\""), "履歴: 形の違う印は書かない");

        // 選んだ文字・共有から番号を取り出す
        eq(DialRule.pick("お店 03-1234-5678 まで"), "03-1234-5678", "番号: 文の中から");
        eq(DialRule.pick("ＴＥＬ：０９０－１２３４－５６７８"), "090-1234-5678", "番号: 全角の数字とハイフン");
        eq(DialRule.pick("2026年11月24日"), "2026", "番号: 数字が3桁以上の最初の物（決まりで断られる＝確かめの欄で訳を出す）");
        eq(DialRule.pick("なし"), "", "番号: 無ければ空");
        eq(DialRule.pick(null), "", "番号: null");
        String[] v = DialRule.vcard("BEGIN:VCARD\r\nVERSION:3.0\r\nFN:山田 太郎\r\nTEL;TYPE=CELL:090-1111-2222\r\nTEL:03-0000-0000\r\nEND:VCARD\r\n");
        ok(v != null && v[0].equals("山田 太郎") && v[1].equals("090-1111-2222"), "番号: 共有された連絡先（vCard）の名前と最初の番号");
        ok(DialRule.vcard("BEGIN:VCARD\nFN:x\nEND:VCARD") == null, "番号: 番号の無い vCard は null");
        ok(DialRule.check(DialRule.pick("TEL 0570-000-111")).toll, "番号: 取り出した有料の番号は通話料の一言");
        ok(Words.nameOnly("090-1234-5678").isEmpty() && Words.nameOnly("０３１２３４５").isEmpty() && Words.nameOnly("山田 太郎").equals("山田 太郎")
                && Words.nameOnly("3F 受付").equals("3F 受付") && Words.nameOnly("下4桁 4444").equals("下4桁 4444"), "番号: 名前の無い連絡先（名前＝番号）は名前として送らない・記録に出さない（査読 重要4）");
        String[] vn = DialRule.vcard("BEGIN:VCARD\nFN:09011112222\nTEL:09011112222\nEND:VCARD");
        ok(vn != null && vn[0].isEmpty(), "番号: vCard の FN が番号なら名前は空");
    }

    /** 回線の Session の、受け手が呼んだ発信の線（Session.out）。 */
    /** 0.5.13（2(a)）: 連絡先の候補（アカウントの見分け・使うアカウントの絞り込み・同じ人のまとめ・アプリのアカウントを外す）。 */
    static void contactPick() {
        // アカウントの名前はメールの形（写しの見張り public/export.sh はメールの住所を禁じる＝試しの住所も字をつないで作る）
        String g1 = "com.google", at = "@", home = "taro" + at + "example.com", work = "taro" + at + "work.example.jp";
        java.util.List<ContactPick.Row> rows = java.util.Arrays.asList(
                new ContactPick.Row(7, "山田太郎", "090-1234-5678", "+819012345678", g1, home),
                new ContactPick.Row(7, "山田太郎", "09012345678", "", g1, work),                 // 同じ人・同じ番号（仕事の Google）
                new ContactPick.Row(7, "山田太郎", "03-1111-2222", "+81311112222", g1, work),     // 同じ人の 2 つ目の番号（潰さない）
                new ContactPick.Row(7, "山田太郎", "+81 90 1234 5678", "", "com.whatsapp", "WhatsApp"),   // アプリのアカウント（外す）
                new ContactPick.Row(9, "山田花子", "080-9999-0000", "", "", ""),                  // 端末だけ
                new ContactPick.Row(11, "山田", "", "", g1, home),                                   // 番号の無い行
                new ContactPick.Row(12, "山田テレ", "070-1111-6666", "", "org.telegram.messenger", "Telegram"));   // アプリだけの人
        java.util.List<ContactPick.Cand> all = ContactPick.pick(rows, null, 20);
        ok(all.size() == 3, "連絡先: 同じ人・同じ番号は 1 行・2 つ目の番号は別の行・アプリのアカウントと番号の無い行は外す（" + all + "）");
        ContactPick.Cand a = all.get(0);
        ok(a.name.equals("山田太郎") && a.number.equals("090-1234-5678") && a.accounts.size() == 2
                        && a.accounts.get(0).key().equals(ContactPick.keyOf(g1, home)) && a.accounts.get(1).key().equals(ContactPick.keyOf(g1, work)),
                "連絡先: まとめた行に個人と仕事の 2 つのアカウント（出た順・見える番号は最初の行の形）");
        ok(all.get(1).number.equals("03-1111-2222") && all.get(1).accounts.size() == 1 && all.get(2).name.equals("山田花子")
                && all.get(2).accounts.get(0).kind().equals("phone"), "連絡先: 2 つ目の番号は仕事だけ・端末だけの人は phone");
        for (ContactPick.Cand c : all) {
            for (ContactPick.Account x : c.accounts) ok(!VoipApps.appAccount(x.type), "連絡先: 候補にアプリのアカウントが無い（" + x + "）");
        }
        // 使うアカウントの絞り込み（既定＝空は全部）
        java.util.Set<String> onlyWork = new java.util.HashSet<>(java.util.Collections.singletonList(ContactPick.keyOf(g1, work)));
        java.util.List<ContactPick.Cand> w = ContactPick.pick(rows, onlyWork, 20);
        ok(w.size() == 2 && w.get(0).number.equals("09012345678") && w.get(0).accounts.size() == 1 && w.get(1).number.equals("03-1111-2222"),
                "連絡先: 仕事のアカウントだけ使う＝仕事の行だけ（個人だけの人・端末だけの人は出ない）");
        ok(ContactPick.pick(rows, new java.util.HashSet<String>(), 20).size() == 3, "連絡先: 使うアカウントが空＝全部");
        java.util.Set<String> phoneOnly = new java.util.HashSet<>(java.util.Collections.singletonList(ContactPick.keyOf("", "")));
        ok(ContactPick.pick(rows, phoneOnly, 20).size() == 1, "連絡先: 端末だけのアカウントも選べる（型と名前が空の鍵）");
        ok(ContactPick.pick(rows, null, 1).size() == 1 && ContactPick.pick(rows, null, 1).get(0).accounts.size() == 2,
                "連絡先: max 件まで（足した候補には後の行のアカウントも付く）");
        ok(ContactPick.pick(null, null, 5).isEmpty(), "連絡先: 行が無ければ空");
        // 番号のそろえ
        ok(ContactPick.sameNumber("+81 90-1234-5678").equals("09012345678") && ContactPick.sameNumber("+81(0)90 1234 5678").equals("09012345678")
                && ContactPick.sameNumber("０９０１２３４５６７８").equals("09012345678") && ContactPick.sameNumber("(03) 1111-2222").equals("0311112222")
                && ContactPick.sameNumber("+1 650 555 0100").equals("+16505550100") && ContactPick.sameNumber("abc").isEmpty() && ContactPick.sameNumber(null).isEmpty()
                && ContactPick.sameNumber("+").isEmpty(), "連絡先: 番号のそろえ（+81→0・+810 も 0 一つ・全角・区切りを除く・外国は + のまま）");
        ok(ContactPick.sameNumber("+81").isEmpty() && ContactPick.sameNumber("+81 (0)").isEmpty() && ContactPick.sameNumber("+810").isEmpty()
                && ContactPick.pick(java.util.Collections.singletonList(new ContactPick.Row(5, "A", "+81", "", g1, home)), null, 5).isEmpty(),
                "連絡先: +81 だけ（下の番号が無い）は番号なし＝候補にしない");
        ok(ContactPick.kindOf("vnd.sec.contact.sim2").equals("sim") && ContactPick.kindOf("com.sonyericsson.adncontacts").equals("sim")
                && ContactPick.kindOf("com.sonyericsson.localcontacts").equals("phone"), "連絡先: Samsung の 2 枚目の SIM・Handset の SIM と端末だけ");
        ok(ContactPick.keyOf("a", "b").indexOf('\t') == 1 && ContactPick.saveUse(new java.util.HashSet<>(java.util.Collections.singletonList(ContactPick.keyOf("a", "b"))))
                .chars().noneMatch(ch -> ch < 0x20 && ch != '\t' && ch != '\n'), "連絡先: 覚え方の字に XML で書けない制御の字を入れない（タブと改行だけ）");
        // contact_id が分からない行は名前と番号でまとめる
        java.util.List<ContactPick.Cand> noId = ContactPick.pick(java.util.Arrays.asList(
                new ContactPick.Row(0, "佐藤", "0311112222", "", g1, home), new ContactPick.Row(0, "佐藤", "03-1111-2222", "", g1, work),
                new ContactPick.Row(0, "鈴木", "0311112222", "", g1, home)), null, 20);
        ok(noId.size() == 2 && noId.get(0).accounts.size() == 2, "連絡先: 人の印が無い行は名前と番号でまとめる（別の名前は別の行）");
        // アカウントの一覧・種類・短い名前・覚え方
        java.util.List<ContactPick.Account> acc = ContactPick.accounts(rows);
        ok(acc.size() == 3 && acc.get(0).kind().equals("google") && acc.get(2).kind().equals("phone"), "連絡先: 一覧のアカウントは個人・仕事・端末だけ（アプリは除く）");
        ok(acc.get(0).shortName().equals("taro") && new ContactPick.Account("", "").shortName().isEmpty() && !acc.get(0).toString().contains("taro"),
                "連絡先: 短い名前はメールの頭・記録の形にメールを出さない");
        ok(ContactPick.kindOf("com.android.exchange").equals("exchange") && ContactPick.kindOf("vnd.sec.contact.sim").equals("sim")
                        && ContactPick.kindOf("com.android.sim").equals("sim") && ContactPick.kindOf("vnd.sec.contact.phone").equals("phone")
                        && ContactPick.kindOf(null).equals("phone") && ContactPick.kindOf("com.example.sync").equals("other")
                        && ContactPick.kindOf("com.simple.app").equals("other"),
                "連絡先: アカウントの種類（Exchange・SIM・端末だけ・ほか）");
        java.util.Set<String> use = new java.util.LinkedHashSet<>(java.util.Arrays.asList(ContactPick.keyOf(g1, work), ContactPick.keyOf("", "")));
        ok(ContactPick.loadUse(ContactPick.saveUse(use)).equals(use) && ContactPick.saveUse(null).isEmpty() && ContactPick.loadUse("").isEmpty()
                && ContactPick.loadUse("壊れた\n").isEmpty(), "連絡先: 使うアカウントの覚え方（往復・空・形の違う字は捨てる）");
        ok(all.get(0).toString().equals("Cand(下4桁 5678・2)"), "連絡先: 記録の形に名前・番号を出さない（下4桁とアカウントの数だけ・" + all.get(0) + "）");
        ok(!rows.get(0).toString().contains("山田") && !rows.get(0).toString().contains("1234"), "連絡先: 行の記録の形に名前・番号を出さない");
    }

    /** 0.5.13（2(b)・段C）: 使い捨ての札（BookRefs）と検索の言葉（BookWire）。 */
    static void bookParts() {
        String fa = "a".repeat(64), fb = "b".repeat(64);
        BookRefs r = new BookRefs(new SecureRandom(new byte[]{1, 2, 3}));
        String ref = r.issue(fa, "09012345678", "山田‮", 1000);
        ok(BookRefs.refOk(ref) && r.size() == 1, "札: 32 桁の 16 進の札を出す");
        ok(r.take(fb, ref, 2000) == null && r.size() == 1, "札: 出した受け手と違う受け手は使えない（消さない）");
        BookRefs.Entry e = r.take(fa, ref, 2000);
        ok(e != null && e.number.equals("09012345678") && e.name.equals("山田") && r.size() == 0, "札: 出した受け手が使える・名前は表示できる字だけ・使ったら消える");
        ok(r.take(fa, ref, 2100) == null, "札: 2 回目は使えない（使い捨て）");
        String old = r.issue(fa, "0311112222", "佐藤", 1000);
        ok(r.take(fa, old, 1000 + BookRefs.TTL_MS + 1) == null && r.size() == 0, "札: TTL を過ぎた札は使えない");
        String fut = r.issue(fa, "0311112222", "佐藤", 100_000);
        ok(r.take(fa, fut, 1000) == null, "札: 起動からの時間が戻った（入れ直した）＝古い札は捨てる");
        String keepB = r.issue(fb, "0311112222", "b", 5000);
        for (int i = 0; i < BookRefs.MAX + 5; i++) r.issue(fa, "0311112222", "x" + i, 5000);
        ok(r.size() == BookRefs.PER_FP + 1 && r.take(fb, keepB, 5100) != null, "札: 1 台の受け手は " + BookRefs.PER_FP + " 件まで（古い物から捨てる・ほかの受け手の札は押し出さない）");
        r.forget(fa);
        ok(r.size() == 0, "札: その受け手の札を全部捨てる（連絡先を見せるのを切った）");
        for (int k = 0; k < 6; k++) for (int i = 0; i < BookRefs.PER_FP; i++) r.issue(Integer.toHexString(k).repeat(64), "0311112222", "x", 6000);
        ok(r.size() == BookRefs.MAX, "札: 全部で " + BookRefs.MAX + " 件まで（古い物から捨てる）");
        for (int k = 0; k < 6; k++) r.forget(Integer.toHexString(k).repeat(64));
        ok(r.issue("abc", "0311112222", "x", 1) == null && r.issue(fa, "", "x", 1) == null && r.issue(fa, "1".repeat(41), "x", 1) == null
                && r.issue(fa, "03\n1", "x", 1) == null && r.issue(null, "03", "x", 1) == null, "札: 形の違う指紋・番号には出さない");
        ok(!BookRefs.refOk("A".repeat(32)) && !BookRefs.refOk("a".repeat(31)) && !BookRefs.refOk(null) && r.take(fa, "../x", 1) == null, "札: 札の形の確かめ");
        ok(!new BookRefs().toString().contains("0901") && !e.toString().contains("0901"), "札: 記録の形に番号を出さない");

        // find の q
        ok("山田".equals(BookWire.query(Json.obj("q", " 山田 "))) && "yamada".equals(BookWire.query(Json.obj("q", "yamada")))
                && "あ".equals(BookWire.query(Json.obj("q", "あ"))), "検索: 名前の字（前後の空白は除く・1 字から）");
        ok(BookWire.query(Json.obj("q", "09012345678")) == null && BookWire.query(Json.obj("q", "090-1234")) == null
                && BookWire.query(Json.obj("q", "+81 90")) == null && BookWire.query(Json.obj("q", "０９０")) == null,
                "検索: 数字と記号だけは断る（番号で持ち主の名前を当てる口にしない）");
        // 監査1巡目 班A 重要1: 名前の字に数字を混ぜても断る（Android の絞り込みは字の中の数字で番号の前方一致も見る＝1 桁ずつ割り出せた）
        for (String mixed : new String[]{"あ09012345678", "ａ0901", "九 090", "山田 3", "山田３", "山田٣", "x0", "あ".repeat(BookWire.Q_MAX + 5) + "9"}) {
            ok(BookWire.query(Json.obj("q", mixed)) == null, "検索: 数字を混ぜた字も断る（" + mixed.substring(0, Math.min(8, mixed.length())) + "…）");
        }
        ok("九".equals(BookWire.query(Json.obj("q", "九"))) && "ｱ".equals(BookWire.query(Json.obj("q", "ｱ"))), "検索: 漢数字・半角のかなは名前の字（数字ではない）");
        ok(BookWire.query(Json.obj("q", "あ+")) == null && BookWire.query(Json.obj("q", "＋やまだ")) == null, "検索: + を混ぜた字も断る（番号の頭）");
        List<String[]> blank = new ArrayList<>();
        blank.add(new String[]{"‮", "e".repeat(32)});
        blank.add(new String[]{"", "f".repeat(32)});
        blank.add(new String[]{"佐藤", "a1".repeat(16)});
        Map<String, Object> fb2 = BookWire.found(1, blank);
        ok(Json.num(fb2, "k", -1) == 1 && Json.str(fb2, "w0").equals("佐藤"), "検索: 名前の無い行は found に並べない");
        ok(BookWire.query(Json.obj("q", "")) == null && BookWire.query(Json.obj("q", "‮")) == null && BookWire.query(Json.obj()) == null
                && BookWire.query(null) == null && BookWire.query(Json.obj("q", 5L)) == null, "検索: 空・表示できない字だけ・無い・数は断る");
        ok(BookWire.query(Json.obj("q", "あ".repeat(BookWire.Q_MAX * 2 + 1))) == null
                && BookWire.query(Json.obj("q", "あ".repeat(BookWire.Q_MAX + 5))).length() == BookWire.Q_MAX, "検索: 長すぎる字は断る・少し長いのは切る");
        ok(BookWire.seq(Json.obj("n", 1L)) == 1 && BookWire.seq(Json.obj("n", 999_999L)) == 999_999 && BookWire.seq(Json.obj("n", 0L)) == -1
                && BookWire.seq(Json.obj("n", 1_000_000L)) == -1 && BookWire.seq(Json.obj("n", "3")) == -1 && BookWire.seq(Json.obj()) == -1, "検索: n は 1〜999999");
        // found（名前と札だけ・平らな欄）
        List<String[]> hits = new ArrayList<>();
        for (int i = 0; i < 10; i++) hits.add(new String[]{"人" + i, r.issue(fa, "0311112222", "人" + i, 6000)});
        hits.add(2, new String[]{"悪い札", "../etc"});
        Map<String, Object> f = BookWire.found(7, hits);
        String fj = Json.write(f);
        ok(Json.num(f, "k", -1) == BookWire.HITS_MAX && !fj.contains("0311112222") && !fj.contains("悪い札") && fj.length() < Json.MAX,
                "検索: found は 8 件まで・番号を入れない・形の違う札は並べない・線の上限より小さい");
        List<BookWire.Hit> got = BookWire.hits(Json.read(fj));
        ok(got.size() == BookWire.HITS_MAX && got.get(0).name.equals("人0") && got.get(2).name.equals("人2") && BookRefs.refOk(got.get(7).ref),
                "検索: 受け手は found の名前と札を読める（線を通しても）");
        Map<String, Object> forged = Json.obj("t", "found", "n", 1L, "k", 99L, "w0", "x", "r0", "zz", "w1", "y", "r1", "c".repeat(32));
        ok(BookWire.hits(forged).size() == 1 && BookWire.hits(Json.obj("t", "dial")).isEmpty() && BookWire.hits(null).isEmpty(),
                "検索: 受け手は形の違う札を捨てる・k が大きくても 8 件まで・found でなければ読まない");
        Map<String, Object> no = BookWire.foundNo(3, BookWire.RATE);
        ok(BookWire.why(no).equals("rate") && Json.num(no, "k", -1) == 0 && BookWire.why(Json.obj("why", "x")).isEmpty() && BookWire.hits(no).isEmpty(),
                "検索: 見つからない訳（deny・rate・form・fail だけ読む）");
        ok(Json.str(BookWire.find("山田", 4), "t").equals("find") && Json.num(BookWire.find("山田", 4), "n", 0) == 4, "検索: 受け手の find の形");
        // dial の ref・app（5 の守り: 表の印だけ・パッケージ名・URI・型は断る）
        ok(BookWire.ref(Json.obj()).isEmpty() && BookWire.ref(Json.obj("ref", "")).isEmpty() && BookWire.ref(Json.obj("ref", "../x")) == null
                && BookWire.ref(Json.obj("ref", 5L)) == null && "c".repeat(32).equals(BookWire.ref(Json.obj("ref", "c".repeat(32)))), "札でかける: ref の形");
        ok(BookWire.app(Json.obj()).isEmpty() && "line".equals(BookWire.app(Json.obj("app", "line"))) && "whatsapp".equals(BookWire.app(Json.obj("app", "whatsapp")))
                && BookWire.app(Json.obj("app", "jp.naver.line.android")) == null && BookWire.app(Json.obj("app", "intent://x#Intent;end")) == null
                && BookWire.app(Json.obj("app", "line://call/x")) == null && BookWire.app(Json.obj("app", 1L)) == null && BookWire.app(Json.obj("app", "LINE")) == null,
                "アプリでかける: app は表の線の印だけ（パッケージ名・URI・数・大文字は断る）");
        Map<String, Object> d = BookWire.dialRef("ab", "c".repeat(32), "", "山田‮");
        ok(Json.str(d, "t").equals("dial") && !d.containsKey("num") && !d.containsKey("app") && Json.str(d, "name").equals("山田")
                && Json.str(BookWire.dialRef("ab", "c".repeat(32), "line", ""), "app").equals("line"), "札でかける: 受け手の dial の形（番号を入れない）");
        ok(BookWire.findRate() != BookWire.findRate() && BookWire.appRate() != null, "検索・アプリの発信の回数の数えは別々に作る");
        DialRule.Rate fr = BookWire.findRate();
        int took = 0;
        for (int i = 0; i < 20; i++) if (fr.take(fa, 1000 + i)) took++;
        ok(took == BookWire.FIND_PER_MIN, "検索: 回数は受け手ごとに 1 分 " + BookWire.FIND_PER_MIN + " 回まで（" + took + "）");
        DialRule.Rate ar = BookWire.appRate();
        took = 0;
        for (int i = 0; i < 10; i++) if (ar.take(fa, 1000 + i)) took++;
        ok(took == BookWire.APP_PER_MIN && ar.take(fb, 2000), "アプリでかける: 回数は受け手ごとに 1 分 " + BookWire.APP_PER_MIN + " 回まで（ほかの受け手は別）");
    }

    /** 検索を受ける受け手（find を覚える）。 */
    static final class BookRec extends Rec {
        @Override
        public void find(int pc, String q, long n) {
            ev.add("find" + pc + ":" + q + "/" + n);
        }
    }

    /** 0.5.13（段C）: 受け手が呼んだ発信の線の上の find・札とアプリ名つきの dial。 */
    static void bookLine() {
        final int I = Session.IDLE;
        BookRec f = new BookRec();
        Session s = Session.out(f, 0);
        s.callState(I, 100);
        s.pcJson(0, Json.obj("t", "find", "q", "山田", "n", 1L), 200);
        eq(f.take(), "find0:山田/1", "検索の線: find（形の通った q と n）を呼ぶ側へ・線は閉じない");
        s.pcJson(0, Json.obj("t", "find", "q", "0901234", "n", 2L), 300);
        eq(f.take(), "send0:found/form", "検索の線: 数字だけの q は found form（線は閉じない）");
        s.pcJson(0, Json.obj("t", "find", "q", "山田"), 400);
        eq(f.take(), "send0:found/form", "検索の線: n の無い find は found form");
        ok(s.state() == Session.St.LINGER, "検索の線: find の後も dial を待つ");
        // find のたびに ASK_MS から数え直す（形の違う find では伸びない＝最後の通った find は 200）
        s.callState(I, 200 + Session.ASK_MS - 10);
        ok(s.state() == Session.St.LINGER, "検索の線: 最後の find から ASK_MS の内は待つ");
        s.pcJson(0, Json.obj("t", "find", "q", "佐藤", "n", 3L), 200 + Session.ASK_MS - 5);
        f.take();
        s.callState(I, 200 + Session.ASK_MS + 100);
        ok(s.state() == Session.St.LINGER && f.take().isEmpty(), "検索の線: find で待ちが伸びる");
        // 札でかける
        s.pcJson(0, Json.obj("t", "dial", "call", "a1", "ref", "c".repeat(32), "name", "山田"), 500 + Session.ASK_MS);
        eq(f.take(), "want0", "札でかける: dial（印と札）で確かめを頼む");
        ok(s.wantRef().equals("c".repeat(32)) && s.wantNum().isEmpty() && s.wantApp().isEmpty(), "札でかける: 札を覚える（番号は無い・SIM）");

        // 線は LINE_MAX_MS まで（find が続いても）
        BookRec g = new BookRec();
        Session s2 = Session.out(g, 0);
        long t = 0;
        for (int i = 0; i < 13; i++) {   // 9 秒おき＝ASK_MS の内に次の find（13 回目は 117 秒）
            t += 9000;
            s2.callState(I, t);
            s2.pcJson(0, Json.obj("t", "find", "q", "あ", "n", (long) (i + 1)), t);
        }
        g.take();
        s2.callState(I, BookWire.LINE_MAX_MS + 1);
        ok(s2.state() == Session.St.DONE && g.take().equals("send0:bye/time close0"), "検索の線: find が続いても " + BookWire.LINE_MAX_MS / 1000 + " 秒で bye time");
        // 1 本の線で FINDS_PER_LINE を越えたら rate
        BookRec h = new BookRec();
        Session s3 = Session.out(h, 0);
        for (int i = 0; i < BookWire.FINDS_PER_LINE; i++) s3.pcJson(0, Json.obj("t", "find", "q", "あ", "n", (long) (i + 1)), 10 + i);
        h.take();
        s3.pcJson(0, Json.obj("t", "find", "q", "あ", "n", 99L), 100);
        eq(h.take(), "send0:found/rate", "検索の線: 1 本の線で " + BookWire.FINDS_PER_LINE + " 回を越えたら found rate");
        // 呼ぶ側が find を作っていない（既定）＝deny
        Rec plain = new Rec();
        Session s4 = Session.out(plain, 0);
        s4.pcJson(0, Json.obj("t", "find", "q", "山田", "n", 1L), 100);
        eq(plain.take(), "send0:found/deny", "検索の線: 作っていない呼ぶ側は found deny（既定）");
        // dial の形（ref と num は片方だけ・app は表の印だけ）
        String[][] bad = {
                {"num", "0312345678", "ref", "c".repeat(32)},
                {"ref", "../etc"},
                {"app", "jp.naver.line.android"},
                {"app", "intent://call#Intent;scheme=tel;end"},
                {"app", "whatsapp", "ref", "zz"},
        };
        for (String[] b : bad) {
            Rec x = new Rec();
            Session sx = Session.out(x, 0);
            Map<String, Object> m = Json.obj("t", "dial", "call", "ab");
            for (int i = 0; i + 1 < b.length; i += 2) m.put(b[i], b[i + 1]);
            sx.pcJson(0, m, 100);
            eq(x.take(), "send0:no/gone close0", "札・アプリでかける: 形の違う dial は no gone（" + String.join("=", b) + "）");
        }
        Rec y = new Rec();
        Session s5 = Session.out(y, 0);
        s5.pcJson(0, Json.obj("t", "dial", "call", "ab", "ref", "d".repeat(32), "app", "line"), 100);
        ok(y.take().equals("want0") && s5.wantApp().equals("line") && s5.wantRef().equals("d".repeat(32)), "アプリでかける: 表の印と札は確かめを頼む（許し・回数は呼ぶ側）");
        Rec z = new Rec();
        Session s6 = Session.out(z, 0);
        s6.pcJson(0, Json.obj("t", "dial", "call", "ab", "num", "0312345678", "app", "telegram"), 100);
        ok(z.take().equals("want0") && s6.wantApp().equals("telegram") && s6.wantNum().equals("0312345678"), "アプリでかける: 番号とアプリ名でもよい");
        // 0.4a の残した線（out でない）では find を受けない
        Rec lr = new Rec();
        Session ls = new Session(lr, "c1", "山田", 1, 0);
        ls.pcUp(0, true);
        lr.take();
        ls.callState(Session.RING, 10);
        ls.callState(I, 2000);
        lr.take();
        ls.pcJson(0, Json.obj("t", "find", "q", "山田", "n", 1L), 2100);
        ok(lr.take().contains("close0"), "検索の線: 着信の後に残した線（0.4a）では find を受けない（閉じる）");
        ok(Words.dialRefused("app").contains("まだ"), "アプリでかける: no app の言葉");
    }

    static void sessionOut() {
        final int I = Session.IDLE, R = Session.RING, O = Session.OFFHOOK;
        Rec f = new Rec();
        Session s = Session.out(f, 0);
        ok(s.isOut() && s.lingering() && s.state() == Session.St.LINGER, "発信の線: 始めは残している線と同じ扱い（話し中に数えない）");
        s.callState(I, 100);
        s.pcJson(0, Json.obj("t", "pong"), 200);
        eq(f.take(), "", "発信の線: pong は受けるだけ");
        s.pcJson(0, Json.obj("t", "dial", "call", "a1b2", "num", "03-1234-5678", "name", "山田‮"), 300);
        eq(f.take(), "want0", "発信の線: dial（印と番号）で確かめを頼む");
        ok(s.call().equals("a1b2") && s.wantNum().equals("03-1234-5678") && s.wantName().equals("山田"), "発信の線: 印・番号・名前（表示できる字だけ）を覚える");
        long tk = s.dialGoTicket("山田");
        eq(f.take(), "guard dial", "発信の線: 確かめが通ったら係を外して発信を頼む（ここで初めて guard）");
        s.callState(I, 400);
        ok(s.dialSent(tk, 500), "発信の線: 発信してよい");
        eq(f.take(), "send0:dialing/山田", "発信の線: dialing（同じ印）");
        s.callState(O, 1500);
        eq(f.take(), "audio0 send0:active", "発信の線: 通話の様子になったら声をつなぐ");
        ok(s.hears(0), "発信の線: 受け手の声を送り込む");
        s.callState(I, 9000);
        eq(f.take(), "send0:ended/end stop close0 ddone:end/0", "発信の線: 終わり（係を戻して線を閉じる・残さない）");
        ok(s.state() == Session.St.DONE, "発信の線: 終わった");

        // 履歴の行から（番号なし＝印だけ）
        Rec g = new Rec();
        Session s2 = Session.out(g, 0);
        s2.pcJson(0, Json.obj("t", "dial", "call", "19a2b3"), 100);
        ok(g.take().equals("want0") && s2.wantNum().isEmpty() && s2.call().equals("19a2b3"), "発信の線: 印だけの dial（番号は回線の控えから）");
        ok(s2.dialNo("gone") && g.take().equals("send0:no/gone close0 ddone:gone/0") && s2.state() == Session.St.DONE, "発信の線: 控えに無い印は no gone で閉じる");

        // 形の違う dial・ほかの言葉は閉じる
        Rec h = new Rec();
        Session s3 = Session.out(h, 0);
        s3.pcJson(0, Json.obj("t", "dial", "call", "../etc"), 100);
        eq(h.take(), "send0:no/gone close0", "発信の線: 形の違う印は no gone");
        Rec h2 = new Rec();
        Session s4 = Session.out(h2, 0);
        s4.pcJson(0, Json.obj("t", "dial", "call", "ab", "num", "090*1234"), 100);
        eq(h2.take(), "send0:no/gone close0", "発信の線: 番号に使えない字（* #）は no gone");
        Rec h3 = new Rec();
        Session s5 = Session.out(h3, 0);
        s5.pcJson(0, Json.obj("t", "answer"), 100);
        eq(h3.take(), "close0", "発信の線: dial 以外は閉じる");
        ok(s5.state() == Session.St.DONE, "発信の線: 閉じたら終わり");

        // 電話が鳴っている・話している時の dial は no busy（線は1本＝no wait は使わない）
        Rec h4 = new Rec();
        Session s6 = Session.out(h4, 0);
        s6.callState(R, 100);
        s6.pcJson(0, Json.obj("t", "dial", "call", "ab", "num", "0312345678"), 200);
        eq(h4.take(), "send0:no/busy close0", "発信の線: 電話が鳴っている時は no busy で閉じる");

        // dial が来ないまま ASK_MS
        Rec h5 = new Rec();
        Session s7 = Session.out(h5, 0);
        s7.callState(I, Session.ASK_MS - 1);
        eq(h5.take(), "", "発信の線: 待ちの内は何もしない");
        s7.callState(I, Session.ASK_MS + 1);
        eq(h5.take(), "send0:bye/time close0", "発信の線: dial が来なければ bye time");

        // 新しい着信へ譲る（dial の前・確かめ待ち・発信直後）
        Rec y = new Rec();
        Session s8 = Session.out(y, 0);
        ok(s8.yieldRing() && y.take().equals("send0:bye/ring close0"), "発信の線: dial の前に着信が来たら bye ring で譲る");
        Rec y2 = new Rec();
        Session s9 = Session.out(y2, 0);
        s9.pcJson(0, Json.obj("t", "dial", "call", "ab", "num", "0312345678"), 100);
        y2.take();
        ok(s9.yieldRing() && y2.take().equals("send0:no/busy close0 ddone:busy/0"), "発信の線: 確かめ待ちに着信が来たら no busy で譲る（発信しない）");
        Rec y3 = new Rec();
        Session s10 = Session.out(y3, 0);
        s10.pcJson(0, Json.obj("t", "dial", "call", "ab", "num", "0312345678"), 100);
        long t3 = s10.dialGoTicket("x");
        s10.dialSent(t3, 200);
        y3.take();
        ok(s10.yieldRing() && y3.take().equals("send0:ended/busy dropdial stop close0 ddone:busy/0"), "発信の線: 発信直後の着信には、出した発信だけ切って譲る");
    }

    /** 受け手の RecvSession の、受け手からかけた発信（RecvSession.out）と me。 */
    static void recvOut() {
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true, FP2, true);
        RecvSession.Slot slot = new RecvSession.Slot();
        RRec f = new RRec();
        ok(slot.reserve(), "受け手の発信: 先に席を取る");
        RecvSession s = RecvSession.out(f, slot, L, "a1b2", "0312345678", "山田", 0);
        ok(s != null && s.isOut() && s.state() == RecvSession.St.DIAL && slot.current() == s && slot.busy(), "受け手の発信: 取った席がこの発信の席になる");
        eq(f.take(), "send:dial", "受け手の発信: dial（印・番号・名前）を送る");
        ok(!slot.reserve(), "受け手の発信: かけている間はほかの着信の席は取れない（話し中）");
        s.msg(Json.obj("t", "me", "fp", FP2, "out", true), 10);
        eq(f.take(), "me:" + FP2.substring(0, 4), "受け手の発信: me はどの様子でも受ける");
        s.msg(Json.obj("t", "dialing", "call", "zzzz", "name", "x"), 20);
        eq(f.take(), "", "受け手の発信: 違う印の dialing は捨てる");
        s.msg(Json.obj("t", "dialing", "call", "a1b2", "name", "山田"), 30);
        eq(f.take(), "dialing:山田", "受け手の発信: dialing");
        s.msg(Json.obj("t", "active", "call", "a1b2"), 40);
        ok(f.take().equals("audio") && s.talking(), "受け手の発信: active で話し始める");
        s.msg(Json.obj("t", "ended", "call", "a1b2", "why", "end"), 50);
        eq(f.take(), "audiostop close dialend:ended/end", "受け手の発信: ended で終わる（audioStop を1回）");
        ok(!slot.busy(), "受け手の発信: 終われば席が空く");

        // 席が無ければ始めない
        RecvSession.Slot busy = new RecvSession.Slot();
        RRec g = new RRec();
        RecvSession other = new RecvSession(g, busy, L, 0);
        ok(RecvSession.out(new RRec(), busy, L, "ab", "", "", 0) == null && other.state() == RecvSession.St.NAMED, "受け手の発信: ほかの線が席を取っていれば始めない");
        // no wait は戻る所が無い＝busy で終わる
        RecvSession.Slot s2 = new RecvSession.Slot();
        RRec h = new RRec();
        s2.reserve();
        RecvSession o2 = RecvSession.out(h, s2, L, "ab", "0312345678", "", 0);
        h.take();
        o2.msg(Json.obj("t", "no", "why", "wait"), 10);
        eq(h.take(), "audiostop close dialend:no/busy", "受け手の発信: no wait は no busy として終わる");
        // 回線へ届かなかった（中継の NO）
        RecvSession.Slot s3 = new RecvSession.Slot();
        RRec k = new RRec();
        s3.reserve();
        RecvSession o3 = RecvSession.out(k, s3, L, "ab", "0312345678", "", 0);
        k.take();
        o3.failed("offline");
        ok(k.take().equals("audiostop close dialend:no/offline") && !s3.busy(), "受け手の発信: 回線へ届かなければ failed で終わり席を空ける");
        ok(Words.dialEnded("no", "offline").equals(Words.outOffline()) && Words.dialEnded("no", "cut").contains("やめ"), "受け手の発信: 届かない・やめた の言葉");
        // 締め切り（OUT_DIAL_MS）
        RecvSession.Slot s4 = new RecvSession.Slot();
        RRec t = new RRec();
        s4.reserve();
        RecvSession o4 = RecvSession.out(t, s4, L, "ab", "0312345678", "", 0);
        t.take();
        o4.tick(RecvSession.DIAL_MS + 1);
        ok(o4.state() == RecvSession.St.DIAL, "受け手の発信: 折り返しの 10 秒では切らない（中継が回線を呼ぶ間を待つ）");
        o4.linked(RecvSession.OUT_DIAL_MS - 1000);
        o4.tick(RecvSession.OUT_DIAL_MS + 1);
        ok(o4.state() == RecvSession.St.DIAL, "受け手の発信: 締め切りは線が出来た時から数え直す（中継に届くまでの時間で食わない）");
        o4.tick(2 * RecvSession.OUT_DIAL_MS);
        eq(t.take(), "audiostop close dialend:timeout/dial", "受け手の発信: OUT_DIAL_MS で締め切る");

        // me（着信の線でも）: 形の違う宛先は渡さない
        RecvSession.Slot s5 = new RecvSession.Slot();
        RRec m = new RRec();
        RecvSession in = new RecvSession(m, s5, L, 0);
        in.msg(Json.obj("t", "me", "fp", "zz", "out", true), 1);
        in.msg(Json.obj("t", "me", "out", false), 2);
        eq(m.take(), "me:off", "me: 形の違う宛先は捨て、許していない（out:false）は渡す");
        ok(m.bookOff == 1, "me: book の無い me＝連絡先は見せない（切を渡す・形の違う宛先の me では渡さない）");
        // 0.5.13（段C）: book（連絡先を見せる）。SIM の発信を許していなくても宛先が来る＝out は off のまま book だけ入
        in.msg(Json.obj("t", "me", "fp", FP2, "out", false, "book", true), 3);
        eq(m.take(), "me:off book:" + FP2.substring(0, 4), "me: book だけ（発信は許していない・連絡先は見せる）");
        in.msg(Json.obj("t", "me", "fp", FP2, "out", true, "book", true), 4);
        eq(m.take(), "me:" + FP2.substring(0, 4) + " book:" + FP2.substring(0, 4), "me: 発信も連絡先も");
        in.msg(Json.obj("t", "me", "fp", "zz", "out", false, "book", true), 5);
        ok(m.take().isEmpty() && m.bookOff == 1, "me: book でも形の違う宛先は捨てる");
    }

    /** 受け手が ring の app（11/25・LINE の印）を覚える・次の着信で戻る（査読 軽微8）。 */
    static void recvApp() {
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true);
        RecvSession.Slot slot = new RecvSession.Slot();
        RRec f = new RRec();
        RecvSession s = new RecvSession(f, slot, L, 0);
        java.util.Map<String, Object> r = ring("c1");
        r.put("app", "line");
        s.msg(r, 100);
        ok(s.state() == RecvSession.St.RINGING && "line".equals(s.app()), "受け手の印: app=line の ring で鳴り、LINE と覚える");
        s.msg(Json.obj("t", "ended", "call", "c1", "why", "missed"), 200);
        RRec g = new RRec();
        RecvSession s2 = new RecvSession(g, slot, L, 300);
        s2.msg(ring("c2"), 400);
        ok(s2.state() == RecvSession.St.RINGING && s2.app().isEmpty(), "受け手の印: 次の着信（app 無し）は印なし");
    }

    /** 受け手の繋ぎ直しの待ち（0.5.4・ring の back）: 切れても待ち、同じ着信の back で戻る・待ちを過ぎたら lost・待ちの間の［切る］。 */
    static void recvBack() {
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true);
        RecvSession.Slot slot = new RecvSession.Slot();
        RRec f = new RRec();
        RecvSession s = new RecvSession(f, slot, L, 0);
        Map<String, Object> r = ring("c1");
        r.put("back", 60L);
        s.msg(r, 100);
        s.answer(200);
        s.msg(Json.obj("t", "active", "call", "c1"), 300);
        f.take();
        s.lost();
        ok(s.state() == RecvSession.St.ACTIVE && s.away() && !s.talking() && f.take().equals("away") && slot.current() == s,
                "繋ぎ直し: 話している間に線が切れても終わらずに待つ（音は止める・席はそのまま）");
        ok(s.awaiting("c1", L.dev) && !s.awaiting("c2", L.dev) && !s.awaiting("c1", "ffffffffffffffff"), "繋ぎ直し: 待っているのは同じ回線の同じ着信だけ");
        s.lost();
        ok(f.take().isEmpty(), "繋ぎ直し: 待っている間の2回目の lost は何もしない");
        ok(!s.back(null, "c2", L.dev, System.currentTimeMillis()) && s.away(), "繋ぎ直し: 違う着信の back は効かない");
        ok(s.back(null, "c1", L.dev, System.currentTimeMillis()) && !s.away() && s.talking() && f.take().equals("back"), "繋ぎ直し: back で話すに戻る");
        // 回線が先に線切れに気づいた（受け手はまだ away でない）時も、同じ着信の繋ぎ直しは受けて線を替える（査読 致命1）
        ok(s.awaiting("c1", L.dev) && s.back(null, "c1", L.dev, System.currentTimeMillis()) && !s.away() && f.take().isEmpty(),
                "繋ぎ直し: まだ気づいていない時の繋ぎ直しも受ける（線を替えるだけ・画面の知らせは無し）");
        s.lost();
        f.take();
        s.tick(System.currentTimeMillis() + 60_000 + RecvSession.BACK_SLACK_MS - 2000);
        ok(s.state() == RecvSession.St.ACTIVE, "繋ぎ直し: 待ち（back＋余裕）の内は終わらない");
        s.tick(System.currentTimeMillis() + 60_000 + RecvSession.BACK_SLACK_MS + 2000);
        ok(s.state() == RecvSession.St.DONE && f.take().contains("done:lost/") && slot.current() == null, "繋ぎ直し: 待ちを過ぎたら lost で終わる・席を空ける");
        // 待ちの間の［切る］＝その場で終える
        RRec g = new RRec();
        RecvSession s2 = new RecvSession(g, slot, L, 0);
        s2.msg(r, 100);
        s2.answer(200);
        s2.msg(Json.obj("t", "active", "call", "c1"), 300);
        s2.lost();
        g.take();
        ok(s2.cut(400) && s2.state() == RecvSession.St.DONE && g.take().contains("done:ended/end"), "繋ぎ直し: 待ちの間の［切る］はその場で終える");
        // back の無い着信（SIM・古い回線）は今まで通りすぐ終わる
        RRec h = new RRec();
        RecvSession s3 = new RecvSession(h, slot, L, 0);
        s3.msg(ring("c3"), 100);
        s3.answer(200);
        s3.msg(Json.obj("t", "active", "call", "c3"), 300);
        s3.lost();
        ok(s3.state() == RecvSession.St.DONE && !s3.away(), "繋ぎ直し: back の無い着信は今まで通り切れたら終わる");
        // 鳴っている間・出る途中の線切れは待たない
        RRec k = new RRec();
        RecvSession s4 = new RecvSession(k, slot, L, 0);
        s4.msg(r, 100);
        s4.lost();
        ok(s4.state() == RecvSession.St.DONE, "繋ぎ直し: 鳴っている間の線切れは待たない");
        // 上限: back は 120 秒まで
        RRec m = new RRec();
        RecvSession s5 = new RecvSession(m, slot, L, 0);
        Map<String, Object> big = ring("c5");
        big.put("back", 99999L);
        s5.msg(big, 100);
        s5.answer(200);
        s5.msg(Json.obj("t", "active", "call", "c5"), 300);
        s5.lost();
        s5.tick(System.currentTimeMillis() + RecvSession.BACK_MAX_SEC * 1000 + RecvSession.BACK_SLACK_MS + 2000);
        ok(s5.state() == RecvSession.St.DONE, "繋ぎ直し: ring の back は上限 " + RecvSession.BACK_MAX_SEC + " 秒で切る");
    }

    static void recvSession() {
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true);
        RecvSession.Slot slot = new RecvSession.Slot();
        // 鳴る → 出る → 話す → 回線が終わる
        RRec f = new RRec();
        RecvSession s = new RecvSession(f, slot, L, 0);
        s.msg(Json.obj("t", "probe"), 10);
        eq(f.take(), "send:pong", "受け手: probe に pong");
        s.msg(ring("c1"), 100);
        eq(f.take(), "ring:山田/回線の電話", "受け手: ring で鳴る（誰から・回線の名前）");
        ok(slot.busy() && slot.current() == s && s.state() == RecvSession.St.RINGING, "受け手: 鳴っている間は1つの着信の枠が埋まる");
        s.msg(Json.obj("t", "ping"), 200);
        eq(f.take(), "send:pong", "受け手: 鳴っている間も ping に pong");
        s.msg(ring("c2"), 300);
        s.msg(Json.obj("t", "active", "call", "c1"), 400);
        eq(f.take(), "", "受け手: 同じ線の2つ目の ring・出る前の active は効かない");
        ok(s.answer(1000), "受け手: 鳴っている時の出るは効く");
        eq(f.take(), "ringstop send:answer", "受け手: 出る＝鳴り止んで answer を送る");
        ok(!s.answer(1100) && f.take().isEmpty(), "受け手: 2回目の出るは効かない");
        s.msg(Json.obj("t", "active", "call", "x9"), 1200);
        eq(f.take(), "", "受け手: ほかの着信の印の言葉は捨てる");
        s.msg(Json.obj("t", "active", "call", "c1"), 1500);
        eq(f.take(), "audio", "受け手: active で話し始める");
        ok(s.talking(), "受け手: 話している");
        s.msg(Json.obj("t", "ended", "call", "c1", "why", "end"), 60000);
        eq(f.take(), "audiostop close done:ended/end", "受け手: 回線の ended で終わる（音を止め線を閉じる）");
        ok(!slot.busy() && s.state() == RecvSession.St.DONE, "受け手: 終われば枠が空く");
        s.msg(ring("c3"), 61000);
        s.lost();
        s.tick(999999999L);
        ok(!s.cut(61000) && f.take().isEmpty(), "受け手: 終わった後は何も起きない");

        // 話している時に切る
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c4"), 0);
        s.answer(10);
        s.msg(Json.obj("t", "active", "call", "c4"), 20);
        f.take();
        ok(s.cut(5000), "受け手: 話している時の切るは効く");
        eq(f.take(), "audiostop send:hangup", "受け手: 話している時の切る＝音を止めて hangup");
        s.tick(5000 + RecvSession.CUT_MS - 1);
        eq(f.take(), "", "受け手: hangup の後の待ちの内は待つ");
        s.msg(Json.obj("t", "ended", "call", "c4", "why", "end"), 6000);
        eq(f.take(), "close done:ended/end", "受け手: hangup の後の ended で終わる");

        // 鳴っている時に断る
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c5"), 0);
        f.take();
        ok(s.cut(100), "受け手: 鳴っている時の切るは効く");
        eq(f.take(), "ringstop send:reject", "受け手: 鳴っている時の切る＝鳴り止んで reject");
        ok(!s.answer(200), "受け手: 断った後の出るは効かない");
        s.msg(Json.obj("t", "active", "call", "c5"), 300);
        eq(f.take(), "", "受け手: 断った後の active で話すに戻らない");
        s.msg(Json.obj("t", "ended", "call", "c5", "why", "rejected"), 400);
        eq(f.take(), "close done:ended/rejected", "受け手: 断った後の ended で終わる");

        // ほかが出た
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c6"), 0);
        f.take();
        s.msg(Json.obj("t", "taken", "call", "c6", "by", "pc"), 500);
        eq(f.take(), "ringstop close done:taken/pc", "受け手: taken で鳴り止む（ほかの端末が出た）");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c6b"), 0);
        f.take();
        s.msg(Json.obj("t", "taken", "call", "c6b", "by", "<x>"), 500);
        eq(f.take(), "ringstop close done:taken/end", "受け手: taken の知らない by は end");

        // 話している時に線が切れる
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c7"), 0);
        s.answer(10);
        s.msg(Json.obj("t", "active", "call", "c7"), 20);
        f.take();
        s.lost();
        eq(f.take(), "audiostop close done:lost/", "受け手: 話している時に線が切れたら音を止めて終わる");
        ok(!slot.busy(), "受け手: 切れても枠が空く");

        // 締め切り
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c8"), 100);
        f.take();
        s.tick(100 + RecvSession.RING_MS);
        eq(f.take(), "", "受け手: 鳴って 3 分の内は待つ");
        s.tick(100 + RecvSession.RING_MS + 1);
        eq(f.take(), "ringstop close done:timeout/ringing", "受け手: 鳴って 3 分出なければ片付ける");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c9"), 0);
        s.answer(1000);
        f.take();
        s.tick(1000 + RecvSession.ANSWER_MS + 1);
        eq(f.take(), "audiostop close done:timeout/answering", "受け手: 出た後 45 秒 active が来なければ片付ける（出た後なので audioStop も）");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c9b"), 0);
        s.answer(1000);
        f.take();
        s.msg(Json.obj("t", "ended", "call", "c9b", "why", "answer-failed"), 2000);
        eq(f.take(), "audiostop close done:ended/answer-failed", "受け手: 出た後 active の前に終わっても audioStop が来る");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c9c"), 0);
        s.answer(1000);
        f.take();
        s.lost();
        eq(f.take(), "audiostop close done:lost/", "受け手: 出た後 active の前に線が切れても audioStop が来る");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c10"), 0);
        s.cut(50);
        f.take();
        s.tick(50 + RecvSession.CUT_MS + 1);
        eq(f.take(), "close done:timeout/rejecting", "受け手: 断った後 10 秒 ended が来なければ片付ける");

        // 1度に1つ
        RRec fa = new RRec(), fb = new RRec();
        RecvSession a = new RecvSession(fa, slot, L, 0), b = new RecvSession(fb, slot, L.withRing(true), 0);
        a.msg(ring("d1"), 0);
        b.msg(ring("d2"), 10);
        eq(fb.take(), "send:no/busy close", "受け手: ほかの着信が鳴っている時の ring は busy で断る（画面には出さない）");
        ok(slot.current() == a && b.state() == RecvSession.St.DONE, "受け手: 先の着信はそのまま");
        fa.take();
        a.stop("quit");
        eq(fa.take(), "ringstop close done:stop/quit", "受け手: 外から止めても片付ける");

        // 鳴る前に終わる線（probe だけ・遅れて繋がった回線）
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.lost();
        eq(f.take(), "close", "受け手: 鳴る前に切れた線は画面に出さない");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(Json.obj("t", "taken", "call", "e1", "by", "end"), 0);
        eq(f.take(), "close", "受け手: 鳴る前の taken は閉じるだけ");

        // 名乗りが通って ring を待っている線も席を取る（2本目の回線の名乗りは busy）
        ok(!slot.busy(), "受け手の席: 始めは空き");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        ok(slot.busy() && slot.current() == null, "受け手の席: 名乗りの通った線が ring を待っている間も busy（current はまだ無い）");
        s.msg(ring("g1"), 10);
        ok(slot.busy() && slot.current() == s, "受け手の席: ring で current になる");
        s.lost();
        ok(!slot.busy(), "受け手の席: 終われば空く");

        // ring を待つ線の締め切り（ping・probe だけ流し続けても 10 秒で閉じて席を空ける）
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(Json.obj("t", "ping"), 5000);
        s.msg(Json.obj("t", "probe"), 9000);
        s.tick(RecvSession.NAMED_MS);
        eq(f.take(), "send:pong send:pong", "受け手の席: ring を待つ間は ping・probe に pong（10 秒の内は待つ）");
        s.tick(RecvSession.NAMED_MS + 1);
        eq(f.take(), "close", "受け手の席: 名乗りの後 10 秒 ring が来なければ閉じる（画面には出さない）");
        ok(!slot.busy() && s.state() == RecvSession.St.DONE, "受け手の席: その時に席が空く");

        // 名乗りの途中で前もって取る席（Book.seat → Slot.reserve）
        ok(slot.reserve() && slot.busy() && !slot.reserve(), "前もっての席: 取れば busy・2つ目は取れない");
        slot.release();
        ok(!slot.busy(), "前もっての席: 返せば空く");
        ok(slot.reserve(), "前もっての席: もう一度取れる");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        slot.release();   // 替わった後の release は何も外さない（RecvSession の席が残る）
        ok(slot.busy() && !slot.reserve(), "前もっての席: RecvSession を作ると、その線の席に替わる");
        s.lost();
        ok(!slot.busy(), "前もっての席: その線が終われば空く");
        RecvLink.Book plain = new RecvLink.Book() {
            boolean b;
            public String myName() { return "X"; }
            public Line find(String dev) { return null; }
            public boolean busy() { b = !b; return !b; }   // 1回目 false・2回目 true
            public boolean takeCode(String c) { return false; }
            public void add(Line l) { }
        };
        boolean s1 = plain.seat(), s2 = plain.seat();
        plain.unseat();
        ok(s1 && !s2, "Book の既定: seat は busy を見るだけ・unseat は何もしない（今の Android 側の実装がそのまま組める）");

        // Fx が例外を投げても、進み方は止まらず席が空く
        final List<String> tev = new ArrayList<>();
        RecvSession.Fx bad = new RecvSession.Fx() {
            public void send(Map<String, Object> m) { tev.add("send:" + Json.str(m, "t")); throw new SecurityException("試し"); }
            public void ring(String who, String line) { tev.add("ring"); throw new SecurityException("試し"); }
            public void ringStop() { tev.add("ringstop"); throw new SecurityException("試し"); }
            public void audioStart() { tev.add("audio"); throw new IllegalStateException("試し"); }
            public void audioStop() { tev.add("audiostop"); throw new IllegalStateException("試し"); }
            public void close() { tev.add("close"); throw new IllegalStateException("試し"); }
            public void done(String how, String why) { tev.add("done:" + how); throw new IllegalStateException("試し"); }
        };
        s = new RecvSession(bad, slot, L, 0);
        s.msg(ring("h1"), 0);
        boolean answered = s.answer(10);
        s.msg(Json.obj("t", "active", "call", "h1"), 20);
        s.lost();
        eq(String.join(" ", tev), "ring ringstop send:answer audio audiostop close done:lost", "受け手: Fx が例外を投げても1つずつ進む（鳴る→出る→話す→切れた）");
        ok(answered && !slot.busy() && s.state() == RecvSession.St.DONE, "受け手: Fx が例外を投げても終われば席が空く");

        // 鳴らす名前・終わりの訳は表示できる字だけ
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(Json.obj("t", "ring", "call", "k1", "name", " ‮悪\u0007意⁦の​名前\n"), 0);
        eq(f.take(), "ring:悪意の名前/回線の電話", "受け手: 鳴らす名前から制御の字・向きを変える字を除く");
        s.msg(Json.obj("t", "ended", "call", "k1", "why", "e‭n\u0000d"), 10);
        eq(f.take(), "ringstop close done:ended/end", "受け手: 終わりの訳からも除く");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(Json.obj("t", "ring", "call", "k2", "name", "‮\u0007"), 0);
        eq(f.take(), "ring:着信/回線の電話", "受け手: 何も残らなければ「着信」");
        s.lost();
        f.take();
        ok(Line.clean("ab😀c", 3).equals("ab😀") && Line.clean("\uD800x", 5).equals("x") && Line.clean(" a b", 5).equals("ab")
                && Line.clean(null, 5).isEmpty(), "字の掃除: 絵文字は残し・片割れ・区切りは除き・長さはコードポイントで切る");
    }

    // ---- 折り返す: 回線が通す番号の決まり（PROTOCOL-dial.md）

    static void dialRule() {
        String[][] pass = {
                {"09012345678", "09012345678"}, {"0312345678", "0312345678"}, {"0120123456", "0120123456"}, {"08001234567", "08001234567"},
                {"05012345678", "05012345678"}, {"0570123456", "0570123456"}, {"104", "104"}, {"117", "117"},
                {"115", "115"}, {"171", "171"}, {"177", "177"}, {"188", "188"}, {"189", "189"}, {"02012345678", "02012345678"},
                {"07012345678", "07012345678"}, {"0990123456", "0990123456"}, {"0180123456", "0180123456"}, {"0311123456", "0311123456"},
                {"18409012345678", "18409012345678"}, {"186-03-1234-5678", "1860312345678"},
                {"+81 90 1234 5678", "09012345678"}, {"+81 090-1234-5678", "09012345678"}, {"+810312345678", "0312345678"},
                {"(03) 1234-5678", "0312345678"}, {"090 1234 5678", "09012345678"}, {"184 +81 90-1234-5678", "18409012345678"}};
        for (String[] p : pass) {
            DialRule.Result r = DialRule.check(p[0]);
            ok(r.ok() && r.number.equals(p[1]) && r.why.isEmpty(), "番号: 通す " + p[0] + "（" + r + "）");
        }
        String[][] deny = {
                {"110", DialRule.EMERGENCY}, {"118", DialRule.EMERGENCY}, {"119", DialRule.EMERGENCY}, {"184110", DialRule.EMERGENCY},
                {"186119", DialRule.EMERGENCY}, {"184-118", DialRule.EMERGENCY}, {"112", DialRule.EMERGENCY}, {"184112", DialRule.EMERGENCY},
                {"+81110", DialRule.FORM}, {"1100", DialRule.FORM}, {"1190", DialRule.FORM}, {"1180", DialRule.FORM}, {"1101", DialRule.FORM},
                {"1120", DialRule.FORM}, {"100", DialRule.FORM}, {"113", DialRule.FORM}, {"1234", DialRule.FORM}, {"911", DialRule.FORM},
                {"+81901234567", DialRule.FORM}, {"0901234567", DialRule.FORM}, {"0801234567", DialRule.FORM}, {"03123456789", DialRule.FORM},
                {"01201234567", DialRule.FORM}, {"0570-1234-5678", DialRule.FORM}, {"080012345", DialRule.FORM},
                {"0000000000", DialRule.INTL}, {"1" + "​" + "10", DialRule.FORM},
                {"+1 212 555 0100", DialRule.INTL}, {"+44 20 7946 0000", DialRule.INTL}, {"0101234567890", DialRule.INTL}, {"010", DialRule.INTL},
                {"00101012125550100", DialRule.INTL}, {"0033123456789", DialRule.INTL}, {"184 010 1234 5678", DialRule.INTL},
                {"*21*09012345678#", DialRule.CODE}, {"#7119", DialRule.CODE}, {"090*1234", DialRule.CODE},
                {"12", DialRule.FORM}, {"0", DialRule.FORM}, {"090123456789012", DialRule.FORM}, {"031234567", DialRule.FORM},
                {"1234567", DialRule.FORM}, {"2345678", DialRule.FORM}, {"12345", DialRule.FORM}, {"0012", DialRule.INTL},
                {"09O12345678", DialRule.FORM}, {"abc", DialRule.FORM}, {"０９０１２３４５６７８", DialRule.FORM}, {"0312345678、123", DialRule.FORM},
                {"", DialRule.FORM}, {"184", DialRule.FORM}, {"+81", DialRule.FORM}, {"+", DialRule.INTL}};
        for (String[] p : deny) {
            DialRule.Result r = DialRule.check(p[0]);
            ok(!r.ok() && r.why.equals(p[1]) && r.number.isEmpty(), "番号: 断る " + p[0] + "（" + r + "・欲しい " + p[1] + "）");
        }
        ok(!DialRule.check(null).ok() && DialRule.check(null).why.equals(DialRule.FORM), "番号: null は形が違う");
        DialRule.Extra more = n -> n.equals("117");
        ok(DialRule.check("117", more).why.equals(DialRule.EMERGENCY) && DialRule.check("184117", more).why.equals(DialRule.EMERGENCY)
                && DialRule.check("104", more).ok(), "番号: 呼ぶ側の緊急の判定を重ねられる（184 を外した番号で見る）");
        ok(DialRule.check("0570-123-456").toll && DialRule.toll("0180123456") && DialRule.toll("0990123456") && DialRule.toll("1840570123456")
                && !DialRule.toll("0312345678") && !DialRule.toll("0570") && !DialRule.check("09012345678").toll, "番号: 通話料の一言が要る番号（0570・0180・0990）");
        DialRule.Result r = DialRule.check("090-1234-5678");
        ok(!r.toString().contains("09012345678") && !r.toString().contains("1234-5678") && r.toString().contains("5678") && r.tail().equals("下4桁 5678"),
                "番号: toString・記録には下4桁だけ（" + r + "）");

        DialRule.Rate rt = new DialRule.Rate();
        ok(rt.take("x", 0) && rt.take("x", 1000) && rt.take("x", 2000) && !rt.take("x", 3000), "回数: 1 分に 3 回まで");
        ok(rt.take("y", 3000), "回数: 受け手ごとに数える");
        ok(!rt.take("x", 59999) && rt.take("x", 60001) && !rt.take("x", 60002), "回数: 1 分を過ぎた分から数えなくなる");
        DialRule.Rate rh = new DialRule.Rate();
        boolean all = true;
        for (int i = 0; i < DialRule.Rate.PER_HOUR; i++) all &= rh.take("x", i * 61000L);
        ok(all && !rh.take("x", DialRule.Rate.PER_HOUR * 61000L), "回数: 1 時間に 20 回まで");
        ok(rh.take("x", 3600001L), "回数: 1 時間を過ぎた分から数えなくなる");
        DialRule.Rate rb = new DialRule.Rate();
        long T = 10_000_000_000L;
        boolean three = rb.take("a", T) && rb.take("a", T + 1) && rb.take("a", T + 2) && !rb.take("a", T + 3);
        ok(three && rb.take("a", T - 86_400_000L), "回数: 時計が戻ったら未来の記録は捨てる（1 日断られ続けない）");
        ok(Words.endedHead("山田").equals("通話が終わりました 山田") && Words.lingerHead("end", "山田").equals(Words.endedHead("山田"))
                && Words.lingerHead("missed", "山田").equals(Words.missedHead("山田")), "言葉: 話した後に残した時の見出し");

        // 画面の言葉
        ok(Words.missedHead("山田").equals("出られませんでした 山田") && Words.missedHead("").equals("出られませんでした") && Words.redialLeft(42).equals("折り返せます（あと 42 秒）")
                && Words.dialingTo("山田").equals("山田 へ発信中") && Words.byeText("other").equals("ほかの端末が折り返しました"), "言葉: 折り返しの画面");
        ok(Words.dialRefused("deny").equals("この端末からの発信は許されていません（回線の電話のつむぎで許してください）")
                && Words.dialRefused("rule").equals("この番号へは回線の電話機からかけてください")
                && Words.dialRefused(DialRule.EMERGENCY).equals("緊急の電話はこの回線の電話機からかけてください")
                && Words.dialRefused("busy").equals("回線が話し中です") && Words.dialRefused(DialRule.FORM).contains("市外局番"), "言葉: 折り返せない訳");
        ok(Words.dialEnded("no", "deny").equals(Words.dialRefused("deny")) && Words.dialEnded("ended", "busy-there").contains("話し中")
                && Words.dialEnded("ended", "end").equals("終わりました") && Words.dialEnded("bye", "other").equals("ほかの端末が折り返しました"), "言葉: 折り返しの終わり");
        ok(Words.outLine("Handset").equals("Handset から発信") && Words.outNote("Handset", "下4桁 5678").equals("Handset から 下4桁 5678 へ発信")
                && Words.tail4("09012345678").equals("下4桁 5678") && Words.tail4("104").isEmpty(), "言葉: 回線の「○○ から発信」・下4桁");
        boolean noPc = true;
        for (String w : new String[]{"deny", "rule", "busy", "gone", "rate", "fail", "x", DialRule.EMERGENCY, DialRule.INTL, DialRule.CODE, DialRule.FORM}) {
            if (Words.dialRefused(w).contains("PC") || Words.outRight(w).contains("PC")) noPc = false;
        }
        for (String w : new String[]{"other", "ring", "time", "x"}) if (Words.byeText(w).contains("PC")) noPc = false;
        for (String h : new String[]{"ended", "lost", "timeout", "stop"}) if (Words.dialEnded(h, "x").contains("PC")) noPc = false;
        ok(noPc && !Words.toll().contains("PC"),"言葉: 折り返しの言葉に「PC」を出さない");
    }

    // ---- 折り返す: 回線の進み方（Session の LINGER・DIAL・CALLING・OUT）

    /** 1台なら pc0、n 台なら全部 cb で鳴らして不在で終わり、残している所まで（lingerAt＝1000）。 */
    static Session lingered(Rec f, int pcs) {
        Session s = new Session(f, "L1", "山田", pcs, 0);
        s.callState(Session.RING, 0);
        for (int i = 0; i < pcs; i++) s.pcUp(i, true);
        s.callState(Session.IDLE, 1000);
        f.take();
        return s;
    }

    static Map<String, Object> dial(String call) {
        return Json.obj("t", "dial", "call", call);
    }

    static int count(String evs, String word) {
        int c = 0;
        for (String e : evs.split(" ")) if (e.equals(word)) c++;
        return c;
    }

    // ---- dumpsys telecom の読み（TelecomDump）と通話料の一言（toll）

    static String calls(TelecomDump d) {
        StringBuilder b = new StringBuilder(d.ok ? "ok" : "ng");
        for (String[] c : d.calls) b.append(' ').append(c[0]).append('=').append(c[1]);
        return b + (d.fg.isEmpty() ? "" : " fg=" + d.fg);
    }

    @SuppressWarnings("unchecked")
    static void telecomDump() {
        // AOSP（エミュレーターで見た形）: 見出し2字下げ・通話4字下げ
        String aosp = "CallsManager:\n  mCalls:\n    [Call id=TC@3, state=ACTIVE, tpac=ComponentInfo{x}, cnap=null, cnapp=1]\n"
                + "    [Call id=TC@4, state=RINGING, tpac=ComponentInfo{x}]\n  mCallAudioManager:\n    [Call id=TC@9, state=ACTIVE]\n"
                + "Foreground call:\n[Call id=TC@3, state=ACTIVE, tpac=x]\n";
        eq(calls(TelecomDump.parse(aosp)), "ok TC@3=ACTIVE TC@4=RINGING fg=TC@3", "telecom の読み: AOSP の形（次の見出しで止まる・前に立つ通話）");
        // 字下げ違い（深い・タブ・CRLF・見出しの後ろの空白）
        String deep = "    mCalls: \r\n        [Call id=TC@1, state=DIALING, tpac=x]\r\n\r\n        [Call id=TC@2, state=ON_HOLD]\r\n    mOther:\r\n";
        eq(calls(TelecomDump.parse(deep)), "ok TC@1=DIALING TC@2=ON_HOLD", "telecom の読み: 深い字下げ・CRLF・空行・見出しの後ろの空白");
        eq(calls(TelecomDump.parse("\tmCalls:\n\t\t[Call id=TC@5, state=ACTIVE]\n\tx:\n")), "ok TC@5=ACTIVE", "telecom の読み: タブの字下げ");
        eq(calls(TelecomDump.parse("  mCalls:\n  [Call id=TC@6, state=ACTIVE]\n  mNext:\n")), "ok TC@6=ACTIVE", "telecom の読み: 見出しと同じ字下げの [Call 行も拾う");
        eq(calls(TelecomDump.parse("Foreground call: [Call id=TC@7, state=ACTIVE]\n  mCalls:\n    [Call id=TC@7, state=ACTIVE]\n")),
                "ok TC@7=ACTIVE fg=TC@7", "telecom の読み: 前に立つ通話が同じ行");
        // 空の一覧（字だけでは本当に0件か分からない＝呼ぶ側が電話の様子と突き合わせる）
        eq(calls(TelecomDump.parse("  mCalls:\n  mCallAudioManager:\n")), "ok", "telecom の読み: 空の一覧は ok・0件");
        // 読めない形
        eq(calls(TelecomDump.parse("  mCalls:\n    [Call state=ACTIVE, tpac=x]\n")), "ng", "telecom の読み: 印の無い [Call 行は読めない");
        eq(calls(TelecomDump.parse("  mCalls:\n    [Call id=TC@8, tpac=x]\n")), "ng", "telecom の読み: 状態の無い [Call 行は読めない");
        eq(calls(TelecomDump.parse("Calls:\n    [Call id=TC@1, state=ACTIVE]\n")), "ng", "telecom の読み: mCalls の見出しが無い");
        eq(calls(TelecomDump.parse(null)), "ng", "telecom の読み: 字が無い");
        String sum = TelecomDump.parse(aosp).summary();
        ok(sum.equals("TC@3 ACTIVE TC@4 RINGING・前=TC@3") && TelecomDump.parse(null).summary().equals("読めない形"),
                "telecom の読み: 要約は印と状態だけ（" + sum + "）");
        // 応答の前の確かめ（0.5.6・監査 重要2）: Telecom の応答は前に立つ（先に鳴った）通話に出る＝ほかの通話（LINE など）も鳴っていて、覚えた着信が前に立つと言えない時は出ない
        List<String[]> lineOnly = TelecomDump.parse("  mCalls:\n    [Call id=TC@5, state=RINGING]\n").calls;
        List<String[]> both = TelecomDump.parse("  mCalls:\n    [Call id=TC@4, state=RINGING]\n    [Call id=TC@5, state=RINGING]\n").calls;
        List<String[]> gone = TelecomDump.parse("  mCalls:\n    [Call id=TC@4, state=DISCONNECTED]\n    [Call id=TC@5, state=RINGING]\n").calls;
        List<String[]> mineOnly = TelecomDump.parse("  mCalls:\n    [Call id=TC@4, state=RINGING]\n    [Call id=TC@3, state=ACTIVE]\n").calls;
        ok(TelecomDump.answerMisses(lineOnly, "TC@5", "TC@4") && TelecomDump.answerMisses(gone, "", "TC@4"),
                "応答の前: 覚えた着信が消えた・切れた後にほかの通話だけ鳴っている＝出ない");
        ok(TelecomDump.answerMisses(both, "TC@5", "TC@4") && TelecomDump.answerMisses(both, "", "TC@4"),
                "応答の前: 両方鳴っていて前に立つのがほかの通話・分からない＝出ない（先に鳴った LINE に出てしまう）");
        ok(!TelecomDump.answerMisses(both, "TC@4", "TC@4"), "応答の前: 両方鳴っていても前に立つのが覚えた着信＝出る");
        ok(!TelecomDump.answerMisses(mineOnly, "", "TC@4") && !TelecomDump.answerMisses(lineOnly, "", "TC@5"),
                "応答の前: 鳴っているのが覚えた着信だけ（ほかは話している等）＝今まで通り出る");
        ok(!TelecomDump.answerMisses(lineOnly, "", "") && !TelecomDump.answerMisses(lineOnly, "", null), "応答の前: 覚えられなかった＝今まで通り出る");
        ok(!TelecomDump.answerMisses(TelecomDump.parse("  mCalls:\n").calls, "", "TC@4"), "応答の前: 何も鳴っていない＝今まで通り（出ても何も起きない）");
        // 口の持ち主（0.5.6）: エミュレーター（Android 16）で見た形。SIM＝com.android.phone・transactional の通話の印は UUID
        String two = "  mCalls:\n"
                + "    [Call id=TC@10, state=RINGING, tpac=ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 1, UserHandle{0}, "
                + "cmgr=ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 1, UserHandle{0}, handle=tel:****, vidst=A]\n"
                + "    [Call id=2822ecdd-b95a-41da-8f20-c1513056919f, state=RINGING, tpac=ComponentInfo{jp.naver.line.android/jp.naver.line.android}, ***, UserHandle{0}, "
                + "cmgr=null, handle=sip:****, vidst=A]\n  mCallAudioManager:\n";
        TelecomDump d2 = TelecomDump.parse(two);
        ok(d2.ok && d2.calls.size() == 2 && "com.android.phone".equals(d2.calls.get(0)[2]) && "jp.naver.line.android".equals(d2.calls.get(1)[2])
                && "2822ecdd-b95a-41da-8f20-c1513056919f".equals(d2.calls.get(1)[0]), "telecom の読み: 口の持ち主（SIM・LINE）と UUID の印");
        ok(!TelecomDump.simRingingAlone(d2.calls), "SIM の口: LINE と SIM が両方鳴っている＝まだ渡さない（応答が先に鳴った LINE に出る）");
        ok(TelecomDump.simRingingAlone(TelecomDump.parse("  mCalls:\n    [Call id=TC@10, state=RINGING, tpac=ComponentInfo{com.android.phone/com.android.services.telephony.TelephonyConnectionService}, 1]\n"
                + "    [Call id=a-b, state=ACTIVE, tpac=ComponentInfo{jp.naver.line.android/jp.naver.line.android}, ***]\n").calls),
                "SIM の口: 鳴っているのは SIM だけ（LINE は話している・鳴り止んだ）＝渡す");
        ok(!TelecomDump.simRingingAlone(TelecomDump.parse("  mCalls:\n    [Call id=a-b, state=RINGING, tpac=ComponentInfo{jp.naver.line.android/jp.naver.line.android}, ***]\n").calls),
                "SIM の口: LINE だけ鳴っている＝SIM は鳴っていない");
        ok(!TelecomDump.simRingingAlone(TelecomDump.parse("  mCalls:\n    [Call id=TC@3, state=ACTIVE, tpac=ComponentInfo{com.android.phone/x}, 1]\n").calls)
                && !TelecomDump.simRingingAlone(TelecomDump.parse(aosp).calls), "SIM の口: SIM は話している・口の形が読めない＝鳴っているとは見ない");

        // toll: cb の時だけ ring に "toll":true（古い受け手は読み飛ばす）・受け手は覚える
        final List<Map<String, Object>> got = new ArrayList<>();
        Session.Fx fx = (Session.Fx) java.lang.reflect.Proxy.newProxyInstance(Session.Fx.class.getClassLoader(), new Class<?>[]{Session.Fx.class},
                (p, m, a) -> {
                    if (m.getName().equals("send")) got.add((Map<String, Object>) a[1]);
                    Class<?> r = m.getReturnType();
                    if (r == boolean.class) return Boolean.FALSE;
                    if (r == int.class) return (Object) 0;
                    if (r == long.class) return (Object) 0L;
                    return null;
                });
        Session s = new Session(fx, "t1", "山田", 3, 0);
        s.callState(Session.RING, 0);
        s.pcUp(0, true, true);
        s.pcUp(1, false, true);
        s.pcUp(2, true, false);
        ok(got.size() == 3 && Boolean.TRUE.equals(got.get(0).get("toll")) && Boolean.TRUE.equals(got.get(0).get("cb"))
                        && !got.get(1).containsKey("toll") && !got.get(1).containsKey("cb") && !got.get(2).containsKey("toll"),
                "通話料: cb の ring にだけ toll を付ける");
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true);
        RecvSession.Slot slot = new RecvSession.Slot();
        RecvSession r1 = new RecvSession(new RRec(), slot, L, 0);
        r1.msg(Json.obj("t", "ring", "call", "c1", "name", "山田", "cb", true, "toll", true), 0);
        ok(r1.cb() && r1.toll(), "通話料: 受け手は toll を覚える");
        RecvSession.Slot slot2 = new RecvSession.Slot();
        RecvSession r2 = new RecvSession(new RRec(), slot2, L, 0);
        r2.msg(Json.obj("t", "ring", "call", "c2", "name", "山田", "toll", true), 0);
        ok(!r2.cb() && !r2.toll(), "通話料: cb の無い ring の toll は無視");
        ok(DialRule.check("0570123456").toll && DialRule.check("0570123456").ok() && !DialRule.check("+12125550100").ok(),
                "通話料: 0570 は通して toll・国際は断る（ring に cb を付けない）");
    }

    /** 受け手の着信画面の判断（RingActivity が呼ぶ RingTap・0.5.19）: 閉じる秒数と［折り返す］の2回押し。 */
    static void ringTap() {
        ok(RingTap.closeMs(null) == 2500 && RingTap.closeMs("") == 2500 && RingTap.closeMs("終わりました") == 2500,
                "着信画面: 短い終わりの文は 2.5 秒で閉じる");
        ok(RingTap.closeMs("12345678901234") == 2500 && RingTap.closeMs("123456789012345") == 6000,
                "着信画面: 文の長さの境は 14 字までが短い・15 字から長い案内（6 秒）");
        ok(RingTap.closeMs("ビデオ通話です。回線の電話で出てください") == 6000, "着信画面: f7ring の案内は 6 秒");
        final long W = 3000, MIN = 400;
        RingTap t = new RingTap(W, MIN);
        ok(t.tap(10_000) == RingTap.IGNORED, "折り返し: 折り返し待ちの画面が出る前の押しは数えない");
        t.setBack(true, 10_000);
        ok(t.tap(10_000) == RingTap.IGNORED && t.tap(10_799) == RingTap.IGNORED && !t.armed(10_799),
                "折り返し: 出てから 0.8 秒（799ms まで）の押しは数えず構えない");
        ok(t.tap(10_800) == RingTap.ARMED && t.armed(10_800), "折り返し: 0.8 秒ちょうどの1回目で構える（発信しない）");
        t.setBack(true, 11_000);   // 描き直しても出た時刻は替わらず・構えも消えない
        ok(t.armed(11_000) && t.tap(11_100) == RingTap.EARLY && t.armed(11_100),
                "折り返し: 構えから 0.4 秒より早い2回目は数えず構えたまま");
        ok(t.tap(11_200) == RingTap.FIRE && !t.armed(11_200), "折り返し: 構えから 0.4 秒たった2回目で発信・構えは消える");
        ok(t.tap(11_300) == RingTap.ARMED, "折り返し: 発信の後の押しはまた1回目（構え直し）");
        ok(t.armed(11_300 + W - 1) && !t.armed(11_300 + W), "折り返し: 構えは 3 秒（2999ms まで）で解ける");
        ok(t.tap(11_300 + W) == RingTap.ARMED, "折り返し: 構えが解けた後の押しは構え直し（発信しない）");
        t.setBack(false, 20_000);
        ok(!t.armed(20_000) && t.tap(20_100) == RingTap.IGNORED, "折り返し: 折り返し待ちを離れたら構えも出た時刻も消える");
        t.setBack(true, 30_000);
        ok(t.tap(30_500) == RingTap.IGNORED && t.tap(30_900) == RingTap.ARMED, "折り返し: 戻った時は 0.8 秒を数え直す");
        t.reset();
        ok(!t.armed(30_900) && t.tap(30_950) == RingTap.IGNORED, "折り返し: 別の通話へ替わったら（reset）構えも消える");
    }

    static void sessionDial() {
        final int I = Session.IDLE, R = Session.RING, O = Session.OFFHOOK;
        final long KEEP = Session.KEEP_SEC * 1000L;
        // 不在: cb の受け手の線だけ残す
        Rec f = new Rec();
        Session s = new Session(f, "d1", "山田", 3, 0);
        s.callState(R, 100);
        s.pcUp(0, true);
        s.pcUp(1, false);
        s.pcUp(2, true);
        eq(f.take(), "guard send0:ring/cb send1:ring send2:ring/cb", "折り返し: cb の受け手にだけ ring に cb を付ける");
        s.callState(I, 20000);
        eq(f.take(), "send0:ended/missed/keep120 send1:ended/missed send2:ended/missed/keep120 stop close1 done:missed/-1",
                "折り返し: 不在なら cb の受け手に keep を付けて線を残す・ほかは今まで通り閉じる・係は戻す");
        ok(s.state() == Session.St.LINGER && s.lingering() && !s.hears(0) && !s.hears(2), "折り返し: 残している様子（話してはいない）");
        s.pcJson(0, Json.obj("t", "pong"), 21000);
        s.callState(I, 20000 + KEEP);
        eq(f.take(), "", "折り返し: 残している間は pong を受け、keep 秒の内は待つ");
        s.callState(I, 20000 + KEEP + 1);
        eq(f.take(), "send0:bye/time send2:bye/time close0 close2", "折り返し: keep 秒を過ぎたら bye time で閉じる");
        ok(s.state() == Session.St.DONE, "折り返し: 時間切れで終わり");

        // 話して終わった: 出ていた受け手だけ残す → 新しい着信で bye ring
        f = new Rec();
        s = new Session(f, "d2", "山田", 2, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcUp(1, true);
        s.pcMsg(1, "answer", 1000);
        s.callState(O, 1500);
        f.take();
        s.callState(I, 30000);
        eq(f.take(), "send1:ended/end/keep120 stop done:end/1", "折り返し: 話して終わったら出ていた受け手だけ残す");
        ok(s.lingering(), "折り返し: 話して終わった後も残している");
        f = new Rec();
        s = new Session(f, "d2b", "山田", 2, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcUp(1, true);
        s.pcMsg(0, "answer", 1000);
        s.callState(O, 1500);
        s.callState(I, 30000);
        f.take();
        ok(s.dropLinger("ring"), "折り返し: 残している時の dropLinger は効く");
        eq(f.take(), "send0:bye/ring close0", "折り返し: 新しい着信が来たら残した線を bye ring で閉じる");
        ok(s.state() == Session.St.DONE && !s.lingering() && !s.dropLinger("ring") && f.take().isEmpty(), "折り返し: 閉じた後は終わり（2回目は何もしない）");
        f = new Rec();
        s = new Session(f, "d2c", "山田", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        f.take();
        ok(!s.dropLinger("ring") && f.take().isEmpty() && s.state() == Session.St.RINGING, "折り返し: 鳴っている着信に dropLinger は効かない");

        // 残さない終わり方
        f = new Rec();
        s = new Session(f, "d3", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        f.take();
        s.pcMsg(0, "reject", 500);
        s.callState(I, 1000);
        eq(f.take(), "hangup send0:ended/rejected stop close0 done:rejected/-1", "折り返し: 受け手が断った着信は残さない");
        f = new Rec();
        s = new Session(f, "d4", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        f.take();
        s.callState(O, 2000);
        s.callState(I, 9000);
        eq(f.take(), "send0:taken/phone close0 audio-1 stop done:phone/-1", "折り返し: 電話機で出た着信は残さない");
        f = new Rec();
        s = new Session(f, "d4b", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        f.take();
        s.abort("stop");
        eq(f.take(), "send0:ended/stop stop close0 done:stop/-1", "折り返し: 打ち切りでは残さない");
        f = new Rec();
        s = new Session(f, "d4c", "着信", 2, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcUp(1, true);
        s.pcMsg(1, "answer", 500);
        f.take();
        s.callState(I, 2600);
        eq(f.take(), "send1:ended/gone/keep120 stop done:gone/1", "折り返し: 出る途中で相手が切った（gone）は残す（ほかの受け手は taken で閉じ済み）");
        f = new Rec();
        s = new Session(f, "d4d", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcMsg(0, "answer", 1000);
        f.take();
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS + 1);
        eq(f.take(), "send0:ended/answer-failed/keep120 stop done:answer-failed/0", "折り返し: 応答できなかった（answer-failed）も残す");
        s.pcJson(0, dial("d4d"), 1000 + Session.ANSWER_QUEUE_MS + 200);
        eq(f.take(), "send0:no/wait", "折り返し: 鳴っている時の answer-failed の直後の dial は、線を閉じずに no wait（電話はまだ鳴っている）");
        ok(s.lingering(), "折り返し: その後も残している");
        s.callState(I, 1000 + Session.ANSWER_QUEUE_MS + 300);
        s.pcJson(0, dial("d4d"), 1000 + Session.ANSWER_QUEUE_MS + 400);
        eq(f.take(), "want0", "折り返し: 電話が待ち受けに戻った後の dial は受ける（待ってもう一度）");
        f = new Rec();
        s = new Session(f, "d4e", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcMsg(0, "answer", 1000);
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS + 1);
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS + 300);
        f.take();
        s.pcJson(0, dial("d4e"), 1000 + Session.ANSWER_QUEUE_MS + 400);
        eq(f.take(), "send0:no/wait", "折り返し: 鳴り続けている間の dial も no wait");
        f = new Rec();
        s = new Session(f, "d4f", "着信", 2, 0);
        s.callState(R, 0);
        s.pcUp(0, true);
        s.pcUp(1, true);
        s.pcMsg(0, "answer", 1000);
        s.callState(R, 1000 + Session.ANSWER_QUEUE_MS + 1);
        s.callState(I, 1000 + Session.ANSWER_QUEUE_MS + 500);
        f.take();
        s.pcJson(0, dial("d4f"), 1000 + Session.ANSWER_QUEUE_MS + 600);
        eq(f.take(), "want0", "折り返し: answer-failed の後、電話が待ち受けに戻ってからの dial は受ける");
        f = new Rec();
        s = new Session(f, "d5", "着信", 1, 0);
        s.callState(R, 0);
        s.pcUp(0);
        f.take();
        s.callState(I, 20000);
        eq(f.take(), "send0:ended/missed stop close0 done:missed/-1", "折り返し: cb の無い受け手（版1の PC・印の無い相手）は今まで通り閉じる");
        ok(s.state() == Session.St.DONE, "折り返し: その時は残さず終わり");

        // 残した線で受ける物
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("x9"), 2000);
        eq(f.take(), "send0:no/gone close0", "折り返し: 印の違う dial は no gone で閉じる");
        ok(s.state() == Session.St.DONE, "折り返し: 最後の1本が閉じたら終わり");
        f = new Rec();
        s = lingered(f, 2);
        s.pcJson(0, Json.obj("t", "answer"), 2000);
        eq(f.take(), "close0", "折り返し: dial 以外の言葉は線を閉じる");
        s.pcMsg(1, "hangup", 2100);
        eq(f.take(), "close1", "折り返し: 残した線の hangup は通話を切らずに線を閉じる（新しい着信を断らない）");
        ok(s.state() == Session.St.DONE, "折り返し: 全部閉じたら終わり");
        f = new Rec();
        Session late = new Session(f, "L2", "山田", 2, 0);
        late.callState(R, 0);
        late.pcUp(0, true);
        late.callState(I, 1000);
        f.take();
        late.pcUp(1, true);
        eq(f.take(), "send1:taken/end close1", "折り返し: 残している間に遅れて繋がった受け手は鳴らさない");

        // 2台に残して片方が dial → 発信を出す時にもう片方へ bye other → 折り返しの進み方
        f = new Rec();
        StringBuilder life = new StringBuilder("guard stop ");   // lingered の分（着信の guard と audioStop）
        s = lingered(f, 2);
        s.pcJson(1, dial("L1"), 2000);
        String e1 = f.take();
        eq(e1, "want1", "折り返し: 1台の dial で呼ぶ側に頼みを渡す（ほかの残した線はまだ閉じない）");
        ok(s.state() == Session.St.DIAL && s.dialer() == 1 && !s.lingering(), "折り返し: 頼みの確かめを待つ（もう残しているだけではない＝新しい着信は取り次がない）");
        s.pcJson(0, dial("L1"), 2100);
        s.pcJson(0, Json.obj("t", "pong"), 2150);
        eq(f.take(), "send0:no/wait", "折り返し: 確かめ待ちの間のほかの線の dial は、線を閉じずに no wait");
        ok(!s.dialSent(2200), "折り返し: 確かめが済む前に発信しない");
        ok(s.dialGo("山田"), "折り返し: 確かめが通った");
        String e2 = f.take();
        eq(e2, "guard dial", "折り返し: 発信の前にもう一度係を外してから発信を頼む");
        ok(!s.dialGo("山田") && f.take().isEmpty(), "折り返し: 2回目の dialGo は効かない");
        ok(s.dialSent(3000), "折り返し: 発信する順番が来た");
        String e3 = f.take();
        eq(e3, "send0:bye/other close0 send1:dialing/山田", "折り返し: 発信を出す時に、ほかの残した線を bye other で閉じて dialing（相手の名前）");
        ok(s.state() == Session.St.CALLING && !s.dialSent(3100), "折り返し: 発信中（2回目の dialSent は false）");
        s.callState(I, 3000 + Session.DIAL_WAIT_MS);
        ok(f.take().isEmpty(), "折り返し: 発信から 10 秒の内は待つ");
        s.callState(O, 4000);
        String e4 = f.take();
        eq(e4, "audio1 send1:active", "折り返し: 通話の様子になったら音を始めて active");
        ok(s.state() == Session.St.OUT && s.hears(1) && !s.hears(0), "折り返し: 頼んだ受け手とだけ話す");
        s.dialState("alerting");
        s.dialState("x");
        eq(f.take(), "send1:state/alerting", "折り返し: 取れた細かい様子は state で送る（知らない字は捨てる）");
        s.pcJson(1, Json.obj("t", "hangup"), 5000);
        s.pcJson(0, Json.obj("t", "hangup"), 5000);
        eq(f.take(), "dropdial", "折り返し: 頼んだ受け手の hangup で、その発信だけを切る（着信の hangUp は使わない）");
        s.callState(I, 9000);
        String e5 = f.take();
        eq(e5, "send1:ended/end stop close1 ddone:end/1", "折り返し: 通話が終わったら ended・係を戻して線を閉じる（残さない）");
        life.append(e1).append(' ').append(e2).append(' ').append(e3).append(' ').append(e4).append(' ').append(e5);
        ok(count(life.toString(), "guard") == 2 && count(life.toString(), "stop") == 2, "折り返し: guard と audioStop は着信と折り返しで1回ずつの対");
        ok(s.state() == Session.St.DONE && !s.hears(1), "折り返し: 終わり");

        // no の各訳
        for (String why : new String[]{"deny", "rule", "busy", "gone", "rate", "fail"}) {
            f = new Rec();
            s = lingered(f, 1);
            s.pcJson(0, dial("L1"), 2000);
            f.take();
            ok(s.dialNo(why), "折り返し: dialNo " + why + " は効く");
            eq(f.take(), "send0:no/" + why + " close0 ddone:" + why + "/0", "折り返し: no " + why + " で線を閉じる（係には触らない）");
        }
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        f.take();
        ok(s.dialNo("fail"), "折り返し: 発信の前の失敗は dialNo fail");
        eq(f.take(), "send0:no/fail stop close0 ddone:fail/0", "折り返し: guard の後の no でも audioStop は来る");
        ok(!s.dialSent(3000) && !s.dialNo("fail"), "折り返し: その後の発信・dialNo は効かない");
        // 確かめの答えが来ない
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        s.callState(I, 2000 + Session.DIAL_ASK_MS);
        ok(f.take().isEmpty(), "折り返し: 確かめの待ちの内は待つ");
        s.callState(I, 2000 + Session.DIAL_ASK_MS + 1);
        eq(f.take(), "send0:no/fail close0 ddone:fail/0", "折り返し: 確かめの答えが来なければ no fail");
        // 発信から 10 秒通話の様子にならない
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        s.callState(I, 3000 + Session.DIAL_WAIT_MS + 1);
        eq(f.take(), "send0:ended/fail dropdial stop close0 ddone:fail/0", "折り返し: 発信から 10 秒通話の様子にならなければ ended fail（出した発信を切り・係を戻す）");
        // 電話が鳴っている（新しい着信）時の dial
        f = new Rec();
        s = lingered(f, 1);
        s.callState(R, 1500);
        s.pcJson(0, dial("L1"), 2000);
        eq(f.take(), "send0:no/wait", "折り返し: 電話が鳴っている・話している時の dial は、線を閉じずに no wait");
        ok(s.lingering(), "折り返し: その時も残している");
        // dial の後・発信の前の hangup
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        s.pcJson(0, Json.obj("t", "hangup"), 2500);
        eq(f.take(), "send0:ended/end close0 ddone:end/0", "折り返し: 発信の前の hangup は発信をやめる");
        ok(!s.dialGo("山田") && !s.dialSent(3000), "折り返し: やめた後の確かめ・発信は効かない");
        // 発信中の hangup → 通話の様子にならないまま 10 秒＝end
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        s.pcJson(0, Json.obj("t", "hangup"), 3500);
        eq(f.take(), "dropdial", "折り返し: 発信中の hangup で、その発信だけを切る");
        s.callState(I, 3000 + Session.DIAL_WAIT_MS + 1);
        eq(f.take(), "send0:ended/end stop close0 ddone:end/0", "折り返し: 切った発信は end で終わる");
        // 線が切れた
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        s.pcDown(0);
        eq(f.take(), "ddone:lost/0", "折り返し: 発信の前に線が切れたらやめる");
        ok(!s.dialGo("山田") && !s.dialSent(3000), "折り返し: その後は発信しない");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        s.pcDown(0);
        eq(f.take(), "dlost", "折り返し: 発信中に線が切れたら呼ぶ側へ知らせる（切るのは呼ぶ側）");
        s.callState(O, 4000);
        eq(f.take(), "audio-1", "折り返し: その後に通話になったら録音だけ");
        s.callState(I, 9000);
        eq(f.take(), "stop ddone:lost/0", "折り返し: 終われば係を戻す");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.callState(O, 4000);
        f.take();
        s.pcDown(0);
        eq(f.take(), "pclost dlost", "折り返し: 話している時に線が切れたら録音だけにして呼ぶ側へ知らせる");
        ok(!s.hears(0), "折り返し: 切れた受け手の音は受けない");
        s.callState(I, 9000);
        eq(f.take(), "stop ddone:lost/0", "折り返し: 通話が終われば係を戻す");
        // 終わりの訳・打ち切り
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.callState(O, 4000);
        f.take();
        s.outWhy("busy-there");
        s.callState(I, 6000);
        eq(f.take(), "send0:ended/busy-there stop close0 ddone:busy-there/0", "折り返し: 取れた終わりの訳を ended に載せる");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.callState(O, 4000);
        f.take();
        s.abort("stop");
        eq(f.take(), "send0:ended/stop dropdial stop close0 ddone:stop/0", "折り返し: 話している時の打ち切りは、その発信を切って係を戻す");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        s.abort("stop");
        eq(f.take(), "send0:ended/stop dropdial stop close0 ddone:stop/0", "折り返し: 発信中の打ち切りも、出した発信を切る");
        f = new Rec();
        s = lingered(f, 1);
        s.abort("stop");
        eq(f.take(), "send0:bye/stop close0", "折り返し: 残している時の打ち切りは bye で閉じる");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        s.abort("stop");
        eq(f.take(), "send0:no/fail close0 ddone:stop/0", "折り返し: 確かめ待ちの打ち切りは no fail");

        // 発信の直前まで電話の様子を見る（査読 2026-11-22 の致命2）
        for (int cs : new int[]{R, O}) {
            f = new Rec();
            s = lingered(f, 1);
            s.pcJson(0, dial("L1"), 2000);
            f.take();
            s.callState(cs, 2250);
            eq(f.take(), "send0:no/busy close0 ddone:busy/0", "折り返し: 確かめ待ちの間に電話が " + (cs == R ? "鳴った" : "話し始めた") + "ら no busy");
            ok(!s.dialGo("山田") && !s.dialSent(2500), "折り返し: その後は発信しない（" + cs + "）");
            f = new Rec();
            s = lingered(f, 1);
            s.pcJson(0, dial("L1"), 2000);
            s.dialGo("山田");
            f.take();
            s.callState(cs, 2250);
            ok(!s.dialSent(2300), "折り返し: 発信の準備の間に電話が鳴った・話し始めたら dialSent は false（" + cs + "）");
            eq(f.take(), "send0:no/busy stop close0 ddone:busy/0", "折り返し: その時も係を戻して no busy（" + cs + "）");
        }
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        s.callState(R, 3500);
        eq(f.take(), "send0:ended/busy dropdial stop close0 ddone:busy/0", "折り返し: 発信中に着信が鳴ったら、着信は断らずに出した発信だけ切って ended busy");
        ok(s.state() == Session.St.DONE, "折り返し: その時は終わり（鳴っている着信は今まで通り呼ぶ側が取り次ぐ）");
        // 線が切れて 10 秒で、出した発信を切る
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.callState(O, 4000);
        f.take();
        s.pcDown(0);
        s.callState(O, 5000);
        s.callState(O, 5000 + Session.DIAL_LOST_MS);
        eq(f.take(), "pclost dlost", "折り返し: 線が切れて 10 秒の内は切らない");
        s.callState(O, 5000 + Session.DIAL_LOST_MS + 1);
        s.callState(O, 5000 + Session.DIAL_LOST_MS + 500);
        eq(f.take(), "dropdial:lost", "折り返し: 線が切れて 10 秒で、出した発信を切る（1回だけ・線が切れた分と言って渡す）");
        s.callState(I, 20000);
        eq(f.take(), "stop ddone:lost/0", "折り返し: 切れた後に係を戻す");
        // 線が切れた後でも、新しい着信・時間切れで切る時は「線が切れた分」と言わない（監査 2026-11-23 #1＝そばで続けている見分けに入れない）
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.pcDown(0);
        s.callState(I, 3500);
        f.take();
        s.callState(R, 4000);
        ok(f.take().contains("dropdial ") && s.state() == Session.St.DONE, "折り返し: 線が切れた後の発信中に着信が鳴ったら、線が切れた分とは言わずに切る");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.pcDown(0);
        s.callState(I, 3500);
        f.take();
        ok(s.yieldRing() && f.take().contains("dropdial "), "折り返し: 線が切れた後に新しい着信へ譲る時も、線が切れた分とは言わずに切る");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.pcDown(0);
        s.callState(I, 8000);
        f.take();
        s.callState(I, 3000 + Session.DIAL_WAIT_MS + 1);
        String got1 = f.take();
        ok(got1.contains("dropdial ") && !got1.contains("dropdial:lost"), "折り返し: 線が切れた後の時間切れも、線が切れた分とは言わずに切る（" + got1 + "）");
        // 確かめ待ちでやめたら、ほかの残した線は残す（LINGER へ戻る）
        f = new Rec();
        s = lingered(f, 2);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        ok(s.dialNo("deny"), "折り返し: 許していない端末の dial");
        eq(f.take(), "send0:no/deny close0 ddone:deny/0", "折り返し: その線だけ no で閉じる");
        ok(s.lingering(), "折り返し: ほかの線が残っていれば残している様子へ戻る");
        s.pcJson(1, dial("L1"), 2500);
        eq(f.take(), "want1", "折り返し: 残っていた受け手は折り返しを頼める");
        // 同じ番号の pcUp（約束破り）は古い線を守る
        f = new Rec();
        s = lingered(f, 1);
        ok(!s.pcUp(0, true) && f.take().isEmpty() && s.lingering(), "折り返し: 残している線と同じ番号の pcUp は断る（古い線はそのまま）");
        s.pcJson(0, dial("L1"), 2000);
        eq(f.take(), "want0", "折り返し: 古い線の dial はそのまま受ける");
        f = new Rec();
        s = new Session(f, "d9", "着信", 1, 0);
        s.pcUp(0, true);
        f.take();
        ok(!s.pcUp(0, false) && f.take().isEmpty(), "折り返し: 鳴っている時の同じ番号の pcUp も断る（ring を2回送らない）");

        // 新しい着信へ譲る（yieldRing・査読 2026-11-22 の再検査）
        f = new Rec();
        s = lingered(f, 2);
        ok(s.yieldRing() && s.state() == Session.St.DONE, "譲る: 残している時は譲る");
        eq(f.take(), "send0:bye/ring send1:bye/ring close0 close1", "譲る: 残した線は bye ring で閉じる");
        ok(s.yieldRing() && f.take().isEmpty(), "譲る: 終わった Session は譲れる（何もしない）");
        f = new Rec();
        s = lingered(f, 2);
        s.pcJson(0, dial("L1"), 2000);
        f.take();
        ok(s.yieldRing(), "譲る: 確かめ待ちは譲る");
        eq(f.take(), "send0:no/busy send1:bye/ring close0 close1 ddone:busy/0", "譲る: 頼んだ受け手へ no busy・ほかは bye ring（発信は出していない＝切る物は無い）");
        f = new Rec();
        s = lingered(f, 2);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        f.take();
        ok(s.yieldRing(), "譲る: 発信の準備中も譲る");
        eq(f.take(), "send0:no/busy send1:bye/ring stop close0 close1 ddone:busy/0", "譲る: guard の後なら係も戻す");
        ok(!s.dialSent(2500), "譲る: その後に来た発信の順番は false");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        f.take();
        ok(s.yieldRing(), "譲る: 発信を出した直後（まだ通話の様子でない）も譲る");
        eq(f.take(), "send0:ended/busy dropdial stop close0 ddone:busy/0", "譲る: 出した発信だけ切って ended busy");
        f = new Rec();
        s = lingered(f, 1);
        s.pcJson(0, dial("L1"), 2000);
        s.dialGo("山田");
        s.dialSent(3000);
        s.callState(O, 4000);
        f.take();
        ok(!s.yieldRing() && f.take().isEmpty() && s.state() == Session.St.OUT, "譲る: 折り返しの通話中は譲らない（割り込みは取り次がない）");
        for (int k = 0; k < 4; k++) {
            f = new Rec();
            s = new Session(f, "y" + k, "着信", 1, 0);
            s.callState(R, 0);
            s.pcUp(0, true);
            if (k >= 1) s.pcMsg(0, "answer", 100);
            if (k >= 2) s.callState(O, 200);
            if (k == 3) s.pcDown(0);
            f.take();
            ok(!s.yieldRing() && f.take().isEmpty(), "譲る: 着信の取り次ぎ中（" + s.state() + "）は譲らない＝今まで通り busy");
        }
        f = new Rec();
        Session old = lingered(f, 1);
        old.pcJson(0, dial("L1"), 2000);
        f.take();
        Rec fn = new Rec();
        Session fresh = null;
        if (old.yieldRing()) {
            fresh = new Session(fn, "n1", "鈴木", 1, 2500);
            fresh.callState(R, 2600);
            fresh.pcUp(0, true);
        }
        ok(fresh != null, "譲る: 譲った後に新しい着信を始められる");
        eq(fn.take(), "guard send0:ring/cb", "譲る: 新しい着信は普通に鳴る");

        // 番号札（前の頼みの仕事が次の頼みの分で発信しない）
        f = new Rec();
        s = lingered(f, 2);
        s.pcJson(0, dial("L1"), 2000);
        long t1 = s.dialGoTicket("山田");
        ok(t1 > 0 && f.ticket == t1, "札: dialGoTicket は札を返し、Fx.dial にも同じ札が渡る");
        s.callState(R, 2250);
        s.callState(I, 2500);
        f.take();
        ok(s.lingering(), "札: 鳴ったので頼みは終わり、残りの線で残している様子へ戻る");
        s.pcJson(1, dial("L1"), 2600);
        long t2 = s.dialGoTicket("山田");
        ok(t2 > t1 && !s.dialSent(t1, 2700) && s.state() == Session.St.DIAL, "札: 前の頼みの札では発信しない");
        ok(s.dialSent(t2, 2800) && s.state() == Session.St.CALLING, "札: 今の頼みの札なら発信する");
        ok(!s.dialSent(t2, 2900) && !s.dialSent(0, 2900), "札: 2回目・札 0 は false");
        ok(s.dialGoTicket("x") == 0, "札: 待っていない時の dialGoTicket は 0");
    }

    // ---- 折り返す: 乱数で叩く（査読役 2026-11-22 の Probe を取り込んだ物・種は決め打ち）

    static final class G implements Session.Fx {
        final boolean[] open = new boolean[3], cbAt = new boolean[3];
        int guard, stop, dials, done, dialDone, wants, drops, cs = Session.IDLE;
        boolean wasLinger, sent;
        final List<String> bad = new ArrayList<>();

        void bad(String w) { if (!bad.contains(w)) bad.add(w); }

        public void send(int pc, Map<String, Object> m) {
            String t = Json.str(m, "t");
            if (!open[pc]) bad("閉じた線へ送った");
            if (!cbAt[pc] && (m.containsKey("keep") || m.containsKey("cb") || t.equals("bye") || t.equals("dialing") || t.equals("state") || t.equals("no")))
                bad("印の無い相手へ新しい言葉を送った");
        }

        public void closePc(int pc) { open[pc] = false; }
        public void guard() { guard++; }
        public void answer() { }
        public void hangUp() { if (wasLinger) bad("残した後に着信の hangUp を呼んだ"); }
        public void audioStart(int pc) { }
        public void audioPcLost() { }
        public void audioStop() { stop++; if (stop > guard) bad("guard より audioStop が多い"); }
        public void done(String why, int pc) { if (++done > 1) bad("着信の終わりの知らせが2回"); }
        public void wantDial(int pc) { wants++; }
        public void dial() { dials++; if (guard - stop != 1) bad("dial が guard の後でない"); }
        public void dropDial(boolean byLost) { drops++; if (!sent) bad("出していない発信を切った"); }
        public void dialDone(String why, int pc) { if (++dialDone > wants) bad("折り返しの終わりの知らせが頼みより多い"); }
    }

    static void lineFuzz() {
        java.util.Random r = new java.util.Random(7);
        String[] ts = {"answer", "reject", "hangup", "pong", "dial", "x"};
        List<String> bad = new ArrayList<>();
        int runs = 30000;
        for (int it = 0; it < runs; it++) {
            G f = new G();
            int pcs = 1 + r.nextInt(3);
            Session s = new Session(f, "c1", "x", pcs, 0);
            long now = 0;
            for (int k = 0; k < 25; k++) {
                now += r.nextInt(4) == 0 ? 3000 + r.nextInt(130000) : 250;
                int op = r.nextInt(14), i = r.nextInt(pcs);
                switch (op) {
                    case 13: {
                        Session.St before = s.state();
                        boolean y = s.yieldRing();
                        boolean keepOn = before == Session.St.OUT || before == Session.St.RINGING || before == Session.St.ANSWERING
                                || before == Session.St.BRIDGED || before == Session.St.SOLO;
                        if (y == keepOn) f.bad("yieldRing の答えが様子と合わない（" + before + "）");
                        if (y && s.state() != Session.St.DONE) f.bad("譲ったのに終わっていない");
                        break;
                    }
                    case 0: {
                        boolean c = r.nextBoolean();
                        if (f.open[i]) {
                            if (s.pcUp(i, c)) f.bad("同じ番号の2本目を受けた");
                        } else {
                            f.open[i] = true;
                            f.cbAt[i] = c;
                            s.pcUp(i, c);
                        }
                        break;
                    }
                    case 1: if (f.open[i]) { f.open[i] = false; s.pcDown(i); } break;
                    case 2: if (f.open[i]) s.pcJson(i, Json.obj("t", ts[r.nextInt(ts.length)], "call", r.nextInt(4) == 0 ? "c2" : "c1"), now); break;
                    case 3: case 4: case 5: f.cs = r.nextInt(3); s.callState(f.cs, now); break;
                    case 6: s.dialGo("w"); break;
                    case 7: s.dialNo("rate"); break;
                    case 8:
                        if (s.dialSent(now)) {
                            if (f.sent) f.bad("発信を2回出した");
                            if (f.cs != Session.IDLE) f.bad("待ち受けでない時に発信を出した");
                            if (f.guard - f.stop != 1) f.bad("発信が guard の後でない");
                            f.sent = true;
                        }
                        break;
                    case 9: if (r.nextInt(5) == 0) s.abort("stop"); break;
                    case 10: s.dropLinger("ring"); break;
                    case 11: s.answerSent(now); break;
                    default: s.dialState("alerting"); s.outWhy("noanswer"); break;
                }
                if (s.state() == Session.St.LINGER) f.wasLinger = true;
            }
            s.abort("end");
            if (s.state() != Session.St.DONE) f.bad("打ち切っても終わらない");
            if (f.guard != f.stop) f.bad("guard と audioStop の数が合わない");
            for (String b : f.bad) if (!bad.contains(b)) bad.add(b);
        }
        ok(bad.isEmpty(), "乱数（回線 " + runs + " 本）: guard と audioStop の対・終わりの知らせ・発信は1回で guard の後・待ち受けの時だけ・閉じた線へ送らない・"
                + "印の無い相手へ新しい言葉を送らない・残した後に着信の hangUp を呼ばない・譲る（yieldRing）の答え" + (bad.isEmpty() ? "" : "\n       崩れた: " + bad));
    }

    static final class RF implements RecvSession.Fx {
        int rings, ringStops, aStop, ends;
        public void send(Map<String, Object> m) { }
        public void ring(String who, String line) { rings++; }
        public void ringStop() { ringStops++; }
        public void audioStart() { }
        public void audioStop() { aStop++; }
        public void close() { }
        public void done(String how, String why) { ends++; }
        public void linger(String why, long sec) { }
        public void lingerEnd(String how, String why) { ends++; }
        public void dialEnd(String how, String why) { ends++; }
    }

    static void recvFuzz() {
        java.util.Random r = new java.util.Random(11);
        final Line ln = new Line("0123456789abcdef", FP, "回線の電話", true);
        String[] ts = {"ring", "active", "taken", "ended", "bye", "dialing", "no", "state", "ping", "x"};
        List<String> bad = new ArrayList<>();
        int runs = 20000;
        for (int it = 0; it < runs; it++) {
            RF f = new RF();
            RecvSession.Slot sl = new RecvSession.Slot();
            RecvSession s = new RecvSession(f, sl, ln, 0);
            long now = 0;
            int talks = 0;
            for (int k = 0; k < 20; k++) {
                now += r.nextInt(5) == 0 ? 5000 + r.nextInt(200000) : 300;
                int op = r.nextInt(8);
                if (op < 4) {
                    s.msg(Json.obj("t", ts[r.nextInt(ts.length)], "call", r.nextInt(5) == 0 ? "c2" : "c1", "why", r.nextBoolean() ? "end" : "wait", "keep", (long) (r.nextInt(3) * 60),
                            "cb", r.nextBoolean(), "s", "alerting", "name", "n"), now);
                } else if (op == 4) {
                    if (s.answer(now)) talks++;
                } else if (op == 5) {
                    if (s.redial(now)) talks++;
                } else if (op == 6) {
                    s.cut(now);
                } else {
                    s.tick(now);
                }
                if (f.aStop > talks) bad.add("audioStop が出る・折り返すより多い");
                if (s.state() == RecvSession.St.LINGER && sl.busy()) bad.add("残している間に席を取っている");
            }
            s.stop("end");
            if (f.aStop != talks) bad.add("audioStop と 出る・折り返す の数が合わない");
            if (f.rings != f.ringStops) bad.add("鳴る・鳴り止むの数が合わない");
            if (sl.busy()) bad.add("終わっても席が残る");
            if (f.ends > 1) bad.add("終わりの知らせが2回");
            if (bad.size() > 5) break;
        }
        ok(bad.isEmpty(), "乱数（受け手 " + runs + " 本）: audioStop の対・鳴り止む・席は残さない（残している間も取らない）・終わりの知らせは1回まで"
                + (bad.isEmpty() ? "" : "\n       崩れた: " + new java.util.LinkedHashSet<>(bad)));
    }

    // ---- 折り返す: 受け手の進み方（RecvSession の LINGER・DIAL・CALLING・OUT）

    static Map<String, Object> ringCb(String call) {
        return Json.obj("t", "ring", "call", call, "name", "山田", "cb", true);
    }

    static Map<String, Object> keepEnded(String call, String why) {
        return Json.obj("t", "ended", "call", call, "why", why, "keep", 120L);
    }

    /** cb で鳴って不在で終わり、残している所まで（at＝1000）。 */
    static RecvSession lingerR(RRec f, RecvSession.Slot slot, Line l, String call) {
        RecvSession s = new RecvSession(f, slot, l, 0);
        s.msg(ringCb(call), 0);
        s.msg(keepEnded(call, "missed"), 1000);
        f.take();
        return s;
    }

    static void recvDial() {
        final Line L = new Line("0123456789abcdef", FP, "回線の電話", true);
        RecvSession.Slot slot = new RecvSession.Slot();
        RRec f = new RRec();
        RecvSession s = new RecvSession(f, slot, L, 0);
        s.msg(ringCb("c1"), 0);
        eq(f.take(), "ring:山田/回線の電話/cb", "受け手の折り返し: ring の cb を Fx.ring へ伝える");
        ok(s.cb(), "受け手の折り返し: 折り返せる着信と覚える");
        s.msg(keepEnded("c1", "missed"), 1000);
        eq(f.take(), "ringstop linger:missed/120", "受け手の折り返し: keep つきの ended で鳴り止み「折り返せる」へ（線は閉じない）");
        ok(!slot.busy() && slot.current() == null && s.state() == RecvSession.St.LINGER && !s.talking(), "受け手の折り返し: 残している間は席が空く");
        ok(s.lingerLeft(1000) == 120 && s.lingerLeft(61000) == 60 && s.lingerLeft(999999) == 0, "受け手の折り返し: 残りの秒");
        s.msg(Json.obj("t", "ping"), 2000);
        eq(f.take(), "send:pong", "受け手の折り返し: 残している間も ping に pong");
        s.msg(Json.obj("t", "ended", "call", "c1", "why", "end"), 2100);
        s.msg(Json.obj("t", "taken", "call", "c1", "by", "pc"), 2200);
        s.msg(ringCb("c2"), 2300);
        eq(f.take(), "", "受け手の折り返し: 残している間の bye 以外は読み飛ばす");
        s.tick(1000 + 120000 + RecvSession.LINGER_SLACK_MS);
        eq(f.take(), "", "受け手の折り返し: keep＋5 秒の内は待つ");
        s.tick(1000 + 120000 + RecvSession.LINGER_SLACK_MS + 1);
        eq(f.take(), "close lingerend:timeout/linger", "受け手の折り返し: keep＋5 秒で自分から閉じる");
        ok(s.state() == RecvSession.St.DONE && !s.redial(200000), "受け手の折り返し: 閉じた後は折り返せない");

        f = new RRec();
        s = lingerR(f, slot, L, "c3");
        s.msg(Json.obj("t", "bye", "why", "other"), 2000);
        eq(f.take(), "close lingerend:bye/other", "受け手の折り返し: bye で閉じる（訳つき）");
        f = new RRec();
        s = lingerR(f, slot, L, "c4");
        s.lost();
        eq(f.take(), "close lingerend:lost/", "受け手の折り返し: 残している間に線が切れた");
        f = new RRec();
        s = lingerR(f, slot, L, "c4b");
        s.stop("quit");
        eq(f.take(), "close lingerend:stop/quit", "受け手の折り返し: 外から止めた");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ring("c5"), 0);
        s.msg(keepEnded("c5", "missed"), 1000);
        eq(f.take(), "ring:山田/回線の電話 ringstop close done:ended/missed", "受け手の折り返し: cb の無い着信の keep は聞かずに今まで通り閉じる");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ringCb("c6"), 0);
        s.answer(100);
        s.msg(Json.obj("t", "active", "call", "c6"), 200);
        f.take();
        s.msg(keepEnded("c6", "end"), 30000);
        eq(f.take(), "audiostop linger:end/120", "受け手の折り返し: 話して終わった後も残せる（音は止める）");
        s.stop("x");
        f.take();

        // 残している間に別の着信 → 席が取れる・折り返しは押せない
        f = new RRec();
        s = lingerR(f, slot, L, "c7");
        RRec f2 = new RRec();
        RecvSession s2 = new RecvSession(f2, slot, L, 3000);
        s2.msg(ring("c8"), 3100);
        eq(f2.take(), "ring:山田/回線の電話", "受け手の折り返し: 残している間の新しい着信は普通に鳴る");
        ok(slot.current() == s2, "受け手の折り返し: 新しい着信が席を取る");
        ok(!s.redial(4000) && f.take().isEmpty() && s.state() == RecvSession.St.LINGER, "受け手の折り返し: 別の着信が席を持っている間は［折り返す］は何もしない");
        s2.lost();
        f2.take();

        // 折り返しの進み方
        ok(s.redial(5000), "受け手の折り返し: 席が空けば［折り返す］が効く");
        eq(f.take(), "send:dial", "受け手の折り返し: dial を送る");
        ok(slot.busy() && slot.current() == s && s.state() == RecvSession.St.DIAL, "受け手の折り返し: 折り返しの間は席を取る");
        RecvSession s3 = new RecvSession(new RRec(), slot, L, 5100);
        s3.msg(ring("c9"), 5200);
        ok(s3.state() == RecvSession.St.DONE, "受け手の折り返し: 折り返しの間の着信は no busy");
        ok(!s.redial(5300), "受け手の折り返し: 2回目の［折り返す］は効かない");
        s.msg(Json.obj("t", "dialing", "call", "x9", "name", "別"), 5400);
        ok(f.take().isEmpty(), "受け手の折り返し: ほかの印の言葉は捨てる");
        s.msg(Json.obj("t", "dialing", "call", "c7", "name", "山田"), 6000);
        eq(f.take(), "dialing:山田", "受け手の折り返し: dialing（相手の名前）");
        s.msg(Json.obj("t", "state", "call", "c7", "s", "alerting"), 6500);
        s.msg(Json.obj("t", "state", "call", "c7", "s", "<x>"), 6600);
        eq(f.take(), "dstate:alerting", "受け手の折り返し: 細かい様子を Fx へ（知らない字は捨てる）");
        s.tick(6000 + RecvSession.CALLING_MS);
        ok(f.take().isEmpty(), "受け手の折り返し: dialing から 15 秒の内は待つ");
        s.msg(Json.obj("t", "active", "call", "c7"), 7000);
        eq(f.take(), "audio", "受け手の折り返し: active で話し始める");
        ok(s.talking() && s.state() == RecvSession.St.OUT, "受け手の折り返し: 折り返しの通話中（音の枠を受ける）");
        s.msg(Json.obj("t", "ended", "call", "c7", "why", "end"), 60000);
        eq(f.take(), "audiostop close dialend:ended/end", "受け手の折り返し: ended で終わる（audioStop・線を閉じる）");
        ok(!slot.busy() && s.state() == RecvSession.St.DONE, "受け手の折り返し: 終われば席が空く");

        // no・待ちの上限・切る
        f = new RRec();
        s = lingerR(f, slot, L, "e1");
        s.redial(2000);
        f.take();
        s.msg(Json.obj("t", "no", "why", "deny"), 2500);
        eq(f.take(), "audiostop close dialend:no/deny", "受け手の折り返し: no（訳）で終わる・audioStop は来る");
        f = new RRec();
        s = lingerR(f, slot, L, "e2");
        s.redial(2000);
        f.take();
        s.tick(2000 + RecvSession.DIAL_MS);
        ok(f.take().isEmpty(), "受け手の折り返し: dial から 10 秒の内は待つ");
        s.tick(2000 + RecvSession.DIAL_MS + 1);
        eq(f.take(), "audiostop close dialend:timeout/dial", "受け手の折り返し: dial から 10 秒で答えが無ければ片付ける");
        f = new RRec();
        s = lingerR(f, slot, L, "e3");
        s.redial(2000);
        s.msg(Json.obj("t", "dialing", "call", "e3", "name", "山田"), 3000);
        f.take();
        s.tick(3000 + RecvSession.CALLING_MS + 1);
        eq(f.take(), "audiostop close dialend:timeout/calling", "受け手の折り返し: dialing から 15 秒で active が無ければ片付ける");
        f = new RRec();
        s = lingerR(f, slot, L, "e4");
        s.redial(2000);
        s.msg(Json.obj("t", "dialing", "call", "e4", "name", "山田"), 3000);
        s.msg(Json.obj("t", "active", "call", "e4"), 4000);
        f.take();
        ok(s.cut(5000), "受け手の折り返し: 話している時の切るは効く");
        eq(f.take(), "audiostop send:hangup", "受け手の折り返し: 切る＝音を止めて hangup");
        s.msg(Json.obj("t", "ended", "call", "e4", "why", "end"), 5500);
        eq(f.take(), "close dialend:ended/end", "受け手の折り返し: hangup の後の ended で終わる");
        f = new RRec();
        s = lingerR(f, slot, L, "e5");
        s.redial(2000);
        f.take();
        ok(s.cut(2100), "受け手の折り返し: 発信の前の切るも効く");
        eq(f.take(), "audiostop send:hangup", "受け手の折り返し: 発信の前に切っても hangup");
        s.tick(2100 + RecvSession.CUT_MS + 1);
        eq(f.take(), "close dialend:timeout/hanging", "受け手の折り返し: hangup の後 10 秒で片付ける");
        f = new RRec();
        s = lingerR(f, slot, L, "e6");
        s.redial(2000);
        s.msg(Json.obj("t", "dialing", "call", "e6", "name", "山田"), 3000);
        s.msg(Json.obj("t", "active", "call", "e6"), 4000);
        f.take();
        s.lost();
        eq(f.take(), "audiostop close dialend:lost/", "受け手の折り返し: 話している時に線が切れても audioStop");
        ok(!slot.busy(), "受け手の折り返し: 切れても席が空く");

        // 折り返しの間は印のちょうど合う言葉だけ・断った後の keep は聞かない（査読 2026-11-22）
        f = new RRec();
        s = lingerR(f, slot, L, "e7");
        s.redial(2000);
        f.take();
        s.msg(Json.obj("t", "dialing", "name", "悪"), 2100);
        s.msg(Json.obj("t", "active"), 2200);
        s.msg(Json.obj("t", "ended", "why", "end"), 2300);
        ok(f.take().isEmpty() && s.state() == RecvSession.St.DIAL, "受け手の折り返し: 印（call）の無い dialing・active・ended は捨てる");
        s.msg(Json.obj("t", "dialing", "call", "e7", "name", "山田"), 2400);
        s.msg(Json.obj("t", "active", "call", "e7"), 2500);
        s.msg(Json.obj("t", "state", "s", "answered"), 2600);
        eq(f.take(), "dialing:山田 audio", "受け手の折り返し: 印の合う言葉は受ける（印の無い state は捨てる）");
        s.msg(Json.obj("t", "no", "why", "busy"), 2700);
        ok(f.take().isEmpty() && s.talking(), "受け手の折り返し: 通話中の no は効かない");
        s.msg(Json.obj("t", "ended", "call", "e7", "why", "end"), 3000);
        eq(f.take(), "audiostop close dialend:ended/end", "受け手の折り返し: 印の合う ended で終わる");
        f = new RRec();
        s = new RecvSession(f, slot, L, 0);
        s.msg(ringCb("e8"), 0);
        s.cut(100);
        f.take();
        s.msg(keepEnded("e8", "rejected"), 200);
        eq(f.take(), "close done:ended/rejected", "受け手の折り返し: 断った後の keep つき ended は残さない（今まで通り閉じる）");
        ok(!slot.busy(), "受け手の折り返し: その時も席が空く");

        // no wait＝線を閉じずに「折り返せる」へ戻る
        f = new RRec();
        s = lingerR(f, slot, L, "w1");
        s.redial(2000);
        f.take();
        s.msg(Json.obj("t", "no", "why", "wait"), 2500);
        eq(f.take(), "audiostop dialwait:missed/119", "受け手の折り返し: no wait で audioStop して「折り返せる」へ戻る（残りの秒はそのまま）");
        ok(s.state() == RecvSession.St.LINGER && !slot.busy() && s.lingerLeft(2500) == 119, "受け手の折り返し: 線は閉じず、席は空く");
        s.tick(1000 + 120000 + RecvSession.LINGER_SLACK_MS + 1);
        eq(f.take(), "close lingerend:timeout/linger", "受け手の折り返し: 残りの秒は最初の keep から数える");
        f = new RRec();
        s = lingerR(f, slot, L, "w2");
        s.redial(2000);
        s.msg(Json.obj("t", "no", "why", "wait"), 2500);
        f.take();
        ok(s.redial(3000), "受け手の折り返し: no wait の後にもう一度［折り返す］を押せる");
        eq(f.take(), "send:dial", "受け手の折り返し: もう一度 dial");
        s.msg(Json.obj("t", "no", "why", "deny"), 3500);
        eq(f.take(), "audiostop close dialend:no/deny", "受け手の折り返し: wait 以外の no は今まで通り閉じる（audioStop は押した回数だけ）");
        f = new RRec();
        s = lingerR(f, slot, L, "w3");
        s.redial(2000);
        s.msg(Json.obj("t", "no", "why", "wait"), 2500);
        f.take();
        s.msg(Json.obj("t", "bye", "why", "ring"), 2600);
        eq(f.take(), "close lingerend:bye/ring", "受け手の折り返し: 戻った後の bye は残している線の終わり");
        ok(Words.dialRefused("wait").contains("少し待って") && !Words.dialRefused("wait").contains("PC"), "言葉: no wait の言葉");
    }

    // ---- 中継ごしの通し（偽の中継・本物の中継の両方で流す）

    interface Cond {
        boolean ok();
    }

    static boolean waitFor(Cond c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.ok()) return true;
            Thread.sleep(20);
        }
        return c.ok();
    }

    static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        public void checkClientTrusted(X509Certificate[] c, String a) { }
        public void checkServerTrusted(X509Certificate[] c, String a) { }
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };

    static void sayLine(Socket s, String line) throws IOException {
        s.getOutputStream().write((line + "\n").getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
    }

    static String readLine(Socket s) throws IOException {
        StringBuilder b = new StringBuilder();
        InputStream in = s.getInputStream();
        while (true) {
            int c = in.read();
            if (c < 0) throw new IOException("閉じた");
            if (c == '\n') return b.toString();
            if (b.length() > 100) throw new IOException("長い");
            b.append((char) c);
        }
    }

    /** 偽の中継（試験の中だけ・Java）: 線の頭の A・D・J・W を読んでつなぐだけ（PROTOCOL-relay.md の最小）。 */
    static final class FakeRelay implements AutoCloseable {
        final ServerSocket ss;
        final Map<String, FWait> waits = new HashMap<>();
        final Map<String, FTun> tuns = new HashMap<>();
        volatile int ping = 300;
        volatile long offlineWaitMs = 300;   // 本物は 3 秒（試験を短くする）
        final AtomicInteger pongs = new AtomicInteger(), knocks = new AtomicInteger(), accepts = new AtomicInteger(), dials = new AtomicInteger();
        final AtomicInteger dropD = new AtomicInteger();   // 次の D をこの数だけ、答えずに切る（答えの前に線が切れた形）
        final AtomicInteger okClose = new AtomicInteger(), junk = new AtomicInteger();   // 次の D に OK だけ返して切る／読めない答えを返す
        volatile SelfCert silent;   // この証明書の fp への D には、中継が自分で受け手の役をして、握手だけして名乗りに答えない

        void serveSilent(Socket s, SelfCert sc) {
            try {
                sayLine(s, "OK");
                SSLSocket t = (SSLSocket) sc.server().getSocketFactory().createSocket(s, "x", s.getPort(), true);
                t.setUseClientMode(false);
                t.startHandshake();
                while (t.getInputStream().read() >= 0) { }
            } catch (Exception ignored) {
            } finally {
                try { s.close(); } catch (IOException ignored) { }
            }
        }

        static boolean take(AtomicInteger n) {
            return n.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0;
        }

        static final class FWait {
            final SSLSocket s;

            FWait(SSLSocket s) { this.s = s; }

            synchronized void send(Map<String, Object> m) throws IOException { Wire.writeJson(s.getOutputStream(), m); }

            void close() { try { s.close(); } catch (IOException ignored) { } }
        }

        static final class FTun {
            Socket j;
            boolean denied;

            synchronized void join(Socket s) { j = s; notifyAll(); }

            synchronized void deny() { denied = true; notifyAll(); }

            synchronized Socket await(long ms) throws InterruptedException {
                long end = System.currentTimeMillis() + ms;
                while (j == null && !denied && System.currentTimeMillis() < end) wait(Math.max(1, end - System.currentTimeMillis()));
                return j;
            }
        }

        FakeRelay() throws IOException {
            ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        final Socket s = ss.accept();
                        accepts.incrementAndGet();
                        Thread c = new Thread(() -> conn(s), "fake-relay-conn");
                        c.setDaemon(true);
                        c.start();
                    } catch (IOException e) {
                        // 閉じた
                    }
                }
            }, "fake-relay");
            t.setDaemon(true);
            t.start();
        }

        int port() { return ss.getLocalPort(); }

        void conn(Socket s) {
            boolean keep = false;
            try {
                s.setTcpNoDelay(true);
                s.setSoTimeout(5000);
                String head = readLine(s);
                if (head.equals("A")) {
                    attach(s);
                } else if (head.startsWith("D ")) {
                    dials.incrementAndGet();
                    SelfCert sc = silent;
                    if (take(dropD)) {
                        // 答えずに切る
                    } else if (sc != null && head.substring(2).equals(sc.fp())) {
                        keep = true;
                        serveSilent(s, sc);
                    } else if (take(okClose)) {
                        sayLine(s, "OK");   // OK の後すぐ切る（回線の TLS が通らない）
                    } else if (take(junk)) {
                        sayLine(s, "HUH");   // 読めない答え
                    } else {
                        keep = dial(s, head.substring(2));
                    }
                } else if (head.startsWith("J ")) {
                    FTun p;
                    synchronized (tuns) { p = tuns.remove(head.substring(2)); }
                    if (p == null) sayLine(s, "NO gone");
                    else {
                        p.join(s);
                        keep = true;   // 呼んだ側の糸が OK を返して素通しにする
                    }
                } else if (head.startsWith("W ")) {
                    boolean w;
                    synchronized (waits) { w = waits.containsKey(head.substring(2)); }
                    sayLine(s, w ? "OK" : "NO offline");
                }
            } catch (Exception e) {
                // 切る
            } finally {
                if (!keep) try { s.close(); } catch (IOException ignored) { }
            }
        }

        void attach(Socket s) throws Exception {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{TRUST_ALL}, null);
            SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, "relay", s.getPort(), true);
            t.setEnabledProtocols(new String[]{"TLSv1.3"});
            t.setUseClientMode(true);
            t.startHandshake();
            String fp = sha256(t.getSession().getPeerCertificates()[0].getEncoded());
            FWait w = new FWait(t);
            synchronized (waits) {
                FWait old = waits.put(fp, w);
                if (old != null) old.close();
                waits.notifyAll();
            }
            try {
                w.send(Json.obj("t", "hi", "v", 2L, "ping", (long) ping));
                t.setSoTimeout(0);
                InputStream in = t.getInputStream();
                while (true) {
                    Map<String, Object> m = Wire.read(in).json();
                    String k = Json.str(m, "t");
                    if (k.equals("pong")) pongs.incrementAndGet();
                    else if (k.equals("deny")) {
                        FTun p;
                        synchronized (tuns) { p = tuns.get(Json.str(m, "tun")); }
                        if (p != null) p.deny();
                    }
                }
            } finally {
                synchronized (waits) { if (waits.get(fp) == w) waits.remove(fp); }
                w.close();
            }
        }

        boolean dial(Socket s, String fp) throws Exception {
            FWait w;
            long end = System.currentTimeMillis() + offlineWaitMs;
            synchronized (waits) {
                while ((w = waits.get(fp)) == null && System.currentTimeMillis() < end) waits.wait(Math.max(1, end - System.currentTimeMillis()));
            }
            if (w == null) {
                sayLine(s, "NO offline");
                return false;
            }
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            String tun = Link.hex(b);
            FTun p = new FTun();
            synchronized (tuns) { tuns.put(tun, p); }
            knocks.incrementAndGet();
            w.send(Json.obj("t", "knock", "tun", tun));
            Socket j = p.await(10000);
            synchronized (tuns) { tuns.remove(tun); }
            if (j == null) {
                sayLine(s, p.denied ? "NO busy" : "NO timeout");
                return false;
            }
            try {
                sayLine(j, "OK");
                sayLine(s, "OK");
            } catch (IOException e) {
                try { j.close(); } catch (IOException ignored) { }
                throw e;
            }
            pipe(s, j);
            pipe(j, s);
            return true;
        }

        static void pipe(final Socket a, final Socket b) throws IOException {
            a.setSoTimeout(0);
            Thread t = new Thread(() -> {
                byte[] buf = new byte[8192];
                try {
                    InputStream in = a.getInputStream();
                    OutputStream out = b.getOutputStream();
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                } catch (IOException ignored) {
                } finally {
                    try { a.close(); } catch (IOException ignored) { }
                    try { b.close(); } catch (IOException ignored) { }
                }
            }, "fake-relay-pipe");
            t.setDaemon(true);
            t.start();
        }

        void pingAll() throws IOException {
            List<FWait> all;
            synchronized (waits) { all = new ArrayList<>(waits.values()); }
            for (FWait w : all) w.send(Json.obj("t", "ping"));
        }

        @Override public void close() throws IOException { ss.close(); }
    }

    /** 受け手の Android の代わり（Book・待ちの線・knock で素通しの線・着信の進み方・溜まり）。 */
    static final class RecvApp implements RecvLink.Book, RelayClient.Knock, AutoCloseable {
        final SelfCert me;
        final String[] hosts;
        final int port;
        final PairCode code = new PairCode();
        final RecvSession.Slot slot = new RecvSession.Slot();
        final List<Line> lines = new ArrayList<>();
        final List<String> ev = new ArrayList<>();
        final Jitter jit = new Jitter(1, 10);
        final AtomicInteger named = new AtomicInteger();
        final RecvLink.Gate gate = new RecvLink.Gate();
        volatile boolean deny, throwFx, ignoreSeat;
        /** 繋ぎ直しを待っている着信の印（試しで決める・null＝待っていない）。 */
        volatile String awaitCall;
        volatile Boolean seatedEarly;
        volatile RelayClient rc;
        volatile RecvLink link;
        volatile RecvSession last;
        int pos;

        RecvApp(SelfCert me, String[] hosts, int port) {
            this.me = me;
            this.hosts = hosts;
            this.port = port;
        }

        void start() {
            rc = new RelayClient(me, hosts, port, this);
            Thread t = new Thread(() -> {
                try {
                    rc.run(3000);
                    log("relay:closed");
                } catch (IOException e) {
                    log("relay:" + e.getClass().getSimpleName());
                }
            }, "recv-wait");
            t.setDaemon(true);
            t.start();
        }

        void log(String s) {
            synchronized (ev) {
                ev.add(s);
                ev.notifyAll();
            }
        }

        /** prefix で始まる次の出来事（前の位置から探す）。来なければ null。 */
        String await(String prefix, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            synchronized (ev) {
                while (true) {
                    for (int i = pos; i < ev.size(); i++) {
                        if (ev.get(i).startsWith(prefix)) {
                            pos = i + 1;
                            return ev.get(i);
                        }
                    }
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) return null;
                    ev.wait(left);
                }
            }
        }

        public String myName() { return "Handset"; }

        public synchronized Line find(String dev) {
            for (Line l : lines) if (l.dev.equals(dev)) return l;
            return null;
        }

        public boolean busy() { return !ignoreSeat && slot.busy(); }

        /** ok の前に席を取る（隙間を塞ぐ形＝Android 側の手本）。 */
        public boolean seat() { return ignoreSeat || slot.reserve(); }

        public void unseat() { if (!ignoreSeat) slot.release(); }

        public boolean awaiting(String call, Line line) { return awaitCall != null && awaitCall.equals(call); }

        public boolean takeCode(String c) { return code.take(c, System.currentTimeMillis()); }

        public synchronized void add(Line l) {
            lines.add(l);
            log("paired:" + l.name);
        }

        synchronized void setMe(String dev, String fp, boolean out) {
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).dev.equals(dev)) lines.set(i, lines.get(i).withMe(fp, out));
        }

        synchronized Line line0() {
            return lines.isEmpty() ? null : lines.get(0);
        }

        synchronized void setRing(boolean on) {
            for (int i = 0; i < lines.size(); i++) lines.set(i, lines.get(i).withRing(on));
        }

        void fxFail() {
            if (throwFx) throw new SecurityException("試し");
        }

        public void knock(final String host, final String tun) {
            log("knock");
            if (deny || !gate.enter()) {
                try { rc.deny(tun); } catch (IOException ignored) { }
                return;
            }
            Thread t = new Thread(() -> {
                RecvLink l0;
                try {
                    l0 = RecvLink.join(me, host, port, tun, this, 3000);
                } catch (RecvLink.Denied e) {
                    log("denied:" + e.why);
                    return;
                } catch (IOException e) {
                    log("join:" + e.getMessage());
                    return;
                } finally {
                    gate.leave();
                }
                serve(l0);
            }, "recv-join");
            t.setDaemon(true);
            t.start();
        }

        // ---- 0.5.9 ②: 直の口（Door）・繋ぎ方（試験の受け手は 127.0.0.1 で待ち、名乗る住所は adv）
        volatile Door door;
        volatile Door.Strikes strikes = new Door.Strikes();
        /** 口の試験の網の足し（null＝本番と同じ＝127.0.0.1 は LAN の口の網の外）。 */
        volatile boolean extraLocal = true;
        final RecvLink.Gate doorGate = new RecvLink.Gate();
        final AtomicInteger pressures = new AtomicInteger();
        volatile String adv = "172.16.10.52";

        int openDoor() throws IOException {
            door = new Door(Arrays.asList(new Door.Spot("127.0.0.1", false)), 0, (raw, peer) -> {
                RecvLink l0;
                try {
                    l0 = RecvLink.accept(me, raw, this, true);
                } catch (RecvLink.Denied e) {
                    log("denied:" + e.why + (e.named ? "/named" : ""));
                    return e.named;
                }
                log("direct-in");
                if (l0 != null) {
                    Thread t = new Thread(() -> serve(l0), "recv-direct");
                    t.setDaemon(true);
                    t.start();
                }
                return true;
            }, doorGate, strikes, extraLocal ? p -> p.equals("127.0.0.1") : null, new Door.Say() {
                public void say(String s) { log("door:" + s); }
                public void pressure(String why) { pressures.incrementAndGet(); log("pressure:" + why); }
            });
            return doorPort();
        }

        int doorPort() {
            return door == null ? 0 : door.boundPort();
        }

        void closeDoor() {
            Door d = door;
            door = null;
            if (d != null) d.close();
        }

        public synchronized Map<String, Object> okExtra(Line l) {
            Line now = find(l.dev);
            boolean d = now != null && now.direct;
            Map<String, Object> m = Json.obj("via", d ? "d" : "r");
            if (door != null) {
                m.put("h", adv);
                m.put("q", (long) doorPort());
            }
            return m;
        }

        final Map<String, String> kts = new java.util.concurrent.ConcurrentHashMap<>();   // 回線ごとの覚え（受け手の RecvStore と同じ決まり）

        public void peerTs(Line l, String kt) {
            String v = Door.shrinkTs(kt, "");   // RecvStore.setKnownTs と同じく Tailscale の住所だけ・並べ替える
            kts.put(l.dev, v);
            log("kt:" + v);
        }

        public void peerTsShrink(Line l, String allow) {
            String v = Door.keepOnly(kts.getOrDefault(l.dev, ""), allow);
            kts.put(l.dev, v);
            log("kt:" + v);
        }

        public synchronized void directSeen(Line l) {
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).dev.equals(l.dev) && lines.get(i).unsure) lines.set(i, lines.get(i).withUnsure(false));
            log("seen:" + l.name);
        }

        synchronized Map<String, Object> via(String dev, boolean d) {
            if (d && door == null) return Json.obj("t", "via", "ok", false, "why", "net");
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).dev.equals(dev)) lines.set(i, lines.get(i).withDirect(d));
            Map<String, Object> m = Json.obj("t", "via", "ok", true, "via", d ? "d" : "r");
            if (door != null) {
                m.put("h", adv);
                m.put("q", (long) doorPort());
            }
            log("via:" + (d ? "d" : "r"));
            return m;
        }

        void serve(final RecvLink l0) {
            {
                final RecvLink l = l0;
                if (l == null) return;
                link = l;
                if (!ignoreSeat) seatedEarly = slot.busy();   // RecvSession を作る前＝join の中で取った席
                RecvSession s = new RecvSession(new RecvSession.Fx() {
                    public void send(Map<String, Object> m) { l.send(m); fxFail(); }
                    public void ring(String who, String line) { log("ring:" + who); fxFail(); }
                    public void ringStop() { log("ringstop"); fxFail(); }
                    public void audioStart() { log("audio"); fxFail(); }
                    public void audioStop() { log("audiostop"); fxFail(); }
                    public void close() { l.close(); fxFail(); }
                    public void done(String how, String why) { log("done:" + how + "/" + why); fxFail(); }
                    public void ring(String who, String line, boolean cb) { log("ring:" + who + (cb ? "/cb" : "")); fxFail(); }
                    public void linger(String why, long sec) { log("linger:" + why + "/" + sec); fxFail(); }
                    public void lingerEnd(String how, String why) { log("lingerend:" + how + "/" + why); fxFail(); }
                    public void dialing(String who) { log("dialing:" + who); fxFail(); }
                    public void dialEnd(String how, String why) { log("dialend:" + how + "/" + why); fxFail(); }
                    public void me(String fp, boolean out) { setMe(l.line.dev, fp, out); log("me:" + out); }
                    public Map<String, Object> via(boolean d) { return RecvApp.this.via(l.line.dev, d); }
                }, slot, l.line, System.currentTimeMillis());
                last = s;
                named.incrementAndGet();
                log("named:" + l.line.name);   // 席に座った後で知らせる（試験が次の名乗りを出す前に席が埋まっている）
                s.run(l, jit);
            }
        }

        @Override public void close() { if (rc != null) rc.close(); closeDoor(); }
    }

    /**
     * 回線の係の代わり（BridgeService の pcLoop と Hands の小さな写し）: Session を本物の Link で動かす。電話の様子は試験が callState で渡す。
     * 受け手が折り返しを頼んだら、別の糸で dialGo → dialSent（Android 側の手本の順）。
     */
    static final class LineRig implements Session.Fx {
        final List<String> ev = new ArrayList<>();
        final Link[] links;
        final Session s;
        final AtomicInteger heard = new AtomicInteger();
        int pos;

        LineRig(String call, String name, Pc... pcs) {
            links = new Link[pcs.length];
            s = new Session(this, call, name, pcs.length, System.currentTimeMillis());
            for (int i = 0; i < pcs.length; i++) {
                final int idx = i;
                final Pc pc = pcs[i];
                Thread t = new Thread(() -> run(idx, pc), "rig-pc" + i);
                t.setDaemon(true);
                t.start();
            }
        }

        void run(int i, Pc pc) {
            Link l = null;
            try {
                l = Link.connect(pc, "回線の電話", 3000);
                synchronized (links) { links[i] = l; }
                log("up" + i + (l.cb() ? "/cb" : ""));
                s.pcUp(i, l.cb());
                while (!l.isClosed() && s.state() != Session.St.DONE) {
                    Wire.Frame f = l.read(15000);
                    if (f.type == Wire.AUDIO) {
                        if (s.hears(i)) heard.incrementAndGet();
                    } else {
                        s.pcJson(i, f.json(), System.currentTimeMillis());
                    }
                }
            } catch (IOException e) {
                // 切れた・閉じた
            } finally {
                if (l != null) l.close();
                s.pcDown(i);
            }
        }

        Link link(int i) {
            synchronized (links) { return links[i]; }
        }

        void log(String x) {
            synchronized (ev) {
                ev.add(x);
                ev.notifyAll();
            }
        }

        String await(String prefix, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            synchronized (ev) {
                while (true) {
                    for (int i = pos; i < ev.size(); i++) {
                        if (ev.get(i).startsWith(prefix)) {
                            pos = i + 1;
                            return ev.get(i);
                        }
                    }
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) return null;
                    ev.wait(left);
                }
            }
        }

        String all() {
            synchronized (ev) { return String.join(" ", ev); }
        }

        public void send(int pc, Map<String, Object> m) {
            Link l = link(pc);
            log("send" + pc + ":" + Json.str(m, "t"));
            if (l == null) return;
            try {
                l.send(m);
            } catch (IOException e) {
                l.close();
            }
        }

        public void closePc(int pc) {
            Link l = link(pc);
            log("close" + pc);
            if (l != null) l.close();
        }

        public void guard() { log("guard"); }
        public void answer() { log("answer"); }
        public void hangUp() { log("hangup"); }
        public void audioStart(int pc) { log("audio" + pc); }
        public void audioPcLost() { log("pclost"); }
        public void audioStop() { log("stop"); }
        public void done(String why, int pc) { log("done:" + why + "/" + pc); }

        public void wantDial(int pc) {
            log("want" + pc);
            Thread t = new Thread(() -> s.dialGo("山田"), "rig-ask");
            t.setDaemon(true);
            t.start();
        }

        public void dial() {
            log("dial");
            Thread t = new Thread(() -> { if (s.dialSent(System.currentTimeMillis())) log("dialed"); }, "rig-dial");
            t.setDaemon(true);
            t.start();
        }

        public void dialLost() { log("dlost"); }
        public void dropDial(boolean byLost) { log("dropdial"); }
        public void dialDone(String why, int pc) { log("ddone:" + why + "/" + pc); }
    }

    /** 中継ごしの折り返しの通し（偽の中継・本物の TLS）。今の取り次ぎを壊していない事（残している間の新しい着信が普通に鳴る）も見る。 */
    static void dialFlow(String tag, RecvApp app, Pc pp) throws Exception {
        // 着信 → 出ないで相手が切る（missed）→ 残る → 受け手が dial → dialing → active → 音が両方向 → ended
        LineRig rig = new LineRig("cb1", "山田", pp);
        ok("up0/cb".equals(rig.await("up0", 5000)), tag + "折り返し: 両方に印があれば折り返せる受け手として繋がる");
        ok("ring:山田/cb".equals(app.await("ring:", 3000)), tag + "折り返し: ring の cb が受け手に届く");
        ok(app.link != null && app.link.cb(), tag + "折り返し: 受け手は回線の hello の cap を覚えた");
        rig.s.callState(Session.RING, System.currentTimeMillis());
        rig.s.callState(Session.IDLE, System.currentTimeMillis());
        ok("linger:missed/120".equals(app.await("linger:", 3000)), tag + "折り返し: 不在の ended に keep が付き、受け手は「折り返せる」へ");
        ok(waitFor(() -> !app.slot.busy(), 2000) && rig.s.lingering(), tag + "折り返し: 残している間は両側とも話し中に数えない");
        RecvSession rs = app.last;
        ok(rs != null && rs.state() == RecvSession.St.LINGER && !rig.link(0).isClosed(), tag + "折り返し: 線は閉じずに残っている");
        long g0 = app.jit.got();
        ok(rs != null && rs.redial(System.currentTimeMillis()), tag + "折り返し: 受け手で［折り返す］");
        ok("dialing:山田".equals(app.await("dialing:", 3000)) && rig.await("dialed", 3000) != null, tag + "折り返し: 回線が確かめて発信し、受け手に dialing が届く");
        ok(rig.s.state() == Session.St.CALLING, tag + "折り返し: 回線は発信中");
        rig.s.callState(Session.OFFHOOK, System.currentTimeMillis());
        ok("audio".equals(app.await("audio", 3000)), tag + "折り返し: 通話の様子になったら active で受け手が話し始める");
        rig.link(0).sendAudio(fr(0x33));
        ok(waitFor(() -> app.jit.got() > g0, 3000), tag + "折り返し: 相手の声が受け手へ届く");
        app.link.sendAudio(fr(0x44));
        ok(waitFor(() -> rig.heard.get() >= 1, 3000), tag + "折り返し: 受け手の声が回線へ届く");
        rig.s.callState(Session.IDLE, System.currentTimeMillis());
        ok("audiostop".equals(app.await("audiostop", 3000)) && "dialend:ended/end".equals(app.await("dialend:", 3000)), tag + "折り返し: ended で受け手は audioStop して終わる");
        ok("ddone:end/0".equals(rig.await("ddone:", 3000)), tag + "折り返し: 回線の折り返しも終わる");
        String life = rig.all();
        ok(count(life, "guard") == 2 && count(life, "stop") == 2, tag + "折り返し: 回線の guard と audioStop は着信と折り返しで1回ずつ（" + life + "）");
        ok(waitFor(() -> !app.slot.busy(), 2000) && waitFor(() -> rig.link(0).isClosed(), 2000), tag + "折り返し: 終われば席が空き、線は閉じる");

        // 残している間に新しい着信 → bye ring の後に新しい ring が普通に届く
        LineRig rig2 = new LineRig("cb2", "佐藤", pp);
        ok("ring:佐藤/cb".equals(app.await("ring:", 3000)), tag + "残す: 2つ目の着信が鳴る");
        rig2.s.callState(Session.RING, System.currentTimeMillis());
        rig2.s.callState(Session.IDLE, System.currentTimeMillis());
        ok("linger:missed/120".equals(app.await("linger:", 3000)), tag + "残す: 不在で残る");
        ok(rig2.s.dropLinger("ring") && rig2.s.state() == Session.St.DONE, tag + "残す: 新しい着信の頭で、残している線を閉じる（もう話し中ではない）");
        ok("lingerend:bye/ring".equals(app.await("lingerend:", 3000)), tag + "残す: 受け手に bye ring が届き、［折り返す］を消す");
        LineRig rig3 = new LineRig("cb3", "鈴木", pp);
        ok("ring:鈴木/cb".equals(app.await("ring:", 3000)), tag + "残す: bye ring の後の新しい着信は普通に鳴る（今の取り次ぎを壊していない）");
        rig3.s.callState(Session.RING, System.currentTimeMillis());
        rig3.s.callState(Session.OFFHOOK, System.currentTimeMillis());
        ok("done:taken/phone".equals(app.await("done:", 3000)), tag + "残す: 新しい着信は電話機で出れば今まで通り鳴り止む");
        rig3.s.callState(Session.IDLE, System.currentTimeMillis());
        ok(rig3.s.state() == Session.St.DONE && !rig3.s.lingering(), tag + "残す: 電話機で出た着信は残さない");
        ok(waitFor(() -> !app.slot.busy(), 3000), tag + "残す: 全部終われば席が空く");

        // 発信を出した直後に新しい着信 → 譲る（出した発信だけ切って ended busy）→ 新しい ring が普通に届く
        LineRig rig4 = new LineRig("cb4", "高橋", pp);
        ok("ring:高橋/cb".equals(app.await("ring:", 3000)), tag + "譲る: 着信が鳴る");
        rig4.s.callState(Session.RING, System.currentTimeMillis());
        rig4.s.callState(Session.IDLE, System.currentTimeMillis());
        ok("linger:missed/120".equals(app.await("linger:", 3000)), tag + "譲る: 不在で残る");
        RecvSession rs4 = app.last;
        ok(rs4 != null && rs4.redial(System.currentTimeMillis()) && rig4.await("dialed", 3000) != null, tag + "譲る: 受け手が折り返し、回線が発信を出した");
        ok(rig4.s.yieldRing() && rig4.s.state() == Session.St.DONE, tag + "譲る: 発信直後の新しい着信には譲る");
        ok("dropdial".equals(rig4.await("dropdial", 3000)), tag + "譲る: 出した発信だけ切る");
        ok("audiostop".equals(app.await("audiostop", 3000)) && "dialend:ended/busy".equals(app.await("dialend:", 3000)), tag + "譲る: 受け手は ended busy で終わる");
        LineRig rig5 = new LineRig("cb5", "伊藤", pp);
        ok("ring:伊藤/cb".equals(app.await("ring:", 3000)), tag + "譲る: 譲った後の新しい着信は普通に鳴る");
        rig5.s.callState(Session.RING, System.currentTimeMillis());
        rig5.s.callState(Session.OFFHOOK, System.currentTimeMillis());
        ok("done:taken/phone".equals(app.await("done:", 3000)), tag + "譲る: 新しい着信は電話機で出れば鳴り止む");
        rig5.s.callState(Session.IDLE, System.currentTimeMillis());
        ok(waitFor(() -> !app.slot.busy(), 3000), tag + "譲る: 全部終われば席が空く");
    }

    /**
     * 回線の待ち（0.4b）の代わり: 回線の証明書で中継に A で待ち、knock が来たら Link.join で入って Session.out を回す
     * （BridgeService の outLine と LineWait の小さな写し）。mode＝"good"（普通）／"nofor"（for の無い hello を送る悪い回線）。
     */
    static final class F7Wait implements RelayClient.Knock, Session.Fx, AutoCloseable {
        final SelfCert me = SelfCert.make();
        final List<String> ev = new ArrayList<>();
        final List<Pc> receivers;
        final String[] hosts;
        final int port;
        final AtomicInteger heard = new AtomicInteger();
        volatile RelayClient rc;
        volatile Session s;
        volatile Link link;
        volatile String mode = "good";
        volatile String wantNum = "", wantCall = "";
        int pos;

        F7Wait(List<Pc> receivers, String[] hosts, int port) throws Exception {
            this.receivers = receivers;
            this.hosts = hosts;
            this.port = port;
        }

        void start() {
            rc = new RelayClient(me, hosts, port, this);
            Thread t = new Thread(() -> {
                try {
                    rc.run(3000);
                } catch (IOException ignored) {
                }
            }, "f7-wait");
            t.setDaemon(true);
            t.start();
        }

        void log(String x) {
            synchronized (ev) {
                ev.add(x);
                ev.notifyAll();
            }
        }

        String await(String prefix, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            synchronized (ev) {
                while (true) {
                    for (int i = pos; i < ev.size(); i++) {
                        if (ev.get(i).startsWith(prefix)) {
                            pos = i + 1;
                            return ev.get(i);
                        }
                    }
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) return null;
                    ev.wait(left);
                }
            }
        }

        public void knock(String host, String tun) {
            log("knock");
            Thread t = new Thread(() -> {
                if (mode.equals("nofor")) {
                    try (Socket raw = new Socket("127.0.0.1", port)) {
                        raw.setSoTimeout(5000);
                        sayLine(raw, "J " + tun);
                        if (!readLine(raw).equals("OK")) return;
                        SSLContext c = SSLContext.getInstance("TLS");
                        c.init(null, new TrustManager[]{TRUST_ALL}, null);
                        SSLSocket ts = (SSLSocket) c.getSocketFactory().createSocket(raw, "x", port, true);
                        ts.setUseClientMode(true);
                        ts.startHandshake();
                        Pc p = receivers.get(0);
                        Wire.writeJson(ts.getOutputStream(), Json.obj("t", "hello", "v", 1L, "dev", p.dev, "token", p.token, "cap", "cb out"));
                        Map<String, Object> a = Wire.read(ts.getInputStream()).json();
                        log("raw:" + Json.str(a, "t") + "/" + Json.str(a, "why"));
                    } catch (Exception e) {
                        log("raw:err");
                    }
                    return;
                }
                Link l;
                try {
                    l = Link.join(receivers, host, port, tun, 3000);
                } catch (IOException e) {
                    log("join:" + e.getMessage());
                    return;
                }
                link = l;
                Session ss = Session.out(this, System.currentTimeMillis());
                s = ss;
                log("joined:" + l.pc.name + (l.out() ? "/out" : ""));
                try {
                    while (!l.isClosed() && ss.state() != Session.St.DONE) {
                        Wire.Frame f = l.read(15000);
                        if (f.type == Wire.AUDIO) {
                            if (ss.hears(0)) heard.incrementAndGet();
                        } else {
                            ss.pcJson(0, f.json(), System.currentTimeMillis());
                        }
                    }
                } catch (IOException e) {
                    // 切れた
                } finally {
                    l.close();
                    ss.pcDown(0);
                }
            }, "f7-join");
            t.setDaemon(true);
            t.start();
        }

        public void send(int pc, Map<String, Object> m) {
            Link l = link;
            log("send:" + Json.str(m, "t"));
            if (l == null) return;
            try {
                l.send(m);
            } catch (IOException e) {
                l.close();
            }
        }

        public void closePc(int pc) {
            Link l = link;
            log("close");
            if (l != null) l.close();
        }

        public void guard() { log("guard"); }
        public void answer() { log("answer"); }
        public void hangUp() { log("hangup"); }
        public void audioStart(int pc) { log("audio" + pc); }
        public void audioPcLost() { log("pclost"); }
        public void audioStop() { log("stop"); }
        public void done(String why, int pc) { log("done:" + why); }

        public void wantDial(int pc) {
            final Session ss = s;
            wantNum = ss.wantNum();
            wantCall = ss.call();
            log("want");
            Thread t = new Thread(() -> {
                long tk = ss.dialGoTicket(ss.wantName().isEmpty() ? "相手" : ss.wantName());
                if (tk != 0 && ss.dialSent(tk, System.currentTimeMillis())) log("dialed");
            }, "f7-ask");
            t.setDaemon(true);
            t.start();
        }

        public void dropDial(boolean byLost) { log("dropdial"); }
        public void dialDone(String why, int pc) { log("ddone:" + why); }

        @Override public void close() { if (rc != null) rc.close(); }
    }

    /** 受け手からいつでもかける（0.4b）の通し: me が届く → 受け手が D で回線を呼ぶ → 回線は J で入り for out で名乗る → dial → 発信 → 話す → 終わり。 */
    static void outFlow(String tag, RecvApp app, Pc pp, String[] hosts, int port) throws Exception {
        java.util.List<Pc> rs = new ArrayList<>();
        rs.add(pp);
        try (F7Wait f7 = new F7Wait(rs, hosts, port)) {
            f7.start();
            ok(waitFor(() -> f7.rc.pingSec() > 0, 5000), tag + "発信: 回線も中継に待つ（受け手と同じ A の線）");
            ok(RecvLink.waiting(hosts, port, f7.me.fp(), 3000), tag + "発信: 受け手は W で回線が待っているかを見られる（回線を起こさない）");
            ok(!RecvLink.waiting(hosts, port, FP, 3000), tag + "発信: 待っていない宛先は W で false");
            // me（着信の線の中で）
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                ok(l.out(), tag + "発信: 受け手は ok の cap で out を名乗る");
                l.send(Json.obj("t", "me", "fp", f7.me.fp(), "out", true));
                ok("me:true".equals(app.await("me:", 3000)), tag + "発信: 回線の宛先（me）が受け手に届く");
            }
            Line line = app.line0();
            ok(line != null && line.canDial() && line.fp.equals(f7.me.fp()), tag + "発信: 受け手は回線の宛先を覚えて「かける」を出せる");
            waitFor(() -> !app.slot.busy(), 2000);
            if (line == null || !line.canDial()) return;

            // 受け手 → 中継 D → 回線の待ちに knock → 回線が J で入る → hello（for out）→ ok → dial → 発信
            ok(app.slot.reserve(), tag + "発信: 受け手が席を取る");
            final List<String> rev = java.util.Collections.synchronizedList(new ArrayList<>());
            final RecvLink[] lk = new RecvLink[1];
            final Jitter jit = new Jitter(1, 10);
            class P implements RecvSession.Fx {
                final List<Map<String, Object>> pend = new ArrayList<>();
                public synchronized void send(Map<String, Object> m) { if (lk[0] != null) lk[0].send(m); else pend.add(m); }
                synchronized void flush() { for (Map<String, Object> m : pend) lk[0].send(m); pend.clear(); }
                public void ring(String who, String line) { }
                public void ringStop() { }
                public void audioStart() { rev.add("audio"); }
                public void audioStop() { rev.add("audiostop"); }
                public void close() { if (lk[0] != null) lk[0].close(); }
                public void done(String how, String why) { rev.add("done:" + how); }
                public void dialing(String who) { rev.add("dialing:" + who); }
                public void dialEnd(String how, String why) { rev.add("dialend:" + how + "/" + why); }
            }
            P fx = new P();
            RecvSession rs1 = RecvSession.out(fx, app.slot, line, "a1b2c3", "03-1234-5678", "山田", System.currentTimeMillis());
            ok(rs1 != null, tag + "発信: 受け手の発信を始める（dial は線が出来るまで溜める）");
            long t0 = System.currentTimeMillis();
            RecvLink rl = RecvLink.call(app.me, hosts, port, line, app, 5000);
            lk[0] = rl;
            fx.flush();
            Thread rt = new Thread(() -> rs1.run(rl, jit), "out-recv");
            rt.setDaemon(true);
            rt.start();
            ok(f7.await("joined:Handset/out", 3000) != null, tag + "発信: 回線は J で入り、組んだ受け手の証明書で相手を決める（" + (System.currentTimeMillis() - t0) + " ms）");
            ok(f7.await("want", 3000) != null && f7.wantNum.equals("03-1234-5678") && f7.wantCall.equals("a1b2c3"), tag + "発信: 回線に dial（印と番号）が届く");
            ok(f7.await("dialed", 3000) != null && waitFor(() -> rev.contains("dialing:山田"), 3000), tag + "発信: 回線が発信し、受け手に dialing");
            f7.s.callState(Session.OFFHOOK, System.currentTimeMillis());
            ok(waitFor(() -> rev.contains("audio"), 3000), tag + "発信: 通話の様子で active・受け手が話し始める");
            long g0 = jit.got();
            f7.link.sendAudio(fr(0x55));
            ok(waitFor(() -> jit.got() > g0, 3000), tag + "発信: 相手の声が受け手へ届く");
            rl.sendAudio(fr(0x66));
            ok(waitFor(() -> f7.heard.get() >= 1, 3000), tag + "発信: 受け手の声が回線へ届く");
            f7.s.callState(Session.IDLE, System.currentTimeMillis());
            ok(waitFor(() -> rev.contains("dialend:ended/end"), 3000) && rev.contains("audiostop"), tag + "発信: 終われば受け手も終わる（audioStop・dialEnd）");
            ok(waitFor(() -> !app.slot.busy(), 2000), tag + "発信: 終われば受け手の席が空く");
            ok(f7.await("ddone:end", 3000) != null, tag + "発信: 回線の発信も終わる");

            // 悪い回線（for の無い hello）は受け手が断る＝着信の線を発信の線へつなぎ替えても通らない
            f7.mode = "nofor";
            ok(app.slot.reserve(), tag + "発信（悪い回線）: 席を取る");
            String why = "";
            try (RecvLink bad = RecvLink.call(app.me, hosts, port, line, app, 5000)) {
                why = "accepted";
            } catch (RecvLink.Denied e) {
                why = e.why;
            } catch (IOException e) {
                why = "io:" + e;
            } finally {
                app.slot.release();
            }
            ok(why.equals("for") && "raw:no/for".equals(f7.await("raw:", 3000)), tag + "発信: for out の無い名乗りは受け手が no for で断る（" + why + "）");
            // 逆向き: 発信の名乗り（for out）を着信の線へ流しても受け手は断る
            ok("no/for".equals(rawHelloOut(port, app.me.fp(), pp)), tag + "発信: for out の名乗りは着信の線では no for");
        }
    }

    /** 受け手の待ちへ D で入り、for out の hello（札は正しい）を送って答えを読む（悪い中継のつなぎ替えの真似）。 */
    static String rawHelloOut(int port, String fp, Pc pp) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            sayLine(s, "D " + fp);
            if (!readLine(s).equals("OK")) return "no-ok";
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{TRUST_ALL}, null);
            SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, "x", port, true);
            t.setUseClientMode(true);
            t.startHandshake();
            Wire.writeJson(t.getOutputStream(), Json.obj("t", "hello", "v", 1L, "dev", pp.dev, "token", pp.token, "cap", "cb out", "for", "out"));
            Map<String, Object> a = Wire.read(t.getInputStream()).json();
            return Json.str(a, "t") + "/" + Json.str(a, "why");
        }
    }

    // ---- 0.5.9 ②: 直に繋ぐ（設計メモ（非公開） の 2）

    /** 札（Pc）の直の欄・QR 版3・覚える字・受け手の言った繋ぎ方に合わせる。 */
    static void pcDirect() {
        String code = "0123456789abcdef0123456789abcdef";
        String qr = Pc.directQr("Handset", new String[]{"172.16.10.52", "172.16.100.75", "100.64.0.30"}, 18783, new String[]{"172.16.10.5", "100.64.0.67"}, 18782, FP, code);
        Pc p = Pc.fromQr(qr);
        ok(qr != null && qr.startsWith("KCB3|") && p != null && p.relay && p.direct && p.port == 18782 && p.dport == 18783
                && Arrays.equals(p.hosts, new String[]{"172.16.10.5", "100.64.0.67"}) && Arrays.equals(p.dhosts, new String[]{"172.16.10.52", "172.16.100.75", "100.64.0.30"})
                && p.code.equals(code) && !p.paired(), "直: QR 版3 を読む（受け手の住所と口・中継の住所と口）");
        ok(Pc.fromQr("KCB3|n=X|q=18783|h=172.16.10.52|p=18782|r=172.16.10.5|c=" + code + "|f=" + FP) != null, "直: QR 版3 の欄の順は問わない");
        for (String bad : new String[]{
                "KCB3|n=X|h=8.8.8.8|q=18783|r=172.16.10.5|p=18782|f=" + FP + "|c=" + code,
                "KCB3|n=X|h=172.16.10.52|q=18783|r=10.0.0.1|p=18782|f=" + FP + "|c=" + code,
                "KCB3|n=X|h=172.16.10.52|q=80|r=172.16.10.5|p=18782|f=" + FP + "|c=" + code,
                "KCB3|n=X|h=172.16.10.52|h=172.16.10.53|r=172.16.10.5|p=18782|f=" + FP + "|c=" + code,
                "KCB3|n=X|h=172.16.10.52|q=18783|r=172.16.10.5|p=18782|f=" + FP,
                "KCB3|n=X|h=172.16.10.52|q=18783|r=172.16.10.5|p=18782|f=" + FP + "|c=" + code + "|x=1",
                "KCB3|n=X|h=172.16.10.52|q=18783|r=172.16.10.5|p=18782|f=" + FP + "|z=" + code}) {
            ok(Pc.fromQr(bad) == null, "直: QR 版3 を断る「" + bad.substring(0, Math.min(60, bad.length())) + "…」");
        }
        ok(Pc.directQr("X", new String[]{"10.0.2.16"}, 18783, new String[]{"172.16.10.5"}, 18782, FP, code) == null, "直: 3つの網の外の住所では QR を出さない");
        // 覚える字
        Pc pp = p.withToken("0123456789abcdef", "11".repeat(32));
        Pc back = Pc.load(pp.save());
        ok(back != null && back.direct && back.relay && back.dport == 18783 && Arrays.equals(back.dhosts, pp.dhosts) && back.paired(), "直: 覚える字の行き来（dd・dh・dp）");
        Pc old = new Pc("Handset", new String[]{"172.16.10.5"}, 18782, FP, "0123456789abcdef", "11".repeat(32), "", true);
        ok(old.save().equals("{\"n\":\"Handset\",\"h\":\"172.16.10.5\",\"p\":18782,\"f\":\"" + FP + "\",\"d\":\"0123456789abcdef\",\"k\":\"" + "11".repeat(32) + "\",\"r\":true}"),
                "直: 中継ごしの行の字は 0.5.8 と同じ（" + old.save() + "）");
        ok(Pc.load(old.save()) != null && !Pc.load(old.save()).direct, "直: 0.5.8 の行はそのまま読める（中継ごし）");
        String broken = pp.save().replace("172.16.10.52,", "8.8.8.8,");
        ok(Pc.load(broken) != null && !Pc.load(broken).direct && Pc.load(broken).dhosts.length == 0, "直: 形の違う直の住所は覚えていない扱い（札は読む）");
        // 受け手の言った繋ぎ方に合わせる
        Pc toR = pp.withPeer("r", "", 0);
        ok(!toR.direct && toR.dhosts.length == 3, "直: 受け手が中継ごしと言えば中継ごしへ（直の住所は覚えたまま＝中継が居ない時の戻り道）");
        Pc toD = toR.withPeer("d", "172.16.100.80", 18783);
        ok(toD.direct && Arrays.equals(toD.dhosts, new String[]{"172.16.100.80"}), "直: 受け手が直と言えば直へ・住所を覚え直す");
        ok(toD.withPeer("d", "172.16.100.80", 18783) == toD && toD.withPeer("", "", 0) == toD, "直: 替わらなければ同じ札（覚え直さない）");
        ok(toD.withPeer("d", "8.8.8.8", 18783).dhosts[0].equals("172.16.100.80"), "直: 3つの網の外の住所は覚えない");
        ok(old.withPeer("d", "", 0) == old, "直: 直と言っても住所が無ければ替えない");
        Pc pcOnly = new Pc("PC1", new String[]{"172.16.10.25"}, 18780, FP, "0123456789abcdef", "11".repeat(32), "");
        ok(pcOnly.withPeer("d", "172.16.10.52", 18783) == pcOnly && pcOnly.asDirect() == null, "直: PC の札は替えない");
        Pc ad = pp.asDirect();
        ok(ad != null && !ad.relay && ad.port == 18783 && Arrays.equals(ad.hosts, pp.dhosts) && ad.fp.equals(FP), "直: 直の道の写し（住所と口を直の物に・中継へは D しない）");
        // 受け手の回線の札
        Line l = new Line("0123456789abcdef", "22".repeat(32), "回線の電話", true);
        Line d = l.withDirect(true);
        ok(d.direct && d.unsure && !l.direct, "直: 受け手の回線を直にすると確かめ前から");
        ok(!d.withUnsure(false).unsure && d.withUnsure(false).withDirect(true).direct && !d.withUnsure(false).withDirect(true).unsure, "直: 確かめ済みのまま直を押し直しても確かめ済み");
        Line dl = Line.load(d.save());
        ok(dl != null && dl.direct && dl.unsure && Line.load(d.withUnsure(false).save()).direct && !Line.load(d.withUnsure(false).save()).unsure, "直: 受け手の回線の覚える字（dx・du）");
        ok(l.save().equals(Line.load(l.save()).save()) && !l.save().contains("dx"), "直: 中継ごしの回線の字は 0.5.8 と同じ");
        ok(!d.withDirect(false).direct && !d.withDirect(false).unsure && d.withMe(FP, true).direct, "直: 中継ごしへ戻す・me で直を落とさない");
    }

    /** 口の網の確かめと、叩き続けの数え（名乗りの通らなかった線だけ・知っている住所は数えない）。 */
    static void doorParts() {
        ok(Door.peerOk(false, "172.16.10.25") && Door.peerOk(false, "172.16.100.4") && !Door.peerOk(false, "100.64.0.51") && !Door.peerOk(false, "10.0.2.2")
                && !Door.peerOk(false, "192.168.1.5"), "口: LAN の口は許可した LAN からだけ");
        ok(Door.peerOk(true, "100.64.0.51") && !Door.peerOk(true, "172.16.10.25") && !Door.peerOk(true, "8.8.8.8") && !Door.peerOk(true, null), "口: Tailscale の口は 100.64/10 からだけ");
        Door.Strikes s = new Door.Strikes();
        long t = 1_000_000L;
        for (int i = 0; i < 6; i++) s.fail("172.16.10.99", t + i);
        ok(!s.allow("172.16.10.99", t + 10) && s.allow("172.16.10.98", t + 10), "口: 名乗りの通らない線が 1 分に 6 本＝その住所は閉じる（ほかの住所は通る）");
        ok(s.allow("172.16.10.99", t + 61_000L), "口: 1 分過ぎれば開く");
        s.pass("172.16.10.25", t);
        for (int i = 0; i < 100; i++) s.fail("172.16.10.25", t + i);
        ok(s.allow("172.16.10.25", t + 200), "口: 名乗りの通った住所（回線の電話）は数えない");
        Door.Strikes g = new Door.Strikes();
        g.pass("172.16.10.25", t);
        for (int i = 0; i < 60; i++) g.fail("172.16.10." + (100 + i % 50), t + i * 1000L);
        ok(!g.allow("172.16.10.200", t + 70_000L) && g.allow("172.16.10.25", t + 70_000L) && g.lockedOut(t + 70_000L),
                "口: 知らない線が 1 時間に 60 本＝知らない住所は閉じる・知っている住所（回線の電話）は通る・閉じている印");
        ok(g.allow("100.64.0.39", t + 70_000L, true) && g.enter("100.64.0.39", t + 70_000L, true), "口: 全体の締め出しは LAN の口だけ（Tailscale の口の知らない住所は通る・監査 2巡目）");
        g.leave("100.64.0.39");
        ok(g.allow("172.16.10.200", t + 3_700_000L) && !g.lockedOut(t + 3_700_000L), "口: 1 時間過ぎれば開く");
        // 監査 1巡目: 同じ住所から同時に 2 本まで（知っている住所も）・知っている住所も 1 分 30 本まで・Tailscale の口の失敗は全体に数えない
        Door.Strikes h = new Door.Strikes();
        h.pass("172.16.10.25", t);
        ok(h.enter("172.16.10.25", t) && h.enter("172.16.10.25", t) && !h.enter("172.16.10.25", t), "口: 知っている住所でも同時に 2 本まで（乗っ取った住所で席を握り続けない）");
        h.leave("172.16.10.25");
        ok(h.enter("172.16.10.25", t), "口: 1 本返せば入れる");
        Door.Strikes k = new Door.Strikes();
        k.pass("172.16.10.25", t);
        int n = 0;
        for (int i = 0; i < 40; i++) if (k.enter("172.16.10.25", t + i)) { n++; k.leave("172.16.10.25"); }
        ok(n == 30 && k.enter("172.16.10.25", t + 61_000L), "口: 知っている住所も 1 分に 30 本まで（" + n + "）・1 分過ぎれば入れる");
        Door.Strikes ts = new Door.Strikes();
        for (int i = 0; i < 100; i++) ts.fail("100.64.0." + (20 + i / 6), t + i * 100L, false);   // 100.64.0.20〜36（6 本ずつ）
        ok(!ts.lockedOut(t + 20_000L) && ts.allow("172.16.10.200", t + 20_000L) && !ts.allow("100.64.0.20", t + 20_000L),
                "口: Tailscale の口の失敗は全体に数えない（住所ごとには数える）");
        Door.Strikes many = new Door.Strikes();
        for (int i = 0; i < 300; i++) many.fail("172.16.100." + (i % 250) + "", t, true);
        ok(many.lockedOut(t), "口: 住所の表が満ちても全体の数えは続く");
        // 監査 3巡目: Tailscale の口にも別の全体（1 時間 120 本）・LAN の締め出しとは別
        Door.Strikes tsAll = new Door.Strikes();
        for (int i = 0; i < 120; i++) tsAll.fail("100.64.0." + (100 + i / 4), t + i, false);   // 100.64.0.100〜129（4 本ずつ・下の .42 は入らない）
        ok(!tsAll.allow("100.64.0.42", t + 200, true) && tsAll.allow("172.16.10.200", t + 200) && !tsAll.lockedOut(t + 200),
                "口: Tailscale の口の知らない線が 1 時間 120 本＝Tailscale の口の知らない住所だけ閉じる（LAN の口は通る）");
        // 監査 3巡目の重要: 中継をやめてよいのは、回線へ伝えた Tailscale の住所の口が今開いている時だけ
        List<Door.Spot> lanOnly = Arrays.asList(new Door.Spot("172.16.100.75", false));
        List<Door.Spot> both = Arrays.asList(new Door.Spot("172.16.100.75", false), new Door.Spot("100.64.0.30", true));
        ok(Door.tsReachable(both, Arrays.asList("100.64.0.30")), "中継をやめる: 伝えた Tailscale の住所の口が開いている");
        ok(!Door.tsReachable(lanOnly, Arrays.asList("100.64.0.30")), "中継を残す: Tailscale が切れた（伝えた住所の口が無い）");
        ok(!Door.tsReachable(both, new ArrayList<String>()), "中継を残す: Tailscale の住所をまだ伝えていない（戻った直後・回線が LAN の住所だけ覚えた）");
        ok(!Door.tsReachable(both, Arrays.asList("100.64.0.39")), "中継を残す: Tailscale の住所が替わった（回線は古い住所しか知らない）");
        ok(!Door.tsReachable(lanOnly, new ArrayList<String>()) && !Door.tsReachable(null, null), "中継を残す: Tailscale の無い受け手・読めない");
        ok(!Door.tsReachable(Arrays.asList(new Door.Spot("100.64.0.30", false)), Arrays.asList("100.64.0.30")), "中継を残す: 種類が Tailscale の口でない");
    }

    /** 0.5.11: 許す網（Nets）の決まり・鍵・言葉と、公開の既定（wifi＝同じ Wi-Fi の網）。終わりは必ず試しの網（TEST_NETS）に戻す。 */
    static void nets() {
        // 範囲の決まり（緩める道を作らない）: 読めない字は断って前の決まりのまま
        StringBuilder nine = new StringBuilder();
        for (int i = 1; i <= 9; i++) nine.append(i > 1 ? "," : "").append("172.16.").append(i).append(".0/24");
        String eight = nine.substring(0, nine.lastIndexOf(","));
        for (String bad : new String[]{"192.0.2.0/24", "8.8.8.0/24", "172.32.0.0/16", "10.0.0.0/15", "172.16.10.0/31", "172.16.10.1/24",
                "172.16.010.0/24", "172.16.10.0/024", "", "172.16.10.0", "172.16.10.0/24=", "172.16.10.0/24,", nine.toString(),
                // 監査 1巡目の軽微: Tailscale と重なる・172.16/12 の外の端・名前の悪い字と長さ・wifi の書き違い
                "100.64.0.0/16", "172.15.0.0/16", "172.16.10.0/24=a=b", "172.16.10.0/24=a\"b", "172.16.10.0/24=a\\b",
                "172.16.10.0/24=12345678901234567", "WIFI", "wifi ", " wifi"}) {
            ok(!Nets.use(bad) && Nets.spec().equals(TEST_NETS) && !Nets.wifi(), "網: 断って前の決まりのまま " + (bad.length() > 40 ? "9 個" : "「" + bad + "」"));
        }
        ok(Nets.valid(eight) && Nets.valid("10.20.0.0/16") && Nets.valid("192.168.5.0/30") && Nets.valid("wifi") && !Nets.valid(null)
                        && Nets.valid("172.31.255.0/24") && Nets.valid("172.16.0.0/16") && Nets.valid("172.16.10.0/24=1234567890123456"),
                "網: 8 個まで・/16〜/30・172.16/12 の両端・16 字の名前・wifi は読める");
        ok(Nets.spec().equals(TEST_NETS) && !Nets.wifi(), "網: 試しの網で試している（" + Nets.spec() + "）");
        // 鍵・言葉（試しの網）
        ok("own_172.16.10.0_24".equals(Nets.ownKey("172.16.10.7")) && "own_172.16.100.0_24".equals(Nets.ownKey("172.16.100.4")),
                "網: 覚える鍵は範囲ごと（own_<網の頭>_<長さ>）");
        ok(Nets.ownKey("192.168.1.4") == null && Nets.ownKey("100.64.0.30") == null && Nets.ownKey("172.16.10.0") == null && Nets.ownKey("8.8.8.8") == null,
                "網: 範囲の外・Tailscale・.0 は鍵が無い");
        ok(Arrays.equals(Nets.ownKeys(), new String[]{"own_172.16.10.0_24", "own_172.16.100.0_24"}), "網: 鍵の並びは範囲の順");
        ok(Nets.label("172.16.10.7").equals("試しAの LAN") && Nets.label("172.16.100.4").equals("試しBの LAN") && Nets.label("8.8.8.8").equals("LAN"),
                "網: 記録の言葉は範囲の名前（範囲の外は「LAN」）");
        ok(Nets.describe().equals("172.16.10.x・172.16.100.x"), "網: 画面の言葉（" + Nets.describe() + "）");
        ok(Nets.peerOk(false, "172.16.10.25", "172.16.100.4") && !Nets.peerOk(false, "172.16.10.25", "192.168.1.5") && !Nets.peerOk(false, "172.16.10.25", "8.8.8.8")
                && !Nets.peerOk(false, "172.16.10.25", "100.64.0.30") && Door.peerOk(false, "172.16.100.4") && !Door.peerOk(false, "10.0.2.2"),
                "網: 範囲の決まりの LAN の口はどの範囲からも受ける（網をつなぐ VPN）・外の網・よその私用の網・Tailscale は断る");
        try {
            ok(Nets.use("172.16.10.0/24,10.20.0.0/16") && Nets.label("10.20.3.4").equals("LAN") && Nets.describe().equals("172.16.10.x・10.20.0.0/16")
                    && "own_10.20.0.0_16".equals(Nets.ownKey("10.20.3.4")) && Nets.lan("10.20.255.7") && !Nets.lan("10.21.0.7"),
                    "網: 名前の無い範囲は「LAN」・/24 でない範囲は CIDR で出す");
            // 公開の既定（同じ Wi-Fi の網）
            ok(Nets.use("wifi") && Nets.wifi(), "網: 公開の既定に替えられる");
            ok(Nets.allowed("10.0.5.7") && Nets.allowed("172.20.1.2") && Nets.allowed("192.168.5.9") && Nets.allowed("100.64.0.30") && Nets.allowed("100.127.255.254"),
                    "網 wifi: 私用の網と Tailscale は許す");
            ok(!Nets.allowed("8.8.8.8") && !Nets.allowed("192.0.2.5") && !Nets.allowed("100.128.0.1") && !Nets.allowed("172.32.0.1") && !Nets.allowed("127.0.0.1")
                    && !Nets.allowed("10.0.5.0") && !Nets.allowed("10.0.5.255") && !Nets.allowed("10.0.05.7") && !Nets.allowed(null),
                    "網 wifi: 外の網・.0・.255・形の違う字は断る");
            ok(Door.peerOk(false, "10.0.5.7", "10.0.5.9") && !Door.peerOk(false, "10.0.5.7", "10.0.6.9") && !Door.peerOk(false, "10.0.5.7", "192.168.5.9")
                    && !Door.peerOk(false, "10.0.5.7", "100.64.0.30") && !Door.peerOk(false, "10.0.5.7", "8.8.8.8") && !Door.peerOk(false, "10.0.5.7", null),
                    "網 wifi: LAN の口は自分と同じ /24 からだけ（隣の網・よその私用の網・Tailscale・外は断る）");
            ok(!Door.peerOk(false, "10.0.5.9") && !Door.peerOk(false, null, "10.0.5.9") && !Door.peerOk(false, "8.8.8.8", "10.0.5.9"),
                    "網 wifi: 自分の住所が分からない・許す網でない口は LAN の相手を断る");
            ok(Door.peerOk(true, "100.64.0.30") && Door.peerOk(true, "100.64.0.20", "100.64.0.30") && !Door.peerOk(true, "100.64.0.20", "10.0.5.9")
                    && !Door.peerOk(true, "100.64.0.20", "100.128.0.1"), "網 wifi: Tailscale の口は Tailscale だけ");
            java.util.function.Function<String[], List<String>> v4 = a -> new ArrayList<>(Arrays.asList(a));
            ok(Where.decide(Arrays.asList(new Where.Net(true, false, v4.apply(new String[]{"10.0.5.7"})))) == Where.Place.IN
                    && Where.decide(Arrays.asList(new Where.Net(true, false, v4.apply(new String[]{"8.8.8.8"})))) == Where.Place.OUT
                    && Where.decide(Arrays.asList(new Where.Net(true, true, v4.apply(new String[]{"10.0.5.7"})), new Where.Net(false, false, v4.apply(new String[]{"100.64.0.81"})))) == Where.Place.UNKNOWN,
                    "網 wifi: 私用の網の Wi-Fi なら中・外の網の Wi-Fi は外（VPN の住所は数えない）");
            ok("own_wifi".equals(Nets.ownKey("10.0.5.7")) && "own_wifi".equals(Nets.ownKey("192.168.5.9")) && Nets.ownKey("100.64.0.30") == null
                    && Arrays.equals(Nets.ownKeys(), new String[]{"own_wifi"}), "網 wifi: 覚える鍵は own_wifi の 1 つ");
            ok(Nets.describe().equals("この電話と同じ Wi-Fi の網") && Nets.label("10.0.5.7").equals("LAN"), "網 wifi: 画面・記録の言葉");
            ok(!Nets.use("8.8.8.0/24") && Nets.wifi(), "網 wifi: 読めない字では替わらない");
        } finally {
            if (!Nets.use(TEST_NETS)) throw new IllegalStateException("試しの網に戻せない");
        }
        ok(Nets.spec().equals(TEST_NETS) && !Nets.wifi() && Nets.lan("172.16.10.7") && !Nets.lan("10.0.5.7"), "網: 試しの網に戻した");
    }

    /**
     * 直の通し: 回線の核（Link）⇔ 受け手の口（Door）＋ RecvLink.accept を本物の TLS で。QR 版3 の連携・着信・届くか（席を取らない・40 回の後も着信）・
     * 繋ぎ方の頼み（via）・食い違った時にもう一方の道へ逃げる（中継はにせの中継）・指紋違い。
     */
    static void directFlow(FakeRelay fr) throws Exception {
        TestHook.dial("127.0.0.1");
        final RecvApp app = new RecvApp(SelfCert.make(), new String[]{"172.16.10.5"}, fr.port());
        try {
            int dp = app.openDoor();
            ok(dp > 0, "直: 受け手の口を開けた（試験は 127.0.0.1）");
            // 連携（QR 版3・直の口で）
            String qr = Pc.directQr("Handset", new String[]{app.adv}, dp, new String[]{"172.16.10.5"}, fr.port(), app.me.fp(), app.code.open(System.currentTimeMillis()));
            Pc fresh = Pc.fromQr(qr);
            Pc pp = null;
            try (Link l = Link.connect(fresh, "回線の電話", 3000)) {
                pp = l.pc;
            } catch (IOException e) {
                ok(false, "直: 連携で失敗: " + e);
            }
            Pc p = pp;
            ok(p != null && p.paired() && p.relay && p.direct && p.dport == dp && app.lines.size() == 1 && app.lines.get(0).direct && !app.lines.get(0).unsure,
                    "直: QR 版3 で直の口から連携（回線は直の札・受け手は直・確かめ済みで覚える）");
            if (p == null) return;
            ok(fr.dials.get() == 0, "直: 連携で中継は使っていない");
            ok("kt:".equals(app.await("kt:", 2000)), "直: 連携の名乗りに回線が覚えている Tailscale の住所（kt・この QR は LAN だけ＝空）");
            ok(Link.knownTs(new String[]{"172.16.10.52", "100.64.0.30", "8.8.8.8", "100.64.0.31"}).equals("100.64.0.30,100.64.0.31") && Link.knownTs(null).isEmpty(),
                    "直: kt は覚えた住所のうち Tailscale の住所だけ");
            // 着信（直）
            try (Link l = Link.connect(p, "回線の電話", 3000)) {
                ok(app.await("named:", 3000) != null, "直: 札で名乗りが通る");
                ok(l.peerPc().direct && l.viaCap() && l.pc == p, "直: 名乗りの答えで受け手が「直」と言う・via を頼める・線の札は元の札");
                l.send(Json.obj("t", "ring", "call", "d1", "name", "山田"));
                ok("ring:山田".equals(app.await("ring:", 3000)), "直: ring で受け手が鳴る");
                RecvSession s = app.slot.current();
                ok(s != null && s.answer(System.currentTimeMillis()), "直: 受け手で出る");
                ok("answer".equals(readT(l)), "直: 出るが回線へ answer で届く");
                l.send(Json.obj("t", "active", "call", "d1"));
                ok(app.await("audio", 3000) != null, "直: active で受け手が話し始める");
                l.send(Json.obj("t", "ended", "call", "d1", "why", "end"));
                ok(app.await("done:", 3000) != null, "直: ended で終わる");
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 着信の後は席が空く");
            ok(fr.dials.get() == 0, "直: 着信で中継は使っていない");
            // 監査 4巡目: 回線が Tailscale の住所も覚えていれば、名乗りの kt に載る（受け手は回線ごとに覚え、中継をやめてよいかを決める）
            // 監査 5巡目: 回線は答えの h で直の住所を置き換える＝受け手は kt を h と交わらせて覚える（h に無い住所は回線が忘れる＝覚えない）
            ok(Door.shrinkTs("100.64.0.30,100.64.0.31", "172.16.10.5,100.64.0.31").equals("100.64.0.31")
                    && Door.shrinkTs("100.64.0.31,100.64.0.30", "").equals("100.64.0.30,100.64.0.31")
                    && Door.shrinkTs("100.64.0.30", "172.16.10.5").isEmpty()
                    && Door.shrinkTs("8.8.8.8,172.16.10.5", "").isEmpty() && Door.shrinkTs(null, null).isEmpty(),
                    "直: kt を答えの h で縮める（両方にある Tailscale の住所だけ・h が空なら kt のまま・並べ替える）");
            while (app.await("kt:", 0) != null) { }   // 前の名乗りの分を読み捨てる
            Pc pts = new Pc(p.name, p.hosts, p.port, p.fp, p.dev, p.token, "", true, true, new String[]{"172.16.10.52", "100.64.0.30"}, p.dport);
            try (Link l = Link.connect(pts, "回線の電話", 3000)) {
                // 並行に名乗った別の線（断られる側）も同じに縮める＝Tailscale の住所はどの線でも覚えない
                ok("kt:".equals(app.await("kt:", 3000)) && app.await("kt:1", 1500) == null, "直: 答えの h（LAN だけ）に無い Tailscale の住所は覚えない（回線は h で忘れる・並行の線も）");
                l.send(Json.obj("t", "ended", "call", "dk", "why", "missed"));
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（kt・h に無い）");
            app.adv = "172.16.10.52,100.64.0.30";
            try (Link l = Link.connect(pts, "回線の電話", 3000)) {
                ok(app.await("kt:100.64.0.30", 3000) != null, "直: 名乗りの kt にも答えの h にもある Tailscale の住所は覚える");
                ok(l.peerPc().dhosts.length == 2, "直: 回線は答えの h で直の住所を覚える（LAN と Tailscale）");
                l.send(Json.obj("t", "ended", "call", "dk", "why", "missed"));
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（kt）");
            // 監査 6巡目: 断る名乗り（busy）は覚えを減らすだけ＝古い写しの kt で増やさない（覚えが空なら、Tailscale の住所を言われても空のまま）
            ok(Door.keepOnly("100.64.0.31,100.64.0.30", "100.64.0.30,172.16.10.5").equals("100.64.0.30") && Door.keepOnly("", "100.64.0.30").isEmpty()
                    && Door.keepOnly("100.64.0.30", "").isEmpty(), "直: 減らすだけ（今の覚えのうち、言われた住所にもある物）");
            app.kts.put(p.dev, "");
            ok(app.slot.reserve(), "直: 席を先に取る（話し中を作る）");
            while (app.await("kt:", 0) != null) { }
            try (Link l = Link.connect(pts, "回線の電話", 3000)) {
                ok(false, "直: 話し中なのに通った");
            } catch (IOException e) {
                ok(e instanceof Link.Refused && "busy".equals(((Link.Refused) e).why), "直: 話し中で断られる（" + e + "）");
            }
            ok("kt:".equals(app.await("kt:", 3000)) && app.await("kt:1", 1000) == null && "".equals(app.kts.get(p.dev)),
                    "直: 断る名乗りでは、言われた Tailscale の住所を覚えない（減らすだけ）");
            app.slot.release();
            app.adv = "172.16.10.52";
            // 届くか（for:probe）を 40 回 → 席を取らない・着信は通る（査読 K1）。監査 1巡目: 数え始めの口（127.0.0.1 をまだ知らない）で回す
            //   ＝届くかが叩き続けに数えられる作りに戻ったら 7 回目で閉じて落ちる
            app.closeDoor();
            app.strikes = new Door.Strikes();
            int dp2 = app.openDoor();
            p = new Pc(p.name, p.hosts, p.port, p.fp, p.dev, p.token, "", true, true, p.dhosts, dp2);
            //   回数は 1 分に 25 回（知っている住所の上限 30 本の内・本物の画面は 30 秒に1回）
            // 前の kt の試験は 2 つの住所へ並行に名乗り、すぐ切る＝遅れた方の線が空いた席に後から座る事がある＝数えが落ち着いてから数え始める
            int n0 = app.named.get();
            for (int k = 0; k < 10; k++) {
                Thread.sleep(700);
                int n1 = app.named.get();
                if (n1 == n0 && !app.slot.busy()) break;
                n0 = n1;
            }
            final int named0 = n0;
            int pongs = 0;
            for (int i = 0; i < 25; i++) {
                try (Link l = Link.probeDirect(p, "回線の電話", 2000, null)) {
                    l.send(Json.obj("t", "probe"));
                    if ("pong".equals(readT(l))) pongs++;
                } catch (IOException e) {
                    // 数えない
                }
            }
            ok(pongs == 25 && !app.slot.busy() && app.named.get() == named0, "直: 届くか 25 回（席を取らない・通話の係を作らない・数えられない）＝" + pongs);
            try (Link l = Link.connect(p, "回線の電話", 3000)) {
                ok(app.await("named:", 3000) != null, "直: 届くかを 25 回続けた後でも着信の名乗りが通る");
                l.send(Json.obj("t", "ended", "call", "d2", "why", "missed"));
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（2）");
            // 数えを新しくして口を開け直す（この後の試験が 1 分 30 本の上限に掛からないように）
            app.closeDoor();
            app.strikes = new Door.Strikes();
            int dpB = app.openDoor();
            p = new Pc(p.name, p.hosts, p.port, p.fp, p.dev, p.token, "", true, true, p.dhosts, dpB);
            // 指紋違い
            Pc wrong = new Pc("X", p.hosts, p.port, FP, p.dev, p.token, "", true, true, p.dhosts, p.dport);
            ok(!refusedWhy(wrong).equals("accepted"), "直: 指紋の違う受け手には繋がらない（" + refusedWhy(wrong) + "）");
            // 繋ぎ方を頼む: 直 → 中継ごし（受け手は中継へも繋ぐ）
            Pc toR;
            try (Link l = Link.connect(p, "回線の電話", 3000)) {
                app.await("named:", 3000);
                toR = l.askVia(false, 3000);
            }
            ok(toR != null && !toR.direct && toR.dhosts.length == 1 && !app.lines.get(0).direct && app.await("via:r", 2000) != null,
                    "直: 繋ぎ方を中継ごしへ頼む（受け手が替えて答え、回線の札も中継ごしへ）");
            app.start();   // 受け手は中継へ繋ぐ（Android 側は待ちの係が組み直す）
            ok(waitFor(() -> app.rc.pingSec() > 0, 5000), "直: 受け手が中継へ繋いだ");
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（3）");
            // 食い違い1: 回線は直のまま・受け手は中継ごしで口を閉じた → 直に届かず中継へ逃げて鳴る
            app.closeDoor();
            int d0 = fr.dials.get();
            try (Link l = Link.connect(p, "回線の電話", 3000)) {
                ok(app.await("named:", 5000) != null && fr.dials.get() == d0 + 1, "直: 直に届かない時は中継の D へ1回逃げて名乗りが通る");
                ok(!l.peerPc().direct, "直: 逃げた線の答えで、回線は受け手の繋ぎ方（中継ごし）を知る");
                l.send(Json.obj("t", "ended", "call", "d3", "why", "missed"));
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（4）");
            // 食い違い2: 回線は中継ごし・受け手は中継に居ない（直だけ）→ 中継は offline → 覚えた直の住所へ1回
            app.rc.close();
            ok(waitFor(() -> {
                try {
                    return !Link.waiting(toR, 1000);
                } catch (IOException e) {
                    return false;
                }
            }, 3000), "直: 受け手が中継から離れた");
            dp = app.openDoor();
            Pc toR2 = new Pc(toR.name, toR.hosts, toR.port, toR.fp, toR.dev, toR.token, "", true, false, toR.dhosts, dp);
            try (Link l = Link.connect(toR2, "回線の電話", 5000)) {
                ok(app.await("named:", 5000) != null, "直: 中継に居ない（offline）時は覚えた直の住所へ逃げて名乗りが通る");
                l.send(Json.obj("t", "ended", "call", "d4", "why", "missed"));
            } catch (IOException e) {
                ok(false, "直: 中継に居ない時に直へ逃げられない: " + e);
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（5）");
            // 直に待てない受け手へ直を頼む＝断られる（net）・回線は替えない
            app.closeDoor();
            app.start();
            ok(waitFor(() -> app.rc.pingSec() > 0, 5000), "直: 受け手が中継へ繋ぎ直した");
            try (Link l = Link.connect(toR, "回線の電話", 3000)) {
                app.await("named:", 3000);
                String why = "";
                try {
                    l.askVia(true, 3000);
                } catch (Link.Refused e) {
                    why = e.why;
                }
                ok(why.equals("net") && !app.lines.get(0).direct, "直: 直に待てない受け手は直を断る（net）＝どちらも替えない");
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（6）");

            // ---- 監査 1巡目で足した試験
            // 例外の種類: 確かめ済みの直の受け手・口が閉じている・中継に居ない → 直の失敗（IOException）を返す＝係は繋ぎ直す（Relay.No で飛ばさない）
            app.rc.close();
            ok(waitFor(() -> {
                try {
                    return !Link.waiting(toR, 1000);
                } catch (IOException e) {
                    return false;
                }
            }, 3000), "直: 受け手が中継から離れた（2）");
            int closedPort;
            try (ServerSocket ss = new ServerSocket(0)) {
                closedPort = ss.getLocalPort();   // 閉じた口（誰も待っていない）
            }
            Pc deadDirect = new Pc(toR.name, toR.hosts, toR.port, toR.fp, toR.dev, toR.token, "", true, true, toR.dhosts, closedPort);
            ok(deadDirect.direct, "直: 試しの札は直（口は閉じた口）");
            String kind1;
            try (Link l = Link.connect(deadDirect, "回線の電話", 2000)) {
                kind1 = "accepted";
            } catch (Relay.No e) {
                kind1 = "relay-no:" + e.why;
            } catch (Link.Refused e) {
                kind1 = "refused";
            } catch (IOException e) {
                kind1 = "io";
            }
            ok(kind1.equals("io"), "直: 直に届かず中継にも居ない＝直の失敗（IOException）を返す（係は PC と同じく繋ぎ直す）＝" + kind1);
            Pc deadRelay = new Pc(toR.name, toR.hosts, toR.port, toR.fp, toR.dev, toR.token, "", true, false, toR.dhosts, closedPort);
            ok(relayNo(deadRelay).equals("offline"), "直: 中継ごしで中継にも直にも居ない＝中継の offline を返す（0.5.8 と同じ＝飛ばす）＝" + relayNo(deadRelay));
            // 直で断られた（off）時は中継へ逃げない
            app.closeDoor();
            app.strikes = new Door.Strikes();
            int dp3 = app.openDoor();
            app.via(app.lines.get(0).dev, true);
            final Pc pd = new Pc(toR.name, toR.hosts, toR.port, toR.fp, toR.dev, toR.token, "", true, true, toR.dhosts, dp3);
            app.setRing(false);
            int d1 = fr.dials.get();
            ok(refusedWhy(pd).equals("off") && fr.dials.get() == d1, "直: 直で断られた（off）時は中継へ逃げない");
            app.setRing(true);
            // 札の通った後の断り（busy）は named＝叩き続けに数えない
            try (Link l1 = Link.connect(pd, "回線の電話", 3000)) {
                ok(app.await("named:", 3000) != null, "直: 1本目の名乗り（席を取る）");
                ok(refusedWhy(pd).equals("busy") && app.await("denied:busy/named", 2000) != null, "直: 2本目は busy で断る＝札は通った（named）");
                l1.send(Json.obj("t", "ended", "call", "d9", "why", "missed"));
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), "直: 席が空く（7）");
            // 数え始めの口で、札の違う名乗りを 6 回 → 7 回目は TLS の前に閉じる・中継にも繋いでおく知らせ（pressure）
            app.closeDoor();
            app.strikes = new Door.Strikes();
            int dp4 = app.openDoor();
            Pc badTok = new Pc(toR.name, toR.hosts, toR.port, toR.fp, toR.dev, "ab".repeat(32), "", true, true, toR.dhosts, dp4);
            int toks = 0;
            for (int i = 0; i < 6; i++) if (refusedWhy(badTok).equals("token")) toks++;
            int pr0 = app.pressures.get();
            // 6 本目の数えが済むまで待つ（受け手は no を書いた後に数える＝すぐ 7 本目を出すと入れ違う・監査 2巡目）
            waitFor(() -> !app.strikes.allow("127.0.0.1", Door.clock()), 2000);
            String seventh = refusedWhy(badTok);
            final int fpr0 = pr0;
            ok(toks == 6 && !seventh.equals("token") && waitFor(() -> app.pressures.get() > fpr0, 2000),
                    "直: 札の違う名乗りが 1 分に 6 本＝7 本目は TLS の前に閉じる・中継にも繋いでおく知らせ（" + seventh + "）");
            // 同じ住所から同時に 2 本まで（黙った線で席を握る）
            app.closeDoor();
            app.strikes = new Door.Strikes();
            int dp5 = app.openDoor();
            Socket s1 = new Socket("127.0.0.1", dp5), s2 = new Socket("127.0.0.1", dp5);
            final Door.Strikes st5 = app.strikes;
            ok(waitFor(() -> st5.openCount("127.0.0.1") == 2, 3000), "直: 黙った線 2 本を口が数えた");
            int pr1 = app.pressures.get();
            boolean thirdClosed;
            try (Socket s3 = new Socket("127.0.0.1", dp5)) {
                s3.setSoTimeout(2000);
                thirdClosed = s3.getInputStream().read() < 0;
            } catch (java.net.SocketTimeoutException e) {
                thirdClosed = false;   // 読まれずに待たされた＝閉じていない
            } catch (IOException e) {
                thirdClosed = true;    // 切られた（RST）
            }
            final int fpr1 = pr1;
            ok(thirdClosed && waitFor(() -> app.pressures.get() > fpr1, 2000), "直: 同じ住所から同時に 3 本目は読まずに閉じる・知らせる");
            s1.close();
            s2.close();
            // 口の網の外（試験の足しを外す＝127.0.0.1 は LAN の口の網の外）は読まずに閉じる
            app.closeDoor();
            app.extraLocal = false;
            int dp6 = app.openDoor();
            boolean outClosed;
            try (Socket s4 = new Socket("127.0.0.1", dp6)) {
                s4.setSoTimeout(2000);
                outClosed = s4.getInputStream().read() < 0;
            } catch (java.net.SocketTimeoutException e) {
                outClosed = false;
            } catch (IOException e) {
                outClosed = true;
            }
            ok(outClosed && app.await("door:口の網の外から来た線を閉じた", 2000) != null, "直: 口の網の外の相手は読まずに閉じる（記録は 1 分に1行）");
            app.extraLocal = true;
        } finally {
            app.close();
            TestHook.dial(null);
        }
    }

    static String refusedWhy(Pc pc) {
        try (Link l = Link.connect(pc, "回線の電話", 3000)) {
            return "accepted";
        } catch (Link.Refused e) {
            return e.why;
        } catch (Relay.No e) {
            return "relay-no:" + e.why;
        } catch (IOException e) {
            return "io:" + e.getMessage();
        }
    }

    static String relayNo(Pc pc) {
        try (Link l = Link.connect(pc, "回線の電話", 3000)) {
            return "accepted";
        } catch (Relay.No e) {
            return e.why;
        } catch (IOException e) {
            return "other:" + e.getClass().getSimpleName() + ":" + e.getMessage();
        }
    }

    static String readT(Link l) throws IOException {
        while (true) {
            Wire.Frame f = l.read(3000);
            if (f.type == Wire.JSON) return Json.str(f.json(), "t");
        }
    }

    /**
     * D を受けても答えない中継（答えの待ち Relay.ANSWER_MS を過ぎる）→ 回線の核は Relay.No late・D は1回。
     * 15 秒かかるので、作った時に裏の糸で始め、check() で受け取る（D を受けるまでは作る所で待つ＝試験の裏口の切り替えと混ざらない）。
     */
    static final class LateProbe {
        final ServerSocket ss;
        final AtomicInteger dials = new AtomicInteger();
        final List<Socket> held = java.util.Collections.synchronizedList(new ArrayList<Socket>());
        final java.util.concurrent.CountDownLatch got = new java.util.concurrent.CountDownLatch(1);
        final Thread t;
        volatile String why = "";
        volatile long took = -1;

        LateProbe() throws Exception {
            ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            Thread srv = new Thread(() -> {
                try {
                    while (true) {
                        final Socket s = ss.accept();
                        held.add(s);   // 答えずに持っておく（手放すと片付けで閉じられる・閉じるのは回線の側）
                        if (readLine(s).startsWith("D ")) dials.incrementAndGet();
                        got.countDown();
                    }
                } catch (IOException ignored) {
                }
            }, "late-relay");
            srv.setDaemon(true);
            srv.start();
            TestHook.dial("127.0.0.1");
            final Pc pc = new Pc("L", new String[]{"172.16.10.5"}, ss.getLocalPort(), FP, "0123456789abcdef", FP, "", true);
            t = new Thread(() -> {
                long t0 = System.currentTimeMillis();
                try (Link l = Link.connect(pc, "回線の電話", 2000)) {
                    why = "accepted";
                } catch (Relay.No e) {
                    why = e.why;
                } catch (IOException e) {
                    why = "other:" + e;
                }
                took = System.currentTimeMillis() - t0;
            }, "late-dial");
            t.setDaemon(true);
            t.start();
            got.await(5, java.util.concurrent.TimeUnit.SECONDS);
            TestHook.dial(null);
        }

        void check() throws Exception {
            t.join(Relay.ANSWER_MS + 10000L);
            ss.close();
            ok("late".equals(why) && dials.get() == 1 && took >= Relay.ANSWER_MS - 500 && took < Relay.ANSWER_MS + 5000,
                    "中継: D の答えが時間内に来なければ Relay.No late・D は1回（" + why + "・D " + dials.get() + "・" + took + " ms）");
        }
    }

    // ---- 少しずつ送る相手（査読役の試し fleet-work/…/review-core/probe.src の P1 を取り込んだ物）

    static final String TUN = "0123456789abcdef0123456789abcdef";

    /**
     * 中継の役で J に OK を返し、その後を 0.7 秒に 1 バイトずつ送る（1回ごとの読みの時間切れには掛からない速さ）。
     * hello＝TLS を通してから正しい hello を少しずつ／それ以外＝握手の頭（ClientHello の形）を少しずつ。join にかかった ms と結果を返す。
     */
    static String slowJoin(final RecvApp book, final boolean hello, final String token) throws Exception {
        final ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final String[] res = {""};
        final long[] took = {-1};
        Thread j = new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                RecvLink l = RecvLink.join(book.me, "172.16.10.5", ss.getLocalPort(), TUN, book, 3000);
                res[0] = "joined";
                if (l != null) l.close();
            } catch (IOException e) {
                res[0] = e.getClass().getSimpleName();
            }
            took[0] = System.currentTimeMillis() - t0;
        });
        j.setDaemon(true);
        j.start();
        try (Socket s = ss.accept()) {
            readLine(s);
            sayLine(s, "OK");
            OutputStream o;
            byte[] f;
            if (hello) {
                SSLContext c = SSLContext.getInstance("TLS");
                c.init(null, new TrustManager[]{TRUST_ALL}, null);
                SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, "x", s.getPort(), true);
                t.setUseClientMode(true);
                t.startHandshake();
                o = t.getOutputStream();
                f = Wire.pack(Wire.JSON, Json.write(Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", token)).getBytes(StandardCharsets.UTF_8));
            } else {
                o = s.getOutputStream();
                f = new byte[60];
                f[0] = 0x16;
                f[1] = 0x03;
                f[2] = 0x01;
                f[3] = 0x01;
                f[4] = 0x00;
                f[5] = 0x01;
            }
            for (int i = 0; i < f.length && j.isAlive(); i++) {
                try {
                    o.write(f[i]);
                    o.flush();
                } catch (IOException e) {
                    break;
                }
                Thread.sleep(700);
            }
        } catch (IOException e) {
            // 受け手が閉じた
        } finally {
            j.join(15000);
            ss.close();
        }
        return res[0] + "/" + took[0];
    }

    /** 中継の役で J に OK を返し、TLS の繋ぐ側として hello を一度に送り、受け手の答えの1枠を読む。join の結果（resume の印か例外の名前）と答え。 */
    static String[] quickJoin(final RecvApp book, Map<String, Object> hello) throws Exception {
        final ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final String[] res = {"", ""};
        Thread j = new Thread(() -> {
            try {
                RecvLink l = RecvLink.join(book.me, "172.16.10.5", ss.getLocalPort(), TUN, book, 3000);
                res[0] = l == null ? "null" : "joined:" + l.resume;
                if (l != null) l.close();
            } catch (IOException e) {
                res[0] = e.getClass().getSimpleName();
            }
        });
        j.setDaemon(true);
        j.start();
        try (Socket s = ss.accept()) {
            readLine(s);
            sayLine(s, "OK");
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{TRUST_ALL}, null);
            SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, "x", s.getPort(), true);
            t.setUseClientMode(true);
            t.startHandshake();
            t.getOutputStream().write(Wire.pack(Wire.JSON, Json.write(hello).getBytes(StandardCharsets.UTF_8)));
            t.getOutputStream().flush();
            t.setSoTimeout(3000);
            res[1] = Json.write(Wire.read(new java.io.DataInputStream(t.getInputStream())).json());
        } finally {
            j.join(8000);
            ss.close();
        }
        return res;
    }

    /** 繋ぎ直しの名乗り（0.5.4）: 待っている着信の resume だけ通し（席は取らない）、違えば no gone。 */
    static void resumeJoin() throws Exception {
        TestHook.dial("127.0.0.1");
        try {
            RecvApp book = new RecvApp(SelfCert.make(), new String[]{"172.16.10.5"}, 0);
            String token = FP.replace('0', 'e');
            book.lines.add(new Line("0123456789abcdef", sha256(token.getBytes(StandardCharsets.US_ASCII)), "回線の電話", true));
            book.awaitCall = "c9";
            book.slot.reserve();   // 今の着信が席にいる（busy）
            String[] a = quickJoin(book, Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", token, "cap", Wire.CAPS, "resume", "c9"));
            ok(a[0].equals("joined:c9") && a[1].contains("\"ok\"") && a[1].contains("back"),
                    "繋ぎ直し: 待っている着信の resume は席が埋まっていても通す・ok に cap back（" + a[0] + " " + a[1] + "）");
            // 監査 7巡目: 繋ぎ直しは着信の時の写しから名乗る＝その kt では覚えを増やさない（減らすだけ）
            String[] k = quickJoin(book, Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", token, "cap", Wire.CAPS, "resume", "c9", "kt", "100.64.0.30"));
            ok(k[0].equals("joined:c9") && book.kts.getOrDefault("0123456789abcdef", "").isEmpty(),
                    "繋ぎ直し: resume の名乗りの kt では覚えを増やさない（" + k[0] + " " + book.kts + "）");
            String[] b = quickJoin(book, Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", token, "resume", "zz"));
            ok(b[0].equals("Denied") && b[1].contains("gone"), "繋ぎ直し: 違う着信の resume は no gone（" + b[0] + " " + b[1] + "）");
            String[] c = quickJoin(book, Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", token));
            ok(c[0].equals("Denied") && c[1].contains("busy"), "繋ぎ直し: resume の無い名乗りは今まで通り（席が埋まっていれば busy）");
            book.awaitCall = null;
            book.slot.release();
            String[] d = quickJoin(book, Json.obj("t", "hello", "v", 1L, "dev", "0123456789abcdef", "token", "0".repeat(64), "resume", "c9"));
            ok(d[0].equals("Denied") && d[1].contains("token"), "繋ぎ直し: 札が違えば resume でも no token");
        } finally {
            TestHook.dial(null);
        }
    }

    static void slowPeers() throws Exception {
        TestHook.dial("127.0.0.1");
        try {
            RecvApp book = new RecvApp(SelfCert.make(), new String[]{"172.16.10.5"}, 0);
            String token = FP.replace('0', 'd');
            book.lines.add(new Line("0123456789abcdef", sha256(token.getBytes(StandardCharsets.US_ASCII)), "回線の電話", true));
            String a = slowJoin(book, true, token);
            long ta = Long.parseLong(a.substring(a.indexOf('/') + 1));
            ok(!a.startsWith("joined") && ta < RecvLink.NAME_MS + 1500, "締め切り: hello を少しずつ送る相手は、握手からの合計 5 秒で切る（" + a + " ms）");
            String b = slowJoin(book, false, token);
            long tb = Long.parseLong(b.substring(b.indexOf('/') + 1));
            ok(!b.startsWith("joined") && tb < RecvLink.NAME_MS + 1500, "締め切り: 握手の頭を少しずつ送る相手も合計 5 秒で切る（" + b + " ms）");
            // 中継の答えの1行を少しずつ送る相手（W の答え）
            final ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            Thread drip = new Thread(() -> {
                try (Socket s = ss.accept()) {
                    readLine(s);
                    for (byte x : "NO offline\n".getBytes(StandardCharsets.US_ASCII)) {
                        s.getOutputStream().write(x);
                        s.getOutputStream().flush();
                        Thread.sleep(400);
                    }
                } catch (Exception ignored) {
                }
            });
            drip.setDaemon(true);
            drip.start();
            long t0 = System.currentTimeMillis();
            boolean threw = throwsAny(() -> Link.waiting(new Pc("X", new String[]{"172.16.10.5"}, ss.getLocalPort(), FP, "", "", "", true), 1000));
            long tc = System.currentTimeMillis() - t0;
            ss.close();
            ok(threw && tc < 2500, "締め切り: 中継の答えの行を少しずつ送る相手は、行ぜんぶの締め切りで切る（" + tc + " ms）");
        } finally {
            TestHook.dial(null);
        }
    }

    /** 回線の核を通さず、版の違う pair を中継ごしに送って、受け手の答えの why を返す。 */
    static String rawPair(int port, String fp, long v) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            sayLine(s, "D " + fp);
            if (!readLine(s).equals("OK")) return "no-ok";
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[]{TRUST_ALL}, null);
            SSLSocket t = (SSLSocket) c.getSocketFactory().createSocket(s, "x", port, true);
            t.setUseClientMode(true);
            t.startHandshake();
            Wire.writeJson(t.getOutputStream(), Json.obj("t", "pair", "v", v, "code", CODE, "name", "回線の電話"));
            Map<String, Object> a = Wire.read(t.getInputStream()).json();
            return Json.str(a, "t") + "/" + Json.str(a, "why");
        }
    }

    /**
     * 回線の核 ⇔ 中継 ⇔ 受け手の核 を本物の TLS で通す。fr＝偽の中継（null＝本物の relay.py・127.0.0.1:port）。
     * 本物の中継は呼び出しの回数に縛りがある（同じ宛先へ 1 分に 6 回）＝本物の時は knock を 4 回までにする。
     */
    static void relayFlow(int port, FakeRelay fr) throws Exception {
        final String tag = fr != null ? "中継: " : "中継（本物）: ";
        final String[] hosts = {"172.16.10.5"};   // 住所は許す網の物のまま、実際に繋ぐ先だけ試験の裏口で 127.0.0.1 へ
        TestHook.dial("127.0.0.1");
        final RecvApp app = new RecvApp(SelfCert.make(), hosts, port);
        try {
            app.start();
            ok(waitFor(() -> app.rc.pingSec() > 0, 5000), tag + "受け手の待ちの線が握手して hi を受けた（合図の間隔 " + app.rc.pingSec() + " 秒）");
            Pc probe = new Pc("X", hosts, port, app.me.fp(), "", "", "", true);
            ok(Link.waiting(probe, 3000), tag + "W＝待っている");
            Pc nobody = new Pc("X", hosts, port, FP, "", "", "", true);
            ok(!Link.waiting(nobody, 3000), tag + "W＝待っていない受け手は NO offline");
            ok(throwsAny(() -> Link.waiting(new Pc("X", new String[]{"172.16.10.5"}, 1, FP, "", "", "", true), 1000)), tag + "W＝中継に届かなければ IOException");

            // 連携（QR 版2）
            final Pc fresh = Pc.fromQr(Pc.relayQr("Handset", hosts, port, app.me.fp(), app.code.open(System.currentTimeMillis())));
            Pc paired = null;
            try (Link l = Link.connect(fresh, "回線の電話", 3000)) {
                paired = l.pc;
            } catch (IOException e) {
                ok(false, tag + "連携で失敗: " + e);
            }
            final Pc pp = paired;
            ok(pp != null && pp.paired() && pp.relay && app.lines.size() == 1 && app.lines.get(0).name.equals("回線の電話")
                    && app.lines.get(0).sha.equals(sha256(pp.token.getBytes(StandardCharsets.US_ASCII))), tag + "QR 版2で連携（受け手は札の SHA-256 だけ覚える）");
            if (pp == null) return;
            ok(refusedWhy(fresh).equals("code"), tag + "使った合言葉は2度使えない（no code）");

            // 着信: ring → answer → active → 音 → ended
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                ok(app.await("named:", 3000) != null, tag + "札で名乗りが通る");
                l.send(Json.obj("t", "ring", "call", "c1", "name", "山田"));
                ok("ring:山田".equals(app.await("ring:", 3000)), tag + "ring で受け手が鳴る");
                RecvSession s = app.slot.current();
                ok(s != null && s.answer(System.currentTimeMillis()), tag + "受け手で出る");
                ok("answer".equals(readT(l)), tag + "受け手の出るが回線へ answer で届く");
                l.send(Json.obj("t", "active", "call", "c1"));
                ok(app.await("audio", 3000) != null, tag + "active で受け手が話し始める");
                l.sendAudio(fr(0x11));
                ok(waitFor(() -> app.jit.got() >= 1, 3000), tag + "回線の声が受け手の溜まりへ届く");
                byte[] got = app.jit.take();
                ok(got.length == 320 && got[0] == 0x11, tag + "届いた声は同じ中身");
                app.link.sendAudio(fr(0x22));
                Wire.Frame a = l.read(3000);
                ok(a.type == Wire.AUDIO && a.body.length == 320 && a.body[0] == 0x22, tag + "受け手の声が回線へ届く");
                l.send(Json.obj("t", "ping"));
                ok("pong".equals(readT(l)), tag + "ping に pong");
                l.send(Json.obj("t", "ended", "call", "c1", "why", "end"));
                ok("done:ended/end".equals(app.await("done:", 3000)), tag + "ended で受け手の着信が終わる");
                ok(waitFor(() -> !app.slot.busy(), 2000), tag + "終われば受け手は次の着信を受けられる");
            }
            ok(refusedWhy(pp.withToken(pp.dev, FP)).equals("token"), tag + "違う札は断られる（no token）");
            Pc gone = new Pc("X", hosts, port, FP, "0123456789abcdef", FP, "", true);
            ok("offline".equals(relayNo(gone)), tag + "待っていない受け手は Relay.No offline（Refused とは別）");
            // 受け手からいつでもかける（0.4b・PROTOCOL-dial.md「段B」）: 回線も中継で待ち、受け手が D で呼ぶ
            outFlow(tag, app, pp, hosts, port);
            if (fr == null) {
                // 本物の中継の合図に答え続けて、待ちの線が続く
                int ps = app.rc.pingSec();
                if (ps <= 5) {
                    Thread.sleep(ps * 2500L + 500);
                    ok(!app.rc.isClosed() && System.currentTimeMillis() - app.rc.lastSeen() < ps * 1000L + 1500, tag + "中継の ping に pong で答えて待ちの線が続く");
                }
                return;
            }

            // 折り返す（PROTOCOL-dial.md）: 回線の Session ⇔ 受け手の RecvSession を本物の TLS で
            dialFlow(tag, app, pp);

            // 鳴らさない
            app.setRing(false);
            ok(refusedWhy(pp).equals("off"), tag + "鳴らさないにした回線は断る（no off）");
            app.setRing(true);
            // 鳴っている時の名乗りは busy
            try (Link l1 = Link.connect(pp, "回線の電話", 3000)) {
                l1.send(Json.obj("t", "ring", "call", "c2", "name", "鈴木"));
                ok("ring:鈴木".equals(app.await("ring:", 3000)), tag + "2つ目の着信が鳴る");
                ok(refusedWhy(pp).equals("busy"), tag + "受け手が鳴っている時の名乗りは no busy");
                l1.send(Json.obj("t", "taken", "call", "c2", "by", "phone"));
                ok("done:taken/phone".equals(app.await("done:", 3000)), tag + "taken で受け手は鳴り止む");
            }
            ok(waitFor(() -> !app.slot.busy(), 2000), tag + "鳴り止めば枠が空く");
            // 受け手が knock に deny
            app.deny = true;
            ok("busy".equals(relayNo(pp)), tag + "受け手が deny を返したら Relay.No busy");
            app.deny = false;
            ok("no/version".equals(rawPair(port, app.me.fp(), 2L)), tag + "版の違う名乗りは no version");
            // 中継の住所が2つ（同じ中継の LAN と Tailscale＝同じ口）: TCP だけ競わせ、D を送るのは先に繋がった1本だけ
            Pc two = new Pc(pp.name, new String[]{"172.16.10.5", "100.64.0.67"}, port, pp.fp, pp.dev, pp.token, "", true);
            int n0 = app.named.get(), a0 = fr.accepts.get(), d0 = fr.dials.get(), k0 = fr.knocks.get();
            try (Link l = Link.connect(two, "回線の電話", 3000)) {
                l.send(Json.obj("t", "probe"));
                ok("pong".equals(readT(l)), tag + "住所が2つでも繋がって probe に pong");
            }
            Thread.sleep(500);
            waitFor(() -> !app.slot.busy(), 2000);
            ok(app.named.get() - n0 == 1, tag + "住所が2つでも名乗りまで通るのは1本（" + (app.named.get() - n0) + "）");
            ok(fr.accepts.get() - a0 >= 3 && fr.dials.get() - d0 == 1 && fr.knocks.get() - k0 == 1,
                    tag + "住所が2つでも D と knock は1回だけ（TCP " + (fr.accepts.get() - a0) + "・D " + (fr.dials.get() - d0) + "・knock " + (fr.knocks.get() - k0) + "）");
            // 先の1本が D の後、答えの前に切れたら、残りの住所で1回だけやり直す
            d0 = fr.dials.get();
            k0 = fr.knocks.get();
            fr.dropD.set(1);
            String host1 = "";
            try (Link l = Link.connect(two, "回線の電話", 3000)) {
                l.send(Json.obj("t", "probe"));
                ok("pong".equals(readT(l)), tag + "D の後に切れた1本の後、残りの住所で通る");
                host1 = l.host;
            } catch (IOException e) {
                ok(false, tag + "D の後に切れた1本の後、残りの住所で通る（" + e + "）");
            }
            ok(fr.dials.get() - d0 == 2 && fr.knocks.get() - k0 == 1 && host1.matches("172\\.16\\.10\\.5|100\\.64\\.0\\.67"),
                    tag + "やり直しは1回・knock は1回（D " + (fr.dials.get() - d0) + "・knock " + (fr.knocks.get() - k0) + "・" + host1 + "）");
            waitFor(() -> !app.slot.busy(), 2000);
            d0 = fr.dials.get();
            fr.dropD.set(2);
            String twice = relayNo(two);
            ok("lost".equals(twice) && fr.dials.get() - d0 == 2, tag + "2本とも答えの前に切れたら諦める（やり直しは1回まで・D " + (fr.dials.get() - d0) + "・" + twice + "）");
            fr.dropD.set(0);
            // 中継の NO はやり直さない
            d0 = fr.dials.get();
            Pc twoGone = new Pc("X", new String[]{"172.16.10.5", "100.64.0.67"}, port, FP, "0123456789abcdef", FP, "", true);
            ok("offline".equals(relayNo(twoGone)) && fr.dials.get() - d0 == 1, tag + "住所が2つでも NO offline はやり直さない（D " + (fr.dials.get() - d0) + "）");
            d0 = fr.dials.get();
            app.deny = true;
            ok("busy".equals(relayNo(two)) && fr.dials.get() - d0 == 1, tag + "住所が2つでも NO busy はやり直さない（D " + (fr.dials.get() - d0) + "）");
            app.deny = false;
            // D を送った後の失敗は Relay.No に包む（回線の係が繋ぎ直して knock を重ねない）
            d0 = fr.dials.get();
            fr.okClose.set(1);
            String tlsWhy = relayNo(two);
            ok("tls".equals(tlsWhy) && fr.dials.get() - d0 == 1, tag + "OK の後に TLS が通らなければ Relay.No tls・D は1回（D " + (fr.dials.get() - d0) + "・" + tlsWhy + "）");
            d0 = fr.dials.get();
            fr.junk.set(1);
            String junkWhy = relayNo(pp);
            ok("lost".equals(junkWhy) && fr.dials.get() - d0 == 1, tag + "住所が1つで答えが読めなければ Relay.No lost・D は1回（D " + (fr.dials.get() - d0) + "・" + junkWhy + "）");
            fr.okClose.set(0);
            fr.junk.set(0);

            // 名乗りが通って ring を待っている線がある間の、2本目の名乗りは busy
            try (Link l1 = Link.connect(pp, "回線の電話", 3000)) {
                ok(app.await("named:", 3000) != null && app.slot.busy(), tag + "名乗りの通った線が席を取る");
                ok(refusedWhy(pp).equals("busy"), tag + "ring の前でも、名乗りの通った線がある間の名乗りは no busy");
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), tag + "その線が閉じれば席が空く");

            // 2本の回線（別々に連携）が本物の線で同時に ring する（席を見ずに両方名乗らせて、ring の所の断りを見る）
            final Pc fresh2 = Pc.fromQr(Pc.relayQr("Handset", hosts, port, app.me.fp(), app.code.open(System.currentTimeMillis())));
            Pc pp2 = null;
            try (Link l = Link.connect(fresh2, "N6000", 3000)) {
                pp2 = l.pc;
            }
            ok(pp2 != null && pp2.paired() && app.lines.size() == 2, tag + "2本目の回線も連携できる");
            app.ignoreSeat = true;
            try (Link l1 = Link.connect(pp, "回線の電話", 3000); Link l2 = Link.connect(pp2, "N6000", 3000)) {
                app.await("named:", 3000);
                app.await("named:", 3000);
                l1.send(Json.obj("t", "ring", "call", "r1", "name", "一"));
                ok("ring:一".equals(app.await("ring:", 3000)), tag + "1本目の回線の ring で鳴る");
                l2.send(Json.obj("t", "ring", "call", "r2", "name", "二"));
                Wire.Frame f2 = l2.read(3000);
                Map<String, Object> m2 = f2.json();
                ok(Json.str(m2, "t").equals("no") && Json.str(m2, "why").equals("busy") && throwsAny(() -> l2.read(3000)),
                        tag + "同時に鳴った2本目の回線の ring は no busy で断って閉じる");
                ok(app.slot.current() != null && app.slot.current().who().equals("一"), tag + "鳴っているのは1本目のまま");
                l1.send(Json.obj("t", "taken", "call", "r1", "by", "pc"));
                ok("done:taken/pc".equals(app.await("done:", 3000)), tag + "1本目の taken で鳴り止む");
            } finally {
                app.ignoreSeat = false;
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), tag + "2本とも終われば席が空く");

            // 通話の途中で線が切れる（回線が落ちた）→ 音が止まり席が空く
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                app.await("named:", 3000);
                l.send(Json.obj("t", "ring", "call", "m1", "name", "途中"));
                app.await("ring:", 3000);
                app.slot.current().answer(System.currentTimeMillis());
                readT(l);
                l.send(Json.obj("t", "active", "call", "m1"));
                ok(app.await("audio", 3000) != null, tag + "話している");
            }
            ok(app.await("audiostop", 3000) != null && "done:lost/".equals(app.await("done:", 3000)), tag + "通話の途中で線が切れたら audioStop と「切れた」");
            ok(waitFor(() -> !app.slot.busy(), 3000), tag + "通話の途中で切れても席が空く");

            // Android 側の手（Fx）が例外を投げても、着信は進み、席が空く
            app.throwFx = true;
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                app.await("named:", 3000);
                l.send(Json.obj("t", "ring", "call", "x1", "name", "例外"));
                ok("ring:例外".equals(app.await("ring:", 3000)), tag + "Fx が例外を投げても鳴る");
                ok(app.slot.current().answer(System.currentTimeMillis()) && "answer".equals(readT(l)), tag + "Fx が例外を投げても出られる");
                l.send(Json.obj("t", "ended", "call", "x1", "why", "end"));
                ok("done:ended/end".equals(app.await("done:", 3000)), tag + "Fx が例外を投げても終わる");
            } finally {
                app.throwFx = false;
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), tag + "Fx が例外を投げても席が空く");

            // join の中で ok を返す前に席を取る（Book.seat）
            app.seatedEarly = null;
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                app.await("named:", 3000);
                ok(Boolean.TRUE.equals(app.seatedEarly), tag + "ok を返す前に席を取っている（RecvSession を作る前から busy）");
            }
            ok(waitFor(() -> !app.slot.busy(), 3000), tag + "その線が閉じれば席が空く（前もっての席は残らない）");

            // 札の通った回線が ping だけ流し続けても、10 秒で ring が来なければ切られ、席が空く
            long t0 = System.currentTimeMillis();
            long cut = -1;
            String cutBy = "";
            int pongs = 0;
            try (Link l = Link.connect(pp, "回線の電話", 3000)) {
                app.await("named:", 3000);
                while (System.currentTimeMillis() - t0 < 15000) {
                    l.send(Json.obj("t", "ping"));
                    if ("pong".equals(readT(l))) pongs++;
                    Thread.sleep(2000);
                }
            } catch (IOException e) {
                cut = System.currentTimeMillis() - t0;
                cutBy = e.getClass().getSimpleName();
            }
            ok(pongs >= 3 && cut >= RecvSession.NAMED_MS - 500 && cut <= RecvSession.NAMED_MS + 4000,
                    tag + "ping だけ送り続ける回線は 10 秒で切られる（pong " + pongs + "・" + cut + " ms）");
            ok("EOFException".equals(cutBy), tag + "受け手が閉じた線は、回線から見て普通の閉じ（TLS の閉じの合図が届く・" + cutBy + "）");
            ok(waitFor(() -> !app.slot.busy(), 2000), tag + "ping だけの回線が切られたら席が空く");

            // 名乗りの答えが来ない（OK と握手の後に受け手が黙る）→ Relay.No name・D は1回
            fr.silent = SelfCert.make();
            d0 = fr.dials.get();
            Pc mute = new Pc("S", hosts, port, fr.silent.fp(), "0123456789abcdef", FP, "", true);
            String nameWhy;
            try (Link l = Link.connect(mute, "回線の電話", 1500)) {
                nameWhy = "accepted";
            } catch (Relay.No e) {
                nameWhy = e.why;
            } catch (IOException e) {
                nameWhy = "other:" + e;
            }
            fr.silent = null;
            ok("name".equals(nameWhy) && fr.dials.get() - d0 == 1, tag + "名乗りの答えが来なければ Relay.No name・D は1回（D " + (fr.dials.get() - d0) + "・" + nameWhy + "）");
            // 待ちの線の合図
            fr.pingAll();
            ok(waitFor(() -> fr.pongs.get() >= 1, 3000), tag + "待ちの線の ping に pong");
            // 合図が途絶えたら自分で切る
            fr.ping = 1;
            final RecvApp app2 = new RecvApp(SelfCert.make(), hosts, port);
            try {
                app2.start();
                ok(waitFor(() -> app2.rc.pingSec() == 1, 3000), tag + "2台目の受け手も待てる");
                Pc p2 = new Pc("X", hosts, port, app2.me.fp(), "", "", "", true);
                ok(Link.waiting(p2, 3000), tag + "2台目も W＝待っている");
                String why = app2.await("relay:", 5000);
                ok("relay:SocketTimeoutException".equals(why), tag + "合図が 間隔×2 来なければ待ちの線を自分で切る（" + why + "）");
                ok(waitFor(() -> { try { return !Link.waiting(p2, 3000); } catch (IOException e) { return false; } }, 3000), tag + "切れた受け手は W で NO offline");
            } finally {
                app2.close();
                fr.ping = 300;
            }
            fr.ping = 100000;
            final RecvApp app3 = new RecvApp(SelfCert.make(), hosts, port);
            try {
                app3.start();
                ok(waitFor(() -> app3.rc.pingSec() > 0, 3000) && app3.rc.pingSec() == RelayClient.PING_MAX_SEC, tag + "長すぎる合図の間隔は 1 時間として扱う（" + app3.rc.pingSec() + "）");
            } finally {
                app3.close();
                fr.ping = 300;
            }
            app.rc.close();
            ok("relay:closed".equals(app.await("relay:", 3000)), tag + "close で待ちの線が止まる（run が返る）");
        } finally {
            app.close();
            TestHook.dial(null);
        }
    }
}
