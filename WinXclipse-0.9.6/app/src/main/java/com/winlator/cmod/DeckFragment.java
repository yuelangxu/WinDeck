package com.winlator.cmod;

import android.app.Activity;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import java.io.File;
import java.nio.file.Files;
import java.util.*;

/** Native home, shared by the phone and tablet layout. Wine is launched only on demand. */
public class DeckFragment extends Fragment {
    static final int BG=0xff0b101a, CARD=0xff171f30, INK=0xfff1f6ff, SUB=0xffa8b6ce, AQUA=0xff71ebcf;
    private LinearLayout feed,library;
    private LinearLayout[] pages;
    private TextView[] tabs;
    private int tab;
    private DeskWeb web;
    private DeskSurface frame;
    private DeskHome home;
    private DeskCatalog catalog;
    private View legacy;

    void offerDesktop(android.content.Intent intent,Runnable ready){
        if(web!=null&&shellActive())web.offer(intent,ready);else ready.run();
    }
    boolean shellActive(){
        return home!=null||web!=null&&web.getVisibility()==View.VISIBLE;
    }
    private void ensureClassic(){
        if(legacy!=null||frame==null)return;
        legacy=createClassic();frame.addView(legacy,0,new FrameLayout.LayoutParams(-1,-1));
        refresh();
    }
    void desktop(boolean value){
        if(frame==null)return;
        if(value&&web==null&&home==null)return;
        if(!value)ensureClassic();
        if(web!=null){
            web.setVisibility(value?View.VISIBLE:View.GONE);web.backdrop.setDesktopVisible(value);web.bar.visibility();
        }
        if(legacy!=null)legacy.setVisibility(value?View.GONE:View.VISIBLE);
        if(value)a().getSupportActionBar().hide();else a().getSupportActionBar().show();
        View decor=a().getWindow().getDecorView();
        decor.setSystemUiVisibility(value? View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION:View.SYSTEM_UI_FLAG_VISIBLE);
        androidx.drawerlayout.widget.DrawerLayout drawer=a().findViewById(R.id.DrawerLayout);
        drawer.setFitsSystemWindows(!value);
        drawer.setDrawerLockMode(value?androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_LOCKED_CLOSED:androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_UNLOCKED);
        drawer.requestApplyInsets();
        if(web!=null){if(value)web.focusHome();else web.hideBrowser();}
    }
    boolean desktopBack(){
        if(home!=null){if(!home.back())a().moveTaskToBack(true);return true;}
        if(web==null)return false;
        if(!shellActive())desktop(true);else web.back();
        return true;
    }

    // Only the first command that needs window services constructs WebView.
    // Put the new host behind the native desktop until files and frames agree.
    void windows(DeskHome source){
        if(frame==null||web!=null||source!=home)return;
        try{
            web=new DeskWeb(a(),this,source);
            frame.addView(web,source==null?frame.getChildCount():frame.indexOfChild(source),
                    new FrameLayout.LayoutParams(-1,-1));
            web.backdrop.attachBelow(web);
            if(catalog!=null)web.catalog(catalog);
            if(source!=null)android.util.Log.i("DeskHome","Window host requested");
        }catch(RuntimeException ex){
            android.util.Log.w("WinDeck","System WebView unavailable",ex);
            if(web!=null){frame.removeView(web);web.destroy();web=null;}
            if(source!=null)finishHome(source);
            desktop(false);
            Toast.makeText(a(),"Window services are unavailable. Using the classic library.",Toast.LENGTH_LONG).show();
        }
    }
    void prepared(DeskWeb sender){
        if(home==null||web!=sender||frame==null)return;
        android.util.Log.i("DeskHome","Window host ready");
        home.prepared(sender);
    }
    void finishHome(DeskHome source){
        if(source==null||source!=home)return;
        home=null;source.close();
        if(frame!=null)frame.removeView(source);
        if(web!=null)web.requestFocus();
    }

    private void selectPage(int selection){
        tab=selection;
        if(feed==null)return;
        for(int j=0;j<tabs.length;j++){
            boolean selected=j==selection;
            pages[j].setVisibility(selected?View.VISIBLE:View.GONE);
            tabs[j].setBackground(box(selected?0xff314663:0xff141e2d,10));
            tabs[j].setTextColor(selected?AQUA:SUB);
        }
        if(feed.getParent() instanceof ScrollView)((ScrollView)feed.getParent()).scrollTo(0,0);
    }
    private TextView message,profileLabel;
    private boolean loading;
    private int scan;
    private final ActivityResultLauncher<String[]> files=registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri->{
        if(uri!=null)install(uri,null);
    });
    int d(int i){return Math.round(getResources().getDisplayMetrics().density*i);}
    MainActivity a(){return (MainActivity)requireActivity();}
    SharedPreferences settings(){return DeskWorkspace.prefs(a());}
    GradientDrawable box(int bg,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(bg);g.setCornerRadius(d(radius));return g;
    }
    void action(View view,int bg,Runnable fn){
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4576dede),box(bg,14),null));
        view.setOnClickListener(v->fn.run());
        view.setFocusable(true);
    }
    LinearLayout line(LinearLayout parent,boolean horizontal){
        LinearLayout l=new LinearLayout(a());l.setOrientation(horizontal?0:1);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if(parent!=null)parent.addView(l,new LinearLayout.LayoutParams(-1,-2));return l;
    }
    void gap(LinearLayout parent,int size){
        View v=new View(a());parent.addView(v,d(size),d(size));
    }
    TextView label(LinearLayout parent,String s,int size,int color,boolean bold){
        TextView v=new TextView(a());v.setText(s);v.setTextColor(color);v.setTextSize(size);
        v.setTypeface(Typeface.create(bold?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
        v.setIncludeFontPadding(false); if(parent!=null)parent.addView(v,-2,-2);return v;
    }
    void section(String name){
        gap(feed,22);TextView v=label(feed,name,18,INK,true);v.setLetterSpacing(-.012f);gap(feed,10);
    }
    void row(LinearLayout parent,String glyph,String title,String detail,String button,int color,Runnable fn){
        LinearLayout l=line(parent,true);action(l,CARD,fn);
        l.setPadding(d(12),d(11),d(13),d(11));l.setMinimumHeight(d(65));
        TextView icon=label(null,glyph,15,color,true);icon.setBackground(box((color&0xffffff)|0x22000000,11));
        icon.setGravity(Gravity.CENTER);l.addView(icon,d(40),d(40));gap(l,12);
        LinearLayout col=line(null,false);l.addView(col,new LinearLayout.LayoutParams(0,-2,1));
        TextView t=label(col,title,15,INK,true);t.setMaxLines(2);t.setEllipsize(TextUtils.TruncateAt.END);
        gap(col,3); TextView sub=label(col,detail,12,SUB,false);sub.setMaxLines(2);sub.setEllipsize(TextUtils.TruncateAt.END);
        gap(l,6);TextView b=label(l,button,13,AQUA,true);b.setGravity(Gravity.CENTER);
        gap(parent,7);
    }
    private View createClassic(){
        LinearLayout base=line(null,true);base.setBackgroundColor(BG);base.setGravity(Gravity.TOP);
        ScrollView left=new ScrollView(a()), scroll=new ScrollView(a());
        left.setVerticalScrollBarEnabled(false);scroll.setVerticalScrollBarEnabled(false);
        base.addView(left,new LinearLayout.LayoutParams(0,-1,1));
        base.addView(scroll,new LinearLayout.LayoutParams(0,-1,1.08f));
        feed=line(null,false);feed.setGravity(Gravity.TOP);scroll.addView(feed,-1,-2);
        LinearLayout panel=line(null,false);
        feed.addView(panel,-1,-2);
        left.setVisibility(View.GONE);
        base.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
            if(feed==null)return;
            boolean wide=r-l>=d(635);
            if(wide!=(left.getVisibility()==View.VISIBLE)){
                ((ViewGroup)panel.getParent()).removeView(panel);
                if(wide)left.addView(panel,-1,-2);
                else feed.addView(panel,0,new LinearLayout.LayoutParams(-1,-2));
                left.setVisibility(wide?View.VISIBLE:View.GONE);
                scroll.scrollTo(0,0);
            }
            int inset=Math.max(0,(r-l-d(wide?1140:640))/2);
            if(base.getPaddingLeft()!=inset) base.setPadding(inset,0,inset,0);
            left.setPadding(d(16),d(6),d(6),d(10));
            feed.setPadding(wide?d(8):d(16),d(6),d(16),d(26));
        });
        LinearLayout hero=line(panel,false);
        hero.setPadding(d(19),d(18),d(14),d(18));hero.setBackground(new DeckArt(true));
        hero.setMinimumHeight(d(157));
        TextView tag=label(hero,"LOCAL WORKSPACE",10,AQUA,true);tag.setLetterSpacing(.14f);
        gap(hero,6);TextView head=label(hero,"Windows desktop",23,INK,true);head.setLetterSpacing(-.026f);
        gap(hero,4);label(hero,DeckEngine.useBox(a())?"Proton 9   /   Box64   /   x86-64":"Proton 9   /   FEX   /   ARM64",12,0xffd6def8,false);
        gap(hero,16);TextView play=label(hero,"Open desktop   →",14,BG,true);play.setGravity(Gravity.CENTER);
        play.setPadding(d(15),0,d(15),0);play.setMinHeight(d(40));
        action(play,AQUA,()->run(null));hero.setOnClickListener(v->run(null));
        gap(panel,10);
        LinearLayout nav=line(panel,true);
        TextView add=label(null,"＋  Import",14,INK,true);
        nav.addView(add,new LinearLayout.LayoutParams(0,d(48),.89f));add.setGravity(Gravity.CENTER);
        action(add,0xff233248,this::pick);
        gap(nav,8);
        profileLabel=label(null,"",14,AQUA,true);profileLabel.setGravity(Gravity.CENTER);
        nav.addView(profileLabel,new LinearLayout.LayoutParams(0,d(48),1.25f));
        action(profileLabel,0xff17283a,this::profiles);
        gap(panel,8);message=label(panel,"",13,AQUA,false);message.setPadding(d(2),d(11),0,0);
        LinearLayout bar=line(feed,true);bar.setPadding(d(4),d(4),d(4),d(4));bar.setBackground(box(0xff141e2d,13));
        String[] options={"Library","Apps","Games","Tests"};
        tabs=new TextView[options.length];pages=new LinearLayout[options.length];
        gap(feed,9);
        for(int j=0;j<options.length;j++){
            final int which=j;
            TextView tv=label(null,options[j],13,INK,true);
            tv.setGravity(Gravity.CENTER);tv.setOnClickListener(v->selectPage(which));
            bar.addView(tv,new LinearLayout.LayoutParams(0,d(38),1));tabs[j]=tv;
            pages[j]=line(feed,false);
        }
        selectPage(tab);
        library=line(pages[0],false);
        row(pages[0],"15","Fifteen","Sliding puzzle  ·  Included","Play",0xff9acfff,()->run("Puzzles/Fifteen.exe"));
        row(pages[0],"✳","Mines","Logic puzzle  ·  Included","Play",0xffffc080,()->run("Puzzles/Mines.exe"));
        row(pages[1],"N","Notepad++","Text editor  ·  8.4 MB","Get",0xff98efae,()->offer("notepad","Notepad++","notepad-plus-plus/notepad-plus-plus","8.9.9.1"));
        row(pages[1],"7z","7-Zip","File manager  ·  1.7 MB installer","Get",0xffc3ccff,()->offer("7zip","7-Zip","ip7z/7zip","26.06"));
        row(pages[1],"J","JPEGView","Image viewer  ·  9 MB","Get",0xffffbd8f,()->offer("jpegview","JPEGView","sylikc/jpegview","1.3.46"));
        label(pages[1],"Import EXE or ZIP files, or install into Program Files or a folder on drive D.",13,SUB,false);
        row(pages[2],"P","The Powder Toy","Physics sandbox  ·  8.7 MB","Get",0xffffab91,()->offer("powder","The Powder Toy","The-Powder-Toy/The-Powder-Toy","100.1.400"));
        row(pages[2],"L","Lix","Action puzzle  ·  25.5 MB","Get",0xffb7adff,()->offer("lix","Lix","SimonN/LixD","0.10.36"));
        row(pages[2],"A","Armagetron Advanced","3D racing  ·  3 MB installer","Get",0xff87e2ff,()->offer("armagetron","Armagetron Advanced","ArmagetronAd/armagetronad","0.2.9.3.1"));

        row(pages[3],"09","Orbit","Direct3D 9  ·  Frame timing","Run",0xff96eed5,()->run("Bench/Orbit.exe"));
        row(pages[3],"11","Shader check","Direct3D 11  ·  Pixel readback","Run",0xff9acfff,()->run("Bench/D3D11.exe"));
        row(pages[3],"≡","Test results","View the latest reports","View",0xffbac8e6,this::reports);
        gap(feed,16);TextView hint=label(feed,"Tap Keys for zoom, typing and controls. Android Back opens the session menu. Find imports on drive D.",13,SUB,false);
        hint.setLineSpacing(d(2),1);gap(feed,12);
        TextView credits=label(feed,"WinDeck 1.2   ·   WinXclipse 0.9.6   ·   Licenses",12,0xff97c9ff,true);
        credits.setMinHeight(d(44));credits.setOnClickListener(v->licenses());
        return base;
    }
    @Override public View onCreateView(LayoutInflater inf,ViewGroup parent,Bundle state){
        frame=new DeskSurface(a());
        if(DeskHome.enabled(a()))try{
            home=new DeskHome(this);frame.addView(home,-1,-1);
        }catch(RuntimeException|OutOfMemoryError ex){
            android.util.Log.w("DeskHome","Use the full desktop",ex);
            if(home!=null)finishHome(home);
        }
        if(home==null)windows(null);
        desktop(home!=null||web!=null);
        return frame;
    }
    @Override public void onResume(){
        super.onResume();a().getSupportActionBar().setTitle("WinDeck");
        if(shellActive()){
            if(web!=null&&!web.borrowed()){web.onResume();web.invalidate();}
            desktop(true);
        }
        refresh();
    }
    @Override public void onDestroyView(){
        if(home!=null)finishHome(home);
        if(web!=null){
            if(web.borrowed())web.abandonHome();
            else{
                if(web.getParent() instanceof ViewGroup)((ViewGroup)web.getParent()).removeView(web);
                web.destroy();
            }
            web=null;
        }
        frame=null;catalog=null;legacy=null;pages=null;tabs=null;
        super.onDestroyView();scan++;feed=null;library=null;message=null;profileLabel=null;
    }
    private boolean cancelled;
    private boolean awaitingWindows;
    boolean awaitingWindows(){return awaitingWindows;}
    void requestWindows(java.util.function.Consumer<Boolean> callback){
        awaitingWindows=true;
        a().requestWindows(this,ok->{
            awaitingWindows=false;
            if(!isAdded()||frame==null)return;
            if(cancelled){cancelledOpenFinished();return;}
            if(!isResumed()){cancelOpen();return;}
            if(web!=null)web.state();
            callback.accept(ok);
        });
    }
    void beginOpening(String target) {
        cancelled=false;
        if(web!=null&&shellActive())web.prepare(target);
        else status("Opening workspace…");
    }
    void phase(String text){
        if(cancelled)return;
        if(web!=null&&shellActive())web.stage(text);else status(text);
    }
    boolean openCancelled(){return cancelled;}
    void cancelledOpenFinished(){
        if(web!=null&&!web.borrowed())web.cancelledOpenFinished(isResumed()&&shellActive());
    }
    void cancelOpen(){
        cancelled=true;
        if(web!=null)web.resetLaunch();
    }
    void status(String text){
        if(web!=null && shellActive())web.status(text);
        if(message==null)return;
        message.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);message.setText(text);
        if(!text.isEmpty() && feed.getParent() instanceof ScrollView)((ScrollView)feed.getParent()).smoothScrollTo(0,0);
        if(!text.isEmpty())message.post(()->{if(message!=null)message.requestRectangleOnScreen(new Rect(0,0,message.getWidth(),message.getHeight()));});
    }
    void refresh(){
        if(!isAdded()||frame==null)return;
        int chosen=settings().getInt("profile",0);
        if(profileLabel!=null)profileLabel.setText((chosen==0?"Auto · ":"")+DeckEngine.names[DeckEngine.effective(a(),chosen)]+"   ▾");
        if(web!=null)web.state();
        if(!loading&&!awaitingWindows&&!DeckEngine.busy.get())status("");
        int token=++scan;
        MainActivity owner=a();
        DeskHome landing=home;
        DeskWorkers.CATALOG.execute(()->{
            DeskApps index=new DeskApps(owner);
            DeskCatalog programs=new DeskCatalog(index);
            DeskHomeModel snapshot=landing==null?null:DeskHome.load(owner,programs);
            Map<String,List<File>> installed=index.installed,games=index.games;
            File drive=index.drive,root=index.root;
            owner.runOnUiThread(()->{
                if(frame==null||token!=scan)return;
                catalog=programs;
                if(web!=null)web.catalog(programs);
                if(landing!=null&&landing==home)landing.index(snapshot);
                if(library==null)return;
                library.removeAllViews();
                for(Map.Entry<String,List<File>> e:installed.entrySet()){
                    String n=e.getKey();List<File> paths=e.getValue();
                    row(library,n.substring(0,1).toUpperCase(Locale.ROOT),n,
                        paths.size()==1?paths.get(0).getName()+"  ·  Installed":paths.size()+" installed programs",
                        paths.size()==1?"Open":"Choose",0xffaccfff,()->choose(drive,paths,n));
                }
                for(Map.Entry<String,List<File>> e:games.entrySet()){
                    String n=e.getKey();List<File> paths=e.getValue();
                    row(library,n.substring(0,1).toUpperCase(Locale.ROOT),n,
                        paths.size()==1?description(n,paths.get(0)):paths.size()+" programs",paths.size()==1?"Open":"Choose",
                        AQUA,()->choose(root,paths,n));
                }
            });
        });
    }
    String description(String dir,File f){
        if("The Powder Toy".equals(dir) && "Powder.exe".equals(f.getName())){
            return (settings().getInt("profile",0)==0 && DeckEngine.auto(a())!=4?"Light  ·  ":"")+"F1 toggles help";
        }
        return f.getName();
    }
    void run(String target){
        if(loading||awaitingWindows||DeckEngine.busy.get())return;
        if(ishost()){
            new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("ARM64 hardware required").setMessage("This Android virtual device can manage your library. Open games on an ARM64 Android phone or tablet.").setPositiveButton("OK",null).show();return;
        }
        if(settings().getBoolean("pending",false)){
            new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("Retry launch?").setMessage("The previous session stopped before its first window. Try Compatibility or keep your settings. Your files will stay on drive D.")
              .setPositiveButton("Compatibility",(d,i)->{settings().edit().putInt("profile",4).putBoolean("pending",false).apply();refresh();DeckEngine.launch(this,target);})
              .setNeutralButton("Retry",(d,i)->DeckEngine.launch(this,target)).setNegativeButton("Cancel",null).show();return;
        }
        DeckEngine.launch(this,target);
    }
    boolean ishost(){return Build.SUPPORTED_ABIS.length>0 && Build.SUPPORTED_ABIS[0].startsWith("x86");}
    void choose(File root,List<File> paths,String title){
        String[] items=new String[paths.size()];
        for(int j=0;j<items.length;j++)items[j]=(root.getName().equals("drive_c")?"C:/":"")+root.toPath().relativize(paths.get(j).toPath()).toString();
        if(items.length==1)run(items[0]);
        else new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle(title).setItems(items,(d,i)->run(items[i])).setNegativeButton("Cancel",null).show();
    }
    void profiles(){
        int vk=DeckEngine.vulkan(a());
        String info=Build.MODEL+"   ·   "+(vk>0?"Vulkan "+(vk>>22)+"."+((vk>>12)&1023):"Vulkan unknown");
        String[] choices=new String[DeckEngine.names.length];
        for(int j=0;j<choices.length;j++)choices[j]=DeckEngine.names[j]+"\n"+(j==0?info:DeckEngine.notes[j]);
        new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("Performance profile")
            .setSingleChoiceItems(choices,settings().getInt("profile",0),(dialog,which)->{
                settings().edit().putInt("profile",which).putBoolean("pending",false).apply();dialog.dismiss();refresh();
            }).setNegativeButton("Cancel",null).setNeutralButton("Advanced",(d,i)->{
                com.google.android.material.navigation.NavigationView menu=a().findViewById(R.id.NavigationView);
                a().onNavigationItemSelected(menu.getMenu().findItem(R.id.main_menu_containers));}).show();
    }
    void pick(){
        if(loading)return;
        new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("Import a Windows program")
            .setMessage("Choose a trusted EXE or ZIP. For portable games, include the whole game folder in the ZIP. The copy in WinDeck is separate from your original. Programs share the same workspace and network access.")
            .setPositiveButton("Choose file",(d,i)->files.launch(new String[]{"*/*"})).setNegativeButton("Cancel",null).show();
    }
    void offer(String key,String title,String repo,String version){
        if(loading)return;
        if(new File(DeskWorkspace.library(a()),title).isDirectory()){
            selectPage(0);status(title+" is in your library.");return;
        }
        new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("Download "+title+"?")
            .setMessage("Version "+version+" from GitHub\n"+repo+"\n\nWinDeck verifies SHA-256 before adding the download to your library. You choose when to launch it.")
            .setPositiveButton("Download",(d,i)->install(null,key)).setNegativeButton("Cancel",null).show();
    }
    void acquire(String key){
        String[][] items={{"powder","The Powder Toy","The-Powder-Toy/The-Powder-Toy","100.1.400"},
            {"lix","Lix","SimonN/LixD","0.10.36"},{"armagetron","Armagetron Advanced","ArmagetronAd/armagetronad","0.2.9.3.1"},
            {"notepad","Notepad++","notepad-plus-plus/notepad-plus-plus","8.9.9.1"},{"7zip","7-Zip","ip7z/7zip","26.06"},
            {"jpegview","JPEGView","sylikc/jpegview","1.3.46"}};
        for(String[] x:items)if(key.equals(x[0])){offer(x[0],x[1],x[2],x[3]);return;}
    }
    void install(Uri input,String key){
        if(loading)return;
        MainActivity owner=a();loading=true;status("Preparing…");
        DeskWorkers.FILES.execute(()->{
            try{
                File f=DeckFiles.install(owner,input,key,s->owner.runOnUiThread(()->status(s)));
                owner.runOnUiThread(()->{loading=false;if(!isAdded())return;selectPage(0);refresh();status(f.getName()+" added to Library.");});
            }catch(Exception ex){
                owner.runOnUiThread(()->{loading=false;status("Could not add the program. "+ex.getMessage());});
            }
        });
    }
    String read(String name){
        try{File f=new File(DeskWorkspace.library(a()),name);
            if(f.isFile()&&f.length()<32768&&!Files.isSymbolicLink(f.toPath()))return new String(Files.readAllBytes(f.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        }catch(Exception ignored){}
        return "No result yet.\n";
    }
    void reports(){
        new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("Graphics reports").setMessage(read("Bench/Orbit-result.txt")+"\n"+read("Bench/D3D11-result.txt"))
            .setPositiveButton("OK",null).show();
    }
    private String labCredits(){
        StringBuilder text=new StringBuilder();
        for(String name:new String[]{"NOTICES.txt","FlatColors-LICENSE.txt","text_cmds-LICENSE.txt"}){
            try(java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(
                    a().getAssets().open("desktop/lab/"+name),java.nio.charset.StandardCharsets.UTF_8))){
                text.append("\n\n").append(name).append("\n");
                String line;while((line=reader.readLine())!=null)text.append(line).append('\n');
            }catch(java.io.IOException missing){android.util.Log.w("WinDeck","Missing notice "+name);}
        }
        return text.toString();
    }
    void licenses(){
        String license="";
        try(java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(a().getAssets().open("deck/LICENCE.txt")))){
            String s;while((s=r.readLine())!=null)license+=s+"\n";
        }catch(Exception ignored){}
        new AlertDialog.Builder(a(),androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert).setTitle("WinDeck").setMessage("Based on WinXclipse and Winlator CMOD. See About in the side menu for runtime credits. WinDeck modifications are GPLv3. Includes Bevel95 artwork and DXVK Sarek. See THIRD_PARTY_NOTICES.md for upstream and image credits. Windows artwork is for private evaluation.\n\nSimon Tatham’s Portable Puzzle Collection\n\n"+license+labCredits())
            .setPositiveButton("OK",null).show();
    }
}
