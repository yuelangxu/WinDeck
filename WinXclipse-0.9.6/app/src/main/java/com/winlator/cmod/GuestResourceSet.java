package com.winlator.cmod;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.system.*;
import com.winlator.cmod.aexe.PrivateParts;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Read-only inspection of an app-private APK cluster. Never use PackageInstaller or load code here. */
@SuppressWarnings("deprecation")
final class GuestResourceSet {
    private GuestResourceSet(){}
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("The private Android package set could not be verified.");
    }
    private static void verified(boolean ok,String phase)throws IOException{
        if(!ok){
            android.util.Log.w("WinDeckGuest","Private set verification failed at "+phase);
            throw new IOException("The private Android package set could not be verified.");
        }
    }
    private static byte[] signer(PackageInfo pkg)throws IOException{
        verified(pkg!=null && pkg.signingInfo!=null && pkg.sharedUserId==null &&
            pkg.applicationInfo!=null && pkg.applicationInfo.enabled,"package identity");
        Signature[] s=pkg.signingInfo.getApkContentsSigners();
        verified(s!=null && s.length==1 && s[0]!=null && s[0].toByteArray().length>0,"current signer");
        return s[0].toByteArray();
    }
    private static boolean none(Object[] items){return items==null || items.length==0;}
    private static boolean regular(StructStat st){
        return OsConstants.S_ISREG(st.st_mode) && st.st_nlink==1 && (st.st_mode&0222)==0 &&
            st.st_size>=100 && st.st_size<=(32L<<20);
    }
    private static StructStat check(File file)throws IOException{
        try{
            StructStat st=Os.lstat(file.getAbsolutePath());
            require(regular(st));
            return st;
        }catch(ErrnoException error){throw new IOException("Private APK unavailable.",error);}
    }
    private static final int FLAGS=PackageManager.GET_ACTIVITIES|PackageManager.GET_SIGNING_CERTIFICATES|
        PackageManager.GET_RECEIVERS|PackageManager.GET_SERVICES|PackageManager.GET_PROVIDERS|
        PackageManager.GET_PERMISSIONS|PackageManager.GET_INSTRUMENTATION;
    private static boolean same(File expected,String reported)throws IOException{
        if(reported==null)return false;
        File member=new File(reported);
        return expected.equals(member) || (member.isAbsolute() && expected.getCanonicalFile().equals(member.getCanonicalFile()));
    }
    static PackageInfo inspect(Context c,File folder,String key,String expectedPackage,long expectedVersion,
                               String[] expectedNames)throws IOException{
        require(Build.VERSION.SDK_INT>=30 && key!=null && key.equals(PrivateParts.digest(folder)));
        File[] files=PrivateParts.files(folder);
        StructStat[] before=new StructStat[files.length];
        for(int i=0;i<files.length;i++)before[i]=check(files[i]);
        PackageManager pm=c.getPackageManager();
        // Require full cluster and base information in addition to independent
        // per-file authentication. Archive signing metadata differs between Android releases.
        PackageInfo app,base;
        try{
            app=pm.getPackageArchiveInfo(folder.getPath(),FLAGS);
            base=pm.getPackageArchiveInfo(files[0].getPath(),FLAGS);
        }catch(RuntimeException e){
            android.util.Log.w("WinDeckGuest","PackageManager could not inspect this APK cluster.");
            throw new IOException("This Android version could not verify all resource APKs.",e);
        }
        verified(app!=null && app.splitNames!=null && app.splitNames.length==files.length-1,
            "signed cluster inspection");
        verified(base!=null,"signed base inspection");
        byte[] current=signer(app);
        verified(MessageDigest.isEqual(current,signer(base)),"current signer consistency");
        require(app.packageName!=null && app.packageName.equals(base.packageName) &&
            !app.packageName.equals(c.getPackageName()) && !"local.windeck.consent35".equals(app.packageName) &&
            !"android".equals(app.packageName) && app.getLongVersionCode()>0 &&
            app.getLongVersionCode()==base.getLongVersionCode() && none(base.splitNames));
        if(expectedPackage!=null)require(expectedPackage.equals(app.packageName) &&
            app.getLongVersionCode()==expectedVersion && Arrays.equals(expectedNames,app.splitNames));
        ApplicationInfo ai=app.applicationInfo;
        ApplicationInfo single=base.applicationInfo;
        boolean noPaths=ai.sourceDir==null && ai.publicSourceDir==null &&
            ai.splitSourceDirs==null && ai.splitPublicSourceDirs==null &&
            single.sourceDir==null && single.publicSourceDir==null &&
            single.splitSourceDirs==null && single.splitPublicSourceDirs==null;
        verified(ai.targetSdkVersion>=30 && ai.minSdkVersion<=Build.VERSION.SDK_INT,"SDK limits");
        verified(ai.className==null || "android.app.Application".equals(ai.className),"standard Application");
        verified((ai.flags&ApplicationInfo.FLAG_HAS_CODE)!=0,"base code flag");
        if(noPaths){
            PrivateParts.verifyBindings(folder,key,app.packageName,app.getLongVersionCode(),app.splitNames);
            android.util.Log.i("WinDeckGuest","Signed cluster has no paths; verified "+files.length+" ordered manifests and digests.");
        } else {
            verified(ai.splitSourceDirs!=null && ai.splitSourceDirs.length==app.splitNames.length,"split path count");
            verified(same(files[0],ai.sourceDir)&&same(files[0],single.sourceDir),"cluster base path");
            if(ai.publicSourceDir!=null || single.publicSourceDir!=null || ai.splitPublicSourceDirs!=null){
                verified(same(files[0],ai.publicSourceDir)&&same(files[0],single.publicSourceDir)
                    && ai.splitPublicSourceDirs!=null && ai.splitPublicSourceDirs.length==app.splitNames.length,
                    "public cluster paths");
            }
        }
        verified(none(app.services) && none(app.providers) && none(app.receivers) && none(app.instrumentation) &&
            none(app.requestedPermissions) && none(app.permissions) && app.activities!=null && app.activities.length==1 &&
            base.activities!=null && base.activities.length==1 && app.activities[0].targetActivity==null &&
            app.activities[0].enabled && app.activities[0].name!=null &&
            app.activities[0].name.equals(base.activities[0].name) && app.packageName.equals(app.activities[0].packageName),
            "activity and permission limits");
        for(int i=0;i<app.splitNames.length;i++){
            String name=app.splitNames[i];
            verified(PrivateParts.config(name) && (i==0 || app.splitNames[i-1].compareTo(name)<0) &&
                (noPaths || same(files[i+1],ai.splitSourceDirs[i]) && (ai.splitPublicSourceDirs==null ||
                    same(files[i+1],ai.splitPublicSourceDirs[i]))),"ordered resource paths");
        }
        try{
            com.winlator.cmod.aexe.SplitVerification.requireAll(c,folder,key,app.packageName,
                app.getLongVersionCode(),app.splitNames,current);
        }catch(IOException | RuntimeException | LinkageError failed){
            android.util.Log.w("WinDeckGuest","Independent APK verification failed.");
            throw new IOException("WinDeck could not authenticate every APK.",failed);
        }
        for(int i=0;i<files.length;i++){
            StructStat after=check(files[i]);
            verified(before[i].st_dev==after.st_dev && before[i].st_ino==after.st_ino &&
                before[i].st_size==after.st_size,"immutable package set");
        }
        require(key.equals(PrivateParts.digest(folder)));
        return app;
    }

    static ParcelFileDescriptor[] write(Parcel output,GuestApps app)throws IOException{
        File[] files=PrivateParts.files(app.file);
        ParcelFileDescriptor[] pinned=new ParcelFileDescriptor[files.length];
        boolean ready=false;
        try{
            output.writeInt(files.length);
            for(int i=0;i<files.length;i++){
                StructStat before=check(files[i]);
                pinned[i]=ParcelFileDescriptor.open(files[i],ParcelFileDescriptor.MODE_READ_ONLY);
                StructStat opened=Os.fstat(pinned[i].getFileDescriptor());
                require(regular(opened) && before.st_dev==opened.st_dev && before.st_ino==opened.st_ino &&
                        before.st_size==opened.st_size);
                output.writeFileDescriptor(pinned[i].getFileDescriptor());
            }
            output.writeString(app.key.substring(GuestApps.PREFIX.length()));
            output.writeLong(app.version);
            ready=true;
            return pinned;
        }catch(ErrnoException error){throw new IOException("The private package changed.",error);}
        finally{if(!ready)release(pinned);}
    }
    static void release(ParcelFileDescriptor[] files){
        if(files!=null)for(ParcelFileDescriptor file:files)
            if(file!=null)try{file.close();}catch(IOException ignored){}
    }
}
