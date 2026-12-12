// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.util.*;
import static local.windeck.ios.MachImage.*;

/** LLD's iOS 16 generic arm64 pointers. Closed set of imported names and ordinals.
 * Rebases keep the preferred VM address. Synthetic handles are never native addresses. */
final class ChainedFixups {
    private final MachImage image;
    private final ByteBuffer b;
    private final Map<Long,String> got;
    private final String[] imports;
    private int budget=2048;
    private int u16(int at){return b.getShort(at)&65535;}
    private int linkEdit(int cmd) {
        int p=b.getInt(cmd+8),n=b.getInt(cmd+12);
        for(Segment s:image.segments)if(s.prot==1 && p>=s.file && p<=s.file+s.size-n)return p;
        throw fault("CHAIN_LINKEDIT");
    }
    ChainedFixups(MachImage image,Map<String,Integer> declared,Map<Long,String> got) {
        this.image=image;this.b=image.data;this.got=got;
        int base=linkEdit(image.chains),end=base+b.getInt(image.chains+12);
        int trie=linkEdit(image.exports);
        require(trie>=end || trie+b.getInt(image.exports+12)<=base,"CHAIN_OVERLAP");
        span(base,28,end);
        require(b.getInt(base)==0 && b.getInt(base+20)==1 && b.getInt(base+24)==0,"CHAIN_FORMAT");
        int start=b.getInt(base+4),names=b.getInt(base+8),strings=b.getInt(base+12),n=b.getInt(base+16);
        require(start>=28 && start<=end-base-4 && names>start && names<=end-base &&
                n>=1 && n<=128 && strings==names+n*4 && strings<end-base,"CHAIN_HEADER");
        start+=base;names+=base;strings+=base;
        imports=new String[n];
        for(int i=0;i<n;i++) {
            int imp=b.getInt(names+4*i);
            require((imp&256)==0 && (imp>>>9)<end-strings,"CHAIN_IMPORT");
            String key=image.name(strings+(imp>>>9),end);
            require(Integer.valueOf(imp&255).equals(declared.remove(key)),"CHAIN_LIBRARY");
            imports[i]=key;
        }
        // LLD also emits an undefined symbol-table marker without a chained slot.
        declared.remove("dyld_stub_binder");
        require(declared.isEmpty() && got.size()==image.calls.size() && new HashSet<>(got.values()).equals(new HashSet<>(image.calls.values())),"CHAIN_SYMBOLS");
        int count=b.getInt(start);
        require(count==image.segments.size(),"CHAIN_SEGMENTS");
        span(start+4,4*count,names);
        int after=start+4+4*count;
        for(int i=0;i<count;i++) {
            int off=b.getInt(start+4+4*i);
            if(off==0)continue;
            require(off>=after-start && off<=names-start-22,"CHAIN_SEGMENT");
            int p=start+off;
            Segment seg=image.segments.get(i);
            int size=b.getInt(p),page=u16(p+4),format=u16(p+6),pages=u16(p+20);
            span(p,size,names);
            require(seg.prot==3 && size==22+2*pages && format==2 && page==16384 && pages>0 &&
                    pages==(seg.size+page-1)/page && b.getLong(p+8)==seg.vm-0x100000000L &&
                    b.getInt(p+16)==0,"CHAIN_PAGE");
            for(int j=0;j<pages;j++) {
                int first=u16(p+22+2*j);
                if(first!=65535)page(seg,j*page,first,Math.min(page,seg.size-j*page));
            }
            after=p+size;
        }
        require(got.isEmpty() && image.chainBinds>0 && image.chainRebases>0,"CHAIN_INCOMPLETE");
    }
    private void page(Segment seg,int pageOffset,int at,int size) {
        for(;;) {
            require(--budget>=0 && at>=0 && at<=size-8 && (at&7)==0,"CHAIN_STEP");
            int p=seg.file+pageOffset+at;
            long address=seg.vm+pageOffset+at;
            long word=b.getLong(p),value=word&0x7ffffffffffffL;
            int next=(int)(word>>>51)&4095;
            if(word<0) {
                // No weak imports, addends, authenticated pointers or multiple starts per page.
                require(value<imports.length,"CHAIN_BIND");
                String name=imports[(int)value];
                String expected=got.remove(address);
                if(expected!=null) {
                    require(expected.equals(name),"CHAIN_GOT");
                    b.putLong(p,0);
                } else if(name.equals("___CFConstantStringClassReference")) {
                    require(image.constantStrings.size()<64 && image.constantStrings.add(address),"CONSTANT_BIND");
                    b.putLong(p,0);
                } else if(name.equals("__objc_empty_cache") || name.equals("_OBJC_METACLASS_$_NSObject")) {
                    b.putLong(p,0);
                } else b.putLong(p,ObjCTypes.binding(name));
                image.chainBinds++;
            } else {
                require(value>0 && value<(1L<<36) && !got.containsKey(address),"CHAIN_REBASE");
                image.offset(value,1,1);
                b.putLong(p,value);
                image.chainRebases++;
            }
            if(next==0)return;
            require(next>=2,"CHAIN_STRIDE");
            at+=next*4;
        }
    }
}
