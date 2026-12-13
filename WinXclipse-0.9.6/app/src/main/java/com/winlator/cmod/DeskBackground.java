package com.winlator.cmod;

import android.app.Activity;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.util.UUID;

/** Opt-in, in-memory Wine session. No clock alarm, restart, boot receiver or account. */
final class DeskBackground {
    interface Window {
        boolean alive();
        boolean paused();
        void pause(boolean manual);
        void resume();
        void sample(String phase);
    }
    private static WeakReference<DeskBackground> current=new WeakReference<>(null);
    private final Activity host;
    private final Window window;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final DeskRunTimer timer=new DeskRunTimer();
    private final Runnable timeout=()->{
        if(timer.requested()&&!timer.running())end(timer.key(),false,"start timeout");
    };
    private DeskBackgroundService service;
    private final DeskPrompt.Status status=new DeskPrompt.Status();
    private Dialog dialog;
    private boolean closed;
    private long nextSample;
    DeskBackground(Activity activity,Window window){
        this.host=activity;this.window=window;
        DeskBackground old=current.get();
        if(old!=null)old.close();
        current=new WeakReference<>(this);
    }
    private static long now(){return SystemClock.elapsedRealtime();}
    static DeskBackground find(String key){
        DeskBackground c=current.get();
        return c!=null&&!c.closed&&c.timer.matches(key)?c:null;
    }
    private boolean valid(){
        return !closed&&current.get()==this&&!host.isFinishing()&&!host.isDestroyed()&&window.alive();
    }
    String key(){return timer.key();}
    boolean running(){return timer.running();}
    long left(){return timer.remaining(now());}
    private void log(String phase){
        Log.i("WinDeckBg",host.getPackageName()+" "+phase+" elapsed="+now());
    }
    private void tell(String msg){
        if(!closed&&timer.visible()&&!host.isFinishing()&&!host.isDestroyed())
            status.show(host,msg);
    }
    private void sample(String phase){
        if(!valid())return;
        window.sample(phase);nextSample=now()+5000;
    }
    void show(){
        if(!valid() || !timer.visible() || dialog!=null)return;
        status.dismiss();
        DeskPrompt b=new DeskPrompt(host);
        String label=host.getString(R.string.app_name);
        if(timer.requested()){
            final String showingKey=timer.key();
            long seconds=(left()+999)/1000;
            String remaining=(seconds/60)+" min "+(seconds%60)+" sec";
            b.setTitle(label+" · Background session")
             .setMessage((timer.running()?"Time left when opened · "+remaining:"Starting the notification…")+
                "\n\nPause stops Windows programs in this copy. End timer restores normal behavior when you switch apps.")
             .setPositiveButton("Pause now",(d,w)->end(showingKey,true,"window pause"))
             .setNeutralButton("End timer",(d,w)->end(showingKey,false,"window end"))
             .setNegativeButton("Back",null);
        }else if(window.paused()){
            b.setTitle("Windows is paused")
             .setMessage("Resume this session before starting a background timer.")
             .setPositiveButton("Resume",(d,w)->{if(valid()&&timer.visible()&&window.paused())window.resume();})
             .setNegativeButton("Cancel",null);
        }else{
            final int[] minutes={1,5,15,30};
            final int[] selected={2};
            b.setTitle(label+" · Run in background")
             .setSingleChoiceItems(new String[]{"1 minute","5 minutes","15 minutes","30 minutes"},2,
                 (d,which)->selected[0]=which)
             .setPositiveButton("Run",(d,w)->begin(minutes[selected[0]]))
             .setNegativeButton("Cancel",null);
        }
        if(!timer.requested()&&!window.paused()){
            b.setMessage("Keep Windows programs running in "+label+" when you switch apps. Graphics may pause. "
                +"This uses extra battery. Tap the countdown notification to pause without switching back.");
        }
        Dialog showing=b.create();
        dialog=showing;
        showing.setOnDismissListener(d->{if(dialog==showing)dialog=null;});
        showing.show();
    }
    boolean begin(int minutes){
        if(!valid() || !timer.visible() || timer.requested() || window.paused())return false;
        try{
            if(!DeskBackgroundService.allowed(host,true)){
                tell("Allow notifications for "+host.getString(R.string.app_name)+" to use the Pause action.");
                return false;
            }
            String key=UUID.randomUUID().toString().replace("-","");
            if(!timer.begin(key,minutes,now()))return false;
            main.postDelayed(timeout,4500);
            Intent intent=DeskBackgroundService.intent(host,key,false);
            if(host.startForegroundService(intent)==null)throw new IllegalStateException("No foreground service");
            log("requested "+minutes+" min");return true;
        }catch(RuntimeException refused){
            if(timer.requested())end(timer.key(),false,"request failed");
            tell("The background session could not start. Windows will pause normally.");
            return false;
        }
    }
    boolean attach(DeskBackgroundService s,String key){
        if(!valid()||window.paused()||!timer.valid(key,now())||timer.running())return false;
        service=s;
        main.removeCallbacks(timeout);
        DeskRunTimer.Change change=timer.acknowledge(key,now());
        if(!timer.running()){service=null;return false;}
        if(change==DeskRunTimer.Change.RESUME_PENDING)window.resume();
        log("ready");sample(timer.covered()?"background:start":"foreground:start");
        tell("Background timer started. Tap the notification to pause.");
        return true;
    }
    void foreground(){
        timer.returnToApp();
        if(timer.requested() && left()==0)end(timer.key(),false,"expired");
        if(timer.running())sample("foreground:return");
    }
    boolean leaving(boolean normalPause){
        status.dismiss();
        if(timer.requested() && left()==0)end(timer.key(),false,"expired");
        boolean keep=timer.shouldKeep(normalPause,now());
        if(keep){
            sample("background:leave");log("background running");
        }
        return keep;
    }
    void poll(DeskBackgroundService s,String key){
        if(s!=service || !timer.matches(key))return;
        if(!valid()){close();return;}
        if(left()==0){end(key,false,"expired");return;}
        if(timer.covered() && nextSample<=now())sample("background:tick");
    }
    void userPaused(){
        if(timer.requested())end(timer.key(),false,"sidebar pause");
    }
    void detached(DeskBackgroundService s,String key){
        if(service==s && timer.matches(key)){
            service=null;end(key,false,"service stopped");
        }
    }
    void end(String key,boolean manual,String reason){
        if(!timer.matches(key))return;
        main.removeCallbacks(timeout);
        DeskRunTimer.Change change=timer.end(key,manual);
        DeskBackgroundService s=service;service=null;
        status.dismiss();
        if(dialog!=null){dialog.dismiss();dialog=null;}
        try{
            if(valid()){
                if(change==DeskRunTimer.Change.MANUAL_PAUSE)window.pause(true);
                else if(change==DeskRunTimer.Change.DEFAULT_PAUSE)window.pause(false);
                sample("end:"+change.name());
                if(manual)tell("Windows is paused. Choose Run in background to resume.");
                else if("expired".equals(reason))tell("Background timer ended.");
                else if(reason.startsWith("start"))tell("Windows will pause normally. The background timer did not start.");
            }
        }finally{
            log(reason+" "+change.name());
            if(s!=null)s.finish(key);
        }
    }
    void close(){
        if(closed)return;
        closed=true;
        main.removeCallbacks(timeout);
        status.dismiss();
        if(dialog!=null){dialog.dismiss();dialog=null;}
        if(timer.requested())end(timer.key(),false,"session closed");
        if(current.get()==this)current.clear();
    }
}
