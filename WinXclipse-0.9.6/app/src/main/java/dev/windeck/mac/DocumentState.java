package dev.windeck.mac;

import java.nio.charset.StandardCharsets;
import static dev.windeck.mac.Fault.check;

/** Immutable single-editor checkpoint. Contains document text, never a host path or stream. */
public final class DocumentState {
    public enum Outcome { NONE, OPENED, SAVED, CANCELLED, DENIED, FAILED, INVALID_TEXT, INVALID_DATA, EXPORTED }
    /** Operation progress also available to windows that have only read-only previews. */
    public static final class Receipt {
        public final DocumentRequest.Kind operation;
        public final Outcome outcome;
        public final int completions;
        Receipt(DocumentBridge bridge){
            operation=bridge.operation;outcome=bridge.outcome;completions=bridge.completions;
        }
    }
    public final int editorId, version, completions, editsRemaining, actionsRemaining;
    public final String text;
    public final boolean dirty;
    public final Outcome outcome;
    /** Latest completed operation. May be null before any document request. */
    public final DocumentRequest.Kind operation;
    /** Identity of the last successful OPEN or SAVE_AS, with no file contents or path attached. */
    public final DocumentRequest binding;
    private final String baseline;
    DocumentState(Scene.Control editor,DocumentBridge d,int edits,int actions){
        editorId=editor.id;text=editor.text;baseline=d.baseline;
        dirty=!text.equals(baseline);version=d.version;completions=d.completions;
        outcome=d.outcome;operation=d.operation;binding=d.binding;
        editsRemaining=Session.MAX_EDITOR_EDITS-edits;actionsRemaining=Session.MAX_EVENTS-actions;
    }
    /** Compare local IME text without invoking guest code or using an event. */
    public boolean wouldBeDirty(String local){
        check(local!=null,"Missing editor text");
        return !baseline.equals(local);
    }
    /** Defensive copy for host-controlled recovery, including after close or a guest fault. */
    public byte[] draftBytes(){return text.getBytes(StandardCharsets.UTF_8);}
}
