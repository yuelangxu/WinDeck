package com.winlator.cmod;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Read-only metadata for a strict AArch64 ELF subset. No loading or execution. */
public final class DeskElf {
    private DeskElf() {}
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    public static final class Report {
        public final String type, interpreter, soname;
        public final List<String> needed;
        public final long entry;
        public final int bytes;
        public final boolean hasDynamic;

        private Report(Parser parser) {
            type = parser.type == 2 ? "ET_EXEC" : "ET_DYN";
            interpreter = parser.interpreter;
            soname = parser.soname;
            needed = Collections.unmodifiableList(new ArrayList<>(parser.needed));
            entry = parser.entry;
            bytes = parser.b.limit();
            hasDynamic = parser.dynamic != null;
        }
    }

    /** Caller retains ownership of this finite input stream. */
    public static Report inspect(InputStream source) throws IOException {
        byte[] data = new byte[16384];
        int used = 0;
        while (used < MAX_BYTES) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
            if (used == data.length) data = Arrays.copyOf(data, used * 2);
            int n = source.read(data, used, data.length - used);
            if (n < 0) break;
            require(n > 0, "Stalled input");
            used += n;
        }
        if (used == MAX_BYTES) require(source.read() == -1, "ELF size limit");
        return new Parser(data, used).parse();
    }

    public static Report inspect(byte[] source) throws IOException {
        require(source != null && source.length <= MAX_BYTES, "ELF size limit");
        return new Parser(source.clone(), source.length).parse();
    }

    private static final class Segment {
        final long va, mem;
        final int off, size, flags;

        Segment(ByteBuffer b, int p) throws IOException {
            long offset = b.getLong(p + 8), length = b.getLong(p + 32);
            range(offset, length, b.limit());
            off = (int) offset;
            size = (int) length;
            va = b.getLong(p + 16);
            mem = b.getLong(p + 40);
            range(va, mem, 1L << 48);
            require(mem <= 64L * 1024 * 1024, "Segment memory limit");
            flags = b.getInt(p + 4);
            require((flags & 3) != 3, "Writable executable segment");
            long align = b.getLong(p + 48);
            require(align >= 0 && (align & (align - 1)) == 0, "Invalid segment alignment");
            if (b.getInt(p) == 1) {
                require(mem >= size && mem > 0, "Invalid load sizes");
                require((va - off) % Math.max(4096L, align) == 0, "Misaligned load");
            }
        }

        boolean covers(long address, long length) {
            return address >= va && address <= va + size && length <= va + size - address;
        }
    }

    private static final class Parser {
        final ByteBuffer b;
        final List<Segment> loads = new ArrayList<>();
        final List<String> needed = new ArrayList<>();
        Segment dynamic, interp;
        int type;
        long entry;
        String interpreter, soname;

        Parser(byte[] data, int length) {
            b = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        }

        int u16(int pos) { return b.getShort(pos) & 65535; }

        Report parse() throws IOException {
            require(b.limit() >= 64 && b.getInt(0) == 0x464c457f && b.get(4) == 2
                    && b.get(5) == 1 && b.get(6) == 1 && b.getInt(20) == 1, "Expected ELF64 LE");
            require((b.get(7) == 0 || b.get(7) == 3) && b.getInt(48) == 0, "Unsupported ABI");
            type = u16(16);
            require((type == 2 || type == 3) && u16(18) == 183, "Unsupported ELF type or machine");
            require(u16(52) == 64 && u16(54) == 56, "Invalid ELF header sizes");
            entry = b.getLong(24);
            long ph = b.getLong(32);
            int count = u16(56);
            require(ph >= 64 && ph % 8 == 0 && count > 0 && count <= 128, "Invalid program headers");
            range(ph, 56L * count, b.limit());
            sections();
            boolean stack = false, code = false;
            for (int i = 0; i < count; ++i) {
                int p = (int) ph + i * 56;
                int tag = b.getInt(p);
                if (tag == 0) continue;
                Segment s = new Segment(b, p);
                switch (tag) {
                    case 1: // PT_LOAD
                        for (Segment previous : loads) {
                            require(previous.va + previous.mem <= s.va, "Unordered or overlapping loads");
                            if (((previous.flags | s.flags) & 3) == 3) {
                                require((previous.va + previous.mem - 1) / 4096 < s.va / 4096,
                                        "Writable executable page");
                            }
                        }
                        loads.add(s);
                        if ((s.flags & 1) != 0 && s.size > 0) code = true;
                        break;
                    case 2: // PT_DYNAMIC
                        require(dynamic == null && s.size >= 16 && s.size <= 8192
                                && s.size % 16 == 0 && s.mem == s.size, "Invalid dynamic segment");
                        dynamic = s;
                        break;
                    case 3: // PT_INTERP
                        require(interp == null && loads.isEmpty() && s.size > 1 && s.size <= 128
                                && s.mem == s.size, "Invalid interpreter segment");
                        interp = s;
                        break;
                    case 0x6474e551: // PT_GNU_STACK
                        require(!stack && (s.flags & 1) == 0, "Duplicate or executable stack");
                        stack = true;
                        break;
                    default: break;
                }
            }
            require(code, "Missing executable load");
            if (entry == 0) {
                require(type == 3 && interp == null, "Missing entry point");
            } else {
                require((entry & 3) == 0, "Unaligned entry point");
                mapped(entry, 4, 1);
            }
            if (interp != null) {
                require(dynamic != null && mapped(interp.va, interp.size, 4) == interp.off,
                        "Invalid interpreter mapping");
                interpreter = string(interp.off, interp.size, true);
                require("/lib/ld-musl-aarch64.so.1".equals(interpreter)
                        || "/lib/ld-linux-aarch64.so.1".equals(interpreter), "Unknown interpreter");
            }
            if (dynamic != null) readDynamic();
            return new Report(this);
        }

        // Section contents are never used to determine the runtime dependencies.
        void sections() throws IOException {
            long sh = b.getLong(40);
            int n = u16(60);
            if (sh == 0) {
                require(n == 0 && u16(62) == 0, "Missing section headers");
                return;
            }
            require(sh >= 64 && sh % 8 == 0 && u16(58) == 64 && n > 0 && n <= 4096
                    && u16(62) < n, "Invalid section table");
            range(sh, 64L * n, b.limit());
            for (int i = 0; i < n; ++i) {
                int p = (int) sh + i * 64;
                long flags = b.getLong(p + 8);
                require((flags & 5) != 5, "Writable executable section");
                long length = b.getLong(p + 32);
                range(b.getLong(p + 16), length, 1L << 48);
                range(b.getLong(p + 24), b.getInt(p + 4) == 8 ? 0 : length, b.limit());
            }
        }

        int mapped(long address, long length, int permissions) throws IOException {
            require(length > 0, "Empty mapping");
            for (Segment s : loads) {
                if (s.covers(address, length) && (s.flags & permissions) == permissions)
                    return s.off + (int) (address - s.va);
            }
            throw new IOException("Unmapped or inaccessible address");
        }

        void readDynamic() throws IOException {
            int at = dynamic.off;
            require(mapped(dynamic.va, dynamic.size, 4) == at && (at & 7) == 0,
                    "Invalid dynamic mapping");
            long strtab = -1, strsz = -1, name = -1;
            List<Long> offsets = new ArrayList<>();
            boolean terminated = false;
            for (int p = at; p < at + dynamic.size; p += 16) {
                long tag = b.getLong(p), value = b.getLong(p + 8);
                require(tag >= 0 && tag <= Integer.MAX_VALUE, "Unsupported dynamic tag");
                if (tag == 0) {
                    require(value == 0, "Invalid dynamic terminator");
                    terminated = true;
                    continue;
                }
                require(!terminated, "Dynamic data after terminator");
                switch ((int) tag) {
                    case 1: // DT_NEEDED
                        require(offsets.size() < 64, "Too many dependencies");
                        offsets.add(value);
                        break;
                    case 5: // DT_STRTAB
                        require(strtab < 0 && value > 0, "Invalid string table");
                        strtab = value;
                        break;
                    case 10: // DT_STRSZ
                        require(strsz < 0 && value > 0 && value <= b.limit(), "Invalid string table size");
                        strsz = value;
                        break;
                    case 14: // DT_SONAME
                        require(name < 0 && value > 0, "Invalid SONAME");
                        name = value;
                        break;
                    case 15: case 29: throw new IOException("RPATH or RUNPATH");
                    case 22: throw new IOException("Text relocations");
                    case 30: require((value & 4) == 0, "Text relocations"); break;
                    case 0x6ffffef9: case 0x6ffffefa: // GNU_LIBLIST, CONFIG
                    case 0x6ffffefb: case 0x6ffffefc: // DEPAUDIT, AUDIT
                    case 0x7ffffffd: case 0x7fffffff: // AUXILIARY, FILTER
                        throw new IOException("Unsupported dynamic load directive");
                    default: break;
                }
            }
            require(terminated && strtab > 0 && strsz > 0, "Incomplete dynamic table");
            int base = mapped(strtab, strsz, 4);
            require(b.get(base) == 0 && b.get(base + (int) strsz - 1) == 0, "Invalid string table");
            for (long offset : offsets) {
                String dependency = library(base, strsz, offset);
                require(!needed.contains(dependency), "Repeated dependency");
                needed.add(dependency);
            }
            if (name >= 0) soname = library(base, strsz, name);
        }

        String library(int base, long size, long offset) throws IOException {
            require(offset > 0 && offset < size, "Invalid library name offset");
            String value = string(base + (int) offset, (int) (size - offset), false);
            require(value.matches("[a-zA-Z0-9_][a-zA-Z0-9._+-]*"), "Invalid library name");
            return value;
        }

        String string(int at, int size, boolean exact) throws IOException {
            int n = 0;
            while (n < size && n <= 127 && b.get(at + n) != 0) ++n;
            require(n > 0 && n <= 127 && n < size && (!exact || n == size - 1), "Invalid string");
            return new String(b.array(), at, n, StandardCharsets.US_ASCII);
        }
    }

    private static void range(long start, long size, long limit) throws IOException {
        require(start >= 0 && start <= limit && size >= 0 && size <= limit - start, "Range out of bounds");
    }

    private static void require(boolean valid, String reason) throws IOException {
        if (!valid) throw new IOException(reason);
    }
}
