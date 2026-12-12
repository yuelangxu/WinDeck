// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.DeckSession.*;

/** Closed ABI for a read-only virtual document and a single CoreGraphics image snapshot.
 * No path resolution, native libraries, host pointers or decoder in the Java layer. */
final class ImageReader {
    static final long BASE=0x600000000L;
    private static final long FILE=0x9010,PROVIDER=0x9020,SPACE=0x9030,IMAGE=0x9040;
    private static final Set<String> SYSTEM=new HashSet<>(Arrays.asList(
        "_fopen","_fseek","_ftell","_fread","_fclose","_malloc","_free","_memset"));
    private static final Set<String> GRAPHICS=new HashSet<>(Arrays.asList(
        "_CGDataProviderCreateWithData","_CGColorSpaceCreateDeviceRGB","_CGImageCreate",
        "_CGImageRelease","_CGColorSpaceRelease","_CGDataProviderRelease"));
    static boolean system(String name){return SYSTEM.contains(name);}
    static void validate(MachImage img) {
        require(img.resourceProfile && !img.controlProfile && img.classes==0 && img.categories==0 &&
            img.selectorCount==0 && img.symbols.isEmpty() && img.globalBlocks.isEmpty(),"IMAGE_PROFILE");
        require(img.minimum==(img.platform==2?0xe0000:0xb0000),"IMAGE_VERSION");
        Set<String> required=new HashSet<>(SYSTEM);
        required.addAll(GRAPHICS);
        require(img.calls.size()==required.size() && required.equals(new HashSet<>(img.calls.values())),"IMAGE_IMPORTS");
    }
    private final MachImage img;
    private final byte[] input;
    private final DeckResource resource;
    private final byte[][] heap=new byte[2][];
    private boolean opened,closed,provided,space,image,captured;
    private int position,allocations;
    private long data;
    ImageReader(MachImage img,DeckResource document) {
        validate(img);require(document!=null,"RESOURCE_REQUIRED");
        this.img=img;resource=document;input=document.copy();
    }
    private String string(long a){return img.name(img.offset(a,1,1),img.data.capacity());}
    private byte[] block(long addr,int length) {
        require(addr>=BASE && addr<BASE+4096,"HEAP_ADDRESS");
        byte[] b=heap[(int)((addr-BASE)/2048)];
        require(b!=null && length>0 && (addr&2047)<=b.length-length,"HEAP_RANGE");
        return b;
    }
    long read(long addr,int n) {
        byte[] b=block(addr,n);
        long value=0;
        for(int i=0;i<n;i++)value|=(b[(int)(addr&2047)+i]&255L)<<(i*8);
        return value;
    }
    void write(long addr,long v,int n) {
        byte[] b=block(addr,n);
        require(!provided || (addr&~2047L)!=data,"PROVIDER_READONLY");
        for(int i=0;i<n;i++)b[(int)(addr&2047)+i]=(byte)(v>>>(8*i));
    }
    void invoke(String key,long[] x,Core cpu,Display out) {
        switch(key) {
            case "_fopen":
                require(!opened && string(x[0]).equals("Input.qoi") && string(x[1]).equals("rb"),"VIRTUAL_FILE");
                opened=true;x[0]=FILE;break;
            case "_fseek":
                require(opened && !closed && x[0]==FILE && x[1]==0 && (x[2]==0 || x[2]==2),"VIRTUAL_SEEK");
                position=x[2]==2?input.length:0;x[0]=0;break;
            case "_ftell":
                require(opened && !closed && x[0]==FILE,"VIRTUAL_TELL");x[0]=position;break;
            case "_fread":
                require(opened && !closed && x[3]==FILE && x[1]==1 && x[2]==input.length && position==0,"VIRTUAL_READ");
                writeInput(x[0]);position=input.length;x[0]=position;break;
            case "_fclose":
                require(opened && !closed && x[0]==FILE,"VIRTUAL_CLOSE");closed=true;x[0]=0;break;
            case "_malloc":
                require(allocations<2 && x[0]>0 && x[0]<=1024,"ALLOC_LIMIT");
                heap[allocations]=new byte[(int)x[0]];
                x[0]=BASE+2048*allocations++;break;
            case "_free":
                require((x[0]&2047)==0 && (!provided || x[0]!=data),"FREE_ARGUMENT");
                block(x[0],1);heap[(int)((x[0]-BASE)/2048)]=null;break;
            case "_memset":
                require(x[1]==0,"CLEAR_BYTE");cpu.clearStack(x[0],x[2]);break;
            case "_CGDataProviderCreateWithData":
                require(!provided && x[0]==0 && x[3]==0 && (x[1]&2047)==0 && x[2]==4*resource.width*resource.height,"PROVIDER_ARGS");
                require(block(x[1],(int)x[2]).length==x[2],"PROVIDER_SIZE");
                provided=true;data=x[1];x[0]=PROVIDER;break;
            case "_CGColorSpaceCreateDeviceRGB":
                require(!space,"COLORSPACE");space=true;x[0]=SPACE;break;
            case "_CGImageCreate":
                require(!captured && provided && space && x[0]==resource.width && x[1]==resource.height && x[2]==8 && x[3]==32 &&
                    x[4]==4*x[0] && x[5]==SPACE && x[6]==0x4003 && x[7]==PROVIDER,"CG_IMAGE");
                // Apple ARM64: decode pointer, one-byte boolean, aligned 32-bit intent.
                require(cpu.stackArg(0,8)==0 && cpu.stackArg(8,1)==0 && cpu.stackArg(12,4)==0,"CG_IMAGE_STACK");
                snapshot(out);image=captured=true;x[0]=IMAGE;break;
            case "_CGImageRelease":
                require(image && x[0]==IMAGE,"IMAGE_RELEASE");image=false;break;
            case "_CGColorSpaceRelease":
                require(space && !image && x[0]==SPACE,"RGB_RELEASE");space=false;break;
            case "_CGDataProviderRelease":
                require(provided && !image && x[0]==PROVIDER,"PROVIDER_RELEASE");provided=false;break;
            default:throw fault("IMAGE_STUB");
        }
    }
    private void writeInput(long addr) {
        require(!provided && (addr&2047)==0,"VIRTUAL_DEST");
        System.arraycopy(input,0,block(addr,input.length),0,input.length);
    }
    void finish(int result) {
        require(result==0 && captured && closed && !provided && !space && !image &&
                heap[0]==null && heap[1]==null,"IMAGE_INCOMPLETE");
    }
    private void snapshot(Display out) {
        int w=resource.width,h=resource.height;
        out.imageWidth=w;out.imageHeight=h;
        int[] original=out.imageArgb=new int[w*h];
        for(int i=0;i<original.length;i++) {
            long v=read(data+4*i,4);
            original[i]=(int)(v&0xff00ff00L)|((int)v&255)<<16|((int)v>>>16)&255;
        }
        // Preview is a host operation. Composite straight alpha over a checkerboard.
        int scale=Math.min(WIDTH/w,HEIGHT/h),left=(WIDTH-w*scale)/2,top=(HEIGHT-h*scale)/2;
        Arrays.fill(out.pixels,0xff101820);
        for(int y=0;y<h*scale;y++)for(int x=0;x<w*scale;x++) {
            int argb=original[(y/scale)*w+x/scale],a=argb>>>24;
            int bg=((x/10+y/10)&1)==0?192:232;
            int value=0xff000000;
            for(int shift=0;shift<=16;shift+=8)
                value|=((((argb>>>shift)&255)*a+bg*(255-a)+127)/255)<<shift;
            out.pixels[(top+y)*WIDTH+left+x]=value;
        }
    }
}
