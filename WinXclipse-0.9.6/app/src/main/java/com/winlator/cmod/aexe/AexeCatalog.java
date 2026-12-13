package com.winlator.cmod.aexe;

import android.content.*;
import android.os.Build;
import android.view.View;

/** Local PackageManager changes only. The existing launcher filters, validates and indexes actual apps. */
public final class AexeCatalog extends BroadcastReceiver implements View.OnAttachStateChangeListener {
    private final View view;
    private final Runnable refresh;
    private final Context app;
    private boolean registered;

    public static void watch(View panel,Runnable refresh){
        AexeCatalog observer=new AexeCatalog(panel,refresh);
        panel.addOnAttachStateChangeListener(observer);
        if(panel.isAttachedToWindow()) observer.onViewAttachedToWindow(panel);
    }
    private AexeCatalog(View view,Runnable refresh) {
        this.view=view;
        this.refresh=refresh;
        this.app=view.getContext().getApplicationContext();
    }
    @Override public void onViewAttachedToWindow(View ignored) {
        if(registered) return;
        IntentFilter changed=new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        changed.addAction(Intent.ACTION_PACKAGE_REPLACED);
        changed.addAction(Intent.ACTION_PACKAGE_REMOVED);
        changed.addAction(Intent.ACTION_PACKAGE_CHANGED);
        changed.addDataScheme("package");
        try{
            if(Build.VERSION.SDK_INT>=33) app.registerReceiver(this,changed,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(this,changed);
            registered=true;
        }catch(SecurityException ignoredPermission){/* A manual catalog refresh still resolves installed apps. */}
    }
    @Override public void onViewDetachedFromWindow(View ignored) {
        if(registered){app.unregisterReceiver(this);registered=false;}
        view.removeCallbacks(refresh);
    }
    @Override public void onReceive(Context context,Intent intent) {
        if(!registered || !(Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction()) ||
            Intent.ACTION_PACKAGE_REPLACED.equals(intent.getAction()) ||
            Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction()) ||
            Intent.ACTION_PACKAGE_CHANGED.equals(intent.getAction()))) return;
        view.removeCallbacks(refresh);
        view.postDelayed(refresh,600);
    }
}
