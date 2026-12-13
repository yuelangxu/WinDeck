package com.winlator.cmod;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.function.Consumer;

/** Only a fresh, independently verified virtual display may supply this texture. */
final class DeskAndroidWindow extends TextureView implements TextureView.SurfaceTextureListener {
    final String pkg;
    private final DeskSpaceLease.Ticket independent;
    private final Consumer<String> error;
    private final java.util.function.IntConsumer changed;
    private int orientation;
    private boolean portrait;
    int orientation(){return portrait?1:0;}
    private void rotate(int value){
        if(closed)return;
        orientation=value&3;portrait=(value&4)!=0;
        applyTransform(getWidth(),getHeight());
        changed.accept(orientation());
    }
    private void applyTransform(int w,int h){
        if(w<=0||h<=0)return;
        android.graphics.Matrix m=new android.graphics.Matrix();
        if(orientation!=0){
            float[] pts={0,0,w,0,w,h,0,h},out=new float[8];
            for(int i=0;i<4;i++){
                int c=(i-orientation+4)%4;
                out[2*i]=pts[2*c];out[2*i+1]=pts[2*c+1];
            }
            m.setPolyToPoly(pts,0,out,0,3);
        }
        setTransform(m);
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        super.onSizeChanged(w,h,oldw,oldh);applyTransform(w,h);
    }
    private Surface target;
    private DeskStream stream;
    private SurfaceTexture retained;
    private boolean closed, onTop, hasPixels, held;
    private int left,top,layoutWidth,layoutHeight;
    private long firstBuffer;
    private int requestW=1280,requestH=800;
    private final Runnable adjust=()->{
        if(!onTop||held||closed||stream==null||!hasPixels)return;
        // Quantize only at rest. The encoder uses aligned 16:10 buffers.
        int units=Math.min(27,Math.max(16,((portrait?layoutHeight:layoutWidth)+63)/64));
        int wide=units*64,narrow=units*40;
        // scrcpy requests are in logical axes, including rotation, not codec axes.
        if(requestW==(portrait?narrow:wide)&&requestH==(portrait?wide:narrow))return;
        requestW=portrait?narrow:wide;requestH=portrait?wide:narrow;
        stream.resize(requestW,requestH);
    };
    private final Runnable missing=()->{
        if(!closed&&!hasPixels)errorMessage("The app did not show a window on the independent display. It may require the main display.");
    };
    private void errorMessage(String text){error.accept(text);}
    void cancelResize(){removeCallbacks(adjust);}
    void hold(boolean on){
        held=on;
        if(on){removeCallbacks(adjust);setTranslationX(-8192f);}
        else place(onTop,left,top,layoutWidth,layoutHeight);
    }
    boolean canPark(){return !closed&&onTop&&hasPixels&&!held;}
    android.graphics.Bitmap snapshot(){
        if(!hasPixels||!isAvailable()||getWidth()<1)return null;
        int w=Math.min(896,getWidth()),h=Math.max(1,w*getHeight()/getWidth());
        try{return getBitmap(w,h);}catch(RuntimeException|OutOfMemoryError e){return null;}
    }

    DeskAndroidWindow(Context owner,String pkg,Consumer<String> error,java.util.function.IntConsumer changed) {
        this(owner,pkg,error,changed,null);
    }
    DeskAndroidWindow(Context owner,String pkg,Consumer<String> error,java.util.function.IntConsumer changed,
                      DeskSpaceLease.Ticket independent){
        super(owner);this.pkg=pkg;this.error=error;this.changed=changed;this.independent=independent;
        setSurfaceTextureListener(this);
        setTranslationX(-8192f);
        setOpaque(true);
        setOnTouchListener((v,event)->{
            if(onTop&&stream!=null)stream.touch(event,getWidth(),getHeight());
            return true;
        });
    }
    void attach(ViewGroup parent){
        if(getParent()==parent)return;
        if(getParent()!=null)((ViewGroup)getParent()).removeView(this);
        if(retained!=null){setSurfaceTexture(retained);retained=null;}
        parent.addView(this,new FrameLayout.LayoutParams(2,2));
    }
    void place(boolean active,int x,int y,int width,int height){
        onTop=active&&width>0&&height>0;
        if(!onTop){removeCallbacks(adjust);setTranslationX(-8192f);return;}
        left=x;top=y;layoutWidth=width;layoutHeight=height;
        if(held)return;
        ViewGroup.LayoutParams p=getLayoutParams();
        if(width!=p.width||height!=p.height){p.width=width;p.height=height;setLayoutParams(p);}
        setTranslationY(y);setTranslationX(hasPixels?x:-8192f);
        if(hasPixels){removeCallbacks(adjust);postDelayed(adjust,400);}
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h){
        if(closed||stream!=null)return;
        if(independent!=null){requestW=1152;requestH=720;}
        texture.setDefaultBufferSize(requestW,requestH);
        target=new Surface(texture);
        String socket=String.format(Locale.ROOT,"scrcpy_%08x",new SecureRandom().nextInt()&0x7fffffff);
        stream=new DeskStream(getContext(),socket,target,requestW,requestH,independent==null?pkg:independent.app.pkg,msg->{if(!closed)error.accept(msg);},this::rotate,independent);
        stream.start();postDelayed(missing,21000);
    }
    boolean goBack(){if(!onTop||stream==null)return false;stream.back();return true;}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture){
        if(closed)return true;
        retained=texture;return false;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture){
        if(closed||hasPixels)return;
        // A newly created virtual display can initially contain only a black clear buffer.
        long now=android.os.SystemClock.uptimeMillis();
        if(firstBuffer==0)firstBuffer=now;
        if(now-firstBuffer<2200){
            android.graphics.Bitmap sample=getBitmap(24,16);
            if(sample==null)return;
            boolean visible=false;
            for(int y=0;y<16&&!visible;y++)for(int x=0;x<24;x++){
                if((sample.getPixel(x,y)&0xe0e0e0)!=0){visible=true;break;}
            }
            sample.recycle();
            if(!visible)return;
        }
        hasPixels=true;removeCallbacks(missing);
        if(onTop)place(true,left,top,layoutWidth,layoutHeight);
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture,int w,int h){}
    void release(){
        if(closed)return;
        closed=true;removeCallbacks(missing);removeCallbacks(adjust);
        if(stream!=null)stream.close();
        if(independent!=null)DeskStream.spaces.end(independent);
        if(getParent()!=null)((ViewGroup)getParent()).removeView(this);
        if(target!=null)target.release();
        if(retained!=null){retained.release();retained=null;}
    }
}
