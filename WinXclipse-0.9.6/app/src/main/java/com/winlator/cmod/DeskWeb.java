package com.winlator.cmod;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.webkit.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** Shared offline desktop for the launcher and a running Wine window.
 * No remote page is ever loaded in this privileged WebView. */
@SuppressWarnings("SetJavaScriptEnabled")
final class DeskWeb extends WebView {
    private static final String ORIGIN="https://desktop.windeck.invalid/";
    final DeskBackdrop backdrop;
    final DeskMotion preview;
    final DeskBar bar;
    private final DeskPanels panels;
    private final DeskAppIcons appIcons;
    private int playRequest;
    private long spaceVersion;
    private void play(boolean open){
        final int ticket=open?++playRequest:playRequest;
        final Activity owner=activity;
        DeskWorkers.ANDROID_INDEX.execute(()->{
            DeskPlayRoute route=DeskPlay.check(owner);
            post(()->{
                if(disposed||activity!=owner||ticket!=playRequest)return;
                DeskSpaceLease link=DeskStream.spaces;
                int slot=link.index();
                boolean linked=slot>=0,chosen=link.preferred();
                DeskPlayRoute.Target target=route.choose(linked,chosen);
                JSONObject status=DeskPlay.describe(route,linked,chosen);
                try{status.put("instance",slot).put("folders",link.hasFiles()).put("programs",link.apps().size());}catch(JSONException ignored){}
                android.util.Log.i("DeskPlay","Store="+route.store+" GMS="+route.services+" GSF="+route.framework
                        +" sameSigner="+route.paired+" route="+target+" linked="+linked);
                send("playStatus",status);
                long version=link.version();
                if(spaceVersion!=version){spaceVersion=version;action("androidApps","");}
                if(!open)return;
                if(target==DeskPlayRoute.Target.ANDROID_SPACE)launchIndependent(slot,link.find(DeskPlay.STORE));
                else if(target==DeskPlayRoute.Target.TABLET)launchListedAndroid(DeskPlay.STORE);
                else send("spaceSetup",0);
            });
        });
    }
    private void launchIndependent(int slot,DeskSpaceLease.App app){
        if(disposed||getParent()==null||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        if(app==null){send("spaceSetup",0);message("Connect Android Space and refresh its app list.");return;}
        final String key=app.entry;
        if(!androidWindows.containsKey(key)){
            if(androidWindows.size()>=3){message("Close one Android window before opening another.");return;}
            DeskSpaceLease.Ticket ticket=DeskStream.spaces.open(slot,app);
            if(ticket==null){send("spaceSetup",0);message("Reconnect the independent Android session.");return;}
            DeskAndroidWindow window=new DeskAndroidWindow(getContext(),key,error->{
                closeAndroid(key);
                send("androidError",new JSONArray().put(key).put(error));
                play(false);
            },angle->send("androidRotation",new JSONArray().put(key).put(angle)),ticket);
            androidWindows.put(key,window);
            window.attach((android.view.ViewGroup)getParent());
        }
        JSONObject row=new JSONObject();
        try{row.put("pkg",key).put("name",app.label);}catch(JSONException ignored){}
        send("androidWindow",row);
    }
    private final DeskIosRuntime iosRuntime;
    void iosWindow(String key,String name,int w,int h,int seq){
        send("iosWindow",new JSONArray().put(key).put(name).put(w).put(h).put(seq));
    }
    Activity ownerActivity(){return activity;}
    void panelAction(String action,String id){send(action,id);}
    void showShare(com.winlator.cmod.space.SpaceBridge.Area area){
        switch(area){
            case C:send("shareFolder","system/users/xuser/Documents/WinDeck Share");break;
            case D:send("shareFolder","library/WinDeck Share");break;
            case DEVICE:send("shareFolder","shared/Download/WinDeck");break;
            default:break;
        }
    }
    void saveTool(String name,String mime,byte[] data){
        if(disposed)return;
        DeskStorage dest=storage;
        DeskWorkers.FILES.execute(()->{
            try{
                String saved=dest.saveToolResult(name,mime,data);
                post(()->{if(!disposed){message("Saved "+saved+" to Downloads.");downloadsChanged();send("diskChanged",0);}});
            }catch(Exception e){post(()->{if(!disposed)message("Could not save a copy to Downloads.");});}
        });
    }
    private DeckFragment page;
    private volatile DeskHost host;
    private Activity activity;
    // Only a pending launch owns a hand-off token. The main and Wine activities
    // run in the same process and move one live desktop between their frames.
    private static java.lang.ref.WeakReference<DeskWeb> pendingWeb;
    private String handoff;
    private DeckFragment homePage;
    private android.view.ViewGroup homeFrame;
    private DeskTransition transition;
    void offer(Intent launch,Runnable ready){
        handoff=UUID.randomUUID().toString();
        pendingWeb=new java.lang.ref.WeakReference<>(this);
        launch.putExtra("deckHandoff",handoff).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        transition=new DeskTransition();
        transition.capture(this,activity,ready);
    }
    private void bind(Activity owner){
        activity=owner;
        ((MutableContextWrapper)getContext()).setBaseContext(owner);
        settings=new DeskSettings(owner);
        storage=new DeskStorage(owner);
        watchSource=storage::watchFolder;
        if(browser!=null)browser.useActivity(owner);
    }
    private final Map<String,GuestPane> guests=new HashMap<>();
    // Keep a still for the desktop only when a native view loses focus.
    // The page supplies z-order and clipping. A moving window uses DeskMotion,
    // never this background image. No persistent files or periodic redraws.
    private final Map<String,String> pendingFrames=new HashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String,byte[]> parkedFrames=new java.util.concurrent.ConcurrentHashMap<>();
    final DeskFrameQueue frameJobs=new DeskFrameQueue();
    void forgetFrame(String id){
        frameJobs.cancel("park:"+id);
        String old=pendingFrames.remove(id);
        if(old!=null)parkedFrames.remove(old);
    }
    void park(String id, android.graphics.Bitmap still, boolean ownsCopy){
        if(still==null)return;
        if(disposed){if(ownsCopy)still.recycle();return;}
        forgetFrame(id);
        String token=UUID.randomUUID().toString();
        pendingFrames.put(id,token);
        frameJobs.submit("park:"+id,still,ownsCopy,false,data->{
            if(disposed||!token.equals(pendingFrames.get(id)))return;
            // WebView consumes these once. Bound the backlog if a page stops requesting images.
            long total=data.length;
            for(byte[] pending:parkedFrames.values())total+=pending.length;
            if(total>DeskFrameQueue.MAX_BYTES)return;
            parkedFrames.put(token,data);
            send("parked",new JSONArray().put(id).put(token));
        });
    }
    private void stopGuest(String id){
        forgetFrame("isolated:"+id);
        GuestPane p=guests.remove(id);
        if(p!=null)p.close();
    }
    private void openGuest(GuestApps entry){
        if(disposed||activity.isFinishing()||activity.isDestroyed())return;
        if(!guests.containsKey(entry.key)){
            if(guests.size()>=3){message("Close a WinDeck APK window first.");return;}
            GuestPane pane=new GuestPane(getContext(),entry,reason->{
                forgetFrame("isolated:"+entry.key);
                guests.remove(entry.key);
                send("guestError",new JSONArray().put(entry.key).put(reason));
            });
            guests.put(entry.key,pane);
            send("guestOpen",new JSONArray().put(entry.key).put(entry.name));
            pane.start();
        }else send("guestOpen",new JSONArray().put(entry.key).put(entry.name));
    }
    private volatile DeskFrameQueue.Image androidStill;
    private volatile int androidSequence;
    private DeskAndroidWindow movingAndroid;
    /** Finish only this instance. A reopened package can reuse its name, never the old view. */
    private void finishAndroidMotion(DeskAndroidWindow owner,boolean unhold){
        if(owner==null||owner!=movingAndroid)return;
        int seq=androidSequence;
        androidStill=null;movingAndroid=null;androidSequence=0;
        frameJobs.cancel("android:move");
        preview.finish(seq);
        if(unhold)owner.hold(false);
    }
    private final Map<String,DeskAndroidWindow> androidWindows=new HashMap<>();
    private void closeAndroid(String pkg){
        forgetFrame("native:"+pkg);
        DeskAndroidWindow window=androidWindows.remove(pkg);
        if(window!=null){finishAndroidMotion(window,false);window.release();}
    }
    private boolean waitingForGameData(String pkg){
        if(!com.winlator.cmod.aexe.AndroidObb.pending(activity,pkg))return false;
        message("Game data is not ready. Wait for verification or reopen the original download.");
        return true;
    }
    private void launchAndroid(String pkg){launchAndroid(pkg,false);}
    private void launchAndroid(String pkg,boolean explicit){
        if(pkg==null||pkg.isEmpty())return;
        if(pkg.startsWith(DeskGoogleApp.PREFIX)){
            launchIndependent(DeskStream.spaces.index(),DeskStream.spaces.resolve(pkg));return;
        }
        if(waitingForGameData(pkg))return;
        if(DeskPlay.STORE.equals(pkg)){
            if(explicit)launchIndependent(DeskStream.spaces.index(),DeskStream.spaces.find(pkg));
            else play(true);
            return;
        }
        launchListedAndroid(pkg,explicit);
    }
    private void launchListedAndroid(String pkg){launchListedAndroid(pkg,false);}
    private void launchListedAndroid(String pkg,boolean explicit){
        if(disposed||pkg==null||getParent()==null||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        Activity owner=activity;
        if(pkg.startsWith(GuestApps.PREFIX)){
            DeskWorkers.ANDROID.execute(()->{
                try{GuestApps g=GuestApps.get(owner,pkg);post(()->openGuest(g));}
                catch(Exception e){post(()->message("This WinDeck APK is not available."));}
            });return;
        }
        DeskWorkers.ANDROID.execute(()->{
            // Re-check just the requested launcher, without re-indexing every icon.
            JSONArray apps=DeskAndroid.apps(owner,pkg);
            for(int i=0;i<apps.length();i++){
                JSONObject row=apps.optJSONObject(i);
                if(row==null||!pkg.equals(row.optString("pkg")))continue;
                DeskGoogleApp match=DeskGoogleApp.check(owner,pkg,explicit,DeskStream.spaces);
                post(()->{
                    if(disposed||getParent()==null||activity!=owner)return;
                    if(match==null){message("The Android app changed. Refresh Android Apps.");return;}
                    switch(match.target){
                        case SPACE:launchIndependent(DeskStream.spaces.index(),match.app);return;
                        case UNLINKED:send("spaceSetup",0);
                            message("Connect Android Space to open this app with Google services.");return;
                        case MISMATCH:message("The app in Android Space has a different signing identity.");return;
                        case MISSING:send("spaceSetup",0);
                            message("Install the same app in Android Space, then refresh Android Apps.");return;
                        default:break;
                    }
                    if(!androidWindows.containsKey(pkg)){
                        if(androidWindows.size()>=3){message("Close one Android window before opening another.");return;}
                        DeskAndroidWindow win=new DeskAndroidWindow(getContext(),pkg,error->{
                            closeAndroid(pkg);
                            send("androidError",new JSONArray().put(pkg).put(error));
                        },angle->send("androidRotation",new JSONArray().put(pkg).put(angle)));
                        androidWindows.put(pkg,win);win.attach((android.view.ViewGroup)getParent());
                    }
                    send("androidWindow",row);
                    int angle=androidWindows.get(pkg).orientation();
                    if(angle!=0)send("androidRotation",new JSONArray().put(pkg).put(angle));
                });
                return;
            }
            post(()->{if(!disposed)message("This Android app is unavailable.");});
        });
    }
    private void attach(android.view.ViewGroup frame){
        finishAndroidMotion(movingAndroid,true);
        if(getParent() instanceof DeskSurface)((DeskSurface)getParent()).releaseWeb(this);
        preview.reset();
        if(getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)getParent()).removeView(this);
        frame.addView(this,-1,-1);backdrop.attachBelow(this);bar.moved();
        for(GuestPane pane:guests.values()){
            if(pane.getParent()!=null)((android.view.ViewGroup)pane.getParent()).removeView(pane);
            pane.setVisibility(INVISIBLE);
        }
        panels.attachTo(frame);
        post(()->send("guestLayout",0));
        for(DeskAndroidWindow win:androidWindows.values())win.attach(frame);
        if(browser!=null){
            if(browser.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)browser.getParent()).removeView(browser);
            browser.setVisibility(GONE);browserTop=false;
            frame.addView(browser,new android.widget.FrameLayout.LayoutParams(1,1));
        }
    }
    static DeskWeb attachTo(DeskHost target){
        DeskWeb w=pendingWeb==null?null:pendingWeb.get();
        String token=target.activity.getIntent().getStringExtra("deckHandoff");
        if(w==null||token==null||!token.equals(w.handoff)||w.disposed||w.page==null||!(w.getParent() instanceof android.view.ViewGroup)){
            DeskWeb fresh=new DeskWeb(target.activity,target);target.addView(fresh,-1,-1);fresh.backdrop.attachBelow(fresh);return fresh;
        }
        pendingWeb=null;w.handoff=null;
        w.homePage=w.page;w.page=null;w.homeFrame=(android.view.ViewGroup)w.getParent();
        w.host=target;w.bind(target.activity);w.attach(target);
        if(w.transition!=null){w.transition.transfer(w,w.homeFrame,target);w.transition=null;}
        android.util.Log.i("WinDeck","Desktop attached "+System.identityHashCode(w));
        w.post(()->{if(w.host==target){
            if(w.cancelledHandoff)target.activity.cancelDeckStart();
            else{w.state();w.send("session",true);}
        }});
        return w;
    }
    void abandonHome(){homePage=null;homeFrame=null;}
    boolean borrowed(){return host!=null;}
    boolean returnHome(DeskHost from){
        if(host!=from)return true;
        if(homePage==null||homeFrame==null||!homePage.isAdded()||homePage.a().isDestroyed()||homePage.a().isFinishing())return false;
        page=homePage;host=null;bind(page.a());attach(homeFrame);abandonHome();
        android.util.Log.i("WinDeck","Desktop returned "+System.identityHashCode(this));
        onResume();resetLaunch();state();return true;
    }
    private final DeskSounds sounds;
    private final DeskBattery battery;
    private final DeskDirectoryWatch diskWatch;
    private DeskDirectoryWatch.Directory watchSource;
    private void watchVisibility(boolean shown){
        if(battery!=null)battery.visible(shown&&!disposed);
        if(diskWatch!=null)diskWatch.visible(shown&&!disposed?watchSource:null);
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        watchVisibility(getWindowVisibility()==VISIBLE);
    }
    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        watchVisibility(visibility==VISIBLE&&isAttachedToWindow());
    }
    @Override protected void onDetachedFromWindow(){
        watchVisibility(false);
        super.onDetachedFromWindow();
    }
    private volatile DeskMedia media;
    private volatile DeskLab lab;
    void labEvent(JSONObject data){send("lab",data);}
    void mediaEvent(JSONObject msg){send("media",msg);}
    private boolean loaded,disposed,startingFromHome,landingQueued;
    private final Runnable landingLimit=this::revealHome;
    void fromHome(JSONObject action){send("fromHome",action);}
    void dismissHomeMenu(){
        try{fromHome(new JSONObject().put("kind","dismiss"));}catch(JSONException ignored){}
    }
    private void homeIndexed(){
        if(!loaded||disposed||!startingFromHome||landingQueued)return;
        landingQueued=true;
        postVisualStateCallback(1L,new WebView.VisualStateCallback(){
            @Override public void onComplete(long id){revealHome();}
        });
    }
    private void revealHome(){
        if(!loaded||disposed||!startingFromHome||page==null)return;
        startingFromHome=false;
        removeCallbacks(landingLimit);
        page.prepared(this);
    }
    private String pending="";
    private final Map<String,String> paths=new LinkedHashMap<>();
    private JSONArray entries=new JSONArray();
    private final Map<String,String> system=new HashMap<>();
    DeskWeb(Context c,DeckFragment owner){this(c,owner,null,null);}
    DeskWeb(Context c,DeskHost host){this(c,null,host,null);}
    DeskWeb(Context c,DeckFragment owner,DeskHome landing){this(c,owner,null,landing);}
    private DeskWeb(Context c,DeckFragment owner,DeskHost host,DeskHome landing){
        super(new MutableContextWrapper(c));this.page=owner;this.host=host;activity=(Activity)c;
        if(host!=null)launches.starting(activity.getIntent().getStringExtra("deckTarget"));
        startingFromHome=landing!=null;
        sounds=landing==null?new DeskSounds(activity):landing.takeSounds();
        sounds.onSourceChanged(this::soundSettings);
        battery=new DeskBattery(c,value->send("battery",value));
        settings=new DeskSettings(activity);storage=new DeskStorage(activity);
        watchSource=storage::watchFolder;
        diskWatch=new DeskDirectoryWatch((desktop,route)->
                send("folderChanged",new JSONArray().put(desktop).put(route)));
        preview=new DeskMotion(this);
        bar=new DeskBar(this);
        panels=new DeskPanels(this);
        iosRuntime=new DeskIosRuntime(this,panels);
        appIcons=new DeskAppIcons(c);
        com.winlator.cmod.aexe.AexeCatalog.watch(this,this::aexeChanged);
        backdrop=new DeskBackdrop(getContext(),this::wallReady);
        if(landing!=null)backdrop.inherit(landing.backdrop);
        setBackgroundColor(DeskBackdrop.BASE);
        setVerticalScrollBarEnabled(false);setHorizontalScrollBarEnabled(false);
        WebSettings s=getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(false);
        // Only bundled muted wallpaper loops. This isolated web view cannot load remote pages.
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowContentAccess(false);s.setAllowFileAccess(false);s.setBlockNetworkLoads(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);s.setSupportMultipleWindows(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);s.setTextZoom(100);
        system.put("notepad","C:/windows/system32/notepad.exe");
        system.put("winefile","C:/windows/system32/winefile.exe");
        system.put("taskmgr","C:/windows/system32/taskmgr.exe");
        system.put("winecfg","C:/windows/system32/winecfg.exe");
        system.put("fifteen","Puzzles/Fifteen.exe");system.put("mines","Puzzles/Mines.exe");
        system.put("orbit","Bench/Orbit.exe");system.put("shader","Bench/D3D11.exe");
        setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){
                String url=r.getUrl().toString();
                if(url.startsWith(ORIGIN)){
                    String f=url.substring(ORIGIN.length());
                    if(f.startsWith("mac/")||f.startsWith("wallpapers/")||f.startsWith("win11/")){
                        WebResourceResponse asset=DeskThemeAssets.serve(activity.getAssets(),f,r);
                        if(asset!=null)return asset;
                    }
                    if(f.startsWith("appicon/")){
                        String pkg=f.substring(8);
                        if(pkg.startsWith(DeskGoogleApp.PREFIX)){
                            DeskSpaceLease.App app=DeskStream.spaces.resolve(pkg);
                            if(app!=null&&app.icon.length!=0)return new WebResourceResponse("image/webp",null,new ByteArrayInputStream(app.icon));
                        }
                        byte[] raw=appIcons.load(pkg);
                        if(raw!=null)return new WebResourceResponse("image/png",null,new ByteArrayInputStream(raw));
                        try{return new WebResourceResponse("image/png",null,activity.getAssets().open("desktop/icons/app.png"));}
                        catch(IOException ignored){}
                    }
                    if(f.startsWith("parked/")){
                        byte[] bytes=parkedFrames.remove(f.substring(7));
                        return new WebResourceResponse("image/png",null,200,"OK",
                            Collections.singletonMap("Cache-Control","no-store"),
                            new ByteArrayInputStream(bytes==null?new byte[0]:bytes));
                    }
                    if(f.startsWith("labframe/")){
                        DeskLab current=lab;
                        byte[] bytes=current==null?null:current.frame(f);
                        return new WebResourceResponse("image/png",null,new ByteArrayInputStream(bytes==null?new byte[0]:bytes));
                    }
                    if(f.startsWith("photo/")){
                        DeskMedia viewer=media;
                        byte[] bytes=viewer==null?null:viewer.get(f);
                        return new WebResourceResponse("image/png",null,new ByteArrayInputStream(bytes==null?new byte[0]:bytes));
                    }
                    DeskHost renderer=DeskWeb.this.host;
                    if(f.matches("still/[0-9]{1,9}")){
                        int seq=Integer.parseInt(f.substring(6));
                        byte[] androidImage=DeskFrameQueue.Image.read(androidStill,seq);
                        if(androidImage!=null)return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(androidImage));
                        if(renderer==null)return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(new byte[0]));
                        byte[] image=renderer.motionFrame(Integer.parseInt(f.substring(6)));
                        if(image!=null)return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(image));
                    }
                    if(renderer!=null&&f.matches("preview/[0-9]{1,10}/[0-9]+")){
                        try{
                            byte[] bytes=renderer.imageFor(Integer.parseInt(f.split("/")[1]));
                            if(bytes!=null)return new WebResourceResponse("image/png",null,new ByteArrayInputStream(bytes));
                        }catch(NumberFormatException ignored){}
                    }
                    if(f.matches("(?:(?:icons|bevel|xp|xp/(?:95|98|2000))/[a-zA-Z0-9_-]+[.]png|xp/[a-zA-Z0-9_-]+[.]jpg|aero[.]jpg)")){
                        try{return new WebResourceResponse(f.endsWith("png")?"image/png":"image/jpeg",null,activity.getAssets().open("desktop/"+f));}catch(IOException ignored){}
                    }
                    if(f.matches("(?:(?:icons|xp)/)?[a-z0-9_-]+\\.(?:css|js|json|html|svg)")){
                        String mime=f.endsWith(".svg")?"image/svg+xml":f.endsWith(".js")?"text/javascript":
                                f.endsWith(".css")?"text/css":f.endsWith(".json")?"application/json":"text/html";
                        try{
                            return new WebResourceResponse(mime,"utf-8",activity.getAssets().open("desktop/"+f));
                        }catch(IOException ignored){}
                    }
                }
                return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageStarted(WebView w,String url,android.graphics.Bitmap favicon){
                decision.clear();
            }
            @Override public void onPageFinished(WebView w,String url){
                if(disposed||!url.equals(ORIGIN+"index.html"))return;
                if(!loaded&&page!=null&&!startingFromHome)sounds.play("startup");
                if(startingFromHome)postDelayed(landingLimit,3500);
                loaded=true; state(); send("library",entries); if(!pending.isEmpty())status(pending);
                aexeDirty=true;
                postDelayed(()->{if(aexeDirty)aexeChanged();},1200);
            }
        });
        setWebChromeClient(new WebChromeClient(){
            @Override public boolean onConsoleMessage(ConsoleMessage msg){
                if(msg.messageLevel()==ConsoleMessage.MessageLevel.ERROR)android.util.Log.e("DeskWeb",msg.sourceId()+":"+msg.lineNumber()+" "+msg.message());
                return true;
            }
        });
        addJavascriptInterface(new Bridge(),"Desk");
        loadUrl(ORIGIN+"index.html");
        if(host!=null)DeskWorkers.CATALOG.execute(()->{
            DeskApps items=new DeskApps(activity);
            post(()->{if(!disposed)catalog(items);});
        });
    }
    private void send(String function,Object arg){
        if(loaded&&!disposed)evaluateJavascript("window.shell&&shell."+function+"("+
            (arg instanceof String?JSONObject.quote((String)arg):String.valueOf(arg))+")",null);
    }
    void barReady(int seq,boolean ok){send("barReady",new JSONArray().put(seq).put(ok));}
    void barCommand(int revision,String command,int index,int value){
        send("barEvent",new JSONArray().put(revision).put(command).put(index).put(value));
    }
    private void wallReady(){
        if(disposed||!loaded)return;
        String wall=DeskWorkspace.prefs(activity).getString("wall","aero");
        boolean nativeWall=backdrop.select(wall);
        setBackgroundColor(nativeWall?Color.TRANSPARENT:DeskBackdrop.BASE);
        send("wallReady",new JSONArray().put(nativeWall).put(backdrop.failed()));
    }
    void nativeReady(int seq){if(host!=null)host.onNativePreview(seq);send("nativeReady",seq);}
    void motionReady(int seq){send("motionReady",seq);}
    void repaint(int id){send("repaint",id);}
    void viewport(int id,String exe,String caption,int w,int h,java.util.Set<Integer> open, boolean dialog,int owner){
        send("viewport",new JSONArray().put(id).put(exe).put(caption).put(w).put(h).put(new JSONArray(open)).put(dialog).put(owner));
    }
    private void soundSettings(){
        if(!loaded||disposed)return;
        try{send("soundSettings",new JSONObject().put("scheme",sounds.scheme()).put("level",sounds.level())
            .put("personal",sounds.personal()).put("extras",sounds.extras())
            .put("fast",DeskWorkspace.prefs(activity).getBoolean("wineAudioFast",false)));}
        catch(JSONException ignored){}
    }
    void state(){
        if(!loaded||disposed)return;
        try{
            JSONObject o=new JSONObject();SharedPreferences p=DeskWorkspace.prefs(activity);
            String target=host==null?"":activity.getIntent().getStringExtra("deckTarget");
            int profile=p.getInt("profile",0);
            int api=DeckEngine.vulkan(activity);
            sounds.syncTheme(false);
            o.put("wineAudioFast",p.getBoolean("wineAudioFast",false));
            o.put("soundExtras",sounds.extras()).put("soundScheme",sounds.scheme()).put("soundLevel",sounds.level()).put("soundPersonal",sounds.personal());
            o.put("system",settings.read()).put("access",activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED);
            o.put("guest",host!=null).put("target",target==null?"":target);
            o.put("model",Build.MODEL).put("android",Build.VERSION.RELEASE);
            o.put("wineDpi",p.getInt("wineDpi",0));
            o.put("nativeBar",p.getBoolean("nativeBar",true));
            o.put("taskOrder",new JSONArray(p.getString("taskOrder","[]")));
            o.put("sarek",p.getBoolean("sarek",false));
            o.put("driver",p.getString(DeckEngine.useBox(activity)?"driverBox":"driverArm","System"));
            o.put("api",api==0?"Unknown":(api>>22)+"."+((api>>12)&1023));
            o.put("box",DeckEngine.useBox(activity)).put("old",DeckEngine.needsBox());
            String wall=p.getString("wall","aero");
            boolean nativeWall=backdrop.select(wall);
            setBackgroundColor(nativeWall?Color.TRANSPARENT:DeskBackdrop.BASE);
            o.put("nativeWall",nativeWall).put("wallFallback",backdrop.failed());
            o.put("skin",p.getString("skin","aero")).put("wall",wall);
            o.put("classic",p.getString("classic",""));
            o.put("profile",(profile==0?"Auto · ":"")+DeckEngine.names[DeckEngine.effective(activity,profile)]);
            battery.writeTo(o);
            o.put("space",activity.getFilesDir().getUsableSpace()/(1024*1024));
            o.put("ready",true);
            o.put("windowsReady",page==null||page.a().windowsReady());
            o.put("pins",new JSONArray(p.getString("deskPins","[]")));
            o.put("positions",new JSONObject(p.getString("deskPositions","{}")));
            send("state",o);
        }catch(Exception e){android.util.Log.w("DeskWeb","State unavailable",e);}
    }
    void checkDxvk(){
        // Restrict diagnostic output to the version field from the two built-in benchmarks.
        String target=activity.getIntent().getStringExtra("deckTarget");
        if(!"Bench/Orbit.exe".equals(target)&&!"Bench/D3D11.exe".equals(target))return;
        File dir=new File(DeskWorkspace.library(activity),"Bench");
        DeskWorkers.WINDOWS.execute(()->{
            String base=target.contains("Orbit")?"Orbit":"D3D11";
            File[] logs=dir.listFiles();
            if(logs==null)return;
            for(File file:logs){
                if(!(file.getName().equalsIgnoreCase(base+"_d3d11.log")||file.getName().equalsIgnoreCase(base+"_d3d9.log")||
                     file.getName().equalsIgnoreCase(base+"_dxgi.log"))||file.length()>524288||java.nio.file.Files.isSymbolicLink(file.toPath()))continue;
                try(BufferedReader input=new BufferedReader(new FileReader(file))){
                    for(int i=0;i<15;i++){
                        String line=input.readLine();if(line==null)break;
                        java.util.regex.Matcher m=java.util.regex.Pattern.compile("DXVK: +([a-zA-Z0-9_.+-]{1,50})").matcher(line);
                        if(m.find()){android.util.Log.i("WinDeck",file.getName()+" reports DXVK "+m.group(1));break;}
                    }
                }catch(IOException ignored){}
            }
        });
    }
    void resize(JSONArray event){send("resize",event);}
    // Synchronize the separate native content surface with CSS if PixelCopy is unavailable.
    private android.view.View scaledClient;
    private float clientX,clientY,clientScaleX,clientScaleY;
    private void resetScaledClient(){
        if(scaledClient==null)return;
        scaledClient.setTranslationX(clientX);scaledClient.setTranslationY(clientY);
        scaledClient.setScaleX(clientScaleX);scaledClient.setScaleY(clientScaleY);scaledClient=null;
    }
    private void scaleClient(android.view.View view,DeskSheetGeometry g){
        if(g==null||view==null||!view.isShown())return;
        if(view!=scaledClient){
            resetScaledClient();
            scaledClient=view;clientX=view.getTranslationX();clientY=view.getTranslationY();
            clientScaleX=view.getScaleX();clientScaleY=view.getScaleY();
            view.setPivotX(0);view.setPivotY(0);
        }
        float sx=(float)g.w/g.width,sy=(float)g.h/g.height;
        view.setTranslationX(g.l+(clientX-g.left)*sx);view.setTranslationY(g.t+(clientY-g.top)*sy);
        view.setScaleX(clientScaleX*sx);view.setScaleY(clientScaleY*sy);
    }
    void sheet(String id,int serial,String mode,DeskSheetGeometry box){
        if(disposed||id==null)return;
        JSONArray payload=new JSONArray().put(id).put(serial).put(mode);
        if(box!=null)payload.put(box.l).put(box.t).put(box.w).put(box.h);
        if("scale".equals(mode))scaleClient("browser".equals(id)?browser:panels.activeView(id),box);
        else resetScaledClient();
        if("browser".equals(id)&&browser!=null&&"hold".equals(mode))browser.setAlpha(0f);
        if("hold".equals(mode))panels.mask(id);
        send("sheet",payload);
    }
    void unmaskBrowser(){
        resetScaledClient();
        panels.reveal();
        if(browser!=null)browser.setAlpha(1f);
    }
    void lostClient(boolean removed){send("lostClient",removed);}
    private boolean full, cancelledHandoff, drainingOpen;
    void cancelledOpenFinished(boolean resumed){
        if(!drainingOpen||disposed||host!=null)return;
        drainingOpen=false;cancelledHandoff=false;handoff=null;transition=null;
        if(resumed&&!activity.isFinishing()&&!activity.isDestroyed())launches.visible();
        else launches.reset();
    }
    void prepare(String target){
        drainingOpen=cancelledHandoff=false;
        launches.starting(target);
        send("prepare",target==null?"":target);
    }
    void resetLaunch(){launches.reset();full=false;send("session",false);}
    void stage(String text){send("stage",text);}
    void desktopReady(){send("desktopReady",0);}
    void leaveFullScreen(){full=false;send("unfull",0);}
    boolean unfullIfNeeded(){
        if(!full)return false;
        leaveFullScreen();
        return true;
    }
    void focusHome(){state();}
    void back(){if(!browserBack())send("back",0);}
    void restoreGuest(){send("restore",0);}
    void status(String text){pending=text;send("status",text);}
    void catalog(DeskApps list){catalog(new DeskCatalog(list));}
    void catalog(DeskCatalog catalog){
        if(disposed)return;
        paths.clear();paths.putAll(catalog.paths);
        entries=catalog.entries;
        send("library",entries);
    }
    private void message(String text){notice("Desktop",text);}
    void notice(String title,String text){
        if(disposed||text==null||text.isEmpty())return;
        if(loaded)send("notice",new JSONArray().put(title).put(text));
        else pending=text;
    }

    // Browser tabs do not have a JavaScript bridge. Only this local desktop
    // document may answer one outstanding, single-use native question.
    private final DeskDecision decision=new DeskDecision();
    private boolean canAsk(){
        return !disposed&&loaded&&isShown()&&(ORIGIN+"index.html").equals(getUrl());
    }
    void ask(String title,String text,String approve,Runnable callback){
        ask(title,text,approve,"downloads",callback);
    }
    private void ask(String title,String text,String approve,String icon,Runnable callback){
        if(!canAsk())return;
        String token=decision.begin(0,n->callback.run());
        if(token!=null)send("question",new JSONArray().put(token).put(title).put(text).put(approve).put(icon));
    }
    private boolean graphicsReady(){
        if(!canAsk()||page==null||!page.isAdded())return false;
        if(switching||DeckEngine.busy.get()||launches.starting()||launches.pending()){
            message("Wait for the current Windows operation to finish.");return false;
        }
        return true;
    }
    private void graphicsChoice(String title,String text,String approve,String[] names,String[] notes,
                                int selected,java.util.function.IntConsumer apply){
        if(!graphicsReady())return;
        JSONArray options=new JSONArray();
        for(int i=0;i<names.length;i++)
            options.put(new JSONArray().put(names[i]).put(notes[i]));
        String token=decision.begin(names.length,i->{if(graphicsReady())apply.accept(i);});
        if(token!=null)send("question",new JSONArray().put(token).put(title).put(text).put(approve)
                .put("monitor").put(options).put(selected));
    }
    private void chooseProfile(SharedPreferences prefs){
        String[] notes=DeckEngine.notes.clone();
        notes[0]=Build.MODEL+" · "+DeckEngine.names[DeckEngine.auto(activity)];
        graphicsChoice("Performance profile","Applies the next time you start Windows.","Apply",
                DeckEngine.names,notes,prefs.getInt("profile",0),choice->{
                    if(prefs.getInt("profile",0)==choice)return;
                    prefs.edit().putInt("profile",choice).putBoolean("pending",false).apply();
                    page.refresh();
                });
    }
    private void chooseDxvk(SharedPreferences prefs){
        if(!DeckEngine.useBox(activity))return;
        graphicsChoice("Direct3D translation","Applies to the next Windows session that uses DXVK.","Apply",
                new String[]{"DXVK 1.10.3","DXVK Sarek 1.14.1"},
                new String[]{"Asynchronous shader compilation","Alternative compatibility build"},
                prefs.getBoolean("sarek",false)?1:0,choice->{
                    if(!DeckEngine.useBox(activity)||prefs.getBoolean("sarek",false)==(choice==1))return;
                    prefs.edit().putBoolean("sarek",choice==1).apply();
                    state();
                });
    }
    private void answer(String reply){
        if(canAsk())decision.answer(reply);
    }
    private final Handler launchUi=new Handler(Looper.getMainLooper());
    final DeskLaunchQueue launches=new DeskLaunchQueue(){
        boolean attached(){return host!=null;}
        boolean ready(){return host!=null&&host.launchable();}
        void openFirst(String path){if(page!=null)page.run(path);}
        void warn(String text){if(!disposed)message(text);}
        void timer(Runnable r,long ms){launchUi.postDelayed(r,ms);}
        void clearTimer(Runnable r){launchUi.removeCallbacks(r);}
        void discard(File file){DeskWorkers.WINDOWS.execute(file::delete);}
        void requested(Job job){send("wineRequested",job.id);}
        void opened(Job job,boolean foreground){
            // Full-workspace Wine never sends the individual client viewport.
            if(!disposed && host!=null && host.desktopWorkspace())
                send("workspaceOpened",new JSONArray().put(job.id).put(foreground&&isShown()));
        }
        void show(ArrayList<Job> jobs){
            JSONArray rows=new JSONArray();
            for(Job j:jobs)rows.put(new JSONArray().put(j.id).put(j.name()).put(j.sent).put(j.preparing));
            send("launches",rows);
        }
        void prepareFile(Job j){
            DeskStorage selected=storage;
            DeskWorkers.WINDOWS.execute(()->{
                if(j.retired)return;
                try{
                    String path=selected.prepareLaunch(j.source,j.revision);
                    launchUi.post(()->{
                        if(selected==storage)prepared(j,path);
                        else fail(j,"The workspace changed. Open the file again.");
                    });
                }catch(Exception e){
                    launchUi.post(()->fail(j,e.getMessage()==null?"Cannot open this file.":e.getMessage()));
                }
            });
        }
        void dispatch(Job j){
            DeskHost owner=host;
            com.winlator.cmod.winhandler.WinHandler wire=owner.activity.getWinHandler();
            Context context=owner.activity.getApplicationContext();
            Runnable rejected=()->fail(j,"Windows could not queue this program. Try again.");
            try{
                sender.execute(()->{
                    try{
                        if(transmit(j,DeskWorkspace.library(context),(exe,args)->
                                !j.retired&&wire.canLaunch()&&wire.execFile(exe,args,()->{
                                    j.onWire=true;return !j.retired;
                                },()->launchUi.post(rejected))))return;
                    }catch(IOException|RuntimeException ignored){}
                    launchUi.post(rejected);
                });
            }catch(java.util.concurrent.RejectedExecutionException busy){launchUi.post(rejected);}
        }
    };
    private void start(String key){
        String path=system.containsKey(key)?system.get(key):paths.get(key);
        if(path==null&&!key.equals("desktop")){message("This program is no longer in the library.");return;}
        if(path==null){
            if(host!=null||launches.starting())restoreGuest();
            else if(!launches.pending()&&page!=null)page.run(null);
            else message("A Windows program is being prepared.");
            return;
        }
        if(page!=null&&!launches.starting()&&!launches.pending()){
            send("wineRequested",0);page.run(path);
        }else launches.add(path,false);
    }
    private DeskSettings settings;
    private DeskStorage storage;
    private DeskBrowser browser;
    private boolean browserTop;
    private void releaseBrowser(){
        forgetFrame("browser");
        browserTop=false;
        if(browser==null)return;
        if(browser.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)browser.getParent()).removeView(browser);
        decision.clear();
        browser.dispose();browser=null;
    }
    boolean browserBack(){for(DeskAndroidWindow win:androidWindows.values())if(win.goBack())return true;return browserTop&&browser!=null&&browser.back();}
    void hideBrowser(){moveBrowser(0,0,0,0);panels.place("",0,0,0,0);send("resetBrowser",0);}
    private void moveBrowser(int x,int y,int w,int h){
        if(disposed||getParent()==null)return;
        w=Math.min(w,getWidth());h=Math.min(h,getHeight());
        boolean show=w>1&&h>1&&x>=0&&y>=0&&isShown();
        if(show&&browser==null){
            browser=new DeskBrowser(activity,this);
            ((android.view.ViewGroup)getParent()).addView(browser,new android.widget.FrameLayout.LayoutParams(w,h));
        }
        browserTop=show;
        if(browser==null)return;
        if(!show){
            if(browser.isShown()){
                android.graphics.Bitmap still=DeskPanels.still(browser);
                if(still!=null)park("browser",still,true);
            }
            if(browser.hasFocus()){
                activity.getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(browser.getWindowToken(),0);
                requestFocus();
            }
            browser.setVisibility(GONE);return;
        }
        DeskSmallClient.place(browser,x,y,w,h);
        if(browser.getVisibility()!=VISIBLE)browser.setVisibility(VISIBLE);
    }
    void reloadIndex(){
        if(disposed)return;
        if(page!=null){page.refresh();return;}
        DeskWorkers.CATALOG.execute(()->{DeskApps apps=new DeskApps(activity);post(()->{if(!disposed)catalog(apps);});});
    }
    private void fileRequest(String json){
        DeskWorkers.FILES.execute(()->{
            if(disposed)return;
            JSONObject req;
            try{req=new JSONObject(json);}catch(JSONException e){return;}
            JSONObject result;
            try{result=storage.handle(req);}
            catch(Exception e){result=new JSONObject();try{result.put("ok",false).put("message","Storage is unavailable.");}catch(JSONException ignored){}}
            try{result.put("requestId",req.optInt("requestId"));}catch(JSONException ignored){}
            final JSONObject reply=result;
            post(()->{
                if(disposed)return;
                String op=req.optString("op");
                if(reply.optBoolean("ok")&&!reply.optBoolean("copiedOnly"))sounds.written(op);
                send("files",reply);
                if(reply.optBoolean("ok")&&!Arrays.asList("roots","list","stat","read","openPlan","programFolders","linuxText","linuxInfo","trashList").contains(req.optString("op"))){
                    send("diskChanged",0);
                    if(req.optString("path").startsWith("library/")||req.optString("dest").startsWith("library"))reloadIndex();
                }
            });
        });
    }
    private void grantFiles(){
        new androidx.appcompat.app.AlertDialog.Builder(activity,androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
         .setTitle("Connect device storage?")
         .setMessage("WinDeck will request access to shared files such as documents, photos and downloads. Windows programs run with the same Android permissions. Only allow access if you trust the programs you run. Private WinDeck folders work without it.")
         .setNegativeButton("Cancel",null).setPositiveButton("Continue",(d,i)->activity.requestPermissions(
                 new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,android.Manifest.permission.WRITE_EXTERNAL_STORAGE},28173)).show();
    }
    void openDownloads(){if(!disposed)send("openDownloads",0);}
    void downloadsChanged(){if(!disposed)send("filesUpdated",0);}
    void openDownload(String basename,boolean choose){
        if(disposed||basename==null||!basename.equals(new File(basename).getName()))return;
        send("openDownload",new JSONArray().put("downloads/"+basename).put(choose));
    }
    private boolean aexeDirty=true;
    private final GuestLabels guestLabels=new GuestLabels();
    private final DeskRefreshGate androidRefresh=new DeskRefreshGate();

    // Bound the index queue across repeated open/focus/file events. Re-check
    // launcher visibility and the current Space on every effective scan.
    private void requestCatalog(){
        if(!loaded||disposed){aexeDirty=true;return;}
        aexeDirty=false;
        if(androidRefresh.request())scanCatalog();
    }
    private void scanCatalog(){
        Activity owner=activity;DeskStorage selected=storage;
        DeskWorkers.ANDROID_INDEX.execute(()->{
            try{
                long start=SystemClock.elapsedRealtime();
                JSONArray rows=new JSONArray();
                int inspected=GuestApps.append(owner,rows,guestLabels);
                JSONArray hostApps=DeskAndroid.apps(owner);
                for(int r=0;r<hostApps.length();r++){
                    JSONObject row=hostApps.getJSONObject(r);
                    if(!com.winlator.cmod.aexe.AndroidObb.pending(owner,row.optString("pkg")))rows.put(row);
                }
                DeskGoogleApp.append(rows,DeskStream.spaces);
                // Publish an immutable copy before indexing can mutate paths or wait for C:.
                String catalog=rows.toString();
                post(()->{
                    if(disposed||selected!=storage)return;
                    appIcons.update(hostApps);
                    try{send("androidList",new JSONArray(catalog));}
                    catch(JSONException ignored){}
                });
                int indexed=0;
                long scanned=SystemClock.elapsedRealtime();
                try{indexed=selected.indexAndroidApps(rows);}
                catch(IOException unavailable){ /* C: may not be initialized. */ }
                android.util.Log.i("DeskApps","Catalog size="+rows.length()+" loadMs="+(scanned-start)
                        +" linked="+indexed+" indexMs="+(SystemClock.elapsedRealtime()-scanned)
                        +" inspected="+inspected);
                if(indexed>0)post(()->{if(!disposed&&selected==storage)send("androidPaths",rows);});
            }catch(Exception e){
                post(()->{if(!disposed&&selected==storage)message("Android applications are unavailable.");});
            }finally{
                post(()->{
                    if(disposed)return;
                    boolean again=androidRefresh.finished();
                    if(selected!=storage||again){
                        if(isShown())requestCatalog();else aexeDirty=true;
                    }
                });
            }
        });
    }
    private void aexeChanged(){
        aexeDirty=true;
        if(!disposed && loaded && isShown() && hasWindowFocus()){
            aexeDirty=false;
            action("androidApps","");
        }
    }
    private void openAexe(String value,String revision){
        final Activity owner=activity;
        final DeskStorage selected=storage;
        preparing=true;
        send("openingFile",new File(value).getName());
        DeskWorkers.ANDROID.execute(()->{
            try(com.winlator.cmod.aexe.AexeInstaller.Source input=selected.snapshotAexe(value,revision)){
                com.winlator.cmod.aexe.AexeInstaller.Prepared prepared=input.unpack();
                owner.runOnUiThread(()->{
                    preparing=false;
                    if(!disposed)send("openingFile","");
                    if(disposed||owner!=activity||selected!=storage||!isShown()){prepared.close();return;}
                    prepared.review(owner,DeskWorkers.ANDROID,
                        ()->!disposed && owner==activity && selected==storage && isShown(),
                        this::aexeChanged,
                        apk->GuestApps.choose(owner,apk,saved->{
                            if(disposed||owner!=activity||selected!=storage)return;
                            action("androidApps","");
                            openGuest(saved);
                        }),
                        parts->{
                            GuestApps saved=GuestApps.installPrivateParts(owner,parts);
                            return ()->{
                                if(disposed||owner!=activity||selected!=storage)return;
                                action("androidApps","");
                                openGuest(saved);
                            };
                        },text->notice("Android installation",text));
                });
            }catch(Exception failure){
                owner.runOnUiThread(()->{
                    preparing=false;
                    if(disposed||owner!=activity)return;
                    send("openingFile","");
                    String detail=failure.getMessage();
                    message(failure.getClass()==IOException.class && detail!=null && !detail.contains("/")
                        ? detail : "Cannot prepare this Android package. Check the download and free space.");
                });
            }
        });
    }
    private boolean preparing;
    // The shell already resolved the handler. Each adapter accepts its own
    // verb and rechecks the selected revision inside the storage transaction.
    private void openResolved(String verb,String value){
        if(disposed||!loaded||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        try{
            JSONObject selected=new JSONObject(value);
            String path=selected.getString("path"), revision=selected.getString("version");
            if(path.isEmpty()||path.length()>4096||revision.isEmpty()||revision.length()>1024)throw new IOException();
            switch(verb){
                case "windowsOpen":
                    if(!path.toLowerCase(Locale.ROOT).matches(".+\\.(exe|msi)"))throw new IOException();
                    launches.add(path,true,revision);
                    return;
                case "androidEntry":
                    if(!path.toLowerCase(Locale.ROOT).endsWith(".aexe"))throw new IOException();
                    launchEntry(path,revision);
                    return;
                case "androidPackage":
                    if(!com.winlator.cmod.aexe.AexeSet.accepts(path))throw new IOException();
                    if(preparing)notice("Android","Finish reviewing the current package first.");
                    else openAexe(path,revision);
                    return;
            }
        }catch(JSONException|IOException invalid){
            notice("Open","The item is no longer available. Refresh this folder and try again.");
        }
    }
    private void launchEntry(String path,String revision){
        DeskStorage selected=storage;
        DeskWorkers.ANDROID.execute(()->{
            try{
                String pkg=selected.androidPackage(path,revision);
                post(()->{if(!disposed&&selected==storage)launchAndroid(pkg);});
            }catch(Exception e){
                post(()->{if(!disposed)notice("Android","This .aexe changed or is unavailable. Refresh the folder and try again.");});
            }
        });
    }
    private boolean terminalBusy;
    private void terminal(String text){
        final String command,cwd;
        try{JSONObject req=new JSONObject(text);command=req.getString("command");cwd=req.optString("path","desktop");}
        catch(Exception e){return;}
        final DeskStorage selected=storage;
        if(terminalBusy||command==null||command.length()>4096||!loaded||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        terminalBusy=true;
        android.content.Context app=activity.getApplicationContext();
        DeskWorkers.LINUX.execute(()->{
            String out;
            try{out=DeskLinux.run(app,command,selected.terminalFolders(cwd));}
            catch(Exception e){out="Could not run command. "+e.getMessage();}
            final String reply=out;
            post(()->{terminalBusy=false;if(!disposed){send("linuxBackend",DeskLinux.implementation());send("linuxResult",reply);send("diskChanged",0);}});
        });
    }
    @Override public void onWindowFocusChanged(boolean yes){
        super.onWindowFocusChanged(yes);
        if(yes&&loaded&&!disposed)post(()->{
            if(aexeDirty)aexeChanged();
            if(!disposed&&hasWindowFocus()){send("controls",settings.read());send("filesUpdated",activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED);}
        });
    }

    private com.winlator.cmod.core.DriverCapabilities.Request probe;
    private boolean switching;
    private void chooseDriver(){
        graphicsChoice("Vulkan driver","Only this workspace changes. Turnip is a 3.2 MB download from "
                +"TomerGamerTV on GitHub. WinDeck verifies the file and tests Vulkan before switching.",
                "Continue",new String[]{"System","Mesa Turnip 26.3.1"},
                new String[]{"Restore the Android driver","Test the Adreno driver in WinDeck"},
                -1,n->setDriver(n==1));
    }
    private void done(String s){done(s,false);}
    private void done(String s,boolean success){
        switching=false;DeckEngine.busy.set(false);
        if(disposed||page==null)return;
        page.refresh();
        // Clear the operation before showing exactly one result. A successful
        // switch is neither a persistent job nor a warning.
        page.status("");
        if(!s.isEmpty()&&loaded)send("notice",new JSONArray().put("Graphics drivers").put(s).put(success?"info":"warning"));
    }
    private void setDriver(boolean custom){
        if(!DeckEngine.busy.compareAndSet(false,true))return;
        switching=true;page.status(custom?"Verifying Mesa Turnip 26.3.1…":"Restoring system graphics…");
        activity.getWindow().getDecorView().post(()->DeskWorkers.WINDOWS.execute(()->{
            try{
                com.winlator.cmod.container.Container c=DeckEngine.existing(activity,new com.winlator.cmod.container.ContainerManager(activity));
                if(c==null)throw new IOException("Open a Windows program first.");
                String id=custom?DeckFiles.turnip(activity,t->activity.runOnUiThread(()->{if(!disposed)page.status(t);})):com.winlator.cmod.core.DefaultVersion.WRAPPER;
                activity.runOnUiThread(()->{
                    if(disposed){done("");return;}
                    if(!custom){applyDriver(c,id,DeckEngine.vulkan(activity),false);return;}
                    page.status("Checking Vulkan in a separate process…");
                    probe=com.winlator.cmod.core.DriverCapabilities.query(activity,id,cap->{
                        if(disposed){done("");return;}
                        android.util.Log.i("WinDeck","Turnip probe: "+(cap==null?"missing":Integer.toHexString(cap.apiVersion)));
                        if(cap==null){done("Vulkan test failed. Your previous driver is unchanged.");return;}
                        if(cap.apiVersion<0x401000){done("Turnip reports Vulkan "+(cap.apiVersion>>22)+"."+((cap.apiVersion>>12)&1023)+". WinDeck requires 1.1 or later. Driver unchanged.");return;}
                        applyDriver(c,id,cap.apiVersion,true);
                    });
                });
            }catch(Exception ex){activity.runOnUiThread(()->done("Driver unchanged. "+ex.getMessage()));}
        }));
    }
    private void applyDriver(com.winlator.cmod.container.Container c,String id,int api,boolean custom){
        DeskWorkers.WINDOWS.execute(()->{
            try{
                HashMap<String,String> m=com.winlator.cmod.contentdialog.GraphicsDriverConfigDialog.parseGraphicsDriverConfig(c.getGraphicsDriverConfig());
                m.put("version",id);m.put("driverApiVersion",String.valueOf(api));m.put("vulkanVersionAuto",api>=0x403000?"1":"0");
                m.put("vulkanVersion",api>=0x403000?com.winlator.cmod.core.DriverDefaults.vulkanVersion(api):"1."+((api>>12)&1023));
                m.put("experimentalBcn",custom?"0":"1");
                c.setGraphicsDriverConfig(com.winlator.cmod.contentdialog.GraphicsDriverConfigDialog.toGraphicsDriverConfig(m));
                if(!c.saveData())throw new IOException("Could not save driver selection.");
                String version=(api>>22)+"."+((api>>12)&1023);
                DeskWorkspace.prefs(activity).edit().putString(DeckEngine.useBox(activity)?"driverBox":"driverArm",custom?"Turnip 26.3.1 · Vulkan "+version:"System").apply();
                android.util.Log.i("WinDeck","Selected "+id+" API "+version);
                activity.runOnUiThread(()->done((custom?"Turnip 26.3.1":"System driver")+" selected · Vulkan "+version,true));
            }catch(Exception ex){activity.runOnUiThread(()->done("Driver unchanged. "+ex.getMessage()));}
        });
    }
    void iosEvent(JSONObject data){send("ios",data);}
    void iosNotice(int seq,String message,boolean verified){
        try{iosEvent(new JSONObject().put("seq",seq).put("message",message).put("verified",verified));}
        catch(JSONException ignored){}
    }
    private void action(String k,String value){
        if(disposed||activity.isFinishing()||!isShown())return;
        SharedPreferences prefs=DeskWorkspace.prefs(activity);
        switch(k){
            case "lab":
                if(lab==null)lab=new DeskLab(this);
                lab.request(storage,value);return;
            case "ios":{
                try{
                    JSONObject data=new JSONObject(value);
                    String action=data.optString("action");
                    int seq=data.optInt("seq",0);
                    if("sample".equals(action)){
                        iosRuntime.sample(data.optString("name"),data.optString("document","Beacon"));
                    }else if("select".equals(action)){
                        iosRuntime.select(seq,data.optString("selection"),data.optString("document"));
                    }else if("dismiss".equals(action)){
                        iosRuntime.cancel(seq);
                    }else if("import".equals(action)){
                        DeskIos.choose(activity,this,storage,data.getString("path"),seq);
                    }else if("inspect".equals(action)){
                        iosRuntime.inspect(storage,data.getString("path"),data.optString("version"),seq);
                    }
                }catch(JSONException ignored){}
                return;
            }
            case "cue":sounds.play(value);return;
            case "testCue":sounds.test(value);return;
            case "wineAudioFast":
                if("1".equals(value)||"0".equals(value)){
                    prefs.edit().putBoolean("wineAudioFast","1".equals(value)).apply();
                    soundSettings();
                }
                return;
            case "eventSound":
                sounds.configure(value);soundSettings();return;
            case "media":if(media==null)media=new DeskMedia(this);media.command(storage,value);return;
            case "run":start(value);return;
            case "cancelLaunch":
                try{launches.cancel(Integer.parseInt(value));}catch(NumberFormatException ignored){}
                return;
            case "grantFiles":grantFiles();return;
            case "answer":answer(value);return;
            case "fs":fileRequest(value);return;
            case "androidEntry":case "androidPackage":case "windowsOpen":openResolved(k,value);return;
            case "spaceRefresh":DeskStream.spaces.refresh();play(false);return;
            case "spaceLaunch":launchAndroid(value,true);return;
            case "playCheck":play(false);return;
            case "playOpen":play(true);return;
            case "playSource":
                if("disconnect".equals(value)){
                    DeskStream.spaces.unlink();
                    for(String key:new ArrayList<>(androidWindows.keySet()))if(key.startsWith(DeskGoogleApp.PREFIX)){
                        closeAndroid(key);send("spaceClosed",key);
                    }
                }else if("device".equals(value)||"linked".equals(value)){
                    if(!DeskStream.spaces.select("linked".equals(value)))message("Connect Android Space first.");
                }
                play(false);return;
            case "androidApps":requestCatalog();return;
            case "androidLaunch":launchAndroid(value);return;
            case "androidClose":DeskStream.markExplicitClose(value);closeAndroid(value);return;
            case "guestClose":stopGuest(value);return;
            case "androidExternal":if(!waitingForGameData(value))DeskAndroid.launch(activity,value);return;
            case "linux":terminal(value);return;
            case "linuxPreview":panels.deb(storage,value);return;
            case "linuxInput":panels.document(value);return;
            case "linuxLite":panels.lite(value);return;
            case "linuxXL":panels.xl(value);return;
            case "closeTool":panels.requestClose(value);return;
            case "browserDownloads":send("downloadPanel",0);return;
            case "showBrowserDownloads":if(browser!=null)browser.showDownloads();return;
            case "closeBrowser":releaseBrowser();return;
            case "readControls":send("controls",settings.read());return;
            case "setting":{
                String[] parts=value.split("=",2);
                if(parts.length!=2||!settings.apply(parts[0],parts[1]))message("Android could not apply that setting.");
                send("controls",settings.read());return;}
            case "grantBrightness":if(!settings.showGrant())message("This device does not allow system brightness changes.");return;
            case "refresh":state();if(page!=null)page.refresh();return;
            case "theme":
                if(DeskTheme.accepts(value)){
                    String theme="aero".equals(value)?"aero":"meadow";
                    prefs.edit().putString("skin",theme).putString("wall",theme)
                            .putString("classic",value.startsWith("win")||value.startsWith("mac")?value:"").apply();
                    sounds.syncTheme(true);
                    state();
                }
                return;
            case "wall":
                if(value.matches("aero|meadow")){prefs.edit().putString("wall",value).apply();state();}return;
            case "wineDpi":
                if(DeskDensity.choice(value)){
                    prefs.edit().putInt("wineDpi",Integer.parseInt(value)).apply();
                    message("Windows text size will change when you restart the Windows session.");
                }
                return;
            case "nativeBar":
                if("1".equals(value)||"0".equals(value)){
                    boolean enabled="1".equals(value);
                    prefs.edit().putBoolean("nativeBar",enabled).apply();send("barPreference",enabled);
                }
                return;
            case "taskOrder":if(value.length()<16000)try{prefs.edit().putString(k,new JSONArray(value).toString()).apply();}catch(JSONException ignored){}return;
            case "pins":case "positions":
                if(value.length()<24000)try{
                    if(k.equals("pins"))prefs.edit().putString("deskPins",new JSONArray(value).toString()).apply();
                    else prefs.edit().putString("deskPositions",new JSONObject(value).toString()).apply();
                }catch(JSONException ignored){}return;
            case "power":
                ask("Shut down WinDeck?","Save your work before closing WinDeck. Android will stay on.",
                        "Shut down","power",()->{
                            sounds.play("logoff");
                            if(host!=null){
                                activity.getIntent().putExtra("deckShutdown",true);
                                ((XServerDisplayActivity)activity).exitApp();
                            }else activity.finishAndRemoveTask();
                        });
                return;
            case "leave":activity.moveTaskToBack(true);return;
            case "minimize":activity.moveTaskToBack(true);return;
            case "fullscreen":full=host!=null&&"1".equals(value);return;
            case "end":
                try{
                    int id=Integer.parseInt(value);
                    if(host!=null)host.finishGuest(id);
                    else if(id==0 && page!=null && launches.starting() && !drainingOpen
                            && (page.awaitingWindows() || DeckEngine.busy.get() || handoff!=null)){
                        cancelledHandoff=handoff!=null;
                        page.cancelOpen();
                        // A fresh click can queue now. Keep the prefix exclusively owned
                        // until the old preparation or transition acknowledges cancellation.
                        drainingOpen=true;
                        launches.starting(null);
                    }
                }catch(NumberFormatException ignored){}
                return;
            case "activate":
                if(host!=null)try{host.focusWindow(Integer.parseInt(value));}catch(NumberFormatException ignored){}return;
            case "cycle":if(host!=null)host.cycleWindow();return;
            case "whole":if(host!=null)host.whole("1".equals(value));return;
            case "background":
                if(host!=null && host.activity==activity && value.isEmpty() && (ORIGIN+"index.html").equals(getUrl()))
                    host.activity.showBackgroundSession();
                return;
            case "menu":if(host!=null)activity.onBackPressed();return;
        }
        if(page==null){message("Save and close the Windows session first.");return;}
        switch(k){
            case "get":page.acquire(value);break;
            case "import":page.pick();break;
            case "reports":
                send("graphics",new JSONArray().put(page.read("Bench/Orbit-result.txt"))
                        .put(page.read("Bench/D3D11-result.txt")));
                break;
            case "license":page.licenses();break;
            case "profile":chooseProfile(prefs);break;
            case "turnip":chooseDriver();break;
            case "sarek":chooseDxvk(prefs);break;
            case "drivers":ContentDownloadsDialogFragment.showFixed(page.getChildFragmentManager(),ContentsFragment.CATEGORY_XCLIPSE_DRIVERS,page::refresh);break;
            case "configure":
                com.winlator.cmod.container.Container c=DeckEngine.existing(activity,new com.winlator.cmod.container.ContainerManager(activity));
                if(c==null){message("Start a Windows program first to set up the workspace.");break;}
                page.getParentFragmentManager().beginTransaction().replace(R.id.FLFragmentContainer,new ContainerDetailFragment(c.id)).commit();
                break;
            case "library":page.desktop(false);break;
            case "engine":
                if(!DeckEngine.needsBox()||!graphicsReady())return;
                boolean toArm=DeckEngine.useBox(activity);
                ask(toArm?"Try the ARM64 workspace?":"Use the Box64 workspace?",
                        "Each workspace has its own C drive. Programs installed there stay in that workspace. "
                        +"Both workspaces share drive D.","Switch","computer",()->{
                            if(!graphicsReady()||DeckEngine.useBox(activity)!=toArm)return;
                            prefs.edit().putBoolean("forceArm",toArm).putBoolean("pending",false).apply();
                            page.refresh();
                        });
                break;
        }
    }
    final class Bridge{
        @JavascriptInterface public void watchFolder(String path){
            if(path==null||path.length()>4096)return;
            post(()->{
                if(!disposed&&loaded&&(ORIGIN+"index.html").equals(getUrl()))diskWatch.folder(path);
            });
        }
        @JavascriptInterface public void wallpaperFrame(int width,int height){
            if(!disposed&&width>0&&height>0&&width<=8192&&height<=8192)
                android.util.Log.i("DeskTheme","First local video frame "+width+"x"+height);
        }
        @JavascriptInterface public String themeData(String key){
            if(!DeskTheme.preference(key)||disposed)return "";
            return DeskWorkspace.prefs(activity).getString(key,"");
        }
        @JavascriptInterface public boolean saveThemeData(String key,String json){
            if(!DeskTheme.preference(key)||disposed||json==null||json.length()>65536)return false;
            try{
                JSONObject object=new JSONObject(json);
                SharedPreferences.Editor editor=DeskWorkspace.prefs(activity).edit().putString(key,object.toString());
                if(DeskTheme.WALL.equals(key)){
                    String id=object.optString("id","theme");
                    editor.putBoolean("customWall",!id.equals("theme"));
                }
                editor.apply();
                return true;
            }catch(JSONException|RuntimeException invalid){return false;}
        }
        @JavascriptInterface public String programs(){
            JSONArray rows=new JSONArray();
            for(DeskRuntimeRegistry.Program p:DeskRuntimeRegistry.Program.values()){
                String group=p.title+" ["+p.group+"]";
                rows.put(new JSONArray().put(p.name()).put(p.title).put(p.group).put(p.id)
                        .put("library/Programs/"+group+"/"+p.title+p.suffix));
            }
            return rows.toString();
        }
        @JavascriptInterface public String manifest(){
            try (InputStream in=activity.getAssets().open("desktop/desktop.json");
                 Scanner sc=new Scanner(in,"UTF-8").useDelimiter("\\A")){return sc.next();}
            catch(Exception e){return "{}";}
        }
        @JavascriptInterface public void act(String k,String value){
            if(k!=null&&k.length()<28&&value!=null&&value.length()<("fs".equals(k)?2300000:"lab".equals(k)?65536:26000))post(()->action(k,value));
        }
        @JavascriptInterface public void taskbar(String data){bar.receive(data);}
        @JavascriptInterface public void homeReady(){post(DeskWeb.this::homeIndexed);}
        @JavascriptInterface public void sheetMasked(int serial){
            post(()->{
                if(disposed||!(getParent() instanceof DeskSurface))return;
                final DeskSurface frame=(DeskSurface)getParent();
                postVisualStateCallback(serial,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long ignored){
                        if(!disposed&&getParent()==frame)frame.sheetMasked(DeskWeb.this,serial);
                    }
                });
            });
        }
        @JavascriptInterface public void sheetReady(int serial){
            post(()->{
                if(disposed||!(getParent() instanceof DeskSurface))return;
                final DeskSurface frame=(DeskSurface)getParent();
                postVisualStateCallback(serial,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long ignored){
                        if(!disposed&&getParent()==frame)frame.sheetReady(DeskWeb.this,serial);
                    }
                });
            });
        }
        @JavascriptInterface public void frames(String data){
            if(data!=null&&data.length()<32768)post(()->{
                if(!disposed&&getParent() instanceof DeskSurface)
                    ((DeskSurface)getParent()).layoutForInput(DeskWeb.this,data);
            });
        }
        @JavascriptInterface public void guestRect(String id,int x,int y,int w,int h){
            post(()->{
                if(disposed||!(getParent() instanceof android.view.ViewGroup))return;
                android.view.ViewGroup parent=(android.view.ViewGroup)getParent();
                for(Map.Entry<String,GuestPane> entry:guests.entrySet()){
                    GuestPane pane=entry.getValue();
                    boolean front=entry.getKey().equals(id)&&w>0&&h>0;
                    if(!front&&pane.getVisibility()==VISIBLE&&pane.getDrawable() instanceof android.graphics.drawable.BitmapDrawable){
                        park("isolated:"+entry.getKey(),((android.graphics.drawable.BitmapDrawable)pane.getDrawable()).getBitmap(),false);
                    }
                    pane.showAt(parent,x,y,front?w:0,h);
                }
            });
        }
        @JavascriptInterface public void androidRect(String pkg,int x,int y,int w,int h){
            post(()->{
                if(disposed)return;
                for(DeskAndroidWindow win:androidWindows.values()){
                    boolean front=win.pkg.equals(pkg)&&w>0&&h>0&&x>=0&&y>=0&&w<=getWidth()+1&&h<=getHeight()+1;
                    if(!front&&win.canPark())park("native:"+win.pkg,win.snapshot(),true);
                    win.place(front,x,y,w,h);
                }
            });
        }
        @JavascriptInterface public void pane(String id,int x,int y,int w,int h){
            if(id==null||id.length()>74)return;
            post(()->panels.place(id,x,y,w,h));
        }
        @JavascriptInterface public void browser(int x,int y,int w,int h){post(()->moveBrowser(x,y,w,h));}
        @JavascriptInterface public void armMotion(int seq,int x,int y,int w,int h,int side,int cap,int foot){
            post(()->{if(!disposed)preview.arm(activity,seq,x,y,w,h,side,cap,foot);});
        }
        @JavascriptInterface public void moveMotion(int seq,int x,int y,int w,int h){
            post(()->{if(!disposed)preview.move(seq,x,y,w,h);});
        }
        @JavascriptInterface public void appMotion(String pkg,int seq,int phase){
            post(()->{
                DeskAndroidWindow win=androidWindows.get(pkg);
                if(disposed||win==null||seq<=0)return;
                if(phase==0||phase==3){
                    if(movingAndroid!=null&&movingAndroid!=win)finishAndroidMotion(movingAndroid,true);
                    frameJobs.cancel("android:move");
                    androidStill=null;movingAndroid=win;androidSequence=seq;win.cancelResize();
                    if(phase==3){win.hold(true);return;}
                    android.graphics.Bitmap b=win.snapshot();
                    if(b==null)return;
                    preview.offer(seq,b,()->frameJobs.submit("android:move",b,true,true,data->{
                        if(!disposed&&androidSequence==seq&&movingAndroid==win&&androidWindows.get(pkg)==win){
                            androidStill=new DeskFrameQueue.Image(seq,data);motionReady(seq);
                        }
                    }));
                }else if(androidSequence==seq&&movingAndroid==win){
                    if(phase==1)win.hold(true);
                    else if(phase==2)finishAndroidMotion(win,true);
                }
            });
        }
        @JavascriptInterface public void resizeWine(int xid,int width,int height){
            DeskHost current=host;if(current!=null)post(()->{
                if(!disposed&&current==host)current.requestWindowSize(xid,width,height);
            });
        }
        @JavascriptInterface public void commitFrame(String pkg,int seq,int x,int y,int w,int h){
            post(()->{
                if(disposed||seq<=0)return;
                preview.finish(seq);
                boolean visible=w>1&&h>1&&x>=0&&y>=0&&x+w<=getWidth()+3&&y+h<=getHeight()+3;
                if(pkg.isEmpty()){
                    if(host!=null)host.commitMotion(seq,x,y,visible?w:0,visible?h:0);return;
                }
                DeskAndroidWindow win=androidWindows.get(pkg);
                if(win==null||seq!=androidSequence||movingAndroid!=win)return;
                win.place(visible,x,y,w,h);
                win.postOnAnimation(()->{
                    if(!disposed&&seq==androidSequence&&androidWindows.get(pkg)==win){
                        finishAndroidMotion(win,true);
                    }
                });
            });
        }
        @JavascriptInterface public void motion(int seq,int phase){
            DeskHost current=host;if(current!=null)post(()->{
                if(disposed||current!=host)return;
                if(phase==0||phase==3)current.beginMotion(seq,phase==3);
                else if(phase==1)current.detachMotion(seq);
                else if(phase==2)current.finishMotion(seq);
            });
        }
        @JavascriptInterface public void window(int x,int y,int width,int height){
            DeskHost current=host;if(current!=null)post(()->{if(!disposed&&current==host)current.setGuestRect(x,y,width,height);});
        }
    }
    @Override public void destroy(){
        battery.visible(false);diskWatch.close();
        launches.reset();
        removeCallbacks(landingLimit);
        iosRuntime.dispose();appIcons.release();
        panels.dispose();
        if(lab!=null)lab.dispose();
        if(media!=null)media.dispose();
        sounds.onSourceChanged(null);
        int tail=sounds.releaseDelayMillis();
        if(tail>0)new Handler(Looper.getMainLooper()).postDelayed(sounds::release,tail);
        else sounds.release();
        preview.reset();
        finishAndroidMotion(movingAndroid,false);
        decision.clear();
        frameJobs.close();pendingFrames.clear();parkedFrames.clear();
        bar.close();
        backdrop.dispose();
        for(GuestPane p:guests.values())p.close();guests.clear();
        for(DeskAndroidWindow w:androidWindows.values())w.release();androidWindows.clear();releaseBrowser();disposed=true;if(probe!=null)probe.close();if(switching)DeckEngine.busy.set(false);removeJavascriptInterface("Desk");super.destroy();}
}
