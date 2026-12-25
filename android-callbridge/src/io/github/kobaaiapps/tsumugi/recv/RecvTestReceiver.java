package io.github.kobaaiapps.tsumugi.recv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 試し（adb・shell からだけ＝manifest で DUMP の許し・QrTextReceiver と同じ守り）。画面がまだ無い段のエミュレーターの通しに使う。
 *   am broadcast -n io.github.kobaaiapps.tsumugi/.recv.RecvTestReceiver --es do on|off|pair|state|hosts|log [--es v <中継の住所>] [--ei n 4000]
 *   音の試し（通話中だけ・WAV は 16kHz・16bit・モノラル）: --es do sendwav --es v <WAV の道>＝受け手がマイクの代わりに送る／
 *   --es do f7wav --es v <WAV の道>＝回線の電話の係が相手へ送る声に混ぜる（probe/calltest-wav.sh）。
 * 答えは am broadcast の data に出る。pair は QR の字（合言葉入り）を data だけで返す（記録・置き場・logcat には残さない）。
 * 裏から待ち受けを起こすので、Android 12 以上は電池の最適化から外しておく（dumpsys deviceidle whitelist +io.github.kobaaiapps.tsumugi）。
 */
public final class RecvTestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!io.github.kobaaiapps.tsumugi.core.FromShell.ok(i.getFlags())) return;   // DUMP を持つ別のアプリからは受けない（監査 2026-11-23 #5）
        if (!io.github.kobaaiapps.tsumugi.TestBuild.ON && !io.github.kobaaiapps.tsumugi.core.Defaults.TEST_RECEIVERS) return;   // 試験用に組んだ版だけ（private/defaults.properties の test.receivers＝on の組み方は、そうでない版でも通す）
        Context app = c.getApplicationContext();
        String d = i.getStringExtra("do");
        String out;
        if ("on".equals(d) || "off".equals(d)) {
            Recv.setEnabled(app, "on".equals(d));
            out = "enabled=" + Recv.enabled(app);
        } else if ("pair".equals(d)) {
            // 合言葉入りの字は答えの data だけで返す（記録・置き場・logcat には残さない）。0.5.9: --es v direct＝直の QR（KCB3）
            out = Recv.openPair(app, "direct".equals(i.getStringExtra("v")));
            if (out == null) out = "";
        } else if ("state".equals(d)) {
            long seen = Recv.lastSeen(app);
            StringBuilder via = new StringBuilder();
            for (io.github.kobaaiapps.tsumugi.core.Line l : Recv.lines(app)) via.append(l.direct ? (l.unsure ? "d?" : "d") : "r");
            out = "state=" + Recv.state(app) + " seen=" + (seen > 0 ? (System.currentTimeMillis() - seen) / 1000 + "s" : "-")
                    + " lines=" + Recv.lines(app).size() + " name=" + Recv.name(app) + " hosts=" + String.join(",", Recv.relayHosts(app))
                    + " via=" + via + " door=" + Recv.directShown().replace('・', ',');   // 印（試験の答えの区切り）
        } else if ("linevia".equals(d)) {
            // 0.5.9: 受け手の側で回線の繋ぎ方を替える（画面の回線の行と同じ・v＝d か r・一番新しく組んだ回線）
            boolean on = "d".equals(i.getStringExtra("v"));
            java.util.List<io.github.kobaaiapps.tsumugi.core.Line> ls = Recv.lines(app);
            boolean okOne = !ls.isEmpty() && Recv.setDirect(app, ls.get(ls.size() - 1).dev, on);
            out = "linevia=" + (on ? "d" : "r") + (okOne ? "" : " bad:net");
        } else if ("prune".equals(d)) {
            // 0.5.9: 一番新しく組んだ回線だけ残し、ほかを外す（画面の「外す」と同じ・エミュレーターの通しで古い回線を残さない）
            java.util.List<io.github.kobaaiapps.tsumugi.core.Line> ls = Recv.lines(app);
            for (int k = 0; k + 1 < ls.size(); k++) Recv.remove(app, ls.get(k).dev);
            out = "lines=" + Recv.lines(app).size();
        } else if ("place".equals(d) || "directtest".equals(d)) {
            // 0.5.9 試験の口（試験用に組んだ版だけ）: place＝回線の居場所を in・out とみなす（auto で見分けに戻す）／
            // directtest＝直の口をエミュレーターの網でも開け、QR と ok に載せる住所を v にする（off で本番の決まりに戻す・am は空の字を渡せない）
            if (!io.github.kobaaiapps.tsumugi.TestBuild.ON) {
                out = "bad:not-test-build";
            } else {
                String v = i.getStringExtra("v");
                if ("place".equals(d)) {
                    String p = "in".equals(v) || "out".equals(v) ? v : "";
                    io.github.kobaaiapps.tsumugi.Away.setPlaceFromTest(app, p);
                    out = "place=" + (p.isEmpty() ? "auto" : p);
                } else if (v != null && !v.isEmpty() && !v.equals("off") && !io.github.kobaaiapps.tsumugi.core.Pc.hostsOk(v)) {
                    // 「,」で区切って住所を並べられる（3つの網だけ・6 個まで）。100.64/10 の住所を入れると、その口が開いているとみなす（エミュレーターに Tailscale が無い）
                    out = "bad:host";
                } else {
                    if ("off".equals(v)) v = "";   // adb の am は空の字を渡せない＝off で外す
                    RecvStore.testDirect(app, v);
                    RecvService.rewire("試験の口");   // 記録
                    out = "directtest=" + (v == null || v.isEmpty() ? "off" : v);
                }
            }
        } else if ("away".equals(d)) {
            // 0.5.9: 回線の「回線の電話が外の時も鳴らす」を繋ぐ先ぜんぶ入・切（画面の ⚙ と同じ）
            out = "away=" + io.github.kobaaiapps.tsumugi.Away.setAllFromTest(app, "on".equals(i.getStringExtra("v")));
        } else if ("hosts".equals(d)) {
            String v = i.getStringExtra("v");
            try {
                Recv.setRelayHosts(app, v == null ? new String[0] : v.split(","));
                out = "hosts=" + String.join(",", Recv.relayHosts(app));
            } catch (IllegalArgumentException e) {
                out = "bad:" + e.getMessage();
            }
        } else if ("nonum".equals(d)) {
            // 回線の役の試し（0.4）: 着信の番号を係へ渡さない＝非通知と同じ（エミュレーターの gsm call は番号なしを作れないため）
            boolean on = "on".equals(i.getStringExtra("v"));
            app.getSharedPreferences("callbridge", Context.MODE_PRIVATE).edit().putBoolean("test_nonum", on).apply();
            out = "test_nonum=" + on;
        } else if ("hist".equals(d)) {
            // 履歴の見え方の試し: v＝k（me・other・phone・missed・rejected・out）・名前は「試し」
            String k = i.getStringExtra("v");
            RecvStore.addHistory(app, io.github.kobaaiapps.tsumugi.core.History.entry(System.currentTimeMillis(), "試し", "回線の電話", k == null ? "missed" : k, 75));   // 記録（試験の字）
            Recv.changed();
            out = "hist=" + Recv.history(app).size();
        } else if ("sendwav".equals(d)) {
            // 受け手の試し: この通話の間だけ、マイクの代わりに v の WAV（16kHz・16bit・モノラル）を送る。終わった後は無音・通話が終われば元に戻る
            try {
                io.github.kobaaiapps.tsumugi.core.WavFeed f = io.github.kobaaiapps.tsumugi.core.WavFeed.read(new File(String.valueOf(i.getStringExtra("v"))));   // 大きすぎる物は読まない
                out = TalkService.testWav(f) ? String.format(java.util.Locale.US, "sendwav=ok %.1f", f.seconds()) : "sendwav=nocall";
                if (out.startsWith("sendwav=ok")) RecvLog.add(app, "試し: マイクの代わりに WAV を送る（" + out.substring(11) + " 秒）");
            } catch (IOException | IllegalArgumentException e) {
                out = "bad:" + e.getMessage();
            }
        } else if ("f7wav".equals(d)) {
            // 回線の電話の試し: 係に「今の通話の相手へ v の WAV を混ぜて送る」を頼む（係は shell＝/sdcard を読める）
            final PendingResult pr = goAsync();
            io.github.kobaaiapps.tsumugi.Shell.testWav(app, String.valueOf(i.getStringExtra("v")), new io.github.kobaaiapps.tsumugi.Shell.Said() {
                @Override
                public void on(String s) {
                    pr.setResultCode(Activity.RESULT_OK);
                    pr.setResultData("f7wav=" + s);
                    pr.finish();
                }
            });
            return;
        } else if ("voip".equals(d)) {
            // LINE の取り次ぎの入り切り（画面の「LINE の着信も回す」と同じ・設計メモ（非公開））。0.5.14: --es app <印>（whatsapp・telegram 等＝⚙ の
            // 「WhatsApp の着信も回す（試し）」等と同じ・無ければ line）
            String a = i.getStringExtra("app");
            final String id = a == null || a.isEmpty() ? io.github.kobaaiapps.tsumugi.core.VoipApps.LINE.id : a;
            if (io.github.kobaaiapps.tsumugi.core.VoipApps.byId(id) == null) {
                out = "bad:app";
            } else {
                final PendingResult pr = goAsync();
                final boolean on = "on".equals(i.getStringExtra("v"));
                io.github.kobaaiapps.tsumugi.LineSpy.applyFromTest(app, id, on, new io.github.kobaaiapps.tsumugi.Shell.Said() {
                    @Override
                    public void on(String s) {
                        pr.setResultCode(Activity.RESULT_OK);
                        pr.setResultData("voip=" + on + (id.equals(io.github.kobaaiapps.tsumugi.core.VoipApps.LINE.id) ? "" : " app=" + id) + " spy=" + s);
                        pr.finish();
                    }
                });
                return;
            }
        } else if ("recall".equals(d)) {
            // 0.5.8: 「回線の電話で話した通話もつむぎが録る」の入り切り（画面の ⚙ と同じ）。答えは係の RecAll の様子
            final PendingResult pr = goAsync();
            final boolean on = "on".equals(i.getStringExtra("v"));
            io.github.kobaaiapps.tsumugi.RecMode.setFromTest(app, on, new io.github.kobaaiapps.tsumugi.Shell.Said() {
                @Override
                public void on(String s) {
                    pr.setResultCode(Activity.RESULT_OK);
                    pr.setResultData("recall=" + on + " " + s);
                    pr.finish();
                }
            });
            return;
        } else if ("voiptarget".equals(d)) {
            // 試しのエミュレーターだけ: LINE の代わりに見るアプリ（偽の通話アプリ）。空で LINE に戻す。係の側も同じ名前の札が要る（test/emu/voip.sh）
            // 0.5.14: v に「印:パッケージ名」を「,」で並べると、その行の代わりに見る（例 telegram:io.github.kobaaiapps.fakecall・test/emu/apps.sh）
            String v = i.getStringExtra("v");
            // 段4-0: 表の本物のパッケージ（WhatsApp 等）は札にできない（LINE の見分けで取り次がない）
            if (v != null && !v.isEmpty() && !io.github.kobaaiapps.tsumugi.core.VoipApps.overrideOk(v)) {
                out = "bad:target";
            } else {
                io.github.kobaaiapps.tsumugi.LineSpy.targetFromTest(app, v);
                out = "voiptarget=" + (v == null || v.isEmpty() ? "LINE" : v);
            }
        } else if ("ownstart".equals(d)) {
            // 1.1.4 試し: v＝on/off（自分で起こす印）・usfail/usok（UserService が起きない端末のふり＝試験用に組んだ版だけ効く）・空＝今の印
            out = io.github.kobaaiapps.tsumugi.Shell.testOwn(app, i.getStringExtra("v"));
        } else if ("log".equals(d)) {
            out = tail(app, i.getIntExtra("n", 4000));
        } else if ("uifake".equals(d)) {
            // 2026-11-28 画面の試験（試験用に組んだ版だけ）: 仮の中身＝受けるを入・組んだ回線 2 つ（1 つはかけられる）・履歴 10 件（長い名前・英語の名前・印の名前）
            if (!io.github.kobaaiapps.tsumugi.TestBuild.ON) {
                out = "bad:not-test-build";
            } else {
                out = uiFake(app);
            }
        } else if ("ui".equals(d) || "uicheck".equals(d) || "open".equals(d) || "scroll".equals(d) || "band".equals(d) || "fakepc".equals(d)
                || "status".equals(d)) {
            out = io.github.kobaaiapps.tsumugi.MainActivity.testHook(app, d, i.getStringExtra("v"));
        } else if ("ringcheck".equals(d) || "ringstatus".equals(d)) {
            // 2026-12-18: 着信の画面（鳴っている最中・通話中・折り返し待ち・終わりの文）の形の見張りと状態の帯（試験用に組んだ版だけ）
            out = RingActivity.testHook(d);
        } else {
            out = "do=on|off|pair|state|hosts|log|nonum|hist|sendwav|f7wav|voip|voiptarget|recall|linevia|prune|away|place|directtest"
                    + "|uifake|ui|uicheck|open|scroll|band|fakepc|status|ringcheck|ringstatus";
        }
        setResultCode(Activity.RESULT_OK);
        setResultData(out);
    }

    /** 画面の試験の仮の中身（設計メモ（非公開） の 6）。名前は試験の字（日本語のまま）。 */
    private static String uiFake(Context app) {
        if (!Recv.enabled(app)) Recv.setEnabled(app, true);
        if (Recv.lines(app).isEmpty()) {
            String sha = "0000000000000000000000000000000000000000000000000000000000000000";
            RecvStore.addLine(app, new io.github.kobaaiapps.tsumugi.core.Line("0123456789abcdef", sha, "Pixel 8 Pro", true,
                    "f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0", true));
            RecvStore.addLine(app, new io.github.kobaaiapps.tsumugi.core.Line("fedcba9876543210", sha, "事務所の電話", false));   // 記録（試験の仮の中身）
        }
        long now = System.currentTimeMillis();
        String[][] h = {{"山田 太郎", "other"}, {"Christopher Montgomery-Wellington III", "missed"}, {"着信", "me"},   // 記録（試験の仮の中身）
                {"下4桁 1234", "phone"}, {"LINE・田中 花子", "rejected"}, {"株式会社とても長い名前の取引先 営業部 第二課", "me"}, {"Alice", "out"},   // 記録（試験の仮の中身）
                {"050 の相手", "missed"}, {"相手", "other"}, {"Bob", "me"}};   // 記録（試験の仮の中身）
        for (int k = h.length - 1; k >= 0; k--) {
            RecvStore.addHistory(app, io.github.kobaaiapps.tsumugi.core.History.entry(now - k * 3_600_000L, h[k][0], "Pixel 8 Pro", h[k][1], 17 + k * 30));
        }
        Recv.changed();
        return "uifake lines=" + Recv.lines(app).size() + " hist=" + Recv.history(app).size();
    }

    /** 記録の終わりの n バイトほど（Android 11 は shell から Android/data を読めないので、ここから出す）。 */
    private static String tail(Context c, int n) {
        File dir = c.getExternalFilesDir(null);
        if (dir == null) return "";
        File f = new File(dir, "recv-log.txt");
        try {
            byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
            int from = Math.max(0, b.length - Math.max(200, Math.min(n, 60000)));
            while (from > 0 && from < b.length && b[from - 1] != '\n') from++;
            return "\n" + new String(b, from, b.length - from, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
