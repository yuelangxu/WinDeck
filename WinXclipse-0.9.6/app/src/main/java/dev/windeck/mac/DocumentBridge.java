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
    DocumentRequest pending,binding;
    DocumentRequest.Kind operation;
    DocumentState.Outcome outcome=NONE;
    int version,completions;
    String baseline;
    private DocumentRequest selection;
    private String readText;
    private byte[] input;
    private long panel,url;
    private boolean approved;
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
    long show(long receiver,boolean save){
        revoke();
        DocumentRequest.Kind kind=save?SAVE_AS:OPEN;
        if(!enabled){finish(kind,DENIED);return -1001;}
        panel=receiver;
        start(new DocumentRequest(kind,null,null));
        return 0; // Only resume() supplies the return value.
    }
    long resume(DocumentRequest.Reply reply){
        DocumentRequest request=pending;pending=null;
        if(reply.code!=1){
            finish(request.kind,reply.code==0?CANCELLED:reply.code==-1001?DENIED:FAILED);
            return request.kind==WRITE?0:reply.code;
        }
        if(request.kind==WRITE){
            commit(request.selection,new String(request.bytes(),StandardCharsets.UTF_8),SAVED);
        }else{
            approved=true;selection=request;
            if(request.kind==OPEN)input=reply.data;
        }
        return 1;
    }
    long url(long receiver,java.util.function.LongSupplier make){
        if(!approved || panel!=receiver)return 0;
        if(url==0)url=make.getAsLong();
        return url;
    }
    String read(long token){
        if(token==0 || token!=url || input==null)return null;
        byte[] raw=input;input=null;url=0;approved=false;
        try{
            String value=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            if(value.indexOf(0)<0){readText=value;return value;}
        }catch(CharacterCodingException invalid){ /* Report without disclosing the bytes. */ }
        finish(OPEN,INVALID_TEXT);selection=null;return null;
    }
    long write(long token,String text){
        if(token==0 || token!=url || selection==null || selection.kind!=SAVE_AS)return 0;
        DocumentRequest origin=selection;selection=null;revoke();
        byte[] data=text.getBytes(StandardCharsets.UTF_8);
        if(data.length>DocumentRequest.MAX_BYTES || text.indexOf(0)>=0){finish(WRITE,FAILED);return 0;}
        start(new DocumentRequest(WRITE,origin,data));return 0;
    }
    void observeEditor(String text){
        if(baseline==null)baseline=text;
        // A granted input is not a successfully opened document until the guest displays it.
        if(readText!=null && readText.equals(text)){
            commit(selection,text,OPENED);selection=null;
        }
    }
    void revoke(){
        if(selection!=null)finish(selection.kind,FAILED);
        input=null;panel=url=0;approved=false;selection=null;readText=null;
    }
}
