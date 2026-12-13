package dev.windeck.mac;

import java.io.*;
import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Explicit read-only inputs. No filesystem access, names from providers, or shared cursors. */
public final class GuestFiles {
    public static final int MAX_FILES=4, MAX_TOTAL_BYTES=16384, MAX_OPENS=16, MAX_READ_BYTES=32768;
    private final byte[][] data;
    private final Map<String,byte[]> resources;
    private GuestFiles(byte[][] copy){this(copy,Collections.emptyMap());}
    private GuestFiles(byte[][] copy,Map<String,byte[]> resources){data=copy;this.resources=resources;}

    /** Optional, explicitly named read-only bundle data. Names never come from a provider path. */
    public static GuestFiles resources(Map<String,byte[]> approved){
        return new GuestFiles(new byte[0][]).withResources(approved);
    }
    /** Return a new grant with these resources, preserving only the numbered document inputs. */
    public GuestFiles withResources(Map<String,byte[]> approved){
        check(approved!=null && !approved.isEmpty() && approved.size()<=32,"Invalid resource count");
        HashMap<String,byte[]> result=new HashMap<>();
        int bytes=0;
        for(Map.Entry<String,byte[]> item:approved.entrySet()){
            String name=item.getKey();byte[] value=item.getValue();
            check(name!=null && name.length()<=192 && name.matches("[a-zA-Z0-9_-][a-zA-Z0-9_./-]*"),"Invalid bundle name");
            String[] parts=name.split("/",-1);
            check(parts.length<=8,"Excessive bundle depth");
            for(String part:parts)check(!part.isEmpty() && part.charAt(0)!='.' && part.length()<=64,"Invalid bundle component");
            check(value!=null && value.length<=DocumentRequest.MAX_BYTES &&
                value.length<=MAX_READ_BYTES-bytes,"Resource size limit exceeded");
            bytes+=value.length;
            String path="/bundle/"+name;
            for(String other:result.keySet())check(!other.startsWith(path+"/") && !path.startsWith(other+"/"),
                "Ambiguous bundle directory");
            check(result.size()<32 && result.put(path,value.clone())==null,"Duplicate resource");
        }
        return new GuestFiles(data,Collections.unmodifiableMap(result));
    }
    private String resourcePath(String alias){
        if(resources.isEmpty() || alias.length()>512 ||
            !(alias.equals("/bundle")||alias.startsWith("/bundle/")))return null;
        ArrayDeque<String> parts=new ArrayDeque<>();
        for(String part:alias.substring(7).split("/")){
            if(part.isEmpty() || part.equals("."))continue;
            if(part.equals("..")){
                if(parts.isEmpty())return null;
                parts.removeLast();
            }else{
                if(part.length()>64 || parts.size()>=8)return null;
                parts.addLast(part);
            }
        }
        return parts.isEmpty()?"/bundle":"/bundle/"+String.join("/",parts);
    }

    /** Copy bytes, including binary data. Give each run only the documents approved for it. */
    public static GuestFiles of(byte[]... documents){
        check(documents!=null && documents.length>0 && documents.length<=MAX_FILES,"Invalid input count");
        byte[][] copy=new byte[documents.length][];
        int total=0;
        for(int i=0;i<copy.length;i++){
            byte[] bytes=documents[i];
            check(bytes!=null && bytes.length<=DocumentRequest.MAX_BYTES,"Invalid input size");
            total+=bytes.length;
            check(total<=MAX_TOTAL_BYTES,"Combined input limit exceeded");
            copy[i]=bytes.clone();
        }
        return new GuestFiles(copy);
    }

    /** Worker only. Close every opened stream before returning. Failure produces no usable set. */
    public static GuestFiles capture(DocumentIO.Source... sources)throws IOException{
        check(sources!=null && sources.length>0 && sources.length<=MAX_FILES,"Invalid input count");
        byte[][] copy=new byte[sources.length][];
        int total=0;
        for(int i=0;i<copy.length;i++){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            check(sources[i]!=null,"Missing source");
            try(InputStream in=sources[i].open()){
                if(in==null)throw new IOException("Input unavailable");
                ByteArrayOutputStream result=new ByteArrayOutputStream();
                byte[] chunk=new byte[1024];
                while(true){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    int n=in.read(chunk);
                    if(n<0)break;
                    check(n>0 && n<=chunk.length && result.size()+n<=DocumentRequest.MAX_BYTES,"Input too large or stalled");
                    total+=n;
                    check(total<=MAX_TOTAL_BYTES,"Combined input limit exceeded");
                    result.write(chunk,0,n);
                }
                copy[i]=result.toByteArray();
            }
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        return new GuestFiles(copy);
    }

    public int size(){return data.length;}
    /** Zero-based index. Aliases are local to this complete grant, not secret capabilities. */
    public String name(int index){
        check(index>=0 && index<size(),"Invalid input index");
        return "input-"+(index+1);
    }
    public String[] appendTo(String... argv){
        check(argv!=null && argv.length>=1 && argv.length<=64-size(),"Invalid argument count");
        String[] result=Arrays.copyOf(argv,argv.length+size());
        for(int i=0;i<size();i++)result[argv.length+i]=name(i);
        return result;
    }

    /** Per-VM descriptor table. No descriptor reuse within a run, even after close. */
    final class Table extends VirtualFiles {
        private final byte[][] open=new byte[MAX_OPENS][];
        private final int[] offset=new int[MAX_OPENS];
        private int issued,active,consumed;
        private int openError;
        int openError(){return openError;}

        int open(String alias,long flags){
            if(flags!=0){openError=13;return -1;}
            if(active>=MAX_FILES || issued>=MAX_OPENS){openError=24;return -1;}
            byte[] bytes=lookup(alias);
            if(bytes==null){openError=2;return -1;}
            openError=0;
            open[issued]=bytes;active++;return 3+issued++;
        }
        // Replacing stdin consumes one open and the full input size, even if the guest stops early.
        byte[] stream(String alias){
            int fd=open(alias,0);
            if(fd<0)return null;
            try{
                byte[] bytes=open[fd-3];
                check(bytes.length<=MAX_READ_BYTES-consumed,"Snapshot read limit exceeded");
                consumed+=bytes.length;
                return bytes.clone();
            }finally{close(fd);}
        }
        private byte[] lookup(String alias){
            for(int i=0;i<size();i++)if(name(i).equals(alias))return data[i];
            String key=resourcePath(alias);
            return key==null?null:resources.get(key);
        }
        String canonical(String alias){
            for(int i=0;i<size();i++)if(name(i).equals(alias))return "/"+alias;
            String path=resourcePath(alias);
            if(path==null)return null;
            if(resources.containsKey(path))return path;
            for(String name:resources.keySet())if(name.startsWith(path+"/"))return path;
            return null;
        }
        int sizeOf(String alias){
            byte[] bytes=lookup(alias);
            return bytes==null?-1:bytes.length;
        }
        int sizeOf(long fd){return valid(fd)?open[(int)fd-3].length:-1;}
        boolean valid(long fd){return fd>=3 && fd<issued+3 && open[(int)fd-3]!=null;}
        long position(long fd){return valid(fd)?offset[(int)fd-3]:-1;}
        long seek(long fd,long displacement,int origin){
            if(!valid(fd))return -1;
            int slot=(int)fd-3,base=origin==0?0:origin==1?offset[slot]:origin==2?open[slot].length:-1;
            if(base<0 || displacement<-(long)base || displacement>(long)Integer.MAX_VALUE-base)return -1;
            return offset[slot]=(int)(base+displacement);
        }
        int close(long fd){
            if(!valid(fd))return -1;
            open[(int)fd-3]=null;active--;return 0;
        }
        int read(long fd,Memory mem,long dest,int count){
            if(!valid(fd))return -1;
            byte[] bytes=take((int)fd,count,false);
            if(bytes.length>0)mem.put(dest,bytes);
            return bytes.length;
        }
        byte[] take(int fd,int count,boolean line){
            check(count>=0 && valid(fd),"Invalid input descriptor");
            int slot=fd-3, pos=offset[slot];
            if(pos>=open[slot].length)return new byte[0];
            int n=Math.min(count,open[slot].length-pos);
            if(line)for(int i=0;i<n;i++)if(open[slot][pos+i]==10){n=i+1;break;}
            check(n<=MAX_READ_BYTES-consumed,"Snapshot read limit exceeded");
            offset[slot]+=n;consumed+=n;
            return Arrays.copyOfRange(open[slot],pos,pos+n);
        }
    }
}
