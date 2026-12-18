import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.kobaaiapps.tsumugi.core.CamKeep;
import io.github.kobaaiapps.tsumugi.core.CamOps;
import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.Nets;
import io.github.kobaaiapps.tsumugi.core.Pcm;
import io.github.kobaaiapps.tsumugi.core.RecName;
import io.github.kobaaiapps.tsumugi.core.RecvSession;
import io.github.kobaaiapps.tsumugi.core.Session;
import io.github.kobaaiapps.tsumugi.core.VoipAfter;
import io.github.kobaaiapps.tsumugi.core.VoipApps;
import io.github.kobaaiapps.tsumugi.core.VoipNote;
import io.github.kobaaiapps.tsumugi.core.VoipState;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * LINE の通話の取り次ぎ（段L2・設計メモ（非公開））の核の試験: 知らせの見分け（VoipNote）・様子の決め方（VoipState）・48kHz への直し（Pcm.Up3）・
 * VoipState の様子で Session を回した時の流れ。javac と java だけ（test.sh が呼ぶ）。
 */
public class VoipTest {
    static int fails = 0, n = 0;

    static void ok(boolean c, String what) {
        n++;
        if (c) System.out.println("ok   " + what);
        else {
            fails++;
            System.out.println("NG   " + what);
        }
    }

    public static void main(String[] args) {
        // 試しの許す網（本物の許可した網は試験に書かない＝本物の範囲は private/PrivateTest が見る・CoreTest と同じ）
        String nets = "172.16.10.0/24=試しA,172.16.100.0/24=試しB";
        if (!Nets.use(nets)) {
            System.out.println("NG   試しの網を決められない: " + nets);
            System.exit(1);
        }
        note();
        after();
        state();
        up3();
        flow();
        mark();
        recName();
        back();
        apps();
        waTg();
        camKeep();
        System.out.println();
        System.out.println(fails == 0 ? "LINE の核: 全部通った（" + n + "）" : "LINE の核: " + fails + " 件落ちた（" + n + " 件中）");
        System.exit(fails > 0 ? 1 : 0);
    }

    /**
     * 0.5.17 ビデオで回線の電話へ戻した後、カメラの守りを通話の終わりまで残す間の決め（core/CamKeep）。
     * 知らせ（着信・通話中）と音の形（mode 2・3・取り込み）のどれか1つでも残れば残す・全部消えて QUIET_MS 続いたら END・
     * 通話の印（通話中の知らせ・mode 2/3・取り込み）を一度も見ていない間は、残し始めと最後の ringing の遅い方から GRACE_MS まで END にしない
     * （ringing は続いているには数えるが通話の印ではない）・上限 MAX_MS で CAP。
     */
    static void camKeep() {
        final long Q = CamKeep.QUIET_MS;
        ok(CamKeep.QUIET_MS == 3000 && CamKeep.GRACE_MS == VoipState.CONNECT_MS + CamKeep.QUIET_MS && CamKeep.GRACE_MS == 11_000
                && CamKeep.RING_MS == 120_000 && CamKeep.MAX_MS == 4 * 3600_000L, "カメラを残す: 長さ（3 秒・猶予 11 秒・鳴り 120 秒・上限 4 時間）");
        // 印が1つだけの時は残す（ほかが全部消えていても）
        ok(new CamKeep(0).feed(false, true, 0, false, 10_000) == CamKeep.Act.KEEP, "カメラを残す: 通話中の知らせだけ＝残す");
        ok(new CamKeep(0).feed(true, false, 0, false, 10_000) == CamKeep.Act.KEEP, "カメラを残す: 着信の知らせだけ＝残す");
        ok(new CamKeep(0).feed(false, false, 3, false, 10_000) == CamKeep.Act.KEEP, "カメラを残す: 音の形（mode 3）だけ＝残す（Telegram は通話中の知らせが無い）");
        ok(new CamKeep(0).feed(false, false, 2, false, 10_000) == CamKeep.Act.KEEP, "カメラを残す: mode 2（SIM で保留）だけ＝残す");
        ok(new CamKeep(0).feed(false, false, 0, true, 10_000) == CamKeep.Act.KEEP, "カメラを残す: そのアプリの取り込みだけ＝残す");
        ok(new CamKeep(0).feed(null, false, 0, false, 10_000) == CamKeep.Act.KEEP && new CamKeep(0).feed(false, null, 0, false, 10_000) == CamKeep.Act.KEEP
                && new CamKeep(0).feed(null, null, 0, false, 10_000) == CamKeep.Act.KEEP, "カメラを残す: 知らせを読めない（null）＝残す");
        // 印を見た後に全部消えた: QUIET_MS 未満は残す・ちょうどで END
        CamKeep a = new CamKeep(0);
        ok(a.feed(false, true, 3, true, 1000) == CamKeep.Act.KEEP, "カメラを残す: 通話中（全部の印）＝残す");
        ok(a.feed(false, false, 0, false, 2000) == CamKeep.Act.KEEP, "カメラを残す: 全部消えた直後＝まだ残す");
        ok(a.feed(false, false, 0, false, 2000 + Q - 1) == CamKeep.Act.KEEP, "カメラを残す: 全部消えて QUIET_MS 未満（1ms 前）＝残す");
        ok(a.feed(false, false, 0, false, 2000 + Q) == CamKeep.Act.END, "カメラを残す: 全部消えて QUIET_MS ちょうど＝終わり（戻す）");
        ok(a.feed(false, true, 3, true, 2000 + Q + 500) == CamKeep.Act.END && a.feed(false, false, 0, false, 99_999) == CamKeep.Act.END,
                "カメラを残す: END の後の feed は同じ答え（戻すのは1回）");
        // 途中で戻ったら数え直し
        CamKeep b = new CamKeep(0);
        b.feed(false, true, 0, false, 1000);
        b.feed(false, false, 0, false, 2000);
        ok(b.feed(false, false, 0, false, 4000) == CamKeep.Act.KEEP, "カメラを残す: 消えて 2 秒（途中）＝残す");
        ok(b.feed(false, false, 3, false, 4500) == CamKeep.Act.KEEP, "カメラを残す: 途中で音の形が戻った＝残す");
        ok(b.feed(false, false, 0, false, 5000) == CamKeep.Act.KEEP && b.feed(false, false, 0, false, 5000 + Q - 1) == CamKeep.Act.KEEP,
                "カメラを残す: 戻った後はまた消えた所から数え直す（前の消え始めから数えない）");
        ok(b.feed(false, false, 0, false, 5000 + Q) == CamKeep.Act.END, "カメラを残す: 数え直して QUIET_MS で終わり");
        CamKeep b2 = new CamKeep(0);
        b2.feed(false, true, 0, false, 500);
        b2.feed(false, false, 0, false, 1000);
        b2.feed(null, false, 0, false, 3000);   // 読めない回＝数えを戻す
        b2.feed(false, false, 0, false, 3000);   // ここから数え直し
        ok(b2.feed(false, false, 0, false, 3000 + Q - 1) == CamKeep.Act.KEEP && b2.feed(false, false, 0, false, 3000 + Q) == CamKeep.Act.END,
                "カメラを残す: 読めない回（null）も数えを戻す");
        // 印を一度も見ないまま: GRACE_MS までは終わりにしない（Telegram は出てから mode 3 まで最長 8 秒）
        CamKeep g = new CamKeep(0);
        ok(g.feed(false, false, 0, false, 0) == CamKeep.Act.KEEP && g.feed(false, false, 0, false, Q) == CamKeep.Act.KEEP
                && g.feed(false, false, 0, false, CamKeep.GRACE_MS - 1) == CamKeep.Act.KEEP, "カメラを残す: 一度も印を見ないまま GRACE_MS 未満は END にしない");
        ok(g.feed(false, false, 0, false, CamKeep.GRACE_MS) == CamKeep.Act.END, "カメラを残す: 一度も印を見ないまま GRACE_MS で終わり（鳴らずに終わった着信でも戻る）");
        CamKeep g2 = new CamKeep(0);
        g2.feed(false, false, 0, false, 100);
        ok(g2.feed(false, false, 3, false, 9000) == CamKeep.Act.KEEP && g2.feed(false, false, 0, false, 9500) == CamKeep.Act.KEEP
                && g2.feed(false, false, 0, false, 9500 + Q) == CamKeep.Act.END, "カメラを残す: 8 秒後に mode 3 が現れた（Telegram）＝残す・その後に消えて QUIET_MS で終わり");
        CamKeep g3 = new CamKeep(1000);   // 残し始めが 0 でない時も、猶予は残し始めから
        g3.feed(false, false, 0, false, 1000);
        ok(g3.feed(false, false, 0, false, 1000 + CamKeep.GRACE_MS - 1) == CamKeep.Act.KEEP && g3.feed(false, false, 0, false, 1000 + CamKeep.GRACE_MS) == CamKeep.Act.END,
                "カメラを残す: 猶予は残し始めから（時計が 0 でなくても）");
        // 鳴っているだけの印は残し始めから RING_MS まで
        CamKeep r = new CamKeep(0);
        ok(r.feed(true, false, 0, false, CamKeep.RING_MS - 1) == CamKeep.Act.KEEP, "カメラを残す: 鳴っているだけ・RING_MS 未満＝残す");
        // 窓の外の ringing は数えない＝静けさの数えが始まる。ただし最後に窓の内で見た時刻（RING_MS - 1）から GRACE_MS までは END にしない（通話の印を見ていない）
        ok(r.feed(true, false, 0, false, CamKeep.RING_MS) == CamKeep.Act.KEEP && r.feed(true, false, 0, false, CamKeep.RING_MS + Q) == CamKeep.Act.KEEP
                && r.feed(true, false, 0, false, CamKeep.RING_MS - 1 + CamKeep.GRACE_MS - 1) == CamKeep.Act.KEEP, "カメラを残す: 鳴っているだけが RING_MS で数えなくなる（窓の内で最後に見てから GRACE_MS の 1ms 前は残す）");
        ok(r.feed(true, false, 0, false, CamKeep.RING_MS - 1 + CamKeep.GRACE_MS) == CamKeep.Act.END, "カメラを残す: 窓の外の鳴りは数えない（窓の内で最後に見てから GRACE_MS ちょうどで終わり）");
        CamKeep r2 = new CamKeep(0);
        r2.feed(true, false, 0, false, 1000);
        ok(r2.feed(true, true, 0, false, CamKeep.RING_MS + Q + 1) == CamKeep.Act.KEEP, "カメラを残す: 鳴りが RING_MS を過ぎても通話中の知らせがあれば残す");
        // 通話の印を見た後（seen が真）でも、窓の内の ringing だけが残る間は残す（ringing を残す側から外す変異を落とす）
        CamKeep r3 = new CamKeep(0);
        r3.feed(false, true, 0, false, 1000);
        r3.feed(true, false, 0, false, 2000);
        ok(r3.seen() && r3.feed(true, false, 0, false, 2000 + Q) == CamKeep.Act.KEEP, "カメラを残す: 通話の印を見た後も、窓の内の ringing だけが残る間は残す");
        // 着信の知らせは通話の印ではない（seen を立てない）: 回線の電話の人が出て ringing が消えても、Telegram は mode 3 まで最長 8 秒空く（実機の指摘）
        CamKeep rg = new CamKeep(0);
        rg.feed(true, false, 0, false, 1000);
        rg.feed(false, false, 0, false, 2000);
        ok(!rg.seen() && rg.feed(false, false, 0, false, 7000) == CamKeep.Act.KEEP,
                "カメラを残す: ringing が消えて 6 秒空いても（静けさ QUIET_MS を過ぎても）END にしない・ringing では seen を立てない");
        ok(rg.feed(false, false, 3, false, 7500) == CamKeep.Act.KEEP && rg.seen() && rg.feed(false, false, 0, false, 8000) == CamKeep.Act.KEEP
                && rg.feed(false, false, 0, false, 8000 + Q - 1) == CamKeep.Act.KEEP && rg.feed(false, false, 0, false, 8000 + Q) == CamKeep.Act.END, "カメラを残す: ringing → 消える → 6 秒空き → mode 3 ＝残す（その後消えて QUIET_MS で終わり）");
        CamKeep rg2 = new CamKeep(0);
        rg2.feed(true, false, 0, false, 1000);
        rg2.feed(false, false, 0, false, 1500);
        ok(rg2.feed(false, false, 0, false, 1000 + CamKeep.GRACE_MS - 1) == CamKeep.Act.KEEP, "カメラを残す: ringing が消えて GRACE_MS の 1ms 前＝残す");
        ok(rg2.feed(false, false, 0, false, 1000 + CamKeep.GRACE_MS) == CamKeep.Act.END, "カメラを残す: ringing が消えて GRACE_MS ちょうど＝終わり");
        CamKeep rg3 = new CamKeep(0);
        rg3.feed(true, false, 0, false, 1000);
        rg3.feed(true, false, 0, false, 9000);   // 鳴り続けた＝最後に見た時刻は 9000
        rg3.feed(false, false, 0, false, 9500);
        ok(rg3.feed(false, false, 0, false, 9000 + CamKeep.GRACE_MS - 1) == CamKeep.Act.KEEP && rg3.feed(false, false, 0, false, 9000 + CamKeep.GRACE_MS) == CamKeep.Act.END,
                "カメラを残す: 猶予は最後に ringing を見た時刻から");
        // 印が1つだけ: 猶予を過ぎた後の時刻 t で feed → t+QUIET_MS でもう一度 feed → 残す（最初の静けさで KEEP を返すだけでは印の有無が分からない）
        ok(!keepsTwice(false, false, 0, false), "カメラを残す（対照）: 印が何も無ければ 2 回目で終わる");
        ok(keepsTwice(false, true, 0, false), "カメラを残す: 通話中の知らせだけ＝QUIET_MS 後も残す");
        ok(keepsTwice(false, false, 2, false), "カメラを残す: mode 2 だけ＝QUIET_MS 後も残す");
        ok(keepsTwice(false, false, 3, false), "カメラを残す: mode 3 だけ＝QUIET_MS 後も残す");
        ok(keepsTwice(false, false, 0, true), "カメラを残す: 取り込みだけ＝QUIET_MS 後も残す");
        ok(keepsTwice(true, false, 0, false), "カメラを残す: 着信の知らせだけ（窓の内）＝QUIET_MS 後も残す");
        ok(keepsTwice(false, null, 0, false), "カメラを残す: 通話中の知らせが null（読めない）だけ＝QUIET_MS 後も残す");
        ok(keepsTwice(null, false, 0, false), "カメラを残す: 着信の知らせが null（読めない）だけ＝QUIET_MS 後も残す");
        // 印にしない mode（0・1・4）: 通話の印を見た後に QUIET_MS 続けば終わり
        for (int m : new int[] {0, 1, 4}) {
            CamKeep nm = new CamKeep(0);
            nm.feed(false, true, 0, false, 1000);
            nm.feed(false, false, m, false, 2000);
            ok(nm.feed(false, false, m, false, 2000 + Q - 1) == CamKeep.Act.KEEP && nm.feed(false, false, m, false, 2000 + Q) == CamKeep.Act.END,
                    "カメラを残す: mode " + m + " は通話の印にしない（QUIET_MS 続けば終わり）");
        }
        // 上限
        CamKeep c = new CamKeep(0);
        ok(c.feed(false, true, 3, true, CamKeep.MAX_MS - 1) == CamKeep.Act.KEEP, "カメラを残す: 上限の 1ms 前＝残す");
        ok(c.feed(false, true, 3, true, CamKeep.MAX_MS) == CamKeep.Act.CAP, "カメラを残す: MAX_MS で CAP（印が全部あっても KEEP より先・戻す）");
        ok(c.feed(false, false, 0, false, CamKeep.MAX_MS + 1) == CamKeep.Act.CAP && c.feed(false, true, 3, true, CamKeep.MAX_MS + 2) == CamKeep.Act.CAP,
                "カメラを残す: CAP の後の feed は同じ答え");
        CamKeep c2 = new CamKeep(5000);
        ok(c2.feed(null, null, 3, true, 5000 + CamKeep.MAX_MS - 1) == CamKeep.Act.KEEP && c2.feed(null, null, 3, true, 5000 + CamKeep.MAX_MS) == CamKeep.Act.CAP,
                "カメラを残す: 上限は残し始めから（読めない回・印がずっと有っても）");
    }

    /** 印が1つだけの時、猶予を過ぎた時刻 t と t+QUIET_MS の 2 回の feed のどちらも KEEP か（印が無ければ 2 回目は END）。 */
    private static boolean keepsTwice(Boolean ringing, Boolean ongoing, int mode, boolean rec) {
        final long t = CamKeep.GRACE_MS + 1000;
        CamKeep k = new CamKeep(0);
        return k.feed(ringing, ongoing, mode, rec, t) == CamKeep.Act.KEEP
                && k.feed(ringing, ongoing, mode, rec, t + CamKeep.QUIET_MS) == CamKeep.Act.KEEP;
    }

    /** 0.5.16 カメラの見張りの読み分け（core/CamOps）: logcat -v epoch,uid の CameraService の行・/proc の uid・当たりの条件。 */
    static void camWatch() {
        String real = "         1795841025.747  1047   602   602 I CameraService: CameraService::connect call (PID 3519 \"io.github.kobaaiapps.fakecall\", camera ID 1) and Camera API version 2";
        CamOps.Conn c = CamOps.connectLine(real);
        ok(c != null && c.fromServer() && c.writer.equals("1047") && c.ms == 1795841025747L && c.pid == 3519 && c.pkg.equals("io.github.kobaaiapps.fakecall") && c.cam.equals("1"),
                "カメラの行: 本物の行（Android 16 のエミュレーター）を読む（書き手 1047・時刻 ms・PID・パッケージ・camera ID）");
        CamOps.Conn fake = CamOps.connectLine(real.replace("  1047   602   602 I", "  10220  4000  4000 I"));
        ok(fake != null && !fake.fromServer() && fake.writer.equals("10220") && fake.pkg.equals("io.github.kobaaiapps.fakecall"),
                "カメラの行: 書き手が cameraserver でない（アプリが同じ札で書いた偽の行）は fromServer が偽");
        CamOps.Conn named = CamOps.connectLine(real.replace("  1047 ", "  cameraserver "));
        ok(named != null && named.fromServer() && named.writer.equals("cameraserver") && named.pid == 3519, "カメラの行: 書き手が名前（cameraserver）で出る形も読む");
        ok(!CamOps.connectLine(real.replace("  1047 ", "  u0_a220 ")).fromServer(), "カメラの行: 書き手が別の名前なら偽");
        ok(CamOps.connectLine(real.replace("io.github.kobaaiapps.fakecall", "com.android.camera2")).pkg.equals("com.android.camera2"), "カメラの行: ほかのパッケージも読む（当たりかは camWhy で決める）");
        ok(CamOps.connectLine(real.replace(" I CameraService", " E CameraService")) == null, "カメラの行: E の行は読まない");
        ok(CamOps.connectLine(real.replace(" CameraService:", " OtherTag:")) == null, "カメラの行: 札が違う行は読まない");
        ok(CamOps.connectLine("1795841025.747  1047   602   602 I CameraService: CameraService::disconnect call (PID 3519 \"io.github.kobaaiapps.fakecall\")") == null, "カメラの行: connect 以外の行は読まない");
        ok(CamOps.connectLine("1795841025.747  1047   602   602 I CameraService: CameraService::connect call (PID x \"a.b\", camera ID 1)") == null
                        && CamOps.connectLine("garbage") == null && CamOps.connectLine("") == null && CamOps.connectLine(null) == null
                        && CamOps.connectLine("1795841025.747  1047 602 I CameraService: CameraService::connect call (PID 1 \"a.b\", camera ID 1)") == null,
                "カメラの行: 形の崩れ（PID が数でない・欄が足りない・ごみ・空・null）は null");
        ok(CamOps.connectLine("1795841025.7  1047  602  602 I CameraService: CameraService::connect call (PID 5 \"a.b\", camera ID 0)").ms == 1795841025700L
                        && CamOps.connectLine("1795841025.123456  1047  602  602 I CameraService: CameraService::connect call (PID 5 \"a.b\", camera ID 0)").ms == 1795841025123L,
                "カメラの行: 小数部の桁が違っても ms に直す");
        ok(CamOps.sinceArg(1795841025747L).equals("1795841025.747") && CamOps.sinceArg(1795841025007L).equals("1795841025.007"), "カメラ: logcat -T に渡す時刻は 秒.ミリ秒");
        ok(CamOps.sinceArg(-5).equals("0.000") && CamOps.sinceArg(-1795841025747L).equals("0.000") && CamOps.sinceArg(0).equals("0.000"), "カメラ: logcat -T の時刻が負なら 0.000（負の字を渡さない）");
        String pad = " ".repeat(600 - real.length());
        ok(real.length() < 600 && (pad + real).length() == 600 && CamOps.connectLine(pad + real) != null && CamOps.connectLine(" " + pad + real) == null,
                "カメラの行: 600 字まで読む・600 字を越える行は読まない");
        CamOps.Conn ten = CamOps.connectLine(real.replace("camera ID 1)", "camera ID 10)"));
        ok(ten != null && ten.cam.equals("10") && ten.pid == 3519, "カメラの行: camera ID が 2 桁（10）でも読む");

        ok(CamOps.procUid("Name:\tfakecall\nUmask:\t0077\nUid:\t10220\t10220\t10220\t10220\nGid:\t10220\t10220\n") == 10220, "/proc の uid: Uid: の最初の数");
        ok(CamOps.procUid("Name:\tx\nGid:\t1\n") == -1 && CamOps.procUid("") == -1 && CamOps.procUid(null) == -1 && CamOps.procUid("Uid:\tabc\n") == -1, "/proc の uid: 無い・読めない＝-1");
        ok(CamOps.procUid("Name:\tx\nNSuid: 5\n") == -1 && CamOps.procUid("Name:\tx Uid: 5\n") == -1 && CamOps.procUid("Name:\tx Uid: 5\nUid:\t77\t77\n") == 77,
                "/proc の uid: 「Uid:」が行の途中（NSuid: 5 等）にある形は読まない・行の頭の Uid: を読む");
        ok(CamOps.procUid("Uid:\n5\n") == -1 && CamOps.procUid("Uid:  \n 5\n") == -1 && CamOps.procUid("Uid: 5\n") == 5 && CamOps.procUid("Uid:\t \t9\t9\n") == 9,
                "/proc の uid: 「Uid:」の後の改行を越えて次の行の数を読まない（空白・タブは越える）");

        long since = 1795841025000L;
        ok(CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, since, 10220), "当たり: 書き手 cameraserver・パッケージ一致・時刻が後・/proc の uid が同じ");
        ok(!CamOps.camHit(fake, "io.github.kobaaiapps.fakecall", 10220, since, 10220) && CamOps.camWhy(fake, "io.github.kobaaiapps.fakecall", 10220, since, 10220).contains("偽の行"),
                "当たり: 書き手が cameraserver でない偽の行は当たらない（捨てた訳に出る）");
        ok(!CamOps.camHit(c, "org.telegram.messenger", 10220, since, 10220) && CamOps.camWhy(c, "org.telegram.messenger", 10220, since, 10220).equals("別のアプリ"), "当たり: ほかのパッケージは当たらない");
        ok(!CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, since + 1000, 10220) && CamOps.camWhy(c, "io.github.kobaaiapps.fakecall", 10220, since + 1000, 10220).contains("前の行"),
                "当たり: 見張りを始める前の行（古い時刻）は当たらない");
        ok(CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, c.ms, 10220) && !CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, c.ms + 1, 10220), "当たり: 時刻は始めた時刻と同じ以降（≥）");
        ok(!CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, since, 10999) && CamOps.camWhy(c, "io.github.kobaaiapps.fakecall", 10220, since, 10999).contains("uid"), "当たり: /proc の uid が取り次ぎ先と違えば当たらない（PID の使い回し）");
        ok(!CamOps.camHit(c, "io.github.kobaaiapps.fakecall", 10220, since, -1) && CamOps.camWhy(c, "io.github.kobaaiapps.fakecall", 10220, since, -1).contains("/proc を読めない"),
                "当たり: /proc を読めない（-1）時は当たりにしない（記録に読めないと出る）");
        ok(!CamOps.camHit(null, "io.github.kobaaiapps.fakecall", 10220, since, 10220), "当たり: 行が読めなければ当たらない");
        ok(CamOps.needProc(c, "io.github.kobaaiapps.fakecall", since) && !CamOps.needProc(fake, "io.github.kobaaiapps.fakecall", since) && !CamOps.needProc(c, "a.b", since)
                        && !CamOps.needProc(c, "io.github.kobaaiapps.fakecall", since + 1000) && !CamOps.needProc(null, "x", 0),
                "当たり: /proc を読むのは書き手・パッケージ・時刻が合った行だけ");

        ok(CamOps.pidOf("12345\n") == 12345 && CamOps.pidOf(" 77 ") == 77 && CamOps.pidOf("1") == -1 && CamOps.pidOf("abc") == -1 && CamOps.pidOf("") == -1
                        && CamOps.pidOf(null) == -1 && CamOps.pidOf("12 34") == -1,
                "logcat の pid の控え: 数字だけ・2 以上");
        ok(CamOps.isLogcat("logcat\0-v\0epoch,uid\0-T\0t\0-s\0CameraService:I\0")
                        && CamOps.isLogcat("/system/bin/logcat\0-v\0epoch,uid\0-T\0t\0-s\0CameraService:I\0")
                        && !CamOps.isLogcat("/system/bin/logcat\0-v\0x\0") && !CamOps.isLogcat("logcat\0-d\0")
                        && CamOps.isLogcat("sh\0-c\0echo $$; exec logcat -v epoch,uid -T 1.000 -s CameraService:I\0")
                        && !CamOps.isLogcat("system_server\0") && !CamOps.isLogcat("sh\0-c\0sleep 100\0") && !CamOps.isLogcat("") && !CamOps.isLogcat(null)
                        && !CamOps.isLogcat("com.example.logcatviewer\0"),
                "logcat の取り残し: /proc/<pid>/cmdline が見張りの形の logcat の物だけ止める（ほかの物・人の logcat は触らない）");
        ok(!CamOps.isLogcat("logcat\0-v\0epoch,uid\0-T\0t\0")                                  // -s CameraService:I が無い
                        && !CamOps.isLogcat("logcat\0-T\0t\0-s\0CameraService:I\0")            // -v epoch,uid が無い
                        && !CamOps.isLogcat("logcat\0-v\0epoch,uid\0-s\0CameraService:IV\0")   // 部分一致（CameraService:IV）
                        && !CamOps.isLogcat("logcat\0-v\0epoch,uid\0-s\0XCameraService:I\0")
                        && !CamOps.isLogcat("logcat\0-v\0epoch,uidx\0-s\0CameraService:I\0")
                        && !CamOps.isLogcat("logcat\0-s\0epoch,uid\0-v\0CameraService:I\0")    // 値の置き場が逆（引数ごとの組で見る）
                        && !CamOps.isLogcat("logcat\0-v\0epoch,uid CameraService:I\0")         // 1 つの引数に詰めた形
                        && CamOps.isLogcat("logcat\0-s\0CameraService:I\0-v\0epoch,uid\0-T\0t\0"),
                "logcat の取り残し: -v の次が epoch,uid かつ -s の次が CameraService:I の両方が引数ごとに完全一致した時だけ（片方だけ・部分一致は止めない）");
    }

    /**
     * 0.5.16 監査: 受け手の線が閉じた・切れた後（SOLO＝letGo の後・繋ぎ直しの待ち＝pcDown の後）にビデオと分かって abort(f7video) が来ても、
     * 受け手へ ended を送り直さず（送る線が無い）、後始末（audioStop）と終わりの知らせ（done f7video）は1回ずつ。
     */
    static void f7videoAfter() {
        // SOLO（Telegram・letGo の後＝受け手の線は閉じた・混ぜ場は残っている）
        Fx f = new Fx();
        VoipState v = new VoipState(true);
        Session s = new Session(f, "fv1", "Telegram", 1, 0).lateGuard().app("telegram").back(60);
        s.callState(v.feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        s.pcUp(0, false);
        s.pcMsg(0, "answer", 100);
        s.answerSent(200);
        v.answered(200);
        s.callState(v.feed(VoipNote.Kind.NONE, 3, false, 1000), 1000);
        ok(s.letGo(Session.WHY_F7CUT) && s.state() == Session.St.SOLO && f.n("send 0 ended") == 1 && f.n("audioStop") == 0, "ビデオ後: letGo で SOLO（ended f7cut は 1 回・audioStop はまだ）");
        s.abort(Session.WHY_F7VIDEO);
        ok(s.state() == Session.St.DONE && f.n("send 0 ended") == 1 && f.endedWhy.equals("f7cut") && f.n("audioStop") == 1 && f.n("done f7video") == 1 && f.n("done") == 1,
                "ビデオ後: SOLO（letGo の後）の abort(f7video)＝ended を送り直さない・audioStop 1・done f7video 1");
        s.abort(Session.WHY_F7VIDEO);
        ok(f.n("audioStop") == 1 && f.n("done") == 1, "ビデオ後: abort を重ねても後始末・終わりの知らせは 1 回きり");

        // 繋ぎ直しの待ち（LINE・話している間に線が切れた＝SOLO で待つ）
        Fx g = new Fx();
        VoipState w = new VoipState();
        Session t = new Session(g, "fv2", "LINE", 1, 0).lateGuard().app("line").back(60);
        t.callState(w.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        t.pcUp(0, false);
        t.pcMsg(0, "answer", 100);
        t.answerSent(200);
        t.callState(w.feed(VoipNote.Kind.ONGOING, 3, true, 1000), 1000);
        t.pcDown(0);
        ok(t.state() == Session.St.SOLO && t.awaitingBack(), "ビデオ後: 話している間の線切れ＝繋ぎ直しを待つ（SOLO）");
        g.calls.clear();
        t.abort(Session.WHY_F7VIDEO);
        ok(t.state() == Session.St.DONE && !t.awaitingBack() && g.n("send 0 ended") == 0 && g.n("audioStop") == 1 && g.n("done f7video") == 1 && g.n("done") == 1 && !g.has("hangUp"),
                "ビデオ後: 繋ぎ直しの待ち（pcDown の後）の abort(f7video)＝ended を送らず・audioStop 1・done f7video 1（hangUp は呼ばない）");
        ok(!t.pcBack(0), "ビデオ後: 終わった後の pcBack は効かない");
    }

    static VoipNote style(int type, boolean xa, boolean xd, boolean xh, String title, String... acts) {
        return new VoipNote(VoipNote.LINE, "0|jp.naver.line.android|1|null|10123", "call", VoipNote.CALL_STYLE, type, type == 2, type == 1,
                false, true, xa, xd, xh, title, acts, VoipNote.MEDIA_VOICE, "LINE音声通話を着信中…");
    }

    /** 0.5.13（段4-0）: 取り次ぐ通話アプリの表（core/VoipApps）と、重なりの決まり（1 度に 1 本）を複数のアプリへ。 */
    static void apps() {
        java.util.List<VoipApps.App> all = VoipApps.all();
        StringBuilder ids = new StringBuilder();
        for (VoipApps.App a : all) ids.append(a.id).append(' ');
        ok(ids.toString().equals("line whatsapp wabiz telegram messenger "), "表: LINE・WhatsApp・WhatsApp Business・Telegram・Messenger の順（" + ids + "）");
        VoipApps.App line = all.get(0);
        ok(line == VoipApps.LINE && line.pkg.equals(VoipNote.LINE) && line.label.equals("LINE") && line.ready(), "表: LINE の行は今の見分けのまま＝取り次いでよい");
        ok(line.note.how.equals(VoipApps.HOW_CALLSTYLE) && line.video.how.equals(VoipApps.HOW_TEXT) && line.unchecked().equals(java.util.Arrays.asList("連絡先の行")),
                "表: LINE のビデオは文の言葉で見分ける・連絡先の行だけ未確かめ");
        // 0.5.14: WhatsApp・Telegram は段0-b で知らせと釦を確かめた（ビデオは HOW_FLAG の守り＝取り次ぐ）。WhatsApp Business・Messenger は段0-b の前のまま
        boolean othersOff = true;
        for (VoipApps.App a : all) {
            if (a == line || a.id.equals("whatsapp") || a.id.equals("telegram")) continue;
            othersOff &= !a.ready() && a.unchecked().containsAll(java.util.Arrays.asList("知らせ", "釦", "ビデオ")) && !a.note.checked && !a.buttons.checked && !a.video.checked;
        }
        ok(othersOff, "表: WhatsApp Business・Messenger は知らせ・釦・ビデオが全部未確かめ＝取り次がない（段0-b の前）");
        ok(VoipApps.of("com.whatsapp", "").label.equals("WhatsApp") && VoipApps.of("com.whatsapp.w4b", null).id.equals("wabiz")
                        && VoipApps.of("org.telegram.messenger", "").id.equals("telegram") && VoipApps.of("com.facebook.orca", "").label.equals("Messenger"),
                "表: パッケージ名から行を引ける（WhatsApp Business は別の行）");
        ok(VoipApps.of("com.example", "") == null && VoipApps.of("", "") == null && VoipApps.of(null, "") == null && VoipApps.byId("LINE") == null
                && VoipApps.byId("line") == line && VoipApps.byId(null) == null, "表: 表に無いアプリ・印は null");
        // 試しの札（LINE の行のパッケージだけ替える）
        java.util.List<VoipApps.App> t = VoipApps.table("io.github.kobaaiapps.fakecall");
        ok(t.get(0).pkg.equals("io.github.kobaaiapps.fakecall") && t.get(0).id.equals("line") && t.get(0).label.equals("LINE") && t.get(0).ready() && t.size() == all.size()
                && VoipApps.of(VoipNote.LINE, "io.github.kobaaiapps.fakecall") == null && VoipApps.of("io.github.kobaaiapps.fakecall", "io.github.kobaaiapps.fakecall").id.equals("line"),
                "表: 試しの札で LINE の行だけ偽の通話アプリへ（見分けは LINE のまま・本物の LINE は外れる）");
        ok(VoipApps.table("com.whatsapp") == all && VoipApps.table("../x") == all && VoipApps.table("") == all && VoipApps.table(null) == all
                        && VoipApps.table(VoipNote.LINE) == all && VoipApps.linePkg("com.whatsapp").equals(VoipNote.LINE),
                "表: 札がほかの行のパッケージ・形の違う字・空なら替えない（WhatsApp を LINE の見分けで取り次がない）");
        ok(VoipApps.overrideOk("io.github.kobaaiapps.fakecall") && VoipApps.overrideOk("") && VoipApps.overrideOk(null) && !VoipApps.overrideOk("org.telegram.messenger")
                && !VoipApps.overrideOk("a b") && !VoipApps.overrideOk("1abc"), "表: 札の形の確かめ（試し口と係の札）");
        ok(VoipApps.labelOf("org.telegram.messenger").equals("Telegram") && VoipApps.labelOf("io.github.kobaaiapps.fakecall").equals("通話"), "表: 名前（試しの札は見ない＝0.5.11 と同じ）");
        // 受け手に出す名前は表の名前
        VoipNote wa = new VoipNote("com.whatsapp", "0|com.whatsapp|1|null|10200", "call", VoipNote.CALL_STYLE, 1, false, true, false, true, true, true, false,
                "山田", new String[0], VoipNote.MEDIA_VOICE, "");
        ok(wa.name().equals("WhatsApp・山田"), "表: WhatsApp の着信の名前は「WhatsApp・<題>」");
        // 重なりの決まり（1 度に 1 本）: どれかのアプリの通話中があれば
        VoipNote waOn = new VoipNote("com.whatsapp", "w1", "call", VoipNote.CALL_STYLE, 2, true, false, false, true, false, false, true, "x", new String[0],
                VoipNote.MEDIA_VOICE, "");
        VoipNote lineIn = keyed("l1", 1);
        java.util.List<String> pkgs = new java.util.ArrayList<>();
        for (VoipApps.App a : all) pkgs.add(a.pkg);
        ok(VoipNote.anyOngoing(java.util.Arrays.asList(lineIn, waOn), pkgs) && !VoipNote.anyOngoing(java.util.Arrays.asList(lineIn, waOn), VoipNote.LINE),
                "重なり: WhatsApp で話している間は表のどれかが話している（LINE だけ見る数えでは見えない）");
        ok(!VoipNote.anyOngoing(java.util.Arrays.asList(lineIn, wa), pkgs), "重なり: 鳴っているだけ（着信）は話している数えに入らない");
        ok(VoipNote.firstOngoing(java.util.Arrays.asList(lineIn, waOn), pkgs) == waOn && VoipNote.firstOngoing(java.util.Arrays.asList(lineIn, wa), pkgs) == null,
                "重なり: 係が使う firstOngoing は話しているアプリの知らせを返す（記録の名前に使う）");
        ok(VoipApps.of("com.whatsapp.w4b", "").notReady().equals(java.util.Arrays.asList("知らせ", "釦")) && line.notReady().isEmpty()
                        && VoipApps.of("com.whatsapp", "").notReady().isEmpty(),
                "表: 取り次げない訳の欄は知らせ・釦（ビデオは HOW_FLAG の守りなら数えない・連絡先の行は数えない）");
        VoipNote other = new VoipNote("com.example.voip", "e1", "call", VoipNote.CALL_STYLE, 2, true, false, false, true, false, false, true, "x", new String[0],
                VoipNote.MEDIA_VOICE, "");
        ok(!VoipNote.anyOngoing(java.util.Collections.singletonList(other), pkgs), "重なり: 表に無いアプリの知らせは数えない（係は控えない）");
        // 2(a) で一覧から外すアプリのアカウント
        ok(VoipApps.appAccount("com.whatsapp") && VoipApps.appAccount("org.telegram.messenger") && VoipApps.appAccount("com.whatsapp.w4b")
                        && VoipApps.appAccount("com.viber.voip") && !VoipApps.appAccount("com.google") && !VoipApps.appAccount("") && !VoipApps.appAccount(null),
                "表: アプリのアカウントの型（WhatsApp・Telegram 等）は外す・Google は外さない");
        ok(Words.lineSkip("app?").contains("確かめていない"), "表: 取り次がない訳 app?（見分け方が未確かめ）の言葉");
        ok(VoipApps.idFromCall("line", "").equals("line")
                        && VoipApps.idFromCall("whatsapp", "").equals("whatsapp")
                        && VoipApps.idFromCall("wabiz", "").equals("wabiz")
                        && VoipApps.idFromCall("telegram", "").equals("telegram")
                        && VoipApps.idFromCall("messenger", "").equals("messenger")
                        && VoipApps.idFromCall("discord", "").equals("discord")
                        && VoipApps.idFromCall("phone", "").isEmpty()
                        && VoipApps.idFromCall(null, "LINE・山田").equals("line")
                        && VoipApps.idFromCall("", "WhatsApp・John").equals("whatsapp")
                        && VoipApps.idFromCall("", "Telegram · Alice").equals("telegram")
                        && VoipApps.idFromCall("", "Messenger").equals("messenger")
                        && VoipApps.idFromCall("", "Rakuten Link・佐藤").equals("rakuten link")
                        && VoipApps.idFromCall("", "Signal · Bob").equals("signal")
                        && VoipApps.idFromCall("", "通話・山田").isEmpty()
                        && VoipApps.idFromCall("", "山田").isEmpty()
                        && VoipApps.idFromCall(null, null).isEmpty(),
                "表: idFromCall は登録アプリ・将来アプリ（app/名前プレフィックス）を判別し、通常電話は空");
        ok(VoipApps.badgeTag("").isEmpty()
                        && VoipApps.badgeTag("line").equals("L")
                        && VoipApps.badgeTag("discord").equals("D")
                        && VoipApps.badgeTag("rakuten link").equals("R"),
                "表: badgeTag は登録/未知アプリとも頭文字を返す");
        for (VoipApps.App a : all) System.out.println("     表 " + a);
    }

    /** 0.5.14 の WhatsApp・Telegram の型の着信（文は無い＝WhatsApp の文は実機で写していない・callIsVideo＝v・known）。 */
    static VoipNote waRing(String pkg, boolean v, boolean known, int media, boolean answerBtn) {
        return new VoipNote(pkg, "0|" + pkg + "|5|null|10395", "call", VoipNote.CALL_STYLE, 1, true, true, v, known, answerBtn, true, false,
                "山田", new String[]{"拒否", "応答"}, media, "");
    }

    /**
     * 0.5.14: WhatsApp と Telegram の着信を受け手へ回す（段0-b の形・設計メモ（非公開））。表の行・ビデオの守り（HOW_FLAG）・
     * Telegram の通話中を音の形で見る（VoipState の audioTalk）・押せたかの確かめ（pressDone の音つき）・受け手の［切る］で受け手の線だけ終える（Session.letGo）・
     * 試しの札（任意の行へ偽の通話アプリ）・⚙ の前の着信の頭（Words.lastRing）。
     */
    static void waTg() {
        VoipApps.App wa = VoipApps.byId("whatsapp"), tg = VoipApps.byId("telegram"), wb = VoipApps.byId("wabiz"), ms = VoipApps.byId("messenger");
        ok(wa.ready() && tg.ready() && !wb.ready() && !ms.ready(), "WA/TG 表: WhatsApp と Telegram は取り次ぐ・WhatsApp Business と Messenger は取り次がない");
        ok(wa.note.checked && wa.buttons.checked && !wa.video.checked && wa.video.how.equals(VoipApps.HOW_FLAG) && !wa.audioTalk() && wa.canHangUp(),
                "WA/TG 表: WhatsApp＝知らせ・釦は確かめた・ビデオは印の守り（未確かめ）・通話中は知らせ・［通話終了］で切れる");
        ok(tg.note.checked && tg.buttons.checked && !tg.video.checked && tg.audioTalk() && !tg.canHangUp() && tg.talk.equals(VoipApps.TALK_AUDIO),
                "WA/TG 表: Telegram＝着信は知らせ・通話中は音の形・切る釦は無い（回線の電話で切ってもらう）");
        ok(wa.unchecked().equals(java.util.Arrays.asList("ビデオ", "連絡先の行")) && tg.unchecked().equals(java.util.Arrays.asList("ビデオ", "連絡先の行"))
                && wa.notReady().isEmpty() && tg.notReady().isEmpty(), "WA/TG 表: 未確かめはビデオと連絡先の行だけ（取り次げない訳にはならない）");
        ok(VoipApps.LINE.canHangUp() && !VoipApps.LINE.audioTalk() && VoipApps.LINE.ready(), "WA/TG 表: LINE は今のまま（通話中は知らせ・［終了］で切る）");
        ok(wa.toString().contains("取り次ぐ") && wb.toString().contains("取り次がない"), "WA/TG 表: 記録の形に取り次ぐかが出る");

        // ビデオの守り（HOW_FLAG）: 印が false の時だけ。文に音声の言葉は要らない（WhatsApp の文は写していない）・文にビデオの言葉があれば取り次がない
        VoipNote voice = waRing("com.whatsapp", false, true, VoipNote.MEDIA_UNKNOWN, true);
        ok(voice.bridgeable(wa) && voice.bridgeable(tg) && !voice.bridgeable() && !voice.bridgeable(VoipApps.LINE) && !voice.bridgeable(null),
                "WA/TG ビデオ: 印が false・文が分からない着信＝WhatsApp・Telegram は取り次ぐ／LINE の決まり（文に音声の言葉）では取り次がない");
        ok(voice.skipWhy(VoipApps.LINE).equals("voice?") && voice.skipWhy(wa).equals(""), "WA/TG ビデオ: 取り次がない訳は行ごと（LINE は voice?・WhatsApp は無し）");
        VoipNote vid = waRing("com.whatsapp", true, true, VoipNote.MEDIA_UNKNOWN, true);
        ok(!vid.bridgeable(wa) && vid.skipWhy(wa).equals("video"), "WA/TG ビデオ: 印が true＝取り次がない（video）");
        VoipNote noKey = waRing("org.telegram.messenger", false, false, VoipNote.MEDIA_UNKNOWN, true);
        ok(!noKey.bridgeable(tg) && noKey.skipWhy(tg).equals("video?"), "WA/TG ビデオ: 印が無い＝ビデオか分からない＝取り次がない（video?）");
        VoipNote vidText = waRing("com.whatsapp", false, true, VoipNote.MEDIA_VIDEO, true);
        ok(!vidText.bridgeable(wa) && vidText.skipWhy(wa).equals("video"), "WA/TG ビデオ: 印が false でも文にビデオの言葉＝取り次がない");
        VoipNote voiceText = waRing("com.whatsapp", false, true, VoipNote.MEDIA_VOICE, true);
        ok(voiceText.bridgeable(wa) && voiceText.bridgeable(VoipApps.LINE), "WA/TG ビデオ: 文に音声の言葉があればどちらの決まりでも取り次ぐ");
        VoipNote noBtn = new VoipNote("com.whatsapp", "k", "call", VoipNote.CALL_STYLE, 1, true, true, false, true, false, true, false, "山田",
                new String[]{"拒否"}, VoipNote.MEDIA_UNKNOWN, "");
        ok(!noBtn.bridgeable(wa) && noBtn.skipWhy(wa).equals("button"), "WA/TG ビデオ: 応答の釦が無い＝取り次がない（button）");
        VoipNote plainNote = new VoipNote("org.telegram.messenger", "0|org.telegram.messenger|201|null|10398", "", "", 0, true, false, false, false,
                false, false, false, "Telegram", new String[0], VoipNote.MEDIA_UNKNOWN, "");
        ok(plainNote.kind() == VoipNote.Kind.NONE, "WA/TG 知らせ: Telegram の通話中に残る普通の常駐の知らせ（Other3・型も分類も釦も無い）は通話の知らせと見ない");
        VoipNote missed = new VoipNote("com.whatsapp", "k", "missed_call", "", 0, false, false, false, false, false, false, false, "山田",
                new String[]{"かけ直す", "メッセージ"}, VoipNote.MEDIA_UNKNOWN, "");
        ok(missed.kind() == VoipNote.Kind.NONE, "WA/TG 知らせ: WhatsApp の不在（category=missed_call）は通話の知らせと見ない");
        VoipNote waOn = new VoipNote("com.whatsapp", "0|com.whatsapp|5|null|10395", "call", VoipNote.CALL_STYLE, 2, true, false, false, true, false, false, true,
                "山田", new String[]{"通話終了"}, VoipNote.MEDIA_UNKNOWN, "");
        ok(waOn.kind() == VoipNote.Kind.ONGOING && waOn.hangup() == VoipNote.X_HANGUP && waOn.key.equals(voice.key),
                "WA/TG 知らせ: WhatsApp の出た後（同じ鍵・callType=2・［通話終了］）＝通話中・［終了］は型の hangUpIntent");

        // 押せたかの確かめ（音つき）: Telegram の応答＝着信の知らせが消えて音の形が通話に
        ok(VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.NONE, false, true, true), "WA/TG 押す: Telegram の応答＝知らせが消えて音の形が通話");
        ok(!VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.NONE, false, true, false), "WA/TG 押す: 知らせが消えただけ（音の形が普通）＝相手がやめた（押せていない）");
        ok(!VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.RINGING, false, true, true), "WA/TG 押す: まだ鳴っている知らせがある＝押せていない（音の形が通話でも）");
        ok(VoipNote.pressDone(VoipNote.ROLE_DECLINE, VoipNote.Kind.NONE, false, true, false) && !VoipNote.pressDone(VoipNote.ROLE_DECLINE, VoipNote.Kind.NONE, false, true, true),
                "WA/TG 押す: Telegram の拒否＝知らせが消えて音の形も普通（応答が効いて話し始めたのを断れたと見ない）");
        ok(!VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.NONE, false, false, true) && VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.ONGOING, false, false, false)
                && VoipNote.pressDone(VoipNote.ROLE_HANGUP, VoipNote.Kind.NONE, false, false, true),
                "WA/TG 押す: 知らせで見る行（LINE・WhatsApp）は音を見ない＝0.5.13 と同じ");

        // Telegram の様子（音の形で通話中）
        VoipState t = new VoipState(true);
        ok(t.feed(VoipNote.Kind.RINGING, 1, false, 0) == Session.RING, "WA/TG 様子: Telegram が鳴っている＝RING");
        t.answered(1000);
        ok(t.feed(VoipNote.Kind.NONE, 1, false, 1200) == Session.RING, "WA/TG 様子: 応答を押した後・着信の知らせが消えて音の形がまだ普通＝繋がりかけ（RING のまま）");
        ok(t.feed(VoipNote.Kind.NONE, 3, false, 3000) == Session.OFFHOOK, "WA/TG 様子: 音の形が通話＝OFFHOOK（そのアプリの取り込みが見えなくても）");
        ok(t.feed(VoipNote.Kind.NONE, 3, false, 60_000) == Session.OFFHOOK, "WA/TG 様子: 通話中の知らせが無いまま話している＝OFFHOOK のまま");
        ok(t.feed(VoipNote.Kind.NONE, 0, false, 61_000) == Session.OFFHOOK, "WA/TG 様子: 音の形が普通に戻った直後は揺れよけで OFFHOOK");
        ok(t.feed(VoipNote.Kind.NONE, 0, false, 63_100) == Session.IDLE && !t.goneEnd(), "WA/TG 様子: 2 秒続いたら IDLE（知らせの消えでなく音の形で終わり）");
        VoipState t2 = new VoipState(true);
        t2.feed(VoipNote.Kind.RINGING, 1, false, 0);
        t2.feed(VoipNote.Kind.NONE, 0, false, 5000);
        ok(t2.feed(VoipNote.Kind.NONE, 0, false, 7100) == Session.IDLE, "WA/TG 様子: 押していないまま着信の知らせが消えた（相手がやめた）＝IDLE（繋がりかけと見ない）");
        VoipState t3 = new VoipState(true);
        t3.feed(VoipNote.Kind.RINGING, 1, false, 0);
        t3.answered(100);
        t3.feed(VoipNote.Kind.NONE, 0, false, 200);
        ok(t3.feed(VoipNote.Kind.NONE, 0, false, 8000) == Session.RING, "WA/TG 様子: 繋がりかけの待ちは CONNECT_MS まで");
        t3.feed(VoipNote.Kind.NONE, 0, false, 8200);
        ok(t3.feed(VoipNote.Kind.NONE, 0, false, 10_300) == Session.IDLE, "WA/TG 様子: CONNECT_MS を過ぎても繋がらない＝IDLE");
        VoipState l = new VoipState();
        l.feed(VoipNote.Kind.RINGING, 1, false, 0);
        l.feed(VoipNote.Kind.NONE, 3, false, 500);
        ok(l.feed(VoipNote.Kind.NONE, 3, false, 2600) == Session.IDLE, "WA/TG 様子: 知らせで見る行（LINE・WhatsApp）は 0.5.13 と同じ＝音の形だけ（取り込み無し）では通話中と見ない");

        // Telegram の流れ: 受け手で出る → 音の形で話す → 受け手が切る（切る釦は無い＝letGo で受け手の線だけ終える）→回線の電話で切る（音の形が戻る）→ 終わり
        Fx f = new Fx();
        VoipState tv = new VoipState(true);
        Session s = new Session(f, "t1", "Telegram・山田", 2, 0).lateGuard().app("telegram").back(60);
        s.callState(tv.feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        s.pcUp(0, false);
        s.pcUp(1, false);
        ok("telegram".equals(f.ring.get("app")), "WA/TG 流れ: 受け手へ ring の app=telegram");
        s.pcMsg(0, "answer", 1000);
        s.answerSent(1100);
        tv.answered(1100);
        s.callState(tv.feed(VoipNote.Kind.NONE, 1, false, 1600), 1600);
        s.callState(tv.feed(VoipNote.Kind.NONE, 1, false, 3800), 3800);
        ok(s.state() == Session.St.ANSWERING, "WA/TG 流れ: 着信の知らせが消えて音の形がまだ普通の間は繋がりかけ（gone で終えない）");
        s.callState(tv.feed(VoipNote.Kind.NONE, 3, false, 4000), 4000);
        ok(s.state() == Session.St.BRIDGED && f.has("audioStart 0") && f.has("send 0 active"), "WA/TG 流れ: 音の形が通話＝話す");
        s.callState(tv.feed(VoipNote.Kind.NONE, 0, false, 20_000), 20_000);
        s.callState(tv.feed(VoipNote.Kind.NONE, 0, false, 22_100), 22_100);
        ok(s.state() == Session.St.DONE && f.has("send 0 ended") && f.endedWhy.equals("end") && f.has("audioStop"),
                "WA/TG 流れ: 相手が切った（音の形が普通に戻って 2 秒）＝受け手へ ended・後始末");
        Fx g = new Fx();
        VoipState gv = new VoipState(true);
        Session sg = new Session(g, "t2", "Telegram", 1, 0).lateGuard().app("telegram").back(60);
        sg.callState(gv.feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        sg.pcUp(0, false);
        sg.pcMsg(0, "answer", 100);
        sg.answerSent(200);
        gv.answered(200);
        sg.callState(gv.feed(VoipNote.Kind.NONE, 3, false, 1000), 1000);
        sg.pcMsg(0, "hangup", 30_000);
        ok(g.has("hangUp"), "WA/TG 流れ: 受け手が切る → 係へ hangUp（係は Telegram に切る釦が無いので letGo する）");
        ok(sg.letGo(Session.WHY_F7CUT) && sg.state() == Session.St.SOLO && g.has("send 0 ended") && g.endedWhy.equals("f7cut") && g.has("close 0")
                        && !g.has("audioStop") && !sg.awaitingBack(),
                "WA/TG 流れ: letGo＝受け手へ ended f7cut を送って線を閉じ、SOLO で 回線の電話の通話の終わりを待つ（混ぜ場は残す＝audioStop はまだ・繋ぎ直しは待たない）");
        sg.pcDown(0);
        ok(!g.has("audioPcLost") && sg.state() == Session.St.SOLO, "WA/TG 流れ: 閉じた線の pcDown で繋ぎ直しを始めない");
        ok(!sg.pcBack(0), "WA/TG 流れ: letGo の後は繋ぎ直しで戻さない");
        sg.callState(gv.feed(VoipNote.Kind.NONE, 3, false, 40_000), 40_000);
        ok(sg.state() == Session.St.SOLO, "WA/TG 流れ: 回線の電話で切るまで（音の形が通話の間）は終わらない");
        sg.callState(gv.feed(VoipNote.Kind.NONE, 0, false, 45_000), 45_000);
        sg.callState(gv.feed(VoipNote.Kind.NONE, 0, false, 47_100), 47_100);
        ok(sg.state() == Session.St.DONE && g.has("audioStop") && g.has("done end 0"), "WA/TG 流れ: 回線の電話で切った（音の形が戻った）＝後始末（混ぜ場を外す）と終わりの知らせ");
        ok(!new Session(new Fx(), "t3", "x", 1, 0).lateGuard().letGo("f7cut"), "WA/TG 流れ: 鳴っている間（受け手が出ていない）の letGo は効かない");

        // WhatsApp の流れ（知らせで見る・LINE と同じ）: 出た後に同じ鍵が callType=2 → 話す → 相手が切る（知らせが消える）→ 0.5 秒で受け手へ ended
        Fx w = new Fx();
        VoipState wv = new VoipState(false);
        Session sw = new Session(w, "w1", "WhatsApp・山田", 1, 0).lateGuard().app("whatsapp").back(60);
        sw.callState(wv.feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        sw.pcUp(0, false);
        sw.pcMsg(0, "answer", 100);
        sw.answerSent(200);
        sw.callState(wv.feed(VoipNote.Kind.ONGOING, 3, false, 1500), 1500);
        ok(sw.state() == Session.St.BRIDGED && "whatsapp".equals(w.ring.get("app")), "WA/TG 流れ: WhatsApp の通話中の知らせ＝話す（ring の app=whatsapp）");
        sw.callState(wv.feed(VoipNote.Kind.NONE, 3, false, 30_000), 30_000);
        sw.callState(wv.feed(VoipNote.Kind.NONE, 3, false, 30_600), 30_600);
        ok(sw.state() == Session.St.DONE && w.has("send 0 ended") && w.endedWhy.equals("end"), "WA/TG 流れ: WhatsApp の相手が切った＝知らせが消えて 0.5 秒で受け手へ ended");

        // 0.5.16: 出た後にビデオ通話と分かった（見回りの videoBack が abort する）＝受け手へ ended f7video・後始末・終わりの知らせ（アプリの通話は切らない＝Session の外）
        Fx vf = new Fx();
        VoipState vvs = new VoipState(true);
        Session sv = new Session(vf, "v1", "Telegram・山田", 1, 0).lateGuard().app("telegram").back(60);
        sv.callState(vvs.feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        sv.pcUp(0, false);
        sv.pcMsg(0, "answer", 100);
        sv.answerSent(200);
        vvs.answered(200);
        sv.callState(vvs.feed(VoipNote.Kind.NONE, 3, false, 1000), 1000);
        ok(sv.state() == Session.St.BRIDGED, "ビデオ: 話している（BRIDGED）");
        sv.abort(Session.WHY_F7VIDEO);
        ok(sv.state() == Session.St.DONE && vf.has("send 0 ended") && vf.endedWhy.equals("f7video") && vf.has("audioStop") && vf.has("done f7video 0")
                        && !vf.has("hangUp") && vf.at("send 0 ended") < vf.at("audioStop"),
                "ビデオ: abort(f7video)＝受け手へ ended f7video を送って後始末（audioStop）・終わりの知らせ done f7video（hangUp は呼ばない）");
        Fx vg = new Fx();
        Session sa = new Session(vg, "v2", "WhatsApp", 1, 0).lateGuard().app("whatsapp").back(60);
        sa.callState(new VoipState(false).feed(VoipNote.Kind.RINGING, 1, false, 0), 0);
        sa.pcUp(0, false);
        sa.pcMsg(0, "answer", 100);
        sa.answerSent(200);
        sa.abort(Session.WHY_F7VIDEO);
        ok(sa.state() == Session.St.DONE && vg.endedWhy.equals("f7video") && vg.has("done f7video 0"), "ビデオ: 出た直後（ANSWERING）でも abort(f7video) で終わる");
        ok(Words.callRight("f7video").equals("ビデオ通話なので回線の電話に戻した") && !Words.callRight("f7video").equals(Words.callRight("zzz")),
                "ビデオ: 最近の通話の右の字 f7video＝「ビデオ通話なので回線の電話に戻した」（知らない訳の「途中で止まった」にしない）");
        ok(Words.callRight("f7ring").equals("ビデオ通話なので回線の電話で鳴らしたまま") && !Words.callRight("f7ring").equals(Words.callRight("zzz")),
                "ビデオ: 0.5.18 最近の通話の右の字 f7ring＝「ビデオ通話なので回線の電話で鳴らしたまま」（知らない訳の「途中で止まった」にしない）");
        camWatch();
        f7videoAfter();

        // 試しの札（任意の行へ偽の通話アプリ・0.5.14）
        java.util.List<VoipApps.App> tt = VoipApps.table("telegram:io.github.kobaaiapps.fakecall");
        ok(tt.get(3).pkg.equals("io.github.kobaaiapps.fakecall") && tt.get(3).id.equals("telegram") && tt.get(3).audioTalk() && tt.get(0).pkg.equals(VoipNote.LINE)
                && VoipApps.of("io.github.kobaaiapps.fakecall", "telegram:io.github.kobaaiapps.fakecall").id.equals("telegram") && VoipApps.of("org.telegram.messenger", "telegram:io.github.kobaaiapps.fakecall") == null,
                "WA/TG 札: telegram:<偽> で Telegram の行だけ偽の通話アプリへ（LINE の行は本物のまま・本物の Telegram は外れる）");
        java.util.List<VoipApps.App> t2l = VoipApps.table("line:io.github.kobaaiapps.fakecall2,whatsapp:io.github.kobaaiapps.fakecall");
        ok(t2l.get(0).pkg.equals("io.github.kobaaiapps.fakecall2") && t2l.get(1).pkg.equals("io.github.kobaaiapps.fakecall") && VoipApps.linePkg("line:io.github.kobaaiapps.fakecall2,whatsapp:io.github.kobaaiapps.fakecall").equals("io.github.kobaaiapps.fakecall2"),
                "WA/TG 札: 2 つの行へ別々の偽の通話アプリ（LINE と重なる試し）");
        ok(VoipApps.table("io.github.kobaaiapps.fakecall").get(0).pkg.equals("io.github.kobaaiapps.fakecall"), "WA/TG 札: パッケージ名だけ＝LINE の行（0.5.13 と同じ形）");
        ok(!VoipApps.overrideOk("telegram:com.whatsapp") && !VoipApps.overrideOk("foo:com.example.x") && !VoipApps.overrideOk("line:jp.a,line:jp.b")
                        && !VoipApps.overrideOk("line:jp.a,whatsapp:jp.a") && !VoipApps.overrideOk("telegram:") && !VoipApps.overrideOk("telegram:jp.x y")
                        && !VoipApps.overrideOk("line:a1,whatsapp:a2,wabiz:a3,telegram:a4,messenger:a5,line:a6")
                        && VoipApps.table("telegram:com.whatsapp") == VoipApps.all(),
                "WA/TG 札: 本物のほかの行のパッケージ・知らない印・同じ印や同じパッケージを2度・空・形の違う字・6 つ以上は断る（替えない）");
        ok(VoipApps.table("whatsapp:com.whatsapp") == VoipApps.all() && VoipApps.overrideOk("whatsapp:com.whatsapp"), "WA/TG 札: その行の本物のパッケージは替えない扱い");
        ok(!VoipApps.overrideOk("jp.naver.line.android,io.github.kobaaiapps.fakecall") && !VoipApps.overrideOk("whatsapp:com.whatsapp,whatsapp:io.github.kobaaiapps.fakecall")
                        && VoipApps.table("jp.naver.line.android,io.github.kobaaiapps.fakecall") == VoipApps.all(),
                "WA/TG 札: 替えない扱いの印を後ろでもう一度書いても断る（監査1巡目 班C）");
        ok(VoipApps.ids("line,telegram,foo,../x").equals(new java.util.LinkedHashSet<>(java.util.Arrays.asList("line", "telegram")))
                && VoipApps.ids(null).isEmpty() && VoipApps.allIds().size() == 5, "WA/TG 札: T_SPY の印の並びは表の印だけ（知らない字は捨てる）");

        // ⚙ の前の着信（0.5.13 の監査の残り 3）
        ok(prev("Telegram: skip:video?").equals("Telegram は取り次がない（ビデオか分からないので）"), "WA/TG 言葉: Telegram の取り次がない訳（" + prev("Telegram: skip:video?") + "）");
        ok(prev("WhatsApp: started").equals("WhatsApp・繋ぎにいった") && prev("WhatsApp: away").startsWith("WhatsApp・回線の電話が外")
                && prev("WhatsApp: off").contains("⚙ で切ってある") && prev("Telegram: started away=1").equals("Telegram・繋ぎにいった（回線の電話が外なので 1 台は鳴らさなかった）"),
                "WA/TG 言葉: WhatsApp・Telegram の頭も外して訳す（LINE だけでない）");
        ok(prev("LINE: skip:video").equals("LINE は取り次がない（ビデオ通話なので）") && prev("LINE: started").equals("LINE・繋ぎにいった"),
                "WA/TG 言葉: LINE の訳は 0.5.13 と同じ");
        ok(Words.f7Sub("telegram", "in", 0, "ok", "").startsWith("Telegram・回線の電話で出た") && Words.f7Sub("whatsapp", "out", 0, "ok", "").startsWith("WhatsApp・回線の電話からかけた"),
                "WA/TG 言葉: 回線の電話で話した通話の添えにアプリの名前");
    }

    /** ⚙ の点検の「前の着信（時刻）: 」の後ろ（Words.diag を通す＝Words.lastRing は核の中だけ）。 */
    static String prev(String v) {
        for (String line : Words.diag("intercept true\n", "", "1795500000000 " + v).split("\n")) {
            int i = line.indexOf("）: ");
            if (line.startsWith("前の着信（") && i > 0) return line.substring(i + 3);
        }
        return "";
    }

    static VoipNote keyed(String key, int type) {
        return new VoipNote(VoipNote.LINE, key, "call", VoipNote.CALL_STYLE, type, type == 2, type == 1, false, true, true, true, true, "x", new String[0],
                VoipNote.MEDIA_VOICE, "");
    }

    static VoipNote video(boolean v, boolean known) {
        return media(v, known, VoipNote.MEDIA_VOICE);
    }

    /** 通話の型の着信（callIsVideo＝v・known）で、知らせの文から見た種類が m の物（0.5.7）。 */
    static VoipNote media(boolean v, boolean known, int m) {
        return new VoipNote(VoipNote.LINE, "k", "call", VoipNote.CALL_STYLE, 1, false, true, v, known, true, true, false, "山田", new String[]{"拒否", "応答"},
                m, "");
    }

    static VoipNote plain(String cat, boolean ongoing, boolean fs, String title, String... acts) {
        return new VoipNote(VoipNote.LINE, "k", cat, "", 0, ongoing, fs, false, false, false, false, false, title, acts, VoipNote.MEDIA_VOICE, "");
    }

    static void note() {
        VoipNote in = style(1, true, true, false, "山田", "拒否", "応答");
        ok(in.kind() == VoipNote.Kind.RINGING && in.answer() == VoipNote.X_ANSWER && in.decline() == VoipNote.X_DECLINE,
                "知らせ: 通話の型の着信＝鳴っている・釦は型の PendingIntent");
        VoipNote on = style(2, false, false, true, "山田", "終了");
        ok(on.kind() == VoipNote.Kind.ONGOING && on.hangup() == VoipNote.X_HANGUP, "知らせ: 通話の型の通話中＝話している・終了は型の PendingIntent");
        ok(style(3, true, true, false, "x").kind() == VoipNote.Kind.NONE && style(9, true, true, false, "x").kind() == VoipNote.Kind.NONE,
                "知らせ: 型の種類が取り次ぎ前の確かめ・知らない数＝見ない");
        VoipNote in2 = style(1, false, false, false, "山田", "Decline", "Answer");
        ok(in2.answer() == 1 && in2.decline() == 0 && in2.hangup() == VoipNote.NO, "知らせ: 型に PendingIntent が無ければ釦の字で（英字）");
        VoipNote p = plain("call", false, true, "山田", "拒否", "応答");
        ok(p.kind() == VoipNote.Kind.RINGING && p.answer() == 1 && p.decline() == 0, "知らせ: 型が無くても 分類 call・全画面・釦2つ＝着信");
        VoipNote po = plain("call", true, false, "山田", "通話を終了");
        ok(po.kind() == VoipNote.Kind.ONGOING && po.hangup() == 0, "知らせ: 型が無く 分類 call・続いている＝通話中・終了の字");
        ok(plain("msg", false, true, "山田", "拒否", "応答").kind() == VoipNote.Kind.NONE, "知らせ: 分類が call でなければ見ない（メッセージの知らせ）");
        ok(plain("call", false, true, "山田", "応答").kind() == VoipNote.Kind.NONE, "知らせ: 全画面でも釦が1つ＝着信と見ない");
        ok(plain("call", false, false, "山田", "応答", "拒否").kind() == VoipNote.Kind.NONE, "知らせ: 続いていない・全画面でもない＝見ない");
        VoipNote send = plain("call", true, false, "x", "Send", "Pending", "Legend");
        ok(send.hangup() == VoipNote.NO, "知らせ: 英字は単語で（Send・Legend を End と読まない）");
        ok(plain("call", true, false, "x", "End call").hangup() == 0 && plain("call", true, false, "x", "HANG UP").hangup() == 0,
                "知らせ: End call・HANG UP は終了");
        ok(plain("call", false, true, "x", "ミュート", "スピーカー").answer() == VoipNote.NO, "知らせ: 応答の字が無ければ押さない（NO）");
        ok(in.name().equals("LINE・山田"), "知らせ: 受け手に出す名前は「LINE・<題>」");
        ok(style(1, true, true, false, "").name().equals("LINE"), "知らせ: 題が空なら「LINE」だけ");
        ok(style(1, true, true, false, "09012345678").name().equals("LINE"), "知らせ: 番号らしい題は出さない");
        ok(style(1, true, true, false, "山田‮太郎\n").name().equals("LINE・山田太郎"), "知らせ: 向きを変える字・改行は除く");
        String longT = "あ".repeat(60);
        ok(style(1, true, true, false, longT).name().codePointCount(0, style(1, true, true, false, longT).name().length()) == 40, "知らせ: 名前は 40 字まで");
        ok(in.from(VoipNote.LINE) && !in.from("com.example") && !in.from("") && !in.from(null), "知らせ: 持ち主が名指しのアプリの時だけ");
        ok(!in.brief().contains("山田") && !in.brief().contains("応答"), "知らせ: 記録の形に題・釦の字を入れない");
        // 0.5.13（段4-0）: 頭は表 VoipApps の名前。表に無いアプリは今まで通り「通話」（0.5.11 までは WhatsApp も「通話」だった＝表に入れたので替わった）
        ok(VoipNote.label("com.example.voip").equals("通話") && VoipNote.label("io.github.kobaaiapps.fakecall").equals("通話"), "知らせ: 表に無いアプリの頭は「通話」");
        ok(VoipNote.label("com.whatsapp").equals("WhatsApp") && VoipNote.label(VoipNote.LINE).equals("LINE"), "知らせ: 表のアプリの頭は表の名前");
        VoipNote back = VoipNote.fromJson(io.github.kobaaiapps.tsumugi.core.Json.read(in2.toJson(10123)));
        ok(back.key.equals(in2.key) && back.kind() == in2.kind() && back.answer() == 1 && back.decline() == 0 && back.name().equals(in2.name())
                && back.videoKnown && back.callStyle(), "写し: 見張り → 係の JSON を往復しても同じ（釦の字・型・名前）");
        ok(io.github.kobaaiapps.tsumugi.core.Json.num(io.github.kobaaiapps.tsumugi.core.Json.read(in.toJson(10123)), "uid", 0) == 10123, "写し: uid を運ぶ");
        boolean bad = false;
        try {
            VoipNote.fromJson(io.github.kobaaiapps.tsumugi.core.Json.read("{\"key\":\"\"}"));
        } catch (IllegalArgumentException e) {
            bad = true;
        }
        ok(bad, "写し: 鍵の無い物は断る");
        ok(in.bridgeable(), "出てよい: 通話の型の着信・音声と分かる・応答の釦がある");
        ok(!video(true, true).bridgeable() && video(false, true).bridgeable(), "出てよい: ビデオ通話は出ない（致命3）");
        ok(!video(false, false).bridgeable(), "出てよい: ビデオか分からない着信は出ない");
        ok(!p.bridgeable(), "出てよい: 通話の型でない知らせ（ビデオか分からない）は出ない");
        ok(!on.bridgeable() && !style(1, false, true, false, "x", "拒否").bridgeable(), "出てよい: 通話中・応答の釦が無い着信は出ない");
        media();
    }

    /** 音声かビデオか（0.5.7・回線の電話の実機 11/26: LINE 26.19.0 はビデオ通話でも callIsVideo=false・違うのは文だけ）。 */
    static void media() {
        int VOICE = VoipNote.MEDIA_VOICE, VIDEO = VoipNote.MEDIA_VIDEO, UNK = VoipNote.MEDIA_UNKNOWN;
        ok(VoipNote.mediaOf("山田", "LINEビデオ通話を着信中…", "山田 : LINEビデオ通話を着信中…") == VIDEO, "文: 回線の電話で見たビデオ通話の文（本文・ticker）＝ビデオ");
        ok(VoipNote.mediaOf("山田", "LINE音声通話を着信中…", "山田 : LINE音声通話を着信中…") == VOICE, "文: 音声通話の文＝音声");
        ok(VoipNote.mediaOf("山田", "", "山田 : LINEビデオ通話を着信中…") == VIDEO, "文: 本文が無くても ticker にビデオ＝ビデオ");
        ok(VoipNote.mediaOf("山田", "LINE音声通話を着信中…", "山田 : LINEビデオ通話を着信中…") == VIDEO, "文: どれか1つにビデオの言葉＝ビデオ（音声の言葉より強い）");
        ok(VoipNote.mediaOf("x", "Incoming LINE voice call...") == VOICE && VoipNote.mediaOf("x", "Incoming LINE Video Call...") == VIDEO,
                "文: 英語の表示（voice call・Video Call）");
        ok(VoipNote.mediaOf("x", "LINEﾋﾞﾃﾞｵ通話を着信中") == VIDEO && VoipNote.mediaOf("x", "ＶＩＤＥＯ") == VIDEO, "文: 半角カナ・全角英字のビデオもそろえて読む");
        ok(VoipNote.mediaOf("山田", "着信中…", "山田 : 着信中…") == UNK, "文: 音声とも書いていない（LINE が文を変えた）＝分からない");
        ok(VoipNote.mediaOf("山田") == UNK && VoipNote.mediaOf("山田", (String) null, "") == UNK, "文: 文が無い＝分からない");
        ok(VoipNote.mediaOf("ビデオ屋", "LINE音声通話を着信中…", "ビデオ屋 : LINE音声通話を着信中…") == VOICE, "文: 相手の名前の「ビデオ」は数えない（題を除いて読む）");
        ok(VoipNote.mediaOf("音声通話の会", "着信中…", "音声通話の会 : 着信中…") == UNK, "文: 相手の名前の「音声通話」も数えない");
        ok(VoipNote.mediaOf("x", "LINE通話を着信中…") == UNK, "文: 「通話」だけでは音声と確かに分からない");
        ok(VoipNote.shapeOf("山田", "LINEビデオ通話を着信中…", "山田 : LINEビデオ通話を着信中…").equals("LINEビデオ通話を着信中…"), "記録の文: 本文はそのまま");
        ok(VoipNote.shapeOf("山田", "", "山田 : LINE音声通話を着信中…").equals("LINE音声通話を着信中…"), "記録の文: 本文が無ければ ticker の「 : 」の後ろだけ");
        ok(VoipNote.shapeOf("山田", "", "山田さんから着信").isEmpty(), "記録の文: 区切りの無い ticker は書かない（名前が混ざる）");
        ok(VoipNote.shapeOf("A : B", "", "A : B : LINE音声通話を着信中…").equals("LINE音声通話を着信中…"), "記録の文: 名前に「 : 」がある相手も名前を伏せてから区切る（監査）");
        ok(VoipNote.tickerTail("山田", "山田 : LINEビデオ通話を着信中…").equals("LINEビデオ通話を着信中…") && VoipNote.tickerTail("x", null).isEmpty()
                && VoipNote.tickerTail("A : B", "A : B : 着信中").equals("着信中"), "ticker の文の所: 名前を伏せて「 : 」の後ろ");
        ok(VoipNote.mediaOf("やまちゃん", "着信中…", VoipNote.tickerTail("やまちゃん", "音声通話の山田 : 着信中…")) == UNK,
                "文: ticker の頭の名前（題と違う形）に「音声通話」があっても数えない（監査）");
        String sh = VoipNote.shapeOf("山田", "山田さんから 090-1234-5678 着信中のとても長い長い長い文です", null);
        ok(!sh.contains("山田") && !sh.contains("0") && sh.startsWith("＊さんから ###-####-####") && sh.codePointCount(0, sh.length()) <= 24,
                "記録の文: 名前は＊・数字は#・24 字まで（" + sh + "）");
        ok(!media(false, true, VIDEO).bridgeable(), "出てよい: callIsVideo=false でも文がビデオ＝出ない（0.5.7・回線の電話の実機）");
        ok(!media(false, true, UNK).bridgeable(), "出てよい: 文が音声と分からない＝出ない（回線の電話で鳴るだけ）");
        ok(media(false, true, VOICE).bridgeable(), "出てよい: callIsVideo=false かつ文が音声＝出る");
        ok(media(false, true, VIDEO).skipWhy().equals("video") && media(true, true, VOICE).skipWhy().equals("video")
                && media(false, false, VOICE).skipWhy().equals("video?") && media(false, true, UNK).skipWhy().equals("voice?")
                && media(false, true, VOICE).skipWhy().isEmpty(), "取り次がない訳: video・video?・voice?");
        ok(io.github.kobaaiapps.tsumugi.core.Words.lineSkip("video").equals("ビデオ通話なので") && io.github.kobaaiapps.tsumugi.core.Words.lineSkip("voice?").contains("音声通話と分からない"),
                "取り次がない訳: 日本語");
        String d = io.github.kobaaiapps.tsumugi.core.Words.diag("intercept true\n", "", "1795500000000 LINE: skip:video");
        ok(d.contains("前の着信") && d.contains("ビデオ通話なので") && !d.contains("skip:"), "⚙ の前の着信: 「LINE は取り次がない（ビデオ通話なので）」（" + d.replace('\n', '／') + "）");
        VoipNote vn = new VoipNote(VoipNote.LINE, "k", "call", VoipNote.CALL_STYLE, 1, false, true, false, true, true, true, false, "山田",
                new String[]{"拒否", "応答"}, VIDEO, "LINEビデオ通話を着信中…");
        VoipNote vb = VoipNote.fromJson(Json.read(vn.toJson(10123)));
        ok(vb.media == VIDEO && vb.shape.equals("LINEビデオ通話を着信中…") && !vb.bridgeable(), "写し: 文の種類と形を係へ運ぶ");
        ok(vn.brief().contains("media=video") && vn.brief().contains("text=「LINEビデオ通話を着信中…」") && !vn.brief().contains("山田"),
                "記録の形: 文の種類と名前を伏せた文（題は入れない）");
        VoipNote old = VoipNote.fromJson(Json.read("{\"key\":\"k\",\"pkg\":\"jp.naver.line.android\",\"cat\":\"call\",\"tpl\":\"" + VoipNote.CALL_STYLE
                + "\",\"type\":1,\"fs\":true,\"video\":false,\"vk\":true,\"xa\":true,\"xd\":true,\"acts\":\"拒否\\n応答\"}"));
        ok(old.kind() == VoipNote.Kind.RINGING && old.media == UNK && !old.bridgeable(), "写し: 文の種類の無い古い写し＝分からない＝出ない");
        VoipNote onv = new VoipNote(VoipNote.LINE, "k", "call", VoipNote.CALL_STYLE, 2, true, false, false, true, false, false, true, "山田",
                new String[]{"終了"}, VIDEO, "");
        ok(onv.kind() == VoipNote.Kind.ONGOING && onv.videoSign() && !keyed("A", 2).videoSign(), "通話中: ビデオへ替わった印（文）を読める");
    }

    static void after() {
        VoipAfter a = new VoipAfter(-1, false, 0);
        ok(a.feed(VoipNote.Kind.RINGING, 1000) == VoipAfter.Act.WAIT, "後の見張り: まだ鳴っている＝待つ（同じ鍵で鳴らし直さない・致命1）");
        ok(a.feed(VoipNote.Kind.ONGOING, 2000) == VoipAfter.Act.WAIT, "後の見張り: 応答を押していなければ通話中でも切らない（回線の電話で出た）");
        ok(a.feed(null, 3000) == VoipAfter.Act.WAIT, "後の見張り: 読めない回は待つ");
        ok(a.feed(VoipNote.Kind.NONE, 4000) == VoipAfter.Act.WAIT, "後の見張り: 消えた直後は待つ");
        ok(a.feed(VoipNote.Kind.NONE, 6000) == VoipAfter.Act.FORGET, "後の見張り: 2 秒消えていたら忘れる");
        VoipAfter h = new VoipAfter(2000, true, 12_000);   // 押したのは 2 秒・Session が終わったのは 12 秒
        ok(h.feed(VoipNote.Kind.RINGING, 13_000) == VoipAfter.Act.WAIT, "後の見張り: 応答を押した後でまだ鳴っている＝待つ");
        ok(h.feed(VoipNote.Kind.ONGOING, 15_000) == VoipAfter.Act.HANGUP, "後の見張り: 押してから 13 秒で繋がった＝終了を押す（致命4）");
        ok(h.feed(VoipNote.Kind.ONGOING, 16_000) == VoipAfter.Act.WAIT, "後の見張り: 終了は1回だけ");
        VoipAfter late = new VoipAfter(2000, true, 12_000);
        late.feed(VoipNote.Kind.RINGING, 13_000);
        ok(late.feed(VoipNote.Kind.ONGOING, 30_000) == VoipAfter.Act.NOTIFY, "後の見張り: 押してから 28 秒で通話中＝手で出たかもしれない＝切らずに 回線の電話へ知らせる（致命1・再検査 重要3）");
        ok(late.feed(VoipNote.Kind.ONGOING, 31_000) == VoipAfter.Act.WAIT, "後の見張り: 知らせは1回だけ・切らない");
        ok(new VoipAfter(-1, true, 0).feed(VoipNote.Kind.ONGOING, 1000) == VoipAfter.Act.NOTIFY, "後の見張り: 押せたか分からない（-1）で通話中＝知らせる・切らない");
        ok(new VoipAfter(-1, false, 0).feed(VoipNote.Kind.ONGOING, 1000) == VoipAfter.Act.WAIT, "後の見張り: 押そうとしていない（回線の電話で出た）＝何もしない");
        ok(new VoipAfter(-1, false, 0).feed(VoipNote.Kind.RINGING, VoipAfter.MAX_MS) == VoipAfter.Act.FORGET, "後の見張り: 10 分で忘れる");
        ok(VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.ONGOING, true) && VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.NONE, true),
                "押せたか: 応答＝通話中が現れた（鍵が替わっても）");
        ok(!VoipNote.pressDone(VoipNote.ROLE_ANSWER, VoipNote.Kind.NONE, false), "押せたか: 応答の後に着信が消えただけ（相手がやめた）は押せたと見ない");
        ok(VoipNote.pressDone(VoipNote.ROLE_HANGUP, VoipNote.Kind.NONE, false) && VoipNote.pressDone(VoipNote.ROLE_DECLINE, VoipNote.Kind.NONE, false),
                "押せたか: 拒否・終了＝知らせが消えて通話中も無い");
        ok(!VoipNote.pressDone(VoipNote.ROLE_HANGUP, VoipNote.Kind.ONGOING, true), "押せたか: 終了を押したのに通話中に替わった（応答が後から効いた）は切れていない（再検査 重要1）");
        ok(!VoipNote.pressDone(VoipNote.ROLE_DECLINE, VoipNote.Kind.NONE, true), "押せたか: 着信は消えたがほかに通話中がある＝切れていない");
        VoipNote ringA = keyed("A", 1), ringB = keyed("B", 1), onB = keyed("B", 2), onA = keyed("A", 2);
        java.util.List<VoipNote> two = java.util.Arrays.asList(ringB);
        ok(VoipNote.choose(two, VoipNote.LINE, "A", false) == null, "選ぶ: A の知らせが消えた後に B が鳴っても、A の取り次ぎは B を自分の物と見ない（コードの査読 致命2）");
        ok(VoipNote.choose(two, VoipNote.LINE, "A", true) == null, "選ぶ: 応答を押した後でも、鍵の違う着信は自分の物と見ない");
        ok(VoipNote.choose(java.util.Arrays.asList(ringA, ringB), VoipNote.LINE, "A", false) == ringA, "選ぶ: 鍵ちょうどの着信");
        ok(VoipNote.choose(java.util.Arrays.asList(onB), VoipNote.LINE, "A", true) == onB, "選ぶ: 応答を押した後は、鍵の違う通話中を自分の物と見る（鍵を替えるアプリ）");
        ok(VoipNote.choose(java.util.Arrays.asList(onB), VoipNote.LINE, "A", false) == null, "選ぶ: 押す前は鍵の違う通話中も自分の物と見ない");
        ok(VoipNote.choose(java.util.Arrays.asList(ringA, onA), VoipNote.LINE, "A", false) == onA || VoipNote.choose(java.util.Arrays.asList(onA), VoipNote.LINE, "A", false) == onA,
                "選ぶ: 鍵ちょうどの通話中");
        ok(VoipNote.anyOngoing(java.util.Arrays.asList(ringA, onB), VoipNote.LINE) && !VoipNote.anyOngoing(two, VoipNote.LINE), "選ぶ: 通話中の知らせがあるか");
        ok(VoipState.canRing(false, 0, false, Session.IDLE) && VoipState.canRing(false, 1, false, Session.RING), "鳴らす前: 回線の電話が話していなければ鳴らす");
        ok(!VoipState.canRing(true, 0, false, Session.IDLE), "鳴らす前: LINE の通話中の知らせがある（回線の電話で LINE を話している）＝鳴らさない（致命2）");
        ok(!VoipState.canRing(false, 0, true, Session.IDLE), "鳴らす前: LINE の取り込みが開いている＝鳴らさない");
        ok(!VoipState.canRing(false, 3, false, Session.IDLE) && !VoipState.canRing(false, 2, false, Session.IDLE), "鳴らす前: ほかのアプリ・SIM の通話の形＝鳴らさない");
        ok(!VoipState.canRing(false, 0, false, Session.OFFHOOK), "鳴らす前: Telecom が話している＝鳴らさない");
        // 0.5.6（回線の電話・11/26）: 電話の着信の知らせが SIM でない通話アプリ（LINE の self-managed）だけの物なら、電話の道では扱わない
        ok(VoipState.otherAppRing(true, false, false) && VoipState.otherAppRing(true, false, null),
                "電話の道: 通話はあるが SIM（managed）の通話が無い＝LINE などの着信＝扱わない（SIM の様子が読めなくても）");
        ok(!VoipState.otherAppRing(true, true, false) && !VoipState.otherAppRing(true, true, null), "電話の道: SIM の通話がある（LINE と重なっていても）＝SIM として扱う");
        ok(!VoipState.otherAppRing(true, false, true), "電話の道: SIM が鳴っている（Telecom に載る前の一瞬など）＝SIM として扱う");
        ok(!VoipState.otherAppRing(false, false, false), "電話の道: 通話が1本も見えない（Telecom に載る前・もう終わった）＝今まで通り SIM として扱う");
        ok(!VoipState.otherAppRing(null, false, false) && !VoipState.otherAppRing(true, null, false) && !VoipState.otherAppRing(null, null, null),
                "電話の道: 読めない時は SIM として扱う（SIM の着信を落とさない）");
    }

    static void state() {
        VoipState s = new VoipState();
        ok(s.feed(VoipNote.Kind.RINGING, 0, false, 0) == Session.RING, "様子: 着信の知らせ＝鳴っている");
        ok(s.feed(VoipNote.Kind.ONGOING, 0, false, 500) == Session.OFFHOOK, "様子: 通話中の知らせ＝話している（音はまだ）");
        ok(s.feed(VoipNote.Kind.ONGOING, 3, true, 1000) == Session.OFFHOOK, "様子: 知らせと音の両方＝話している");
        ok(s.feed(VoipNote.Kind.NONE, 3, true, 1500) == Session.OFFHOOK, "様子: 知らせの差し替えの一瞬（0.5 秒より短い）＝話している");
        ok(s.feed(VoipNote.Kind.ONGOING, 3, true, 1900) == Session.OFFHOOK, "様子: 戻った");
        ok(!s.goneWaiting() && !s.goneEnd(), "様子: 戻ったら相手が切ったかの見張りも外れる");
        // 0.5.7: 通話中の知らせが消えた＝相手が先に切った。0.5 秒で終わり（音の様子・2 秒の揺れよけを待たない・回線の電話は 4〜7 秒かかった）
        ok(s.feed(VoipNote.Kind.NONE, 0, false, 3000) == Session.OFFHOOK && s.goneWaiting(), "様子: 通話中の知らせが消えた直後はまだ（見張りを始める）");
        ok(s.feed(VoipNote.Kind.NONE, 0, false, 3400) == Session.OFFHOOK, "様子: 0.4 秒ではまだ");
        ok(s.feed(VoipNote.Kind.NONE, 0, false, 3500) == Session.IDLE && s.goneEnd(), "様子: 0.5 秒続いたら終わり（相手が切った・0.5.7）");

        VoipState h = new VoipState();
        h.feed(VoipNote.Kind.ONGOING, 3, true, 0);
        ok(h.feed(VoipNote.Kind.NONE, 3, true, 1000) == Session.OFFHOOK, "様子: 両方を見た後、知らせだけ消えた直後＝まだ話している");
        ok(h.feed(VoipNote.Kind.NONE, 3, true, 1500) == Session.IDLE && h.goneEnd(),
                "様子: 知らせが消えて 0.5 秒＝LINE の音が残っていても終わり（受け手へ先に伝える・LINE のマイクは後始末が確かめる・0.5.7）");

        VoipState hn = new VoipState();
        hn.feed(VoipNote.Kind.ONGOING, 3, true, 0);
        ok(hn.feed(VoipNote.Kind.ONGOING, 0, false, 1000) == Session.OFFHOOK, "様子: 両方を見た後、音だけ消えた（知らせは残る）＝まだ話している");
        ok(hn.feed(VoipNote.Kind.ONGOING, 0, false, 8900) == Session.OFFHOOK, "様子: 片方だけ 7.9 秒＝まだ");
        ok(hn.feed(VoipNote.Kind.ONGOING, 0, false, 9000) == Session.OFFHOOK, "様子: 片方だけ 8 秒＝終わりと見始める（2 秒の揺れよけの間は前の値）");
        ok(hn.feed(VoipNote.Kind.ONGOING, 0, false, 11000) == Session.IDLE && !hn.goneEnd(), "様子: 片方だけが続いて 8＋2 秒で終わり（知らせが残る時は今まで通り）");

        VoipState gn = new VoipState();
        gn.feed(VoipNote.Kind.ONGOING, 3, true, 0);
        gn.feed(VoipNote.Kind.NONE, 3, true, 1000);
        ok(gn.feed(null, 3, true, 1300) == Session.OFFHOOK, "様子: 消えた後に読めない回（控えの作り直し）＝終わりにしない");
        ok(gn.feed(VoipNote.Kind.ONGOING, 3, true, 1400) == Session.OFFHOOK && gn.feed(VoipNote.Kind.NONE, 3, true, 1600) == Session.OFFHOOK,
                "様子: 戻ってまた消えたら数え直し");
        ok(gn.feed(VoipNote.Kind.NONE, 3, true, 2100) == Session.IDLE, "様子: 数え直して 0.5 秒で終わり");

        VoipState au = new VoipState();
        au.feed(VoipNote.Kind.RINGING, 0, false, 0);
        ok(au.feed(VoipNote.Kind.NONE, 3, true, 1000) == Session.OFFHOOK, "様子: 通話中の知らせを出さず音だけで話すアプリ");
        ok(au.feed(VoipNote.Kind.NONE, 3, true, 60_000) == Session.OFFHOOK && !au.goneWaiting(),
                "様子: 通話中の知らせを一度も見ていなければ「消えた」と見ない（音だけで話し続ける）");

        VoipState m = new VoipState();
        m.feed(VoipNote.Kind.ONGOING, 0, false, 0);
        ok(m.feed(VoipNote.Kind.ONGOING, 0, false, 60_000) == Session.OFFHOOK, "様子: 音の形を替えないアプリ（両方を見ていない）＝知らせだけで話し続ける");
        ok(!m.bothSeen(), "様子: 両方を見ていない印");

        VoipState u = new VoipState();
        u.feed(VoipNote.Kind.ONGOING, 3, true, 0);
        ok(u.feed(null, 0, false, 1000) == Session.OFFHOOK, "様子: 知らせを読めない回は前の知らせが続いていると見る");
        ok(u.feed(null, 0, false, 5000) == Session.OFFHOOK, "様子: 読めないまま 4 秒（音は消えた）＝まだ前の知らせ（片方だけ）");
        u.feed(null, 0, false, 9500);
        ok(u.feed(null, 0, false, 11_600) == Session.IDLE, "様子: 8 秒読めず音も無い＝終わり（揺れよけの 2 秒の後）");

        VoipState r = new VoipState();
        ok(r.feed(VoipNote.Kind.NONE, 0, false, 0) == Session.IDLE, "様子: 始めから何も無い＝すぐ IDLE（前の値が IDLE）");
        ok(r.feed(VoipNote.Kind.RINGING, 0, false, 100) == Session.RING, "様子: 鳴り始め");
        ok(r.feed(VoipNote.Kind.RINGING, 3, true, 150) == Session.RING, "様子: 鳴っている間に先回りでマイク・mode 3 が出ても鳴っている（回線の電話で出たと見ない・重要5）");
        ok(r.feed(VoipNote.Kind.NONE, 0, false, 200) == Session.RING, "様子: 鳴っている知らせが一瞬消えても前の値");
        ok(r.feed(VoipNote.Kind.NONE, 0, false, 2300) == Session.IDLE, "様子: 鳴り止んで 2 秒＝終わり（出なかった）");
        VoipState sim = new VoipState();
        sim.feed(VoipNote.Kind.ONGOING, 3, true, 0);
        ok(sim.feed(VoipNote.Kind.ONGOING, 2, false, 1000) == Session.OFFHOOK, "様子: SIM の通話（mode=2）が来ても LINE の知らせがあれば話している");
    }

    static void up3() {
        short[] tone = new short[Pcm.RATE];
        for (int i = 0; i < tone.length; i++) tone[i] = (short) (Math.sin(2 * Math.PI * 1000 * i / Pcm.RATE) * 10000);
        Pcm.Up3 u = new Pcm.Up3();
        short[] up = u.feed(tone, tone.length);
        ok(up.length == 48000, "48kHz: 1 秒は 48000 標本");
        short[] tail = java.util.Arrays.copyOfRange(up, 4800, 48000);
        int peak = Pcm.peak(tail, tail.length);
        ok(peak > 9000 && peak < 11000, "48kHz: 1kHz の大きさが保たれる（" + peak + "）");
        // 48kHz の中の 1kHz（周期 48 標本）: 前後の標本の差が小さい＝0 を挟んだ角が残っていない
        int jump = 0;
        for (int i = 4801; i < 48000; i++) jump = Math.max(jump, Math.abs(up[i] - up[i - 1]));
        ok(jump < 2000, "48kHz: 0 を挟んだ角が消えて滑らか（隣との差の最大 " + jump + "）");
        short[] back = new Pcm.Down3().feed(up, up.length);
        short[] bt = java.util.Arrays.copyOfRange(back, 1600, 16000);
        int bp = Pcm.peak(bt, bt.length);
        ok(back.length == 16000 && bp > 9000 && bp < 11000, "48kHz: Down3 で戻すと 16kHz の 1kHz に戻る（" + bp + "）");
        Pcm.Up3 c = new Pcm.Up3();
        short[] a1 = c.feed(java.util.Arrays.copyOfRange(tone, 0, 160), 160), a2 = c.feed(java.util.Arrays.copyOfRange(tone, 160, 320), 160);
        short[] whole = new Pcm.Up3().feed(java.util.Arrays.copyOfRange(tone, 0, 320), 320);
        boolean same = true;
        for (int i = 0; i < 480; i++) same &= a1[i] == whole[i] && a2[i] == whole[480 + i];
        ok(same, "48kHz: 分けて渡しても続けて渡したのと同じ（続けて呼べる）");
        short[] st = Pcm.stereo(new short[]{1, -2, 3}, 3);
        ok(st.length == 6 && st[0] == 1 && st[1] == 1 && st[2] == -2 && st[5] == 3, "2ch: 同じ値を左右に");
        short[] mo = Pcm.mono(new short[]{100, 300, -100, -300, 32767, 32767}, 6);
        ok(mo.length == 3 && mo[0] == 200 && mo[1] == -200 && mo[2] == 32767, "1ch: 左右の平均（溢れない）");
        short[] loud = new short[300];
        for (int i = 0; i < loud.length; i++) loud[i] = (short) (i % 2 == 0 ? 32767 : -32768);
        short[] lu = new Pcm.Up3().feed(loud, loud.length);
        boolean clipped = true;
        for (short v : lu) clipped &= v >= -32768 && v <= 32767;
        ok(clipped && lu.length == 900, "48kHz: 一番大きい音でも溢れずに切る");
    }

    /** VoipState の様子で Session を回す（係の VoipHands の代わりに手の呼ばれ方を記録する）。 */
    static final class Fx implements Session.Fx {
        final List<String> calls = new ArrayList<>();

        Map<String, Object> ring;
        /** 最後に送った ended の訳（0.5.14 の letGo の f7cut を見る）。 */
        String endedWhy = "";

        public void send(int pc, Map<String, Object> msg) {
            if ("ring".equals(msg.get("t"))) ring = msg;
            if ("ended".equals(msg.get("t"))) endedWhy = String.valueOf(msg.get("why"));
            calls.add("send " + pc + " " + msg.get("t") + (msg.containsKey("cb") ? " cb" : "") + (msg.containsKey("keep") ? " keep" : ""));
        }

        public void closePc(int pc) {
            calls.add("close " + pc);
        }

        public void guard() {
            calls.add("guard");
        }

        public void answer() {
            calls.add("answer");
        }

        public void hangUp() {
            calls.add("hangUp");
        }

        public void audioStart(int pc) {
            calls.add("audioStart " + pc);
        }

        public void audioPcLost() {
            calls.add("audioPcLost");
        }

        public void audioBack(int pc) {
            calls.add("audioBack " + pc);
        }

        public void audioStop() {
            calls.add("audioStop");
        }

        public void done(String why, int pc) {
            calls.add("done " + why + " " + pc);
        }

        public void dropDial(boolean byLost) {
            calls.add("dropDial");
        }

        boolean has(String s) {
            return calls.contains(s);
        }

        int at(String s) {
            return calls.indexOf(s);
        }

        /** 呼び出しの数（s と同じ物・s＋空白で始まる物＝「done f7video 0」を「done f7video」で数える）。 */
        int n(String s) {
            int k = 0;
            for (String c : calls) if (c.equals(s) || c.startsWith(s + " ")) k++;
            return k;
        }
    }

    /** 受け手の LINE の印（11/25 Q3）: ring に足すだけの app。古い受け手・古い回線と混ざっても壊れない。 */
    static void mark() {
        Fx f = new Fx();
        Session s = new Session(f, "m1", "LINE・山田", 1, 0).lateGuard().app("line");
        s.pcUp(0, false);
        ok(f.ring != null && "line".equals(f.ring.get("app")) && "LINE・山田".equals(f.ring.get("name")),
                "印: LINE の取り次ぎの ring に app=line（名前の「LINE・山田」はそのまま＝古い受け手は字で分かる）");
        Fx g = new Fx();
        new Session(g, "m2", "山田", 1, 0).pcUp(0, false);
        ok(g.ring != null && !g.ring.containsKey("app"), "印: SIM の着信の ring は今まで通り（app を付けない）");
        Fx h = new Fx();
        new Session(h, "m3", "山田", 1, 0).app("").pcUp(0, true);
        ok(h.ring != null && !h.ring.containsKey("app") && Boolean.TRUE.equals(h.ring.get("cb")), "印: app が空なら付けない（cb はそのまま）");
        ok("line".equals(RecvSession.appOf(Json.obj("t", "ring", "app", "line"))), "印: 受け手は app=line を LINE と読む");
        ok(RecvSession.appOf(Json.obj("t", "ring")).isEmpty(), "印: 古い回線（app 無し）＝印なし");
        // 0.5.13（段4-0）: 知っている値＝表の線の印（0.5.11 までは whatsapp も知らない値だった）
        ok(RecvSession.appOf(Json.obj("t", "ring", "app", "skype")).isEmpty() && RecvSession.appOf(Json.obj("t", "ring", "app", 3L)).isEmpty()
                        && RecvSession.appOf(Json.obj("t", "ring", "app", "LINE")).isEmpty() && RecvSession.appOf(Json.obj("t", "ring", "app", "jp.naver.line.android")).isEmpty(),
                "印: 知らない値・数・大文字・パッケージ名＝印なし（読み飛ばす）");
        ok("whatsapp".equals(RecvSession.appOf(Json.obj("t", "ring", "app", "whatsapp"))) && "telegram".equals(RecvSession.appOf(Json.obj("t", "ring", "app", "telegram"))),
                "印: 表の線の印（whatsapp・telegram）は読む");
        // 受け手の核を通す: app 付きの ring でも今まで通り鳴る
        Map<String, Object> back = Json.read(Json.write(f.ring));
        ok("line".equals(RecvSession.appOf(back)), "印: 線を通した JSON でも読める（入れ子なしの文字列）");
    }

    /** 繋ぎ直し（0.5.4・Q6＝C）: 話している間に受け手との線が切れたら SOLO で待ち、pcBack で BRIDGED に戻る。SIM（back なし）は今のまま。 */
    static void back() {
        Fx f = new Fx();
        VoipState v = new VoipState();
        Session s = new Session(f, "k1", "LINE・山田", 2, 0).lateGuard().app("line").back(60);
        s.callState(v.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s.pcUp(0, false);
        s.pcUp(1, false);
        ok(f.ring != null && Long.valueOf(60).equals(f.ring.get("back")), "繋ぎ直し: ring に back=60（受け手が待つ秒）");
        s.pcMsg(1, "answer", 100);
        s.answerSent(200);
        s.callState(v.feed(VoipNote.Kind.ONGOING, 3, true, 1000), 1000);
        ok(s.state() == Session.St.BRIDGED && !s.awaitingBack(), "繋ぎ直し: 話している間は待っていない");
        ok(!s.pcBack(1), "繋ぎ直し: 線が切れていない時の pcBack は効かない");
        s.pcDown(1);
        ok(s.state() == Session.St.SOLO && s.awaitingBack() && f.has("audioPcLost"), "繋ぎ直し: 話している間の線切れ → SOLO で待つ（audioPcLost）");
        ok(!s.pcBack(0), "繋ぎ直し: 出ていない受け手の線では戻らない");
        f.calls.clear();
        ok(s.pcBack(1) && s.state() == Session.St.BRIDGED && f.has("send 1 active") && f.has("audioBack 1") && s.hears(1),
                "繋ぎ直し: pcBack で BRIDGED に戻る（受け手へ active・audioBack・声を聞く）");
        s.pcDown(1);
        ok(s.awaitingBack(), "繋ぎ直し: 2回目の線切れもまた待つ");
        s.callState(v.feed(VoipNote.Kind.NONE, 0, false, 2000), 2000);
        s.callState(v.feed(VoipNote.Kind.NONE, 0, false, 12_000), 12_000);
        ok(s.state() == Session.St.DONE && !s.awaitingBack() && !s.pcBack(1), "繋ぎ直し: 待っている間に LINE が終わったら終わる（その後の pcBack は効かない）");
        // 話す前（ANSWERING）の線切れは待たない
        Fx g = new Fx();
        VoipState w = new VoipState();
        Session s2 = new Session(g, "k2", "LINE", 1, 0).lateGuard().app("line").back(60);
        s2.callState(w.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s2.pcUp(0, false);
        s2.pcMsg(0, "answer", 100);
        s2.answerSent(200);
        s2.pcDown(0);
        s2.callState(w.feed(VoipNote.Kind.ONGOING, 3, true, 1000), 1000);
        ok(s2.state() == Session.St.SOLO && !s2.awaitingBack() && g.has("audioStart -1") && !s2.pcBack(0),
                "繋ぎ直し: 話す前の線切れは待たない（audioStart -1＝LINE を切る）");
        // SIM（back なし）は今のまま
        Fx h = new Fx();
        Session s3 = new Session(h, "k3", "山田", 1, 0);
        s3.pcUp(0, false);
        ok(h.ring != null && !h.ring.containsKey("back"), "繋ぎ直し: SIM の ring に back は付けない");
        s3.callState(Session.RING, 0);
        s3.pcMsg(0, "answer", 100);
        s3.answerSent(200);
        s3.callState(Session.OFFHOOK, 1000);
        s3.pcDown(0);
        ok(s3.state() == Session.St.SOLO && !s3.awaitingBack() && !s3.pcBack(0), "繋ぎ直し: SIM は線が切れても繋ぎ直さない（今まで通り SOLO）");
    }

    /** 録音の名前（11/25）: YYYY-MM-DD_HHMMSS_<アプリ>_<名前>_<番号>_in.ogg の中ほど。 */
    static void recName() {
        ok(RecName.mid(RecName.PHONE, "山田 太郎", "090-1234-5678").equals("phone_山田 太郎_09012345678"), "録音の名前: 電話＝phone・連絡先の名前・番号（数字だけ）");
        ok(RecName.mid(RecName.PHONE, "", "+81 90 1234 5678").equals("phone__+819012345678"), "録音の名前: 連絡先に無い＝名前は空（__）・+ は残す");
        ok(RecName.mid(VoipNote.LINE, "山田", "").equals("jp.naver.line.android_山田_"), "録音の名前: LINE＝パッケージ名・知らせの名前・番号は空");
        ok(RecName.mid(RecName.PHONE, "a/b\\c:d*e?f\"g<h>i|j", "1").equals("phone_a_b_c_d_e_f_g_h_i_j_1"), "録音の名前: 使えない字は _ に");
        ok(RecName.mid(RecName.PHONE, "山\n田\u0007‮", "").equals("phone_山田_"), "録音の名前: 制御・向きの字は除く");
        String longName = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん";
        String m = RecName.mid(RecName.PHONE, longName, "");
        ok(m.equals("phone_" + longName.substring(0, 40) + "_"), "録音の名前: 長い名前は 40 字で切る");
        ok(RecName.mid(RecName.PHONE, ".山田.", "").equals("phone__山田__"), "録音の名前: 頭と終わりの . は _ に");
        ok(RecName.mid(RecName.PHONE, null, null).equals("phone__"), "録音の名前: null でも落ちない");
        ok(RecName.contactOnly("下4桁 1234").isEmpty() && RecName.contactOnly("非通知").isEmpty() && RecName.contactOnly("着信").isEmpty()
                && RecName.contactOnly("相手").isEmpty() && RecName.contactOnly("09012345678").isEmpty() && RecName.contactOnly("山田").equals("山田"),
                "録音の名前: 折り返しの名前は連絡先の名前だけ（下4桁・非通知・番号らしい物は空）");
        ok(RecName.mid(RecName.PHONE, "山田_太郎", "").equals("phone_山田＿太郎_"), "録音の名前: 名前の中の _ は全角の ＿（欄の区切りと紛れない）");
        // 記録・控えに書く形（査読 重要1）: 相手の名前と番号は … で伏せる
        String full = "2026-11-25_165200_" + RecName.mid(RecName.PHONE, "山田 太郎", "09012345678") + "_in.ogg";
        String safe = RecName.safe(full);
        ok(safe.equals("2026-11-25_165200_…_in.ogg"), "記録の形: 日付と時刻と in だけ（" + safe + "）");
        ok(!safe.matches(".*[0-9]{5}.*[0-9]{5}.*") && !safe.contains("山田") && !safe.contains("0901"), "記録の形: 番号・名前が残らない");
        ok(RecName.safe("2026-11-17_132029_in.ogg").equals("2026-11-17_132029_in.ogg"), "記録の形: 古い形はそのまま");
        ok(RecName.safe("2026-11-25_165200_phone_山田__out.ogg").equals("2026-11-25_165200_…_out.ogg")
                && RecName.safe("2026-11-25_165200_phone_山田_1_inb.ogg").equals("2026-11-25_165200_…_inb.ogg")
                && RecName.safe("2026-11-25_165200_jp.naver.line.android_山田__in.wav").equals("2026-11-25_165200_…_in.wav"),
                "記録の形: 折り返し・同じ秒の2本目（inb）・WAV でも伏せる");
        ok(RecName.safe(null).isEmpty() && RecName.safe("x.ogg").equals("x.ogg"), "記録の形: 空・違う形はそのまま");
        // 消す台本・文字起こしの頭の日付の拾い方（callrec-trim.sh は名前の順・calltest の grep は 20…_in.ogg）がそのまま効く形
        String file = "2026-11-25_165200_" + RecName.mid(RecName.PHONE, "山田 太郎", "0901234") + "_in.ogg";
        ok(file.matches("20[0-9]{2}-[0-9]{2}-[0-9]{2}_[0-9]{6}_.*_in\\.ogg"), "録音の名前: 頭が日付・終わりが _in.ogg のまま");
    }

    static void flow() {
        // 受け手で出て話し、受け手が切る（LINE の知らせ・音の様子は VoipState が作る）
        Fx fx = new Fx();
        VoipState vs = new VoipState();
        Session s = new Session(fx, "c1", "LINE・山田", 2, 0).lateGuard();
        s.callState(vs.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s.pcUp(0, false);
        s.pcUp(1, false);
        ok(!fx.has("guard") && fx.has("send 0 ring") && !fx.calls.contains("send 0 ring cb"), "流れ: 鳴らす（cb を付けない・録音アプリの係はまだ外さない）");
        s.pcMsg(1, "answer", 1000);
        ok(s.state() == Session.St.ANSWERING && fx.has("answer") && fx.has("send 0 taken") && fx.has("close 0"), "流れ: 受け手 2 が出る → ほかは鳴り止む");
        ok(fx.has("guard") && fx.at("guard") < fx.at("answer"), "流れ: 出ると決まった時に guard → answer の順（重要1）");
        ok(s.answerSent(1100), "流れ: 応答を出す順番");
        s.callState(vs.feed(VoipNote.Kind.RINGING, 0, false, 1500), 1500);
        s.callState(vs.feed(VoipNote.Kind.ONGOING, 3, true, 2500), 2500);
        ok(s.state() == Session.St.BRIDGED && fx.has("audioStart 1") && fx.has("send 1 active"), "流れ: LINE が通話中に替わる → 話す");
        s.pcMsg(1, "hangup", 30_000);
        ok(fx.has("hangUp"), "流れ: 受け手が切る → 係が LINE の終了を押す");
        s.callState(vs.feed(VoipNote.Kind.NONE, 0, false, 31_000), 31_000);
        ok(s.state() == Session.St.BRIDGED, "流れ: 消えた直後は揺れよけでまだ話している");
        s.callState(vs.feed(VoipNote.Kind.NONE, 0, false, 31_500), 31_500);
        ok(s.state() == Session.St.DONE && fx.has("audioStop") && fx.has("done end 1") && fx.at("audioStop") < fx.at("done end 1"),
                "流れ: 0.5 秒で終わり → 音を止めてから終わりの知らせ（線は残さない・0.5.7）");
        ok(!fx.calls.contains("send 1 ended keep"), "流れ: 終わりに線を残さない（keep が無い）");

        // 相手が先に切った（0.5.7・回線の電話で受け手が閉じるまで 4〜7 秒）: 通話中の知らせが消えて 0.5 秒で、後始末（audioStop＝混ぜ場を外す前の確かめ）より先に受け手へ ended
        Fx fe = new Fx();
        VoipState ve = new VoipState();
        Session se = new Session(fe, "c9", "LINE・山田", 1, 0).lateGuard();
        se.callState(ve.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        se.pcUp(0, false);
        se.pcMsg(0, "answer", 1000);
        se.answerSent(1100);
        se.callState(ve.feed(VoipNote.Kind.ONGOING, 3, true, 2500), 2500);
        se.callState(ve.feed(VoipNote.Kind.NONE, 3, true, 60_000), 60_000);   // 相手が切った（LINE はまだ mode 3・マイクを持っている）
        ok(se.state() == Session.St.BRIDGED, "相手が切る: 知らせが消えた直後はまだ");
        se.callState(ve.feed(VoipNote.Kind.NONE, 3, true, 60_500), 60_500);
        ok(se.state() == Session.St.DONE && fe.has("send 0 ended") && fe.at("send 0 ended") < fe.at("audioStop"),
                "相手が切る: 0.5 秒で受け手へ ended を後始末より先に送る（LINE の音が残っていても）");

        // 回線の電話で出た: 受け手は鳴り止み、Session は SOLO（係は guard を遅らせた＝録らない・LINE には触らない）
        Fx f2 = new Fx();
        VoipState v2 = new VoipState();
        Session s2 = new Session(f2, "c2", "LINE・山田", 1, 0).lateGuard();
        s2.callState(v2.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s2.pcUp(0, false);
        s2.callState(v2.feed(VoipNote.Kind.ONGOING, 3, true, 3000), 3000);
        ok(s2.state() == Session.St.DONE && f2.has("send 0 taken") && f2.has("done phone -1") && !f2.has("guard") && !f2.has("audioStart -1")
                && !f2.has("audioStop"), "流れ: 回線の電話で出た → 受け手は鳴り止み、Session はすぐ終わる（係も音も触らない＝録音アプリが録る・重要1 の b）");

        // 誰も出ない（相手がやめた）
        Fx f3 = new Fx();
        VoipState v3 = new VoipState();
        Session s3 = new Session(f3, "c3", "LINE", 1, 0).lateGuard();
        s3.callState(v3.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s3.pcUp(0, false);
        s3.callState(v3.feed(VoipNote.Kind.NONE, 0, false, 9000), 9000);
        s3.callState(v3.feed(VoipNote.Kind.NONE, 0, false, 11_500), 11_500);
        ok(s3.state() == Session.St.DONE && f3.has("done missed -1") && !f3.has("audioStop"), "流れ: 出ないまま相手がやめた＝missed（係を外していない＝audioStop も無い）");

        // 応答を頼んだ後・話し始める前に線が切れた → 通話になったら SOLO・audioStart(-1)（係は混ぜ場を外して回線の電話へ戻す・重要1 の c）
        Fx f6 = new Fx();
        VoipState v6 = new VoipState();
        Session s6 = new Session(f6, "c6", "LINE", 1, 0).lateGuard();
        s6.callState(v6.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s6.pcUp(0, false);
        s6.pcMsg(0, "answer", 100);
        s6.answerSent(200);
        s6.pcDown(0);
        s6.callState(v6.feed(VoipNote.Kind.ONGOING, 3, true, 1500), 1500);
        ok(s6.state() == Session.St.SOLO && f6.has("guard") && f6.has("audioStart -1"), "流れ: 出る途中で線が切れた → SOLO・audioStart(-1)");
        s6.callState(v6.feed(VoipNote.Kind.NONE, 0, false, 20_000), 20_000);
        s6.callState(v6.feed(VoipNote.Kind.NONE, 0, false, 22_500), 22_500);
        ok(s6.state() == Session.St.DONE && f6.has("audioStop"), "流れ: その後の終わりで audioStop（係を戻す）");

        // 鳴っている間に受け手が断る → hangUp（係が拒否を押す。押せなければ係が abort で終える）
        Fx f7 = new Fx();
        VoipState v7 = new VoipState();
        Session s7 = new Session(f7, "c7", "LINE", 2, 0).lateGuard();
        s7.callState(v7.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s7.pcUp(0, false);
        s7.pcUp(1, false);
        s7.pcMsg(0, "reject", 500);
        ok(f7.has("hangUp") && !f7.has("guard"), "流れ: 鳴っている間の断り → hangUp（係は外していない）");
        s7.abort("rejected");
        ok(s7.state() == Session.St.DONE && f7.has("send 1 ended") && !f7.has("audioStop"), "流れ: 拒否を押せない時の abort → ほかの受け手も鳴り止む（重要2）");

        // 受け手との線が切れた（話している間）→ SOLO・audioPcLost（係は混ぜ場を外して LINE を回線の電話へ戻す）
        Fx f4 = new Fx();
        VoipState v4 = new VoipState();
        Session s4 = new Session(f4, "c4", "LINE", 1, 0).lateGuard();
        s4.callState(v4.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s4.pcUp(0, false);
        s4.pcMsg(0, "answer", 100);
        s4.answerSent(200);
        s4.callState(v4.feed(VoipNote.Kind.ONGOING, 3, true, 1000), 1000);
        s4.pcDown(0);
        ok(s4.state() == Session.St.SOLO && f4.has("audioPcLost"), "流れ: 話している間に線が切れた → audioPcLost（混ぜ場を外す合図）");

        // 応答を押しても通話にならない → answer-failed（10 秒）
        Fx f5 = new Fx();
        VoipState v5 = new VoipState();
        Session s5 = new Session(f5, "c5", "LINE", 1, 0).lateGuard();
        s5.callState(v5.feed(VoipNote.Kind.RINGING, 0, false, 0), 0);
        s5.pcUp(0, false);
        s5.pcMsg(0, "answer", 100);
        s5.answerSent(200);
        s5.callState(v5.feed(VoipNote.Kind.RINGING, 0, false, 10_300), 10_300);
        ok(s5.state() == Session.St.DONE && f5.has("done answer-failed 0") && f5.has("audioStop"), "流れ: 応答が通らない → answer-failed・audioStop");
    }
}
