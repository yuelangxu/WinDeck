package com.winlator.cmod;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.webkit.*;
import android.widget.Toast;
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
    private void play(boolean open){
        final int ticket=open?++playRequest:playRequest;
        final Activity owner=activity;
        DeckEngine.work.execute(()->{
            DeskPlayRoute route=DeskPlay.check(owner);
            post(()->{
                if(disposed||activity!=owner||ticket!=playRequest)return;
                DeskSpaceLease link=DeskStream.spaces;
                int slot=link.index();
                boolean linked=slot>=0,chosen=link.preferred();
                DeskPlayRoute.Target target=route.choose(linked,chosen);
                JSONObject status=DeskPlay.describe(route,linked,chosen);
                try{status.put("instance",slot).put("folders",link.hasFiles());}catch(JSONException ignored){}
                android.util.Log.i("DeskPlay","Store="+route.store+" GMS="+route.services+" GSF="+route.framework
                        +" sameSigner="+route.paired+" route="+target+" linked="+linked);
                send("playStatus",status);
                if(!open)return;
                if(target==DeskPlayRoute.Target.ANDROID_SPACE)launchIndependentPlay(slot);
                else if(target==DeskPlayRoute.Target.TABLET)launchListedAndroid(DeskPlay.STORE);
                else send("spaceSetup",0);
            });
        });
    }
    private void launchIndependentPlay(int slot){
        if(disposed||getParent()==null||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        final String key=DeskSpaceLease.PLAY_ID;
        if(!androidWindows.containsKey(key)){
            if(androidWindows.size()>=3){message("Close one Android window before opening another.");return;}
            DeskSpaceLease.Ticket ticket=DeskStream.spaces.open(slot);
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
        try{row.put("pkg",key).put("name","Google Play");}catch(JSONException ignored){}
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
        DeckEngine.work.execute(()->{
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
        if(browser!=null)browser.useActivity(owner);
    }
    private final Map<String,GuestPane> guests=new HashMap<>();
    // Keep a still for the desktop only when a native view loses focus.
    // The page supplies z-order and clipping. A moving window uses DeskMotion,
    // never this background image. No persistent files or periodic redraws.
    private final Map<String,String> pendingFrames=new HashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String,byte[]> parkedFrames=new java.util.concurrent.ConcurrentHashMap<>();
    void forgetFrame(String id){
        String old=pendingFrames.remove(id);
        if(old!=null)parkedFrames.remove(old);
    }
    void park(String id, android.graphics.Bitmap still, boolean ownsCopy){
        if(still==null||disposed)return;
        forgetFrame(id);
        String token=UUID.randomUUID().toString();
        pendingFrames.put(id,token);
        DeckEngine.work.execute(()->{
            try{
                ByteArrayOutputStream buf=new ByteArrayOutputStream();
                if(!still.compress(android.graphics.Bitmap.CompressFormat.PNG,100,buf))return;
                byte[] data=buf.toByteArray();
                post(()->{
                    if(disposed||!token.equals(pendingFrames.get(id)))return;
                    parkedFrames.put(token,data);
                    send("parked",new JSONArray().put(id).put(token));
                });
            }catch(RuntimeException|OutOfMemoryError error){
                android.util.Log.w("DeskWeb","Background frame unavailable");
            }finally{if(ownsCopy)still.recycle();}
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
    private volatile byte[] androidStill;
    private volatile int androidSequence;
    private final Map<String,DeskAndroidWindow> androidWindows=new HashMap<>();
    private void closeAndroid(String pkg){
        forgetFrame("native:"+pkg);
        DeskAndroidWindow window=androidWindows.remove(pkg);
        if(window!=null)window.release();
    }
    private void launchAndroid(String pkg){
        if(DeskPlay.STORE.equals(pkg)){play(true);return;}
        launchListedAndroid(pkg);
    }
    private void launchListedAndroid(String pkg){
        if(disposed||pkg==null||getParent()==null||!isShown()||!(ORIGIN+"index.html").equals(getUrl()))return;
        Activity owner=activity;
        if(pkg.startsWith(GuestApps.PREFIX)){
            DeckEngine.work.execute(()->{
                try{GuestApps g=GuestApps.get(owner,pkg);post(()->openGuest(g));}
                catch(Exception e){post(()->message("This WinDeck APK is not available."));}
            });return;
        }
        DeckEngine.work.execute(()->{
            JSONArray apps=DeskAndroid.apps(owner);
            appIcons.update(apps);
            for(int i=0;i<apps.length();i++){
                JSONObject row=apps.optJSONObject(i);
                if(row==null||!pkg.equals(row.optString("pkg")))continue;
                post(()->{
                    if(disposed||getParent()==null||activity!=owner)return;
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
        startingFromHome=landing!=null;
        sounds=landing==null?new DeskSounds(activity):landing.takeSounds();
        settings=new DeskSettings(activity);storage=new DeskStorage(activity);
        preview=new DeskMotion(this);
        bar=new DeskBar(this);
        panels=new DeskPanels(this);
        iosRuntime=new DeskIosRuntime(this,panels);
        appIcons=new DeskAppIcons(c);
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
                    if(f.startsWith("mac/")||f.startsWith("wallpapers/")){
                        WebResourceResponse asset=DeskThemeAssets.serve(activity.getAssets(),f,r);
                        if(asset!=null)return asset;
                    }
                    if(f.startsWith("appicon/")){
                        byte[] raw=appIcons.load(f.substring(8));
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
                        if(seq==androidSequence&&androidStill!=null)return new WebResourceResponse("image/jpeg",null,new ByteArrayInputStream(androidStill));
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
            @Override public void onPageFinished(WebView w,String url){
                if(disposed||!url.equals(ORIGIN+"index.html"))return;
                if(!loaded&&page!=null&&!startingFromHome)sounds.play("startup");
                if(startingFromHome)postDelayed(landingLimit,3500);
                loaded=true; state(); send("library",entries); if(!pending.isEmpty())status(pending);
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
        if(host!=null)DeckEngine.work.execute(()->{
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
        String wall=DeckEngine.prefs(activity).getString("wall","aero");
        boolean nativeWall=backdrop.select(wall);
        setBackgroundColor(nativeWall?Color.TRANSPARENT:DeskBackdrop.BASE);
        send("wallReady",new JSONArray().put(nativeWall).put(backdrop.failed()));
    }
    void nativeReady(int seq){if(host!=null)host.onNativePreview(seq);send("nativeReady",seq);}
    void motionReady(int seq){send("motionReady",seq);}
    void repaint(int id){send("repaint",id);}
    void viewport(int id,String exe,String caption,int w,int h,java.util.Set<Integer> open, boolean dialog){
        send("viewport",new JSONArray().put(id).put(exe).put(caption).put(w).put(h).put(new JSONArray(open)).put(dialog));
    }
    void state(){
        if(!loaded||disposed)return;
        try{
            JSONObject o=new JSONObject();SharedPreferences p=DeckEngine.prefs(activity);
            String target=host==null?"":activity.getIntent().getStringExtra("deckTarget");
            int profile=p.getInt("profile",0);
            int api=DeckEngine.vulkan(activity);
            o.put("soundScheme",sounds.scheme()).put("soundLevel",sounds.level()).put("soundPersonal",sounds.personal());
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
            o.put("battery",activity.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY));
            o.put("space",activity.getFilesDir().getUsableSpace()/(1024*1024));
            o.put("ready",page==null||page.a().deckReady);
            o.put("pins",new JSONArray(p.getString("deskPins","[]")));
            o.put("positions",new JSONObject(p.getString("deskPositions","{}")));
            send("state",o);
        }catch(Exception e){android.util.Log.w("DeskWeb","State unavailable",e);}
    }
    void checkDxvk(){
        // Restrict diagnostic output to the version field from the two built-in benchmarks.
        String target=activity.getIntent().getStringExtra("deckTarget");
        if(!"Bench/Orbit.exe".equals(target)&&!"Bench/D3D11.exe".equals(target))return;
        File dir=new File(DeckEngine.library(activity),"Bench");
        DeckEngine.work.execute(()->{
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
    private float clientX,clientY;
    private void resetScaledClient(){
        if(scaledClient==null)return;
        scaledClient.setTranslationX(clientX);scaledClient.setTranslationY(clientY);
        scaledClient.setScaleX(1f);scaledClient.setScaleY(1f);scaledClient=null;
    }
    private void scaleClient(android.view.View view,DeskSheetGeometry g){
        if(g==null||view==null||!view.isShown())return;
        if(view!=scaledClient){
            resetScaledClient();
            scaledClient=view;clientX=view.getTranslationX();clientY=view.getTranslationY();
            view.setPivotX(0);view.setPivotY(0);
        }
        float sx=(float)g.w/g.width,sy=(float)g.h/g.height;
        view.setTranslationX(g.l+(clientX-g.left)*sx);view.setTranslationY(g.t+(clientY-g.top)*sy);
        view.setScaleX(sx);view.setScaleY(sy);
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
        if(browser!=null){browser.setAlpha(1f);browser.setScaleX(1f);browser.setScaleY(1f);}
    }
    void lostClient(boolean removed){send("lostClient",removed);}
    private boolean full, cancelledHandoff;
    void prepare(String target){
        cancelledHandoff=false;
        send("prepare",target==null?"":target);
    }
    void resetLaunch(){full=false;send("session",false);}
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
    private void message(String text){sounds.play("notify");Toast.makeText(activity,text,Toast.LENGTH_SHORT).show();}
    private void start(String key){
        String path=system.containsKey(key)?system.get(key):paths.get(key);
        if(path==null&&!key.equals("desktop")){message("This program is no longer in the library.");return;}
        if(page!=null){page.run(path);return;}
        String current=activity.getIntent().getStringExtra("deckTarget");
        if(path==null){restoreGuest();return;}
        host.launchExtra((path.startsWith("C:/")?path:"D:/"+path).replace('/','\\'));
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
        android.view.ViewGroup.LayoutParams p=browser.getLayoutParams();
        if(p.width!=w||p.height!=h){p.width=w;p.height=h;browser.setLayoutParams(p);}
        browser.setTranslationX(x);browser.setTranslationY(y);
        if(browser.getVisibility()!=VISIBLE)browser.setVisibility(VISIBLE);
    }
    void reloadIndex(){
        if(disposed)return;
        if(page!=null){page.refresh();return;}
        DeckEngine.work.execute(()->{DeskApps apps=new DeskApps(activity);post(()->{if(!disposed)catalog(apps);});});
    }
    private void fileRequest(String json){
        DeckEngine.work.execute(()->{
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
                if(reply.optBoolean("ok")){
                    if("trash".equals(op)||"emptyTrash".equals(op))sounds.play("recycle");
                    else if("restore".equals(op)||"extract".equals(op)||"zip".equals(op))sounds.play("notify");
                }else if(!Arrays.asList("roots","list","stat","trashList").contains(op))sounds.play("error");
                send("files",reply);
                if(reply.optBoolean("ok")&&!Arrays.asList("roots","list","stat","read","linuxText","linuxInfo","trashList").contains(req.optString("op"))){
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
    void runDownload(String basename){
        if(!disposed && basename!=null && basename.equals(new File(basename).getName()))runFile("downloads/"+basename);
    }
    private boolean preparing;
    private void runFile(String value){
        if(preparing||disposed||value==null)return;
        if(value.toLowerCase(Locale.ROOT).endsWith(".aexe")){
            DeskStorage selected=storage;
            DeckEngine.work.execute(()->{
                try{
                    String pkg=selected.androidPackage(value);
                    post(()->{if(selected==storage)launchAndroid(pkg);});
                }catch(Exception e){post(()->{if(!disposed)message("This .aexe is invalid or unavailable.");});}
            });return;
        }
        if(!value.toLowerCase(Locale.ROOT).matches(".+\\.(exe|msi|apk)"))return;
        final boolean apk=value.toLowerCase(Locale.ROOT).endsWith(".apk");
        final DeskStorage selected=storage;
        preparing=true;
        send("openingFile",new File(value).getName());
        DeckEngine.work.execute(()->{
            try {
                final File packageFile=apk?selected.prepareApk(value):null;
                final String path=apk?null:selected.prepareLaunch(value);
                post(()->{
                    preparing=false;if(disposed)return;
                    send("openingFile","");
                    if(selected!=storage){message("The workspace changed. Open the file again.");return;}
                    if(apk){
                        GuestApps.choose(activity,packageFile,saved->{
                            if(disposed)return;
                            action("androidApps","");
                            openGuest(saved);
                        });
                        return;
                    }
                    if(page!=null)page.run(path);
                    else if(host!=null)host.launchExtra((path.startsWith("C:/")?path:"D:/"+path).replace('/','\\'));
                });
            }catch(Exception e){
                post(()->{preparing=false;if(!disposed){send("openingFile","");message(e.getMessage()==null?"Cannot open this file.":e.getMessage());}});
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
        new Thread(()->{
            String out;
            try{out=DeskLinux.run(app,command,selected.terminalFolders(cwd));}
            catch(Exception e){out="Could not run command. "+e.getMessage();}
            final String reply=out;
            post(()->{terminalBusy=false;if(!disposed){send("linuxBackend",DeskLinux.implementation());send("linuxResult",reply);send("diskChanged",0);}});
        },"Desktop terminal").start();
    }
    @Override public void onWindowFocusChanged(boolean yes){
        super.onWindowFocusChanged(yes);
        if(yes&&loaded&&!disposed)post(()->{
            if(!disposed&&hasWindowFocus()){send("controls",settings.read());send("filesUpdated",activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED);}
        });
    }

    private com.winlator.cmod.core.DriverCapabilities.Request probe;
    private boolean switching;
    private void chooseDriver(){
        if(switching||DeckEngine.busy.get()){message("Wait for the current operation.");return;}
        new androidx.appcompat.app.AlertDialog.Builder(activity,androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Vulkan driver for WinDeck")
            .setMessage("System uses Android’s driver. Mesa Turnip 26.3.1 adds software multiview for older Adreno GPUs. WinDeck verifies a 3.2 MB community build from TomerGamerTV on GitHub and checks its Vulkan version before switching this workspace. Use System to revert.")
            .setNeutralButton("Cancel",null).setNegativeButton("System",(d,i)->setDriver(false))
            .setPositiveButton("Test Turnip",(d,i)->setDriver(true)).show();
    }
    private void done(String s){
        switching=false;DeckEngine.busy.set(false);
        if(!disposed&&page!=null){page.refresh();page.status(s);message(s);}
    }
    private void setDriver(boolean custom){
        if(!DeckEngine.busy.compareAndSet(false,true))return;
        switching=true;page.status(custom?"Verifying Mesa Turnip 26.3.1…":"Restoring system graphics…");
        activity.getWindow().getDecorView().post(()->DeckEngine.work.execute(()->{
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
        DeckEngine.work.execute(()->{
            try{
                HashMap<String,String> m=com.winlator.cmod.contentdialog.GraphicsDriverConfigDialog.parseGraphicsDriverConfig(c.getGraphicsDriverConfig());
                m.put("version",id);m.put("driverApiVersion",String.valueOf(api));m.put("vulkanVersionAuto",api>=0x403000?"1":"0");
                m.put("vulkanVersion",api>=0x403000?com.winlator.cmod.core.DriverDefaults.vulkanVersion(api):"1."+((api>>12)&1023));
                m.put("experimentalBcn",custom?"0":"1");
                c.setGraphicsDriverConfig(com.winlator.cmod.contentdialog.GraphicsDriverConfigDialog.toGraphicsDriverConfig(m));
                if(!c.saveData())throw new IOException("Could not save driver selection.");
                String version=(api>>22)+"."+((api>>12)&1023);
                DeckEngine.prefs(activity).edit().putString(DeckEngine.useBox(activity)?"driverBox":"driverArm",custom?"Turnip 26.3.1 · Vulkan "+version:"System").apply();
                android.util.Log.i("WinDeck","Selected "+id+" API "+version);
                activity.runOnUiThread(()->done((custom?"Turnip 26.3.1":"System driver")+" selected · Vulkan "+version));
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
        SharedPreferences prefs=DeckEngine.prefs(activity);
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
            case "eventSound":
                sounds.configure(value);
                try{send("soundSettings",new JSONObject().put("scheme",sounds.scheme()).put("level",sounds.level()).put("personal",sounds.personal()));}
                catch(JSONException ignored){}
                return;
            case "media":if(media==null)media=new DeskMedia(this);media.command(storage,value);return;
            case "run":start(value);return;
            case "grantFiles":grantFiles();return;
            case "fs":fileRequest(value);return;
            case "runFile":runFile(value);return;
            case "playCheck":play(false);return;
            case "playOpen":play(true);return;
            case "playSource":
                if("disconnect".equals(value)){
                    DeskStream.spaces.unlink();
                    if(androidWindows.containsKey(DeskSpaceLease.PLAY_ID)){
                        closeAndroid(DeskSpaceLease.PLAY_ID);
                        send("spaceClosed",DeskSpaceLease.PLAY_ID);
                    }
                }else if("device".equals(value)||"linked".equals(value)){
                    if(!DeskStream.spaces.select("linked".equals(value)))message("Connect Android Space first.");
                }
                play(false);return;
            case "androidApps":{
                Activity owner=activity;DeskStorage selected=storage;
                DeckEngine.work.execute(()->{
                    try{
                        long start=android.os.SystemClock.elapsedRealtime();
                        JSONArray rows=new JSONArray();
                        GuestApps.append(owner,rows);
                        JSONArray hostApps=DeskAndroid.apps(owner);
                        appIcons.update(hostApps);
                        for(int r=0;r<hostApps.length();r++)rows.put(hostApps.get(r));
                        // First paint has no dependency on scanning, creating, or mounting C:.
                        String catalog=rows.toString();
                        post(()->{
                            if(disposed||selected!=storage)return;
                            try{send("androidList",new JSONArray(catalog));}
                            catch(JSONException ignored){}
                        });
                        int indexed=0;
                        long scanned=android.os.SystemClock.elapsedRealtime();
                        try{indexed=selected.indexAndroidApps(rows);}
                        catch(IOException unavailable){ /* Windows may not have initialized C: yet. */ }
                        android.util.Log.i("DeskApps","Catalog size="+rows.length()+" loadMs="+(scanned-start)
                                +" linked="+indexed+" indexMs="+(android.os.SystemClock.elapsedRealtime()-scanned));
                        if(indexed>0)post(()->{if(!disposed&&selected==storage)send("androidPaths",rows);});
                    }catch(Exception e){post(()->{if(!disposed)message("Android applications are unavailable.");});}
                });return;
            }
            case "androidLaunch":launchAndroid(value);return;
            case "androidClose":DeskStream.markExplicitClose(value);closeAndroid(value);return;
            case "guestClose":stopGuest(value);return;
            case "androidExternal":DeskAndroid.launch(activity,value);return;
            case "linux":terminal(value);return;
            case "linuxInput":panels.document(value);return;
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
                new androidx.appcompat.app.AlertDialog.Builder(activity,androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                 .setTitle("Shut down WinDeck?").setMessage("Save all work before closing WinDeck. Android will stay on.")
                 .setPositiveButton("Shut down",(d,w)->{sounds.play("logoff");if(host!=null)activity.getIntent().putExtra("deckShutdown",true);
                    if(host!=null)((XServerDisplayActivity)activity).exitApp();else activity.finishAndRemoveTask();})
                 .setNegativeButton("Cancel",null).show();
                return;
            case "leave":activity.moveTaskToBack(true);return;
            case "minimize":activity.moveTaskToBack(true);return;
            case "fullscreen":full=host!=null&&"1".equals(value);return;
            case "end":
                try{
                    int id=Integer.parseInt(value);
                    if(host!=null)host.finishGuest(id);
                    else if(id==0 && page!=null && (DeckEngine.busy.get() || handoff!=null)){
                        cancelledHandoff=handoff!=null;
                        page.cancelOpen();
                    }
                }catch(NumberFormatException ignored){}
                return;
            case "activate":
                if(host!=null)try{host.focusWindow(Integer.parseInt(value));}catch(NumberFormatException ignored){}return;
            case "cycle":if(host!=null)host.cycleWindow();return;
            case "whole":if(host!=null)host.whole("1".equals(value));return;
            case "menu":if(host!=null)activity.onBackPressed();return;
        }
        if(page==null){message("Save and close the Windows session first.");return;}
        switch(k){
            case "get":page.acquire(value);break;
            case "import":page.pick();break;
            case "reports":page.reports();break;
            case "license":page.licenses();break;
            case "profile":page.profiles();break;
            case "turnip":chooseDriver();break;
            case "sarek":
                if(!DeckEngine.useBox(activity)||DeckEngine.busy.get())return;
                new androidx.appcompat.app.AlertDialog.Builder(activity,androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle("Direct3D translation")
                    .setSingleChoiceItems(new String[]{"DXVK 1.10.3 async","DXVK Sarek 1.14.1"},prefs.getBoolean("sarek",false)?1:0,(d,n)->{
                        prefs.edit().putBoolean("sarek",n==1).apply();d.dismiss();state();
                        message("Applies when you next start a DXVK session.");
                    }).setNegativeButton("Cancel",null).show();break;
            case "drivers":ContentDownloadsDialogFragment.showFixed(page.getChildFragmentManager(),ContentsFragment.CATEGORY_XCLIPSE_DRIVERS,page::refresh);break;
            case "configure":
                com.winlator.cmod.container.Container c=DeckEngine.existing(activity,new com.winlator.cmod.container.ContainerManager(activity));
                if(c==null){message("Start a Windows program first to set up the workspace.");break;}
                page.getParentFragmentManager().beginTransaction().replace(R.id.FLFragmentContainer,new ContainerDetailFragment(c.id)).commit();
                break;
            case "library":page.desktop(false);break;
            case "engine":
                if(!DeckEngine.needsBox())return;
                boolean toArm=DeckEngine.useBox(activity);
                new androidx.appcompat.app.AlertDialog.Builder(activity,androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(toArm?"Try the ARM64 workspace?":"Use the Box64 workspace?")
                    .setMessage("Each workspace has a separate C drive. Drive D is shared. Apps installed on the other C drive stay there.")
                    .setPositiveButton("Switch",(d,w)->{prefs.edit().putBoolean("forceArm",toArm).putBoolean("pending",false).apply();page.refresh();})
                    .setNegativeButton("Cancel",null).show();break;
        }
    }
    final class Bridge{
        @JavascriptInterface public void wallpaperFrame(int width,int height){
            if(!disposed&&width>0&&height>0&&width<=8192&&height<=8192)
                android.util.Log.i("DeskTheme","First local video frame "+width+"x"+height);
        }
        @JavascriptInterface public String themeData(String key){
            if(!DeskTheme.preference(key)||disposed)return "";
            return DeckEngine.prefs(activity).getString(key,"");
        }
        @JavascriptInterface public boolean saveThemeData(String key,String json){
            if(!DeskTheme.preference(key)||disposed||json==null||json.length()>65536)return false;
            try{
                JSONObject object=new JSONObject(json);
                SharedPreferences.Editor editor=DeckEngine.prefs(activity).edit().putString(key,object.toString());
                if(DeskTheme.WALL.equals(key)){
                    String id=object.optString("id","theme");
                    editor.putBoolean("customWall",!id.equals("theme"));
                }
                editor.apply();
                return true;
            }catch(JSONException|RuntimeException invalid){return false;}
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
                if(disposed||win==null)return;
                if(phase==0||phase==3){
                    androidSequence=seq;androidStill=null;win.cancelResize();
                    if(phase==3){win.hold(true);return;}
                    android.graphics.Bitmap b=win.snapshot();
                    if(b==null)return;
                    preview.offer(seq,b,()->DeckEngine.work.execute(()->{
                        try{
                            java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                            if(!b.compress(android.graphics.Bitmap.CompressFormat.JPEG,88,bytes))return;
                            byte[] data=bytes.toByteArray();
                            post(()->{if(!disposed&&androidSequence==seq){androidStill=data;motionReady(seq);}});
                        }finally{b.recycle();}
                    }));
                }else if(androidSequence==seq){
                    win.hold(phase==1);
                    if(phase==2){androidSequence=0;androidStill=null;}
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
                if(win==null||seq!=androidSequence)return;
                win.place(visible,x,y,w,h);
                win.postOnAnimation(()->{
                    if(!disposed&&seq==androidSequence&&androidWindows.get(pkg)==win){
                        androidSequence=0;androidStill=null;win.hold(false);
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
        removeCallbacks(landingLimit);
        iosRuntime.dispose();appIcons.release();
        panels.dispose();
        if(lab!=null)lab.dispose();
        if(media!=null)media.dispose();
        new Handler(Looper.getMainLooper()).postDelayed(sounds::release,1300);
        preview.reset();
        pendingFrames.clear();parkedFrames.clear();
        bar.close();
        backdrop.dispose();
        for(GuestPane p:guests.values())p.close();guests.clear();
        for(DeskAndroidWindow w:androidWindows.values())w.release();androidWindows.clear();releaseBrowser();disposed=true;if(probe!=null)probe.close();if(switching)DeckEngine.busy.set(false);removeJavascriptInterface("Desk");super.destroy();}
}
