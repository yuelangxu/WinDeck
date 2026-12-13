package dev.windeck.mac;

import java.nio.ByteBuffer;
import static dev.windeck.mac.Fault.check;

/** Per-image Darwin process services. No host signals, user database, sysctls or allocator pointers. */
final class GuestProcess {
    private static final long ZONE=MachO.GLOBALS+3584;
    static final long SIZE_CALLBACK=MachO.THUNKS+16L*1024;
    private final long[] signals=new long[32];
    private int zones=1;
    private final Utility u;
    private final GuestMutexes mutexes;
    private final Memory mem;
    private final ToolStreams io;
    GuestProcess(Utility utility,ByteBuffer globals){
        u=utility;mem=u.mem;io=u.io;mutexes=new GuestMutexes(mem);
        // arm64 malloc_zone_t starts with two reserved pointers followed by the size function.
        for(int i=0;i<3;i++)globals.putLong(3584+128*i+16,SIZE_CALLBACK);
    }
    private void zone(long address){
        check(address>=ZONE && address<ZONE+zones*128 && (address-ZONE)%128==0,"Unknown allocation zone");
    }
    private long signal(int number,long value){
        if(number<=0 || number>=signals.length || number==9 || number==17){io.error(22);return -1;}
        if(value!=0 && value!=1)mem.instruction(value);
        long old=signals[number];signals[number]=value;return old;
    }
    private long sysctl(long name,long out,long length,long data,long count){
        if(data!=0 || count!=0){io.error(1);return -1;}
        if(!mem.utf8(name).equals("hw.ncpu")){io.error(2);return -1;}
        long available=mem.read(length,8);
        mem.write(length,8,4);
        if(out!=0){
            if(available<4){io.error(12);return -1;}
            mem.write(out,4,1);
        }
        return 0;
    }
    private long config(int selector){
        switch(selector){
            case 5:return 3+(u.d.volume!=null?GuestVolume.MAX_ACTIVE:GuestFiles.MAX_OPENS);
            case 29:return 4096;
            case 57:case 58:return 1;
            case 200:return Memory.MAX_IMAGE/4096;
            default:io.error(22);return -1;
        }
    }
    boolean call(Cpu cpu,String name,long a,long b,long c){
        long val=0;
        switch(name){
            case "_pthread_mutexattr_init":case "_pthread_mutexattr_settype":case "_pthread_mutexattr_destroy":
            case "_pthread_mutex_init":case "_pthread_mutex_destroy":case "_pthread_mutex_lock":
            case "_pthread_mutex_trylock":case "_pthread_mutex_unlock":
                val=mutexes.call(name,a,b,u.threads.self());break;
            case "_setvbuf":
                io.fileno(a);
                if(b!=0 || (int)c!=2){io.error(22);val=-1;}
                break;
            case "_ioctl":case "_tcgetattr":case "_tcsetattr":case "_isatty":
                val=name.equals("_isatty")?0:-1;
                io.error(((int)a>=0 && (int)a<=2) || (u.d.mounted()!=null && u.d.mounted().valid(a))?25:9);break;
            case "_signal":val=signal((int)a,b);break;
            case "_getpid":val=1;break;
            case "_getuid":case "_geteuid":val=501;break;
            case "_getpwuid":io.error(0);break; // no user database
            case "_sysconf":val=config((int)a);break;
            case "_sysctlbyname":val=sysctl(a,b,c,cpu.arg(3),cpu.arg(4));break;
            case "_malloc_default_zone":val=ZONE;break;
            case "_malloc_create_zone":
                check(a>=0 && a<=GuestHeap.CAPACITY && (int)b==0 && zones<3,"Allocation zone limit");
                val=ZONE+128*zones++;break;
            case "_malloc_set_zone_name":zone(a);if(b!=0)mem.string(b);break;
            case "_malloc_zone_malloc":zone(a);val=u.heap.allocate(b,false);break;
            case "_malloc_zone_realloc":zone(a);val=u.heap.resize(b,c);break;
            case "_malloc_zone_free":zone(a);u.heap.free(b);break;
            case "_malloc_size":val=u.heap.usable(a);break;
            case "malloc_zone_t.size":zone(a);val=u.heap.usable(b);break;
            default:return false;
        }
        cpu.returned(val);return true;
    }
}
