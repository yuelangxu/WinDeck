package dev.windeck.mac;

import java.util.Arrays;
import java.util.function.Predicate;
import static dev.windeck.mac.Fault.check;

/** One editable document per host-authorized window. Snapshots survive helper teardown. */
final class GuestWorkspace {
    private final Predicate<byte[]> validator;
    private GuestVolume current,saved,previous;
    private final java.util.EnumMap<DocumentRequest.Export,GuestExport> exports=
        new java.util.EnumMap<>(DocumentRequest.Export.class);
    void register(GuestExport[] options){
        check(options!=null && options.length<=2,"Unexpected binary export options");
        for(GuestExport option:options)
            check(option!=null && exports.put(option.format,option)==null,"Repeated export option");
    }
    GuestExport exporter(DocumentRequest.Export format){return exports.get(format);}
    boolean walEnabled(){return current.walEnabled();}
    private boolean dirty,redo;
    int revision;
    private byte[] lastOutput;
    void output(byte[] bytes){lastOutput=bytes==null || bytes.length==0?null:bytes.clone();}
    byte[] exportable(){return lastOutput;}

    GuestWorkspace(GuestVolume initial,Predicate<byte[]> validator){
        check(initial!=null && initial.editable && !initial.hasInputWal() && initial.size()==1 && validator!=null,"Expected one editable document");
        this.validator=validator;
        check(accepts(initial.original(0)),"Document format is not supported");
        current=saved=initial;
    }
    boolean accepts(byte[] bytes){return validator.test(bytes.clone());}
    GuestVolume mount(boolean comparison){return comparison?GuestVolume.pair(saved,current):current;}
    boolean dirty(){return dirty;}
    boolean canUndo(){return previous!=null && !redo;}
    boolean canRedo(){return previous!=null && redo;}
    byte[] draft(){return current.original(0);}
    byte[] lookup(String alias){
        switch(alias){
            case "input-1":return draft();
            case "baseline":return saved.original(0);
            case "undo":return canUndo()?previous.original(0):null;
            case "redo":return canRedo()?previous.original(0):null;
            default:return null;
        }
    }
    void opened(byte[] bytes){
        check(!dirty,"Unsaved changes");
        GuestVolume selected=GuestVolume.editable(bytes);
        current=saved=walEnabled()?selected.withWal(new byte[0]):selected;lastOutput=null;
        previous=null;redo=false;revision++;
    }
    void checkpoint(){saved=current;dirty=false;}
    private void replace(GuestVolume next,boolean isRedo){
        previous=current;current=next;redo=isRedo;lastOutput=null;
        dirty=!Arrays.equals(draft(),saved.original(0));
        revision++;
    }
    boolean publish(GuestVolume next){
        if(next==current)return true;
        if(!accepts(next.original(0)))return false;
        replace(next,false);return true;
    }
    /** Only an existing in-memory snapshot may be restored. The token must still identify it. */
    boolean restore(String origin,byte[] bytes){
        if(origin==null || bytes==null || lookup(origin)!=bytes)return false;
        switch(origin){
            case "baseline":if(dirty)replace(saved,false);return true;
            case "undo":replace(previous,true);return true;
            case "redo":replace(previous,false);return true;
            default:return false;
        }
    }
}
