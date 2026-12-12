package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static dev.windeck.mac.Fault.check;
import static dev.windeck.mac.MachO.span;

/** dyld_chained_fixups_header, basic import table, 64 / 64_OFFSET only. */
final class Fixups {
    static void apply(MachO m,ByteBuffer b) {
        int starts=b.getInt(4),table=b.getInt(8),names=b.getInt(12),count=b.getInt(16);
        check(b.getInt(0)==0 && b.getInt(20)==1 && b.getInt(24)==0,"Unsupported chained fixup format");
        check(count>=0 && count<=1024 && starts>=28 && table>=starts && names>=table && names<=b.limit(),"Invalid fixup header");
        span(table,count*4,names);
        for(int i=0;i<count;i++){
            int raw=b.getInt(table+4*i),lib=raw&255;
            check(lib>0 && lib<=m.libs.size() && (raw&256)==0,"Unsupported import ordinal or weak symbol");
            String symbol=MachO.name(b,names+(raw>>>9),b.limit());
            m.bindImport(lib,symbol);
        }
        span(starts,4,table);
        int segs=b.getInt(starts);
        check(segs==m.segments.size(),"Fixup segment count mismatch");
        span(starts+4,4*segs,table);
        for(int s=0;s<segs;s++){
            int rel=b.getInt(starts+4+4*s);
            if(rel==0)continue;
            int pos=starts+rel;
            check(rel>=4+segs*4,"Invalid fixup offset");
            span(pos,22,table);
            int size=b.getInt(pos),page=b.getShort(pos+4)&65535,format=b.getShort(pos+6)&65535;
            int pages=b.getShort(pos+20)&65535;
            span(pos,size,table);
            check((format==2 || format==6) && (page==4096 || page==16384) && size>=22+2*pages,"Unsupported pointer layout");
            Memory.Region r=m.segments.get(s);
            check(r!=null && (r.perms&Memory.X)==0 && r.start-m.base==b.getLong(pos+8)
                && pages<=(r.data.length+page-1)/page,"Invalid fixup target");
            ByteBuffer target=ByteBuffer.wrap(r.data).order(ByteOrder.LITTLE_ENDIAN);
            for(int p=0;p<pages;p++){
                int offset=b.getShort(pos+22+p*2)&65535;
                if(offset==65535)continue;
                while(true){
                    check(offset<=page-8 && offset%4==0,"Invalid chained pointer location");
                    int at=p*page+offset;span(at,8,r.data.length);
                    long raw=target.getLong(at),value;
                    if(raw<0) {
                        int idx=(int)raw&0xffffff;
                        check(idx<count && ((raw>>>24)&0x7ffffff)==0,"Unsupported bind index or addend");
                        value=m.addressOfImport(idx);
                    }else{
                        check(((raw>>>44)&127)==0,"Reserved pointer bits");
                        value=(raw&0xfffffffffL)|(((raw>>>36)&255)<<56);
                        if(format==6)value+=m.base;
                    }
                    target.putLong(at,value);
                    int stride=(int)(raw>>>51)&4095;
                    if(stride==0)break;
                    check(stride>=2,"Overlapping chained pointers");
                    offset+=4*stride;
                }
            }
        }
    }
}
