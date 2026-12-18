package io.github.kobaaiapps.tsumugi;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.kobaaiapps.tsumugi.core.ContactPick;

/**
 * この電話の連絡先を名前で引く（2(a)・候補をまとめる決まりは core/ContactPick）。受け手のかける頁（MainActivity.findContacts・ANY）と、
 * 2(b) の回線の電話の連絡先を受け手へ見せる窓口（BookBinder・NAMES＝番号では当てない）が使う。番号・名前は記録に書かない。
 * 引き方は 2 段（rows）: 名前の絞り込み（Android の CONTENT_FILTER_URI）で当たった人と番号を拾い、電話番号の表（Phone.CONTENT_URI）から
 * その（人・番号）の行をアカウント（型と名前）・Android がそろえた番号つきで読む。表がアカウントの欄を読めない機種は 1 段目の行のまま
 * （全部「端末だけ」に見える＝まとめは contact_id と番号で効く）。
 */
final class Book {
    private Book() { }

    /** 1 段目で読む行の上限（候補を max 件作るのに、まとめで減る分の余裕）・2 段目で読む行の上限（1 人に何行もある＝監査2巡目 軽微1）。 */
    static final int SCAN = 200, SCAN2 = 1000;

    /** 連絡先を読む許しがあるか。 */
    static boolean allowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    /** 引き方: NAMES＝名前だけ（番号では当てない・回線の電話の窓口 BookBinder）・ANY＝名前か番号の一部（この電話の人が自分で引く・かける頁）。 */
    static final boolean NAMES = true, ANY = false;

    /** 名前（ANY なら番号の一部でも）で引く。許しが無ければ空。読めなければ RuntimeException（呼ぶ側が「読めません」）。 */
    static List<ContactPick.Cand> find(Context c, String q, Set<String> use, int max, boolean namesOnly) {
        List<ContactPick.Cand> none = new ArrayList<>();
        if (q == null || q.trim().isEmpty() || !allowed(c)) return none;
        return ContactPick.pick(rows(c, q.trim(), namesOnly), use, max);
    }

    /** 1 回に見る人の数の上限（2 段目の contact_id IN の並び・返す候補の数に見合う程度＝監査2巡目 軽微1）。 */
    static final int PEOPLE = 30;

    /**
     * 引いた行の写し。監査1巡目 班C 重要2: Android の名前の絞り込み（Phone.CONTENT_FILTER_URI）は重なりを除いた欄の表で返す＝アカウントの欄が無く、
     * 同じ人・同じ番号は 1 行にまとめてしまう（AOSP の ContactsProvider2・推測）。そこで 2 段で引く:
     *   1. 絞り込みで当たった人（contact_id）を、当たった順に拾う
     *   2. 電話番号の表（Phone.CONTENT_URI・欄のある表）から、その人たちの行をアカウントの欄つきで読み、1 の順に並べ直す
     * 2 がアカウントの欄を読めない機種は、絞り込みの行を欄なしで読む（0.5.11 と同じ行）。
     */
    static List<ContactPick.Row> rows(Context c, String q, boolean namesOnly) {
        Uri u = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(q));
        // 0.5.13（監査1巡目 班A 重要1）: 回線の電話の窓口は番号で当てない（Android の Phone の絞り込みは既定で番号の前方一致も見る＝受け手が番号を打って持ち主の名前を知る口になる）。
        // 引数を読まない機種があっても、核（BookWire.query）と窓口が数字を含む字を断る
        if (namesOnly) u = u.buildUpon().appendQueryParameter(ContactsContract.CommonDataKinds.Phone.SEARCH_PHONE_NUMBER_KEY, "false").build();
        String[] plain = {ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER};
        String[] withNorm = {ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER};
        List<ContactPick.Row> hit;
        try {
            hit = read(c, u, withNorm, null, null, SCAN);   // Android がそろえた番号も（2 段目の突き合わせに使う＝監査2巡目 軽微4）
        } catch (IllegalArgumentException e) {
            hit = read(c, u, plain, null, null, SCAN);
        }
        List<Long> people = new ArrayList<>();
        for (ContactPick.Row r : hit) if (r.contactId > 0 && !people.contains(r.contactId) && people.size() < PEOPLE) people.add(r.contactId);
        if (people.isEmpty()) return hit;
        StringBuilder in = new StringBuilder();
        for (Long id : people) in.append(in.length() == 0 ? "" : ",").append(id);   // 数だけ（受け手の字は入らない）
        String[] full = {ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                ContactsContract.RawContacts.ACCOUNT_TYPE, ContactsContract.RawContacts.ACCOUNT_NAME};
        List<ContactPick.Row> rows;
        try {
            rows = read(c, ContactsContract.CommonDataKinds.Phone.CONTENT_URI, full, ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " IN (" + in + ")",
                    null, SCAN2);
        } catch (IllegalArgumentException e) {
            return hit;   // アカウントの欄を持たない連絡先の仕組み（機種）＝絞り込みの行のまま
        }
        // 1 で当たった（人・番号）の組だけ残す（番号の一部で引いた時に、その人のほかの番号を足さない＝0.5.11 と同じ候補）。
        // 番号は見える形と Android がそろえた番号の両方で突き合わせる（「+1 650…」と「650…」のような書き方違いのアカウントの行を落とさない）。
        // 1 の順（当たった順）に並べ直す（同じ人の中は電話番号の表の順）
        java.util.Set<String> pairs = new java.util.HashSet<>();
        for (ContactPick.Row r : hit) {
            pairs.add(r.contactId + "/" + ContactPick.sameNumber(r.number));
            if (!r.normalized.isEmpty()) pairs.add(r.contactId + "/" + ContactPick.sameNumber(r.normalized));
        }
        List<ContactPick.Row> out = new ArrayList<>();
        for (Long id : people) {
            for (ContactPick.Row r : rows) {
                if (r.contactId != id) continue;
                if (pairs.contains(id + "/" + ContactPick.sameNumber(r.number))
                        || (!r.normalized.isEmpty() && pairs.contains(id + "/" + ContactPick.sameNumber(r.normalized)))) out.add(r);
            }
        }
        return out.isEmpty() ? hit : out;
    }

    private static List<ContactPick.Row> read(Context c, Uri u, String[] cols, String where, String[] args, int limit) {
        List<ContactPick.Row> out = new ArrayList<>();
        try (Cursor cur = c.getContentResolver().query(u, cols, where, args, null)) {
            while (cur != null && cur.moveToNext() && out.size() < limit) {
                long id = cur.isNull(0) ? 0 : cur.getLong(0);
                out.add(new ContactPick.Row(id, cur.getString(1), cur.getString(2), cols.length > 3 ? cur.getString(3) : "",
                        cols.length > 4 ? cur.getString(4) : "", cols.length > 5 ? cur.getString(5) : ""));
            }
        }
        return out;
    }
}
