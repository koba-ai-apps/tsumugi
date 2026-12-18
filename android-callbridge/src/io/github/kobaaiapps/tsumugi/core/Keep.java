package io.github.kobaaiapps.tsumugi.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Set;

/**
 * 回線の係（shell）が終わっても残す小さな置き場（0.4b・監査 2026-11-23 #4）。Android に頼らない。
 * 置くのは /data/local/tmp/callbridge-state/ の下（shell だけが読み書きできる: 置き場 0700・ファイル 0600）。
 * 書くのは必ず「同じ置き場の一時ファイルへ書く → 名前を替える」（途中で係が死んでも、半分だけ書けたファイルを読まない）。
 * 中身は小さな字（回数の縛り・印 → 番号の控え）。番号を含む物もあるので、権限を付けてから中身を書く（書いた後に絞らない）。
 * Posix の権限を扱えない所（Windows の試験）では権限は付けずに書く（試験の時だけ）。
 */
public final class Keep {
    private Keep() { }

    /** 置き場を作る（無ければ 0700 で）。作れなければ IOException。 */
    public static File dir(File d) throws IOException {
        if (!d.isDirectory()) {
            Path p = d.toPath();
            try {
                Files.createDirectories(p, PosixFilePermissions.asFileAttribute(EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)));
            } catch (UnsupportedOperationException e) {
                Files.createDirectories(p);
            }
        }
        // 前からある置き場も絞り直す（誰かが広げていても）
        try {
            Files.setPosixFilePermissions(d.toPath(), EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // 試験の時だけ
        }
        return d;
    }

    /** 読む（無い・読めない時は ""）。大きすぎる物（64KB 超）は読まない。 */
    public static String read(File f) {
        try {
            if (!f.isFile() || f.length() > 64 * 1024) return "";
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /** 書く（一時ファイル 0600 → 名前を替える）。置き場は dir() で作っておく。 */
    public static void write(File f, String text) throws IOException {
        Path dst = f.toPath();
        Path dirp = dst.getParent();
        Path tmp;
        Set<PosixFilePermission> rw = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        try {
            tmp = Files.createTempFile(dirp, f.getName() + ".", ".tmp", PosixFilePermissions.asFileAttribute(rw));
        } catch (UnsupportedOperationException e) {
            tmp = Files.createTempFile(dirp, f.getName() + ".", ".tmp");
        }
        try {
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    /** 起動の識別子（Linux の /proc/sys/kernel/random/boot_id）。読めなければ ""（その時は前の起動の記録を信じない）。 */
    public static String bootId(File f) {
        String s = read(f).trim();
        return s.matches("[0-9a-fA-F-]{8,64}") ? s : "";
    }
}
