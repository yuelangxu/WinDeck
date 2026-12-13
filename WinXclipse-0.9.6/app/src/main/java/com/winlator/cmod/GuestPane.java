package com.winlator.cmod;

import android.content.*;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.concurrent.*;

/** Direct Android view. No guest screenshot is encoded or posted to the page. */
final class GuestPane extends ImageView implements ServiceConnection {
    private static final int W=512,H=336;
    private final Context owner;
    private final GuestApps guest;
    private final ThreadPoolExecutor rpc=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8),r->new Thread(r,"WinDeck-guest"));
    private IBinder service;
    private boolean bound;
    private volatile boolean closed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final java.util.function.Consumer<String> fail;
    private final Runnable timeout=()->error("Guest activity did not respond.");
    GuestPane(Context context,GuestApps guest,java.util.function.Consumer<String> fail){
        super(context);
        owner=context.getApplicationContext();
        this.guest=guest;
        this.fail=fail;
        setScaleType(ScaleType.FIT_CENTER);
        setBackgroundColor(Color.rgb(244,247,250));
        setVisibility(INVISIBLE);
    }
    void start(){
        try {
            Intent intent=new Intent(owner,GuestApkService.class);
            bound=Build.VERSION.SDK_INT>=29 && owner.bindIsolatedService(intent,Context.BIND_AUTO_CREATE,
                    "guest"+UUID.randomUUID().toString().replace("-",""),owner.getMainExecutor(),this);
            if(!bound)error("Isolated process unavailable.");
            else main.postDelayed(timeout,12000);
        }catch(RuntimeException e){error("This device could not create an isolated process.");}
    }
    void place(ViewGroup parent,int x,int y,int w,int h){
        if(closed)return;
        if(w<1||h<1||x<0||y<0||w>parent.getWidth()+1||h>parent.getHeight()+1){setVisibility(INVISIBLE);return;}
        if(getParent()!=parent){
            if(getParent()!=null)((ViewGroup)getParent()).removeView(this);
            parent.addView(this,new FrameLayout.LayoutParams(w,h));
        }
        ViewGroup.LayoutParams lp=getLayoutParams();
        if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;setLayoutParams(lp);}
        setTranslationX(x);setTranslationY(y);
        if(getDrawable()!=null)setVisibility(VISIBLE);
    }
    @Override public void onServiceConnected(ComponentName name,IBinder binder){
        if(!closed){service=binder;enqueue(guest.multi?GuestApkService.START_PARTS:GuestApkService.START,0,0,0);}
    }
    @Override public void onServiceDisconnected(ComponentName name){error("The guest process exited.");}
    @Override public void onBindingDied(ComponentName name){error("Isolated session expired.");}
    @Override public void onNullBinding(ComponentName name){error("An isolated UID is required.");}
    private void error(String reason){
        if(closed)return;
        Log.w("WinDeckGuest",reason);
        close();fail.accept(reason);
    }
    void close(){
        if(closed)return;
        closed=true;
        main.removeCallbacks(timeout);
        rpc.shutdownNow();
        if(bound){owner.unbindService(this);bound=false;}
        if(getParent()!=null)((ViewGroup)getParent()).removeView(this);
        setImageDrawable(null);
        Log.i("WinDeckGuest","Released "+guest.pkg);
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action>MotionEvent.ACTION_CANCEL||closed||service==null)return true;
        float scale=Math.min(getWidth()/(float)W,getHeight()/(float)H);
        float x=(e.getX()-(getWidth()-W*scale)/2f)/scale;
        float y=(e.getY()-(getHeight()-H*scale)/2f)/scale;
        if(action!=MotionEvent.ACTION_MOVE || rpc.getQueue().isEmpty())
            enqueue(GuestApkService.INPUT,action,x,y);
        return true;
    }
    private void enqueue(int code,int action,float x,float y){
        IBinder dest=service;
        final long time=SystemClock.uptimeMillis();
        try{rpc.execute(()->{
            if(closed)return;
            Parcel req=Parcel.obtain(),resp=Parcel.obtain();
            ParcelFileDescriptor apk=null;
            ParcelFileDescriptor[] set=null;
            boolean start=code==GuestApkService.START || code==GuestApkService.START_PARTS;
            try{
                req.writeInterfaceToken(GuestApkService.DESCRIPTOR);
                if(start){
                    if(code==GuestApkService.START_PARTS)set=GuestResourceSet.write(req,guest);
                    else{
                        apk=ParcelFileDescriptor.open(guest.file,ParcelFileDescriptor.MODE_READ_ONLY);
                        req.writeFileDescriptor(apk.getFileDescriptor());
                    }
                    req.writeString(guest.pkg);req.writeString(guest.launcher);req.writeInt(W);req.writeInt(H);
                }else{
                    req.writeInt(action);req.writeFloat(x);req.writeFloat(y);req.writeLong(time);
                }
                if(!dest.transact(code,req,resp,0)||resp.dataSize()>W*H*2+2048||resp.hasFileDescriptors())
                    throw new IOException("Invalid guest reply.");
                int ok=resp.readInt(),uid=resp.readInt();
                String detail=resp.readString();
                if(detail==null||detail.length()>400||uid==android.os.Process.myUid())
                    throw new IOException("Incompatible guest reply.");
                if(ok!=1)throw new IOException(detail);
                if(resp.readInt()!=W||resp.readInt()!=H)throw new IOException("Invalid frame size.");
                byte[] pixels=new byte[W*H*2];
                resp.readByteArray(pixels);
                Bitmap bitmap=Bitmap.createBitmap(W,H,Bitmap.Config.RGB_565);
                bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels));
                if(start)Log.i("WinDeckGuest","Ready "+guest.pkg+" uid="+uid+" host="+android.os.Process.myUid()+" 512x336");
                main.post(()->{
                    if(closed){bitmap.recycle();return;}
                    main.removeCallbacks(timeout);
                    setImageBitmap(bitmap);
                    if(visible)setVisibility(VISIBLE);
                });
            }catch(Exception e){
                String problem=e instanceof IOException && e.getMessage()!=null?e.getMessage():"Guest connection closed.";
                main.post(()->error(problem));
            }finally{
                req.recycle();resp.recycle();GuestResourceSet.release(set);
                if(apk!=null)try{apk.close();}catch(IOException ignored){}
            }
        });}catch(RejectedExecutionException e){error("Too many pending guest inputs.");}
    }
    private boolean visible;
    void showAt(ViewGroup parent,int x,int y,int w,int h){
        visible=w>0&&h>0&&x>=0&&y>=0&&w<=parent.getWidth()+1&&h<=parent.getHeight()+1;
        place(parent,x,y,w,h);
    }
}
