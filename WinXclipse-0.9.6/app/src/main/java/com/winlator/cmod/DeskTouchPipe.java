package com.winlator.cmod;

import android.graphics.Bitmap;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** One reader on the worker. Bitmap allocation and mutation on the UI thread only.
 * Every span is consumed before publishing, even when an older draw is skipped. */
final class DeskTouchPipe {
    private static final int MAX=854*480*2;
    private final ByteBuffer header=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer reply=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
    private byte[] staging;
    private ByteBuffer pixels;
    private int w,h;
    private long revision;
    int frames;
    long bytes;
    private static void read(InputStream input,byte[] b,int off,int left) throws IOException {
        while(left>0) {
            int n=input.read(b,off,left);
            if(n<=0)throw new IOException("The Linux frame was interrupted.");
            off+=n;
            left-=n;
        }
    }
    // Returns -1 on a clean boundary, 0 for no pixel changes, 1 for a span and 2 for a new size.
    int next(InputStream input) throws IOException {
        int b=input.read();
        if(b<0)return -1;
        header.array()[0]=(byte)b;
        read(input,header.array(),1,23);
        int width=header.getInt(8),height=header.getInt(12),y=header.getInt(16),rows=header.getInt(20);
        boolean reset=w!=width || h!=height;
        if(header.getInt(0)!=0x31544457 || header.getInt(4)!=frames+1 ||
                !((width==640 && height==360) || (width==853 && height==480)) ||
                y<0 || y>height || rows<0 || rows>height-y || (reset && rows!=height))
            throw new IOException("Unexpected Linux frame.");
        int pitch=((width+1)&~1)*2,n=pitch*rows;
        if(n>MAX)throw new IOException("Invalid Linux image size.");
        if(n!=0) {
            if(staging==null || staging.length<pitch*height)staging=new byte[pitch*height];
            read(input,staging,0,n);
            synchronized(this) {
                if(reset)pixels=ByteBuffer.allocate(pitch*height);
                System.arraycopy(staging,0,pixels.array(),y*pitch,n);
                w=width;
                h=height;
                revision++;
            }
            bytes+=n;
        }
        frames++;
        return reset?2:n!=0?1:0;
    }
    static final class Front {
        Bitmap image;
        int width,height;
        long revision;
    }
    synchronized void copy(Front f) {
        if(f.revision==revision || pixels==null)return;
        int padded=(w+1)&~1;
        if(f.image==null || f.width!=w || f.height!=h)
            f.image=Bitmap.createBitmap(padded,h,Bitmap.Config.RGB_565);
        pixels.rewind();
        f.image.copyPixelsFromBuffer(pixels);
        f.width=w;f.height=h;f.revision=revision;
    }
    int width() {return w;}
    int height() {return h;}
    void reply(OutputStream out,int op,int x,int y,boolean resumed) throws IOException {
        reply.putInt(0,frames).putInt(4,op).putInt(8,x).putInt(12,y).putInt(16,resumed?1:0);
        out.write(reply.array());
        out.flush();
    }
}
