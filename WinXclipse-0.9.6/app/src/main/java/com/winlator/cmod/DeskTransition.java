package com.winlator.cmod;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.PixelCopy;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.ImageView;

/** One in-memory image across the two Android window roots. Never stored to disk. */
final class DeskTransition {
    private Bitmap frame;
    private boolean delivered;
    void capture(DeskWeb view, Activity owner,Runnable next){
        int w=view.getWidth(),h=view.getHeight();
        if(w<1||h<1||!view.isAttachedToWindow()){next.run();return;}
        try{
            float scale=Math.min(1f,2048f/Math.max(w,h));
            Bitmap buffer=Bitmap.createBitmap(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)),Bitmap.Config.ARGB_8888);
            int[] xy=new int[2];view.getLocationInWindow(xy);
            Rect area=new Rect(xy[0],xy[1],xy[0]+w,xy[1]+h);
            PixelCopy.request(owner.getWindow(),area,buffer,result->{
                if(delivered)return;
                if(result==PixelCopy.SUCCESS)frame=buffer;
                proceed(next);
            },new android.os.Handler(owner.getMainLooper()));
            view.postDelayed(()->proceed(next),100);
        }catch(RuntimeException|OutOfMemoryError ex){proceed(next);}
    }
    private void proceed(Runnable next){if(!delivered){delivered=true;next.run();}}
    private static ImageView cover(ViewGroup root,Bitmap source) {
        ImageView v=new ImageView(root.getContext());
        v.setScaleType(ImageView.ScaleType.FIT_XY);v.setImageBitmap(source);
        v.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(v,-1,-1);return v;
    }
    void transfer(DeskWeb web,ViewGroup old,ViewGroup target){
        Bitmap snap=frame;frame=null;
        if(snap==null)return;
        ImageView first=cover(old,snap),last=cover(target,snap);
        Runnable clear=()->{
            if(last.getParent()==target)target.removeView(last);
            if(first.getParent()==old)old.removeView(first);
            first.setImageDrawable(null);last.setImageDrawable(null);
        };
        // Wait until the transferred compositor has a frame in the new window.
        web.post(()->{
            if(!web.isAttachedToWindow()){clear.run();return;}
            web.postVisualStateCallback(1,new WebView.VisualStateCallback(){
                @Override public void onComplete(long id){
                    web.invalidate();
                    web.postOnAnimation(()->web.postOnAnimation(clear));
                }
            });
        });
        target.postDelayed(clear,750);
    }
}
