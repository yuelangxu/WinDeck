package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Worker-thread utility for commands typed by the user in the trusted local UI.
 * This is an app-UID shell, not an isolation boundary. Never expose it to a
 * WebView bridge, downloaded scripts, URL handlers or document previews.
 */
final class DeskLinux {
    private DeskLinux() {}

    private static final String SHA256 =
            "5b64e6ff24110ba9018b0f175668de57ad706b1cf0f1ef47fb31d6688f9a9391";
    private static final int LIMIT = 64 * 1024;
    private static final long TIME_MS = 12_000;
    private static final String APPLETS =
            "[ [[ arch ash awk base64 basename bc bunzip2 bzcat bzip2 cal cat chmod cksum clear cmp " +
            "comm cp cpio cut date dc dd df diff dirname dos2unix du echo egrep env expand expr " +
            "factor false fgrep find fold free getopt grep gunzip gzip hd head hexdump hostname id " +
            "less ln ls lzcat lzma md5sum mkdir mktemp more mv nl nproc od paste printenv printf ps " +
            "pwd readlink realpath rev rm rmdir sed seq sh sha1sum sha256sum sha512sum shuf sleep " +
            "sort split stat strings sum sync tac tail tar tee test time timeout touch tr tree true " +
            "truncate uname unexpand uniq unix2dos unlink unlzma unxz unzip uptime wc which whoami " +
            "xargs xxd xzcat yes zcat";

    // setsid creates a dedicated process group. The trusted wrapper writes its
    // own group number before spawning the command. User text is passed as a
    // separate argv element and is never interpolated into this wrapper.
    private static final String WRAPPER =
            "umask 077\n" +
            "printf 'WD:%s\\n' \"$$\" || exit 125\n" +
            "\"$1\" sh -c \"$2\"\n" +
            "rc=$?\n" +
            "trap '' TERM\n" +
            "kill -TERM \"-$$\" 2>/dev/null\n" +
            "exit \"$rc\"";

    static synchronized String run(Context c, String command, Map<String, File> folders) throws IOException {
        if (command == null || command.trim().isEmpty()) return "";
        if (command.length() > 8192 || command.indexOf('\0') >= 0)
            throw new IOException("Enter up to 8,192 characters without NUL bytes.");
        File root = directory(new File(c.getFilesDir(), "DeskLinux"));
        File bin = directory(new File(root, "bin"));
        File tmp = directory(new File(root, "tmp"));
        File desktop = directory(new File(directory(DeckEngine.library(c)), "Desktop"));
        boolean arm = Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a");
        if (arm && backend != Backend.SYSTEM) install(c, bin);
        Runner runner = new Runner(bin, tmp, desktop);
        if (backend == null) {
            backend = runner.select(arm);
            Log.i(TAG, "selected=" + backend.name() + " (" + backend.label + ")");
        }
        // Never retry a user command. Only the fixed, read-only tests below
        // participate in selection, once per app process.
        ProcessBuilder selected=runner.builder(backend,command);
        selected.directory(folders.get("PWD"));
        for(Map.Entry<String,File> path:folders.entrySet())
            selected.environment().put(path.getKey(),path.getValue().getAbsolutePath());
        return execute(selected, backend == Backend.SESSION,
                "command/" + backend.name(), null);
    }

    private static final String TAG = "DeskLinux";
    private static volatile Backend backend;

    static String implementation() {
        Backend selected = backend;
        return selected == null ? "Linux shell" : selected.label;
    }

    private enum Backend {
        SESSION("BusyBox ash"),
        DIRECT("BusyBox ash"),
        MIXED("Android sh + BusyBox"),
        SYSTEM("Android sh + Toybox");

        final String label;
        Backend(String label) { this.label = label; }
    }

    private static final class Runner {
        final File bin, tmp, desktop;
        final String busybox;
        static final String SYSTEM_SH = "/system/bin/sh";
        static final String CHECK = "printf 'WD:ok\\n' && uname -s";
        static final String EXPECTED = "WD:ok\nLinux\n";

        Runner(File bin, File tmp, File desktop) {
            this.bin = bin;
            this.tmp = tmp;
            this.desktop = desktop;
            this.busybox = new File(bin, "busybox").getAbsolutePath();
        }

        Backend select(boolean arm) throws IOException {
            if (arm) {
                boolean nativeApplet = probe("applet",
                        environment(new ProcessBuilder(busybox, "uname", "-s"), Backend.DIRECT),
                        "Linux\n", false);
                if (probe("ash", builder(Backend.DIRECT, CHECK), EXPECTED, false)) {
                    if (probe("setsid", builder(Backend.SESSION, CHECK), EXPECTED, true))
                        return Backend.SESSION;
                    return Backend.DIRECT;
                }
                if (nativeApplet && probe("sh-busybox", builder(Backend.MIXED, CHECK),
                        EXPECTED, false)) return Backend.MIXED;
            }
            if (probe("sh-toybox", builder(Backend.SYSTEM, CHECK), EXPECTED, false))
                return Backend.SYSTEM;
            throw new IOException("No working Linux shell. See the DeskLinux startup log.");
        }

        boolean probe(String name, ProcessBuilder builder, String expected, boolean grouped)
                throws IOException {
            try {
                execute(builder, grouped, "probe/" + name, expected);
                return true;
            } catch (IOException e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                Log.w(TAG, "probe/" + name + " failed: " + e.getMessage());
                return false;
            }
        }

        ProcessBuilder builder(Backend mode, String command) {
            ProcessBuilder builder;
            if (mode == Backend.SESSION) {
                builder = new ProcessBuilder(busybox, "setsid", busybox, "sh", "-c",
                        WRAPPER, "WinDeck", busybox, command);
            } else if (mode == Backend.DIRECT) {
                builder = new ProcessBuilder(busybox, "sh", "-c", "umask 077\n" + command);
            } else {
                builder = new ProcessBuilder(SYSTEM_SH, "-c", "umask 077\n" + command);
            }
            return environment(builder, mode);
        }

        ProcessBuilder environment(ProcessBuilder builder, Backend mode) {
            builder.directory(desktop).redirectErrorStream(true);
            Map<String, String> env = builder.environment();
            env.clear();
            env.put("PATH", mode == Backend.SYSTEM ? "/system/bin" : bin.getAbsolutePath());
            env.put("SHELL", mode == Backend.MIXED || mode == Backend.SYSTEM ?
                    SYSTEM_SH : new File(bin, "sh").getAbsolutePath());
            env.put("HOME", desktop.getAbsolutePath());
            env.put("PWD", desktop.getAbsolutePath());
            env.put("TMPDIR", tmp.getAbsolutePath());
            env.put("LANG", "C.UTF-8");
            env.put("TERM", "dumb");
            return builder;
        }
    }

    private static String execute(ProcessBuilder builder, boolean grouped, String stage,
                                  String expected) throws IOException {
        boolean probe = expected != null;
        Process process = builder.start();
        Output out = new Output(process.getInputStream(), grouped);
        Thread reader = new Thread(out, "WinDeck-linux-output");
        reader.setDaemon(true);
        reader.start();
        try {
            process.getOutputStream().close();
            long deadline = SystemClock.elapsedRealtime() + (probe ? 2000 : TIME_MS);
            boolean timeout = false;
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                timeout = SystemClock.elapsedRealtime() >= deadline;
                if (timeout || out.overflow || out.error != null) {
                    stop(process, out.group);
                    process.waitFor(500, TimeUnit.MILLISECONDS);
                    break;
                }
            }
            reader.join(500);
            String text = new String(out.bytes.toByteArray(), StandardCharsets.UTF_8);
            int status = process.isAlive() ? -1 : process.exitValue();
            // User commands, filenames and their contents never enter logcat.
            Log.i(TAG, stage + " rc=" + status + " bytes=" + out.bytes.size()
                    + " timeout=" + timeout + " limit=" + out.overflow
                    + " header=" + (grouped ? (out.group > 1 ? "ok" : "missing") : "n/a"));
            if (probe && (status != 0 || timeout || out.overflow || out.error != null
                    || reader.isAlive() || !expected.equals(text)))
                throw new IOException("rc=" + status + ", " + (out.error == null ?
                        "unexpected probe output" : out.error.getMessage()));
            if (out.overflow) return text + "\n[Stopped at 64 KiB of output]";
            if (timeout) return text + "\n[Stopped after 12 seconds]";
            if (out.error != null)
                throw new IOException("Linux shell exited with status " + status +
                        ". " + out.error.getMessage(), out.error);
            if (reader.isAlive()) return text + "\n[Output stream did not close]";
            return status == 0 ? text : text + "\n[Exit " + status + "]";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Linux command interrupted.", ex);
        } finally {
            if (process.isAlive()) stop(process, out.group);
        }
    }

    private static void stop(Process process, int group) {
        if (group > 1 && process.isAlive()) {
            try { Os.kill(-group, OsConstants.SIGKILL); }
            catch (ErrnoException ignored) { /* Already finished or unavailable. */ }
        }
        if (process.isAlive()) process.destroyForcibly();
    }

    private static final class Output implements Runnable {
        final InputStream stream;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        volatile int group;
        volatile boolean overflow;
        volatile IOException error;

        final boolean grouped;

        Output(InputStream stream, boolean grouped) {
            this.stream = stream;
            this.grouped = grouped;
        }

        @Override public void run() {
            try (InputStream input = stream) {
                if (grouped) {
                    StringBuilder header = new StringBuilder();
                    int ch;
                    while (header.length() < 16 && (ch = input.read()) != -1 && ch != '\n')
                        header.append((char) ch);
                    String first = header.toString();
                    if (!first.matches("WD:[1-9][0-9]{0,7}"))
                        throw new IOException("Missing shell session header.");
                    group = Integer.parseInt(first.substring(3));
                }
                byte[] chunk = new byte[4096];
                int n;
                while ((n = input.read(chunk)) != -1) {
                    int room = LIMIT - bytes.size();
                    bytes.write(chunk, 0, Math.min(room, n));
                    if (n > room) {
                        overflow = true;
                        break;
                    }
                }
            } catch (IOException e) {
                error = e;
            }
        }
    }

    private static File directory(File dir) throws IOException {
        Path path = dir.toPath();
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(path);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a local directory: " + dir.getName());
        return dir;
    }

    private static File install(Context c, File bin) throws IOException {
        Path target = new File(bin, "busybox").toPath();
        if (!verified(target) || !Files.isExecutable(target)) {
            Path temp = Files.createTempFile(bin.toPath(), "busybox-", ".part");
            try {
                try (InputStream asset = c.getAssets().open("linux/busybox-arm64.bin")) {
                    Files.copy(asset, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!verified(temp)) throw new IOException("BusyBox integrity check failed.");
                try { Os.chmod(temp.toString(), 0500); }
                catch (ErrnoException e) { throw new IOException("Cannot enable Linux commands.", e); }
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        Path relative = Paths.get("busybox");
        for (String name : APPLETS.split(" ")) {
            Path link = bin.toPath().resolve(name);
            if (Files.isSymbolicLink(link)) {
                if (relative.equals(Files.readSymbolicLink(link))) continue;
                Files.delete(link);
            }
            Files.createSymbolicLink(link, relative);
        }
        return target.toFile();
    }

    private static boolean verified(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || Files.size(path) != 1_115_944L) return false;
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable.", e); }
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        byte[] actual = digest.digest();
        for (int i = 0; i < actual.length; i++)
            if ((actual[i] & 255) != Integer.parseInt(SHA256.substring(2*i, 2*i+2), 16))
                return false;
        return true;
    }
}
