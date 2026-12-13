package com.winlator.cmod.aexe;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import static com.winlator.cmod.aexe.Archive.require;

/** Only reads binary Android manifest fields used for routing. Android verifies the complete APK. */
final class ApkInfo {
    private static final String ANDROID="http://schemas.android.com/apk/res/android";
    String pkg, split="", configFor="";
    long version;
    int sdk=1;
    boolean needsSplit;
    // Private resource guests opt in only to an explicit, typed android:hasCode=false.
    boolean noCode, notPrivate, feature, appCodeSeen, targetSeen;
    int appNodes, target;
    final Set<String> dependencies=new HashSet<>();
    private final ByteBuffer b;
    private int stringTable,stringData,stringCount,stringEnd;
    private boolean utf8;

    static ApkInfo inspect(Archive zip) throws IOException {
        Archive.Item manifest=zip.find("AndroidManifest.xml");
        require(manifest!=null);
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        zip.extract(manifest,data,2L<<20);
        try { return new ApkInfo(ByteBuffer.wrap(data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)); }
        catch (IndexOutOfBoundsException | IllegalArgumentException e) { throw new IOException("Invalid Android manifest.",e); }
    }
    private int word(int p) {return b.getShort(p)&65535;}
    private int octet(int p) {return b.get(p)&255;}
    private String string(int index) throws IOException {
        require(index>=0 && index<stringCount);
        int offset=b.getInt(stringTable+index*4);
        require(offset>=0 && offset<stringEnd-stringData);
        int p=stringData+offset;
        int len;
        if(utf8) {
            p+=(octet(p)&128)==0?1:2;
            len=octet(p++);
            if((len&128)!=0) len=((len&127)<<8)|octet(p++);
            require(len<=1024 && p+len<stringEnd && octet(p+len)==0);
        } else {
            len=word(p); p+=2;
            require(len<=1024);
            len*=2;
            require(p+len+2<=stringEnd && word(p+len)==0);
        }
        return (utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE).newDecoder()
            .decode(ByteBuffer.wrap(b.array(),p,len)).toString();
    }

    private static long number(String value) throws IOException {
        try { long n=Long.parseLong(value); require(n>=0 && n<=0xffffffffL); return n; }
        catch(NumberFormatException e) {throw new IOException("Unsupported Android version constraint.");}
    }

    private ApkInfo(ByteBuffer bytes) throws IOException {
        b=bytes;
        require(b.limit()>=8 && word(0)==3 && word(2)==8 && b.getInt(4)==b.limit());
        int level=0,nodes=0;
        boolean root=false, ended=false;
        for(int p=8;p<b.limit();) {
            int type=word(p), header=word(p+2), size=b.getInt(p+4);
            require(header>=8 && size>=header && size<=b.limit()-p && ++nodes<=32768);
            if(type==1) {
                require(header>=28 && stringCount==0 && !root);
                stringCount=b.getInt(p+8);
                stringTable=p+header;
                int data=b.getInt(p+20);
                require(stringCount>0 && stringCount<=65535 && data>=header+4*stringCount && data<=size);
                stringData=p+data; stringEnd=p+size;
                utf8=(b.getInt(p+16)&256)!=0;
            } else if(type==0x102) {
                require(!ended && header>=16 && size>=header+20);
                int x=p+header;
                String tag=string(b.getInt(x+4));
                if(level==1 && !"uses-sdk".equals(tag) && !"application".equals(tag))notPrivate=true;
                if(level>=2 && !split.isEmpty())notPrivate=true;
                if(level==1 && "application".equals(tag))appNodes++;
                boolean wanted=level==0 || (level==1 && ("uses-sdk".equals(tag) || "uses-split".equals(tag) || "application".equals(tag)));
                if (wanted) {
                    require(level!=0 || (!root && "manifest".equals(tag)));
                    int count=word(x+12), stride=word(x+10), start=word(x+8);
                    require(count<=256 && stride==20 && start>=20 && x+start+count*stride<=p+size);
                    Map<String,String> attrs=new HashMap<>();
                    for(int j=0;j<count;j++){
                        int a=x+start+j*stride;
                        String name=string(b.getInt(a+4));
                        int ns=b.getInt(a);
                        if(ns!=-1 && !ANDROID.equals(string(ns))) continue;
                        if(ns!=-1) name="android:"+name;
                        if(level==1 && "application".equals(tag) && "android:hasCode".equals(name)){
                            if(word(a+12)!=8 || octet(a+15)!=18 || appCodeSeen)notPrivate=true;
                            appCodeSeen=true;
                            noCode=b.getInt(a+16)==0;
                        }
                        if(level==1 && "application".equals(tag) && !split.isEmpty() &&
                                !"android:hasCode".equals(name) && !"android:extractNativeLibs".equals(name))notPrivate=true;
                        if(level==0 && ("android:isFeatureSplit".equals(name) || "android:isolatedSplits".equals(name)) &&
                                b.getInt(a+16)!=0)feature=true;
                        if(level==1 && "uses-sdk".equals(tag) && "android:targetSdkVersion".equals(name)){
                            if(targetSeen || word(a+12)!=8 || (octet(a+15)!=16 && octet(a+15)!=17))notPrivate=true;
                            targetSeen=true;
                            target=b.getInt(a+16);
                        }
                        if(!("package".equals(name)||"split".equals(name)||"configForSplit".equals(name)||
                            "android:versionCode".equals(name)||"android:versionCodeMajor".equals(name)||
                            "android:minSdkVersion".equals(name)||"android:isSplitRequired".equals(name)||
                            ("uses-split".equals(tag) && "android:name".equals(name)))) continue;
                        int kind=octet(a+15), val=b.getInt(a+16);
                        require(word(a+12)==8 && (kind==3 || kind==16 || kind==17 || kind==18));
                        String value=kind==3?string(val):Long.toString(val&0xffffffffL);
                        require(attrs.put(name,value)==null);
                    }
                    if(level==0){
                        root=true;
                        pkg=attrs.get("package");
                        split=attrs.getOrDefault("split","");
                        configFor=attrs.getOrDefault("configForSplit","");
                        long major=number(attrs.getOrDefault("android:versionCodeMajor","0"));
                        require(major<=Integer.MAX_VALUE);
                        version=(major<<32)|number(attrs.getOrDefault("android:versionCode","0"));
                        require(pkg!=null && pkg.length()<=255 && pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+") &&
                            (split.isEmpty() || (split.length()<=255 && split.matches("[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)*"))));
                        if(!configFor.isEmpty() && !"base".equals(configFor)) dependencies.add(configFor);
                    } else if("uses-sdk".equals(tag)){
                        long min=number(attrs.getOrDefault("android:minSdkVersion","1"));
                        require(min<=Integer.MAX_VALUE);
                        sdk=(int)min;
                    } else if("uses-split".equals(tag)) {
                        String dependency=attrs.get("android:name");
                        require(dependency!=null && !dependency.isEmpty());
                        dependencies.add(dependency);
                    }
                    String required=attrs.get("android:isSplitRequired");
                    if(required!=null && !"0".equals(required) && !"false".equals(required)) needsSplit=true;
                }
                require(++level<=128);
            } else if(type==0x103) {
                require(level>0 && header>=16 && size>=header+8);
                if(--level==0) {
                    require("manifest".equals(string(b.getInt(p+header+4))));
                    ended=true;
                }
            }
            p+=size;
        }
        require(root && ended && level==0);
    }
}
