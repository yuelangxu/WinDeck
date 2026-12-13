package com.winlator.cmod.space;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Closed launch identities shared by the desktop and the independent Android catalog. */
public final class SpacePrograms {
    public static final String STORE="com.android.vending";
    public static final String PREFIX="local.windeck.space.a";
    private static final Pattern PACKAGE=Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern SHA=Pattern.compile("[a-f0-9]{64}");
    private SpacePrograms(){}
    public static boolean initialSize(boolean guest,int w,int h){return guest?w==1152&&h==720:w==1280&&h==800;}
    public static boolean signer(String value){return value!=null&&SHA.matcher(value).matches();}
    public static boolean safe(String pkg){
        if(pkg==null||pkg.length()>240||!PACKAGE.matcher(pkg).matches())return false;
        String k=pkg.toLowerCase(Locale.ROOT)+".";
        return !(k.startsWith("local.windeck.")||k.startsWith("local.mint.")||k.startsWith("org.freedos.")
            ||k.startsWith("com.termux.")||k.startsWith("org.termux.")||k.startsWith("com.ldmnq.")
            ||k.startsWith("com.android.ld.")||k.startsWith("com.ld.")||k.startsWith("com.ldplayer.")
            ||k.contains(".launcher.")||k.contains(".launcher3.")||k.startsWith("com.android.systemui.")
            ||k.startsWith("com.android.shell.")||k.startsWith("com.android.settings.")
            ||k.startsWith("com.google.android.gms.")||k.startsWith("com.google.android.gsf."));
    }
    public static String sha(byte[] bytes){
        byte[] hash;
        try{hash=MessageDigest.getInstance("SHA-256").digest(bytes);}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        StringBuilder s=new StringBuilder(64);
        for(byte x:hash)s.append(Integer.toHexString((x&255)+256).substring(1));
        return s.toString();
    }
    public static String key(String pkg,String cert){
        if(!safe(pkg)||!signer(cert))throw new IllegalArgumentException("Invalid Android identity");
        return PREFIX+sha((pkg+"\n"+cert).getBytes(StandardCharsets.US_ASCII));
    }
    public static boolean signals(String pkg,boolean gmsVersion,boolean playGames,boolean maps,
                                  String[] permissions,String[] libraries) {
        if(STORE.equals(pkg)||gmsVersion||playGames||maps)return true;
        if(permissions!=null)for(String p:permissions)if(p!=null&&(
                p.equals("com.android.vending.BILLING")||p.equals("com.android.vending.CHECK_LICENSE")
                ||p.startsWith("com.google.android.c2dm.permission.")
                ||p.startsWith("com.google.android.gms.permission.")
                ||p.startsWith("com.google.android.providers.gsf.permission.")
                ||p.startsWith("com.google.android.gms.auth.")))return true;
        if(libraries!=null)for(String lib:libraries)if(lib!=null&&
                (lib.equals("com.google.android.maps")||lib.equals("com.google.android.gms")))return true;
        return false;
    }
    public enum Route { LOCAL, SPACE, MISSING, UNLINKED, MISMATCH }
    public static Route route(boolean needsGoogle,boolean available,boolean forceSpace,boolean linked,
                              String expected,String installed){
        if(!forceSpace&&(!needsGoogle||available))return Route.LOCAL;
        if(!linked)return Route.UNLINKED;
        if(installed==null)return Route.MISSING;
        if(!signer(expected)||!expected.equals(installed))return Route.MISMATCH;
        return Route.SPACE;
    }
}
