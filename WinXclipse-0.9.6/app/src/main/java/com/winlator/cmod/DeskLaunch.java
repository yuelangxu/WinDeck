package com.winlator.cmod;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.UUID;

/** Short wire name for a single absolute Unicode path. No command interpreter. */
final class DeskLaunch {
    static boolean valid(String path) {
        if(path==null || path.length()>4096 || !(path.startsWith("C:\\") || path.startsWith("D:\\"))) return false;
        String lower=path.toLowerCase(Locale.ROOT);
        if(!lower.endsWith(".exe")&&!lower.endsWith(".msi"))return false;
        for(int i=3;i<path.length();i++){
            char c=path.charAt(i);
            if(c<' ' || "\"/:*?<>|".indexOf(c)>=0)return false;
        }
        for(String part:path.substring(3).split("\\\\",-1)){
            if(part.isEmpty()||part.endsWith(".")||part.endsWith(" "))return false;
        }
        return true;
    }
    static boolean needsTicket(String path) {
        return !StandardCharsets.US_ASCII.newEncoder().canEncode(path)
            ||path.length()+(path.toLowerCase(Locale.ROOT).endsWith(".msi")?16:0)>51;
    }
    static File ticket(File drive,String path) throws IOException {
        if(!valid(path))throw new IOException("Invalid Windows application path.");
        File dir=new File(drive,".launch");
        Files.createDirectories(dir.toPath());
        if(!Files.isDirectory(dir.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("Launch folder unavailable.");
        File out=new File(dir,UUID.randomUUID().toString().replace("-","").substring(0,20)+".req");
        Files.write(out.toPath(),path.getBytes(StandardCharsets.UTF_16LE),StandardOpenOption.CREATE_NEW);
        return out;
    }
}
