package dev.windeck.mac;

import java.util.Arrays;

/**
 * Strict admission and independent checkpoint verification for an explicit SQLite pair.
 * Handles SQLite WAL format 3007000. This does not modify a page, replay SQL or trust a
 * supplied wal-index. The pinned guest performs recovery. No WAL salt authenticates a DB.
 */
public final class SQLiteWal {
    public static final int MAX_WAL_BYTES=GuestVolume.MAX_TOTAL;
    private static final int MAGIC=0x377f0682;
    public final int pageSize,logBytes,frames,commits,lastCommitFrame,committedPages;
    /** Full uncommitted frames from this generation and overwritten-generation residue. */
    public final int uncommittedFrames,olderFrames;
    public final boolean bigEndianChecksums;
    private SQLiteWal(int size,int bytes,int count,int markers,int last,int pages,int stale,boolean be){
        pageSize=size;logBytes=bytes;frames=count;commits=markers;lastCommitFrame=last;committedPages=pages;
        olderFrames=stale;uncommittedFrames=count-last-stale;bigEndianChecksums=be;
    }
    private static void valid(boolean value,String reason){Fault.require(value,Fault.Reason.FORMAT,reason);}
    private static void interrupt(){
        Fault.require(!Thread.currentThread().isInterrupted(),Fault.Reason.INTERRUPTED,"WAL check interrupted");
    }
    private static int word(byte[] b,int p){
        return (b[p]<<24)|((b[p+1]&255)<<16)|((b[p+2]&255)<<8)|(b[p+3]&255);
    }
    /** Shape only. The caller is responsible for snapshot consistency and missing files. */
    public static int headerPageSize(byte[] db){
        if(db==null || db.length<512 || db.length>GuestVolume.MAX_BYTES)return 0;
        String magic="SQLite format 3\0";
        for(int i=0;i<magic.length();i++)if(db[i]!=magic.charAt(i))return 0;
        int size=(db[16]&255)*256+(db[17]&255);
        if(size==1)size=65536;
        return size>=512 && (size&(size-1))==0 && db.length%size==0?size:0;
    }
    public static boolean isWal(byte[] db){return headerPageSize(db)!=0 && db[18]==2 && db[19]==2;}
    private static final class Checksum {
        private final boolean big;
        private int x,y;
        Checksum(boolean be){big=be;}
        void add(byte[] b,int start,int length){
            for(int p=start;p<start+length;p+=8){
                int a=word(b,p),c=word(b,p+4);
                x+=(big?a:Integer.reverseBytes(a))+y;
                y+=(big?c:Integer.reverseBytes(c))+x;
            }
        }
        boolean equalsAt(byte[] b,int p){return x==word(b,p) && y==word(b,p+4);}
    }
    /** An empty WAL is an explicit assertion by the host that the DB was checkpointed. */
    public static SQLiteWal inspect(byte[] db,byte[] log){
        interrupt();
        valid(isWal(db),"Expected a WAL-mode SQLite database");
        valid(log!=null && log.length<=MAX_WAL_BYTES,"Missing or oversized WAL");
        int page=headerPageSize(db),pages=db.length/page;
        if(log.length==0)return new SQLiteWal(page,0,0,0,0,pages,0,false);
        valid(log.length>=32 && (log.length-32)%(24+page)==0,"Incomplete WAL header or frame");
        int magic=word(log,0),stride=page+24;
        valid((magic&~1)==MAGIC && word(log,4)==3007000 && word(log,8)==page,"Unsupported WAL header or page size");
        boolean big=(magic&1)!=0;
        Checksum check=new Checksum(big);check.add(log,0,24);
        valid(check.equalsAt(log,24),"WAL header checksum mismatch");
        int salt1=word(log,16),salt2=word(log,20),count=(log.length-32)/stride;
        int markers=0,last=0,stale=0,maxPages=GuestVolume.MAX_BYTES/page;
        int old1=0,old2=0;
        for(int n=1,p=32;n<=count;n++,p+=stride){
            interrupt();
            int a=word(log,p+8),b=word(log,p+12);
            // RESTART reuses a file without truncating it. Allow only a recognizable
            // contiguous older salt pair after a valid commit, never an in-band mismatch.
            if(a!=salt1 || b!=salt2){
                if(stale==0){
                    valid(last>0 && a==salt1-1 && b!=salt2,"Unexpected WAL generation");
                    old1=a;old2=b;
                }
                valid(a==old1 && b==old2,"Mixed WAL generations");
                stale++;continue;
            }
            valid(stale==0,"Frame follows the end of the current WAL generation");
            int number=word(log,p),size=word(log,p+4);
            valid(number>0 && number<=maxPages && size>=0 && size<=maxPages,"WAL exceeds database page budget");
            check.add(log,p,8);check.add(log,p+24,page);
            valid(check.equalsAt(log,p+16),"WAL frame checksum mismatch");
            if(size!=0){markers++;last=n;pages=size;}
        }
        return new SQLiteWal(page,log.length,count,markers,last,pages,stale,big);
    }
    /** Compare every page with the last committed frame or the untouched base page. */
    public static SQLiteWal verifyCheckpoint(byte[] db,byte[] log,byte[] actual){
        SQLiteWal info=inspect(db,log);
        int size=info.pageSize,limit=info.committedPages;
        valid(isWal(actual) && actual.length==size*limit,"Unexpected checkpoint size or mode");
        int[] offsets=new int[limit];
        Arrays.fill(offsets,-1);
        for(int i=0,p=32;i<info.lastCommitFrame;i++,p+=24+size){
            int page=word(log,p);
            if(page<=limit)offsets[page-1]=p+24;
        }
        for(int i=0;i<limit;i++){
            interrupt();
            int start=offsets[i]<0?i*size:offsets[i];
            byte[] source=offsets[i]<0?db:log;
            valid(start<=source.length-size,"WAL is missing a required page");
            for(int n=0;n<size;n++)if(source[start+n]!=actual[i*size+n])
                throw new Fault(Fault.Reason.FORMAT,"Checkpoint differs from the committed snapshot");
        }
        return info;
    }
}
