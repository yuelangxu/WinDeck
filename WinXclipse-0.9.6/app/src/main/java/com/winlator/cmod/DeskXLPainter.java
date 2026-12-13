package com.winlator.cmod;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import static com.winlator.cmod.DeskXLWire.Frame;

/** Apply validated rows from the stock SDL surface on the UI thread, even when hidden. */
final class DeskXLPainter {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Rect target=new Rect();
    private Bitmap bitmap;
    private int[] colors;

    void accept(Frame next) {
        if(next==null) { bitmap=null;colors=null;return; }
        if(bitmap==null || bitmap.getWidth()!=next.width || bitmap.getHeight()!=next.height) {
            bitmap=Bitmap.createBitmap(next.width,next.height,Bitmap.Config.ARGB_8888);
            colors=new int[next.width*next.height];
        }
        if(next.pixels.length==0)return;
        ByteBuffer raw=ByteBuffer.wrap(next.pixels).order(ByteOrder.LITTLE_ENDIAN);
        while(raw.hasRemaining()) {
            int i=raw.getInt(),n=raw.getInt();
            if(n<0)Arrays.fill(colors,i,i-n,raw.getInt()|0xff000000);
            else for(int end=i+n;i<end;i++)colors[i]=raw.getInt()|0xff000000;
        }
        bitmap.setPixels(colors,next.firstRow*next.width,next.width,
                0,next.firstRow,next.width,next.lastRow-next.firstRow);
    }
    void paint(Canvas canvas,Frame state,int width,int height,String preedit) {
        if(bitmap==null || state==null) { canvas.drawColor(0xff2e2e32);return; }
        target.set(0,0,width,height);
        canvas.drawBitmap(bitmap,null,target,paint);
        if(preedit.isEmpty())return;
        // Only a pending IME composition is local. All committed text and glyphs come from SDL.
        int save=canvas.save();
        canvas.scale((float)width/state.width,(float)height/state.height);
        canvas.clipRect(0,state.top,state.width,state.bottom);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(15f);
        float span=Math.min(state.width,paint.measureText(preedit)+10);
        float left=Math.max(0,Math.min(state.x,state.width-span));
        float top=Math.max(state.top,Math.min(state.y,state.bottom-state.lineHeight));
        paint.setColor(0xff25435d);
        canvas.drawRect(left,top,left+span,top+state.lineHeight,paint);
        paint.setColor(0xff91d4ff);
        canvas.drawRect(left,top+state.lineHeight-2,left+span,top+state.lineHeight,paint);
        paint.setColor(0xffffffff);
        canvas.drawText(preedit,left+4,top+state.lineHeight-5,paint);
        canvas.restoreToCount(save);
    }
}
