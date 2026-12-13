package com.winlator.cmod;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** One request, one frame. No command strings, filenames or scripts cross this pipe. */
final class DeskLiteWire {
    private DeskLiteWire() {}
    static final int VIEW=1, TAP=2, WORD=3, PRESS=4, DRAG=5, RELEASE=6, SCROLL=7,
            INPUT=8, KEY=9, UNDO=10, REDO=11, ALL=12, FIND=13, SAVE=14, ACK=15,
            CLOSE=16, COPY=17, CUT=18, PING=19, SELECT=20;
    static final int OK=0, LIMIT=1, NOT_FOUND=2, IO_ERROR=3, STAGED=4, SAVED=5,
            DECLINED=6, COPIED=7, INVALID=8, BYE=9;
    static final int MAX_BYTES=65536, MAX_LINES=4096, MAX_INPUT=16384, MAX_FIND=256;
    static final int DIRTY=1, CAN_UNDO=2, CAN_REDO=4, HAS_SELECTION=8;

    /** Only the session uses copyName. It is never passed to Lite. */
    static final class Event {
        final int op,a,b;
        final byte[] bytes;
        final String copyName;
        Event(int op,int a,int b) { this(op,a,b,null,null); }
        Event(int op) { this(op,0,0); }
        private Event(int op,int a,int b,byte[] bytes,String name) {
            this.op=op; this.a=a; this.b=b; this.bytes=bytes; copyName=name;
        }
        static Event save(String name) { return new Event(SAVE,0,0,null,name); }
        static Event text(int op,String text) throws IOException {
            if (op!=INPUT && op!=FIND) throw new IOException("Unknown input type.");
            if (text.length()>MAX_INPUT || text.isEmpty()) throw new IOException("Enter 1 to 16,384 bytes.");
            text=text.replace("\r\n","\n").replace('\r','\n');
            if (op==FIND && text.indexOf('\n')>=0) throw new IOException("Find accepts one line.");
            return new Event(op,0,0,encode(text,op==FIND ? MAX_FIND : MAX_INPUT),null);
        }
        void write(OutputStream sink,int seq) throws IOException {
            int n=bytes==null?0:bytes.length;
            byte[] header=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x3245544c).putInt(seq).putInt(op).putInt(a).putInt(b).putInt(n).array();
            sink.write(header);
            if (n>0) sink.write(bytes);
            sink.flush();
        }
    }

    static final class Draw {
        final int kind,x,y,w,h,color;
        final String text;
        Draw(ByteBuffer buf) throws IOException {
            check(buf.remaining()>=24);
            kind=buf.getInt(); x=buf.getInt(); y=buf.getInt();
            w=buf.getInt(); h=buf.getInt(); color=buf.getInt();
            check(kind>=1 && kind<=4 && x>=-2000000 && x<=2000000 && y>=-150000 && y<=150000
                    && w>=0 && w<=2000000 && h>=0 && h<=150000);
            if (kind<3) { text=null; return; }
            check((kind==3 ? w==10 && h==21 : w==8 && h==18) && buf.remaining()>=4);
            int len=buf.getInt();
            check(len>0 && len<=MAX_BYTES && len<=buf.remaining());
            text=decode(buf.array(),buf.position(),len);
            check(text.indexOf('\n')<0);
            buf.position(buf.position()+len);
        }
    }

    static final class Frame {
        final int sequence,code,flags,width,height,line,column,lines,bytes,lineHeight,cell,heap;
        final Draw[] draw;
        final String selection,before,after,marked;
        final int anchor,caret;
        Frame(DataInputStream source,int expected,int op,int w,int h) throws IOException {
            byte[] head=new byte[64];
            source.readFully(head);
            ByteBuffer buf=ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            check(buf.getInt()==0x3246544c);
            sequence=buf.getInt(); code=buf.getInt(); flags=buf.getInt();
            width=buf.getInt(); height=buf.getInt(); line=buf.getInt(); column=buf.getInt();
            lines=buf.getInt(); bytes=buf.getInt();
            int size=buf.getInt(), count=buf.getInt();
            lineHeight=buf.getInt(); cell=buf.getInt();
            int extra=buf.getInt(); heap=buf.getInt();
            check(sequence==expected && code>=0 && code<=BYE && (flags&~15)==0
                    && width==w && height==h && w>=160 && h>=72 && w<=2048 && h<=2048
                    && line>=1 && line<=lines && lines<=MAX_LINES && column>=1 && column<=bytes+1
                    && bytes>=0 && bytes<=MAX_BYTES && lines<=bytes+1
                    && size>=0 && size<=196608 && count>=0 && count<=2048 && size>=24*count
                    && lineHeight==25 && cell==10 && extra>=0 && extra<=MAX_BYTES
                    && heap>0 && heap<=16*1024*1024);
            switch(op) {
                case CLOSE: check(code==BYE && count==0 && size==0); break;
                case SAVE: check(code==STAGED || code==IO_ERROR); break;
                case ACK: check(code==SAVED || code==DECLINED); break;
                case COPY: case CUT: check(code==COPIED || code==INVALID); break;
                case FIND: check(code==OK || code==NOT_FOUND || code==INVALID); break;
                case SELECT: check(code==OK || code==INVALID); break;
                case KEY: case INPUT: check(code==OK || code==LIMIT || code==INVALID); break;
                default: check(code==OK);
            }
            check((extra>0)==(code==COPIED) && (op==CLOSE || count>0));
            byte[] body=new byte[size];
            source.readFully(body);
            ByteBuffer list=ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
            if(op==CLOSE) {
                draw=new Draw[0];
                before=after=marked="";
                anchor=caret=0;
            } else {
                check(count>=2);
                draw=new Draw[count-1];
                for(int i=0;i<draw.length;i++) draw[i]=new Draw(list);
                check(list.remaining()>=24 && list.getInt()==5);
                anchor=list.getInt(); caret=list.getInt();
                int left=list.getInt(),right=list.getInt(),span=list.getInt();
                check(left>=0 && left<=192 && right>=0 && right<=192 && span>=0 && span<=192
                        && list.remaining()==left+right+span && anchor>=0 && anchor<=bytes
                        && caret>=0 && caret<=bytes && ((flags&HAS_SELECTION)!=0)==(anchor!=caret));
                int start=list.position();
                before=decode(body,start,left);
                after=decode(body,start+left,right);
                marked=decode(body,start+left+right,span);
                check(before.length()<=Math.min(anchor,caret) && after.length()<=bytes-Math.max(anchor,caret)
                        && (marked.isEmpty() || marked.length()==Math.abs(anchor-caret)));
                list.position(list.limit());
            }
            check(!list.hasRemaining());
            if(extra==0) selection=null;
            else {
                byte[] temp=new byte[extra];
                source.readFully(temp);
                selection=decode(temp,0,extra);
            }
        }
        boolean dirty() { return (flags&DIRTY)!=0; }
    }

    private static void check(boolean ok) throws IOException {
        if(!ok) throw new IOException("Invalid editor response.");
    }
    static String decode(byte[] raw,int offset,int length) throws IOException {
        String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw,offset,length)).toString();
        valid(s);
        return s;
    }
    static byte[] encode(String text,int limit) throws IOException {
        if(text.length()>limit) throw tooLong(limit);
        valid(text);
        if(!StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw new CharacterCodingException();
        byte[] data=text.getBytes(StandardCharsets.UTF_8);
        if(data.length>limit) throw tooLong(limit);
        return data;
    }
    private static IOException tooLong(int limit) {
        return new IOException(limit==MAX_FIND ? "Find accepts up to 256 UTF-8 bytes."
                : limit==MAX_INPUT ? "Paste up to 16 KiB at a time." : "Open a UTF-8 file up to 64 KiB.");
    }
    private static void valid(String s) throws IOException {
        int lines=1;
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if(c=='\n') {
                if(++lines>MAX_LINES) throw new IOException("The editor supports up to 4,096 lines.");
            } else if((c<32 && c!='\t') || c==127) throw new IOException("Unsupported control character.");
        }
    }
}
