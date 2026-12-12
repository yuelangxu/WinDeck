package com.winlator.cmod;

import local.windeck.ios.DeckBundle;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Both paths recheck the pinned metadata/executable pairs before creating a session. */
final class LabIosProgram {
    private LabIosProgram() {}

    static DeckBundle read(DeskStorage storage,File cache,String path) throws IOException {
        if(path.toLowerCase(Locale.ROOT).endsWith(".ipa")){
            File ipa=storage.mediaFile(path);
            if(ipa.length()>DeckBundle.MAX_IPA_BYTES)throw new IOException("Size");
            try(InputStream in=Files.newInputStream(ipa.toPath(),LinkOption.NOFOLLOW_LINKS)){
                return DeckBundle.readIpa(in);
            }
        }
        String name=path.substring(path.lastIndexOf('/')+1);
        if(!name.equals("Chroma.app")&&!name.equals("Panel.app")&&!name.equals("Pace.app")&&!name.equals("Duet.app"))throw new IOException("Name");
        String executable=name.substring(0,name.length()-4);
        File metadata=storage.mediaFile(path+"/Info.plist");
        File binary=storage.mediaFile(path+"/"+executable);
        File dir=metadata.getParentFile();
        if(dir==null||!name.equals(dir.getName())||!dir.equals(binary.getParentFile()))throw new IOException("Folder");
        Set<String> members=new HashSet<>(Arrays.asList("Info.plist",executable));
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(dir.toPath())){
            for(Path p:entries)if(!members.remove(p.getFileName().toString()))throw new IOException("Unexpected file");
        }
        if(!members.isEmpty())throw new IOException("Missing file");

        // Stage only the two bounded files, using generated private paths and no recursive deletion.
        Path base=Files.createTempDirectory(cache.getCanonicalFile().toPath(),"lab-");
        Path app=base.resolve(name),info=app.resolve("Info.plist"),code=app.resolve(executable);
        try {
            Files.createDirectory(app);
            snapshot(metadata,info,DeckBundle.MAX_PLIST_BYTES);
            snapshot(binary,code,DeckBundle.MAX_EXECUTABLE_BYTES);
            return DeckBundle.openApp(app);
        } finally {
            for(Path p:new Path[]{code,info,app,base})Files.deleteIfExists(p);
        }
    }
    private static void snapshot(File from,Path to,int limit)throws IOException {
        long size=from.length();
        if(size<=0||size>limit)throw new IOException("Unexpected file size");
        try(InputStream in=Files.newInputStream(from.toPath(),LinkOption.NOFOLLOW_LINKS);
            OutputStream out=Files.newOutputStream(to,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
            byte[] buf=new byte[8192];
            int total=0;
            for(int n;(n=in.read(buf))!=-1;){
                if(n<=0||n>size-total)throw new IOException("Size changed");
                out.write(buf,0,n);total+=n;
            }
            if(total!=size)throw new IOException("Size changed");
        }
    }
}

