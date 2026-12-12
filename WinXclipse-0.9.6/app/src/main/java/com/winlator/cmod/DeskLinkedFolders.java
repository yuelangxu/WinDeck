package com.winlator.cmod;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import com.winlator.cmod.space.SpaceExchange;
import java.io.IOException;

/** The file link is separate from the display. Never reuse a guest directory across pairings. */
final class DeskLinkedFolders implements AutoCloseable {
    private final DeskSpaceLease state=DeskStream.spaces;
    private volatile boolean closed;
    private volatile DeskSpaceLease.Ticket token;
    private volatile LocalSocket pending;
    private volatile SpaceExchange wire;
    SpaceExchange connect()throws IOException{
        SpaceExchange old=wire;
        if(old!=null&&old.active())return old;
        drop();
        if(closed)throw new IOException("Folder closed");
        DeskSpaceLease.Ticket next=state.openFiles();
        if(next==null)throw new IOException("Connect an Android space.");
        token=next;
        String endpoint=SpaceExchange.endpoint(next.id);
        LocalSocketAddress address=new LocalSocketAddress(endpoint,LocalSocketAddress.Namespace.ABSTRACT);
        long deadline=SystemClock.elapsedRealtime()+12500;
        try{
            while(!closed&&state.filesLive(next)&&SystemClock.elapsedRealtime()<deadline){
                LocalSocket socket=new LocalSocket();
                pending=socket;
                try{
                    socket.connect(address);
                    if(socket.getPeerCredentials().getUid()!=2000)throw new SecurityException("Not an ADB relay.");
                    socket.setSoTimeout(8000);
                    SpaceExchange local=new SpaceExchange(socket.getInputStream(),socket.getOutputStream(),
                            socket,()->!closed&&state.filesLive(next),next.id,false);
                    wire=local;
                    if(!local.active()){drop();break;}
                    pending=null;
                    return local;
                }catch(IOException e){
                    socket.close();
                    if(closed)break;
                    SystemClock.sleep(160);
                }
            }
            throw new IOException("The independent Android folder did not connect.");
        }finally{
            if(wire==null||closed)drop();
        }
    }
    void drop(){
        DeskSpaceLease.Ticket previous=token;token=null;
        state.closeFiles(previous);
        LocalSocket opening=pending;pending=null;
        if(opening!=null)try{opening.close();}catch(IOException ignored){}
        SpaceExchange active=wire;wire=null;
        if(active!=null)try{active.close();}catch(IOException ignored){}
    }
    @Override public void close(){closed=true;drop();}
}
