package io.github.kobaaiapps.tsumugi.shell;

import android.net.Uri;
import android.os.Bundle;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.TelecomDump;

/**
 * 折り返しの発信と「どの通話か」の見分け（shell の立場・probe/DialProbe.java で確かめた形）。
 *   発信: TelecomManager.placeCall。回線はいつも名指し（既定の発信の回線・無ければ1つ目）。駄目なら am start の CALL。
 *   通話の見分け: dumpsys telecom の「今ある通話」（mCalls の [Call id=TC@N, state=…]）と「前に立つ通話」（Foreground call）。
 *   **切る時の守り**: endCall() は前に立つ通話を切る＝自分の通話がもう無いのに呼ぶと、鳴っている割り込みの着信を断ってしまう。
 *   → 切る直前に「覚えた通話が残っていて、ほかに通話が無いか前に立っている」を確かめてから。無ければ切らない。
 * 番号は記録・例外の字に出さない（呼ぶ側も渡さない）。
 */
final class Dialer {
    private Dialer() { }

    /** dumpsys telecom の1回の読み。calls＝[id, state] の並び（読めなければ ok=false）。 */
    static final class Snap {
        final boolean ok;
        final List<String[]> calls = new ArrayList<>();
        String fg = "";

        Snap(boolean ok) {
            this.ok = ok;
        }

        String state(String id) {
            for (String[] c : calls) if (c[0].equals(id)) return c[1];
            return null;
        }

        boolean has(String id) {
            return state(id) != null;
        }

        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            for (String[] c : calls) b.append(c[0]).append(' ').append(c[1]).append(' ');
            return (b.length() == 0 ? "通話なし" : b.toString().trim()) + (fg.isEmpty() ? "" : "・前=" + fg);
        }
    }

    /** 電話の様子（0＝何もない・1＝鳴っている・2＝話している）を読む口（BridgeService が入れる）。無ければ「読めた・0件」を信じない。 */
    static volatile java.util.function.IntSupplier callState;

    static Snap snap() {
        ShellEnv.Out o = ShellEnv.run(5, "dumpsys", "telecom");
        return o.ok() ? of(TelecomDump.parse(o.text)) : new Snap(false);
    }

    /**
     * 字の読み（TelecomDump）を Snap に。読めたのに通話0件で、電話の様子が何もない（IDLE）でなければ ok=false
     * （機種で字の形が違って一覧が空に読めた＝「もう無い」と取り違えない・回線の電話の Xiaomi の OS は形を見ていない）。
     */
    private static Snap of(TelecomDump p) {
        boolean ok = p.ok;
        if (ok && p.calls.isEmpty()) {
            java.util.function.IntSupplier cs = callState;
            ok = cs != null && cs.getAsInt() == 0;
        }
        Snap s = new Snap(ok);
        if (ok) {
            s.calls.addAll(p.calls);
            s.fg = p.fg;
        }
        return s;
    }

    /** ⚙ の点検に出す要約（印と状態だけ・番号は出さない）。 */
    static String diag() {
        ShellEnv.Out o = ShellEnv.run(5, "dumpsys", "telecom");
        if (!o.ok()) return "dumpsys ng";
        TelecomDump p = TelecomDump.parse(o.text);
        Snap s = of(p);
        return (s.ok ? "ok " : p.ok ? "ng（0件なのに電話が待ち受けでない）" : "ng ") + p.summary();
    }

    /** 発信に使う回線（既定の発信の回線・無ければ1つ目・無ければ null＝名指しなし）。 */
    static PhoneAccountHandle account(TelecomManager tm) {
        try {
            List<PhoneAccountHandle> l = tm.getCallCapablePhoneAccounts();
            if (l == null || l.isEmpty()) return null;
            PhoneAccountHandle def = null;
            try {
                def = tm.getDefaultOutgoingPhoneAccount("tel");
            } catch (Throwable ignored) {
            }
            return def != null && l.contains(def) ? def : l.get(0);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 発信する（placeCall → 駄目なら am start の CALL）。通れば "telecom" か "intent"、駄目なら null、am start が時間切れなら "unsure"。 */
    static String place(TelecomManager tm, String number, PhoneAccountHandle acct) {
        Uri u = Uri.fromParts("tel", number, null);
        try {
            Bundle extras = new Bundle();
            if (acct != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, acct);
            tm.placeCall(u, extras);
            return "telecom";
        } catch (Throwable t) {
            ShellEnv.Out o = ShellEnv.run(10, "am", "start", "--user", "0", "-a", "android.intent.action.CALL", "-d", u.toString());
            // 時間切れ（code < 0）は出たか分からない＝"unsure"（呼ぶ側が新しい通話を探して決める）
            return o.ok() ? "intent" : o.code < 0 ? "unsure" : null;
        }
    }

    /**
     * 発信の後に出来た通話（before に無かった印）を、limitMs まで待って探す。見つからなければ ""。
     * 同じ時に来た着信（鳴っている側の様子）は自分の発信と取り違えないよう飛ばす（11/22 エミュレーターで、発信と同時の着信を拾った）。
     */
    static String findNew(Snap before, long limitMs) {
        long end = System.currentTimeMillis() + limitMs;
        while (System.currentTimeMillis() < end) {
            Snap s = snap();
            // 読めない時は待ち直す（発信の直後は、電話の様子と一覧の出来る間がずれて「0件なのに待ち受けでない」に読める事がある）
            if (s.ok) for (String[] c : s.calls) if (!before.has(c[0]) && !incoming(c[1])) return c[0];
            ShellEnv.sleep(200);
        }
        return "";
    }

    /** 着信の側の様子（鳴っている・応答の途中）。 */
    private static boolean incoming(String state) {
        return state.startsWith("RINGING") || state.startsWith("ANSWERED") || state.startsWith("SIMULATED_RINGING")
                || state.startsWith("AUDIO_PROCESSING");
    }

    /** Telecom の応答が覚えた着信 id でなくほかの通話に出てしまう形か（読めない・id が空なら false＝今まで通り）。TelecomDump.answerMisses の Snap 版。 */
    static boolean answerMisses(Snap s, String id) {
        return s.ok && TelecomDump.answerMisses(s.calls, s.fg, id);
    }

    /** 鳴っている通話の印（着信の頭で覚える）。鳴っているのが1つならそれ・2つ以上なら SIM の口の物が1つだけの時にそれ。分からなければ ""。 */
    static String ringing(Snap s) {
        String id = "", sim = "";
        int n = 0, nSim = 0;
        for (String[] c : s.calls) {
            if (c[1].startsWith("RINGING")) {
                n++;
                id = c[0];
                if (c.length > 2 && TelecomDump.SIM_PKG.equals(c[2])) {
                    nSim++;
                    sim = c[0];
                }
            }
        }
        if (n == 1) return id;
        return nSim == 1 ? sim : "";   // 2つ以上: SIM の口の物が1つだけならそれ（0.5.6・ほかのアプリの着信と重なった時）・ほかは分からない
    }

    /** 鳴っているのが SIM の口の通話だけか（読めなければ false）。 */
    static boolean simRingingAlone(Snap s) {
        return s.ok && TelecomDump.simRingingAlone(s.calls);
    }

    /**
     * 切ってよいか: id の通話が残っていて、ほかに通話が無いか、前に立っているのが id。id が空（覚えられなかった）＝読めた時は「通話が1つだけ」の時だけ。
     * 答え: "ok"＝切ってよい・"gone"＝もう無い・"other"＝ほかの通話が前に立っている・"unknown"＝dumpsys を読めない（今まで通り切る）。
     */
    static String mayEnd(String id) {
        Snap s = snap();
        if (!s.ok) return "unknown";
        if (id == null || id.isEmpty()) return s.calls.size() == 1 ? "ok" : s.calls.isEmpty() ? "gone" : "other";
        if (!s.has(id) || s.state(id).startsWith("DISCONNECT")) return "gone";
        if (s.calls.size() == 1 || id.equals(s.fg)) return "ok";
        return "other";
    }
}
