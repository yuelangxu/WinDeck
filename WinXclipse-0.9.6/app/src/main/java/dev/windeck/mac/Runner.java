package dev.windeck.mac;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Synchronous, one isolated VM per run. Call from a worker thread. */
public final class Runner {
    private Runner(){}
    public static final int MAX_FILE=Memory.MAX_IMAGE;
    public static final int STEPS=250000;
    public enum Arch { AUTO, ARM64, X86_64 }
    public interface Window {
        /** Return a zero-based button index. May block until a choice is made. */
        int choose(String title,String detail,List<String> buttons);
    }
    /** Optional extension for an NSAlert with an editable NSTextField. */
    public interface TextWindow extends Window {
        Answer edit(String title,String detail,List<String> buttons,String initial);
    }
    public static final class Answer {
        public final int choice;
        public final String text;
        public Answer(int choice,String text){this.choice=choice;this.text=text;}
    }
    public static final class Info {
        public final String arch,linking;
        public final long entry;
        public final List<String> imports,libraries;
        Info(MachO m) {
            arch=m.arch; linking=m.linking(); entry=m.entry;
            imports=Collections.unmodifiableList(new ArrayList<>(new LinkedHashSet<>(m.imports.values())));
            libraries=Collections.unmodifiableList(new ArrayList<>(m.libs));
        }
        public String toString(){return arch+" | "+linking+" | LC_MAIN 0x"+Long.toHexString(entry)+" | "+imports;}
    }
    public static final class Result {
        public final Info info;
        public final int exitCode,steps,calls,windows,events;
        public final byte[] stdout,stderr;
        /** Completed guest calls in first-use order. Counts exclude host UI work. */
        public final Map<String,Integer> apiUsage;
        Result(MachO m,Darwin d,int code,int steps,int events){
            this.events=events;
            info=new Info(m);exitCode=code&255;this.steps=steps;calls=d.calls;windows=d.cocoa.windows;
            apiUsage=Collections.unmodifiableMap(new LinkedHashMap<>(d.usage));
            stdout=d.out.toByteArray();stderr=d.err.toByteArray();
        }
        public String trace(){
            StringBuilder lines=new StringBuilder();
            for(Map.Entry<String,Integer> call:apiUsage.entrySet())
                lines.append(call.getValue()).append(" × ").append(call.getKey()).append("\n");
            return lines.toString();
        }
        public String summary(){
            return info.arch+" | "+info.linking+" | exit "+exitCode+" | "+steps+" instructions | "+calls+" API calls | "+windows+" dialogs"+(events>0?" | "+events+" events":"");
        }
    }
    public static byte[] read(InputStream in,int limit)throws IOException {
        check(limit>0 && limit<=MAX_FILE,"Invalid input limit");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] tmp=new byte[8192];
        for(int n;(n=in.read(tmp))!=-1;){
            check(n>0 && n<=limit-out.size(),"Input too large or stalled");
            out.write(tmp,0,n);
        }
        return out.toByteArray();
    }
    private static MachO prepare(byte[] file,Arch arch){
        MachO m=new MachO(file,arch==Arch.AUTO?0:arch==Arch.ARM64?MachO.ARM:MachO.INTEL);
        m.link();return m;
    }
    /** Mapping + import inventory only. Does not promise executable instruction/API coverage. */
    public static Info inspect(byte[] file,Arch arch){return new Info(prepare(file,arch));}
    public static Result run(byte[] file,Arch arch,String[] argv,Window window){
        return run(file,arch,argv,window,STEPS);
    }
    /** Run a CLI with an isolated, immutable snapshot of stdin. No path resolution. */
    public static Result runInput(byte[] file,Arch arch,String[] argv,byte[] input){
        check(input!=null && input.length<=DocumentRequest.MAX_BYTES,"Invalid stdin length");
        Machine machine=new Machine(file,arch,argv,null,STEPS);
        machine.d.input=input.clone();
        machine.execute(machine.main,true);
        check(!machine.d.cocoa.running,"Non-modal window requires Runner.open");
        return machine.result(0);
    }
    /** Pump a non-modal application up to the first frame or program exit. */
    public static Session open(byte[] file,Arch arch,String[] argv){
        return open(file,arch,argv,null);
    }
    /** Optional 0.2-compatible modal host, for launchers accepting both kinds of program. */
    public static Session open(byte[] file,Arch arch,String[] argv,Window modal){
        return new Session(new Machine(file,arch,argv,modal,STEPS));
    }
    /** Opt in to asynchronous host-mediated document requests. Inspect Session.pending() first. */
    public static Session openDocuments(byte[] file,Arch arch,String[] argv,Window modal){
        return new Session(new Machine(file,arch,argv,modal,STEPS),true);
    }
    static Result run(byte[] file,Arch arch,String[] args,Window window,int limit){
        Machine machine=new Machine(file,arch,args,window,limit);
        machine.execute(machine.main,true);
        check(!machine.d.cocoa.running,"Non-modal window requires Runner.open");
        return machine.result(0);
    }
    static final class Machine {
        final MachO m;
        final Darwin d;
        final Memory mem;
        final Cpu main;
        final int limit;
        int steps;
        Machine(byte[] file,Arch arch,String[] args,Window window,int limit){
            this.limit=limit;
            check(args.length>0 && args.length<=64,"Expected argv[0] and up to 63 arguments");
            m=prepare(file,arch);
            d=new Darwin(m,window);
            mem=m.mem;
            mem.map(Memory.STACK,Memory.STACK_SIZE,Memory.R|Memory.W);
            long argv=Memory.STACK+Memory.STACK_SIZE-64*1024, tail=argv+8L*(args.length+3);
            for(int i=0;i<args.length;i++){
                check(args[i]!=null && args[i].length()<=8192 && args[i].indexOf(0)<0,"Invalid argument");
                byte[] value=args[i].getBytes(StandardCharsets.UTF_8);
                check(value.length<=8192 && tail+value.length<Memory.STACK+Memory.STACK_SIZE,"Argument too long");
                mem.write(argv+8L*i,8,tail);mem.put(tail,value);tail+=value.length+1;
            }
            main=m.cpu==MachO.ARM?new Arm64(mem,m.entry,argv-16,args.length,argv):
                new X64(mem,m.entry,argv-16,args.length,argv);
        }
        void execute(Cpu cpu,boolean yieldOnRun){
            if(Thread.currentThread().isInterrupted())throw new Fault("Run interrupted");
            while(cpu.pc!=Cpu.STOP && !d.exited){
                if(steps>=limit)throw new Fault("Instruction limit exceeded");
                if((steps&1023)==0 && Thread.currentThread().isInterrupted())throw new Fault("Run interrupted");
                long here=cpu.pc;
                try{
                    if(here>=MachO.THUNKS){
                        String symbol=m.imports.get(here);
                        check(symbol!=null,"Unknown import address");
                        d.call(cpu,symbol);
                        if(d.cocoa.documents.pending!=null || (yieldOnRun && d.cocoa.running))return;
                    }else{
                        if(cpu instanceof Arm64 && mem.fetch(here,4)==0xd4001001L){
                            d.syscall((Arm64)cpu);
                        }else cpu.step();
                        steps++;
                    }
                }catch(Fault e){throw new Fault(m.arch+" PC 0x"+Long.toHexString(here)+": "+e.getMessage());}
            }
        }
        Result result(int events){
            return new Result(m,d,d.exited?d.status:(int)main.result(),steps,events);
        }
    }
}
