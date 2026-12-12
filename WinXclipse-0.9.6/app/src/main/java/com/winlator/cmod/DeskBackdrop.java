package com.winlator.cmod;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.IOException;
import java.io.InputStream;

/**
 * One wallpaper view per live desktop. It follows the WebView between the
 * launcher and Wine using the same MutableContextWrapper. All state changes
 * except decode() run on the UI thread. The meadow SVG stays in CSS.
 */
final class DeskBackdrop extends View {
    static final int BASE = 0xff075bae;
    private static final String ASSET = "desktop/aero.jpg";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF destination = new RectF();
    private Runnable changed;
    private Bitmap image;
    private boolean wanted, loading, failed, disposed;
    private boolean desktopVisible = true;

    DeskBackdrop(Context context, Runnable changed) {
        super(context);
        this.changed = changed;
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
    }

    // Two separate views can briefly coexist while the window host prepares.
    // Both draw the same immutable wallpaper. Neither view recycles shared pixels.
    void inherit(DeskBackdrop existing) {
        if (existing == null || existing.image == null || disposed) return;
        image = existing.image;
        wanted = true;
        fit();
        setDesktopVisible(desktopVisible);
    }

    /** Call immediately after inserting the WebView, before adding any overlays. */
    void attachBelow(View desktop) {
        if (disposed || !(desktop.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) desktop.getParent();
        if (getParent() == parent && parent.indexOfChild(this) + 1 == parent.indexOfChild(desktop)) return;
        detach();
        // The previous removal can change the WebView index on same-root reorders.
        int index = parent.indexOfChild(desktop);
        if (index < 0) return;
        int match = ViewGroup.LayoutParams.MATCH_PARENT;
        parent.addView(this, index, new FrameLayout.LayoutParams(match, match));
        setDesktopVisible(desktop.getVisibility() == VISIBLE);
    }

    private void detach() {
        if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
    }

    void setDesktopVisible(boolean visible) {
        desktopVisible = visible;
        setVisibility(visible && image != null && wanted ? VISIBLE : INVISIBLE);
    }

    /** True only when the WebView can safely make its wallpaper transparent. */
    boolean select(String wall) {
        if (disposed) return false;
        wanted = !"meadow".equals(wall);
        if (!wanted) {
            failed = false;
            // The render thread may still be displaying the previous frame.
            // Drop ownership without recycling a bitmap out from under it.
            image = null;
            setDesktopVisible(desktopVisible);
            return false;
        }
        if (image == null && !loading && !failed) {
            loading = true;
            AssetManager assets = getContext().getApplicationContext().getAssets();
            boolean hardware = isHardwareAccelerated();
            new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                Bitmap decoded = decode(assets, hardware);
                main.post(() -> complete(decoded));
            }, "WinDeck-wallpaper").start();
        }
        return image != null && getParent() != null;
    }

    /** A failed native decode should fall back to the original CSS image. */
    boolean failed() { return wanted && failed; }

    private static Bitmap decode(AssetManager assets, boolean hardware) {
        try (InputStream in = assets.open(ASSET, AssetManager.ACCESS_STREAMING)) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            options.inPreferredConfig = hardware ? Bitmap.Config.HARDWARE : Bitmap.Config.ARGB_8888;
            Bitmap result = BitmapFactory.decodeStream(in, null, options);
            if (result == null) throw new IOException("Invalid desktop wallpaper");
            result.prepareToDraw();
            return result;
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            Log.w("DeskBackdrop", "Use the CSS wallpaper", error);
            return null;
        }
    }

    private void complete(Bitmap decoded) {
        loading = false;
        if (disposed || !wanted) return;
        image = decoded;
        failed = decoded == null;
        fit();
        setDesktopVisible(desktopVisible);
        invalidate();
        if (changed != null) changed.run();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        fit();
    }

    private void fit() {
        if (image == null) return;
        cover(destination, image.getWidth(), image.getHeight(), getWidth(), getHeight());
    }

    // Same physical crop as body { background-position:center; background-size:cover }.
    // Include the taskbar area. No resized copy, density conversion or rotation buffer.
    static void cover(RectF out, int iw, int ih, int w, int h) {
        if (w <= 0 || h <= 0 || iw <= 0 || ih <= 0) { out.setEmpty(); return; }
        if ((long) w * ih >= (long) h * iw) {
            float y = (h - (float) w * ih / iw) * .5f;
            out.set(0, y, w, h - y);
        } else {
            float x = (w - (float) h * iw / ih) * .5f;
            out.set(x, 0, w - x, h);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        Bitmap current = image;
        if (current == null || destination.isEmpty() ||
                (!canvas.isHardwareAccelerated() && current.getConfig() == Bitmap.Config.HARDWARE)) {
            canvas.drawColor(BASE);
            return;
        }
        canvas.drawBitmap(current, (Rect) null, destination, paint);
    }

    @Override public boolean isOpaque() { return true; }

    void dispose() {
        disposed = true;
        changed = null;
        image = null;
        detach();
    }
}
