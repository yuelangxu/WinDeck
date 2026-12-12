package com.winlator.cmod;

import org.json.JSONException;
import org.json.JSONObject;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.parsers.SAXParserFactory;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.*;
import java.util.zip.*;

/** Read-only preflight of one iOS bundle. No unpacking, signing or DRM changes. */
final class DeskIpa {
    private static final int MAX_PLIST=1024*1024, MAX_EXE=128*1024*1024, MAX_LOAD=1024*1024;
    private static void require(boolean ok) throws IOException {
        if(!ok)throw new IOException("Invalid, incomplete or unsupported iOS application bundle.");
    }

    static JSONObject inspect(File file) throws IOException {
        require(file!=null && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)
                && file.length()>0 && file.length()<=2L*1024*1024*1024);
        checkDirectory(file);
        try(ZipFile zip=new ZipFile(file)){
            require(zip.size()>0 && zip.size()<=32000);
            ZipEntry info=null;
            Set<String> names=new HashSet<>();
            Enumeration<? extends ZipEntry> all=zip.entries();
            int chars=0;
            while(all.hasMoreElements()){
                ZipEntry e=all.nextElement();
                String path=e.getName();
                require(path.length()<=1024 && (chars+=path.length())<=4*MAX_PLIST && names.add(path)
                        && !path.startsWith("/") && path.indexOf('\\')<0 && !path.matches("(?s).*\\p{Cntrl}.*")
                        && !path.contains("//") && !path.matches("(^|.*/)[.]{1,2}(/.*|$)"));
                if(path.matches("Payload/[^/]+\\.app/Info\\.plist")){
                    require(info==null);
                    info=e;
                }
            }
            require(info!=null && info.getSize()>0 && info.getSize()<=MAX_PLIST);
            byte[] plist=new byte[(int)info.getSize()];
            try(ReaderStream in=new ReaderStream(zip,info)){
                in.readFully(plist);
                finish(in,info);
            }
            String exe=new String(plist,0,Math.min(8,plist.length),StandardCharsets.US_ASCII).equals("bplist00")
                    ? new Binary(plist).executable() : xml(plist);
            require(exe!=null && exe.length()>0 && exe.length()<=255 && !exe.startsWith(".")
                    && !exe.matches("(?s).*[\\p{Cntrl}/\\\\:].*"));
            String bundle=info.getName().substring("Payload/".length(),info.getName().length()-".app/Info.plist".length());
            require(!bundle.isEmpty() && !bundle.matches("(?s).*\\p{Cntrl}.*"));
            ZipEntry entry=zip.getEntry("Payload/"+bundle+".app/"+exe);
            require(entry!=null && !entry.isDirectory() && entry.getSize()>=28);
            if(entry.getSize()>MAX_EXE)throw new IOException("This iOS executable exceeds the 128 MiB inspection limit.");
            DeskIpa probe=new DeskIpa();
            try(ReaderStream in=new ReaderStream(zip,entry)){
                probe.read(in,entry.getSize());
                finish(in,entry);
            }
            String explanation=probe.encrypted ? "The 32-bit ARM executable is encrypted. It cannot be handed to touchHLE."
                    : probe.arm ? "An early 32-bit ARM executable was found. touchHLE can try some older iOS apps. This check cannot verify support for this app."
                    : "No supported early 32-bit ARM executable was found. This runtime cannot run 64-bit-only or simulator apps.";
            return new JSONObject().put("name",bundle).put("arch",String.join(", ",probe.arch))
                    .put("candidate",probe.arm&&!probe.encrypted).put("explanation",explanation);
        }catch(JSONException e){
            throw new IOException("Could not describe this iOS application.",e);
        }catch(RuntimeException e){
            throw new IOException("Could not inspect this iOS application.",e);
        }
    }

    // Bound the conventional ZIP central directory before ZipFile allocates
    // its index. Multi-disk, ZIP64 and self-extracting containers are outside
    // the supported IPA profile.
    private static void checkDirectory(File file)throws IOException{
        try(RandomAccessFile input=new RandomAccessFile(file,"r")){
            long size=input.length();
            byte[] tail=new byte[(int)Math.min(65535+22,size)];
            input.seek(size-tail.length);
            input.readFully(tail);
            ByteBuffer data=ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
            for(int i=tail.length-22;i>=0;i--){
                if(data.getInt(i)!=0x06054b50 || (data.getShort(i+20)&65535)!=tail.length-i-22)continue;
                int entries=data.getShort(i+10)&65535;
                long bytes=u(data.getInt(i+12)),offset=u(data.getInt(i+16));
                require(data.getInt(i+4)==0 && entries>0 && entries<=32000
                        && (data.getShort(i+8)&65535)==entries && bytes>=46L*entries
                        && bytes<=8L*MAX_PLIST && offset+bytes==size-tail.length+i);
                return;
            }
            throw new IOException("Missing iOS package directory.");
        }
    }

    private static final class ReaderStream extends DataInputStream {
        ReaderStream(ZipFile zip,ZipEntry entry)throws IOException{
            super(new CheckedInputStream(zip.getInputStream(entry),new CRC32()));
        }
        long checksum(){return ((CheckedInputStream)in).getChecksum().getValue();}
    }
    private static void finish(ReaderStream in,ZipEntry entry)throws IOException{
        require(in.read()==-1 && in.checksum()==entry.getCrc());
    }

    private final Set<String> arch=new LinkedHashSet<>();
    private boolean arm,encrypted;
    private static long u(int n){return n&0xffffffffL;}
    private static byte[] bytes(DataInputStream in,int size)throws IOException{
        byte[] b=new byte[size];
        in.readFully(b);return b;
    }
    private static void skip(DataInputStream in,long n)throws IOException{
        require(n>=0 && n<=MAX_EXE);
        byte[] buf=new byte[16384];
        while(n>0){int count=(int)Math.min(n,buf.length);in.readFully(buf,0,count);n-=count;}
    }
    private void read(DataInputStream in,long length)throws IOException{
        int magic=in.readInt();
        if(magic!=0xcafebabe && magic!=0xcafebabf){
            slice(in,length,magic,0,0);return;
        }
        boolean fat64=magic==0xcafebabf;
        int count=in.readInt();
        require(count>0 && count<=16);
        long pos=8L+count*(fat64?32:20);
        TreeMap<Long,long[]> slices=new TreeMap<>();
        for(int i=0;i<count;i++){
            int cpu=in.readInt(),sub=in.readInt();
            long offset=fat64?in.readLong():u(in.readInt()),size=fat64?in.readLong():u(in.readInt());
            int align=in.readInt();
            if(fat64)require(in.readInt()==0);
            require(cpu!=0 && offset>=pos && size>=28 && size<=length && offset<=length-size
                    && align>=0 && align<=30 && offset%(1L<<align)==0);
            require(slices.put(offset,new long[]{size,cpu,sub})==null);
        }
        for(Map.Entry<Long,long[]> item:slices.entrySet()){
            long[] s=item.getValue();
            skip(in,item.getKey()-pos);
            slice(in,s[0],in.readInt(),(int)s[1],(int)s[2]);
            pos=item.getKey()+s[0];
        }
        skip(in,length-pos);
    }
    private void slice(DataInputStream in,long length,int magic,int expected,int subtype)throws IOException{
        boolean wide=magic==0xcffaedfe;
        require(wide||magic==0xcefaedfe);
        int header=wide?32:28;
        ByteBuffer h=ByteBuffer.wrap(bytes(in,header-4)).order(ByteOrder.LITTLE_ENDIAN);
        int cpu=h.getInt(),sub=h.getInt(),kind=h.getInt(),n=h.getInt(),len=h.getInt();
        require((expected==0||expected==cpu&&subtype==sub) && kind==2 && cpu!=0 && wide==((cpu&0x1000000)!=0)
                && n>0 && n<=8192 && len>=n*8 && len<=MAX_LOAD && len<=length-header);
        ByteBuffer b=ByteBuffer.wrap(bytes(in,len)).order(ByteOrder.LITTLE_ENDIAN);
        int p=0;
        boolean crypt=false,text=false;
        for(int i=0;i<n;i++){
            require(p<=len-8);
            int cmd=b.getInt(p),size=b.getInt(p+4);
            require(size>=8 && size<=len-p && (size&3)==0);
            if(cmd==0x21||cmd==0x2c){
                require(size>=(cmd==0x21?20:24));
                require(u(b.getInt(p+8))+u(b.getInt(p+12))<=length);
                crypt|=b.getInt(p+16)!=0;
            }
            if(cmd==(wide?0x19:1)){
                require(size>=(wide?72:56));
                long single=wide?b.getLong(p+40):u(b.getInt(p+32));
                long total=wide?b.getLong(p+48):u(b.getInt(p+36));
                require(single>=0 && total>=0 && total<=length && single<=length-total);
                if(total>0 && b.getInt(p+8)==0x45545f5f && b.getShort(p+12)==0x5458 && b.get(p+14)==0)text=true;
            }
            p+=size;
        }
        require(p==len && text);
        int model=sub&0xffffff;
        if(cpu==12){
            boolean early=model==0||model==6||model==9||model==11;
            arm|=early;encrypted|=early&&crypt;
            arch.add(model==6?"ARMv6":model==9?"ARMv7":model==11?"ARMv7s":"ARM 32-bit");
        }else arch.add(cpu==0x100000c?"ARM64":cpu==7?"x86":cpu==0x1000007?"x86-64":"Other");
        skip(in,length-header-len);
    }

    private static String xml(byte[] bytes)throws IOException{
        String input=new String(bytes,StandardCharsets.UTF_8).replaceFirst("^\uFEFF","")
                .replaceFirst("<!DOCTYPE\\s+plist\\s+PUBLIC\\s+\"-//Apple(?: Computer)?//DTD PLIST 1\\.0//EN\"\\s+\"https?://www\\.apple\\.com/DTDs/PropertyList-1\\.0\\.dtd\"\\s*>","");
        require(!input.contains("<!DOCTYPE")&&!input.contains("<!ENTITY")&&input.indexOf('\0')<0);
        class Reader extends DefaultHandler {
            int depth;
            boolean expect;
            String value;
            final StringBuilder buffer=new StringBuilder();
            public InputSource resolveEntity(String pub,String sys)throws SAXException{throw new SAXException();}
            public void startElement(String u,String local,String name,Attributes attrs)throws SAXException{
                depth++;
                if(depth>48 || depth==1&&!name.equals("plist") || depth==2&&!name.equals("dict")
                        || depth==3&&expect&&!name.equals("string") || depth>3&&expect)throw new SAXException();
                if(depth==3)buffer.setLength(0);
            }
            public void characters(char[] c,int off,int len){if(depth==3)buffer.append(c,off,len);}
            public void endElement(String u,String local,String name)throws SAXException{
                if(depth==3){
                    if(expect){if(value!=null)throw new SAXException();value=buffer.toString();expect=false;}
                    else if(name.equals("key")&&buffer.toString().equals("CFBundleExecutable"))expect=true;
                }
                depth--;
            }
        }
        Reader r=new Reader();
        try{
            SAXParserFactory.newInstance().newSAXParser().parse(new InputSource(new StringReader(input)),r);
            require(!r.expect);return r.value;
        }catch(Exception e){throw new IOException("Invalid iOS metadata.",e);}
    }

    /** Only the root dictionary and its string keys are traversed. No recursion. */
    private static final class Binary {
        final ByteBuffer data;
        final int count,root,refs,width,table;
        int cursor;
        Binary(byte[] bytes)throws IOException{
            data=ByteBuffer.wrap(bytes);
            int trailer=bytes.length-32;
            require(trailer>=9);
            width=data.get(trailer+6)&255;refs=data.get(trailer+7)&255;
            count=number(trailer+8,8);root=number(trailer+16,8);table=number(trailer+24,8);
            require(count>0 && count<=65536 && width>=1 && width<=8 && refs>=1 && refs<=8
                    && table>=9 && table<=trailer-count*width);
        }
        int number(int pos,int size)throws IOException{
            require(pos>=0 && pos<=data.capacity()-size);
            long n=0;
            for(int i=0;i<size;i++){n=(n<<8)|(data.get(pos+i)&255);require(n<=data.capacity());}
            return (int)n;
        }
        int object(int id)throws IOException{
            require(id>=0 && id<count);
            cursor=number(table+id*width,width);
            require(cursor>=8 && cursor<table);
            return data.get(cursor++)&255;
        }
        int length(int tag)throws IOException{
            if((tag&15)<15)return tag&15;
            require(cursor<table);
            int marker=data.get(cursor++)&255;
            require(marker>=16&&marker<=19);
            int size=1<<(marker&15),n=number(cursor,size);
            cursor+=size;return n;
        }
        String string(int id)throws IOException{
            int marker=object(id),type=marker>>4;
            require(type==5||type==6);
            int size=length(marker)*(type==6?2:1);
            require(size<=1024 && cursor<=table-size);
            return new String(data.array(),cursor,size,type==6?StandardCharsets.UTF_16BE:StandardCharsets.US_ASCII);
        }
        String executable()throws IOException{
            int tag=object(root);
            require(tag>>4==13);
            int n=length(tag),start=cursor;
            require(n<=2048 && start<=table-2*n*refs);
            String result=null;
            for(int i=0;i<n;i++)if(string(number(start+i*refs,refs)).equals("CFBundleExecutable")){
                require(result==null);
                result=string(number(start+(i+n)*refs,refs));
            }
            return result;
        }
    }
}
