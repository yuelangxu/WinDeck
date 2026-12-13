package dev.windeck.mac;

/** Advanced SIMD integer instructions used by Apple Silicon tools. Never dispatch host machine code. */
final class AdvSimd {
    private AdvSimd(){}
    private static long mask(int bits){return -1L>>>(64-bits);}
    private static long signed(long x,int bits){return x<<(64-bits)>>(64-bits);}
    private static long dot(long add,long a,long b){
        long result=0;
        for(int base=0;base<64;base+=32){
            long sum=add>>>base;
            for(int i=base;i<base+32;i+=8)sum+=((a>>>i)&255)*((b>>>i)&255);
            result|=(sum&0xffffffffL)<<base;
        }
        return result;
    }
    private static long shift(long x,int n,int bits,boolean unsigned){
        if(n>=bits)return 0;
        if(n>=0)return x<<n;
        if(-n>=bits)return !unsigned && signed(x,bits)<0?-1:0;
        return unsigned?x>>>-n:signed(x,bits)>>-n;
    }
    private static long lanes(long dst,long a,long b,int bits,int op){
        long result=0,m=mask(bits);
        for(int k=0;k<64;k+=bits){
            long l=a>>>k&m,r=b>>>k&m,x;
            switch(op){
                case 0x0e208400:x=l+r;break;
                case 0x2e208400:x=l-r;break;
                case 0x0e209400:x=(dst>>>k)+l*r;break;
                case 0x2e209400:x=(dst>>>k)-l*r;break;
                case 0x0e204400:case 0x2e204400:x=shift(l,(byte)r,bits,op==0x2e204400);break;
                case 0x2e208c00:x=l==r?-1:0;break;
                case 0x0e208c00:x=(l&r)!=0?-1:0;break;
                case 0x2e203400:x=Long.compareUnsigned(l,r)>0?-1:0;break;
                case 0x0e203400:x=signed(l,bits)>signed(r,bits)?-1:0;break;
                case 0x0e206400:x=Math.max(signed(l,bits),signed(r,bits));break;
                case 0x0e206c00:x=Math.min(signed(l,bits),signed(r,bits));break;
                case 0x2e206400:x=Math.max(l,r);break;
                case 0x2e206c00:x=Math.min(l,r);break;
                default:throw new Fault("Invalid lane operation");
            }
            result|=(x&m)<<k;
        }
        return result;
    }
    private static long immediate(long input,int bits,int amount,boolean unsigned){
        long out=0,m=mask(bits);
        for(int k=0;k<64;k+=bits)out|=(shift(input>>>k&m,amount,bits,unsigned)&m)<<k;
        return out;
    }
    private static long narrow(long l,long h,int bits,int shift){
        long out=0,m=mask(bits);
        for(int k=0;k<64;k+=bits){
            long src=k<32?l:h;
            out|=(src>>>((2*k&63)+shift)&m)<<k;
        }
        return out;
    }
    private static long unzip(long l,long h,int bits,int odd){
        if(bits==64)return odd==0?l:h;
        long out=0,m=mask(bits);
        for(int k=0;k<64;k+=bits){
            long src=k<32?l:h;
            out|=(src>>>((2*k&63)+odd*bits)&m)<<k;
        }
        return out;
    }
    private static long widen(long half,int bits,int shift,int start,boolean unsigned){
        long out=0,m=mask(2*bits);
        for(int k=0;k<32;k+=bits){
            long x=(half>>>(start+k))&mask(bits);
            out|=(((unsigned?x:signed(x,bits))<<shift)&m)<<(2*k);
        }
        return out;
    }
    private static long zip(long a,long b,int bits,int offset){
        if(bits==64)return offset==0?a:b;
        long out=0,m=mask(bits);
        for(int k=0;k<32;k+=bits){
            out|=(a>>>(offset+k)&m)<<(2*k);
            out|=(b>>>(offset+k)&m)<<(2*k+bits);
        }
        return out;
    }
    private static long multiply(long l,long r,int bits,int start,boolean unsigned){
        long out=0,m=mask(bits);
        for(int k=0;k<32;k+=bits){
            long x=l>>>(start+k)&m,y=r>>>(start+k)&m;
            long product=unsigned?x*y:signed(x,bits)*signed(y,bits);
            out|=(product&mask(2*bits))<<(2*k);
        }
        return out;
    }
    static boolean apply(int i,int d,int a,int b,long[] lo,long[] hi){
        int bits=8<<((i>>>22)&3);
        boolean q=(i&0x40000000)!=0,u=(i&0x20000000)!=0;
        long l=lo[a],h=hi[a],r=lo[b],t=hi[b];
        if((i&0xbfe0fc00)==0x2e809400){ // UDOT: 4 unsigned byte products per word
            lo[d]=dot(lo[d],l,r);hi[d]=q?dot(hi[d],h,t):0;return true;
        }
        int op=i&0xbf20fc00;
        switch(op){
            case 0x0e209400:case 0x2e209400: // MLA and MLS
            case 0x0e206400:case 0x0e206c00:case 0x2e206400:case 0x2e206c00:
                if(bits==64)return false;
                return binary(lo,hi,d,l,h,r,t,q,bits,op);
            case 0x0e208400:case 0x2e208400:
            case 0x0e204400:case 0x2e204400:
            case 0x2e208c00:case 0x0e208c00:case 0x2e203400:case 0x0e203400:
                if(bits==64 && !q)return false;
                return binary(lo,hi,d,l,h,r,t,q,bits,op);
            case 0x0e20c000:case 0x2e20c000: // SMULL / UMULL, lower or upper
                if(bits==64)return false;
                lo[d]=multiply(q?h:l,q?t:r,bits,0,u);
                hi[d]=multiply(q?h:l,q?t:r,bits,32,u);return true;
            case 0x0e003800:case 0x0e007800:{ // ZIP1 / ZIP2
                if(bits==64 && !q)return false;
                boolean upper=(i&0x4000)!=0;
                long x=q&&upper?h:l,y=q&&upper?t:r;
                lo[d]=zip(x,y,bits,!q&&upper?32:0);hi[d]=q?zip(x,y,bits,32):0;return true;
            }
            case 0x0e001800:case 0x0e005800:{ // UZP1 / UZP2
                if(bits==64 && !q)return false;
                int odd=i>>>14&1;
                lo[d]=unzip(l,q?h:r,bits,odd);hi[d]=q?unzip(r,t,bits,odd):0;return true;
            }
        }
        if((i&0xbf3ffc00)==0x0e212800 && bits<64){ // XTN, XTN2
            long result=narrow(l,h,bits,0);
            if(q)hi[d]=result;else{lo[d]=result;hi[d]=0;}
            return true;
        }
        int imm=(i>>>16)&127,w=Integer.highestOneBit(imm);
        if(w<8)return false;
        switch(i&0xbf80fc00){
            case 0x0f00a400:case 0x2f00a400:{ // SSHLL/USHLL and upper variants
                if(w==64)return false;
                long src=q?h:l;
                lo[d]=widen(src,w,imm-w,0,u);hi[d]=widen(src,w,imm-w,32,u);return true;
            }
            case 0x0f008400:{ // SHRN, SHRN2
                if(w==64)return false;
                long result=narrow(l,h,w,2*w-imm);
                if(q)hi[d]=result;else{lo[d]=result;hi[d]=0;}
                return true;
            }
            case 0x0f000400:case 0x2f000400:case 0x0f005400:{ // SSHR, USHR, SHL
                if(w==64 && !q)return false;
                int shift=(i&0x4000)==0?imm-2*w:imm-w;
                lo[d]=immediate(l,w,shift,u);hi[d]=q?immediate(h,w,shift,u):0;return true;
            }
            default:return false;
        }
    }
    private static boolean binary(long[] lo,long[] hi,int d,long a,long b,long x,long y,boolean q,int w,int op){
        lo[d]=lanes(lo[d],a,x,w,op);hi[d]=q?lanes(hi[d],b,y,w,op):0;return true;
    }
}
