package com.winlator.cmod;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Short-lived display metadata for the private Android Apps list. Confined to
 * ANDROID_INDEX, per desktop. No executable, certificate, FD, Activity or
 * validity flag is retained. Launch and import never consult this class.
 */
final class GuestLabels {
    static final int LIMIT = 64;
    static final long AGE_MS = 120_000L;
    static final class Label {
        final String name, packageName;
        Label(String name, String packageName) { this.name = name; this.packageName = packageName; }
    }
    interface Inspect { Label read() throws Exception; }
    private static final class Row {
        final Label label;
        final long at;
        final List<Object> identity;
        Row(Label label, long at, List<Object> identity) {
            this.label = label;
            this.at = at;
            this.identity = identity;
        }
    }
    private final Map<File,Row> rows = new LinkedHashMap<File,Row>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<File,Row> entry) {
            return size() > LIMIT;
        }
    };

    private static void add(Path file, boolean directory, List<Object> identity) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (directory ? !attrs.isDirectory() : !attrs.isRegularFile()) throw new IOException("Invalid guest file.");
        identity.add(file.getFileName().toString());
        // The Windows NIO provider used by the offline tests has no inode key.
        // Creation time is sufficient for a display hint, never for authorizing launch.
        Object inode = attrs.fileKey();
        identity.add(inode != null ? inode : attrs.creationTime());
        identity.add(attrs.size());
        identity.add(attrs.lastModifiedTime());
    }

    private static List<Object> snapshot(File file) throws IOException {
        if (!file.equals(file.getCanonicalFile())) throw new IOException("Invalid guest path.");
        List<Object> identity = new ArrayList<>();
        boolean parts = file.getName().endsWith(".parts");
        add(file.toPath(), parts, identity);
        if (parts) {
            File[] children = file.listFiles();
            if (children == null || children.length < 2 || children.length > 8)
                throw new IOException("Invalid guest resource set.");
            Arrays.sort(children);
            for (File child : children) add(child.toPath(), false, identity);
        }
        return identity;
    }

    Label read(File file, long now, Inspect inspect) throws Exception {
        // Remove before I/O so a broken or concurrently replaced file cannot keep a stale entry.
        Row old = rows.remove(file);
        List<Object> before = snapshot(file);
        if (old != null && now >= old.at && now - old.at < AGE_MS && before.equals(old.identity)) {
            rows.put(file, old);
            return old.label;
        }
        Label label = inspect.read();
        if (!before.equals(snapshot(file))) throw new IOException("Guest package changed during listing.");
        rows.put(file, new Row(label, now, before));
        return label;
    }
}
