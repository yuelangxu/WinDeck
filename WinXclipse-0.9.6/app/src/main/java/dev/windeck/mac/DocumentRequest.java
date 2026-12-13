package dev.windeck.mac;

import static dev.windeck.mac.Fault.check;

/** A single in-process request. Never give the guest a host path, URI, stream or descriptor. */
public final class DocumentRequest {
    public enum Kind { OPEN, SAVE_AS, WRITE }
    /** A format hint from the guest, never a filename. No guarantee of syntax or safety. */
    public enum Export {
        TEXT("txt"), CSV("csv"), JSON("json"), SQL("sql"), ZIP("zip"), ZLIB("zlib");
        public boolean archive(){return this==ZIP || this==ZLIB;}
        public final String extension;
        Export(String extension){this.extension=extension;}
        static Export forExtension(String name){
            for(Export f:values())if(f.extension.equals(name))return f;
            throw new Fault("Unapproved export type");
        }
    }
    /** Non-null for a text export or an approved, checked binary archive. */
    public final Export export;
    public static final int MAX_BYTES=8192;
    public final Kind kind;
    /** Per-grant bound. Text and legacy windows keep the original 8 KiB ceiling. */
    public final int maxBytes;
    public final boolean binary;
    /** For WRITE only. Compare by identity with the exact SAVE_AS that selected the host target. */
    public final DocumentRequest selection;
    private final byte[] data;
    DocumentRequest(Kind kind,DocumentRequest selection,byte[] data){
        this(kind,selection,data,false);
    }
    DocumentRequest(Kind kind,DocumentRequest selection,byte[] data,boolean binary){
        this(kind,selection,data,binary,null);
    }
    DocumentRequest(Kind kind,DocumentRequest selection,byte[] data,boolean binary,Export export){
        check(export==null || binary==export.archive() && kind!=Kind.OPEN,"Invalid result export");
        this.kind=kind;this.selection=selection;this.data=data;this.binary=binary;this.export=export;
        maxBytes=binary?GuestVolume.MAX_BYTES:MAX_BYTES;
    }
    /** Defensive copy of the proposed payload. No I/O has been performed. */
    public byte[] bytes(){
        check(kind==Kind.WRITE,"Only WRITE has a payload");
        return data.clone();
    }
    public static final class Reply {
        final DocumentRequest request;
        final int code;
        final byte[] data;
        final boolean checkpointed;
        private Reply(DocumentRequest owner,int code,byte[] data){this(owner,code,data,false);}
        private Reply(DocumentRequest owner,int code,byte[] data,boolean confirmed){
            this.request=owner;this.code=code;this.data=data;checkpointed=confirmed;
        }
    }
    public Reply openedCheckpoint(DocumentIO.Checkpoint selected){
        check(kind==Kind.OPEN && binary && selected!=null,"Invalid checkpoint grant");
        return new Reply(this,1,selected.bytes(),true);
    }
    public Reply opened(byte[] bytes){
        check(kind==Kind.OPEN && bytes!=null && bytes.length<=maxBytes,"Invalid open response");
        return new Reply(this,1,bytes.clone());
    }
    /** The host owns the target. This reply cannot be used to acknowledge a write. */
    public Reply selected(){check(kind==Kind.SAVE_AS,"Not a save selection");return new Reply(this,1,null);}
    /** Return only after bytes have been written and the destination closed successfully. */
    public Reply saved(){check(kind==Kind.WRITE,"No write to acknowledge");return new Reply(this,1,null);}
    public Reply cancelled(){return new Reply(this,0,null);}
    public Reply denied(){return new Reply(this,-1001,null);}
    public Reply failed(){return new Reply(this,-1002,null);}
}
