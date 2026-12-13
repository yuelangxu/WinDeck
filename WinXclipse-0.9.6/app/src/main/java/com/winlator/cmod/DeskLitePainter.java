package com.winlator.cmod;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import static com.winlator.cmod.DeskLiteWire.*;

/** Paints only the geometry chosen by Lite's own DocView, RootView and StatusView. */
final class DeskLitePainter {
    static final int BACKGROUND=0xff1d232f;
    private final Paint fill=new Paint();
    private final Paint code=font(16.5f,10),status=font(13f,8);
    private final float bodyBase=baseline(code,21),statusBase=baseline(status,18);
    private static Paint font(float sp,int cell) {
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(Typeface.MONOSPACE);
        p.setTextSize(sp);
        float measure=p.measureText("M");
        if(measure>0) p.setTextScaleX(cell/measure);
        return p;
    }
    private static float baseline(Paint p,int box) {
        return (box-p.ascent()-p.descent())/2f;
    }
    // Keep hit tests, cursor placement and fallback glyph advances in sync with display.c.
    static int cells(int c) {
        if(c=='\t') return 2;
        if(c<32 || c==127 || (c>=0x300 && c<=0x36f) || (c>=0xfe00 && c<=0xfe0f) || c==0x200d) return 0;
        return (c>=0x1100 && c<=0x115f) || (c>=0x2e80 && c<=0xa4cf) ||
                (c>=0xac00 && c<=0xd7a3) || (c>=0xf900 && c<=0xfaff) ||
                (c>=0xfe10 && c<=0xfe6f) || (c>=0xff01 && c<=0xff60) ||
                (c>=0xffe0 && c<=0xffe6) || (c>=0x1f000 && c<=0x3fffd) ? 2 : 1;
    }
    private void text(Canvas canvas,Draw op) {
        Paint p=op.kind==3 ? code : status;
        p.setColor(op.color);
        float base=op.y+(op.kind==3 ? bodyBase : statusBase);
        int x=op.x;
        String s=op.text;
        for(int i=0;i<s.length();) {
            int c=s.codePointAt(i),n=i+Character.charCount(c);
            if(c=='\t') { x+=2*op.w; i=n; continue; }
            int advance=cells(c)*op.w;
            if(c>=32 && c<127) {
                while(n<s.length() && s.charAt(n)>=32 && s.charAt(n)<127) {
                    n++;
                    advance+=op.w;
                }
            }
            while(n<s.length() && cells(s.codePointAt(n))==0) n+=Character.charCount(s.codePointAt(n));
            if(advance>0) {
                float offset=0;
                if(c>=128) offset=Math.max(0,(advance-p.measureText(s,i,n))*.5f);
                canvas.drawText(s,i,n,x+offset,base,p);
            }
            x+=advance;
            i=n;
        }
    }
    void paint(Canvas canvas,Frame frame,int width,int height,String composing) {
        canvas.drawColor(BACKGROUND);
        if(frame==null) return;
        int saved=canvas.save();
        canvas.scale((float)width/frame.width,(float)height/frame.height);
        int caretX=12,caretY=8;
        canvas.save();
        for(Draw op:frame.draw) {
            switch(op.kind) {
                case 1:
                    canvas.restore(); canvas.save();
                    canvas.clipRect(op.x,op.y,op.x+op.w,op.y+op.h);
                    break;
                case 2:
                    fill.setColor(op.color);
                    canvas.drawRect(op.x,op.y,op.x+op.w,op.y+op.h,fill);
                    if(op.color==0xff79d4ff && op.w<=3) { caretX=op.x; caretY=op.y; }
                    break;
                default: text(canvas,op);
            }
        }
        canvas.restore();
        if(!composing.isEmpty()) {
            String preview=composing.replace('\n',' ');
            float span=Math.min(frame.width-8,Math.max(16,code.measureText(preview)+10));
            float left=Math.max(4,Math.min(frame.width-span-4,caretX));
            float y=Math.max(0,Math.min(frame.height-26,caretY));
            fill.setColor(0xff263d56);
            canvas.drawRoundRect(left,y,left+span,y+25,4,4,fill);
            fill.setColor(0xff79d4ff);
            canvas.drawRect(left+3,y+23,left+span-3,y+25,fill);
            canvas.clipRect(left,y,left+span-3,y+25);
            code.setColor(0xfff0f6ff);
            canvas.drawText(preview,left+4,y+2+bodyBase,code);
        }
        canvas.restoreToCount(saved);
    }
}
