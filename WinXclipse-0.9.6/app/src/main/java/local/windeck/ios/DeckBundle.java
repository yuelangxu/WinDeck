// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import static local.windeck.ios.MachImage.*;

/**
 * In-memory, fixed-catalog application input. No extraction, class loading or native guest execution.
 * Use on a worker thread. Caller owns input streams and any private staging directory.
 */
public final class DeckBundle {
    public static final int MAX_IPA_BYTES=256*1024, MAX_EXECUTABLE_BYTES=128*1024, MAX_PLIST_BYTES=4096;
    public final String name, bundleId, executableSha256;
    private final byte[] executable;
    // Code review pins. Builds test these exact source-derived pairs; never learn a pin from user input.
    private static final String PANEL_INFO="37ed00fba42e3a89cd092c417e7f177eceb7264b4776fbc755b0139bdbf84cf4";
    private static final String PANEL_CODE="42014afb5da5782f786b61b421da2a4a481ef7ad691a47efd2d91f52b89b01bb";
    private static final String CHROMA_INFO="f63ab816a674264136278d8c0e11a94abf14fc148545d8ab2f80e4bb63c4a16c";
    private static final String CHROMA_CODE="ab0ef75f7d33406b30e91dc0bbd46ab197ca6b6670a316e93d3230fbe27a93bf";

    private static final String PACE_INFO="d1956fe5cf14344eb4e2388a850db4cde400da4a5e8ee5b396721761bb4485ca";
    private static final String PACE_CODE="1fa31101aac55fbf65ce0783e77827dc756e4e7005f8e33a63873092d7f7f7f8";
    private static final String DUET_INFO="6b888a4648a57d2138ea2767c6f7d34d011601d203f45aa891ac8d5c5df95476";
    private static final String DUET_CODE="d5213724e58d24ee1b553a4b65dd87426fe00a80f53ad4b338a14e8d77134aaf";
    private enum Approved {
        PANEL("Panel",PANEL_INFO,PANEL_CODE), CHROMA("Chroma",CHROMA_INFO,CHROMA_CODE),
        PACE("Pace",PACE_INFO,PACE_CODE), DUET("Duet",DUET_INFO,DUET_CODE);
        final String name,info,code;
        Approved(String name,String info,String code){this.name=name;this.info=info;this.code=code;}
        static Approved find(String s){for(Approved a:values())if(a.name.equals(s))return a;return null;}
    }
    static boolean known(String s) {return Approved.find(s)!=null;}
    static String digest(byte[] input) {
        try {
            byte[] raw=MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder out=new StringBuilder(64);
            for(byte b:raw) out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
            return out.toString();
        } catch(NoSuchAlgorithmException e) {throw new IllegalStateException("SHA256",e);}
    }
    // Only called after authenticating our exact canonical XML. Never resolve an XML entity or DTD.
    private static String field(String xml,String key) {
        String marker="<key>"+key+"</key>\n\t<string>";
        int start=xml.indexOf(marker),end=xml.indexOf("</string>",start+marker.length());
        require(start>=0 && end>start+marker.length(),"PLIST_STRING");
        return xml.substring(start+marker.length(),end);
    }
    DeckBundle(String expected,byte[] info,byte[] program) {
        Approved app=Approved.find(expected);
        require(app!=null,"APP_NAME");
        require(app.info.equals(digest(info)),"UNAPPROVED_PLIST");
        String xml=new String(info,StandardCharsets.US_ASCII);
        name=field(xml,"CFBundleExecutable");
        bundleId=field(xml,"CFBundleIdentifier");
        require(name.equals(expected) && name.equals(field(xml,"CFBundleName"))
            && field(xml,"CFBundlePackageType").equals("APPL")
            && bundleId.equals("local.windeck.lab."+expected.toLowerCase(java.util.Locale.ROOT)),"PLIST_ID");
        executableSha256=digest(program);
        require(executableSha256.equals(app.code),"UNAPPROVED_EXECUTABLE");
        executable=program;
    }
    public DeckSession newSession() { return new DeckSession(executable); }
    public static DeckBundle openIpa(byte[] ipa) {
        require(ipa!=null && ipa.length>=22 && ipa.length<=MAX_IPA_BYTES,"IPA_SIZE");
        return IpaReader.parse(ipa.clone());
    }
    public static DeckBundle readIpa(InputStream in) throws IOException {
        require(in!=null,"IPA_STREAM");
        return openIpa(bounded(in,MAX_IPA_BYTES));
    }
    private static byte[] bounded(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];
        while(true) {
            int n=in.read(buf,0,Math.min(buf.length,limit+1-out.size()));
            if(n==-1) return out.toByteArray();
            if(n<1 || n>buf.length) throw new IOException("SHORT_READ");
            require(n<=limit-out.size(),"READ_LIMIT");
            out.write(buf,0,n);
        }
    }
    private static BasicFileAttributes stat(Path p) throws IOException {
        return Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
    }
    private static byte[] file(Path p,int limit) throws IOException {
        BasicFileAttributes attr=stat(p);
        require(attr.isRegularFile() && !attr.isSymbolicLink(),"APP_FILE");
        require(attr.size()>0 && attr.size()<=limit,"FILE_SIZE");
        try(InputStream in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=bounded(in,limit);
            require(bytes.length==attr.size(),"FILE_CHANGED");
            return bytes;
        }
    }
    /** Only pass a stable, app-private staging directory. Never pass a path from a WebView. */
    public static DeckBundle openApp(Path app) throws IOException {
        require(app!=null,"APP_PATH");
        Path dir=app.toAbsolutePath();
        require(dir.equals(dir.normalize()) && dir.getFileName()!=null && dir.getNameCount()<=64,"APP_PATH");
        String folder=dir.getFileName().toString();
        require(folder.endsWith(".app") && folder.length()>4,"APP_NAME");
        String expected=folder.substring(0,folder.length()-4);
        require(known(expected),"APP_NAME");
        for(Path p=dir;p!=null && p.getParent()!=null;p=p.getParent()) {
            BasicFileAttributes attr=stat(p);
            require(attr.isDirectory() && !attr.isSymbolicLink(),"APP_DIRECTORY");
        }
        boolean info=false,code=false;
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(dir)) {
            for(Path p:entries) {
                String n=p.getFileName().toString();
                if(n.equals("Info.plist") && !info) info=true;
                else if(n.equals(expected) && !code) code=true;
                else throw fault("APP_CONTENTS");
            }
        } catch(java.nio.file.DirectoryIteratorException ex) {throw ex.getCause();}
        require(info && code,"APP_CONTENTS");
        return new DeckBundle(expected,file(dir.resolve("Info.plist"),MAX_PLIST_BYTES),
            file(dir.resolve(expected),MAX_EXECUTABLE_BYTES));
    }
}
