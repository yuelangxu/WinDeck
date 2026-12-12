// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Bounded bplist00 subset. One dictionary of non-empty strings, no object recursion or UID data. */
final class BinaryPlist {
    private final byte[] b;
    private int p,limit;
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
        int[] at=new int[(int)count+1];
        for(int i=0;i<count;i++) {
            at[i]=buf.getShort((int)table+2*i)&65535;
            require(at[i]<table && (i==0?at[i]==8:at[i]>at[i-1]),"BPLIST_OFFSET");
        }
        at[(int)count]=(int)table;
        p=8;limit=at[1];
        int m=next(),n=length(m&15);
        require((m>>>4)==13 && n>=1 && n<=16 && p+2*n==limit,"BPLIST_DICT");
        int[] refs=new int[2*n];
        boolean[] used=new boolean[(int)count];
        for(int i=0;i<refs.length;i++){
            int v=next();
            require(v>=1 && v<count,"BPLIST_REFERENCE");
            used[v]=true;refs[i]=v;
        }
        String[] strings=new String[(int)count];
        for(int i=1;i<count;i++){
            require(used[i],"BPLIST_UNUSED");
            strings[i]=read(at[i],at[i+1]);
        }
        Map<String,String> fields=new LinkedHashMap<>();
        for(int i=0;i<n;i++) {
            String k=strings[refs[i]],v=strings[refs[i+n]];
            require(k.matches("[A-Za-z][A-Za-z0-9]{0,39}") && fields.put(k,v)==null,"BPLIST_KEY");
        }
        return fields;
    }
}
