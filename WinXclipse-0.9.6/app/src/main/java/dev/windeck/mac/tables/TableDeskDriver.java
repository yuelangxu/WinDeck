package dev.windeck.mac.tables;

import dev.windeck.mac.*;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;

/**
 * Optional bridge for WindowPane and similar hosts. The host supplies ONE serial worker.
 * Only view(), activeTool() and Run.cancel() are intended for the UI thread. No worker, URI,
 * stream, Activity or event queue is owned by this class.
 */
public final class TableDeskDriver implements AutoCloseable {
    public enum Phase { READY, REQUEST, CLOSED, CANCELLED, DISCARDED }
    public static final class Frame {
        public final Phase phase;
        /** Null while a picker owns the interaction or after the window has closed. */
        public final Scene scene;
        public final BinaryDocumentState document;
        public final DocumentRequest pending;
        public final DocumentState.Receipt receipt;
        /** Latest report. A button or edit that does not invoke a tool retains the old one. */
        public final GuestTool.Report tool;
        public final boolean toolChanged,documentCompleted;
        public final int exitCode;
        private Frame(Session s,Frame previous,boolean discarded){
            pending=s.pending();document=s.binaryDocument();receipt=s.lastDocument();tool=s.lastTool();
            toolChanged=tool!=null && (previous==null || previous.tool!=tool);
            documentCompleted=receipt!=null && receipt.completions!=(previous==null?0:previous.receipt.completions);
            scene=pending==null?s.scene():null;
            Runner.Result exit=s.result();
            phase=discarded?Phase.DISCARDED:pending!=null?Phase.REQUEST:scene!=null?Phase.READY:
                exit!=null?Phase.CLOSED:Phase.CANCELLED;
            exitCode=exit==null?-1:exit.exitCode;
        }
    }
    private final Session session;
    private volatile Frame current;
    private boolean discarded;
    private TableDeskDriver(Session session){this.session=session;refresh();}
    public static TableDeskDriver start(TableDeskCatalog catalog,DocumentIO.Source file)throws IOException{
        return start(catalog,file,Instant.EPOCH);
    }
    public static TableDeskDriver start(TableDeskCatalog catalog,DocumentIO.Source file,Instant clock)throws IOException{
        if(catalog==null)throw new Fault("Missing host catalog");
        return new TableDeskDriver(catalog.open(file,clock));
    }
    /** The last complete worker result. Polling never waits for guest execution. */
    public Frame view(){return current;}
    public GuestTool.Run activeTool(){return session.activeTool();}
    private void refresh(){current=new Frame(session,current,discarded);}
    private static void require(boolean condition){if(!condition)throw new Fault("Invalid or stale Table Desk action");}

    /**
     * Consume one WindowPane.Listener callback. The pinned controller has one command field.
     * Validate the combined action count before applying either event. An edit can invalidate
     * a previous result, in which case Export becomes disabled and no picker is opened.
     */
    public synchronized Frame commit(Scene source,Map<Integer,String> changes,int buttonId){
        Frame before=current;
        require(before.phase==Phase.READY && source==before.scene && changes!=null && changes.size()<=1);
        require(before.document.actionsRemaining>=changes.size()+(buttonId==0?0:1));
        if(buttonId!=0)source.click(buttonId);
        Scene.Event edit=null;
        if(!changes.isEmpty()){
            Map.Entry<Integer,String> item=changes.entrySet().iterator().next();
            require(item.getKey()!=null);edit=source.edit(item.getKey(),item.getValue());
        }
        try{
            Scene next=edit==null?source:session.send(edit);
            if(buttonId!=0 && next!=null && session.pending()==null && next.controls.get(buttonId-1).enabled)
                session.send(next.click(buttonId));
        }finally{refresh();}
        return current;
    }
    private void choice(DocumentRequest request,DocumentRequest.Kind expected){
        require(current.phase==Phase.REQUEST && request==current.pending && request.kind==expected);
    }
    public synchronized Frame open(DocumentRequest request,DocumentIO.Source source){
        choice(request,DocumentRequest.Kind.OPEN);require(source!=null);
        try{DocumentIO.open(session,request,source);}finally{refresh();}
        return current;
    }
    /** A fresh, independently authorized destination for the database or a text/binary export. */
    public synchronized Frame saveAs(DocumentRequest request,DocumentIO.Destination destination){
        choice(request,DocumentRequest.Kind.SAVE_AS);require(destination!=null);
        try{DocumentIO.saveAs(session,request,destination);}finally{refresh();}
        return current;
    }
    /** Includes cancel/deny/fail. Manual selected() replies must be followed by a WRITE receipt. */
    public synchronized Frame respond(DocumentRequest.Reply reply){
        require(current.phase==Phase.REQUEST);
        try{session.respond(reply);}finally{refresh();}
        return current;
    }
    public synchronized Session.CloseResult tryClose(){
        try{return session.tryClose();}finally{refresh();}
    }
    /** Explicitly confirmed discard only. */
    public synchronized Session.CloseResult discard(){
        try{
            Session.CloseResult outcome=session.discard();
            if(outcome==Session.CloseResult.DISCARDED)discarded=true;
            return outcome;
        }finally{refresh();}
    }
    /** A fresh recovery destination. No guest interaction, even after event exhaustion. */
    public synchronized void exportDraft(Frame expected,DocumentIO.Destination destination)throws IOException{
        require(current==expected && expected.document!=null && expected.pending==null && !discarded);
        DocumentIO.exportCopy(expected.document,destination);
    }
    /** Releases the VM, retaining the last valid snapshot for host recovery. */
    @Override public synchronized void close(){session.close();refresh();}
}
