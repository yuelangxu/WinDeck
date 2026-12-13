package com.winlator.cmod.apkverify;

import com.android.apksig.ApkVerifier;
import com.android.apksig.util.DataSink;
import com.android.apksig.util.DataSource;
import com.android.apksig.util.DataSources;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.List;

/** Verifies a single descriptor. Call only from the short-lived isolated verifier. */
public final class ApkCertificate {
    private ApkCertificate(){}
    private static final int MAX_APK=32<<20;
    private static final int MAX_VIEW=2<<20;
    private static void check(boolean value)throws IOException{
        if(!value)throw new IOException("Independent APK verification failed.");
    }
    // Retain apksig's streaming FileChannel implementation. Reject oversized materialized views
    // including those requested from subranges. No mmap, filesystem paths or network fallback.
    private static final class Bounded implements DataSource {
        private final DataSource source;
        Bounded(DataSource source){this.source=source;}
        @Override public long size(){return source.size();}
        @Override public DataSource slice(long start,long length){
            if(start<0 || length<0 || start>size()-length)throw new IndexOutOfBoundsException();
            return new Bounded(source.slice(start,length));
        }
        private void range(long start,long length)throws IOException{
            check(start>=0 && length>=0 && start<=size()-length);
        }
        @Override public ByteBuffer getByteBuffer(long start,int length)throws IOException{
            range(start,length);check(length<=MAX_VIEW);
            return source.getByteBuffer(start,length);
        }
        @Override public void copyTo(long start,int length,ByteBuffer target)throws IOException{
            range(start,length);check(length<=MAX_VIEW);
            source.copyTo(start,length,target);
        }
        @Override public void feed(long start,long length,DataSink target)throws IOException{
            range(start,length);
            source.feed(start,length,target);
        }
    }

    /**
     * Authenticate for the current Android API level, never a deliberately older release.
     * expectedSha256 is SHA-256 of the complete current signer DER returned by PackageManager.
     * No signer-history, v1, stamp or digest-only fallback.
     */
    public static int verify(FileChannel input,long length,int sdk,byte[] expectedSha256)throws IOException{
        try{
            check(input!=null && input.isOpen() && length>=100 && length<=MAX_APK &&
                input.size()==length && expectedSha256!=null && expectedSha256.length==32 &&
                sdk>=30 && sdk<=37);
            DataSource bytes=new Bounded(DataSources.asDataSource(input,0,length));
            ApkVerifier.Result r=new ApkVerifier.Builder(bytes)
                .setMinCheckedPlatformVersion(sdk).setMaxCheckedPlatformVersion(sdk).build().verify();
            check(r.isVerified() && !r.containsErrors() && r.getAllErrors().isEmpty() &&
                r.getWarnings().isEmpty() && !r.isVerifiedUsingV1Scheme() && !r.isVerifiedUsingV4Scheme());
            List<X509Certificate> active=r.getSignerCertificates();
            check(active!=null && active.size()==1 && active.get(0)!=null);
            X509Certificate leaf;
            int scheme;
            if(r.isVerifiedUsingV31Scheme() || r.isVerifiedUsingV3Scheme()){
                boolean v31=r.isVerifiedUsingV31Scheme();
                check(!v31 || sdk>=33);
                List<ApkVerifier.Result.V3SchemeSignerInfo> current=v31?r.getV31SchemeSigners():r.getV3SchemeSigners();
                check(current!=null && current.size()==1);
                ApkVerifier.Result.V3SchemeSignerInfo signer=current.get(0);
                check(!signer.containsErrors() && signer.getWarnings().isEmpty() &&
                    !signer.getRotationTargetsDevRelease() && signer.getMinSdkVersion()<=sdk &&
                    signer.getMaxSdkVersion()>=sdk && !signer.getContentDigests().isEmpty());
                leaf=signer.getCertificate();
                scheme=v31?31:3;
            }else{
                check(r.isVerifiedUsingV2Scheme() && r.getV2SchemeSigners().size()==1);
                ApkVerifier.Result.V2SchemeSignerInfo signer=r.getV2SchemeSigners().get(0);
                check(!signer.containsErrors() && signer.getWarnings().isEmpty() && !signer.getContentDigests().isEmpty());
                leaf=signer.getCertificate();
                scheme=2;
            }
            byte[] der=leaf.getEncoded();
            check(der!=null && der.length>0 && der.length<=16384 &&
                MessageDigest.isEqual(der,active.get(0).getEncoded()) &&
                MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(der),expectedSha256));
            check(input.isOpen() && input.size()==length);
            return scheme;
        }catch(Exception | LinkageError failure){
            // Do not disclose APK-supplied strings to the UI or accept partially parsed results.
            throw new IOException("Cannot independently authenticate this APK.",failure);
        }
    }
}
