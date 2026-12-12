package com.winlator.cmod;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.JSONObject;
import local.windeck.ios.DeckBundle;
import local.windeck.ios.DeckCatalog;
import local.windeck.ios.DeckPreflight;
import local.windeck.ios.DeckResource;
import java.io.*;
import java.util.Locale;

/** A single review window owns the last inspected snapshot. Closed or stale selections cannot launch. */
final class DeskIosRuntime {
    private static final String ROOT="iosapps/";
    private static final String CATALOG="65c100416f582c7dbaf46e81d63e4495c7d548d16fba5b4d4c635121dd3e1031";
    private static final String BUNDLED="Basic|Pressure|Temperature|Rating|Meter|Track|PixelDesk";
    private static final String DOCUMENTS="Beacon|Orbit|One|Six";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Context app;
    private final DeskWeb web;
    private final DeskPanels panels;
    private boolean disposed;
    private int generation,sequence;
    private DeckPreflight pending;
    private DeckResource selectedImage;
    private final Runnable expiry = this::expire;
    private void expire(){
        int seq = sequence;
        dismiss();
        web.iosNotice(seq,"The review expired. Select the package again.",false);
    }

    DeskIosRuntime(DeskWeb web, DeskPanels panels){
        this.web=web; this.panels=panels;
        app=web.getContext().getApplicationContext();
    }

    private DeckCatalog policy() throws IOException {
        try(InputStream in=app.getAssets().open(ROOT+"lab07-v1.txt")){
            return DeckCatalog.fromHostAsset(dev.windeck.mac.Runner.read(in,DeckCatalog.MAX_BYTES),CATALOG);
        }
    }
    private DeckPreflight embedded(String key) throws IOException {
        if(!key.matches(BUNDLED))throw new IOException();
        try(InputStream in=app.getAssets().open(ROOT+key+".ipa.bin")){
            return DeckPreflight.readIpa(in,policy());
        }
    }
    private DeckResource image(String name) throws IOException {
        if(!name.matches(DOCUMENTS))throw new IOException();
        try(InputStream in=app.getAssets().open(ROOT+name+".qoi.bin")){
            return DeckResource.readQoi(in);
        }
    }

    // A tap on a bundled sample names the exact packaged asset. There is no guest-supplied path.
    void sample(String key,String document){
        if(disposed || key==null || !key.matches(BUNDLED))return;
        DeckEngine.work.execute(()->{
            try(DeckPreflight p=embedded(key)){
                if(!key.equals(p.name)||p.status!=DeckPreflight.Status.AWAITING_SELECTION)throw new IOException();
                DeckResource resource="PixelDesk".equals(key)?image(document):null;
                DeckBundle bundle=p.confirmSelection(p.selectionId);
                ui.post(()->launch(bundle,resource,0));
            } catch (IOException|IllegalArgumentException|IllegalStateException ex) {
                ui.post(()->{if(!disposed)web.panelAction("toolError","This packaged example is not available.");});
            }
        });
    }

    private void launch(DeckBundle bundle,DeckResource resource,int seq){
        if(disposed||!web.isShown()||web.getParent()==null || (seq!=0&&seq!=sequence))return;
        String key="ios:"+bundle.name;
        if(resource!=null)key+="-"+resource.sha256.substring(0,8);
        if(!panels.ios(key,bundle,resource)){
            web.panelAction("toolError","Close another iOS window first."); return;
        }
        Log.i("DeskIOS","Window "+bundle.name+" "+bundle.width()+"x"+bundle.height()+" selection="+(seq!=0));
        web.iosWindow(key,bundle.name,bundle.width(),bundle.height(),seq);
    }

    void inspect(DeskStorage store,String path,String version,int seq){
        dismiss();
        if(disposed||path==null||path.isEmpty()||seq<=0)return;
        int ticket=generation;
        sequence=seq;
        final Activity owner=web.ownerActivity();
        DeckEngine.work.execute(()->{
            DeckPreflight p=null;
            DeckResource doc=null;
            try{
                boolean qoi=path.toLowerCase(Locale.ROOT).endsWith(".qoi");
                if(qoi){
                    try(InputStream in=store.openNote(path,version)){
                        doc=DeckResource.readQoi(in);
                    }
                    p=embedded("PixelDesk");
                }else if(path.endsWith(".app")){
                    p=LabIosProgram.reviewApp(store,app.getCacheDir(),path,policy());
                }else if(path.toLowerCase(Locale.ROOT).endsWith(".ipa")){
                    if(store.mediaFile(path).length()<=DeckBundle.MAX_IPA_BYTES){
                        try(InputStream in=store.openNote(path,version)){
                            p=DeckPreflight.readIpa(in,policy());
                        }
                    }
                }else throw new IOException();
                if(p!=null&&p.status==DeckPreflight.Status.AWAITING_SELECTION){
                    final DeckPreflight review=p;
                    final DeckResource image=doc;
                    ui.post(()->show(ticket,seq,review,image));
                    return;
                }
                if(p!=null){
                    p.close();
                    if(p.status==DeckPreflight.Status.UNREVIEWED){
                        ui.post(()->{if(valid(ticket,seq))web.iosNotice(seq,"Not reviewed for this runtime.",false);});
                        return;
                    }
                }
                if(qoi)throw new IOException();
                // Keep the separate legacy architecture inspector and opt-in touchHLE path.
                ui.post(()->{if(valid(ticket,seq))DeskIos.inspect(owner,web,store,path,seq);});
            }catch(Exception unavailable){
                if(p!=null)p.close();
                ui.post(()->{
                    if(!valid(ticket,seq))return;
                    if(path.endsWith(".app")) DeskIos.inspect(owner,web,store,path,seq);
                    else web.iosNotice(seq,"Unsupported package or changed file. Select it again.",false);
                });
            }
        });
    }

    private boolean valid(int ticket,int seq){
        return !disposed&&sequence==seq&&ticket==generation;
    }
    private void show(int ticket,int seq,DeckPreflight p,DeckResource doc){
        if(!valid(ticket,seq)){p.close();return;}
        pending=p;selectedImage=doc;
        try{
            JSONObject status=new JSONObject().put("seq",seq).put("review",true)
                    .put("name",p.name).put("app",p.bundleId).put("digest",p.executableSha256)
                    .put("selection",p.selectionId).put("profile",p.profile)
                    .put("document",doc==null?"":doc.width+" × "+doc.height+" · "+doc.sha256);
            web.iosEvent(status);
            ui.postDelayed(expiry,120000);
        }catch(Exception invalid){dismiss();}
    }

    void select(int seq,String selection,String document){
        DeckPreflight review=pending;
        if(review==null||disposed||seq!=sequence||!review.selectionId.equals(selection))return;
        final int ticket=generation;
        final DeckResource previous=selectedImage;
        pending=null;selectedImage=null;ui.removeCallbacks(expiry);
        try{
            DeckBundle bundle=review.confirmSelection(selection);
            if(bundle.requiresResource()&&previous==null) {
                DeckEngine.work.execute(()->{
                    try{
                        DeckResource q=image(document);
                        ui.post(()->{if(valid(ticket,seq))launch(bundle,q,seq);});
                    }catch(Exception error){
                        ui.post(()->{if(valid(ticket,seq))web.iosNotice(seq,"Choose a supported QOI image.",false);});
                    }
                });
            }else launch(bundle,previous,seq);
        }finally{review.close();}
    }
    void cancel(int seq){if(seq==sequence)dismiss();}
    private void dismiss(){
        ui.removeCallbacks(expiry);
        generation++;sequence=0;
        if(pending!=null)pending.close();
        pending=null;selectedImage=null;
    }
    void dispose(){disposed=true;dismiss();}
}
