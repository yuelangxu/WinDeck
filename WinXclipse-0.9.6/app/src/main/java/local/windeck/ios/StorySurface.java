// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.Arrays;
import static local.windeck.ios.MachImage.*;

/** Opaque fixed frames and a small original stroke alphabet. No system fonts or Apple artwork. */
final class StorySurface {
    private final StoryLayout scene;
    private final int[] base,keyboard;
    StorySurface(StoryLayout scene) {
        this.scene=scene;
        base=new int[scene.width*scene.height];
        Arrays.fill(base,scene.background);
        for(StoryLayout.Item item:scene.items) {
            if(item.bg!=0)fill(base,item,item.bg);
            if(scene.modern && item.button)outline(base,item,1,item.fg);
            if(item.button || item.outlet==null)draw(base,item,item.text,item.outlet==null);
        }
        if(scene.title!=null) {
            rect(base,0,0,scene.width,64,0,0xfff6f7f9);
            rect(base,0,63,scene.width,1,0,0xffc9d0da);
            line(base,53,16,214,48,17,scene.title,0xff20232b,true,true);
        }
        keyboard=scene.hasFields?new int[(scene.height-scene.padTop)*scene.width]:null;
        if(keyboard!=null) {
            rect(keyboard,0,0,scene.width,scene.height-scene.padTop,0,0xffe2e6ed);
            rect(keyboard,0,0,scene.width,1,0,0xffc2c8d3);
            for(int key=0;key<DecimalPad.KEYS.length;key++) {
                int x=DecimalPad.left(scene,key),y=DecimalPad.top(scene,key)-scene.padTop,w=DecimalPad.width(scene,key);
                boolean side=key%4==3,done=key==14;
                rect(keyboard,x,y+1,w,DecimalPad.height(scene),8,0xffb6beca);
                rect(keyboard,x,y,w,DecimalPad.height(scene),8,done?0xff1565dc:side?0xffc8d2e1:0xffffffff);
                line(keyboard,x,y,w,DecimalPad.height(scene),done?19:side?17:25,DecimalPad.KEYS[key],
                        done?0xffffffff:0xff131c2a,done,true);
            }
        }
    }
    java.util.List<DeckSession.Control> controls(String[] texts,StoryLayout.Item pressed,DecimalPad pad) {
        java.util.List<DeckSession.Control> items=new java.util.ArrayList<>();
        for(int i=0;i<scene.items.length;i++) {
            StoryLayout.Item v=scene.items[i];
            if(pad!=null && pad.focused>=0 && v.y>=scene.padTop)continue;
            if(v.slider) {
                items.add(new DeckSession.Control(v,pad.app.window.values[i],pad.fieldDown(i)));
                continue;
            }
            if(!v.button && !v.field)continue;
            items.add(new DeckSession.Control(v.field?DeckSession.Control.Role.FIELD:DeckSession.Control.Role.BUTTON,
                    texts[i],v.outlet,v.field?v.placeholder:null,v.x,v.y,v.w,v.h,
                    v.field && pad.focused==i,pad!=null?pad.fieldDown(i):pressed==v));
        }
        if(pad!=null)pad.describe(items);
        return java.util.Collections.unmodifiableList(items);
    }
    void render(Display display,String[] texts,boolean[] fitting,StoryLayout.Item pressed,DecimalPad pad) {
        int[] pixels=display.pixels;
        System.arraycopy(base,0,pixels,0,base.length);
        if(pad!=null && pad.rightButton)line(pixels,263,16,54,48,16,"Done",0xff1368d8,true,true);
        if(pad!=null && pad.focused>=0) {
            int at=scene.padTop*scene.width;
            System.arraycopy(keyboard,0,pixels,at,keyboard.length);
            int key=pad.pressed;
            if(key>=0 && key<DecimalPad.KEYS.length) {
                int left=DecimalPad.left(scene,key),top=DecimalPad.top(scene,key);
                for(int y=top;y<top+DecimalPad.height(scene);y++)for(int x=left;x<left+DecimalPad.width(scene,key);x++) {
                    int p=y*scene.width+x;
                    pixels[p]=blend(pixels[p],0xff0a326d,44);
                }
            }
        }
        for(int i=0;i<scene.items.length;i++) {
            StoryLayout.Item item=scene.items[i];
            if(pad!=null && pad.focused>=0 && item.y>=scene.padTop)continue;
            if(item.slider) {
                slider(pixels,item,pad.app.window.values[i],pad.fieldDown(i));
            } else if(item.button) {
                if(item==pressed || (pad!=null && pad.fieldDown(i))) {
                    for(int y=item.y;y<item.y+item.h;y++)for(int x=item.x;x<item.x+item.w;x++) {
                        int p=y*scene.width+x;
                        pixels[p]=blend(pixels[p],0xff000000,55);
                    }
                }
            } else if(item.field) {
                boolean active=pad.focused==i;
                display.fields.put(item.outlet,texts[i]);
                if(active)display.activeField=item.outlet;
                rect(pixels,item.x,item.y,item.w,item.h,6,active?0xff1674df:0xffc8d0db);
                int n=active?2:1;
                rect(pixels,item.x+n,item.y+n,item.w-2*n,item.h-2*n,6-n,0xffffffff);
                boolean empty=texts[i].isEmpty();
                line(pixels,item.x+6,item.y,item.w-12,item.h,item.font,empty?item.placeholder:texts[i],
                    empty?0xff778493:item.fg,false,item.centered);
            } else if(item.outlet!=null) {
                display.labels.put(item.outlet,texts[i]);
                if(scene.modern && pad.app.window.borderWidth[i]>0) {
                    int margin=pad.app.window.borderWidth[i];
                    outline(pixels,item,margin,pad.app.window.borderColor[i]);
                    line(pixels,item.x+margin+3,item.y,item.w-2*margin-6,item.h,item.font,texts[i],item.fg,false,item.centered);
                } else draw(pixels,item,texts[i],fitting[i] || pad!=null);
            }
        }
    }
    private void outline(int[] pixels,StoryLayout.Item item,int n,int color) {
        if(color==0 || n<=0)return;
        rect(pixels,item.x,item.y,item.w,n,0,color);
        rect(pixels,item.x,item.y+item.h-n,item.w,n,0,color);
        rect(pixels,item.x,item.y,n,item.h,0,color);
        rect(pixels,item.x+item.w-n,item.y,n,item.h,0,color);
    }
    private void slider(int[] pixels,StoryLayout.Item item,float value,boolean pressed) {
        int y=item.y+item.h/2,left=item.x+14,track=WindowScene.track(item);
        int amount=(int)Math.round(track*WindowScene.share(item,value));
        int x=left+amount;
        rect(pixels,left,y-2,track,5,2,0xffdfebeb);
        if(amount>0)rect(pixels,left,y-2,amount,5,Math.min(2,amount/2),item.fg);
        int radius=Math.min((item.h-2)/2,pressed?14:12);
        rect(pixels,x-radius,y-radius+1,radius*2,radius*2,radius,0xff619a92);
        rect(pixels,x-radius,y-radius,radius*2,radius*2,radius,pressed?0xffe5fbff:0xffffffff);
    }
    private void rect(int[] dst,int x,int y,int w,int h,int radius,int color) {
        for(int j=0;j<h;j++) {
            double dy=Math.max(0,radius-.5-Math.min(j,h-j-1));
            int inset=dy==0?0:(int)Math.round(radius-Math.sqrt(radius*radius-dy*dy));
            int start=(j+y)*scene.width+x;
            Arrays.fill(dst,start+inset,start+w-inset,color);
        }
    }
    private static double advance(char c) {
        if(c==' ' || c=='.' || c=='i' || c=='l' || c=='I')return .30;
        if(c=='t' || c=='f' || c=='r')return .43;
        if(c=='w' || c=='m' || c=='M')return .68;
        return .575;
    }
    private void line(int[] dst,int x,int y,int w,int h,int font,String s,int color,boolean bold,boolean center) {
        double units=0;
        for(int i=0;i<s.length();i++)units+=advance(s.charAt(i));
        if(units==0)return;
        double size=Math.min(font,Math.min(Math.max(1,w-1)/units,h/1.08));
        double scale=size*.0075,top=y+(h-100*scale)*.5;
        double left=x+(center?(w-size*units)*.5:0);
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            double dx=size*advance(c);
            Glyph glyph=new Glyph(dst,scene.width,x,y,w,h,bold,color,left+(dx-60*scale)*.5,top,scale);
            glyph.draw(c);
            left+=dx;
        }
    }
    private void fill(int[] pixels,StoryLayout.Item item,int color) {
        for(int y=item.y;y<item.y+item.h;y++) {
            int a=y*scene.width+item.x;
            Arrays.fill(pixels,a,a+item.w,color);
        }
    }
    private static int blend(int a,int b,int t) {
        int u=256-t;
        return 0xff000000|((((a&0xff00ff)*u+(b&0xff00ff)*t)>>>8)&0xff00ff)|
            ((((a&0x00ff00)*u+(b&0x00ff00)*t)>>>8)&0xff00);
    }
    private void draw(int[] pixels,StoryLayout.Item item,String text,boolean fit) {
        if(text.isEmpty())return;
        if(scene.hasFields && text.indexOf('\n')<0) {
            line(pixels,item.x,item.y,item.w,item.h,item.font,text,item.fg,item.button,item.centered);
            return;
        }
        String[] lines=text.split("\\n",-1);
        int longest=1;
        for(String line:lines)longest=Math.max(longest,line.length());
        double size=item.font;
        if(fit)size=Math.min(size,Math.min((item.w-2)/(.575*longest),item.h/(1.12*lines.length)));
        double scale=size*.0075,advance=size*.575,spacing=size*1.12;
        double top=item.y+(item.h-(lines.length-1)*spacing-100*scale)*.5;
        for(String line:lines) {
            double left=item.x+(item.button?(item.w-line.length()*advance)*.5:0);
            for(int i=0;i<line.length();i++) {
                Glyph pen=new Glyph(pixels,scene.width,item,left+i*advance+(advance-60*scale)*.5,top,scale);
                pen.draw(line.charAt(i));
            }
            top+=spacing;
        }
    }
    // Stroke coordinates use a 60 x 100 em. Accumulate the maximum coverage at joins.
    private static final class Glyph {
        final int[] pixels;
        final int stride,x0,y0,w,h,color;
        final double scale,r,ox,oy;
        final byte[] mask;
        double x,y;
        Glyph(int[] pixels,int stride,StoryLayout.Item item,double left,double top,double s) {
            this(pixels,stride,item.x,item.y,item.w,item.h,item.button,item.fg,left,top,s);
        }
        Glyph(int[] pixels,int stride,int x0b,int y0b,int cw,int ch,boolean bold,int fg,double left,double top,double s) {
            this.pixels=pixels;this.stride=stride;
            ox=left;oy=top;scale=s;r=(bold?7.7:5.1)*s;
            x0=Math.max(x0b,(int)Math.floor(left-r-1));
            y0=Math.max(y0b,(int)Math.floor(top-r-1));
            w=Math.max(0,Math.min(x0b+cw,(int)Math.ceil(left+60*s+r+1))-x0);
            h=Math.max(0,Math.min(y0b+ch,(int)Math.ceil(top+117*s+r+1))-y0);
            mask=new byte[w*h];color=fg;
        }
        Glyph move(double u,double v){x=u;y=v;return this;}
        Glyph line(double u,double v) {
            double a=ox-x0+x*scale,b=oy-y0+y*scale,dx=(u-x)*scale,dy=(v-y)*scale;
            double len=dx*dx+dy*dy;
            int i0=Math.max(0,(int)Math.floor(Math.min(a,a+dx)-r-1)),i1=Math.min(w,(int)Math.ceil(Math.max(a,a+dx)+r+1));
            int j0=Math.max(0,(int)Math.floor(Math.min(b,b+dy)-r-1)),j1=Math.min(h,(int)Math.ceil(Math.max(b,b+dy)+r+1));
            for(int j=j0;j<j1;j++)for(int i=i0;i<i1;i++) {
                double rx=i+.5-a,ry=j+.5-b;
                double t=len==0?0:Math.max(0,Math.min(1,(rx*dx+ry*dy)/len));
                rx-=dx*t; ry-=dy*t;
                int alpha=(int)Math.min(255,256*(r+.5-Math.sqrt(rx*rx+ry*ry)));
                int at=j*w+i;
                if(alpha>(mask[at]&255))mask[at]=(byte)alpha;
            }
            return move(u,v);
        }
        Glyph q(double a,double b,double u,double v) {
            double oldX=x,oldY=y;
            for(int i=1;i<=9;i++) {
                double t=i/9.0,f=1-t;
                line(oldX*f*f+2*a*f*t+u*t*t,oldY*f*f+2*b*f*t+v*t*t);
            }
            return this;
        }
        void draw(char ch) {
            switch(ch) {
                case '0':move(30,5).q(4,5,4,50).q(4,95,30,95).q(56,95,56,50).q(56,5,30,5);break;
                case '1':move(11,23).line(35,5).line(35,95);break;
                case '2':move(5,26).q(9,5,31,5).q(55,5,55,27).q(55,41,39,56).line(4,94).line(56,94);break;
                case '3':move(6,22).q(11,5,30,5).q(54,5,54,26).q(54,47,27,47).line(22,47)
                    .q(57,46,57,71).q(57,95,30,95).q(7,95,3,76);break;
                case '4':move(45,95).line(45,6).line(39,6).line(1,66).line(59,66);break;
                case '5':move(52,6).line(11,6).line(7,46).q(14,37,30,37).q(56,37,56,65)
                    .q(56,95,30,95).q(9,95,4,77);break;
                case '6':move(53,20).q(47,5,31,5).q(4,5,4,55).q(4,95,31,95).q(56,95,56,67)
                    .q(56,41,31,41).q(6,41,5,68);break;
                case '7':move(4,6).line(56,6).line(17,95);break;
                case '8':move(30,47).q(7,45,7,25).q(7,5,30,5).q(53,5,53,25).q(53,44,30,47)
                    .q(3,49,3,71).q(3,95,30,95).q(57,95,57,71).q(57,49,30,47);break;
                case '9':move(7,80).q(13,95,29,95).q(56,95,56,45).q(56,5,29,5).q(4,5,4,33)
                    .q(4,59,29,59).q(54,59,55,32);break;
                case 'A':move(2,94).line(30,5).line(58,94).move(12,64).line(48,64);break;
                case 'B':move(6,95).line(6,5).line(30,5).q(54,5,54,26).q(54,48,30,48).line(6,48)
                    .move(30,48).q(57,48,57,71).q(57,95,30,95).line(6,95);break;
                case ':':move(29,35).line(31,35).move(29,88).line(31,88);break;
                case '%':move(3,93).line(58,7)
                    .move(14,7).q(3,7,3,22).q(3,37,14,37).q(25,37,25,22).q(25,7,14,7)
                    .move(46,63).q(35,63,35,78).q(35,93,46,93).q(57,93,57,78).q(57,63,46,63);break;
                case '$':move(30,1).line(30,99).move(51,22).q(43,13,30,13).q(7,13,7,33).q(7,45,31,50)
                    .q(54,56,54,69).q(54,87,30,87).q(15,87,5,76);break;
                case 'C':move(57,24).q(51,5,31,5).q(2,5,2,50).q(2,95,31,95).q(51,95,57,76);break;
                case '+':move(30,22).line(30,78).move(2,50).line(58,50);break;
                case '-':move(5,50).line(55,50);break;
                case 'x':move(7,33).line(53,92).move(7,92).line(53,33);break;
                case '/':move(49,3).line(11,97);break;
                case '=':move(3,36).line(57,36).move(3,64).line(57,64);break;
                case '.':move(26,92).line(29,92);break;
                case 'E':move(56,6).line(6,6).line(6,94).line(56,94).move(6,48).line(47,48);break;
                case 'i':move(30,32).line(30,94).move(30,7).line(30,8);break;
                case 'n':move(6,94).line(6,33).move(6,54).q(12,31,34,31).q(54,31,54,54).line(54,94);break;
                case 'f':move(48,5).q(21,1,21,25).line(21,95).move(5,32).line(46,32);break;
                case 'a':move(5,43).q(12,30,31,30).q(53,30,53,50).line(53,94).move(53,55)
                    .q(4,56,4,77).q(4,95,24,95).q(43,95,53,76);break;
                case 'D':move(5,5).line(5,95).line(23,95).q(56,95,56,50).q(56,5,23,5).line(5,5);break;
                case 'F':move(6,95).line(6,5).line(55,5).move(6,48).line(48,48);break;
                case 'I':move(30,5).line(30,95);break;
                case 'L':move(6,5).line(6,95).line(56,95);break;
                case 'M':move(1,95).line(1,5).line(30,68).line(59,5).line(59,95);break;
                case 'P':move(6,95).line(6,5).line(32,5).q(56,5,56,31).q(56,56,32,56).line(6,56);break;
                case 'S':move(54,22).q(50,5,30,5).q(6,5,6,27).q(6,41,30,48)
                    .q(55,54,55,74).q(55,95,30,95).q(8,95,3,77);break;
                case 'T':move(2,6).line(58,6).move(30,6).line(30,95);break;
                case 'U':move(5,5).line(5,65).q(5,95,30,95).q(55,95,55,65).line(55,5);break;
                case 'b':move(6,3).line(6,94).move(6,62).q(6,31,31,31).q(55,31,55,63)
                    .q(55,95,31,95).q(6,95,6,62);break;
                case 'd':move(54,3).line(54,94).move(54,62).q(54,31,29,31).q(5,31,5,63)
                    .q(5,95,29,95).q(54,95,54,62);break;
                case 'c':move(54,45).q(48,31,30,31).q(5,31,5,63).q(5,95,30,95).q(48,95,54,80);break;
                case 'e':move(5,60).line(54,60).q(54,31,30,31).q(5,31,5,63).q(5,95,30,95).q(46,95,52,83);break;
                case 'g':move(54,32).line(54,92).q(54,116,29,116).q(12,116,7,106).move(54,60)
                    .q(54,31,30,31).q(5,31,5,60).q(5,90,30,90).q(54,90,54,60);break;
                case 'h':move(6,4).line(6,94).move(6,54).q(12,31,34,31).q(54,31,54,54).line(54,94);break;
                case 'k':move(7,3).line(7,94).move(7,68).line(51,32).move(23,56).line(54,94);break;
                case 'l':move(30,3).line(30,94);break;
                case 'm':move(0,94).line(0,32).move(0,52).q(2,31,16,31).q(30,31,30,52).line(30,94)
                    .move(30,52).q(33,31,46,31).q(60,31,60,52).line(60,94);break;
                case 'o':move(30,31).q(5,31,5,63).q(5,95,30,95).q(55,95,55,63).q(55,31,30,31);break;
                case 'p':move(6,32).line(6,116).move(6,62).q(6,31,31,31).q(55,31,55,63)
                    .q(55,95,31,95).q(6,95,6,62);break;
                case 'r':move(14,32).line(14,95).move(14,57).q(19,30,47,32);break;
                case 's':move(50,44).q(46,31,29,31).q(8,31,8,47).q(8,57,29,62)
                    .q(52,66,52,79).q(52,95,29,95).q(10,95,6,82);break;
                case 't':move(22,12).line(22,78).q(22,96,43,94).move(7,32).line(44,32);break;
                case 'u':move(6,32).line(6,72).q(6,95,27,95).q(48,95,54,72).move(54,32).line(54,94);break;
                case 'v':move(3,32).line(28,94).line(32,94).line(57,32);break;
                case 'w':move(0,32).line(15,94).line(30,41).line(45,94).line(60,32);break;
                case ' ':return;
                default:throw fault("APP_GLYPH");
            }
            for(int j=0;j<h;j++)for(int i=0;i<w;i++) {
                int t=mask[j*w+i]&255;
                if(t==0)continue;
                int p=(y0+j)*stride+x0+i;
                pixels[p]=t==255?color:blend(pixels[p],color,t);
            }
        }
    }
}
