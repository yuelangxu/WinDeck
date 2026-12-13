package com.winlator.cmod.aexe;

import java.io.*;
import java.security.*;
import java.util.*;

/** Wire constants and validation shared by two separately signed-at-release applications. */
final class ConsentRules {
    static final String HOST="local.windeck.mobile";
    static final String CLIENT="local.windeck.consent35";
    static final String ENTRY="com.winlator.cmod.aexe.ConsentActivity";
    static final String RELAY="com.winlator.cmod.aexe.ConsentRelay";
    static final String ACCESS=HOST+".permission.REVIEW_AEXE";
    static final String ACTION=CLIENT+".REVIEW_V1";
    static final String TOKEN=CLIENT+".READ_ONCE_V1";
    static final String KEY="ticket",CHANNEL="channel";
    static final long WINDOW=60000L;
    static final int REVIEW=5311;
    static final int PRIVATE_LIMIT=32<<20;

    private ConsentRules(){}
    static void require(boolean allowed)throws IOException {
        if(!allowed)throw new IOException("The WinDeck request expired or could not be verified.");
    }

    static boolean matches(String expected,String candidate,int actualUid,int packageUid,
                           String[] uidPackages,byte[][] self,byte[][] peer){
        if(!HOST.equals(expected) && !CLIENT.equals(expected))return false;
        if(!expected.equals(candidate) || actualUid<0 || actualUid!=packageUid ||
            uidPackages==null || uidPackages.length!=1 || !expected.equals(uidPackages[0]) ||
            self==null || peer==null || self.length==0 || self.length!=peer.length || self.length>16)return false;
        // Compare the full, current set. A historical certificate by itself is insufficient.
        boolean[] used=new boolean[peer.length];
        for(int i=0;i<self.length;i++){
            byte[] own=self[i];
            if(own==null || own.length==0)return false;
            for(int k=0;k<i;k++)if(MessageDigest.isEqual(own,self[k]))return false;
            int found=-1;
            for(int j=0;j<peer.length;j++)
                if(!used[j] && peer[j]!=null && MessageDigest.isEqual(own,peer[j]))found=j;
            if(found<0)return false;
            used[found]=true;
        }
        return true;
    }
    static boolean validTicket(String id){return id!=null && id.matches("[0-9a-f]{64}");}
    static String newTicket(){
        byte[] rnd=new byte[32];
        new SecureRandom().nextBytes(rnd);
        StringBuilder s=new StringBuilder(64);
        for(byte b:rnd)s.append(Integer.toHexString((b&255)+256).substring(1));
        return s.toString();
    }
    static boolean eligible(AexeSet set){
        return set.count==1 && set.omitted==0 && set.expansionBytes()==0 && set.installBytes<=PRIVATE_LIMIT;
    }
    static boolean safeTarget(String pkg){
        return pkg!=null && !HOST.equals(pkg) && !CLIENT.equals(pkg) && !pkg.equals("android");
    }
    static void validateFile(boolean regular,long links,long actual,long declared,boolean readOnly)throws IOException {
        require(regular && links==0 && readOnly && actual==declared && actual>=22 && actual<=ObbData.OUTER);
    }
    static byte[] digest(AexeSet set)throws IOException {
        require(safeTarget(set.packageName));
        return AexeSet.sha().digest(set.encode());
    }
    static void confirm(AexeSet set,String pkg,long version,byte[] expected)throws IOException {
        require(set.packageName.equals(pkg) && version==set.versionCode &&
            expected!=null && expected.length==32 && MessageDigest.isEqual(expected,digest(set)));
    }
    static boolean cancelledBeforeSubmit(boolean created,boolean delivered,String expected,String returned,boolean unsubmitted){
        return created && (!delivered || (unsubmitted && validTicket(expected) && expected.equals(returned)));
    }
    static boolean samePrior(long prior,long current){return prior==current && (prior==-1 || prior>0);}
    static boolean sameInstall(String expected,String observed,long target,long actual,long stamp,long current,
                               String installer,boolean enabled){
        return expected!=null && expected.equals(observed) && target==actual && stamp>0 && stamp==current &&
            CLIENT.equals(installer) && enabled;
    }

    /** One owner of a readable snapshot. Replays and expiration cannot transfer a second handle. */
    static final class Lease<T extends Closeable> implements Closeable {
        private T file;
        private final String id;
        private final int uid;
        private final long issued;
        Lease(T file,String id,int uid,long issued){
            if(file==null || !validTicket(id) || uid<0 || issued<0)throw new IllegalArgumentException();
            this.file=file;this.id=id;this.uid=uid;this.issued=issued;
        }
        synchronized T take(String supplied,int caller,boolean trusted,long now)throws IOException {
            if(now<issued || now-issued>=WINDOW)close();
            require(file!=null && uid==caller && trusted && id.equals(supplied));
            T owned=file;file=null;return owned;
        }
        @Override public synchronized void close(){
            T owned=file;file=null;
            if(owned!=null)try{owned.close();}catch(IOException ignored){}
        }
    }
}
