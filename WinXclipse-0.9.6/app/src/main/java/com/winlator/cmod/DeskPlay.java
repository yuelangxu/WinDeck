package com.winlator.cmod;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import org.json.JSONException;
import org.json.JSONObject;

/** Offline package checks. No account, network, device identity or Play Integrity request. */
final class DeskPlay {
    static final String STORE="com.android.vending";
    private static final String SERVICES="com.google.android.gms",FRAMEWORK="com.google.android.gsf";
    private DeskPlay(){}

    static DeskPlayRoute check(Context context){
        PackageManager pm=context.getPackageManager();
        boolean paired;
        try{paired=pm.checkSignatures(STORE,SERVICES)==PackageManager.SIGNATURE_MATCH;}
        catch(RuntimeException e){paired=false;}
        return new DeskPlayRoute(component(pm,STORE),component(pm,SERVICES),component(pm,FRAMEWORK),paired);
    }

    private static DeskPlayRoute.State component(PackageManager pm,String pkg){
        try{
            ApplicationInfo app=pm.getApplicationInfo(pkg,PackageManager.MATCH_DISABLED_COMPONENTS);
            if(!app.enabled||(app.flags&ApplicationInfo.FLAG_SUSPENDED)!=0)return DeskPlayRoute.State.DISABLED;
            if((app.flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0)
                return DeskPlayRoute.State.UNVERIFIED;
            if(STORE.equals(pkg)){
                Intent i=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(STORE);
                ResolveInfo match=pm.resolveActivity(i,0);
                ActivityInfo a=match==null?null:match.activityInfo;
                if(a==null||!a.exported||!a.enabled||!STORE.equals(a.packageName))
                    return DeskPlayRoute.State.NOT_LAUNCHABLE;
            }
            return DeskPlayRoute.State.AVAILABLE;
        }catch(PackageManager.NameNotFoundException e){return DeskPlayRoute.State.ABSENT;}
        catch(RuntimeException e){return DeskPlayRoute.State.UNVERIFIED;}
    }

    static JSONObject describe(DeskPlayRoute r,boolean linked,boolean preferLinked){
        JSONObject result=new JSONObject();
        try{
            result.put("local",r.local()).put("reason",r.reason()).put("store",r.store.name())
                .put("services",r.services.name()).put("framework",r.framework.name())
                .put("paired",r.paired).put("linked",linked).put("preferLinked",preferLinked)
                .put("target",r.choose(linked,preferLinked).name());
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        return result;
    }
}
