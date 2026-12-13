package com.winlator.cmod;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import android.os.Bundle;
import com.winlator.cmod.space.SpacePrograms;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/** Only a visible launcher activity can reach this check. An app label is
 * never a cross-device identity. Declared dependencies are hints, not proof. */
final class DeskGoogleApp {
    final DeskSpaceLease.App app;
    final SpacePrograms.Route target;
    static final String PREFIX="local.windeck.space.";
    private DeskGoogleApp(DeskSpaceLease.App app,SpacePrograms.Route target){
        this.app=app;this.target=target;
    }
    @SuppressWarnings("deprecation")
    static DeskGoogleApp check(Context c,String pkg,boolean explicit,DeskSpaceLease lease){
        try{
            int flags=PackageManager.GET_META_DATA|PackageManager.GET_PERMISSIONS|PackageManager.GET_SHARED_LIBRARY_FILES;
            flags|=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
            PackageInfo p=c.getPackageManager().getPackageInfo(pkg,flags);
            Bundle meta=p.applicationInfo==null?null:p.applicationInfo.metaData;
            boolean gms=meta!=null&&meta.containsKey("com.google.android.gms.version");
            boolean games=meta!=null&&meta.containsKey("com.google.android.gms.games.APP_ID");
            boolean maps=meta!=null&&(meta.containsKey("com.google.android.geo.API_KEY")||meta.containsKey("com.google.android.maps.v2.API_KEY"));
            String[] libraries=p.applicationInfo==null?null:p.applicationInfo.sharedLibraryFiles;
            if(libraries!=null)for(String path:libraries){
                if(path!=null&&path.endsWith("/com.google.android.maps.jar"))maps=true;
            }
            boolean needs=SpacePrograms.signals(pkg,gms,games,maps,p.requestedPermissions,libraries);
            if(!explicit&&(!needs||DeskPlay.check(c).local()))return new DeskGoogleApp(null,SpacePrograms.Route.LOCAL);
            Signature[] signatures=Build.VERSION.SDK_INT>=28
                    ?(p.signingInfo==null?null:p.signingInfo.getApkContentsSigners()):p.signatures;
            String cert=signatures!=null&&signatures.length==1?SpacePrograms.sha(signatures[0].toByteArray()):null;
            DeskSpaceLease.App guest=lease.find(pkg);
            return new DeskGoogleApp(guest,SpacePrograms.route(needs,false,explicit,lease.linked(),cert,guest==null?null:guest.cert));
        }catch(PackageManager.NameNotFoundException|RuntimeException removed){return null;}
    }
    static void append(JSONArray rows,DeskSpaceLease lease)throws org.json.JSONException{
        Set<String> seen=new HashSet<>();
        for(int i=0;i<rows.length();i++)seen.add(rows.getJSONObject(i).optString("pkg"));
        for(DeskSpaceLease.App app:lease.apps()){
            if(seen.contains(app.pkg)||DeskPlay.STORE.equals(app.pkg))continue;
            rows.put(new JSONObject().put("pkg",app.entry).put("name",app.label+" (Android Space)")
                    .put("space",true).put("packageName",app.pkg));
        }
    }
}
