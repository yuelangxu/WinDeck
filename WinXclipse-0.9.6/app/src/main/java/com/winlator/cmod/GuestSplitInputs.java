package com.winlator.cmod;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.os.*;
import android.os.Process;
import android.system.*;
import com.winlator.cmod.aexe.PrivateParts;
import java.io.*;
import java.nio.channels.FileChannel;

/** Guest-side only. Validate the handed-off descriptors before initializing a single guest class. */
final class GuestSplitInputs implements Closeable {
    final ParcelFileDescriptor[] files;
    private final String key;
    private final long version;
    private boolean[] tables;
    private boolean baseAssets;
    private GuestSplitInputs(ParcelFileDescriptor[] files,String key,long version){
        this.files=files;this.key=key;this.version=version;
    }
    static GuestSplitInputs read(Parcel data)throws IOException{
        int count=data.readInt();
        if(!Process.isIsolated() || Build.VERSION.SDK_INT<30 || count<2 || count>PrivateParts.MAX_COUNT)
            throw new IOException("Invalid private resource set.");
        ParcelFileDescriptor[] files=new ParcelFileDescriptor[count];
        try{
            for(int i=0;i<count;i++){
                files[i]=data.readFileDescriptor();
                if(files[i]==null)throw new IOException("Missing private APK.");
            }
            return new GuestSplitInputs(files,data.readString(),data.readLong());
        }catch(IOException | RuntimeException e){release(files);throw e;}
    }
    java.nio.ByteBuffer verify(String pkg)throws Exception {
        if(!Process.isIsolated() || tables!=null)throw new SecurityException();
        ParcelFileDescriptor.AutoCloseInputStream[] inputs=new ParcelFileDescriptor.AutoCloseInputStream[files.length];
        FileChannel[] channels=new FileChannel[files.length];
        try{
            for(int i=0;i<files.length;i++){
                FileDescriptor fd=files[i].getFileDescriptor();
                StructStat st=Os.fstat(fd);
                if(!OsConstants.S_ISREG(st.st_mode) || st.st_nlink!=1 || (st.st_mode&0222)!=0 ||
                    (Os.fcntlInt(fd,OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE)!=OsConstants.O_RDONLY)
                    throw new IOException("Expected a read-only guest APK.");
                inputs[i]=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd));
                channels[i]=inputs[i].getChannel();
            }
            PrivateParts.VerifiedInputs actual=PrivateParts.verifyInputs(channels,key,pkg,version);
            tables=actual.tables;
            baseAssets=actual.baseAssets;
            return actual.dex;
        }finally{release(inputs);}
    }
    @TargetApi(30)
    void attach(Context isolatedContext)throws IOException{
        if(!Process.isIsolated() || tables==null || Build.VERSION.SDK_INT<30)throw new SecurityException();
        ResourcesLoader loader=new ResourcesLoader();
        int attached=0;
        // The base is first. Configuration APKs follow in verified split-name order.
        for(int i=0;i<files.length;i++){
            if(!tables[i] && !(i==0 && baseAssets))continue;
            try{
                Os.lseek(files[i].getFileDescriptor(),0,OsConstants.SEEK_SET);
            }catch(ErrnoException e){throw new IOException("Could not read a resource APK.",e);}
            loader.addProvider(ResourcesProvider.loadFromApk(files[i]));
            attached++;
        }
        if(attached!=0)isolatedContext.getResources().addLoaders(loader);
        android.util.Log.i("WinDeckGuest","Verified APKs="+files.length+" resource providers="+attached);
    }
    private static void release(Closeable[] handles){
        for(Closeable handle:handles)if(handle!=null)try{handle.close();}catch(IOException ignored){}
    }
    @Override public void close(){release(files);}
}
