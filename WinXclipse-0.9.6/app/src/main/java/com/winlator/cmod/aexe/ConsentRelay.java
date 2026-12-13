package com.winlator.cmod.aexe;

import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.Toast;
import java.io.*;

/** Host-only activity. The original desktop activity needs no onActivityResult changes. */
public final class ConsentRelay extends Activity {
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private static Offer next; // main thread only
    private static String active;
    private Offer offer;
    private boolean ending,resumed,deferred;

    private static final class Offer implements Closeable {
        final String ticket;
        final AexeSet set;
        final ConsentPipe pipe;
        final Runnable refresh;
        volatile boolean newMark;
        Offer(String id,AexeSet set,ConsentPipe pipe,Runnable refresh){
            this.ticket=id;this.set=set;this.pipe=pipe;this.refresh=refresh;
        }
        @Override public void close(){pipe.close();}
    }

    /** Called after a deliberate system-install choice. The caller retains its own copy. */
    static void request(Activity owner,AexeSet set,ParcelFileDescriptor source,Runnable refresh)throws IOException {
        ConsentRules.require(Looper.myLooper()==Looper.getMainLooper() && active==null && next==null &&
            !owner.isDestroyed() && !owner.isFinishing() && source!=null);
        int uid=ConsentPeer.require(owner,ConsentRules.CLIENT,-1);
        String id=ConsentRules.newTicket();
        ParcelFileDescriptor copy=ParcelFileDescriptor.dup(source.getFileDescriptor());
        try{
            ConsentPipe pipe=new ConsentPipe(owner.getApplicationContext(),copy,set,id,uid);
            next=new Offer(id,set,pipe,refresh);
            active=id;
            UI.postDelayed(()->expire(id,pipe),ConsentRules.WINDOW);
            owner.startActivity(new Intent(owner,ConsentRelay.class).putExtra(ConsentRules.KEY,id));
        }catch(IOException | RuntimeException unavailable){
            ConsentPeer.close(copy);
            next=null;active=null;
            throw unavailable;
        }
    }

    private static void expire(String id,ConsentPipe pipe){
        pipe.close(); // No effect on a descriptor already transferred to the installer.
        if(next!=null && next.ticket.equals(id)){
            next=null;
            if(id.equals(active))active=null;
        }
    }

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        String id=getIntent().getStringExtra(ConsentRules.KEY);
        if(saved!=null || next==null || !next.ticket.equals(id) || !id.equals(active)){
            end("Reopen the original download in WinDeck.");return;
        }
        Offer current=next;next=null;offer=current;
        Context app=getApplicationContext();
        new Thread(()->{
            try{
                ConsentPeer.require(app,ConsentRules.CLIENT,-1);
                current.newMark=ConsentGate.hold(app,current.set);
                runOnUiThread(()->launch(current));
            }catch(IOException | RuntimeException failure){
                runOnUiThread(()->end("WinDeck could not prepare the verified installer."));
            }
        },"WinDeck-Offer").start();
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;
        if(deferred && offer!=null){deferred=false;launch(offer);}
    }
    @Override protected void onPause(){resumed=false;super.onPause();}
    private void launch(Offer current){
        if(ending || isFinishing() || isDestroyed() || current!=offer)return;
        if(!resumed){deferred=true;return;}
        try{
            ConsentPeer.require(this,ConsentRules.CLIENT,-1);
            Bundle payload=new Bundle();
            payload.putString(ConsentRules.KEY,current.ticket);
            payload.putBinder(ConsentRules.CHANNEL,current.pipe);
            Intent target=new Intent(ConsentRules.ACTION)
                .setClassName(ConsentRules.CLIENT,ConsentRules.ENTRY).putExtras(payload);
            ActivityOptions options=ActivityOptions.makeBasic();
            if(Build.VERSION.SDK_INT>=34)options.setShareIdentityEnabled(true);
            startActivityForResult(target,ConsentRules.REVIEW,options.toBundle());
        }catch(IOException | RuntimeException unavailable){
            end("The verified WinDeck installer is unavailable.");
        }
    }

    @Override protected void onActivityResult(int code,int result,Intent reply){
        super.onActivityResult(code,result,reply);
        Offer current=offer;
        if(code!=ConsentRules.REVIEW || current==null || ending)return;
        current.close();
        if(result!=RESULT_OK){
            try{
                if(ConsentRules.cancelledBeforeSubmit(current.newMark,current.pipe.delivered,current.ticket,
                    reply==null?null:reply.getStringExtra(ConsentRules.KEY),
                    reply!=null && reply.getBooleanExtra("unsubmitted",false)))
                    ConsentGate.release(this,current.set,false);
            }catch(IOException | RuntimeException uncertain){ /* Keep the hold if status is ambiguous. */ }
            end(null);return;
        }
        long stamp;
        try{
            ConsentRules.require(current.pipe.delivered && reply!=null &&
                current.ticket.equals(reply.getStringExtra(ConsentRules.KEY)) &&
                current.set.packageName.equals(reply.getStringExtra("app")) &&
                current.set.versionCode==reply.getLongExtra("version",-1));
            stamp=reply.getLongExtra("update",0);
            ConsentRules.require(stamp>0);
        }catch(IOException | RuntimeException e){end("WinDeck could not verify the installation result.");return;}
        Context app=getApplicationContext();
        new Thread(()->{
            try{
                ConsentPeer.require(app,ConsentRules.CLIENT,-1);
                ConsentPackage.verify(app,current.set,stamp,-1);
                if(current.set.expansionBytes()>0)ConsentGate.release(app,current.set,true);
                runOnUiThread(()->{
                    if(ending || isDestroyed() || isFinishing())return;
                    try{if(current.refresh!=null)current.refresh.run();}
                    finally{end(current.set.expansionBytes()>0?"Game installed and data verified.":"Android app installed.");}
                });
            }catch(IOException | RuntimeException e){
                runOnUiThread(()->end("Android returned an unverified result. Reopen the original download."));
            }
        },"WinDeck-Verify").start();
    }
    private void end(String text){
        if(ending || isDestroyed())return;
        ending=true;
        if(text!=null)Toast.makeText(this,text,Toast.LENGTH_LONG).show();
        finish();
    }
    @Override protected void onDestroy(){
        ending=true;
        if(offer!=null){
            offer.close();
            if(offer.ticket.equals(active))active=null;
            offer=null;
        }
        super.onDestroy();
    }
}
