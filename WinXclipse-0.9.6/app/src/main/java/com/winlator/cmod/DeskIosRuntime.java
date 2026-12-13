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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** A single review window owns the last inspected snapshot. Closed or stale selections cannot launch. */
final class DeskIosRuntime {
    private static final String ROOT="iosapps/";
    private static final String CATALOG="65c100416f582c7dbaf46e81d63e4495c7d548d16fba5b4d4c635121dd3e1031";
    private static final String SCENE_CATALOG="1f71bc09ef0f0e5095b23c6045a8c1d6bf1a2404f42c7dd31b658a57fcfd7dfa";
    private static final String TIP_IPA="40b4240aab1dcb480bb59521556f5d4dc8933939698825898a36e5aef76cb5aa";
    private static final String TIP_PLIST="ae7740763c3194d1091c3a2de062839a7121ca8e11ce7e6d4cddde6e5348e461";
    // The modified MIT build is trusted only as a bundled asset. External Tip stays on scene-v1.
    private static final String BUILTIN_TIP_IPA="67875fefbdfb0c33afc93095ce6c4c57c21739d06584e07da34f3a9d48c42508";
    private static final String BUILTIN_TIP_CODE="8518ab661fe5fe73dffe636c0b1b006ddfef04358ada69e39a8d831cdbe33036";
    private static final String BUILTIN_TIP_CATALOG="9bf87387d30a4742ce9a1a724667cab7eadd63eee3d172b6d4da332619be4d0c";
    private static final String PROGRAM_CATALOG="a402f3cf6e7348994b193ad06d1221ee742f53a956f1a374868af92816aeffea";
    private static final String PROGRAM_IPA="27b1b043cf20dcfac760f35ca93c21d2f192ffb2233e6bc5fe3834fa1bdc605a";
    private static final String PROGRAM_PLIST="231db41b709f6bc017212b5696242c37af7beeca37e1cb4148ecf1d319f0b9cd";
    private static final String BUNDLED="Basic|Pressure|Temperature|Rating|Meter|Track|PixelDesk|Tip|HydrateMate";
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

    // The host owns the catalogs. Select by snapshot digest, never by the user's filename.
    private static byte[] bounded(InputStream in,int limit)throws IOException{
        try{return dev.windeck.mac.Runner.read(in,limit);}
        catch(dev.windeck.mac.Fault invalid){throw new IOException("Invalid input size",invalid);}
    }
    private static String sha256(byte[] bytes)throws IOException{
        try{
            StringBuilder hex=new StringBuilder(64);
            for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))
                hex.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
            return hex.toString();
        }catch(NoSuchAlgorithmException missing){throw new IOException(missing);}
    }
    private DeckCatalog policy(String digest, boolean directory) throws IOException {
        if((directory?PROGRAM_PLIST:PROGRAM_IPA).equals(digest)){
            try(InputStream in=app.getAssets().open(ROOT+"program-v1.txt")){
                return DeckCatalog.fromHostAsset(bounded(in,DeckCatalog.MAX_BYTES),PROGRAM_CATALOG);
            }
        }
        boolean scene=(directory?TIP_PLIST:TIP_IPA).equals(digest);
        try(InputStream in=app.getAssets().open(ROOT+(scene?"scene-v1.txt":"lab07-v1.txt"))){
            return DeckCatalog.fromHostAsset(bounded(in,DeckCatalog.MAX_BYTES),scene?SCENE_CATALOG:CATALOG);
        }
    }
    private DeckPreflight reviewIpa(InputStream in)throws IOException{
        byte[] bytes=bounded(in,DeckBundle.MAX_IPA_BYTES);
        return DeckPreflight.inspectIpa(bytes,policy(sha256(bytes),false));
    }
    // Only called on the bounded private copy. The catalog pins plist+code; plist pins storyboard.
    private DeckPreflight reviewApp(Path snapshot)throws IOException{
        byte[] info=Files.readAllBytes(snapshot.resolve("Info.plist"));
        return DeckPreflight.inspectApp(snapshot,policy(sha256(info),true));
    }
    private static boolean currentFolder(DeskStorage store,String path,String version){
        try{
            if(version==null||version.isEmpty())return false;
            JSONObject entry=store.handle(new JSONObject().put("op","stat").put("path",path)).optJSONObject("entry");
            return entry!=null&&entry.optBoolean("dir")&&version.equals(entry.optString("version"));
        }catch(org.json.JSONException invalid){return false;}
    }
    private void changed(int ticket,int seq){
        ui.post(()->{if(valid(ticket,seq))web.iosNotice(seq,"The folder changed. Select it again.",false);});
    }
    private DeckPreflight embedded(String key) throws IOException {
        if(!key.matches(BUNDLED))throw new IOException();
        try(InputStream in=app.getAssets().open(ROOT+key+".ipa.bin")){
            if("Tip".equals(key)){
                byte[] bytes=bounded(in,DeckBundle.MAX_IPA_BYTES);
                if(!BUILTIN_TIP_IPA.equals(sha256(bytes)))throw new IOException("Bundled Tip mismatch");
                byte[] pair=("WINDECK-IOS-REVIEW-1\n"+TIP_PLIST+" "+BUILTIN_TIP_CODE+"\n")
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                return DeckPreflight.inspectIpa(bytes,DeckCatalog.fromHostAsset(pair,BUILTIN_TIP_CATALOG));
            }
            return reviewIpa(in);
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
        DeskWorkers.IOS.execute(()->{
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
        // DeskPanels reuses windows by key. Never focus the other revision of Tip.
        boolean builtInTip=BUILTIN_TIP_CODE.equals(bundle.executableSha256);
        String key="ios:"+bundle.name+(builtInTip?"-builtin":"");
        if(resource!=null)key+="-"+resource.sha256.substring(0,8);
        if(!panels.ios(key,bundle,resource)){
            web.panelAction("toolError","Close another iOS window first."); return;
        }
        Log.i("DeskIOS","Window "+bundle.name+" "+bundle.width()+"x"+bundle.height()+" selection="+(seq!=0));
        web.iosWindow(key,builtInTip?"Tip (WinDeck)":bundle.name,bundle.width(),bundle.height(),seq);
    }

    void inspect(DeskStorage store,String path,String version,int seq){
        dismiss();
        if(disposed||path==null||path.isEmpty()||seq<=0)return;
        int ticket=generation;
        sequence=seq;
        final Activity owner=web.ownerActivity();
        DeskWorkers.IOS.execute(()->{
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
                    if(!currentFolder(store,path,version)){changed(ticket,seq);return;}
                    p=LabIosProgram.reviewSnapshot(store,app.getCacheDir(),path,this::reviewApp);
                    if(!currentFolder(store,path,version)){p.close();changed(ticket,seq);return;}
                }else if(path.toLowerCase(Locale.ROOT).endsWith(".ipa")){
                    if(store.mediaFile(path).length()<=DeckBundle.MAX_IPA_BYTES){
                        try(InputStream in=store.openNote(path,version)){
                            p=reviewIpa(in);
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
        if(review==null||disposed||seq!=sequence)return;
        if(!review.selectionId.equals(selection)){
            dismiss();
            web.iosNotice(seq,"The selection changed. Select the package again.",false);
            return;
        }
        final int ticket=generation;
        final DeckResource previous=selectedImage;
        pending=null;selectedImage=null;ui.removeCallbacks(expiry);
        try{
            DeckBundle bundle=review.confirmSelection(selection);
            if(bundle.requiresResource()&&previous==null) {
                DeskWorkers.IOS.execute(()->{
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
