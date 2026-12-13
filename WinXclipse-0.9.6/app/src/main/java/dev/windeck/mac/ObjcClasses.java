package dev.windeck.mac;

import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Modern non-fragile LP64 classes emitted into this image. No shared cache, categories or PAC. */
final class ObjcClasses {
    static final class Method {
        final String selector,signature;
        final long code;
        Method(String key,String type,long target){selector=key;signature=type;code=target;}
        boolean action(){return signature.matches("v[0-9]*@[0-9]*:[0-9]*@[0-9]*");}
    }
    final long address;
    final String name;
    final int size;
    final List<Method> instance,statics;
    private final MachO m;
    private long ptr(long at){return m.mem.read(at,8);}
    private int word(long at){return (int)m.mem.read(at,4);}
    private void image(long address,int length,int perms){
        for(Memory.Region r:m.segments)if(r!=null && (r.perms&perms)==perms &&
            address>=r.start && address<=r.start+r.data.length-length)return;
        throw new Fault("Objective-C metadata outside image");
    }
    private String text(long p){
        image(p,1,Memory.R);
        byte[] raw=m.mem.string(p);
        check(raw.length>0 && raw.length<=128,"Invalid Objective-C identifier");
        for(byte b:raw)check(b>=32 && b<=126,"Unsupported Objective-C identifier");
        return new String(raw,java.nio.charset.StandardCharsets.US_ASCII);
    }
    ObjcClasses(MachO m,long slot){
        this.m=m;
        check(m.cpu==MachO.ARM,"Compiled classes require ARM64");
        address=ptr(slot);image(address,40,Memory.R);
        long meta=ptr(address);image(meta,40,Memory.R);
        check((address&7)==0 && (meta&7)==0 && address!=meta,"Invalid class pointers");
        check((MachO.CLASS+"NSObject").equals(m.imports.get(ptr(address+8))) &&
            (MachO.META+"NSObject").equals(m.imports.get(ptr(meta+8))),"Expected direct NSObject subclass");
        long ro=ptr(address+32),metaRO=ptr(meta+32);
        image(ro,72,Memory.R);image(metaRO,72,Memory.R);
        check((ro&7)==0 && (metaRO&7)==0 && (word(ro)&3)==0 && (word(metaRO)&1)==1,"Invalid class data");
        name=text(ptr(ro+24));
        check(name.equals(text(ptr(metaRO+24))),"Mismatched metaclass");
        size=word(ro+8);
        check(word(ro+4)==8 && size>=8 && size<=4096,"Unsupported instance layout");
        fields(ptr(ro+48));
        instance=methods(ptr(ro+32));statics=methods(ptr(metaRO+32));
    }
    private void fields(long list){
        if(list==0)return;
        image(list,8,Memory.R);
        int count=word(list+4);
        check(word(list)==32 && count>=0 && count<=64,"Invalid ivar list");
        image(list+8,32*count,Memory.R);
        int last=8;
        for(int i=0;i<count;i++){
            long ivar=list+8+32L*i,offset=ptr(ivar);
            image(offset,4,Memory.R);
            int start=word(offset),n=word(ivar+28);
            check(start>=last && n>0 && n<=size-start,"Invalid ivar range");
            last=start+n;
        }
    }
    private List<Method> methods(long list){
        if(list==0)return Collections.emptyList();
        image(list,8,Memory.R);
        int count=word(list+4),stride=word(list);
        check(stride==24 && count>=0 && count<=64,"Unsupported Objective-C method list");
        image(list+8,count*stride,Memory.R);
        ArrayList<Method> methods=new ArrayList<>();
        Set<String> names=new HashSet<>();
        for(int i=0;i<count;i++){
            long item=list+8L+i*stride,imp=ptr(item+16);
            String key=text(ptr(item)),type=text(ptr(item+8));
            check((imp&3)==0 && names.add(key),"Invalid method implementation");
            check(!key.equals("load") && !key.equals("initialize"),"Unsupported Objective-C lifecycle hook");
            image(imp,4,Memory.X);
            methods.add(new Method(key,type,imp));
        }
        return methods;
    }
}
