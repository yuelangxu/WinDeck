package dev.windeck.mac;

import java.io.*;
import static dev.windeck.mac.Fault.check;

/** Optional worker-side adapters for a single host-selected stream. Never store a path in the VM. */
public final class DocumentIO {
    private DocumentIO(){}
    public interface Source { InputStream open() throws IOException; }
    public interface Destination { OutputStream create() throws IOException; }

    /** Explicitly verified, closed WAL-mode database, with no outstanding log.
     * A raw Source has no such claim. A new open must repeat the host's selection policy. */
    public static final class Checkpoint implements Source {
        public final SQLiteWal log;
        public final GuestVolume.Result recovery;
        private Checkpoint(SQLiteWal log,GuestVolume.Result result){this.log=log;recovery=result;}
        public byte[] bytes(){return recovery.snapshot.bytes(0);}
        @Override public InputStream open(){return new ByteArrayInputStream(bytes());}
    }
    public static Checkpoint checkpoint(GuestVolume source,GuestVolume.Result result){
        check(source!=null && source.size()==1 && source.walEnabled() && result!=null &&
            result.process.exitCode==0 && result.walWrittenBytes==0 && result.outcome!=GuestVolume.Outcome.ROLLED_BACK &&
            result.snapshot.size()==1 && result.snapshot.walEnabled() && !result.snapshot.hasInputWal(),
            "Incomplete WAL checkpoint");
        return new Checkpoint(SQLiteWal.verifyCheckpoint(source.original(0),source.walInput,
            result.snapshot.original(0)),result);
    }

    public static Scene open(Session session,DocumentRequest choice,Source source){
        check(choice!=null && session.pending()==choice && choice.kind==DocumentRequest.Kind.OPEN,
            "Invalid document selection");
        DocumentRequest.Reply reply;
        if(choice.binary && source instanceof Checkpoint)return session.respond(choice.openedCheckpoint((Checkpoint)source));
        try(InputStream in=source.open()){
            if(in==null)throw new IOException();
            reply=choice.opened(choice.binary?GuestVolume.read(in,choice.maxBytes):Runner.read(in,choice.maxBytes));
        }catch(SecurityException e){reply=choice.denied();}
        catch(IOException|Fault e){reply=choice.failed();}
        return session.respond(reply);
    }

    /** Write a recovery copy to a newly selected destination. Does not mark a session as saved. */
    public static void exportCopy(BinaryDocumentState snapshot,Destination destination)throws IOException{
        check(snapshot!=null && destination!=null,"Missing document or destination");
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        try(OutputStream out=destination.create()){
            if(out==null)throw new IOException("Destination unavailable");
            out.write(snapshot.draftBytes());
            out.flush();
        }
    }

    /** Destination must refer to a newly authorized output. No overwrite or atomicity is implied. */
    public static Scene saveAs(Session session,DocumentRequest choice,Destination destination){
        check(choice!=null && session.pending()==choice && choice.kind==DocumentRequest.Kind.SAVE_AS,
            "Invalid save selection");
        Scene next=session.respond(choice.selected());
        DocumentRequest write=session.pending();
        if(write==null || write.kind!=DocumentRequest.Kind.WRITE || write.selection!=choice)return next;
        DocumentRequest.Reply reply;
        try(OutputStream out=destination.create()){
            if(out==null)throw new IOException();
            if(session.pending()!=write || Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            out.write(write.bytes());
            out.flush();
            reply=write.saved();
        }catch(SecurityException e){reply=write.denied();}
        catch(IOException e){reply=write.failed();}
        // try-with-resources has also completed close() before the guest is resumed.
        return session.respond(reply);
    }
}
