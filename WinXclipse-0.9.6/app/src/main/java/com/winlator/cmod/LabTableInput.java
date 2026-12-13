package com.winlator.cmod;

import dev.windeck.mac.DocumentIO;
import dev.windeck.mac.DocumentRequest;
import dev.windeck.mac.GuestTool;
import dev.windeck.mac.tables.TableDeskCatalog;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * One Open DB transaction. Names, file revisions and all host paths are local
 * to the chooser. The Mac program only receives the final immutable snapshot.
 * Archive entries are never extracted to storage or treated as code.
 */
final class LabTableInput {
    static final class Choice {
        final String path,version,name;
        final DeskStorage.TableInput data;
        Choice(DeskStorage disk,String path,String version,boolean log)throws IOException {
            this.path=path;this.version=version;
            name=path.substring(path.lastIndexOf('/')+1);
            data=disk.tableInput(path,version,log);
        }
        void recheck(DeskStorage disk,boolean log)throws IOException {
            DeskStorage.TableInput updated=disk.tableInput(path,version,log);
            if(data.companionRequired!=updated.companionRequired||!Arrays.equals(updated.bytes,data.bytes))
                throw new IOException("Snapshot changed");
        }
    }
    final Choice main;
    final boolean needsWalDecision;
    final boolean mayOpenAlone;
    final String name;
    private final TableDeskCatalog catalog;
    private final DocumentIO.Source source;
    private Choice selectedLog;

    private static void check(BooleanSupplier live)throws InterruptedIOException {
        if(!live.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    LabTableInput(TableDeskCatalog catalog,DeskStorage disk,String path,String version,BooleanSupplier live,
                  Consumer<GuestTool.Run> started)throws IOException {
        this.catalog=catalog;
        check(live);
        main=new Choice(disk,path,version,false);
        byte[] bytes=main.data.bytes;
        String ext=DeskRuntimeRegistry.extension(main.name);
        TableDeskCatalog.InputKind kind=TableDeskCatalog.identify(bytes);
        if(DeskStorage.archiveName(main.name)){
            DocumentRequest.Export format=ext.equals("zip")?DocumentRequest.Export.ZIP:DocumentRequest.Export.ZLIB;
            if(kind!=(format==DocumentRequest.Export.ZIP?TableDeskCatalog.InputKind.ZIP:TableDeskCatalog.InputKind.ZLIB))
                throw new IOException("Archive format does not match");
            check(live);
            bytes=catalog.unpack(()->new ByteArrayInputStream(main.data.bytes),format,started).bytes();
            kind=TableDeskCatalog.identify(bytes);
        }
        if(kind!=TableDeskCatalog.InputKind.DATABASE&&kind!=TableDeskCatalog.InputKind.WAL_DATABASE)
            throw new IOException("Unsupported database snapshot");
        check(live);
        needsWalDecision=kind==TableDeskCatalog.InputKind.WAL_DATABASE;
        mayOpenAlone=!main.data.companionRequired;
        byte[] snapshot=bytes;
        source=()->new ByteArrayInputStream(snapshot);
        name=main.name;
    }
    DocumentIO.Source standalone(){
        if(needsWalDecision)throw new IllegalStateException("Missing log decision");
        return source;
    }
    void selectLog(DeskStorage disk,String path,String version)throws IOException {
        selectedLog=null;
        if(!needsWalDecision||(!mayOpenAlone&&!path.equals(main.path+"-wal")))
            throw new IOException("Select the original matching log");
        selectedLog=new Choice(disk,path,version,true);
    }
    String logName(){return selectedLog==null?"":selectedLog.name;}
    void clearLog(){selectedLog=null;}
    DocumentIO.Checkpoint recover(DeskStorage disk,boolean paired,BooleanSupplier live,
                                  Consumer<GuestTool.Run> started)throws IOException {
        final Choice log=selectedLog;
        if(!needsWalDecision||paired!=(log!=null)||(!paired&&!mayOpenAlone))
            throw new IOException("Explicit matching selection required");
        check(live);
        main.recheck(disk,false);
        if(paired)log.recheck(disk,true);
        check(live);
        DocumentIO.Checkpoint checked=paired?
                catalog.recover(source,()->new ByteArrayInputStream(log.data.bytes),started):
                catalog.checkpointed(source,started);
        check(live);
        return checked;
    }
}

