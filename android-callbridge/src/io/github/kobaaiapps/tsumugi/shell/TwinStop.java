package io.github.kobaaiapps.tsumugi.shell;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.github.kobaaiapps.tsumugi.core.Keep;
import io.github.kobaaiapps.tsumugi.core.ShellTwin;

/**
 * 起きた直後に、自分より古い同じ名前の係（前の Shizuku や前の結びつきの残り）を止める（2026-12-15・実機で2つ同時に生きて
 * 取り合いよけの印を奪い合い、通話を2本同時に録った）。選び方は core/ShellTwin（自分より新しい係は止めない）。
 * 止めた後の後始末（録音アプリの係を戻す等）は既存の仕組み（古い係の終わる時の戻し・印が古くなる・新しい係が外し直す）に任せる。
 */
final class TwinStop {
    private TwinStop() { }

    /** 止める。答え（記録用）: 見つからなければ ""・止めたら「古い係を止めた pid=… …」。 */
    static String run() {
        int self = android.os.Process.myPid();
        String selfCmd = Keep.read(new File("/proc/self/cmdline"));
        long selfStart = ShellTwin.startOf(Keep.read(new File("/proc/self/stat")));
        String[] names = new File("/proc").list();
        if (selfCmd.isEmpty() || selfStart < 0 || names == null) return "";
        List<ShellTwin.Cand> all = new ArrayList<>();
        for (String n : names) {
            if (!n.matches("[0-9]{1,9}")) continue;
            int p = Integer.parseInt(n);
            if (p == self) continue;
            String cmd = Keep.read(new File("/proc/" + p + "/cmdline"));
            if (!ShellTwin.sameName(selfCmd, cmd)) continue;   // 同じ名前の物だけ詳しく読む
            all.add(new ShellTwin.Cand(p, cmd, Keep.read(new File("/proc/" + p + "/stat")), Keep.read(new File("/proc/" + p + "/status"))));
        }
        StringBuilder out = new StringBuilder();
        for (int p : ShellTwin.olderTwins(self, selfCmd, selfStart, android.os.Process.myUid(), all)) {
            String how;
            try {
                android.os.Process.sendSignal(p, 15);   // SIGTERM（終わる時の後始末が走る）
                how = "SIGTERM";
                for (int k = 0; k < 20 && alive(p, all); k++) ShellEnv.sleep(100);   // 2 秒まで
                if (alive(p, all)) {
                    android.os.Process.sendSignal(p, 9);   // SIGKILL
                    how = "SIGKILL";
                    for (int k = 0; k < 10 && alive(p, all); k++) ShellEnv.sleep(100);
                }
                how += alive(p, all) ? "・まだ残っている" : "・止まった";
            } catch (Throwable t) {
                how = "失敗: " + ShellEnv.cause(t);
            }
            if (out.length() > 0) out.append(" / ");
            out.append("古い係を止めた pid=").append(p).append(" ").append(how);
        }
        return out.toString();
    }

    /** その pid が、選んだ時と同じ物（同じ名前・同じ起動の時刻）のままか（pid の使い回しを止めない）。 */
    private static boolean alive(int p, List<ShellTwin.Cand> all) {
        for (ShellTwin.Cand c : all) {
            if (c.pid != p) continue;
            return ShellTwin.sameName(c.cmdline, Keep.read(new File("/proc/" + p + "/cmdline")))
                    && ShellTwin.startOf(c.stat) == ShellTwin.startOf(Keep.read(new File("/proc/" + p + "/stat")));
        }
        return false;
    }
}
