package io.github.kobaaiapps.tsumugi.shell;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.File;

import io.github.kobaaiapps.tsumugi.core.CamOps;
import io.github.kobaaiapps.tsumugi.core.Keep;

/**
 * 0.5.8 カメラの守り（設計メモ（非公開） 15 の ①・2026-11-26「カメラの守りは足す」）。受け手で LINE を取り次いでいる間だけ、
 * LINE のカメラの許しを app ops で ignore にする（つむぎが［応答］を押す直前から、取り次ぎの後始末まで）。
 * 0.5.7 の文での見分け（音声通話と分かる着信だけ取り次ぐ・途中でビデオになったら、0.5.16 からは切らずに取り次ぎを止めて回線の電話へ戻す＝設計メモ（非公開））は残し、こちらは二重の守り。
 *
 * 0.5.17（設計メモ（非公開）・使う人の決め 11/28「通話の終わりまで残す」）: ビデオと分かって回線の電話へ戻した時は、取り次ぎの終わりで守りを外さない
 * （0.5.16 は外した＝回線の電話のカメラの映像が相手に映った・実機 11/28 の Telegram）。そのアプリの通話が終わるまで残し（VoipCall.afterWatch が core/CamKeep で
 * 「知らせと音の形の両方が消えた」のを見る）、終わったら戻す（VoipCall.restoreKept）。残している間（on）は見回り（RecAll）の recover も戻さない・
 * 新しい着信は取り次がない（BridgeService.voip）。ただし**かかったまま残さないが先**: 通話中の入れ替えは Shell.hold が見送る（LINE・WhatsApp は通話中の知らせ・Telegram は mode 3）
 * ＝守りは通話の終わりまで残る。見送れない時（見張りが繋がっておらず入れてから 5 分を過ぎた・知らせも音の形も無い）・思わぬ失敗・固まった時だけ、
 * 前の係の後始末が通話の途中でも戻す。係の終わり（SIGTERM）は前の係の後始末か、走らなかった時（エミュレーターでは走らなかった）は次に起きた係（起きた時・見回り）が通話の途中で戻す。
 * kill -9 の後は次に係が起きた時（起きた時・見回り）に戻る。
 * 回線の電話で着信が鳴っているだけの間（［応答］を送ったが替わらないまま鳴っていて、ビデオと分かって止めた時）は見送らない＝入れ替わると前の係の後始末が守りを戻す（まれ）。
 *
 * 選んだ道と訳（core/CamOps）: cmd appops set --uid <LINE> CAMERA ignore（uid の段・パッケージの段は Android 16 の CAMERA に効かない）。
 * pm revoke は Android がアプリを止める＝話している LINE が落ちる。
 * 戻し忘れると LINE のビデオ通話でカメラが使えなくなる＝
 *   - かける前に元の値を shell だけの置き場（/data/local/tmp/callbridge-state/camguard）に書く（書けなければかけない）
 *   - 取り次ぎの終わり（VoipCall.audioStop）・係が終わる時・思わぬ失敗・固まった時に戻す
 *   - kill・電話の再起動で戻し損ねた時（app ops の値は再起動しても残る）は、次に係が起きた時と、起きている間の見回り（RecAll）が控えを見て戻す
 * 元から許していない・止めてある端末では何もしない。記録には値（allow・ignore 等）だけ書く。
 */
final class CamGuard {
    private CamGuard() { }

    static final File NOTE = new File(BridgeService.STATE, "camguard");
    private static final Object LOCK = new Object();
    private static volatile boolean on;
    private static volatile Context ctx;

    static void init(Context c) {
        ctx = c;
    }

    /** 今かけているか（この係がかけて、まだ戻していない）。 */
    static boolean on() {
        return on;
    }

    private static CamOps.Read read(String pkg) {
        // 待ちは 5 秒（受け手が［出る］を押してから LINE の［応答］までの間に入る＝長く待たせない・監査1巡目）
        ShellEnv.Out o = ShellEnv.run(5, "cmd", "appops", "get", pkg, "CAMERA");
        return o.code < 0 ? null : CamOps.parse(o.text);
    }

    private static boolean granted(String pkg) {
        try {
            Context c = ctx;
            return c != null && c.getPackageManager().checkPermission("android.permission.CAMERA", pkg) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 守りをかける。答え（記録用・名前は入らない）: on（…）・none:<訳>（何もしない）・ng:<訳>（かけられない＝文の見分けだけで続ける）。 */
    static String take(String pkg) {
        synchronized (LOCK) {
            CamOps.Read now = read(pkg);
            if (now == null) return "ng:今の値を読めない";
            if (now.guarded() && CamOps.readNote(Keep.read(NOTE)) != null) {
                on = true;   // 前の回の戻し残し（控えに元の値がある）＝そのままかけた扱い（戻す時は控えの値へ）
                return "on（戻し残しのまま " + now + "）";
            }
            boolean granted = granted(pkg);
            if (!CamOps.shouldGuard(granted, now)) {
                return "none:" + (granted ? "元からカメラを止めてある" : "LINE にカメラの許しが無い") + "（" + now + "）";
            }
            String back = CamOps.restoreMode(now);
            try {
                Keep.dir(BridgeService.STATE);
                Keep.write(NOTE, pkg + " " + back);   // 先に控え（かけた後に落ちても、起きた時に戻せる）
            } catch (Exception e) {
                return "ng:控えを書けない（かけない）";
            }
            ShellEnv.run(5, "cmd", "appops", "set", "--uid", pkg, "CAMERA", "ignore");
            CamOps.Read after = read(pkg);
            if (after != null && after.guarded()) {
                on = true;
                return "on（" + now + " → ignore）";
            }
            String r = restoreLocked("かからなかった");
            return "ng:かからない（" + (after == null ? "読めない" : after.toString()) + "・戻し " + r + "）";
        }
    }

    /**
     * 戻す（控えが無ければ何もしない）。答え: none・ok（…）・ng:<訳>（控えは残す＝次の見回り・次に起きた時にもう一度）。
     * 呼ぶのは取り次ぎの終わり・係の終わり＝戻せなくても「かけている（on）」は降ろす（監査1巡目 重要2: on のままだと見回りの recover が
     * いつまでも戻しにいかず、LINE のカメラが止まったまま残った）。
     */
    static String restore(String why) {
        synchronized (LOCK) {
            on = false;
            return restoreLocked(why);
        }
    }

    private static String restoreLocked(String why) {
        String line = Keep.read(NOTE);
        if (line.isEmpty() && !NOTE.exists()) {
            on = false;
            return "none";
        }
        String[] f = CamOps.readNote(line);
        if (f == null) {
            // 形の違う控え（書いた直後に電源が落ちた等）＝元の値が分からない。守りは使える値の時しかかけない＝今が ignore なら default へ戻す
            // （uid の段を消す＝許しの状態どおりに戻る＝安全な側・監査1巡目）
            if (!line.isEmpty() || NOTE.length() == 0) {
                // 段4-0: どのアプリにかけたか分からない＝守りをかけうるアプリ（表の取り次いでよい行＝今は LINE だけ）を全部見る
                for (io.github.kobaaiapps.tsumugi.core.VoipApps.App a : VoipNotes.apps()) {
                    if (!a.ready()) continue;
                    String pkg = a.pkg;
                    CamOps.Read now = read(pkg);
                    if (now == null) return "ng:今の値を読めない（控えの形が違う・" + why + "）";
                    if (now.guarded()) {
                        ShellEnv.run(5, "cmd", "appops", "set", "--uid", pkg, "CAMERA", "default");
                        CamOps.Read after = read(pkg);
                        if (after == null || after.guarded()) return "ng:控えの形が違い、default へも戻らない（残す・" + why + "）";   // 確かめてから消す（監査2巡目）
                    }
                }
                NOTE.delete();
                on = false;
                return "ok（控えの形が違う＝default に戻した・" + why + "）";
            }
            return "ng:控えを読めない（残す・" + why + "）";   // 読み損ね＝消さずに次にもう一度
        }
        CamOps.Read now = read(f[0]);
        if (now == null) return "ng:今の値を読めない（" + why + "）";
        if (!now.guarded()) {
            // もう ignore でない（人が設定で替えた・前の回が戻した）＝人の値を上書きしない
            NOTE.delete();
            on = false;
            return "ok（もう戻っていた " + now + "・" + why + "）";
        }
        ShellEnv.run(5, "cmd", "appops", "set", "--uid", f[0], "CAMERA", f[1]);
        CamOps.Read after = read(f[0]);
        if (CamOps.restored(f[1], after)) {
            NOTE.delete();
            on = false;
            return "ok（" + f[1] + " に戻した・" + why + "）";
        }
        return "ng:戻らない（" + (after == null ? "読めない" : after.toString()) + "・" + why + "）";
    }

    /** 戻し残し（控えがあるのに、この係はかけていない）を直す。起きた時と見回り（RecAll）から。答え: none か restore の答え。 */
    static String recover(String why) {
        synchronized (LOCK) {
            if (on || !NOTE.exists()) return "none";
            return restoreLocked(why);
        }
    }

    /** 点検の1行（off＝かけていない・on＝かけている・left＝戻し残しの控えがある）と LINE の今の値。 */
    static String diag(String pkg) {
        CamOps.Read now = read(pkg);
        return (on ? "on" : NOTE.exists() ? "left" : "off") + " " + (now == null ? "?" : now.toString());
    }
}
