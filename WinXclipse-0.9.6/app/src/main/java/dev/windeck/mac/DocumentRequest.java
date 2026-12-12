package dev.windeck.mac;

import static dev.windeck.mac.Fault.check;

/** A single in-process request. Never give the guest a host path, URI, stream or descriptor. */
public final class DocumentRequest {
    public enum Kind { OPEN, SAVE_AS, WRITE }
    public static final int MAX_BYTES=8192;
    public final Kind kind;
    /** For WRITE only. Compare by identity with the exact SAVE_AS that selected the host target. */
    public final DocumentRequest selection;
    private final byte[] data;
    DocumentRequest(Kind kind,DocumentRequest selection,byte[] data){
        this.kind=kind;this.selection=selection;this.data=data;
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
        private Reply(DocumentRequest owner,int code,byte[] data){
            this.request=owner;this.code=code;this.data=data;
        }
    }
    public Reply opened(byte[] bytes){
        check(kind==Kind.OPEN && bytes!=null && bytes.length<=MAX_BYTES,"Invalid open response");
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
