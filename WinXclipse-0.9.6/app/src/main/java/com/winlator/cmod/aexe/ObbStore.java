package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Trusted caller supplies the platform's primary OBB root, never a path from an archive. */
final class ObbStore {
    interface Identity { Object read(Path file) throws IOException; }
    private final Identity identity;
    interface Receipt { void verify() throws IOException; }
    private static final long RESERVE=32L<<20;
    static final String ACCESS="Android denied access to the game data folder. Use the game's official installer.";
    static final String CONFLICT="Different game data already exists. WinDeck will not replace it.";
    static final String SPACE="Free more storage for the game and its expansion files.";
    private final Path root,folder;
    private final AexeSet set;
    private final byte[] buffer=new byte[65536];

    ObbStore(Path primary,AexeSet set,Identity identity)throws IOException {
        this.set=set;
        this.identity=Objects.requireNonNull(identity);
        root=primary;
        folder=root.resolve(set.packageName);
        if(!root.isAbsolute() || !folder.normalize().equals(folder) ||
           !root.equals(folder.getParent()) || set.game.files.isEmpty()) throw new IOException(ACCESS);
    }
    private static void directory(Path path)throws IOException {
        if(!Files.isDirectory(path,NOFOLLOW_LINKS) || !path.toRealPath().equals(path))
            throw new IOException(ACCESS);
        for(Path p=path;p!=null;p=p.getParent())
            if(Files.isSymbolicLink(p))throw new IOException(ACCESS);
    }
    private Path destination(ObbData.Blob blob)throws IOException {
        Path child=folder.resolve(blob.leaf);
        if(!folder.equals(child.getParent()) || !child.normalize().equals(child))
            throw new IOException(ACCESS);
        return child;
    }
    private static BasicFileAttributes attrs(Path p)throws IOException {
        BasicFileAttributes a=Files.readAttributes(p,BasicFileAttributes.class,NOFOLLOW_LINKS);
        if(!a.isRegularFile() || a.isSymbolicLink())throw new IOException(CONFLICT);
        return a;
    }
    private void verify(Path output,ObbData.Blob blob)throws IOException {
        BasicFileAttributes before=attrs(output);
        if(before.size()!=blob.length)throw new IOException(CONFLICT);
        Object key=identity.read(output);
        MessageDigest hash=AexeSet.sha();
        try(FileChannel file=FileChannel.open(output,READ,NOFOLLOW_LINKS)){
            transfer(file,0,blob.length,null,hash);
            if(file.size()!=blob.length)throw new IOException(CONFLICT);
        }
        BasicFileAttributes after=attrs(output);
        if(after.size()!=blob.length || key==null || !key.equals(identity.read(output)) ||
           !MessageDigest.isEqual(hash.digest(),blob.hash))throw new IOException(CONFLICT);
    }
    private void transfer(FileChannel in,long offset,long length,FileChannel out,MessageDigest digest)throws IOException {
        ByteBuffer block=ByteBuffer.wrap(buffer);
        for(long i=0;i<length;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            int n=(int)Math.min(length-i,buffer.length);
            block.clear();block.limit(n);
            Archive.read(in,offset+i,block);
            digest.update(buffer,0,n);
            block.flip();
            if(out!=null)while(block.hasRemaining())
                if(out.write(block)<=0)throw new IOException("Game data write failed.");
            i+=n;
        }
    }

    // No mutation during preflight. An unknown permission state must never be treated as "missing".
    long check(long free,long apkBytes)throws IOException {
        directory(root);
        boolean absent=Files.notExists(folder,NOFOLLOW_LINKS);
        if(!absent)directory(folder);
        long missing=0;
        for(ObbData.Blob blob:set.game.files){
            Path target=destination(blob);
            if(absent || Files.notExists(target,NOFOLLOW_LINKS))missing+=blob.length;
            else verify(target,blob);
        }
        if(missing>0 && !Files.isWritable(absent?root:folder))throw new IOException(ACCESS);
        if(free<missing+apkBytes+RESERVE)throw new IOException(SPACE);
        return missing;
    }

    // No REPLACE_EXISTING or rename that could race another installer into overwriting a file.
    void install(FileChannel spool,long free,Receipt receipt)throws IOException {
        receipt.verify();
        check(free,0);
        receipt.verify();
        if(Files.notExists(folder,NOFOLLOW_LINKS))Files.createDirectory(folder);
        directory(folder);
        Map<Path,Object> created=new LinkedHashMap<>();
        boolean done=false;
        try{
            for(ObbData.Blob blob:set.game.files){
                receipt.verify();
                directory(folder);
                Path output=destination(blob);
                if(Files.notExists(output,NOFOLLOW_LINKS)){
                    try(FileChannel file=FileChannel.open(output,CREATE_NEW,WRITE,NOFOLLOW_LINKS)){
                        Object key=identity.read(output);
                        if(key==null)throw new IOException(ACCESS);
                        created.put(output,key);
                        MessageDigest hash=AexeSet.sha();
                        transfer(spool,blob.offset,blob.length,file,hash);
                        if(!MessageDigest.isEqual(hash.digest(),blob.hash))throw new IOException("Staged game data changed.");
                        file.force(true);
                    }
                }
            }
            for(ObbData.Blob blob:set.game.files){
                directory(folder);
                verify(destination(blob),blob);
            }
            receipt.verify();
            done=true;
        }finally{
            if(!done)for(Map.Entry<Path,Object> item:created.entrySet()){
                try{
                    directory(folder);
                    Object key=item.getValue();
                    if(key!=null && key.equals(identity.read(item.getKey())))Files.delete(item.getKey());
                }catch(IOException | RuntimeException ignored){ /* preserve an unknown/replaced file */ }
            }
        }
    }
}
