package io.github.kobaaiapps.tsumugi;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;

import java.util.List;

import io.github.kobaaiapps.tsumugi.core.BookWire;
import io.github.kobaaiapps.tsumugi.core.ContactPick;
import io.github.kobaaiapps.tsumugi.core.Words;

/**
 * 0.5.13（2(b)・PROTOCOL-dial.md「段C」）: 回線の電話の連絡先を名前で引く窓口。係（shell）が受け手の頼みの線で find を受けた時に呼ぶ。
 * 係（shell の立場）は連絡先の一部しか読めない（段0-a: 202 人のうち 13 行）＝連絡先の許しを持つアプリが Book で引いて、名前と番号を係へ返す。
 * 係は番号を札（BookRefs）に替えて名前と札だけを受け手へ送る（番号は回線の電話の外へ出さない）。
 * 渡し方: LineWait が T_JOIN と一緒にこの Binder を係へ渡す（連絡先を見せる受け手が居る時だけ）。呼べるのは shell と root だけ（Binder の呼び手の uid）。
 * 引くのは名前だけ（Book.NAMES＝番号では当てない）・字に数字が1つでもあれば引かない（監査1巡目 班A 重要1: 番号から持ち主の名前を知る・番号を1桁ずつ割り出す口を塞ぐ）。
 * 頼んだ受け手（fp）が今もアプリの「連絡先を見せる」にあるかを毎回見る（線を結んだ後に切った受け手にも返さない）。
 * 記録に名前・番号・検索の字を書かない。
 */
final class BookBinder extends Binder {
    /** 呼び出しの番号（係の BridgeService と同じ）。引数: 字 fp・字 q・数 max。答え: 数 k（-1＝読めない・-2＝見せていない）・続けて名前と番号を k 組。 */
    static final int FIND = 1;
    static final int FAIL = -1, DENY = -2;
    static final String DESCRIPTOR = "io.github.kobaaiapps.tsumugi.Book";

    private static BookBinder one;
    private final Context app;

    private BookBinder(Context c) {
        this.app = c.getApplicationContext();
    }

    static synchronized BookBinder get(Context c) {
        if (one == null) one = new BookBinder(c);
        return one;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
        if (code != FIND) return super.onTransact(code, data, reply, flags);
        int caller = Binder.getCallingUid();
        if (caller != 2000 && caller != 0) {   // shell（2000）と root（0）だけ＝ほかのアプリは回線の電話の連絡先を引けない
            reply.writeException(new SecurityException("呼べるのはつむぎの係だけ"));
            return true;
        }
        data.enforceInterface(DESCRIPTOR);
        String fp = data.readString(), q = data.readString();
        int max = Math.max(1, Math.min(BookWire.HITS_MAX, data.readInt()));
        reply.writeNoException();
        if (fp == null || !Store.bookShow(app).contains(fp)) {
            reply.writeInt(DENY);
            return true;
        }
        // 核の確かめ（BookWire.query）をここでももう一度（名前の字だけ・数字を含まない）
        String ok = BookWire.query(io.github.kobaaiapps.tsumugi.core.Json.obj("q", q == null ? "" : q));
        if (ok == null || !Book.allowed(app)) {
            reply.writeInt(FAIL);
            return true;
        }
        List<ContactPick.Cand> got;
        long id = Binder.clearCallingIdentity();
        try {
            got = Book.find(app, ok, Store.bookUse(app), max * 2, Book.NAMES);   // 名前の無い候補は捨てる＝少し多めに
        } catch (RuntimeException e) {
            reply.writeInt(FAIL);
            return true;
        } finally {
            Binder.restoreCallingIdentity(id);
        }
        int k = 0;
        for (ContactPick.Cand c : got) if (!Words.nameOnly(c.name).isEmpty() && k < max) k++;
        reply.writeInt(k);
        int n = 0;
        for (ContactPick.Cand c : got) {
            String name = Words.nameOnly(c.name);   // 名前の無い・番号らしい名前の連絡先は出さない（受け手へ番号を出さない）
            if (name.isEmpty() || n >= k) continue;
            reply.writeString(name);
            reply.writeString(c.number);
            n++;
        }
        return true;
    }
}
