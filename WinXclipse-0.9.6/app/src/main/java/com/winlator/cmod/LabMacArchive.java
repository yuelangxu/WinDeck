package com.winlator.cmod;

import dev.windeck.mac.Fault;
import dev.windeck.mac.MacApp;
import dev.windeck.mac.Runner;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Single-app ZIP profile. No file extraction. No guest code is run by this reader.
 * Read both ZIP indexes so a missing directory, hidden member or two different paths
 * for the same bytes cannot silently change which executable the user inspects.
 */
final class LabMacArchive {
    static final int MAX_ARCHIVE = 8 * 1024 * 1024;
    static final int MAX_EXPANDED = 8 * 1024 * 1024;
    static final int MAX_PLIST = 128 * 1024;
    private static final String INFO = "Contents/Info.plist";
    private static final String MACOS = "Contents/MacOS/";
    private final byte[] data;
    private final ByteBuffer zip;
    private final TreeMap<Integer, Integer> localHeaders = new TreeMap<>();
    private final Set<String> names = new HashSet<>();
    private String root, executable;
    private byte[] plist, program;
    private int expanded;

    private LabMacArchive(byte[] data) {
        this.data = data;
        zip = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** The caller owns the supplied stream. */
    static MacApp read(InputStream in) throws IOException {
        require(in != null, "Missing archive");
        try {
            return new LabMacArchive(Runner.read(in, MAX_ARCHIVE)).bundle();
        } catch (Fault badInput) {
            throw new IOException("Invalid Mac application archive", badInput);
        }
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }

    private int u16(int p) { return zip.getShort(p) & 0xffff; }
    private int word(int p) { return zip.getInt(p); }

    private MacApp bundle() throws IOException {
        int end = data.length - 22;
        require(end >= 0 && word(end) == 0x06054b50 && u16(end + 20) == 0, "Missing final ZIP directory");
        int count = u16(end + 10);
        require(word(end + 4) == 0 && count == u16(end + 8) && count >= 2 && count <= 5, "Invalid ZIP member count");
        int directory = word(end + 16);
        require(directory >= 0 && directory <= end && word(end + 12) == end - directory, "Invalid ZIP directory");
        int p = directory;
        for (int i = 0; i < count; i++) {
            require(end - p >= 46 && word(p) == 0x02014b50, "Invalid ZIP central header");
            int length = u16(p + 28), extra = u16(p + 30);
            require(length > 0 && length <= 1024 && extra <= 1024 && u16(p + 32) == 0 && u16(p + 34) == 0
                    && end - p - 46 >= length + extra, "Invalid ZIP name or metadata");
            int local = word(p + 42);
            require(local >= 0 && local < directory && localHeaders.put(local, p) == null, "Duplicate or invalid ZIP offset");
            metadata(p + 46 + length, extra);
            p += 46 + length + extra;
        }
        require(p == end, "Unexpected central directory data");
        int cursor = 0;
        for (int header : localHeaders.values()) cursor = member(header, cursor, directory);
        require(cursor == directory && plist != null && program != null, "Expected one app with a plist and executable");
        return MacApp.bundle(relative -> {
            if (INFO.equals(relative)) return new ByteArrayInputStream(plist);
            require(relative.equals(executable), "Missing declared executable");
            return new ByteArrayInputStream(program);
        });
    }

    // Permit common timestamp and owner metadata. No alternate paths, encryption or ZIP64.
    private void metadata(int start, int length) throws IOException {
        int end = start + length;
        while (start < end) {
            require(end - start >= 4, "Invalid ZIP extra field");
            int tag = u16(start), size = u16(start + 2);
            require((tag == 0x5455 || tag == 0x000a || tag == 0x7875) && size <= end - start - 4,
                    "Unsupported ZIP metadata");
            start += 4 + size;
        }
    }

    private static boolean leaf(String name) {
        if (name.isEmpty() || name.length() > 255 || name.endsWith(".") || name.endsWith(" ")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c) || c == '\ufffd' || "/\\:*?\"<>|".indexOf(c) >= 0) return false;
        }
        return true;
    }

    private String relative(int header, int length, int flags) throws IOException {
        String path = ((flags & 0x800) != 0 ? StandardCharsets.UTF_8 : StandardCharsets.US_ASCII)
                .newDecoder().decode(ByteBuffer.wrap(data, header + 46, length)).toString();
        int slash = path.indexOf('/');
        require(slash > 4 && names.add(path), "Missing root or duplicate ZIP path");
        String folder = path.substring(0, slash);
        require(folder.endsWith(".app") && leaf(folder.substring(0, slash - 4)), "Invalid app directory");
        if (root == null) root = folder;
        require(root.equals(folder), "More than one app directory");
        return path.substring(slash + 1);
    }

    private int member(int h, int p, int end) throws IOException {
        int method = u16(h + 10), flags = u16(h + 8), length = u16(h + 28);
        require(u16(h + 6) <= 20 && (method == 0 || method == 8)
                && (flags & ~(method == 8 ? 0x80e : 0x808)) == 0, "Unsupported ZIP encoding");
        String path = relative(h, length, flags);
        boolean directory = path.isEmpty() || path.equals("Contents/") || path.equals(MACOS);
        boolean info = path.equals(INFO);
        int attr = word(h + 38), kind = (attr >>> 16) & 0xf000;
        require((kind == 0 || kind == (directory ? 0x4000 : 0x8000))
                && (attr & 0x408) == 0 && (directory || (attr & 16) == 0), "Unsupported ZIP member type");
        if (!directory && !info) {
            require(executable == null && path.startsWith(MACOS) && leaf(path.substring(MACOS.length())),
                    "Unexpected app member");
            executable = path;
        }
        int packed = word(h + 20), size = word(h + 24);
        require(packed >= 0 && size >= 0 && size <= MAX_EXPANDED - expanded &&
                (directory ? size == 0 : size > 0 && size <= (info ? MAX_PLIST : Runner.MAX_FILE)),
                "Invalid app member size");
        expanded += size;
        require(word(h + 42) == p && end - p >= 30 && word(p) == 0x04034b50 && u16(p + 26) == length,
                "Invalid ZIP local header");
        int extra = u16(p + 28);
        require(extra <= 1024 && end - p - 30 >= length + extra, "Invalid local ZIP metadata");
        metadata(p + 30 + length, extra);
        for (int i = 0; i < length; i++)
            require(data[p + 30 + i] == data[h + 46 + i], "Conflicting ZIP names");
        boolean descriptor = (flags & 8) != 0;
        for (int i = 0; i < 22; i++)
            require(data[p + 4 + i] == (descriptor && i >= 10 ? 0 : data[h + 6 + i]), "Conflicting ZIP headers");
        int offset = p + 30 + length + extra;
        require(packed <= end - offset, "Truncated ZIP data");
        int next = offset + packed;
        if (descriptor) {
            require(end - next >= 16 && word(next) == 0x08074b50 && word(next + 4) == word(h + 16)
                    && word(next + 8) == packed && word(next + 12) == size, "Invalid ZIP data descriptor");
            next += 16;
        }
        byte[] content;
        if (method == 0) {
            require(packed == size, "Invalid stored member length");
            content = new byte[size];
            System.arraycopy(data, offset, content, 0, size);
        } else content = inflate(offset, packed, size);
        CRC32 crc = new CRC32();
        crc.update(content);
        require((int) crc.getValue() == word(h + 16), "Incorrect ZIP checksum");
        if (info) plist = content;
        else if (!directory) program = content;
        return next;
    }

    private byte[] inflate(int offset, int packed, int size) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(data, offset, packed);
            byte[] result = new byte[size];
            byte[] extra = new byte[1];
            int written = 0;
            while (!inflater.finished()) {
                int n = written < size ? inflater.inflate(result, written, size - written) : inflater.inflate(extra);
                require(n <= size - written && (n > 0 || inflater.finished()), "Invalid deflated member length");
                written += n;
            }
            require(written == size && inflater.getRemaining() == 0, "Incorrect deflated ZIP size");
            return result;
        } catch (DataFormatException invalid) {
            throw new IOException("Invalid deflated ZIP data", invalid);
        } finally {
            inflater.end();
        }
    }
}
