package com.winlator.cmod;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.Scanner;

import static com.winlator.cmod.DeskHomeModel.Item;

/**
 * The initial Aero desktop is an Android view tree. No page, polling loop or
 * background preloader is needed to arrange icons, reorder pins or use Start.
 * The first request for window services is delivered by id after both the
 * live file index and the next visual state of the window host are ready.
 */
final class DeskHome extends FrameLayout {
    private static final String TAG="DeskHome";
    private final DeckFragment owner;
    private final SharedPreferences prefs;
    private final float density;
    private final long born=SystemClock.uptimeMillis();
    private final DeskSounds sounds;
    final DeskBackdrop backdrop;
    private DeskArt art;
    private DeskHomeModel model,deferred;
    private DeskHomeGrid grid;
    private DeskHomeStart menu;
    private DeskBarView bar;
    private DeskBarModel barState;
    private DeskWeb host;
    private boolean closed,submitted,borrowed,ready,slim,handedOff;
    private int width,height,keyboardBottom;
    private int oldInputMode=-1;
    private final android.graphics.Rect usable=new android.graphics.Rect();
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener onIme=this::positionSearch;
    private JSONObject pending;
    private TextView notice;
    private View ghost;
    private Item held,selected;
    private int source=-1;
    private long clickTime;
    private float downX,downY;
    private boolean tracking,inMenu,holding,drag,pan,suppressed;
    private final Runnable hold=this::showOptions;
    private final Runnable showWait=()->{
        if(!closed&&host==null&&pending!=null&&notice!=null)notice.setVisibility(VISIBLE);
    };
    private final Runnable startupLimit=()->{
        if(!closed&&!ready)fallback("The full desktop is needed for this workspace.");
    };

    static boolean enabled(Activity activity){
        SharedPreferences p=DeskWorkspace.prefs(activity);
        return p.getBoolean("nativeBar",true)&&!p.getBoolean("customWall",false)&&"aero".equals(p.getString("skin","aero"))
                &&"aero".equals(p.getString("wall","aero"))
                &&activity.getResources().getConfiguration().screenWidthDp>=300;
    }

    /** Runs on the same serialized worker as DeskApps, outside the UI thread. */
    static DeskHomeModel load(Activity a,DeskCatalog catalog){
        try(InputStream in=a.getAssets().open("desktop/desktop.json");
            Scanner sc=new Scanner(in,"UTF-8").useDelimiter("\\A")){
            SharedPreferences p=DeskWorkspace.prefs(a);
            JSONObject manifest=new JSONObject(sc.next());
            DeskStorage storage=new DeskStorage(a);
            JSONObject folder=storage.handle(new JSONObject().put("op","list").put("path","desktop"));
            JSONObject bin=storage.handle(new JSONObject().put("op","trashList"));
            return new DeskHomeModel(manifest,catalog.entries,folder,bin,new JSONArray(p.getString("deskPins","[]")),
                    new JSONObject(p.getString("deskPositions","{}")),new JSONArray(p.getString("taskOrder","[]")),
                    new DeskSettings(a).tray(),DeckEngine.needsBox());
        }catch(Exception|OutOfMemoryError ex){
            Log.w(TAG,"Use the full file view: "+ex.getClass().getSimpleName());
            return null;
        }
    }

    DeskHome(DeckFragment owner){
        super(owner.a());
        this.owner=owner;
        density=getResources().getDisplayMetrics().density;
        prefs=DeskWorkspace.prefs(getContext());
        setBackgroundColor(DeskBackdrop.BASE);
        setFocusableInTouchMode(true);
        sounds=new DeskSounds(getContext());
        backdrop=new DeskBackdrop(getContext(),this::showIfReady);
        addView(backdrop,-1,-1);
        post(()->{if(!closed){backdrop.select("aero");showIfReady();}});
        DeskArt.load(getContext().getApplicationContext().getAssets(),theme->{
            if(closed)return;
            if(theme==null){fallback("Could not decode the desktop theme.");return;}
            art=theme;showIfReady();
        });
        postDelayed(startupLimit,4500);
    }

    DeskSounds takeSounds(){borrowed=true;return sounds;}
    private int dp(float value){return Math.round(value*density);}

    void index(DeskHomeModel next){
        if(closed||submitted)return;
        if(next==null){fallback("Use the full desktop index.");return;}
        if(tracking){deferred=next;return;}
        model=next;
        if(ready){if(menu!=null)menu.update(next);render();}
        else showIfReady();
    }

    private void showIfReady(){
        if(ready||closed||submitted||model==null||art==null||getWidth()<=0||getHeight()<=0)return;
        if(backdrop.failed()){fallback("Wallpaper decode failed.");return;}
        if(!backdrop.select("aero"))return;
        try{
            ready=true;
            removeCallbacks(startupLimit);
            grid=new DeskHomeGrid(getContext(),art,this::click,item->options(item,getWidth()*.5f,getHeight()*.5f));
            bar=new DeskBarView(getContext(),art,this::task);
            addView(grid,-1,-1);addView(bar,new LayoutParams(-1,dp(47),Gravity.BOTTOM));
            render();
            if(submitted)return;
            sounds.play("startup");
            Log.i(TAG,"Native Aero ready in "+(SystemClock.uptimeMillis()-born)+" ms, icons="+model.icons.size()+", tasks="+model.pinned.size());
        }catch(RuntimeException|OutOfMemoryError ex){fallback("Unable to render the native desktop.");}
    }

    private void render(){
        if(closed||handedOff||!ready||width<1||height<1)return;
        int w=Math.round(width/density),h=Math.round(height/density);
        if(w<300||h<200){fallback("Switching to the compact desktop.");return;}
        boolean small=w<440||h<540;
        if(small!=slim&&menu!=null){menu.dismiss();restoreKeyboard();removeView(menu);menu=null;}
        slim=small;
        updateBar();
        if(barState==null||closed)return;
        int bottom=barState.height;
        LayoutParams barLp=(LayoutParams)bar.getLayoutParams();
        if(barLp.height!=bottom){barLp.height=bottom;bar.setLayoutParams(barLp);}
        LayoutParams gridLp=new LayoutParams(-1,-1);
        gridLp.setMargins(dp(5),dp(7),dp(5),bottom+dp(7));grid.setLayoutParams(gridLp);
        grid.arrange(model,width-dp(10),height-bottom-dp(14),barState.compact);
        if(menu!=null)menu.setLayoutParams(menuBounds());
    }
    private void watchKeyboard(){
        if(oldInputMode!=-1)return;
        android.view.Window w=owner.a().getWindow();
        oldInputMode=w.getAttributes().softInputMode;
        w.setSoftInputMode((oldInputMode&~android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
                |android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        getViewTreeObserver().addOnGlobalLayoutListener(onIme);
        requestApplyInsets();
    }
    private void restoreKeyboard(){
        if(oldInputMode==-1)return;
        if(getViewTreeObserver().isAlive())getViewTreeObserver().removeOnGlobalLayoutListener(onIme);
        if(owner.isAdded())owner.a().getWindow().setSoftInputMode(oldInputMode);
        oldInputMode=-1;keyboardBottom=0;
    }
    @Override public android.view.WindowInsets onApplyWindowInsets(android.view.WindowInsets insets){
        if(menuOpen())post(this::positionSearch);
        return super.onApplyWindowInsets(insets);
    }
    private void positionSearch(){
        if(!menuOpen()||closed||oldInputMode<0)return;
        int lower=0;
        android.view.WindowInsets insets=getRootWindowInsets();
        if(insets!=null&&android.os.Build.VERSION.SDK_INT>=30)
            lower=insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
        if(lower==0){
            getWindowVisibleDisplayFrame(usable);
            int obscured=getRootView().getHeight()-usable.bottom;
            if(obscured>dp(95))lower=obscured;
        }
        if(keyboardBottom!=lower){
            keyboardBottom=lower;menu.setLayoutParams(menuBounds());
        }
    }
    private LayoutParams menuBounds(){
        int bottom=Math.max(barState.height-dp(1),keyboardBottom+dp(3));
        LayoutParams lp=new LayoutParams(Math.min(width-dp(4),dp(446)),
                Math.max(dp(115),Math.min(height-bottom-dp(10),dp(486))),
                Gravity.START|Gravity.BOTTOM);
        lp.leftMargin=dp(2);lp.bottomMargin=bottom;return lp;
    }
    private boolean menuOpen(){return menu!=null&&menu.getVisibility()==VISIBLE;}
    private void updateBar(){
        try{
            barState=model.bar(density,Math.round(width/density),Math.round(height/density),menuOpen());
            bar.render(barState);
        }catch(JSONException ex){fallback("Use the full taskbar.");}
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        width=w;height=h;
        if(w<=0||h<=0||closed)return;
        if(tracking)stop(true);
        // Let the current layout pass finish before changing the child list.
        post(()->{if(!closed&&getWidth()==w&&getHeight()==h){if(!ready)showIfReady();else render();}});
    }
    private void toggleStart(){
        if(menuOpen()){closeMenu();return;}
        if(menu==null){
            menu=new DeskHomeStart(getContext(),art,model,slim,this::open);
            addView(menu,menuBounds());
        }
        grid.select(null);selected=null;
        watchKeyboard();menu.setLayoutParams(menuBounds());menu.showMenu();sounds.play("menu");updateBar();
    }
    private void closeMenu(){
        if(!menuOpen())return;
        menu.dismiss();restoreKeyboard();requestFocus();updateBar();
    }
    private void task(int rev,String command,int index,int value){
        if(closed||model==null||rev!=model.revision||handedOff)return;
        if("start".equals(command)){toggleStart();return;}
        closeMenu();
        switch(command){
            case "move":{
                String data=model.reorder(index,value);
                if(data!=null){prefs.edit().putString("taskOrder",data).apply();updateBar();}
                break;
            }
            case "peek":grid.select(null);selected=null;break;
            case "task":if(index>=0&&index<model.pinned.size())open(model.pinned.get(index).id);break;
            case "time":open("clock");break;
            case "volume":open("volume");break;
            case "net":open("wifi");break;
            case "more":open("panel");break;
        }
    }
    private void click(Item item){
        if(item==null){selected=null;grid.select(null);return;}
        long now=SystemClock.uptimeMillis();
        if(item.file&&(selected!=item||now-clickTime>=650)){
            selected=item;clickTime=now;grid.select(item);return;
        }
        selected=null;grid.select(item);open(item.id);
    }
    private JSONObject command(String kind,Item item,Item to) throws JSONException{
        return new JSONObject().put("kind",kind).put("id",item==null?"":item.id)
            .put("version",item==null?"":item.version).put("to",to==null?"":to.id)
            .put("targetVersion",to==null?"":to.version);
    }
    private void open(String id){
        closeMenu();
        try{
            Item item=model.items.get(id);
            if(item==null&&!"volume".equals(id)&&!"wifi".equals(id))return;
            submit(command("open",item,null).put("id",id),item==null?"Control Panel":item.title);
        }catch(JSONException e){failure();}
    }
    private void options(Item item,float x,float y){
        try{submit(command("menu",item,null).put("x",x/density).put("y",y/density),"Options");}
        catch(JSONException e){failure();}
    }
    private void fallback(String why){
        if(closed||submitted)return;
        Log.i(TAG,why);submit(new JSONObject(),"Desktop");
    }
    private void failure(){
        if(!closed && getContext() instanceof Activity)
            DeskPrompt.message((Activity)getContext(),"Desktop","This item is no longer available.");
    }

    // Preparation is demand-driven. The live WebView is inserted beneath this
    // view. The pending action stays cancellable, without replacing the screen.
    private void submit(JSONObject request,String title){
        if(closed)return;
        if(submitted&&pending!=null&&!holding&&!drag)return;
        pending=request;
        if(host!=null){deliver();return;}
        if(notice==null){
            notice=new TextView(getContext());
            notice.setTextColor(Color.WHITE);notice.setGravity(Gravity.CENTER);notice.setMaxLines(1);
            notice.setEllipsize(android.text.TextUtils.TruncateAt.END);
            notice.setTextSize(TypedValue.COMPLEX_UNIT_PX,dp(13));
            notice.setPadding(dp(13),0,dp(13),0);notice.setElevation(dp(10));
            GradientDrawable background=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xf737638b,0xf5153558});
            background.setCornerRadius(dp(4));background.setStroke(dp(1),0xbbadccdf);notice.setBackground(background);
            LayoutParams lp=new LayoutParams(-2,dp(37),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin=dp(5);notice.setVisibility(GONE);addView(notice,lp);
            notice.setOnClickListener(v->cancel());
        }
        notice.setText(title+"    ·    Cancel");
        notice.setContentDescription("Cancel opening "+title);
        removeCallbacks(showWait);postDelayed(showWait,650);
        if(!submitted){
            submitted=true;
            removeCallbacks(startupLimit);
            owner.windows(this);
        }
    }
    private void cancel(){
        pending=null;
        if(notice!=null)notice.setVisibility(GONE);
        if(grid!=null)grid.select(null);
    }
    boolean back(){
        if(closed)return false;
        if(menuOpen()){closeMenu();return true;}
        if(tracking){stop(true);return true;}
        if(pending!=null){cancel();return true;}
        return false;
    }
    void prepared(DeskWeb web){
        if(closed)return;
        host=web;
        if(notice!=null)notice.setVisibility(GONE);
        deliver();
    }
    private void deliver(){
        if(closed||host==null)return;
        if(tracking&&!holding)return;
        JSONObject event=pending;pending=null;
        if(tracking){
            // Keep capture on the original Android target until UP or CANCEL.
            // A move after the menu appears can still promote to a drag.
            handedOff=true;
            backdrop.setDesktopVisible(false);
            setBackgroundColor(Color.TRANSPARENT);
            if(grid!=null)grid.setAlpha(0f);
            if(bar!=null)bar.setAlpha(0f);
            if(menu!=null)menu.setAlpha(0f);
        }else{
            owner.finishHome(this);
        }
        if(event!=null&&event.has("kind"))host.fromHome(event);
    }

    private void showOptions(){
        if(!tracking||pan||drag||closed)return;
        holding=true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if(inMenu)closeMenu();
        options(held,downX,downY);
    }
    private void beginDrag(){
        removeCallbacks(hold);drag=true;
        if(inMenu)closeMenu();
        if(holding){
            cancel();
            if(handedOff&&host!=null)host.dismissHomeMenu();
        }
        ghost=grid.icon(held);ghost.setAlpha(.9f);ghost.setElevation(dp(16));
        addView(ghost,new LayoutParams(dp(barState.compact?71:90),dp(barState.compact?73:89)));
    }
    private void drop(float x,float y,boolean copy){
        if(y<0||y>=height-barState.height||x<0||x>=width||held==null)return;
        int slot=grid.slot(x,y);
        if(slot<0)return;
        Item under=grid.at(slot),to=under!=null&&under.target()?under:null;
        if(!inMenu&&source==slot)return;
        try{
            if(inMenu||to!=null&&!"homefolder".equals(to.id)){
                submit(command(inMenu?"link":"drop",held,to).put("slot",slot).put("copy",copy),
                        inMenu?"Shortcut":"File operation");
            }else{
                model.move(grid.order(),source,slot);
                String positions=model.positions.toString();
                if(positions.length()<24000)prefs.edit().putString("deskPositions",positions).apply();
                if(host!=null)host.state();
                else if(!submitted)render();
            }
        }catch(JSONException e){failure();}
    }
    private void stop(boolean cancelled){
        removeCallbacks(hold);
        if(ghost!=null){removeView(ghost);ghost=null;}
        if(cancelled&&holding){
            cancel();if(host!=null)host.dismissHomeMenu();
        }
        tracking=false;inMenu=false;holding=false;drag=false;pan=false;
        held=null;source=-1;
        if(host!=null&&!closed){deliver();return;}
        if(deferred!=null){DeskHomeModel next=deferred;deferred=null;if(!submitted)index(next);}
    }
    private boolean inside(View view,float x,float y){
        return view!=null&&view.getVisibility()==VISIBLE&&x>=view.getLeft()&&x<view.getRight()
                &&y>=view.getTop()&&y<view.getBottom();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        float x=e.getX(),y=e.getY();
        if(!ready||closed)return super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_DOWN){
            suppressed=false;
            if(tracking)stop(true);
            if(inside(notice,x,y)||inside(bar,x,y))return super.dispatchTouchEvent(e);
            if(menuOpen()){
                if(!inside(menu,x,y)){closeMenu();suppressed=true;return true;}
                held=menu.hit(e.getRawX(),e.getRawY());
                if(held==null)return super.dispatchTouchEvent(e);
                inMenu=true;
            }else{
                if(pending!=null){suppressed=true;return true;}
                source=grid.slot(x,y);held=grid.at(source);
                grid.select(held);grid.panFromHere();
            }
            tracking=true;downX=x;downY=y;
            if((e.getButtonState()&MotionEvent.BUTTON_SECONDARY)!=0){showOptions();return true;}
            postDelayed(hold,held==null?630:475);
            if(inMenu)super.dispatchTouchEvent(e);
            return true;
        }
        if(suppressed)return true;
        if(!tracking)return super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
            if(inMenu&&!holding)cancelListTouch(e);
            stop(true);suppressed=true;return true;
        }
        float dx=x-downX,dy=y-downY;
        if(action==MotionEvent.ACTION_MOVE){
            if(!drag&&!pan&&Math.hypot(dx,dy)>=dp(9)){
                removeCallbacks(hold);
                if(inMenu&&!holding){
                    // Give vertical swipes straight back to ListView.
                    tracking=false;inMenu=false;held=null;
                    return super.dispatchTouchEvent(e);
                }
                if(held==null||(!holding&&grid.canPan()&&Math.abs(dx)>Math.abs(dy)*1.3f)){
                    pan=true;grid.select(null);
                }else beginDrag();
            }
            if(drag&&ghost!=null){
                ghost.setX(x-dp(barState.compact?36:45));ghost.setY(y-dp(barState.compact?22:31));
                grid.select(grid.at(grid.slot(x,y)));
            }else if(pan)grid.panBy(dx);
            else if(inMenu&&!holding)super.dispatchTouchEvent(e);
            return true;
        }
        if(action==MotionEvent.ACTION_UP){
            if(drag){drop(x,y,(e.getMetaState()&KeyEvent.META_CTRL_ON)!=0);grid.select(null);}
            else if(!holding&&!pan){
                if(inMenu)super.dispatchTouchEvent(e);
                else if(Math.hypot(dx,dy)<dp(9))click(held);
            }
            stop(false);return true;
        }
        return true;
    }
    private void cancelListTouch(MotionEvent original){
        MotionEvent cancel=MotionEvent.obtain(original);
        cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
    }
    @Override public boolean onKeyUp(int code,KeyEvent event){
        if(code==KeyEvent.KEYCODE_ESCAPE){back();return true;}
        if(code==KeyEvent.KEYCODE_MENU&&ready){toggleStart();return true;}
        return super.onKeyUp(code,event);
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(!focus&&tracking)stop(true);
    }
    void close(){
        if(closed)return;
        closed=true;
        removeCallbacks(startupLimit);removeCallbacks(showWait);removeCallbacks(hold);
        if(menu!=null)menu.dismiss();
        restoreKeyboard();backdrop.dispose();
        if(!borrowed)sounds.release();
    }
}
