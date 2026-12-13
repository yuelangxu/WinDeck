package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import static dev.windeck.mac.Fault.check;
import static dev.windeck.mac.DocumentRequest.Kind.*;
import static dev.windeck.mac.DocumentState.Outcome.*;

/** Only opaque guest object IDs cross Objective-C calls. One grant per action, one use. */
final class DocumentBridge {
    boolean enabled;
    GuestWorkspace workspace;
    private byte[] openedData,exportGrant;
    DocumentRequest pending,binding;
    DocumentRequest.Kind operation;
    DocumentState.Outcome outcome=NONE;
    int version,completions;
    String baseline;
    private DocumentRequest selection;
    private String readText;
    private byte[] input;
    private long panel,url;
    private boolean approved,inputCheckpointed;
    private int requests;
    private void start(DocumentRequest request){
        check(pending==null && ++requests<=96,"Document request limit exceeded");
        pending=request;
    }
    private void finish(DocumentRequest.Kind kind,DocumentState.Outcome result){
        operation=kind;outcome=result;completions++;
    }
    private void commit(DocumentRequest selected,String text,DocumentState.Outcome result){
        baseline=text;binding=selected;version++;
        finish(result==SAVED?WRITE:OPEN,result);
    }
    long show(long receiver,boolean save){return show(receiver,save,null);}
    long show(long receiver,boolean save,DocumentRequest.Export export){
        revoke();
        DocumentRequest.Kind kind=save?SAVE_AS:OPEN;
        if(!enabled || (!save && workspace!=null && workspace.dirty())){finish(kind,DENIED);return -1001;}
        // A binary Save As must still have room for its matching WRITE grant.
        if(workspace!=null && requests+(save?2:1)>96){finish(kind,FAILED);return -1002;}
        boolean archive=export!=null && export.archive();
        if(export!=null){
            if(!save || workspace==null){finish(kind,DENIED);return -1001;}
            if(archive){
                if(workspace.exporter(export)==null || workspace.draft().length==0){finish(kind,DENIED);return -1001;}
                exportGrant=workspace.draft();
            }else{
                if(workspace.exportable()==null){finish(kind,DENIED);return -1001;}
                exportGrant=workspace.exportable();
            }
        }
        panel=receiver;
        start(new DocumentRequest(kind,null,null,workspace!=null && (export==null || archive),export));
        return 0; // Only resume() supplies the return value.
    }
    long resume(DocumentRequest.Reply reply){
        DocumentRequest request=pending;pending=null;
        if(reply.code!=1){
            finish(request.kind,reply.code==0?CANCELLED:reply.code==-1001?DENIED:FAILED);
            return request.kind==WRITE?0:reply.code;
        }
        if(request.kind==WRITE){
            if(request.export!=null)finish(WRITE,EXPORTED);
            else if(workspace!=null){
                workspace.checkpoint();
                commit(request.selection,null,SAVED);
            }else commit(request.selection,new String(request.bytes(),StandardCharsets.UTF_8),SAVED);
        }else{
            approved=true;selection=request;
            if(request.kind==OPEN){input=reply.data;inputCheckpointed=reply.checkpointed;}
        }
        return 1;
    }
    long url(long receiver,java.util.function.LongSupplier make){
        if(!approved || panel!=receiver)return 0;
        if(url==0)url=make.getAsLong();
        return url;
    }
    /** One OPEN reply can feed a string or a binary object, never both. */
    byte[] readData(long token){
        if(token==0 || token!=url || input==null || selection==null || selection.kind!=OPEN)return null;
        byte[] raw=input;
        input=null;url=0;approved=false;
        if(workspace!=null){
            if(workspace.dirty() || !workspace.accepts(raw) ||
                workspace.walEnabled() && SQLiteWal.isWal(raw) && !inputCheckpointed){
                selection=null;finish(OPEN,INVALID_DATA);return null;
            }
            openedData=raw;return raw;
        }
        selection=null;finish(OPEN,OPENED);
        return raw;
    }
    byte[] lookup(String name){return workspace==null?null:workspace.lookup(name);}
    long install(String target,String origin,byte[] bytes){
        if(workspace==null || !"input-1".equals(target))return 0;
        if(openedData!=null && openedData==bytes && selection!=null && !workspace.dirty()){
            workspace.opened(bytes);commit(selection,null,OPENED);
            selection=null;openedData=null;return 1;
        }
        return workspace.restore(origin,bytes)?1:0;
    }
    long writeData(long token,byte[] bytes){return writeData(token,bytes,null);}
    long writeData(long token,byte[] bytes,GuestTool.Binding tools){
        if(workspace==null || token==0 || token!=url || selection==null || selection.kind!=SAVE_AS ||
            !selection.binary || bytes!=workspace.draft())return 0;
        DocumentRequest origin=selection;
        if(origin.export!=null){
            if(bytes!=exportGrant || tools==null || tools.workspace!=workspace)return 0;
            bytes=tools.archive(origin.export);
        }
        selection=null;revoke();
        if(bytes==null){
            finish(WRITE,tools.last!=null && tools.last.outcome==GuestTool.Outcome.CANCELLED?CANCELLED:FAILED);
            return 0;
        }
        start(new DocumentRequest(WRITE,origin,bytes,true,origin.export));return 0;
    }
    String read(long token){
        if(workspace!=null)return null;
        if(token==0 || token!=url || input==null)return null;
        byte[] raw=input;input=null;url=0;approved=false;
        try{
            String value=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            if(value.indexOf(0)<0){readText=value;return value;}
        }catch(CharacterCodingException invalid){ /* Report without disclosing the bytes. */ }
        finish(OPEN,INVALID_TEXT);selection=null;return null;
    }
    long write(long token,String text){
        if(token==0 || token!=url || selection==null || selection.kind!=SAVE_AS || selection.binary)return 0;
        byte[] data=text.getBytes(StandardCharsets.UTF_8);
        if(workspace!=null && (selection.export==null || exportGrant==null || workspace.exportable()!=exportGrant ||
           !java.util.Arrays.equals(data,exportGrant)))return 0;
        DocumentRequest origin=selection;selection=null;revoke();
        if(data.length>DocumentRequest.MAX_BYTES || text.indexOf(0)>=0){finish(WRITE,FAILED);return 0;}
        start(new DocumentRequest(WRITE,origin,data,false,origin.export));return 0;
    }
    void observeEditor(String text){
        if(baseline==null)baseline=text;
        observePreview(text);
    }
    // Only a displayed input completes a text OPEN, including in a read-only window.
    void observePreview(String text){
        if(readText!=null && readText.equals(text)){
            commit(selection,text,OPENED);selection=null;
        }
    }
    void revoke(){
        if(selection!=null)finish(selection.kind,FAILED);
        openedData=exportGrant=null;input=null;inputCheckpointed=false;panel=url=0;approved=false;selection=null;readText=null;
    }
}
