package com.winlator.cmod.aexe;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.system.*;
import com.winlator.cmod.DeskPrompt;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

/** Android 8+. Only call capture from the trusted storage resolver under its workspace lock. */
public final class AexeInstaller {
    private AexeInstaller() {}
    private static final long RESERVE=32L<<20;
    private static final AtomicBoolean BUSY=new AtomicBoolean();

    private static final class Scratch implements Closeable {
        final ParcelFileDescriptor read,write;
        Scratch(Context c)throws IOException {
            File path=File.createTempFile("aexe-", ".tmp",c.getCacheDir().getCanonicalFile());
            ParcelFileDescriptor r=null,w=null;
            try {
                r=ParcelFileDescriptor.open(path,ParcelFileDescriptor.MODE_READ_ONLY);
                w=ParcelFileDescriptor.open(path,ParcelFileDescriptor.MODE_WRITE_ONLY);
                Files.delete(path.toPath());
                read=r; write=w;
            } catch(IOException|RuntimeException failed) {
                quiet(r);quiet(w);path.delete();throw failed;
            }
        }
        @Override public void close(){quiet(read);quiet(write);}
    }

    private static void quiet(Closeable item){
        if(item!=null) try{item.close();}catch(IOException ignored){}
    }
    private static void background() throws IOException {
        if(Looper.myLooper()==Looper.getMainLooper()) throw new IOException("Use the file worker.");
    }
    private static boolean visible(Activity a){return !a.isDestroyed() && !a.isFinishing();}
    private static void message(Activity a,String text){
        if(visible(a)) DeskPrompt.message(a,"Android installation",text);
    }

    public static final class Source implements Closeable {
        private final Scratch snapshot;
        private final Context app;
        private boolean consumed;
        private Source(Context app,Scratch snapshot){this.app=app;this.snapshot=snapshot;}
        @Override public synchronized void close(){consumed=true;snapshot.close();}

        /** Call on a worker after leaving the workspace lock. A failure never falls back to host parsing. */
        public synchronized Prepared unpack() throws IOException {
            background();
            if(consumed) throw new IOException("Reopen this download.");
            consumed=true;
            try(Scratch in=snapshot;Scratch scratch=new Scratch(app)) {
                if(!BUSY.compareAndSet(false,true)) throw new IOException("Another package is being prepared.");
                try {
                    Profile profile=new Profile();
                    byte[] encoded=call(app,in.read,scratch,profile);
                    scratch.write.close();
                    AexeSet set=AexeSet.decode(encoded,scratch.read.getStatSize());
                    if(set.packageName.equals(app.getPackageName()) || !ConsentRules.safeTarget(set.packageName)) throw new IOException("Use the official WinDeck update channel.");
                    if(app.getCacheDir().getUsableSpace()<set.installBytes+RESERVE)
                        throw new IOException("Free some space before installing this app.");
                    ParcelFileDescriptor original=ConsentPeer.available(app)?
                        ParcelFileDescriptor.dup(in.read.getFileDescriptor()):null;
                    try{
                        return new Prepared(set,ParcelFileDescriptor.dup(scratch.read.getFileDescriptor()),original,profile.names);
                    }catch(IOException | RuntimeException e){quiet(original);throw e;}
                } finally {BUSY.set(false);}
            }
        }
    }

    /** Byte copy only. No archive parser, APK loader or raw path supplied by the download. */
    public static Source capture(Context c, File approvedFile)throws IOException {
        return capture(c,approvedFile,null);
    }
    static Source capture(Context c,File approvedFile,String expectedHash)throws IOException {
        background();
        if(!AexeSet.accepts(approvedFile.getName()) || !approvedFile.isAbsolute() ||
            !approvedFile.equals(approvedFile.getCanonicalFile())) throw new IOException("Choose a local Android package.");
        Context app=c.getApplicationContext();
        Scratch temp=new Scratch(app);
        boolean pass=false;
        try {
            StructStat before=Os.lstat(approvedFile.getPath());
            if(!OsConstants.S_ISREG(before.st_mode) || before.st_nlink!=1 || before.st_size<22 ||
                before.st_size>ObbData.OUTER || app.getCacheDir().getUsableSpace()<before.st_size+RESERVE)
                throw new IOException("Choose a complete package under 4 GiB (APKs up to 2 GiB) and check free space.");
            try(ParcelFileDescriptor.AutoCloseInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.open(approvedFile,ParcelFileDescriptor.MODE_READ_ONLY));
                OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(temp.write)){
                StructStat active=Os.fstat(input.getFD());
                if(active.st_dev!=before.st_dev || active.st_ino!=before.st_ino ||
                    active.st_nlink!=1 || active.st_size!=before.st_size) throw changed();
                AexeSet.snapshot(input,out,before.st_size,expectedHash);
                StructStat after=Os.fstat(input.getFD());
                if(after.st_size!=before.st_size || after.st_mtime!=before.st_mtime ||
                    after.st_ctime!=before.st_ctime || after.st_nlink!=1) throw changed();
            }
            pass=true;
            return new Source(app,temp);
        } catch(ErrnoException e){throw changed();}
        finally {if(!pass) temp.close();}
    }

    private static IOException changed(){return new IOException("The download changed. Open it again.");}

    private static final class Profile { String[] names; }
    @SuppressWarnings("deprecation")
    private static byte[] call(Context app,ParcelFileDescriptor input,Scratch spool,Profile profile)throws IOException {
        IOException missing=new IOException("The isolated WinDeck unpacker is unavailable.");
        Intent explicit=new Intent(app,AexeSandbox.class);
        try {
            ServiceInfo info=app.getPackageManager().getServiceInfo(explicit.getComponent(),0);
            if(info.exported || (info.flags & ServiceInfo.FLAG_ISOLATED_PROCESS)==0) throw missing;
        } catch(PackageManager.NameNotFoundException e){throw missing;}
        final class Connection implements ServiceConnection {
            final CountDownLatch ready=new CountDownLatch(1);
            volatile IBinder channel;
            public void onServiceConnected(ComponentName name,IBinder binder){channel=binder;ready.countDown();}
            public void onServiceDisconnected(ComponentName name){channel=null;ready.countDown();}
            public void onNullBinding(ComponentName name){ready.countDown();}
            public void onBindingDied(ComponentName name){channel=null;ready.countDown();}
        }
        Connection service=new Connection();
        if(!app.bindService(explicit,service,Context.BIND_AUTO_CREATE)) throw missing;
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try {
            if(!service.ready.await(12,TimeUnit.SECONDS)) throw missing;
            IBinder binder=service.channel;
            if(binder==null) throw missing;
            data.writeInterfaceToken(AexeSandbox.TOKEN);
            data.writeLong(app.getCacheDir().getUsableSpace()-RESERVE);
            data.writeInt(app.getResources().getDisplayMetrics().densityDpi);
            input.writeToParcel(data,0);spool.write.writeToParcel(data,0);spool.read.writeToParcel(data,0);
            if(!binder.transact(IBinder.FIRST_CALL_TRANSACTION,data,reply,0)) throw missing;
            reply.readException();
            String error=reply.readString();
            if(error!=null) throw new IOException(error);
            byte[] answer=reply.createByteArray();
            int count=reply.dataAvail()==0?0:reply.readInt();
            Archive.require(count==0 || (count>=2 && count<=PrivateParts.MAX_COUNT));
            if(count>0){
                profile.names=new String[count];
                for(int i=0;i<count;i++){
                    String name=reply.readString();
                    Archive.require(i==0?"".equals(name):PrivateParts.config(name));
                    profile.names[i]=name;
                }
            }
            Archive.require(reply.dataAvail()==0);
            return answer;
        } catch(InterruptedException e){Thread.currentThread().interrupt();throw missing;}
        catch(RemoteException|RuntimeException e){throw missing;}
        finally {data.recycle();reply.recycle();app.unbindService(service);}
    }

    public static final class Prepared implements Closeable {
        public final AexeSet info;
        private final ParcelFileDescriptor.AutoCloseInputStream spool;
        private final AtomicBoolean used=new AtomicBoolean();
        private final ParcelFileDescriptor original;
        private final String[] resourceNames;
        private Prepared(AexeSet info,ParcelFileDescriptor fd,ParcelFileDescriptor original,String[] resourceNames){
            this.resourceNames=resourceNames;
            this.original=original;
            this.info=info; spool=new ParcelFileDescriptor.AutoCloseInputStream(fd);
        }
        @Override public void close(){used.set(true);quiet(original);quiet(spool);}

        /**
         * Show on the UI thread. The host controls workspace validity and the optional legacy
         * single-APK route. On a guest call with the guest activity and no legacy callback.
         */
        public void review(Activity owner,Executor worker,BooleanSupplier current,Runnable refresh,
                           Consumer<File> singleApk) {
            review(owner,worker,current,refresh,singleApk,null);
        }
        public void review(Activity owner,Executor worker,BooleanSupplier current,Runnable refresh,
                           Consumer<File> singleApk,PrivateParts.Install installParts) {
            review(owner,worker,current,refresh,singleApk,installParts,text->message(owner,text));
        }
        public void review(Activity owner,Executor worker,BooleanSupplier current,Runnable refresh,
                           Consumer<File> singleApk,PrivateParts.Install installParts,Consumer<String> warn) {
            if(!visible(owner) || !current.getAsBoolean() || used.get()){close();return;}
            boolean privateFirst=singleApk!=null && ConsentRules.eligible(info);
            boolean partChoice=Build.VERSION.SDK_INT>=30 && installParts!=null && resourceNames!=null &&
                info.count==resourceNames.length && info.omitted==0 && info.expansionBytes()==0;
            String system=original==null?"Tablet installer":"WinDeck Installer";
            String detail=partChoice?
                "Install a private copy in WinDeck and open it in an isolated window. Only the main APK supplies code. "+
                "The private copy has no host permissions. Only the separate system option installs on this device.\n\nResource APKs: "+
                String.join(", ",java.util.Arrays.copyOfRange(resourceNames,1,resourceNames.length))+".":
                privateFirst?
                "WinDeck options can install compatible apps privately. The system option installs on this Android device.":
                "The system option installs on this Android device. Android must confirm the installation.";
            if(original!=null)detail+=" WinDeck Installer will check a read-only copy of this download.";
            DeskPrompt dialog=new DeskPrompt(owner)
                .setTitle("Install Android app")
                .setMessage(info.packageName+"\nVersion code "+info.versionCode+"  ·  "+info.count+
                    (info.count==1?" APK":" APKs")+(info.omitted==0?"":"  ·  "+info.omitted+" variants skipped")+
                    AndroidObb.summary(info)+"\n\n"+detail+" Only install apps you trust.")
                .setNegativeButton("Cancel",null);
            DialogInterface.OnClickListener confirm=(d,w)->{
                if(!current.getAsBoolean() || !used.compareAndSet(false,true))return;
                if(original!=null){
                    try{
                        ConsentRelay.request(owner,info,original,()->{
                            // DeskWeb queues a catalog refresh until focus returns. No file is reopened.
                            if(visible(owner) && refresh!=null)refresh.run();
                        });
                    }catch(IOException | RuntimeException denied){
                        message(owner,"Verified installer unavailable or busy. Reopen the download to retry.");
                    }finally{close();}
                    return;
                }
                if(!owner.getPackageManager().canRequestPackageInstalls()){
                    close();
                    new DeskPrompt(owner).setTitle("Installation permission needed")
                        .setMessage("To continue, allow this source in Android settings, then reopen the download.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Settings",(v,i)->{
                            try{owner.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:"+owner.getPackageName())));}
                            catch(RuntimeException e){message(owner,"Android installation settings are unavailable.");}
                        }).show();
                    return;
                }
                backgroundJob(owner,worker,current,refresh,null);
            };
            if(partChoice){
                dialog.setPositiveButton("Install in WinDeck",(d,w)->{
                    if(!current.getAsBoolean() || !used.compareAndSet(false,true))return;
                    try{worker.execute(()->{
                        try{
                            background();
                            PrivateParts bundle=new PrivateParts(info,resourceNames,spool.getChannel());
                            Runnable launch=installParts.save(bundle);
                            owner.runOnUiThread(()->{
                                if(visible(owner) && current.getAsBoolean() && launch!=null)launch.run();
                            });
                        }catch(Exception failure){
                            owner.runOnUiThread(()->{
                                if(visible(owner)&&current.getAsBoolean())warn.accept(
                                    "The full signed resource set could not be verified. No app was installed.");
                            });
                        }finally{close();}
                    });}catch(RuntimeException e){close();message(owner,"The installation worker is unavailable.");}
                });
                dialog.setNeutralButton(system,confirm);
            }else if(privateFirst){
                dialog.setPositiveButton("WinDeck options",(d,w)->{
                    if(current.getAsBoolean() && used.compareAndSet(false,true))
                        backgroundJob(owner,worker,current,refresh,singleApk);
                });
                dialog.setNeutralButton(system,confirm);
            }else dialog.setPositiveButton(system,confirm);
            try{
                Dialog open=dialog.create();
                open.setOnDismissListener(d->{if(!used.get())close();});
                open.show();
            }catch(RuntimeException failure){close();throw failure;}
        }

        private void backgroundJob(Activity a,Executor worker,BooleanSupplier valid,Runnable refresh,Consumer<File> legacy){
            try{worker.execute(()->{
                try{
                    if(legacy!=null){
                        File apk=saveSingle(a);
                        a.runOnUiThread(()->{if(visible(a)&&valid.getAsBoolean())legacy.accept(apk);});
                    } else {
                        AndroidObb game=AndroidObb.prepare(a,info,spool.getFD());
                        try{
                            int id=stage(a);
                            try{
                                a.runOnUiThread(()->{
                                    try{
                                        if(!visible(a)||!valid.getAsBoolean()){
                                            abandon(a,id);
                                            if(game!=null)game.cancel();
                                            return;
                                        }
                                        AexeResult.commit(a,id,info,refresh,game);
                                    }catch(Exception e){
                                        abandon(a,id);
                                        if(game!=null)game.cancel();
                                        message(a,"Could not request Android installation.");
                                    }
                                });
                            }catch(RuntimeException e){abandon(a,id);throw e;}
                        }catch(IOException | RuntimeException e){if(game!=null)game.cancel();throw e;}
                    }
                } catch(Exception e){a.runOnUiThread(()->message(a,info.expansionBytes()>0?AndroidObb.hint(e):"Could not prepare the installation. Check storage and installation permissions."));}
                finally{close();}
            });}catch(RuntimeException e){close();message(a,"The installation worker is unavailable.");}
        }

        private File saveSingle(Context c)throws IOException {
            File root=new File(c.getFilesDir().getCanonicalFile(),"DeckApks");
            if(Files.notExists(root.toPath(),LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(root.toPath());
            if(!Files.isDirectory(root.toPath(),LinkOption.NOFOLLOW_LINKS)||!root.equals(root.getCanonicalFile())) throw changed();
            File file=File.createTempFile("aexe-", ".apk",root);
            boolean ok=false;
            try {
                try(OutputStream o=Files.newOutputStream(file.toPath(),StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                    info.copy(0,spool.getChannel(),o);
                }
                if(!file.setReadOnly()) throw changed();
                ok=true;return file;
            }finally{if(!ok)file.delete();}
        }

        private int stage(Context context)throws IOException {
            background();
            PackageInstaller installer=context.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(info.packageName);
            params.setSize(info.installBytes);
            if(Build.VERSION.SDK_INT>=31)
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            int id=installer.createSession(params);
            boolean staged=false;
            try {
                try(PackageInstaller.Session session=installer.openSession(id)){
                    FileChannel bytes=spool.getChannel();
                    for(int i=0;i<info.count;i++){
                        try(OutputStream out=session.openWrite(info.filename(i),0,info.length(i))){
                            info.copy(i,bytes,out);
                            session.fsync(out);
                        }
                    }
                }
                staged=true;
                return id;
            } finally {if(!staged) abandon(context,id);}
        }
    }
    static void abandon(Context c,int id){
        try{c.getPackageManager().getPackageInstaller().abandonSession(id);}catch(RuntimeException ignored){}
    }
}
