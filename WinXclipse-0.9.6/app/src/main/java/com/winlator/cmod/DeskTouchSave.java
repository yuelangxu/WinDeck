package com.winlator.cmod;

import android.content.Context;
import android.system.Os;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Private session copies. Only publish a complete profile after a clean exit.
 * One per-app file lock also covers runtime preparation and stale scratch cleanup. */
final class DeskTouchSave implements AutoCloseable {
    private static final String DIR=".lbreakouthd";
    private static final String[] GAME={"lbreakouthd.conf","lbreakouthd.hscr","lbreakouthd.sav"};
    private static final String[] PAD={"Ink.dat"};
    private static final int CAP=131072;
    final Path root,home;
    final boolean game;
    private final Path saved,folder;
    private final String[] names;
    private final DeskTouchSlot.Lease lease;
    boolean restored,hasSave,cleaned;
    private static void check(boolean b) throws IOException {
        if(!b)throw new IOException("The private save could not be verified.");
    }
    static DeskTouchSave open(Context context,boolean game) throws Exception {
        DeskTouchSlot.Lease lease=DeskTouchSlot.forGame(game).acquire(DeskTouchPack.root(context));
        DeskTouchSave s=null;
        try {
            tidy(lease.work);
            s=new DeskTouchSave(lease,game);
            s.restore();
            return s;
        } catch(Exception | Error failure) {
            if(s!=null)s.close(); else lease.close();
            throw failure;
        }
    }
    private DeskTouchSave(DeskTouchSlot.Lease lease,boolean game) throws Exception {
        this.lease=lease;root=lease.work;this.game=game;
        names=game?GAME:PAD;
        saved=lease.profile;
        home=Files.createTempDirectory(root,"run-");
        folder=game?home.resolve(DIR):home;
    }
    private static byte[] read(Path p,int limit) throws Exception {
        check(Files.isRegularFile(p,NOFOLLOW_LINKS));
        long size=Files.size(p);
        check(size>=0 && size<=limit);
        byte[] data=new byte[(int)size];
        try(DataInputStream in=new DataInputStream(Files.newInputStream(p,NOFOLLOW_LINKS))) {
            in.readFully(data);
            check(in.read()==-1);
        }
        return data;
    }
    private static byte[] hash(byte[] bytes,int count) throws Exception {
        MessageDigest d=MessageDigest.getInstance("SHA-256");
        d.update(bytes,0,count);
        return d.digest();
    }
    private void restore() throws Exception {
        if(game) {
            DeskTouchPack.directory(folder);
            for(String key:new String[]{"levels","themes"}) {
                Path p=DeskTouchPack.directory(folder.resolve(key));
                // This profile has no user themes or writable guest level editor.
                Os.chmod(p.toString(),0500);
            }
        }
        if(!Files.exists(saved,NOFOLLOW_LINKS))return;
        byte[] all=read(saved,3*CAP+64);
        int end=all.length-32;
        check(end>4 && MessageDigest.isEqual(hash(all,end),Arrays.copyOfRange(all,end,all.length)));
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(all,0,end));
        check(in.readInt()==(game?0x57444731:0x57445031));
        for(int i=0;i<names.length;i++) {
            int n=in.readInt();
            if(n==-1 && game && i!=0)continue;
            check(n>=0 && n<=CAP && n<=in.available());
            byte[] value=new byte[n];
            in.readFully(value);
            validate(i,value);
            Files.write(folder.resolve(names[i]),value,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,NOFOLLOW_LINKS);
            if(!game || i==2)restored=true;
        }
        check(in.read()==-1);
    }
    private void validate(int i,byte[] b) throws IOException {
        if(!game) {
            ByteBuffer bytes=ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            check(b.length>=16 && b.length<=16+8192*8 && bytes.getInt()==0x314b4e49);
            int count=bytes.getInt();
            check(count>=0 && count<=8192 && count*8+16==b.length &&
                    Integer.compareUnsigned(bytes.getInt(),5)<0 && Integer.compareUnsigned(bytes.getInt(),3)<0);
            for(int j=0;j<count;j++) {
                int x=bytes.getShort()&65535,y=bytes.getShort()&65535;
                int pen=bytes.get()&255,weight=bytes.get()&255,start=bytes.get()&255,reserved=bytes.get()&255;
                check(x<640 && y>=56 && y<360 && pen<5 && weight<3 && start<2 &&
                        (j!=0 || start==1) && reserved==0);
            }
        } else if(i==0 || i==2) {
            String text=new String(b,StandardCharsets.UTF_8);
            check(text.indexOf('\0')<0 && text.endsWith("\n"));
            if(i==0)check(text.startsWith("set_id_home=") && text.contains("\nplayer_count=")
                    && (text.contains("\nmode=0\n") || text.contains("\nmode=1\n"))
                    && text.contains("\nbcc_type="));
            else check(text.startsWith("levelset=") && text.contains("\nplayers=")
                    && text.contains("\tscore=") && text.contains("\tlives=") && text.endsWith("}\n"));
        }
    }
    private static void write(FileChannel out,byte[] b) throws IOException {
        ByteBuffer buf=ByteBuffer.wrap(b);
        while(buf.hasRemaining())if(out.write(buf)<=0)throw new IOException("Save interrupted.");
    }
    void commit() throws Exception {
        check(lease.isValid() && Files.isDirectory(home,NOFOLLOW_LINKS) && Files.isDirectory(folder,NOFOLLOW_LINKS));
        check(!Files.exists(saved,NOFOLLOW_LINKS) || Files.isRegularFile(saved,NOFOLLOW_LINKS));
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(buffer);
        out.writeInt(game?0x57444731:0x57445031);
        boolean resumable=false;
        for(int i=0;i<names.length;i++) {
            Path p=folder.resolve(names[i]);
            if(game && i!=0 && Files.notExists(p,NOFOLLOW_LINKS)) {out.writeInt(-1); continue;}
            byte[] b=read(p,CAP);
            validate(i,b);
            out.writeInt(b.length);
            out.write(b);
            if(!game || i==2)resumable=true;
        }
        byte[] raw=buffer.toByteArray();
        Path temp=Files.createTempFile(root,"save-",".part");
        try {
            try(FileChannel file=FileChannel.open(temp,StandardOpenOption.WRITE,NOFOLLOW_LINKS)) {
                write(file,raw);
                write(file,hash(raw,raw.length));
                file.force(true);
            }
            Files.move(temp,saved,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            hasSave=resumable;
        } finally { Files.deleteIfExists(temp); }
    }
    private static void clean(Path p) throws IOException {
        if(!Files.isDirectory(p,NOFOLLOW_LINKS))return;
        Path dir=p.resolve(DIR);
        if(Files.isDirectory(dir,NOFOLLOW_LINKS)) {
            for(String n:GAME)Files.deleteIfExists(dir.resolve(n));
            Files.deleteIfExists(dir.resolve("themes"));
            Files.deleteIfExists(dir.resolve("levels"));
            Files.deleteIfExists(dir);
        }
        Files.deleteIfExists(p.resolve(PAD[0]));
        Files.delete(p);
    }
    private static void tidy(Path root) throws IOException {
        try(DirectoryStream<Path> stream=Files.newDirectoryStream(root)) {
            int n=0;
            for(Path child:stream) {
                if(++n>128)break;
                String name=child.getFileName().toString();
                try {
                    if(name.matches("run-[A-Za-z0-9_]{5,32}"))clean(child);
                    else if(name.matches("(pkg|save)-[A-Za-z0-9_]{5,32}\\.part") &&
                            Files.isRegularFile(child,NOFOLLOW_LINKS))Files.deleteIfExists(child);
                } catch(IOException ignored) { /* keep unexpected scratch data for diagnosis */ }
            }
        }
    }
    @Override public void close() {
        try { clean(home);cleaned=true; } catch(Exception ignored) {}
        lease.close();
    }
}
