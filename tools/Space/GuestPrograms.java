package com.winlator.cmod.space;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.util.Base64;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Ordinary ADB shell on the selected instance only. Use Android's own launcher
 * resolution and signing information. No root, package extraction, or app data.
 */
public final class GuestPrograms {
    static final int BASE64=Base64.NO_WRAP|Base64.NO_PADDING|Base64.URL_SAFE;
    static Context context()throws Exception{
        if(android.os.Process.myUid()!=2000)throw new IOException("Not an authorized developer shell.");
        Looper.prepareMainLooper();
        Class<?> type=Class.forName("android.app.ActivityThread");
        Object thread=type.getMethod("systemMain").invoke(null);
        return (Context)type.getMethod("getSystemContext").invoke(thread);
    }
    static final class Item {
        final String pkg,cert,label,icon;
        Item(String pkg,String cert,String label,String icon){
            this.pkg=pkg;this.cert=cert;this.label=label;this.icon=icon;
        }
        String wire(){
            return pkg+","+cert+","+Base64.encodeToString(label.getBytes(StandardCharsets.UTF_8),BASE64)+","+icon;
        }
    }
    private static String icon(PackageManager pm,ResolveInfo r){
        Bitmap b=null;
        try{
            Drawable art=r.loadIcon(pm);
            b=Bitmap.createBitmap(60,60,Bitmap.Config.ARGB_8888);
            art.setBounds(0,0,60,60);art.draw(new Canvas(b));
            ByteArrayOutputStream encoded=new ByteArrayOutputStream();
            if(b.compress(Bitmap.CompressFormat.WEBP_LOSSY,88,encoded)&&encoded.size()<=3100)
                return Base64.encodeToString(encoded.toByteArray(),BASE64);
        }catch(RuntimeException ignored){}
        finally{if(b!=null)b.recycle();}
        return "";
    }
    static Map<String,Item> apps(Context context,String only)throws IOException {
        PackageManager pm=context.getPackageManager();
        Set<String> home=new HashSet<>();
        for(ResolveInfo r:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0))
            if(r.activityInfo!=null)home.add(r.activityInfo.packageName);
        Intent main=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        if(only!=null)main.setPackage(only);
        Map<String,Item> entries=new TreeMap<>();
        for(ResolveInfo r:pm.queryIntentActivities(main,0)){
            ActivityInfo a=r.activityInfo;
            if(a==null||!a.enabled||!a.exported||a.applicationInfo==null||!a.applicationInfo.enabled||
                    a.permission!=null||!SpacePrograms.safe(a.packageName)||home.contains(a.packageName))continue;
            String pkg=a.packageName;
            if(only!=null&&!only.equals(pkg)||entries.containsKey(pkg))continue;
            if((a.applicationInfo.flags&ApplicationInfo.FLAG_SUSPENDED)!=0)continue;
            boolean preinstalled=(a.applicationInfo.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0;
            if(preinstalled&&!SpacePrograms.STORE.equals(pkg)&&!pkg.startsWith("com.google.android.")
                    &&!pkg.equals("com.android.chrome"))continue;
            try{
                PackageInfo p=pm.getPackageInfo(pkg,PackageManager.GET_SIGNING_CERTIFICATES);
                Signature[] certs=p.signingInfo==null?null:p.signingInfo.getApkContentsSigners();
                if(certs==null||certs.length!=1)continue;
                String hash=SpacePrograms.sha(certs[0].toByteArray());
                String title=pkg;
                if(only==null){
                    CharSequence name=r.loadLabel(pm);
                    if(name!=null)title=name.toString().replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();
                    if(title.isEmpty()||title.length()>80)title=pkg;
                }
                entries.put(pkg,new Item(pkg,hash,title,only==null?icon(pm,r):""));
            }catch(PackageManager.NameNotFoundException|RuntimeException changed){/* re-check at launch */}
            if(entries.size()>=512)break;
        }
        return entries;
    }
    static boolean same(Context c,String pkg,String cert)throws IOException{
        if(!SpacePrograms.safe(pkg)||!SpacePrograms.signer(cert))return false;
        Item item=apps(c,pkg).get(pkg);
        return item!=null&&item.cert.equals(cert);
    }
    static boolean services(Context c){
        PackageManager pm=c.getPackageManager();
        try{
            for(String id:new String[]{"com.google.android.gms","com.google.android.gsf",SpacePrograms.STORE}){
                ApplicationInfo app=pm.getApplicationInfo(id,0);
                if(!app.enabled||(app.flags&ApplicationInfo.FLAG_SUSPENDED)!=0||
                        (app.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0)return false;
            }
            return pm.checkSignatures(SpacePrograms.STORE,"com.google.android.gms")==PackageManager.SIGNATURE_MATCH;
        }catch(PackageManager.NameNotFoundException|RuntimeException unavailable){return false;}
    }

    static final class Tasks {
        final ActivityManager manager;
        final Field display,visible;
        Tasks(Context c)throws Exception{
            manager=(ActivityManager)c.getSystemService(Context.ACTIVITY_SERVICE);
            display=ActivityManager.RunningTaskInfo.class.getField("displayId");
            visible=ActivityManager.RunningTaskInfo.class.getField("isVisible");
        }
        boolean busy(String pkg) throws Exception{
            for(ActivityManager.RunningTaskInfo t:manager.getRunningTasks(160)){
                if(t.topActivity!=null&&pkg.equals(t.topActivity.getPackageName())
                        ||t.baseActivity!=null&&pkg.equals(t.baseActivity.getPackageName()))return true;
            }
            return false;
        }
        // Observe only the requested secondary display. Do not log the identity
        // of whatever the user might be running on the guest's main display.
        String top(int id)throws Exception{
            if(id<=0)throw new IOException();
            for(ActivityManager.RunningTaskInfo t:manager.getRunningTasks(64)){
                if(display.getInt(t)!=id||!visible.getBoolean(t)||t.topActivity==null)continue;
                return t.topActivity.getPackageName();
            }
            return null;
        }
    }
    public static void main(String[] args){
        try{
            Context c=context();
            if(!services(c))throw new IOException();
            if(args.length==1&&"list".equals(args[0])){
                Map<String,Item> entries=apps(c,null);
                if(!entries.containsKey(SpacePrograms.STORE))throw new IOException();
                for(Item item:entries.values())System.out.println("APP "+item.wire());
                System.out.println("COUNT "+entries.size());
                return;
            }
            if(args.length==3&&"check".equals(args[0])&&same(c,args[1],args[2])){
                System.out.println(new Tasks(c).busy(args[1])?"BUSY":"READY");
                return;
            }
        }catch(Exception ignored){}
        System.out.println("UNAVAILABLE");
    }
}
