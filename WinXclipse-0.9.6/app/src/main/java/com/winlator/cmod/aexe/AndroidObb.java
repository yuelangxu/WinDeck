package com.winlator.cmod.aexe;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.*;
import android.os.*;
import android.system.*;
import android.widget.Toast;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** No UI path, filesystem root or install outcome can be supplied by the downloaded archive. */
public final class AndroidObb implements Closeable {
    private static final String PREFS="aexe_obb_pending_v1";
    private static final Set<String> active=Collections.synchronizedSet(new HashSet<>());
    private final Context app;
    private final AexeSet set;
    private final File root;
    private final ObbStore store;
    private final ParcelFileDescriptor.AutoCloseInputStream data;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final SharedPreferences prefs;
    private final String previous;
    private long updated;
    private int uid;

    static String summary(AexeSet info) {
        if(info.expansionBytes()==0)return "";
        StringBuilder text=new StringBuilder("\n\nGame data in Android/obb/").append(info.packageName).append('/');
        for(ObbData.Blob blob:info.game.files)
            text.append("\n").append(blob.leaf).append(" (").append(blob.length).append(" bytes)");
        return text.append("\nThe APK signature does not cover game data. Continue only if you trust the source. Keep WinDeck open until verification finishes.").toString();
    }

    static String hint(Exception ex) {
        String value=ex.getMessage();
        if(ObbStore.CONFLICT.equals(value) || ObbStore.SPACE.equals(value) || ObbStore.ACCESS.equals(value))return value;
        return "Cannot prepare game data. Check storage, installer access and the original download.";
    }

    @SuppressWarnings("deprecation")
    private static File primary(Context app)throws IOException {
        if(!app.getPackageManager().canRequestPackageInstalls() ||
           !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState()))
            throw new IOException(ObbStore.ACCESS);
        // Do not resolve an untrusted symlink, accept an SAF URI or try secondary, cross-user or raw paths.
        return new File(Environment.getExternalStorageDirectory(),"Android/obb");
    }
    private static Object identity(Path path)throws IOException {
        try{
            StructStat s=Os.lstat(path.toString());
            if(!OsConstants.S_ISREG(s.st_mode) || s.st_nlink!=1 || s.st_ino==0)throw new IOException(ObbStore.ACCESS);
            return s.st_dev+":"+s.st_ino;
        }catch(ErrnoException e){throw new IOException(ObbStore.ACCESS,e);}
    }
    @SuppressWarnings("deprecation")
    private static long version(PackageInfo p){
        return Build.VERSION.SDK_INT>=28?p.getLongVersionCode():p.versionCode&0xffffffffL;
    }
    @SuppressWarnings("deprecation")
    private static boolean installer(Context c,String pkg)throws PackageManager.NameNotFoundException {
        PackageManager pm=c.getPackageManager();
        String source=Build.VERSION.SDK_INT>=30?pm.getInstallSourceInfo(pkg).getInstallingPackageName():pm.getInstallerPackageName(pkg);
        return c.getPackageName().equals(source);
    }
    @SuppressWarnings("deprecation")
    private static PackageInfo find(Context c,String pkg)throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(pkg,0);
    }

    /** Consult before the local .aexe launcher opens a game. The system launcher is outside WinDeck. */
    public static boolean pending(Context c,String pkg){
        if(pkg==null)return false;
        if(active.contains(pkg) || ConsentGate.pending(c,pkg))return true;
        String record=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(pkg,null);
        if(record==null)return false;
        try{
            PackageInfo installed=find(c,pkg);
            return ObbTicket.pending(record,version(installed),installed.lastUpdateTime,installer(c,pkg));
        }catch(PackageManager.NameNotFoundException | RuntimeException inaccessible){return true;}
    }

    static AndroidObb prepare(Context c,AexeSet set,FileDescriptor fd)throws IOException {
        if(set.expansionBytes()==0)return null;
        if(!active.add(set.packageName))throw new IOException("Game data is already being installed.");
        try{return new AndroidObb(c.getApplicationContext(),set,fd);}
        catch(IOException | RuntimeException e){active.remove(set.packageName);throw e;}
    }
    private AndroidObb(Context c,AexeSet set,FileDescriptor fd)throws IOException {
        this.set=set;app=c;root=primary(c);
        store=new ObbStore(root.toPath(),set,AndroidObb::identity);
        store.check(root.getUsableSpace(),set.installBytes);
        prefs=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        previous=prefs.getString(set.packageName,null);
        long before=-1;
        try{before=find(c,set.packageName).lastUpdateTime;}catch(PackageManager.NameNotFoundException absent){/* new app */}
        String ticket=new ObbTicket(set.versionCode,before,0).encode();
        data=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd));
        try{
            if(!prefs.edit().putString(set.packageName,ticket).commit())throw new IOException(ObbStore.SPACE);
        }catch(IOException | RuntimeException e){cancel();throw e;}
    }

    void cancel(){
        if(!closed.get()){
            try{prefs.edit().putString(set.packageName,previous).apply();}
            finally{close();}
        }
    }
    @Override public void close(){
        if(closed.compareAndSet(false,true)){
            try{data.close();}catch(IOException ignored){}
            finally{active.remove(set.packageName);}
        }
    }

    private void receipt()throws IOException {
        if(!root.equals(primary(app)))throw new IOException(ObbStore.ACCESS);
        try{
            PackageInfo p=find(app,set.packageName);
            if(!set.packageName.equals(p.packageName) || set.versionCode!=version(p) || p.applicationInfo==null ||
               !p.applicationInfo.enabled || !installer(app,p.packageName) || p.lastUpdateTime<=0 ||
               (updated!=0 && (p.lastUpdateTime!=updated || p.applicationInfo.uid!=uid)))
                throw new IOException("Android package verification failed.");
            updated=p.lastUpdateTime;uid=p.applicationInfo.uid;
        }catch(PackageManager.NameNotFoundException e){throw new IOException("The game is no longer installed.");}
    }

    // Only the authenticated, successful PackageInstaller callback may start this worker.
    void complete(WeakReference<Activity> owner,Runnable refresh) {
        Toast.makeText(app,"Installing game data. Keep WinDeck open.",Toast.LENGTH_LONG).show();
        new Thread(()->{
            String message;
            boolean ok=false;
            try{
                receipt();
                String ticket=new ObbTicket(set.versionCode,0,updated).encode();
                if(!prefs.edit().putString(set.packageName,ticket).commit())throw new IOException(ObbStore.SPACE);
                store.install(data.getChannel(),root.getUsableSpace(),this::receipt);
                if(!prefs.edit().remove(set.packageName).commit())throw new IOException(ObbStore.SPACE);
                ok=true;
                message="Game installed and data verified.";
            }catch(IOException | RuntimeException e){
                message="App installed, game data incomplete. "+hint(e)+" Reopen the original download to retry.";
            }finally{close();}
            final String text=message;
            final boolean success=ok;
            new Handler(Looper.getMainLooper()).post(()->{
                Toast.makeText(app,text,Toast.LENGTH_LONG).show();
                Activity a=owner.get();
                if(success && a!=null && !a.isFinishing() && !a.isDestroyed() && refresh!=null)refresh.run();
            });
        },"WinDeck-OBB").start();
    }
}
