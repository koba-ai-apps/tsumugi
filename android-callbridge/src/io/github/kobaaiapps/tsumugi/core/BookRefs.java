package io.github.kobaaiapps.tsumugi.core;

import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回線の電話の係が持つ「使い捨ての札 → 番号」の控え（2(b)・設計メモ（非公開） の 2・PROTOCOL-dial.md「段C」）。Android に頼らない。
 * 回線の電話の連絡先を受け手が名前で引いた時（find）、回線の電話は名前と札だけを返す（番号は回線の電話から出さない＝CallBook と同じ考え）。受け手は札で dial を頼み、
 * 回線の電話がこの控えから番号を引く。札は 32 桁の乱数・出した受け手（証明書の指紋）だけが使える・1 回使ったら消える・TTL_MS で消える。
 * 置き場は係のメモリだけ（係が終わったら消える・書き出さない）。番号は toString・記録に出さない。
 */
public final class BookRefs {
    /** 札が使える長さ（検索してから［かける］まで）。 */
    public static final long TTL_MS = 10 * 60_000L;
    /** 控える数の上限（越えたら古い物から捨てる）・1 台の受け手の分の上限（1 台が検索を続けても、ほかの受け手の札を押し出さない・監査1巡目 班A 軽微4）。 */
    public static final int MAX = 64, PER_FP = 16;

    /** 1件（番号と名前）。 */
    public static final class Entry {
        public final String fp, number, name;
        final long at;

        Entry(String fp, String number, String name, long at) {
            this.fp = fp;
            this.number = number;
            this.name = name;
            this.at = at;
        }

        @Override
        public String toString() {
            return "Entry(" + Words.tail4(number) + ")";
        }
    }

    private final Map<String, Entry> all = new LinkedHashMap<>();
    private final SecureRandom rnd;

    public BookRefs() {
        this(new SecureRandom());
    }

    public BookRefs(SecureRandom rnd) {
        this.rnd = rnd;
    }

    /** 札の形（32 桁の 16 進の小文字）。 */
    public static boolean refOk(String ref) {
        return ref != null && ref.matches("[0-9a-f]{32}");
    }

    /**
     * 札を出す。fp＝頼んだ受け手（64 桁）・number＝連絡先の番号（40 字まで・改行なし）・name＝表示できる名前。形が違えば null。
     * now＝起動からの時間（壁の時計が動いても狂わない）。
     */
    public synchronized String issue(String fp, String number, String name, long now) {
        if (fp == null || !fp.matches("[0-9a-f]{64}") || number == null || number.isEmpty() || number.length() > 40 || number.indexOf('\n') >= 0) return null;
        drop(now);
        String ref;
        do {
            byte[] b = new byte[16];
            rnd.nextBytes(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x & 0xff));
            ref = s.toString();
        } while (all.containsKey(ref));
        all.put(ref, new Entry(fp, number, Line.clean(name, 40), now));
        int mine = 0;
        for (Entry e : all.values()) if (e.fp.equals(fp)) mine++;
        for (Iterator<Entry> it = all.values().iterator(); mine > PER_FP && it.hasNext(); ) {   // その受け手の古い物から
            if (it.next().fp.equals(fp)) {
                it.remove();
                mine--;
            }
        }
        while (all.size() > MAX) {
            Iterator<String> it = all.keySet().iterator();
            it.next();
            it.remove();
        }
        return ref;
    }

    /** 札で引いて消す（出した受け手と違う・無い・古い・形の違う札は null＝消さない）。 */
    public synchronized Entry take(String fp, String ref, long now) {
        if (!refOk(ref) || fp == null) return null;
        drop(now);
        Entry e = all.get(ref);
        if (e == null || !e.fp.equals(fp)) return null;
        all.remove(ref);
        return e;
    }

    public synchronized int size() {
        return all.size();
    }

    /** その受け手の札を全部捨てる（連絡先を見せるのを切った受け手が札でかけてきた時＝係の wantDial）。 */
    public synchronized void forget(String fp) {
        for (Iterator<Entry> it = all.values().iterator(); it.hasNext(); ) if (it.next().fp.equals(fp)) it.remove();
    }

    private void drop(long now) {
        for (Iterator<Entry> it = all.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (now - e.at > TTL_MS || e.at - now > 60_000L) it.remove();   // 古い・未来（起動からの時間が戻った＝電話を入れ直した）
        }
    }
}
