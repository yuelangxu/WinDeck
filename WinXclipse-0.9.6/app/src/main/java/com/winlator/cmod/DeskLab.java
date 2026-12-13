package com.winlator.cmod;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.util.Log;
import android.os.SystemClock;
import dev.windeck.mac.MacApp;
import dev.windeck.mac.DocumentState;
import dev.windeck.mac.Scene;
import dev.windeck.mac.Runner;
import local.windeck.ios.DeckSession;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** One bounded interpreter per desktop window. The Android UI never waits on a guest. */
final class DeskLab {
    private static final int LIMIT=4;
    private final DeskWeb web;
    private final AssetManager assets;
    private final File cache;
    private final Map<String, Session> sessions=new ConcurrentHashMap<>();
    DeskLab(DeskWeb web){
        this.web=web;
        assets=web.getContext().getApplicationContext().getAssets();
        cache=web.getContext().getCacheDir();
    }

    private static final class Picture {
        final String url;
        final byte[] png;
        Picture(String id,byte[] data) {url="labframe/"+id+"/"+UUID.randomUUID();png=data;}
    }
    byte[] frame(String path){
        String[] parts=path.split("/",3);
        Session owner=parts.length==3?sessions.get(parts[1]):null;
        Picture p=owner==null?null:owner.picture;
        return p!=null&&p.url.equals(path)?p.png:null;
    }

    private static JSONObject event(String type,String text){
        JSONObject o=new JSONObject();
        try{o.put("type",type).put("text",text);}catch(JSONException e){throw new IllegalStateException(e);}
        return o;
    }
    private void send(String id,int run,JSONObject o){
        try{web.labEvent(o.put("window",id).put("run",run));}catch(JSONException ignored){}
    }

    private final class Session {
        final String id, sample, path;
        final boolean mobile;
        final ExecutorService cpu;
        volatile int generation;
        volatile LabMacProgram.Dialog prompt;
        volatile Picture picture;
        Future<?> task;
        // The following fields are accessed on this window's worker only.
        final LabDocuments files=new LabDocuments();
        long origin;
        int promptId;
        DeckSession panel;
        MacApp program;
        volatile dev.windeck.mac.Session running;
        private dev.windeck.mac.query.QueryDeskCatalog query;
        private dev.windeck.mac.tables.TableDeskCatalog tables;
        private volatile int activeControl;
        private void tableDesk(int run,DeskStorage disk,JSONObject request)throws IOException,JSONException{
            String selected=request.optString("document",""),revision=request.optString("version","");
            if(tables==null)tables=dev.windeck.mac.tables.TableDeskCatalog.load(member->
                    assets.open("desktop/lab/TableDesk.app/"+member+(member.endsWith(".plist")?"":".bin")));
            boolean example=selected.isEmpty()&&!request.optBoolean("blank");
            long start=SystemClock.elapsedRealtime();
            files.configureTables(tables);
            LabTableInput input=selected.isEmpty()?null:files.inspect(disk,selected,revision,()->active(run));
            if(!active(run))return;
            running=tables.open(example?()->assets.open("desktop/lab/Stock.db.bin"):
                    input==null||input.needsWalDecision?null:input.standalone());
            sceneArch=running.arch;
            if(input!=null&&input.needsWalDecision){
                post(run,files.fromExplorer(running,input));
                return;
            }
            if(example){
                files.boundName="Stock.db";
                Scene first=running.scene();
                for(Scene.Control c:first.controls)if(c.kind==Scene.Kind.FIELD){
                    running.send(first.edit(c.id,"SELECT sum(qty) AS total FROM items;"));
                    break;
                }
            }else if(input!=null)files.bindSelected(input);
            Log.i("DeskLab",id+" Table Desk source="+(example?"stock":selected.isEmpty()?"new":"explorer")+
                    " openMs="+(SystemClock.elapsedRealtime()-start));
            scene(run,disk);
        }
        private void queryDesk(int run,DeskStorage disk,JSONObject request)throws IOException,JSONException{
            String selected=request.optString("document",""),revision=request.optString("version","");
            if(query==null)query=dev.windeck.mac.query.QueryDeskCatalog.load(member->
                    assets.open("desktop/lab/QueryDesk.app/"+member+(member.endsWith(".plist")?"":".bin")));
            boolean example=selected.isEmpty();
            if(!example&&(!selected.toLowerCase(java.util.Locale.ROOT).endsWith(".json")||revision.isEmpty()))
                throw new IOException("Select a JSON document");
            running=query.open(()->{
                if(!active(run))throw new java.io.InterruptedIOException();
                return example?assets.open("desktop/lab/Orders.json"):disk.openNote(selected,revision);
            });
            sceneArch=running.arch;
            if(example){
                Scene first=running.scene();
                for(Scene.Control c:first.controls)if(c.kind==Scene.Kind.FIELD){
                    running.send(first.edit(c.id,".orders|map(.qty*.price)|add"));
                    break;
                }
            }
            scene(run,disk);
        }
        String sceneArch;

        Session(String id,String sample,String path){
            this.id=id;this.sample=sample;this.path=path;
            mobile=sample.equals("duet")||sample.equals("pace")||sample.equals("panel")||sample.equals("chroma")||(path.isEmpty()&&sample.equals("clip"));
            cpu=Executors.newSingleThreadExecutor(r->new Thread(r,"WinDeck-"+id));
        }
        boolean active(int run){return generation==run&&sessions.get(id)==this;}
        void post(int run,JSONObject message){
            if(active(run))web.post(()->{if(active(run))send(id,run,message);});
        }
        Runner.Answer ask(int run,String title,String details,List<String> choices,String initial){
            if(!active(run)||choices.isEmpty()||choices.size()>8)throw new IllegalStateException();
            LabMacProgram.Dialog question=new LabMacProgram.Dialog(++promptId,choices.size());
            prompt=question;
            try{
                JSONObject e=event("dialog",details).put("title",title).put("buttons",new JSONArray(choices))
                    .put("prompt",question.id);
                if(initial!=null)e.put("initial",initial);
                post(run,e);
                Runner.Answer result=question.await();
                if(!active(run))throw new IllegalStateException();
                return result;
            }catch(InterruptedException stopped){
                Thread.currentThread().interrupt();throw new IllegalStateException();
            }catch(JSONException malformed){throw new IllegalStateException(malformed);}
            finally{prompt=null;}
        }
        void mac(int run,DeskStorage disk,JSONObject request,boolean inspect) throws IOException,JSONException{
            // An external inspection and its run use the same byte snapshot, even if the file changes.
            if(program==null){
                if(!path.isEmpty()&&!inspect)throw new IOException("Inspect first");
                program=LabMacProgram.read(sample,path,
                    name->assets.open("desktop/lab/"+name),
                    name->Files.newInputStream(disk.mediaFile(name).toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
            }
            Runner.Arch arch=Runner.Arch.valueOf(request.getString("arch"));
            if(inspect){
                Runner.Info info=Runner.inspect(program.image,arch);
                Log.i("DeskLab",id+" inspect "+info.arch+" bytes="+program.image.length);
                post(run,event("info",info.arch+"  ·  "+info.linking+"  ·  "+program.image.length+" bytes")
                    .put("detail",String.join("\n",info.libraries)+"\n\n"+String.join("\n",info.imports)));
                return;
            }
            // Only the built-in, separately pinned application can request its helper.
            // A user document, even an identically named .app, is never a tool source.
            if("TableDesk.app".equals(sample)&&path.isEmpty()){
                if(arch==Runner.Arch.X86_64)throw new IOException("ARM64 only");
                tableDesk(run,disk,request);return;
            }
            if("QueryDesk.app".equals(sample)&&path.isEmpty()){
                if(arch==Runner.Arch.X86_64)throw new IOException("ARM64 only");
                queryDesk(run,disk,request);return;
            }
            String[] argv=LabMacProgram.arguments(program.name,request.optString("args",""));
            String selected=request.optString("document",""), version=request.optString("version","");
            if(sample.equals("expand")||sample.equals("unexpand")||sample.equals("xv6-cat")||sample.equals("xv6-wc")||sample.equals("bsd-colrm")){
                byte[] bytes=request.optString("stdin","").getBytes(StandardCharsets.UTF_8);
                if(!selected.isEmpty()){
                    if(!active(run)||!LabDocuments.textFile(selected)||version.isEmpty())throw new IOException();
                    try(InputStream in=disk.openNote(selected,version)){
                        bytes=Runner.read(in,dev.windeck.mac.DocumentRequest.MAX_BYTES);
                    }
                }
                output(run,Runner.runInput(program.image,arch,argv,bytes));
                return;
            }
            running=Runner.openDocuments(program.image,arch,argv,new Runner.TextWindow(){
                public int choose(String title,String text,List<String> choices){
                    return ask(run,title,text,choices,null).choice;
                }
                public Runner.Answer edit(String title,String text,List<String> choices,String initial){
                    return ask(run,title,text,choices,initial);
                }
            });
            if(sample.equals("PocketNotes.app")&&request.has("seed")&&selected.isEmpty()&&running.pending()==null){
                DocumentState draft=running.document();
                if(draft!=null)running.send(running.scene().edit(draft.editorId,request.getString("seed")));
            }
            if((sample.equals("TabKit.app")||sample.equals("PocketNotes.app"))&&!selected.isEmpty()&&active(run)){
                files.openSelected(running,disk,selected,version,()->active(run));
                Log.i("DeskLab",id+" "+sample+" Explorer selection");
            }
            sceneArch=running.arch;
            scene(run,disk);
        }
        void scene(int run,DeskStorage disk)throws JSONException{
            if(running.pending()!=null){
                post(run,files.start(disk,running.pending()));return;
            }
            Scene snapshot=running.scene();
            if(snapshot==null){
                output(run,running.result());releaseScene(false);
                return;
            }
            JSONArray controls=new JSONArray();
            for(Scene.Control c:snapshot.controls){
                controls.put(new JSONObject().put("id",c.id).put("kind",c.kind.name()).put("text",c.text)
                        .put("enabled",c.enabled).put("defaultAction",c.defaultAction)
                        .put("x",c.x).put("y",c.y).put("width",c.width).put("height",c.height));
            }
            String stats=sceneArch+"  ·  "+snapshot.steps+" instructions  ·  "+snapshot.revision+" events";
            dev.windeck.mac.GuestTool.Report report=running.lastTool();
            if(report!=null)stats+="  ·  "+(report.name==null?"Tool":report.name)+" "+report.outcome+" "+report.exitCode+
                    "  ·  "+report.steps+" steps  ·  "+report.stdoutBytes+" B"+
                    (report.volumeOutcome==null?"":"  ·  "+report.volumeOutcome);
            Log.i("DeskLab",id+" scene "+stats);
            JSONObject scene=event("scene",stats).put("title",snapshot.title).put("width",snapshot.width)
                    .put("height",snapshot.height).put("controls",controls).put("revision",snapshot.revision)
                    .put("queryDesk","QueryDesk.app".equals(sample)&&path.isEmpty())
                    .put("fieldLimit",snapshot.maxFieldLength);
            DocumentState doc=running.document();
            if(doc!=null){
                scene.put("document",new JSONObject().put("editorId",doc.editorId).put("version",doc.version)
                        .put("name",files.boundName).put("dirty",doc.dirty).put("completions",doc.completions)
                        .put("outcome",doc.outcome.name()).put("operation",doc.operation==null?"":doc.operation.name())
                        .put("actionsRemaining",doc.actionsRemaining).put("editsRemaining",doc.editsRemaining));
            }
            dev.windeck.mac.BinaryDocumentState db=running.binaryDocument();
            if(db!=null){
                DocumentState.Receipt receipt=running.lastDocument();
                scene.put("document",new JSONObject().put("binary",true).put("version",db.version)
                        .put("name",files.boundName).put("dirty",db.dirty).put("completions",receipt.completions)
                        .put("outcome",receipt.outcome.name()).put("actionsRemaining",db.actionsRemaining)
                        .put("runsRemaining",db.runsRemaining).put("bytes",db.length)
                        .put("canUndo",db.canUndo).put("canRedo",db.canRedo));
                if(report!=null)Log.i("DeskLab",id+" database version="+db.version+" rev="+db.revision+
                        " bytes="+db.length+" dirty="+db.dirty+" runs="+db.runsRemaining+
                        " read="+report.readBytes+" wrote="+report.writtenBytes+" journals="+report.journals+
                        " walRead="+report.walReadBytes+" walWrite="+report.walWrittenBytes+
                        " indexMaps="+report.indexMaps);
            }
            post(run,scene);
        }
        void document(int run,DeskStorage disk,JSONObject data)throws JSONException{
            if(running==null||running.pending()==null)return;
            dev.windeck.mac.DocumentRequest previous=running.pending();
            // Read-only preview windows can save a result without owning an editor.
            // Only a new confirmed WRITE invalidates the shared file index.
            DocumentState.Receipt before=running.lastDocument();
            final JSONObject page;
            activeControl=data.optInt("ticket",0);
            try{page=files.reply(running,disk,data,()->active(run));}
            finally{activeControl=0;}
            dev.windeck.mac.DocumentIO.Checkpoint checkpoint=files.recovered;
            if(checkpoint!=null){
                Log.i("DeskLab",id+" Table Desk checkpoint commits="+checkpoint.log.commits+
                        " frames="+checkpoint.log.lastCommitFrame+" pages="+checkpoint.log.committedPages+
                        " walRead="+checkpoint.recovery.walReadBytes+" walWrite="+checkpoint.recovery.walWrittenBytes+
                        " indexMaps="+checkpoint.recovery.indexMaps);
                files.recovered=null;
            }
            if(page!=null)post(run,page);
            else if(running.pending()!=previous){
                DocumentState.Receipt receipt=running.lastDocument();
                Log.i("DeskLab",id+" document "+previous.kind+" "+(receipt==null?"resumed":receipt.outcome.name()));
                if(receipt!=null&&(before==null||receipt.completions>before.completions)
                        &&(receipt.outcome==DocumentState.Outcome.SAVED||receipt.outcome==DocumentState.Outcome.EXPORTED)
                        &&receipt.operation==dev.windeck.mac.DocumentRequest.Kind.WRITE)
                    post(run,event("refresh",""));
                scene(run,disk);
            }
        }
        void control(int run,DeskStorage disk,JSONObject data)throws JSONException{
            if(running==null||running.pending()!=null)return;
            Scene current=running.scene();
            if(current==null||current.revision!=data.getInt("revision"))return;
            int index=data.getInt("index");
            if(index<1||index>current.controls.size()||!current.controls.get(index-1).enabled)return;
            dev.windeck.mac.BinaryDocumentState db=running.binaryDocument();
            if(db!=null&&db.actionsRemaining==0){scene(run,disk);return;}
            Scene.Event e=data.has("text")?current.edit(index,data.getString("text")):current.click(index);
            long start=SystemClock.elapsedRealtime();
            activeControl=data.optInt("ticket",0);
            try{running.send(e);}
            finally{activeControl=0;}
            if(db!=null)Log.i("DeskLab",id+" Table Desk event="+index+" ms="+(SystemClock.elapsedRealtime()-start));
            scene(run,disk);
        }
        void releaseScene(boolean finish){
            files.clear();
            if(running==null)return;
            try{
                Scene last=running.scene();
                if(finish&&last!=null&&running.pending()==null){
                    if(running.tryClose()==dev.windeck.mac.Session.CloseResult.UNSAVED)running.discard();
                    if(running.result()!=null)Log.i("DeskLab",id+" close "+running.result().summary());
                }
            }catch(RuntimeException ignored){}
            finally{running.close();running=null;}
        }
        void output(int run,Runner.Result result)throws JSONException{
            String out=new String(result.stdout,StandardCharsets.UTF_8)+new String(result.stderr,StandardCharsets.UTF_8);
            Log.i("DeskLab",id+" "+(path.isEmpty()?sample:"external")+" "+result.summary());
            post(run,event("result",out).put("summary",result.summary()).put("detail",result.trace()));
        }
        void ios(int run,DeskStorage disk,JSONObject request,boolean tap,boolean tick)throws IOException,JSONException{
            DeckSession.Frame drawn;
            if(tick){
                if(panel==null||!panel.usesEventLoop())return;
                drawn=panel.advanceTo(SystemClock.elapsedRealtime()-origin);
            }else if(tap){
                if(panel==null||sample.equals("clip"))throw new IOException();
                double x=request.getDouble("x"),y=request.getDouble("y");
                drawn=panel.usesEventLoop()?panel.tapAt(SystemClock.elapsedRealtime()-origin,x,y):
                    request.has("phase")?panel.touch(request.getInt("phase"),x,y):panel.tap(x,y);
            }else{
                if(panel!=null)panel.close();
                if(!path.isEmpty()){
                    local.windeck.ios.DeckBundle bundle=LabIosProgram.read(disk,cache,path);
                    if(!bundle.name.equalsIgnoreCase(sample))throw new IOException("Selection changed");
                    panel=bundle.newSession();
                    Log.i("DeskLab",id+" "+(path.endsWith(".app")?"iOS folder ":"IPA ")+bundle.bundleId+" "+bundle.executableSha256);
                }else try(InputStream in=assets.open("desktop/lab/"+sample+".bin")){
                    panel=new DeckSession(Runner.read(in,DeckSession.MAX_BYTES));
                }
                origin=SystemClock.elapsedRealtime();
                drawn=panel.start();
            }
            long delay=panel.nextDelayMillis();
            long deadline=delay<0?-1:SystemClock.elapsedRealtime()+delay;
            if(drawn==null){post(run,event("wake","").put("delay",delay));return;}
            Bitmap bmp=Bitmap.createBitmap(drawn.argb,drawn.width,drawn.height,Bitmap.Config.ARGB_8888);
            try{
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                if(!bmp.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException();
                if(!active(run))return;
                Picture p=new Picture(id,out.toByteArray());picture=p;
                String value=sample.equals("chroma")?String.format(Locale.ROOT,"#%06X",drawn.result&0xffffff):Integer.toString(drawn.result);
                boolean clock=panel.usesEventLoop()&&sample.equals("pace");
                if(sample.equals("duet"))value=String.format(Locale.ROOT,"Color pair  ·  #%06X  #%06X",
                        drawn.argb[3210]&0xffffff,drawn.argb[3370]&0xffffff);
                String stats="ARM64  ·  "+(clock?"Stopwatch":drawn.instructions+" instructions  ·  "+value);
                if(!tick&&request.optInt("phase",-1)!=DeckSession.MOVED)
                    Log.i("DeskLab",id+" "+sample+" "+stats+(clock?" instructions="+drawn.instructions+" delay="+delay:""));
                post(run,event("frame",stats).put("src",p.url).put("touch",sample.equals("panel")||panel.usesEventLoop())
                        .put("clock",clock).put("delay",deadline<0?-1:Math.max(0,deadline-SystemClock.elapsedRealtime()))
                        .put("drag",panel.supportsTouch()));
            }finally{bmp.recycle();}
        }
        void request(DeskStorage disk,JSONObject data,String action,int run)throws JSONException{
            if("cancelTool".equals(action)){
                dev.windeck.mac.Session app=running;
                if(app!=null&&active(run)){
                    dev.windeck.mac.GuestTool.Run inFlight=app.activeTool();
                    int ticket=data.optInt("ticket",0);
                    if(ticket>0&&activeControl==ticket){
                        if(inFlight!=null)inFlight.cancel();
                        else files.cancelImport();
                    }
                }
                return;
            }
            if(action.equals("choose")){
                LabMacProgram.Dialog current=prompt;
                if(current!=null&&active(run))current.submit(data.getInt("prompt"),data.getInt("index"),data.optString("text",""));
                return;
            }
            boolean tap=action.equals("tap"),inspect=action.equals("inspect"),input=action.equals("control");
            boolean tick=action.equals("tick"),selection=action.equals("document");
            if(tap||input||selection||tick){
                if(!active(run)||(tap||tick)!=mobile||task==null)return;
            }else{
                if(run<=generation||(!action.equals("run")&&!inspect))return;
                generation=run;
                if(task!=null)task.cancel(true);
                prompt=null;picture=null;
            }
            task=cpu.submit(()->{
                if(!active(run))return;
                try{
                    if(mobile)ios(run,disk,data,tap,tick);
                    else if(selection)document(run,disk,data);
                    else if(input)control(run,disk,data);
                    else {releaseScene(false);mac(run,disk,data,inspect);}
                }catch(Exception|OutOfMemoryError problem){
                    if(!active(run))return;
                    DocumentState checkpoint=running==null?null:running.document();
                    releaseScene(false);
                    Log.w("DeskLab",id+" stopped "+problem.getClass().getSimpleName());
                    String reason=problem instanceof IOException?"Cannot open this file. Check its location and read permission.":
                        "This program or CPU is unsupported. Try Auto or choose another program.";
                    if(sample.equals("TableDesk.app"))
                        reason=problem instanceof IOException?"Choose a closed SQLite backup up to 512 KiB. Stop any writer before copying.":
                                "This database operation could not finish.";
                    if(mobile&&!path.isEmpty())reason="Unsupported or damaged lab app. Open the original files again.";
                    if(problem instanceof OutOfMemoryError)reason="Not enough memory. Close another window and try again.";
                    JSONObject failure=event("error",reason);
                    if(checkpoint!=null)try{failure.put("draft",checkpoint.text);}catch(JSONException ignored){}
                    post(run,failure);
                }
            });
        }
        void close(){
            generation++;
            if(task!=null)task.cancel(true);
            prompt=null;picture=null;
            cpu.execute(()->{releaseScene(true);if(panel!=null)panel.close();panel=null;program=null;});
            cpu.shutdown();
        }
    }
    void request(DeskStorage storage,String json){
        try{
            JSONObject q=new JSONObject(json);
            String id=q.getString("window"),action=q.getString("action");
            if(!id.matches("lab_[1-9][0-9]{0,8}"))return;
            if(action.equals("stop")){
                Session ended=sessions.remove(id);
                if(ended!=null)ended.close();
                return;
            }
            int run=q.getInt("run");
            if(run<=0)return;
            Session s=sessions.get(id);
            if(s==null){
                if(!action.equals("run")&&!action.equals("inspect"))return;
                if(sessions.size()>=LIMIT){send(id,run,event("error","Close a lab program to open another."));return;}
                s=new Session(id,q.optString("sample",""),q.optString("path",""));
                sessions.put(id,s);
            }
            s.request(storage,q,action,run);
        }catch(JSONException ignored){}
    }
    void dispose(){
        for(Session s:sessions.values())s.close();
        sessions.clear();
    }
}

