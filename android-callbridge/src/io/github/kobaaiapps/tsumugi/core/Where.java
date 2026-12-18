package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 0.5.9 ①: 回線の電話が許可した網に居るか（設計メモ（非公開） の 1）。Android に頼らない（網の一覧は Android の側 Away が集めて渡す）。
 *   中＝VPN でない Wi-Fi（か有線）の網に、許可した LAN の住所（許す網＝Nets.lan・0.5.11 から範囲は組む時の既定）が付いている。
 *   外＝そういう網が無い（モバイル通信だけ・Wi-Fi なし・よその Wi-Fi）。
 *   分からない＝網を読めない・Wi-Fi はあるがまだ IPv4 が付いていない＝「中」と同じに扱う（取りこぼさない側・頼み書き）。
 * SSID・網の口の名前・既定の道は見ない（機種と場所に縛らない・Tailscale が入っていると既定の網は VPN になる）。
 */
public final class Where {
    private Where() { }

    public enum Place { IN, OUT, UNKNOWN }

    /** 網の1つ（Android の Network の写し）。wifi＝Wi-Fi か有線・vpn＝VPN（VPN は下の網の Wi-Fi も名乗るので先に除く）・v4＝その網の IPv4 の住所。 */
    public static final class Net {
        final boolean wifi, vpn;
        final List<String> v4;

        public Net(boolean wifi, boolean vpn, List<String> v4) {
            this.wifi = wifi;
            this.vpn = vpn;
            this.v4 = v4 == null ? new ArrayList<String>() : v4;
        }
    }

    /** 許可した LAN の住所か（許す網のうち Tailscale でない物＝.0・.255 は入れない・Nets.lan）。 */
    public static boolean homeLan(String ip) {
        return Nets.lan(ip);
    }

    /** 網の一覧 → 中／外／分からない。null（読めなかった）は分からない。 */
    public static Place decide(List<Net> nets) {
        if (nets == null) return Place.UNKNOWN;
        boolean pending = false, wifiSeen = false, vpnOverWifi = false;
        for (Net n : nets) {
            if (n == null || !n.wifi) continue;
            if (n.vpn) {
                vpnOverWifi = true;   // VPN は下の網の Wi-Fi も名乗る＝下に Wi-Fi がある
                continue;
            }
            wifiSeen = true;
            if (n.v4.isEmpty()) {
                pending = true;   // 繋がった直後で住所がまだ（DHCP の最中・IPv6 だけの間）＝分からない
                continue;
            }
            for (String a : n.v4) if (homeLan(a)) return Place.IN;
        }
        // VPN の下に Wi-Fi があるのに Wi-Fi の網そのものが見えない＝読めていない（査読 J4）＝分からない
        if (pending || (vpnOverWifi && !wifiSeen)) return Place.UNKNOWN;
        return Place.OUT;
    }

    /** 外（鳴らさない側）と決まった時だけ true。分からない時は false（今まで通り鳴らす）。 */
    public static boolean away(Place p) {
        return p == Place.OUT;
    }

    /** keepAway の答え: 残した繋ぐ先の字と、抜いた数。 */
    public static final class Kept {
        public final String text;
        public final int dropped;

        public Kept(String text, int dropped) {
            this.text = text;
            this.dropped = dropped;
        }
    }

    /**
     * 繋ぐ先の字（Store.pcsText＝Pc.save の行の並び）から、「回線の電話が外の時も鳴らす」の指紋（ok）に入っていない行を抜く。
     * 残す行は字をそのまま残す（係が今まで通り読む）。読めない行は数えずに捨てる（係も読み飛ばす行）。
     */
    public static Kept keepAway(String pcsText, Collection<String> ok) {
        StringBuilder b = new StringBuilder();
        int dropped = 0;
        if (pcsText != null) {
            for (String line : pcsText.split("\n")) {
                if (line.isEmpty()) continue;
                Pc p = Pc.load(line);
                if (p == null) continue;
                if (ok != null && ok.contains(p.fp)) b.append(line).append('\n');
                else dropped++;
            }
        }
        return new Kept(b.toString(), dropped);
    }
}
