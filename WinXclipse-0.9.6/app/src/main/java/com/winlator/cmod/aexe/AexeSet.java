package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.security.*;
import java.util.*;
import static com.winlator.cmod.aexe.Archive.require;

/** Device selection over intact APKs. The spool never contains a merged or re-signed package. */
public final class AexeSet {
    public static final long LIMIT=2L<<30;
    private static final int MAX_PARTS=128;
    public final String packageName;
    public final long versionCode, installBytes;
    public final int count, omitted;
    private final List<Part> chosen;
    final ObbData game;
    public long expansionBytes(){return game.bytes;}

    public static boolean accepts(String filename) {
        if(filename==null) return false;
        int dot=filename.lastIndexOf('.');
        if(dot<0) return false;
        switch(filename.substring(dot+1).toLowerCase(Locale.ROOT)) {
            case "apk": case "xapk": case "apkx": case "apkm": case "apks": return true;
            default: return false;
        }
    }

    private static final class Part {
        final long offset, size;
        final byte[] hash;
        String split;
        Set<String> dependencies;
        Part(long off,long length,byte[] digest) { offset=off; size=length; hash=digest; }
    }

    private AexeSet(String pkg,long version,List<Part> parts,int skipped,ObbData data) throws IOException {
        require(pkg!=null && pkg.length()<=255 && pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+") &&
            version>=0 && !parts.isEmpty() && skipped>=0 && parts.size()+skipped<=MAX_PARTS);
        long total=0;
        for(Part p:parts){
            require(p.offset>=0 && p.size>=22 && p.size<=LIMIT && p.offset<=LIMIT-p.size);
            total+=p.size;
            require(total<=LIMIT);
            for(Part q:parts) if(p!=q) require(p.offset+p.size<=q.offset || q.offset+q.size<=p.offset);
        }
        packageName=pkg; versionCode=version; chosen=parts; game=data;
        installBytes=total; count=parts.size(); omitted=skipped;
    }

    static MessageDigest sha() {
        try {return MessageDigest.getInstance("SHA-256");}
        catch (NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static void snapshot(InputStream input,OutputStream out,long bytes,String expectedSha256) throws IOException {
        require(bytes>=22 && bytes<=ObbData.OUTER);
        MessageDigest hash=expectedSha256==null ? null : sha();
        byte[] buffer=new byte[65536];
        long left=bytes;
        while(left>0) {
            int n=input.read(buffer,0,(int)Math.min(buffer.length,left));
            if(n<=0) throw new IOException("The download ended early.");
            if(hash!=null) hash.update(buffer,0,n);
            out.write(buffer,0,n); left-=n;
        }
        if(input.read()!=-1) throw new IOException("The download changed.");
        if(hash!=null){
            StringBuilder hex=new StringBuilder(64);
            for(byte b:hash.digest()) hex.append(Integer.toHexString(256+(b&255)).substring(1));
            if(!hex.toString().equals(expectedSha256)) throw new IOException("The transferred file changed.");
        }
    }

    private static void pump(FileChannel in, long offset,long bytes,OutputStream out) throws IOException {
        byte[] buffer=new byte[65536];
        while(bytes>0) {
            int n=(int)Math.min(bytes,buffer.length);
            Archive.read(in,offset,ByteBuffer.wrap(buffer,0,n));
            out.write(buffer,0,n);
            offset+=n; bytes-=n;
        }
    }

    private static final List<String> ABIS=Arrays.asList("armeabi_v7a","arm64_v8a","armeabi","x86","x86_64","mips","mips64","riscv64");
    private static final List<String> DPIS=Arrays.asList("ldpi","mdpi","tvdpi","hdpi","xhdpi","xxhdpi","xxxhdpi");
    private static final int[] DENSITY={120,160,213,240,320,480,640};
    private static List<Part> select(List<Part> items, String[] supported, int dpi) throws IOException {
        Set<String> available=new HashSet<>();
        Map<String,Part> winners=new HashMap<>();
        Map<String,Integer> scores=new HashMap<>();
        Set<String> needed=new HashSet<>();
        List<Part> chosen=new ArrayList<>();
        for(Part part:items){
            if(!available.add(part.split)) throw new IOException("Multiple package variants. Choose a device-specific APK set.");
            if(part.split.isEmpty()) {chosen.add(0,part);continue;}
            int at=part.split.lastIndexOf("config.");
            if(at<0 || (at>0 && part.split.charAt(at-1)!='.')) { chosen.add(part); continue; }
            String prefix=part.split.substring(0,at);
            String cfg=part.split.substring(at+7).toLowerCase(Locale.ROOT);
            String key;
            int score=0;
            if(ABIS.contains(cfg)){
                key=prefix+"abi"; needed.add(key);
                while(score<supported.length && !cfg.equals(supported[score].replace('-','_'))) score++;
                if(score==supported.length) continue;
            } else if(DPIS.contains(cfg)) {
                key=prefix+"dpi";
                int d=DENSITY[DPIS.indexOf(cfg)];
                score=Math.abs(d-dpi)*2+(d<dpi ? 1 : 0);
            } else { chosen.add(part); continue; }
            if(!scores.containsKey(key) || score<scores.get(key)) {
                scores.put(key,score);
                winners.put(key,part);
            }
        }
        if(chosen.isEmpty() || !chosen.get(0).split.isEmpty()) throw new IOException("The base APK is missing.");
        if(!winners.keySet().containsAll(needed)) throw new IOException("No matching CPU package is available.");
        for(Part part:items) if(winners.containsValue(part)) chosen.add(part);
        Set<String> selected=new HashSet<>();
        for(Part part:chosen) selected.add(part.split);
        for(Part part:chosen) if(!selected.containsAll(part.dependencies))
            throw new IOException("A required feature APK is missing.");
        return chosen;
    }

    static AexeSet unpack(FileChannel input,FileChannel output,FileChannel staged,String[] supported,
                          int dpi,int sdk,long budget) throws IOException {
        long size=input.size();
        require(output.size()==0 && staged.size()==0 && supported!=null && dpi>0 && dpi<=4096 && sdk>0);
        Archive outer=new Archive(input,0,size);
        boolean standalone=outer.find("AndroidManifest.xml")!=null;
        List<Archive.Item> members=new ArrayList<>(), expansions=new ArrayList<>();
        if(standalone) members.add(null);
        else {
            if(outer.find("BundleConfig.pb")!=null)
                throw new IOException("This is an App Bundle. Choose a signed APK or device-specific APK set.");
            Set<String> names=new HashSet<>();
            for(Archive.Item item:outer.items) {
                String n=item.name.toLowerCase(Locale.ROOT);
                if(n.startsWith("android/data/")) throw new IOException("This package requires private Android data.");
                if(n.endsWith(".obb")){
                    require(expansions.size()<2 && names.add(n));
                    expansions.add(item);continue;
                }
                if(n.startsWith("android/obb/") && !n.endsWith("/"))
                    throw new IOException("Unexpected file in the game data directory.");
                if(n.endsWith(".apk")) {
                    require(names.add(n) && members.size()<MAX_PARTS);
                    members.add(item);
                }
            }
            if(members.isEmpty()) throw new IOException("No Android APK was found in this download.");
        }
        long limit=Math.min(LIMIT,budget);
        long total=0;
        for(Archive.Item item:members) {
            total+=item==null?size:item.bytes;
            if(total>limit) throw new IOException("Package too large or insufficient temporary storage.");
        }
        List<Part> parts=new ArrayList<>();
        String pkg=null;
        long version=0;
        boolean required=false;
        long offset=0;
        for(Archive.Item item:members) {
            long amount=item==null ? size : item.bytes;
            require(amount>=22);
            MessageDigest digest=sha();
            DigestOutputStream out=new DigestOutputStream(Channels.newOutputStream(output),digest);
            if(item==null) pump(input,0,size,out);
            else outer.extract(item,out,limit-offset);
            out.flush();
            require(staged.size()==offset+amount);
            ApkInfo info=ApkInfo.inspect(new Archive(staged,offset,amount));
            if(info.sdk>sdk) throw new IOException("This package needs a newer version of Android.");
            if(pkg==null){pkg=info.pkg;version=info.version;}
            else if(!pkg.equals(info.pkg) || version!=info.version)
                throw new IOException("The APKs belong to different apps or versions.");
            required|=info.needsSplit;
            Part part=new Part(offset,amount,digest.digest());
            part.split=info.split;
            part.dependencies=info.dependencies;
            parts.add(part);
            offset+=amount;
        }
        List<Part> selected=select(parts,supported,dpi);
        if(required && selected.size()==1) throw new IOException("This app needs its matching split APKs.");
        ObbData files=ObbData.extract(outer,expansions,pkg,version,offset,output,staged,budget);
        return new AexeSet(pkg,version,selected,parts.size()-selected.size(),files);
    }

    Archive privateArchive(int index,FileChannel spool)throws IOException{
        Part part=chosen.get(index);
        return new Archive(spool,part.offset,part.size);
    }
    long length(int index) {return chosen.get(index).size;}
    String filename(int index) {return index==0?"base.apk":"split-"+index+".apk";}
    void copy(int index,FileChannel file,OutputStream destination) throws IOException {
        Part part=chosen.get(index);
        MessageDigest digest=sha();
        pump(file,part.offset,part.size,new DigestOutputStream(destination,digest));
        if(!MessageDigest.isEqual(part.hash,digest.digest())) throw new IOException("The staged APK changed.");
    }

    byte[] encode() throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(bytes);
        data.writeUTF(packageName); data.writeLong(versionCode);
        data.writeInt(count); data.writeInt(omitted);
        for(Part p:chosen) {data.writeLong(p.offset); data.writeLong(p.size); data.write(p.hash);}
        game.encode(data);
        return bytes.toByteArray();
    }
    static AexeSet decode(byte[] bytes,long spoolBytes) throws IOException {
        require(bytes!=null && bytes.length<=8192 && spoolBytes<=ObbData.MAX_SPOOL);
        DataInputStream data=new DataInputStream(new ByteArrayInputStream(bytes));
        String pkg=data.readUTF(); long version=data.readLong();
        int count=data.readInt(), omitted=data.readInt();
        require(count>0 && count<=MAX_PARTS && omitted>=0 && omitted<=MAX_PARTS);
        List<Part> entries=new ArrayList<>();
        for(int i=0;i<count;i++){
            long offset=data.readLong(), size=data.readLong();
            byte[] hash=new byte[32]; data.readFully(hash);
            require(offset>=0 && size>0 && offset<=spoolBytes-size);
            entries.add(new Part(offset,size,hash));
        }
        long end=0;
        for(Part entry:entries){
            require(entry.offset<=LIMIT-entry.size);
            end=Math.max(end,entry.offset+entry.size);
        }
        ObbData files=ObbData.decode(data,pkg,version,end,spoolBytes);
        require(data.read()==-1);
        return new AexeSet(pkg,version,entries,omitted,files);
    }
}
