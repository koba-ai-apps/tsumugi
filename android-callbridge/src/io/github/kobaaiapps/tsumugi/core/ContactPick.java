package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 連絡先の候補（2(a)・設計メモ（非公開） の 2・2026-11-28 使う人の決め「連絡先に紐づけされている個人・ビジネスアカウントなどの両方」）。Android に頼らない。
 * アプリ（Book）が Android の連絡先の電話番号の行（Phone・アカウントの型と名前つき）を写して渡し、ここで次を決める:
 *   1. アプリのアカウント（WhatsApp・Telegram 等＝VoipApps.appAccount）の行は外す（同じ人の Google の行は残る）。
 *   2. 「使うアカウント」（use・既定は全部）の行だけ残す。
 *   3. 同じ人のまとめ: 鍵は「Android がまとめた人（contact_id）＋そろえた番号（sameNumber）」＝個人と仕事の Google に同じ人・同じ番号があれば 1 行、
 *      1 人の 2 つの番号は潰さない。まとめた行には、その番号を持つアカウントを全部付ける（種類と名前）。
 * 並びは Android が返した順（名前の絞り込みの順）のまま・max 件まで。番号は toString・記録に出さない。
 */
public final class ContactPick {
    private ContactPick() { }

    /** Android の連絡先の電話番号の1行（写し）。contactId が 0 以下＝分からない（その時は名前と番号でまとめる）。 */
    public static final class Row {
        public final long contactId;
        public final String name, number, normalized, accountType, accountName;

        public Row(long contactId, String name, String number, String normalized, String accountType, String accountName) {
            this.contactId = contactId;
            this.name = Line.clean(name, 40);
            this.number = number == null ? "" : number.trim();
            this.normalized = normalized == null ? "" : normalized.trim();
            this.accountType = accountType == null ? "" : accountType;
            this.accountName = accountName == null ? "" : accountName;
        }

        @Override
        public String toString() {
            return "Row(" + contactId + "・" + Words.tail4(sameNumber(number)) + ")";   // 記録
        }
    }

    /** 連絡先のアカウント（種類と名前）。型と名前が空＝端末だけ（機種によっては型が付く＝kind で見る）。 */
    public static final class Account {
        public final String type, name;

        public Account(String type, String name) {
            this.type = type == null ? "" : type;
            this.name = name == null ? "" : name;
        }

        /** 「使うアカウント」に覚える鍵（型と名前）。 */
        public String key() {
            return keyOf(type, name);
        }

        /** 種類（google・exchange・sim・phone・other）。 */
        public String kind() {
            return kindOf(type);
        }

        /** 画面に出す短い名前（メールの形ならメールの頭・12 字まで・端末だけは空）。 */
        public String shortName() {
            String n = name;
            int at = n.indexOf('@');
            if (at > 0) n = n.substring(0, at);
            return Line.clean(n, 12);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Account && ((Account) o).key().equals(key());
        }

        @Override
        public int hashCode() {
            return key().hashCode();
        }

        @Override
        public String toString() {
            return "Account(" + kind() + ")";   // 名前（メール）は記録に出さない
        }
    }

    /** 候補（同じ人・同じ番号をまとめた物）。 */
    public static final class Cand {
        public final String name, number;
        public final List<Account> accounts;

        Cand(String name, String number, List<Account> accounts) {
            this.name = name;
            this.number = number;
            this.accounts = Collections.unmodifiableList(accounts);
        }

        @Override
        public String toString() {
            return "Cand(" + Words.tail4(sameNumber(number)) + "・" + accounts.size() + ")";   // 記録
        }
    }

    /**
     * 鍵の区切り（型にも名前にも出ない字）。タブ＝SharedPreferences（XML）にそのまま書ける字（U+001F などの制御の字は XML 1.0 で書けず、
     * 覚えの置き場ごと読めなくなる恐れ）。覚え方（saveUse）は鍵を改行で並べる。
     */
    private static final char SEP = '\t';

    public static String keyOf(String type, String name) {
        return (type == null ? "" : type) + SEP + (name == null ? "" : name);
    }

    /**
     * 番号をそろえる（まとめる鍵）: 数字と頭の + だけ残す → +81 は 0 に（+810… も 0 一つ・DialRule と同じ）。
     * 全角の数字は半角に。そろえられない（数字が無い）時は ""。
     */
    public static String sameNumber(String raw) {
        if (raw == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '０' && c <= '９') c = (char) ('0' + (c - '０'));   // 印（全角の数字を半角に）
            if (c >= '0' && c <= '9') b.append(c);
            else if ((c == '+' || c == '＋') && b.length() == 0) b.append('+');   // 印
        }
        String s = b.toString();
        if (s.startsWith("+81")) {
            String r = s.substring(3);
            if (r.startsWith("0")) r = r.substring(1);
            s = r.isEmpty() ? "" : "0" + r;   // 「+81」「+810」だけ＝下の番号が無い（監査1巡目 班C 軽微1）
        }
        return s.equals("+") ? "" : s;
    }

    /** 種類（推測を含む・画面の色の点と短い名前に使う）。 */
    public static String kindOf(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return "phone";
        if (t.equals("com.google")) return "google";
        if (t.contains("exchange") || t.startsWith("com.microsoft")) return "exchange";
        if (t.endsWith(".sim") || t.contains(".sim.") || t.endsWith("_sim") || t.equals("sim") || SIM_TYPES.contains(t)) return "sim";
        if (PHONE_TYPES.contains(t)) return "phone";
        return "other";
    }

    /** 端末だけ（電話の中にだけある連絡先）の型（機種ごと・推測）。 */
    private static final Set<String> PHONE_TYPES = new LinkedHashSet<>(java.util.Arrays.asList(
            "com.android.localphone", "vnd.sec.contact.phone", "com.sonymobile.localcontacts", "com.sonyericsson.localcontacts", "local", "phone",
            "com.android.huawei.phone", "com.oppo.contacts.device", "com.oneplus.contacts.device", "com.xiaomi.localphone"));
    /** SIM の型のうち、上の形に当たらない物（機種ごと・推測）。 */
    private static final Set<String> SIM_TYPES = new LinkedHashSet<>(java.util.Arrays.asList(
            "vnd.sec.contact.sim2", "com.sonyericsson.adncontacts", "com.android.contacts.sim2"));

    /** 「使うアカウント」の覚え方（鍵を改行で並べた字・空＝全部）。 */
    public static String saveUse(Set<String> use) {
        if (use == null || use.isEmpty()) return "";
        return String.join("\n", use);
    }

    public static Set<String> loadUse(String text) {
        Set<String> s = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) return s;
        for (String k : text.split("\n")) if (!k.isEmpty() && k.indexOf(SEP) >= 0) s.add(k);
        return s;
    }

    /** 行を使うか（アプリのアカウントでない・番号がある・使うアカウントの物）。 */
    private static boolean usable(Row r, Set<String> use) {
        if (r == null || sameNumber(r.number).isEmpty() && sameNumber(r.normalized).isEmpty()) return false;
        if (VoipApps.appAccount(r.accountType)) return false;
        return use == null || use.isEmpty() || use.contains(keyOf(r.accountType, r.accountName));
    }

    /** まとめる時の番号（Android がそろえた番号＝normalized を先に・無ければ見える番号）。 */
    private static String same(Row r) {
        String n = sameNumber(r.normalized);
        return n.isEmpty() ? sameNumber(r.number) : n;
    }

    /**
     * 候補を作る。use＝使うアカウントの鍵（null・空＝全部）・max＝返す数（1 以上）。
     * 名前はまとめた最初の行の名前（空なら空＝画面は番号を出す）。番号は最初の行の見える形。
     */
    public static List<Cand> pick(List<Row> rows, Set<String> use, int max) {
        Map<String, String[]> head = new LinkedHashMap<>();
        Map<String, LinkedHashSet<Account>> accts = new LinkedHashMap<>();
        if (rows != null) {
            for (Row r : rows) {
                if (!usable(r, use)) continue;
                String k = (r.contactId > 0 ? "c" + r.contactId : "n" + r.name) + SEP + same(r);
                if (!head.containsKey(k)) {
                    if (head.size() >= Math.max(1, max)) continue;   // 新しい候補はもう足さない（足した候補へのアカウントは足す）
                    head.put(k, new String[]{r.name, r.number.isEmpty() ? r.normalized : r.number});
                    accts.put(k, new LinkedHashSet<Account>());
                }
                accts.get(k).add(new Account(r.accountType, r.accountName));
            }
        }
        List<Cand> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : head.entrySet()) {
            out.add(new Cand(e.getValue()[0], e.getValue()[1], new ArrayList<>(accts.get(e.getKey()))));
        }
        return out;
    }

    /** 一覧に出てくるアカウント（⚙ の「使う連絡先のアカウント」の候補・アプリのアカウントは除く・重なりなし・出た順）。 */
    public static List<Account> accounts(List<Row> rows) {
        LinkedHashSet<Account> s = new LinkedHashSet<>();
        if (rows != null) for (Row r : rows) if (r != null && !VoipApps.appAccount(r.accountType)) s.add(new Account(r.accountType, r.accountName));
        return new ArrayList<>(s);
    }
}
