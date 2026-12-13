package com.winlator.cmod;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Private, content-addressed packages. Only GuestApkService may load the code. */
final class GuestApps {
    static final String PREFIX="local.windeck.guest.g";
    final File file;
    final boolean multi;
    final long version;
    final String key, pkg, launcher, name;
    private static File dir(Context context){return new File(context.getNoBackupFilesDir(),"GuestPackages");}
    private GuestApps(File file,String digest,PackageInfo info,ActivityInfo item){
        this.file=file;
        this.multi=file.getName().endsWith(".parts");
        this.version=info.getLongVersionCode();
        this.key=PREFIX+digest;
        this.pkg=info.packageName;
        this.launcher=item.name;
        CharSequence label=info.applicationInfo.nonLocalizedLabel;
        String title=label==null?"":label.toString().replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();
        this.name=(title.isEmpty()||title.length()>60?pkg:title)+" (WinDeck)";
    }

    private static String hash(File file)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buf=new byte[65536];
        try(FileInputStream in=new FileInputStream(file)){
            for(int n;(n=in.read(buf))!=-1;)digest.update(buf,0,n);
        }
        StringBuilder s=new StringBuilder();
        for(byte n:digest.digest())s.append(String.format(Locale.ROOT,"%02x",n&255));
        return s.toString();
    }
    private static GuestApps inspect(Context owner,File file)throws Exception{
        if(Build.VERSION.SDK_INT<29)throw new IOException("This feature needs Android 10 or newer.");
        if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||file.length()>32L*1024*1024)
            throw new IOException("Choose a standalone APK up to 32 MiB.");
        try(ZipFile zip=new ZipFile(file)){
            long total=0;
            int count=0,dex=0;
            java.util.Enumeration<? extends ZipEntry> entries=zip.entries();
            while(entries.hasMoreElements()){
                ZipEntry item=entries.nextElement();
                String n=item.getName();
                if(++count>4096||item.getSize()<0||item.getSize()>64L*1024*1024
                    ||(total+=item.getSize())>64L*1024*1024)throw new IOException("This APK exceeds the guest limits.");
                if(n.endsWith(".so")||n.matches("classes[0-9]+\\.dex"))
                    throw new IOException("Native libraries and multiple DEX files are not supported yet.");
                if(n.equals("classes.dex")&&item.getSize()>0&&item.getSize()<=16L*1024*1024)dex++;
            }
            if(dex!=1)throw new IOException("One classes.dex up to 16 MiB is required.");
        }
        PackageInfo p=owner.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(),
                PackageManager.GET_ACTIVITIES|PackageManager.GET_SIGNING_CERTIFICATES);
        if(p==null||p.signingInfo==null||p.applicationInfo==null||p.applicationInfo.minSdkVersion>Build.VERSION.SDK_INT)
            throw new IOException("This APK could not be verified for this version of Android.");
        if(p.activities==null||p.activities.length!=1||!p.activities[0].enabled||p.activities[0].targetActivity!=null)
            throw new IOException("The experimental runtime needs one ordinary Android activity.");
        return new GuestApps(file,hash(file),p,p.activities[0]);
    }
    static GuestApps installPrivateParts(Context owner,com.winlator.cmod.aexe.PrivateParts inputs)throws IOException{
        if(Build.VERSION.SDK_INT<30)throw new IOException("Private resource APKs need Android 11 or newer.");
        String key=inputs.persist(dir(owner),(folder,digest,pkg,version,names)->
            GuestResourceSet.inspect(owner,folder,digest,pkg,version,names));
        try{return get(owner,PREFIX+key);}
        catch(Exception e){throw new IOException("Could not reopen the private resource set.",e);}
    }
    static GuestApps get(Context c,String key)throws Exception{
        if(!key.startsWith(PREFIX)||!key.substring(PREFIX.length()).matches("[a-f0-9]{64}"))
            throw new IOException("Invalid guest reference.");
        File root=dir(c);
        if(!root.equals(root.getCanonicalFile()))throw new IOException("Invalid guest folder.");
        String digest=key.substring(PREFIX.length());
        File folder=new File(root,digest+".parts");
        if(Files.exists(folder.toPath(),LinkOption.NOFOLLOW_LINKS)){
            PackageInfo app=GuestResourceSet.inspect(c,folder,digest,null,0,null);
            return new GuestApps(folder,digest,app,app.activities[0]);
        }
        GuestApps item=inspect(c,new File(root,digest+".apk"));
        if(!key.equals(item.key))throw new IOException("The installed APK changed. Reinstall it from its source.");
        return item;
    }
    static int append(Context owner,JSONArray rows,GuestLabels labels){
        File[] files=dir(owner).listFiles();
        if(files==null)return 0;
        int[] inspected={0};
        for(File file:files){
            if(!file.getName().matches("[a-f0-9]{64}\\.(?:apk|parts)"))continue;
            String digest=file.getName().substring(0,64);
            String key=PREFIX+digest;
            try{
                // get() gives the set precedence. Do not store a set label against an APK.
                if(file.getName().endsWith(".apk") &&
                        Files.exists(new File(file.getParentFile(),digest+".parts").toPath(),LinkOption.NOFOLLOW_LINKS))continue;
                GuestLabels.Label label=labels.read(file,android.os.SystemClock.elapsedRealtime(),()->{
                    inspected[0]++;
                    GuestApps item=get(owner,key);
                    if(!item.file.equals(file))throw new IOException("Guest package changed during listing.");
                    return new GuestLabels.Label(item.name,item.pkg);
                });
                rows.put(new JSONObject().put("pkg",key).put("name",label.name)
                        .put("isolated",true).put("packageName",label.packageName));
            }catch(Exception bad){android.util.Log.w("WinDeckGuest","Skipping an invalid guest package");}
        }
        return inspected[0];
    }
    private GuestApps install(Context owner)throws Exception{
        File root=dir(owner);
        Files.createDirectories(root.toPath());
        if(!root.equals(root.getCanonicalFile()))throw new IOException("Invalid guest folder.");
        File target=new File(root,key.substring(PREFIX.length())+".apk");
        if(!target.exists()){
            File tmp=File.createTempFile("package-", ".stage",root);
            try {
                Files.copy(file.toPath(),tmp.toPath(),StandardCopyOption.REPLACE_EXISTING);
                if(!key.equals(PREFIX+hash(tmp))||!tmp.setReadOnly())throw new IOException("The APK changed while copying.");
                Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
            }finally{tmp.delete();}
        }
        return get(owner,key);
    }
    static void choose(Activity owner,File file,Consumer<GuestApps> launch){
        DeskWorkers.ANDROID.execute(()->{
            GuestApps candidate=null;String why="";
            try{candidate=inspect(owner,file);}catch(Exception failed){why=failed.getMessage();}
            GuestApps apk=candidate;
            String detail=why;
            owner.runOnUiThread(()->{
                if(owner.isFinishing()||owner.isDestroyed())return;
                DeskPrompt dialog=new DeskPrompt(owner)
                    .setTitle(apk==null?"APK compatibility":apk.name)
                    .setMessage(apk==null?detail+"\n\nNo changes were made. You can use the tablet installer instead.":
                        apk.pkg+"\n\nInstall a private copy in WinDeck and open it in an isolated process. Only basic, single-activity apps work. No host permissions or persistent guest data. Close the window to end the session.\n\nOnly open APKs you trust.")
                    .setNegativeButton("Cancel",null)
                    .setNeutralButton("Tablet installer…",(d,i)->DeskAndroid.install(owner,file));
                if(apk!=null)dialog.setPositiveButton("Install in WinDeck",(d,i)->DeskWorkers.ANDROID.execute(()->{
                    try{
                        GuestApps saved=apk.install(owner);
                        owner.runOnUiThread(()->launch.accept(saved));
                    }catch(Exception error){owner.runOnUiThread(()->DeskPrompt.message(owner,"Android installation","Could not save this guest package."));}
                }));
                dialog.show();
            });
        });
    }
}
