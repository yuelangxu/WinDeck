package com.winlator.cmod;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;
import android.system.Os;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static com.winlator.cmod.DeskTouchCatalog.*;

/** Fixed, developer-supplied assets only. A guest shares the ordinary app UID.
 * The signed APK and other code in that UID are trusted. Never accept a URI,
 * file choice, environment variable or executable name from a caller. */
final class DeskTouchPack {
    static final String GAME="lbreakouthd", PAD="ink";
    private static final String LD="ld-musl-aarch64.so.1";
    private static final String PACKAGE_DIR=ASSETS+"alpine-";
    private static final class Item {
        final String path,hash;
        final int bytes,offset;
        Item(String row) {
            String[] v=row.split(" ",4);
            hash=v[0];bytes=Integer.parseInt(v[1]);offset=Integer.parseInt(v[2]);path=v[3];
        }
    }
    private final byte[] block=new byte[32768];
    private final Map<String,Item> members=new HashMap<>();
    private final HashSet<String> dirs=new HashSet<>(),needed=new HashSet<>();
    private final Path base,root;
    private final boolean game;
    private final AssetManager assets;

    static boolean available(Context context) {
        // A presence probe only. Full archive and file verification runs off the UI thread.
        String marker=PACKAGE_DIR+new Item(ARCHIVES[0]).path;
        try(InputStream in=context.getAssets().open(marker,AssetManager.ACCESS_STREAMING)) {
            return in.read()==31;
        } catch(IOException | RuntimeException missing) { return false; }
    }
    private static void verify(boolean ok) throws IOException {
        if(!ok) throw new IOException("Linux Touch integrity check failed.");
    }
    static Path directory(Path p) throws IOException {
        if(!Files.exists(p,NOFOLLOW_LINKS))Files.createDirectory(p);
        verify(Files.isDirectory(p,NOFOLLOW_LINKS));
        return p;
    }
    static Path root(Context context) throws IOException {
        return DeskTouchSlot.directory(context.getNoBackupFilesDir().toPath().resolve("DeskTouch"));
    }
    private DeskTouchPack(Context context,boolean game) throws Exception {
        this.game=game;
        assets=context.getAssets();
        if(game && !available(context))throw new IOException("This build has no Alpine profile.");
        Path shared=root(context);
        root=DeskTouchSlot.forGame(game).work(shared);
        base=directory(shared.resolve((game ? "game-" : "pad-")+BUILD));
        register(new Item(CORE[0]));
        if(!game) register(new Item(CORE[1]));
        else for(int i=0;i<ARCHIVES.length;i++)
            for(String row:files(i))register(new Item(row));
    }
    private void register(Item item) throws IOException {
        String n=item.path;
        verify(!n.startsWith("/") && !n.contains("..") && !n.contains("\\") && !n.contains(":")
                && item.bytes>0 && item.bytes<=4*1024*1024 && members.put(n,item)==null);
        for(int at=n.lastIndexOf('/');at>=0;at=n.lastIndexOf('/',at-1))dirs.add(n.substring(0,at));
    }
    private void scan(Path folder) throws IOException {
        verify(Files.isDirectory(folder,NOFOLLOW_LINKS));
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(folder)) {
            for(Path child:entries) {
                String name=base.relativize(child).toString().replace(File.separatorChar,'/');
                if(dirs.contains(name))scan(child);
                else verify(members.containsKey(name) && Files.isRegularFile(child,NOFOLLOW_LINKS));
            }
        }
    }
    private boolean transfer(InputStream in,OutputStream out,Item item,boolean end) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        int left=item.bytes;
        while(left>0) {
            int n=in.read(block,0,Math.min(left,block.length));
            if(n<=0)return false;
            digest.update(block,0,n);
            if(out!=null)out.write(block,0,n);
            left-=n;
        }
        if(end && in.read()!=-1)return false;
        StringBuilder text=new StringBuilder(64);
        for(byte v:digest.digest())text.append(Character.forDigit((v>>>4)&15,16))
                .append(Character.forDigit(v&15,16));
        return item.hash.contentEquals(text);
    }
    private boolean valid(Path path,Item item) throws Exception {
        if(!Files.isRegularFile(path,NOFOLLOW_LINKS) || Files.size(path)!=item.bytes)return false;
        try(InputStream in=Files.newInputStream(path,NOFOLLOW_LINKS)) {
            return transfer(in,null,item,true);
        }
    }
    private void skip(InputStream in,int bytes) throws IOException {
        verify(bytes>=0 && bytes<=8*1024*1024);
        while(bytes>0) {
            int n=in.read(block,0,Math.min(bytes,block.length));
            verify(n>0);
            bytes-=n;
        }
    }
    private static int mode(Item item) { return item.path.startsWith("usr/")?0400:0500; }
    private void install(InputStream source,Item item,boolean end) throws Exception {
        Path target=base.resolve(item.path);
        Path folder=base;
        if(!base.equals(target.getParent())) {
            for(Path part:base.relativize(target.getParent()))folder=directory(folder.resolve(part));
        }
        Path tmp=Files.createTempFile(root,"pkg-",".part");
        try {
            try(OutputStream out=Files.newOutputStream(tmp,StandardOpenOption.WRITE,NOFOLLOW_LINKS)) {
                verify(transfer(source,out,item,end));
            }
            Os.chmod(tmp.toString(),mode(item));
            Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
        needed.remove(item.path);
    }
    private void archive(int index) throws Exception {
        Item pkg=new Item(ARCHIVES[index]);
        String[] table=files(index);
        boolean wanted=false;
        for(String row:table) if(needed.contains(new Item(row).path)){wanted=true;break;}
        if(!wanted)return;
        String asset=PACKAGE_DIR+pkg.path;
        // Hash the full immutable package before opening its signed data member.
        // Never parse package scripts, links or destination names from TAR bytes.
        try(InputStream in=assets.open(asset,AssetManager.ACCESS_STREAMING)) {
            verify(transfer(in,null,pkg,true));
        }
        try(InputStream in=new BufferedInputStream(assets.open(asset,AssetManager.ACCESS_STREAMING))) {
            skip(in,pkg.offset);
            try(InputStream data=new GZIPInputStream(in,32768)) {
                int at=0;
                for(String row:table) {
                    Item item=new Item(row);
                    if(!needed.contains(item.path))continue;
                    verify(item.offset+item.bytes<=8*1024*1024);
                    skip(data,item.offset-at);
                    install(data,item,false);
                    at=item.offset+item.bytes;
                }
            }
        }
    }
    private void prepare() throws Exception {
        scan(base);
        for(Item m:members.values()) {
            Path p=base.resolve(m.path);
            if(!valid(p,m))needed.add(m.path);
            else if(p.toFile().canWrite() || (mode(m)==0500 && !p.toFile().canExecute()))
                Os.chmod(p.toString(),mode(m));
        }
        if(needed.isEmpty())return;
        for(String row:CORE) {
            Item item=new Item(row);
            if(!needed.contains(item.path))continue;
            try(InputStream in=assets.open(ASSETS+item.path+".bin")) { install(in,item,true); }
        }
        if(game)for(int i=0;i<ARCHIVES.length;i++)archive(i);
        verify(needed.isEmpty());
        scan(base);
        for(Item item:members.values())verify(valid(base.resolve(item.path),item));
    }
    static ProcessBuilder command(Context context,DeskTouchSave session) throws Exception {
        if(!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
            throw new IOException("This Linux profile needs ARM64.");
        DeskTouchPack run=new DeskTouchPack(context,session.game);
        verify(session.home.getParent().equals(run.root) && Files.isDirectory(session.home,NOFOLLOW_LINKS));
        run.prepare();
        // XL verifies its own current installation. We depend only on these
        // individual ELF hashes, never on a particular editor archive hash.
        Path xl=DeskXLBinary.prepare(context);
        for(String row:SHARED) {
            Item f=new Item(row);
            if(run.game || f.path.equals(LD) || f.path.equals("lib/libSDL2-2.0.so.0"))
                verify(run.valid(xl.resolve(f.path),f));
        }
        String libs=xl.resolve("lib").toString();
        if(run.game)libs=run.base.resolve("lib")+":"+libs;
        // The terminator is consumed by musl. Six consumed pointers keep SP
        // 16-byte aligned at the application entry point on AArch64.
        ProcessBuilder pb=new ProcessBuilder(xl.resolve(LD).toString(),"--library-path",libs,
                "--preload",run.base.resolve("deskpipe.so").toString(),"--",
                run.base.resolve(run.game?GAME:PAD).toString());
        pb.directory(run.base.toFile());
        Map<String,String> env=pb.environment();
        env.clear();
        env.put("HOME",session.home.toString());
        env.put("TMPDIR",session.home.toString());
        env.put("LANG","C");
        env.put("SDL_VIDEODRIVER","dummy");
        env.put("SDL_AUDIODRIVER","dummy");
        env.put("SDL_RENDER_DRIVER","software");
        env.put("SDL_FRAMEBUFFER_ACCELERATION","0");
        env.put("SDL_DISABLE_LIBUDEV","1");
        env.put("SDL_RENDER_VSYNC","0");
        return pb;
    }
}
