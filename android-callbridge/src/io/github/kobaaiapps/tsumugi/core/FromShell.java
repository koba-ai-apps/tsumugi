package io.github.kobaaiapps.tsumugi.core;

/**
 * DUMP の許しで守っている受け口（係からの知らせ・試しの入口）が、本当に shell（2000）か root（0）から来たか（監査 2026-11-23 #5）。
 * DUMP は shell だけの許しではない（機種の特権アプリや、pm grant で DUMP を付けたアプリも持てる）ので、許しに重ねて見る。
 *
 * 見るのは Intent の FLAG_RECEIVER_FROM_SHELL（0x00400000・表には出ていない値）。am broadcast は必ずこれを付け、
 * Android（ActivityManagerService.verifyBroadcastLocked）は送り主が ROOT_UID・SHELL_UID でなければ外す
 * （android11-release・android14-release の元のコードで確かめた 2026-11-24）。
 * BroadcastReceiver.getSentFromUid（34 以上）は使わない: 送り主が setShareIdentityEnabled を付けた時しか値が来ず、am broadcast は付けない
 * ＝shell からの知らせでも INVALID_UID になる（使うと係からの知らせ・試しの入口が全部止まる）。
 */
public final class FromShell {
    private FromShell() { }

    /** Intent.FLAG_RECEIVER_FROM_SHELL（@hide）。 */
    public static final int FLAG = 0x00400000;

    /** Intent の flags（getFlags）が shell・root から送られた印を持つか。 */
    public static boolean ok(int flags) {
        return (flags & FLAG) != 0;
    }
}
