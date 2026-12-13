package dev.windeck.mac;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static dev.windeck.mac.Fault.check;
import static dev.windeck.mac.Fault.require;

/** Private copy-on-write files per guest invocation. There is no bridge to a device directory. */
final class VolumeMount extends VirtualFiles {
    private static final int CREATE=0x200,TRUNC=0x400,EXCL=0x800,CLOEXEC=0x1000000,NOFOLLOW=0x100;
    private static final int INDEX_BYTES=32768;
    private static final long MAP_BASE=0x640000000000L;
    private static final String JOURNAL="/input-1-journal";
    private static final int ENOENT=2,EBADF=9,EACCES=13,EEXIST=17,EINVAL=22,EMFILE=24;
    private static final class File {
        final String path;
        final int inode,limit;
        final boolean writable;
        byte[] bytes;
        int length,mode;
        int side=-1; // WAL and SHM slots, in pairs by database
        Memory.Region mapped;
        boolean owned;
        File(String name,int id,boolean edit,byte[] input,int cap){
            path=name;inode=id;writable=edit;limit=cap;bytes=input;length=input.length;
            mode=edit?0600:0400;
        }
        void resize(int size){
            require(mapped==null || size==length,Fault.Reason.VOLUME,"Cannot resize a mapped WAL index");
            if(!owned || size>bytes.length){
                int capacity=Math.max(size,Math.max(4096,bytes.length*(owned?2:1)));
                bytes=Arrays.copyOf(bytes,Math.min(limit,capacity));owned=true;
            }
            if(size!=length)Arrays.fill(bytes,Math.min(size,length),Math.max(size,length),(byte)0);
            length=size;
        }
    }
    private static final class Handle {
        final File file;
        final int flags;
        int position;
        boolean cloexec;
        Handle(File f,int mode){file=f;flags=mode;cloexec=(mode&CLOEXEC)!=0;}
        boolean writable(){return (flags&3)!=0;}
        boolean readable(){return (flags&3)!=1;}
    }
    final GuestVolume source;
    private final File[] inputs;
    private final File root=new File("/",2,false,new byte[0],0);
    private final Handle[] handles=new Handle[GuestVolume.MAX_OPENS];
    private File journal;
    private final File[] sides;
    int walReads,walWrites,indexWrites,maps,unmaps;
    private int active,writers,error,changedBytes;
    int issued,read,written,journals,syncs;
    VolumeMount(GuestVolume volume){
        source=volume;inputs=new File[volume.size()];
        sides=new File[volume.walEnabled()?2*volume.size():0];
        if(volume.walEnabled() && volume.walInput.length!=0)
            sideFile(0,volume.walInput);
        int rest=0;
        for(int i=1;i<inputs.length;i++)rest+=volume.length(i);
        for(int i=0;i<inputs.length;i++)inputs[i]=new File("/"+volume.name(i),100+i,
            i==0 && volume.editable,volume.original(i),Math.min(GuestVolume.MAX_BYTES,GuestVolume.MAX_TOTAL-rest));
    }
    private String sideName(int i){return "/"+source.name(i/2)+(i%2==0?"-wal":"-shm");}
    private int sideSlot(String path){
        if(path!=null)for(int i=0;i<sides.length;i++)if(sideName(i).equals(path))return i;
        return -1;
    }
    private File sideFile(int i,byte[] data){
        File f=new File(sideName(i),200+issued+100*i,true,data,i%2==0?GuestVolume.MAX_TOTAL:INDEX_BYTES);
        f.side=i;return sides[i]=f;
    }
    boolean canFinish(){
        if(journal!=null || writers!=0 || maps!=unmaps)return false;
        // SQLite can inspect a 32-byte header-only log by length alone. It contains no frames.
        if(source.hasInputWal() && walReads==0 && (source.walInput.length>32 || maps==0))return false;
        for(int i=0;i<sides.length;i+=2)if(sides[i]!=null && sides[i].length!=0)return false;
        return true;
    }
    GuestVolume snapshot(){
        File first=inputs[0];
        return first.owned || source.hasInputWal()?source.replaced(Arrays.copyOf(first.bytes,first.length)):source;
    }
    private static String name(String path){
        if(path==null || path.isEmpty() || path.length()>48)return null;
        if(path.equals(".") || path.equals("/"))return "/";
        String leaf=path.startsWith("./")?path.substring(2):path.startsWith("/")?path.substring(1):path;
        if(leaf.isEmpty() || leaf.indexOf('/')>=0 || leaf.indexOf('\\')>=0 || leaf.indexOf(0)>=0)return null;
        return "/"+leaf;
    }
    private File file(String alias){
        String path=name(alias);
        if(path==null)return null;
        if(path.equals("/"))return root;
        if(path.equals(JOURNAL))return journal;
        int slot=sideSlot(path);if(slot>=0)return sides[slot];
        for(File f:inputs)if(path.equals(f.path))return f;
        return null;
    }
    String canonical(String alias){File f=file(alias);return f==null?null:f.path;}
    int sizeOf(String alias){File f=file(alias);return f==null || f==root?-1:f.length;}
    int sizeOf(long fd){return valid(fd)?handle(fd).file.length:-1;}
    boolean valid(long fd){return fd>=3 && fd<3+issued && handles[(int)fd-3]!=null;}
    private Handle handle(long fd){
        check(valid(fd),"Invalid volume descriptor");return handles[(int)fd-3];
    }
    private int fail(int code){error=code;return -1;}
    int openError(){return error;}
    int open(String alias,long flags){
        if(issued>=handles.length || active>=GuestVolume.MAX_ACTIVE)return fail(EMFILE);
        int mode=(int)flags;
        if((mode&~(3|CREATE|TRUNC|EXCL|NOFOLLOW|CLOEXEC))!=0 || (mode&3)==3)return fail(EINVAL);
        boolean write=(mode&3)!=0;
        if(!write && (mode&TRUNC)!=0)return fail(EINVAL);
        File f=file(alias);
        if(f==null){
            if((mode&CREATE)==0)return fail(ENOENT);
            int slot=sideSlot(name(alias));
            if(!write)return fail(EACCES);
            if(slot>=0)f=sideFile(slot,new byte[0]);
            else if(source.editable && JOURNAL.equals(name(alias)))
                journal=f=new File(JOURNAL,1000+ ++journals,true,new byte[0],GuestVolume.MAX_TOTAL);
            else return fail(EACCES);
        }else if((mode&(EXCL|CREATE))==(EXCL|CREATE))return fail(EEXIST);
        if(write && (!f.writable || (f.mode&0200)==0))return fail(EACCES);
        if((mode&TRUNC)!=0)resize(f,0);
        handles[issued]=new Handle(f,mode);active++;
        if(write)writers++;
        error=0;return 3+issued++;
    }
    int close(long fd){
        if(!valid(fd))return fail(EBADF);
        if(handle(fd).writable())writers--;
        handles[(int)fd-3]=null;active--;return 0;
    }
    long position(long fd){return valid(fd)?handle(fd).position:-1;}
    long seek(long fd,long amount,int origin){
        if(!valid(fd))return fail(EBADF);
        Handle h=handle(fd);
        int base=origin==0?0:origin==1?h.position:origin==2?h.file.length:-1;
        if(base<0 || amount<-(long)base || amount>(long)Integer.MAX_VALUE-base)return fail(EINVAL);
        return h.position=(int)(base+amount);
    }
    private void charge(int n){
        require(n>=0 && n<=GuestVolume.MAX_IO-read-written,Fault.Reason.VOLUME,"Volume I/O limit exceeded");
    }
    private void resize(File f,long length){
        if(f.side>=0 && f.side%2==0 && length>0)
            require(f.side==0 && source.editable,Fault.Reason.VOLUME,"Read-only WAL");
        require(length>=0 && length<=f.limit,Fault.Reason.VOLUME,"Volume size limit exceeded");
        int change=(int)Math.abs(length-f.length);
        require(change<=GuestVolume.MAX_IO-changedBytes,Fault.Reason.VOLUME,"Volume resize limit exceeded");
        changedBytes+=change;f.resize((int)length);
    }
    private byte[] slice(File f,long pos,int count,boolean line){
        check(pos>=0 && count>=0,"Invalid volume read");
        if(pos>=f.length || count==0)return new byte[0];
        int offset=(int)pos,n=Math.min(f.length-offset,count);
        if(line)for(int k=0;k<n;k++)if(f.bytes[offset+k]=='\n'){n=k+1;break;}
        charge(n);read+=n;
        if(f.side>=0 && f.side%2==0)walReads+=n;
        return Arrays.copyOfRange(f.bytes,offset,offset+n);
    }
    byte[] take(int fd,int count,boolean line){
        Handle h=handle(fd);check(h.readable() && h.file!=root,"Descriptor is not readable");
        byte[] data=slice(h.file,h.position,count,line);h.position+=data.length;return data;
    }
    byte[] stream(String alias){
        int fd=open(alias,0);if(fd<0)return null;
        try{return take(fd,GuestVolume.MAX_BYTES,false);}finally{close(fd);}
    }
    int write(long fd,Memory memory,long buffer,int count){
        return transfer(true,fd,memory,buffer,count,0,false);
    }
    int read(long fd,Memory memory,long dest,int count){
        return transfer(false,fd,memory,dest,count,0,false);
    }
    private int transfer(boolean write,long fd,Memory mem,long ptr,long count,long offset,boolean positional){
        if(!valid(fd))return fail(EBADF);
        Handle h=handle(fd);
        File f=h.file;
        if(f==root || (write?!h.writable():!h.readable()))return fail(EBADF);
        if(!positional)offset=h.position;
        if(count<0 || offset<0)return fail(EINVAL);
        if(count==0)return 0;
        int actual;
        if(write){
            require(offset<=f.limit && count<=f.limit-offset,Fault.Reason.VOLUME,"Volume size limit exceeded");
            charge((int)count);
            byte[] data=mem.bytes(ptr,(int)count);
            resize(f,Math.max(offset+count,f.length));
            System.arraycopy(data,0,f.bytes,(int)offset,data.length);
            written+=data.length;actual=data.length;
            if(f.side>=0){if(f.side%2==0)walWrites+=actual;else indexWrites+=actual;}
        }else{
            byte[] data=slice(f,offset,(int)Math.min(count,Integer.MAX_VALUE),false);
            if(data.length>0)mem.put(ptr,data);
            actual=data.length;
        }
        if(!positional)h.position+=actual;
        return actual;
    }
    private int unlink(String path){
        File f=file(path);
        if(f==null)return fail(ENOENT);
        if(f.side>=0){
            if(f.mapped!=null)return fail(EACCES);
            sides[f.side]=null;return 0;
        }
        if(f!=journal)return fail(EACCES);
        journal=null;return 0;
    }
    private int access(String path,int permissions){
        File f=file(path);
        if(f==null)return fail(ENOENT);
        if((permissions&~7)!=0)return fail(EINVAL);
        if((permissions&2)!=0 && (f.mode&0200)==0 || (permissions&1)!=0 && f!=root)return fail(EACCES);
        return 0;
    }
    private int stat(Memory mem,long ptr,File f,boolean fs,boolean descriptor){
        if(f==null)return fail(descriptor?EBADF:ENOENT);
        if(fs){
            // LP64 Darwin statfs64. Only the transient WAL index may be mapped.
            mem.put(ptr,new byte[2168]);
            mem.write(ptr,4,4096);mem.write(ptr+4,4,4096);
            long used=journal==null?0:journal.length;
            for(File item:inputs)used+=item.length;
            for(File side:sides)if(side!=null)used+=side.length;
            long total=(2L*GuestVolume.MAX_TOTAL+(source.walEnabled()?SQLiteWal.MAX_WAL_BYTES+
                (long)inputs.length*INDEX_BYTES:0))/4096,free=Math.max(0,total-(used+4095)/4096);
            mem.write(ptr+8,8,total);mem.write(ptr+16,8,free);mem.write(ptr+24,8,free);
            mem.write(ptr+48,4,1);mem.write(ptr+56,4,501);mem.write(ptr+64,4,0x1000);
            mem.put(ptr+72,"memfs\0".getBytes(StandardCharsets.US_ASCII));mem.write(ptr+88,1,47);
        }else{
            mem.put(ptr,new byte[144]);mem.write(ptr,4,1);
            mem.write(ptr+4,2,f==root?0040555:0100000|f.mode);
            mem.write(ptr+6,2,1);mem.write(ptr+8,8,f.inode);
            mem.write(ptr+16,4,501);mem.write(ptr+20,4,20);
            mem.write(ptr+96,8,f.length);mem.write(ptr+104,8,(f.length+511)/512);
            mem.write(ptr+112,4,4096);
        }
        return 0;
    }
    private int control(Cpu cpu,long fd,int command){
        if(!valid(fd))return fail(EBADF);
        Handle h=handle(fd);
        switch(command){
            case 1:return h.cloexec?1:0;
            case 2:h.cloexec=(cpu.arg(8)&1)!=0;return 0;
            case 3:return h.flags&3;
            case 7:case 8:{ // F_GETLK/F_SETLK: POSIX locks are process-owned. One isolated process.
                long flock=cpu.arg(8);
                cpu.mem.require(flock,24,Memory.R);
                long kind=cpu.mem.read(flock+20,2);
                if(kind<1 || kind>3 || cpu.mem.read(flock+22,2)!=0)return fail(EINVAL);
                if(command==7)cpu.mem.write(flock+20,2,2);
                else if((kind==3 && !h.writable()) || (kind==1 && !h.readable()))return fail(EBADF);
                return 0;
            }
            case 50:cpu.mem.put(cpu.arg(8),(h.file.path+"\0").getBytes(StandardCharsets.US_ASCII));return 0;
            case 51:case 85:syncs++;return 0;
            default:return fail(EINVAL);
        }
    }
    private long map(Cpu cpu,long address,long size,long prot){
        long flags=cpu.arg(3),fd=cpu.arg(4),offset=cpu.arg(5);
        if(!valid(fd))return fail(EBADF);
        Handle h=handle(fd);File f=h.file;
        if(address!=0 || size!=INDEX_BYTES || prot!=3 || flags!=1 || offset!=0 ||
           !h.writable() || !h.readable() || f.side<0 || f.side%2!=1 || !f.owned ||
           f.length!=INDEX_BYTES || f.mapped!=null || maps>=GuestVolume.MAX_OPENS)return fail(EINVAL);
        long base=MAP_BASE+(long)maps*65536;
        Memory.Region r=cpu.mem.map(base,INDEX_BYTES,Memory.R|Memory.W);
        r.data=f.bytes;f.mapped=r;maps++;
        return base;
    }
    private int unmap(Memory memory,long base,long size){
        if(size==INDEX_BYTES)for(File f:sides){
            if(f!=null && f.mapped!=null && f.mapped.start==base){
                memory.releaseShared(f.mapped);f.mapped=null;unmaps++;return 0;
            }
        }
        return fail(EINVAL);
    }
    boolean call(Utility u,Cpu cpu,String symbol,long a,long b,long c){
        Memory mem=u.mem;long r;
        switch(symbol){
            case "_mmap":r=map(cpu,a,b,c);break;
            case "_munmap":r=unmap(mem,a,b);break;
            case "_access":r=access(mem.utf8(a),(int)b);break;
            case "_open":r=open(mem.utf8(a),b);break;
            case "_close":r=close(a);break;
            case "_fcntl":r=control(cpu,a,(int)b);break;
            case "_lseek":r=seek(a,b,(int)c);break;
            case "_pread":case "_pwrite":r=transfer(symbol.equals("_pwrite"),a,mem,b,c,cpu.arg(3),true);break;
            case "_read":case "_write":
                if(a<3)return false;
                r=transfer(symbol.equals("_write"),a,mem,b,c,0,false);break;
            case "_fchmod":
                if(!valid(a))r=fail(EBADF);
                else if(handle(a).file.side<0 || ((int)b!=0400 && (int)b!=0600))r=fail(EACCES);
                else{handle(a).file.mode=(int)b;r=0;}
                break;
            case "_ftruncate":
                if(!valid(a) || !handle(a).writable())r=fail(EBADF);
                else{resize(handle(a).file,b);r=0;}
                break;
            case "_lstat":case "_stat":case "_statfs":
                r=stat(mem,b,file(mem.utf8(a)),symbol.equals("_statfs"),false);break;
            case "_fstat":case "_fstatfs":
                r=stat(mem,b,valid(a)?handle(a).file:null,symbol.equals("_fstatfs"),true);break;
            case "_unlink":r=unlink(mem.utf8(a));break;
            case "_fsync":if(valid(a)){syncs++;r=0;}else r=fail(EBADF);break;
            case "_readlink":r=fail(file(mem.utf8(a))==null?ENOENT:EINVAL);break;
            default:return false;
        }
        if(r<0)u.io.error(error);
        cpu.returned(r);return true;
    }
}
