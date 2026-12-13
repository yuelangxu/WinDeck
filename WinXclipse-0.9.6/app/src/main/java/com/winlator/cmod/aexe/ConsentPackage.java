package com.winlator.cmod.aexe;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import java.io.IOException;

/** The helper and WinDeck both re-check the package manager after an installation. */
@SuppressWarnings("deprecation")
final class ConsentPackage {
    private ConsentPackage(){}
    static PackageInfo installed(Context c,String pkg)throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(pkg,0);
    }
    static long version(PackageInfo info){
        return Build.VERSION.SDK_INT>=28 ? info.getLongVersionCode() : (info.versionCode & 0xffffffffL);
    }
    static String source(Context c,String pkg)throws PackageManager.NameNotFoundException {
        PackageManager pm=c.getPackageManager();
        return Build.VERSION.SDK_INT>=30 ? pm.getInstallSourceInfo(pkg).getInstallingPackageName() :
            pm.getInstallerPackageName(pkg);
    }
    static long prior(Context c,String pkg){
        try{return installed(c,pkg).lastUpdateTime;}
        catch(PackageManager.NameNotFoundException missing){return -1;}
    }
    static PackageInfo verify(Context c,AexeSet set,long expectedStamp,int uid)throws IOException{
        try{
            PackageInfo p=installed(c,set.packageName);
            ConsentRules.require(p.applicationInfo!=null && (uid<0 || uid==p.applicationInfo.uid) &&
                ConsentRules.sameInstall(set.packageName,p.packageName,set.versionCode,version(p),
                    expectedStamp==0?p.lastUpdateTime:expectedStamp,p.lastUpdateTime,
                    source(c,set.packageName),p.applicationInfo.enabled) &&
                c.getPackageManager().getLaunchIntentForPackage(set.packageName)!=null);
            return p;
        }catch(PackageManager.NameNotFoundException | RuntimeException missing){
            throw new IOException("The installed app could not be verified.",missing);
        }
    }
}
