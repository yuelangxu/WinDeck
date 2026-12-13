// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.DeckSession.*;
import static local.windeck.ios.MachImage.require;
import static local.windeck.ios.ProgramCanvas.*;
import local.windeck.ios.ProgramKit.Node;

/** Draw and route only the tree built by the running program. No host-supplied selectors. */
final class ProgramSurface {
    private static final int BLUE=0xff0864bf,RED=0xffb43439,INK=0xff151b22,WHITE=0xffffffff;
    private final ProgramKit kit;
    private final ProgramLayout layout=new ProgramLayout();
    private final List<Hit> hits=new ArrayList<>();
    private static final class Hit {
        final Node node;
        final int index;
        final Control control;
        Hit(Node n,int i,Control c){node=n;index=i;control=c;}
        boolean same(Node n,int i){return n==node&&i==index;}
    }
    private Hit down,pressed;
    private int viewport,limit,scroll,initial;
    private double originX,originY;
    private boolean dragging,canScroll;
    private boolean modal,active;
    private ProgramCanvas canvas;
    private Display frame;
    ProgramSurface(ProgramKit kit){this.kit=kit;}
    private int header(){return kit.nav.largeTitle?60:48;}
    private Hit hit(double x,double y){
        for(Hit h:hits)if(h.control.contains(x,y))return h;
        return null;
    }
    void cancel(){down=pressed=null;dragging=canScroll=false;}
    void event(int phase,double x,double y,Display f){
        if(phase==CANCELLED){cancel();return;}
        if(phase==-1){fire(hit(x,y),f);return;}
        if(phase==BEGAN){
            originX=x;originY=y;initial=scroll;
            canScroll=!modal&&y>=header()&&y<viewport&&limit>0;
            down=pressed=hit(x,y);dragging=false;return;
        }
        if(Math.abs(y-originY)>=9||Math.abs(x-originX)>=12)dragging=true;
        if(dragging){
            if(canScroll)scroll=Math.min(limit,Math.max(0,initial+(int)Math.round(originY-y)));
            pressed=null;
        }else{
            Hit current=hit(x,y);
            pressed=current!=null&&down!=null&&down.same(current.node,current.index)?current:null;
        }
        if(phase==ENDED){
            Hit selected=pressed;cancel();fire(selected,f);
        }
    }
    private void fire(Hit h,Display f){
        if(h==null)return;
        Node n=h.node;
        if(n==null){kit.services.choose(h.index,f);return;}
        if(n.is("UIStepper")){
            double next=Math.max(n.minimum,Math.min(n.maximum,n.value+h.index));
            if(next==n.value)return;
            n.value=next;
        }
        if(n.is("UISegmentedControl")){
            if(n.value==h.index)return;
            n.value=h.index;
        }
        kit.fire(n,f);
    }
    private boolean button(Node n,int index,String title,int x,int y,int w,int h){
        boolean bar=n==kit.barAction&&n!=null;
        if(!active||modal!=(n==null))return false;
        if(n!=null&&!bar){
            int bottom=Math.min(y+h,viewport);
            y=Math.max(header(),y);h=bottom-y;
        }
        if(h<=0)return false;
        require(hits.size()<48&&x>=0&&x+w<=canvas.w&&y>=0&&y+h<=canvas.h&&w>0,"HIT_BOUND");
        boolean on=pressed!=null&&pressed.same(n,index);
        String outlet=n==null?"":n.outlet;
        if(n!=null&&n.action!=null&&outlet.isEmpty())outlet=n.action;
        hits.add(new Hit(n,index,new Control(bar?Control.Role.BAR_BUTTON:Control.Role.BUTTON,
                title,outlet,null,x,y,w,h,false,on)));
        return on;
    }
    private void label(Node n,int x,int y){
        if(!n.outlet.isEmpty())frame.labels.put(n.outlet,n.text);
        int height=height(n.font.size);
        for(String text:layout.rows(n)){
            canvas.line(text,x,y,n.w,height,n.font.size,n.font.bold,n.align,n.foreground);
            y+=height;
        }
    }
    private void paint(Node n,int px,int py){
        int x=n.x+px,y=n.y+py,w=n.w,h=n.h;
        if(n!=kit.root&&n.background!=0){
            if(n.shadowAlpha>0&&n.shadowRadius>0){
                int radius=Math.min(n.shadowRadius,12);
                int alpha=Math.round(n.shadowAlpha*255/radius);
                for(int i=radius;i>0;i--){
                    canvas.rect(x-i,y-i+n.shadowY,w+i*2,h+i*2,n.corner+i,
                            (n.shadowColor&0xffffff)|(alpha<<24));
                }
            }
            canvas.rect(x,y,w,h,n.corner,n.background);
        }
        switch(n.kind){
            case "UILabel":label(n,x,y);break;
            case "UIButton":{
                boolean on=button(n,0,n.text,x,y,w,h);
                if(on)canvas.rect(x,y,w,h,n.corner,0x22002f6a);
                canvas.line(n.text,x+n.paddingX,y,w-2*n.paddingX,h,n.font.size,n.font.bold,1,
                        n.background==0?BLUE:n.foreground);
                break;
            }
            case "UIProgressView":{
                canvas.rect(x,y,w,h,h/2,n.track);
                int filled=Math.round(n.progress*w);
                if(filled>0)canvas.rect(x,y,filled,h,h/2,n.foreground);
                break;
            }
            case "UIStepper":{
                canvas.rect(x,y,w,h,10,0xffeef2f7);
                canvas.rect(x+w/2,y+9,1,h-18,0,0xffc7d5e5);
                for(int i=0;i<2;i++){
                    int l=x+w*i/2,r=x+w*(i+1)/2;
                    boolean enabled=i==0?n.value>n.minimum:n.value<n.maximum;
                    if(enabled&&button(n,i==0?-1:1,i==0?"−":"+",l,y,r-l,h))
                        canvas.rect(l,y,r-l,h,10,0x180c4e94);
                    int cx=(l+r)/2,cy=y+h/2,color=enabled?BLUE:0xffa5afbe;
                    canvas.rect(cx-7,cy-1,14,2,1,color);
                    if(i==1)canvas.rect(cx-1,cy-7,2,14,1,color);
                }
                break;
            }
            case "UISegmentedControl":{
                canvas.rect(x,y,w,h,10,0xffedf1f6);
                int count=n.segments.length;
                for(int i=0;i<count;i++){
                    int l=x+w*i/count,r=x+w*(i+1)/count;
                    if(i>0&&i!=n.value&&i-1!=n.value)canvas.rect(l,y+9,1,h-18,0,0xffccd5df);
                    boolean on=button(n,i,n.segments[i],l,y,r-l,h);
                    if(i==n.value){
                        canvas.rect(l+2,y+4,r-l-4,h-5,8,0x1c001d43);
                        canvas.rect(l+2,y+2,r-l-4,h-5,8,WHITE);
                    }
                    if(on)canvas.rect(l+2,y+2,r-l-4,h-4,8,0x22003a6b);
                    canvas.line(n.segments[i],l,y,r-l,h,14,i==n.value,1,i==n.value?BLUE:INK);
                }
                break;
            }
        }
        for(Node child:n.children)paint(child,x,y);
    }
    private void nav(){
        int w=canvas.w,h=header();
        canvas.rect(0,0,w,h,0,kit.root.background);
        canvas.line(kit.navigation.text,18,0,w-88,h,kit.nav.largeTitle?32:18,true,0,INK);
        if(kit.barAction!=null){
            int x=w-36,y=h/2;
            boolean on=button(kit.barAction,0,"Share",x-23,y-23,46,46);
            if(on)canvas.rect(x-20,y-20,40,40,20,0x16003677);
            canvas.rect(x-9,y-3,18,16,4,BLUE);
            canvas.rect(x-7,y-1,14,12,2,kit.root.background);
            canvas.rect(x-4,y-4,8,5,0,kit.root.background);
            canvas.stroke(x,y-13,x,y+4,1,BLUE);
            canvas.stroke(x-5,y-8,x,y-13,1,BLUE);
            canvas.stroke(x+5,y-8,x,y-13,1,BLUE);
        }
        if(scroll>0)canvas.rect(0,h-1,w,1,0,0x22001842);
    }
    private void sheet(ProgramServices.Sheet s){
        int width=canvas.w-88,x=(canvas.w-width)/2;
        List<String> title=wrap(s.title,18,true,width-36,0);
        List<String> message=wrap(s.message,15,false,width-36,0);
        int h=18+title.size()*24+8+message.size()*20+20+50;
        require(h<canvas.h-48,"SHEET_SIZE");
        int top=(canvas.h-h)/2,y=top+18;
        canvas.rect(0,0,canvas.w,canvas.h,0,0x730c182b);
        canvas.rect(x,top,width,h,20,WHITE);
        for(String line:title){
            canvas.line(line,x+18,y,width-36,24,18,true,1,INK);y+=24;
        }
        y+=8;
        for(String line:message){
            canvas.line(line,x+18,y,width-36,20,15,false,1,INK);y+=20;
        }
        y+=20;
        canvas.rect(x,y,width,1,0,0xffd8dee6);
        int count=s.actions.size();
        for(int i=0;i<count;i++){
            int l=x+width*i/count,r=x+width*(i+1)/count;
            ProgramServices.Action a=s.actions.get(i);
            if(i>0)canvas.rect(l,y,1,50,0,0xffd8dee6);
            if(button(null,i,a.title,l,y,r-l,50))canvas.rect(l+2,y+2,r-l-4,46,16,0x13003880);
            canvas.line(a.title,l,y,r-l,50,17,true,1,a.style==2?RED:BLUE);
        }
        frame.labels.put("presentedTitle",s.title);frame.labels.put("presentedMessage",s.message);
    }
    void render(Display f,boolean active){
        this.active=active;
        modal=kit.services.sheet!=null;
        String notice=kit.services.notice;
        if(kit.volatileOnly)notice=notice.isEmpty()?"In memory only":"In memory only  ·  "+notice;
        viewport=f.height-(notice.isEmpty()?0:32);
        int available=viewport-header();
        limit=Math.max(0,layout.arrange(kit.root,f.width)-available);
        scroll=Math.min(limit,scroll);
        hits.clear();
        canvas=new ProgramCanvas(f,kit.root.background);
        frame=f;
        try{
            canvas.clip(header(),viewport);
            paint(kit.root,0,header()-scroll);
            if(limit>0){
                int h=available*available/(available+limit);
                canvas.rect(f.width-5,header()+scroll*(available-h)/limit,3,h,2,0x50233651);
            }
            canvas.clip(0,f.height);
            nav();
            if(!notice.isEmpty()){
                canvas.rect(0,viewport,f.width,32,0,0xffe4f1fd);
                canvas.line(notice,12,viewport,f.width-24,32,13,false,1,0xff355578);
            }
            if(modal)sheet(kit.services.sheet);
            ArrayList<Control> list=new ArrayList<>();
            for(Hit h:hits)list.add(h.control);
            kit.app.controls=f.controls=Collections.unmodifiableList(list);
        }finally{frame=null;canvas=null;}
    }
}
