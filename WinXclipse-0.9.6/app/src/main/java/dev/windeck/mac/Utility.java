package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Additional Darwin services for the opt-in ARM64 CLI profile. All state belongs to this image. */
final class Utility {
    final GuestHeap heap;
    final ToolStreams io;
    final ToolTime time;
    final ToolEnvironment env;
    final Runner.Machine vm;
    final MachO image;
    final Darwin d;
    final Memory mem;
    // Per-image errno, UTC/rune storage and 64 opaque 128-byte stream slots.
    static final int STATE_SIZE=3*4096;
    static final long STATE=MachO.GLOBALS-STATE_SIZE;
    private final HashSet<Long> once=new HashSet<>(),busy=new HashSet<>();
    final GuestThreads threads;
    final GuestProcess process;
    final GuestZlib compression;
    private int depth;
    private final Deque<Long> exits=new ArrayDeque<>();
    Utility(Runner.Machine vm,Darwin d,MachO image,ByteBuffer global){
        this.vm=vm;this.d=d;this.image=image;mem=d.mem;
        mem.stringLimit=65536;
        heap=new GuestHeap(mem,vm.budget.allocationTraffic);io=new ToolStreams(d);
        mem.map(STATE,STATE_SIZE,Memory.R|Memory.W);time=new ToolTime(mem);
        process=new GuestProcess(this,global);
        compression=image.libs.contains(MachO.ZLIB)?new GuestZlib(this,global):null;
        threads=new GuestThreads(this);env=new ToolEnvironment(mem,global,io);
        for(int i=0;i<256;i++){
            int offset=256+60+4*i;
            global.putInt(offset,rune(i));
            global.putInt(offset+1024,i>='A' && i<='Z'?i+32:i);
            global.putInt(offset+2048,i>='a' && i<='z'?i-32:i);
        }
    }
    private static int rune(int i){
        if(i<0 || i>=128)return 0;
        boolean digit=i>='0' && i<='9',lower=i>='a' && i<='z',upper=i>='A' && i<='Z';
        int r=i<32 || i==127?0x200:0x40000;
        if(i>32 && i<127)r|=0x800|(digit?0x400:lower?0x1100:upper?0x8100:0x2000);
        if(digit || (i|32)>='a' && (i|32)<='f')r|=0x10000|(digit?i-48:(i|32)-87);
        if(i==32 || i>=9 && i<=13)r|=0x4000;
        if(i==32 || i==9)r|=0x20000;
        return r;
    }
    long invoke(Cpu parent,long fn,long a,long b){
        check(depth<8 && fn<MachO.THUNKS && (fn&3)==0,"Invalid utility callback");
        mem.fetch(fn,4);
        Cpu child=parent.callback(fn,a,b,0);
        depth++;
        try{
            vm.execute(child,false);
            check(!d.exited,"Exit during utility callback");
            return child.result();
        }finally{depth--;}
    }
    void release(){if(compression!=null)compression.release();}
    void finish(Cpu main){
        boolean exited=d.exited;
        d.exited=false;
        int count=0;
        while(!exits.isEmpty()){
            check(++count<=64,"Too many exit callbacks");
            invoke(main,exits.pop(),0,0);
        }
        d.exited=exited;
    }
    private long threadLocal(long desc){
        check(desc>=image.tlvDescriptors && desc-image.tlvDescriptors<image.tlvDescriptorSize &&
            (desc-image.tlvDescriptors)%24==0,"Invalid thread-local descriptor");
        long offset=mem.read(desc+16,8);
        check(offset>=0 && offset<image.tlvSize,"Invalid thread-local offset");
        return threads.tls()+offset;
    }
    private long duplicate(byte[] text){
        long ptr=heap.allocate(text.length+1,true);
        if(text.length>0)mem.put(ptr,text);return ptr;
    }
    // Heap sort bounds guest comparator calls even for inconsistent comparisons.
    private void sort(Cpu cpu,long base,long count,long width,long fn){
        check(count>=0 && count<=8192 && width>0 && width<=65536 && count*width<=262144,"Invalid sort size");
        if(count<2)return;
        mem.require(base,(int)(count*width),Memory.R|Memory.W);
        int size=(int)width;
        for(int root=(int)count/2-1;root>=0;root--)sift(cpu,base,root,(int)count,size,fn);
        for(int n=(int)count-1;n>0;n--){
            swap(base,base+n*width,size);
            sift(cpu,base,0,n,size,fn);
        }
    }
    private void swap(long x,long y,int size){
        byte[] temp=mem.bytes(x,d.length(size));
        mem.put(x,mem.bytes(y,d.length(size)));mem.put(y,temp);
    }
    private void sift(Cpu cpu,long base,int root,int n,int size,long fn){
        while(2*root+1<n){
            int child=2*root+1;
            long parent=base+root*size,p=base+child*size;
            if(child+1<n && (int)invoke(cpu,fn,p,p+size)<0){child++;p+=size;}
            if((int)invoke(cpu,fn,parent,p)>=0)return;
            swap(parent,p,size);root=child;
        }
    }
    // KMP keeps a long repetitive needle linear in the charged input sizes.
    private long search(long haystack,long length,long needle,long count){
        if(count==0)return haystack;
        int n=d.length(length),m=d.length(count);
        if(m>n)return 0;
        check(m<=65536,"Search pattern too long");
        byte[] src=mem.bytes(haystack,n),pattern=mem.bytes(needle,m);
        int[] prefix=new int[m];
        for(int i=1,j=0;i<m;i++){
            while(j!=0 && pattern[i]!=pattern[j])j=prefix[j-1];
            if(pattern[i]==pattern[j])j++;
            prefix[i]=j;
        }
        for(int i=0,j=0;i<n;i++){
            while(j!=0 && src[i]!=pattern[j])j=prefix[j-1];
            if(src[i]==pattern[j] && ++j==m)return haystack+i+1-m;
        }
        return 0;
    }
    private final ToolMath numbers=new ToolMath();
    boolean call(Cpu cpu,String name,long a,long b,long c){
        if(d.volume!=null && d.volume.call(this,cpu,name,a,b,c))return true;
        if(compression!=null && compression.call(cpu,name,a,b,c))return true;
        long val=0;
        switch(name){
            case "___assert_rtn":throw new Fault("Guest assertion failed");
            case "_abort":throw new Fault("Guest requested abort");
            case "_raise":throw new Fault("Guest signal delivery denied");
            case "_qsort":sort(cpu,a,b,c,cpu.arg(3));break;
            case "_malloc":val=heap.allocate(a,false);break;
            case "_calloc":
                check(a>=0 && b>=0 && (a==0 || b<=GuestHeap.CAPACITY/a),"Invalid calloc request");
                val=heap.allocate(a*b,true);break;
            case "_free":heap.free(a);break;
            case "_realloc":val=heap.resize(a,b);break;
            case "_strcpy":{
                byte[] source=mem.string(b);
                mem.put(a,Arrays.copyOf(source,d.length(source.length+1)));val=a;break;
            }
            case "_strdup":val=duplicate(mem.string(a));break;
            case "_atoi":val=(int)d.decimal(a,0,10);break;
            case "_bzero":if(b!=0)mem.put(a,new byte[d.length(b)]);break;
            case "_getenv":val=env.get(a);break;
            case "_setenv":val=env.change(a,b,(int)c,false);break;
            case "_unsetenv":val=env.change(a,0,0,true);break;
            case "__tlv_bootstrap":val=threadLocal(a);break;
            case "___error":val=threads.errno();break;
            case "___maskrune":val=rune((int)a)&b;break;
            case "_atexit":
                check(exits.size()<64,"Too many exit handlers");mem.fetch(a,4);exits.push(a);break;
            case "_pthread_once":
                if(!once.contains(a)){
                    check(once.size()<64 && busy.add(a),"Recursive or excessive pthread_once");
                    mem.read(a,8);
                    try{invoke(cpu,b,0,0);once.add(a);}finally{busy.remove(a);}
                }
                break;
            case "_pthread_key_create":val=threads.newKey(a,b);break;
            case "_pthread_getspecific":val=threads.get(a);break;
            case "_pthread_setspecific":threads.set(a,b);break;
            case "_pthread_self":val=threads.self();break;
            case "_pthread_create":val=threads.create(cpu,a,b,c,cpu.arg(3));break;
            case "_pthread_join":val=threads.join(cpu,a,b);break;
            case "_arc4random":val=RandomSource.next();break;
            case "___chkstk_darwin":{
                Arm64 arm=(Arm64)cpu;
                arm.checkStackProbe();val=a;break;
            }
            case "___memcpy_chk":
                check(c>=0 && Long.compareUnsigned(c,cpu.arg(3))<=0,"Checked copy exceeds buffer");
                if(c!=0)mem.put(a,mem.bytes(b,d.length(c)));val=a;break;
            case "_memset_pattern16":{
                if(c==0)break;
                int size=d.length(c);
                mem.require(a,size,Memory.W);
                byte[] pattern=mem.bytes(b,16),buffer=new byte[size];
                for(int i=0;i<size;i++)buffer[i]=pattern[i&15];
                mem.put(a,buffer);break;
            }
            case "_strcspn":case "_strspn":{
                byte[] text=mem.string(a),accept=mem.string(b);
                d.length(text.length+accept.length+2);
                boolean[] allowed=new boolean[256];
                for(byte ch:accept)allowed[ch&255]=true;
                boolean includes=name.equals("_strspn");
                int i=0;while(i<text.length && allowed[text[i]&255]==includes)i++;
                val=i;break;
            }
            case "_strrchr":{
                byte[] s=mem.string(a);
                if((byte)b==0)val=a+s.length;
                else for(int i=s.length-1;i>=0;i--)if(s[i]==(byte)b){val=a+i;break;}
                break;
            }
            case "_strncmp":{
                int n=d.length(c);
                for(int i=0;i<n;i++){
                    long l=mem.read(a+i,1),r=mem.read(b+i,1);
                    if(l!=r || l==0){val=l-r;break;}
                }
                break;
            }
            case "_strstr":val=search(a,mem.string(a).length,b,mem.string(b).length);break;
            case "_memmem":val=search(a,b,c,cpu.arg(3));break;
            case "_memchr":{
                int n=d.length(c);
                if(n>0){
                    byte[] data=mem.bytes(a,n);
                    for(int i=0;i<n;i++)if(data[i]==(byte)b){val=a+i;break;}
                }
                break;
            }
            case "_time":val=time.time(a);break;
            case "_gettimeofday":val=time.gettimeofday(a,b);break;
            case "_timegm":case "_mktime":val=time.toEpoch(a);break;
            case "_gmtime_r":case "_localtime_r":val=time.fromEpoch(a,b);break;
            case "_strptime":val=time.parse(a,b,c);break;
            case "_strftime":val=time.format(a,b,c,cpu.arg(3));break;
            case "_getcwd":
                if(a==0)val=duplicate(new byte[]{47});
                else if(b<2){io.error(34);val=0;}
                else{mem.put(a,new byte[]{47,0});val=a;}
                break;
            case "_access":val=io.access(a,(int)b);break;
            case "_lstat":case "_stat":val=io.stat(a,b,false);break;
            case "_fstat":val=io.stat(a,b,true);break;
            case "_open":
                val=d.mounted()==null?-1:d.mounted().open(mem.utf8(a),(int)b);
                if(val<0)io.error(d.mounted()==null?13:d.mounted().openError());break;
            case "_fopen$DARWIN_EXTSN":case "_fopen":val=io.open(a,b,false);break;
            case "_fdopen$DARWIN_EXTSN":case "_fdopen":val=io.open(a,b,true);break;
            case "_fclose":val=io.close(a);break;
            case "_fileno":val=io.fileno(a);break;
            case "_fseek":val=io.seek(a,b,(int)c);break;
            case "_ftell":val=io.tell(a);break;
            case "_rewind":io.seek(a,0,0);break;
            case "_fflush":if(a!=0)io.fileno(a);break;
            case "_ferror":io.fileno(a);break;
            case "_feof":val=io.eof(a);break;
            case "_clearerr":io.clear(a);break;
            case "_fgets":val=io.gets(a,(int)b,c);break;
            case "_fgetc":case "_getc":val=io.get(a);break;
            case "_fread":val=io.read(a,b,c,cpu.arg(3));break;
            case "_strerror":val=io.description((int)a);break;
            case "_perror":{
                if(a!=0 && mem.read(a,1)!=0){d.emit(2,mem.string(a));d.emit(2,new byte[]{58,32});}
                d.emit(2,mem.string(io.description((int)mem.read(threads.errno(),4))));
                d.emit(2,new byte[]{10});break;
            }
            case "_dirname":val=io.parent(a);break;
            case "_pathconf":
                if((int)b!=5){io.error(22);val=-1;} // Darwin _PC_PATH_MAX
                else val=io.canonical(a)==null?-1:1024;
                break;
            case "_realpath$DARWIN_EXTSN":case "_realpath":{
                String canonical=io.canonical(a);
                if(canonical==null)break;
                byte[] data=canonical.getBytes(StandardCharsets.US_ASCII);
                if(b==0)val=duplicate(data);
                else{mem.put(b,Arrays.copyOf(data,data.length+1));val=b;}
                break;
            }
            case "_vfprintf":{
                byte[] text=PrintFormat.renderVA(cpu,c,mem.string(b),65536);
                val=d.emit(io.output(a),text);break;
            }
            case "_snprintf":case "_vsnprintf":{
                check(b>=0,"Invalid format destination size");
                byte[] fmt=mem.string(c);
                byte[] out=name.equals("_snprintf")?PrintFormat.render(cpu,3,fmt,65536,null):
                    PrintFormat.renderVA(cpu,cpu.arg(3),fmt,65536);
                if(b>0){
                    int n=d.length(Math.min(b-1,out.length));
                    if(n>0)mem.put(a,out,n);
                    mem.write(a+n,1,0);
                }
                val=out.length;break;
            }
            case "_fputs":val=d.emit(io.output(b),mem.string(a));break;
            case "_fputc":d.emit(io.output(b),new byte[]{(byte)a});val=a&255;break;
            case "_fwrite":val=io.write(a,b,c,cpu.arg(3));break;
            default:
                if(process.call(cpu,name,a,b,c))return true;
                if(!numbers.call((Arm64)cpu,name))return false;
        }
        cpu.returned(val);return true;
    }

    private static final class RandomSource {
        private static final java.security.SecureRandom source=new java.security.SecureRandom();
        static long next(){return source.nextInt()&0xffffffffL;}
    }
}
