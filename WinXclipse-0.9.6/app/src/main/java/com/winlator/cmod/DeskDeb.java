package com.winlator.cmod;

import org.tukaani.xz.ArrayCache;
import org.tukaani.xz.SingleXZInputStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Read-only, strict subset of deb 2.0. No archive paths, modes, or links reach disk.
 * Run on a worker thread with a finite local source. Caller closes the input.
 */
public final class DeskDeb {
    private DeskDeb() {}

    public static final int MAX_PACKAGE = 4 * 1024 * 1024;
    private static final int MAX_CONTROL = 512 * 1024;
    private static final int MAX_DATA = 16 * 1024 * 1024;
    private static final int MAX_XZ_KIB = 12 * 1024;

    public static final String HELLO_SHA256 =
            "f7b20d304db0f3a18da28eb2000de2b0205eaa340c1d0fecec3b7c50acc932dc";

    /** Trusted choices fixed by the application, never by the page or archive. */
    public static final class Item {
        public static final Item HELLO_COPYRIGHT = new Item("usr/share/doc/hello/copyright", 2264,
                "c3d6d02b6210ec90f78926b2da9509ad4372c22450599a0015f26ee05c07a9c6");
        public static final Item HELLO_ELF = new Item("usr/bin/hello", 68152,
                "a3c5ec7ecb05838e9056e6af768c9a1f271ebb36164fdd2b5611f200145f8784");

        public final String path, sha256;
        public final int bytes;
        private Item(String path, int bytes, String hash) {
            this.path = path;
            this.bytes = bytes;
            this.sha256 = hash;
        }
    }

    /** Metadata is untrusted. Display as plain text only. */
    public static final class Report {
        public final String name, version, architecture, sha256;
        public final int files, contentBytes, packageBytes;
        private Report(Scan scan, String digest, int size) {
            name = scan.fields.get("package");
            version = scan.fields.get("version");
            architecture = scan.fields.get("architecture");
            sha256 = digest;
            files = scan.files;
            contentBytes = scan.contentBytes;
            packageBytes = size;
        }
    }

    /** Examines the complete package and both archives. Does not retain file contents. */
    public static Report inspect(InputStream source) throws IOException {
        return new Scan(null).parse(source);
    }

    /** Rechecks the same in-memory snapshot before decoding. Never launches an item. */
    public static byte[] readPinned(InputStream source, Item item) throws IOException {
        require(item != null, "Missing item");
        Scan scan = new Scan(item);
        Report report = scan.parse(source);
        require("hello".equals(report.name) && "2.10-3".equals(report.version)
                && "arm64".equals(report.architecture), "Unexpected identity");
        require(scan.selected != null && item.sha256.equals(hash(scan.selected, scan.selected.length)),
                "Item mismatch");
        return scan.selected;
    }

    // The XZ decoder memory limit applies per block. Also cap cumulative buffer
    // allocations across many small blocks whose dictionary sizes may be large.
    private static final class XzBudget extends ArrayCache {
        long left = 16L * 1024 * 1024;

        private void charge(long bytes) {
            if (bytes < 0 || bytes > left) throw new BudgetExceeded();
            left -= bytes;
        }

        @Override public byte[] getByteArray(int size, boolean clear) {
            charge(size);
            return super.getByteArray(size, clear);
        }

        @Override public int[] getIntArray(int size, boolean clear) {
            charge(4L * size);
            return super.getIntArray(size, clear);
        }
    }

    private static final class BudgetExceeded extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class Scan {
        final Item item;
        final Map<String, String> fields = new HashMap<>();
        byte[] selected;
        int files, contentBytes;
        Scan(Item item) { this.item = item; }

        Report parse(InputStream source) throws IOException {
            byte[] bytes = new byte[65536];
            int used = 0;
            while (used < MAX_PACKAGE) {
                if (used == bytes.length) bytes = Arrays.copyOf(bytes, bytes.length * 2);
                checkCancelled();
                int n = source.read(bytes, used, bytes.length - used);
                if (n < 0) break;
                require(n > 0, "Stalled input");
                used += n;
            }
            if (used == MAX_PACKAGE) require(source.read() == -1, "Package limit");
            String digest = hash(bytes, used);
            if (item != null) require(HELLO_SHA256.equals(digest), "Package not approved");
            require(used >= 8 && "!<arch>\n".equals(ascii(bytes, 0, 8)), "Invalid ar magic");
            int at = 8;
            for (int i = 0; i < 3; ++i) {
                require(used - at >= 60 && bytes[at + 58] == 96 && bytes[at + 59] == 10,
                        "Invalid ar header");
                String name = ascii(bytes, at, 16).replaceFirst(" +$", "");
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                int length = number(bytes, at + 48, 10, 10, MAX_PACKAGE);
                at += 60;
                require(length <= used - at, "Truncated ar member");
                if (i == 0) {
                    require("debian-binary".equals(name) && length == 4
                            && "2.0\n".equals(ascii(bytes, at, 4)), "Unsupported deb version");
                } else {
                    member(name, bytes, at, length, i == 1);
                }
                at += length;
                if ((length & 1) != 0) require(at < used && bytes[at++] == 10, "Invalid ar padding");
            }
            require(at == used, "Unexpected ar tail");
            return new Report(this, digest, used);
        }

        private void member(String name, byte[] b, int off, int size, boolean control) throws IOException {
            String base = control ? "control.tar" : "data.tar";
            ByteArrayInputStream raw = new ByteArrayInputStream(b, off, size);
            if (name.equals(base)) {
                tar(raw, control);
            } else if (name.equals(base + ".xz")) {
                try (SingleXZInputStream xz = new SingleXZInputStream(raw, MAX_XZ_KIB, true, new XzBudget())) {
                    require(xz.getCheckType() != 0, "Missing XZ integrity check");
                    tar(xz, control);
                    require(raw.available() == 0, "Unexpected XZ tail");
                } catch (BudgetExceeded tooManyBlocks) {
                    throw new IOException("XZ allocation limit", tooManyBlocks);
                }
            } else if (name.equals(base + ".gz")) {
                // Accept one gzip stream without optional header fields. Validate both
                // end position and CRC instead of accepting trailing gzip members.
                require(size >= 18 && u32(b, off) == 0x00088b1fL, "Unsupported gzip header");
                Inflater inflater = new Inflater(true);
                try {
                    CRC32 crc = new CRC32();
                    ByteArrayInputStream payload = new ByteArrayInputStream(b, off + 10, size - 10);
                    try (CheckedInputStream gzip = new CheckedInputStream(
                            new InflaterInputStream(payload, inflater, 8192), crc)) {
                        tar(gzip, control);
                        require(inflater.finished() && inflater.getBytesRead() == size - 18
                                && u32(b, off + size - 8) == crc.getValue()
                                && u32(b, off + size - 4) == inflater.getBytesWritten(),
                                "Invalid gzip trailer");
                    }
                } finally {
                    inflater.end();
                }
            } else {
                throw new IOException("Unexpected member or unsupported compression");
            }
        }

        private void tar(InputStream in, boolean control) throws IOException {
            int remaining = control ? MAX_CONTROL : MAX_DATA;
            int count = 0;
            int zeroBlocks = 0;
            byte[] h = new byte[512], scratch = new byte[8192];
            Set<String> seen = new HashSet<>(), regular = new HashSet<>(), parents = new HashSet<>();
            for (;;) {
                checkCancelled();
                int first = in.read(h, 0, h.length);
                if (first == -1) break;
                require(first > 0 && remaining >= 512, "Expanded archive limit");
                readFully(in, h, first, h.length - first);
                remaining -= 512;
                if (zero(h, 0, 512)) {
                    ++zeroBlocks;
                    continue;
                }
                require(zeroBlocks == 0 && ++count <= 1024, "Tar entry limit or tail");
                int checksum = 0;
                for (int j = 0; j < 512; j++) checksum += j >= 148 && j < 156 ? 32 : (h[j] & 255);
                require(number(h, 148, 8, 8, 131072) == checksum, "Invalid tar checksum");
                String format = ascii(h, 257, 8);
                require(("ustar\00000".equals(format) || "ustar  \0".equals(format))
                        && zero(h, 345, 167) && zero(h, 157, 100), "Unsupported tar extension");
                boolean directory = h[156] == '5';
                require(directory || h[156] == '0' || h[156] == 0, "Unsupported tar type");
                String path = path(h, directory);
                require(seen.add(path), "Duplicate tar entry");
                for (int j = path.indexOf('/'); j >= 0; j = path.indexOf('/', j + 1)) {
                    String parent = path.substring(0, j);
                    require(!regular.contains(parent), "File used as directory");
                    parents.add(parent);
                }
                if (!directory) {
                    require(!parents.contains(path), "Directory used as file");
                    regular.add(path);
                }
                int length = number(h, 124, 12, 8, remaining);
                int padding = (-length) & 511;
                require(length + padding <= remaining, "Expanded archive limit");
                remaining -= length + padding;
                if (directory) {
                    require(length == 0 && (!control || path.isEmpty()), "Invalid directory");
                    continue;
                }
                if (control) {
                    require(path.matches("control|md5sums|conffiles|shlibs|symbols"),
                            "Scripts or unknown control members are unsupported");
                } else {
                    ++files;
                    contentBytes += length;
                }
                if (control && path.equals("control")) {
                    require(length <= 65536, "Metadata limit");
                    byte[] data = new byte[length];
                    readFully(in, data, 0, length);
                    metadata(data);
                } else if (!control && item != null && path.equals(item.path)) {
                    require(length == item.bytes, "Item length mismatch");
                    selected = new byte[length];
                    readFully(in, selected, 0, length);
                } else {
                    while (length > 0) {
                        int n = Math.min(length, scratch.length);
                        readFully(in, scratch, 0, n);
                        length -= n;
                    }
                }
                readFully(in, scratch, 0, padding);
                require(zero(scratch, 0, padding), "Invalid tar padding");
            }
            require(zeroBlocks >= 2, "Missing tar terminator");
            require(control ? !fields.isEmpty() : files > 0, "Missing package content");
        }

        private void metadata(byte[] data) throws IOException {
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString();
            require(!text.contains("\0") && !text.contains("\r"), "Invalid control text");
            String last = null;
            for (String line : text.split("\n")) {
                if (line.startsWith(" ") || line.startsWith("\t")) {
                    require(last != null && !last.matches("package|architecture|version"),
                            "Invalid continuation");
                    continue;
                }
                int colon = line.indexOf(':');
                require(colon > 0 && colon <= 64, "Invalid control field");
                last = line.substring(0, colon).toLowerCase(Locale.ROOT);
                require(last.matches("[a-z0-9-]+") && fields.size() < 128
                        && fields.put(last, line.substring(colon + 1).trim()) == null,
                        "Invalid or duplicate control field");
            }
            String name = fields.get("package"), version = fields.get("version");
            String arch = fields.get("architecture");
            require(name != null && name.matches("[a-z0-9][a-z0-9+.-]{1,127}")
                    && version != null && version.matches("[0-9][A-Za-z0-9.:+~-]{0,127}")
                    && ("arm64".equals(arch) || "all".equals(arch)), "Unsupported identity");
        }
    }

    private static String path(byte[] h, boolean dir) throws IOException {
        int end = 0;
        while (end < 100 && h[end] != 0) end++;
        require(end > 0 && zero(h, end, 100 - end), "Invalid tar name");
        String p = ascii(h, 0, end);
        if (dir && (p.equals("./") || p.equals("."))) return "";
        if (p.startsWith("./")) p = p.substring(2);
        if (dir && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        String[] parts = p.split("/", -1);
        require(parts.length <= 16, "Path depth limit");
        for (String part : parts) {
            require(part.matches("[A-Za-z0-9+_@.-]+") && !part.equals(".") && !part.equals(".."),
                    "Unsafe tar path");
        }
        return p;
    }

    private static int number(byte[] bytes, int at, int length, int radix, int max) throws IOException {
        int end = at + length, value = 0;
        while (at < end && bytes[at] == 32) ++at;
        int first = at;
        while (at < end && bytes[at] >= '0' && bytes[at] < '0' + radix) {
            value = value * radix + (bytes[at++] - '0');
            require(value <= max, "Numeric limit");
        }
        require(first < at, "Missing number");
        while (at < end) {
            require(bytes[at] == 32 || (radix == 8 && bytes[at] == 0), "Invalid number");
            ++at;
        }
        return value;
    }

    private static long u32(byte[] bytes, int off) {
        long result = 0;
        for (int i = 3; i >= 0; i--) result = (result << 8) | (bytes[off + i] & 255L);
        return result;
    }

    private static String hash(byte[] bytes, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, length);
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest.digest()) {
                out.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String ascii(byte[] b, int off, int n) {
        return new String(b, off, n, StandardCharsets.US_ASCII);
    }

    private static boolean zero(byte[] b, int off, int n) {
        for (int i = 0; i < n; ++i) if (b[off + i] != 0) return false;
        return true;
    }

    private static void readFully(InputStream in, byte[] b, int off, int length) throws IOException {
        while (length > 0) {
            checkCancelled();
            int n = in.read(b, off, length);
            require(n > 0, "Truncated tar");
            off += n;
            length -= n;
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
    }

    private static void require(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }
}
