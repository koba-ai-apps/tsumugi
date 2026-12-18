package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 回線が通す番号の決まり（PROTOCOL-dial.md の最後の節・設計メモ（非公開） の 7）。Android に頼らない。確かめは回線の側でする（受け手のアプリを書き換えても通らない）。
 *   空白・- ( ) を除く → 頭の 184・186 を外す（外した事は覚えて、発信の字には付け直す）→ +81 は 0 に（+810… も 0 一つ）
 *   → * # を含む（符号）・+ が残る・00・010 で始まる（国際）・数字以外を含む（形）→ 断る
 *   → 緊急（110・118・119・112 と、呼ぶ側が重ねる判定 Extra）→ 断る
 *   → 通すのは次だけ（ほかは断る＝形）:
 *      070・080・090・050・020（0800 を含む）で始まる 11 桁／それ以外の 0[1-9] で始まる 10 桁（0120・0570・0990・0180 も 10 桁）／
 *      1 で始まる番号は決まった一覧だけ（104・115・117・171・177・188・189）。
 * 番号そのものは toString・例外の字に出さない（下4桁だけ）。
 */
public final class DialRule {
    private DialRule() { }

    /** 断る訳（Result.why）。画面の言葉は Words.dialRefused。線の no では全部 rule にまとめる。 */
    public static final String EMERGENCY = "emergency", INTL = "intl", CODE = "code", FORM = "form";

    /** 呼ぶ側が重ねる緊急の判定（Android の TelephonyManager.isEmergencyNumber など）。number＝整えた番号（184・186 は外した物）。 */
    public interface Extra {
        boolean emergency(String number);
    }

    public static final class Result {
        /** 発信に使う字（通す時だけ・184／186 を付け直した物）。断る時は ""。 */
        public final String number;
        /** 断る訳（EMERGENCY・INTL・CODE・FORM）。通す時は ""。 */
        public final String why;
        /** 通話料の一言が要る番号（0570・0180・0990）。 */
        public final boolean toll;

        Result(String number, String why, boolean toll) {
            this.number = number;
            this.why = why;
            this.toll = toll;
        }

        public boolean ok() {
            return why.isEmpty();
        }

        /** 記録に出せる形（下4桁だけ）。 */
        public String tail() {
            return Words.tail4(number);
        }

        @Override
        public String toString() {
            return ok() ? "通す（" + tail() + "）" : "断る（" + why + "）";   // 記録
        }
    }

    /** 1 で始まる番号のうち通す物（104 番号案内・115 電報・117 時報・171 災害用伝言ダイヤル・177 天気予報・188 消費者ホットライン・189 児童相談所）。 */
    private static final java.util.Set<String> SERVICE = new java.util.HashSet<>(java.util.Arrays.asList("104", "115", "117", "171", "177", "188", "189"));
    /** 核が自分で断る緊急の番号（Android の判定はこれに重ねる）。 */
    private static final java.util.Set<String> EMERGENCY_NUMBERS = new java.util.HashSet<>(java.util.Arrays.asList("110", "112", "118", "119"));

    /**
     * **試験専用**（緊急の判定を核の一覧だけでする）。Android 側は必ず check(raw, Extra) で TelephonyManager.isEmergencyNumber を重ねる。
     * Extra が null でも、核の一覧（110・112・118・119）は断る。
     */
    public static Result check(String raw) {
        return check(raw, null);
    }

    public static Result check(String raw, Extra extra) {
        StringBuilder b = new StringBuilder();
        if (raw != null) {
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (" -()".indexOf(c) < 0) b.append(c);
            }
        }
        String n = b.toString(), pre = "";
        if (n.startsWith("184") || n.startsWith("186")) {   // 「184」だけ＝外すと空＝形が違う
            pre = n.substring(0, 3);
            n = n.substring(3);
        }
        if (n.startsWith("+81")) {
            n = n.substring(3);
            if (n.startsWith("0")) n = n.substring(1);
            n = "0" + n;
        }
        if (n.indexOf('*') >= 0 || n.indexOf('#') >= 0) return no(CODE);
        if (n.startsWith("+") || n.startsWith("00") || n.startsWith("010")) return no(INTL);
        if (n.isEmpty()) return no(FORM);
        for (int i = 0; i < n.length(); i++) if (n.charAt(i) < '0' || n.charAt(i) > '9') return no(FORM);
        if (EMERGENCY_NUMBERS.contains(n) || (extra != null && extra.emergency(n))) return no(EMERGENCY);
        boolean ok;
        if (n.charAt(0) == '1') {
            ok = SERVICE.contains(n);
        } else if (n.length() >= 2 && n.charAt(0) == '0' && n.charAt(1) >= '1' && n.charAt(1) <= '9') {
            boolean eleven = n.startsWith("070") || n.startsWith("080") || n.startsWith("090") || n.startsWith("050") || n.startsWith("020");
            ok = n.length() == (eleven ? 11 : 10);
        } else {
            ok = false;
        }
        if (!ok) return no(FORM);
        return new Result(pre + n, "", isToll(n));
    }

    /**
     * 選んだ文字・共有された文から電話番号らしい所を1つ取り出す（受け手の「つむぎでかける」・0.4b）。
     * 数字・+・-・( )・空白（全角の数字・ハイフンも半角に直す）が続く所のうち、数字が 3 桁以上ある最初の物。無ければ ""。決まり（check）は別に通す。
     */
    public static String pick(String text) {
        if (text == null) return "";
        StringBuilder norm = new StringBuilder();
        for (int i = 0; i < text.length() && i < 2000; i++) {
            char ch = text.charAt(i);
            if (ch >= '０' && ch <= '９') ch = (char) ('0' + (ch - '０'));   // 印（全角の数字と記号を半角にそろえる表）
            else if (ch == '－' || ch == 'ー' || ch == '―' || ch == '‐' || ch == '−') ch = '-';   // 印
            else if (ch == '＋') ch = '+';   // 印
            else if (ch == '（') ch = '(';   // 印
            else if (ch == '）') ch = ')';   // 印
            else if (ch == '　') ch = ' ';   // 印
            norm.append(ch);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[+0-9][0-9()\\- ]{1,24}[0-9]").matcher(norm);
        while (m.find()) {
            String s = m.group().trim();
            int digits = 0;
            for (int i = 0; i < s.length(); i++) if (Character.isDigit(s.charAt(i))) digits++;
            if (digits >= 3 && digits <= 15) return s;
        }
        return "";
    }

    /** 共有された連絡先（vCard）の FN（名前）と最初の TEL（番号）。番号が無ければ null。名前が無ければ ""。 */
    public static String[] vcard(String body) {
        if (body == null) return null;
        String name = "", tel = null;
        for (String raw : body.replace("\r", "").split("\n")) {
            int c = raw.indexOf(':');
            if (c <= 0) continue;
            String key = raw.substring(0, c).toUpperCase(java.util.Locale.ROOT), val = raw.substring(c + 1).trim();
            if (key.equals("FN") || key.startsWith("FN;")) {
                if (name.isEmpty()) name = Words.nameOnly(val);
            } else if ((key.equals("TEL") || key.startsWith("TEL;")) && tel == null) {
                String p = pick(val.startsWith("tel:") ? val.substring(4) : val);
                if (!p.isEmpty()) tel = p;
            }
        }
        return tel == null ? null : new String[]{name, tel};
    }

    /** 通話料の一言が要る番号か（通せない番号は false）。 */
    public static boolean toll(String raw) {
        return check(raw).toll;
    }

    private static boolean isToll(String n) {
        return n.startsWith("0570") || n.startsWith("0180") || n.startsWith("0990");
    }

    private static Result no(String why) {
        return new Result("", why, false);
    }

    /**
     * 回数の縛り（受け手ごとに 1 分 3 回・1 時間 20 回）。時刻は引数で渡す（試験で時計を差し替えられる）。どの糸から呼んでもよい。
     * **呼ぶ側は起動からの時間（SystemClock.elapsedRealtime）を渡す・who は受け手の端末の id（証明書の指紋など）**。
     * 数えるのは発信を頼まれて決まりを通った時（take が true の時だけ数える）。1 時間より古い物と、今より未来の物（時計が戻った）は捨てる。
     * 0.4b から係が終わっても残す（監査 2026-11-23 #4）: 係は take の後に save(起動の識別子) の字を Keep で書き、起きた時に load で読み戻す。
     * 時刻は起動からの時間なので、起動の識別子が違う（電話を入れ直した）記録は読まない（その時は 0 から）。
     * 上限は perMin・perHour で替えられる（アプリの側の「呼ばれた回数」の縛りにも使う）。
     */
    public static final class Rate {
        public static final int PER_MIN = 3, PER_HOUR = 20;
        /** 覚える受け手の数の上限（読み戻しで大きすぎる物を作らない）。 */
        static final int MAX_WHO = 64;
        private final Map<String, ArrayDeque<Long>> seen = new HashMap<>();
        private final int perMin, perHour;

        public Rate() {
            this(PER_MIN, PER_HOUR);
        }

        public Rate(int perMin, int perHour) {
            this.perMin = perMin;
            this.perHour = perHour;
        }

        /**
         * 残す形の字（1行目 "boot <識別子>"・続けて 1 行 1 受け手 "<who> <時刻>,<時刻>…"）。who は字と数字と - _ だけ（ほかは書かない）。
         * boot が "" の時は残さない字（""）を返す＝起動を見分けられない記録は書かない。
         */
        public synchronized String save(String boot) {
            if (boot == null || boot.isEmpty() || boot.indexOf('\n') >= 0) return "";
            StringBuilder b = new StringBuilder("boot ").append(boot).append('\n');
            for (Map.Entry<String, ArrayDeque<Long>> e : seen.entrySet()) {
                if (!e.getKey().matches("[0-9A-Za-z_-]{1,80}") || e.getValue().isEmpty()) continue;
                b.append(e.getKey()).append(' ');
                boolean first = true;
                for (long t : e.getValue()) {
                    if (!first) b.append(',');
                    b.append(t);
                    first = false;
                }
                b.append('\n');
            }
            return b.toString();
        }

        /**
         * save の字から読み戻す（起動の識別子が違う・読めない行は捨てる）。上限は既定（受け手ごとに 1 分 3 回・1 時間 20 回）。
         * now より 1 時間古い物・未来の物は次の take で捨てる。
         */
        public static Rate load(String text, String boot) {
            return load(text, boot, PER_MIN, PER_HOUR);
        }

        public static Rate load(String text, String boot, int perMin, int perHour) {
            Rate r = new Rate(perMin, perHour);
            if (text == null || boot == null || boot.isEmpty()) return r;
            String[] lines = text.split("\n");
            if (lines.length == 0 || !lines[0].equals("boot " + boot)) return r;
            for (int i = 1; i < lines.length && r.seen.size() < MAX_WHO; i++) {
                String[] p = lines[i].split(" ");
                if (p.length != 2 || !p[0].matches("[0-9A-Za-z_-]{1,80}")) continue;
                ArrayDeque<Long> d = new ArrayDeque<>();
                for (String t : p[1].split(",")) {
                    if (!t.matches("[0-9]{1,18}") || d.size() >= Math.max(1, perHour)) continue;
                    long v = Long.parseLong(t);
                    if (d.isEmpty() || d.peekLast() <= v) d.addLast(v);   // 古い順に並んだ物だけ（崩れた並びで数えを誤らない）
                }
                if (!d.isEmpty()) r.seen.put(p[0], d);
            }
            return r;
        }

        /** who（受け手の印・名前など）の分を1回数えてよければ数えて true。上限なら数えずに false（no rate）。 */
        public synchronized boolean take(String who, long now) {
            for (Iterator<ArrayDeque<Long>> it = seen.values().iterator(); it.hasNext(); ) {
                ArrayDeque<Long> d = it.next();
                while (!d.isEmpty() && d.peekFirst() <= now - 3600_000L) d.pollFirst();
                while (!d.isEmpty() && d.peekLast() > now) d.pollLast();   // 時計が戻った＝未来の記録で断り続けない
                if (d.isEmpty()) it.remove();
            }
            ArrayDeque<Long> d = seen.get(who);
            if (d == null) d = new ArrayDeque<>();
            int min = 0;
            for (long t : d) if (t > now - 60_000L) min++;
            if (min >= perMin || d.size() >= perHour) return false;
            d.addLast(now);
            seen.put(who, d);
            return true;
        }
    }
}
