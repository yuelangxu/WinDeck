// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.*;
import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Session-local ivars, literal strings, and bounded immutable values. No host addresses. */
final class ObjCHeap {
    static final long BASE=0x700000000L, VALUES=0x3000;
    static final int SLOT=512, COUNT=16;
    private final ByteBuffer heap=ByteBuffer.allocate(SLOT*COUNT).order(ByteOrder.LITTLE_ENDIAN);
    private final ObjCTypes.Kind[] kinds=new ObjCTypes.Kind[COUNT];
    private int size;
    private final Object[] values;
    private final ObjCTypes types;
    ObjCHeap(ObjCTypes t,boolean program){types=t;values=new Object[program?512:256];}
    long alloc(ObjCTypes.Kind cls) {
        require(cls!=null && size<COUNT,"APP_OBJECTS");
        kinds[size]=cls;
        return BASE+SLOT*size++;
    }
    ObjCTypes.Kind kind(long obj) {
        int i=span(obj-BASE,1,size*SLOT);
        require(i%SLOT==0,"APP_RECEIVER");
        return kinds[i/SLOT];
    }
    private int offset(long addr,int bytes) {
        int p=span(addr-BASE,bytes,size*SLOT);
        require(bytes==8 && p%8==0 && p%SLOT>=8 && p%SLOT+bytes<=kinds[p/SLOT].size,"APP_SLOT");
        return p;
    }
    long read(long a,int bytes) {return heap.getLong(offset(a,bytes));}
    void write(long a,long value,int bytes) {heap.putLong(offset(a,bytes),value);}
    static final class Saved {
        final byte[] bytes;
        final Object[] values;
        final int size;
        Saved(ObjCHeap heap){bytes=heap.heap.array().clone();values=heap.values.clone();size=heap.size;}
    }
    void restore(Saved saved){
        System.arraycopy(saved.bytes,0,heap.array(),0,saved.bytes.length);
        System.arraycopy(saved.values,0,values,0,values.length);
        for(int i=saved.size;i<size;i++)kinds[i]=null;
        size=saved.size;
    }
    // Retain values referenced by guest ivars between callbacks, not every transient result.
    void collect() {
        boolean[] live=new boolean[values.length];
        for(int i=0;i<size;i++)for(int off=8;off<kinds[i].size;off+=8) {
            long v=heap.getLong(i*SLOT+off);
            if(v>=VALUES && v<VALUES+live.length)live[(int)(v-VALUES)]=true;
        }
        for(int i=0;i<values.length;i++)if(!live[i])values[i]=null;
    }
    long value(Object v) {
        require(v instanceof Double || v instanceof String && ((String)v).length()<=128,"APP_VALUE");
        return box(v);
    }
    long box(Object v) {
        require(v!=null,"APP_NIL");
        for(int i=0;i<values.length;i++)if(values[i]==null){values[i]=v;return VALUES+i;}
        throw fault("APP_VALUES");
    }
    Object get(long id) {
        if(id>=VALUES && id<VALUES+values.length)return values[(int)(id-VALUES)];
        return types.literals.get(id);
    }
    String string(long id) {
        Object v=get(id);
        require(v instanceof String,"APP_STRING");
        return (String)v;
    }
}
