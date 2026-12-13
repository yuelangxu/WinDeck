package com.winlator.cmod;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.MutableContextWrapper;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.winlator.cmod.DeskLiteWire.*;

/** Native client area for one WinDeck floating window. Construct and call on the UI thread.
 * Keep attached when minimized. Route the frame's Close through requestClose().
 * This class has no web bridge and accepts only a validated logical DeskStorage path. */
final class DeskLiteView extends LinearLayout implements DeskLiteSession.Listener,DeskLiteSurface.Actions {
    private static final int DARK=0xff141a25, ROW=0xff202939, WHITE=0xffedf3fa,
            MUTED=0xffaebdd1, SKY=0xff86d5ff, ALERT=0xffffbda5;
    private volatile Activity owner;
    private final DeskLiteSession.Launcher launcher;
    private final Runnable onClosed;
    private Runnable afterSave;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService browser=Executors.newSingleThreadExecutor(job -> {
        Thread thread=new Thread(job,"Lite files"); thread.setDaemon(true); return thread;
    });
    private final LinearLayout header,toolbar;
    private final TextView name,notice;
    private final Button open,save,undo,redo,find,copy,paste,more;
    private final DeskLiteSurface surface;
    private boolean moving;
    private String nextPath,nextListing;
    private String query="";
    private int vw,vh,loadId;
    private boolean busy,disposed,attached,loading,closing,saving,leaveAfterSave,warning,ready;
    private DeskLiteSession session;
    private DeskLiteSession.Diagnostic lastExit;
    private DeskLiteFiles.Document document;
    private Frame latest;
    private Change change;
    private AlertDialog dialog;
    private PopupMenu menu;
    private final Runnable resetNotice=() -> { warning=false; update(); };
    private static final class Change {
        final boolean close;
        final String path,listing;
        Change(boolean close,String path) { this(close,path,null); }
        Change(boolean close,String path,String version) { this.close=close; this.path=path; listing=version; }
    }

    DeskLiteView(Activity owner,String location,Runnable closed) {
        this(owner,location,closed,DeskLiteBinary::launch);
    }
    DeskLiteView(Activity owner,String location,Runnable closed,DeskLiteSession.Launcher launch) {
        super(new MutableContextWrapper(owner));
        this.owner=owner; launcher=launch; onClosed=closed; nextPath=location;
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackgroundColor(DARK);
        header=row(DARK);
        header.setPadding(dp(13),0,dp(13),0);
        TextView brand=label("Lite",SKY,14,true);
        header.addView(brand);
        name=label("Untitled",WHITE,14,false);
        name.setPadding(dp(14),0,dp(8),0);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(name,new LayoutParams(0,-1,1));
        notice=label("Opening…",MUTED,12,false);
        notice.setMaxWidth(dp(174));
        notice.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(notice);
        addView(header,new LayoutParams(-1,dp(36)));
        toolbar=row(ROW);
        toolbar.setPadding(dp(4),0,dp(4),0);
        open=button("Open",() -> browse(document==null?"desktop":document.parent(),0));
        save=button("Save",() -> save(false,false));
        undo=button("Undo",() -> simple(UNDO));
        redo=button("Redo",() -> simple(REDO));
        find=button("Find",this::find);
        copy=button("Copy",() -> simple(COPY));
        paste=button("Paste",this::paste);
        more=button("More",this::more);
        addView(toolbar,new LayoutParams(-1,dp(48)));
        surface=new DeskLiteSurface(getContext(),this);
        addView(surface,new LayoutParams(-1,0,1));
        setMinimumWidth(dp(232));
        setMinimumHeight(dp(128));
        update();
    }
    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private LinearLayout row(int color) {
        LinearLayout row=new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(color);
        return row;
    }
    private TextView label(String text,int color,int size,boolean bold) {
        TextView t=new TextView(getContext());
        t.setText(text); t.setTextSize(size); t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setSingleLine();
        if(bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private Button button(String label,Runnable action) {
        Button b=new Button(getContext());
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setAllCaps(false); b.setStateListAnimator(null);
        b.setText(label); b.setTextSize(14);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        b.setTextColor("Save".equals(label)?SKY:WHITE);
        b.setSingleLine(); b.setPadding(dp(5),0,dp(5),0);
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(dp(6)); bg.setColor(ROW);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3556afff),bg,null));
        b.setOnClickListener(v -> action.run());
        toolbar.addView(b,new LayoutParams(dp(62),dp(48)));
        return b;
    }
    @Override protected void onMeasure(int wSpec,int hSpec) {
        int w=MeasureSpec.getSize(wSpec),h=MeasureSpec.getSize(hSpec);
        header.setVisibility(h>=dp(192)?VISIBLE:GONE);
        undo.setVisibility(w>=dp(270)?VISIBLE:GONE);
        redo.setVisibility(w>=dp(330)?VISIBLE:GONE);
        find.setVisibility(w>=dp(395)?VISIBLE:GONE);
        copy.setVisibility(w>=dp(522)?VISIBLE:GONE);
        paste.setVisibility(w>=dp(522)?VISIBLE:GONE);
        super.onMeasure(wSpec,hSpec);
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached=true;
        startIfReady();
        update();
    }
    /** UI thread. Tell the host to refresh its file list only after a successful commit and ACK.
     * The callback carries no path, clipboard text or user data. */
    void onSaved(Runnable action) { afterSave=action; }
    void movingBetweenFrames(boolean value) { moving=value; }

    /** WinDeck can move the entire desktop between Home and Wine Activities.
     * The live Linux session follows the window. A dialog on the old token is
     * dismissed without accepting a choice or throwing away unsaved changes. */
    void useActivity(Activity next) {
        if(disposed || owner==next || next==null) return;
        surface.suspendInput();
        if(menu!=null) { menu.dismiss(); menu=null; }
        if(dialog!=null) {
            boolean showing=dialog.isShowing();
            dialog.dismiss();
            dialog=null;
            if(showing && change!=null && !closing && !saving) resume();
        }
        owner=next;
        ((MutableContextWrapper)getContext()).setBaseContext(next);
        surface.refreshKeyboard();
        if(session!=null) session.useActivity(next);
    }
    @Override protected void onVisibilityChanged(View changed,int visibility) {
        super.onVisibilityChanged(changed,visibility);
        if(surface==null || disposed) return;
        if(visibility!=VISIBLE) surface.suspendInput();
        else if(attached) update();
    }
    @Override protected void onDetachedFromWindow() {
        attached=false;
        if(moving) surface.suspendInput();
        else dispose();
        super.onDetachedFromWindow();
    }
    @Override public void viewport(int w,int h) {
        vw=w; vh=h;
        if(session==null) startIfReady();
        else if(!closing && !disposed && (session.state()==DeskLiteSession.State.OPENING ||
                session.state()==DeskLiteSession.State.READY)) session.offer(new Event(VIEW,w,h));
    }
    private void startIfReady() {
        if(disposed || !attached || session!=null || vw==0 || vh==0 || closing) return;
        ready=false;
        busy=true;
        latest=null; document=null; query="";
        name.setText(nextPath==null?"Untitled":nextPath.substring(nextPath.lastIndexOf('/')+1));
        warning=false;
        main.removeCallbacks(resetNotice);
        notice.setText("Opening…"); notice.setTextColor(MUTED);
        surface.reset();
        update();
        session=new DeskLiteSession(owner,nextPath,nextListing,this,launcher,5000);
        session.start(vw,vh);
    }
    private void enabled(Button b,boolean yes) { b.setEnabled(yes); b.setAlpha(yes?1f:.40f); }
    private void update() {
        if(disposed) return;
        boolean active=ready && !busy && !loading && !closing && session!=null;
        enabled(open,!busy && !loading && !closing);
        enabled(save,active);
        enabled(undo,active && (latest.flags&CAN_UNDO)!=0);
        enabled(redo,active && (latest.flags&CAN_REDO)!=0);
        enabled(find,active);
        enabled(copy,active && (latest.flags&HAS_SELECTION)!=0);
        enabled(paste,active);
        enabled(more,!closing && !busy && !loading);
        surface.allow(canInput() && attached && isShown());
        if(document!=null) {
            name.setText((latest!=null && latest.dirty()?"•  ":"")+document.name());
            if(!warning) {
                notice.setTextColor(MUTED);
                notice.setText(loading?"Opening…":busy?"Working…":!document.writable?"Read only · Save As":
                        latest!=null && latest.dirty()?"Unsaved":document.path==null?"New document":"UTF-8");
            }
        }
    }
    private void inform(String message,boolean error) {
        if(disposed) return;
        if(message==null || message.trim().isEmpty()) message="Couldn't complete the action.";
        main.removeCallbacks(resetNotice);
        warning=true;
        notice.setTextColor(error?ALERT:SKY);
        notice.setText(message);
        if(error || header.getVisibility()!=VISIBLE || message.length()>24)
            Toast.makeText(owner,message,error?Toast.LENGTH_LONG:Toast.LENGTH_SHORT).show();
        main.postDelayed(resetNotice,3200);
    }
    @Override public void report(String message) { inform(message,true); }

    private boolean canInput() {
        // A normal Save drains a snapshot in order. Continue accepting edits
        // behind that snapshot, but freeze input for a close/switch barrier.
        return !disposed && ready && !loading && !closing && session!=null &&
                (!busy || (saving && !leaveAfterSave));
    }
    @Override public boolean send(Event event) {
        if(!canInput()) return false;
        if(!session.offer(event)) { report("Editor busy. Try again."); return false; }
        return true;
    }
    private void simple(int op) { if(surface.flush()) send(new Event(op)); }
    private void paste() {
        if(!surface.flush()) return;
        try {
            ClipboardManager manager=(ClipboardManager)owner.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData data=manager==null?null:manager.getPrimaryClip();
            CharSequence s=data!=null && data.getItemCount()>0?data.getItemAt(0).getText():null;
            if(TextUtils.isEmpty(s)) { report("Copy plain text first."); return; }
            send(Event.text(INPUT,s.toString()));
        } catch(IOException error) { report(error.getMessage()); }
        catch(RuntimeException blocked) { report("Clipboard unavailable."); }
    }
    private void copyToClipboard(Frame f,boolean cut) {
        try {
            ClipboardManager manager=(ClipboardManager)owner.getSystemService(Context.CLIPBOARD_SERVICE);
            if(manager==null) throw new IllegalStateException();
            manager.setPrimaryClip(ClipData.newPlainText("Lite",f.selection));
            inform(cut?"Cut":"Copied",false);
        } catch(RuntimeException blocked) {
            report(cut?"Clipboard unavailable. Use Undo to restore the cut.":"Clipboard unavailable.");
        }
    }
    @Override public boolean shortcut(int key,boolean shift) {
        if(!ready || busy || disposed || loading || closing) return false;
        switch(key) {
            case KeyEvent.KEYCODE_A: simple(ALL); break;
            case KeyEvent.KEYCODE_C: simple(COPY); break;
            case KeyEvent.KEYCODE_X: simple(CUT); break;
            case KeyEvent.KEYCODE_V: paste(); break;
            case KeyEvent.KEYCODE_Z: simple(shift?REDO:UNDO); break;
            case KeyEvent.KEYCODE_Y: simple(REDO); break;
            case KeyEvent.KEYCODE_S: save(shift,false); break;
            case KeyEvent.KEYCODE_F: find(); break;
            case KeyEvent.KEYCODE_O: browse(document.parent(),0); break;
            case KeyEvent.KEYCODE_N: leave(new Change(false,null)); break;
            default: return false;
        }
        return true;
    }
    private void more() {
        PopupMenu popup=new PopupMenu(owner,more);
        menu=popup;
        add(popup,"New file",() -> leave(new Change(false,null)));
        if(ready) {
            add(popup,"Save As…",() -> save(true,false));
            if(undo.getVisibility()!=VISIBLE) add(popup,"Undo",() -> simple(UNDO));
            if(redo.getVisibility()!=VISIBLE) add(popup,"Redo",() -> simple(REDO));
            if(find.getVisibility()!=VISIBLE) add(popup,"Find…",this::find);
            if(!query.isEmpty()) add(popup,"Find next",() -> search(query));
            add(popup,"Select all",() -> simple(ALL));
            add(popup,"Cut",() -> simple(CUT));
            if(copy.getVisibility()!=VISIBLE) add(popup,"Copy",() -> simple(COPY));
            if(paste.getVisibility()!=VISIBLE) add(popup,"Paste",this::paste);
            add(popup,"Keyboard",surface::showKeyboard);
        }
        add(popup,"Help",() -> show(alert("Lite Editor").setMessage(
                "Tap to type. Swipe to scroll. Double-tap a word or hold and drag to select text.\n\n"+
                "Use Ctrl+S to save, Ctrl+Shift+S to save a copy, Ctrl+F to find and Ctrl+Z to undo.\n\n"+
                "Open UTF-8 text up to 64 KiB and 4,096 lines. Save As creates a new file on the Desktop.")
                .setPositiveButton("OK",null).create()));
        add(popup,"Close",this::requestClose);
        popup.setOnDismissListener(p -> { if(menu==p) menu=null; });
        popup.show();
    }
    private static void add(PopupMenu popup,String title,Runnable action) {
        popup.getMenu().add(title).setOnMenuItemClickListener(item -> { action.run(); return true; });
    }

    private AlertDialog.Builder alert(String title) {
        return new AlertDialog.Builder(owner,android.R.style.Theme_Material_Dialog_Alert).setTitle(title);
    }
    private void show(AlertDialog next) {
        if(disposed) return;
        if(attached && !owner.isFinishing() && !owner.isDestroyed()) {
            if(dialog!=null) dialog.dismiss();
            dialog=next;
            next.setOnDismissListener(d -> { if(dialog==d) dialog=null; });
            try { next.show(); return; }
            catch(WindowManager.BadTokenException lost) { dialog=null; }
        }
        if(change!=null && !closing && !saving) resume();
    }
    private interface Accept { boolean run(String text); }
    private void prompt(String title,String initial,String label,Accept accept,Runnable cancel) {
        EditText input=new EditText(owner);
        input.setSingleLine();
        input.setTextColor(WHITE); input.setTextSize(16);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(initial); input.selectAll();
        LinearLayout box=row(DARK);
        box.setPadding(dp(16),dp(4),dp(16),dp(4));
        box.addView(input,new LayoutParams(-1,dp(52)));
        AlertDialog dialog=alert(title).setView(box)
                .setNegativeButton("Cancel",(d,b) -> cancel.run()).setPositiveButton(label,null)
                .setOnCancelListener(d -> cancel.run()).create();
        show(dialog);
        if(!dialog.isShowing()) { cancel.run(); return; }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            if(accept.run(input.getText().toString())) dialog.dismiss();
        });
        input.setOnEditorActionListener((v,id,event) -> {
            if(event==null || event.getAction()==KeyEvent.ACTION_UP)
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            return true;
        });
        input.requestFocus();
        if(dialog.getWindow()!=null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }
    private boolean search(String text) {
        try {
            if(!surface.flush() || !send(Event.text(FIND,text))) return false;
            query=text;
            return true;
        } catch(IOException e) { report(e.getMessage()); return false; }
    }
    private void find() {
        if(surface.flush()) prompt("Find in document",query,"Find",this::search,() -> {});
    }
    private void browse(String path,int offset) {
        if(disposed || busy || closing || loading || !surface.flush()) return;
        loading=true;
        int id=++loadId;
        update();
        browser.execute(() -> {
            try {
                ArrayList<DeskLiteFiles.Item> items=new DeskLiteFiles(owner).browse(path,offset);
                main.post(() -> {
                    if(disposed || id!=loadId) return;
                    loading=false; update();
                    String[] labels=new String[items.size()];
                    for(int i=0;i<labels.length;i++) labels[i]=items.get(i).label;
                    String title=path.isEmpty()?"Open file":path.equals("desktop")?"Open from Desktop":
                            "Open from "+path.substring(path.lastIndexOf('/')+1);
                    show(alert(title).setItems(labels,(d,index) -> {
                        DeskLiteFiles.Item item=items.get(index);
                        if(item.folder) browse(item.path,item.offset);
                        else selectFile(item,true);
                    }).setNegativeButton("Cancel",null).create());
                });
            } catch(Exception e) {
                main.post(() -> {
                    if(disposed || id!=loadId) return;
                    loading=false; update(); report("Couldn't read that folder.");
                    if(!path.isEmpty()) browse("",0);
                });
            }
        });
    }

    /** Native picker and the optional versioned Explorer action share this path. */
    void openFromList(DeskLiteFiles.Item item) { selectFile(item,false); }
    private void selectFile(DeskLiteFiles.Item item,boolean pickerCallback) {
        if(item==null || item.folder || item.listing==null || !DeskLiteFiles.allowed(item.path) || disposed) return;
        if(busy || loading || closing || !pickerCallback && dialog!=null && dialog.isShowing()) {
            inform("Finish the current action first.",false);
            return;
        }
        if(session==null && !ready) {
            nextPath=item.path; nextListing=item.listing;
            startIfReady();
            return;
        }
        if(!surface.flush()) return;
        // Check the target before asking the user to leave an editable file.
        // The new session validates the token again after any modal delay.
        loading=true;
        int id=++loadId;
        update();
        browser.execute(() -> {
            String issue=null;
            try { new DeskLiteFiles(owner).open(item.path,item.listing,null); }
            catch(IOException error) { issue=error.getMessage(); if(issue==null) issue="Couldn't read that document."; }
            catch(Exception error) { issue="Couldn't read that document."; }
            final String problem=issue;
            main.post(() -> {
                if(disposed || id!=loadId) return;
                loading=false;
                update();
                if(problem!=null) report(problem);
                else leave(new Change(false,item.path,item.listing));
            });
        });
    }

    private void save(boolean as,boolean thenLeave) {
        if(disposed || !ready || closing || !surface.flush()) return;
        if(as || document.needsCopy()) {
            String base=document.name();
            int dot=base.lastIndexOf('.');
            String suggestion=dot>0?base.substring(0,dot)+" copy"+base.substring(dot):"Note.txt";
            prompt("Save As on Desktop",suggestion,"Save",text -> {
                if(!DeskLiteFiles.copyName(text)) {
                    report("Use a .txt, .md, .log, .csv, .json or .sql filename."); return false;
                }
                return commit(text,thenLeave);
            },this::resume);
        } else commit(null,thenLeave);
    }
    private boolean commit(String target,boolean thenLeave) {
        if(session==null || !session.offer(Event.save(target))) {
            resume(); report("Editor busy. Try again."); return false;
        }
        saving=true; leaveAfterSave=thenLeave;
        busy=true;
        update();
        return true;
    }
    private void resume() {
        busy=false; saving=false; leaveAfterSave=false; change=null;
        update();
    }
    void requestClose() {
        if(disposed || closing) return;
        if(!ready && session!=null) { session.abort(); closing=true; change=new Change(true,null); return; }
        if(busy) { inform("Finish the current action first.",false); return; }
        loadId++; loading=false;
        if(dialog!=null) dialog.dismiss();
        leave(new Change(true,null));
    }
    private void leave(Change action) {
        if(disposed || busy || closing || !surface.flush()) return;
        change=action;
        if(session==null) { moveOn(); return; }
        // A barrier after any pending key/IME commit prevents a stale clean flag
        // from silently discarding the last edit when the user closes quickly.
        if(!send(new Event(PING))) { resume(); return; }
        busy=true;
        update();
    }
    private void approve() {
        if(!latest.dirty()) { moveOn(); return; }
        show(alert("Save changes to "+document.name()+"?")
                .setPositiveButton("Save",(d,b) -> save(false,true))
                .setNeutralButton("Discard",(d,b) -> moveOn())
                .setNegativeButton("Cancel",(d,b) -> resume())
                .setOnCancelListener(d -> resume()).create());
    }
    private void moveOn() {
        if(session!=null) {
            closing=true; busy=true; surface.allow(false);
            session.finish();
        } else complete();
    }
    private void complete() {
        Change target=change; change=null;
        busy=false; closing=false; saving=false; leaveAfterSave=false;
        if(target==null) return;
        if(target.close) { dispose(); if(onClosed!=null) onClosed.run(); }
        else { nextPath=target.path; nextListing=target.listing; startIfReady(); }
    }
    @Override public void frame(DeskLiteSession sender,DeskLiteFiles.Document doc,Event event,Frame frame,String error) {
        if(sender!=session || disposed || closing) return;
        if(!ready) { ready=true; busy=false; }
        latest=frame; document=doc;
        surface.render(frame);
        if(event.op==SAVE) {
            if(frame.code==SAVED && afterSave!=null) afterSave.run();
            boolean proceed=leaveAfterSave && frame.code==SAVED;
            leaveAfterSave=false;
            if(proceed && change!=null && !change.close && doc.path!=null && doc.path.equals(change.path)) {
                // Reopening the same file after saving would compare the old listing
                // against our own new revision. Keep the just-committed session.
                proceed=false;
            }
            if(proceed) { moveOn(); return; }
            resume();
            if(DeskLiteFiles.CONFLICT.equals(error) && isShown()) {
                show(alert("File changed elsewhere")
                        .setMessage("Your edits are still open. Save a new file on the Desktop to keep both versions.")
                        .setNegativeButton("Keep editing",null)
                        .setPositiveButton("Save As…",(d,b) -> save(true,false)).create());
            } else if(error!=null) report(error);
            else if(frame.code==SAVED) inform("Saved",false);
        } else if(event.op==PING && change!=null) { approve(); return; }
        else if(frame.code==LIMIT) report("Use up to 64 KiB and 4,096 lines.");
        else if(frame.code==NOT_FOUND) report("No match found.");
        else if(frame.code==INVALID && event.op!=SELECT) report("Select some text first.");
        else if(frame.code==COPIED) copyToClipboard(frame,event.op==CUT);
        else if(frame.dirty() && warning) { warning=false; main.removeCallbacks(resetNotice); }
        update();
    }
    @Override public void stopped(DeskLiteSession sender,DeskLiteSession.Diagnostic result) {
        if(sender!=session) return;
        lastExit=result;
        session=null;
        if(disposed) return;
        ready=false;
        surface.reset();
        if(closing && change!=null) { complete(); return; }
        resume();
        latest=null; document=null;
        name.setText("Editor closed");
        report(result.message==null?"Editor closed.":result.message);
    }
    /** Final Activity teardown. This does not prompt or implicitly save. */
    void dispose() {
        if(disposed) return;
        disposed=true; afterSave=null; loadId++;
        main.removeCallbacks(resetNotice);
        browser.shutdownNow();
        if(dialog!=null) dialog.dismiss();
        if(menu!=null) menu.dismiss();
        surface.reset();
        if(session!=null) session.abort();
    }
    boolean isReady() { return ready && !disposed && !busy && !loading && !closing; }
    boolean hasEdits() { return ready && (surface.pending() || latest!=null && latest.dirty()); }
    String location() { return document==null?null:document.path; }
    DeskLiteSession.Diagnostic diagnostic() { return lastExit; }
}
