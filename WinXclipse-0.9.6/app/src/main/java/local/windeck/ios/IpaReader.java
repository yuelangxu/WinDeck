// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import static local.windeck.ios.MachImage.*;

/** Narrow classic ZIP profile: two or three regular files in local order, no extraction. */
final class IpaReader {
    private final byte[] data;
    private final ByteBuffer b;
    private int local,central,dirStart;
    private String root;
    private byte[] plist,program,story;

    private boolean inspect;
    static DeckBundle.Parts parse(byte[] data,boolean inspect) {
        IpaReader r=new IpaReader(data);r.inspect=inspect;return r.read();
    }
    private IpaReader(byte[] data) {
        this.data=data;
        b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
    private int u16(int off) {return b.getShort(off)&65535;}
    private int i32(int off) {return b.getInt(off);}
    private DeckBundle.Parts read() {
        int end=data.length-22;
        require(i32(end)==0x06054b50 && u16(end+20)==0,"ZIP_END");
        int count=u16(end+8);
        require(i32(end+4)==0 && (count==2 || (inspect && count==3)) && u16(end+10)==count,"ZIP_COUNT");
        central=dirStart=i32(end+16);
        int size=i32(end+12);
        span(central,size,end);
        require(central+size==end,"ZIP_DIRECTORY");
        for(int i=0;i<count;i++)entry(end);
        require(local==dirStart && central==end,"ZIP_LAYOUT");
        require(plist!=null && program!=null,"ZIP_PAIR");
        return new DeckBundle.Parts(root,plist,program,story);
    }
    private void entry(int end) {
        int q=central;
        span(q,46,end);
        require(i32(q)==0x02014b50,"ZIP_CENTRAL");
        int n=u16(q+28), flags=u16(q+8), method=u16(q+10), packed=i32(q+20), raw=i32(q+24);
        require(n>0 && n<=96 && u16(q+30)==0 && u16(q+32)==0 && u16(q+34)==0,"ZIP_FIELDS");
        require((flags&~0x800)==0 && u16(q+6)<=20 && (method==0||method==8),"ZIP_METHOD");
        int mode=(i32(q+38)>>>16)&0xf000;
        require((mode==0 || mode==0x8000) && (i32(q+38)&0x10)==0,"ZIP_TYPE");
        span(q+46,n,end);
        String path=new String(data,q+46,n,StandardCharsets.US_ASCII);
        String[] parts=path.split("/",-1);
        boolean scene=inspect && parts.length==4 && parts[2].equals("Base.lproj") && parts[3].equals("Main.storyboard");
        require((parts.length==3 || scene) && parts[0].equals("Payload") && parts[1].endsWith(".app"),"ZIP_PATH");
        String name=parts[1].substring(0,parts[1].length()-4);
        require((inspect?DeckBundle.safeStem(name):DeckBundle.known(name)) && (root==null || root.equals(name)),"ZIP_ROOT");
        root=name;
        boolean metadata=parts[2].equals("Info.plist");
        require(scene ? story==null && !DeckBundle.known(name) : metadata ? plist==null : parts[2].equals(name) && program==null,"ZIP_ENTRY");
        int max=scene?DeckBundle.MAX_STORYBOARD_BYTES:metadata?DeckBundle.MAX_PLIST_BYTES:DeckBundle.MAX_EXECUTABLE_BYTES;
        require(raw>0 && raw<=max && packed>0 && packed<=DeckBundle.MAX_IPA_BYTES,"ZIP_SIZE");
        int p=local;
        span(p,30+n,dirStart);
        require(i32(q+42)==p && i32(p)==0x04034b50 && u16(p+26)==n && u16(p+28)==0,"ZIP_LOCAL");
        for(int i=0;i<22;i++) require(data[p+4+i]==data[q+6+i],"ZIP_HEADER");
        for(int i=0;i<n;i++) require(data[p+30+i]==data[q+46+i],"ZIP_FILENAME");
        int start=p+30+n;
        span(start,packed,dirStart);
        byte[] output;
        if(method==0) {
            require(raw==packed,"STORED_SIZE");
            output=Arrays.copyOfRange(data,start,start+packed);
        } else {
            output=inflate(start,packed,raw);
        }
        CRC32 crc=new CRC32();
        crc.update(output,0,output.length);
        require((int)crc.getValue()==i32(q+16),"ZIP_CRC");
        if(scene)story=output; else if(metadata) plist=output; else program=output;
        local=start+packed;
        central=q+46+n;
    }
    private byte[] inflate(int start,int packed,int raw) {
        Inflater inflater=new Inflater(true);
        try {
            inflater.setInput(data,start,packed);
            byte[] target=new byte[raw+1];
            int written=0;
            while(!inflater.finished() && written<target.length) {
                int n=inflater.inflate(target,written,target.length-written);
                require(n>0 || inflater.finished(),"DEFLATE_STALLED");
                written+=n;
            }
            require(inflater.finished() && inflater.getRemaining()==0 && written==raw,"DEFLATE_SIZE");
            return Arrays.copyOf(target,raw);
        } catch(DataFormatException ex) {throw fault("DEFLATE_DATA");}
        finally {inflater.end();}
    }
}
