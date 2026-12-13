package com.winlator.cmod;

/** Classify X11 popup surfaces without using an executable name or a title string. */
final class WinePopup {
    static boolean typed(String type) {
        switch(type){
            case "_NET_WM_WINDOW_TYPE_DROPDOWN_MENU":
            case "_NET_WM_WINDOW_TYPE_POPUP_MENU":
            case "_NET_WM_WINDOW_TYPE_TOOLTIP":
            case "_NET_WM_WINDOW_TYPE_COMBO":
            case "_NET_WM_WINDOW_TYPE_DND":
                return true;
            default:return false;
        }
    }

    // Wine's ownerless ComboLBox may identify itself as a NORMAL group leader. It has
    // no caption and is mapped on top of the actual owner, e.g. a file picker.
    static boolean anchored(int x,int y,int width,int height,int ox,int oy,int ow,int oh,
                            boolean ownerDialog,boolean override,boolean skipTaskbar) {
        if(ow<90||oh<52||width<1||height<1||width>ow+4)return false;
        if(x<ox-3||x>=ox+ow||x+width>ox+ow+6||y<oy-2||y>=oy+oh)return false;
        if(width>=ow-6 && height>=oh-8)return false;
        if(ownerDialog)return width<=ow-8 && y>=oy+9;
        return (override||skipTaskbar)&&width<=ow-12&&height<=oh+6;
    }
    static final class Position{
        final float x,y,scale;
        Position(float x,float y,float scale){this.x=x;this.y=y;this.scale=scale;}
    }
    // The menu can cross its owner's glass frame. Only a physical screen edge
    // requires fitting it. Preserve the anchor for very tall menu lists.
    static Position position(float x,float y,float scale,int w,int h,float width,float height){
        float available=height-Math.max(0,y);
        if(available>=h*scale*.68f)scale=Math.min(scale,available/h);
        scale=Math.min(scale,Math.min(width/w,height/h));
        return new Position(Math.max(0,Math.min(width-w*scale,x)),
                Math.max(0,Math.min(height-h*scale,y)),scale);
    }
    // Cascade from the *displayed* parent, which may already be scaled or
    // shifted. Wine normally overlaps adjacent borders by four guest pixels.
    // Never infer the parent from translated captions or an executable name.
    static boolean adjacent(int x,int y,int w,int h,int px,int py,int pw,int ph){
        return w>=48&&h>=24&&pw>=48&&ph>=24&&y<py+ph&&y+h>py&&
                (Math.abs(x-px-pw)<=8||Math.abs(x+w-px)<=8);
    }
    static Position cascade(float left,float right,float top,float scale,boolean toRight,
                            int offsetY,int w,int h,float width,float height){
        final float seam=Math.min(2f,scale);
        final float spaceLeft=right<=0?0:left+seam,spaceRight=width-right+seam;
        float fit=Math.min(scale,Math.min(width/w,height/h));
        float natural=w*fit;
        if(toRight?spaceRight<natural&&spaceLeft>spaceRight:
                spaceLeft<natural&&spaceRight>spaceLeft)toRight=!toRight;
        float space=toRight?spaceRight:spaceLeft;
        // On a phone prefer partial overlap over making a submenu unreadable.
        if(space>=natural*.77f)fit=Math.min(fit,space/w);
        float x=toRight?right-seam:left+seam-w*fit;
        float y=top+scale*offsetY;
        return new Position(Math.max(0,Math.min(width-w*fit,x)),
                Math.max(0,Math.min(height-h*fit,y)),fit);
    }
    static int local(float p,float origin,float length,int count){
        return Math.max(0,Math.min(count-1,(int)((p-origin)*count/length)));
    }
    private WinePopup(){}
}

