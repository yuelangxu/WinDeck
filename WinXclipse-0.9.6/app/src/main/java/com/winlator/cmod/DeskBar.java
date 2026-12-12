package com.winlator.cmod;

import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.json.JSONException;

/** Binds exactly one native taskbar to the current desktop parent. */
final class DeskBar {
    private final DeskWeb shell;
    private DeskBarModel model;
    private DeskBarView view;
    private boolean loading,failed,destroyed;
    private int lastSequence;
    private boolean logged;

    DeskBar(DeskWeb shell){this.shell=shell;}

    // Called on the WebView bridge thread. Only values cross to the UI thread.
    void receive(String json){
        try{
            DeskBarModel next=new DeskBarModel(json);
            shell.post(()->apply(next));
        }catch(JSONException|RuntimeException invalid){
            shell.post(()->fail("Unexpected taskbar data"));
        }
    }
    private void apply(DeskBarModel next){
        if(destroyed||next.seq<=lastSequence)return;
        lastSequence=next.seq;
        if(next.off){
            model=null;detach();failed=false;return;
        }
        model=next;
        if(failed){shell.barReady(next.seq,false);return;}
        if(view==null){
            if(loading)return;
            loading=true;
            DeskArt.load(shell.getContext().getApplicationContext().getAssets(),art->{
                loading=false;
                if(destroyed)return;
                if(art==null){fail("Theme unavailable");return;}
                try{
                    view=new DeskBarView(shell.getContext(),art,this::action);
                    Log.i("DeskBar","Aero theme ready, bytes="+art.bytes());
                    if(model!=null)present();
                }catch(RuntimeException|OutOfMemoryError unavailable){fail("Native controls unavailable");}
            });
        }else present();
    }
    private void present(){
        if(model==null||view==null||destroyed)return;
        try{
            if(!(shell.getParent() instanceof DeskSurface)){fail("No desktop root");return;}
            DeskSurface root=(DeskSurface)shell.getParent();
            if(root.getWidth()>0&&root.getWidth()-model.fixedWidth()<model.px(40)){
                fail("Not enough room");return;
            }
            view.render(model);
            if(view.getParent()!=root){
                detach();
                root.addView(view,root.indexOfChild(shell)+1,new FrameLayout.LayoutParams(-1,model.height,Gravity.BOTTOM));
            }else{
                ViewGroup.LayoutParams lp=view.getLayoutParams();
                if(lp.height!=model.height){lp.height=model.height;view.setLayoutParams(lp);}
            }
            visibility();
            shell.barReady(model.seq,true);
            if(!logged){
                logged=true;
                Log.i("DeskBar","Native taskbar attached "+root.getClass().getSimpleName()+" height="+model.height+" tasks="+model.tasks.length);
            }
        }catch(RuntimeException|OutOfMemoryError unavailable){fail("Could not draw the native taskbar");}
    }
    void visibility(){
        if(view!=null)view.setVisibility(model!=null&&!model.full&&shell.getVisibility()==View.VISIBLE?View.VISIBLE:View.GONE);
    }
    void moved(){
        if(view!=null&&model!=null&&!failed)present();
    }
    boolean contains(float x,float y){
        return view!=null&&view.getVisibility()==View.VISIBLE&&view.getParent()==shell.getParent()
                &&x>=view.getLeft()&&x<view.getRight()&&y>=view.getTop()&&y<view.getBottom();
    }
    private void action(int revision,String command,int index,int value){
        if(destroyed||model==null||model.full||model.blocked||!shell.isShown()
                ||model.revision!=revision||view.getParent()!=shell.getParent())return;
        shell.barCommand(revision,command,index,value);
    }
    private void fail(String reason){
        if(destroyed)return;
        failed=true;
        detach();
        Log.w("DeskBar",reason+"; using the web taskbar");
        if(model!=null)shell.barReady(model.seq,false);
    }
    private void detach(){
        if(view!=null&&view.getParent() instanceof ViewGroup)
            ((ViewGroup)view.getParent()).removeView(view);
    }
    void close(){
        destroyed=true;model=null;
        detach();view=null;
    }
}
