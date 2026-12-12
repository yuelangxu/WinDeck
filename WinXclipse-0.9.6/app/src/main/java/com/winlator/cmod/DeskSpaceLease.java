package com.winlator.cmod;

import com.winlator.cmod.space.SpacePrograms;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongSupplier;

/** One explicitly paired Android guest. Each window gets a separate, short-lived ticket.
 * Incoming catalog data can never launch a package. Each program is selected locally.
 */
final class DeskSpaceLease {
    static final long TTL_MS=12000;
    static final String PLAY_ID="local.windeck.space.googleplay";
    final LongSupplier clock;
    private String peer;
    private int slot=-1;
    private long until;
    private boolean prefer;
    private Ticket files;
    private final Map<String,Ticket> windows=new LinkedHashMap<>();
    private boolean fileSupport;
    private Map<String,App> catalog=Collections.emptyMap(),next;
    private long version;
    private boolean reload;
    static final class App{
        final String pkg,cert,label,entry;
        final byte[] icon;
        private App(String[] fields){
            pkg=fields[0];cert=fields[1];
            entry=SpacePrograms.STORE.equals(pkg)?PLAY_ID:SpacePrograms.key(pkg,cert);
            byte[] bytes=Base64.getUrlDecoder().decode(fields[2]);
            String name=new String(bytes,StandardCharsets.UTF_8);
            if(!Arrays.equals(bytes,name.getBytes(StandardCharsets.UTF_8)))throw new IllegalArgumentException();
            String title=name.replaceAll("[\\p{Cntrl}\\p{Cf}]"," ").trim();
            label=PLAY_ID.equals(entry)?"Google Play":title.isEmpty()||title.length()>80?pkg:title;
            icon=Base64.getUrlDecoder().decode(fields[3]);
            if(icon.length>3100)throw new IllegalArgumentException();
        }
        static App parse(String line){
            if(line==null||line.length()>5100)return null;
            String[] parts=line.split(",",-1);
            if(parts.length!=4||!SpacePrograms.safe(parts[0])||!SpacePrograms.signer(parts[1])
                    ||parts[2].length()>480||parts[3].length()>4140)return null;
            try{return new App(parts);}catch(IllegalArgumentException e){return null;}
        }
    }
    static final class Ticket {
        final String id=UUID.randomUUID().toString().replace("-","");
        final App app;
        private int display;
        Ticket(App app){this.app=app;}
    }
    DeskSpaceLease(LongSupplier clock){this.clock=clock;}
    synchronized boolean linked(){
        if(peer!=null&&clock.getAsLong()>=until)unlink();
        return peer!=null;
    }
    synchronized int index(){return linked()?slot:-1;}
    synchronized boolean preferred(){return linked()&&prefer;}
    synchronized boolean select(boolean guest) {
        if(!linked())return false;
        prefer=guest;
        return true;
    }
    synchronized boolean offer(String key,int index) {return offer(key,index,false);}
    synchronized boolean offer(String key,int index,boolean folders){
        if(key==null||!key.matches("[0-9a-f]{32}")||index<0||index>999||linked())return false;
        fileSupport=folders;peer=key;slot=index;until=clock.getAsLong()+TTL_MS;prefer=false;version++;
        return true;
    }
    synchronized boolean ping(String key){
        if(!linked()||!peer.equals(key))return false;
        until=clock.getAsLong()+TTL_MS;
        return true;
    }
    synchronized boolean revoke(String key){
        if(!linked()||!peer.equals(key))return false;
        unlink();return true;
    }
    synchronized void unlink(){
        fileSupport=false;files=null;peer=null;slot=-1;until=0;prefer=false;windows.clear();
        catalog=Collections.emptyMap();next=null;reload=false;version++;notifyAll();
    }
    synchronized long version(){linked();return version;}
    synchronized boolean hasFiles(){return linked()&&fileSupport;}
    synchronized Ticket openFiles(){
        if(!hasFiles()||files!=null)return null;
        return files=new Ticket(null);
    }
    synchronized boolean filesLive(Ticket t){return t!=null&&files==t&&hasFiles();}
    synchronized String folders(String key){return linked()&&peer.equals(key)&&files!=null?files.id:"";}
    synchronized void closeFiles(Ticket t){if(files==t)files=null;}
    synchronized boolean beginCatalog(String key){
        if(!ping(key))return false;
        reload=false;next=new LinkedHashMap<>();return true;
    }
    synchronized boolean program(String key,String line){
        if(!ping(key)||next==null||next.size()>=512)return false;
        App app=App.parse(line);
        if(app==null||next.containsKey(app.pkg)){next=null;return false;}
        next.put(app.pkg,app);return true;
    }
    synchronized boolean publish(String key,int count){
        if(!ping(key)||next==null||next.size()!=count||!next.containsKey(SpacePrograms.STORE))return false;
        catalog=next;next=null;version++;return true;
    }
    synchronized void refresh(){if(linked())reload=true;}
    synchronized boolean needsCatalog(String key){return linked()&&peer.equals(key)&&reload;}
    synchronized List<App> apps(){
        return linked()?new ArrayList<>(catalog.values()):Collections.emptyList();
    }
    synchronized App find(String pkg){return linked()?catalog.get(pkg):null;}
    synchronized App resolve(String entry){
        if(linked())for(App a:catalog.values())if(a.entry.equals(entry))return a;
        return null;
    }
    synchronized Ticket open(int index){return open(index,find(SpacePrograms.STORE));}
    synchronized Ticket open(int index,App app){
        if(!linked()||index!=slot||windows.size()>=3||app==null||catalog.get(app.pkg)!=app)return null;
        for(Ticket old:windows.values())if(old.app.pkg.equals(app.pkg))return null;
        Ticket ticket=new Ticket(app);windows.put(ticket.id,ticket);
        return ticket;
    }
    synchronized String pending(String key){
        return ping(key)&&!windows.isEmpty()?windows.values().iterator().next().id:"";
    }
    synchronized String requests(String key){
        if(!ping(key))return "";
        StringBuilder jobs=new StringBuilder();
        for(Ticket t:windows.values()){
            if(jobs.length()>0)jobs.append('|');
            jobs.append(t.id).append(':').append(t.app.pkg).append(':').append(t.app.cert);
        }
        return jobs.toString();
    }
    synchronized boolean report(String key,String id,int display){
        if(!ping(key)||display==0||display< -1)return false;
        Ticket ticket=windows.get(id);
        if(ticket==null)return false;
        if(display==-1){windows.remove(id);notifyAll();return true;}
        if(ticket.display!=0)return false;
        for(Ticket t:windows.values())if(t.display==display)return false;
        ticket.display=display;notifyAll();return true;
    }
    synchronized boolean live(Ticket t){return t!=null&&linked()&&windows.get(t.id)==t;}
    synchronized int waitForDisplay(Ticket ticket,long limit) throws InterruptedException {
        long deadline=clock.getAsLong()+limit;
        while(live(ticket)&&ticket.display==0){
            long left=deadline-clock.getAsLong();
            if(left<=0)return -1;
            wait(Math.min(500L,left));
        }
        return live(ticket)?ticket.display:-1;
    }
    synchronized void end(Ticket t){if(t!=null&&windows.remove(t.id,t))notifyAll();}
}
