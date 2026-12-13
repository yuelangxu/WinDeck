package com.winlator.cmod;

/** A single short press on a visible background Wine preview. The first tap
 * belongs to WebView until it lifts. Only a matching, focused X11 client
 * may consume it, once, and only if its geometry and owner stayed put. */
final class DeskFocusTap {
    static final long HOLD_MS=320, LIFETIME_MS=520;
    static final class Face {
        final int xid, token, left, top, width, height, cw, ch;
        final boolean preview;
        Face(int xid,int token,int left,int top,int width,int height,int cw,int ch,boolean preview) {
            this.xid=xid;this.token=token;this.left=left;this.top=top;
            this.width=width;this.height=height;this.cw=cw;this.ch=ch;this.preview=preview;
        }
        boolean inside(float x,float y) {
            return xid>0 && token>0 && width>0 && height>0 && cw>0 && ch>0 &&
                    width<=32768 && height<=32768 && cw<=32768 && ch<=32768 &&
                    x>=left && x-left<width && y>=top && y-top<height;
        }
        boolean same(Face f) {
            return f!=null && xid==f.xid && token==f.token && cw==f.cw && ch==f.ch &&
                Math.abs((long)left-f.left)<=1 && Math.abs((long)top-f.top)<=1 &&
                Math.abs((long)width-f.width)<=1 && Math.abs((long)height-f.height)<=1;
        }
    }
    static final class Point {
        final int x,y;
        Point(int x,int y){this.x=x;this.y=y;}
    }
    private Face target;
    private Object owner;
    private float x,y;
    private int slop;
    private long down;
    private boolean lifted;
    void cancel(){target=null;owner=null;lifted=false;}
    void removed(int xid){if(target!=null && target.xid==xid)cancel();}
    boolean waiting(){return target!=null;}
    boolean ready(){return waiting() && lifted;}
    boolean expects(Face face) {
        return ready() && face!=null && target.xid==face.xid;
    }
    void begin(Face f,Object identity,float px,float py,long millis,int maxMove) {
        cancel();
        if(f==null || !f.preview || identity==null || !f.inside(px,py))return;
        target=f;owner=identity;x=px;y=py;down=millis;
        slop=Math.max(1,Math.min(48,maxMove));
    }
    void update(float px,float py,long millis,boolean up) {
        if(target==null)return;
        float dx=px-x,dy=py-y;
        if(lifted || !target.inside(px,py) || dx*dx+dy*dy>slop*slop ||
                millis<down || millis-down>HOLD_MS){cancel();return;}
        lifted=up;
    }
    void focused(int xid) {
        if(target!=null && target.xid!=xid)cancel();
    }
    Point take(Face f,Object identity,long now,int left,int top,int width,int height,int cw,int ch) {
        if(!ready())return null;
        Face before=target;
        boolean valid=owner==identity && before.same(f) && !f.preview && now>=down && now-down<=LIFETIME_MS;
        cancel();
        if(!valid || left!=f.left || top!=f.top || width!=f.width || height!=f.height ||
                cw!=f.cw || ch!=f.ch || !f.inside(x,y))return null;
        // Match fitScene's centered uniform scaling, including letterboxing.
        float scale=Math.min((float)width/cw,(float)height/ch);
        int u=(int)Math.floor((x-left-(width-cw*scale)/2f)/scale);
        int v=(int)Math.floor((y-top-(height-ch*scale)/2f)/scale);
        return u>=0&&u<cw&&v>=0&&v<ch ? new Point(u,v):null;
    }
}
