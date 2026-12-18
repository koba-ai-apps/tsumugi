package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 回線の係が持つ「着信の印 → 番号」の控え（0.4b・設計メモ（非公開） の 3「着信の記録から折り返す」）。Android に頼らない。
 * 受け手は履歴の行から印（ring の call）だけを送り、番号は回線のこの控えから引く（番号を受け手へ出さない）。
 * 置き場は係の Keep（/data/local/tmp/callbridge-state/calls・shell だけ・0600）。KEEP_MS（24 時間）より古い物と、MAX 件を越えた古い物は捨てる。
 * 時刻は壁の時計（電話を入れ直しても 24 時間を数えたい・時計が大きく動いた時は古い物として捨てるだけ）。
 * 番号は toString・記録に出さない。字の形: 1 行 1 件の JSON {i（印）, n（番号）, w（名前）, t（壁の時計 ms）}。
 */
public final class CallBook {
    public static final long KEEP_MS = 24L * 3600 * 1000;
    public static final int MAX = 60;

    /** 1件。 */
    public static final class Entry {
        public final String id, number, name;
        public final long at;

        Entry(String id, String number, String name, long at) {
            this.id = id;
            this.number = number;
            this.name = name;
            this.at = at;
        }

        @Override
        public String toString() {
            return "Entry(" + id + "・" + Words.tail4(number) + ")";   // 記録
        }
    }

    private final List<Entry> all = new ArrayList<>();

    /** 印の形（ring の call＝回線が付けた 16 進・32 桁まで）。 */
    public static boolean idOk(String id) {
        return id != null && id.matches("[0-9a-f]{1,32}");
    }

    /** 足す（同じ印は入れ替え）。番号が無い・印が変な物は足さない（false）。 */
    public synchronized boolean add(String id, String number, String name, long now) {
        if (!idOk(id) || number == null || number.isEmpty() || number.length() > 40 || number.indexOf('\n') >= 0) return false;
        drop(now);
        for (Iterator<Entry> it = all.iterator(); it.hasNext(); ) if (it.next().id.equals(id)) it.remove();
        all.add(0, new Entry(id, number, Line.clean(name, 40), now));
        while (all.size() > MAX) all.remove(all.size() - 1);
        return true;
    }

    /** 印で引く（無い・古い物は null）。 */
    public synchronized Entry find(String id, long now) {
        if (!idOk(id)) return null;
        drop(now);
        for (Entry e : all) if (e.id.equals(id)) return e;
        return null;
    }

    public synchronized int size() {
        return all.size();
    }

    private void drop(long now) {
        for (Iterator<Entry> it = all.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (now - e.at > KEEP_MS || e.at - now > 60_000L) it.remove();   // 古い・未来（時計が戻った）
        }
    }

    /** 残す形の字（新しい順）。 */
    public synchronized String save(long now) {
        drop(now);
        StringBuilder b = new StringBuilder();
        for (Entry e : all) b.append(Json.write(Json.obj("i", e.id, "n", e.number, "w", e.name, "t", e.at))).append('\n');
        return b.toString();
    }

    /** 読み戻す（読めない行・古い物は捨てる）。 */
    public static CallBook load(String text, long now) {
        CallBook c = new CallBook();
        if (text == null) return c;
        for (String l : text.split("\n")) {
            if (l.isEmpty() || c.all.size() >= MAX) continue;
            try {
                Map<String, Object> m = Json.read(l);
                String id = Json.str(m, "i"), n = Json.str(m, "n");
                long t = Json.num(m, "t", 0);
                if (!idOk(id) || n.isEmpty() || n.length() > 40 || t <= 0) continue;
                c.all.add(new Entry(id, n, Line.clean(Json.str(m, "w"), 40), t));
            } catch (IllegalArgumentException ignored) {
                // 読めない行は捨てる
            }
        }
        c.drop(now);
        return c;
    }
}
