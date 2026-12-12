package com.winlator.cmod;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import java.util.HashMap;
import local.windeck.ios.DeckBundle;
import local.windeck.ios.DeckResource;
import local.windeck.ios.DeckPanelView;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Native clients inside the shell's windows. Only the front one accepts input. */
final class DeskPanels {
    private final DeskWeb desk;
    private final Map<String, View> clients = new HashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 2, 12, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), r -> new Thread(r, "WinDeck tools"));
    private String active = "";
    private boolean disposed;

    DeskPanels(DeskWeb desk) {
        this.desk = desk;
        worker.allowCoreThreadTimeOut(true);
    }

    private View obtain(String id) {
        if (disposed || !(desk.getParent() instanceof ViewGroup)) return null;
        View view = clients.get(id);
        if (view != null) return view;
        if ("sharedfiles".equals(id)) {
            view = new DeskShare(desk,new DeskStorage(desk.ownerActivity()));
        } else if ("linuxapps".equals(id)) {
            view = new DeskLinuxPane(desk.getContext(), worker, desk::saveTool);
        } else return null;
        clients.put(id, view);
        attach(view, (ViewGroup)desk.getParent());
        return view;
    }

    boolean ios(String key, DeckBundle bundle, DeckResource doc) {
        if (disposed || !(desk.getParent() instanceof ViewGroup)) return false;
        if (clients.containsKey(key)) return true;
        int n=0;
        for(View view:clients.values()) if(view instanceof DeckPanelView) n++;
        if (n>=4) return false;
        DeckPanelView view=doc==null?DeckPanelView.forBundle(desk.getContext(),bundle):
                DeckPanelView.forResource(desk.getContext(),bundle,doc);
        clients.put(key,view);
        attach(view,(ViewGroup)desk.getParent());
        return true;
    }

    private static void attach(View view, ViewGroup parent) {
        if (view.getParent() instanceof ViewGroup) ((ViewGroup)view.getParent()).removeView(view);
        view.setVisibility(View.GONE);
        view.setAlpha(1f);
        parent.addView(view, new FrameLayout.LayoutParams(1,1));
    }

    void attachTo(ViewGroup parent) {
        active = "";
        for (View client : clients.values()) {
            DeckPanelView panel = client instanceof DeckPanelView ? (DeckPanelView)client : null;
            if (panel!=null) panel.movingBetweenFrames(true);
            try {attach(client,parent);} finally {if(panel!=null)panel.movingBetweenFrames(false);}
        }
    }

    void document(String text) {
        if (text == null || text.length() > DeskLinuxMarkdown.MAX_BYTES) return;
        View view = obtain("linuxapps");
        if (!(view instanceof DeskLinuxPane)) return;
        final DeskLinuxPane pane = (DeskLinuxPane)view;
        Runnable open = () -> {
            if (disposed || clients.get("linuxapps") != pane) return;
            pane.setDocument(text);
            pane.scrollTo(0,0);
            desk.panelAction("openTool","linuxapps");
        };
        if (pane.hasEdits()) confirm("Replace the text in Linux Tools?", open);
        else open.run();
    }

    private void confirm(String title, Runnable apply) {
        Activity owner = desk.ownerActivity();
        if (disposed || owner.isFinishing() || owner.isDestroyed()) return;
        new AlertDialog.Builder(owner).setTitle(title)
                .setMessage("Your original file will not change. Edits in this window will be lost.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Discard edits", (d,w)->apply.run()).show();
    }

    void requestClose(String id) {
        if (disposed || id==null || !("linuxapps".equals(id) || "sharedfiles".equals(id) || id.startsWith("ios:"))) return;
        View view = clients.get(id);
        Runnable done = () -> {
            if (disposed || clients.get(id) != view) return;
            if (view != null) remove(id,view);
            desk.panelAction("closeTool",id);
        };
        if (view instanceof DeskLinuxPane && ((DeskLinuxPane)view).hasEdits())
            confirm("Close Linux Tools?",done);
        else done.run();
    }

    private void hide(String id, View view, boolean retain) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (retain) {
            Bitmap image = still(view);
            if (image != null) desk.park(id,image,true);
        }
        if (view.hasFocus()) {
            view.getContext().getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(view.getWindowToken(),0);
            desk.requestFocus();
        }
        view.setVisibility(View.GONE);
        view.setAlpha(1f);
    }

    // One bounded local still when covered by a window or menu. Never written to disk.
    static Bitmap still(View view) {
        int w = view.getWidth(), h = view.getHeight();
        if (w < 2 || h < 2 || !view.isShown()) return null;
        Bitmap image = null;
        try {
            double scale = Math.min(1,Math.sqrt(825000d / ((double)w*h)));
            image = Bitmap.createBitmap(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(image);
            canvas.scale(image.getWidth()/(float)w,image.getHeight()/(float)h);
            canvas.translate(-view.getScrollX(),-view.getScrollY());
            view.draw(canvas);
            return image;
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            if (image != null) image.recycle();
            return null;
        }
    }

    void place(String id, int x, int y, int w, int h) {
        if (disposed) return;
        if (x < 0 || y < 0 || w <= 1 || h <= 1 || x >= desk.getWidth() || y >= desk.getHeight() || !desk.isShown()) id = "";
        if (!active.equals(id)) {
            View previous = clients.get(active);
            if (previous != null) hide(active,previous,true);
            active = "";
        }
        if (id == null || id.isEmpty()) return;
        View view = obtain(id);
        if (view == null) return;
        active = id;
        w = Math.min(desk.getWidth()-x,w);
        h = Math.min(desk.getHeight()-y,h);
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params.width != w || params.height != h) {
            params.width = w; params.height = h; view.setLayoutParams(params);
        }
        view.setTranslationX(x);
        view.setTranslationY(y);
        view.setVisibility(View.VISIBLE);
    }

    View activeView(String id){ return active.equals(id)?clients.get(id):null; }

    void mask(String id) {
        View view = clients.get(id);
        if (view != null) view.setAlpha(0f);
    }
    void reveal() {
        View view = clients.get(active);
        if (view != null) view.setAlpha(1f);
    }
    private void remove(String id, View view) {
        if (active.equals(id)) active = "";
        hide(id,view,false);
        desk.forgetFrame(id);
        if (view instanceof DeskLinuxPane) ((DeskLinuxPane)view).cancel();
        if (view instanceof DeckPanelView) ((DeckPanelView)view).close();
        if (view instanceof DeskShare) ((DeskShare)view).close();
        if (view.getParent() instanceof ViewGroup) ((ViewGroup)view.getParent()).removeView(view);
        clients.remove(id);
    }
    void dispose() {
        disposed = true;
        for (Map.Entry<String,View> entry : new HashMap<>(clients).entrySet())
            remove(entry.getKey(),entry.getValue());
        worker.shutdownNow();
    }
}
