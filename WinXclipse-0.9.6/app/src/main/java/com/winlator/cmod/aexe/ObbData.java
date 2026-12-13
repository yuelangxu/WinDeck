package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import static com.winlator.cmod.aexe.Archive.require;

/** Expansion files are opaque. Never unpack a second ZIP or follow manifest.json paths. */
final class ObbData {
    private static final Pattern NAMED=Pattern.compile("(main|patch)\\.([1-9][0-9]{0,9})\\.([A-Za-z0-9_.]+)\\.obb");
    static final long EACH=2L<<30;
    static final long OUTER=0xfffffffeL;
    static final long MAX_SPOOL=AexeSet.LIMIT+2*EACH;
    static final ObbData NONE=new ObbData(Collections.emptyList());
    final List<Blob> files;
    final long bytes;

    static final class Blob {
        final String leaf;
        final long offset,length;
        final byte[] hash;
        Blob(String leaf,long off,long len,byte[] sha) {
            this.leaf=leaf;offset=off;length=len;hash=sha.clone();
        }
    }

    private ObbData(List<Blob> blobs) {
        files=Collections.unmodifiableList(new ArrayList<>(blobs));
        long size=0;for(Blob blob:files)size+=blob.length;bytes=size;
    }

    private static String checked(String name,String pkg,long version) throws IOException {
        String root="Android/obb/"+pkg+"/";
        String leaf=name.startsWith(root) ? name.substring(root.length()) : name;
        Matcher parsed=NAMED.matcher(leaf);
        if(!parsed.matches() || !pkg.equals(parsed.group(3)) || leaf.getBytes(StandardCharsets.UTF_8).length>255)
            throw new IOException("Game data does not match the APK or its expected folder.");
        // A reused expansion keeps its original version. Only a future expansion is inconsistent.
        long first=Long.parseLong(parsed.group(2));
        if(first>Integer.MAX_VALUE || first>version)
            throw new IOException("The game data belongs to a newer release.");
        return leaf;
    }
    private static void order(String leaf,int index) throws IOException {
        if(!leaf.startsWith(index==0 ? "main." : "patch."))
            throw new IOException("Choose one main expansion and at most one matching patch.");
    }

    static ObbData extract(Archive outer,List<Archive.Item> items,String pkg,long version,long offset,
                           FileChannel out,FileChannel staged,long budget)throws IOException {
        if(items.isEmpty())return NONE;
        require(items.size()<=2);
        TreeMap<String,Archive.Item> sorted=new TreeMap<>();
        long total=offset;
        for(Archive.Item item:items){
            String filename=checked(item.name,pkg,version);
            require(item.bytes>0 && item.bytes<=EACH && sorted.put(filename,item)==null);
            total+=item.bytes;
            if(total>budget || total>MAX_SPOOL) throw new IOException("Free more space for the game files.");
        }
        int index=0;
        for(String name:sorted.keySet()) order(name,index++);
        List<Blob> files=new ArrayList<>();
        for(Map.Entry<String,Archive.Item> pair:sorted.entrySet()){
            MessageDigest sha=AexeSet.sha();
            DigestOutputStream sink=new DigestOutputStream(Channels.newOutputStream(out),sha);
            Archive.Item item=pair.getValue();
            outer.extract(item,sink,EACH);
            sink.flush();
            require(staged.size()==offset+item.bytes);
            files.add(new Blob(pair.getKey(),offset,item.bytes,sha.digest()));
            offset+=item.bytes;
        }
        return new ObbData(files);
    }

    void encode(DataOutputStream out)throws IOException {
        if(files.isEmpty())return;  // Preserve the existing non-OBB IPC format.
        out.writeInt(0x4f424201);
        out.writeByte(files.size());
        for(Blob b:files){
            out.writeUTF(b.leaf);out.writeLong(b.offset);out.writeLong(b.length);out.write(b.hash);
        }
    }

    static ObbData decode(DataInputStream in,String pkg,long version,long apkEnd,long spool)throws IOException {
        if(in.available()==0){require(spool<=AexeSet.LIMIT);return NONE;}
        require(in.readInt()==0x4f424201);
        int n=in.readUnsignedByte();require(n==1 || n==2);
        List<Blob> items=new ArrayList<>();
        long previous=apkEnd;
        for(int i=0;i<n;i++){
            String name=in.readUTF();
            require(name.equals(checked(name,pkg,version)));order(name,i);
            long offset=in.readLong(), length=in.readLong();
            require(offset>=previous && (i!=0 || offset<=AexeSet.LIMIT) && (i==0 || offset==previous) &&
                length>0 && length<=EACH && offset<=spool-length);
            byte[] hash=new byte[32];in.readFully(hash);
            items.add(new Blob(name,offset,length,hash));
            previous=offset+length;
        }
        require(previous==spool);
        return new ObbData(items);
    }
}
