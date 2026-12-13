package dev.windeck.mac;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.windeck.mac.Fault.check;

/** A single immutable ARM64 helper. The expected digest must come from the host's trusted catalog. */
public final class GuestTool {
    public static final int MAX_RUNS=32,MAX_STEPS=180000000;
    public final String name,sha256;
    private final byte[] image;
    private final java.time.Instant timestamp;
    private GuestTool(String name,String hash,byte[] image,java.time.Instant timestamp){
        this.name=name;this.sha256=hash;this.image=image;this.timestamp=timestamp;
    }
    /** Copy the immutable approval with one UTC instant fixed for its invocations. */
    public GuestTool atTime(java.time.Instant instant){return new GuestTool(name,sha256,image,instant);}
    public static GuestTool approve(String name,byte[] image,String expectedSHA256){
        check(name!=null && name.matches("[a-zA-Z0-9_-]{1,64}"),"Invalid tool identifier");
        check(image!=null && image.length>0 && image.length<=Runner.MAX_FILE,"Invalid tool size");
        check(expectedSHA256!=null && expectedSHA256.matches("[0-9A-Fa-f]{64}"),"Expected tool SHA-256");
        byte[] copy=image.clone(),digest;
        try{digest=MessageDigest.getInstance("SHA-256").digest(copy);}
        catch(NoSuchAlgorithmException unavailable){throw new Fault("SHA-256 unavailable");}
        StringBuilder hex=new StringBuilder();
        for(byte b:digest)hex.append(Integer.toHexString(256+(b&255)),1,3);
        check(expectedSHA256.equalsIgnoreCase(hex.toString()),"Tool digest mismatch");
        Runner.Info info=Runner.inspect(copy,Runner.Arch.ARM64);
        check(info.thin,"Tool must have a single ARM64 slice");
        for(String lib:info.libraries)check(MachO.utilityLibrary(lib),"Tool requires an unavailable library");
        return new GuestTool(name,hex.toString(),copy,null);
    }
    /**
     * Execute one approved guest on an isolated volume, without a parent window.
     * arguments excludes argv[0]. The optional worker callback receives a single-use
     * cancellation handle before execution. A cancelled invocation throws CANCELLED
     * and never returns any of its writable snapshot.
     */
    public GuestVolume.Result runVolume(String[] arguments,byte[] stdin,GuestVolume volume,
                                         java.util.function.Consumer<Run> started){
        check(arguments!=null && arguments.length<64,"Expected up to 63 arguments");
        String[] argv=new String[arguments.length+1];argv[0]=name;
        System.arraycopy(arguments,0,argv,1,arguments.length);
        Run handle=new Run(name,1,Runner.UTILITY_STEPS);
        GuestVolume.Result result=null;
        boolean cancelled;
        try{
            if(started!=null)started.accept(handle);
            handle.observe(0);
            result=Runner.runVolume(image,argv,stdin,volume,timestamp,handle);
        }finally{
            cancelled=handle.finish(result==null?handle.steps():result.process.steps);
        }
        if(cancelled)throw new Fault(Fault.Reason.CANCELLED,"Tool cancelled");
        return result;
    }
    public enum Outcome { EXITED, NOT_GRANTED, LIMIT, FAILED, CANCELLED }
    /** Handle for this invocation only. No reference to the parent, bytecode, query or data. */
    public static final class Run {
        public final String name;
        public final int sequence,stepLimit;
        private final AtomicInteger state=new AtomicInteger(); // 0 running, 1 cancel requested, 2 finished
        private volatile int steps;
        private Run(String name,int sequence,int cap){this.name=name;this.sequence=sequence;stepLimit=cap;}
        /** Approximate usage, not an estimate of remaining time. */
        public int steps(){return steps;}
        /** A stale or repeated request cannot interrupt a future invocation. */
        public boolean cancel(){return state.compareAndSet(0,1);}
        void observe(int used){
            steps=used;
            if(state.get()==1)throw new Fault(Fault.Reason.CANCELLED,"Tool cancelled");
        }
        private boolean finish(int used){steps=used;return state.getAndSet(2)==1;}
    }
    /** Last invocation only. Does not retain the filter, input or result bytes. */
    public static final class Report {
        public final Outcome outcome;
        /** No tool name on an unapproved request. No volume outcome for a legacy stdin-only run. */
        public final String name;
        public final GuestVolume.Outcome volumeOutcome;
        public final int opens,readBytes,writtenBytes,journals,syncs;
        public final int walReadBytes,walWrittenBytes,indexWrittenBytes,indexMaps,indexUnmaps;
        /** Null for normal exit and an unapproved helper. No guest data or diagnostic retained. */
        public final Fault.Reason stopReason;
        public final int sequence,exitCode,steps,calls,stdinBytes,stdoutBytes,stderrBytes,peakHeapBytes;
        Report(Outcome outcome,int sequence,int input,Runner.Result result){
            this(outcome,sequence,input,result,outcome==Outcome.LIMIT?Fault.Reason.SESSION:null,null,null,null);
        }
        private Report(Outcome outcome,int sequence,int input,Runner.Result result,Fault.Reason reason,
                       String name,VolumeMount disk,GuestVolume.Outcome volumeOutcome){
            this.name=name;this.volumeOutcome=volumeOutcome;
            opens=disk==null?0:disk.issued;readBytes=disk==null?0:disk.read;writtenBytes=disk==null?0:disk.written;
            journals=disk==null?0:disk.journals;syncs=disk==null?0:disk.syncs;
            walReadBytes=disk==null?0:disk.walReads;walWrittenBytes=disk==null?0:disk.walWrites;
            indexWrittenBytes=disk==null?0:disk.indexWrites;
            indexMaps=disk==null?0:disk.maps;indexUnmaps=disk==null?0:disk.unmaps;
            this.outcome=outcome;this.sequence=sequence;stdinBytes=input;stopReason=reason;
            exitCode=outcome==Outcome.EXITED?result.exitCode:-1;
            steps=result==null?0:result.steps;calls=result==null?0:result.calls;
            stdoutBytes=result==null?0:result.stdout.length;stderrBytes=result==null?0:result.stderr.length;
            peakHeapBytes=result==null?0:result.peakHeapBytes;
        }
    }
    static final class Binding {
        final GuestTool tool,comparison;
        final GuestWorkspace workspace;
        int issued,remaining=MAX_STEPS;
        Report last;
        volatile Run active;
        Binding(GuestTool tool){this(tool,null,null);}
        Binding(GuestTool tool,GuestTool comparison,GuestWorkspace workspace){
            this.tool=tool;this.comparison=comparison;this.workspace=workspace;
        }
        GuestTool resolve(String name){
            if(tool!=null && tool.name.equals(name))return tool;
            return comparison!=null && comparison.name.equals(name)?comparison:null;
        }
        void deny(){
            if(workspace!=null)workspace.output(null);
            last=new Report(Outcome.NOT_GRANTED,issued,0,null);
        }
        Runner.Result run(String[] args,byte[] input){return run(tool,args,input);}
        Runner.Result run(GuestTool tool,String[] args,byte[] input){
            return run(tool,args,input,null);
        }
        private byte[] output;
        byte[] archive(DocumentRequest.Export format){
            GuestExport recipe=workspace==null?null:workspace.exporter(format);
            if(recipe==null)return null;
            output=null;
            try{
                Runner.Result result=run(tool,recipe.arguments(),new byte[0],recipe);
                return result!=null && result.exitCode==0?output:null;
            }finally{output=null;}
        }
        private Runner.Result run(GuestTool tool,String[] args,byte[] input,GuestExport recipe){
            if(tool==null || tool!=this.tool && tool!=comparison){deny();return null;}
            if(workspace!=null && recipe==null)workspace.output(null);
            if(issued>=MAX_RUNS || remaining<=0){
                last=new Report(Outcome.LIMIT,issued,0,null);return null;
            }
            int cap=Math.min(remaining,Runner.UTILITY_STEPS);
            Run token=new Run(tool.name,++issued,cap);
            active=token;
            Runner.Machine child=null;
            VolumeMount disk=null;
            Fault.Reason reason=null;
            try{
                Runner.UtilityBudget budget=new Runner.UtilityBudget(cap,Runner.UTILITY_CALLS,Runner.STANDARD.allocationTraffic);
                String[] argv=new String[args.length+1];argv[0]=tool.name;
                System.arraycopy(args,0,argv,1,args.length);
                child=new Runner.Machine(tool.image,Runner.Arch.ARM64,argv,null,cap,budget);
                child.d.input=input.clone();child.progress=token;
                child.d.utility.time.timestamp=tool.timestamp;
                // No inherited parent descriptors, resources, UI or helper permissions.
                if(workspace!=null)child.d.volume=disk=new VolumeMount(recipe==null?workspace.mount(tool==comparison):
                    GuestVolume.editable(new byte[0],workspace.draft()));
                child.execute(child.main,false);child.d.utility.finish(child.main);
            }catch(Fault stopped){
                if(stopped.reason==Fault.Reason.INTERRUPTED || Thread.currentThread().isInterrupted())throw stopped;
                reason=stopped.reason;
            }finally{
                if(child!=null)child.d.utility.release();
                int used=child==null?0:child.steps;
                remaining-=used;
                if(token.finish(used))reason=Fault.Reason.CANCELLED;
                active=null;
            }
            Runner.Result result=child==null?null:child.result(0);
            GuestVolume.Outcome change=null;
            if(workspace!=null){
                change=GuestVolume.Outcome.ROLLED_BACK;
                if(reason==null && result.exitCode==0){
                    if(!disk.canFinish())reason=Fault.Reason.VOLUME;
                    else if(result.stdout.length>DocumentRequest.MAX_BYTES || result.stderr.length>DocumentRequest.MAX_BYTES)
                        reason=Fault.Reason.OUTPUT;
                    else if(!printable(result.stdout) || !printable(result.stderr))reason=Fault.Reason.FORMAT;
                    else{
                        GuestVolume next=disk.snapshot();
                        if(recipe!=null){
                            if(recipe.valid(workspace.draft(),next.original(0))){
                                output=next.original(0);
                                change=GuestVolume.Outcome.UNCHANGED;
                            }else reason=Fault.Reason.FORMAT;
                        }else if(next==disk.source)change=GuestVolume.Outcome.UNCHANGED;
                        else if(tool!=comparison && workspace.publish(next))change=GuestVolume.Outcome.CHANGED;
                        else reason=Fault.Reason.FORMAT;
                    }
                }
            }
            Outcome status=reason==null?Outcome.EXITED:reason==Fault.Reason.GUEST || reason==Fault.Reason.FORMAT?Outcome.FAILED:
                reason==Fault.Reason.CANCELLED?Outcome.CANCELLED:reason==Fault.Reason.CLOCK?Outcome.NOT_GRANTED:Outcome.LIMIT;
            if(workspace!=null && recipe==null && status==Outcome.EXITED && result.exitCode==0)workspace.output(result.stdout);
            last=new Report(status,issued,input.length,result,reason,tool.name,disk,change);
            return status==Outcome.EXITED?result:null;
        }
        private static boolean printable(byte[] bytes){
            try{
                return java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(
                    java.nio.ByteBuffer.wrap(bytes)).toString().indexOf(0)<0;
            }catch(java.nio.charset.CharacterCodingException invalid){return false;}
        }
    }
}
