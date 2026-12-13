package dev.windeck.mac;

/** Immutable recovery point for an opt-in binary workspace. No provider or path is retained. */
public final class BinaryDocumentState {
    /** version counts accepted OPEN and WRITE. revision counts opened/replaced/restored snapshots. */
    public final int version,revision,length,actionsRemaining,runsRemaining,stepsRemaining;
    public final boolean dirty,canUndo,canRedo;
    /** The current in-memory single file is checkpointed on each successful invocation. */
    public final boolean walMode,walSupported;
    /** Null for a launch snapshot. Otherwise the exact most recent accepted selection. */
    public final DocumentRequest binding;
    private final byte[] data;
    BinaryDocumentState(DocumentBridge d,GuestTool.Binding tools,int actions){
        GuestWorkspace w=d.workspace;
        data=w.draft();length=data.length;
        walSupported=w.walEnabled();walMode=walSupported && SQLiteWal.isWal(data);
        dirty=w.dirty();canUndo=w.canUndo();canRedo=w.canRedo();
        revision=w.revision;version=d.version;binding=d.binding;
        actionsRemaining=Session.MAX_EVENTS-actions;
        runsRemaining=GuestTool.MAX_RUNS-tools.issued;
        stepsRemaining=Math.max(0,tools.remaining);
    }
    /** A copy for host-controlled recovery, also available after a fault, close or exhausted budget. */
    public byte[] draftBytes(){return data.clone();}
}
