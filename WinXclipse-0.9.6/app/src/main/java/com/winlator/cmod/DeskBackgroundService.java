package com.winlator.cmod;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/** Visible timed foreground session. Non-exported and in the same process as the live owner. */
public final class DeskBackgroundService extends Service {
    static final String CHANNEL="windeck_session_v1";
    static final int ID=0x574442;
    private static final String KEY="timer",START="run",PAUSE="pause";
    private String token;
    private PendingIntent pauseAction,openAction;
    private void revokeActions(){
        PendingIntent pause=pauseAction,open=openAction;
        pauseAction=null;openAction=null;
        if(pause!=null)try{pause.cancel();}catch(RuntimeException ignored){}
        if(open!=null)try{open.cancel();}catch(RuntimeException ignored){}
    }
    private long nextCheck;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            String id=token;
            if(id==null)return;
            DeskBackground c=DeskBackground.find(id);
            if(c==null){finish(id);return;}
            c.poll(DeskBackgroundService.this,id);
            if(!id.equals(token))return;
            long now=SystemClock.elapsedRealtime();
            if(now>=nextCheck){
                if(!notificationPresent()){
                    c.end(id,false,"notification removed");
                    return;
                }
                nextCheck=now+5000;
            }
            main.postDelayed(this,Math.min(1000,Math.max(1,c.left())));
        }
    };
    static Intent intent(Context context,String key,boolean pause){
        String action=pause?PAUSE:START;
        return new Intent(context,DeskBackgroundService.class)
                .setAction(action)
                .setData(new Uri.Builder().scheme("windeck-session").authority(context.getPackageName())
                        .appendPath(key).appendPath(action).build())
                .putExtra(KEY,key);
    }
    static boolean allowed(Context c,boolean create){
        NotificationManager m=c.getSystemService(NotificationManager.class);
        if(m==null)return false;
        NotificationChannel slot=m.getNotificationChannel(CHANNEL);
        if(create&&slot==null){
            slot=new NotificationChannel(CHANNEL,"Background sessions",NotificationManager.IMPORTANCE_LOW);
            slot.setDescription("Show remaining time and a Pause button for a Windows session.");
            slot.setShowBadge(false);
            m.createNotificationChannel(slot);slot=m.getNotificationChannel(CHANNEL);
        }
        return m.areNotificationsEnabled()&&slot!=null&&slot.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    private boolean notificationPresent(){
        try{
            if(!allowed(this,false))return false;
            for(StatusBarNotification n:getSystemService(NotificationManager.class).getActiveNotifications()){
                if(n.getId()==ID && getPackageName().equals(n.getPackageName()))return true;
            }
        }catch(RuntimeException ignored){}
        return false;
    }
    Notification notice(String key,long delay){
        // The body stays available on devices that omit expanded action buttons.
        // Each pause intent has a session-specific URI and an in-memory owner.
        int flags=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT;
        PendingIntent stop=PendingIntent.getService(this,ID,intent(this,key,true),flags);
        pauseAction=stop;
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(R.drawable.ic_desk_session)
                .setContentTitle(getString(R.string.app_name)+" · Tap to pause")
                .setContentText("Tap this notification to pause Windows.")
                .setContentIntent(stop)
                .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(true)
                .setWhen(System.currentTimeMillis()+delay).setUsesChronometer(true)
                .setChronometerCountDown(true).setDeleteIntent(stop)
                .addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_media_pause),
                    "Pause now",stop).build());
        if(Build.VERSION.SDK_INT>=31)b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        Intent screen=getPackageManager().getLaunchIntentForPackage(getPackageName());
        if(screen!=null){
            openAction=PendingIntent.getActivity(this,ID,screen,flags);
            b.addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_view),
                    "Open WinDeck",openAction).build());
        }
        return b.build();
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int startId){
        String key=i==null?null:i.getStringExtra(KEY);
        DeskBackground c=DeskBackground.find(key);
        if(c!=null&&PAUSE.equals(i.getAction())&&key.equals(token)
                && intent(this,key,true).getData().equals(i.getData())){
            boolean permitted=false;
            try{permitted=allowed(this,false);}catch(RuntimeException ignored){}
            if(c.left()==0)c.end(key,false,"expired");
            else if(!permitted)c.end(key,false,"notification unavailable");
            else c.end(key,true,"notification pause");
            return START_NOT_STICKY;
        }
        if(c==null || !START.equals(i.getAction()) || c.running() || token!=null){
            if(token==null)stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        token=key;
        try{
            if(!allowed(this,false)||c.left()==0)throw new IllegalStateException("Notifications unavailable");
            startForeground(ID,notice(key,c.left()));
            if(!c.attach(this,key))throw new IllegalStateException("No active Windows session");
            nextCheck=SystemClock.elapsedRealtime()+15000;
            main.post(tick);
        }catch(RuntimeException failed){
            Log.w("WinDeckBg","Background timer declined "+failed.getClass().getSimpleName());
            c.end(key,false,"start refused");finish(key);
        }
        return START_NOT_STICKY;
    }
    void finish(String key){
        if(key==null || !key.equals(token))return;
        token=null;
        main.removeCallbacks(tick);
        revokeActions();
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onTaskRemoved(Intent root){
        DeskBackground c=DeskBackground.find(token);
        if(c!=null)c.end(token,false,"task removed");else finish(token);
    }
    @Override public void onDestroy(){
        String key=token;token=null;
        main.removeCallbacks(tick);
        revokeActions();
        DeskBackground c=DeskBackground.find(key);
        if(c!=null)c.detached(this,key);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
