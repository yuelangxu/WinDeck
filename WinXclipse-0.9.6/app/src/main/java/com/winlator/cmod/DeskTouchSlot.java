package com.winlator.cmod;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A dedicated scratch directory and single writer for each installed Linux
 * application. Released only after its last file has been published or discarded. */
enum DeskTouchSlot {
    PAD("linuxink","pad"), GAME("linuxbreakout","game");
    final String id;
    private final String stem;
    private Lease owner;

    DeskTouchSlot(String id,String stem){this.id=id;this.stem=stem;}

    static DeskTouchSlot forGame(boolean game){return game?GAME:PAD;}
    static DeskTouchSlot find(String id){
        if(PAD.id.equals(id))return PAD;
        if(GAME.id.equals(id))return GAME;
        return null;
    }
    static Path directory(Path path)throws IOException{
        try{Files.createDirectory(path);}
        catch(FileAlreadyExistsException present){/* Recheck both type and symlink status below. */}
        if(!Files.isDirectory(path,NOFOLLOW_LINKS))throw new IOException("Invalid Linux working directory.");
        return path;
    }
    Path work(Path base){return base.resolve(stem+".work");}
    Path profile(Path base){return base.resolve(stem+".profile");}
    private static IOException busy(){return new IOException("This Linux application is already open.");}

    // Never open a second descriptor for a lease held by this process. Closing
    // it could otherwise release process-scoped file locks on the same inode.
    synchronized Lease acquire(Path base)throws IOException{
        if(owner!=null)throw busy();
        Path work=directory(work(base));
        FileChannel channel=FileChannel.open(work.resolve("session.lock"),
                StandardOpenOption.CREATE,StandardOpenOption.WRITE,NOFOLLOW_LINKS);
        try{
            FileLock lock;
            try{lock=channel.tryLock();}
            catch(OverlappingFileLockException conflict){throw busy();}
            if(lock==null)throw busy();
            return owner=new Lease(channel,lock,work,profile(base));
        }catch(IOException|RuntimeException|Error error){
            try{channel.close();}catch(IOException ignored){}
            throw error;
        }
    }
    final class Lease implements AutoCloseable {
        final Path work,profile;
        private final FileChannel channel;
        private final FileLock lock;
        private Lease(FileChannel channel,FileLock lock,Path work,Path profile){
            this.channel=channel;this.lock=lock;this.work=work;this.profile=profile;
        }
        boolean isValid(){
            synchronized(DeskTouchSlot.this){return owner==this&&lock.isValid();}
        }
        @Override public void close(){
            synchronized(DeskTouchSlot.this){
                if(owner!=this)return;
                try{lock.release();}catch(IOException ignored){}
                try{channel.close();}catch(IOException ignored){}
                owner=null;
            }
        }
    }
}
