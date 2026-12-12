package com.winlator.cmod;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.*;

/** Single-item Explorer ZIP operations. Publish only a fully closed archive/tree. */
final class DeskArchive {
    private static final int MAX_FILES=16000, MAX_DEPTH=48;
    private static final long MAX_BYTES=12L*1024*1024*1024;
    private final byte[] buf=new byte[131072];
    private int files;
    private long bytes;

    static File create(File source, boolean extract) throws IOException {
        if(source==null||!source.getAbsoluteFile().equals(source.getCanonicalFile())||
                !(source.isFile()||source.isDirectory()))throw new IOException("Invalid source.");
        String name=source.getName();
        if(extract&&(!source.isFile()||!name.toLowerCase(Locale.ROOT).endsWith(".zip")))
            throw new IOException("Choose a ZIP file.");
        String stem=extract?name.substring(0,name.length()-4):name;
        if(stem.trim().isEmpty()||stem.startsWith("."))throw new IOException("Rename the file before extracting it.");
        Path base=source.toPath().getParent();
        Path tmp=extract?Files.createTempDirectory(base,".wd-unzip-"):Files.createTempFile(base,".wd-zip-",".part");
        boolean published=false;
        try {
            DeskArchive a=new DeskArchive();
            if(extract)a.unpack(source,tmp);
            else try(ZipOutputStream out=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp),131072))){
                out.setLevel(Deflater.BEST_SPEED);
                a.add(source.toPath(),name,out,0);
            }
            for(int i=1;i<1000;i++){
                Path target=base.resolve(stem+(i==1?"":" ("+i+")")+(extract?"":".zip"));
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))continue;
                Files.move(tmp,target);
                published=true;
                return target.toFile();
            }
            throw new IOException("Choose a different name.");
        }finally{
            if(!published)Files.walkFileTree(tmp,new SimpleFileVisitor<Path>(){
                @Override public FileVisitResult visitFile(Path p,BasicFileAttributes attr)throws IOException{
                    Files.deleteIfExists(p);return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path p,IOException error)throws IOException{
                    if(error!=null)throw error;Files.deleteIfExists(p);return FileVisitResult.CONTINUE;
                }
            });
        }
    }
    private void check(String name)throws IOException{
        if(++files>MAX_FILES||name.length()>1024||name.startsWith("/")||name.indexOf('\\')>=0||
                name.indexOf(':')>=0||name.indexOf('\0')>=0)throw new IOException("Unsupported ZIP path or too many entries.");
        String[] parts=name.split("/",-1);
        if(parts.length>MAX_DEPTH)throw new IOException("Too many nested folders.");
        for(String part:parts)if(part.isEmpty()||part.equals(".")||part.equals("..")||part.endsWith(".")||
                part.endsWith(" ")||part.startsWith(".wd-")||part.startsWith(".windeck")||part.length()>255)
            throw new IOException("Unsafe or unsupported ZIP entry.");
    }
    private void transfer(InputStream in,OutputStream out,CRC32 crc)throws IOException{
        for(int n;(n=in.read(buf))!=-1;){
            bytes+=n;
            if(bytes>MAX_BYTES)throw new IOException("Archive exceeds 12 GB.");
            if(crc!=null)crc.update(buf,0,n);
            out.write(buf,0,n);
        }
    }
    private void add(Path p,String name,ZipOutputStream out,int depth)throws IOException{
        check(name);
        BasicFileAttributes attr=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attr.isRegularFile()&&!attr.isDirectory())throw new IOException("Links and special files are not supported.");
        ZipEntry entry=new ZipEntry(name+(attr.isDirectory()?"/":""));
        entry.setTime(attr.lastModifiedTime().toMillis());out.putNextEntry(entry);
        if(attr.isRegularFile()){
            try(InputStream in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){transfer(in,out,null);}
        }
        out.closeEntry();
        if(attr.isDirectory())try(DirectoryStream<Path> children=Files.newDirectoryStream(p)){
            for(Path child:children){
                String leaf=child.getFileName().toString();
                if(leaf.startsWith(".wd-")||leaf.startsWith(".windeck"))continue;
                add(child,name+"/"+leaf,out,depth+1);
            }
        }
    }
    private void unpack(File source,Path root)throws IOException{
        try(ZipFile zip=new ZipFile(source)){
            if(zip.size()>MAX_FILES)throw new IOException("Too many entries.");
            long budget=Math.min(MAX_BYTES,Math.max(0,source.getUsableSpace()-67108864L));
            Enumeration<? extends ZipEntry> list=zip.entries();
            while(list.hasMoreElements()){
                ZipEntry e=list.nextElement();
                String name=e.getName();
                if(e.isDirectory()&&name.endsWith("/"))name=name.substring(0,name.length()-1);
                check(name);
                Path p=root.resolve(name).normalize();
                if(!p.startsWith(root)||!p.toFile().getCanonicalFile().equals(p.toFile()))throw new IOException("Invalid entry path.");
                if(e.isDirectory()){Files.createDirectories(p);continue;}
                if(e.getSize()<0||e.getSize()>budget-bytes)throw new IOException("Insufficient free space or oversized ZIP.");
                Files.createDirectories(p.getParent());
                long start=bytes;CRC32 crc=new CRC32();
                try(InputStream in=zip.getInputStream(e);OutputStream out=Files.newOutputStream(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                    transfer(in,out,crc);
                }
                if(bytes-start!=e.getSize()||crc.getValue()!=e.getCrc())throw new IOException("Damaged ZIP entry.");
            }
        }
    }
}

