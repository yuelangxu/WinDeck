package com.winlator.cmod;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.Set;

/** Web resource workers request only icons already shown in Android Apps. */
final class DeskAppIcons {
    private final PackageManager pm;
    private volatile Set<String> visible = java.util.Collections.emptySet();
    private final LruCache<String,byte[]> cache = new LruCache<String,byte[]>(1536 * 1024) {
        @Override protected int sizeOf(String key,byte[] bytes){return Math.max(1,bytes.length);}
    };
    DeskAppIcons(Context context){pm=context.getApplicationContext().getPackageManager();}
    void update(JSONArray entries){
        Set<String> current=new HashSet<>();
        for(int i=0;i<entries.length();i++){
            JSONObject item=entries.optJSONObject(i);
            if(item!=null)current.add(item.optString("pkg"));
        }
        visible=current;
    }

    synchronized byte[] load(String pkg){
        if(pkg.isEmpty() || pkg.length()>255 || !visible.contains(pkg))return null;
        Bitmap image=null;
        try{
            String key=pkg+":"+pm.getPackageInfo(pkg,0).lastUpdateTime;
            byte[] old=cache.get(key);
            if(old!=null)return old;
            Drawable d=pm.getApplicationIcon(pkg);
            image=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888);
            d.setBounds(0,0,80,80);
            d.draw(new Canvas(image));
            ByteArrayOutputStream png=new ByteArrayOutputStream();
            if(!image.compress(Bitmap.CompressFormat.PNG,100,png))return null;
            byte[] bytes=png.toByteArray();
            cache.put(key,bytes);
            return bytes;
        }catch(PackageManager.NameNotFoundException|RuntimeException|OutOfMemoryError failure){
            return null;
        }finally{if(image!=null)image.recycle();}
    }
    void release(){visible=java.util.Collections.emptySet();cache.evictAll();}
}
