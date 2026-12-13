package dev.windeck.mac;

/** A64 integer, scalar FP and selected polynomial operations. x31 is SP only in encodings which allow it. */
final class Arm64 extends Cpu {
    private final long[] x = new long[32];
    // S and D are views of the low bits of Q. Scalar writes clear all upper bits.
    private final long[] lo=new long[32],hi=new long[32];
    private boolean n,z,c,v;
    static final class Counts { int crc,pmull,rcpc,exactProducts;long ticks; }
    Counts counts=new Counts();
    private long stackBase=Memory.STACK;
    Arm64(Memory mem,long entry,long sp,int argc,long argv) {
        super(mem,entry); x[31]=sp; x[30]=STOP; x[0]=argc; x[1]=argv;
        x[2]=argv+8L*(argc+1); x[3]=x[2]+8; // empty envp and apple vectors
    }
    @Override long arg(int i){return i<8?x[i]:mem.read(x[31]+8L*(i-8),8);}
    // Darwin arm64 passes the four homogeneous CGFloat members in D0-D3.
    double rectPart(int index){return wide(index);}
    double fpArg(int index){return wide(index);}
    void fpResult(double value){wide(0,value);}
    @Override Cpu callback(long implementation,long self,long selector,long sender){
        Arm64 action=new Arm64(mem,implementation,x[31],0,0);
        action.counts=counts;action.stackBase=stackBase;
        action.x[0]=self; action.x[1]=selector; action.x[2]=sender; action.x[3]=0;
        return action;
    }
    void dispatch(long method,long receiver,long selector){
        x[0]=receiver;x[1]=selector;pc=method;
    }
    Arm64 worker(long entry,long stack,long argument){
        Arm64 child=new Arm64(mem,entry,stack+Memory.STACK_SIZE-16,0,0);
        child.stackBase=stack;child.counts=counts;child.x[0]=argument;
        child.x[2]=child.x[3]=0;return child;
    }
    void checkStackProbe(){
        Fault.check(x[9]>=0 && x[9]<=Memory.STACK_SIZE && x[31]>=stackBase+x[9] &&
            x[31]<=stackBase+Memory.STACK_SIZE,"Guest stack exhausted");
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
    private void multiplyPolynomial(int d,int a,int b,boolean upper){
        long u=upper?hi[a]:lo[a],v=upper?hi[b]:lo[b],low=0,high=0;
        // Polynomial addition is XOR. Capture both inputs before writing an aliased destination.
        while(v!=0){
            int shift=Long.numberOfTrailingZeros(v);
            low^=u<<shift;
            if(shift!=0)high^=u>>>(64-shift);
            v&=v-1;
        }
        lo[d]=low;hi[d]=high;counts.pmull++;
    }
    private void crc(int i,int d,int a,int b){
        int bytes=1<<((i>>>10)&3);
        Fault.check((i<0)==(bytes==8),"Invalid CRC operand size");
        int state=(int)reg(a),poly=(i&0x1000)==0?0xedb88320:0x82f63b78;
        long operand=reg(b);
        // Architectural accumulator: no application-specific complement or initial value.
        for(int n=0;n<bytes;n++){
            state^=(int)operand&255;
            for(int bit=0;bit<8;bit++)state=(state>>>1)^(-(state&1)&poly);
            operand>>>=8;
        }
        set(d,state,0xffffffffL);counts.crc++;
    }
    private void compareFP(double left,double right){
        boolean nan=Double.isNaN(left)||Double.isNaN(right);
        n=left<right;z=left==right;c=!n;v=nan;
    }
    // FMAXNM / FMINNM, default FPCR. A signaling NaN takes precedence.
    private void numberExtreme(int d,int a,int b,boolean max){
        long left=lo[a],right=lo[b],quiet=1L<<51;
        double l=wide(a),r=wide(b);
        boolean ln=Double.isNaN(l),rn=Double.isNaN(r);
        if(ln && (left&quiet)==0)lo[d]=left|quiet;
        else if(rn && (right&quiet)==0)lo[d]=right|quiet;
        else if(ln || rn)lo[d]=rn?left:right;
        else lo[d]=Double.doubleToRawLongBits(max?Math.max(l,r):Math.min(l,r));
        hi[d]=0;
    }
    private double fused(double x,double y,double addend){
        // Java 8 has no Math.fma. Preserve the single rounding of finite products.
        if(!Double.isFinite(x) || !Double.isFinite(y) || x==0 || y==0)return x*y+addend;
        if(!Double.isFinite(addend))return addend;
        if(addend==0)return x*y; // preserve the sign of a strictly negative product rounded to zero
        Fault.require(++counts.exactProducts<=65536,Fault.Reason.EXACT_PRODUCTS,"Exact product limit exceeded");
        return new java.math.BigDecimal(x).multiply(new java.math.BigDecimal(y))
            .add(new java.math.BigDecimal(addend)).doubleValue();
    }
    private boolean floating(int i,int d,int a,int b){
        if((i&0xffffffe0)==0xd53b4400){set(d,0,-1);return true;} // FPCR, default round-to-nearest
        if((i&0xfffffc00)==0x5ef1b800){ // ADDP Dd, Vn.2D
            lo[d]=lo[a]+hi[a];hi[d]=0;return true;
        }
        if((i&0xfffffc00)==0x5e61d800){wide(d,(double)lo[a]);return true;} // SCVTF D,D
        if((i&0xffe00000)==0x1f400000){ // FMADD / FMSUB D
            wide(d,fused((i&0x8000)==0?wide(a):-wide(a),wide(b),wide((i>>>10)&31)));return true;
        }
        if((i&0xfffffc00)==0x1e260000){set(d,lo[a],0xffffffffL);return true;} // FMOV W,S
        if((i&0xfffffc00)==0x1e270000){lo[d]=reg(a)&0xffffffffL;hi[d]=0;return true;}
        if((i&0xfffffc00)==0x1e204000){lo[d]=lo[a]&0xffffffffL;hi[d]=0;return true;}
        if((i&0xffe0fc1f)==0x1e602000 || (i&0xfffffc1f)==0x1e602008){
            compareFP(wide(a),(i&8)==0?wide(b):0.0);return true;
        }
        if((i&0xffe00c10)==0x1e600400){ // FCCMP
            if(cond((i>>>12)&15))compareFP(wide(a),wide(b));
            else{n=(i&8)!=0;z=(i&4)!=0;c=(i&2)!=0;v=(i&1)!=0;}
            return true;
        }
        if((i&0xffe00c00)==0x1e600c00){lo[d]=lo[cond((i>>>12)&15)?a:b];hi[d]=0;return true;}
        if((i&0x7ffefc00)==0x1e620000){ // SCVTF / UCVTF D, W or X
            long x=i<0?reg(a):(int)reg(a);
            double value=x;
            if((i&65536)!=0){
                if(i>=0)value=x&0xffffffffL;
                else if(x<0)value=(double)((x>>>1)|(x&1))*2;
            }
            wide(d,value);return true;
        }
        if((i&0x7ffefc00)==0x1e780000 || (i&0x7ffffc00)==0x1e700000){
            double value=wide(a);
            if((i&0x80000)==0)value=Math.floor(value);
            long result=i<0?(long)value:(int)value;
            if((i&65536)!=0){
                if(!(value>0))result=0;
                else if(i>=0)result=Math.min((long)value,0xffffffffL);
                else if(value>=0x1p64)result=-1;
                else if(value>=0x1p63)result=(long)(value-0x1p63)|Long.MIN_VALUE;
            }
            set(d,result,i<0?-1:0xffffffffL);return true;
        }
        switch(i&0xfffffc00){
            case 0x1e60c000:wide(d,Math.abs(wide(a)));return true;
            case 0x1e214000:lo[d]=(lo[a]^0x80000000L)&0xffffffffL;hi[d]=0;return true; // FNEG S
            case 0x1e614000:wide(d,-wide(a));return true;
            case 0x1e61c000:wide(d,Math.sqrt(wide(a)));return true;
            case 0x1e664000:{ // FRINTA
                double value=wide(a),absolute=Math.abs(value),base=Math.floor(absolute);
                wide(d,Math.copySign(absolute-base>=0.5?base+1:base,value));return true;
            }
            case 0x1e654000:wide(d,Math.floor(wide(a)));return true;
            case 0x1e64c000:wide(d,Math.ceil(wide(a)));return true;
            case 0x1e65c000:wide(d,wide(a)<0?Math.ceil(wide(a)):Math.floor(wide(a)));return true;
            case 0x1e67c000:case 0x1e674000:wide(d,Math.rint(wide(a)));return true;
        }
        switch(i&0xffe0fc00){
            case 0x1e603800:wide(d,wide(a)-wide(b));return true;
            case 0x1e601800:wide(d,wide(a)/wide(b));return true;
            case 0x1e608800:wide(d,-(wide(a)*wide(b)));return true;
            case 0x1e604800:wide(d,Math.max(wide(a),wide(b)));return true;
            case 0x1e605800:wide(d,Math.min(wide(a),wide(b)));return true;
            case 0x1e606800:numberExtreme(d,a,b,true);return true;
            case 0x1e607800:numberExtreme(d,a,b,false);return true;
        }
        if((i&0xfffffc00)==0x9e660000){set(d,lo[a],-1);return true;} // FMOV X,D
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
        boolean signedByte=!vector && size<=1 && op>=2;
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
        else if(signedByte)set(d,sx(mem.read(addr,bytes),bytes*8),op==3?0xffffffffL:-1);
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
    private static long lanes32(long left,long right,int op){
        long out=0;
        for(int shift=0;shift<=32;shift+=32){
            long x=(left>>>shift)&0xffffffffL,y=(right>>>shift)&0xffffffffL;
            long lane;
            switch(op){
                case 0x0ea08400:lane=x+y;break;
                case 0x2ea08400:lane=x-y;break;
                case 0x2ea08c00:lane=x==y?-1:0;break;
                case 0x2ea03400:lane=x>y?-1:0;break;
                case 0x2ea06400:lane=Math.max(x,y);break;
                case 0x2ea06c00:lane=Math.min(x,y);break;
                default:throw new Fault("Invalid vector operation");
            }
            out|=(lane&0xffffffffL)<<shift;
        }
        return out;
    }
    // Structure loads and stores. The element order is independent of the host byte order.
    private void structure(int i,int d,int a,int b){
        boolean post=(i&0x800000)!=0,load=(i&0x400000)!=0;
        int width=(i&0x40000000)!=0?16:8,bytes=1<<(i>>>10&3);
        int repeats=1,fields=1;
        switch(i>>>12&15){
            case 0:fields=4;break;
            case 2:repeats=4;break;
            case 4:fields=3;break;
            case 6:repeats=3;break;
            case 7:break;
            case 8:fields=2;break;
            case 10:repeats=2;break;
            default:throw new Fault("Invalid vector structure operation");
        }
        Fault.check((post || b==0) && (fields==1 || bytes<width),"Invalid vector structure arrangement");
        int total=width*fields*repeats;
        long address=x[a],delta=b==31?total:x[b];
        mem.require(address,total,load?Memory.R:Memory.W);
        if(load)for(int k=0;k<fields*repeats;k++)lo[d+k&31]=hi[d+k&31]=0;
        for(int r=0;r<repeats;r++)for(int e=0;e<width;e+=bytes)for(int s=0;s<fields;s++){
            int index=(d+r+s)&31;
            long[] half=e<8?lo:hi;
            int shift=(e&7)*8;
            if(load)half[index]|=mem.read(address,bytes)<<shift;
            else mem.write(address,bytes,half[index]>>>shift);
            address+=bytes;
        }
        if(post)x[a]+=delta;
    }
    private boolean vector(int i,int d,int a,int b){
        boolean q=(i&0x40000000)!=0;
        int op=i&0xbfe0fc00;
        long l=lo[a],h=hi[a],r=lo[b],t=hi[b];
        switch(op){
            case 0x0e201c00:lo[d]=l&r;hi[d]=q?h&t:0;return true; // AND
            case 0x0e601c00:lo[d]=l&~r;hi[d]=q?h&~t:0;return true; // BIC
            case 0x2e201c00:lo[d]=l^r;hi[d]=q?h^t:0;return true; // EOR
            case 0x2e601c00:lo[d]=(lo[d]&l)|(~lo[d]&r);hi[d]=q?(hi[d]&h)|(~hi[d]&t):0;return true; // BSL
            case 0x2ee01c00:lo[d]=(lo[d]&r)|(l&~r);hi[d]=q?(hi[d]&t)|(h&~t):0;return true; // BIF
            case 0x0ea01c00:lo[d]=l|r;hi[d]=q?h|t:0;return true; // ORR
            case 0x2ea01c00:lo[d]=(lo[d]&~r)|(l&r);hi[d]=q?(hi[d]&~t)|(h&t):0;return true; // BIT
            case 0x2ee08c00:if(!q)return false;lo[d]=l==r?-1:0;hi[d]=h==t?-1:0;return true;
            case 0x0e801800: // UZP1 S
                lo[d]=(l&0xffffffffL)|((q?h:r)<<32);
                hi[d]=q?(r&0xffffffffL)|(t<<32):0;return true;
            case 0x0ea08400:case 0x2ea08400:case 0x2ea08c00:case 0x2ea03400:
            case 0x2ea06400:case 0x2ea06c00:
                lo[d]=lanes32(l,r,op);hi[d]=q?lanes32(h,t,op):0;return true;
        }
        if((i&0xbfffe000)==0x0d400000){ // LD1 byte lane
            int shift=(i>>>10&7)*8;
            long value=((q?hi[d]:lo[d])&~(255L<<shift)) | (mem.read(x[a],1)<<shift);
            if(q)hi[d]=value;else lo[d]=value;return true;
        }
        switch(i&0xbffffc00){
            case 0x0d408400: // LD1 D lane
                if(q)hi[d]=mem.read(x[a],8);else lo[d]=mem.read(x[a],8);return true;
            case 0x0d408000:case 0x0d409000:{ // LD1 S lane
                int offset=(i&4096)==0?0:32;
                long result=((q?hi[d]:lo[d])&~(0xffffffffL<<offset))|(mem.read(x[a],4)<<offset);
                if(q)hi[d]=result;else lo[d]=result;
                return true;
            }
            case 0x0ea00800:lo[d]=Long.rotateLeft(l,32);hi[d]=q?Long.rotateLeft(h,32):0;return true; // REV64 S
            case 0x2e205800:lo[d]=~l;hi[d]=q?~h:0;return true;
            case 0x2ee0f800:if(!q)return false;lo[d]=l^Long.MIN_VALUE;hi[d]=h^Long.MIN_VALUE;return true;
            case 0x0eb1b800:if(!q)return false; // ADDV S
                lo[d]=(l+(l>>>32)+h+(h>>>32))&0xffffffffL;hi[d]=0;return true;
            case 0x2eb0a800:case 0x2eb1a800:{ // UMAXV / UMINV S
                if(!q)return false;
                long u=l&0xffffffffL,v=l>>>32,w=h&0xffffffffL,z=h>>>32;
                lo[d]=(i&65536)==0?Math.max(Math.max(u,v),Math.max(w,z)):Math.min(Math.min(u,v),Math.min(w,z));
                hi[d]=0;return true;
            }
            case 0x0f20a400:{long value=q?h:l;lo[d]=(int)value;hi[d]=value>>32;return true;}
        }
        if((i&0xffe0fc00)==0x4e001c00 && (b&15)!=0){ // INS from general register
            int width=Integer.lowestOneBit(b)*8,index=(b>>>1)&~(width/8-1);
            int shift=(index&7)*8;
            long m=ones(width)<<shift;
            long v=(((index&8)==0?lo[d]:hi[d])&~m)|((reg(a)<<shift)&m);
            if((index&8)==0)lo[d]=v;else hi[d]=v;
            return true;
        }
        if((i&0xfffffc00)==0x6e180400){hi[d]=lo[a];return true;}
        if((i&0xffe0fc00)==0x6e004000){lo[d]=h;hi[d]=r;return true;}
        return false;
    }
    @Override void step(){step(mem.instruction(pc));}
    void step(int i){
        long here=pc;pc+=4;counts.ticks++;
        int d=i&31,a=(i>>>5)&31,b=(i>>>16)&31, bits=i<0?64:32;
        long mask=ones(bits),sign=1L<<(bits-1);
        if(i==0xd503201f)return;
        // Virtual monotonic clock, one tick per interpreted instruction. No host time.
        if((i&0xffffffe0)==0xd53be040){set(d,counts.ticks,-1);return;} // CNTVCT_EL0
        if((i&0xffffffe0)==0xd53be000){set(d,1000000,-1);return;} // CNTFRQ_EL0
        if((i&0x7fffe000)==0x5ac00000){ // RBIT, REV16, REV32, REV, CLZ, CLS
            long x=reg(a),value;
            switch((i>>>10)&7){
                case 0:value=bits==32?Integer.reverse((int)x):Long.reverse(x);break;
                case 1:value=(x&0x00ff00ff00ff00ffL)<<8 | (x>>>8&0x00ff00ff00ff00ffL);break;
                case 2:value=Long.rotateLeft(Long.reverseBytes(x),32);break;
                case 3:Fault.check(bits==64,"Invalid REV size");value=Long.reverseBytes(x);break;
                case 4:value=bits==32?Integer.numberOfLeadingZeros((int)x):Long.numberOfLeadingZeros(x);break;
                case 5:value=(bits==32?Integer.numberOfLeadingZeros((int)x^((int)x>>31)):
                    Long.numberOfLeadingZeros(x^(x>>63)))-1;break;
                default:throw new Fault("Invalid one-source operation");
            }
            set(d,value,mask);return;
        }
        // DMB ISH/SY. Guest memory accesses are already sequential on the sole interpreter worker.
        if(i==0xd5033bbf || i==0xd5033fbf)return;
        if((i&0x3fe00410)==0x3a400000){ // CCMN / CCMP, register or imm5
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
        if((i&0x7fa00000)==0x13800000){ // EXTR, including ROR immediate
            int r=(i>>>10)&63;
            Fault.check(r<bits && ((i>>>22)&1)==(i>>>31),"Invalid extract");
            set(d,r==0?reg(b):((reg(b)&mask)>>>r)|(reg(a)<<(bits-r)),mask);return;
        }
        if((i&0xff600000)==0x9b200000){ // SMADDL / UMADDL and subtract forms
            boolean uns=(i&0x800000)!=0;
            long left=uns?reg(a)&0xffffffffL:(int)reg(a);
            long right=uns?reg(b)&0xffffffffL:(int)reg(b);
            long addend=reg((i>>>10)&31),mul=left*right;
            set(d,(i&0x8000)!=0?addend-mul:addend+mul,-1);return;
        }
        if((i&0xff60fc00)==0x9b407c00){ // UMULH and SMULH using unsigned 32-bit limbs
            long l=reg(a)&0xffffffffL,h=reg(a)>>>32,r=reg(b)&0xffffffffL,t=reg(b)>>>32;
            long cross=h*r+((l*r)>>>32);
            long upper=h*t+(cross>>>32)+(((cross&0xffffffffL)+l*t)>>>32);
            if((i&0x800000)==0)upper-=((reg(a)>>63)&reg(b))+((reg(b)>>63)&reg(a));
            set(d,upper,-1);return;
        }
        if((i&0x7fe0fc00)==0x1ac00800){ // UDIV
            long den=reg(b)&mask;
            set(d,den==0?0:Long.divideUnsigned(reg(a)&mask,den),mask);return;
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
        // Guest CPUs are interleaved at instruction boundaries by one host worker.
        if((i&0x7fe0e000)==0x1ac04000){crc(i,d,a,b);return;} // CRC32 / CRC32C
        if((i&0xbfe0fc00)==0x0ee0e000){multiplyPolynomial(d,a,b,(i&0x40000000)!=0);return;}
        boolean unscaledLoad=(i&0x3fe00c00)==0x19400000;
        boolean unscaledStore=(i&0x3fe00c00)==0x19000000;
        if(unscaledLoad || unscaledStore || (i&0x3ffffc00)==0x089ffc00){ // LDAPUR, STLUR, STLR
            int bytes=1<<(i>>>30);
            long addr=x[a]+(unscaledLoad||unscaledStore?sx(i>>>12,9):0);
            Fault.check((addr&(bytes-1))==0,"Unaligned atomic address");
            if(unscaledLoad)counts.rcpc++;
            transfer(d,addr,bytes,unscaledLoad);return;
        }
        boolean rcpc=(i&0x3ffffc00)==0x38bfc000;
        if(rcpc || (i&0x3ffffc00)==0x08dffc00){ // LDAPR / LDAR, all four sizes
            if(rcpc)counts.rcpc++;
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
        if((i&0x3f000000)==0x1c000000){ // LDR S/D/Q literal
            int op=i>>>30;
            Fault.check(op!=3,"Invalid FP literal load");
            long addr=here+4*sx(i>>>5,19);
            lo[d]=mem.read(addr,op==0?4:8);
            hi[d]=op==2?mem.read(addr+8,8):0;return;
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
        if((i&0xfe400000)==0x68400000){ // LDPSW
            int second=(i>>>10)&31,kind=(i>>>23)&3;
            Fault.check(kind!=0 && second!=d,"Invalid LDPSW");
            long off=sx(i>>>15,7)*4,addr=x[a]+(kind==1?0:off);
            set(d,(int)mem.read(addr,4),-1);
            set(second,(int)mem.read(addr+4,4),-1);
            if(kind==1||kind==3)x[a]+=off;
            return;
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
        if((i&0x9ff80c00)==0x0f000400 && (i>>>12&15)!=15){
            // Advanced SIMD modified immediates: MOVI, MVNI and ORR/BIC.
            int mode=i>>>12&15,imm=(i>>>5&31)|(i>>>11&224);
            boolean inverse=(i&0x20000000)!=0,q=(i&0x40000000)!=0;
            long lanes;
            if(mode==14){
                lanes=0;
                if(!inverse)lanes=imm*0x0101010101010101L;
                else for(int k=0;k<8;k++)if((imm&(1<<k))!=0)lanes|=255L<<(8*k);
            }else{
                if(mode<8)lanes=(imm*0x100000001L)<<((mode>>>1)*8);
                else if(mode<12)lanes=(imm*0x1000100010001L)<<((mode&2)*4);
                else{
                    int shift=mode==12?8:16;
                    lanes=(((long)imm<<shift)|ones(shift))*0x100000001L;
                }
                if(inverse)lanes=~lanes;
            }
            if(mode<12 && (mode&1)!=0){
                lo[d]=inverse?lo[d]&lanes:lo[d]|lanes;
                hi[d]=!q?0:inverse?hi[d]&lanes:hi[d]|lanes;
            }else{lo[d]=lanes;hi[d]=q?lanes:0;}
            return;
        }
        if((i&0xbfe0fc00)==0x0e000c00){ // DUP general
            int width=(i>>>16)&31;
            Fault.check(width==1||width==2||width==4||width==8,"Invalid DUP width");
            long lanes=reg(a)&ones(width*8);
            for(int n=width*8;n<64;n*=2)lanes|=lanes<<n;
            Fault.check(width!=8 || (i&0x40000000)!=0,"Invalid DUP arrangement");
            lo[d]=lanes;hi[d]=(i&0x40000000)==0?0:lanes;return;
        }
        if((i&0xbffffc00)==0x0e205800){ // CNT .8B / .16B
            long first=0,second=0;
            for(int k=0;k<64;k+=8){
                first|=(long)Long.bitCount((lo[a]>>>k)&255)<<k;
                if((i&0x40000000)!=0)second|=(long)Long.bitCount((hi[a]>>>k)&255)<<k;
            }
            lo[d]=first;hi[d]=second;return;
        }
        if((i&0xbffffc00)==0x2e303800){ // UADDLV H, .8B / .16B
            long sum=0;
            for(int k=0;k<64;k+=8){
                sum+=(lo[a]>>>k)&255;
                if((i&0x40000000)!=0)sum+=(hi[a]>>>k)&255;
            }
            lo[d]=sum;hi[d]=0;return;
        }
        if((i&0xbf200000)==0x0c000000){structure(i,d,a,b);return;}
        if(vector(i,d,a,b) || floating(i,d,a,b))return;
        if((i&0x9e000000)==0x0e000000 && AdvSimd.apply(i,d,a,b,lo,hi))return;
        throw new Fault("Unsupported A64 instruction 0x"+Integer.toHexString(i));
    }
}
