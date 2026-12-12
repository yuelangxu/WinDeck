// SPDX-License-Identifier: MIT
package local.windeck.ios;

import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.ObjCTypes.*;

/** On-canvas decimal keyboard and a single first responder. No system IME, clipboard or host paths. */
final class DecimalPad {
    static final int TOP=304;
    static final String[] KEYS={"1","2","3","Del","4","5","6","C","7","8","9","+/-",".","0","Done"};
    private static final int NONE=-1,DISMISS=16,BAR_DONE=17;
    static final long TAP=0x1109,ITEM=0x110a,NAVIGATION=0x110b;
    private static final String CHANGE="textField:shouldChangeCharactersInRange:replacementString:";
    private static final String SIGNATURE="B48@0:8@16{_NSRange=QQ}24@40";
    private final StoryApp app;
    private final StoryLayout layout;
    private final boolean[] delegates;
    private String recognizer;
    private boolean installed;
    private int request=-2,down=NONE;
    int focused=NONE,pressed=NONE;
    boolean rightButton;
    DecimalPad(StoryApp app,StoryLayout layout) {
        this.app=app;this.layout=layout;delegates=new boolean[layout.items.length];
    }
    static int left(int i){return 8+i%4*77;}
    static int top(int i){return 316+i/4*61;}
    static int width(int i){return i==14?149:72;}
    static boolean numeric(String s){return s.length()<=12 && s.matches("-?[0-9]{0,7}([.][0-9]{0,4})?");}
    private int hit(double x,double y) {
        if(focused>=0 && y>=TOP) {
            for(int i=0;i<KEYS.length;i++)if(x>=left(i) && x<left(i)+width(i) && y>=top(i) && y<top(i)+54)return i;
            return NONE;
        }
        if(rightButton && x>=250 && y>=14 && y<64)return BAR_DONE;
        StoryLayout.Item item=layout.hit(x,y);
        if(item!=null && item.field)return 32+(int)(item.handle-StoryLayout.FIRST);
        return installed?DISMISS:NONE;
    }
    void cancel(){down=pressed=NONE;}
    void event(int phase,double x,double y,Display f) {
        int target=hit(x,y);
        if(phase==-1 || phase==DeckSession.BEGAN)down=pressed=target;
        if(phase==DeckSession.MOVED)pressed=target==down?target:NONE;
        if(phase==-1 || phase==DeckSession.ENDED || phase==DeckSession.CANCELLED) {
            boolean accept=target!=NONE && target==down && phase!=DeckSession.CANCELLED;
            cancel();
            if(!accept)return;
            if(target>=32)request=target-32;
            else if(target==DISMISS)app.send(app.controller,recognizer,"v24@0:8@16",TAP,0,f);
            else if(target==BAR_DONE || target==14)request=NONE;
            else {
                require(focused>=0,"EDIT_FOCUS");
                String before=app.texts[focused],s=KEYS[target];
                int n=before.length(),at=n,len=0;
                if(s.equals("Del")) {if(n==0)return;at--;len=1;s="";}
                if(s.equals("C")){at=0;len=n;s="";}
                if(s.equals("+/-")){at=0;len=before.startsWith("-")?1:0;s=len==1?"":"-";}
                if(valid(at,len,s))edit(at,len,s,f);
                else {f.inputLimited=true;f.record("input limit");}
            }
            flush(f);
        }
    }
    void flush(Display f) {
        if(request==-2)return;
        int next=request;request=-2;
        if(focused==next)return;
        if(focused>=0)notify("textFieldDidEndEditing:",f);
        focused=next;
        if(focused>=0)notify("textFieldDidBeginEditing:",f);
        require(request==-2,"EDIT_RECURSION");
    }
    private void notify(String key,Display f) {
        if(delegates[focused] && app.heap.kind(app.controller).methods.containsKey(key))
            app.send(app.controller,key,"v24@0:8@16",layout.items[focused].handle,0,f);
    }
    boolean valid(int location,int length,String s) {
        if(focused<0 || s==null || s.length()>12 || location<0 || length<0)return false;
        String value=app.texts[focused];
        return location<=value.length() && length<=value.length()-location &&
            numeric(value.substring(0,location)+s+value.substring(location+length));
    }
    void validate(String field,String expected,int location,int length,String s) {
        if(focused<0 || !layout.items[focused].outlet.equals(field) || !app.texts[focused].equals(expected))
            throw new IllegalStateException("STALE_FIELD");
        require(valid(location,length,s),"EDIT_RANGE");
    }
    void edit(int location,int length,String s,Display f) {
        StoryLayout.Item item=layout.items[focused];
        String before=app.texts[focused];
        if(delegates[focused]) {
            long ok=app.send(app.controller,CHANGE,SIGNATURE,item.handle,location,length,app.heap.value(s),f);
            if((ok&255)==0)return;
        }
        app.texts[focused]=before.substring(0,location)+s+before.substring(location+length);
        if(item.action!=null)app.send(app.controller,item.action,"v24@0:8@16",item.handle,0,f);
    }
    boolean message(String key,long[] x) {
        long self=x[0],arg=x[2];
        StoryLayout.Item view=layout.at(self);
        if(view!=null && view.field && key.equals("setDelegate:")) {
            require(arg==app.controller,"EDIT_DELEGATE");
            app.heap.kind(arg).method(CHANGE,SIGNATURE);
            delegates[(int)(self-StoryLayout.FIRST)]=true;
        } else if(view!=null && view.field && key.equals("becomeFirstResponder")) {
            request=(int)(self-StoryLayout.FIRST);x[0]=1;
        } else if(self==TAP && key.equals("initWithTarget:action:")) {
            require(arg==app.controller && recognizer==null,"EDIT_TARGET");
            recognizer=app.types.selector(x[3]);
            app.heap.kind(arg).method(recognizer,"v24@0:8@16");
        } else if(self==StoryApp.VIEW && key.equals("addGestureRecognizer:")) {
            require(!installed && recognizer!=null && arg==TAP,"EDIT_RECOGNIZER");installed=true;
        } else if(self==StoryApp.VIEW && key.equals("endEditing:")) {
            request=NONE;x[0]=focused<0?0:1;
        } else if(self==ITEM && key.equals("initWithBarButtonSystemItem:target:action:")) {
            require(layout.title!=null && arg==0 && x[3]==StoryApp.VIEW && app.types.selector(x[4]).equals("endEditing:"),"EDIT_BAR");
        } else if(self==NAVIGATION && key.equals("setRightBarButtonItem:")) {
            require(arg==ITEM || arg==0,"EDIT_BAR_ITEM");rightButton=arg!=0;
        } else return false;
        return true;
    }
}
