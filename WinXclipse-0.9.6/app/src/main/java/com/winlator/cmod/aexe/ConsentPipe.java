package com.winlator.cmod.aexe;

import android.content.Context;
import android.os.*;
import java.io.*;

/** One authenticated read. No provider, filesystem path, remote command, writable file or URI grant. */
final class ConsentPipe extends Binder implements Closeable {
    private final Context app;
    private final ConsentRules.Lease<ParcelFileDescriptor> lease;
    private final String pkg;
    private final long version,size;
    private final byte[] digest;
    volatile boolean delivered;

    ConsentPipe(Context app,ParcelFileDescriptor fd,AexeSet set,String id,int uid)throws IOException{
        this.app=app;
        size=ConsentPeer.verifyFile(fd,fd.getStatSize());
        pkg=set.packageName;
        version=set.versionCode;
        digest=ConsentRules.digest(set);
        lease=new ConsentRules.Lease<>(fd,id,uid,SystemClock.elapsedRealtime());
    }
    @Override protected boolean onTransact(int code,Parcel request,Parcel reply,int flags)throws RemoteException{
        if(code!=IBinder.FIRST_CALL_TRANSACTION || reply==null || (flags&IBinder.FLAG_ONEWAY)!=0)return false;
        request.enforceInterface(ConsentRules.TOKEN);
        int uid=Binder.getCallingUid();
        String supplied=request.readString();
        if(request.dataAvail()!=0 || !ConsentRules.validTicket(supplied))throw new SecurityException();
        // Resolve the captured caller UID with the host's own package visibility.
        long identity=Binder.clearCallingIdentity();
        try{
            ConsentPeer.require(app,ConsentRules.CLIENT,uid);
            try(ParcelFileDescriptor fd=lease.take(supplied,uid,true,SystemClock.elapsedRealtime())){
                ConsentPeer.verifyFile(fd,size);
                reply.writeNoException();
                reply.writeString(pkg);
                reply.writeLong(version);
                reply.writeLong(size);
                reply.writeByteArray(digest);
                fd.writeToParcel(reply,Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
                delivered=true;
            }
        }catch(IOException | RuntimeException denied){
            throw new SecurityException("The installer request is unavailable.");
        }finally{Binder.restoreCallingIdentity(identity);}
        return true;
    }
    @Override public void close(){lease.close();}
}
