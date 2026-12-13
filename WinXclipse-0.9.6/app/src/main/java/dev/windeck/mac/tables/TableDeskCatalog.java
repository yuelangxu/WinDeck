package dev.windeck.mac.tables;

import dev.windeck.mac.*;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Optional host policy for the exact bundled 0.10.0 sample. It has no access to Android,
 * the filesystem, or emulated memory. Keep this catalog separate from guest inputs.
 */
public final class TableDeskCatalog {
    public static final String INFO_SHA256="0ab5db88e64c13b04141daa6df9965e6d2f04a7ceab4b226227ce0cad5e34d3c";
    public static final String MAIN_SHA256="be5f0d1ee623ed157c7d37bd67b60c1df47ac5c1872390bae1a6478833bf6532";
    public static final String SQLITE_SHA256="795f7ab9f857e1d6189017f1cc3c5aa1f4866ab7691a2f7074e1371f03d806a3";
    public static final String SQLDIFF_SHA256="9906901db694e49f7034d70d27028047e37fcfaa7fdc6b3a4016a0093ba6e136";
    private static final String INFO="Contents/Info.plist",MAIN="Contents/MacOS/TableDesk";
    private static final String SQL="Contents/MacOS/sqlite3",DIFF="Contents/MacOS/sqldiff";
    private final MacApp app;
    private final GuestTool sql,diff;
    private TableDeskCatalog(MacApp app,GuestTool sql,GuestTool diff){
        this.app=app;this.sql=sql;this.diff=diff;
    }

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
        if(!expected.contentEquals(hex))throw new Fault("Table Desk member digest mismatch");
    }

    /** Worker only. Only the four approved relative names can reach the provider. */
    public static TableDeskCatalog load(MacApp.Source bundle)throws IOException{
        if(bundle==null)throw new Fault("Missing bundle");
        MacApp app=MacApp.bundle(member->{
            if(!INFO.equals(member) && !MAIN.equals(member))throw new Fault("Unexpected Table Desk member");
            byte[] bytes=read(bundle,member,INFO.equals(member)?4096:131072);
            pin(bytes,INFO.equals(member)?INFO_SHA256:MAIN_SHA256);
            return new ByteArrayInputStream(bytes);
        });
        GuestTool sql=GuestTool.approve("sqlite3",read(bundle,SQL,2135928),SQLITE_SHA256);
        GuestTool diff=GuestTool.approve("sqldiff",read(bundle,DIFF,1733672),SQLDIFF_SHA256);
        return new TableDeskCatalog(app,sql,diff);
    }
    /** Basic shape check for a closed, standalone database or a new empty workspace.
     * This is not a substitute for provenance, missing-sidecar checks or an integrity check. */
    public static boolean accepts(byte[] data){
        return data!=null && (data.length==0 || SQLiteWal.headerPageSize(data)!=0 && data[18]==1 && data[19]==1);
    }
    private static boolean acceptsSnapshot(byte[] data){return accepts(data) || SQLiteWal.isWal(data);}

    /**
     * Select both files from one consistent, stopped snapshot. Never infer a sibling path.
     * SQLite salts do not authenticate the main database. The host owns pair provenance.
     * A zero-length selected log is allowed for a completed TRUNCATE checkpoint.
     */
    public DocumentIO.Checkpoint recover(DocumentIO.Source main,DocumentIO.Source sidecar,
                                         java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        GuestVolume in=GuestVolume.captureWal(main,sidecar);
        String[] args={"-batch","-noinit","-bail","-safe","-list","-noheader",
            "-cmd","PRAGMA trusted_schema=OFF;","input-1"};
        byte[] request="PRAGMA journal_mode; PRAGMA wal_checkpoint(TRUNCATE); PRAGMA integrity_check;\n"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        GuestVolume.Result result=sql.atTime(java.time.Instant.EPOCH).runVolume(args,request,in,started);
        String reply=new String(result.process.stdout,java.nio.charset.StandardCharsets.UTF_8);
        if(!"wal\n0|0|0\nok\n".equals(reply) || result.process.exitCode!=0 ||
                result.process.stderr.length!=0 || result.walWrittenBytes!=0)
            throw new Fault("WAL recovery or integrity check failed");
        return DocumentIO.checkpoint(in,result);
    }
    /** Only when the host has confirmed all commits are already in this closed database. */
    public DocumentIO.Checkpoint checkpointed(DocumentIO.Source main,
                                              java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        return recover(main,()->new ByteArrayInputStream(new byte[0]),started);
    }
    /** Read a single authorized database and verify a new guest-generated archive. */
    public TableArchive.Result pack(DocumentIO.Source main,DocumentRequest.Export format,
                                    java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        return TableArchive.transform(sql,selected(main).bytes(0),format,true,started);
    }
    /** The host must confirm provenance before treating a WAL-mode archive member as checkpointed. */
    public TableArchive.Result unpack(DocumentIO.Source input,DocumentRequest.Export format,
                                      java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        return TableArchive.transform(sql,GuestVolume.capture(false,input).bytes(0),format,false,started);
    }
    /** A bounded content hint for pickers. It never grants permission or proves integrity. */
    public enum InputKind { EMPTY, DATABASE, WAL_DATABASE, ZIP, ZLIB, UNKNOWN }
    public static InputKind identify(byte[] data){
        if(data==null || data.length>GuestVolume.MAX_BYTES)return InputKind.UNKNOWN;
        if(accepts(data))return data.length==0?InputKind.EMPTY:InputKind.DATABASE;
        if(SQLiteWal.isWal(data))return InputKind.WAL_DATABASE;
        if(data.length>=4 && data[0]==80 && data[1]==75 && data[2]==3 && data[3]==4)return InputKind.ZIP;
        if(data.length>=8 && (data[0]&15)==8 && (data[0]&255)<128 && (data[1]&32)==0 &&
            (((data[0]&255)<<8)+(data[1]&255))%31==0)return InputKind.ZLIB;
        return InputKind.UNKNOWN;
    }
    public enum Inspection { INFO, SCHEMA, INTEGRITY }
    public enum Difference { SUMMARY, SQL, SCHEMA }

    private static GuestVolume selected(DocumentIO.Source... inputs)throws IOException{
        GuestVolume v=GuestVolume.capture(false,inputs);
        boolean wal=false;
        for(int i=0;i<v.size();i++){
            if(inputs[i] instanceof DocumentIO.Checkpoint)wal=true;
            else if(v.length(i)==0 || !accepts(v.bytes(i)))
                throw new Fault("Select a closed database or provide its WAL snapshot");
        }
        return wal?v.withWal(new byte[0]):v;
    }
    private static GuestVolume.Result readOnly(GuestTool tool,String[] args,byte[] stdin,GuestVolume volume,
                                                java.util.function.Consumer<GuestTool.Run> started){
        GuestVolume.Result r=tool.atTime(java.time.Instant.EPOCH).runVolume(args,stdin,volume,started);
        if(r.writtenBytes!=r.indexWrittenBytes || r.walWrittenBytes!=0 || r.snapshot!=volume || r.journals!=0)
            throw new Fault("Read-only operation attempted a change");
        return r;
    }
    /** Worker only. Fixed operations with a single read-only file. Check both exitCode and outcome.
     * For INTEGRITY inspect the diagnostic text as well. Success of the command alone is insufficient. */
    public GuestVolume.Result inspect(DocumentIO.Source source,Inspection mode,
                                      java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        if(mode==null)throw new Fault("Missing inspection mode");
        String query=mode==Inspection.INFO?".dbinfo":mode==Inspection.SCHEMA?".schema":"PRAGMA integrity_check;";
        String[] args={"-batch","-noinit","-bail","-safe","-readonly","-cmd",
            "PRAGMA trusted_schema=OFF; PRAGMA query_only=ON;","-list","-noheader","input-1"};
        return readOnly(sql,args,(query+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),selected(source),started);
    }
    /** Fixed comparison of TWO independent, authorized snapshots. Never execute the resulting SQL. */
    public GuestVolume.Result compare(DocumentIO.Source before,DocumentIO.Source after,Difference mode,
                                      java.util.function.Consumer<GuestTool.Run> started)throws IOException{
        if(mode==null || before==null || after==null)throw new Fault("Missing comparison input");
        String[] args=mode==Difference.SQL?new String[]{"input-1","input-2"}:
            new String[]{mode==Difference.SUMMARY?"--summary":"--schema","input-1","input-2"};
        return readOnly(diff,args,new byte[0],selected(before,after),started);
    }

    /** Worker only. Null opens a new database. The no-clock-permission default is a virtual epoch. */
    public Session open(DocumentIO.Source source)throws IOException{
        return open(source,java.time.Instant.EPOCH);
    }
    /** A host-selected instant is frozen for the entire window, including both helpers. */
    public Session open(DocumentIO.Source source,java.time.Instant instant)throws IOException{
        if(instant==null)throw new Fault("Expected a virtual time");
        GuestVolume initial=source==null?GuestVolume.empty():GuestVolume.capture(true,source);
        if(!(source instanceof DocumentIO.Checkpoint) && !accepts(initial.bytes(0)))
            throw new Fault("Select a closed database or provide its WAL snapshot");
        return Runner.openWorkspace(app.image,new String[]{app.name},sql.atTime(instant),diff.atTime(instant),
            initial.withWal(new byte[0]),TableDeskCatalog::acceptsSnapshot,
            TableArchive.recipe(DocumentRequest.Export.ZIP),TableArchive.recipe(DocumentRequest.Export.ZLIB));
    }
}
