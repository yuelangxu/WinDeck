package com.winlator.cmod.space;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/**
 * Worker-only, in-process file picker backend. Never register this object with a WebView.
 * The trusted owner supplies real, isolated roots under its storage lock. No guest path input.
 */
public final class SpaceBridge implements Closeable {
    public enum Area {
        C("C:/users/xuser/Documents/WinDeck Share", "users/xuser/Documents/WinDeck Share"),
        D("D:/WinDeck Share", "WinDeck Share"),
        DOWNLOAD("/storage/emulated/0/Download/WinDeck", "WinDeck"),
        PICTURES("/storage/emulated/0/Pictures/WinDeck", "WinDeck"),
        DEVICE("Android storage/Download/WinDeck", "WinDeck");
        public final String label;
        private final String folder;
        Area(String label, String folder) { this.label = label; this.folder = folder; }
        boolean windows() { return this == C || this == D; }
    }

    public static final long LIMIT = 64L << 20;
    private static final int MAX_ITEMS = 1024;
    private static final Pattern BAD = Pattern.compile(
        "[\\p{Cc}\\p{Cf}\\p{Cs}<>:\"/\\\\|?*%]|(?i)^(?:android|lost\\+found|system volume information|" +
        "con|prn|aux|nul|conin\\$|conout\\$|com[0-9¹²³]|lpt[0-9¹²³]) *(?:\\.|$)");
    private static final Object LOCK = new Object();
    private final Map<Area,Root> roots = new EnumMap<>(Area.class);
    private final Stat stat;
    private boolean closed;

    // Production implementations must check st_nlink == 1 for regular files.
    interface Stat { String identity(Path p, boolean directory) throws IOException; }

    private static final class Root {
        final Path base, dir;
        final String baseId, id;
        Root(Path base, String baseId, Path dir, String id) {
            this.base = base; this.baseId = baseId; this.dir = dir; this.id = id;
        }
    }

    public static final class Entry {
        public final Area area;
        public final String name;
        public final long bytes;
        private final String version;
        private final SpaceBridge owner;

        private Entry(SpaceBridge owner, Area area, String name, long bytes, String version) {
            this.owner = owner; this.area = area; this.name = name;
            this.bytes = bytes; this.version = version;
        }

        public String label() { return area.label + "/" + name; }
    }

    public static final class Receipt {
        public final String destination;
        public final long bytes;
        public final String sha256;
        private Receipt(String destination, long bytes, String sha256) {
            this.destination = destination; this.bytes = bytes; this.sha256 = sha256;
        }
    }

    interface Reader { InputStream open() throws IOException; }
    interface Writer { OutputStream open() throws IOException; }
    interface VerifiedWriter { void verified(); }
    private interface Action { Receipt transfer() throws IOException; }

    /** Keep this in native UI state. Let the user see source, target and size before confirming. */
    public final class Offer {
        public final String source, destination;
        public final long bytes;
        private final long issued = System.nanoTime();
        private Action action;
        private Offer(String source, String destination, long bytes, Action action) {
            this.source = source; this.destination = destination; this.bytes = bytes;
            this.action = action;
        }
        public void cancel() { synchronized (LOCK) { action = null; } }
        /** Invoke once, on the storage worker after explicit approval. A failure consumes it too. */
        public Receipt confirm() throws IOException {
            synchronized (LOCK) {
                Action granted = action;
                action = null;
                if (closed || granted == null || System.nanoTime() - issued > 120_000_000_000L)
                    throw new IOException("Select and approve the file again.");
                return granted.transfer();
            }
        }
    }

    // Only AndroidSpaceFiles or an offline fixture can supply roots. Null means disconnected.
    SpaceBridge(Stat stat, Path driveC, Path library, Path download, Path pictures) throws IOException {
        this(stat, driveC, library, download, pictures, null);
    }
    SpaceBridge(Stat stat, Path driveC, Path library, Path download, Path pictures, Path device) throws IOException {
        this.stat = Objects.requireNonNull(stat);
        synchronized (LOCK) {
            Path[] paths = { driveC, library, download, pictures, device };
            for (int i = 0; i < paths.length; i++) if (paths[i] != null) {
                Path p = paths[i];
                if (!p.isAbsolute() || p.getNameCount() < 2 || !p.normalize().equals(p)) throw invalid();
                checkDirectory(p);
                for (int j = 0; j < i; j++) if (paths[j] != null &&
                    (p.startsWith(paths[j]) || paths[j].startsWith(p) || Files.isSameFile(p, paths[j])))
                    throw invalid();
            }
            for (Area a : Area.values()) {
                Path base = paths[a.ordinal()];
                if (base == null) continue;
                String baseId = stat.identity(base, true);
                Path dir = base.resolve(a.folder);
                // Only create the final share. Never synthesize a drive, Windows profile or mount.
                checkDirectory(dir.getParent());
                if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir);
                checkDirectory(dir);
                String id = stat.identity(dir, true);
                for (Root old : roots.values()) if (id.equals(old.id)) throw invalid();
                roots.put(a, new Root(base, baseId, dir, id));
            }
        }
    }

    public boolean connected(Area area) {
        synchronized (LOCK) { return !closed && roots.containsKey(area); }
    }

    @Override public void close() { synchronized (LOCK) { closed = true; roots.clear(); } }

    private static IOException invalid() { return new IOException("This file or location is unavailable."); }

    static String leaf(String s) throws IOException {
        if (s == null || s.isEmpty() || s.length() > 200 || s.startsWith(".") || s.endsWith(".") ||
            Character.isSpaceChar(s.codePointAt(0)) || Character.isSpaceChar(s.codePointBefore(s.length())) ||
            BAD.matcher(s).find() || !Normalizer.isNormalized(s, Normalizer.Form.NFC) ||
            s.getBytes(StandardCharsets.UTF_8).length > 200) throw invalid();
        return s;
    }

    private static void checkDirectory(Path dir) throws IOException {
        Path p = dir.getRoot();
        for (Path part : dir) {
            p = p.resolve(part);
            if (!Files.isDirectory(p, NOFOLLOW_LINKS)) throw invalid();
        }
        if (!dir.equals(dir.toRealPath())) throw invalid();
    }

    private Path directory(Area a) throws IOException {
        Root r = roots.get(a);
        if (closed || r == null) throw invalid();
        checkDirectory(r.dir);
        if (!r.baseId.equals(stat.identity(r.base, true)) || !r.id.equals(stat.identity(r.dir, true)))
            throw invalid();
        return r.dir;
    }

    private Entry inspect(Area a, Path dir, String name) throws IOException {
        Path p = dir.resolve(leaf(name));
        BasicFileAttributes info = Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!info.isRegularFile() || !p.equals(p.toRealPath())) throw invalid();
        size(info.size());
        return new Entry(this, a, name, info.size(), stat.identity(p, false) + ":" + info.lastModifiedTime());
    }

    public List<Entry> list(Area a) throws IOException {
        synchronized (LOCK) {
            Path dir = directory(a);
            List<Entry> items = new ArrayList<>();
            int n = 0;
            try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
                for (Path child : children) {
                    capacity(++n);
                    try { items.add(inspect(a, dir, child.getFileName().toString())); }
                    catch (IOException unavailable) { /* omit directories, links and unusable entries */ }
                }
            } catch (DirectoryIteratorException e) { throw e.getCause(); }
            directory(a);
            Collections.sort(items, (x,y) -> x.name.compareTo(y.name));
            return Collections.unmodifiableList(items);
        }
    }

    private Path verify(Entry e) throws IOException {
        if (e == null || e.owner != this) throw invalid();
        Path dir = directory(e.area);
        Entry now = inspect(e.area, dir, e.name);
        if (!now.version.equals(e.version) || now.bytes != e.bytes)
            throw new IOException("The file changed. Select it again.");
        return dir.resolve(e.name);
    }

    private static void capacity(int n) throws IOException {
        if (n > MAX_ITEMS) throw new IOException("The share contains too many items.");
    }

    private static void size(long bytes) throws IOException {
        if (bytes < 0 || bytes > LIMIT) throw new IOException("Choose a file up to 64 MiB with a known size.");
    }

    private Path free(Area a, String name) throws IOException {
        Path dir = directory(a);
        Path target = dir.resolve(leaf(name));
        int n = 0;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
            for (Path p : children) {
                capacity(++n);
                if (name.equalsIgnoreCase(Normalizer.normalize(p.getFileName().toString(), Normalizer.Form.NFC)))
                    throw new FileAlreadyExistsException(name);
            }
        } catch (DirectoryIteratorException e) { throw e.getCause(); }
        capacity(n + 1);
        return target;
    }

    /** Only one Windows share and one independently mapped guest share are involved. */
    public Offer copy(Entry entry, Area to) throws IOException {
        synchronized (LOCK) {
            verify(entry);
            if (to == null || entry.area.windows() == to.windows()) throw invalid();
            return incoming(entry.label(), entry.name, entry.bytes, to,
                () -> Files.newInputStream(verify(entry), READ, NOFOLLOW_LINKS), entry);
        }
    }

    // A guest helper is constructed with exactly one root. It never sees a Windows
    // directory. The desktop's normal multi-root instances retain their original policy.
    boolean guestOnly(){
        synchronized(LOCK){return !closed&&roots.size()==1&&roots.containsKey(Area.DOWNLOAD);}
    }
    Offer incoming(String from, String name, long length, Area to, Reader source, Entry local)
            throws IOException {
        synchronized (LOCK) {
            size(length);
            if (local == null && (to == null || !to.windows() && !(guestOnly() && to==Area.DOWNLOAD))) throw invalid();
            free(to, name);
            String dest = to.label + "/" + name;
            return new Offer(from, dest, length, () -> {
                Path target = free(to, name);
                String identity = null;
                try {
                    Receipt receipt;
                    try (InputStream in = source.open();
                         OutputStream out = Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                        identity = stat.identity(target, false);
                        receipt = pump(in, out, length, dest);
                        if (local != null) verify(local);
                    }
                    if (!directory(to).equals(target.getParent()) ||
                        !identity.equals(stat.identity(target, false)) || Files.size(target) != length)
                        throw invalid();
                    return receipt;
                } catch (IOException | RuntimeException e) {
                    // A failed CREATE_NEW must never delete another writer's file.
                    if (identity != null) try {
                        if (directory(to).equals(target.getParent()) && identity.equals(stat.identity(target, false)))
                            Files.delete(target);
                    } catch (IOException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
                    throw e;
                }
            });
        }
    }

    Offer outgoing(Entry entry, String dest, Writer sink) throws IOException {
        synchronized (LOCK) {
            verify(entry);
            if (!entry.area.windows() && !guestOnly()) throw invalid();
            return new Offer(entry.label(), dest, entry.bytes, () -> {
                try (InputStream in = Files.newInputStream(verify(entry), READ, NOFOLLOW_LINKS);
                     OutputStream out = sink.open()) {
                    Receipt receipt = pump(in, out, entry.bytes, dest);
                    verify(entry);
                    if(out instanceof VerifiedWriter)((VerifiedWriter)out).verified();
                    return receipt;
                }
            });
        }
    }

    private static Receipt pump(InputStream in, OutputStream out, long length, String dest) throws IOException {
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        byte[] buf = new byte[32768];
        long count = 0;
        while (count < length) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = in.read(buf, 0, (int)Math.min(buf.length, length - count));
            if (n <= 0) throw new IOException("The source ended early.");
            out.write(buf, 0, n);
            hash.update(buf, 0, n);
            count += n;
        }
        if (in.read() != -1) throw new IOException("The source grew during transfer.");
        out.flush();
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash.digest()) hex.append(Integer.toHexString((b & 255) + 256).substring(1));
        return new Receipt(dest, count, hex.toString());
    }
}
