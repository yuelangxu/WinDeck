package dev.windeck.mac;

import java.util.HashMap;
import java.util.Map;
import static dev.windeck.mac.Fault.check;

/** Mutex ownership in a single VM. Handles static initializers and normal, checked or recursive locks. */
final class GuestMutexes {
    private static final int EINVAL=22,EBUSY=16,EPERM=1,EDEADLK=11;
    private final Memory mem;
    private static final class Lock {
        final int type;
        long owner;
        int depth;
        Lock(int type){this.type=type;}
    }
    private final Map<Long,Lock> locks=new HashMap<>();
    private final Map<Long,Integer> attrs=new HashMap<>();
    GuestMutexes(Memory mem){this.mem=mem;}
    private Lock add(long p,int type){
        check(locks.size()<256,"Mutex limit exceeded");
        Lock lock=new Lock(type);locks.put(p,lock);return lock;
    }
    private Lock existing(long p){
        Lock lock=locks.get(p);
        if(lock!=null)return lock;
        long sig=mem.read(p,8);
        if(sig==0x32aaaba7 || sig==0x32aaaba3)return add(p,0);
        if(sig==0x32aaaba1 || sig==0x32aaaba2)return add(p,(int)(sig&3));
        throw new Fault("Unknown mutex");
    }
    int call(String name,long p,long arg,long self){
        mem.require(p,8,Memory.R|Memory.W);
        switch(name){
            case "_pthread_mutexattr_init":
                check(attrs.size()<64,"Mutex attribute limit exceeded");
                attrs.put(p,0);return 0;
            case "_pthread_mutexattr_settype":
                if(!attrs.containsKey(p) || (int)arg<0 || (int)arg>2)return EINVAL;
                attrs.put(p,(int)arg);return 0;
            case "_pthread_mutexattr_destroy":return attrs.remove(p)==null?EINVAL:0;
            case "_pthread_mutex_init":{
                if(locks.containsKey(p))return EBUSY;
                if(arg!=0 && !attrs.containsKey(arg))return EINVAL;
                add(p,arg==0?0:attrs.get(arg));
                mem.write(p,8,0x32aaaba8L);return 0;
            }
            case "_pthread_mutex_destroy":
                if(existing(p).depth!=0)return EBUSY;
                locks.remove(p);mem.write(p,8,0);return 0;
            case "_pthread_mutex_unlock":{
                Lock lock=existing(p);
                if(lock.owner!=self || lock.depth==0)return EPERM;
                if(--lock.depth==0)lock.owner=0;
                return 0;
            }
            case "_pthread_mutex_lock":case "_pthread_mutex_trylock":{
                Lock lock=existing(p);
                if(lock.owner!=0 && (lock.owner!=self || lock.type!=2)){
                    if(name.equals("_pthread_mutex_trylock"))return EBUSY;
                    if(lock.owner==self && lock.type==1)return EDEADLK;
                    throw new Fault("Blocking mutex contention is unsupported");
                }
                check(lock.depth<65536,"Mutex recursion limit exceeded");
                lock.owner=self;lock.depth++;return 0;
            }
            default:throw new Fault("Unsupported mutex operation");
        }
    }
}
