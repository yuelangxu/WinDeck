package com.winlator.cmod;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Editable;
import android.text.InputType;
import android.text.Selection;
import android.text.SpannableStringBuilder;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import java.io.IOException;

import static com.winlator.cmod.DeskXLWire.*;

/** Touch, hardware keys and IME for one Linux viewport. No Java document buffer. */
final class DeskXLSurface extends View {
    interface Actions {
        boolean send(Event event);
        boolean shortcut(int key,boolean shift);
        void viewport(int w,int h);
        void report(String message);
    }
    private final Actions host;
    private final DeskXLPainter painter=new DeskXLPainter();
    private final GestureDetector gestures;
    private InputMethodManager keyboard;
    private final float density;
    private Frame frame;
    private boolean selecting,interactive;
    private String composing="";
    private Connection connection;
    DeskXLSurface(Context context,Actions callbacks) {
        super(context);
        host=callbacks;
        density=getResources().getDisplayMetrics().density;
        refreshKeyboard();
        setFocusableInTouchMode(true);
        setClickable(true);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setContentDescription("Lite XL editor. Tap to type, swipe to scroll, hold and drag to select.");
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e) { return interactive; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if(!interactive || !flush()) return false;
                performClick();
                boolean sent=point(TAP,e);
                if(sent) showKeyboard();
                return sent;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if(!interactive || !flush()) return false;
                boolean sent=point(WORD,e);
                if(sent) showKeyboard();
                return sent;
            }
            @Override public void onLongPress(MotionEvent e) {
                if(interactive && flush() && point(PRESS,e)) {
                    selecting=true;
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
            }
            @Override public boolean onScroll(MotionEvent first,MotionEvent last,float dx,float dy) {
                if(!interactive || selecting || frame==null) return false;
                int y=Math.round(dy*frame.height/Math.max(1,getHeight()));
                int x=Math.round(dx*frame.width/Math.max(1,getWidth()));
                if(Math.abs(x)*2<Math.abs(y)) x=0;
                if(Math.abs(y)*2<Math.abs(x)) y=0;
                return x==0 && y==0 || host.send(new Event(SCROLL,y,x));
            }
        });
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
        if(w<=0 || h<=0) return;
        float scale=Math.max(density,Math.max(w/960f,h/640f));
        host.viewport(Math.max(240,Math.min(960,Math.round(w/scale))),
                      Math.max(160,Math.min(640,Math.round(h/scale))));
    }
    @Override protected void onDraw(Canvas canvas) { painter.paint(canvas,frame,getWidth(),getHeight(),composing); }
    void render(Frame value) {
        painter.accept(value);
        Frame prior=frame;
        frame=value;
        if(value!=null && connection!=null && !pending() && hasFocus() &&
                (prior==null || prior.anchor!=value.anchor || prior.caret!=value.caret ||
                 !prior.before.equals(value.before) || !prior.after.equals(value.after))) {
            notifyKeyboard();
        }
        invalidate();
    }
    private int anchor() { return frame==null ? 0 : frame.anchor; }
    private int caret() { return frame==null ? 0 : frame.caret; }
    private int start() { return Math.min(anchor(),caret()); }
    private void notifyKeyboard() {
        if(keyboard==null || !interactive || !hasFocus()) return;
        if(pending()) {
            int end=start()+composing.length();
            keyboard.updateSelection(this,end,end,start(),end);
        } else keyboard.updateSelection(this,anchor(),caret(),-1,-1);
    }
    void allow(boolean value) { interactive=value; if(!value) selecting=false; }
    void refreshKeyboard() {
        keyboard=(InputMethodManager)getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
    }
    void suspendInput() {
        if(interactive) flush();
        connection=null;
        allow(false);
        if(hasFocus()) { hideKeyboard(); clearFocus(); }
    }
    void reset() {
        allow(false);
        connection=null;
        composing="";
        render(null);
        if(hasFocus()) { hideKeyboard(); clearFocus(); }
    }
    boolean pending() { return !composing.isEmpty(); }
    private boolean point(int op,MotionEvent e) {
        if(frame==null || getWidth()<=0 || getHeight()<=0) return false;
        int x=Math.round(e.getX()*frame.width/getWidth());
        int y=Math.round(e.getY()*frame.height/getHeight());
        x=Math.max(0,Math.min(x,frame.width-1));
        y=Math.max(0,Math.min(y,frame.height-1));
        return host.send(new Event(op,x,y));
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if(!interactive) return false;
        int action=e.getActionMasked();
        ViewParent parent=getParent();
        if(action==MotionEvent.ACTION_DOWN) {
            selecting=false;
            requestFocus();
            if(parent!=null) parent.requestDisallowInterceptTouchEvent(true);
        }
        if(selecting) {
            if(action==MotionEvent.ACTION_MOVE) point(DRAG,e);
            if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                point(RELEASE,e);
                selecting=false;
                gestures.onTouchEvent(e);
            }
        } else gestures.onTouchEvent(e);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            if(parent!=null) parent.requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }
    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if(interactive && e.getActionMasked()==MotionEvent.ACTION_SCROLL)
            return host.send(new Event(SCROLL,Math.round(-75*e.getAxisValue(MotionEvent.AXIS_VSCROLL)),
                    Math.round(60*e.getAxisValue(MotionEvent.AXIS_HSCROLL))));
        return super.onGenericMotionEvent(e);
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    void showKeyboard() {
        if(!interactive) return;
        requestFocus();
        if(keyboard!=null) keyboard.showSoftInput(this,InputMethodManager.SHOW_IMPLICIT);
    }
    void hideKeyboard() {
        if(keyboard!=null && getWindowToken()!=null) keyboard.hideSoftInputFromWindow(getWindowToken(),0);
    }
    private boolean type(String text) {
        if(!interactive) return false;
        if(text.isEmpty()) return true;
        try { return host.send(Event.text(INPUT,text)); }
        catch(IOException e) { host.report(e.getMessage()); return false; }
    }
    private void compose(String s) {
        composing=s;
        if(connection!=null) connection.sync();
        invalidate();
    }
    private boolean finishPreview() {
        if(!pending()) return true;
        if(!type(composing)) return false;
        compose("");
        return true;
    }
    boolean flush() {
        if(!pending()) return true;
        if(!finishPreview()) return false;
        // An explicit toolbar or pointer action ends the IME's composition.
        // Reject late commits from that connection to avoid duplicating text.
        connection=null;
        if(keyboard!=null && hasFocus()) keyboard.restartInput(this);
        return true;
    }
    @Override public boolean onCheckIsTextEditor() { return true; }
    @Override public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType=InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NONE;
        out.initialSelStart=pending()?start()+composing.length():anchor();
        out.initialSelEnd=pending()?out.initialSelStart:caret();
        if(android.os.Build.VERSION.SDK_INT>=30 && frame!=null && !pending() &&
                (anchor()==caret() || !frame.marked.isEmpty())) {
            out.setInitialSurroundingSubText(frame.before+frame.marked+frame.after,start()-frame.before.length());
        }
        connection=new Connection();
        connection.sync();
        return connection;
    }

    private final class Connection extends BaseInputConnection {
        private final Editable preview=new SpannableStringBuilder();
        Connection() { super(DeskXLSurface.this,true); }
        private boolean live() { return connection==this && interactive; }
        void sync() {
            preview.replace(0,preview.length(),composing);
            Selection.setSelection(preview,preview.length());
        }
        @Override public Editable getEditable() { return preview; }
        // Only a short UTF-8-safe neighbourhood is transferred from the Linux
        // process. Do not expose the whole document to the keyboard or web.
        @Override public CharSequence getTextBeforeCursor(int length,int flags) {
            if(!live() || frame==null || length<=0) return "";
            String left=frame.before+composing;
            int at=Math.max(0,left.length()-length);
            if(at<left.length() && Character.isLowSurrogate(left.charAt(at))) at++;
            return left.substring(at);
        }
        @Override public CharSequence getTextAfterCursor(int length,int flags) {
            if(!live() || frame==null || length<=0) return "";
            String right=frame.after;
            int end=Math.min(length,right.length());
            if(end>0 && Character.isHighSurrogate(right.charAt(end-1))) end--;
            return right.substring(0,end);
        }
        @Override public CharSequence getSelectedText(int flags) {
            return live() && frame!=null && !pending() && !frame.marked.isEmpty() ? frame.marked : null;
        }
        @Override public boolean setSelection(int a,int b) {
            if(!live() || a<0 || b<0 || a>MAX_BYTES || b>MAX_BYTES) return false;
            if(pending()) return a==b && b==start()+composing.length();
            if(a==anchor() && b==caret()) return true;
            return host.send(new Event(SELECT,a,b));
        }
        @Override public boolean setComposingText(CharSequence text,int cursor) {
            if(!live() || text==null || text.length()>1024) return false;
            String s=text.toString();
            if(!s.isEmpty()) {
                try { Event.text(INPUT,s); }
                catch(IOException bad) { host.report(bad.getMessage()); return false; }
            }
            compose(s);
            notifyKeyboard();
            return true;
        }
        @Override public boolean setComposingRegion(int start,int end) { return false; }
        @Override public boolean finishComposingText() { return live() && finishPreview(); }
        @Override public boolean commitText(CharSequence text,int cursor) {
            if(!live() || text==null) return false;
            String committed=text.toString();
            if(committed.isEmpty()) {
                if(anchor()!=caret() && !host.send(new Event(KEY,11,1))) return false;
            } else if(!type(committed)) return false;
            compose("");
            if(cursor!=1) {
                long units=committed.replace("\r\n","\n").length();
                long desired=start()+(cursor>0 ? units+cursor-1L : (long)cursor);
                int pos=(int)Math.max(0,Math.min(MAX_BYTES,desired));
                return host.send(new Event(SELECT,pos,pos));
            }
            return true;
        }
        @Override public boolean performEditorAction(int action) { return live() && flush() && type("\n"); }
        @Override public boolean sendKeyEvent(KeyEvent event) {
            if(!live()) return false;
            return event.getAction()==KeyEvent.ACTION_UP || onKeyDown(event.getKeyCode(),event);
        }
        @Override public boolean performContextMenuAction(int id) {
            if(!live() || !flush()) return false;
            switch(id) {
                case android.R.id.cut: return host.shortcut(KeyEvent.KEYCODE_X,false);
                case android.R.id.copy: return host.shortcut(KeyEvent.KEYCODE_C,false);
                case android.R.id.paste: return host.shortcut(KeyEvent.KEYCODE_V,false);
                case android.R.id.selectAll: return host.shortcut(KeyEvent.KEYCODE_A,false);
                default: return false;
            }
        }
        private boolean erase(int before,int after,boolean points) {
            if(!live() || before<0 || after<0 || before>48 || after>48) return false;
            if(before>0 && pending()) {
                int n=points ? composing.codePointCount(0,composing.length()) : composing.length();
                int remove=Math.min(n,before);
                int end=points ? composing.offsetByCodePoints(composing.length(),-remove) : n-remove;
                if(end>0 && Character.isHighSurrogate(composing.charAt(end-1))) end--;
                compose(composing.substring(0,end));
                before-=remove;
            }
            if(before>0 && !host.send(new Event(KEY,points?11:16,before))) return false;
            return after==0 || host.send(new Event(KEY,points?12:17,after));
        }
        @Override public boolean deleteSurroundingText(int before,int after) { return erase(before,after,false); }
        @Override public boolean deleteSurroundingTextInCodePoints(int before,int after) { return erase(before,after,true); }
    }
    @Override public boolean onKeyDown(int code,KeyEvent event) {
        if(!interactive) return super.onKeyDown(code,event);
        boolean ctrl=event.isCtrlPressed(),shift=event.isShiftPressed();
        if(ctrl && code!=KeyEvent.KEYCODE_MOVE_HOME && code!=KeyEvent.KEYCODE_MOVE_END)
            return flush() && host.shortcut(code,shift);
        int action;
        switch(code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: action=1; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: action=2; break;
            case KeyEvent.KEYCODE_DPAD_UP: action=3; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: action=4; break;
            case KeyEvent.KEYCODE_MOVE_HOME: action=ctrl?7:5; break;
            case KeyEvent.KEYCODE_MOVE_END: action=ctrl?8:6; break;
            case KeyEvent.KEYCODE_PAGE_UP: action=9; break;
            case KeyEvent.KEYCODE_PAGE_DOWN: action=10; break;
            case KeyEvent.KEYCODE_DEL:
                if(pending() && connection!=null) return connection.erase(1,0,true);
                action=11; break;
            case KeyEvent.KEYCODE_FORWARD_DEL: action=12; break;
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: action=13; break;
            case KeyEvent.KEYCODE_TAB: action=14; break;
            case KeyEvent.KEYCODE_ESCAPE: action=15; break;
            default:
                int cp=event.getUnicodeChar();
                if(cp>=32 && cp!=127 && Character.isValidCodePoint(cp)) return flush() && type(new String(Character.toChars(cp)));
                return super.onKeyDown(code,event);
        }
        return flush() && host.send(new Event(KEY,action,(action<=10 ? (shift?1:0) : 1)));
    }
}
