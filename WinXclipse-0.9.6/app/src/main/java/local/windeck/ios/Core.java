// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static local.windeck.ios.MachImage.*;

/** A small interpreter, no host instruction execution and no system-call path. */
final class Core {
    static final int STEP_LIMIT=16000;
    private static final long STACK=0x400000000L, EXIT=-4;
    private final long[] x=new long[32], d=new long[32];
    private final ByteBuffer stack=ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
    private long entrySp=STACK+stack.capacity();
    private final MachImage image;
    private final Display display;
    private boolean zero;
    private int comparison;
    private boolean carry;
    private long[] high;
    // Additional integer, single-precision and 128-bit spills in the programmatic profile.
    private boolean programOp(int op,long at,int rel,int rt,int rn,int rm){
        if((op&0xff000000)==0x9c000000){
            if(high==null)high=new long[32];
            d[rt]=read(at+rel,8);high[rt]=read(at+rel+8,8);
        }else if((op&0xffffffe0)==0x4f00e400){
            if(high==null)high=new long[32];
            high[rt]=d[rt]=0;
        }else if((op&0xffc00000)==0xad000000){
            long addr=x[rn]+16L*sign(op>>>15,7);
            int rt2=(op>>>10)&31;
            require(high!=null,"VECTOR_INIT");checkStack(addr,32);
            write(addr,d[rt],8);write(addr+8,high[rt],8);
            write(addr+16,d[rt2],8);write(addr+24,high[rt2],8);
        }else if((op&0xffc00000)==0xa9000000 && rn==29){
            long addr=x[rn]+8L*sign(op>>>15,7);
            checkStack(addr,16);write(addr,reg(rt),8);write(addr+8,reg((op>>>10)&31),8);
        }else if((op&0xffe0fc00)==0x9b007c00)set(rt,reg(rn)*reg(rm));
        else if((op&0xffe0fc00)==0xcb000000)set(rt,reg(rn)-reg(rm));
        else if((op&0xffe0fc00)==0x8aa0fc00)set(rt,reg(rn)&~(reg(rm)>>63));
        else if((op&0xffe00c00)==0x9a800000 || (op&0xffe00c00)==0x9a800400){
            boolean take;
            switch(op>>>12&15){
                case 0:take=zero;break;
                case 1:take=!zero;break;
                case 11:take=comparison<0;break;
                case 12:take=comparison>0;break;
                default:throw fault("PROGRAM_CONDITION");
            }
            set(rt,take?reg(rn):reg(rm)+((op>>>10)&1));
        }else if((op&0xff000000)==0x1c000000)d[rt]=read(at+rel,4);
        else if((op&0xfffffc00)==0x9e220000)d[rt]=Float.floatToRawIntBits((float)reg(rn))&0xffffffffL;
        else if((op&0xfffffc00)==0x1e204000)d[rt]=d[rn]&0xffffffffL;
        else if((op&0xfffffc00)==0x1e2e1000)d[rt]=0x3f800000L;
        else if((op&0xffe0fc00)==0x1e201800 || (op&0xffe0fc00)==0x1e200800){
            float a=Float.intBitsToFloat((int)d[rn]),b=Float.intBitsToFloat((int)d[rm]);
            float result=(op&0x1000)!=0?a/b:a*b;
            require(Float.isFinite(result),"NONFINITE");
            d[rt]=Float.floatToRawIntBits(result)&0xffffffffL;
        }else if((op&0xffe0fc1f)==0x1e202000){
            float a=Float.intBitsToFloat((int)d[rn]),b=Float.intBitsToFloat((int)d[rm]);
            require(Float.isFinite(a)&&Float.isFinite(b),"NONFINITE");
            zero=a==b;comparison=zero?0:a<b?-1:1;carry=a>=b;
        }else if((op&0xffe0fc00)==0x1e20cc00)d[rt]=(comparison>0?d[rn]:d[rm])&0xffffffffL;
        else if((op&0xfffffc00)==0x1e380000)set(rt,(int)Float.intBitsToFloat((int)d[rn])&0xffffffffL);
        else if((op&0xfffffc00)==0x9e680000)set(rt,(long)Math.ceil(Display.arg(d,rn)));
        else if((op&0xfffffc00)==0x9e780000)set(rt,(long)Display.arg(d,rn));
        else return false;
        return true;
    }
    private void compare32(long a,long b) {
        comparison=Integer.compare((int)a,(int)b);
        carry=(a&0xffffffffL)>=(b&0xffffffffL);
        zero=comparison==0;
    }
    long stackArg(int offset,int width) {
        require(x[31]>=STACK && x[31]<=STACK+stack.capacity()-offset-width && (x[31]&15)==0,"ABI_STACK");
        return read(x[31]+offset,width);
    }
    void clearStack(long addr,long count) {
        require(count>=0 && count<=512 && addr>=x[31] && addr>=STACK && addr<=STACK+stack.capacity()-count,"STACK_CLEAR");
        java.util.Arrays.fill(stack.array(),(int)(addr-STACK),(int)(addr-STACK+count),(byte)0);
    }
    int steps;
    // Optional test-only coverage bitmap, indexed by instruction offset in __text.
    java.util.BitSet visited;
    Core(MachImage image,Display display) {
        this.image=image; this.display=display;
        x[31]=STACK+stack.capacity();
        x[30]=EXIT;
        if(display.hasTouch()) x[0]=Display.TOUCH;
    }
    // Synthetic entry from the host, following the instance-method calling convention.
    void message(long self,long selector,long arg1,long arg2) {
        x[0]=self;x[1]=selector;x[2]=arg1;x[3]=arg2;
    }
    void extra(long c,long e){x[4]=c;x[5]=e;}
    long returned(){return x[0];}
    long suspended;
    long superField(int offset) {
        require(x[0]>=x[31] && x[0]>=STACK && x[0]<=STACK+stack.capacity()-16,"SUPER_STACK");
        return read(x[0]+offset,8);
    }
    void callback(EventLoop.Method method,long sender) {
        x[0]=method.target; x[1]=method.sel; x[2]=sender;
    }
    private long read(long a,int n) {
        if(a>=ObjCHeap.BASE && image.app!=null) return image.app.heap.read(a,n);
        if(a>=ImageReader.BASE && image.reader!=null) return image.reader.read(a,n);
        if(a>=ControlViews.BASE && image.views!=null) return image.views.read(a,n);
        boolean local=a>=STACK && a<=STACK+stack.capacity()-n;
        ByteBuffer buf=local?stack:image.data;
        int p=local?(int)(a-STACK):image.offset(a,n,1);
        return n==1 ? buf.get(p)&255L : n==4 ? buf.getInt(p)&0xffffffffL : buf.getLong(p);
    }
    private void write(long a,long v,int n) {
        if(a>=ObjCHeap.BASE && image.app!=null) {image.app.heap.write(a,v,n);return;}
        if(a>=ImageReader.BASE && image.reader!=null) {image.reader.write(a,v,n);return;}
        if(a>=ControlViews.BASE && image.views!=null) {image.views.write(a,v,n);return;}
        boolean local=a>=STACK && a<=STACK+stack.capacity()-n;
        ByteBuffer buf=local?stack:image.data;
        int p=local?(int)(a-STACK):image.offset(a,n,2);
        if(n==1) buf.put(p,(byte)v); else if(n==4) buf.putInt(p,(int)v); else buf.putLong(p,v);
    }
    private void checkStack(long a,int n) {
        require(image.program && n>0 && n<=512 && (a&7)==0 && a>=x[31] && a>=STACK && a<=STACK+stack.capacity()-n,"PROGRAM_STACK");
    }
    long word(long a){checkStack(a,8);return read(a,8);}
    void word(long a,long v){checkStack(a,8);write(a,v,8);}
    long[] words(long a,int count){
        require(count>0&&count<=32,"PROGRAM_ARRAY");
        checkStack(a,8*count);
        long[] values=new long[count];
        for(int i=0;i<count;i++)values[i]=read(a+8*i,8);
        return values;
    }
    void captured(long[] block,long action){
        require(image.program && block.length==5,"PROGRAM_BLOCK");
        entrySp=x[0]=(x[31]-=48);x[1]=action;
        for(int i=0;i<block.length;i++)word(x[0]+i*8,block[i]);
    }
    void putScalar(long ptr,double value) {
        if(ptr!=0) {
            require((ptr&7)==0 && ptr>=x[31] && ptr<=STACK+stack.capacity()-8,"OUT_POINTER");
            write(ptr,Double.doubleToRawLongBits(value),8);
        }
    }
    private long once() {
        long predicate=x[0],block=x[1];
        require((predicate&7)==0 && image.globalBlocks.contains(block),"ONCE_BLOCK");
        int p=image.offset(predicate,8,3),q=image.offset(block,32,1);
        require(image.data.getLong(q)==0x601 && image.data.getInt(q+8)==0x50000000,"BLOCK_FLAGS");
        long invoke=image.data.getLong(q+16);
        image.fetch(invoke);
        if(image.onceTokens.contains(predicate)) {
            require(image.data.getLong(p)==-1,"ONCE_STATE");
            return 0;
        }
        require(image.data.getLong(p)==0 && image.onceTokens.size()<64,"ONCE_TOKEN");
        image.onceTokens.add(predicate);
        image.data.putLong(p,-1);
        x[0]=block;
        return invoke;
    }
    private static int sign(int val,int width) { return val<<(32-width)>>(32-width); }
    private long reg(int i) { return i==31 ? 0 : x[i]; }
    private void set(int i,long value) { if(i!=31) x[i]=value; }
    private void pair(int op,int rn,int rt) {
        int rt2=(op>>>10)&31, mode=(op>>>23)&3;
        int delta=sign(op>>>15,7)*8;
        long addr=x[rn]+(mode==1?0:delta);
        boolean fp=(op&0x04000000)!=0;
        require(mode!=0 && rn==31,"PAIR_MODE");
        if((op&0x00400000)!=0) {
            long first=read(addr,8), second=read(addr+8,8);
            if(fp) { d[rt]=first; d[rt2]=second; }
            else { set(rt,first); set(rt2,second); }
        } else {
            write(addr,fp?d[rt]:reg(rt),8);
            write(addr+8,fp?d[rt2]:reg(rt2),8);
        }
        if(mode!=2) x[rn]+=delta;
    }
    int run(long pc,double px,double py) {
        return run(pc,px,py,STEP_LIMIT);
    }
    int run(long pc,double px,double py,int budget) {
        require(budget>=0 && budget<=STEP_LIMIT,"BUDGET");
        d[0]=Double.doubleToRawLongBits(px);
        d[1]=Double.doubleToRawLongBits(py);
        while(steps<budget) {
            steps++;
            long at=pc;
            int op=image.fetch(pc);
            if(visited!=null)visited.set((int)((pc-0x100000000L-image.textStart)/4));
            pc+=4;
            int rt=op&31, rn=(op>>>5)&31, rm=(op>>>16)&31;
            int imm=(op>>>10)&4095;
            int rel=sign(op>>>5,19)*4;
            if(image.program){
                if((op&0xff00001f)==0x54000009){if(!carry||zero)pc=at+rel;continue;}
                if(programOp(op,at,rel,rt,rn,rm))continue;
            }
            if(op==0xd65f03c0) {
                if(x[30]==EXIT) {
                    require(x[31]==entrySp,"UNBALANCED_STACK");
                    return (int)x[0];
                }
                pc=x[30];
            } else if(op==0xd503201f) {
                continue;
            } else if((op&0x7c000000)==0x14000000) {
                long target=at+sign(op,26)*4L;
                if(op<0) x[30]=pc;
                String call=image.calls.get(target);
                if(call==null) pc=target;
                else {
                    if(image.views!=null && "_objc_msgSend".equals(call)) {
                        EventLoop.Method m=image.views.lookup(x[0],x[1]);
                        if(m!=null) {display.record(call);display.record(m.label);pc=m.pc;continue;}
                    }
                    if(image.views!=null && "_objc_msgSendSuper2".equals(call)) {
                        require(x[0]>=x[31] && x[0]>=STACK && x[0]<=STACK+stack.capacity()-16,"SUPER_STACK");
                        require(read(x[0]+8,8)==image.views.cls,"SUPER_CLASS");
                        x[0]=read(x[0],8);
                    }
                    if(image.loop!=null && "_objc_msgSend".equals(call) && image.loop.handles(x[0],x[1])) {
                        EventLoop.Method method=image.loop.lookup(x[0],x[1]);
                        display.record(call); display.record(method.label);
                        pc=method.pc;
                        continue;
                    }
                    if("_dispatch_once".equals(call)) {
                        require(op<0,"ONCE_CALL");
                        display.record(call);
                        long block=once();
                        if(block!=0) {display.record("global block invoke");pc=block;}
                        continue;
                    }
                    if(image.app!=null) {
                        display.record(call);
                        long method=image.app.invoke(call,x,d,this,display);
                        if(method!=0) {pc=method;continue;}
                        if(call.equals("_UIApplicationMain")) {
                            require(op<0 && suspended==0,"APP_ENTRY");
                            suspended=pc;
                            return 0;
                        }
                    }
                    else if(image.reader!=null) {display.record(call);image.reader.invoke(call,x,this,display);}
                    else display.invoke(call,image,x,d,this);
                    // A tail call through a validated import stub returns to the caller's LR.
                    if(op>=0) {
                        if(x[30]==EXIT) {
                            require(x[31]==entrySp,"UNBALANCED_STACK");
                            return (int)x[0];
                        }
                        pc=x[30];
                    }
                }
            } else if((op&0xffc00000)==0x39400000) {
                set(rt,read(x[rn]+imm,1));
            } else if((op&0xffc00000)==0x39000000) {
                write(x[rn]+imm,reg(rt),1);
            } else if((op&0xffc003e0)==0x294003e0) {
                long a=x[31]+sign(op>>>15,7)*4;
                set(rt,read(a,4));set(op>>>10&31,read(a+4,4));
            } else if((op&0xfffffc00)==0x93407c00) {
                set(rt,(int)reg(rn));
            } else if((op&0xffe00000)==0x8b000000) {
                set(rt,reg(rn)+(reg(rm)<<(op>>>10&63)));
            } else if((op&0xffe0fc00)==0x8b20c000 || (op&0xffe0fc00)==0x8b204800) {
                set(rt,x[rn]+((op&32768)!=0?(int)reg(rm):(reg(rm)&0xffffffffL)*4));
            } else if((op&0xffe0fc00)==0x0b200000) {
                set(rt,(x[rn]+(reg(rm)&255))&0xffffffffL);
            } else if((op&0xffa08000)==0x0b000000) {
                int shift=op>>>10&31;
                int value=(op&0x400000)!=0?(int)reg(rm)>>>shift:(int)reg(rm)<<shift;
                set(rt,(reg(rn)+value)&0xffffffffL);
            } else if((op&0xffe0fc00)==0x1ac00800) {
                long div=reg(rm)&0xffffffffL;
                set(rt,div==0?0:(reg(rn)&0xffffffffL)/div);
            } else if((op&0xffff8000)==0x12000000 || (op&0xffff8000)==0x92400000) {
                set(rt,reg(rn)&((1L<<((op>>>10&31)+1))-1));
            } else if((op&0xfffffc1f)==0x721d781f) {
                int val=(int)reg(rn)&~4;
                zero=val==0;carry=false;comparison=Integer.compare(val,0);
            } else if((op&0xffe0fc1f)==0x7a401804) {
                if(!zero)compare32(reg(rn),rm);
                else {zero=true;carry=false;comparison=0;}
            } else if((op&0xffe0fc1f)==0x7a409000) {
                if(!carry || zero)compare32(reg(rn),reg(rm));
                else {zero=false;carry=false;comparison=1;}
            } else if((op&0xffc00000)==0x71000000) {
                compare32(x[rn],imm);set(rt,(x[rn]-imm)&0xffffffffL);
            } else if((op&0xffc0001f)==0x3100001f) {
                long total=(x[rn]&0xffffffffL)+imm;
                carry=total>0xffffffffL;zero=(int)total==0;
                comparison=Integer.compare((int)x[rn],-imm);
            } else if((op&0xffe0fc1f)==0x6b00001f) {
                compare32(reg(rn),reg(rm));
            } else if((op&0xffffffe0)==0x1a9f07e0) {
                set(rt,zero?0:1);
            } else if((op&0xff00001e)==0x54000002) {
                if(carry==((op&1)==0))pc=at+rel;
            } else if((op&0xff00001f)==0x5400000a) {
                if(comparison>=0)pc=at+rel;
            } else if((op&0xffa0fc00)==0xf8206800 || (op&0xffa0fc00)==0xfc206800 || (op&0xffa0fc00)==0x38206800) {
                long address=x[rn]+reg(rm);
                boolean fp=(op>>>24)==0xfc;
                int bytes=(op>>>24)==0x38?1:8;
                if((op&0x400000)!=0) {
                    long value=read(address,bytes);
                    if(fp) d[rt]=value; else set(rt,value);
                } else write(address,fp?d[rt]:reg(rt),bytes);
            } else if((op&0xffc00000)==0xfd000000) {
                write(x[rn]+8*imm,d[rt],8);
            } else if((op&0xfffffc00)==0x9e620000) {
                d[rt]=Double.doubleToRawLongBits((double)reg(rn));
            } else if((op&0xfffffc00)==0x1e270000) {
                d[rt]=reg(rn)&0xffffffffL;
            } else if((op&0xfffffc00)==0x1e624000) {
                d[rt]=Float.floatToRawIntBits((float)Display.arg(d,rn))&0xffffffffL;
            } else if((op&0xfffffc00)==0x1e22c000) {
                d[rt]=Double.doubleToRawLongBits(Float.intBitsToFloat((int)d[rn]));
            } else if((op&0xffe0fc00)==0x1e206800 || (op&0xffe0fc00)==0x1e207800) {
                float a=Float.intBitsToFloat((int)d[rn]),b=Float.intBitsToFloat((int)d[rm]);
                require(Float.isFinite(a)&&Float.isFinite(b),"NONFINITE");
                d[rt]=Float.floatToRawIntBits((op&4096)==0?Math.max(a,b):Math.min(a,b))&0xffffffffL;
            } else if((op&0xffe0fc1f)==0x1e602000) {
                double a=Display.arg(d,rn),b=Display.arg(d,rm);
                zero=a==b;
                comparison=zero?0:a<b?-1:1;
            } else if((op&0xffe0fc1f)==0xeb00001f) {
                comparison=Long.compare(reg(rn),reg(rm));zero=comparison==0;
                if(image.program)carry=Long.compareUnsigned(reg(rn),reg(rm))>=0;
            } else if((op&0xff00001f)==0x5400000b || (op&0xff00001f)==0x5400000c || (op&0xff00001f)==0x5400000d) {
                if((op&15)==11?comparison<0:(op&15)==12?comparison>0:comparison<=0) pc=at+rel;
            } else if((op&0xff000000)==0xb5000000) {
                if(reg(rt)!=0) pc=at+rel;
            } else if((op&0xff800000)==0x92800000) {
                set(rt,~(((op>>>5)&65535L)<<(((op>>>21)&3)*16)));
            } else if((op&0xffc00000)==0xd1000000) {
                x[rt]=x[rn]-imm;
            } else if((op&0xffc00000)==0xb1000000) {
                long v=x[rn]+imm;comparison=Long.compare(x[rn],-imm);zero=v==0;set(rt,v);
            } else if((op&0x7fe0fc00)==0x1a800000) {
                long val=zero?reg(rn):reg(rm);
                set(rt,op<0?val:val&0xffffffffL);
            } else if((op&0xffc00000)==0xb9800000) {
                set(rt,(int)read(x[rn]+imm*4,4));
            } else if((op&0xffe0fc00)==0xf8607800) {
                set(rt,read(x[rn]+8*reg(rm),8));
            } else if((op&0xffc00000)==0xfd400000) {
                d[rt]=read(x[rn]+8*imm,8);
            } else if((op&0xffa00000)==0xf8000000) {
                int mode=(op>>>10)&3,delta=sign(op>>>12,9);
                require(mode!=2 && (mode==0 || rn!=rt),"INDEX_MODE");
                long addr=x[rn]+(mode==1?0:delta);
                if((op&0x400000)!=0)set(rt,read(addr,8));else write(addr,reg(rt),8);
                if(mode!=0)x[rn]+=delta;
            } else if((op&0xfffffc00)==0x12000c00) {
                set(rt,reg(rn)&15);
            } else if((op&0x7f800000)==0x52800000) {
                int shift=((op>>>21)&3)*16;
                require(op<0 || shift<32,"MOVZ");
                set(rt,((op>>>5)&65535L)<<shift);
            } else if((op&0xff800000)==0xf2800000) {
                int shift=(op>>>21&3)*16;
                set(rt,(reg(rt)&~(65535L<<shift))|(((op>>>5)&65535L)<<shift));
            } else if((op&0xff800000)==0xb2000000 && rn==31) {
                // ORR Xd, XZR, #logical-immediate. Decode the repeated rotated bitmask.
                int combined=((op>>>16&64)|(~(op>>>10)&63));
                int size=1<<(31-Integer.numberOfLeadingZeros(combined));
                int bits=((op>>>10)&(size-1))+1,rotate=(op>>>16)&(size-1);
                require(combined>=2 && size<=64 && bits<size,"LOGICAL_IMM");
                long mask=(1L<<bits)-1;
                for(int n=size;n<64;n*=2)mask|=mask<<n;
                set(rt,Long.rotateRight(mask,rotate));
            } else if((op&0xff800000)==0x72800000) {
                int shift=(op>>>21&1)*16;
                set(rt,((reg(rt)&~(65535L<<shift))|(((op>>>5)&65535L)<<shift))&0xffffffffL);
            } else if((op&0xffc00000)==0xf9000000) {
                write(x[rn]+8*imm,reg(rt),8);
            } else if((op&0xffc00000)==0x11000000) {
                x[rt]=(x[rn]+imm)&0xffffffffL;
            } else if((op&0xbfe0fc00)==0x0b000000) {
                set(rt,(reg(rn)+((op&0x40000000)==0?reg(rm):-reg(rm)))&0xffffffffL);
            } else if((op&0xffe0fc00)==0x9ba07c00) {
                set(rt,(reg(rn)&0xffffffffL)*(reg(rm)&0xffffffffL));
            } else if((op&0xffe00000)==0x1b000000) {
                long product=reg(rn)*reg(rm);
                set(rt,(reg((op>>>10)&31)+((op&0x8000)==0?product:-product))&0xffffffffL);
            } else if((op&0xffc0fc00)==0xd340fc00) {
                set(rt,reg(rn)>>>((op>>>16)&63));
            } else if((op&0xffe0fc00)==0x53007c00) {
                set(rt,((int)reg(rn)>>>((op>>>16)&31))&0xffffffffL);
            } else if((op&0xfffffc00)==0x12003c00) {
                set(rt,reg(rn)&65535);
            } else if((op&0x9f000000)==0x10000000) {
                set(rt,at+sign(((op>>>5)&0x7ffff)<<2|((op>>>29)&3),21));
            } else if((op&0xffe0fc00)==0x38604800) {
                long ptr=x[rn]+(reg(rm)&0xffffffffL);
                set(rt,image.data.get(image.offset(ptr,1,1))&255);
            } else if((op&0xfe000000)==0x36000000) {
                if(((reg(rt)>>>((op>>>19)&31))&1)==((op>>>24)&1))pc=at+sign(op>>>5,14)*4L;
            } else if((op&0xfffffc00)==0x1e630000) {
                d[rt]=Double.doubleToRawLongBits((double)(reg(rn)&0xffffffffL));
            } else if((op&0xfffffc00)==0x1e790000) {
                double value=Double.longBitsToDouble(d[rn]);
                set(rt,Math.min(0xffffffffL,Math.max(0L,(long)value)));
            } else if((op&0xffe0fc00)==0x1e600800) {
                d[rt]=Double.doubleToRawLongBits(Double.longBitsToDouble(d[rn])*Double.longBitsToDouble(d[rm]));
            } else if((op&0xffe0ffe0)==0xaa0003e0) {
                set(rt,reg(rm));
            } else if((op&0xffc00000)==0x91000000) {
                x[rt]=x[rn]+imm;
            } else if((op&0xffc00000)==0x51000000) {
                long result=(x[rn]-imm)&0xffffffffL;
                x[rt]=result;
            } else if((op&0xffe08000)==0x2a000000) {
                int left=(int)reg(rm)<<((op>>>10)&31);
                set(rt,((int)reg(rn)|left)&0xffffffffL);
            } else if((op&0xffe08000)==0x53000000) {
                int shift=(op>>>16)&31;
                int last=op>>>10&31;
                if(last>=shift)set(rt,(reg(rn)>>>shift)&((1L<<(last-shift+1))-1));
                else {
                    require(last+1==shift,"UNSUPPORTED_UBFM");
                    set(rt,(reg(rn)<<(32-shift))&0xffffffffL);
                }
            } else if((op&0xff000000)==0x98000000) {
                set(rt,(int)read(at+rel,4));
            } else if((op&0xff000000)==0x18000000) {
                set(rt,read(at+rel,4));
            } else if((op&0xffc00000)==0xf9400000) {
                set(rt,read(x[rn]+8*imm,8));
            } else if((op&0xff000000)==0x58000000) {
                set(rt,read(at+rel,8));
            } else if((op&0xff000000)==0x5c000000) {
                d[rt]=read(at+rel,8);
            } else if((op&0x9f000000)==0x90000000) {
                int pages=sign(((op>>>5)&0x7ffff)<<2 | ((op>>>29)&3),21);
                set(rt,(at&~4095L)+pages*4096L);
            } else if((op&0xffc00000)==0xb9400000) {
                set(rt,read(x[rn]+4*imm,4));
            } else if((op&0xffc00000)==0xb9000000) {
                write(x[rn]+4*imm,reg(rt),4);
            } else if((op&0xfe000000)==0xa8000000 || (op&0xfe000000)==0x6c000000) {
                pair(op,rn,rt);
            } else if((op&0xff000000)==0xb4000000) {
                if(reg(rt)==0) pc=at+rel;
            } else if((op&0xffc0001f)==0xf100001f) {
                comparison=Long.compare(x[rn],imm);zero=comparison==0;carry=Long.compareUnsigned(x[rn],imm)>=0;
            } else if((op&0xff00001e)==0x54000000) {
                if(zero==((op&1)==0)) pc=at+rel;
            } else if((op&0xff000000)==0x34000000) {
                if((int)reg(rt)==0) pc=at+rel;
            } else if((op&0xffffffe0)==0x1a9f17e0) {
                set(rt,zero?1:0);
            } else if((op&0xfffffc00)==0x1e604000) {
                d[rt]=d[rn];
            } else if((op&0xfffffc00)==0x9e670000) {
                d[rt]=reg(rn);
            } else if((op&0xffe01fe0)==0x1e601000) {
                int f=(op>>>13)&255;
                long exponent=((f&64)==0?1024L:1020L)+((f>>>4)&3);
                d[rt]=((long)(f>>>7)<<63)|(exponent<<52)|((long)(f&15)<<48);
            } else if((op&0xfffffc00)==0x1e620000) {
                d[rt]=Double.doubleToRawLongBits((int)reg(rn));
            } else if((op&0xffff8000)==0x1e428000) {
                int fractionBits=64-((op>>>10)&63);
                d[rt]=Double.doubleToRawLongBits(Math.scalb((double)(int)reg(rn),-fractionBits));
            } else if((op&0xfffffc00)==0x1e780000) {
                set(rt,((int)Double.longBitsToDouble(d[rn]))&0xffffffffL);
            } else if((op&0xffe0fc00)==0x1e601800) {
                d[rt]=Double.doubleToRawLongBits(Double.longBitsToDouble(d[rn])/Double.longBitsToDouble(d[rm]));
            } else if((op&0xfffffc00)==0x52000000) {
                set(rt,(reg(rn)^1)&0xffffffffL);
            } else if((op&0xffe0fc00)==0x7ee0d400) {
                d[rt]=Double.doubleToRawLongBits(Math.abs(Display.arg(d,rn)-Display.arg(d,rm)));
            } else if((op&0xffe0fc00)==0x1e604c00) {
                d[rt]=comparison<0?d[rn]:d[rm];
            } else if((op&0xffe0fc00)==0x1e603c00) {
                d[rt]=!carry?d[rn]:d[rm];
            } else if((op&0xfff8fc00)==0x0f006400) {
                long pattern=(((op>>>16)&7)<<5|((op>>>5)&31))<<24;
                d[rt]=(pattern&0xffffffffL)|(pattern<<32);
            } else if((op&0xffe0fc00)==0x1e202800) {
                float v=Float.intBitsToFloat((int)d[rn])+Float.intBitsToFloat((int)d[rm]);
                d[rt]=Float.floatToRawIntBits(v)&0xffffffffL;
            } else if((op&0xfffffc00)==0x1e240000) {
                double v=Float.intBitsToFloat((int)d[rn]);
                set(rt,(int)Math.copySign(Math.floor(Math.abs(v)+0.5),v)&0xffffffffL);
            } else if((op&0xffe0fc00)==0x1e603800) {
                d[rt]=Double.doubleToRawLongBits(Double.longBitsToDouble(d[rn])-Double.longBitsToDouble(d[rm]));
            } else if((op&0xffe0fc00)==0x1e602800) {
                d[rt]=Double.doubleToRawLongBits(Double.longBitsToDouble(d[rn])+Double.longBitsToDouble(d[rm]));
            } else throw fault("OP_"+Integer.toHexString(op)+"_AT_"+Long.toHexString(at));
        }
        throw fault("STEP_LIMIT");
    }
}
