package com.winlator.cmod.space;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Process;
import android.system.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Temporary guest-side endpoint. No APK, persistent service, command execution or private package access. */
public final class GuestFolders {
    private static String fileId(Path path,boolean directory)throws IOException{
        try{
            StructStat st=Os.lstat(path.toString());
            if(directory?!OsConstants.S_ISDIR(st.st_mode):!OsConstants.S_ISREG(st.st_mode)||st.st_nlink!=1)
                throw new IOException("Unusable item.");
            return st.st_dev+"/"+st.st_ino;
        }catch(ErrnoException e){throw new IOException("File unavailable.");}
    }
    public static void main(String[] args){
        if(Process.myUid()!=2000||args.length!=0)return;
        try{
            // Supplied over the authorized shell's standard input, never the command line.
            byte[] secret=new byte[32];
            new DataInputStream(System.in).readFully(secret);
            String key=new String(secret,StandardCharsets.US_ASCII);
            String socket=SpaceExchange.endpoint(key);
            Path root=Paths.get("/storage/emulated/0/Download");
            if(!root.equals(root.toRealPath()))throw new IOException("No primary Download directory.");
            try(SpaceBridge files=new SpaceBridge(GuestFolders::fileId,null,null,root,null);
                    LocalServerSocket server=new LocalServerSocket(socket)){
                Thread limit=new Thread(()->{
                    try{Thread.sleep(15000);server.close();}catch(Exception ignored){}
                });
                limit.setDaemon(true);limit.start();
                try(LocalSocket client=server.accept()){
                    limit.interrupt();
                    if(client.getPeerCredentials().getUid()!=2000)return;
                    client.setSoTimeout(150000);
                    try(SpaceExchange wire=new SpaceExchange(client.getInputStream(),client.getOutputStream(),
                            client,()->true,key,true)){
                        wire.serve(files);
                    }
                }
            }
        }catch(Exception failure){
            System.err.println("WinDeck guest folder ended: "+failure.getClass().getSimpleName());
        }
    }
}

