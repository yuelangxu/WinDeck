package com.winlator.cmod.aexe;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.widget.Toast;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.*;

/** Explicit, non-exported PackageInstaller result receiver. Do not expose this to the desktop JS bridge. */
public final class AexeResult extends BroadcastReceiver {
    private static final Map<Integer,Request> waiting=new HashMap<>();
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private static final class Request {
        final WeakReference<Activity> owner;
        final Runnable success;
        final String pkg;
        final long version;
        final PendingIntent token;
        final String action;
        final AndroidObb game;
        Request(Activity owner,Runnable success,AexeSet set,PendingIntent token,String action,AndroidObb game) {
            this.game=game;
            this.owner=new WeakReference<>(owner);this.success=success;
            pkg=set.packageName;version=set.versionCode;this.token=token;this.action=action;
        }
    }
    static void commit(Activity a,int id,AexeSet set,Runnable refresh,AndroidObb game)throws IOException {
        String action=a.getPackageName()+".aexe."+UUID.randomUUID();
        Intent intent=new Intent(a,AexeResult.class).setAction(action);
        int flags=PendingIntent.FLAG_CANCEL_CURRENT;
        if(Build.VERSION.SDK_INT>=31) flags|=PendingIntent.FLAG_MUTABLE;
        PendingIntent token=PendingIntent.getBroadcast(a,id,intent,flags);
        Request request=new Request(a,refresh,set,token,action,game);
        waiting.put(id,request);
        try(PackageInstaller.Session session=a.getPackageManager().getPackageInstaller().openSession(id)){
            session.commit(token.getIntentSender());
        }catch(IOException | RuntimeException e){
            waiting.remove(id);token.cancel();throw e;
        }
        // Keep no Activity in the timeout callback. UI recovery after process death uses the OS catalog.
        UI.postDelayed(()->{
            Request item=waiting.get(id);
            if(item!=null && action.equals(item.action)){waiting.remove(id);item.token.cancel();
                if(item.game!=null)item.game.close();
            }
        },600000L);
    }
    @SuppressWarnings("deprecation")
    private static boolean installed(Context c,Request r){
        try{
            PackageManager pm=c.getPackageManager();
            PackageInfo info=pm.getPackageInfo(r.pkg,0);
            long version=Build.VERSION.SDK_INT>=28 ? info.getLongVersionCode() : info.versionCode & 0xffffffffL;
            return version==r.version && r.pkg.equals(info.packageName) && info.applicationInfo!=null &&
                info.applicationInfo.enabled && pm.getLaunchIntentForPackage(r.pkg)!=null;
        }catch(PackageManager.NameNotFoundException | RuntimeException e){return false;}
    }
    @Override @SuppressWarnings("deprecation")
    public void onReceive(Context context,Intent response){
        int id=response.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
        Request request=waiting.get(id);
        int status=response.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        if(request==null){
            // A killed foreground owner cannot confirm the user's intent. Do not launch from background.
            if(status==PackageInstaller.STATUS_PENDING_USER_ACTION && id>=0) AexeInstaller.abandon(context,id);
            return;
        }
        if(!request.action.equals(response.getAction())) return;
        Activity activity=request.owner.get();
        boolean alive=activity!=null && !activity.isFinishing() && !activity.isDestroyed();
        String message;
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent next=response.getParcelableExtra(Intent.EXTRA_INTENT);
            if(alive && activity.hasWindowFocus() && next!=null){
                try{activity.startActivity(next);return;}catch(RuntimeException ignored){}
            }
            AexeInstaller.abandon(context,id);
            message="Return to WinDeck and reopen the download to confirm installation.";
        }else if(status==PackageInstaller.STATUS_SUCCESS){
            String result=response.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
            if(request.game!=null){
                waiting.remove(id);
                request.token.cancel();
                if(request.pkg.equals(result) && installed(context,request)){
                    request.game.complete(request.owner,request.success);
                    return;
                }
                request.game.close();
                if(alive)Toast.makeText(activity,"Cannot verify this game installation. No game data written.",Toast.LENGTH_LONG).show();
                return;
            }
            if((result==null || request.pkg.equals(result)) && installed(context,request)){
                message="Android app installed.";
                if(alive && request.success!=null) request.success.run();
            }else message="Android finished installing. No matching launcher is visible yet.";
        }else if(status==PackageInstaller.STATUS_FAILURE_ABORTED) message="Installation cancelled.";
        else if(status==PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) message="This app is incompatible with this device.";
        else if(status==PackageInstaller.STATUS_FAILURE_STORAGE) message="Not enough storage to install this app.";
        else if(status==PackageInstaller.STATUS_FAILURE_CONFLICT) message="This package conflicts with an installed app.";
        else if(status==PackageInstaller.STATUS_FAILURE_BLOCKED) message="Android blocked this installation.";
        else message="Android could not verify or install this package.";
        waiting.remove(id);
        request.token.cancel();
        if(request.game!=null)request.game.cancel();
        if(alive) Toast.makeText(activity,message,Toast.LENGTH_LONG).show();
    }
}
