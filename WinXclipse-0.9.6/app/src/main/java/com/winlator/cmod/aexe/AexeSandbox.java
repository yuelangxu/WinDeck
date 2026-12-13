package com.winlator.cmod.aexe;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.io.*;

/** Private, isolated service. The caller supplies a read-only snapshot and an unnamed scratch file. */
public final class AexeSandbox extends Service {
    static final String TOKEN="com.winlator.cmod.aexe.unpack.v1";
    private final Binder binder=new Binder() {
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) throws RemoteException {
            if(code==SplitVerification.TRANSACTION)return SplitVerification.receive(data,reply,flags);
            if(code!=FIRST_CALL_TRANSACTION || reply==null) return super.onTransact(code,data,reply,flags);
            data.enforceInterface(TOKEN);
            if(Binder.getCallingUid()==android.os.Process.myUid()) throw new SecurityException("Isolation required.");
            long budget=data.readLong();
            int dpi=data.readInt();
            byte[] answer=null;
            String[] resources=null;
            String error=null;
            try(ParcelFileDescriptor.AutoCloseInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.CREATOR.createFromParcel(data));
                ParcelFileDescriptor.AutoCloseOutputStream output=new ParcelFileDescriptor.AutoCloseOutputStream(
                    ParcelFileDescriptor.CREATOR.createFromParcel(data));
                ParcelFileDescriptor.AutoCloseInputStream spool=new ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.CREATOR.createFromParcel(data))) {
                Archive.require(data.dataAvail()==0);
                AexeSet selected=AexeSet.unpack(input.getChannel(),output.getChannel(),spool.getChannel(),
                    Build.SUPPORTED_ABIS,dpi,Build.VERSION.SDK_INT,budget);
                answer=selected.encode();
                if(Build.VERSION.SDK_INT>=30)resources=PrivateParts.preview(selected,spool.getChannel());
            } catch(IOException e){
                error=e.getClass()==IOException.class && e.getCause()==null && e.getMessage()!=null
                    ? e.getMessage() : "This Android package is incomplete or unsupported.";
            } catch(RuntimeException e){
                error="This Android package could not be unpacked.";
            }
            reply.writeNoException();
            reply.writeString(error);
            reply.writeByteArray(answer);
            reply.writeInt(resources==null?0:resources.length);
            if(resources!=null)for(String name:resources)reply.writeString(name);
            return true;
        }
    };
    @Override public IBinder onBind(Intent intent) { return binder; }
}
