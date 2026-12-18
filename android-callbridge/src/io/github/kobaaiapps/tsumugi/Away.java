package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.Where;

/**
 * 0.5.9 ①: 回線の電話が許可した Wi-Fi に居るか（設計メモ（非公開） の 1）。網の一覧を読んで core/Where へ渡すだけ（読むだけ・速い）。
 * 着信の受け口（RingReceiver）・LINE の見張り（LineSpy）で、係へ渡す繋ぐ先を絞る（外の時は「回線の電話が外の時も鳴らす」にした先だけ）。
 */
public final class Away {
    private Away() { }

    /** 今の居場所。読めなければ UNKNOWN（＝今まで通り鳴らす）。 */
    static Where.Place place(Context c) {
        if (TestBuild.ON) {   // 試験用に組んだ版だけ: 試験の口で居場所を決める（エミュレーターの Wi-Fi は許可した網の番号ではない・査読 J5）
            String t = Store.prefs(c).getString("test_place", "");
            if (t.equals("in")) return Where.Place.IN;
            if (t.equals("out")) return Where.Place.OUT;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return Where.Place.UNKNOWN;
            List<Where.Net> nets = new ArrayList<>();
            for (Network n : cm.getAllNetworks()) {
                Where.Net w = net(cm, n);
                if (w != null) nets.add(w);
            }
            return Where.decide(nets);
        } catch (RuntimeException e) {   // 許しが無い・網の係が答えない
            return Where.Place.UNKNOWN;
        }
    }

    /** 1つの網が許可した LAN か（LineWait の Wi-Fi の網・読めなければ true＝今まで通り待つ）。 */
    static boolean homeNet(Context c, Network n) {
        if (TestBuild.ON) {   // 試験用に組んだ版だけ: 試験の口の居場所（place）に従う（段B の通し dial.sh もエミュレーターで動くように）
            String t = Store.prefs(c).getString("test_place", "");
            if (t.equals("in")) return true;
            if (t.equals("out")) return false;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || n == null) return true;
            Where.Net w = net(cm, n);
            List<Where.Net> one = new ArrayList<>();
            if (w != null) one.add(w);
            return !Where.away(w == null ? Where.Place.UNKNOWN : Where.decide(one));
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** 試し口（試験用に組んだ版だけ・RecvTestReceiver の place）: 居場所を in・out とみなす（"" で見分けに戻す）。段B の待ちも見直す。 */
    public static void setPlaceFromTest(Context c, String p) {
        if (!TestBuild.ON) return;
        Store.prefs(c).edit().putString("test_place", p).commit();
        LineWait.ensure(c, LineWait.REWIRE);
    }

    /** 試し口（RecvTestReceiver の away）: 繋ぐ先ぜんぶの「回線の電話が外の時も鳴らす」を入・切。答えは入にした数。 */
    public static int setAllFromTest(Context c, boolean on) {
        int n = 0;
        for (io.github.kobaaiapps.tsumugi.core.Pc p : Store.pcs(c)) {
            Store.setAwayRing(c, p.fp, on);
            if (on) n++;
        }
        return n;
    }

    /** 点検の行: 中（住所の番号の頭）・外・分からない。 */
    static String diag(Context c) {
        Where.Place p = place(c);
        return p == Where.Place.IN ? "in" : p == Where.Place.OUT ? "out" : "unknown";
    }

    private static Where.Net net(ConnectivityManager cm, Network n) {
        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
        LinkProperties lp = cm.getLinkProperties(n);
        if (nc == null || lp == null) return null;   // 消えかけの網
        List<String> v4 = new ArrayList<>();
        for (LinkAddress a : lp.getLinkAddresses()) {
            if (a.getAddress() instanceof Inet4Address) v4.add(a.getAddress().getHostAddress());
        }
        boolean wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
        return new Where.Net(wifi, nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN), v4);
    }

    /**
     * 係へ渡す繋ぐ先の字を、居場所で絞る。外なら「回線の電話が外の時も鳴らす」の先だけ（全部抜けたら ""）。中・分からないならそのまま。
     * 返り値の dropped＝抜いた数（前の着信の字に足す）。
     */
    static Where.Kept filter(Context c, String pcsText) {
        if (pcsText == null || pcsText.isEmpty()) return Where.keepAway("", null);
        Where.Place p = place(c);
        if (!Where.away(p)) return new Where.Kept(pcsText, 0);
        return Where.keepAway(pcsText, Store.awayRing(c));
    }
}
