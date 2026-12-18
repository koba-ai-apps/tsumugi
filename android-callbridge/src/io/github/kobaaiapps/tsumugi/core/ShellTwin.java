package io.github.kobaaiapps.tsumugi.core;

import java.util.ArrayList;
import java.util.List;

/**
 * shell の係（io.github.kobaaiapps.tsumugi:shell）が2つ生きた時（2026-12-15 実機・取り合いよけの印を奪い合った）に、
 * 新しく起きた係が、自分より古い同じ名前の係を選ぶ判定（Android に頼らない部分・/proc の中身の字を受けるだけ）。
 * 自分より新しい（起動の時刻が後の）係は選ばない＝2つが同時に起きても互いに止め合わない。
 */
public final class ShellTwin {
    private ShellTwin() { }

    /** /proc/<pid> を読んだ結果（読めなかった欄は null）。 */
    public static final class Cand {
        public final int pid;
        public final String cmdline;   // /proc/<pid>/cmdline（NUL 区切り）
        public final String stat;      // /proc/<pid>/stat
        public final String status;    // /proc/<pid>/status（Uid の確かめ）

        public Cand(int pid, String cmdline, String stat, String status) {
            this.pid = pid;
            this.cmdline = cmdline;
            this.stat = stat;
            this.status = status;
        }
    }

    /** cmdline の先頭（最初の NUL まで）。無ければ ""。 */
    public static String firstArg(String cmdline) {
        if (cmdline == null) return "";
        int i = cmdline.indexOf('\0');
        return i < 0 ? cmdline : cmdline.substring(0, i);
    }

    /** 2つの cmdline の先頭が同じ名前か（空は同じと見ない）。 */
    public static boolean sameName(String mine, String other) {
        String a = firstArg(mine);
        return !a.isEmpty() && a.equals(firstArg(other));
    }

    /**
     * /proc/<pid>/stat の起動の時刻（22 番目の欄・コマンド名の「)」の後から数える）。読めない・形が違えば -1。
     * RecGuard.startTime と同じ読み方。
     */
    public static long startOf(String stat) {
        if (stat == null) return -1;
        int r = stat.lastIndexOf(')');
        if (r < 0) return -1;
        String[] f = stat.substring(r + 1).trim().split(" ");
        if (f.length < 20 || !f[19].matches("[0-9]{1,18}")) return -1;
        return Long.parseLong(f[19]);
    }

    /**
     * 止める pid を選ぶ（自分以外・同じ名前・同じ uid・起動の時刻が自分より前）。
     * 時刻・uid が読めない物、時刻が同じか後の物は選ばない。
     */
    public static List<Integer> olderTwins(int selfPid, String selfCmd, long selfStart, int selfUid, List<Cand> all) {
        List<Integer> out = new ArrayList<>();
        if (selfStart < 0 || all == null) return out;
        for (Cand c : all) {
            if (c == null || c.pid == selfPid || c.pid < 2) continue;
            if (!sameName(selfCmd, c.cmdline)) continue;
            if (CamOps.procUid(c.status) != selfUid) continue;
            long t = startOf(c.stat);
            if (t < 0 || t >= selfStart) continue;
            out.add(c.pid);
        }
        return out;
    }
}
