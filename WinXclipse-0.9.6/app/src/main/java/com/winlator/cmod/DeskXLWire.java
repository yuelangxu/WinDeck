package com.winlator.cmod;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Fixed XLQ2 requests and lossless XLR2 rows from the private SDL window. */
final class DeskXLWire {
    static final int VIEW=1,TAP=2,INPUT=3,UNDO=4,REDO=5,SAVE=6,ACK=7,CLOSE=8,
            SCROLL=10,WORD=11,ALL=12,PRESS=18,DRAG=19,RELEASE=20,PING=21,
            KEY=22,COPY=23,CUT=24,FIND=25,SELECT=26;
    static final int OK=0,LIMIT=1,NOT_FOUND=2,IO_ERROR=3,STAGED=4,SAVED=5,DECLINED=6,
            COPIED=7,INVALID=8,BYE=9;
    static final int DIRTY=1,CAN_UNDO=2,CAN_REDO=4,HAS_SELECTION=8;
    static final int MAX_BYTES=32768,MAX_LINES=2048,MAX_INPUT=4096,MAX_FIND=256;
    private DeskXLWire() {}

    static final class Event {
        final int op,a,b;
        final byte[] bytes;
        final String copyName;
        Event(int op,int a,int b) { this(op,a,b,null,null); }
        Event(int op) { this(op,0,0); }
        private Event(int op,int a,int b,byte[] bytes,String name) {
            this.op=op; this.a=a; this.b=b; this.bytes=bytes; copyName=name;
        }
        // Presentation metadata, deliberately separate from the save target.
        Event caption(String label) {
            if(op!=VIEW && !(op==ACK && a==1))throw new IllegalStateException("Not a caption event.");
            if(label==null||label.isEmpty()||label.length()>512||label.equals(".")||label.equals("..")||
                    label.indexOf('/')>=0||label.indexOf('\\')>=0||label.indexOf('\n')>=0||label.indexOf('\t')>=0)
                return this;
            try {return new Event(op,a,b,encode(label,512),null);}
            catch(IOException invalid){return this;}
        }
        static Event save(String name) { return new Event(SAVE,0,0,null,name); }
        static Event text(int op,String text) throws IOException {
            if(op!=INPUT && op!=FIND) throw new IOException("Unknown input type.");
            if(text==null || text.isEmpty() || text.length()>MAX_INPUT)
                throw new IOException("Enter 1 to 4,096 UTF-8 bytes.");
            text=text.replace("\r\n","\n").replace('\r','\n');
            if(op==FIND && text.indexOf('\n')>=0) throw new IOException("Find accepts one line.");
            return new Event(op,0,0,encode(text,op==FIND?MAX_FIND:MAX_INPUT),null);
        }
        void write(OutputStream out,int seq) throws IOException {
            int n=bytes==null?0:bytes.length;
            if(op==VIEW) check(a>=240 && a<=960 && b>=160 && b<=640);
            out.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x32514c58).putInt(seq).putInt(op).putInt(a).putInt(b).putInt(n).array());
            if(n!=0)out.write(bytes);
            out.flush();
        }
    }

    static final class Frame {
        final int sequence,code,flags,width,height,line,column,lines,bytes,lineHeight,heap;
        final int x,y,top,bottom,anchor,caret,firstRow,lastRow;
        final String before,after,marked,selection;
        final byte[] pixels;
        boolean dirty() { return (flags&DIRTY)!=0; }

        Frame(DataInputStream input,int seq,int op,int w,int h) throws IOException {
            byte[] header=new byte[96]; input.readFully(header);
            ByteBuffer buf=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            check(buf.getInt()==0x32524c58);
            sequence=buf.getInt();
            check(sequence==seq);
            code=buf.getInt();flags=buf.getInt();width=buf.getInt();height=buf.getInt();
            line=buf.getInt();column=buf.getInt();bytes=buf.getInt();x=buf.getInt();y=buf.getInt();
            lineHeight=buf.getInt();top=buf.getInt();bottom=buf.getInt();
            int count=buf.getInt(),size=buf.getInt();
            anchor=buf.getInt();caret=buf.getInt();
            int left=buf.getInt(),right=buf.getInt(),span=buf.getInt(),extra=buf.getInt();
            lines=buf.getInt();heap=buf.getInt();
            check(width==w && height==h && width>=240 && width<=960 && height>=160 && height<=640
                    && (flags&~15)==0 && line>=1 && line<=lines && lines<=MAX_LINES
                    && column>=1 && column<=bytes+1 && lines<=bytes+1 && bytes>=0 && bytes<=MAX_BYTES
                    && lineHeight>=8 && lineHeight<=96 && top>=0 && top<bottom && bottom<=height
                    && x>=-2000000 && x<=2000000 && y>=-200000 && y<=200000
                    && count>=0 && count<=width*height && size>=12*count && (size&3)==0
                    && size<=4*(width*height+height*2) && heap>0 && heap<=64*1024*1024
                    && anchor>=0 && anchor<=bytes && caret>=0 && caret<=bytes
                    && left>=0 && left<=192 && right>=0 && right<=192 && span>=0 && span<=192
                    && extra>=0 && extra<=MAX_BYTES && (extra>0)==(code==COPIED)
                    && ((flags&HAS_SELECTION)!=0)==(anchor!=caret));
            switch(op) {
                case CLOSE: check(code==BYE && size==0 && count==0);break;
                case SAVE: check(code==STAGED || code==IO_ERROR);break;
                case ACK: check(code==SAVED || code==DECLINED);break;
                case COPY: case CUT: check(code==COPIED || code==INVALID);break;
                case FIND: check(code==OK || code==NOT_FOUND || code==INVALID);break;
                case INPUT: case KEY: check(code==OK || code==INVALID || code==LIMIT);break;
                case SELECT: check(code==OK || code==INVALID);break;
                default: check(code==OK);
            }
            byte[] context=new byte[left+right+span+extra];
            input.readFully(context);
            before=decode(context,0,left);after=decode(context,left,right);
            marked=decode(context,left+right,span);
            selection=decode(context,left+right+span,extra);
            check(before.length()<=Math.min(anchor,caret) && after.length()<=bytes-Math.max(anchor,caret)
                    && (marked.isEmpty() || marked.length()==Math.abs(anchor-caret)));
            pixels=new byte[size];
            input.readFully(pixels);
            ByteBuffer rows=ByteBuffer.wrap(pixels).order(ByteOrder.LITTLE_ENDIAN);
            int pos=0,first=-1;
            for(int i=0;i<count;i++) {
                check(rows.remaining()>=12);
                int index=rows.getInt(),k=rows.getInt();
                check(index>=0 && index<width*height && k!=0 && k>=-width && k<=width
                       && (index==pos || (op!=VIEW && index>pos && index%width==0 && pos%width==0))
                       && Math.abs(k)<=width-index%width);
                if(i==0)first=index;
                int n=k<0?1:k;
                check(rows.remaining()>=4*n);
                rows.position(rows.position()+4*n);
                pos=index+Math.abs(k);
            }
            check(!rows.hasRemaining() && pos%width==0 && (op!=VIEW || pos==width*height));
            firstRow=first<0?0:first/width;
            lastRow=pos/width;
        }
    }

    private static void check(boolean ok) throws IOException {
        if(!ok) throw new IOException("Invalid Lite XL window data.");
    }
    static byte[] encode(String text,int limit) throws IOException {
        if(text.length()>limit)throw tooLong(limit);
        valid(text);
        if(!StandardCharsets.UTF_8.newEncoder().canEncode(text))throw new IOException("Invalid text.");
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>limit)throw tooLong(limit);
        return bytes;
    }
    static String decode(byte[] bytes,int start,int len) throws IOException {
        String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes,start,len)).toString();
        valid(s);
        return s;
    }
    private static IOException tooLong(int limit) {
        return new IOException(limit==MAX_FIND?"Find accepts up to 256 UTF-8 bytes."
                :limit==MAX_INPUT?"Paste up to 4 KiB at a time.":"Open a UTF-8 file up to 32 KiB.");
    }
    private static void valid(String s) throws IOException {
        int lines=1;
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if(c=='\n') {
                if(++lines>MAX_LINES) throw new IOException("Lite XL supports up to 2,048 lines.");
            } else if(c<32 && c!='\t' || c==127)throw new IOException("Unsupported control character.");
        }
    }
}
