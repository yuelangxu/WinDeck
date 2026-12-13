package dev.windeck.mac;

import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Immutable content-area snapshot. Coordinates are top-left AppKit points, not pixels. */
public final class Scene {
    public enum Kind { BUTTON, LABEL, FIELD, EDITOR, PREVIEW }
    public static final class Control {
        public final int id,x,y,width,height;
        public final Kind kind;
        public final String text;
        /** AppKit control state. Return is the only supported default key equivalent. */
        public final boolean enabled,defaultAction;
        Control(int id,Kind kind,String text,int[] rect,int contentHeight){
            this(id,kind,text,rect,contentHeight,true,false);
        }
        Control(int id,Kind kind,String text,int[] rect,int contentHeight,boolean enabled,boolean defaultAction){
            this.enabled=enabled;this.defaultAction=defaultAction;
            this.id=id;this.kind=kind;this.text=text;
            x=rect[0];width=rect[2];height=rect[3];y=contentHeight-rect[1]-height;
        }
    }
    public final String title;
    public final int width,height,revision,steps,calls,maxFieldLength;
    public final List<Control> controls;

    Scene(String title,int width,int height,int revision,int steps,int calls,List<Control> controls){
        this(title,width,height,revision,steps,calls,controls,Session.MAX_EDIT);
    }
    Scene(String title,int width,int height,int revision,int steps,int calls,List<Control> controls,int fieldLimit){
        this.title=title;this.width=width;this.height=height;this.revision=revision;maxFieldLength=fieldLimit;
        this.steps=steps;this.calls=calls;
        this.controls=Collections.unmodifiableList(new ArrayList<>(controls));
    }
    /** Events are tied to this exact frame. No IDs or revisions are reused across frames as tokens. */
    public static final class Event {
        final Scene source;
        final int id;
        final String text;
        private Event(Scene frame,int id,String text){source=frame;this.id=id;this.text=text;}
    }
    private void require(int id,Kind kind){
        check(id>0 && id<=controls.size() && controls.get(id-1).kind==kind,"Invalid scene control");
    }
    public Event click(int id){
        require(id,Kind.BUTTON);check(controls.get(id-1).enabled,"Control is disabled");
        return new Event(this,id,null);
    }
    /** Commit an edit (e.g. on Enter) and dispatch the field's action. */
    public Event edit(int id,String value){
        boolean multi=id>0 && id<=controls.size() && controls.get(id-1).kind==Kind.EDITOR;
        if(!multi)require(id,Kind.FIELD);
        check(value!=null && value.length()<=(multi?DocumentRequest.MAX_BYTES:maxFieldLength) && value.indexOf(0)<0,"Invalid scene text");
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(Character.isSurrogate(c))
                check(Character.isHighSurrogate(c) && ++i<value.length() &&
                    Character.isLowSurrogate(value.charAt(i)),"Invalid scene text");
        }
        if(multi)check(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=DocumentRequest.MAX_BYTES,
            "Document exceeds UTF-8 byte limit");
        return new Event(this,id,value);
    }
    public Event requestClose(){return new Event(this,0,null);}
}
