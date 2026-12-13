package com.winlator.cmod.core;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** Diagnostic only. Count Box64's own private files without opening, modifying or logging their names. */
public final class BoxCacheStats {
    private BoxCacheStats() {}
    public static String describe(File files, String home, boolean customFolder, String mode) {
        String status = "boxCache mode=" + ("0".equals(mode) || "1".equals(mode) || "2".equals(mode)
                ? mode : "default");
        if (customFolder || home == null || home.isEmpty()) return status + " custom";
        try {
            Path root = files.toPath().toRealPath();
            Path user = new File(home).toPath();
            if (!user.isAbsolute() || !user.toRealPath().startsWith(root)) return status + " external";
            Path folder = user.resolve(".cache").resolve("box64");
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return status + " absent";
            if (!folder.toRealPath().startsWith(root)) return status + " external";
            long bytes = 0;
            int filesSeen = 0, count = 0;
            boolean partial = false;
            long start = System.nanoTime();
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
                for (Path file : entries) {
                    if (++filesSeen > 512 || System.nanoTime() - start > 20_000_000) {
                        partial = true;
                        break;
                    }
                    if (!file.getFileName().toString().endsWith(".box64")) continue;
                    BasicFileAttributes metadata = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!metadata.isRegularFile()) continue;
                    count++;
                    bytes += metadata.size();
                }
            }
            return status + " files=" + count + " bytes=" + bytes + (partial ? " partial" : "");
        } catch (IOException | RuntimeException ignored) {
            return status + " unavailable";
        }
    }
}
