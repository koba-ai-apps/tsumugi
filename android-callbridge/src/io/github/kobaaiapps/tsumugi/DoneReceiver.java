package io.github.kobaaiapps.tsumugi;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import io.github.kobaaiapps.tsumugi.core.Json;

/**
 * shell の係から「通話が済んだ」（1行の JSON）を受けて、最近の通話に載せる。
 * manifest で DUMP の許しを求めている＝送れるのは shell（係）だけ。読めない物は捨てる。
 */
public final class DoneReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!io.github.kobaaiapps.tsumugi.core.FromShell.ok(i.getFlags())) return;   // DUMP を持つ別のアプリからは受けない（監査 2026-11-23 #5）
        String j = i.getStringExtra("json");
        boolean ok = false;
        try {
            java.util.Map<String, Object> m = j != null && j.length() <= 1000 ? Json.read(j) : null;
            if (m != null && "via".equals(Json.str(m, "upd"))) {
                // 0.5.9 ②: 受け手が言った繋ぎ方・直の住所（係が着信・伝えるの線で見た）＝覚えた札を合わせる（札・名前は来ない）
                ok = Store.applyPeer(c, Json.str(m, "fp"), Json.str(m, "via"), Json.str(m, "h"), Json.num(m, "q", 0));
                if (ok) MainActivity.pokePcs();
            } else if (m != null && Json.num(m, "at", 0) > 0) {
                Store.addCall(c, j);
                ok = true;
                // 0.5.8: 回線の電話で話した通話の録音の出来を ⚙ の「前の着信」にも（ファイルが無い・0 秒・無音・片側が無音・録音アプリに任せた）
                if ("f7".equals(Json.str(m, "why"))) Store.lastRing(c, "ln: " + Json.str(m, "v"));
                if (Boolean.TRUE.equals(m.get("out"))) {
                    // 受け手からの折り返しが終わった＝見張りを止め、「○○ から △△ へ発信」を知らせに残す
                    DialWatch.stop(c.getApplicationContext());
                    DialWatch.doneNote(c.getApplicationContext(), Json.str(m, "pc"), Json.str(m, "name"),
                            io.github.kobaaiapps.tsumugi.core.Words.outRight(Json.str(m, "why")));
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        setResultCode(ok ? Activity.RESULT_OK : 0);
        MainActivity.poke();
    }
}
