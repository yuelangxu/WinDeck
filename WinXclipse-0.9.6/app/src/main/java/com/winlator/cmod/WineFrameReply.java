package com.winlator.cmod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Fixed-size reply from the windowless WinSwitch helper, in Wine pixels. */
final class WineFrameReply {
    static final int SIZE=80;
    static final String EXE="D:\\Bench\\WinSwitch.exe";
    private static final int CHROME=0x00c70000;
    final int error;
    final Bounds before,after;

    static String command(long handle,boolean restore,String nonce) {
        if(handle<1 || handle>0xffffffffL || nonce==null || !nonce.matches("[a-f0-9]{14}"))
            throw new IllegalArgumentException("Window request");
        return (restore?"/r ":"/b ")+handle+" "+nonce;
    }
    static final class Bounds {
        final int w,h,cw,ch,left,top,menu,style;
        Bounds(ByteBuffer b) {
            w=b.getInt(); h=b.getInt(); cw=b.getInt(); ch=b.getInt();
            left=b.getInt(); top=b.getInt(); menu=b.getInt(); style=b.getInt();
        }
        boolean valid() {
            return cw>0 && ch>0 && w<=32767 && h<=32767 && w>=cw && h>=ch
                    && left>=0 && left<=w-cw && menu>=0 && top>=menu && top<=h-ch;
        }
        boolean bare() {
            return (style&CHROME)==0 && left==0 && top==menu && cw==w && ch+menu==h;
        }
        boolean decorated() {
            return (style&0xc00000)==0xc00000 && left>0 && top>menu && w>cw && h>ch+menu;
        }
        @Override public String toString() {
            return w+"x"+h+" client="+cw+"x"+ch+" inset="+left+","+(top-menu)+" menu="+menu+" style="+Integer.toHexString(style);
        }
    }
    WineFrameReply(byte[] data,long handle,boolean restore) {
        if(data.length!=SIZE)throw new IllegalArgumentException("Reply length");
        ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if(b.getInt()!=1 || Integer.toUnsignedLong(b.getInt())!=handle || b.getInt()!=(restore?1:0))
            throw new IllegalArgumentException("Reply identity");
        error=b.getInt(); before=new Bounds(b); after=new Bounds(b);
        if(error==0 && (!before.valid() || !after.valid() || before.cw!=after.cw || before.ch!=after.ch
                || before.menu!=after.menu || (restore ? !(before.bare() && after.decorated())
                                                     : !(before.decorated() && after.bare()))))
            throw new IllegalArgumentException("Reply geometry");
    }
}
