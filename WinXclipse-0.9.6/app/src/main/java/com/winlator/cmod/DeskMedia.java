package com.winlator.cmod;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.system.Os;
import android.system.OsConstants;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONObject;

/** One local player and a bounded photo preview. No file URLs or web-accessible path API. */
final class DeskMedia {
    private final DeskWeb web;
    private final HandlerThread thread=new HandlerThread("Desktop media");
    private final Handler worker;
    private volatile int current;
    private volatile boolean disposed;
    private MediaPlayer player;
    private boolean prepared;
    private static final class Photo {
        final String key="photo/"+UUID.randomUUID();
        final byte[] data;
        Photo(byte[] data){this.data=data;}
    }
    private volatile Photo photo;
    DeskMedia(DeskWeb web){
        this.web=web;thread.start();worker=new Handler(thread.getLooper());
    }
    byte[] get(String url){
        Photo p=photo;
        return p!=null&&p.key.equals(url)?p.data:null;
    }
    private void release(){
        if(player!=null){player.release();player=null;}
        prepared=false;
    }
    private void update(int seq,String state,String detail,int time,int total){
        if(disposed||seq!=current)return;
        try{
            JSONObject reply=new JSONObject().put("seq",seq).put("state",state).put("detail",detail)
                    .put("time",time).put("total",total);
            web.post(()->{if(!disposed&&current==seq)web.mediaEvent(reply);});
        }catch(Exception ignored){}
    }
    private void fail(int seq){
        release();
        update(seq,"error","This file is unavailable, too large or not supported by this device.",0,0);
    }
    void command(DeskStorage storage,String text){
        if(disposed||text.length()>20000)return;
        try{
            JSONObject cmd=new JSONObject(text);
            int seq=cmd.getInt("seq");
            String action=cmd.getString("action");
            if(seq<1)return;
            if(action.equals("open")){
                String path=cmd.getString("path");
                current=seq;photo=null;worker.post(()->open(storage,seq,path));return;
            }
            if(seq!=current)return;
            if(action.equals("close")){
                current=0;photo=null;worker.post(this::release);return;
            }
            int target=cmd.optInt("time");
            worker.post(()->{
                if(disposed||current!=seq||player==null||!prepared)return;
                try{
                    if(action.equals("toggle")){
                        if(player.isPlaying())player.pause();else player.start();
                    }else if(action.equals("seek")){
                        player.seekTo(Math.max(0,Math.min(target,player.getDuration())));
                    }else if(!action.equals("time"))return;
                    status(seq);
                }catch(RuntimeException e){fail(seq);}
            });
        }catch(Exception ignored){}
    }
    private void status(int seq){
        update(seq,player.isPlaying()?"playing":"paused","",player.getCurrentPosition(),player.getDuration());
    }
    private void open(DeskStorage storage,int seq,String path){
        if(current!=seq||disposed)return;
        release();
        FileDescriptor fd=null;
        try{
            File file=storage.mediaFile(path);
            String name=file.getName().toLowerCase(Locale.ROOT);
            boolean music=name.matches(".+\\.(mp3|m4a|aac|wav|ogg|flac|opus)");
            if(!music&&!name.matches(".+\\.(jpeg|jpg|png|webp|bmp|gif|heic|heif|avif)"))throw new IOException();
            fd=Os.open(file.getAbsolutePath(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|
                    OsConstants.O_CLOEXEC|OsConstants.O_NONBLOCK,0);
            android.system.StructStat stat=Os.fstat(fd);
            if(!OsConstants.S_ISREG(stat.st_mode)||stat.st_size<1)throw new IOException();
            if(music){
                player=new MediaPlayer();
                player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                player.setDataSource(fd,0,stat.st_size);
                player.setOnPreparedListener(p->{
                    if(p!=player||seq!=current||disposed)return;
                    try{prepared=true;p.start();status(seq);}catch(RuntimeException e){fail(seq);}
                });
                player.setOnCompletionListener(p->{if(p==player&&seq==current)update(seq,"ended","",0,0);});
                player.setOnErrorListener((p,a,b)->{if(p==player&&seq==current)fail(seq);return true;});
                player.prepareAsync();return;
            }
            if(stat.st_size>64L*1024*1024)throw new IOException();
            BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
            BitmapFactory.decodeFileDescriptor(fd,null,o);
            int w=o.outWidth,h=o.outHeight;
            if(w<=0||h<=0||w>32768||h>32768||(long)w*h>150000000L)throw new IOException();
            o.inJustDecodeBounds=false;o.inSampleSize=1;
            while((long)(w/o.inSampleSize)*(h/o.inSampleSize)>3000000||
                  Math.max(w,h)/o.inSampleSize>3072)o.inSampleSize*=2;
            if(current!=seq||disposed)return;
            Os.lseek(fd,0,OsConstants.SEEK_SET);
            Bitmap b=BitmapFactory.decodeFileDescriptor(fd,null,o);
            if(b==null)throw new IOException();
            try{
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                if(!b.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException();
                if(current!=seq||disposed)return;
                Photo p=new Photo(out.toByteArray());photo=p;
                update(seq,"photo",p.key,w,h);
            }finally{b.recycle();}
        }catch(Exception|OutOfMemoryError problem){fail(seq);}
        finally{if(fd!=null)try{Os.close(fd);}catch(Exception ignored){}}
    }
    void dispose(){
        disposed=true;current=0;photo=null;
        worker.removeCallbacksAndMessages(null);
        worker.post(()->{release();thread.quitSafely();});
    }
}
