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
    /** Explicitly opt into a longer, single-threaded, CLI-only execution. */
    public static final int UTILITY_STEPS=40000000, UTILITY_CALLS=180000;
    // The bounded test harness may exercise long sequences on the same engine.
    // Public utility and bundle-helper entry points always use the normal budget.
    static final class UtilityBudget {
        final int steps,calls,allocationTraffic;
        UtilityBudget(int steps,int calls,int bytes){
            check(steps>0 && steps<=640000000 && calls>0 && calls<=4000000 &&
                bytes>0 && bytes<=64*1024*1024,"Invalid utility limits");
            this.steps=steps;this.calls=calls;allocationTraffic=bytes;
        }
    }
    static final UtilityBudget STANDARD=new UtilityBudget(UTILITY_STEPS,UTILITY_CALLS,32*1024*1024);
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
        /** Unsigned packed Mach-O deployment and SDK versions. Zero means unspecified. */
        public final int minOS,sdk;
        public final boolean thin;
        public final long entry;
        public final List<String> imports,libraries;
        Info(MachO m) {
            arch=m.arch; linking=m.linking(); entry=m.entry;
            thin=m.thin;minOS=m.minOS;sdk=m.sdk;
            imports=Collections.unmodifiableList(new ArrayList<>(new LinkedHashSet<>(m.imports.values())));
            libraries=Collections.unmodifiableList(new ArrayList<>(m.libs));
        }
        public String toString(){return arch+" | "+linking+" | LC_MAIN 0x"+Long.toHexString(entry)+" | "+imports;}
    }
    /** Completed scheduling work only. Counts exclude rejected create / join requests. */
    public static final class Scheduling {
        public final int created,joined,peakRunnable,slices,keyDestructors;
        private Scheduling(GuestThreads t){
            created=t==null?0:t.created();joined=t==null?0:t.joined;peakRunnable=t==null?0:t.peakReady;
            slices=t==null?0:t.turns;keyDestructors=t==null?0:t.cleanups;
        }
    }
    public static final class Result {
        public final Scheduling scheduling;
        public final Info info;
        public final int exitCode,steps,calls,windows,events;
        public final byte[] stdout,stderr;
        /** ARM instruction counts across main and callbacks. Zero on other architectures. */
        public final int crcInstructions,polynomialMultiplies,rcpcLoads,peakHeapBytes;
        /** Completed guest calls in first-use order. Counts exclude host UI work. */
        public final Map<String,Integer> apiUsage;
        Result(MachO m,Darwin d,int code,int steps,int events,Cpu main){
            scheduling=new Scheduling(d.utility==null?null:d.utility.threads);
            peakHeapBytes=d.utility==null?0:d.utility.heap.peak;
            Arm64.Counts counts=main instanceof Arm64?((Arm64)main).counts:new Arm64.Counts();
            crcInstructions=counts.crc;polynomialMultiplies=counts.pmull;rcpcLoads=counts.rcpc;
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
    /** ARM64 CLI with a bounded heap and guest-local libc. No host library loading. */
    public static Result runUtility(byte[] file,String[] argv,byte[] stdin,GuestFiles files){
        return runUtility(file,argv,stdin,files,null);
    }
    /** Optional UTC instant for the entire guest invocation. Null keeps the clock unavailable. */
    public static Result runUtility(byte[] file,String[] argv,byte[] stdin,GuestFiles files,java.time.Instant timestamp){
        check(stdin!=null && stdin.length<=DocumentRequest.MAX_BYTES,"Invalid utility input");
        Machine machine=new Machine(file,Arch.ARM64,argv,null,UTILITY_STEPS,STANDARD);
        machine.d.input=stdin.clone();machine.d.utility.time.timestamp=timestamp;
        if(files!=null)machine.d.files=files.new Table();
        try{
            machine.execute(machine.main,true);
            machine.d.utility.finish(machine.main);
            return machine.result(0);
        }finally{machine.d.utility.release();}
    }
    /** One private execution on a seekable volume. The original selection is always immutable. */
    public static GuestVolume.Result runVolume(byte[] image,String[] argv,byte[] stdin,GuestVolume volume,
                                                java.time.Instant timestamp){
        return runVolume(image,argv,stdin,volume,timestamp,null);
    }
    static GuestVolume.Result runVolume(byte[] image,String[] argv,byte[] stdin,GuestVolume volume,
                                         java.time.Instant timestamp,GuestTool.Run progress){
        check(volume!=null && stdin!=null && stdin.length<=DocumentRequest.MAX_BYTES,"Invalid volume inputs");
        Machine machine=new Machine(image,Arch.ARM64,argv,null,UTILITY_STEPS,STANDARD);
        machine.d.input=stdin.clone();machine.d.utility.time.timestamp=timestamp;
        VolumeMount disk=new VolumeMount(volume);
        machine.d.volume=disk;machine.progress=progress;
        try{
            machine.execute(machine.main,true);
            machine.d.utility.finish(machine.main);
            return new GuestVolume.Result(machine.result(0),disk);
        }finally{machine.d.utility.release();}
    }
    /** File-aware CLI. argv is literal. Use inputs.appendTo(...) to supply all aliases. */
    public static Result runFiles(byte[] file,Arch arch,String[] argv,GuestFiles inputs){
        check(inputs!=null,"Missing inputs");
        Machine machine=new Machine(file,arch,argv,null,STEPS);
        machine.d.files=inputs.new Table();
        machine.execute(machine.main,true);
        check(!machine.d.cocoa.running,"Non-modal window requires Runner.openDocuments");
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
        return openDocuments(file,arch,argv,modal,null);
    }
    /** Optional read-only launch inputs are independent of subsequent one-shot picker replies. */
    public static Session openDocuments(byte[] file,Arch arch,String[] argv,Window modal,GuestFiles inputs){
        return openWithTool(file,arch,argv,modal,inputs,null);
    }
    /** A single separately approved helper can be invoked by a trusted AppKit parent. */
    public static Session openWithTool(byte[] file,Arch arch,String[] argv,Window modal,GuestFiles inputs,GuestTool helper){
        Machine machine=new Machine(file,arch,argv,modal,STEPS);
        if(inputs!=null)machine.d.files=inputs.new Table();
        machine.d.cocoa.tools=new GuestTool.Binding(helper);
        return new Session(machine,true);
    }
    /**
     * A trusted ARM64 parent and two distinct pinned helpers. Only the editor can publish
     * a new first file. The comparison sees a read-only pair (last saved, current).
     * The host predicate must be a pure, bounded format check. It receives a defensive copy.
     */
    public static Session openWorkspace(byte[] parent,String[] argv,GuestTool editor,GuestTool comparison,
                                        GuestVolume initial,java.util.function.Predicate<byte[]> accepts){
        return openWorkspace(parent,argv,editor,comparison,initial,accepts,new GuestExport[0]);
    }
    /** Optional archive recipes are host constants, never arguments provided by the guest. */
    public static Session openWorkspace(byte[] parent,String[] argv,GuestTool editor,GuestTool comparison,
                                        GuestVolume initial,java.util.function.Predicate<byte[]> accepts,
                                        GuestExport... exports){
        check(editor!=null && comparison!=null && !editor.name.equals(comparison.name),"Expected two distinct tools");
        GuestWorkspace workspace=new GuestWorkspace(initial,accepts);
        workspace.register(exports);
        Machine machine=new Machine(parent,Arch.ARM64,argv,null,STEPS);
        machine.d.cocoa.documents.workspace=workspace;
        machine.d.cocoa.tools=new GuestTool.Binding(editor,comparison,workspace);
        return new Session(machine,true);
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
        final UtilityBudget budget;
        int steps;
        GuestTool.Run progress;
        Machine(byte[] file,Arch arch,String[] args,Window window,int limit){
            this(file,arch,args,window,limit,null);
        }
        Machine(byte[] file,Arch arch,String[] args,Window window,int limit,UtilityBudget budget){
            boolean utility=budget!=null;this.budget=budget;
            this.limit=utility?budget.steps:limit;
            check(args.length>0 && args.length<=64,"Expected argv[0] and up to 63 arguments");
            m=prepare(file,arch);
            if(utility)check(m.thin && m.cpu==MachO.ARM,"Utility profile requires thin ARM64");
            d=new Darwin(m,window,utility?this:null);
            mem=m.mem;
            mem.map(Memory.STACK,Memory.STACK_SIZE,Memory.R|Memory.W);
            long argv=Memory.STACK+Memory.STACK_SIZE-64*1024, tail=argv+8L*(args.length+3);
            for(int i=0;i<args.length;i++){
                check(args[i]!=null && args[i].length()<=8192 && args[i].indexOf(0)<0,"Invalid argument");
                byte[] value=args[i].getBytes(StandardCharsets.UTF_8);
                check(value.length<=8192 && tail+value.length<Memory.STACK+Memory.STACK_SIZE,"Argument too long");
                mem.write(argv+8L*i,8,tail);mem.put(tail,value);tail+=value.length+1;
            }
            main=GuestBackend.create(m,argv-16,args.length,argv);
        }
        void execute(Cpu cpu,boolean yieldOnRun){loop(cpu,yieldOnRun,limit);}
        void slice(Cpu cpu,int allowance){loop(cpu,false,Math.min(limit,steps+allowance));}
        private void loop(Cpu cpu,boolean yieldOnRun,int end){
            if(Thread.currentThread().isInterrupted())throw new Fault(Fault.Reason.INTERRUPTED,"Run interrupted");
            while(cpu.pc!=Cpu.STOP && !d.exited){
                if(steps>=limit)throw new Fault(Fault.Reason.STEPS,"Instruction limit exceeded");
                if(steps>=end)return;
                if((steps&1023)==0){
                    if(Thread.currentThread().isInterrupted())throw new Fault(Fault.Reason.INTERRUPTED,"Run interrupted");
                    if(progress!=null)progress.observe(steps);
                    if(cpu==main && d.utility!=null && d.utility.threads.runnable()){
                        d.utility.threads.step();
                        if(d.exited)return;
                        if(steps>=limit)throw new Fault(Fault.Reason.STEPS,"Instruction limit exceeded");
                    }
                }
                long here=cpu.pc;
                try{
                    if(here>=MachO.THUNKS){
                        String symbol=m.imports.get(here);
                        if(symbol==null && d.utility!=null && here==GuestProcess.SIZE_CALLBACK)
                            symbol="malloc_zone_t.size";
                        check(symbol!=null,"Unknown import address");
                        d.call(cpu,symbol);
                        if(d.cocoa.documents.pending!=null || (yieldOnRun && d.cocoa.running))return;
                    }else{
                        if(cpu instanceof Arm64){
                            int word=mem.instruction(here);
                            if(word==0xd4001001)d.syscall((Arm64)cpu);
                            else ((Arm64)cpu).step(word);
                        }else cpu.step();
                        steps++;
                    }
                }catch(Fault e){throw new Fault(e.reason,m.arch+" PC 0x"+Long.toHexString(here)+": "+e.getMessage());}
            }
        }
        Result result(int events){
            return new Result(m,d,d.exited?d.status:(int)main.result(),steps,events,main);
        }
    }
}
