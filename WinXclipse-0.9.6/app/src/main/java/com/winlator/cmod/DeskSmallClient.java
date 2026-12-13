package com.winlator.cmod;

import android.view.View;
import android.view.ViewGroup;

/** Size a local tool or the browser independently from its outer frame. The
 * Android view hierarchy applies the inverse matrix to touch coordinates.
 * Thin edge-resized windows cap the backing dimensions to limit memory. */
final class DeskSmallClient {
    static void place(View v,int x,int y,int w,int h){
        float density=v.getResources().getDisplayMetrics().density;
        float scale=Math.max(1,Math.max(356*density/w,186*density/h));
        scale=Math.min(scale,Math.max(1,Math.min(5f,3072f/Math.max(w,h))));
        int width=Math.max(1,Math.round(w*scale)),height=Math.max(1,Math.round(h*scale));
        ViewGroup.LayoutParams p=v.getLayoutParams();
        if(p.width!=width||p.height!=height){p.width=width;p.height=height;v.setLayoutParams(p);}
        v.setPivotX(0);v.setPivotY(0);
        v.setScaleX((float)w/width);v.setScaleY((float)h/height);
        v.setTranslationX(x);v.setTranslationY(y);
    }
    private DeskSmallClient(){}
}
