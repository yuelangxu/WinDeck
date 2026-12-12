package com.winlator.cmod;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** The Aero surfaces share a decoded theme. Decode packaged PNGs on a short
 * worker so no disk IO is scheduled in onDraw or behind a Wine install. */
final class DeskArt {
    private final Map<String,Bitmap> icons=new HashMap<>(), chrome=new HashMap<>();
    private int byteCount;
    private static final String[] BAR={
        "task-active","task-active-hover","task-active-pressed","task-idle","task-hover",
        "task-pressed","task-pinned","task-pinned-hover","task-pinned-pressed",
        "stack-double","stack-active-double","stack-triple","stack-active-triple",
        "tray-hover","tray-pressed","show-desktop-hover","show-desktop-pressed",
        "tray-net-wired-32","tray-net-wireless-off-32","tray-net-wireless-4-32",
        "tray-speaker-muted-32","tray-speaker-1-32","tray-speaker-2-32","tray-speaker-3-32"
    };

    private Bitmap decode(AssetManager assets,String file,int limit) throws IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inScaled=false;
        options.inJustDecodeBounds=true;
        try(InputStream in=assets.open(file)){BitmapFactory.decodeStream(in,null,options);}
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        while (options.outWidth/options.inSampleSize>=limit*2&&options.outHeight/options.inSampleSize>=limit*2)
            options.inSampleSize*=2;
        try(InputStream in=assets.open(file)){
            Bitmap bitmap=BitmapFactory.decodeStream(in,null,options);
            if(bitmap==null)throw new IOException("Cannot decode "+file);
            byteCount+=bitmap.getAllocationByteCount();
            return bitmap;
        }
    }

    private DeskArt(AssetManager assets) throws IOException {
        String[] files=assets.list("desktop/icons");
        if(files==null)throw new IOException("Missing desktop icons");
        for(String file:files)if(file.endsWith(".png")){
            icons.put(file.substring(0,file.length()-4),decode(assets,"desktop/icons/"+file,112));
        }
        for(String key:BAR)chrome.put(key,decode(assets,"desktop/bevel/"+key+".png",128));
        if(!icons.containsKey("app")||!icons.containsKey("start"))throw new IOException("Incomplete Aero theme");
    }

    // Reuse the decoded icons during the handoff. This weak reference never
    // keeps a desktop alive and contains no Activity or View.
    private static volatile java.lang.ref.WeakReference<DeskArt> cached=new java.lang.ref.WeakReference<>(null);
    static void load(AssetManager assets,Consumer<DeskArt> done) {
        Handler main=new Handler(Looper.getMainLooper());
        DeskArt existing=cached.get();
        if(existing!=null){main.post(()->done.accept(existing));return;}
        new Thread(()->{
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            try {
                DeskArt theme=new DeskArt(assets);
                cached=new java.lang.ref.WeakReference<>(theme);
                main.post(()->done.accept(theme));
            } catch(IOException|RuntimeException|OutOfMemoryError ex) {
                Log.w("DeskArt","Using the desktop fallback",ex);
                main.post(()->done.accept(null));
            }
        },"WinDeck-Aero").start();
    }

    int bytes(){return byteCount;}
    Bitmap icon(String name){Bitmap b=icons.get(name);return b==null?icons.get("app"):b;}
    Bitmap chrome(String name){return chrome.get(name);}
}
