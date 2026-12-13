package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manually selected Debian GNU Hello 2.10-3 (arm64). No installer, shell or public page API.
 * Preparation reads a finite local stream. Run only on a worker after a native user action.
 * A process has WinDeck's UID and permissions. Treat every other revision as unapproved.
 */
public final class DeskDebRun {
    private DeskDebRun() {}
    static String packageDigest() { return PACKAGE_SHA; }
    private static final String PACKAGE_SHA =
            "f7b20d304db0f3a18da28eb2000de2b0205eaa340c1d0fecec3b7c50acc932dc";
    private static final String ELF_SHA =
            "a3c5ec7ecb05838e9056e6af768c9a1f271ebb36164fdd2b5611f200145f8784";
    private static final String ZIP_SHA =
            "c0e3a7ae98db0f0e85002a3ecc1e3edc7be8b75543ec022b3df5b6bd5354c275";
    private static final String LOADER = "ld-musl-aarch64.so.1";
    // The application's DT_NEEDED entry. This file is a three-function DSO, never executed as a loader.
    private static final String ABI = "ld-linux-aarch64.so.1";
    private static final String APP = "hello";
    private static final String ASSET = "wdhello-1.zip";
    private static final byte[] EXPECTED = "Hello, world!\n".getBytes(StandardCharsets.US_ASCII);
    private static final Semaphore SLOT = new Semaphore(1);
    private static final int PACKAGE_BYTES = 52308;
    private static final int LIMIT_MS = 5000;

    /** UI hint only. No authorization or execution occurs here. */
    public static boolean supports(DeskDeb.Report r) {
        return r != null && PACKAGE_SHA.equals(r.sha256) && r.packageBytes == PACKAGE_BYTES
                && "arm64".equals(r.architecture) && "hello".equals(r.name) && "2.10-3".equals(r.version);
    }

    /** The caller owns the stream. No external path is retained or reopened. */
    public static Job prepare(InputStream selected) throws IOException {
        if (selected == null) throw new IOException("Choose a Debian package.");
        byte[] snapshot = exact(selected, PACKAGE_BYTES);
        verify(snapshot, PACKAGE_SHA);
        byte[] image = DeskDeb.readPinned(new ByteArrayInputStream(snapshot), DeskDeb.Item.HELLO_ELF);
        if (image.length != 68152) throw new IOException("Incorrect executable length.");
        verify(image, ELF_SHA);
        return new Job(image);
    }

    public enum State { READY, VERIFYING, STARTING, RUNNING, FINISHED, CANCELLED }
    public enum Code { OK, CANCELLED, USED, BUSY, ARCH, RUNTIME, START, TIMEOUT, OUTPUT, EXIT, CLEANUP }

    public static final class Result {
        public final Code code;
        public final int exitCode;
        public final String output;
        public final long elapsedMs;
        private Result(Code status, int rc, String text, long start) {
            code = status; exitCode = rc; output = status == Code.OK ? text : "";
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
        public boolean ok() { return code == Code.OK; }
        public String diagnostic() {
            return "Debian hello 2.10-3 arm64 code=" + code + " rc=" + exitCode +
                    " bytes=" + output.length() + " ms=" + elapsedMs;
        }
    }

    public static final class Job {
        private final byte[] image;
        private volatile State state = State.READY;
        private volatile boolean cancelled;
        private volatile Process live;
        private Job(byte[] elf) { image = elf; }
        public State state() { return state; }
        public void cancel() {
            Process p;
            synchronized (this) {
                if (state == State.FINISHED || cancelled) return;
                cancelled = true;
                state = State.CANCELLED;
                p = live;
            }
            if (p != null) stop(p);
        }
        private synchronized void step(State value) throws IOException {
            if (cancelled) throw new IOException("Cancelled.");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            state = value;
        }
        /** Use once, on a worker. An actionable download still requires explicit confirmation. */
        public Result run(Context context) {
            final long start = System.nanoTime();
            synchronized (this) {
                if (cancelled) return new Result(Code.CANCELLED, -1, "", start);
                if (state != State.READY) return new Result(Code.USED, -1, "", start);
                state = State.VERIFYING;
            }
            boolean held = SLOT.tryAcquire();
            Path dir = null;
            Process p = null;
            Code code = Code.RUNTIME;
            String out = "";
            int rc = -1;
            try {
                if (!held) code = Code.BUSY;
                else if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a")) code = Code.ARCH;
                else {
                    step(State.VERIFYING);
                    byte[] zip;
                    try (InputStream in = context.getAssets().open(ASSET)) {
                        zip = exact(in, 418601);
                    }
                    verify(zip, ZIP_SHA);
                    Path parent = context.getNoBackupFilesDir().toPath();
                    if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
                    dir = Files.createTempDirectory(parent, "wdhello-");
                    Os.chmod(dir.toString(), 0700);
                    try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
                        unpack(z, dir, LOADER, 723480,
                                "a965363d0cb99ab9b28f4c51ee6bb64162b4e204f0d20efda72541a2e4147a5e", 0500);
                        unpack(z, dir, ABI, 4232,
                                "cbcd10c028829653160ee23f6111c79ca20f83185990f799b6aa44e3f651e2b0", 0400);
                        if (z.getNextEntry() != null) throw new IOException();
                    }
                    stage(dir, APP, image, ELF_SHA, 0400);
                    File cwd = dir.toFile();
                    // This pinned musl loader advances the initial stack past its own
                    // arguments. Consume four pointers (ld, option, path, --), not
                    // three. AArch64 requires SP aligned to 16 at the ELF entry point.
                    // Redmi Pad SE: three produced BUS_ADRALN at hello+0x1990 (ldr [sp]).
                    ProcessBuilder pb = new ProcessBuilder(dir.resolve(LOADER).toString(),
                            "--library-path", ".", "--", "./hello");
                    pb.directory(cwd);
                    pb.environment().clear();
                    pb.environment().put("HOME", cwd.getAbsolutePath());
                    pb.environment().put("LANG", "C");
                    pb.environment().put("LC_ALL", "C");
                    pb.redirectErrorStream(true);
                    step(State.STARTING);
                    code = Code.START;
                    p = pb.start();
                    live = p;
                    step(State.RUNNING);
                    p.getOutputStream().close();
                    if (!p.waitFor(LIMIT_MS, TimeUnit.MILLISECONDS)) code = Code.TIMEOUT;
                    else if ((rc = p.exitValue()) != 0) code = Code.EXIT;
                    else {
                        code = Code.OUTPUT;
                        try (InputStream in = p.getInputStream()) {
                            byte[] bytes = exact(in, EXPECTED.length);
                            if (MessageDigest.isEqual(bytes, EXPECTED)) {
                                out = new String(bytes, StandardCharsets.US_ASCII);
                                code = Code.OK;
                            }
                        }
                    }
                }
            } catch (InterruptedException | InterruptedIOException interrupted) {
                Thread.currentThread().interrupt();
                code = Code.CANCELLED;
            } catch (Exception failure) {
                // Keep failures local. Never send raw log text or file paths to a renderer.
                if (code == Code.OK) code = Code.OUTPUT;
            } finally {
                if (p != null) {
                    stop(p);
                    try { p.getInputStream().close(); } catch (IOException ignored) {}
                    try { p.getErrorStream().close(); } catch (IOException ignored) {}
                    try { p.getOutputStream().close(); } catch (IOException ignored) {}
                }
                live = null;
                if (dir != null && !clean(dir)) code = Code.CLEANUP;
                if (held) SLOT.release();
                synchronized (this) {
                    if (cancelled || code == Code.CANCELLED) {
                        code = Code.CANCELLED; cancelled = true; state = State.CANCELLED;
                    } else state = State.FINISHED;
                }
            }
            return new Result(code, rc, out, start);
        }
    }

    private static void stop(Process p) {
        try { if (p.isAlive()) p.destroyForcibly(); } catch (RuntimeException ignored) {}
    }
    private static boolean clean(Path dir) {
        boolean ok = true;
        for (String name : new String[]{APP, ABI, LOADER, ""}) {
            try { Files.deleteIfExists(name.isEmpty() ? dir : dir.resolve(name)); }
            catch (Exception failure) { ok = false; }
        }
        return ok;
    }
    private static byte[] exact(InputStream in, int size) throws IOException {
        byte[] bytes = new byte[size];
        int offset = 0;
        while (offset < size) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = in.read(bytes, offset, size - offset);
            if (n <= 0 || n > size - offset) throw new IOException("Unexpected input size.");
            offset += n;
        }
        if (in.read() != -1) throw new IOException("Unexpected trailing data.");
        return bytes;
    }
    private static void verify(byte[] data, String hex) throws IOException {
        final byte[] hash;
        try { hash = MessageDigest.getInstance("SHA-256").digest(data); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        int diff = 0;
        for (int i = 0; i < hash.length; i++) {
            int b = (Character.digit(hex.charAt(2*i),16)<<4) | Character.digit(hex.charAt(2*i+1),16);
            diff |= b ^ (hash[i] & 255);
        }
        if (diff != 0) throw new IOException("This exact file has not been approved.");
    }
    private static void unpack(ZipInputStream z, Path dir, String name, int size, String hash, int mode)
            throws Exception {
        ZipEntry e = z.getNextEntry();
        if (e == null || !name.equals(e.getName()) || e.isDirectory()) throw new IOException();
        stage(dir, name, exact(z, size), hash, mode);
        z.closeEntry();
    }
    private static void stage(Path dir, String name, byte[] bytes, String hash, int mode) throws Exception {
        verify(bytes, hash);
        Path file = dir.resolve(name);
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        Os.chmod(file.toString(), mode);
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            verify(exact(in, bytes.length), hash);
        }
    }
}
