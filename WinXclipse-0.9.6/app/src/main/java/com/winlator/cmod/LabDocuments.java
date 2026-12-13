package com.winlator.cmod;

import dev.windeck.mac.DocumentIO;
import dev.windeck.mac.DocumentRequest;
import dev.windeck.mac.Session;
import dev.windeck.mac.Fault;
import dev.windeck.mac.Scene;
import dev.windeck.mac.GuestTool;
import dev.windeck.mac.tables.TableDeskCatalog;
import java.io.*;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Worker-confined Explorer chooser. A guest can only ask for bytes, never a filename. */
final class LabDocuments {
    private static final int PAGE=80;
    // The picker may browse elsewhere and be cancelled. A separate per-window
    // location follows the last successful open or Save As, never an export.
    private String folder="documents",boundFolder;
    private static String parentOf(String path){
        int slash=path.lastIndexOf('/');
        if(slash<=0||slash==path.length()-1)throw new IllegalArgumentException("Missing document parent");
        return path.substring(0,slash);
    }
    void bindSelected(LabTableInput input){
        if(input.needsWalDecision)throw new IllegalStateException("Unconfirmed backup");
        folder=boundFolder=parentOf(input.main.path);
        boundName=input.name;
    }
    private int offset, prompt;
    private DocumentRequest pending;
    private JSONObject directory;
    String boundName="";
    private TableDeskCatalog catalog;
    private LabTableInput selection;
    private enum Stage { FILES, DECIDE, LOG, PAIR, SINGLE }
    private Stage stage=Stage.FILES;
    private volatile GuestTool.Run importing;
    DocumentIO.Checkpoint recovered;
    void configureTables(TableDeskCatalog value){catalog=value;}
    void cancelImport(){GuestTool.Run job=importing;if(job!=null)job.cancel();}
    void clear(){reset();boundName="";boundFolder=null;folder="documents";catalog=null;recovered=null;importing=null;}
    LabTableInput inspect(DeskStorage disk,String path,String revision,BooleanSupplier live)throws IOException{
        try{return new LabTableInput(catalog,disk,path,revision,live,job->importing=job);}
        finally{importing=null;}
    }
    // Only a completed operation can rename a window. The file path stays with Explorer.
    void finishSelection(Session app,DocumentRequest request,String fileName){
        dev.windeck.mac.DocumentState state=app.document();
        dev.windeck.mac.BinaryDocumentState binary=app.binaryDocument();
        if(request!=null&&request.export==null&&
                (state!=null&&state.binding==request||binary!=null&&binary.binding==request)){
            boundName=fileName;
            boundFolder=folder;
        }
    }

    void reset(){pending=null;directory=null;stage=Stage.FILES;selection=null;}
    static boolean textFile(String name){
        return name.toLowerCase(Locale.ROOT).matches(".+\\.(txt|md|log|csv|json|sql)");
    }
    static String suffix(DocumentRequest request){
        return request.export!=null?request.export.extension:request.binary?"db":"txt";
    }
    static boolean matches(DocumentRequest request,String name){
        if(request.export!=null)return DeskRuntimeRegistry.extension(name).equals(suffix(request));
        return request.binary?DeskRuntimeRegistry.databaseName(name):textFile(name);
    }
    private boolean listed(String name){
        if(stage==Stage.LOG)return DeskStorage.logName(name);
        return matches(pending,name)||catalog!=null&&pending.binary&&pending.kind==DocumentRequest.Kind.OPEN&&
                DeskStorage.archiveName(name);
    }
    private boolean allowedSize(String name,long size){
        if(stage==Stage.LOG)return size>=32&&size<=DeskStorage.TABLE_LOG_LIMIT;
        return size<=pending.maxBytes&&(!pending.binary||size>=(DeskStorage.archiveName(name)?8:512));
    }
    private JSONObject decision(Stage value,String message)throws JSONException{
        stage=value;
        return new JSONObject().put("type","document").put("binary",true).put("save",false)
                .put("prompt",++prompt).put("step",value.name()).put("name",selection.name)
                .put("log",selection.logName()).put("canOpenAlone",selection.mayOpenAlone)
                .put("text",message);
    }
    JSONObject fromExplorer(Session app,LabTableInput chosen)throws JSONException{
        if(catalog==null||!chosen.needsWalDecision||app.pending()!=null||app.scene()==null)
            throw new IllegalStateException("Missing database selection");
        for(Scene.Control c:app.scene().controls){
            if(c.kind==Scene.Kind.BUTTON&&c.enabled&&"Open DB".equals(c.text)){
                app.send(app.scene().click(c.id));break;
            }
        }
        DocumentRequest request=app.pending();
        if(request==null||request.kind!=DocumentRequest.Kind.OPEN||!request.binary)
            throw new IllegalStateException("Expected a database chooser");
        reset();pending=request;selection=chosen;
        folder=parentOf(chosen.main.path);
        return decision(Stage.DECIDE,"");
    }
    private JSONObject decide(Session app,DeskStorage disk,String pick,BooleanSupplier live)throws JSONException{
        if(stage==Stage.DECIDE&&"chooseLog".equals(pick)){
            selection.clearLog();stage=Stage.LOG;directory=null;
            return show(disk,folder,0,"");
        }
        if(stage==Stage.DECIDE&&"single".equals(pick)&&selection.mayOpenAlone)
            return decision(Stage.SINGLE,"");
        if("before".equals(pick)){
            selection.clearLog();
            return decision(Stage.DECIDE,"");
        }
        boolean paired=stage==Stage.PAIR;
        if(!(paired&&"recover".equals(pick)||stage==Stage.SINGLE&&"checkpoint".equals(pick)))
            return decision(stage,"Choose an option or cancel.");
        final DocumentIO.Checkpoint checkpoint;
        try{
            checkpoint=selection.recover(disk,paired,live,job->importing=job);
        }catch(IOException|SecurityException|Fault problem){
            if(!live.getAsBoolean())return null;
            // A failed pair never falls back to a naked main file. Start a new
            // selection with a fresh prompt and no retained grants.
            selection=null;stage=Stage.FILES;directory=null;
            return show(disk,folder,0,"Could not verify this backup. Choose the original database and its matching log, or cancel.");
        }finally{importing=null;}
        if(!live.getAsBoolean())return null;
        // A log can be chosen in another folder. Keep the primary database's origin.
        folder=parentOf(selection.main.path);
        String chosen=selection.name;DocumentRequest request=pending;
        reset();
        DocumentIO.open(app,request,checkpoint);finishSelection(app,request,chosen);
        recovered=checkpoint;
        return null;
    }
    private JSONObject show(DeskStorage disk,String location,int first,String message)throws JSONException{
        JSONObject page=disk.notePage(location,first,PAGE);
        if(!page.optBoolean("ok")){
            message=page.optString("message","Cannot open this folder.");
            if(directory==null)page=disk.handle(new JSONObject().put("op","roots"));
            else page=directory;
        }
        directory=page;folder=page.optString("path","");offset=page.optInt("next",-1)<0?
                Math.max(0,page.optInt("total")-page.getJSONArray("items").length()):page.getInt("next")-PAGE;
        boolean save=pending.kind==DocumentRequest.Kind.SAVE_AS;
        JSONArray rows=new JSONArray(), source=page.getJSONArray("items");
        for(int i=0;i<source.length();i++){
            JSONObject r=source.getJSONObject(i);
            boolean dir=r.getBoolean("dir");
            String name=r.getString("name");
            if(!dir&&!listed(name))continue;
            long size=r.optLong("size");
            rows.put(new JSONObject().put("index",i).put("name",name).put("dir",dir)
                    .put("size",size).put("disabled",!dir&&(save||!allowedSize(name,size))));
        }
        return new JSONObject().put("type","document").put("prompt",++prompt)
                .put("binary",pending.binary).put("extension",suffix(pending)).put("export",pending.export!=null)
                .put("maxBytes",stage==Stage.LOG?DeskStorage.TABLE_LOG_LIMIT:pending.maxBytes)
                .put("step",stage.name()).put("table",catalog!=null&&pending.binary&&!save)
                .put("source",selection==null?"":selection.name).put("save",save).put("name",page.optString("name","Computer")).put("root",folder.isEmpty())
                .put("writable",page.optBoolean("writable")).put("back",offset>0)
                .put("next",page.optInt("next",-1)>=0).put("items",rows).put("text",message);
    }
    /** The user already chose a document with Explorer's Open with menu.
     * Only the bundled document editors use this contract. */
    void openSelected(Session app,DeskStorage disk,String path,String version,BooleanSupplier live){
        String name=path.substring(path.lastIndexOf('/')+1);
        if(!textFile(name)||version.isEmpty()||app.pending()!=null||app.scene()==null)
            throw new IllegalArgumentException("Invalid document selection");
        for(dev.windeck.mac.Scene.Control c:app.scene().controls){
            if(c.kind==dev.windeck.mac.Scene.Kind.BUTTON&&"Open".equals(c.text)){
                app.send(app.scene().click(c.id));
                break;
            }
        }
        DocumentRequest request=app.pending();
        if(request==null||request.kind!=DocumentRequest.Kind.OPEN)throw new IllegalStateException("Expected file selection");
        DocumentIO.open(app,request,()->{
            if(!live.getAsBoolean())throw new InterruptedIOException();
            InputStream stream=disk.openNote(path,version);
            folder=parentOf(path);
            return stream;
        });
        finishSelection(app,request,name);
    }
    JSONObject start(DeskStorage disk,DocumentRequest request)throws JSONException{
        if(request.kind==DocumentRequest.Kind.WRITE)throw new IllegalStateException("Unselected write");
        reset();pending=request;recovered=null;
        String initial=request.kind==DocumentRequest.Kind.SAVE_AS&&boundFolder!=null?boundFolder:folder;
        return show(disk,initial,0,"");
    }

    /** Either return another page or consume exactly the original pending request. */
    JSONObject reply(Session app,DeskStorage disk,JSONObject data,BooleanSupplier live)throws JSONException{
        if(pending==null||pending!=app.pending()||prompt!=data.optInt("prompt")||!live.getAsBoolean())return null;
        DocumentRequest request=pending;
        String pick=data.optString("pick");
        if(!"cancel".equals(pick)&&stage!=Stage.FILES&&stage!=Stage.LOG)
            return decide(app,disk,pick,live);
        switch(pick){
            case "cancel": reset();app.respond(request.cancelled());break;
            case "up": return show(disk,directory.optString("parent",""),0,"");
            case "computer": return show(disk,"",0,"");
            case "documents": case "downloads": case "desktop": return show(disk,pick,0,"");
            case "back": return show(disk,folder,Math.max(0,offset-PAGE),"");
            case "next":
                if(directory.optInt("next",-1)>=0)return show(disk,folder,directory.getInt("next"),"");
                break;
            case "select":{
                JSONObject row=directory.getJSONArray("items").optJSONObject(data.optInt("index",-1));
                if(row==null)return show(disk,folder,offset,"Select an item.");
                String path=row.getString("path");
                if(row.optBoolean("dir"))return show(disk,path,0,"");
                String name=row.getString("name");
                if(request.kind!=DocumentRequest.Kind.OPEN||!listed(name)||!allowedSize(name,row.getLong("size")))
                    return show(disk,folder,offset,stage==Stage.LOG?"Choose a WAL snapshot up to 1 MiB.":
                            request.binary?"Choose a closed SQLite database up to 512 KiB.":"Choose a UTF-8 document up to 8 KiB.");
                String version=row.optString("version");
                if(stage==Stage.LOG){
                    try{selection.selectLog(disk,path,version);}
                    catch(IOException|SecurityException e){return show(disk,folder,offset,"Choose the matching WAL from the same backup.");}
                    return decision(Stage.PAIR,"");
                }
                if(catalog!=null&&request.binary){
                    final LabTableInput chosen;
                    try{chosen=inspect(disk,path,version,live);}
                    catch(IOException|SecurityException|Fault problem){
                        return show(disk,folder,offset,"Check the backup, file size and format. Close any database writer before copying.");
                    }
                    if(!live.getAsBoolean())return null;
                    if(chosen.needsWalDecision){
                        selection=chosen;
                        return decision(Stage.DECIDE,"");
                    }
                    reset();DocumentIO.open(app,request,chosen.standalone());
                    finishSelection(app,request,name);
                    break;
                }
                final InputStream database;
                try{database=request.binary?disk.databaseSnapshot(path,version):null;}
                catch(IOException|SecurityException problem){
                    return show(disk,folder,offset,"Use a closed, standalone SQLite file. Check for a recent change or a journal.");
                }
                reset();
                DocumentIO.open(app,request,()->{
                    if(!live.getAsBoolean())throw new InterruptedIOException();
                    return request.binary?database:disk.openNote(path,version);
                });
                finishSelection(app,request,row.getString("name"));
                break;
            }
            case "save":{
                if(request.kind!=DocumentRequest.Kind.SAVE_AS||!directory.optBoolean("writable"))
                    return show(disk,folder,offset,"Choose a writable folder.");
                String name=data.optString("name","").trim();
                String extension=suffix(request);
                if(!DeskRuntimeRegistry.extension(name).equals(extension))name+="."+extension;
                if(name.length()<=extension.length()+1||name.startsWith(".")||name.matches("(?s).*[\\\\/\\p{Cntrl}<>:\"|?*].*"))
                    return show(disk,folder,offset,"Enter a valid filename.");
                final String target=name,folderId=directory.getString("folderId");
                try{disk.mediaFile(folder+"/"+target);return show(disk,folder,offset,"Already exists. Choose a new name.");}
                catch(IOException missing){ /* CREATE_NEW below is authoritative. */ }
                reset();
                DocumentIO.saveAs(app,request,()->{
                    if(!live.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    return disk.newDocument(folder,target,folderId,extension);
                });
                finishSelection(app,request,target);
                break;
            }
            default:return show(disk,folder,offset,"Choose an item or cancel.");
        }
        return null;
    }
}
