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
    private double floating(){
        return cpu instanceof X64?((X64)cpu).doubleArg(fp++):Double.longBitsToDouble(cpu.arg(integer++));
    }
    static byte[] render(Cpu cpu,int fixed,byte[] fmt,int limit,LongFunction<String> object){
        PrintFormat f=new PrintFormat(cpu,fixed,limit);
        f.format(fmt,object);return f.output.toByteArray();
    }
    private void format(byte[] fmt,LongFunction<String> object){
        int begin=0;
        for(int i=0;i<fmt.length;i++){
            if(fmt[i]!='%')continue;
            append(fmt,begin,i-begin);
            check(++i<fmt.length,"Incomplete format");
            if(fmt[i]=='%'){text("%");begin=i+1;continue;}
            check(++total<=32,"Too many format arguments");
            int precision=-1;
            if(fmt[i]=='.'){
                check(++i<fmt.length && fmt[i]>='0' && fmt[i]<='9',"Unsupported precision");
                precision=fmt[i]-'0';
                check(++i<fmt.length,"Incomplete format");
            }
            boolean wide=fmt[i]=='l'||fmt[i]=='z';
            if(wide){
                boolean longInt=fmt[i]=='l';
                check(++i<fmt.length,"Incomplete format");
                if(longInt && fmt[i]=='l')check(++i<fmt.length,"Incomplete format");
            }
            int spec=fmt[i];
            if(spec=='f'){
                double number=floating();
                check(Double.isFinite(number),"Non-finite formatting unsupported");
                text(String.format(Locale.ROOT,"%."+(precision<0?6:precision)+"f",number));
            }else{
                check(precision<0 && (!wide || "diux".indexOf(spec)>=0),"Unsupported format modifier");
                long value=cpu.arg(integer++);
                if(!wide && "diux".indexOf(spec)>=0)value=(int)value;
                switch(spec){
                    case 's':append(cpu.mem.string(value));break;
                    case 'c':append(new byte[]{(byte)value});break;
                    case 'i':case 'd':text(Long.toString(value));break;
                    case 'u':text(Long.toUnsignedString(wide?value:value&0xffffffffL));break;
                    case 'x':text(Long.toHexString(wide?value:value&0xffffffffL));break;
                    case '@':
                        check(object!=null,"Object format requires NSString");
                        text(value==0?"(null)":object.apply(value));break;
                    default:throw new Fault("Unsupported format specifier");
                }
            }
            begin=i+1;
        }
        append(fmt,begin,fmt.length-begin);
    }
}
