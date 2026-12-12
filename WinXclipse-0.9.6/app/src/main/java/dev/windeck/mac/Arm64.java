package dev.windeck.mac;

/** A64 integer and scalar FP subset. x31 is SP only in encodings which allow it. */
final class Arm64 extends Cpu {
    private final long[] x = new long[32];
    // S and D are views of the low bits of Q. Scalar writes clear all upper bits.
    private final long[] lo=new long[32],hi=new long[32];
    private boolean n,z,c,v;
    Arm64(Memory mem,long entry,long sp,int argc,long argv) {
        super(mem,entry); x[31]=sp; x[30]=STOP; x[0]=argc; x[1]=argv;
        x[2]=argv+8L*(argc+1); x[3]=x[2]+8; // empty envp and apple vectors
    }
    @Override long arg(int i){return i<8?x[i]:mem.read(x[31]+8L*(i-8),8);}
    // Darwin arm64 passes the four homogeneous CGFloat members in D0-D3.
    double rectPart(int index){return wide(index);}
    @Override Cpu callback(long implementation,long self,long selector,long sender){
        Arm64 action=new Arm64(mem,implementation,x[31],0,0);
        action.x[0]=self; action.x[1]=selector; action.x[2]=sender; action.x[3]=0;
        return action;
    }
    long syscallId(){return x[16];}
    void sysret(long value,boolean error){x[0]=value;c=error;pc+=4;}
    @Override long result(){return x[0];}
    @Override void returned(long value){x[0]=value;pc=x[30];}
    private long reg(int r){return r==31?0:x[r];}
    private void set(int r,long value,long mask){if(r!=31)x[r]=value&mask;}
    private static long sx(long value,int width){return value<<(64-width)>>(64-width);}
    private static long ones(int bits){return -1L>>>(64-bits);}
    private boolean cond(int op) {
        boolean yes;
        switch(op>>>1) {
            case 0:yes=z;break;
            case 1:yes=c;break;
            case 2:yes=n;break;
            case 3:yes=v;break;
            case 4:yes=c&&!z;break;
            case 5:yes=n==v;break;
            case 6:yes=n==v&&!z;break;
            default:return true;
        }
        return yes != ((op&1)!=0);
    }
    private static long shift(long a,int kind,int amt,int bits) {
        Fault.check(amt<bits,"Invalid shift");
        a &= ones(bits);
        switch(kind){
            case 0:return a<<amt;
            case 1:return a>>>amt;
            case 2:return sx(a,bits)>>amt;
            default:return (a>>>amt)|(a<<(bits-amt));
        }
    }
    private static long bitmask(int ins,int bits) {
        int s=(ins>>>10)&63, immR=(ins>>>16)&63;
        int len=31-Integer.numberOfLeadingZeros(((ins>>>16)&64)|(~s&63));
        int size=1<<len;
        Fault.check(len>0 && size<=bits && (s&(size-1))!=size-1,"Invalid logical immediate");
        long m=shift(ones((s&(size-1))+1),3,immR&(size-1),size)&ones(size);
        for(int b=size;b<bits;b*=2) m|=m<<b;
        return m;
    }
    private void arithmetic(int ins,int dst,long a,long b,long mask,long sign,boolean sp) {
        boolean sub=(ins&(1<<30))!=0, flags=(ins&(1<<29))!=0;
        a&=mask; b&=mask;
        long val=(sub?a-b:a+b)&mask;
        if(flags) {
            n=(val&sign)!=0; z=val==0;
            c=sub?Long.compareUnsigned(a,b)>=0:Long.compareUnsigned(val,a)<0;
            v=(((a^val)&(sub?a^b:~(a^b)))&sign)!=0;
        }
        if(sp && !flags)x[dst]=val;else set(dst,val,mask);
    }
    private void transfer(int r,long addr,int bytes,boolean load) {
        if(load)set(r,mem.read(addr,bytes),-1);
        else mem.write(addr,bytes,reg(r));
    }
    private void single(int d,float value){
        lo[d]=Float.floatToRawIntBits(value)&0xffffffffL; hi[d]=0;
    }
    private void wide(int d,double value){
        lo[d]=Double.doubleToRawLongBits(value); hi[d]=0;
    }
    private float single(int r){return Float.intBitsToFloat((int)lo[r]);}
    private double wide(int r){return Double.longBitsToDouble(lo[r]);}
    private boolean floating(int i,int d,int a,int b){
        if((i&0xfffffc00)==0x9e670000){lo[d]=reg(a);hi[d]=0;return true;} // FMOV D,X
        if((i&0xfffffc00)==0x1e604000){lo[d]=lo[a];hi[d]=0;return true;} // FMOV D,D
        boolean fp64=(i&0x400000)!=0;
        if((i&0xffa01fe0)==0x1e201000){ // FMOV S/D, #imm8
            int imm=(i>>>13)&255;
            // VFPExpandImm: signed 1.xxxx in [1,2), exponent in [-3,4].
            int exponent=(((imm>>>4)&7)^4)-3;
            double value=Math.scalb((double)(16+(imm&15)),exponent-4);
            if((imm&128)!=0)value=-value;
            if(fp64)wide(d,value);else single(d,(float)value);
            return true;
        }
        if((i&0xfffffc00)==0x1e22c000){wide(d,single(a));return true;} // FCVT D,S
        if((i&0xfffffc00)==0x1e624000){single(d,(float)wide(a));return true;} // FCVT S,D
        switch(i&0xffa0fc00){
            case 0x1e200800: // FMUL
                if(fp64)wide(d,wide(a)*wide(b));else single(d,single(a)*single(b));
                return true;
            case 0x1e202800: // FADD
                if(fp64)wide(d,wide(a)+wide(b));else single(d,single(a)+single(b));
                return true;
            default:return false;
        }
    }
    // Ordinary load/store, with unsigned offset, indexed register, or signed imm9.
    private void access(int i,int d,int a,int b){
        boolean vector=(i&0x4000000)!=0;
        int size=i>>>30,op=(i>>>22)&3;
        boolean signedWord=!vector && size==2 && op==2; // LDRSW
        boolean signedByte=!vector && size==0 && op>=2;
        if(op>=2 && !signedWord && !signedByte){
            if(!vector || size!=0)throw new Fault("Unsupported A64 load/store");
            size=4; // Q
        }
        int bytes=1<<size,kind=0;
        long off;
        if((i&0x1000000)!=0)off=((i>>>10)&4095)*bytes;
        else if((i&0x200000)!=0){
            int option=(i>>>13)&7;
            Fault.check((option&2)!=0,"Invalid address extension");
            off=reg(b);
            if(option==2)off&=0xffffffffL; // UXTW
            if(option==6)off=(int)off; // SXTW
            if((i&4096)!=0)off<<=size;
        }else{
            kind=(i>>>10)&3;
            Fault.check(kind!=2,"Unprivileged addressing unsupported");
            off=sx(i>>>12,9);
            Fault.check(kind==0 || vector || a!=d || a==31,"Overlapping address writeback");
        }
        long addr=x[a]+(kind==1?0:off);
        boolean load=(op&1)!=0;
        if(signedWord)set(d,(int)mem.read(addr,4),-1);
        else if(signedByte)set(d,(byte)mem.read(addr,1),op==3?0xffffffffL:-1);
        else if(!vector)transfer(d,addr,bytes,load);
        else if(load){
            lo[d]=mem.read(addr,Math.min(bytes,8));
            hi[d]=bytes==16?mem.read(addr+8,8):0;
        }else{
            mem.write(addr,Math.min(bytes,8),lo[d]);
            if(bytes==16)mem.write(addr+8,8,hi[d]);
        }
        if(kind!=0)x[a]+=off;
    }
    @Override void step(){
        long here=pc;
        if((pc&3)!=0)throw new Fault("Unaligned PC");
        int i=(int)mem.fetch(pc,4);pc+=4;
        int d=i&31,a=(i>>>5)&31,b=(i>>>16)&31, bits=i<0?64:32;
        long mask=ones(bits),sign=1L<<(bits-1);
        if(i==0xd503201f)return;
        if((i&0x7fe00410)==0x7a400000){ // CCMP, register or imm5
            if(cond((i>>>12)&15))arithmetic(i,31,reg(a),(i&0x800)!=0?b:reg(b),mask,sign,false);
            else{n=(i&8)!=0;z=(i&4)!=0;c=(i&2)!=0;v=(i&1)!=0;}
            return;
        }
        if((i&0xfffffc1f)==0xd65f0000 || (i&0xfffffc1f)==0xd61f0000 || (i&0xfffffc1f)==0xd63f0000){
            long target=reg(a); if((i&0xfffffc1f)==0xd63f0000)x[30]=pc;
            pc=target;return;
        }
        if((i&0x7c000000)==0x14000000){
            if(i<0)x[30]=pc;
            pc=here+4*sx(i,26);return;
        }
        if((i&0xff000010)==0x54000000){
            if(cond(i&15))pc=here+4*sx(i>>>5,19);
            return;
        }
        if((i&0x7e000000)==0x34000000){
            if(((reg(d)&mask)!=0)==((i&0x1000000)!=0))pc=here+4*sx(i>>>5,19);
            return;
        }
        if((i&0x7e000000)==0x36000000){
            int bit=((i>>>26)&32)|((i>>>19)&31);
            if((((reg(d)>>>bit)&1)!=0)==((i&0x1000000)!=0))pc=here+4*sx(i>>>5,14);
            return;
        }
        if((i&0x1f000000)==0x10000000){ // ADR / ADRP
            long imm=(sx(i>>>5,19)<<2)|((i>>>29)&3);
            set(d,i<0?(here&~4095L)+(imm<<12):here+imm,-1);return;
        }
        if((i&0x1f800000)==0x11000000){
            long imm=((i>>>10)&4095L)<<(((i>>>22)&1)*12);
            arithmetic(i,d,x[a],imm,mask,sign,true);return;
        }
        if((i&0x1fe00000)==0x0b200000){ // ADD/SUB with extended Rm
            int option=(i>>>13)&7, amount=(i>>>10)&7, width=8<<(option&3);
            Fault.check(amount<=4 && width<=bits,"Invalid extended addition");
            long rhs=(option&4)!=0?sx(reg(b),width):reg(b)&ones(width);
            arithmetic(i,d,x[a],rhs<<amount,mask,sign,true);return;
        }
        if((i&0x1f200000)==0x0b000000 && ((i>>>22)&3)!=3){
            arithmetic(i,d,reg(a),shift(reg(b),(i>>>22)&3,(i>>>10)&63,bits),mask,sign,false);return;
        }
        if((i&0x1f800000)==0x12800000){ // MOVN / MOVZ / MOVK
            int sh=((i>>>21)&3)*16,op=(i>>>29)&3;
            Fault.check(sh<bits && op!=1,"Invalid move immediate");
            long imm=((i>>>5)&65535L)<<sh;
            set(d,op==0?~imm:op==2?imm:(reg(d)&~(65535L<<sh))|imm,mask);return;
        }
        if((i&0x1f000000)==0x0a000000 || (i&0x1f800000)==0x12000000){
            boolean imm=(i&0x10000000)!=0;
            long u=reg(a), t=imm?bitmask(i,bits):shift(reg(b),(i>>>22)&3,(i>>>10)&63,bits);
            if(!imm && (i&0x200000)!=0)t=~t;
            int op=(i>>>29)&3;
            long value=(op==1?u|t:op==2?u^t:u&t)&mask;
            if(op==3){n=(value&sign)!=0;z=value==0;c=v=false;}
            if(imm && op!=3)x[d]=value;else set(d,value,mask);
            return;
        }
        if((i&0x7f800000)==0x33000000){ // BFM (BFXIL and BFI)
            int r=(i>>>16)&63,s=(i>>>10)&63;
            Fault.check(r<bits && s<bits && ((i>>>22)&1)==(i>>>31),"Invalid bitfield insert");
            int offset=r>s?bits-r:0;
            long field=ones(r>s?s+1:s-r+1)<<offset;
            long value=r>s?reg(a)<<offset:reg(a)>>>r;
            set(d,(reg(d)&~field)|(value&field),mask);return;
        }
        if((i&0x3f800000)==0x13000000){ // SBFM / UBFM including SXTW, ASR, LSL, LSR
            int r=(i>>>16)&63,s=(i>>>10)&63;
            Fault.check(r<bits && s<bits && ((i>>>22)&1)==(i>>>31),"Invalid bitfield");
            boolean signed=(i&0x40000000)==0;
            long val=signed?sx(reg(a),s+1):reg(a)&ones(s+1);
            set(d,r>s?val<<(bits-r):signed?val>>r:val>>>r,mask);return;
        }
        if((i&0x7fe0f000)==0x1ac02000){ // LSLV, LSRV, ASRV, RORV
            set(d,shift(reg(a),(i>>>10)&3,(int)reg(b)&(bits-1),bits),mask);return;
        }
        if((i&0x7fe0fc00)==0x1ac00c00){ // SDIV
            long divisor=sx(reg(b),bits);
            set(d,divisor==0?0:sx(reg(a),bits)/divisor,mask);return;
        }
        if((i&0x7fe00000)==0x1b000000){ // MADD (including MUL), MSUB
            long product=reg(a)*reg(b),acc=reg((i>>>10)&31);
            set(d,(i&0x8000)!=0?acc-product:acc+product,mask);return;
        }
        if((i&0x3fe00800)==0x1a800000){
            long val=reg(a);
            if(!cond((i>>>12)&15)){
                val=reg(b); if((i&0x40000000)!=0)val=~val;
                if((i&1024)!=0)val++;
            }
            set(d,val,mask);return;
        }
        // One guest CPU owns this image. Do not expose shared-memory ordering across threads.
        if((i&0x3ffffc00)==0x08dffc00){ // LDAR
            int bytes=1<<(i>>>30);
            Fault.check((x[a]&(bytes-1))==0,"Unaligned atomic address");
            transfer(d,x[a],bytes,true);return;
        }
        boolean cas=(i&0x3fa07c00)==0x08a07c00;
        if(cas || (i&0x3f207c00)==0x38200000){ // LSE CAS / LDADD / SWP, including acquire/release forms
            int bytes=1<<(i>>>30);
            long addr=x[a];
            Fault.check((addr&(bytes-1))==0,"Unaligned atomic address");
            long old=mem.read(addr,bytes),operand=reg(b)&ones(bytes*8);
            if(cas){
                if(old==operand)mem.write(addr,bytes,reg(d));
                set(b,old,-1);
            }else{
                mem.write(addr,bytes,(i&0x8000)==0?old+operand:operand);
                set(d,old,-1);
            }
            return;
        }
        if((i&0xff000000)==0x5c000000){ // LDR D literal
            lo[d]=mem.read(here+4*sx(i>>>5,19),8);hi[d]=0;return;
        }
        if((i&0xfe000000)==0xac000000){ // LDP/STP Q
            int second=(i>>>10)&31,kind=(i>>>23)&3;
            long off=sx(i>>>15,7)*16,addr=x[a]+(kind==1?0:off);
            if((i&0x400000)!=0){
                lo[d]=mem.read(addr,8);hi[d]=mem.read(addr+8,8);
                lo[second]=mem.read(addr+16,8);hi[second]=mem.read(addr+24,8);
            }else{
                mem.write(addr,8,lo[d]);mem.write(addr+8,8,hi[d]);
                mem.write(addr+16,8,lo[second]);mem.write(addr+24,8,hi[second]);
            }
            if(kind==1||kind==3)x[a]+=off;
            return;
        }
        if((i&0x7e000000)==0x6c000000){ // LDP/STP Double
            Fault.check((i>>>30)==1,"Unsupported SIMD pair width");
            int second=(i>>>10)&31,kind=(i>>>23)&3;
            long off=sx(i>>>15,7)*8,addr=x[a]+(kind==1?0:off);
            if((i&0x400000)!=0){
                lo[d]=mem.read(addr,8);lo[second]=mem.read(addr+8,8);hi[d]=hi[second]=0;
            }else{mem.write(addr,8,lo[d]);mem.write(addr+8,8,lo[second]);}
            if(kind==1||kind==3)x[a]+=off;
            return;
        }
        if((i&0xff000000)==0x98000000){ // LDRSW literal
            set(d,(int)mem.read(here+4*sx(i>>>5,19),4),-1);return;
        }
        if((i&0xbf000000)==0x18000000){ // PC-relative literal load
            transfer(d,here+4*sx(i>>>5,19),(i&0x40000000)==0?4:8,true);return;
        }
        if((i&0x7e000000)==0x28000000){ // LDP/STP
            int bytes=i<0?8:4,kind=(i>>>23)&3;
            long off=sx(i>>>15,7)*bytes,addr=x[a]+(kind==1?0:off);
            boolean load=(i&0x400000)!=0;
            transfer(d,addr,bytes,load);transfer((i>>>10)&31,addr+bytes,bytes,load);
            if(kind==1||kind==3)x[a]+=off;
            return;
        }
        if((i&0x3b000000)==0x39000000 || (i&0x3b200000)==0x38000000 ||
            (i&0x3b200c00)==0x38200800){
            access(i,d,a,b);return;
        }
        if(floating(i,d,a,b))return;
        throw new Fault("Unsupported A64 instruction 0x"+Integer.toHexString(i));
    }
}
