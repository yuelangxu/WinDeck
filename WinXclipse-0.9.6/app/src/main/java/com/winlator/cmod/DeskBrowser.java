package com.winlator.cmod;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

import java.io.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Native controls and a separate, bridge-free browser. Never navigate DeskWeb to the Internet. */
final class DeskBrowser extends FrameLayout {
    private static final int HOME=0, PAGE=1, DOWNLOADS=2, BLUE=0xff174f83, INK=0xff193655;
    private static final long MIB=1024L*1024L, MAX_BYTES=12288L*MIB;
    private static final ExecutorService network=Executors.newSingleThreadExecutor();
    private volatile Activity activity;
    private final DeskWeb desktop;
    void useActivity(Activity a){
        if(dialog!=null && dialog.isShowing())dialog.dismiss();
        activity=a;
    }
    private WebView web;
    private FrameLayout pages;
    private LinearLayout strip;
    private final java.util.List<WebView> tabs=new java.util.ArrayList<>();
    private final java.util.Map<String,Bitmap> images=new java.util.HashMap<>();
    private final EditText address, search;
    private final TextView title, status, backButton, forwardButton, cancel;
    private final ProgressBar progress;
    private final ScrollView start, downloads;
    private final LinearLayout rows;
    private final Handler main=new Handler(Looper.getMainLooper());
    private int mode=HOME, previous=HOME;
    private boolean busy, downloading;
    private volatile boolean disposed, cancelled;
    private AlertDialog dialog;
    private static final Pattern CHROME_VERSION=Pattern.compile("Chrome/([0-9]+(?:[.][0-9]+){3})");

    DeskBrowser(Activity activity,DeskWeb desktop) {
        super(activity);
        this.activity=activity;
        this.desktop=desktop;
        setBackgroundColor(Color.WHITE);
        setClickable(true);
        setFocusableInTouchMode(true);
        LinearLayout root=column();
        addView(root,new LayoutParams(-1,-1));

        LinearLayout bar=row();
        bar.setBackground(glass(0xfff4faff,0xffb3d1ed,0,0));
        bar.setPadding(dp(5),dp(3),dp(4),dp(3));
        root.addView(bar,-1,dp(44));
        backButton=tool(bar,"←","Back",true,()->back());
        forwardButton=tool(bar,"→","Forward",true,()->{
            if(mode==HOME && web.getUrl()!=null) panel(PAGE);
            else if(mode==PAGE && web.canGoForward()) web.goForward();
        });
        address=field("Search or enter a web address");
        address.setSelectAllOnFocus(true);
        address.setCompoundDrawables(image("browser",18),null,image("search",15),null);
        address.setCompoundDrawablePadding(dp(5));
        bar.addView(address,new LinearLayout.LayoutParams(0,dp(31),1));
        tool(bar,"↻","Refresh",false,()->{
            if(mode==PAGE) web.reload();
            else if(mode==DOWNLOADS) listFiles();
            else home();
        });
        tool(bar,"×","Stop",false,()->{if(mode==PAGE)web.stopLoading();});
        LinearLayout band=row();band.setBackground(glass(0xffe3f2ff,0xffb6d2ed,0,0));
        root.addView(band,-1,dp(36));
        tool(band,"★","Favorites",false,this::favorites);
        HorizontalScrollView tray=new HorizontalScrollView(activity);
        tray.setHorizontalScrollBarEnabled(false);
        strip=row();tray.addView(strip,new FrameLayout.LayoutParams(-2,-1));
        band.addView(tray,new LinearLayout.LayoutParams(0,-1,1));
        TextView plus=tool(band,"+","New tab",false,this::newTab);
        plus.setTextColor(INK);plus.setTextSize(21);
        tool(band,"⌂","Home",false,this::home);
        tool(band,"⇩","Downloads",false,this::showDownloads);
        title=label("Internet Explorer",11,INK);title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(6),0,dp(6),0);
        title.setBackground(glass(0xfff1f8ff,0xffdbeaf8,0,0));
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        root.addView(progress,-1,dp(3));
        FrameLayout content=new FrameLayout(activity);
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        // Keep the native tabs, controls and download manager at device scale.
        // Give only the remote document a desktop-sized CSS viewport.
        pages=new DesktopViewport(activity);
        content.addView(pages,new LayoutParams(-1,-1));
        root.addView(title,-1,dp(19));

        start=new ScrollView(activity);
        start.setFillViewport(true);
        start.setBackground(glass(0xffeaf6ff,Color.WHITE,0,0));
        content.addView(start,new LayoutParams(-1,-1));
        LinearLayout landing=column();
        landing.setGravity(Gravity.CENTER);
        landing.setPadding(dp(16),dp(13),dp(16),dp(18));
        start.addView(landing,new LayoutParams(-1,-2));
        LinearLayout brand=row();
        brand.setGravity(Gravity.CENTER);
        landing.addView(brand,-1,dp(60));
        ImageView logo=new ImageView(activity);logo.setImageDrawable(image("browser",48));
        brand.addView(logo,dp(57),dp(51));
        brand.addView(label("Internet Explorer",23,BLUE));
        LinearLayout box=row();
        landing.addView(box,-1,dp(50));
        search=field("Search the web with Bing");
        box.addView(search,new LinearLayout.LayoutParams(0,dp(42),1));
        box.addView(button("Search",()->navigate(search.getText().toString())));
        LinearLayout links=row();
        links.setGravity(Gravity.CENTER);
        landing.addView(links,-1,dp(52));
        links.addView(button("GitHub",()->navigate("https://github.com/")));
        links.addView(button("7-Zip",()->navigate("https://www.7-zip.org/")));
        links.addView(button("Downloads",this::showDownloads));

        downloads=new ScrollView(activity);
        downloads.setBackgroundColor(0xfff4f9ff);
        content.addView(downloads,new LayoutParams(-1,-1));
        LinearLayout page=column();
        page.setPadding(dp(12),dp(10),dp(12),dp(16));
        downloads.addView(page,new LayoutParams(-1,-2));
        LinearLayout head=row();
        page.addView(head,-1,-2);
        head.addView(label("Downloads",21,BLUE),new LinearLayout.LayoutParams(0,-2,1));
        head.addView(button("Open folder",desktop::openDownloads));
        cancel=button("Cancel",this::cancelDownload);
        head.addView(cancel);
        status=label("",13,INK);
        status.setPadding(0,dp(6),0,dp(12));
        page.addView(status);
        statusText("Saved in WinDeck Downloads. Only run programs you trust.");
        rows=column();
        page.addView(rows,-1,-2);
        newTab();
    }

    private android.graphics.drawable.Drawable image(String key,int size){
        Bitmap b=images.get(key);
        if(b==null)try(InputStream in=activity.getAssets().open("desktop/ie/"+key+".png")){
            b=BitmapFactory.decodeStream(in);if(b==null)return null;
            images.put(key,b);
        }catch(IOException err){return null;}
        android.graphics.drawable.BitmapDrawable icon=new android.graphics.drawable.BitmapDrawable(getResources(),b);
        icon.setBounds(0,0,dp(size),dp(size));return icon;
    }
    private void toolImage(TextView v,String key,int size){
        android.graphics.drawable.Drawable img=image(key,size);
        if(img==null)return;
        v.setText("");v.setBackgroundColor(Color.TRANSPARENT);
        v.setPadding((dp(32)-dp(size))/2,0,0,0);v.setCompoundDrawables(img,null,null,null);
    }
    private void favorites(){
        android.content.SharedPreferences p=activity.getSharedPreferences("browserFavorites",0);
        java.util.ArrayList<String> links=new java.util.ArrayList<>(p.getAll().keySet());
        java.util.Collections.sort(links);
        java.util.ArrayList<String> list=new java.util.ArrayList<>();
        String url=mode==PAGE?web.getUrl():null;
        boolean add=url!=null && secure(url) && url.length()<=2048;
        if(add)list.add(p.contains(url)?"Remove this page from Favorites":"Add this page to Favorites");
        list.add("7-Zip");list.add("GitHub");list.addAll(links);
        new AlertDialog.Builder(activity,android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Favorites").setItems(list.toArray(new String[0]),(d,index)->{
                if(add&&index==0){
                    if(p.contains(url))p.edit().remove(url).apply();
                    else if(links.size()<128)p.edit().putBoolean(url,true).apply();
                    else toast("Remove a favorite first.");
                    return;
                }
                int i=index-(add?1:0);
                navigate(i==0?"https://www.7-zip.org/":i==1?"https://github.com/":links.get(i-2));
            }).setNegativeButton("Close",null).show();
    }
    // Expanding the actual layout viewport before scaling makes responsive
    // pages with width=device-width use their desktop breakpoints too. Android
    // maps taps, scrolling and pinch gestures through the view transformation.
    private static final class DesktopViewport extends FrameLayout {
        DesktopViewport(Context c){super(c);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int width=MeasureSpec.getSize(widthSpec),height=MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(width,height);
            if(width==0||height==0)return;
            float density=getResources().getDisplayMetrics().density;
            float desired=1100*density/width;
            // Limit off-screen work on tall or high-density phone displays.
            float factor=Math.max(1f,Math.min(desired,Math.min(3840f/Math.max(width,height),
                    (float)Math.sqrt(8000000.0/width/height))));
            int w=Math.round(width*factor),h=Math.round(height*factor);
            for(int i=0;i<getChildCount();i++){
                View page=getChildAt(i);
                if(page.getVisibility()==GONE)continue;
                page.setPivotX(0);page.setPivotY(0);
                page.setScaleX(1f/factor);page.setScaleY(1f/factor);
                page.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY));
            }
        }
    }
    private void newTab(){
        if(tabs.size()>=4){toast("Close a tab first. Four tabs are available.");return;}
        if(web!=null){web.setVisibility(GONE);web.onPause();}
        web=new WebView(activity);tabs.add(web);
        pages.addView(web,new LayoutParams(-1,-1,Gravity.LEFT|Gravity.TOP));configureWeb();home();
    }
    private void select(WebView target){
        if(target==web||disposed||!tabs.contains(target))return;
        if(web!=null){web.setVisibility(GONE);web.onPause();}
        web=target;web.onResume();panel(web.getUrl()==null?HOME:PAGE);
    }
    private void disposeTab(WebView page){
        page.stopLoading();page.setDownloadListener(null);page.setWebChromeClient(null);
        page.setWebViewClient(new WebViewClient());pages.removeView(page);page.destroy();
    }
    private void closeTab(WebView target){
        int i=tabs.indexOf(target);if(i<0||disposed)return;
        tabs.remove(i);boolean selected=web==target;
        if(selected)web=null;
        disposeTab(target);
        if(tabs.isEmpty())newTab();
        else if(selected)select(tabs.get(Math.min(i,tabs.size()-1)));
        else update();
    }
    private void drawTabs(){
        strip.removeAllViews();
        for(WebView page:tabs){
            boolean selected=page==web;
            String text=selected&&mode==DOWNLOADS?"Downloads":(selected&&mode==HOME)||page.getUrl()==null?"New Tab":page.getTitle();
            if(TextUtils.isEmpty(text))text=Uri.parse(page.getUrl()).getHost();
            LinearLayout tab=row();
            tab.setBackground(glass(selected?Color.WHITE:0xffe2effa,selected?0xfff0f8ff:0xffb4cfeb,0xff769bbd,3));
            LinearLayout.LayoutParams pos=new LinearLayout.LayoutParams(dp(147),dp(32));pos.topMargin=dp(4);
            strip.addView(tab,pos);
            TextView name=label(text,12,INK);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);
            name.setCompoundDrawables(image("browser",16),null,null,null);name.setCompoundDrawablePadding(dp(6));
            name.setGravity(Gravity.CENTER_VERTICAL);name.setPadding(dp(6),0,0,0);
            name.setOnClickListener(v->select(page));
            tab.addView(name,new LinearLayout.LayoutParams(0,-1,1));
            TextView close=label("×",17,INK);close.setGravity(Gravity.CENTER);close.setContentDescription("Close tab");
            close.setOnClickListener(v->closeTab(page));tab.addView(close,dp(30),-1);
            if(selected&&strip.getParent()!=null)strip.post(()->{if(!disposed&&tab.isAttachedToWindow())
                ((HorizontalScrollView)strip.getParent()).scrollTo(Math.max(0,tab.getRight()-((View)strip.getParent()).getWidth()),0);});
        }
    }
    private void cancelDownload(){
        cancelled=true;
        cancel.setEnabled(false);
        statusText("Stopping download…");
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){
        LinearLayout l=new LinearLayout(activity); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    private LinearLayout row(){
        LinearLayout l=new LinearLayout(activity); l.setGravity(Gravity.CENTER_VERTICAL); return l;
    }
    private GradientDrawable glass(int top,int bottom,int outline,int radius){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top,blend(top,bottom,0.35f),blend(top,bottom,0.74f),bottom});
        if(outline!=0) g.setStroke(dp(1),outline);
        g.setCornerRadius(dp(radius)); return g;
    }
    private static int blend(int a,int b,float f){
        return Color.rgb((int)(Color.red(a)*(1-f)+Color.red(b)*f),
                (int)(Color.green(a)*(1-f)+Color.green(b)*f),
                (int)(Color.blue(a)*(1-f)+Color.blue(b)*f));
    }
    private TextView label(String text,int size,int color){
        TextView v=new TextView(activity);
        v.setText(text); v.setTextColor(color); v.setTextSize(size); v.setTypeface(Typeface.SANS_SERIF);
        return v;
    }
    private TextView button(String text,Runnable click){
        TextView b=label(text,13,BLUE);
        b.setGravity(Gravity.CENTER); b.setSingleLine(); b.setMinHeight(dp(36));
        b.setPadding(dp(9),0,dp(9),0);
        b.setBackground(glass(Color.WHITE,0xffdceefe,0xff93b8d6,4));
        b.setFocusable(true);
        b.setOnClickListener(v->click.run());
        return b;
    }
    private TextView tool(LinearLayout bar,String icon,String name,boolean round,Runnable click){
        TextView b=button(icon,click);
        b.setContentDescription(name); b.setPadding(0,0,0,0); b.setTextSize(round?22:23);
        b.setMinHeight(0);
        if(round){
            b.setTextColor(Color.WHITE);
            b.setBackground(glass(0xff64c1ff,0xff004399,0xff17518e,20));
            b.setTypeface(Typeface.DEFAULT_BOLD);
        }else b.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(32),dp(32));
        if(round)p.rightMargin=dp(3);
        bar.addView(b,p);
        if(!name.equals("New tab"))toolImage(b,name.toLowerCase(Locale.ROOT),round?32:22);
        return b;
    }
    private EditText field(String hint){
        EditText f=new EditText(activity);
        f.setSingleLine(); f.setTextSize(14); f.setTextColor(INK); f.setHintTextColor(0xff587287);
        f.setHint(hint); f.setPadding(dp(8),0,dp(6),0);
        f.setBackground(glass(0xfff8fcff,Color.WHITE,0xff7698b8,3));
        f.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        f.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        f.setOnEditorActionListener((v,id,event)->{
            if(event!=null && (event.getKeyCode()!=KeyEvent.KEYCODE_ENTER || event.getAction()!=KeyEvent.ACTION_DOWN)) return false;
            navigate(v.getText().toString()); return true;
        });
        return f;
    }
    private void blur(){
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(),0);
        requestFocus();
    }
    private void panel(int next){
        if(disposed)return;
        if(next==DOWNLOADS && mode!=DOWNLOADS)previous=mode;
        mode=next; blur();
        start.setVisibility(mode==HOME?VISIBLE:GONE);
        web.setVisibility(mode==PAGE?VISIBLE:GONE);
        downloads.setVisibility(mode==DOWNLOADS?VISIBLE:GONE);
        if(mode==DOWNLOADS)listFiles();
        update();
    }
    void home(){if(!disposed){search.setText(""); panel(HOME);}}
    void showDownloads(){panel(DOWNLOADS);}
    boolean back(){
        if(disposed || mode==HOME)return false;
        if(mode==DOWNLOADS)panel(previous);
        else if(web.canGoBack()) {blur(); web.goBack();}
        else home();
        return true;
    }
    void dispose(){
        if(disposed)return;
        disposed=true;
        cancelled=true;
        if(dialog!=null)dialog.dismiss();
        main.removeCallbacksAndMessages(null);
        for(WebView page:tabs)disposeTab(page);
        tabs.clear();images.clear();
    }
    private void update(){
        if(disposed||web==null)return;
        String url=web.getUrl();
        if(!address.hasFocus())address.setText(mode==PAGE && url!=null?url:"");
        String host=url==null?"":Uri.parse(url).getHost();
        title.setText(mode==HOME?"New Tab  ·  Internet Explorer":mode==DOWNLOADS?
            "View downloads  ·  WinDeck":(host==null?"":host+"   |   ")+
                    (web.getTitle()==null?"Loading…":web.getTitle()));
        backButton.setEnabled(mode!=HOME);
        forwardButton.setEnabled(mode==PAGE?web.canGoForward():mode==HOME && url!=null);
        toolImage(backButton,backButton.isEnabled()?"back":"back_disabled",32);
        toolImage(forwardButton,forwardButton.isEnabled()?"forward":"forward_disabled",32);
        drawTabs();
        progress.setVisibility(mode==PAGE && web.getProgress()<100?VISIBLE:INVISIBLE);
    }
    private void toast(String t){
        if(!disposed && !activity.isFinishing())Toast.makeText(activity,t,Toast.LENGTH_SHORT).show();
    }
    private void navigate(String raw){
        String input=raw.trim();
        if(input.isEmpty()||disposed)return;
        blur();
        if(input.regionMatches(true,0,"http://",0,7)) input="https://"+input.substring(7);
        else if(!input.regionMatches(true,0,"https://",0,8)){
            if(input.matches("(?i)^[a-z][a-z0-9+.\\-]*:.*") && !input.matches("^[^/ ]+\\.[^/ ]+:\\d+(/.*)?$")){
                toast("Only HTTPS links are supported."); return;
            }
            if(input.matches("[^\\s/]+\\.[^\\s/]+(/\\S*)?"))input="https://"+input;
            else input="https://www.bing.com/search?q="+Uri.encode(input);
        }
        if(!secure(input)){toast("Enter a valid HTTPS address.");return;}
        if(installable(Uri.parse(input).getLastPathSegment())){
            confirm(input,null,null,-1);
            return;
        }
        panel(PAGE);
        address.setText(input);
        web.loadUrl(input);
    }
    private static boolean secure(String url){
        try{
            URI u=URI.create(url);
            String host=u.getHost();
            return "https".equalsIgnoreCase(u.getScheme()) && host!=null && u.getRawUserInfo()==null
                    && u.getPort()<=65535 && !host.toLowerCase(Locale.ROOT).endsWith(".invalid")
                    && !"appassets.androidplatform.net".equalsIgnoreCase(host);
        }catch(RuntimeException invalid){return false;}
    }
    private void configureDesktopIdentity(WebSettings settings){
        Matcher chromium=CHROME_VERSION.matcher(settings.getUserAgentString());
        String version=chromium.find()?chromium.group(1):null;
        android.content.pm.PackageInfo engine=WebView.getCurrentWebViewPackage();
        if(engine!=null && engine.versionName!=null && engine.versionName.matches("[0-9]+(?:[.][0-9]+){3}"))
            version=engine.versionName;
        if(version==null)return;
        String major=version.substring(0,version.indexOf('.'));
        // Desktop Chromium freezes the Windows token at NT 10.0 for both 10 and
        // 11. The platform-version hint distinguishes Windows 11 on opt-in sites.
        settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                +"(KHTML, like Gecko) Chrome/"+major+".0.0.0 Safari/537.36");
        boolean hints=desktopMetadata(settings,major,version);
        android.util.Log.i("DeskBrowser","Desktop Chromium "+major+", Windows client hints="+hints);
    }

    private static boolean desktopMetadata(WebSettings settings,String major,String version){
        try{
            if(!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA))return false;
            java.util.List<UserAgentMetadata.BrandVersion> brands=new java.util.ArrayList<>();
            for(String name:new String[]{"Chromium","Google Chrome"}){
                brands.add(new UserAgentMetadata.BrandVersion.Builder()
                        .setBrand(name).setMajorVersion(major).setFullVersion(version).build());
            }
            UserAgentMetadata data=new UserAgentMetadata.Builder()
                    .setBrandVersionList(brands).setFullVersion(version)
                    .setPlatform("Windows").setPlatformVersion("13.0.0")
                    .setArchitecture("x86").setBitness(64).setWow64(false)
                    .setModel("").setMobile(false).build();
            WebSettingsCompat.setUserAgentMetadata(settings,data);
            return true;
        }catch(RuntimeException unsupported){
            android.util.Log.w("DeskBrowser","The WebView provider declined desktop client hints",unsupported);
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @SuppressWarnings("deprecation")
    private void configureWeb(){
        WebSettings prefs=web.getSettings();
        configureDesktopIdentity(prefs);
        prefs.setAllowContentAccess(false);
        prefs.setAllowFileAccess(false);
        prefs.setAllowFileAccessFromFileURLs(false);
        prefs.setAllowUniversalAccessFromFileURLs(false);
        prefs.setGeolocationEnabled(false);
        prefs.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        prefs.setSafeBrowsingEnabled(true);
        prefs.setJavaScriptCanOpenWindowsAutomatically(false);
        // User-initiated target=_blank links stay here and pass through the
        // same navigation policy and download listener as normal links.
        prefs.setSupportMultipleWindows(false);
        prefs.setDomStorageEnabled(true);
        prefs.setJavaScriptEnabled(true);
        prefs.setUseWideViewPort(true);
        prefs.setLoadWithOverviewMode(true);
        prefs.setTextZoom(100);
        prefs.setSupportZoom(true);
        prefs.setBuiltInZoomControls(true);
        prefs.setDisplayZoomControls(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){
                String url=r.getUrl().toString();
                if(!secure(url))return true;
                if(w==web && isShown() && mode==PAGE && r.isForMainFrame() && r.hasGesture()
                        && "GET".equalsIgnoreCase(r.getMethod()) && installable(r.getUrl().getLastPathSegment())){
                    confirm(url,null,null,-1);
                    return true;
                }
                return false;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w,String url){return !secure(url);}
            @Override public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){
                if(secure(r.getUrl().toString()))return null;
                return new WebResourceResponse("text/plain","utf-8",403,"Forbidden",
                        java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
            @Override public void onPageStarted(WebView w,String url,Bitmap icon){update();}
            @Override public void onPageFinished(WebView w,String url){update();}
            @Override public void onReceivedSslError(WebView w,SslErrorHandler h,android.net.http.SslError e){
                h.cancel(); toast("The site's certificate could not be verified.");
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onPermissionRequest(PermissionRequest request){request.deny();}
            @Override public void onGeolocationPermissionsShowPrompt(String origin,GeolocationPermissions.Callback callback){
                callback.invoke(origin,false,false);
            }
            @Override public boolean onShowFileChooser(WebView w,ValueCallback<Uri[]> callback,FileChooserParams p){
                callback.onReceiveValue(null);return true;
            }
            @Override public void onReceivedTitle(WebView w,String text){update();}
            @Override public void onProgressChanged(WebView w,int value){
                if(disposed||w!=web)return;
                progress.setProgress(value);
                progress.setVisibility(mode==PAGE && value<100?VISIBLE:INVISIBLE);
            }
        });
        final WebView source=web;
        web.setDownloadListener((url,ua,disposition,mime,size)->{
            if(web==source && mode==PAGE && isShown())confirm(url,disposition,mime,size);
        });
    }

    private static boolean program(String name){
        if(name==null)return false;
        String n=name.toLowerCase(Locale.ROOT);
        return n.endsWith(".exe")||n.endsWith(".msi")||n.endsWith(".apk");
    }
    private static boolean installable(String name){
        return program(name)||(name!=null&&name.toLowerCase(Locale.ROOT).matches(".*[.](zip|ipa|ogg|mp3|wav|jpg|png|webp|flac)"));
    }
    private static String filename(String url,String disposition,String mime){
        String path=Uri.parse(url).getLastPathSegment();
        String suggestion=URLUtil.guessFileName(url,disposition,mime);
        // On pre-Android 15, guessFileName can turn a generic octet-stream
        // response into a .bin, even if the download is a Windows installer.
        if(disposition!=null){
            Matcher encoded=Pattern.compile("(?i)(?:^|;)\\s*filename\\*\\s*=\\s*UTF-8'[^']*'([^;]+)").matcher(disposition);
            Matcher plain=Pattern.compile("(?i)(?:^|;)\\s*filename\\s*=\\s*(?:\"([^\"]+)\"|([^;]+))").matcher(disposition);
            if(encoded.find())suggestion=Uri.decode(encoded.group(1).trim());
            else if(plain.find())suggestion=plain.group(1)!=null?plain.group(1):plain.group(2).trim();
        }
        if(!installable(suggestion) && installable(path))suggestion=path;
        String name=suggestion.replaceAll("[^\\p{L}\\p{M}\\p{N} _.+\\-\\[\\]]","_")
                .replaceAll("^[ .-]+|[ .]+$","");
        int idx=name.lastIndexOf('.');
        String ext=idx>0 && name.length()-idx<=12?name.substring(idx):"";
        String stem=name.substring(0,name.length()-ext.length());
        if(stem.length()>60)stem=stem.substring(0,60);
        stem=stem.replaceAll("[ .]+$","");
        if(stem.isEmpty())stem="Download";
        if(stem.matches("(?i)(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]) *(\\..*)?")
                ||stem.matches("(?i)Android|System Volume Information"))stem="_"+stem;
        return stem+ext;
    }
    private static File available(File dir,String name)throws IOException{
        int i=name.lastIndexOf('.');
        String prefix=i>0?name.substring(0,i):name, ext=i>0?name.substring(i):"";
        for(int n=0;n<1000;n++){
            File f=new File(dir,prefix+(n==0?"":" ["+n+"]")+ext);
            if(!Files.exists(f.toPath(),LinkOption.NOFOLLOW_LINKS))return f;
        }
        throw new IOException("Too many files with this name.");
    }
    private String size(long bytes){return Formatter.formatShortFileSize(activity,bytes);}
    private void confirm(String url,String disposition,String mime,long length){
        if(disposed || activity.isFinishing() || (dialog!=null && dialog.isShowing()))return;
        if(!secure(url)){toast("Only HTTPS downloads are supported.");return;}
        if(busy){toast("Another transfer is in progress.");showDownloads();return;}
        if(length>MAX_BYTES){toast("The download exceeds 12 GB.");return;}
        String name=filename(url,disposition,mime);
        String userAgent=web.getSettings().getUserAgentString();
        String origin=mode==PAGE?web.getUrl():null;
        dialog=new AlertDialog.Builder(activity).setTitle("Save to WinDeck Downloads?")
                .setMessage(name+(length>0?"  ·  "+size(length):"")+"\n"+URI.create(url).getHost()+
                        "\n\nOnly save files from sources you trust. Programs will not run automatically.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Save",(d,w)->{
                    if(busy||disposed)return;
                    busy=downloading=true;cancelled=false;
                    statusText("Connecting…");showDownloads();
                    network.execute(()->download(url,userAgent,name,origin));
                }).show();
    }
    private void statusText(String text){
        status.setText(text);
        cancel.setVisibility(downloading?VISIBLE:GONE);
        cancel.setEnabled(!cancelled);
    }
    private void report(String message){
        if(!disposed)main.post(()->{if(!disposed)statusText(message);});
    }
    private void finish(String message,boolean filesChanged){
        if(disposed)return;
        main.post(()->{
            if(disposed)return;
            busy=downloading=cancelled=false;
            statusText(message);
            if(mode==DOWNLOADS)listFiles();
            else toast(message);
            if(filesChanged)desktop.downloadsChanged();
        });
    }
    private static boolean sameSource(String source,String destination){
        if(source==null||!secure(source)||!secure(destination))return false;
        URI a=URI.create(source),b=URI.create(destination);
        return a.getHost().equalsIgnoreCase(b.getHost()) &&
                (a.getPort()<0?443:a.getPort())==(b.getPort()<0?443:b.getPort());
    }
    private HttpsURLConnection open(String url,String agent,String source)throws IOException{
        for(int hops=0;hops<=6;hops++){
            if(cancelled)throw new InterruptedIOException();
            if(!secure(url))throw new IOException("The server redirected to an unsafe URL.");
            HttpsURLConnection conn=(HttpsURLConnection)URI.create(url).toURL().openConnection();
            boolean success=false;
            try{
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setUseCaches(false);
                conn.setRequestProperty("User-Agent",agent);
                conn.setRequestProperty("Accept-Encoding","identity");
                // A web login applies only to an exact same-origin HTTPS GET.
                // Discard the source at the first cross-origin redirect.
                if(sameSource(source,url)){
                    String cookies=CookieManager.getInstance().getCookie(url);
                    if(cookies!=null&&!cookies.isEmpty())conn.setRequestProperty("Cookie",cookies);
                }else source=null;
                int code=conn.getResponseCode();
                if(code==200){success=true;return conn;}
                String next=conn.getHeaderField("Location");
                if((code==301||code==302||code==303||code==307||code==308)&&next!=null){
                    url=URI.create(url).resolve(next).toString();
                }else throw new IOException("The server returned HTTP "+code+".");
            }finally{if(!success)conn.disconnect();}
        }
        throw new IOException("Too many redirects.");
    }
    private void download(String url,String agent,String name,String source){
        File partial=null;
        HttpsURLConnection conn=null;
        try{
            File folder=DeskStorage.downloads(activity);
            conn=open(url,agent,source);
            long expected=conn.getContentLengthLong(), space=folder.getUsableSpace()-64*MIB;
            long limit=Math.min(MAX_BYTES,space);
            if(expected>MAX_BYTES)throw new IOException("The download exceeds 12 GB.");
            if(expected>space)throw new IOException("Insufficient free space.");
            if(installable(name)&&conn.getContentType()!=null &&
                    conn.getContentType().toLowerCase(Locale.ROOT).startsWith("text/html"))
                throw new IOException("This link returned a web page instead of a file.");
            if(!folder.equals(DeskStorage.downloads(activity)))throw new IOException("Downloads storage changed.");
            partial=File.createTempFile(".download-",".part",folder);
            long total=0,last=0;
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            try(InputStream in=conn.getInputStream();
                    OutputStream out=Files.newOutputStream(partial.toPath(),java.nio.file.StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                byte[] buf=new byte[65536];
                int n;
                while(!cancelled && (n=in.read(buf))!=-1){
                    total+=n;
                    if(total>limit)throw new IOException("Download exceeds available space or the 12 GB limit.");
                    out.write(buf,0,n);
                    sha.update(buf,0,n);
                    long now=SystemClock.elapsedRealtime();
                    if(now-last>300){
                        report(name+"  ·  "+size(total)+(expected>0?" of "+size(expected):""));
                        last=now;
                    }
                }
            }
            if(cancelled)throw new InterruptedIOException();
            if(total==0 || expected>0 && expected!=total)throw new IOException("The file was incomplete.");
            check(partial);
            File file=available(folder,name);
            Files.move(partial.toPath(),file.toPath());
            partial=null;
            StringBuilder hex=new StringBuilder();
            for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
            activity.getSharedPreferences("BrowserHashes",Context.MODE_PRIVATE).edit()
                    .putString(file.getName(),hex.toString()).apply();
            finish("Saved "+file.getName()+"  ·  "+size(total),true);
        }catch(Exception e){
            finish(cancelled?"Download cancelled.":e instanceof IOException && e.getClass()==IOException.class?
                    e.getMessage():"Could not download this file. Check the HTTPS link and connection.",false);
        }finally{
            if(conn!=null)conn.disconnect();
            if(partial!=null)try{check(partial);partial.delete();}catch(IOException|SecurityException unavailable){}
        }
    }
    private void listFiles(){
        rows.removeAllViews();
        final File folder;
        try{folder=DeskStorage.downloads(activity);}
        catch(IOException|SecurityException unavailable){
            rows.addView(label("Downloads storage is unavailable.",14,BLUE));return;
        }
        File[] files=folder.listFiles(f->!f.getName().startsWith(".") &&
                Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS));
        if(files==null||files.length==0){rows.addView(label("No downloads yet.",14,BLUE));return;}
        Arrays.sort(files,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
        for(File file:files){
            LinearLayout item=column();
            item.setPadding(dp(10),dp(9),dp(10),dp(9));
            item.setBackground(glass(Color.WHITE,0xfff7fbff,0xffc5dcec,5));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
            p.bottomMargin=dp(9); rows.addView(item,p);
            String name=file.getName();
            TextView caption=label(name+"  ·  "+size(file.length()),15,INK);
            caption.setTypeface(Typeface.DEFAULT_BOLD);
            item.addView(caption);
            String hash=activity.getSharedPreferences("BrowserHashes",Context.MODE_PRIVATE).getString(name,null);
            if(hash!=null){
                TextView digest=label("SHA-256 at download   "+hash,11,0xff506980);
                digest.setTextIsSelectable(true);item.addView(digest);
            }
            HorizontalScrollView scroll=new HorizontalScrollView(activity);
            LinearLayout actions=row();
            actions.setPadding(0,dp(7),0,0);
            scroll.addView(actions);item.addView(scroll,-1,-2);
            if(program(name))actions.addView(button("Run",()->runFile(file)));
            actions.addView(button("Show in folder",desktop::openDownloads));
            if(Build.VERSION.SDK_INT>=29 || activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)
                actions.addView(button("Copy to Android Downloads",()->exportFile(file)));
            actions.addView(button("Delete",()->{
                if(busy||disposed)return;
                dialog=new AlertDialog.Builder(activity).setTitle("Delete this download?")
                        .setMessage(name+"\n\nThis deletes the copy in WinDeck Downloads.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Delete",(d,w)->{
                            if(disposed||busy)return;
                            try{check(file);}catch(IOException|SecurityException unavailable){
                                statusText("This download is no longer available.");listFiles();return;
                            }
                            if(file.delete()){
                                activity.getSharedPreferences("BrowserHashes",Context.MODE_PRIVATE).edit().remove(name).apply();
                                statusText("Deleted "+name);
                                desktop.downloadsChanged();
                            }else statusText("Could not delete this download.");
                            listFiles();
                        }).show();
            }));
            for(int i=0;i<actions.getChildCount();i++){
                View v=actions.getChildAt(i);
                v.setEnabled(!busy);
                v.setAlpha(busy?.5f:1f);
            }
        }
    }
    private void runFile(File file){
        if(disposed||busy)return;
        try{
            check(file);
            if(program(file.getName()))desktop.runDownload(file.getName());
        }catch(IOException|SecurityException gone){
            statusText("This download is no longer available.");
            listFiles();
        }
    }
    private void check(File file)throws IOException{
        File folder=DeskStorage.downloads(activity);
        if(!folder.equals(file.getParentFile())||!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)
                || !file.getCanonicalFile().equals(file))
            throw new IOException("File unavailable.");
    }
    private void exportFile(File file){
        if(disposed||busy)return;
        busy=true; statusText("Copying to Android Downloads…");listFiles();
        network.execute(()->{
            try{
                check(file);
                if(Build.VERSION.SDK_INT>=29)exportMedia(file);
                else exportLegacy(file);
                finish("Copied "+file.getName()+" to Android Downloads.",false);
            }catch(Exception e){finish("Could not copy the file. The private download is safe.",false);}
        });
    }
    @android.annotation.TargetApi(29)
    private void exportMedia(File file)throws IOException{
        ContentResolver resolver=activity.getContentResolver();
        String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(file).toString()).toLowerCase(Locale.ROOT));
        ContentValues item=new ContentValues();
        item.put(MediaStore.MediaColumns.DISPLAY_NAME,file.getName());
        item.put(MediaStore.MediaColumns.MIME_TYPE,type==null?"application/octet-stream":type);
        item.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/");
        item.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri dest=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,item);
        if(dest==null)throw new IOException();
        boolean complete=false;
        try{
            try(OutputStream out=resolver.openOutputStream(dest,"w")){
                if(out==null)throw new IOException();
                Files.copy(file.toPath(),out);
            }
            item.clear();item.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(resolver.update(dest,item,null,null)!=1)throw new IOException();
            complete=true;
        }finally{if(!complete)resolver.delete(dest,null,null);}
    }
    @SuppressWarnings("deprecation")
    private void exportLegacy(File file)throws IOException{
        File dir=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if(!dir.mkdirs()&&!dir.isDirectory())throw new IOException();
        File temp=File.createTempFile(".windeck-",".part",dir);
        try{
            try(OutputStream out=new FileOutputStream(temp)){Files.copy(file.toPath(),out);}
            Files.move(temp.toPath(),available(dir,file.getName()).toPath());
        }finally{temp.delete();}
    }
}
