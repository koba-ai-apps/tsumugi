package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.History;
import io.github.kobaaiapps.tsumugi.core.Line;
import io.github.kobaaiapps.tsumugi.core.Pc;
import io.github.kobaaiapps.tsumugi.core.SelfCert;

/**
 * 受け手の役が覚える物（アプリの私的な置き場＝ほかのアプリ・shell からは読めない）: 入り切り・名前・中継の住所・組み合わせた回線・機種の設定の印、
 * と受け手の証明書（秘密鍵と DER・getFilesDir()）。回線の札そのものは持たない（SHA-256 だけ・Line）。回線の役の Store とは別の置き場。
 */
final class RecvStore {
    private RecvStore() { }

    private static final String KEY_FILE = "recv-key.p8", CERT_FILE = "recv-cert.der";
    private static SelfCert cert;

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("recv", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("on", false);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("on", on).commit();   // すぐ書く（直後に再起動しても入り切りを取り違えない）
    }

    /** 使う人が付けた名前（無ければ null＝機種名）。 */
    static String name(Context c) {
        return prefs(c).getString("name", null);
    }

    static void setName(Context c, String s) {
        prefs(c).edit().putString("name", s).apply();
    }

    static String[] hosts(Context c) {
        String s = prefs(c).getString("hosts", "");
        List<String> out = new ArrayList<>();
        for (String h : s.split(",")) if (Pc.allowedHost(h) && !out.contains(h)) out.add(h);
        return out.isEmpty() ? Recv.DEFAULT_HOSTS.clone() : out.toArray(new String[0]);
    }

    static void setHosts(Context c, String[] hosts) {
        prefs(c).edit().putString("hosts", String.join(",", hosts)).apply();
    }

    static synchronized List<Line> lines(Context c) {
        return Line.loadAll(prefs(c).getString("lines", ""));
    }

    private static void save(Context c, List<Line> all) {
        prefs(c).edit().putString("lines", Line.saveAll(all)).commit();
    }

    /** 足す（同じ dev は入れ替え）。 */
    static synchronized void addLine(Context c, Line l) {
        List<Line> out = new ArrayList<>();
        for (Line x : lines(c)) if (!x.dev.equals(l.dev)) out.add(x);
        out.add(l);
        save(c, out);
    }

    static synchronized void setRing(Context c, String dev, boolean on) {
        List<Line> out = new ArrayList<>();
        for (Line x : lines(c)) out.add(x.dev.equals(dev) ? x.withRing(on) : x);
        save(c, out);
    }

    /** 回線が伝えた宛先と発信の許し（0.4b の me）。変わった時だけ書いて true。 */
    static synchronized boolean setMe(Context c, String dev, String fp, boolean out) {
        List<Line> out2 = new ArrayList<>();
        boolean changed = false;
        for (Line x : lines(c)) {
            if (x.dev.equals(dev)) {
                Line y = x.withMe(fp, out);
                changed = y.canDial() != x.canDial() || !y.fp.equals(x.fp);
                out2.add(y);
            } else {
                out2.add(x);
            }
        }
        if (changed) save(c, out2);
        return changed;
    }

    static synchronized void remove(Context c, String dev) {
        List<Line> out = new ArrayList<>();
        for (Line x : lines(c)) if (!x.dev.equals(dev)) out.add(x);
        save(c, out);
        prefs(c).edit().remove("kts_" + dev).apply();   // 0.5.9: その回線が覚えていた Tailscale の住所も忘れる
    }

    /** 0.5.9 ②: 回線の繋ぎ方（直・中継ごし）。替わった時だけ書いて true（直にした時は確かめ前から）。 */
    static synchronized boolean setDirect(Context c, String dev, boolean on) {
        List<Line> out = new ArrayList<>();
        boolean changed = false;
        for (Line x : lines(c)) {
            if (x.dev.equals(dev) && x.direct != on) {
                out.add(x.withDirect(on));
                changed = true;
            } else {
                out.add(x);
            }
        }
        if (changed) save(c, out);
        return changed;
    }

    /** 0.5.9: 確かめ前／確かめ済み（dev＝null なら直の回線ぜんぶ＝自分の住所が替わった時）。替わった時だけ書いて true。 */
    static synchronized boolean setUnsure(Context c, String dev, boolean on) {
        List<Line> out = new ArrayList<>();
        boolean changed = false;
        for (Line x : lines(c)) {
            if (x.direct && x.unsure != on && (dev == null || x.dev.equals(dev))) {
                out.add(x.withUnsure(on));
                changed = true;
            } else {
                out.add(x);
            }
        }
        if (changed) save(c, out);
        return changed;
    }

    /**
     * 0.5.9: 自分が居た許可した LAN の住所（網ごとに最後の1つ＝許す網の範囲ごと）。回線へ ok の h で伝える（回線の電話がどちらの拠点に居ても届く）。
     * 替わった時だけ書いて true。0.5.11: 鍵は Nets.ownKey（私たちの範囲では 0.5.10 と同じ own10・own100＝起こし直しても覚えが残る）。
     */
    static synchronized boolean setOwn(Context c, String lan) {
        String key = lan == null ? null : io.github.kobaaiapps.tsumugi.core.Nets.ownKey(lan);
        if (key == null) return false;
        if (lan.equals(prefs(c).getString(key, ""))) return false;
        prefs(c).edit().putString(key, lan).commit();
        return true;
    }

    static List<String> own(Context c) {
        List<String> out = new ArrayList<>();
        for (String k : io.github.kobaaiapps.tsumugi.core.Nets.ownKeys()) {
            String s = prefs(c).getString(k, "");
            if (io.github.kobaaiapps.tsumugi.core.Where.homeLan(s)) out.add(s);
        }
        return out;
    }

    /**
     * 0.5.9（監査 4巡目）: 回線（dev）が名乗りで言った「今覚えている受け手の Tailscale の住所」（kt）。回線ごと・起こし直しても残す。
     * 直の受け手が中継をやめてよいのは、全部の直の回線について、この住所の口が今開いている時だけ（DirectDoor.tsReachable）。
     * 受け手が書いた住所でなく回線が持っている住所を正にする（QR だけ出した・LINE の線・回線が2台・回線が覚え損ねた、でも食い違わない）。替わったら true。
     */
    static synchronized boolean setKnownTs(Context c, String dev, String kt) {
        List<String> ts = new ArrayList<>();
        if (kt != null) for (String a : kt.split(",")) if (io.github.kobaaiapps.tsumugi.core.Door.peerOk(true, a) && !ts.contains(a) && ts.size() < 6) ts.add(a);
        java.util.Collections.sort(ts);   // 並びだけ替わっても書き換えない（監査 5巡目）
        String v = String.join(",", ts);
        if (v.equals(prefs(c).getString("kts_" + dev, ""))) return false;
        prefs(c).edit().putString("kts_" + dev, v).commit();
        return true;
    }

    /** 0.5.9（監査 6巡目）: 覚えを減らすだけ（今の値のうち allow にもある住所だけ・読んで書くのを一度に）。替わったら true。 */
    static synchronized boolean shrinkKnownTs(Context c, String dev, String allow) {
        String cur = prefs(c).getString("kts_" + dev, "");
        String v = io.github.kobaaiapps.tsumugi.core.Door.keepOnly(cur, allow);
        if (v.equals(cur)) return false;
        prefs(c).edit().putString("kts_" + dev, v).commit();
        return true;
    }

    static List<String> knownTs(Context c, String dev) {
        List<String> out = new ArrayList<>();
        for (String a : prefs(c).getString("kts_" + dev, "").split(",")) if (!a.isEmpty()) out.add(a);
        return out;
    }

    /** 0.5.9: 試験の口（試験用に組んだ版だけ・RecvTestReceiver）: 直の口をエミュレーターの網でも開ける／QR と ok の h に載せる住所。 */
    static String testDirect(Context c) {
        return prefs(c).getString("test_direct", "");
    }

    static void testDirect(Context c, String adv) {
        if (adv == null || adv.isEmpty()) prefs(c).edit().remove("test_direct").apply();
        else prefs(c).edit().putString("test_direct", adv).apply();
    }

    static boolean mark(Context c, String key) {
        return prefs(c).getBoolean("mark_" + key, false);
    }

    static void setMark(Context c, String key, boolean on) {
        prefs(c).edit().putBoolean("mark_" + key, on).apply();
    }

    /** 履歴（1行の JSON・新しい順・History の決まりで古い物を落とす）。 */
    static synchronized void addHistory(Context c, String e) {
        prefs(c).edit().putString("history", String.join("\n", History.add(history(c), e, System.currentTimeMillis()))).apply();
    }

    public static List<String> history(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : prefs(c).getString("history", "").split("\n")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    /** 受け手の証明書。初回に作って置き場へ書き、次からはそれを読む（読めない・組でない時は作り直す＝回線とは組み直しになる）。 */
    static synchronized SelfCert cert(Context c) {
        if (cert != null) return cert;
        File dir = c.getApplicationContext().getFilesDir();
        File kf = new File(dir, KEY_FILE), cf = new File(dir, CERT_FILE);
        if (kf.isFile() && cf.isFile()) {
            try {
                cert = SelfCert.load(Files.readAllBytes(kf.toPath()), Files.readAllBytes(cf.toPath()));
                return cert;
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                RecvLog.add(c, "証明書を読めない（" + e.getClass().getSimpleName() + "）＝作り直す");
            }
        }
        try {
            SelfCert s = SelfCert.make();
            write(kf, s.keyBytes());
            write(cf, s.der);
            cert = s;
            RecvLog.add(c, "証明書を作った");
            return cert;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("証明書を作れない", e);
        }
    }

    /** 書きかけを残さない（別の名前に書いてから入れ替える）。 */
    private static void write(File f, byte[] b) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(b);
            o.getFD().sync();
        }
        if (!tmp.renameTo(f)) throw new IOException("置き場に書けない");
    }
}
