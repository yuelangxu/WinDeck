package dev.windeck.mac;

import java.io.*;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;
import static dev.windeck.mac.Fault.check;

/** File, asset, or document-provider input. Only two bundle paths are requested. */
public final class MacApp {
    public interface Source { InputStream open(String relative) throws IOException; }
    public final String name;
    public final byte[] image;
    public MacApp(String name,byte[] image){this.name=name;this.image=image;}
    public static MacApp bundle(Source root)throws IOException {
        String exe;
        try(InputStream in=root.open("Contents/Info.plist")){
            exe=executable(Runner.read(in,131072));
        }
        try(InputStream in=root.open("Contents/MacOS/"+exe)){
            return new MacApp(exe,Runner.read(in,Runner.MAX_FILE));
        }
    }
    public static MacApp load(File input)throws IOException {
        final File file=input.getCanonicalFile();
        if(file.isDirectory()){
            check(file.getName().endsWith(".app"),"Expected a .app directory");
            return bundle(relative->{
                File f=new File(file,relative).getCanonicalFile();
                check(f.getPath().startsWith(file.getPath()+File.separator) && f.isFile(),"Missing or external bundle member");
                return new FileInputStream(f);
            });
        }
        check(file.isFile(),"File does not exist");
        try(InputStream in=new FileInputStream(file)){
            return new MacApp(file.getName(),Runner.read(in,Runner.MAX_FILE));
        }
    }
    static String executable(byte[] bytes) {
        check(bytes.length<=131072 && bytes.length>=8,"Invalid Info.plist size");
        String s=new String(bytes,0,8,StandardCharsets.US_ASCII).equals("bplist00")?
            new Binary(bytes).find():xml(bytes);
        check(s!=null && s.length()>0 && s.length()<=255 && !s.equals(".") && !s.equals("..") &&
            !s.endsWith(".") && !s.endsWith(" "),"Invalid CFBundleExecutable");
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            check(c>=32 && "/\\:*?\"<>|".indexOf(c)<0 && c!='\ufffd',"Invalid executable name");
        }
        return s;
    }
    private static String xml(byte[] bytes) {
        String text=new String(bytes,StandardCharsets.UTF_8);
        // Strip only the conventional property-list external identifier. Never fetch it.
        text=text.replaceFirst("<!DOCTYPE\\s+plist\\s+PUBLIC\\s+\"-//Apple//DTD PLIST 1\\.0//EN\"\\s+\"http://www\\.apple\\.com/DTDs/PropertyList-1\\.0\\.dtd\"\\s*>","");
        check(!text.contains("<!DOCTYPE") && !text.contains("<!ENTITY") && text.indexOf(0)<0,"Unsupported XML declaration");
        final class Handler extends DefaultHandler {
            int depth;
            boolean key=true,want;
            String exe;
            final StringBuilder part=new StringBuilder();
            @Override public InputSource resolveEntity(String pub,String sys)throws SAXException {
                throw new SAXException("No external XML resources");
            }
            @Override public void startElement(String uri,String local,String tag,Attributes attrs){
                depth++;
                check(depth<=48 && (depth!=1 || tag.equals("plist")) && (depth!=2 || tag.equals("dict")),"Invalid plist structure");
                if(depth==3) {
                    check(key==tag.equals("key") && (!want || tag.equals("string")),"Invalid plist key or value");
                    part.setLength(0);
                }
                if(depth>3)check(!key && !want,"Invalid nested plist value");
            }
            @Override public void characters(char[] buf,int off,int n){if(depth==3)part.append(buf,off,n);}
            @Override public void endElement(String uri,String local,String tag){
                if(depth==3){
                    if(key)want=part.toString().equals("CFBundleExecutable");
                    else if(want){check(exe==null,"Duplicate bundle executable");exe=part.toString();want=false;}
                    key=!key;
                }
                if(depth==2)check(key,"Missing plist value");
                depth--;
            }
        }
        try{
            Handler handler=new Handler();
            SAXParserFactory.newInstance().newSAXParser().parse(new InputSource(new StringReader(text)),handler);
            return handler.exe;
        }catch(Fault f){throw f;}catch(Exception e){throw new Fault("Malformed XML plist");}
    }
    /** Resolve just the top-level dictionary and its executable string. No recursive object graph. */
    private static final class Binary {
        final byte[] b;
        final int table,offsetSize,refSize,num,top;
        Binary(byte[] data){
            b=data;
            int t=b.length-32;check(t>=8,"Short binary plist");
            offsetSize=read(t+6,1);refSize=read(t+7,1);num=read(t+8,8);
            top=read(t+16,8);table=read(t+24,8);
            check(offsetSize>0 && offsetSize<=8 && refSize>0 && refSize<=8 &&
                num>0 && num<=16384 && top<num && table>=8 && table+num*offsetSize==t,"Invalid plist trailer");
        }
        int read(int p,int width){
            MachO.span(p,width,b.length);
            long value=0;
            for(int i=0;i<width;i++) {
                value=(value<<8)|(b[p+i]&255);
                check(value<=b.length,"Oversized plist offset");
            }
            return (int)value;
        }
        int pos(int id){
            check(id>=0 && id<num,"Invalid plist reference");
            int p=read(table+id*offsetSize,offsetSize);
            check(p>=8 && p<table,"Invalid plist object offset");return p;
        }
        int start;
        int length(int p){
            int n=b[p]&15;
            start=p+1;
            if(n!=15)return n;
            check(start<table && (b[start]&0xfc)==16,"Invalid plist length");
            int width=1<<(b[start++]&3);
            n=read(start,width); start+=width;
            return n;
        }
        String string(int ref){
            int p=pos(ref),type=(b[p]&255)>>>4;
            check(type==5 || type==6,"Expected plist string");
            int len=length(p)*(type==5?1:2);
            MachO.span(start,len,table);
            check(len<=2048,"Plist string too long");
            return new String(b,start,len,type==5?StandardCharsets.US_ASCII:StandardCharsets.UTF_16BE);
        }
        String find(){
            int p=pos(top);check((b[p]&240)==208,"Expected plist dictionary");
            int n=length(p),keys=start;
            check(n<=4096,"Too many plist keys");
            MachO.span(keys,n*2*refSize,table);
            String found=null;
            for(int i=0;i<n;i++)if(string(read(keys+i*refSize,refSize)).equals("CFBundleExecutable")){
                check(found==null,"Duplicate bundle executable");
                found=string(read(keys+(i+n)*refSize,refSize));
            }
            return found;
        }
    }
}
