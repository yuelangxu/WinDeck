package com.winlator.cmod;

import android.app.Activity;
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
        } else if ("linuxtouch".equals(id)) {
            DeskTouchView list=new DeskTouchView(desk.getContext());
            list.catalog(target->desk.panelAction("openTool",target));
            view=list;
        } else if (DeskTouchSlot.find(id)!=null) {
            DeskTouchView pane=new DeskTouchView(desk.getContext());
            pane.direct(DeskTouchSlot.find(id),()->requestClose(id));
            view=pane;
        } else if ("linuxdeb".equals(id)) {
            view = new DeskDebPane(desk.getContext(), () -> requestClose("linuxdeb"));
        } else if ("linuxapps".equals(id)) {
            view = new DeskLinuxPane(desk.getContext(), worker, desk::saveTool);
        } else if ("linuxlite".equals(id)) {
            DeskLiteView lite = new DeskLiteView(desk.ownerActivity(), null, () -> closeLite(id));
            lite.onSaved(() -> desk.panelAction("diskChanged",""));
            view = lite;
        } else if ("linuxxl".equals(id)) {
            DeskXLView lite = new DeskXLView(desk.ownerActivity(), null, () -> closeXL(id));
            lite.onSaved(() -> desk.panelAction("diskChanged",""));
            view = lite;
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
            DeskLiteView lite = client instanceof DeskLiteView ? (DeskLiteView)client : null;
            DeskXLView xl = client instanceof DeskXLView ? (DeskXLView)client : null;
            if (lite!=null) lite.movingBetweenFrames(true);
            if (xl!=null) xl.movingBetweenFrames(true);
            DeskTouchView touch = client instanceof DeskTouchView ? (DeskTouchView)client : null;
            if (touch!=null) touch.movingBetweenFrames(true);
            try {
                if(lite!=null)lite.useActivity(desk.ownerActivity());
                if(xl!=null)xl.useActivity(desk.ownerActivity());
                attach(client,parent);
            } finally {
                if(panel!=null)panel.movingBetweenFrames(false);
                if(lite!=null)lite.movingBetweenFrames(false);
                if(xl!=null)xl.movingBetweenFrames(false);
                if(touch!=null)touch.movingBetweenFrames(false);
            }
        }
    }

    void deb(DeskStorage storage, String input) {
        try{
            org.json.JSONObject doc=new org.json.JSONObject(input);
            String path=doc.getString("path"), version=doc.getString("version");
            if(path.isEmpty()||version.isEmpty()||path.length()>4096||version.length()>1024)return;
            View view=obtain("linuxdeb");
            if(!(view instanceof DeskDebPane))return;
            ((DeskDebPane)view).select(storage,path,version);
            desk.panelAction("openTool","linuxdeb");
        }catch(org.json.JSONException invalid){
            desk.notice("Linux","Reopen this package in File Manager.");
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
        desk.ask(title, "Your original file will not change. Edits in this window will be lost.",
                "Discard edits", apply);
    }

    void lite(String value) {
        DeskLiteFiles.Item item=DeskLiteFiles.choice(value);
        if (item==null) return;
        View editor=obtain("linuxlite");
        if (!(editor instanceof DeskLiteView)) return;
        ((DeskLiteView)editor).openFromList(item);
        desk.panelAction("openTool","linuxlite");
    }

    private void closeLite(String id) {
        if (disposed) return;
        View editor=clients.get(id);
        if (editor instanceof DeskLiteView) remove(id,editor);
        desk.panelAction("closeTool",id);
    }

    void xl(String value) {
        DeskXLFiles.Item item=DeskXLFiles.choice(value);
        if (item==null) return;
        View editor=obtain("linuxxl");
        if (!(editor instanceof DeskXLView)) return;
        ((DeskXLView)editor).openFromList(item);
        desk.panelAction("openTool","linuxxl");
    }

    private void closeXL(String id) {
        if (disposed) return;
        View editor=clients.get(id);
        if (editor instanceof DeskXLView) remove(id,editor);
        desk.panelAction("closeTool",id);
    }

    void requestClose(String id) {
        if ("linuxlite".equals(id)) {
            if (disposed) return;
            View editor=clients.get(id);
            if (editor instanceof DeskLiteView) ((DeskLiteView)editor).requestClose();
            else closeLite(id);
            return;
        }
        if ("linuxxl".equals(id)) {
            if (disposed) return;
            View editor=clients.get(id);
            if (editor instanceof DeskXLView) ((DeskXLView)editor).requestClose();
            else closeXL(id);
            return;
        }
        if (disposed || id==null || !("linuxapps".equals(id) || "linuxtouch".equals(id) || DeskTouchSlot.find(id)!=null || "linuxdeb".equals(id) || "sharedfiles".equals(id) || id.startsWith("ios:"))) return;
        View view = clients.get(id);
        Runnable done = () -> {
            if (disposed || clients.get(id) != view) return;
            if (view != null) remove(id,view);
            desk.panelAction("closeTool",id);
        };
        if (view instanceof DeskTouchView) {
            ((DeskTouchView)view).requestClose(done);
            return;
        }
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
        if (view instanceof DeskTouchView) ((DeskTouchView)view).masked(false);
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
        DeskSmallClient.place(view,x,y,w,h);
        view.setVisibility(View.VISIBLE);
        if (view instanceof DeskTouchView) ((DeskTouchView)view).placed();
    }

    View activeView(String id){ return active.equals(id)?clients.get(id):null; }

    void mask(String id) {
        View view = clients.get(id);
        if (view instanceof DeskTouchView) ((DeskTouchView)view).masked(true);
        if (view != null) view.setAlpha(0f);
    }
    void reveal() {
        View view = clients.get(active);
        if (view != null) view.setAlpha(1f);
        if (view instanceof DeskTouchView) ((DeskTouchView)view).masked(false);
    }
    private void remove(String id, View view) {
        if (active.equals(id)) active = "";
        hide(id,view,false);
        desk.forgetFrame(id);
        if (view instanceof DeskLinuxPane) ((DeskLinuxPane)view).cancel();
        if (view instanceof DeskDebPane) ((DeskDebPane)view).dispose();
        if (view instanceof DeskTouchView) ((DeskTouchView)view).dispose();
        if (view instanceof DeskLiteView) ((DeskLiteView)view).dispose();
        if (view instanceof DeskXLView) ((DeskXLView)view).dispose();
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
