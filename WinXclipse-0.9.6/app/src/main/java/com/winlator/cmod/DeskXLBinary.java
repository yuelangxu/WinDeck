package com.winlator.cmod;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Install only our fixed APK asset, reject extra files including user Lua and native modules.
 * The ordinary app UID is shared with the child. Integrity checks do not isolate that UID. */
final class DeskXLBinary {
    private static final String LOADER="ld-musl-aarch64.so.1";
    private static final class Record {
        final String name,hash;
        final int size,mode;
        Record(String row) {
            String[] values=row.split(" ",4);
            hash=values[0];size=Integer.parseInt(values[1]);mode=Integer.parseInt(values[2],8);name=values[3];
        }
    }
    private static final TreeMap<String,Record> RECORDS=new TreeMap<>();
    private static final HashSet<String> FOLDERS=new HashSet<>();
    static {
        for(String row:DeskXLCatalog.items()) {
            Record r=new Record(row);
            if(RECORDS.put(r.name,r)!=null)throw new IllegalStateException("Duplicate runtime member.");
            int i=r.name.lastIndexOf('/');
            while(i>=0) { FOLDERS.add(r.name.substring(0,i));i=r.name.lastIndexOf('/',i-1); }
        }
    }
    private DeskXLBinary() {}
    private static void ensure(boolean ok) throws IOException {
        if(!ok) throw new IOException("Lite XL integrity check failed.");
    }
    static synchronized Path root(Context context) throws IOException {
        Path base=context.getNoBackupFilesDir().toPath().resolve("DeskXL");
        if(!Files.exists(base,NOFOLLOW_LINKS)) Files.createDirectory(base);
        ensure(Files.isDirectory(base,NOFOLLOW_LINKS));
        return base;
    }

    private static boolean transfer(InputStream in,OutputStream out,int length,String pin) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] block=new byte[16384];
        int n,left=length;
        while(left>0 && (n=in.read(block,0,Math.min(left,block.length)))>0) {
            digest.update(block,0,n);
            if(out!=null)out.write(block,0,n);
            left-=n;
        }
        if(left!=0 || in.read()!=-1)return false;
        StringBuilder hex=new StringBuilder(64);
        for(byte b:digest.digest())hex.append(Character.forDigit((b&255)>>>4,16))
                .append(Character.forDigit(b&15,16));
        return pin.contentEquals(hex);
    }
    private static void scan(Path base,Path dir) throws IOException {
        ensure(Files.isDirectory(dir,NOFOLLOW_LINKS));
        try(DirectoryStream<Path> listing=Files.newDirectoryStream(dir)) {
            for(Path child:listing) {
                String name=base.relativize(child).toString().replace(File.separatorChar,'/');
                if(FOLDERS.contains(name))scan(base,child);
                else ensure(RECORDS.containsKey(name) && Files.isRegularFile(child,NOFOLLOW_LINKS));
            }
        }
    }
    private static boolean valid(Path file,Record r) throws Exception {
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS) || Files.size(file)!=r.size)return false;
        try(InputStream input=Files.newInputStream(file,NOFOLLOW_LINKS)) {
            return transfer(input,null,r.size,r.hash);
        }
    }
    private static HashSet<String> missing(Path base) throws Exception {
        scan(base,base);
        HashSet<String> needed=new HashSet<>();
        for(Record r:RECORDS.values()) {
            Path file=base.resolve(r.name);
            if(!valid(file,r))needed.add(r.name);
            else if(file.toFile().canWrite() || (r.mode==0500 && !file.toFile().canExecute()))
                Os.chmod(file.toString(),r.mode);
        }
        return needed;
    }
    static synchronized Path prepare(Context context) throws Exception {
        Path root=root(context);
        Path base=root.resolve("runtime-"+DeskXLCatalog.SHA256.substring(0,16));
        if(!Files.exists(base,NOFOLLOW_LINKS))Files.createDirectory(base);
        HashSet<String> needed=missing(base);
        if(needed.isEmpty())return base;
        try(InputStream input=context.getAssets().open(DeskXLCatalog.ASSET)) {
            ensure(transfer(input,null,DeskXLCatalog.LENGTH,DeskXLCatalog.SHA256));
        }
        HashSet<String> seen=new HashSet<>();
        try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(
                context.getAssets().open(DeskXLCatalog.ASSET)))) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                Record r=RECORDS.get(entry.getName());
                ensure(r!=null && !entry.isDirectory() && seen.add(r.name));
                if(needed.contains(r.name)) {
                    Path file=base.resolve(r.name);
                    Files.createDirectories(file.getParent());
                    ensure(Files.isDirectory(file.getParent(),NOFOLLOW_LINKS));
                    Path temp=Files.createTempFile(root,"wdxl-",".tmp");
                    try {
                        try(OutputStream out=Files.newOutputStream(temp,StandardOpenOption.WRITE,NOFOLLOW_LINKS)) {
                            ensure(transfer(zip,out,r.size,r.hash));
                        }
                        Os.chmod(temp.toString(),r.mode);
                        Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    } finally { Files.deleteIfExists(temp); }
                }
                zip.closeEntry();
            }
        }
        ensure(seen.size()==RECORDS.size() && missing(base).isEmpty());
        return base;
    }
    static ProcessBuilder command(Path base,File dir) throws IOException {
        ensure(base.getParent().equals(dir.getParentFile().toPath()));
        ensure(Files.isDirectory(dir.toPath(),NOFOLLOW_LINKS) && dir.getName().startsWith("xl-"));
        ensure(Files.isRegularFile(dir.toPath().resolve("Document.txt"),NOFOLLOW_LINKS)
                && !Files.exists(dir.toPath().resolve("Output.txt"),NOFOLLOW_LINKS));
        ProcessBuilder pb=new ProcessBuilder(base.resolve(LOADER).toString(),"--library-path",
                base.resolve("lib").toString(),base.resolve("lite-xl").toString(),"Document.txt");
        pb.directory(dir);
        java.util.Map<String,String> env=pb.environment();
        env.clear();
        env.put("LANG","C.UTF-8");
        env.put("HOME",dir.getAbsolutePath());
        // The inactive profile directory is intentionally absent from the verified tree.
        env.put("LITE_USERDIR",base.resolve("profile-disabled").toString());
        env.put("LITE_XL_RUNTIME","wd_entry");
        env.put("LITE_SCALE","1");
        env.put("SDL_VIDEODRIVER","dummy");
        env.put("SDL_AUDIODRIVER","dummy");
        env.put("SDL_RENDER_DRIVER","software");
        env.put("SDL_FRAMEBUFFER_ACCELERATION","0");
        env.put("SDL_DISABLE_LIBUDEV","1");
        return pb;
    }
    static Process launch(Context context,File dir) throws Exception {
        if(!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
            throw new IOException("Lite XL needs ARM64.");
        return command(prepare(context),dir).start();
    }
}
