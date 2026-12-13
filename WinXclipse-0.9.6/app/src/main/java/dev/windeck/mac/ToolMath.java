package dev.windeck.mac;

import java.math.BigDecimal;
import java.math.MathContext;

/**
 * Binary64 libm subset for the isolated Darwin utility ABI. Integer/pointer arguments
 * are numbered independently of floating arguments. No host FENV or symbol calls.
 * Series and recurrence references are listed in docs/RESEARCH-08.zh-CN.md.
 */
final class ToolMath {
    private static final double LN_2=Math.log(2),ROOT_PI=Math.sqrt(Math.PI);
    private static final double EULER=0.57721566490153286061;
    private static final BigDecimal EPS=BigDecimal.ONE.scaleByPowerOfTen(-36);
    private int highPrecision=512,recurrences=1_000_000;
    private double cachedX=Double.NaN,j0,j1,y0,y1;

    boolean call(Arm64 cpu,String name){
        double x=cpu.fpArg(0),y=cpu.fpArg(1),z;
        switch(name){
            case "_sqrt":z=Math.sqrt(x);break;
            case "_trunc":z=x<0?Math.ceil(x):Math.floor(x);break;
            case "_sin":z=Math.sin(x);break;
            case "_cos":z=Math.cos(x);break;
            case "_tan":z=Math.tan(x);break;
            case "_asin":z=Math.asin(x);break;
            case "_acos":z=Math.acos(x);break;
            case "_atan":z=Math.atan(x);break;
            case "_atan2":z=Math.atan2(x,y);break;
            case "_sinh":z=Math.sinh(x);break;
            case "_cosh":z=Math.cosh(x);break;
            case "_tanh":z=Math.tanh(x);break;
            case "_pow":z=Math.pow(x,y);break;
            case "_hypot":z=Math.hypot(x,y);break;
            case "_cbrt":z=Math.cbrt(x);break;
            case "_fmod":z=x%y;break;
            case "_remainder":z=Math.IEEEremainder(x,y);break;
            case "_exp":z=Math.exp(x);break;
            case "_exp2":z=Math.pow(2,x);break;
            case "_expm1":z=Math.expm1(x);break;
            case "___exp10":z=Math.pow(10,x);break;
            case "_log":z=Math.log(x);break;
            case "_log10":z=Math.log10(x);break;
            case "_log1p":z=Math.log1p(x);break;
            case "_log2":z=Math.log(x)/Math.log(2);break;
            case "_fdim":z=Math.max(x-y,0);break;
            case "_nextafter":case "_nexttoward":z=Math.nextAfter(x,y);break;
            case "_acosh":
                z=x>0x1p28?Math.log(x)+LN_2:Math.log1p((x-1)+Math.sqrt((x-1)*(x+1)));
                if(x<1)z=Double.NaN;
                break;
            case "_asinh":{
                double a=Math.abs(x);
                z=Math.copySign(a>0x1p28?Math.log(a)+LN_2:Math.log1p(a+a*a/(1+Math.sqrt(1+a*a))),x);
                break;
            }
            case "_atanh":{
                double a=Math.abs(x);
                z=a>1?Double.NaN:Math.copySign(.5*Math.log1p(2*a/(1-a)),x);break;
            }
            case "_logb":z=logb(x);break;
            case "_frexp":{
                int exponent=x==0 || !Double.isFinite(x)?0:(int)logb(x)+1;
                cpu.mem.write(cpu.arg(0),4,exponent);
                z=Math.scalb(x,-exponent);break;
            }
            case "_modf":{
                double integer=x<0?Math.ceil(x):Math.floor(x);
                cpu.mem.write(cpu.arg(0),8,Double.doubleToRawLongBits(integer));
                z=Math.copySign(Double.isInfinite(x)?0:x-integer,x);break;
            }
            case "_ldexp":z=Math.scalb(x,(int)cpu.arg(0));break;
            case "_scalbln":z=Math.scalb(x,(int)Math.max(-2100,Math.min(2100,cpu.arg(0))));break;
            case "_scalb":
                if(Double.isInfinite(y))z=y>0?x*y:x/(-y);
                else z=y==Math.rint(y)?Math.scalb(x,(int)y):Double.NaN;
                break;
            case "_erf":case "_erfc":z=error(x,name.equals("_erfc"));break;
            case "_tgamma":z=gamma(x);break;
            case "_lgamma":case "_lgamma_r":
                z=logGamma(x);
                if(name.equals("_lgamma_r"))cpu.mem.write(cpu.arg(0),4,gammaSign(x));
                break;
            case "_j0":z=bessel(false,0,x);break;
            case "_j1":z=bessel(false,1,x);break;
            case "_jn":z=bessel(false,(int)cpu.arg(0),x);break;
            case "_y0":z=bessel(true,0,x);break;
            case "_y1":z=bessel(true,1,x);break;
            case "_yn":z=bessel(true,(int)cpu.arg(0),x);break;
            default:return false;
        }
        cpu.fpResult(z);return true;
    }

    private static double logb(double x){
        if(x==0)return Double.NEGATIVE_INFINITY;
        if(!Double.isFinite(x))return Math.abs(x);
        int e=Math.getExponent(x);
        return e<Double.MIN_EXPONENT?Math.getExponent(Math.scalb(x,54))-54:e;
    }

    // Regularized incomplete gamma at a=1/2. Compute the smaller tail directly.
    private static double error(double x,boolean complement){
        if(Double.isNaN(x))return x;
        double a=Math.abs(x),s=a*a,p,q;
        if(a>=28){p=1;q=0;}
        else if(s<=1.5){
            double term=1,sum=term;
            for(int k=1;k<=64;k++){
                term*=s/(k+.5);sum+=term;
                if(term<sum*0x1p-54)break;
            }
            p=(2/ROOT_PI)*a*Math.exp(-s)*sum;q=1-p;
        }else{
            double b=s+.5,c=1e300,d=1/b,h=d;
            for(int k=1;k<=200;k++){
                double numerator=-k*(k-.5);
                b+=2;d=1/(b+numerator*d);c=b+numerator/c;
                double factor=c*d;h*=factor;
                if(Math.abs(factor-1)<=0x1p-52)break;
            }
            q=Math.exp(-s)*(a*h/ROOT_PI);p=1-q;
        }
        return complement?(x<0?2-q:q):Math.copySign(p,x);
    }

    private static double sinPi(double x){
        double t=Math.IEEEremainder(x,2);
        if(Math.abs(t)>.5)t=Math.copySign(1-Math.abs(t),t);
        return Math.sin(Math.PI*t);
    }
    private static int gammaSign(double x){
        return (x<0 && sinPi(x)<0) || Double.doubleToRawLongBits(x)==Long.MIN_VALUE?-1:1;
    }
    // (-1)^k zeta(k)/k for k=2..18, to avoid cancellation near the two positive zeros.
    private static final double[] LOG_SERIES={
        .8224670334241132,-.40068563438653143,.27058080842778454,-.20738555102867398,
        .1695571769974082,-.1440498967688461,.12550966952474304,-.11133426586956469,
        .1000994575127818,-.09095401714582904,.083353840546109,-.0769325164113522,
        .07143294629536133,-.06666870588242046,.06250095514121304,-.058823978658684585,
        .055555767627403614
    };
    private static double logGamma(double x){
        if(Double.isNaN(x))return x;
        if(Double.isInfinite(x) || (x<=0 && x==Math.rint(x)))return Double.POSITIVE_INFINITY;
        if(x==1 || x==2)return 0;
        if(Math.abs(x-1)<=.125 || Math.abs(x-2)<=.125){
            double z=x<1.5?x-1:x-2,s=0;
            for(int k=LOG_SERIES.length-1;k>=0;k--)s=LOG_SERIES[k]+z*s;
            return z*(z*s-EULER)+(x<1.5?0:Math.log1p(z));
        }
        if(x<0 && x>-.5)return logGamma(x+1)-Math.log(-x);
        if(x<0)return Math.log(Math.PI)-Math.log(Math.abs(sinPi(x)))-logGamma(1-x);
        double correction=0;
        while(x<12){correction-=Math.log(x);x++;}
        double t=1/(x*x);
        double series=1./12+t*(-1./360+t*(1./1260+t*(-1./1680+t*(1./1188-t*691./360360))));
        return (x-.5)*Math.log(x)-x+.5*Math.log(2*Math.PI)+series/x+correction;
    }
    private static double gamma(double x){
        if(x==0)return 1/x;
        if(x<0 && x==Math.rint(x))return Double.NaN;
        if(x>=1 && x<=23 && x==Math.rint(x)){
            double value=1;
            for(int k=2;k<x;k++)value*=k;
            return value;
        }
        return gammaSign(x)*Math.exp(logGamma(x));
    }

    // Miller's backward recurrence is stable for J_n above the turning point.
    // Normalize with the larger of J0,J1, rescaling the target at the same time.
    double bessel(boolean second,int order,double argument){
        Fault.require(Math.abs((long)order)<=1024,Fault.Reason.NUMERIC,"Bessel order exceeds 1024");
        int n=Math.abs(order);
        if(Double.isNaN(argument) || (second && argument<0))return Double.NaN;
        double x=Math.abs(argument);
        int sign=(n&1)!=0 && ((order<0)^(!second && Double.doubleToRawLongBits(argument)<0))?-1:1;
        if(x==0)return sign*(second?Double.NEGATIVE_INFINITY:n==0?1.:0.);
        if(Double.isInfinite(x))return 0;
        if(x!=cachedX){
            if(x>=16){
                j0=asymptotic(x,0,false);y0=asymptotic(x,0,true);
                j1=asymptotic(x,1,false);y1=asymptotic(x,1,true);
            }else series(x);
            cachedX=x;
        }
        double prev=second?y0:j0,current=second?y1:j1;
        if(n==0)return sign*prev;
        if(n==1)return sign*current;
        boolean reverse=!second && n>x;
        recurrences-=reverse?n+128:n;
        Fault.require(recurrences>=0,Fault.Reason.NUMERIC,"Bessel recurrence budget exceeded");
        if(!reverse){
            for(int k=1;k<n;k++){
                if(Double.isInfinite(current))break;
                double next=(2*k/x)*current-prev;
                prev=current;current=next;
            }
            return sign*current;
        }
        if(x<1e-8)return sign*Math.exp(n*(Math.log(x)-LN_2)-logGamma(n+1));
        double upper=0,at=1,target=0;
        for(int k=n+128;k>0;k--){
            if(k==n)target=at;
            double lower=(2*k/x)*at-upper;
            upper=at;at=lower;
            if(Math.abs(at)>1e100){upper*=1e-100;at*=1e-100;target*=1e-100;}
        }
        return sign*target*(Math.abs(j0)>=Math.abs(j1)?j0/at:j1/upper);
    }

    // Y1 = -Y0'. Retain extra precision where the alternating sums cancel.
    private void series(double x){
        double common=Math.log(x)-LN_2+EULER;
        if(x<1e-8){
            j0=1;j1=x/2;y0=(2/Math.PI)*common;y1=-(2/Math.PI)/x;return;
        }
        double h0=0,h1=0;
        if(x<=4){
            double term=1,h=0;
            j0=1;j1=0;
            for(int k=1;k<=48;k++){
                h+=1./k;term*=(-x*x/4)/(k*k);
                j0+=term;j1-=term*k;h0+=h*term;h1+=h*term*k;
                if(Math.abs(term)<1e-23)break;
            }
        }else{
            Fault.require(--highPrecision>=0,Fault.Reason.NUMERIC,"Bessel series budget exceeded");
            MathContext mc=MathContext.DECIMAL128;
            BigDecimal arg=new BigDecimal(x),base=arg.multiply(arg).divide(BigDecimal.valueOf(-4),mc);
            BigDecimal sum=BigDecimal.ONE,slope=BigDecimal.ZERO,term=sum,h=slope,y=slope,dy=slope;
            for(int k=1;k<=64;k++){
                BigDecimal index=BigDecimal.valueOf(k);
                h=h.add(BigDecimal.ONE.divide(index,mc),mc);
                term=term.multiply(base,mc).divide(BigDecimal.valueOf(k*k),mc);
                BigDecimal ht=h.multiply(term,mc);
                sum=sum.add(term,mc);slope=slope.subtract(term.multiply(index,mc),mc);
                y=y.add(ht,mc);dy=dy.add(ht.multiply(index,mc),mc);
                if(term.abs().compareTo(EPS)<0)break;
            }
            j0=sum.doubleValue();j1=slope.doubleValue();h0=y.doubleValue();h1=dy.doubleValue();
        }
        j1*=2/x;
        y0=(2/Math.PI)*(common*j0-h0);
        y1=(2/Math.PI)*(common*j1+(2*h1-j0)/x);
    }
    private static double asymptotic(double x,int n,boolean second){
        double even=1,odd=0,term=1;
        for(int k=1;k<=48;k++){
            int m=2*k-1;
            double next=term*((4*n*n-m*m)/(8.*k))/x;
            if(Math.abs(next)>=Math.abs(term))break;
            term=next;
            double delta=(k&2)!=0?-term:term;
            if((k&1)==0)even+=delta;else odd+=delta;
            if(Math.abs(term)<1e-18)break;
        }
        // Form x-pi/4 without subtracting a small phase from a huge argument.
        double c=Math.cos(x),s=Math.sin(x),co=n==0?c+s:s-c,si=n==0?s-c:-c-s;
        return (second?si*even+co*odd:co*even-si*odd)/(ROOT_PI*Math.sqrt(x));
    }
}
