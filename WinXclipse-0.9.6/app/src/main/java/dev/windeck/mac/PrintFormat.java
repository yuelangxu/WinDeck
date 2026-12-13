package dev.windeck.mac;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.LongFunction;
import static dev.windeck.mac.Fault.check;

/** Bounded printf and NSString formatting. Never pass a guest format to a host formatter. */
final class PrintFormat {
    private final Cpu cpu;
    private final int limit;
    private final ByteArrayOutputStream output=new ByteArrayOutputStream();
    private int integer,fp,total;
    private long vaList;
    private PrintFormat(Cpu cpu,int fixed,int limit){
        this.cpu=cpu;
        this.limit=limit;
        // Darwin AArch64 anonymous arguments are on the stack. SysV has separate GP and SSE cursors.
        integer=cpu instanceof Arm64?8:fixed;
    }
    private void append(byte[] data,int pos,int length){
        check(length<=limit-output.size(),"Format output limit exceeded");
        output.write(data,pos,length);
    }
    private void append(byte[] bytes){append(bytes,0,bytes.length);}
    private void text(String s){append(s.getBytes(StandardCharsets.UTF_8));}
    private long next(){
        if(vaList==0)return cpu.arg(integer++);
        long value=cpu.mem.read(vaList,8);vaList+=8;return value;
    }
    private double floating(){
        return cpu instanceof Arm64?Double.longBitsToDouble(next()):GuestBackend.separateDouble(cpu,fp++);
    }
    static byte[] render(Cpu cpu,int fixed,byte[] fmt,int limit,LongFunction<String> object){
        PrintFormat f=new PrintFormat(cpu,fixed,limit);
        f.format(fmt,object);return f.output.toByteArray();
    }
    static byte[] renderVA(Cpu cpu,long arguments,byte[] fmt,int limit){
        check(cpu instanceof Arm64 && arguments!=0,"Invalid AArch64 va_list");
        PrintFormat f=new PrintFormat(cpu,0,limit);
        f.vaList=arguments;f.format(fmt,null);return f.output.toByteArray();
    }
    private void format(byte[] fmt,LongFunction<String> object){
        int begin=0;
        for(int i=0;i<fmt.length;i++){
            if(fmt[i]!='%')continue;
            append(fmt,begin,i-begin);
            check(++i<fmt.length,"Incomplete format");
            if(fmt[i]=='%'){text("%");begin=i+1;continue;}
            check(++total<=32,"Too many format arguments");
            int precision=-1,width=0;
            boolean zero=false,left=false;
            while(fmt[i]=='0' || fmt[i]=='-'){
                if(fmt[i]=='-')left=true;else zero=true;
                check(++i<fmt.length,"Incomplete format");
            }
            if(fmt[i]=='*'){
                width=(int)next();
                check(width>=-8192 && width<=8192,"Format width limit exceeded");
                if(width<0){left=true;width=-width;}
                check(++i<fmt.length,"Incomplete format");
            }else while(fmt[i]>='0' && fmt[i]<='9'){
                width=10*width+fmt[i]-'0';
                check(width<=8192 && ++i<fmt.length,"Invalid format width");
            }
            if(left)zero=false; // '-' and negative '*' widths override zero padding.
            if(fmt[i]=='.'){
                check(++i<fmt.length,"Incomplete format");
                if(fmt[i]=='*'){
                    precision=(int)next();
                    if(precision<0)precision=-1;
                    check(precision<=65536 && ++i<fmt.length,"Invalid format precision");
                }else{
                    precision=0;
                    while(fmt[i]>='0' && fmt[i]<='9'){
                        precision=10*precision+fmt[i]-'0';
                        check(precision<=65536 && ++i<fmt.length,"Invalid format precision");
                    }
                }
            }
            boolean wide=fmt[i]=='l'||fmt[i]=='z';
            if(wide){
                boolean longInt=fmt[i]=='l';
                check(++i<fmt.length,"Incomplete format");
                if(longInt && fmt[i]=='l')check(++i<fmt.length,"Incomplete format");
            }
            int spec=fmt[i];
            if(spec=='f'){
                check(width==0 && precision<=16,"Unsupported float width");
                double number=floating();
                check(Double.isFinite(number),"Non-finite formatting unsupported");
                text(String.format(Locale.ROOT,"%."+(precision<0?6:precision)+"f",number));
            }else{
                check((precision<0 || spec=='s') && (!wide || "diux".indexOf(spec)>=0),"Unsupported format modifier");
                long value=next();
                if(!wide && "diux".indexOf(spec)>=0)value=(int)value;
                if(width>0)check("sdiux".indexOf(spec)>=0,"Unsupported format width");
                byte[] rendered=null;
                switch(spec){
                    case 's':rendered=precision<0?cpu.mem.string(value):cpu.mem.boundedString(value,precision);break;
                    case 'c':append(new byte[]{(byte)value});break;
                    case 'i':case 'd':rendered=Long.toString(value).getBytes(StandardCharsets.US_ASCII);break;
                    case 'u':rendered=Long.toUnsignedString(wide?value:value&0xffffffffL).getBytes(StandardCharsets.US_ASCII);break;
                    case 'x':rendered=Long.toHexString(wide?value:value&0xffffffffL).getBytes(StandardCharsets.US_ASCII);break;
                    case '@':
                        check(object!=null,"Object format requires NSString");
                        text(value==0?"(null)":object.apply(value));break;
                    default:throw new Fault("Unsupported format specifier");
                }
                if(rendered!=null){
                    int pad=Math.max(0,width-rendered.length),from=0;
                    check(pad+rendered.length<=limit-output.size(),"Format output limit exceeded");
                    if(pad>0 && zero && spec!='s' && rendered.length>0 && rendered[0]=='-'){output.write('-');from++;}
                    if(!left)for(int k=0;k<pad;k++)output.write(zero && spec!='s'?'0':' ');
                    append(rendered,from,rendered.length-from);
                    if(left)for(int k=0;k<pad;k++)output.write(' ');
                }
            }
            begin=i+1;
        }
        append(fmt,begin,fmt.length-begin);
    }
}
