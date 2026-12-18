package io.github.kobaaiapps.tsumugi.recv;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 受け手の役の記録: /sdcard/Android/data/io.github.kobaaiapps.tsumugi/files/recv-log.txt（アプリの外部の置き場・権限は要らない・
 * 512KB で recv-log.1.txt へ回す）。時刻（ミリ秒まで）と出来事だけ。名前・札・合言葉・fp の全体・tun は書かない（呼ぶ側も渡さない）。
 * knock と ring の時刻で「鳴るまでの秒」を後で測る。
 */
final class RecvLog {
    private RecvLog() { }

    static final String TAG = "BatonRecv";
    private static final long MAX = 512 * 1024;

    static synchronized void add(Context c, String s) {
        Log.i(TAG, s);
        File dir = c.getApplicationContext().getExternalFilesDir(null);
        if (dir == null) return;
        File f = new File(dir, "recv-log.txt");
        if (f.length() > MAX) {
            File old = new File(dir, "recv-log.1.txt");
            if (old.exists() && !old.delete()) return;
            if (!f.renameTo(old)) return;
        }
        String t = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT).format(new Date());
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            w.write(t + " " + s + "\n");
        } catch (IOException ignored) {
            // 書けなくても動きは止めない
        }
    }
}
