package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.kobaaiapps.tsumugi.core.Txt;
import io.github.kobaaiapps.tsumugi.recv.Ver;

/**
 * アプリの言語（2026-11-28・設計メモ（非公開） の 4）: 自動（電話の言語）／日本語／English。
 * 13 以上は Android のアプリごとの言語（Ver.setAppLang・Android が覚えて画面を作り直す）。12 以下はアプリの中で覚え、
 * Activity は attachBaseContext で wrap()、Activity の外（知らせ・サービス）は res() で、選んだ言語の Resources を引く。
 * 核（core/Txt）には bind() で「今の言語の Resources」を渡す（BatonApp の起動・言語を選んだ時・onConfigurationChanged）。
 * 字の置き場: res/values/strings.xml（英語＝何も付かない置き場・日本語でも英語でもない電話も英語）と res/values-ja/strings.xml（日本語）。
 */
public final class Lang {
    private Lang() { }

    public static final String AUTO = "", JA = "ja", EN = "en";
    static final String KEY = "lang";

    /** 12 以下で選んだ言語の Resources の控え（言語ごと）。 */
    private static final Map<String, Resources> made = new ConcurrentHashMap<>();

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("callbridge", Context.MODE_PRIVATE);
    }

    /** 今選んでいる言語（AUTO・JA・EN）。13 以上は Android が覚えている物（電話の設定から替えても食い違わない）。 */
    public static String chosen(Context c) {
        String v = Ver.appLocales() ? Ver.appLang(c) : prefs(c).getString(KEY, AUTO);
        return JA.equals(v) || EN.equals(v) ? v : AUTO;
    }

    /** 言語を選ぶ。13 以上は Android へ（画面は Android が作り直す）・12 以下は覚えて Txt を付け直す（画面の作り直しは呼ぶ側）。 */
    public static void choose(Context c, String tag) {
        Context app = c.getApplicationContext();
        prefs(app).edit().putString(KEY, tag).apply();
        if (Ver.appLocales()) Ver.setAppLang(app, tag);
        bind(app);
        changed(app);
    }

    /** 12 以下で選んだ言語（自動なら null＝そのまま）。 */
    private static String override(Context c) {
        if (Ver.appLocales()) return null;
        String v = prefs(c).getString(KEY, AUTO);
        return JA.equals(v) || EN.equals(v) ? v : null;
    }

    /** Activity の attachBaseContext で: 12 以下で言語を選んでいれば、その言語の Context に包む。 */
    public static Context wrap(Context base) {
        String t = override(base);
        if (t == null) return base;
        Configuration conf = new Configuration(base.getResources().getConfiguration());
        conf.setLocale(Locale.forLanguageTag(t));
        return base.createConfigurationContext(conf);
    }

    /** Activity の外で字を引く Resources（12 以下で選んだ言語・ほかは Application の Resources＝13 以上は Android が言語を合わせる）。 */
    public static Resources res(Context c) {
        Context app = c.getApplicationContext();
        String t = override(app);
        if (t == null) return app.getResources();
        Resources r = made.get(t);
        if (r == null) {
            r = wrap(app).getResources();
            made.put(t, r);
        }
        return r;
    }

    /** 核の字の元を付け直す（明暗や画面の大きさが替わった時も、選んだ言語の Resources を作り直す）。 */
    static void bind(final Context app) {
        made.clear();
        Txt.use(new Txt.Source() {
            private final Map<String, Integer> ids = new ConcurrentHashMap<>();

            public String get(String key) {
                Integer id = ids.get(key);
                if (id == null) {
                    id = app.getResources().getIdentifier(key, "string", app.getPackageName());
                    ids.put(key, id);
                }
                return id == 0 ? null : res(app).getString(id);
            }
        });
    }

    /** 言語が替わった: 知らせの種類の名前と、出ている知らせを今の言語で出し直す。 */
    static void changed(Context app) {
        try {
            io.github.kobaaiapps.tsumugi.recv.Notes.langChanged(app);
            LineWait.langChanged(app);
        } catch (RuntimeException ignored) {
            // 知らせの出し直しで落とさない（次に出す時に今の言語になる）
        }
    }
}
