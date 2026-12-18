package io.github.kobaaiapps.tsumugi;

import android.app.Application;
import android.content.res.Configuration;

/**
 * アプリのプロセスの起動（2026-11-28・設計メモ（非公開） の 4）: 核の字（core/Txt）に今の言語の Resources を渡す。
 * Activity・サービス・受け取り口のどれより先に呼ばれる（同じプロセス・android:process は使っていない）。
 * Shizuku の係（shell/）は別のプロセスで、ここは呼ばれない＝核の字は日本語の表（TxtJa）から引く。
 */
public final class BatonApp extends Application {
    private String lastLang = "";

    @Override
    public void onCreate() {
        super.onCreate();
        Lang.bind(this);
        lastLang = langNow();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Lang.bind(this);   // 13 以上は Android がアプリの言語を替えた時もここを通る
        String now = langNow();
        if (!now.equals(lastLang)) {
            lastLang = now;
            Lang.changed(this);
        }
    }

    private String langNow() {
        return getResources().getConfiguration().getLocales().get(0).getLanguage();
    }
}
