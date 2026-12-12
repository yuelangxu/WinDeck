package com.winlator.cmod;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.*;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.net.ssl.HttpsURLConnection;

/** Blocking operations. Run on a worker and marshal progress to the main thread. */
public final class DeckFiles {
    private DeckFiles() {}

    private static final long MIB = 1L << 20;
    private static final long INPUT_LIMIT = 12_288 * MIB, OUTPUT_LIMIT = 32_768 * MIB;
    private static final int ENTRY_LIMIT = 80_000, DEPTH_LIMIT = 32;
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} _.+\\-\\[\\]]+");
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)(?:con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]) *(?:\\..*)?");

    private static final class Game {
        final String title, name, url, sha256;
        final long size;
        Game(String title, String name, String release, long size, String hash) {
            this.title = title;
            this.name = name;
            this.url = "https://github.com/" + release;
            this.sha256 = hash;
            this.size = size;
        }
    }

    private static Game game(String id) throws IOException {
        if ("powder".equals(id)) return new Game("The Powder Toy", "Powder.exe",
                "The-Powder-Toy/The-Powder-Toy/releases/download/v100.1.400/powder-v100.1.400-x86_64-windows-mingw.exe",
                8690342, "df32b616b31dabae10b82028731ebdfd6867c872198b81f29d418cbafbf460c3");
        if ("armagetron".equals(id)) return new Game("Armagetron Advanced", "Setup.exe",
                "ArmagetronAd/armagetronad/releases/download/v0.2.9.3.1/armagetronad-0.2.9.3.1.win32.exe",
                2968326, "c4124711021fd421f32e12ae963132ff0a48e90c92df3a426d44c2678ef14f32");
        if ("lix".equals(id)) return new Game("Lix", "Lix.zip",
                "SimonN/LixD/releases/download/v0.10.36/lix-0.10.36-win64.zip",
                25470446, "a2c5e369e78b315e9055068ce91e778ea4276a2cce6311caf26356c6f6b4c31d");
        if ("notepad".equals(id)) return new Game("Notepad++", "Notepad++.zip",
                "notepad-plus-plus/notepad-plus-plus/releases/download/v8.9.9.1/npp.8.9.9.1.portable.x64.zip",
                8369720, "cbcefa34677e10fe6dd19802f7d6b3b9860cd6de62afeaae7680e09c51b47779");
        if ("7zip".equals(id)) return new Game("7-Zip", "Setup.exe",
                "ip7z/7zip/releases/download/26.06/7z2606-x64.exe",
                1659704, "9b697f65ecc2d9b0152f5ee96d72dde522a7827690349d9307935dacf40f42ec");
        if ("jpegview".equals(id)) return new Game("JPEGView", "JPEGView.zip",
                "sylikc/jpegview/releases/download/v1.3.46/JPEGView_1.3.46.zip",
                8999867, "ba71d5983b6c9e2dc55abbec0da53be54e67cf3251d6e9d2d8be82fe7d85bbe5");
        throw new IOException("Unknown catalog item.");
    }

    /** Supply either a SAF document URI or a catalog key. The returned directory is ready to scan. */
    public static File install(Context context, Uri input, String download,
                               Consumer<String> progress) throws IOException {
        Consumer<String> report = progress == null ? ignored -> {} : progress;
        File staging = null;
        try {
            Game g = input == null ? game(download) : null;
            String name = g == null ? displayName(context.getContentResolver(), input) : g.name;
            boolean zip = endsWith(name, ".zip");
            if (!zip && !endsWith(name, ".exe")) throw new IOException("Choose an EXE or ZIP file.");
            String title = g == null ? name.substring(0, name.length() - 4).trim() : g.title;
            if (!safe(name) || !safe(title)) throw new IOException("Rename the file using simple letters, numbers, spaces or dashes.");

            File base = context.getFilesDir().getCanonicalFile();
            File library = new File(base, "Library");
            if (!library.mkdir() && !Files.isDirectory(library.toPath(), NO_LINKS))
                throw new IOException("The library is unavailable.");
            staging = Files.createTempDirectory(base.toPath(), ".deck-").toFile();
            File folder = new File(staging, "Game");
            if (!folder.mkdir()) throw new IOException("Could not prepare storage.");
            File payload = zip ? new File(staging, "package.zip") : new File(folder, name);
            if (g != null) {
                report.accept("Connecting to GitHub…");
                fetch(g, payload, report);
            } else {
                report.accept("Copying " + name + "…");
                try (InputStream src = context.getContentResolver().openInputStream(input)) {
                    if (src == null) throw new IOException("The selected document is unavailable.");
                    new Transfer(payload, report, "Copied", INPUT_LIMIT).write(src, payload, null, 0);
                }
            }
            if (zip) {
                report.accept("Extracting files…");
                unpack(payload, folder, report);
                // Only select components from known, hash-verified downloads. Preserve all SAF inputs.
                if (g != null && "notepad".equals(download)) remove(new File(folder, "updater"));
                if (g != null && "jpegview".equals(download)) folder = new File(folder, "JPEGView64");
            }
            report.accept("Checking Windows programs…");
            if (programs(folder).isEmpty()) throw new IOException("No valid x86 or x64 Windows EXE found.");
            return publish(folder, library, title);
        } catch (SecurityException | IllegalArgumentException e) {
            throw new IOException("The file cannot be read. Check its name, format and access permissions.", e);
        } finally {
            if (staging != null) remove(staging);
        }
    }

    private static String displayName(ContentResolver resolver, Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new IOException("Choose a file with the system picker.");
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && !c.isNull(i)) return c.getString(i);
            }
        }
        throw new IOException("The selected document has no filename.");
    }

    static String turnip(Context owner, Consumer<String> progress) throws IOException {
        final String label="Mesa Turnip 26.3.1", version="Mesa 26.3.1";
        final String libHash="95b68b3c3b4002de7ce50a910cf2e40116434994e3dc7a63e5554a0f32788e2e";
        com.winlator.cmod.contents.XclipseDriverManager manager=new com.winlator.cmod.contents.XclipseDriverManager(owner);
        String installed=manager.findExactInstalledDriverId(label,version,libHash);
        if(!installed.isEmpty())return installed;
        File temp=new File(owner.getCacheDir(),"turnip-"+java.util.UUID.randomUUID()+".zip");
        try {
            fetch(new Game(label,"driver.zip","TomerGamerTV/adreno-vulkan-drivers/releases/download/drivers-2026-11-24-r2/turnip-26.3.1.zip",
                    3186634,"82304941a888888f2795c61fb1162d5833b4a12a071db7fda88d18b2612c500c"),temp,progress);
            String result=manager.installVerifiedDriver(Uri.fromFile(temp),null,label,version,libHash);
            if(result.isEmpty())throw new IOException("Driver validation failed.");
            return result;
        } finally { temp.delete(); }
    }
    private static void fetch(Game g, File target, Consumer<String> progress) throws IOException {
        URL url = new URL(g.url);
        long deadline = System.nanoTime() + 300_000_000_000L;
        for (int redirects = 0; redirects <= 5; redirects++) {
            String host = url.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null ||
                    (url.getPort() != -1 && url.getPort() != 443) ||
                    !("github.com".equals(host) || host.endsWith(".githubusercontent.com")))
                throw new IOException("Unexpected GitHub download address.");
            HttpsURLConnection c = (HttpsURLConnection) url.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "WinDeck/1.0");
            c.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = c.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = c.getHeaderField("Location");
                    if (location == null) throw new IOException("GitHub sent an empty redirect.");
                    url = new URL(url, location);
                    continue;
                }
                if (status != 200) throw new IOException("GitHub returned HTTP " + status + ".");
                MessageDigest hash;
                try { hash = MessageDigest.getInstance("SHA-256"); }
                catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 is unavailable.", e); }
                try (InputStream in = c.getInputStream()) {
                    new Transfer(target, progress, "Downloaded", g.size).write(in, target, hash, deadline);
                }
                progress.accept("Verifying SHA-256…");
                StringBuilder hex = new StringBuilder(64);
                for (byte b : hash.digest()) hex.append(Character.forDigit((b >>> 4) & 15, 16))
                                               .append(Character.forDigit(b & 15, 16));
                if (target.length() != g.size || !g.sha256.contentEquals(hex))
                    throw new IOException("Download verification failed. Nothing was installed.");
                return;
            } finally { c.disconnect(); }
        }
        throw new IOException("Too many GitHub redirects.");
    }

    /** Count actual bytes, including streams whose Content-Length or ZIP sizes are absent. */
    private static final class Transfer {
        final byte[] buffer = new byte[131072];
        final File disk;
        final Consumer<String> progress;
        final String verb;
        final long limit;
        long total, nextSpaceCheck, lastUpdate;
        Transfer(File disk, Consumer<String> progress, String verb, long limit) {
            this.disk = disk.getParentFile();
            this.progress = progress;
            this.verb = verb;
            this.limit = limit;
        }

        void write(InputStream in, File target, MessageDigest hash, long deadline) throws IOException {
            try (OutputStream out = Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW)) {
                int n;
                while ((n = in.read(buffer)) != -1) {
                    long now = System.nanoTime();
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Import interrupted.");
                    if (deadline != 0 && now - deadline > 0) throw new InterruptedIOException("Download timed out.");
                    total += n;
                    if (total > limit) throw new IOException("This package exceeds the size or compression limit.");
                    if (total >= nextSpaceCheck) {
                        if (disk.getUsableSpace() < 256 * MIB) throw new IOException("Free more storage before importing.");
                        nextSpaceCheck = total + 16 * MIB;
                    }
                    out.write(buffer, 0, n);
                    if (hash != null) hash.update(buffer, 0, n);
                    if (now - lastUpdate > 300_000_000L) {
                        progress.accept(String.format(Locale.ROOT, "%s %.1f MiB", verb, total / (double) MIB));
                        lastUpdate = now;
                    }
                }
            }
        }
    }

    private static void unpack(File archive, File folder, Consumer<String> progress) throws IOException {
        int expected = zipEntries(archive);
        long limit = Math.min(OUTPUT_LIMIT, Math.max(64 * MIB, 250 * archive.length()));
        Transfer transfer = new Transfer(folder, progress, "Extracted", limit);
        String root = folder.getCanonicalPath() + File.separator;
        Set<String> names = new HashSet<>();
        int count = 0;
        // Never restore archive permissions, device nodes, or symbolic links. Only create regular files.
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; in.closeEntry()) {
                if (++count > ENTRY_LIMIT) throw new IOException("Too many files in this ZIP.");
                String path = e.getName();
                if (e.isDirectory()) path = path.substring(0, path.length() - 1);
                if (path.length() > 768) throw new IOException("A ZIP path is too long.");
                String[] parts = path.split("/", -1);
                if (parts.length > DEPTH_LIMIT) throw new IOException("Too many nested folders.");
                for (String part : parts)
                    if (!safe(part)) throw new IOException("Unsafe or unsupported ZIP filename.");
                File dest = new File(folder, path);
                if (!dest.getCanonicalPath().startsWith(root) || !names.add(path.toLowerCase(Locale.ROOT)))
                    throw new IOException("Unsafe or duplicate ZIP path.");
                File parent = e.isDirectory() ? dest : dest.getParentFile();
                if (!parent.mkdirs() && !Files.isDirectory(parent.toPath(), NO_LINKS))
                    throw new IOException("Conflicting ZIP file and folder names.");
                if (e.isDirectory()) {
                    if (in.read() != -1) throw new IOException("Unexpected directory data in ZIP.");
                } else {
                    if (e.getSize() > limit - transfer.total) throw new IOException("This ZIP is too large.");
                    transfer.write(in, dest, null, 0);
                }
            }
        }
        if (count == 0 || (expected != 0xffff && expected != count))
            throw new IOException("Empty or incomplete ZIP.");
    }

    // ZipInputStream alone can silently accept a truncated archive after the last complete entry.
    private static int zipEntries(File archive) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(archive, "r")) {
            int size = (int) Math.min(in.length(), 65535 + 22);
            ByteBuffer tail = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
            in.seek(in.length() - size);
            in.readFully(tail.array());
            for (int i = size - 22; i >= 0; i--) {
                if (tail.getInt(i) == 0x06054b50 && i + 22 + (tail.getShort(i + 20) & 0xffff) == size
                        && tail.getInt(i + 4) == 0 && tail.getShort(i + 8) == tail.getShort(i + 10))
                    return tail.getShort(i + 10) & 0xffff;
            }
        }
        throw new IOException("Incomplete or multi-part ZIP.");
    }

    private static synchronized File publish(File folder, File library, String title) throws IOException {
        for (int n = 1; n <= 10000; n++) {
            File dest = new File(library, n == 1 ? title : title + " " + n);
            if (Files.exists(dest.toPath(), NO_LINKS)) continue;
            Files.move(folder.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return dest;
        }
        throw new IOException("Too many copies of this program.");
    }

    private static void remove(File f) {
        if (Files.isDirectory(f.toPath(), NO_LINKS)) {
            File[] children = f.listFiles();
            if (children != null) for (File child : children) remove(child);
        }
        f.delete();
    }

    private static boolean safe(String s) {
        return s != null && !s.isEmpty() && s.length() <= 200 && s.getBytes(StandardCharsets.UTF_8).length <= 230
                && !s.startsWith(".") && !s.startsWith(" ") && !s.startsWith("-")
                && !s.endsWith(".") && !s.endsWith(" ") && NAME.matcher(s).matches()
                && !DEVICE.matcher(s).matches();
    }

    private static boolean endsWith(String name, String suffix) {
        return name != null && name.regionMatches(true, name.length() - suffix.length(), suffix, 0, suffix.length());
    }

    public static List<File> programs(File folder) {
        List<File> result = new ArrayList<>();
        if (folder == null || !safe(folder.getName()) || !Files.isDirectory(folder.toPath(), NO_LINKS))
            return result;
        Path absolute = folder.getAbsoluteFile().toPath();
        if (!absolute.equals(absolute.normalize())) return result;
        try {
            String root = folder.getCanonicalPath() + File.separator;
            scan(folder, root, 0, new int[]{ENTRY_LIMIT}, result);
        } catch (IOException | SecurityException ignored) { /* No inaccessible paths in the results. */ }
        result.sort(Comparator.comparing(File::getPath, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private static void scan(File dir, String root, int depth, int[] left, List<File> result) throws IOException {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir.toPath())) {
            for (Path p : children) {
                if (--left[0] < 0) break;
                File f = p.toFile();
                if (!safe(f.getName()) || Files.isSymbolicLink(p)) continue;
                if (Files.isDirectory(p, NO_LINKS) && depth + 1 < DEPTH_LIMIT) {
                    if (f.getCanonicalPath().startsWith(root)) scan(f, root, depth + 1, left, result);
                } else if (endsWith(f.getName(), ".exe") && Files.isRegularFile(p, NO_LINKS)
                        && f.getCanonicalPath().startsWith(root) && validPe(f)) {
                    result.add(f);
                }
            }
        } catch (DirectoryIteratorException e) { throw e.getCause(); }
    }

    /** Validate DOS stub, COFF executable flags, CPU, optional header, subsystem and section data. */
    private static boolean validPe(File f) {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long length = in.length();
            if (length < 128 || in.readUnsignedShort() != 0x4d5a) return false;
            in.seek(0x3c);
            long pe = Integer.reverseBytes(in.readInt()) & 0xffffffffL;
            if (pe < 64 || pe > length - 96) return false;
            in.seek(pe);
            ByteBuffer b = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN);
            in.readFully(b.array());
            int cpu = b.getShort(4) & 65535, sections = b.getShort(6) & 65535;
            int optional = b.getShort(20) & 65535, flags = b.getShort(22) & 65535;
            int magic = b.getShort(24) & 65535, subsystem = b.getShort(92) & 65535;
            if (b.getInt(0) != 0x4550 || (flags & 0x2002) != 2 || sections < 1 || sections > 96
                    || !((cpu == 0x14c && magic == 0x10b && optional >= 96)
                      || (cpu == 0x8664 && magic == 0x20b && optional >= 112))
                    || (subsystem != 2 && subsystem != 3)) return false;
            long table = pe + 24 + optional;
            if (table + 40L * sections > length) return false;
            boolean data = false;
            for (int i = 0; i < sections; i++) {
                in.seek(table + i * 40L + 16);
                long bytes = Integer.reverseBytes(in.readInt()) & 0xffffffffL;
                long offset = Integer.reverseBytes(in.readInt()) & 0xffffffffL;
                if (bytes > 0) {
                    if (offset == 0 || offset + bytes > length) return false;
                    data = true;
                }
            }
            return data;
        } catch (IOException | SecurityException e) { return false; }
    }
}

