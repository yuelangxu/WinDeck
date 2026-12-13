package dev.windeck.mac;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static dev.windeck.mac.Fault.check;

/** Snapshot-only standard library streams. Descriptors and names are local to one guest. */
final class ToolStreams {
    private static final long IN=MachO.GLOBALS+80,OUT=MachO.GLOBALS+16,ERR=MachO.GLOBALS+96;
    private static final long TABLE=Utility.STATE+1536;
    private final boolean[] active=new boolean[3+GuestVolume.MAX_OPENS],eof=new boolean[active.length];
    private final Darwin d;
    private final Memory mem;
    ToolStreams(Darwin d){this.d=d;mem=d.mem;active[0]=active[1]=active[2]=true;}
    private int descriptor(long stream){
        int fd=stream==IN?0:stream==OUT?1:stream==ERR?2:
            stream>=TABLE && stream<TABLE+128*GuestVolume.MAX_OPENS && (stream-TABLE)%128==0?
            3+(int)((stream-TABLE)/128):-1;
        check(fd>=0 && active[fd],"Invalid or closed stream");return fd;
    }
    int output(long stream){
        int result=descriptor(stream);
        check(result==1 || result==2,"Stream is read-only");return result;
    }
    long open(long addr,long mode,boolean fromFD){
        String m=mem.utf8(mode);
        boolean write=d.volume!=null && !fromFD && (m.equals("w") || m.equals("wb"));
        if(d.mounted()==null || !(m.equals("r")||m.equals("rb")||write)){error(13);return 0;}
        int fd;
        if(fromFD){
            if(!d.mounted().valid(addr) || active[(int)addr]){error(9);return 0;}
            fd=(int)addr;
        }else fd=d.mounted().open(mem.utf8(addr),write?0x401:0); // existing alias only
        if(fd<0){error(d.mounted().openError());return 0;}
        active[fd]=true;
        return TABLE+(fd-3)*128L;
    }
    int close(long ptr){
        int fd=descriptor(ptr);active[fd]=false;
        if(fd>=3 && d.mounted().close(fd)<0){error(9);return -1;}
        return 0;
    }
    int fileno(long ptr){return descriptor(ptr);}
    long seek(long ptr,long distance,int origin){
        int fd=descriptor(ptr);
        if(fd<3){error(29);return -1;}
        if(d.mounted().seek(fd,distance,origin)<0){error(22);return -1;}
        clear(ptr);return 0;
    }
    long tell(long ptr){
        int fd=descriptor(ptr);
        if(fd<3){error(29);return -1;}
        return d.mounted().position(fd);
    }
    long eof(long ptr){return eof[descriptor(ptr)]?1:0;}
    void clear(long ptr){eof[descriptor(ptr)]=false;}
    private byte[] read(long ptr,int count,boolean line){
        int fd=descriptor(ptr);
        check(fd==0 || fd>=3,"Invalid input stream");
        byte[] bytes;
        if(fd==0){
            int start=d.offset,n=Math.min(count,d.input.length-start);
            if(line)for(int i=0;i<n;i++)if(d.input[start+i]==10){n=i+1;break;}
            bytes=Arrays.copyOfRange(d.input,start,start+n);d.offset+=n;
        }else bytes=d.mounted().take(fd,count,line);
        if(bytes.length<count && (!line || bytes.length==0 || bytes[bytes.length-1]!=10))eof[fd]=true;
        return bytes;
    }
    int get(long ptr){
        byte[] result=read(ptr,1,false);
        return result.length==0?-1:result[0]&255;
    }
    long gets(long dst,int count,long ptr){
        check(count>0 && count<=65536,"Invalid fgets length");
        byte[] bytes=read(ptr,count-1,true);
        if(count>1 && bytes.length==0)return 0;
        d.length(bytes.length+1);mem.put(dst,Arrays.copyOf(bytes,bytes.length+1));return dst;
    }
    long read(long dst,long size,long count,long ptr){
        if(size==0 || count==0)return 0;
        int fd=descriptor(ptr);
        int limit=d.volume!=null && fd>=3?GuestVolume.MAX_BYTES:65536;
        // SQLite readfile() asks for file length + 1 to detect growth at EOF.
        // Permit that request only for a finite descriptor no larger than the data cap.
        if(d.volume!=null && fd>=3 && d.volume.sizeOf(fd)<=limit && size==1)limit++;
        check(size>0 && count>0 && count<=limit/size,"Invalid fread length");
        byte[] bytes=read(ptr,(int)(size*count),false);d.length(bytes.length);
        if(bytes.length>0)mem.put(dst,bytes);
        return bytes.length/size;
    }
    long write(long src,long size,long count,long ptr){
        check(size>=0 && count>=0,"Invalid fwrite length");
        if(size==0 || count==0)return 0;
        int fd=descriptor(ptr);
        if(fd>=3 && d.volume!=null){
            Fault.require(count<=GuestVolume.MAX_BYTES/size,Fault.Reason.VOLUME,"Volume write limit exceeded");
            int length=d.length(size*count);
            Fault.require(d.volume.write(fd,mem,src,length)==length,Fault.Reason.VOLUME,"Volume write failed");
        }else{
            Fault.require(count<=65536/size,Fault.Reason.OUTPUT,"Output limit exceeded");
            d.emit(output(ptr),mem.bytes(src,d.length(size*count)));
        }
        return count;
    }
    void error(int code){mem.write(d.utility.threads.errno(),4,code);}
    long description(int code){
        String message;
        switch(code){
            case 0:message="Undefined error: 0";break;
            case 2:message="No such file or directory";break;
            case 9:message="Bad file descriptor";break;
            case 13:message="Permission denied";break;
            case 22:message="Invalid argument";break;
            case 24:message="Too many open files";break;
            case 25:message="Inappropriate ioctl for device";break;
            case 29:message="Illegal seek";break;
            default:message="Unknown error";break;
        }
        long ptr=Utility.STATE+8;
        mem.put(ptr,(message+"\0").getBytes(StandardCharsets.US_ASCII));return ptr;
    }
    long parent(long ptr){
        String s=mem.utf8(ptr);
        int i=s.length();
        while(i>1 && s.charAt(i-1)=='/')i--;
        int slash=s.lastIndexOf('/',i-1);
        while(slash>0 && s.charAt(slash-1)=='/')slash--;
        String result=slash<0?".":slash==0?"/":s.substring(0,slash);
        byte[] data=(result+"\0").getBytes(StandardCharsets.UTF_8);
        check(data.length<=1024,"Guest path too long");
        mem.put(Utility.STATE+128,data);return Utility.STATE+128;
    }
    int stat(long item,long dest,boolean descriptor){
        int n;
        if(descriptor){
            n=d.mounted()==null?-1:d.mounted().sizeOf(item);
            if(n<0){error(9);return -1;}
        }else{
            String path=canonical(item);
            if(path==null)return -1;
            n=d.mounted()==null?-1:d.mounted().sizeOf(mem.utf8(item));
        }
        // Darwin LP64 struct stat. A synthetic regular file or read-only directory.
        mem.put(dest,new byte[144]);
        mem.write(dest+4,2,n<0?0040555:0100444);
        mem.write(dest+6,2,1);
        mem.write(dest+96,8,Math.max(0,n));
        mem.write(dest+104,8,(Math.max(0,n)+511)/512);
        mem.write(dest+112,4,4096);
        return 0;
    }
    int access(long item,int mode){
        if((mode&~7)!=0){error(22);return -1;}
        String path=canonical(item);
        if(path==null)return -1;
        boolean directory=d.mounted()==null || d.mounted().sizeOf(mem.utf8(item))<0;
        if((mode&2)!=0 || ((mode&1)!=0 && !directory)){error(13);return -1;}
        return 0;
    }
    String canonical(long name){
        String s=mem.utf8(name);
        if(s.equals(".") || s.equals("/"))return "/";
        if(d.mounted()!=null){
            String normalized=d.mounted().canonical(s);
            if(normalized!=null)return normalized;
        }
        error(2);return null;
    }
}
