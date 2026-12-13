package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static com.winlator.cmod.aexe.Archive.require;

/**
 * A resource-only companion to one simple guest APK. No split supplies a class loader.
 * The host persists exact bytes only after Android verifies the complete cluster.
 */
public final class PrivateParts {
    public static final int MAX_COUNT=8;
    private static final long BYTES=32L<<20, EXPANDED=64L<<20;
    private static final String CONFIG="config\\.(?:[a-z]{2,3}(?:_r[A-Z]{2})?|[lmh]dpi|x{1,3}hdpi|tvdpi)";
    private static final String SIGNING="META-INF/(?:MANIFEST\\.MF|[A-Za-z0-9_-]{1,64}\\.(?:RSA|DSA|EC|SF))";
    private static final String RESOURCE="res/[a-z0-9_-]+/[A-Za-z0-9_.-]+\\.(?:xml|png|webp|jpeg|jpg|gif|ttf|otf)";
    private final AexeSet info;
    private final String[] names;
    private final FileChannel spool;
    public final String packageName;
    public final long versionCode;

    public interface Install { Runnable save(PrivateParts set)throws IOException; }
    public interface Check { void verify(File folder,String digest,String pkg,long version,String[] splits)throws IOException; }
    PrivateParts(AexeSet info,String[] names,FileChannel spool)throws IOException {
        require(eligible(info) && names!=null && names.length==info.count && "".equals(names[0]));
        Set<String> unique=new HashSet<>();
        for(int i=1;i<names.length;i++)require(config(names[i]) && unique.add(names[i]));
        this.info=info;this.names=names.clone();this.spool=spool;
        packageName=info.packageName;versionCode=info.versionCode;
    }
    public static boolean config(String name){return name!=null && name.matches(CONFIG);}
    private static boolean eligible(AexeSet set){
        return set.count>=2 && set.count<=MAX_COUNT && set.omitted==0 && set.expansionBytes()==0 &&
            set.installBytes<=BYTES && set.versionCode>0;
    }

    /** Extra private capability metadata is outside AexeSet.encode(), preserving the installer wire digest. */
    static String[] preview(AexeSet set,FileChannel spool){
        if(!eligible(set))return null;
        try{
            Scan scan=new Scan(set.packageName,set.versionCode,set.count,false);
            for(int i=0;i<set.count;i++)scan.part(set.privateArchive(i,spool),i);
            scan.complete();
            return scan.names;
        }catch(IOException | RuntimeException unsupported){return null;}
    }
    public static int dexVersion(byte[] header)throws IOException{
        require(header!=null && header.length>=8 && header[0]=='d' && header[1]=='e' && header[2]=='x' &&
            header[3]=='\n' && header[4]=='0' && header[5]=='3' && header[7]==0);
        int version=30+header[6]-'0';
        require(version==35 || version==37 || version==38 || version==39);
        return version;
    }
    private static final class DexBuffer extends OutputStream {
        final byte[] bytes;int at;
        DexBuffer(int size){bytes=new byte[size];}
        @Override public void write(int b){if(at<bytes.length)bytes[at++]=(byte)b;}
        @Override public void write(byte[] data,int off,int length){
            int n=Math.min(length,bytes.length-at);
            if(n>0){System.arraycopy(data,off,bytes,at,n);at+=n;}
        }
    }
    // Inspect only in the existing isolated unpacker or isolated guest, never load a split's code.
    private static final class Scan {
        final String pkg;
        final long version;
        final String[] names;
        final boolean[] tables;
        final boolean keepDex;
        byte[] dexBytes;
        boolean baseAssets;
        int entries,highestMinimum;
        long expanded;
        Scan(String pkg,long version,int count,boolean keepDex){
            this.keepDex=keepDex;
            this.pkg=pkg;this.version=version;names=new String[count];tables=new boolean[count];
        }
        void part(Archive apk,int index)throws IOException{
            ApkInfo manifest=ApkInfo.inspect(apk);
            highestMinimum=Math.max(highestMinimum,manifest.sdk);
            boolean base=index==0;
            require(pkg.equals(manifest.pkg) && version==manifest.version && version>0 &&
                manifest.appNodes==1 && !manifest.notPrivate && !manifest.feature &&
                manifest.dependencies.isEmpty() && (manifest.configFor.isEmpty() || "base".equals(manifest.configFor)));
            if(base){
                require(manifest.split.isEmpty() && !manifest.noCode && manifest.target>=30 && manifest.configFor.isEmpty());
            }else require(config(manifest.split) && manifest.noCode);
            names[index]=manifest.split;
            int dex=0;
            for(Archive.Item item:apk.items){
                String name=item.name;
                String lower=name.toLowerCase(Locale.ROOT);
                expanded+=item.bytes;
                require(++entries<=4096 && expanded<=EXPANDED);
                if("classes.dex".equals(name)){
                    require(base && item.bytes>=112 && item.bytes<=(16L<<20));
                    DexBuffer body=new DexBuffer(keepDex?(int)item.bytes:8);
                    apk.extract(item,body,16L<<20);
                    require(body.at==body.bytes.length);
                    dexVersion(body.bytes);
                    if(keepDex)dexBytes=body.bytes;
                    dex++;continue;
                }
                if(base && name.startsWith("assets/") && !name.endsWith("/"))baseAssets=true;
                require(!lower.endsWith(".dex") && !lower.endsWith(".so") && !lower.startsWith("lib/") &&
                    !lower.endsWith(".apk") && !lower.endsWith(".jar") && !lower.endsWith(".class"));
                if(!base)require("AndroidManifest.xml".equals(name) || "resources.arsc".equals(name) ||
                    name.matches(SIGNING) || name.matches(RESOURCE));
            }
            require(dex==(base?1:0));
            Archive.Item table=apk.find("resources.arsc");
            require(table!=null && table.method==0);
            tables[index]=resourceTable(apk,table,pkg);
        }
        void complete()throws IOException{
            require(new HashSet<>(Arrays.asList(names)).size()==names.length);
            for(int i=1;i<tables.length;i++)require(tables[0] || !tables[i]);
        }
    }

    /** AAPT sometimes emits an empty table. A real one must belong to this application's package. */
    static boolean resourceTable(Archive apk,Archive.Item table,String pkg)throws IOException{
        ByteArrayOutputStream raw=new ByteArrayOutputStream();
        apk.extract(table,raw,2L<<20);
        ByteBuffer b=ByteBuffer.wrap(raw.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        require(b.limit()>=12 && b.getShort(0)==2 && b.getShort(2)==12 && b.getInt(4)==b.limit());
        int count=b.getInt(8),packages=0,pools=0;
        require(count==0 || count==1);
        for(int p=12;p<b.limit();){
            require(p<=b.limit()-8);
            int kind=b.getShort(p)&0xffff,header=b.getShort(p+2)&0xffff,size=b.getInt(p+4);
            require(header>=8 && size>=header && size<=b.limit()-p && (size&3)==0);
            if(kind==1)require(++pools==1 && header>=28 && packages==0);
            else{
                require(kind==0x200 && header>=268 && ++packages==1 && b.getInt(p+8)==0x7f);
                int start=p+12,end=start;
                while(end<start+256 && b.getShort(end)!=0)end+=2;
                require(end<start+256 && pkg.equals(new String(b.array(),start,end-start,StandardCharsets.UTF_16LE)));
            }
            p+=size;
        }
        require(count==packages && pools==1);
        return count==1;
    }

    private static String leaf(int i){return i==0?"base.apk":"split-"+i+".apk";}
    private static void directory(Path dir)throws IOException{
        require(dir.isAbsolute() && dir.equals(dir.normalize()) &&
            Files.isDirectory(dir,NOFOLLOW_LINKS) && dir.equals(dir.toRealPath()));
    }
    public static File[] files(File folder)throws IOException{
        Path dir=folder.toPath();
        directory(dir);
        int count=0;
        try(DirectoryStream<Path> listing=Files.newDirectoryStream(dir)){
            for(Path ignored:listing)require(++count<=MAX_COUNT);
        }
        require(count>=2);
        File[] parts=new File[count];
        long total=0;
        for(int i=0;i<count;i++){
            Path file=dir.resolve(leaf(i));
            require(Files.isRegularFile(file,NOFOLLOW_LINKS) && file.equals(file.toRealPath()));
            long len=Files.size(file);
            require(len>=100 && len<=BYTES && (total+=len)<=BYTES);
            parts[i]=file.toFile();
        }
        return parts;
    }
    private static String hex(byte[] bytes){
        StringBuilder s=new StringBuilder(64);
        for(byte b:bytes)s.append(Integer.toHexString((b&255)+256).substring(1));
        return s.toString();
    }
    private static MessageDigest key(int count){
        MessageDigest d=AexeSet.sha();
        d.update("WinDeck.private.resource.v1".getBytes(StandardCharsets.US_ASCII));
        d.update((byte)count);return d;
    }
    private static byte[] hash(FileChannel file,long length)throws IOException{
        MessageDigest d=AexeSet.sha();
        ByteBuffer buffer=ByteBuffer.allocate(65536);
        for(long offset=0;offset<length;){
            int size=(int)Math.min(buffer.capacity(),length-offset);
            buffer.clear();buffer.limit(size);
            Archive.read(file,offset,buffer);
            d.update(buffer.array(),0,size);offset+=size;
        }
        require(file.size()==length);
        return d.digest();
    }
    public static String digest(File folder)throws IOException{
        File[] parts=files(folder);
        MessageDigest d=key(parts.length);
        for(File p:parts)try(FileChannel ch=FileChannel.open(p.toPath(),StandardOpenOption.READ,NOFOLLOW_LINKS)){
            long size=ch.size();require(size>=100 && size<=BYTES);
            d.update(hash(ch,size));
        }
        return hex(d.digest());
    }

    /**
     * Some Android archive queries return full signing information and split
     * names without populating ApplicationInfo's installation paths. Bind the
     * ordered identities to the exact read-only bytes in our closed directory.
     * This never substitutes for PackageManager's cluster and base signatures.
     */
    public static void verifyBindings(File folder,String expected,String pkg,long version,String[] names)throws IOException{
        File[] parts=files(folder);
        require(pkg!=null && version>0 && names!=null && names.length==parts.length-1);
        MessageDigest digest=key(parts.length);
        Scan scan=new Scan(pkg,version,parts.length,false);
        long total=0;
        for(int i=0;i<parts.length;i++){
            try(FileChannel channel=FileChannel.open(parts[i].toPath(),StandardOpenOption.READ,NOFOLLOW_LINKS)){
                long bytes=channel.size();
                require(bytes>=100 && bytes<=BYTES && (total+=bytes)<=BYTES);
                digest.update(hash(channel,bytes));
                scan.part(new Archive(channel,0,bytes),i);
                require((i==0?"":names[i-1]).equals(scan.names[i]));
                if(i>1)require(names[i-2].compareTo(names[i-1])<0);
            }
        }
        scan.complete();
        require(hex(digest.digest()).equals(expected));
    }

    /** Called only by the private verifier process, using the host's pinned descriptor order. */
    static void verifySignedBindings(FileChannel[] parts,String expected,String pkg,long version,String[] names,
                                     byte[] signer,int sdk)throws IOException{
        require(parts!=null && parts.length>=2 && parts.length<=MAX_COUNT && expected!=null &&
            expected.matches("[a-f0-9]{64}") && pkg!=null && pkg.length()<=255 && version>0 &&
            names!=null && names.length==parts.length-1 && signer!=null && signer.length==32);
        MessageDigest digest=key(parts.length);
        Scan scan=new Scan(pkg,version,parts.length,false);
        long total=0;
        for(int i=0;i<parts.length;i++){
            FileChannel channel=parts[i];
            require(channel!=null && channel.isOpen());
            long bytes=channel.size();
            require(bytes>=100 && bytes<=BYTES && (total+=bytes)<=BYTES);
            if(i>0)require(config(names[i-1]) && (i==1 || names[i-2].compareTo(names[i-1])<0));
            byte[] before=hash(channel,bytes);
            scan.part(new Archive(channel,0,bytes),i);
            require(scan.highestMinimum<=sdk && (i==0?"":names[i-1]).equals(scan.names[i]));
            int scheme=com.winlator.cmod.apkverify.ApkCertificate.verify(channel,bytes,sdk,signer);
            require((scheme==2 || scheme==3 || scheme==31) && MessageDigest.isEqual(before,hash(channel,bytes)));
            digest.update(before);
        }
        scan.complete();
        require(hex(digest.digest()).equals(expected));
    }

    /** Only the verified central-directory entry for base/classes.dex can supply the guest code. */
    public static final class VerifiedInputs {
        public final boolean[] tables;
        public final boolean baseAssets;
        public final ByteBuffer dex;
        private VerifiedInputs(Scan scan)throws IOException{
            require(scan.dexBytes!=null);
            tables=scan.tables;
            baseAssets=scan.baseAssets;
            dex=ByteBuffer.wrap(scan.dexBytes);
        }
    }

    /** Validate bytes on the actual read-only descriptors immediately before guest class loading. */
    public static VerifiedInputs verifyInputs(FileChannel[] parts,String expected,String pkg,long version)throws IOException{
        require(parts.length>=2 && parts.length<=MAX_COUNT && expected!=null && expected.matches("[0-9a-f]{64}"));
        Scan scan=new Scan(pkg,version,parts.length,true);
        MessageDigest digest=key(parts.length);
        long total=0;
        for(int i=0;i<parts.length;i++){
            FileChannel file=parts[i];
            long length=file.size();
            require(length>=100 && length<=BYTES && (total+=length)<=BYTES);
            digest.update(hash(file,length));
            scan.part(new Archive(file,0,length),i);
            if(i>1)require(scan.names[i-1].compareTo(scan.names[i])<0);
        }
        scan.complete();
        require(expected.equals(hex(digest.digest())));
        return new VerifiedInputs(scan);
    }

    /** The only filenames are generated here. No archive entry ever supplies a filesystem path. */
    public String persist(File privateRoot,Check check)throws IOException{
        require(check!=null && spool.isOpen());
        Path root=privateRoot.toPath();
        if(Files.notExists(root,NOFOLLOW_LINKS))Files.createDirectory(root);
        directory(root);
        if(root.toFile().getUsableSpace()<info.installBytes+(32L<<20))throw new IOException("Free more space for this private app.");
        Integer[] order=new Integer[names.length];
        for(int i=0;i<order.length;i++)order[i]=i;
        Arrays.sort(order,Comparator.comparing(i->names[i]));
        String[] splits=new String[names.length-1];
        Path tmp=Files.createTempDirectory(root,"parts-");
        boolean published=false;
        try{
            directory(tmp);
            MessageDigest all=key(order.length);
            for(int i=0;i<order.length;i++){
                if(i!=0)splits[i-1]=names[order[i]];
                Path target=tmp.resolve(leaf(i));
                MessageDigest part=AexeSet.sha();
                try(FileChannel out=FileChannel.open(target,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,NOFOLLOW_LINKS)){
                    DigestOutputStream output=new DigestOutputStream(Channels.newOutputStream(out),part);
                    info.copy(order[i],spool,output);output.flush();out.force(true);
                }
                require(target.toFile().setReadOnly());
                all.update(part.digest());
            }
            String id=hex(all.digest());
            require(id.equals(digest(tmp.toFile())));
            check.verify(tmp.toFile(),id,packageName,versionCode,splits.clone());
            require(id.equals(digest(tmp.toFile())));
            synchronized(PrivateParts.class){
                directory(root);
                Path target=root.resolve(id+".parts");
                if(Files.notExists(target,NOFOLLOW_LINKS)){
                    Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE);
                    published=true;
                }else{
                    require(id.equals(digest(target.toFile())));
                    check.verify(target.toFile(),id,packageName,versionCode,splits.clone());
                }
            }
            return id;
        }finally{
            if(!published)discard(tmp,order.length);
        }
    }
    private static void discard(Path tmp,int count){
        try{
            directory(tmp);
            for(int i=0;i<count;i++){
                Path child=tmp.resolve(leaf(i));
                if(!Files.isRegularFile(child,NOFOLLOW_LINKS))continue;
                try{Files.delete(child);}
                catch(AccessDeniedException windows){
                    if(File.separatorChar=='\\' && child.toFile().setWritable(true))Files.delete(child);
                }
            }
            Files.deleteIfExists(tmp);
        }catch(IOException | RuntimeException ignored){ /* A leftover random staging directory cannot be launched. */ }
    }
}
