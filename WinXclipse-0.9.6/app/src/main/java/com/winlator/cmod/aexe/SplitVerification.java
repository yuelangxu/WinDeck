package com.winlator.cmod.aexe;

import android.annotation.TargetApi;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Log;
import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-APK authentication on a fresh instance of the existing, non-exported isolated unpacker.
 * Only read-only APK descriptors cross the boundary. No path, guest class or command crosses it.
 */
@TargetApi(30)
public final class SplitVerification {
    static final int TRANSACTION=IBinder.FIRST_CALL_TRANSACTION+1;
    private static final String TOKEN="com.winlator.cmod.aexe.verify.v1";
    private static final int RECEIPT=0x57565331;
    private static final int MAX_REQUEST=4096;
    private static final int BIND_MS=5500,WORK_MS=12000;
    private SplitVerification(){}
    private static final class Worker {
        // Serialization bounds live isolated instances, both on import and during catalog updates.
        static final Semaphore gate=new Semaphore(1,true);
        static final ThreadPoolExecutor ipc=new ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(1),job->{
                Thread thread=new Thread(job,"WD-APK-proof");
                thread.setDaemon(true);
                return thread;
            });
    }
    private static String classification(Throwable problem){
        for(int i=0;i<6 && problem!=null;i++,problem=problem.getCause()){
            if(problem instanceof LinkageError)return "library linkage";
            if(problem instanceof java.security.NoSuchAlgorithmException ||
                    problem instanceof java.security.ProviderException)return "crypto provider";
            if(problem instanceof android.system.ErrnoException)return "descriptor";
            if(problem instanceof TimeoutException)return "timeout";
            if(problem instanceof RemoteException)return "transport";
            if(problem instanceof RejectedExecutionException)return "worker busy";
        }
        return "rejected";
    }
    private static IOException failure(){return new IOException("Private APK verification unavailable.");}
    private static void check(boolean valid)throws IOException{if(!valid)throw failure();}
    private static void quiet(Closeable[] all){
        for(Closeable object:all)if(object!=null)try{object.close();}catch(IOException ignored){}
    }
    private static boolean regular(StructStat st,int owner){
        return OsConstants.S_ISREG(st.st_mode) && st.st_nlink==1 && (st.st_mode&0222)==0 &&
            st.st_uid==owner && st.st_size>=100 && st.st_size<=(32L<<20);
    }
    private static StructStat readOnly(FileDescriptor fd,int owner)throws Exception{
        StructStat st=Os.fstat(fd);
        check(regular(st,owner) && (Os.fcntlInt(fd,OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE)==OsConstants.O_RDONLY);
        return st;
    }
    private static final class Connection implements ServiceConnection {
        final CountDownLatch ready=new CountDownLatch(1);
        volatile IBinder handle;
        @Override public void onServiceConnected(ComponentName name,IBinder service){handle=service;ready.countDown();}
        @Override public void onServiceDisconnected(ComponentName name){handle=null;ready.countDown();}
        @Override public void onNullBinding(ComponentName name){onServiceDisconnected(name);}
        @Override public void onBindingDied(ComponentName name){onServiceDisconnected(name);}
    }

    /** Called in an existing background job. No persistence, cache, approval state or fallback. */
    @SuppressWarnings("deprecation")
    public static void requireAll(Context owner,File folder,String key,String pkg,long version,String[] names,
                                  byte[] currentCertificate)throws IOException{
        check(Build.VERSION.SDK_INT>=30 && Build.VERSION.SDK_INT<=37 && Build.VERSION.PREVIEW_SDK_INT==0 &&
            Looper.myLooper()!=Looper.getMainLooper() && !Process.isIsolated() && owner!=null &&
            folder!=null && key!=null && key.matches("[0-9a-f]{64}") && pkg!=null && pkg.length()<=255 &&
            names!=null && names.length>=1 && names.length<PrivateParts.MAX_COUNT && version>0 &&
            currentCertificate!=null && currentCertificate.length>0 && currentCertificate.length<=16384);
        final Context app=owner.getApplicationContext();
        check(new File(app.getNoBackupFilesDir(),"GuestPackages").equals(folder.getParentFile()));
        final String[] ordered=names.clone();
        for(int i=0;i<ordered.length;i++)check(PrivateParts.config(ordered[i]) &&
            (i==0 || ordered[i-1].compareTo(ordered[i])<0));
        final File[] files=PrivateParts.files(folder);
        check(files.length==ordered.length+1);
        final byte[] identity=AexeSet.sha().digest(currentCertificate);
        final Connection connection=new Connection();
        boolean locked=false,bound=false;
        Future<Integer> pending=null;
        String step="isolation";
        try{
            Intent explicit=new Intent(app,AexeSandbox.class);
            ServiceInfo info=app.getPackageManager().getServiceInfo(explicit.getComponent(),0);
            check(!info.exported && info.enabled && app.getPackageName().equals(info.packageName) &&
                (info.flags&ServiceInfo.FLAG_ISOLATED_PROCESS)!=0);
            step="queue";
            locked=Worker.gate.tryAcquire(BIND_MS+WORK_MS,TimeUnit.MILLISECONDS);
            check(locked);
            step="bind";
            UUID id=UUID.randomUUID();
            bound=app.bindIsolatedService(explicit,Context.BIND_AUTO_CREATE,
                "proof"+id.toString().replace("-",""),app.getMainExecutor(),connection);
            check(bound && connection.ready.await(BIND_MS,TimeUnit.MILLISECONDS));
            IBinder binder=connection.handle;
            check(binder!=null && binder.isBinderAlive());
            step="authenticated receipt";
            pending=Worker.ipc.submit(()->request(binder,id,files,key,pkg,version,ordered,identity));
            int verifierUid=pending.get(WORK_MS+1500,TimeUnit.MILLISECONDS);
            check(verifierUid>0 && verifierUid!=Process.myUid());
            Log.i("WinDeckGuest","Authenticated APKs="+files.length+" verifier uid="+verifierUid+" host="+Process.myUid());
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
            throw failure();
        }catch(Exception | LinkageError failed){
            Log.w("WinDeckGuest","Private APK verification failed at "+step+" ("+classification(failed)+")");
            throw failure();
        }finally{
            if(pending!=null && !pending.isDone()){
                pending.cancel(true);
                Worker.ipc.purge();
            }
            if(bound)try{app.unbindService(connection);}catch(RuntimeException ignored){}
            if(locked)Worker.gate.release();
        }
    }

    private static int request(IBinder service,UUID id,File[] files,String key,String pkg,long version,
                                   String[] names,byte[] identity)throws Exception{
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        ParcelFileDescriptor[] pinned=new ParcelFileDescriptor[files.length];
        try{
            data.writeInterfaceToken(TOKEN);
            data.writeLong(id.getMostSignificantBits());data.writeLong(id.getLeastSignificantBits());
            data.writeInt(files.length);
            data.writeString(key);data.writeString(pkg);data.writeLong(version);
            for(String name:names)data.writeString(name);
            data.writeByteArray(identity);
            for(int i=0;i<files.length;i++){
                StructStat before=Os.lstat(files[i].getPath());
                check(regular(before,Process.myUid()));
                pinned[i]=ParcelFileDescriptor.open(files[i],ParcelFileDescriptor.MODE_READ_ONLY);
                StructStat opened=readOnly(pinned[i].getFileDescriptor(),Process.myUid());
                check(before.st_dev==opened.st_dev && before.st_ino==opened.st_ino && before.st_size==opened.st_size);
                data.writeFileDescriptor(pinned[i].getFileDescriptor());
            }
            check(data.dataSize()<=MAX_REQUEST && service.transact(TRANSACTION,data,reply,0));
            check(!reply.hasFileDescriptors() && reply.dataSize()==28 && reply.readInt()==RECEIPT);
            int uid=reply.readInt();
            check(uid>0 && uid!=Process.myUid() && reply.readInt()==files.length &&
                reply.readLong()==id.getMostSignificantBits() && reply.readLong()==id.getLeastSignificantBits() &&
                reply.dataAvail()==0);
            return uid;
        }finally{quiet(pinned);data.recycle();reply.recycle();}
    }

    /** Executed only on an isolated Binder thread, before any guest can be created. */
    static boolean receive(Parcel data,Parcel reply,int flags)throws RemoteException{
        if(reply==null || (flags&IBinder.FLAG_ONEWAY)!=0 || Build.VERSION.SDK_INT<30 ||
            !Process.isIsolated() || Binder.getCallingUid()==Process.myUid() ||
            Looper.myLooper()==Looper.getMainLooper() || data.dataSize()>MAX_REQUEST)return false;
        data.enforceInterface(TOKEN);
        int caller=Binder.getCallingUid();
        Handler main=new Handler(Looper.getMainLooper());
        AtomicBoolean live=new AtomicBoolean(true);
        Runnable timeout=()->{
            if(live.compareAndSet(true,false) && Process.isIsolated())Process.killProcess(Process.myPid());
        };
        if(!main.postDelayed(timeout,WORK_MS))return false;
        String stage="metadata";
        try{
            long hi=data.readLong(),lo=data.readLong();
            int count=data.readInt();
            check(count>=2 && count<=PrivateParts.MAX_COUNT);
            String key=data.readString(),pkg=data.readString();
            long version=data.readLong();
            String[] names=new String[count-1];
            for(int i=0;i<names.length;i++)names[i]=data.readString();
            byte[] identity=new byte[32];
            data.readByteArray(identity);
            stage="read-only file identity";
            ParcelFileDescriptor[] descriptors=new ParcelFileDescriptor[count];
            ParcelFileDescriptor.AutoCloseInputStream[] streams=new ParcelFileDescriptor.AutoCloseInputStream[count];
            FileChannel[] channels=new FileChannel[count];
            long total=0;
            try{
                for(int i=0;i<count;i++){
                    descriptors[i]=data.readFileDescriptor();
                    check(descriptors[i]!=null);
                    StructStat st=readOnly(descriptors[i].getFileDescriptor(),caller);
                    check((total+=st.st_size)<=(32L<<20));
                    streams[i]=new ParcelFileDescriptor.AutoCloseInputStream(descriptors[i]);
                    descriptors[i]=null;
                    channels[i]=streams[i].getChannel();
                }
                check(data.dataAvail()==0);
                stage="signature and manifest";
                PrivateParts.verifySignedBindings(channels,key,pkg,version,names,identity,Build.VERSION.SDK_INT);
            }finally{quiet(streams);quiet(descriptors);}
            check(live.compareAndSet(true,false));
            reply.writeInt(RECEIPT);reply.writeInt(Process.myUid());reply.writeInt(count);
            reply.writeLong(hi);reply.writeLong(lo);
        }catch(Exception | LinkageError failed){
            Log.w("WinDeckGuest","Isolated APK verification stopped at "+stage+" ("+classification(failed)+")");
            reply.writeInt(0);
        }finally{live.set(false);main.removeCallbacks(timeout);}
        return true;
    }
}
