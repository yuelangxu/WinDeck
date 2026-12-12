package com.winlator.cmod;

import dev.windeck.mac.DocumentIO;
import dev.windeck.mac.DocumentRequest;
import dev.windeck.mac.Session;
import java.io.*;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Worker-confined Explorer chooser. A guest can only ask for bytes, never a filename. */
final class LabDocuments {
    private static final int PAGE=80;
    private String folder="documents";
    private int offset, prompt;
    private DocumentRequest pending;
    private JSONObject directory;
    String boundName="";
    void clear(){reset();boundName="";folder="documents";}
    // Only a completed operation can rename a window. The file path stays with Explorer.
    void finishSelection(Session app,DocumentRequest request,String fileName){
        dev.windeck.mac.DocumentState state=app.document();
        if(request!=null&&state!=null&&state.binding==request)boundName=fileName;
    }

    void reset(){pending=null;directory=null;}
    static boolean textFile(String name){
        return name.toLowerCase(Locale.ROOT).matches(".+\\.(txt|md|log|csv)");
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
            if(!dir&&!textFile(name))continue;
            long size=r.optLong("size");
            rows.put(new JSONObject().put("index",i).put("name",name).put("dir",dir)
                    .put("size",size).put("disabled",!dir&&(save||size>DocumentRequest.MAX_BYTES)));
        }
        return new JSONObject().put("type","document").put("prompt",++prompt)
                .put("save",save).put("name",page.optString("name","Computer")).put("root",folder.isEmpty())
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
            folder=path.substring(0,path.lastIndexOf('/'));
            return stream;
        });
        finishSelection(app,request,name);
    }
    JSONObject start(DeskStorage disk,DocumentRequest request)throws JSONException{
        if(request.kind==DocumentRequest.Kind.WRITE)throw new IllegalStateException("Unselected write");
        pending=request;directory=null;
        return show(disk,folder,0,"");
    }

    /** Either return another page or consume exactly the original pending request. */
    JSONObject reply(Session app,DeskStorage disk,JSONObject data,BooleanSupplier live)throws JSONException{
        if(pending==null||pending!=app.pending()||prompt!=data.optInt("prompt")||!live.getAsBoolean())return null;
        DocumentRequest request=pending;
        String pick=data.optString("pick");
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
                if(request.kind!=DocumentRequest.Kind.OPEN||!textFile(row.getString("name"))||
                        row.getLong("size")>DocumentRequest.MAX_BYTES)
                    return show(disk,folder,offset,"Choose a UTF-8 document up to 8 KiB.");
                String version=row.optString("version");
                reset();
                DocumentIO.open(app,request,()->{
                    if(!live.getAsBoolean())throw new InterruptedIOException();
                    return disk.openNote(path,version);
                });
                finishSelection(app,request,row.getString("name"));
                break;
            }
            case "save":{
                if(request.kind!=DocumentRequest.Kind.SAVE_AS||!directory.optBoolean("writable"))
                    return show(disk,folder,offset,"Choose a writable folder.");
                String name=data.optString("name","").trim();
                if(!name.toLowerCase(Locale.ROOT).endsWith(".txt"))name+=".txt";
                if(name.length()<=4||name.startsWith(".")||name.matches("(?s).*[\\\\/\\p{Cntrl}<>:\"|?*].*"))
                    return show(disk,folder,offset,"Enter a valid filename.");
                final String target=name,folderId=directory.getString("folderId");
                try{disk.mediaFile(folder+"/"+target);return show(disk,folder,offset,"Already exists. Choose a new name.");}
                catch(IOException missing){ /* CREATE_NEW below is authoritative. */ }
                reset();
                DocumentIO.saveAs(app,request,()->{
                    if(!live.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    return disk.newNote(folder,target,folderId);
                });
                finishSelection(app,request,target);
                break;
            }
            default:return show(disk,folder,offset,"Choose an item or cancel.");
        }
        return null;
    }
}
