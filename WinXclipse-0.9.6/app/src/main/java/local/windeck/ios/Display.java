// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import static local.windeck.ios.MachImage.*;
import static local.windeck.ios.DeckSession.*;

final class Display {
    private static final long SCREEN=0x302L, CONTEXT=0x303L;
    static final long TOUCH=0x305L, PALETTE=0x400L;
    private final int[] colors=new int[64];
    private int colorCount;
    private final int phase;
    final double px,py;
    Display() {this(-1,0,0);}
    Display(int phase,double px,double py) {this(phase,px,py,WIDTH,HEIGHT);}
    final boolean borrowed;
    Display(int phase,double px,double py,int w,int h) {this(phase,px,py,w,h,null);}
    Display(int phase,double px,double py,int w,int h,int[] buffer) {
        borrowed=buffer!=null;
        require(!borrowed || buffer.length==w*h,"FRAME_SIZE");
        this.phase=phase;this.px=px;this.py=py;
        width=w;height=h;pixels=borrowed?buffer:new int[w*h];
    }
    boolean hasTouch() {return phase>=0;}
    private int color=0xff000000;
    private int left,top,right=WIDTH,bottom=HEIGHT;
    private final java.util.ArrayDeque<int[]> states=new java.util.ArrayDeque<>();
    int[] imageArgb;
    int imageWidth,imageHeight;
    final int width,height;
    final int[] pixels;
    final Map<String,String> labels=new LinkedHashMap<>();
    final Map<String,String> fields=new LinkedHashMap<>();
    java.util.List<Control> controls=java.util.Collections.emptyList();
    String activeField;
    boolean inputLimited;
    final Map<String,Integer> counts=new LinkedHashMap<>();
    private int fills;
    void record(String key) {
        Integer old=counts.get(key);
        counts.put(key,old==null ? 1 : old+1);
    }
    static double arg(long[] d,int i) {
        double v=Double.longBitsToDouble(d[i]);
        require(Double.isFinite(v),"NONFINITE");
        return v;
    }
    private int byteColor(double x) { return (int)Math.round(255*Math.max(0,Math.min(1,x))); }
    static int edge(double v,int max) {
        return Math.min(max,Math.max(0,(int)Math.ceil(v-.5)));
    }
    void invoke(String key,MachImage img,long[] x,long[] d) {
        invoke(key,img,x,d,null);
    }
    void invoke(String key,MachImage img,long[] x,long[] d,Core cpu) {
        record(key);
        if(img.views!=null && img.views.invoke(key,x,d,this)) return;
        if(img.loop!=null && img.loop.dispatch(key,x,d,this)) return;
        switch(key) {
            case "_objc_msgSend": {
                int pos=img.offset(x[1],1,1);
                String sel=img.name(pos,img.data.capacity());
                if(x[0]==Imports.SCREEN_CLASS && sel.equals("mainScreen")) {
                    record("+[UIScreen mainScreen]");
                    x[0]=SCREEN;
                } else if(x[0]==SCREEN && sel.equals("bounds")) {
                    record("-[UIScreen bounds]");
                    d[0]=d[1]=0;
                    d[2]=Double.doubleToRawLongBits(WIDTH);
                    d[3]=Double.doubleToRawLongBits(HEIGHT);
                } else if(x[0]==SCREEN && sel.equals("scale")) {
                    record("-[UIScreen scale]");
                    d[0]=Double.doubleToRawLongBits(1.0);
                } else if(x[0]==TOUCH && hasTouch() && sel.equals("phase")) {
                    record("-[UITouch phase]");
                    x[0]=phase;
                } else if(x[0]==TOUCH && hasTouch() && sel.equals("locationInView:")) {
                    require(x[2]==0,"VIEW");
                    record("-[UITouch locationInView:]");
                    d[0]=Double.doubleToRawLongBits(px);
                    d[1]=Double.doubleToRawLongBits(py);
                } else if(x[0]==Imports.COLOR_CLASS && sel.equals("colorWithRed:green:blue:alpha:")) {
                    require(colorCount<colors.length,"COLOR_LIMIT");
                    require(arg(d,3)==1.0,"OPAQUE_ONLY");
                    record("+[UIColor colorWithRed:green:blue:alpha:]");
                    int value=0xff000000|(byteColor(arg(d,0))<<16)|(byteColor(arg(d,1))<<8)|byteColor(arg(d,2));
                    if(img.categories>0) {
                        int id=0;
                        while(id<img.paletteSize && img.palette[id]!=value) id++;
                        require(id<img.palette.length,"PALETTE_LIMIT");
                        if(id==img.paletteSize) img.palette[img.paletteSize++]=value;
                        x[0]=PALETTE+id;
                        colorCount++;
                    } else {
                        colors[colorCount]=value;
                        x[0]=PALETTE+colorCount++;
                    }
                } else if(img.categories>0 && x[0]>=PALETTE && x[0]<PALETTE+img.paletteSize) {
                    int value=img.palette[(int)(x[0]-PALETTE)];
                    if(sel.equals("setFill")) {record("-[UIColor setFill]");color=value;}
                    else if(sel.equals("getRed:green:blue:alpha:") && cpu!=null) {
                        record("-[UIColor getRed:green:blue:alpha:]");
                        for(int i=0;i<3;i++)cpu.putScalar(x[2+i],((value>>>(16-i*8))&255)/255.0);
                        cpu.putScalar(x[5],1.0);
                        x[0]=1;
                    } else throw fault("SELECTOR");
                } else if(x[0]>=PALETTE && img.categories==0 && x[0]<PALETTE+colorCount && sel.equals("setFill")) {
                    record("-[UIColor setFill]");
                    color=colors[(int)(x[0]-PALETTE)];
                } else throw fault("SELECTOR");
                break;
            }
            case "_UIGraphicsGetCurrentContext": x[0]=CONTEXT; break;
            case "_CGContextSaveGState": {
                require(x[0]==CONTEXT,"CONTEXT");
                require(states.size()<32,"GSTATE_LIMIT");
                states.push(new int[]{color,left,top,right,bottom});
                break;
            }
            case "_CGContextRestoreGState": {
                require(x[0]==CONTEXT,"CONTEXT");
                require(!states.isEmpty(),"GSTATE_EMPTY");
                int[] state=states.pop();
                color=state[0]; left=state[1]; top=state[2]; right=state[3]; bottom=state[4];
                break;
            }
            case "_CGContextClipToRect": {
                require(x[0]==CONTEXT,"CONTEXT");
                double a=arg(d,0), b=arg(d,1), w=arg(d,2), h=arg(d,3);
                require(w>=0 && h>=0,"CLIP_SIZE");
                left=Math.max(left,edge(a,WIDTH)); top=Math.max(top,edge(b,HEIGHT));
                right=Math.min(right,edge(a+w,WIDTH)); bottom=Math.min(bottom,edge(b+h,HEIGHT));
                break;
            }
            case "_CGContextSetRGBFillColor": {
                require(x[0]==CONTEXT,"CONTEXT");
                require(arg(d,3)==1.0,"OPAQUE_ONLY");
                color=0xff000000|(byteColor(arg(d,0))<<16)|(byteColor(arg(d,1))<<8)|byteColor(arg(d,2));
                break;
            }
            case "_UIRectFill":
            case "_CGContextFillEllipseInRect":
            case "_CGContextFillRect": {
                require(key.equals("_UIRectFill") || x[0]==CONTEXT,"CONTEXT");
                require(++fills<=(img.categories>0?192:128),"FILL_LIMIT");
                double a=arg(d,0),b=arg(d,1),w=arg(d,2),h=arg(d,3);
                require(w>=0 && h>=0,"FILL_SIZE");
                int x0=edge(a,WIDTH), x1=edge(a+w,WIDTH), y0=edge(b,HEIGHT), y1=edge(b+h,HEIGHT);
                x0=Math.max(left,x0); x1=Math.min(right,x1);
                y0=Math.max(top,y0); y1=Math.min(bottom,y1);
                if(x0>=x1 || y0>=y1) break;
                if(!key.equals("_CGContextFillEllipseInRect")) {
                    for(int y=y0;y<y1;y++) Arrays.fill(pixels,y*WIDTH+x0,y*WIDTH+x1,color);
                } else if(w>0 && h>0) {
                    for(int y=y0;y<y1;y++) {
                        double dy=2*(y+.5-b)/h-1;
                        for(int u=x0;u<x1;u++) {
                            double dx=2*(u+.5-a)/w-1;
                            if(dx*dx+dy*dy<=1) pixels[y*WIDTH+u]=color;
                        }
                    }
                }
                break;
            }
            case "_CGRectContainsPoint": {
                x[0]=CGRect.containsPoint(arg(d,0),arg(d,1),arg(d,2),arg(d,3),arg(d,4),arg(d,5)) ? 1 : 0;
                break;
            }
            default: throw fault("UNSUPPORTED_STUB");
        }
    }
}
