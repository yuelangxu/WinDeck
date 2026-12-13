package com.winlator.cmod;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** DeskPanels owns the window. Opening the panel by itself never runs a guest. */
final class DeskTouchView extends LinearLayout implements DeskTouchSession.Listener {
    private static final int WHITE=0xffffffff,INK=0xff172b42,BLUE=0xff155cb6,
            PALE=0xffe3edfb,MUTED=0xff496077,PAPER=0xfff4f7fb;
    private final DeskTouchSession.Launch launch;
    private final DeskTouchSurface surface;
    private final TextView title,keys,pause,exit,veil;
    private final LinearLayout toolbar,keyrow;
    private final FrameLayout stage;
    private final boolean alpine;
    private DeskTouchSession session;
    private DeskTouchSession.Result last;
    private Runnable afterClose,exitWindow;
    private DeskTouchSlot direct;
    private java.util.function.Consumer<String> openWindow;
    private boolean launchPending;
    private ScrollView page;
    private LinearLayout navigation;
    private boolean attached,focused,masked,moving,disposed;
    private String message="";
    DeskTouchView(Context ctx) {this(ctx,ProcessBuilder::start);}
    DeskTouchView(Context ctx,DeskTouchSession.Launch launcher) {
        super(ctx.getApplicationContext());
        launch=launcher;
        alpine=DeskTouchPack.available(getContext());
        setOrientation(VERTICAL);
        setBackgroundColor(PAPER);
        toolbar=row(WHITE);
        toolbar.setPadding(dp(10),0,dp(6),0);
        title=label("",14,INK,true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        toolbar.addView(title,new LayoutParams(0,-1,1));
        keys=button("\u2328\ufe0e",false,()->{
            if(session!=null && session.game && !session.input.paused())
                keyrowVisible();
        });
        keys.setContentDescription("Show or hide keyboard controls");
        pause=button("Pause",false,this::toggle);
        exit=button("Save & exit",true,()->stop(null));
        for(TextView v:new TextView[]{keys,pause,exit})addButton(toolbar,v,-2);
        addView(toolbar,new LayoutParams(-1,dp(46)));
        keyrow=row(PALE);
        int[] scans={82,81,40,41};
        String[] captions={"Up","Down","Enter / Yes","Esc / No"};
        for(int i=0;i<scans.length;i++) {
            final int scan=scans[i];
            addButton(keyrow,button(captions[i],false,()->{
                if(session!=null)session.input.key(scan);
            }),0);
        }
        keyrow.setVisibility(GONE);
        addView(keyrow,new LayoutParams(-1,dp(42)));
        stage=new FrameLayout(getContext());
        surface=new DeskTouchSurface(getContext());
        stage.addView(surface,new FrameLayout.LayoutParams(-1,-1));
        veil=label("",15,WHITE,true);
        veil.setGravity(Gravity.CENTER);
        veil.setBackgroundColor(0x990a1321);
        veil.setClickable(true);
        veil.setOnClickListener(v->{ if(session!=null && session.input.manual())toggle(); });
        stage.addView(veil,new FrameLayout.LayoutParams(-1,-1));
        addView(stage,new LayoutParams(-1,0,1));
        home();
    }
    // Each installed application has a single taskbar entry and its own
    // session. The catalog only routes a deliberate selection to that entry.
    void catalog(java.util.function.Consumer<String> open){openWindow=open;}
    void direct(DeskTouchSlot slot,Runnable onExit){
        direct=slot;exitWindow=onExit;launchPending=true;
    }
    void placed(){
        if(!launchPending||disposed||!isShown())return;
        launchPending=false;
        start(direct==DeskTouchSlot.GAME);
    }
    private void keyrowVisible(){keyrow.setVisibility(keyrow.getVisibility()==VISIBLE?GONE:VISIBLE);}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout row(int background) {
        LinearLayout v=new LinearLayout(getContext());
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setOrientation(HORIZONTAL);
        v.setBackgroundColor(background);
        return v;
    }
    private TextView label(String text,int size,int color,boolean bold) {
        TextView v=new TextView(getContext());
        v.setText(text);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP,size);
        v.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setIncludeFontPadding(false);
        return v;
    }
    private TextView button(String name,boolean strong,Runnable click) {
        TextView t=label(name,13,strong?WHITE:BLUE,true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10),0,dp(10),0);
        t.setMinWidth(dp(47));
        t.setSingleLine(true);
        t.setFocusable(true);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(strong?BLUE:PALE);
        bg.setCornerRadius(dp(6));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x326096de),bg,null));
        t.setOnClickListener(v->{if(!disposed)click.run();});
        return t;
    }
    private void addButton(LinearLayout row,TextView b,int width) {
        LayoutParams lp=new LayoutParams(width,dp(36),width==0?1:0);
        lp.setMargins(dp(3),0,dp(3),0);
        row.addView(b,lp);
    }
    private LinearLayout newPage() {
        toolbar.setVisibility(GONE);keyrow.setVisibility(GONE);stage.setVisibility(GONE);
        if(navigation!=null){removeView(navigation);navigation=null;}
        if(page!=null)removeView(page);
        page=new ScrollView(getContext());
        page.setFillViewport(true);
        LinearLayout content=new LinearLayout(getContext());
        content.setOrientation(VERTICAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(dp(16),dp(5),dp(16),dp(5));
        page.addView(content,new ScrollView.LayoutParams(-1,-2));
        addView(page,new LayoutParams(-1,0,1));
        return content;
    }
    private void home() {
        LinearLayout content=newPage();
        LinearLayout head=row(PAPER);
        head.addView(label("Linux Touch",20,INK,true),new LayoutParams(0,dp(40),1));
        addButton(head,button("About",false,this::about),-2);
        content.addView(head);
        if(!message.isEmpty()) {
            TextView status=label(message,13,last!=null && last.state==DeskTouchSession.State.FAILED?
                    0xffa12422:0xff116553,true);
            status.setPadding(0,dp(6),0,dp(6));
            content.addView(status);
        }
        if(alpine&&direct!=DeskTouchSlot.PAD)card(content,"LBreakoutHD","1.1.9  ·  Alpine Linux  ·  Muted",
                "Tap to select. Slide to steer.",true);
        if(direct!=DeskTouchSlot.GAME)card(content,"Ink pad","Linux ARM64  ·  SDL2",
                "Draw. Tap the arrow to undo.",false);
    }
    private void card(LinearLayout content,String name,String info,String hint,boolean game) {
        LinearLayout r=row(WHITE);
        r.setPadding(dp(12),dp(6),dp(7),dp(6));
        GradientDrawable bg=new GradientDrawable();bg.setColor(WHITE);
        bg.setCornerRadius(dp(9));bg.setStroke(dp(1),0xffdbe4ef);
        r.setBackground(bg);
        LinearLayout text=new LinearLayout(getContext());
        text.setOrientation(VERTICAL);
        text.addView(label(name,16,INK,true));
        TextView desc=label(info,12,BLUE,false);
        desc.setPadding(0,dp(3),0,dp(4));
        text.addView(desc);
        text.addView(label(hint,12,MUTED,false));
        r.addView(text,new LayoutParams(0,-2,1));
        TextView open=button("Open",true,()->{
            if(openWindow!=null)openWindow.accept(DeskTouchSlot.forGame(game).id);
            else start(game);
        });
        open.setContentDescription("Open "+name);
        addButton(r,open,dp(70));
        LayoutParams lp=new LayoutParams(-1,-2);
        lp.topMargin=dp(5);
        content.addView(r,lp);
    }
    private void about() {
        LinearLayout content=newPage();
        content.setGravity(Gravity.TOP);
        LinearLayout controls=row(WHITE);
        controls.setPadding(dp(8),0,dp(8),0);
        navigation=controls;
        addView(controls,indexOfChild(page),new LayoutParams(-1,dp(46)));
        TextView details=label("Loading notices…",13,INK,false);
        details.setTextIsSelectable(true);
        content.addView(details);
        ScrollView expected=page;
        TextView number=label("",12,MUTED,false);
        number.setGravity(Gravity.CENTER);
        class Reader {
            String[] pages;
            TextView previous,next;
            int index;
            void show(int n) {
                if(disposed || page!=expected || pages==null || n<0 || n>=pages.length)return;
                index=n;
                details.setText(pages[index]);
                number.setText((index+1)+" / "+pages.length);
                previous.setEnabled(index>0);
                next.setEnabled(index+1<pages.length);
                previous.setAlpha(previous.isEnabled()?1f:.45f);
                next.setAlpha(next.isEnabled()?1f:.45f);
                expected.scrollTo(0,0);
            }
        }
        Reader reader=new Reader();
        addButton(controls,button("Back",false,this::home),-2);
        controls.addView(number,new LayoutParams(0,-1,1));
        reader.previous=button("Previous",false,()->reader.show(reader.index-1));
        reader.next=button("Next",false,()->reader.show(reader.index+1));
        addButton(controls,reader.previous,-2);
        addButton(controls,reader.next,-2);
        new Thread(()->{
            java.util.ArrayList<String> parts=new java.util.ArrayList<>();
            try(InputStream in=getContext().getAssets().open("wdtouch-NOTICE.txt")) {
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                byte[] data=new byte[4096];
                int n;
                while((n=in.read(data))>0) {
                    if(bytes.size()+n>196608)throw new java.io.IOException();
                    bytes.write(data,0,n);
                }
                String text=new String(bytes.toByteArray(),StandardCharsets.UTF_8);
                for(int start=0;start<text.length();) {
                    int end=Math.min(start+3000,text.length());
                    if(end<text.length()) {
                        int newline=text.lastIndexOf('\n',end-1);
                        if(newline>start+1600)end=newline+1;
                        else if(Character.isHighSurrogate(text.charAt(end-1)))end--;
                    }
                    parts.add(text.substring(start,end));
                    start=end;
                }
            } catch(Exception failure) {parts.clear();}
            if(parts.isEmpty())parts.add("Notices are unavailable in this build.");
            new Handler(Looper.getMainLooper()).post(()->{
                if(!disposed && expected==page) {
                    reader.pages=parts.toArray(new String[0]);
                    reader.show(0);
                }
            });
        },"Linux notices").start();
    }
    private void start(boolean game) {
        if(disposed || session!=null || page==null || !isShown() || (game && !alpine))return;
        removeView(page);page=null;
        afterClose=null;
        title.setText(game?"LBreakoutHD":"Ink pad");
        session=new DeskTouchSession(getContext(),game,launch,this);
        toolbar.setVisibility(VISIBLE);
        stage.setVisibility(VISIBLE);
        surface.show(session);
        updateVisibility();
        update();
        session.start();
    }
    private void update() {
        if(session==null || disposed)return;
        boolean closing=session.input.stopping();
        boolean ready=session.status()==DeskTouchSession.State.RUNNING;
        boolean paused=session.input.manual();
        pause.setText(paused?"Resume":"Pause");
        pause.setEnabled(!closing && (ready || paused));
        pause.setAlpha(pause.isEnabled()?1f:.5f);
        keys.setVisibility(session.game?VISIBLE:GONE);
        keys.setEnabled(ready);
        keys.setAlpha(ready?1f:.5f);
        exit.setEnabled(!closing);
        exit.setText(closing?"Closing…":"Save & exit");
        if(!ready)keyrow.setVisibility(GONE);
        veil.setVisibility(ready?GONE:VISIBLE);
        veil.setText(closing?"Closing Linux…":paused?"Paused  ·  Tap to resume":
                session.status()==DeskTouchSession.State.PAUSED?"Paused":"Opening Linux…");
    }
    private void toggle() {
        if(session==null || session.input.stopping())return;
        surface.cancelFinger();
        session.input.pause(!session.input.manual());
        update();
    }
    private void updateVisibility() {
        if(session==null || disposed)return;
        boolean visible=attached && isShown() && getWindowVisibility()==VISIBLE && focused && !masked;
        if(!visible)surface.cancelFinger();
        session.input.visibility(visible);
        update();
    }
    private void stop(Runnable done) {
        if(disposed)return;
        if(session==null) {if(done!=null)done.run();return;}
        if(done!=null)afterClose=done;
        session.stop();
        surface.cancelFinger();
        update();
    }
    void requestClose(Runnable done) {stop(done);}
    void masked(boolean value) {masked=value;updateVisibility();}
    void movingBetweenFrames(boolean value) {moving=value;if(!moving)masked(false);}
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached=true;focused=hasWindowFocus();updateVisibility();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);focused=focus;updateVisibility();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);updateVisibility();
    }
    @Override protected void onVisibilityChanged(View changed,int visibility) {
        super.onVisibilityChanged(changed,visibility);updateVisibility();
    }
    @Override protected void onDetachedFromWindow() {
        attached=false;
        if(moving)updateVisibility();else dispose();
        super.onDetachedFromWindow();
    }
    @Override public void frame(DeskTouchSession current) {
        if(disposed || current!=session)return;
        if(veil.getVisibility()==VISIBLE && !current.input.manual())update();
        surface.invalidate();
    }
    @Override public void finished(DeskTouchSession current,DeskTouchSession.Result result) {
        if(disposed || current!=session)return;
        last=result;
        session=null;
        surface.show(null);
        android.util.Log.i("DeskLinuxTouch",DeskTouchSlot.forGame(current.game).id+" result="+result.state+
                " step="+result.phase+" exit="+result.exitCode+" firstMs="+result.firstFrameMs+
                " elapsedMs="+result.durationMs+" frames="+result.frames+" restored="+result.restored+
                " committed="+result.committed+" resumable="+result.resumable+" cleaned="+result.cleaned);
        Runnable done=afterClose!=null?afterClose:exitWindow;afterClose=null;
        if(done!=null && result.state==DeskTouchSession.State.CLOSED) {done.run();return;}
        message=result.detail;
        home();
    }
    DeskTouchSession.Result diagnostic() {return last;}
    void dispose() {
        if(disposed)return;
        disposed=true;
        afterClose=null;openWindow=null;exitWindow=null;launchPending=false;
        if(session!=null)session.detach();
        session=null;
        surface.show(null);
    }
}
