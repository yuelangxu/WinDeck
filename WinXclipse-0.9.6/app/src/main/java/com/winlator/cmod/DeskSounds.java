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
import java.util.Arrays;
import java.util.HashMap;

/** Event sounds belong to the desktop, never to web content or a Wine application. */
final class DeskSounds {
    private static final String[] EVENTS={"startup","logoff","recycle","notify","error","menu","navigate"};
    private final Context app;
    private final SharedPreferences prefs;
    private SoundPool pool;
    private final HashMap<String,Integer> ready=new HashMap<>();
    private final HashMap<Integer,String> loading=new HashMap<>();
    private int level;
    private String scheme;
    private boolean personal;
    private String pending;
    private long last;
    private String previous="";

    DeskSounds(Context owner){
        app=owner.getApplicationContext();prefs=DeckEngine.prefs(app);
        level=prefs.getInt("eventLevel",65);
        reload(prefs.getString("eventScheme","auto"));
    }
    private File personalFolder(){
        File root=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        if(root==null)return null;
        File folder=new File(root,"WinDeck Sounds");
        return Files.isDirectory(folder.toPath(),LinkOption.NOFOLLOW_LINKS)?folder:null;
    }
    private int load(String key,File folder){
        if(folder!=null){
            File f=new File(folder,key+".ogg");
            if(Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS)&&f.length()>0&&f.length()<=512*1024){
                try{
                    int id=pool.load(f.getPath(),1);
                    if(id>0){personal=true;return id;}
                }catch(RuntimeException ignored){}
            }
        }
        return builtin(key);
    }
    private int builtin(String key){
        try(AssetFileDescriptor fd=app.getAssets().openFd("desktop/sounds/"+key+".ogg")){
            return pool.load(fd,1);
        }catch(IOException|RuntimeException unavailable){return 0;}
    }
    private void reload(String next){
        release();scheme=next;personal=false;
        if("off".equals(next))return;
        try{
            pool=new SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
            File folder="auto".equals(scheme)?personalFolder():null;
            pool.setOnLoadCompleteListener((source,id,status)->{
                if(pool!=source)return;
                String key=loading.remove(id);if(key==null)return;
                if(status==0){
                    if(key.startsWith("fallback/"))key=key.substring(9);
                    ready.put(key,id);
                    if(key.equals(pending)){pending=null;play(key);}
                }else if(folder!=null&&!key.startsWith("fallback/")){
                    int sample=builtin(key);
                    if(sample>0)loading.put(sample,"fallback/"+key);
                }
                if(loading.isEmpty())Log.i("DeskSounds","Loaded "+ready.size()+" events, personal="+personal);
            });
            for(String key:EVENTS){
                int id=load(key,folder);
                if(id>0)loading.put(id,key);
            }
        }catch(RuntimeException unavailable){release();}
    }
    String scheme(){return scheme;}
    int level(){return level;}
    boolean personal(){return personal;}
    void configure(String v){
        if(v.matches("auto|builtin|off")){
            prefs.edit().putString("eventScheme",v).apply();
            reload(v);
        }else if(v.matches("[0-9]{1,3}")){
            level=Math.min(100,Integer.parseInt(v));
            prefs.edit().putInt("eventLevel",level).apply();
        }
    }
    void play(String key){
        if(pool==null||level<=0||!Arrays.asList(EVENTS).contains(key))return;
        Integer sample=ready.get(key);
        if(sample==null){if(!key.equals("menu")&&!key.equals("navigate"))pending=key;return;}
        long now=SystemClock.uptimeMillis();
        if(previous.equals(key)&&now-last<160)return;
        previous=key;last=now;
        float gain=level*.01f;
        if(key.equals("menu")||key.equals("navigate"))gain*=.68f;
        if(pool.play(sample,gain,gain,1,0,1f)>0)Log.d("DeskSounds","Played "+key);
    }
    void release(){
        if(pool!=null){pool.setOnLoadCompleteListener(null);pool.release();pool=null;}
        loading.clear();ready.clear();pending=null;
    }
}
