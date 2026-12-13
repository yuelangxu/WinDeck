package com.winlator.cmod;

import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import com.winlator.cmod.renderer.SceneRenderer;
import com.winlator.cmod.widget.XServerView;
import com.winlator.cmod.xserver.Drawable;
import com.winlator.cmod.xserver.Pointer;
import com.winlator.cmod.xserver.Window;
import com.winlator.cmod.xserver.XLock;
import com.winlator.cmod.xserver.XServer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Overflowing Wine menus have their own X drawables. Composite just those rectangles above
 * the desktop. The game, its clip and every piece of the Aero frame keep their normal bounds.
 * No color key (legitimate black menu content remains opaque) and no polling of idle windows.
 */
final class DeskFlyouts extends View {
    private static final int BUDGET=1024*1024;
    private final DeskHost host;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final AtomicBoolean posted=new AtomicBoolean();
    private volatile List<Layer> items=Collections.emptyList();
    private int[] pixels=new int[0];
    private boolean shown,gesture;
    private Pointer.Button pressed;
    private final Rect owner=new Rect();
    private final Rect frame=new Rect();
    private static final class Layer {
        final Window window;
        final Rect source=new Rect();
        final RectF target=new RectF();
        Bitmap image;
        Layer(Window w){window=w;}
    }
    DeskFlyouts(DeskHost host){
        super(host.getContext());this.host=host;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
    }

    private static boolean available(Window w){
        Drawable d=w.getContent();
        if(d==null||d.getTexture() instanceof com.winlator.cmod.renderer.GPUImage||
                d.width!=w.getWidth()||d.height!=w.getHeight()||d.width<1||d.height<1||
                d.getStridePixels()<d.width||w.getChildCount()!=0)return false;
        ByteBuffer b=d.getData();
        return b!=null&&(long)d.getStridePixels()*d.height*4<=b.limit();
    }
    private boolean read(Layer item){
        Window w=item.window;
        if(!w.attributes.isMapped()||!available(w))return false;
        Drawable content=w.getContent();
        int width=content.width,height=content.height,n=width*height,stride=content.getStridePixels();
        if(n<=0||n>BUDGET)return false;
        if(pixels.length<n)pixels=new int[n];
        ByteBuffer bytes=content.getData().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        bytes.position(0);
        IntBuffer src=bytes.asIntBuffer();
        if(stride==width)src.get(pixels,0,n);
        else for(int y=0;y<height;y++){
            src.position(y*stride);
            src.get(pixels,y*width,width);
        }
        for(int p=0;p<n;p++)pixels[p]|=0xff000000;
        if(item.image==null||item.image.getWidth()!=width||item.image.getHeight()!=height){
            item.image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            item.image.setHasAlpha(false);
        }
        item.image.setPixels(pixels,0,width,0,0,width,height);
        int x=w.getRootX(),y=w.getRootY();
        item.source.set(x,y,x+width,y+height);
        return true;
    }
    // Called with WINDOW_MANAGER and DRAWABLE_MANAGER held. Copy only bounded, regular
    // X11 buffers. Never map an accelerated game or a child surface to the CPU.
    boolean plan(List<Window> windows,Rect base){
        if(windows.isEmpty()){clear();return true;}
        XServerView draw=host.activity.getXServerView();
        if(draw==null||!(draw.getRenderer() instanceof SceneRenderer))return false;
        List<Layer> next=new ArrayList<>();
        long area=0;
        try{
            for(Window w:windows){
                area+=(long)w.getWidth()*w.getHeight();
                if(area>BUDGET||next.size()>=10)return false;
                Layer layer=null;
                for(Layer old:items)if(old.window==w){layer=old;break;}
                if(layer==null)layer=new Layer(w);
                if(!read(layer))return false;
                next.add(layer);
            }
        }catch(RuntimeException|OutOfMemoryError unsupported){return false;}
        owner.set(base);items=next;
        ((SceneRenderer)draw.getRenderer()).setDesktopPopups(windows);
        layoutLayers();
        return true;
    }
    void changed(int xid){
        for(Layer l:items)if(l.window.id==xid){
            if(posted.compareAndSet(false,true))postOnAnimation(this::refresh);
            break;
        }
    }
    private void refresh(){
        posted.set(false);
        XServer server=host.activity.getXServer();
        if(server==null||items.isEmpty())return;
        boolean valid=true;
        try(XLock ignored=server.lock(5L,XServer.Lockable.WINDOW_MANAGER,XServer.Lockable.DRAWABLE_MANAGER)){
            for(Layer layer:items)if(server.windowManager.getWindow(layer.window.id)!=layer.window||!read(layer)){
                valid=false;break;
            }
        }catch(RuntimeException|OutOfMemoryError ignored){valid=false;}
        if(valid)layoutLayers();else host.scheduleFrame();
    }
    void place(boolean show,int x,int y,int w,int h){
        shown=show;
        frame.set(x,y,x+w,y+h);
        if(!items.isEmpty())layoutLayers();
    }
    private void layoutLayers(){
        if(!shown||frame.isEmpty()||owner.isEmpty()||items.isEmpty()){
            setVisibility(INVISIBLE);return;
        }
        float scale=Math.min((float)frame.width()/owner.width(),(float)frame.height()/owner.height());
        float dx=frame.exactCenterX()-owner.exactCenterX()*scale;
        float dy=frame.exactCenterY()-owner.exactCenterY()*scale;
        int width=host.getWidth(),height=host.getHeight();
        if(width<2||height<2)return;
        float bottom=height-44*getResources().getDisplayMetrics().density;
        final float usable=Math.max(height*.8f,bottom);
        for(int index=0;index<items.size();index++){
            Layer l=items.get(index);
            Rect r=l.source;
            WinePopup.Position p=null;
            for(int n=index-1;n>=0;n--){
                Layer parent=items.get(n);
                Rect a=parent.source;
                if(!WinePopup.adjacent(r.left,r.top,r.width(),r.height(),a.left,a.top,a.width(),a.height()))continue;
                RectF target=parent.target;
                p=WinePopup.cascade(target.left,target.right,target.top,target.width()/a.width(),
                        r.left>a.left,r.top-a.top,r.width(),r.height(),width,usable);
                break;
            }
            if(p==null)p=WinePopup.position(dx+r.left*scale,dy+r.top*scale,scale,r.width(),r.height(),width,usable);
            l.target.set(p.x,p.y,p.x+r.width()*p.scale,p.y+r.height()*p.scale);
        }
        if(getVisibility()!=VISIBLE)bringToFront();
        setVisibility(VISIBLE);invalidate();
    }
    @Override protected void onDraw(Canvas canvas){
        for(Layer layer:items)canvas.drawBitmap(layer.image,null,layer.target,paint);
    }
    void clear(){
        if(items.isEmpty())return;
        items=Collections.emptyList();setVisibility(INVISIBLE);
        XServerView draw=host.activity.getXServerView();
        if(draw!=null&&draw.getRenderer() instanceof SceneRenderer)
            ((SceneRenderer)draw.getRenderer()).setDesktopPopups(Collections.emptyList());
    }
    private Layer hit(float px,float py){
        if(getVisibility()!=VISIBLE||!shown)return null;
        List<Layer> active=items;
        for(int i=active.size()-1;i>=0;i--)if(active.get(i).target.contains(px,py))return active.get(i);
        return null;
    }
    private void point(XServer s,Layer item,float x,float y){
        RectF t=item.target;
        Rect r=item.source;
        int px=WinePopup.local(x,t.left,t.width(),r.width());
        int py=WinePopup.local(y,t.top,t.height(),r.height());
        s.injectPointerMove(r.left+px,r.top+py);
    }
    private void up(XServer s){
        if(pressed!=null){s.injectPointerButtonRelease(pressed);pressed=null;}
    }
    void cancel(){
        XServer s=host.activity.getXServer();
        if(s!=null)up(s);
        gesture=false;
    }
    boolean touch(MotionEvent e){
        int action=e.getActionMasked();
        if(action!=MotionEvent.ACTION_DOWN&&!gesture)return false;
        XServer s=host.activity.getXServer();
        if(s==null)return false;
        Layer l=hit(e.getX(),e.getY());
        if(action==MotionEvent.ACTION_DOWN){
            up(s);gesture=l!=null;
            if(l==null)return false;
            point(s,l,e.getX(),e.getY());
            pressed=(e.getButtonState()&MotionEvent.BUTTON_SECONDARY)!=0?
                    Pointer.Button.BUTTON_RIGHT:Pointer.Button.BUTTON_LEFT;
            s.injectPointerButtonPress(pressed);
        }else if(action==MotionEvent.ACTION_MOVE&&l!=null)point(s,l,e.getX(),e.getY());
        else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            if(action==MotionEvent.ACTION_UP&&l!=null)point(s,l,e.getX(),e.getY());
            else if(pressed!=null)s.injectPointerMove(0,0);
            up(s);gesture=false;
        }
        return true;
    }
    boolean hover(MotionEvent e){
        Layer l=hit(e.getX(),e.getY());
        XServer s=host.activity.getXServer();
        if(l==null||s==null)return false;
        point(s,l,e.getX(),e.getY());
        if(e.getActionMasked()==MotionEvent.ACTION_SCROLL){
            Pointer.Button b=e.getAxisValue(MotionEvent.AXIS_VSCROLL)>0?
                    Pointer.Button.BUTTON_SCROLL_UP:Pointer.Button.BUTTON_SCROLL_DOWN;
            s.injectPointerButtonPress(b);s.injectPointerButtonRelease(b);
        }
        return true;
    }
}
