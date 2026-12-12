package com.winlator.cmod;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import java.util.Random;

/** Responsive vector landscape shared with the Wine wallpaper. */
public class DeckArt extends Drawable {
    final boolean hero;
    public DeckArt(boolean hero){this.hero=hero;}
    public static Bitmap wallpaper(int w,int h){
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        DeckArt d=new DeckArt(false); d.setBounds(0,0,w,h);d.draw(new Canvas(b));return b;
    }
    @Override public void draw(Canvas c){
        Rect b=getBounds(); float w=b.width(),h=b.height();
        if(w<=0||h<=0)return;
        c.save(); c.translate(b.left,b.top);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG); Path q=new Path();
        float r=hero?h*.11f:0;
        q.addRoundRect(new RectF(0,0,w,h),r,r,Path.Direction.CW);c.clipPath(q);
        p.setShader(new LinearGradient(0,0,0,h,new int[]{0xff191d52,0xff614cc0,0xffec8396,0xffffad70,0xff433582,0xff17274e},new float[]{0,.36f,.565f,.63f,.77f,1},Shader.TileMode.CLAMP));
        c.drawPaint(p);p.setShader(null);
        Random rng=new Random(70);
        for(int i=0;i<180;i++){p.setColor((rng.nextInt(150)+70)<<24|0xffffff); c.drawCircle(w*rng.nextFloat(),h*.47f*rng.nextFloat(),h*(.0006f+.0026f*rng.nextFloat()),p);}
        float x=w*(hero?.797f:.685f),y=h*.453f;
        p.setShader(new RadialGradient(x,y,h*.44f,0x9bffad5c,0x00ff8664,Shader.TileMode.CLAMP));c.drawPaint(p);
        p.setShader(new LinearGradient(0,.245f*h,0,h*.65f,0xfffff4bd,0xffffa565,Shader.TileMode.CLAMP));
        c.drawCircle(x,y,.181f*h,p);p.setShader(null);
        for(int k=0;k<3;k++){
            p.setColor(new int[]{0xff9361a7,0xff573c8c,0xff33296d}[k]);
            q.reset();q.moveTo(0,h*.65f);
            for(int i=0;i<=100;i++){
                float pos=i*w/100f;
                double z=pos/h;
                float ridge=(float)(.45+.058*k+.063*Math.sin(5*z+2*k)+.04*Math.sin(11*z+k)+.021*rng.nextFloat());
                float valley=.61f-Math.abs(x-pos)*.32f/h;
                q.lineTo(pos,h*Math.max(valley,ridge));
            }
            q.lineTo(w,h*.65f);q.close();c.drawPath(q,p);
        }
        for(int i=0;i<145;i++){
            float t=rng.nextFloat(); float xx=x+(rng.nextFloat()-.5f)*h*(.25f+t*.45f);
            p.setColor((int)(180*(1-t))<<24|0xffde98);
            c.drawRect(xx,h*(.65f+t*.35f),xx+h*rng.nextFloat()*.08f,h*(.653f+t*.35f),p);
        }
        for(int side=0;side<2;side++){
            c.save();if(side==1){c.translate(w,0);c.scale(-1,1);}
            for(int z=0;z<2;z++){
                float reach=w*(side==0?.56f:.31f)*(1-z*.34f);
                p.setColor(z==0?0xff191c4b:0xff0c1231);
                q.reset();q.moveTo(0,h);q.lineTo(0,h*.6f);
                for(int i=0;i<=100;i++){
                    float f=i/100f,xx=f*reach,yy=h*(.527f+.365f*f+.175f*z+.13f*f*f*f+.028f*(float)Math.sin(f*9f));
                    q.lineTo(xx,yy);
                    if(rng.nextInt(3)!=0){
                        float ht=h*(.012f+.105f*rng.nextFloat())*(1-f);
                        q.lineTo(xx+ht*.18f,yy-ht);q.lineTo(xx+.36f*ht,yy);
                    }
                }
                q.lineTo(reach,h);q.close();c.drawPath(q,p);
            }
            c.restore();
        }
        if(hero){
            p.setShader(new LinearGradient(0,0,w*.82f,0,new int[]{0xff141c40,0xeb1b204d,0x00112250},new float[]{0,.42f,1},Shader.TileMode.CLAMP));c.drawPaint(p);
        }
        c.restore();
    }
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    public void setAlpha(int a){}
    public void setColorFilter(ColorFilter f){}
}
