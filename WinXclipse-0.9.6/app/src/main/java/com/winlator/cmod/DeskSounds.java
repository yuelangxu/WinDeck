package com.winlator.cmod;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Environment;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/** One desktop, one active bank. Calls and SoundPool callbacks run on the UI thread. */
final class DeskSounds {
    private final Context app;
    private final SharedPreferences prefs;
    private SoundPool pool;
    private final Map<String,Integer> builtins=new HashMap<>();
    private final Map<Integer,Integer> personalIds=new HashMap<>();
    private final HashSet<Integer> loaded=new HashSet<>();
    private final int[] ids=new int[DeskSoundBank.EVENTS.length];
    private final int[] stream=new int[3];
    private String theme,scheme;
    private String[] names;
    private int level;
    private boolean extras,exiting;
    private int waiting=-1;
    private long waitUntil,quietUntil,lastAt;
    private String lastKey="";
    private boolean testPending;
    private Runnable sourceChanged;

    DeskSounds(Context owner){
        app=owner.getApplicationContext();
        prefs=DeskWorkspace.prefs(app);
        level=Math.max(0,Math.min(100,prefs.getInt("eventLevel",65)));
        extras=prefs.getBoolean("eventExtras",false);
        String requested=prefs.getString("eventScheme","auto");
        scheme="off".equals(requested)||"builtin".equals(requested)?requested:"auto";
        syncTheme(false);
    }
    String scheme(){return scheme;}
    int level(){return level;}
    boolean personal(){return !personalIds.isEmpty();}
    boolean extras(){return extras;}
    void onSourceChanged(Runnable action){sourceChanged=action;}

    private String selected(){
        if(!"meadow".equals(prefs.getString("skin","aero")))return "aero";
        String id=prefs.getString("classic","");
        switch(id){
            case "win11":case "win2000":case "win98":case "win95":
            case "mac":case "mac-golden":case "mac-sequoia":case "mac-leopard":return id;
            default:return "xp";
        }
    }
    void syncTheme(boolean userChoice){
        String next=selected();
        if(next.equals(theme))return;
        theme=next;
        reload();
        if(userChoice)play("theme");
    }
    private static File directory(File parent,String leaf){
        if(parent==null)return null;
        File child=new File(parent,leaf);
        return Files.isDirectory(child.toPath(),LinkOption.NOFOLLOW_LINKS)?child:null;
    }
    private File personalFolder(){
        if(!"auto".equals(scheme))return null;
        try{
            return directory(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),"WinDeck Sounds");
        }catch(RuntimeException denied){return null;}
    }
    private int personalFile(File folder,int index,String key,boolean shared){
        if(folder==null)return 0;
        try{
            File f=new File(folder,key+".ogg");
            if(!Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS)||f.length()<=0||f.length()>512*1024)return 0;
            if(shared&&DeskLegacySounds.exported(key,f))return 0;
            int id=pool.load(f.getPath(),1);
            if(id>0)personalIds.put(id,index);
            return id;
        }catch(RuntimeException unavailable){return 0;}
    }
    private int builtin(int index){
        String name=names[index];
        Integer cached=builtins.get(name);
        if(cached!=null)return cached;
        try(AssetFileDescriptor fd=app.getAssets().openFd("desktop/sounds/themes/"+name+".ogg")){
            int id=pool.load(fd,1);
            if(id>0)builtins.put(name,id);
            return id;
        }catch(IOException|RuntimeException unavailable){return 0;}
    }
    private void reload(){
        clearPool();
        if("off".equals(scheme)||level==0)return;
        names=DeskSoundBank.names(theme);
        try{
            pool=new SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
            pool.setOnLoadCompleteListener(this::decoded);
            File shared=personalFolder(),specific=null;
            try{specific=directory(shared,theme);}catch(RuntimeException ignored){}
            for(int i=0;i<ids.length;i++){
                String key=DeskSoundBank.EVENTS[i];
                int id=personalFile(specific,i,key,false);
                if(id<=0)id=personalFile(shared,i,key,true);
                if(id<=0&&"trash".equals(key))id=personalFile(shared,i,"recycle",true);
                ids[i]=id>0?id:builtin(i);
            }
        }catch(RuntimeException unavailable){clearPool();}
    }
    private void decoded(SoundPool source,int id,int status){
        if(pool!=source)return;
        if(status==0)loaded.add(id);
        else{
            Integer index=personalIds.remove(id);
            if(index!=null){
                ids[index]=builtin(index);
                if(personalIds.isEmpty()&&sourceChanged!=null)sourceChanged.run();
            }
        }
        if(waiting<0)return;
        if(SystemClock.uptimeMillis()>waitUntil){waiting=-1;return;}
        if(status!=0&&(ids[waiting]==id||ids[waiting]<=0)){waiting=-1;return;}
        if(loaded.contains(ids[waiting])){
            int index=waiting;
            waiting=-1;
            request(index,testPending);
        }
    }
    void configure(String v){
        if(v==null)return;
        if(v.matches("auto|builtin|off")){
            scheme=v;
            prefs.edit().putString("eventScheme",v).apply();
            reload();
        }else if(v.matches("[0-9]{1,3}")){
            int old=level;
            level=Math.min(100,Integer.parseInt(v));
            prefs.edit().putInt("eventLevel",level).apply();
            if(level==0)clearPool();else if(old==0)reload();
        }else if(v.equals("extras-on")||v.equals("extras-off")){
            extras="extras-on".equals(v);
            prefs.edit().putBoolean("eventExtras",extras).apply();
            if(!extras)stop(0);
        }
    }
    private boolean optional(String key){
        switch(key){
            case "open":case "close":case "minimize":case "restore":case "menu":return true;
            case "navigate":return theme.startsWith("mac")||"win11".equals(theme)||"win95".equals(theme);
            case "volume":return !theme.startsWith("mac");
            default:return false;
        }
    }
    private static boolean light(String key){
        switch(key){
            case "open":case "close":case "minimize":case "restore":case "menu":case "navigate":case "volume":return true;
            default:return false;
        }
    }
    private static float trim(String key){
        switch(key){
            case "open":case "close":case "menu":return .29f;
            case "navigate":case "minimize":case "restore":return .34f;
            case "theme":case "volume":return .48f;
            case "question":case "undo":case "complete":return .60f;
            case "trash":case "recycle":return .70f;
            case "warning":case "notify":return .82f;
            case "startup":case "logoff":return .84f;
            default:return .90f;
        }
    }
    void written(String op){
        switch(op){
            case "trash":play("trash");break;
            case "emptyTrash":play("recycle");break;
            case "restore":play("undo");break;
            case "copy":case "move":case "zip":case "extract":play("complete");break;
        }
    }
    void play(String key){request(DeskSoundBank.index(key),false);}
    void test(String key){request(DeskSoundBank.index(key),true);}
    private void stop(int channel){
        if(pool!=null&&stream[channel]>0)pool.stop(stream[channel]);
        stream[channel]=0;
    }
    private void request(int index,boolean test){
        if(pool==null||index<0||level==0||exiting)return;
        String key=DeskSoundBank.EVENTS[index];
        int sample=ids[index];
        if(sample<=0||(!test&&!extras&&optional(key)))return;
        long now=SystemClock.uptimeMillis();
        if(waiting>=0&&now>waitUntil)waiting=-1;
        boolean soft=light(key);
        if(!test){
            if(lastKey.equals(key)&&now-lastAt<(soft?120:240))return;
            if(soft&&(now<quietUntil||waiting>=0||now-lastAt<85))return;
        }
        if(!loaded.contains(sample)){
            if(test||!soft){
                if(!test&&waiting>=0&&"startup".equals(DeskSoundBank.EVENTS[waiting])&&!"logoff".equals(key))return;
                waiting=index;testPending=test;
                waitUntil=now+((test||"startup".equals(key)||"logoff".equals(key))?3000:750);
            }
            return;
        }
        if(test||!soft)waiting=-1;
        boolean end=!test&&"logoff".equals(key);
        boolean start="startup".equals(key);
        int channel=test||start||end?2:soft?0:1;
        if(test||end){for(int n=0;n<stream.length;n++)stop(n);}
        else{stop(0);stop(channel);}
        float gain=level*.01f*trim(key);
        int token=pool.play(sample,gain,gain,soft?1:2,0,1f);
        if(token<=0)return;
        stream[channel]=token;
        lastKey=key;lastAt=now;
        if(end)exiting=true;
        if(!soft||test)quietUntil=now+(start?850:test?400:210);
        Log.d("DeskSounds","Played "+theme+"/"+key+(test?" (test)":""));
    }
    // The activity can close immediately. The pool retains only the application context.
    int releaseDelayMillis(){
        int i=DeskSoundBank.index("logoff");
        return exiting||waiting==i?(personalIds.containsKey(ids[i])?6200:DeskSoundBank.exitDelay(theme)):0;
    }
    private void clearPool(){
        SoundPool old=pool;pool=null;
        if(old!=null){old.setOnLoadCompleteListener(null);old.release();}
        builtins.clear();personalIds.clear();loaded.clear();
        java.util.Arrays.fill(ids,0);java.util.Arrays.fill(stream,0);
        waiting=-1;exiting=false;lastAt=quietUntil=0;lastKey="";
    }
    void release(){sourceChanged=null;clearPool();}
}
