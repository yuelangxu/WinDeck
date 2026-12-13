package dev.windeck.mac;

import static dev.windeck.mac.Fault.check;

/** One application. Serialize operations on a worker. No document picker runs under a VM lock. */
public final class Session implements AutoCloseable {
    public static final int MAX_EVENTS=128, MAX_CONTROLS=32, MAX_EDIT=128;
    /** Opt-in workspace only. Even all-BMP text fits in the existing UTF-8 input pipe. */
    public static final int MAX_WORKSPACE_EDIT=2048;
    public final String arch;
    private Runner.Machine vm;
    private Scene scene;
    private Runner.Result result;
    private Cpu action;
    /** Plain editor replacements never execute a target action. They have their own bounded budget. */
    public static final int MAX_EDITOR_EDITS=4096;
    public enum CloseResult { CLOSED, BUSY, UNSAVED, CANCELLED, DISCARDED }
    private int events,edits,actions;
    private DocumentState document;
    private BinaryDocumentState binary;
    private GuestTool.Report latest;
    private volatile GuestTool.Binding tools;
    /** Nonblocking. Safe to poll from the UI thread while the worker owns this session. */
    public GuestTool.Run activeTool(){
        GuestTool.Binding binding=tools;
        return binding==null?null:binding.active;
    }
    private DocumentState.Receipt receipt;
    public synchronized DocumentState.Receipt lastDocument(){return receipt;}
    public synchronized GuestTool.Report lastTool(){return latest;}
    Session(Runner.Machine machine){this(machine,false);}
    Session(Runner.Machine machine,boolean documents){
        arch=machine.m.arch;
        vm=machine;tools=vm.d.cocoa.tools;
        vm.d.cocoa.documents.enabled=documents;
        vm.execute(vm.main,true);
        refresh();
    }
    private void checkpoint(Cocoa ui){
        if(ui.documents.workspace!=null)binary=new BinaryDocumentState(ui.documents,ui.tools,actions);
    }
    private void refresh(){
        Cocoa ui=vm.d.cocoa;
        latest=ui.tools.last;checkpoint(ui);
        receipt=new DocumentState.Receipt(ui.documents);
        if(ui.documents.pending!=null)return;
        if(vm.d.exited || !ui.running){
            ui.documents.revoke();
            receipt=new DocumentState.Receipt(ui.documents);
            result=vm.result(events);
            scene=null;
            vm=null;tools=null;
        }else{
            Scene next=ui.snapshot(events,vm.steps,vm.d.calls);
            Scene.Control editor=null;
            for(Scene.Control control:next.controls)if(control.kind==Scene.Kind.EDITOR){
                check(editor==null,"Only one document editor is supported");
                editor=control;
            }
            if(editor!=null)ui.documents.observeEditor(editor.text);
            else for(Scene.Control view:next.controls)if(view.kind==Scene.Kind.PREVIEW)
                ui.documents.observePreview(view.text);
            ui.documents.revoke();
            receipt=new DocumentState.Receipt(ui.documents);
            if(editor!=null)document=new DocumentState(editor,ui.documents,edits,actions);
            scene=next;
        }
    }
    /** Last complete snapshot. While pending, do not send further events. */
    public synchronized Scene scene(){return scene;}
    /** Last valid editor snapshot, including after a failed run. Never includes unsubmitted IME text. */
    public synchronized DocumentState document(){return document;}
    public synchronized BinaryDocumentState binaryDocument(){return binary;}
    private boolean unsaved(){return document!=null && document.dirty || binary!=null && binary.dirty;}
    /** A close attempt never discards a changed document or a pending request. */
    public synchronized CloseResult tryClose(){
        if(vm==null)return result!=null?CloseResult.CLOSED:CloseResult.CANCELLED;
        if(pending()!=null)return CloseResult.BUSY;
        if(unsaved())return CloseResult.UNSAVED;
        send(scene.requestClose());
        return result!=null?CloseResult.CLOSED:CloseResult.BUSY;
    }
    /** Explicit user-confirmed discard. No guest or file operation is run. */
    public synchronized CloseResult discard(){
        if(vm==null)return result!=null?CloseResult.CLOSED:CloseResult.CANCELLED;
        close();
        document=null;binary=null;
        return CloseResult.DISCARDED;
    }
    public synchronized Runner.Result result(){return result;}
    /** Poll after openDocuments, send and each respond, before inspecting scene or result. */
    public synchronized DocumentRequest pending(){
        return vm==null?null:vm.d.cocoa.documents.pending;
    }
    private Scene advance(){
        if(action!=null){
            vm.execute(action,false);
            if(pending()!=null)return scene;
            action=null;
        }
        if(!vm.d.cocoa.running && !vm.d.exited)vm.execute(vm.main,true);
        refresh();
        return scene;
    }
    public synchronized Scene respond(DocumentRequest.Reply reply){
        check(vm!=null,"Session is closed");
        check(reply!=null && reply.request==pending(),"Stale or foreign document reply");
        try{
            Cpu cpu=action!=null?action:vm.main;
            cpu.returned(vm.d.cocoa.documents.resume(reply));
            return advance();
        }catch(RuntimeException failure){
            close();
            throw failure;
        }
    }
    public synchronized Scene send(Scene.Event event){
        check(vm!=null,"Session is closed");
        check(pending()==null,"Document reply required");
        check(event!=null && event.source==scene,"Stale or foreign scene event");
        if(event.id==0 && unsaved())return scene;
        boolean edit=event.id!=0 && scene.controls.get(event.id-1).kind==Scene.Kind.EDITOR;
        // Preflight before mutating the last good frame. Save and close remain available.
        if(edit)check(edits<MAX_EDITOR_EDITS,"Editor edit limit exceeded");
        if((document!=null || binary!=null) && !edit && event.id!=0)check(actions<MAX_EVENTS,"Event limit exceeded");
        try{
            Cocoa ui=vm.d.cocoa;
            if(event.id==0)ui.running=false;
            else{
                if(edit)edits++;
                else {check(actions<MAX_EVENTS,"Event limit exceeded");actions++;}
                events++;
                action=ui.action(vm.main,event);
            }
            return advance();
        }catch(RuntimeException failure){
            close();
            throw failure;
        }
    }
    /** Cancels a pending interaction. The caller must release its picker and destination too. */
    @Override public synchronized void close(){
        if(vm!=null)checkpoint(vm.d.cocoa);
        scene=null;action=null;vm=null;tools=null;
    }
}
