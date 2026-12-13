package com.winlator.cmod.aexe;

import android.content.*;
import android.content.pm.*;
import java.io.IOException;
import java.util.*;

/** Only hold unfinished games installed by this specific client, including across process death. */
final class ConsentGate {
    private ConsentGate(){}
    private static SharedPreferences prefs(Context c){
        return c.getSharedPreferences("aexe_consent_games_v1",Context.MODE_PRIVATE);
    }
    private static Set<String> differentVersions(Context c,AexeSet set){
        Set<String> retained=new HashSet<>();
        for(String mark:prefs(c).getStringSet(set.packageName,Collections.emptySet()))
            if(!mark.startsWith(set.versionCode+"|"))retained.add(mark);
        return retained;
    }
    static boolean hold(Context c,AexeSet set)throws IOException {
        if(set.expansionBytes()==0)return false;
        long before=ConsentPackage.prior(c,set.packageName);
        if(pending(c,set.packageName))before=-1;
        Set<String> marks=differentVersions(c,set);
        boolean created=marks.size()==prefs(c).getStringSet(set.packageName,Collections.emptySet()).size();
        marks.add(new ObbTicket(set.versionCode,before,0).encode());
        ConsentRules.require(prefs(c).edit().putStringSet(set.packageName,marks).commit());
        return created;
    }
    static void release(Context c,AexeSet set,boolean verified)throws IOException {
        Set<String> marks=differentVersions(c,set);
        SharedPreferences.Editor editor=prefs(c).edit();
        if(marks.isEmpty())editor.remove(set.packageName);
        else editor.putStringSet(set.packageName,marks);
        if(verified)ConsentRules.require(editor.commit());
        else editor.apply();
    }
    static boolean pending(Context c,String pkg){
        if(pkg==null)return false;
        Set<String> marks=prefs(c).getStringSet(pkg,Collections.emptySet());
        if(marks.isEmpty())return false;
        try{
            PackageInfo p=ConsentPackage.installed(c,pkg);
            boolean client=ConsentRules.CLIENT.equals(ConsentPackage.source(c,pkg));
            for(String mark:marks)
                if(ObbTicket.pending(mark,ConsentPackage.version(p),p.lastUpdateTime,client))return true;
            return false;
        }catch(PackageManager.NameNotFoundException | RuntimeException denied){return true;}
    }
}
