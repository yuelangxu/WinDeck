// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static local.windeck.ios.MachImage.require;

/** Host-owned preference storage. The guest supplies neither a path nor an application identifier.
 * Use an app-private directory (no backup), one process, and a serial worker. No Java deserialization. */
public final class DeckDefaults {
    public static final int MAX_BYTES=8192;
    private static final int MAGIC=0x57444431;
    private static final Object IO=new Object();
    private final Path root;
    private final Clock clock;
    private byte[] memory;
    /** A private, in-memory domain. Reuse this object to reopen within the process. */
    public static DeckDefaults memory(){return new DeckDefaults(null,null);}
    /** Existing, canonical, host-owned directory. This method does not touch the filesystem. */
    public static DeckDefaults privateDirectory(Path root){
        if(root==null||!root.isAbsolute()||!root.equals(root.normalize()))throw new IllegalArgumentException("DEFAULTS_ROOT");
        return new DeckDefaults(root,null);
    }
    // A fixed clock is used by tests to exercise the guest's own day rollover.
    DeckDefaults(Path path,Clock clock){
        this.root=path==null?null:path.toAbsolutePath().normalize();
        this.clock=clock;
    }
    boolean volatileOnly(){return root==null;}
    String day(){return (clock==null?LocalDate.now():LocalDate.now(clock)).toString();}
    private static void text(DataOutputStream out,String s,boolean key)throws IOException {
        require(s.matches(key?"[A-Za-z0-9_.-]{1,64}":"[ -~]{0,128}"),"DEFAULTS_TEXT");
        out.writeByte(s.length());out.writeBytes(s);
    }
    private static String text(DataInputStream in,boolean key)throws IOException {
        int n=in.readUnsignedByte();
        require(n<=(key?64:128),"DEFAULTS_TEXT");
        byte[] b=new byte[n];in.readFully(b);
        String s=new String(b,java.nio.charset.StandardCharsets.US_ASCII);
        require(s.matches(key?"[A-Za-z0-9_.-]{1,64}":"[ -~]{0,128}"),"DEFAULTS_TEXT");
        return s;
    }
    private static long number(long n){require(n>=-100000000L&&n<=100000000L,"DEFAULTS_NUMBER");return n;}
    private static byte[] encode(String domain,Map<String,Object> data)throws IOException {
        require(data.size()<=16,"DEFAULTS_COUNT");
        ByteArrayOutputStream raw=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(raw);
        out.writeInt(MAGIC);text(out,domain,true);out.writeByte(data.size());
        for(String k:new TreeSet<>(data.keySet())){
            text(out,k,true);
            Object v=data.get(k);
            if(v instanceof Long){out.writeByte(1);out.writeLong(number((Long)v));}
            else if(v instanceof String){out.writeByte(2);text(out,(String)v,false);}
            else{
                require(v instanceof Map,"DEFAULTS_TYPE");
                Map<?,?> map=(Map<?,?>)v;
                require(map.size()<=32,"DEFAULTS_COUNT");
                out.writeByte(3);out.writeByte(map.size());
                TreeMap<String,Long> ordered=new TreeMap<>();
                for(Map.Entry<?,?> e:map.entrySet()){
                    require(e.getKey() instanceof String&&e.getValue() instanceof Long,"DEFAULTS_TYPE");
                    ordered.put((String)e.getKey(),number((Long)e.getValue()));
                }
                for(Map.Entry<String,Long> e:ordered.entrySet()){
                    text(out,e.getKey(),true);out.writeLong(e.getValue());
                }
            }
            require(raw.size()<=MAX_BYTES-64,"DEFAULTS_LIMIT");
        }
        out.writeBytes(DeckBundle.digest(raw.toByteArray()));
        return raw.toByteArray();
    }
    private static Map<String,Object> decode(String domain,byte[] b)throws IOException {
        Map<String,Object> data=new TreeMap<>();
        if(b==null)return data;
        require(b.length<=MAX_BYTES&&b.length>=70,"DEFAULTS_SIZE");
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(b,0,b.length-64));
        require(in.readInt()==MAGIC&&domain.equals(text(in,true)),"DEFAULTS_DOMAIN");
        int n=in.readUnsignedByte();require(n<=16,"DEFAULTS_COUNT");
        for(int i=0;i<n;i++){
            String k=text(in,true);
            Object v;
            switch(in.readUnsignedByte()){
                case 1:v=number(in.readLong());break;
                case 2:v=text(in,false);break;
                case 3:
                    int count=in.readUnsignedByte();require(count<=32,"DEFAULTS_COUNT");
                    Map<String,Long> map=new TreeMap<>();
                    for(int j=0;j<count;j++)require(map.put(text(in,true),number(in.readLong()))==null,"DEFAULTS_DUP");
                    v=Collections.unmodifiableMap(map);
                    break;
                default:throw new IllegalArgumentException("DEFAULTS_TYPE");
            }
            require(data.put(k,v)==null,"DEFAULTS_DUP");
        }
        // Canonical order, bounds, unique keys, exact length and integrity checksum.
        require(in.read()==-1&&Arrays.equals(encode(domain,data),b),"DEFAULTS_CORRUPT");
        return data;
    }
    private Path target(String domain)throws IOException {
        require(root!=null&&root.getParent()!=null&&Files.isDirectory(root,NOFOLLOW_LINKS)
                && root.toRealPath().equals(root),"DEFAULTS_ROOT");
        return root.resolve("wdios-"+domain+".prefs");
    }
    private byte[] read(String domain)throws IOException {
        if(root==null)return memory;
        Path p=target(domain);
        BasicFileAttributes a;
        try{a=Files.readAttributes(p,BasicFileAttributes.class,NOFOLLOW_LINKS);}
        catch(NoSuchFileException missing){return null;}
        require(a.isRegularFile()&&!a.isSymbolicLink()&&a.size()>0&&a.size()<=MAX_BYTES,"DEFAULTS_FILE");
        try(InputStream in=Files.newInputStream(p,NOFOLLOW_LINKS)){
            byte[] b=DeckBundle.bounded(in,MAX_BYTES);
            require(b.length==a.size(),"DEFAULTS_CHANGED");return b;
        }
    }
    private void write(String domain,byte[] b)throws IOException {
        if(root==null){memory=b;return;}
        Path p=target(domain);
        Path tmp=Files.createTempFile(root,".wdios-", ".tmp");
        try{
            try(FileChannel f=FileChannel.open(tmp,StandardOpenOption.WRITE,NOFOLLOW_LINKS)){
                ByteBuffer src=ByteBuffer.wrap(b);
                while(src.hasRemaining())if(f.write(src)<=0)throw new IOException("DEFAULTS_WRITE");
                f.force(true);
            }
            Files.move(tmp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    final class Domain {
        private final String id;
        private byte[] baseline;
        private final Map<String,Object> data;
        private boolean dirty;
        private Domain(String id,byte[] b)throws IOException{
            this.id=id;baseline=b;data=decode(id,b);
        }
        Object get(String key){return data.get(key);}
        void set(String key,Object v){
            if(!Objects.equals(data.get(key),v)){
                require(data.containsKey(key)||data.size()<16,"DEFAULTS_COUNT");
                data.put(key,v);dirty=true;
            }
        }
        // An explicit synchronize or a successful frame boundary flushes a complete domain.
        void commit(){
            if(!dirty)return;
            synchronized(IO){
                try{
                    byte[] b=encode(id,data);
                    if(!Arrays.equals(baseline,read(id)))throw new IllegalStateException("DEFAULTS_CONFLICT");
                    if(!Arrays.equals(baseline,b))write(id,b);
                    baseline=b;dirty=false;
                }catch(IOException e){throw new IllegalStateException("DEFAULTS_WRITE",e);}
            }
        }
    }
    Domain open(String id){
        require(ProgramProfile.CODE.equals(id),"DEFAULTS_DOMAIN");
        synchronized(IO){
            try{return new Domain(id,read(id));}
            catch(IOException e){throw new IllegalStateException("DEFAULTS_READ",e);}
        }
    }
}
