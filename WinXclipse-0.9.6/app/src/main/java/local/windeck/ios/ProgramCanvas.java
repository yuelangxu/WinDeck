// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.*;
import java.util.*;
import java.util.zip.InflaterInputStream;
import static local.windeck.ios.MachImage.require;

/** Opaque ARGB target. Only the masks shipped with this host build can be decoded. */
final class ProgramCanvas {
    private static final String EXTRA="•–−·";
    private static final class Glyph {
        final int w,h,x,y,advance;
        final byte[] alpha;
        Glyph(DataInputStream in)throws IOException{
            w=in.readUnsignedByte();h=in.readUnsignedByte();x=in.readByte();y=in.readByte();advance=in.readUnsignedByte();
            require(w<=64&&h<=64&&advance>0,"FONT_MASK");
            alpha=new byte[(w*h+1)/2];in.readFully(alpha);
        }
    }
    private static final class Face {
        final int size;
        final boolean bold;
        final Glyph[] glyphs=new Glyph[95+EXTRA.length()];
        Face(DataInputStream in)throws IOException{
            size=in.readUnsignedByte();bold=in.readBoolean();
            for(int i=0;i<glyphs.length;i++)glyphs[i]=new Glyph(in);
        }
        Glyph glyph(char c){
            if(c=='＋')c='+';
            if(c>=32&&c<127)return glyphs[c-32];
            int extra=EXTRA.indexOf(c);
            return glyphs[extra<0?'?'-32:95+extra];
        }
        int advance(char c){return c=='✅'?size+1:glyph(c).advance;}
    }
    private static Face[] load(){
        StringBuilder raw=new StringBuilder();
        for(String part:ProgramMasks.DATA)raw.append(part);
        byte[] data=Base64.getDecoder().decode(raw.toString());
        try(DataInputStream in=new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))){
            int n=in.readUnsignedByte();require(n>0&&n<=16,"FACE_COUNT");
            Face[] all=new Face[n];
            for(int i=0;i<n;i++)all[i]=new Face(in);
            require(in.read()==-1,"FONT_LENGTH");return all;
        }catch(IOException e){throw new IllegalStateException("HOST_FONT",e);}
    }
    private static final Face[] FACES=load();
    private static Face face(int px,boolean bold){
        Face nearest=null;int score=Integer.MAX_VALUE;
        for(Face f:FACES){
            int d=Math.abs(f.size-px)*2+(f.bold==bold?0:3);
            if(d<score){score=d;nearest=f;}
        }
        return nearest;
    }
    static int height(int size){return (size*5+3)/4;}
    static int width(String text,int size,boolean bold){
        Face font=face(size,bold);
        int w=0;for(int i=0;i<text.length();i++)w+=font.advance(text.charAt(i));
        return w;
    }
    static List<String> wrap(String text,int size,boolean bold,int width,int limit){
        require(width>0&&text.length()<=2048,"LINE_SIZE");
        Face font=face(size,bold);
        ArrayList<String> rows=new ArrayList<>();
        int start=0;
        do{
            int i=start,last=-1,advance=0;
            while(i<text.length()&&text.charAt(i)!='\n'){
                char c=text.charAt(i);int next=advance+font.advance(c);
                if(c==' ')last=i;
                if(next>width)break;
                advance=next;i++;
            }
            if(i<text.length()&&text.charAt(i)!='\n'&&last>start){
                i=last;
                // Avoid leaving a short trailing word alone on a new line.
                if(limit==0&&text.length()-i<8&&text.indexOf('\n',i)<0){
                    int prev=text.lastIndexOf(' ',i-1);
                    if(prev>start&&width(text.substring(prev+1),size,bold)<=width)i=prev;
                }
            }
            require(i==text.length()||i>start||text.charAt(i)=='\n',"LINE_WIDTH");
            rows.add(text.substring(start,i));
            require(rows.size()<=64,"LINE_COUNT");
            if(i>=text.length()||rows.size()==limit)break;
            start=i;
            if(text.charAt(i)=='\n')start++;
            else while(start<text.length()&&text.charAt(start)==' ')start++;
        }while(start<text.length());
        return rows;
    }
    final int w,h;
    private final int[] pixels;
    private int top,bottom;
    ProgramCanvas(Display f,int background){
        w=f.width;h=f.height;pixels=f.pixels;top=0;bottom=h;
        Arrays.fill(pixels,0xff000000|background);
    }
    void clip(int a,int b){top=Math.max(0,a);bottom=Math.min(b,h);}
    private static int over(int dst,int src,int a){
        int mix=255-a;
        int r=(((src>>16)&255)*a+((dst>>16)&255)*mix+127)/255;
        int g=(((src>>8)&255)*a+((dst>>8)&255)*mix+127)/255;
        int b=((src&255)*a+(dst&255)*mix+127)/255;
        return 0xff000000|(r<<16)|(g<<8)|b;
    }
    private void dot(int x,int y,int color,int a){
        if(x>=0&&x<w&&y>=top&&y<bottom&&a>0){
            int i=y*w+x;pixels[i]=a==255?color:over(pixels[i],color,a);
        }
    }
    void rect(int x,int y,int width,int height,int radius,int color){
        int a=color>>>24;
        if(width<=0||height<=0||a==0)return;
        int rad=Math.min(radius,Math.min(width,height)/2);
        for(int row=Math.max(top,y);row<Math.min(y+height,bottom);row++){
            double d=rad-.5-Math.min(row-y,y+height-row-1);
            double inset=d<=0?0:rad-Math.sqrt(rad*rad-d*d);
            int off=(int)inset,left=x+off,right=x+width-off;
            if(inset!=off){
                int coverage=(int)Math.round((1+off-inset)*a);
                dot(left++,row,color,coverage);dot(--right,row,color,coverage);
            }
            left=Math.max(0,left);right=Math.min(w,right);
            if(left>=right)continue;
            if(a==255)Arrays.fill(pixels,row*w+left,row*w+right,color);
            else for(int p=row*w+left;p<row*w+right;p++)pixels[p]=over(pixels[p],color,a);
        }
    }
    void stroke(int x0,int y0,int x1,int y1,double radius,int color){
        int dx=x1-x0,dy=y1-y0;
        double n=Math.max(1,dx*dx+dy*dy);
        int e=(int)Math.ceil(radius);
        for(int y=Math.min(y0,y1)-e;y<=Math.max(y0,y1)+e;y++){
            for(int x=Math.min(x0,x1)-e;x<=Math.max(x0,x1)+e;x++){
                double t=Math.max(0,Math.min(1,((x-x0)*dx+(y-y0)*dy)/n));
                double ax=x-x0-dx*t,ay=y-y0-dy*t;
                double cover=Math.min(1,radius+.5-Math.sqrt(ax*ax+ay*ay));
                dot(x,y,color,(int)Math.round(cover*(color>>>24)));
            }
        }
    }
    private void check(int x,int y,int size){
        int d=size-1;
        rect(x,y,d,d,d/3,0xff0e9565);
        stroke(x+3,y+d/2,x+d*2/5,y+d-4,.8,0xffffffff);
        stroke(x+d*2/5,y+d-4,x+d-3,y+3,.8,0xffffffff);
    }
    void line(String text,int x,int y,int width,int height,int size,boolean bold,int align,int color){
        if(y>=bottom||y+height<=top)return;
        Face font=face(size,bold);
        int left=x;
        if(align!=0)x+=Math.max(0,width-width(text,size,bold))/(align==1?2:1);
        int baseline=y+(height+(font.size*71+50)/100)/2;
        for(int i=0;i<text.length();i++){
            char ch=text.charAt(i);
            if(ch=='✅'){
                check(x,y+(height-font.size)/2,font.size);x+=font.advance(ch);continue;
            }
            Glyph g=font.glyph(ch);
            int l=x+g.x,t=baseline+g.y;
            for(int gy=Math.max(0,top-t);gy<Math.min(g.h,bottom-t);gy++){
                for(int gx=Math.max(0,left-l);gx<Math.min(g.w,left+width-l);gx++){
                    int idx=gy*g.w+gx;
                    int a=(g.alpha[idx/2]>>>((1-(idx&1))*4))&15;
                    if(a>0)dot(l+gx,t+gy,color,a*17);
                }
            }
            x+=g.advance;
        }
    }
}
