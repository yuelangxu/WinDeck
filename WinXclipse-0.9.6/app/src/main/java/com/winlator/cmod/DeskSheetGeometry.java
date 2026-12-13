package com.winlator.cmod;

/**
 * Physical-pixel geometry for the foreground window. Use the original rectangle
 * throughout a gesture. Repeatedly rounding the previous frame causes drift,
 * especially when two contacts trade places or the fingers move in parallel.
 */
final class DeskSheetGeometry {
    static final int LEFT=1, RIGHT=2, TOP=4, BOTTOM=8, PINCH=16, MOVE=32;
    final int mode;
    final int left,top,width,height;
    private final int sw,sh,minY,minW,minH,leftInset,topInset,insetW,insetH;
    private final float startX,startY,centerX,centerY,initial;
    int l,t,w,h;
    DeskSheetGeometry(int mode,int left,int top,int width,int height,int sw,int sh,float unit,
                      int leftInset,int topInset,int rightInset,int bottomInset,
                      float x,float y,float x2,float y2){
        this(mode,left,top,width,height,sw,sh,unit,leftInset,topInset,rightInset,bottomInset,x,y,x2,y2,0);
    }
    DeskSheetGeometry(int mode,int left,int top,int width,int height,int sw,int sh,float unit,
                      int leftInset,int topInset,int rightInset,int bottomInset,
                      float x,float y,float x2,float y2,int screenTop){
        minY=fit(screenTop,0,top);
        this.mode=mode;
        this.left=l=left;this.top=t=top;this.width=w=width;this.height=h=height;
        this.sw=sw;this.sh=sh;
        this.leftInset=leftInset;this.topInset=topInset;
        insetW=leftInset+rightInset;insetH=topInset+bottomInset;
        // Same CSS floor for the native preview and final desktop placement.
        minW=Math.min(sw,Math.max(insetW+1,Math.round(104*unit)));
        minH=Math.min(sh-minY,Math.max(insetH+1,Math.round(82*unit)));
        startX=x;startY=y;
        centerX=(x+x2)*.5f;centerY=(y+y2)*.5f;
        initial=Math.max(6*unit,(float)Math.hypot(x2-x,y2-y));
    }
    private static int fit(int n,int a,int b){return Math.min(b,Math.max(n,a));}
    void update(float x,float y,float x2,float y2){
        int dx=Math.round(x-startX),dy=Math.round(y-startY);
        if(mode==MOVE){
            l=fit(left+dx,0,sw-width);t=fit(top+dy,minY,sh-height);
            return;
        }
        if(mode==PINCH){
            float cw=width-insetW,ch=height-insetH;
            if(cw<1||ch<1)return;
            float low=Math.max((minW-insetW)/cw,(minH-insetH)/ch);
            float high=Math.min((sw-insetW)/cw,(sh-minY-insetH)/ch);
            float scale=Math.min(high,Math.max(low,(float)Math.hypot(x2-x,y2-y)/initial));
            w=fit(Math.round(insetW+cw*scale),minW,sw);
            h=fit(Math.round(insetH+ch*scale),minH,sh-minY);
            l=fit(Math.round((x+x2)*.5f-leftInset-(centerX-left-leftInset)*scale),0,sw-w);
            t=fit(Math.round((y+y2)*.5f-topInset-(centerY-top-topInset)*scale),minY,sh-h);
            return;
        }
        if((mode&LEFT)!=0){w=fit(width-dx,minW,left+width);l=left+width-w;}
        else if((mode&RIGHT)!=0)w=fit(width+dx,minW,sw-left);
        if((mode&TOP)!=0){h=fit(height-dy,minH,top+height-minY);t=top+height-h;}
        else if((mode&BOTTOM)!=0)h=fit(height+dy,minH,sh-top);
    }
    static float catchUp(long elapsed,long duration){
        if(duration<=0||elapsed>=duration)return 1f;
        return .22f+.78f*Math.max(0L,elapsed)/duration;
    }
    void cancel(){l=left;t=top;w=width;h=height;}
    boolean moved(int slop){
        return Math.abs(l-left)>=slop||Math.abs(t-top)>=slop
            ||Math.abs(w-width)>=slop||Math.abs(h-height)>=slop;
    }
}
