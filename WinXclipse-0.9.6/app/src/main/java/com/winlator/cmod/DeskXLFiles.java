package com.winlator.cmod;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static com.winlator.cmod.DeskXLWire.*;

/** WinDeck's normal revision-aware storage is the sole document authority.
 * Use only on a worker. Paths here are logical DeskStorage locations. */
final class DeskXLFiles {
    static final String CONFLICT="File changed elsewhere. Save a copy to keep your edits.";
    private static final Pattern TEXT=Pattern.compile("(?i).+\\.(txt|md|log|csv|json|sql)");
    private final DeskStorage storage;
    DeskXLFiles(Activity owner) { storage=new DeskStorage(owner); }

    static final class Document {
        final String path,version;
        final boolean crlf,writable;
        Document(String path,String version,boolean crlf,boolean writable) {
            this.path=path; this.version=version; this.crlf=crlf; this.writable=writable;
        }
        String name() { return path==null?"Untitled":path.substring(path.lastIndexOf('/')+1); }
        String parent() { return path==null?"desktop":path.substring(0,path.lastIndexOf('/')); }
        boolean needsCopy() { return path==null || !writable; }
    }
    static final class Item {
        final String path,label,listing;
        final boolean folder;
        final int offset;
        Item(String path,String label,boolean folder,int offset) { this(path,label,folder,offset,null); }
        Item(String path,String label,boolean folder,int offset,String revision) {
            this.path=path; this.label=label; this.folder=folder; this.offset=offset; listing=revision;
        }
    }
    /** Only a logical text path and a listing token can arrive from Open with. */
    static Item choice(String payload) {
        if(payload==null || payload.length()>4096) return null;
        try {
            JSONObject data=new JSONObject(payload);
            if(data.length()!=2 || !(data.opt("path") instanceof String) || !(data.opt("version") instanceof String))
                return null;
            String path=data.getString("path"),version=data.getString("version");
            if(!allowed(path) || !version.matches("[0-9]{1,19}-[0-9]{1,7}(?:-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})?"))
                return null;
            return new Item(path,path.substring(path.lastIndexOf('/')+1),false,0,version);
        } catch(JSONException ignored) { return null; }
    }
    static boolean allowed(String path) {
        if(path==null || path.length()>1024 || path.indexOf('\\')>=0 ||
                path.matches("(?s).*[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069].*")) return false;
        String[] parts=path.split("/",-1);
        if(parts.length<2 || !root(parts[0])) return false;
        for(String part:parts) if(part.isEmpty() || part.startsWith(".")) return false;
        return TEXT.matcher(parts[parts.length-1]).matches();
    }
    private static boolean root(String s) {
        return s.equals("desktop") || s.equals("library") || s.equals("documents") || s.equals("downloads");
    }
    static boolean copyName(String name) {
        return name!=null && name.length()<=120 && name.indexOf('/')<0 && name.trim().equals(name)
                && allowed("desktop/"+name);
    }
    private JSONObject call(JSONObject request) throws IOException {
        JSONObject reply=storage.handle(request);
        if(!reply.optBoolean("ok")) {
            String code=reply.optString("error","");
            if("conflict".equals(code)) throw new IOException(CONFLICT);
            if("exists".equals(code)) throw new IOException("That name already exists. Choose a new name.");
            throw new IOException(reply.optString("message","Couldn't access the document."));
        }
        return reply;
    }
    private void checkListing(String path,String token) throws IOException,JSONException {
        if(token==null) return;
        JSONObject stat=call(new JSONObject().put("op","stat").put("path",path)).getJSONObject("entry");
        if(stat.getBoolean("dir") || !token.equals(stat.getString("version")))
            throw new IOException("File changed. Refresh the folder and choose it again.");
    }
    Document open(String path,Path slot) throws IOException,JSONException { return open(path,null,slot); }
    Document open(String path,String token,Path slot) throws IOException,JSONException {
        if(path==null) {
            Files.write(slot,new byte[] {10},java.nio.file.StandardOpenOption.CREATE_NEW,NOFOLLOW_LINKS);
            return new Document(null,null,false,true);
        }
        if(!allowed(path)) throw new IOException("Choose a .txt, .md, .log, .csv, .json or .sql file in WinDeck.");
        checkListing(path,token);
        JSONObject reply=call(new JSONObject().put("op","read").put("path",path));
        checkListing(path,token);
        String raw=reply.getString("text");
        if(raw.startsWith("\uFEFF")) throw new IOException("The file contains a duplicate byte order mark.");
        boolean crlf=raw.contains("\r\n");
        String text=crlf ? raw.replace("\r\n","\n") : raw;
        if(text.indexOf('\r')>=0 || crlf && raw.replace("\r\n","").contains("\n"))
            throw new IOException("Choose a file with consistent LF or CRLF line endings.");
        byte[] data=encode(text,MAX_BYTES);
        if(slot!=null) {
            // A private LF sentinel makes the stock line reader preserve trailing newlines.
            byte[] staged=java.util.Arrays.copyOf(data,data.length+1);
            staged[data.length]=10;
            Files.write(slot,staged,java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE,NOFOLLOW_LINKS);
        }
        return new Document(path,reply.getString("version"),crlf,reply.getBoolean("writable"));
    }
    Document commit(Document doc,Path slot,int expected,String copy) throws IOException,JSONException {
        BasicFileAttributes st=Files.readAttributes(slot,BasicFileAttributes.class,NOFOLLOW_LINKS);
        if(!st.isRegularFile() || st.size()!=expected+1L || expected<0 || expected>MAX_BYTES)
            throw new IOException("The staged document is incomplete.");
        byte[] raw=new byte[expected];
        try(DataInputStream stream=new DataInputStream(Files.newInputStream(slot,NOFOLLOW_LINKS))) {
            stream.readFully(raw);
            if(stream.read()!=10 || stream.read()!=-1) throw new IOException("The staged document has changed.");
        }
        String text=decode(raw,0,raw.length);
        if(text.startsWith("\uFEFF")) throw new IOException("Remove the leading byte order mark before saving.");
        if(doc.crlf) text=text.replace("\n","\r\n");
        JSONObject request=new JSONObject().put("text",text);
        String dest;
        if(copy!=null) {
            if(!copyName(copy)) throw new IOException("Use a plain text filename with an extension.");
            request.put("op","create").put("path","desktop").put("name",copy);
            dest="desktop/"+copy;
        } else {
            if(doc.needsCopy()) throw new IOException("Save a copy to the Desktop.");
            request.put("op","save").put("path",doc.path).put("version",doc.version);
            dest=doc.path;
        }
        JSONObject reply=call(request);
        return new Document(dest,reply.getString("version"),doc.crlf,true);
    }
    ArrayList<Item> browse(String folder,int offset) throws IOException,JSONException {
        ArrayList<Item> page=new ArrayList<>();
        if(folder.isEmpty()) {
            page.add(new Item("desktop","Desktop",true,0));
            page.add(new Item("library","WinDeck Library",true,0));
            page.add(new Item("documents","Documents",true,0));
            page.add(new Item("downloads","Downloads",true,0));
            return page;
        }
        if(!allowed(folder+"/check.txt") || offset<0 || offset>32768) throw new IOException("Folder unavailable.");
        int slash=folder.lastIndexOf('/');
        page.add(new Item(slash<0?"":folder.substring(0,slash),"↑  Back",true,0));
        if(offset>0) page.add(new Item(folder,"Previous page",true,Math.max(0,offset-128)));
        JSONObject reply=call(new JSONObject().put("op","list").put("path",folder).put("offset",offset).put("limit",128));
        JSONArray items=reply.getJSONArray("items");
        for(int i=0;i<items.length();i++) {
            JSONObject row=items.getJSONObject(i);
            String path=row.getString("path"), name=row.getString("name");
            boolean isDir=row.getBoolean("dir");
            if(!allowed(isDir ? path+"/check.txt" : path)) continue;
            if(!isDir && row.optLong("size",0)>MAX_BYTES+MAX_LINES+3) continue;
            page.add(new Item(path,isDir ? name+"  ›" : name,isDir,0,isDir?null:row.getString("version")));
        }
        int next=reply.optInt("next",-1);
        if(next>offset) page.add(new Item(folder,"Next page",true,next));
        return page;
    }
}
