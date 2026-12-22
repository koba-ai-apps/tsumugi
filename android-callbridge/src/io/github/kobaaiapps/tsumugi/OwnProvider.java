package io.github.kobaaiapps.tsumugi;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

/** 自分で起こした shell の係（shell/Starter）が binder を渡しに来る口。shell・root からだけ・合い言葉が合う時だけ受け取る（Shell.arrived）。 */
public final class OwnProvider extends ContentProvider {
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != 2000 && uid != 0) throw new SecurityException("shell だけ");
        if (!"own".equals(method) || extras == null) return null;
        Bundle r = new Bundle();
        r.putBoolean("ok", Shell.arrived(arg, extras.getBinder("binder")));
        return r;
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
