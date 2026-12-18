package io.github.kobaaiapps.tsumugi;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.IBinder;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import io.github.kobaaiapps.tsumugi.core.Json;
import io.github.kobaaiapps.tsumugi.core.VoipState;
import io.github.kobaaiapps.tsumugi.core.Where;
import io.github.kobaaiapps.tsumugi.recv.Ver;
import io.github.kobaaiapps.tsumugi.shell.BridgeService;

/**
 * 着信の知らせ（PHONE_STATE）を受けて、shell の係を起こす。ここでするのはそれだけ（通話中の仕事は全部 係）。
 * 繋ぐ PC が1台も無ければ何もしない。主の糸では待たない（goAsync で預かり、係の答えか時間切れで返す）。
 * PC の窓に出す名前: 連絡先の名前 → 無ければ「下4桁 1234」→ 番号が分からなければ「着信」。電話番号そのものは外へ出さない。
 */
public final class RingReceiver extends BroadcastReceiver {
    private static final long BIND_WAIT_MS = 4000;   // 2回試しても受け口の持ち時間（10 秒）に収まる長さ
    private static final String TAG = "BatonRing";

    @Override
    public void onReceive(final Context c, Intent i) {
        if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(i.getAction())) return;
        String state = i.getStringExtra(TelephonyManager.EXTRA_STATE);
        final String pcs = Store.pcsText(c);
        // 0.5.8: 回線の電話で話した通話もつむぎが録る（⚙・既定は入）の間は、鳴った・通話になった・終わったを係へ伝える（T_REC・名前と番号は録音の名前に）
        final boolean rec = RecMode.on(c);
        boolean log = c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        if (!TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            if (!rec || state == null) return;
            // 通話になった（回線の電話で出た・回線の電話からかけた）・終わった。番号つきと番号なしの2回届く＝どちらも渡す（係が番号つきを残す・2回目は何もしない）
            boolean off = TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state);
            java.util.Map<String, Object> m = Json.obj("on", true, "state", off ? "offhook" : "idle");
            if (off) {
                Boolean inCall = telecom(c, false), managed = telecom(c, true);
                if (Boolean.TRUE.equals(inCall) && Boolean.FALSE.equals(managed)) m.put("other", true);   // SIM でない通話アプリ（LINE 等）だけ
                String number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
                String digits = number == null ? "" : number.replaceAll("[^0-9+]", "");
                if (!digits.isEmpty() && !Boolean.TRUE.equals(m.get("other"))) {
                    String cname = contact(c, number);
                    m.put("num", number);
                    m.put("name", display(number, cname));
                    if (cname != null) m.put("cname", cname);
                }
            }
            attempt(c.getApplicationContext(), BridgeService.T_REC, Json.write(m), "", goAsync(), 1, null, "");
            return;
        }
        if (pcs.isEmpty() && !rec) return;
        // 通話履歴の許しがあると、同じ知らせが「番号つき」と「番号なし」の2回届く（順は決まっていない）＝番号つきだけを使う
        if (log && !i.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)) return;
        // 0.5.6（回線の電話・11/26）: LINE など Telecom に self-managed の口を持つアプリの着信でも RINGING が届く＝鳴っているのが SIM でない通話だけなら、
        // 電話の道では扱わない（係の Telecom の応答で LINE に出てしまい、相手の声が取れなかった。LINE は「LINE の着信も回す」の見張りの道だけ）。
        // isInCall → isInManagedCall → SIM の様子の順に読む（間に SIM の着信が載っても SIM と見る側へ倒れる）。見分けが付かない時は今まで通り SIM
        Boolean inCall = telecom(c, false), managed = telecom(c, true), sim = Ver.simRinging(c);
        boolean other = VoipState.otherAppRing(inCall, managed, sim);
        Log.i(TAG, "鳴った: inCall=" + inCall + " managed=" + managed + " sim=" + sim + (other ? "＝電話（SIM）でない通話アプリ＝電話の道では扱わない" : "＝電話の道へ"));
        // 0.5.9 ①: 回線の電話が外（許可した Wi-Fi に居ない）なら、「回線の電話が外の時も鳴らす」にした繋ぐ先だけへ（設計メモ（非公開） の 1）
        final Where.Kept kept = Away.filter(c, pcs);
        final String ring = kept.text;
        final String tail = kept.dropped > 0 ? " away=" + kept.dropped : "";
        if (kept.dropped > 0) Log.i(TAG, "回線の電話が外＝繋ぐ先 " + kept.dropped + " 台を鳴らさない");
        if (ring.isEmpty()) {
            // 繋ぐ先が無い（か外で全部抜いた）＝鳴らさない。回線の電話で出た時の録音の名前のために、鳴った事と名前・番号だけ係へ（SIM の着信だけ）
            if (other) return;
            if (kept.dropped > 0) Store.lastRing(c, "away");
            if (!rec) return;
            String number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
            attempt(c.getApplicationContext(), BridgeService.T_REC, recRing(c, number), "", goAsync(), 1, null, "");
            return;
        }
        java.util.Map<String, Object> m = Json.obj("phone", Store.phoneName(), "rec", Store.recVoiceCall(c) ? "vc" : "mix", "mute", Store.muteMic(c),
                "recfwd", Store.recFwd(c));   // 0.6.5: 受け手に繋がった通話を録るか（公開版の既定は切）
        m.put("dial", String.join(",", Store.dialAllowed(c)));
        m.put("book", String.join(",", Store.bookShow(c)));   // 0.5.13（段C）: me の book（連絡先を見せる受け手・既定は空）
        // 0.4b: 回線の宛先（受け手へ me で伝える＝許した受け手には「かける」を出させ、許していない受け手には消させる）
        if (android.os.Build.VERSION.SDK_INT >= 34) m.put("me", LineWait.myFp(c));
        if (other) {
            // 監査 重要1: そのアプリが鳴っている間に SIM が鳴っても、Telecom の様子は「鳴っている」のままで知らせがもう来ない
            // ＝係に「鳴っている間に SIM の着信が並んだら電話の道で鳴らす」を頼む（その SIM の番号はここでは分からない＝名前は「着信」・折り返せない）
            m.put("name", "着信");   // 印（線で受け手・PC へ送る名前）
            attempt(c.getApplicationContext(), BridgeService.T_RINGWAIT, Json.write(m), ring, goAsync(), 1, null, "");
            return;
        }
        final String number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        // 連絡先は1回だけ引く（画面に出す名前と録音の名前の両方に使う・査読 軽微9）
        String digits = number == null ? "" : number.replaceAll("[^0-9+]", "");
        String cname = digits.isEmpty() ? null : contact(c, number);
        m.put("name", display(number, cname));
        // 折り返し（0.4）: 着信の番号と、発信を許した受け手の指紋を係へ。番号が無い・非通知なら載せない（＝折り返せない）。
        // 番号はここから係へ渡すだけ（Store.lastRing・記録には書かない。係が覚えて、着信の終わりから 2 分で捨てる）
        if (!digits.isEmpty() && !Store.testNoNumber(c)) {
            m.put("num", number);
            // 録音の名前（11/25）: 連絡先の名前だけ（無ければ載せない＝係は名前の欄を空にする）。「番号なし」の試しでは送らない
            if (cname != null) m.put("cname", cname);
        }
        // 0.5.8: 鳴らすのが先（受け手を待たせない）・続けて回線の電話で出た時の録音の名前のために鳴った事を係へ
        attempt(c.getApplicationContext(), BridgeService.T_RING, Json.write(m), ring, goAsync(), 1, rec ? recRing(c, number) : null, tail);
    }

    /** 0.5.8: T_REC の「鳴った」（名前・番号は回線の電話で出た時の録音の名前に使う＝係は記録に書かない）。「番号なし」の試しでは番号を送らない。 */
    private static String recRing(Context c, String number) {
        java.util.Map<String, Object> r = Json.obj("on", true, "state", "ringing");
        String digits = number == null ? "" : number.replaceAll("[^0-9+]", "");
        if (!digits.isEmpty() && !Store.testNoNumber(c)) {
            String cname = contact(c, number);
            r.put("num", number);
            r.put("name", display(number, cname));
            if (cname != null) r.put("cname", cname);
        } else {
            r.put("name", display(number, null));
        }
        return Json.write(r);
    }

    /**
     * 係を結んで「鳴った」（T_RING）か「見送った後の見張り」（T_RINGWAIT）か 0.5.8 の電話の様子（T_REC）を渡す。係がちょうど自分で終わる所だった時
     * （呼んだら死んでいた）は、起こし直してもう1回だけ試す。then＝続けて渡す T_REC の中身（null＝無し・失敗しても前の結果は変えない）。
     * 画面の「前の着信」（Store.lastRing）に書くのは T_RING の結果だけ（見送りは LINE の見張りの結果を上書きしない＝logcat だけ）。
     * tail＝前の着信の字の後ろに足す物（0.5.9: 外で抜いた数 " away=N"・無ければ ""）。
     */
    private static void attempt(final Context c, final int code, final String conf, final String pcs, final PendingResult pr, final int n,
                                final String then, final String tail) {
        Shell.bind(c, BIND_WAIT_MS, new Shell.Got() {
            @Override
            public void on(final IBinder b, String why) {
                if (b == null) {
                    result(c, code, why + tail);
                    pr.finish();
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        boolean again = false;
                        try {
                            result(c, code, (code == BridgeService.T_REC ? Shell.call(b, code, conf) : Shell.call(b, code, conf, pcs)) + tail);
                        } catch (Exception e) {
                            Shell.forget();
                            if (n < 2) again = true;
                            else result(c, code, Shell.NO_BIND + tail);
                        }
                        if (again) {
                            // Shizuku が係の死に気づくのを少し待ってから起こし直す
                            try {
                                Thread.sleep(500);
                            } catch (InterruptedException ignored) {
                            }
                            attempt(c, code, conf, pcs, pr, n + 1, then, tail);
                        } else {
                            if (then != null) {
                                try {
                                    Shell.call(b, BridgeService.T_REC, then);
                                } catch (Exception e) {
                                    Shell.forget();
                                }
                            }
                            pr.finish();
                        }
                    }
                }, "ring").start();
            }
        });
    }

    private static void result(Context c, int code, String r) {
        if (code == BridgeService.T_RING) Store.lastRing(c, r);
        else Log.i(TAG, (code == BridgeService.T_REC ? "電話の様子（録音）: " : "見送った後の見張り: ") + r);
    }

    /** Telecom の通話の有る無し（managed＝true で isInManagedCall・false で isInCall）。読めなければ null。 */
    private static Boolean telecom(Context c, boolean managed) {
        try {
            TelecomManager tm = (TelecomManager) c.getSystemService(Context.TELECOM_SERVICE);
            if (tm == null) return null;
            return managed ? tm.isInManagedCall() : tm.isInCall();
        } catch (RuntimeException e) {   // 許しが無い（SecurityException）など
            return null;
        }
    }

    /** PC の窓に出す名前（線で送る印＝訳さない・受け手と PC が画面に出す時に今の言語へ）。 */
    static String display(String number, String name) {
        if (number == null) return "着信";   // 印
        String digits = number.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return "非通知";   // 印
        if (name != null) return name;
        return "下4桁 " + (digits.length() > 4 ? digits.substring(digits.length() - 4) : digits);   // 印
    }

    private static String contact(Context c, String number) {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor cur = c.getContentResolver().query(u, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String n = cur.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim().length() > 40 ? n.trim().substring(0, 40) : n.trim();
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }
}
