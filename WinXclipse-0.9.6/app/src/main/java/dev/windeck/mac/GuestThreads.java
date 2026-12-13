package dev.windeck.mac;

import static dev.windeck.mac.Fault.check;

/**
 * A single host worker schedules bounded ARM64 guest threads. Only the main guest can
 * create and join them. Each has private CPU state, a stack, errno, zero-fill TLS and keys.
 * This is a deterministic execution schedule, not a host pthread or a parallelism test.
 */
final class GuestThreads {
    private static final int MAX=4, SLICE=2048;
    private static final long BASE=0x610000000000L;
    private static final class Worker {
        final Arm64 cpu;
        final long token;
        final long[] keys=new long[64];
        boolean done,joined;
        long result;
        Worker(Arm64 cpu,long token){this.cpu=cpu;this.token=token;}
    }
    private final Utility utility;
    private final Runner.Machine vm;
    private final Memory mem;
    private final Worker[] workers=new Worker[MAX];
    private final long[] values=new long[64],destructors=new long[64];
    private int keys,issued,ready,cursor;
    private Worker active;
    int turns,peakReady,cleanups,joined;
    int created(){return issued;}
    GuestThreads(Utility u){utility=u;vm=u.vm;mem=u.mem;}
    long errno(){return active==null?Utility.STATE:active.token;}
    long tls(){return active==null?utility.image.tlvBase:active.token+4096;}
    long self(){return active==null?Utility.STATE:active.token;}
    int newKey(long output,long destructor){
        if(keys>=values.length-1)return 35; // EAGAIN
        if(destructor!=0)checkEntry(destructor);
        mem.write(output,8,++keys);
        destructors[keys]=destructor;return 0;
    }
    private int key(long k){check(k>0 && k<=keys,"Unknown thread-local key");return (int)k;}
    long get(long k){return (active==null?values:active.keys)[key(k)];}
    void set(long k,long value){(active==null?values:active.keys)[key(k)]=value;}
    private void checkEntry(long pc){
        check(pc<MachO.THUNKS && (pc&3)==0,"Invalid guest thread entry");
        mem.instruction(pc);
    }
    int create(Cpu caller,long out,long attr,long fn,long argument){
        check(caller==vm.main && active==null,"Only main can start workers");
        if(attr!=0)return 22; // EINVAL
        if(issued==MAX)return 35;
        checkEntry(fn);mem.require(out,8,Memory.W);
        long token=BASE+issued*0x100000L,stack=token+0x20000;
        mem.map(token,4096+(int)utility.image.tlvSize,Memory.R|Memory.W);
        mem.map(stack,Memory.STACK_SIZE,Memory.R|Memory.W);
        Arm64 cpu=((Arm64)caller).worker(fn,stack,argument);
        workers[issued++]=new Worker(cpu,token);
        peakReady=Math.max(peakReady,++ready);
        mem.write(out,8,token);return 0;
    }
    int join(Cpu caller,long token,long out){
        check(caller==vm.main && active==null,"Only main can join workers");
        Worker target=null;
        for(int i=0;i<issued;i++)if(workers[i].token==token)target=workers[i];
        if(target==null || target.joined)return 3; // ESRCH
        if(out!=0)mem.require(out,8,Memory.W);
        while(!target.done && !vm.d.exited)step();
        if(vm.d.exited)return 0;
        target.joined=true;joined++;
        if(out!=0)mem.write(out,8,target.result);
        return 0;
    }
    private void cleanup(Worker job){
        // A destructor may install another value. Never iterate forever.
        for(int pass=0;pass<4;pass++){
            boolean again=false;
            for(int k=1;k<=keys;k++)if(destructors[k]!=0 && job.keys[k]!=0){
                long value=job.keys[k];job.keys[k]=0;
                utility.invoke(job.cpu,destructors[k],value,0);
                cleanups++;again=true;
            }
            if(!again)break;
        }
    }
    boolean runnable(){return ready>0 && active==null;}
    void step(){
        check(runnable(),"No runnable guest worker");
        do{
            active=workers[cursor];cursor=(cursor+1)%issued;
        }while(active.done);
        try{
            turns++;
            vm.slice(active.cpu,SLICE);
            if(!vm.d.exited && active.cpu.pc==Cpu.STOP){
                active.result=active.cpu.result();
                cleanup(active);
                active.done=true;ready--;
            }
        }finally{active=null;}
    }
}
