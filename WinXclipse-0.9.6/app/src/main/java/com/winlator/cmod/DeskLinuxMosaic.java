package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.DigestException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opt-in, one-shot Linux X11 client for an already running WinDeck display.
 * No display startup, remapping, TCP, shell, socket creation or supplied paths.
 * Poll state() from a window and call cancel() when that window closes.
 */
final class DeskLinuxMosaic {
    enum State { NEW, CHECKING, CONNECTING, READY, CHANGED, CLOSED, CANCELLED, FAILED }
    enum Code { OK, BUSY, ABI, DISPLAY, VERIFY, INSTALL, START, FIRST_FRAME_TIMEOUT,
                TIMEOUT, PROTOCOL, EXIT, CANCELLED }
    static final DeskLinuxApps.Pin PIN=new DeskLinuxApps.Pin("mosaic-arm64",11048,
            "1502c34a2c54ab02f38383e9eacc4cd6413ec321833f4544badbabf8700d717c");
    private static final AtomicBoolean ACTIVE=new AtomicBoolean();
    private final AtomicBoolean used=new AtomicBoolean();
    private volatile boolean stop;
    private volatile State state=State.NEW;
    State state() { return state; }
    void cancel() { stop=true; }
    private boolean cancelled() { return stop || Thread.currentThread().isInterrupted(); }

    static final class Result {
        final Code code;
        final int exitCode;
        final boolean ready,changed;
        final long elapsedMs;
        Result(Code code,int rc,int count,long start) {
            this.code=code; exitCode=rc; ready=count>=6; changed=count==14;
            elapsedMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
        }
        String diagnostic() {
            return "Mosaic code="+code+" rc="+exitCode+" ready="+ready+" changed="+changed+" ms="+elapsedMs;
        }
    }
    private Result finish(Code code,int rc,int count,long start) {
        if (cancelled()) code=Code.CANCELLED;
        state=code==Code.OK?State.CLOSED:code==Code.CANCELLED?State.CANCELLED:State.FAILED;
        return new Result(code,rc,count,start);
    }

    Result run(Context context) {
        long start=System.nanoTime();
        if (!used.compareAndSet(false,true)) throw new IllegalStateException("Session already used.");
        if (cancelled()) return finish(Code.CANCELLED,-1,0,start);
        if (!ACTIVE.compareAndSet(false,true)) return finish(Code.BUSY,-1,0,start);
        Code stage=Code.DISPLAY;
        try {
            state=State.CHECKING;
            if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a")) return finish(Code.ABI,-1,0,start);
            File root=context.getFilesDir();
            File socket=new File(root,"imagefs/usr/tmp/.X11-unix/X0");
            String path=socket.getAbsolutePath();
            if (path.getBytes(StandardCharsets.UTF_8).length>107 ||
                    !socket.getCanonicalFile().toPath().startsWith(root.getCanonicalFile().toPath()))
                return finish(Code.DISPLAY,-1,0,start);
            StructStat info=Os.lstat(path);
            if (!OsConstants.S_ISSOCK(info.st_mode) || info.st_uid!=Os.getuid())
                return finish(Code.DISPLAY,-1,0,start);
            stage=Code.INSTALL;
            Path exe=install(context);
            if (cancelled()) return finish(Code.CANCELLED,-1,0,start);
            ProcessBuilder builder=new ProcessBuilder(exe.toString(),path);
            builder.directory(exe.getParent().toFile()).redirectErrorStream(true);
            builder.environment().clear();
            builder.environment().put("LANG","C");
            stage=Code.START;
            return observe(builder.start(),start,8000,125000);
        } catch (DigestException e) {
            return finish(Code.VERIFY,-1,0,start);
        } catch (IOException | ErrnoException | SecurityException | UnsupportedOperationException e) {
            return finish(stage,-1,0,start);
        } finally { ACTIVE.set(false); }
    }

    private static Path install(Context context) throws IOException,ErrnoException,DigestException {
        Path dir=context.getNoBackupFilesDir().toPath().resolve("DeskLinux-mosaic");
        if (!Files.exists(dir,LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(dir);
        if (!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        Path exe=dir.resolve(PIN.name);
        if (DeskLinuxApps.verify(exe,PIN) && Files.isExecutable(exe)) return exe;
        Path tmp=Files.createTempFile(dir,".mosaic-",".part");
        try {
            byte[] bytes=new byte[PIN.size];
            try (DataInputStream s=new DataInputStream(context.getAssets().open("linuxx11/mosaic-arm64.bin"))) {
                s.readFully(bytes);
                if (s.read()!=-1) throw new DigestException();
            }
            Files.write(tmp,bytes,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            if (!DeskLinuxApps.verify(tmp,PIN)) throw new DigestException();
            Os.chmod(tmp.toString(),0500);
            Files.move(tmp,exe,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
        return exe;
    }

    // Only two progress records can be emitted by the fixed client. The actual
    // graphics travel over WinDeck's existing private X socket, not stdout.
    private static final class Events implements Runnable {
        private final InputStream stream;
        volatile int bytes;
        volatile boolean bad;
        Events(InputStream s) {stream=s;}
        @Override public void run() {
            byte[] expected="READY\nCHANGED\n".getBytes(StandardCharsets.US_ASCII);
            try (InputStream s=stream) {
                int ch;
                while ((ch=s.read())!=-1) {
                    if (bytes==expected.length || ch!=expected[bytes]) { bad=true; return; }
                    bytes++;
                }
            } catch (IOException e) { bad=true; }
        }
    }

    Result observe(Process process,long start,int firstMs,int totalMs) {
        state=State.CONNECTING;
        Events events=new Events(process.getInputStream());
        Thread reader=new Thread(events,"WinDeck-Mosaic-events");
        reader.setDaemon(true);
        int rc=-1;
        Code code=Code.PROTOCOL;
        long connected=System.nanoTime();
        try {
            reader.start();
            process.getOutputStream().close();
            while (!cancelled() && !events.bad) {
                if (process.waitFor(40,TimeUnit.MILLISECONDS)) {
                    rc=process.exitValue(); reader.join(350);
                    if (rc==6) code=Code.TIMEOUT;
                    else if (rc!=0) code=Code.EXIT;
                    else if (!events.bad && !reader.isAlive() && (events.bytes==6 || events.bytes==14))
                        code=Code.OK;
                    break;
                }
                if (events.bytes==14) state=State.CHANGED;
                else if (events.bytes>=6) state=State.READY;
                long ms=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-connected);
                if (events.bytes<6 && ms>=firstMs) { code=Code.FIRST_FRAME_TIMEOUT; break; }
                if (ms>=totalMs) { code=Code.TIMEOUT; break; }
            }
        } catch (IOException e) {
            code=Code.PROTOCOL;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                try { process.waitFor(300,TimeUnit.MILLISECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            try { process.getInputStream().close(); } catch (IOException ignored) {}
            try { process.getErrorStream().close(); } catch (IOException ignored) {}
        }
        if (cancelled()) code=Code.CANCELLED;
        return finish(code,rc,code==Code.PROTOCOL ? 0 : events.bytes,start);
    }
}
