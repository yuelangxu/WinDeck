package com.winlator.cmod.aexe;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.system.*;
import java.io.*;

/** All identity material is obtained from Android, never from the supplied Intent or a package file. */
@SuppressWarnings("deprecation")
final class ConsentPeer {
    private ConsentPeer(){}
    private static byte[][] current(PackageInfo info)throws IOException{
        ConsentRules.require(info!=null && info.signingInfo!=null && info.sharedUserId==null &&
            info.applicationInfo!=null && info.applicationInfo.enabled);
        Signature[] signatures=info.signingInfo.getApkContentsSigners();
        ConsentRules.require(signatures!=null && signatures.length>0 && signatures.length<=16);
        byte[][] result=new byte[signatures.length][];
        for(int i=0;i<result.length;i++)result[i]=signatures[i].toByteArray();
        return result;
    }
    // -1 is permitted only for local discovery. Binder calls always supply the actual UID.
    static int require(Context context,String expected,int callingUid)throws IOException{
        ConsentRules.require(Build.VERSION.SDK_INT>=28);
        PackageManager pm=context.getPackageManager();
        String own=context.getPackageName();
        ConsentRules.require((ConsentRules.HOST.equals(own)&&ConsentRules.CLIENT.equals(expected)) ||
            (ConsentRules.CLIENT.equals(own)&&ConsentRules.HOST.equals(expected)));
        try{
            PackageInfo mine=pm.getPackageInfo(own,PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo peer=pm.getPackageInfo(expected,PackageManager.GET_SIGNING_CERTIFICATES);
            byte[][] self=current(mine),other=current(peer);
            int uid=peer.applicationInfo.uid;
            ConsentRules.require(uid!=android.os.Process.myUid() && mine.applicationInfo.uid==android.os.Process.myUid() &&
                ConsentRules.matches(expected,peer.packageName,callingUid==-1?uid:callingUid,uid,
                    pm.getPackagesForUid(uid),self,other) &&
                pm.checkSignatures(own,expected)==PackageManager.SIGNATURE_MATCH);
            PermissionInfo permission=pm.getPermissionInfo(ConsentRules.ACCESS,0);
            ConsentRules.require(ConsentRules.HOST.equals(permission.packageName) &&
                permission.protectionLevel==PermissionInfo.PROTECTION_SIGNATURE &&
                pm.checkPermission(ConsentRules.ACCESS,ConsentRules.HOST)==PackageManager.PERMISSION_GRANTED &&
                pm.checkPermission(ConsentRules.ACCESS,ConsentRules.CLIENT)==PackageManager.PERMISSION_GRANTED);
            ActivityInfo entry=pm.getActivityInfo(new ComponentName(ConsentRules.CLIENT,ConsentRules.ENTRY),0);
            ConsentRules.require(entry.enabled && entry.exported && entry.targetActivity==null &&
                ConsentRules.ACCESS.equals(entry.permission) && entry.applicationInfo.targetSdkVersion>=35);
            return uid;
        }catch(PackageManager.NameNotFoundException | RuntimeException unavailable){
            throw new IOException("Verified WinDeck installer unavailable.",unavailable);
        }
    }
    static boolean available(Context context){
        try{return require(context,ConsentRules.CLIENT,-1)>=0;}
        catch(IOException | RuntimeException | LinkageError unavailable){return false;}
    }
    static void launchedByHost(Activity activity)throws IOException{
        ComponentName source=activity.getCallingActivity();
        ConsentRules.require(new ComponentName(ConsentRules.HOST,ConsentRules.RELAY).equals(source) &&
            ConsentRules.HOST.equals(activity.getCallingPackage()));
        int uid=require(activity,ConsentRules.HOST,-1);
        if(Build.VERSION.SDK_INT>=35)checkActualCaller(activity,uid);
    }
    private static void checkActualCaller(Activity activity,int expectedUid)throws IOException{
        android.app.ComponentCaller caller=activity.getInitialCaller();
        ConsentRules.require(caller!=null && caller.getUid()==expectedUid &&
            ConsentRules.HOST.equals(caller.getPackage()));
    }
    static long verifyFile(ParcelFileDescriptor fd,long size)throws IOException{
        ConsentRules.require(fd!=null);
        try{
            FileDescriptor raw=fd.getFileDescriptor();
            StructStat stat=Os.fstat(raw);
            int flags=Os.fcntlInt(raw,OsConstants.F_GETFL,0);
            ConsentRules.validateFile(OsConstants.S_ISREG(stat.st_mode),stat.st_nlink,stat.st_size,size,
                (flags&OsConstants.O_ACCMODE)==OsConstants.O_RDONLY);
            return stat.st_size;
        }catch(ErrnoException e){throw new IOException("The read-only snapshot is unavailable.",e);}
    }
    static void close(Closeable resource){
        if(resource!=null)try{resource.close();}catch(IOException ignored){}
    }
}
