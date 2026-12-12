package dev.windeck.mac;

import java.io.ByteArrayOutputStream;
import java.util.*;
import static dev.windeck.mac.Fault.check;

final class Darwin {
    final ByteArrayOutputStream out=new ByteArrayOutputStream(),err=new ByteArrayOutputStream();
    final Memory mem;
    final Cocoa cocoa;
    final Map<String,Integer> usage=new LinkedHashMap<>();
    boolean exited;
    int status,calls;
    byte[] input=new byte[0];
    private int offset;
    private boolean eof;
    private String wideInput;
    private int widePosition;
    private final java.nio.ByteBuffer global;
    private int copied;
    private static final int MAX_OUTPUT=65536;
    private static final List<String> FUNCTIONS=Arrays.asList("_getwchar","_putwchar","_wcwidth","_optarg","_freopen","_warn","_read","_open","_close","_strchr","_dprintf",
        "_getchar","_feof","_fprintf","_strtol","_getopt","_optind","_errx","___stdinp","___stderrp","_puts","_putchar","_write","_exit",
        "dyld_stub_binder","___stack_chk_guard","___stack_chk_fail","_setlocale","_setprogname","_printf","_fflush","_ferror","_err","___stdoutp",
        "_strlen","_strcmp","_memcpy","_memset","_objc_alloc","_objc_allocateClassPair","_objc_registerClassPair","_class_addMethod",
        "_objc_getClass","_sel_registerName","_objc_msgSend","_objc_release");
    Darwin(MachO m,Runner.Window window){
        mem=m.mem;
        Memory.Region globals=mem.map(MachO.GLOBALS,4096,Memory.R);
        global=java.nio.ByteBuffer.wrap(globals.data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(MachO.GLOBALS+16).put((byte)'C').putLong(32,java.util.concurrent.ThreadLocalRandom.current().nextLong())
            .putLong(64,MachO.GLOBALS+80).putLong(72,MachO.GLOBALS+96).putInt(104,1);
        for(String lib:m.libs)
            check(lib.equals("/usr/lib/libSystem.B.dylib") || lib.equals("/usr/lib/libobjc.A.dylib")
                // A dependency without any bindings needs no C++ runtime symbols.
                || (lib.equals("/usr/lib/libc++.1.dylib") && m.imports.isEmpty())
                || lib.equals(MachO.KIT) || lib.equals(MachO.FOUNDATION) || lib.equals(MachO.CF),
                "Unsupported library: "+lib);
        for(String name:m.imports.values())
            check(name.startsWith(MachO.CLASS) || name.equals(MachO.CONSTANT) ||
                FUNCTIONS.contains(name),"Unsupported import: "+name);
        cocoa=new Cocoa(m,window);
    }
    private int length(long n) {
        check(n>=0 && n<=MAX_OUTPUT && copied+n<=1024*1024,"Copy limit exceeded");
        copied+=n;return (int)n;
    }
    private int emit(long fd,byte[] data) {
        check(fd==1 || fd==2,"Only stdout and stderr are available");
        check(data.length<=MAX_OUTPUT-out.size()-err.size(),"Output limit exceeded");
        (fd==1?out:err).write(data,0,data.length);return data.length;
    }
    private long write(long fd,long buf,long count) {
        return emit(fd,mem.bytes(buf,length(count)));
    }
    private static int compare(byte[] a,byte[] b) {
        for(int i=0;i<Math.min(a.length,b.length);i++)
            if(a[i]!=b[i])return (a[i]&255)-(b[i]&255);
        return Integer.compare(a.length,b.length);
    }
    private void countCall(String name){
        check(++calls<=4096,"API call limit exceeded");
        usage.put(name,usage.getOrDefault(name,0)+1);
    }
    void syscall(Arm64 cpu) {
        long id=cpu.syscallId();
        countCall(id==1?"sys_exit":id==4?"sys_write":"unsupported_syscall");
        if(id==1){exited=true;status=(int)cpu.arg(0);}
        else if(id==4){
            long fd=cpu.arg(0);
            if(fd!=1 && fd!=2)cpu.sysret(9,true);
            else cpu.sysret(write(fd,cpu.arg(1),cpu.arg(2)),false);
        }else throw new Fault("Unsupported Darwin syscall "+id);
    }
    // Decimal subset. Only the end pointer is writable, never a host address.
    private long decimal(long addr,long end,long base){
        check((int)base==10,"Unsupported strtol base");
        byte[] bytes=mem.string(addr);
        int i=0;
        while(i<bytes.length && (bytes[i]==32 || (bytes[i]>=9 && bytes[i]<=13)))i++;
        boolean negative=i<bytes.length && bytes[i]=='-';
        if(negative || (i<bytes.length && bytes[i]=='+'))i++;
        int first=i;
        long value=0;
        while(i<bytes.length && bytes[i]>='0' && bytes[i]<='9'){
            int digit=bytes[i++]-'0';
            if(value<(Long.MIN_VALUE+digit)/10)value=Long.MIN_VALUE;
            else value=value*10-digit;
        }
        if(end!=0)mem.write(end,8,addr+(first==i?0:i));
        return negative?value:value==Long.MIN_VALUE?Long.MAX_VALUE:-value;
    }
    private long readInput(long fd,long dest,long count){
        if(fd!=0)return -1;
        int n=Math.min(length(count),input.length-offset);
        if(n>0)mem.put(dest,Arrays.copyOfRange(input,offset,offset+n));
        offset+=n;
        return n;
    }
    private long wideRead(){
        if(wideInput==null){
            try{
                wideInput=java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(input,offset,input.length-offset)).toString();
            }catch(java.nio.charset.CharacterCodingException e){throw new Fault("Invalid UTF-8 standard input");}
            offset=input.length;
        }
        if(widePosition==wideInput.length()){eof=true;return -1;}
        int code=wideInput.codePointAt(widePosition);
        widePosition+=Character.charCount(code);return code;
    }
    // Limited column-width model for UTF-8 filters. No terminal or locale access.
    private int columns(int cp){
        if(cp==0)return 0;
        if(!Character.isValidCodePoint(cp) || Character.isISOControl(cp))return -1;
        int t=Character.getType(cp);
        if(t==Character.NON_SPACING_MARK || t==Character.ENCLOSING_MARK || t==Character.FORMAT)return 0;
        if((cp>=0x1100 && cp<=0x115f) || (cp>=0x2e80 && cp<=0xa4cf && cp!=0x303f) ||
           (cp>=0xac00 && cp<=0xd7a3) || (cp>=0xf900 && cp<=0xfaff) || (cp>=0xff01 && cp<=0xff60) ||
           (cp>=0x1f300 && cp<=0x1faff) || (cp>=0x20000 && cp<=0x3fffd))return 2;
        return 1;
    }
    private long option(long argc,long argv,long spec){
        String options=mem.utf8(spec);
        check((options.isEmpty() || options.equals("t:") || options.equals("at:")) && argc>=1 && argc<=64,
            "Unsupported getopt request");
        int k=global.getInt(104);
        global.putLong(112,0);
        if(k>=argc)return -1;
        long address=mem.read(argv+8L*k,8);
        String opt=mem.utf8(address);
        if(opt.length()<2 || !opt.startsWith("-"))return -1;
        global.putInt(104,++k);
        if(opt.equals("--"))return -1;
        if(opt.equals("-a") && options.contains("a"))return 'a';
        if(opt.startsWith("-t") && options.contains("t:")){
            if(opt.length()>2)global.putLong(112,address+2);
            else if(k<argc){global.putLong(112,mem.read(argv+8L*k,8));global.putInt(104,k+1);}
            else return '?';
            return 't';
        }
        return '?';
    }
    private String progname="";
    void call(Cpu cpu,String name) {
        long a=cpu.arg(0),b=cpu.arg(1),c=cpu.arg(2),val;
        countCall(name.equals("_objc_msgSend")?cocoa.describe(a,b):name);
        switch(name){
            case "_exit":exited=true;status=(int)a;return;
            case "_write":val=write(a,b,c);break;
            case "_read":val=readInput(a,b,c);break;
            case "_open":case "_close":val=-1;break; // No host namespace is available.
            case "_getchar":
                eof=offset>=input.length;val=eof?-1:input[offset++]&255;break;
            case "_feof":
                check(a==MachO.GLOBALS+80 || a==MachO.GLOBALS+16,"Invalid stream");
                val=a==MachO.GLOBALS+80 && eof?1:0;break;
            case "_strchr":{
                byte[] bytes=mem.string(a);int i=0;
                while(i<bytes.length && bytes[i]!=(byte)b)i++;
                val=i<bytes.length || (byte)b==0?a+i:0;break;
            }
            case "_strtol":val=decimal(a,b,c);break;
            case "_getopt":val=option(a,b,c);break;
            case "_getwchar":val=wideRead();break;
            case "_putwchar":{
                int cp=(int)a;
                check(Character.isValidCodePoint(cp) && (cp<0xd800 || cp>0xdfff),"Invalid wide character");
                emit(1,new String(Character.toChars(cp)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                val=cp;break;
            }
            case "_wcwidth":val=columns((int)a);break;
            case "_freopen":val=0;break; // No host pathname lookup
            case "_warn":
                emit(2,PrintFormat.render(cpu,1,mem.string(a),MAX_OUTPUT,null));
                emit(2,new byte[]{10});val=0;break;
            case "_dprintf":case "_fprintf":{
                if(name.equals("_fprintf")){
                    check(a==MachO.GLOBALS+16 || a==MachO.GLOBALS+96,"Invalid output stream");
                    a=a==MachO.GLOBALS+16?1:2;
                }
                val=emit(a,PrintFormat.render(cpu,2,mem.string(b),MAX_OUTPUT,null));break;
            }
            case "_setprogname":progname=mem.utf8(a);val=0;break;
            case "_setlocale":
                String locale=b==0?"":mem.utf8(b);
                val=(locale.isEmpty()||locale.equals("C"))?MachO.GLOBALS+8:0;break;
            case "___stack_chk_fail":throw new Fault("Guest stack check failed");
            case "_printf":val=emit(1,PrintFormat.render(cpu,1,mem.string(a),MAX_OUTPUT,null));break;
            case "_fflush":case "_ferror":
                check(a==MachO.GLOBALS+16 || a==MachO.GLOBALS+80 || a==MachO.GLOBALS+96 || (a==0 && name.equals("_fflush")),"Invalid stream");
                val=0;break;
            case "_errx":case "_err":
                if(!progname.isEmpty())emit(2,(progname+": ").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                emit(2,PrintFormat.render(cpu,2,mem.string(b),MAX_OUTPUT,null));
                emit(2,new byte[]{10});status=(int)a;exited=true;return;
            case "_putchar":emit(1,new byte[]{(byte)a});val=a&255;break;
            case "_puts":emit(1,mem.string(a));emit(1,new byte[]{10});val=0;break;
            case "_strlen":val=mem.string(a).length;break;
            case "_strcmp":val=compare(mem.string(a),mem.string(b));break;
            case "_memcpy":mem.put(a,mem.bytes(b,length(c)));val=a;break;
            case "_memset":byte[] fill=new byte[length(c)];Arrays.fill(fill,(byte)b);mem.put(a,fill);val=a;break;
            case "_objc_release":cocoa.release(a);val=0;break;
            case "_objc_alloc":val=cocoa.allocate(a);break;
            case "_objc_allocateClassPair":val=cocoa.allocateClass(a,b,c);break;
            case "_class_addMethod":val=cocoa.addMethod(a,b,c,cpu.arg(3));break;
            case "_objc_registerClassPair":cocoa.register(a);val=0;break;
            case "_objc_getClass":val=cocoa.lookup(a);break;
            case "_sel_registerName":val=cocoa.selector(a);break;
            case "_objc_msgSend":val=cocoa.send(cpu);break;
            default:throw new Fault("Unsupported import: "+name);
        }
        if(cocoa.documents.pending==null)cpu.returned(val);
    }
}
