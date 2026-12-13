package dev.windeck.mac.query;

import dev.windeck.mac.*;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Optional host policy for the exact bundled 0.8.0 sample. It has no access to Android,
 * the filesystem, or emulated memory. Keep this catalog separate from guest inputs.
 */
public final class QueryDeskCatalog {
    public static final String INFO_SHA256="129c4526935d8ffa53a5f3a80b456f9510a8a188d09bd43ef5aae53e1dd1339f";
    public static final String MAIN_SHA256="0e5112095880884aa36879c772b51d28cfe100dd7c6e160a9c370047935bb0ba";
    public static final String JQ_SHA256="2d75340ba57a4b4b4c8708a21c2dc8e958a48aaa8bba13b27f77f6e4c0eca07e";
    private static final String INFO="Contents/Info.plist",MAIN="Contents/MacOS/QueryDesk",JQ="Contents/MacOS/jq";
    private final MacApp app;
    private final GuestTool helper;
    private QueryDeskCatalog(MacApp app,GuestTool helper){this.app=app;this.helper=helper;}

    private static byte[] read(MacApp.Source bundle,String member,int max)throws IOException{
        try(InputStream in=bundle.open(member)){
            if(in==null)throw new IOException("Missing approved member");
            return Runner.read(in,max);
        }
    }
    private static void pin(byte[] data,String expected){
        byte[] actual;
        try{actual=MessageDigest.getInstance("SHA-256").digest(data);}
        catch(NoSuchAlgorithmException unavailable){throw new Fault("SHA-256 unavailable");}
        StringBuilder hex=new StringBuilder(64);
        for(byte b:actual)hex.append(Integer.toHexString(256+(b&255)),1,3);
        if(!expected.contentEquals(hex))throw new Fault("Query Desk member digest mismatch");
    }

    /** Worker only. Only the three approved relative names can reach the provider. */
    public static QueryDeskCatalog load(MacApp.Source bundle)throws IOException{
        if(bundle==null)throw new Fault("Missing bundle");
        MacApp app=MacApp.bundle(member->{
            if(!INFO.equals(member) && !MAIN.equals(member))throw new Fault("Unexpected Query Desk member");
            byte[] bytes=read(bundle,member,INFO.equals(member)?4096:131072);
            pin(bytes,INFO.equals(member)?INFO_SHA256:MAIN_SHA256);
            return new ByteArrayInputStream(bytes);
        });
        GuestTool tool=GuestTool.approve("jq",read(bundle,JQ,1048576),JQ_SHA256);
        return new QueryDeskCatalog(app,tool);
    }
    /** Optional one-shot launch document. Additional opens and saves use Session.pending(). */
    public Session open(DocumentIO.Source input)throws IOException{return open(input,null);}
    /** A supplied timestamp is fixed for this window. The default grants no clock. */
    public Session open(DocumentIO.Source input,java.time.Instant timestamp)throws IOException{
        GuestFiles files=input==null?null:GuestFiles.capture(input);
        String[] args=files==null?new String[]{app.name}:files.appendTo(app.name);
        return Runner.openWithTool(app.image,Runner.Arch.ARM64,args,null,files,helper.atTime(timestamp));
    }
}
