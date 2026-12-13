// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Bounded bplist00 subset. Flat strings with one optional, fixed-depth, single-scene manifest. */
final class BinaryPlist {
    private final byte[] b;
    private int p,limit;
    private int[] at;
    private boolean[] used,container;
    String sceneName,sceneDelegate;
    // References are followed in a fixed grammar. Containers may not be shared or recursive.
    private int ref() {
        int n=next();
        require(n>0 && n<used.length,"BPLIST_REFERENCE");
        used[n]=true;
        return n;
    }
    private void enter(int index) {
        require(!container[index],"BPLIST_GRAPH");
        container[index]=true;
        p=at[index];limit=at[index+1];
    }
    private String string(int index) {
        require(!container[index],"BPLIST_GRAPH");
        return read(at[index],at[index+1]);
    }
    private Map<String,Integer> dictionary(int index,int size) {
        enter(index);
        int m=next(),n=length(m&15);
        require((m>>>4)==13 && n>=1 && n<=16 && p+2*n==limit && (size<0 || n==size),"BPLIST_DICT");
        int[] refs=new int[2*n];
        for(int i=0;i<refs.length;i++)refs[i]=ref();
        Map<String,Integer> map=new LinkedHashMap<>();
        for(int i=0;i<n;i++) {
            String key=string(refs[i]);
            require(key.matches("[A-Za-z][A-Za-z0-9]{0,39}") && map.put(key,refs[i+n])==null,"BPLIST_KEY");
        }
        return map;
    }
    private int value(Map<String,Integer> d,String key) {
        Integer ref=d.get(key);
        require(ref!=null,"SCENE_KEY");
        return ref;
    }
    private String manifest(int index) {
        Map<String,Integer> root=dictionary(index,2);
        enter(value(root,"UIApplicationSupportsMultipleScenes"));
        require(next()==8 && p==limit,"SCENE_MULTIPLE");
        Map<String,Integer> configurations=dictionary(value(root,"UISceneConfigurations"),1);
        enter(value(configurations,"UIWindowSceneSessionRoleApplication"));
        require(next()==0xa1 && limit-p==1,"SCENE_ARRAY");
        Map<String,Integer> row=dictionary(ref(),3);
        sceneName=string(value(row,"UISceneConfigurationName"));
        sceneDelegate=string(value(row,"UISceneDelegateClassName"));
        require(sceneName.matches("[A-Za-z][A-Za-z0-9 _-]{0,47}") && sceneDelegate.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"),"SCENE_NAME");
        return string(value(row,"UISceneStoryboardFile"));
    }
    private int next(){require(p<limit,"BPLIST_TRUNCATED");return b[p++]&255;}
    private int length(int n) {
        if(n<15)return n;
        int marker=next();
        require(marker==0x10 || marker==0x11,"BPLIST_LENGTH");
        return marker==0x10?next():next()*256+next();
    }
    private String read(int from,int end) {
        p=from;limit=end;
        int marker=next(),type=marker>>>4,count=length(marker&15);
        require((type==5 || type==6) && count>=1 && count<=2048 && limit-p==count*(type==5?1:2),"BPLIST_STRING");
        String text=new String(b,p,limit-p,type==5?StandardCharsets.US_ASCII:StandardCharsets.UTF_16BE);
        require(text.length()==count && text.indexOf('\ufffd')<0 && text.indexOf(0)<0,"BPLIST_ENCODING");
        return text;
    }
    BinaryPlist(byte[] b){this.b=b;}
    Map<String,String> fields() {
        require(b.length>=42 && b.length<=DeckBundle.MAX_PLIST_BYTES &&
                new String(b,0,8,StandardCharsets.US_ASCII).equals("bplist00"),"BPLIST_HEADER");
        int tail=b.length-32;
        ByteBuffer buf=ByteBuffer.wrap(b);
        long count=buf.getLong(tail+8),table=buf.getLong(tail+24);
        require(buf.getLong(tail)==0x0201 && buf.getLong(tail+16)==0 && count>=3 && count<=40 &&
                table>=10 && table==tail-2*count,"BPLIST_TABLE");
        at=new int[(int)count+1];
        for(int i=0;i<count;i++) {
            at[i]=buf.getShort((int)table+2*i)&65535;
            require(at[i]<table && (i==0?at[i]==8:at[i]>at[i-1]),"BPLIST_OFFSET");
        }
        at[(int)count]=(int)table;
        used=new boolean[(int)count];container=new boolean[(int)count];
        sceneName=sceneDelegate=null;
        Map<String,String> fields=new LinkedHashMap<>();
        for(Map.Entry<String,Integer> row:dictionary(0,-1).entrySet()) {
            String key=row.getKey();
            int index=row.getValue();
            fields.put(key,key.equals("UIApplicationSceneManifest")?manifest(index):string(index));
        }
        for(int i=1;i<count;i++)require(used[i],"BPLIST_UNUSED");
        return fields;
    }
}
