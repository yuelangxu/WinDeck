package com.winlator.cmod;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import java.lang.ref.WeakReference;

/** Avoid laying a second, empty launcher over this process's existing Wine task.
 * Never clear a task, launch a new guest, consume a file/shortcut, or finish its root. */
final class DeskSessionReturn {
    private static WeakReference<Activity> owner=new WeakReference<>(null);
    static void remember(Activity wine){owner=new WeakReference<>(wine);}
    static void forget(Activity wine){if(owner.get()==wine)owner.clear();}
    static boolean yieldDuplicate(Activity candidate, Bundle saved){
        Activity wine=owner.get();
        if(saved!=null || wine==null || wine==candidate || wine.isDestroyed() || wine.isFinishing()
                || candidate.isTaskRoot() || candidate.getCallingActivity()!=null
                || wine.getTaskId()<0 || wine.getTaskId()!=candidate.getTaskId()
                || !wine.getPackageName().equals(candidate.getPackageName()))return false;
        return pureLauncher(candidate.getIntent(),candidate.getPackageName());
    }
    static boolean pureLauncher(Intent i,String pkg){
        if(i==null || !Intent.ACTION_MAIN.equals(i.getAction()) ||
                !i.hasCategory(Intent.CATEGORY_LAUNCHER) || i.getCategories().size()!=1 ||
                i.getData()!=null || i.getType()!=null || i.getClipData()!=null || i.getSelector()!=null)return false;
        ComponentName c=i.getComponent();
        if(c==null||!pkg.equals(c.getPackageName()))return false;
        String n=c.getClassName();
        if(!n.equals("com.winlator.cmod.LauncherDefault") && !n.equals("com.winlator.cmod.LauncherAlternative"))
            return false;
        try{
            Bundle extras=i.getExtras();
            return extras==null || extras.isEmpty();
        }catch(RuntimeException unreadable){return false;}
    }
}
