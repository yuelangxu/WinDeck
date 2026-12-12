package dev.windeck.mac;

import java.io.*;
import static dev.windeck.mac.Fault.check;

/** Optional worker-side adapters for a single host-selected stream. Never store a path in the VM. */
public final class DocumentIO {
    private DocumentIO(){}
    public interface Source { InputStream open() throws IOException; }
    public interface Destination { OutputStream create() throws IOException; }

    public static Scene open(Session session,DocumentRequest choice,Source source){
        check(choice!=null && session.pending()==choice && choice.kind==DocumentRequest.Kind.OPEN,
            "Invalid document selection");
        DocumentRequest.Reply reply;
        try(InputStream in=source.open()){
            if(in==null)throw new IOException();
            reply=choice.opened(Runner.read(in,DocumentRequest.MAX_BYTES));
        }catch(SecurityException e){reply=choice.denied();}
        catch(IOException|Fault e){reply=choice.failed();}
        return session.respond(reply);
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
