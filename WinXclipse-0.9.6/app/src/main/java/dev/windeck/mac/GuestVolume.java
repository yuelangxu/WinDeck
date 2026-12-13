package dev.windeck.mac;

import java.io.*;
import java.util.Arrays;
import static dev.windeck.mac.Fault.check;

/**
 * A selection of finite, seekable inputs. Immutable across runs. Granting edits affects a
 * private copy of the first file only. The provider, its paths and its handles are not kept.
 */
public final class GuestVolume {
    public static final int MAX_FILES=4,MAX_BYTES=512*1024,MAX_TOTAL=1024*1024,MAX_IO=8*1024*1024;
    public static final int MAX_OPENS=64,MAX_ACTIVE=16;
    public final boolean editable;
    private final byte[][] files;
    /** null preserves the legacy policy. Non-null enables only the in-memory SQLite sidecars. */
    final byte[] walInput;

    private GuestVolume(boolean edit,byte[][] input){this(edit,input,null);}
    private GuestVolume(boolean edit,byte[][] input,byte[] log){editable=edit;files=input;walInput=log;}
    /** Opt into private -wal and -shm files. An empty selection means no outstanding WAL.
     * A nonempty WAL must be checkpointed as its own operation before any edits.
     * Use TableDeskCatalog for SQLite provenance and verified checkpoint handling. */
    public GuestVolume withWal(byte[] log){
        check(walInput==null && log!=null && log.length<=SQLiteWal.MAX_WAL_BYTES,"Invalid WAL selection");
        byte[] copy=log.clone();
        if(copy.length!=0){
            check(editable && size()==1,"WAL recovery requires one private writable snapshot");
            SQLiteWal.inspect(original(0),copy);
        }
        return new GuestVolume(editable,files,copy);
    }
    boolean hasInputWal(){return walInput!=null && walInput.length!=0;}
    public boolean walEnabled(){return walInput!=null;}
    private static GuestVolume of(boolean edit,byte[][] input){
        check(input!=null && input.length>=1 && input.length<=MAX_FILES,"Invalid volume selection");
        byte[][] data=new byte[input.length][];
        int total=0;
        for(int i=0;i<data.length;i++){
            byte[] f=input[i];
            check(f!=null && f.length<=MAX_BYTES && f.length<=MAX_TOTAL-total,"Volume selection too large");
            total+=f.length;data[i]=f.clone();
        }
        return new GuestVolume(edit,data);
    }
    public static GuestVolume readOnly(byte[]... input){return of(false,input);}
    public static GuestVolume editable(byte[]... input){return of(true,input);}
    static GuestVolume pair(GuestVolume baseline,GuestVolume current){
        // Inputs are immutable single files. No writable handle can alias them.
        return new GuestVolume(false,new byte[][]{baseline.original(0),current.original(0)},
            current.walEnabled()?new byte[0]:null);
    }
    public static GuestVolume empty(){return new GuestVolume(true,new byte[][]{new byte[0]});}
    public static GuestVolume capture(boolean edit,DocumentIO.Source... sources)throws IOException{
        check(sources!=null && sources.length>=1 && sources.length<=MAX_FILES,"Invalid volume selection");
        byte[][] data=new byte[sources.length][];
        int total=0;
        for(int i=0;i<data.length;i++){
            check(sources[i]!=null,"Missing input");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            try(InputStream in=sources[i].open()){
                if(in==null)throw new IOException("Input unavailable");
                data[i]=read(in,Math.min(MAX_BYTES,MAX_TOTAL-total));total+=data[i].length;
            }
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        return new GuestVolume(edit,data);
    }
    /** Both providers must be chosen by the host. No adjacent files are discovered. */
    public static GuestVolume captureWal(DocumentIO.Source database,DocumentIO.Source sidecar)throws IOException{
        check(database!=null && sidecar!=null,"Two WAL sources required");
        GuestVolume main=capture(true,database);
        check(SQLiteWal.isWal(main.original(0)),"Expected a WAL-mode SQLite database");
        try(InputStream in=sidecar.open()){
            if(in==null)throw new IOException("WAL unavailable");
            return main.withWal(read(in,SQLiteWal.MAX_WAL_BYTES));
        }
    }
    static byte[] read(InputStream in,int limit)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] block=new byte[8192];
        while(true){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            int want=Math.min(block.length,limit-out.size()+1);
            int n=in.read(block,0,want);
            if(n==-1)break;
            check(n>0 && n<=want && n<=limit-out.size(),"Volume input too large or stalled");
            out.write(block,0,n);
        }
        return out.toByteArray();
    }
    public int size(){return files.length;}
    public int length(int index){return original(index).length;}
    public String name(int index){original(index);return "input-"+(index+1);}
    public byte[] bytes(int index){return original(index).clone();}
    byte[] original(int index){
        check(index>=0 && index<files.length,"Invalid volume index");
        return files[index];
    }
    GuestVolume replaced(byte[] bytes){
        check(editable && bytes!=null && bytes.length<=MAX_BYTES,"Invalid volume change");
        int total=bytes.length;
        for(int i=1;i<files.length;i++)total+=files[i].length;
        Fault.require(total<=MAX_TOTAL,Fault.Reason.VOLUME,"Combined volume size exceeded");
        if(Arrays.equals(bytes,files[0]) && (walInput==null || walInput.length==0))return this;
        byte[][] next=files.clone();next[0]=bytes;
        return new GuestVolume(true,next,walEnabled()?new byte[0]:null);
    }
    public enum Outcome { UNCHANGED, CHANGED, ROLLED_BACK }
    /** snapshot remains the input on all refused publications. A thrown Fault never exposes partial bytes. */
    public static final class Result {
        public final Runner.Result process;
        public final GuestVolume snapshot;
        public final Outcome outcome;
        public final int opens,readBytes,writtenBytes,journals,syncs;
        /** Index traffic includes only explicit I/O, not mapped memory accesses. */
        public final int walReadBytes,walWrittenBytes,indexWrittenBytes,indexMaps,indexUnmaps;
        Result(Runner.Result run,VolumeMount disk){
            process=run;opens=disk.issued;readBytes=disk.read;writtenBytes=disk.written;
            journals=disk.journals;syncs=disk.syncs;
            walReadBytes=disk.walReads;walWrittenBytes=disk.walWrites;indexWrittenBytes=disk.indexWrites;
            indexMaps=disk.maps;indexUnmaps=disk.unmaps;
            boolean publish=run.exitCode==0 && disk.canFinish();
            GuestVolume candidate=publish?disk.snapshot():disk.source;
            // Reading a byte and unlinking the log cannot serve as proof of recovery.
            // The first publication with a nonempty WAL must exactly match its last commit.
            if(publish && disk.source.hasInputWal()){
                try{SQLiteWal.verifyCheckpoint(disk.source.original(0),disk.source.walInput,candidate.original(0));}
                catch(Fault mismatch){
                    if(mismatch.reason!=Fault.Reason.FORMAT)throw mismatch;
                    publish=false;
                }
            }
            snapshot=publish?candidate:disk.source;
            outcome=!publish?Outcome.ROLLED_BACK:snapshot==disk.source?Outcome.UNCHANGED:Outcome.CHANGED;
        }
    }
}
