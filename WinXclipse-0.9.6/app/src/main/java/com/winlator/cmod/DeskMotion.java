package com.winlator.cmod;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;

/** One immutable client frame and one thin strip of real window chrome. Both
 * travel in the same display list. No second layout, JPEG, URL or DOM image
 * per movement. All ownership changes run on the UI thread. */
final class DeskMotion extends View {
    private final DeskWeb web;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect(), dst = new Rect();
    private int id, side, top, bottom, width, height;
    private Bitmap title, pixels;
    private boolean announced;
    private int moves,copies;
    private Runnable fallback;
    private final Runnable waitForTitle = () -> {
        if (id != 0 && !announced) clear(id, true);
    };

    DeskMotion(DeskWeb web) {
        super(web.getContext());
        this.web = web;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
        setFocusable(false);
        setClickable(false);
    }

    void arm(Activity owner, int seq, int x, int y, int w, int h, int border, int cap, int foot) {
        reset();
        if (copies>=2 || seq < 1 || owner == null || !web.isShown() || !(web.getParent() instanceof DeskSurface)
                || w < 64 || h < 64 || border < 0 || border > 72 || cap < 12 || cap > 220
                || foot < 0 || foot > 72 || 2 * border >= w || cap + foot >= h
                || x < 0 || y < 0 || w > 4096 || x + (long) w > web.getWidth() + 2
                || y + (long) h > web.getHeight() + 2) return;
        id = seq;
        side = border;
        top = cap;
        bottom = foot;
        Bitmap copy=null;
        copies++;
        try {
            int[] origin = new int[2];
            web.getLocationInWindow(origin);
            Rect strip = new Rect(x, y, x + w, y + cap);
            strip.offset(origin[0], origin[1]);
            copy = Bitmap.createBitmap(w, cap, Bitmap.Config.ARGB_8888);
            final Bitmap bar=copy;
            web.postDelayed(waitForTitle, 100);
            PixelCopy.request(owner.getWindow(), strip, bar, status -> {
                copies--;
                if (id != seq || status != PixelCopy.SUCCESS) {
                    bar.recycle();
                    if (id == seq) clear(seq, true);
                    return;
                }
                web.removeCallbacks(waitForTitle);
                title = bar;
                ready();
            }, new Handler(Looper.getMainLooper()));
        } catch (RuntimeException | OutOfMemoryError error) {
            copies--;
            if(copy!=null)copy.recycle();
            clear(seq, true);
        }
    }

    void offer(int seq, Bitmap image, Runnable onFailure) {
        if (seq != id || seq < 1) { onFailure.run(); return; }
        pixels = image;
        fallback = onFailure;
        ready();
    }

    private void ready() {
        if (title == null || pixels == null || announced) return;
        if (!(web.getParent() instanceof DeskSurface)) { clear(id, true); return; }
        announced = true;
        fallback = null;
        web.nativeReady(id);
    }

    void move(int seq, int x, int y, int w, int h) {
        if (seq != id || !announced || !(web.getParent() instanceof DeskSurface)
                || w <= 2 * side || h <= top + bottom || w > web.getWidth()+2 || h > web.getHeight()+2) return;
        if (getParent() == null) {
            ((DeskSurface)web.getParent()).addView(this, -1, -1);
            setVisibility(VISIBLE);
        }
        // Pure translations only change the RenderNode transform.
        if (width != w || height != h) {
            width = w;
            height = h;
            invalidate();
        }
        setTranslationX(Math.max(0, Math.min(x, web.getWidth() - w)));
        setTranslationY(Math.max(0, Math.min(y, web.getHeight() - h)));
        moves++;
    }

    @Override protected void onDraw(Canvas c) {
        if (title == null || pixels == null || width == 0) return;
        int save = c.save();
        c.clipRect(0, 0, width, height);
        paint.setColor(0xffc0d9ed);
        c.drawRoundRect(0, 0, width, height, side, side, paint);
        int tw = title.getWidth();
        // Keep the caption and the controls sharp while stretching only
        // the middle strip. A very narrow window can scale the whole bar.
        int right = Math.min(tw / 2, top * 4);
        int left = tw - right - 1;
        paint.setColor(0xffffffff);
        if (width < tw) {
            dst.set(0, 0, width, top);
            c.drawBitmap(title, null, dst, paint);
        } else {
            strip(c, 0, left, 0, left);
            strip(c, left, left+1, left, width-right);
            strip(c, left+1, tw, width-right, width);
        }
        dst.set(side, top, width-side, height-bottom);
        c.drawBitmap(pixels, null, dst, paint);
        c.restoreToCount(save);
    }

    private void strip(Canvas c, int a, int b, int l, int r) {
        src.set(a, 0, b, top);
        dst.set(l, 0, r, top);
        c.drawBitmap(title, src, dst, paint);
    }

    void reset() { clear(id, false); }
    void finish(int seq) { clear(seq, false); }
    private void clear(int seq, boolean useFallback) {
        if (id != seq) return;
        web.removeCallbacks(waitForTitle);
        if (moves > 0) android.util.Log.i("DeskMotion", "seq=" + id + " native moves=" + moves);
        if (getParent() instanceof ViewGroup) ((ViewGroup)getParent()).removeView(this);
        setVisibility(INVISIBLE);
        Runnable retry = fallback;
        id = moves = width = height = 0;
        announced = false;
        fallback = null;
        // RenderThread can still own the previous display list. Release references only.
        pixels = title = null;
        if (useFallback && retry != null) retry.run();
    }
}
