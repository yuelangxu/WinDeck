package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;

/**
 * Fixed embedded Linux filters only. Same UID as WinDeck, no sandbox.
 * No command strings, filenames or environment variables supplied by the document.
 * Create one job per user gesture. Run off the main thread. Cancel on window close.
 */
final class DeskLinuxApps {
    private DeskLinuxApps() {}
    private static final Semaphore SLOTS = new Semaphore(2);
    private static final int TIMEOUT_MS = 5000;

    enum State { NEW, VERIFYING, STARTING, RUNNING, DECODING, DONE, CANCELLED, FAILED }
    enum Code { OK, INPUT, BUSY, ABI, VERIFY, INSTALL, START, TIMEOUT, OUTPUT_LIMIT,
                IO, EXIT, FORMAT, CANCELLED }
    static final class Result {
        final Code code;
        final int exitCode, inputBytes, outputBytes;
        final long elapsedMs;
        final String app, mime;
        // Never display an error payload. PNG for QR, UTF-8 source for Markdown.
        final byte[] data;
        Result(Filter f, Code code, int rc, long start, int in, int out, byte[] data) {
            this.app=f.id; this.mime=f.mime; this.code=code; this.exitCode=rc;
            this.inputBytes=in; this.outputBytes=out; this.data=data;
            elapsedMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
        }
        boolean ok() { return code==Code.OK; }
        String diagnostic() {
            return app+" code="+code+" rc="+exitCode+" in="+inputBytes+" out="+outputBytes+
                    " ms="+elapsedMs;
        }
    }

    // Internal, compiled-in catalog descriptors. Never deserialize a descriptor.
    static final class Pin {
        final String name, hash;
        final int size;
        Pin(String fileName, int bytes, String sha) {
            if (!fileName.matches("[A-Za-z0-9][A-Za-z0-9_.-]*") || !sha.matches("[0-9a-f]{64}")
                    || bytes < 64 || bytes > 1048576) throw new IllegalArgumentException();
            name=fileName; size=bytes; hash=sha;
        }
    }

    abstract static class Filter {
        final String id, mime;
        final int maxIn, maxOut;
        final Pin[] files;
        Filter(String id, String mime, int maxIn, int maxOut, Pin... files) {
            if (!id.matches("[a-z0-9]+") || files.length==0) throw new IllegalArgumentException();
            this.id=id; this.mime=mime; this.maxIn=maxIn; this.maxOut=maxOut;
            this.files=files.clone();
        }
        abstract byte[] decode(byte[] raw) throws IOException;
    }

    private static final Filter QR = new Filter("linuxapps","image/png",768,113*114,
            new Pin("wdqr-arm64",11648,
                    "72f4651bb3aa412109a6e976897fb2fe0bc4d4e327453270d314389aef02a4e3")) {
        @Override byte[] decode(byte[] raw) throws IOException { return png(raw); }
    };
    static Job qr(String text) { return new Job(QR,text); }

    static final class Job {
        private final Filter filter;
        private byte[] input;
        private volatile State state=State.NEW;
        private volatile boolean stop;
        private boolean consumed;
        Job(Filter filter,String value) {
            this.filter=filter;
            if (value!=null && !value.isEmpty() && value.length()<=filter.maxIn
                    && value.indexOf(0)<0 && StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
                if (bytes.length<=filter.maxIn) input=bytes;
            }
        }
        State state() { return state; }
        synchronized void cancel() {
            if (state==State.DONE || state==State.FAILED) return;
            stop=true;
            if (!consumed) { state=State.CANCELLED; input=null; }
        }
        private boolean stopped() { return stop || Thread.currentThread().isInterrupted(); }

        Result run(Context context) {
            long start=System.nanoTime();
            synchronized (this) {
                if (consumed) throw new IllegalStateException("Job already used.");
                consumed=true;
            }
            int count=input==null ? 0 : input.length;
            if (stopped()) return finish(Code.CANCELLED,-1,start,count,0,null);
            if (input==null) return finish(Code.INPUT,-1,start,0,0,null);
            if (!SLOTS.tryAcquire()) return finish(Code.BUSY,-1,start,count,0,null);
            try {
                if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
                    return finish(Code.ABI,-1,start,count,0,null);
                state=State.VERIFYING;
                File dir=install(context,filter);
                if (stopped()) return finish(Code.CANCELLED,-1,start,count,0,null);
                state=State.STARTING;
                ProcessBuilder pb=builder(dir,filter);
                return exchange(pb.start(),start,TIMEOUT_MS);
            } catch (DigestException e) {
                return finish(Code.VERIFY,-1,start,count,0,null);
            } catch (IOException | SecurityException | ErrnoException | UnsupportedOperationException e) {
                return finish(state==State.VERIFYING?Code.INSTALL:Code.START,-1,start,count,0,null);
            } finally {
                SLOTS.release();
            }
        }

        // No UI-thread joins. A full pipe in either direction cannot block the watchdog.
        Result exchange(Process p,long start,int deadlineMs) {
            state=State.RUNNING;
            int count=input.length, rc=-1;
            long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(deadlineMs);
            Pump io=new Pump(p,input,filter.maxOut);
            Code code=Code.OK;
            try {
                io.begin();
                while (true) {
                    if (stopped()) { code=Code.CANCELLED; break; }
                    if (io.overflow) { code=Code.OUTPUT_LIMIT; break; }
                    if (System.nanoTime()-until>=0) { code=Code.TIMEOUT; break; }
                    if (p.waitFor(25,TimeUnit.MILLISECONDS)) {
                        rc=p.exitValue();
                        io.reader.join(250);
                        io.writer.join(250);
                        if (io.overflow) code=Code.OUTPUT_LIMIT;
                        else if (rc!=0) code=Code.EXIT;
                        else if (io.error || io.reader.isAlive() || io.writer.isAlive()) code=Code.IO;
                        break;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                code=Code.CANCELLED;
            } finally {
                if (p.isAlive()) {
                    p.destroyForcibly();
                    try { p.waitFor(250,TimeUnit.MILLISECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                close(p.getErrorStream());
                close(p.getInputStream());
                close(p.getOutputStream());
            }
            byte[] payload=null;
            if (code==Code.OK && !stopped()) {
                state=State.DECODING;
                try { payload=filter.decode(io.out.toByteArray()); }
                catch (IOException e) { code=Code.FORMAT; }
            }
            return finish(code,rc,start,count,io.out.size(),payload);
        }
        private synchronized Result finish(Code code,int rc,long start,int in,int out,byte[] data) {
            if (stopped()) code=Code.CANCELLED;
            input=null;
            state=code==Code.OK ? State.DONE : code==Code.CANCELLED ? State.CANCELLED : State.FAILED;
            return new Result(filter,code,rc,start,in,out,code==Code.OK?data:null);
        }
    }

    private static void close(Closeable c) { try { c.close(); } catch (IOException ignored) {} }

    private static final class Pump {
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        final Thread reader,writer;
        volatile boolean overflow,error;
        Pump(Process p,byte[] data,int limit) {
            reader=new Thread(()->{
                try (InputStream s=p.getInputStream()) {
                    byte[] b=new byte[4096];
                    int n;
                    while ((n=s.read(b))!=-1) {
                        if (n>limit-out.size()) { overflow=true; return; }
                        out.write(b,0,n);
                    }
                } catch (IOException e) { error=true; }
            },"WinDeck-linux-read");
            writer=new Thread(()->{
                try (OutputStream s=p.getOutputStream()) { s.write(data); }
                catch (IOException e) { error=true; }
            },"WinDeck-linux-write");
        }
        void begin() {
            reader.setDaemon(true); writer.setDaemon(true);
            reader.start(); writer.start();
        }
    }

    static ProcessBuilder builder(File dir, Filter f) {
        String exe=new File(dir,f.files[0].name).getAbsolutePath();
        // The optional dynamic module is the sole multi-file filter. All flags are literals.
        ProcessBuilder pb;
        if (f==QR) pb=new ProcessBuilder(exe);
        else if ("linuxmarkdown".equals(f.id) && f.files.length==3)
            pb=new ProcessBuilder(exe,"--library-path",".","./cmark","--validate-utf8","--to","html");
        else throw new IllegalArgumentException("Unknown Linux app.");
        pb.directory(dir).redirectErrorStream(true);
        pb.environment().clear();
        pb.environment().put("LANG","C.UTF-8");
        pb.environment().put("HOME",dir.getAbsolutePath());
        pb.environment().put("PWD",dir.getAbsolutePath());
        return pb;
    }

    private static synchronized File install(Context c,Filter f)
            throws IOException, ErrnoException, DigestException {
        Path dir=c.getNoBackupFilesDir().toPath().resolve("DeskLinux-"+f.id);
        if (!Files.exists(dir,LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(dir);
        if (!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        for (Pin pin:f.files) {
            Path target=dir.resolve(pin.name);
            boolean exec=pin==f.files[0];
            if (verify(target,pin) && (!exec || Files.isExecutable(target))) continue;
            Path tmp=Files.createTempFile(dir,".stage-",".part");
            try {
                try (InputStream s=c.getAssets().open(f.id+"/"+pin.name+".bin");
                     OutputStream o=Files.newOutputStream(tmp,LinkOption.NOFOLLOW_LINKS)) {
                    byte[] b=new byte[8192];
                    int left=pin.size,n;
                    while ((n=s.read(b))!=-1) {
                        if (n>left) throw new DigestException();
                        o.write(b,0,n); left-=n;
                    }
                    if (left!=0) throw new DigestException();
                }
                if (!verify(tmp,pin)) throw new DigestException();
                Os.chmod(tmp.toString(),exec?0500:0400);
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        }
        return dir.toFile();
    }

    static boolean verify(Path path,Pin pin) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)!=pin.size) return false;
        MessageDigest md;
        try { md=MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        try (InputStream s=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            byte[] buf=new byte[8192];
            int n,remaining=pin.size;
            while ((n=s.read(buf))!=-1) {
                if (n>remaining) return false;
                remaining-=n; md.update(buf,0,n);
            }
            if (remaining!=0) return false;
        }
        byte[] hash=md.digest();
        for (int i=0;i<32;i++)
            if ((hash[i]&255)!=Integer.parseInt(pin.hash.substring(2*i,2*i+2),16)) return false;
        return true;
    }

    // Monochrome PNG at integral scale with an exact four-module quiet zone.
    static byte[] png(byte[] grid) throws IOException {
        int n=0;
        while (n<grid.length && grid[n]!=10) n++;
        if (n<21 || n>113 || (n-17)%4!=0 || grid.length!=n*(n+1)) throw new IOException();
        int scale= Math.max(4,512/(n+8)), side=(n+8)*scale, row=(side+7)/8;
        ByteArrayOutputStream file=new ByteArrayOutputStream();
        DataOutputStream png=new DataOutputStream(file);
        png.writeLong(0x89504e470d0a1a0aL);
        ByteArrayOutputStream header=new ByteArrayOutputStream();
        DataOutputStream h=new DataOutputStream(header);
        h.writeInt(side); h.writeInt(side); h.writeByte(1); h.writeInt(0);
        chunk(png,"IHDR",header.toByteArray());
        ByteArrayOutputStream image=new ByteArrayOutputStream();
        try (DeflaterOutputStream zip=new DeflaterOutputStream(image)) {
            byte[] line=new byte[row+1];
            for (int y=-4;y<n+4;y++) {
                Arrays.fill(line,(byte)255); line[0]=0;
                if (y>=0 && y<n) {
                    int pos=y*(n+1);
                    if (grid[pos+n]!=10) throw new IOException();
                    for (int x=0;x<n;x++) {
                        int b=grid[pos+x];
                        if (b=='0') continue;
                        if (b!='1') throw new IOException();
                        for (int i=(x+4)*scale;i<(x+5)*scale;i++) line[1+i/8]&=~(128>>(i%8));
                    }
                }
                for (int r=0;r<scale;r++) zip.write(line);
            }
        }
        chunk(png,"IDAT",image.toByteArray()); chunk(png,"IEND",new byte[0]);
        return file.toByteArray();
    }
    private static void chunk(DataOutputStream stream,String name,byte[] data) throws IOException {
        byte[] type=name.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc=new CRC32(); crc.update(type); crc.update(data);
        stream.writeInt(data.length); stream.write(type); stream.write(data); stream.writeInt((int)crc.getValue());
    }
}
