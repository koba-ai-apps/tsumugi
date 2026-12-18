package io.github.kobaaiapps.tsumugi.core;

import java.util.Locale;

/**
 * 画面の字を鍵で引く（2026-11-28・設計メモ（非公開） の 4）。字の正本は res/values-ja/strings.xml（日本語）と res/values/strings.xml（英語）。
 * アプリのプロセスでは BatonApp が「今の言語の Resources」を use() で渡す。渡されていない所（Shizuku の係・試験・初期化の前）と、
 * Resources に無い鍵は、組む時に tools/TxtGen.java が書き出す日本語の表（TxtJa）から引く＝どこで呼んでも落ちない・空にならない。
 * 記録（log.txt・logcat）に書く字は ja()・jaf() で日本語の表から引く（記録は日本語のまま）。
 */
public final class Txt {
    private Txt() { }

    /** 字の元（鍵 → 字・無ければ null）。アプリでは Resources。 */
    public interface Source {
        String get(String key);
    }

    private static volatile Source src;

    public static void use(Source s) {
        src = s;
    }

    /** 今の言語の字。 */
    public static String t(String key) {
        Source s = src;
        String v = null;
        if (s != null) {
            try {
                v = s.get(key);
            } catch (RuntimeException ignored) {
                // Resources が読めない時も日本語の表へ（画面の字で落とさない）
            }
        }
        return v != null ? v : ja(key);
    }

    /** 日本語の表の字（記録・係のプロセス）。無い鍵は鍵そのもの。 */
    public static String ja(String key) {
        String v = TxtJa.get(key);
        return v != null ? v : key;
    }

    /** 今の言語の字に差し込む（%1$s の形・数字は ASCII）。 */
    public static String f(String key, Object... args) {
        return fmt(t(key), args);
    }

    /** 日本語の表の字に差し込む（記録）。 */
    public static String jaf(String key, Object... args) {
        return fmt(ja(key), args);
    }

    /**
     * 数で替わる字: 鍵 key_one（1 の時）か key_other（ほか）を選んで差し込む。args が無ければ count を差し込む。
     * 日本語は 2 つとも同じ字を書く（英語の 1 device／2 devices のため）。
     */
    public static String n(String key, long count, Object... args) {
        return fmt(t(key + (count == 1 ? "_one" : "_other")), args.length == 0 ? new Object[]{count} : args);
    }

    private static String fmt(String s, Object[] args) {
        if (args.length == 0) return s;
        try {
            return String.format(Locale.ROOT, s, args);
        } catch (java.util.IllegalFormatException e) {
            return s;   // 字の差し込みの形が崩れていても画面を落とさない（TxtGen が組む時に見張る）
        }
    }
}
