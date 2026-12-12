package com.winlator.cmod.xserver;

import android.graphics.Bitmap;

import com.winlator.cmod.core.Callback;
import com.winlator.cmod.math.Mathf;
import com.winlator.cmod.renderer.GPUImage;
import com.winlator.cmod.renderer.Texture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class Drawable extends XResource {
    public final short width;
    public final short height;
    private final short stridePixels;
    public final Visual visual;
    private Texture texture = new Texture();
    private ByteBuffer data;
    private Runnable onDrawListener;
    private Callback<Drawable> onDestroyListener;
    public final Object renderLock = new Object();
    private final Object dirtyRegionLock = new Object();
    private int dirtyLeft;
    private int dirtyTop;
    private int dirtyRight;
    private int dirtyBottom;

    static {
        System.loadLibrary("winlator");
    }

    public Drawable(int id, int width, int height, Visual visual) {
        this(id, width, height, (short)width, visual);
    }

    public Drawable(int id, int width, int height, short stridePixels, Visual visual) {
        super(id);
        // Zero-sized drawables are legal in X11 (placeholder windows); reject only
        // negative sizes and capacity overflow. Stride may be >= width for padded SHM.
        if (width < 0 || height < 0 || (long)width * height > (Integer.MAX_VALUE / 4)) {
            throw new IllegalArgumentException("Invalid drawable dimensions: " + width + "x" + height);
        }
        if (stridePixels < width) stridePixels = (short)width;
        this.width = (short)width;
        this.height = (short)height;
        this.stridePixels = stridePixels;
        this.visual = visual;
        // Allocate backing store for full stride so padded buffers don't overflow.
        this.data = ByteBuffer.allocateDirect((stridePixels & 0xFFFF) * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        if (this.data == null) {
            throw new IllegalStateException("Drawable.data initialized as null!");
        }
        markDirty(0, 0, width, height);
    }

    public static Drawable fromBitmap(Bitmap bitmap) {
        Drawable drawable = new Drawable(0, bitmap.getWidth(), bitmap.getHeight(), null);
        fromBitmap(bitmap, drawable.data);
        return drawable;
    }

    public Texture getTexture() {
        return texture;
    }

    public void setTexture(Texture texture) {
        if (texture instanceof GPUImage) data = ((GPUImage)texture).getVirtualData();
        this.texture = texture;
    }

    public ByteBuffer getData() {
        return data;
    }

    public void setData(ByteBuffer data) {
        if (data == null) {
            throw new IllegalArgumentException("Attempting to set Drawable.data to null!");
        }
        this.data = data;
        markDirty(0, 0, width, height);
    }

    private short getStride() {
        if (texture instanceof GPUImage) return ((GPUImage)texture).getStride();
        return stridePixels != 0 ? stridePixels : width;
    }

    public short getStridePixels() { return getStride(); }

    public Runnable getOnDrawListener() {
        return onDrawListener;
    }

    public void setOnDrawListener(Runnable onDrawListener) {
        this.onDrawListener = onDrawListener;
    }

    public Callback<Drawable> getOnDestroyListener() {
        return onDestroyListener;
    }

    public void setOnDestroyListener(Callback<Drawable> onDestroyListener) {
        this.onDestroyListener = onDestroyListener;
    }

    public void drawImage(short srcX, short srcY, short dstX, short dstY, short width, short height, byte depth, ByteBuffer data, short totalWidth, short totalHeight) {
        if (depth != 1 && depth != 24 && depth != 32) return;
        blit(srcX, srcY, dstX, dstY, width, height, data, totalWidth, totalHeight, totalWidth,
                depth == 1, GraphicsContext.Function.COPY);
    }

    public ByteBuffer getImage(short x, short y, short width, short height) {
        if (width <= 0 || height <= 0 || (long) width * height * 4 > Integer.MAX_VALUE)
            return ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer output = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        // Leave clipped pixels zero and preserve the requested output row pitch.
        int dx = Math.max(0, -x), dy = Math.max(0, -y);
        int w = Math.min(width, this.width - x) - dx;
        int h = Math.min(height, this.height - y) - dy;
        short stride = getStride();
        if (fits(data, x + dx, y + dy, w, h, stride)) {
            copyPixels(data, output, x + dx, y + dy, dx, dy, w, h, stride, width, GraphicsContext.Function.COPY);
            data.rewind();
        }
        return output;
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable) {
        copyArea(srcX, srcY, dstX, dstY, width, height, drawable, GraphicsContext.Function.COPY);
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable, GraphicsContext.Function gcFunction) {
        blit(srcX, srcY, dstX, dstY, width, height, drawable.data, drawable.width, drawable.height,
                drawable.getStride(), false, gcFunction);
    }

    /** X11 1-bit scanlines have a 32-bit pad, even when only one pixel is used. */
    public static int bitmapStrideBytes(int pixels) {
        return ((pixels + 31) >>> 5) * 4;
    }

    private static boolean fits(ByteBuffer buffer, int x, int y, int w, int h, int stride) {
        // The X input stream returns a slice whose capacity can include later requests.
        return buffer != null && x >= 0 && y >= 0 && w > 0 && h > 0 && x + w <= stride
                && ((long) (y + h - 1) * stride + x + w) * 4 <= buffer.limit();
    }

    private void blit(int sx, int sy, int dx, int dy, int w, int h, ByteBuffer source,
                      int sourceWidth, int sourceHeight, short srcStride, boolean bitmap,
                      GraphicsContext.Function function) {
        // Clip both sides together so a negative origin does not shift the image.
        int left = Math.max(0, -Math.min(sx, dx));
        int top = Math.max(0, -Math.min(sy, dy));
        w = Math.min(w, Math.min(sourceWidth - sx, width - dx)) - left;
        h = Math.min(h, Math.min(sourceHeight - sy, height - dy)) - top;
        sx += left;
        sy += top;
        dx += left;
        dy += top;

        short dstStride = getStride();
        ByteBuffer dest = data;
        if (source == null || !fits(dest, dx, dy, w, h, dstStride) || dest.isReadOnly()) return;
        if (bitmap) {
            // X11 masks are LSB first and each scanline is padded to a 32-bit boundary.
            int rowBytes = bitmapStrideBytes(sourceWidth);
            if ((long) rowBytes * sourceHeight > source.limit()) return;
            if ((sx | sy | dx | dy) == 0 && w == sourceWidth && w == dstStride
                    && source.isDirect() && dest.isDirect()) {
                drawBitmap((short) w, (short) h, source, dest);
            } else {
                ByteBuffer out = dest.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                for (int row = 0; row < h; row++) {
                    int src = (sy + row) * rowBytes;
                    int dst = ((dy + row) * dstStride + dx) * 4;
                    for (int x = 0; x < w; x++) {
                        int bit = sx + x;
                        boolean set = (source.get(src + (bit >>> 3)) & (1 << (bit & 7))) != 0;
                        out.putInt(dst + x * 4, set ? 0x00ffffff : 0);
                    }
                }
            }
        } else {
            if (!fits(source, sx, sy, w, h, srcStride)) return;
            copyPixels(source, dest, sx, sy, dx, dy, w, h, srcStride, dstStride, function);
        }
        dest.rewind();
        source.rewind();
        markDirty(dx, dy, w, h);
        if (texture != null) texture.setNeedsUpdate(true);
        if (onDrawListener != null) onDrawListener.run();
    }

    /** Both rectangles are clipped and checked against the actual buffer limits before entry. */
    private static void copyPixels(ByteBuffer src, ByteBuffer dst, int sx, int sy, int dx, int dy,
                                   int w, int h, short srcStride, short dstStride,
                                   GraphicsContext.Function function) {
        boolean same = src == dst;
        if (same && (srcStride != dstStride || function != GraphicsContext.Function.COPY)) {
            // Different pitches or a raster op can overwrite a future source row.
            ByteBuffer snapshot = ByteBuffer.allocateDirect(w * h * 4);
            copyRows(src, snapshot, sx, sy, 0, 0, w, h, srcStride, w);
            src = snapshot;
            sx = sy = 0;
            srcStride = (short) w;
            same = false;
        }
        if (function != GraphicsContext.Function.COPY) {
            copyAreaOp((short) sx, (short) sy, (short) dx, (short) dy, (short) w, (short) h,
                    srcStride, dstStride, src, dst, function.ordinal());
            return;
        }
        // The shipped JNI library treats equal capacities at (0,0) as a whole-buffer copy.
        // Use that branch only when both tightly packed buffers are fully covered.
        boolean bulk = (sx | sy | dx | dy) == 0 && src.capacity() == dst.capacity();
        boolean full = w == srcStride && w == dstStride && (long) w * h * 4 == src.capacity();
        if (same || (bulk && !full) || !src.isDirect() || !dst.isDirect()) {
            copyRows(src, dst, sx, sy, dx, dy, w, h, srcStride, dstStride);
        } else {
            copyArea((short) sx, (short) sy, (short) dx, (short) dy, (short) w, (short) h,
                    srcStride, dstStride, src, dst);
        }
    }

    private static void copyRows(ByteBuffer src, ByteBuffer dst, int sx, int sy, int dx, int dy,
                                 int w, int h, int srcStride, int dstStride) {
        if (src == dst && sx == dx && sy == dy) return;
        ByteBuffer in = src.duplicate(), out = dst.duplicate();
        boolean backwards = src == dst && dy > sy;
        byte[] row = src == dst && dy == sy && Math.abs(dx - sx) < w ? new byte[w * 4] : null;
        for (int i = 0; i < h; i++) {
            int y = backwards ? h - 1 - i : i;
            int start = ((sy + y) * srcStride + sx) * 4;
            in.limit(start + w * 4).position(start);
            out.position(((dy + y) * dstStride + dx) * 4);
            if (row == null) out.put(in);
            else {
                in.get(row);
                out.put(row);
            }
        }
    }

    public void fillColor(int color) {
        fillRect(0, 0, width, height, color);
    }

    public void fillRect(int x, int y, int width, int height, int color) {
        x = (short)Mathf.clamp(x, 0, this.width-1);
        y = (short)Mathf.clamp(y, 0, this.height-1);
        if ((x + width) > this.width) width = (short)((this.width - x));
        if ((y + height) > this.height) height = (short)((this.height - y));

        fillRect((short)x, (short)y, (short)width, (short)height, color, this.getStride(), this.data);
        this.data.rewind();

        markDirty(x, y, width, height);
        texture.setNeedsUpdate(true);
        if (onDrawListener != null) onDrawListener.run();
    }

    public void drawLines(int color, int lineWidth, short... points) {
        for (int i = 2; i < points.length; i += 2) {
            drawLine(points[i-2], points[i-1], points[i+0], points[i+1], color, (short)lineWidth);
        }
    }

    public void drawLine(int x0, int y0, int x1, int y1, int color, int lineWidth) {
        x0 = Mathf.clamp(x0, 0, width-lineWidth);
        y0 = Mathf.clamp(y0, 0, height-lineWidth);
        x1 = Mathf.clamp(x1, 0, width-lineWidth);
        y1 = Mathf.clamp(y1, 0, height-lineWidth);

        drawLine((short)x0, (short)y0, (short)x1, (short)y1, color, (short)lineWidth, this.getStride(), this.data);

        this.data.rewind();

        int left = Math.min(x0, x1);
        int top = Math.min(y0, y1);
        int right = Math.max(x0, x1) + lineWidth;
        int bottom = Math.max(y0, y1) + lineWidth;
        markDirty(left, top, right - left, bottom - top);
        texture.setNeedsUpdate(true);
        if (onDrawListener != null) onDrawListener.run();
    }

    public void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue, byte backRed, byte backGreen, byte backBlue, Drawable srcDrawable, Drawable maskDrawable) {
        drawAlphaMaskedBitmap(foreRed, foreGreen, foreBlue, backRed, backGreen, backBlue, srcDrawable.data, maskDrawable.data, this.data);
        this.data.rewind();

        markDirty(0, 0, width, height);
        texture.setNeedsUpdate(true);
        if (onDrawListener != null) onDrawListener.run();
    }

    private static native void drawBitmap(short width, short height, ByteBuffer srcData, ByteBuffer dstData);

    private static native void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue, byte backRed, byte backGreen, byte backBlue, ByteBuffer srcData, ByteBuffer maskData, ByteBuffer dstData);

    private static native void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, short srcStride, short dstStride, ByteBuffer srcData, ByteBuffer dstData);

    private static native void copyAreaOp(short srcX, short srcY, short dstX, short dstY, short width, short height, short srcStride, short dstStride, ByteBuffer srcData, ByteBuffer dstData, int gcFunction);

    private static native void fillRect(short x, short y, short width, short height, int color, short stride, ByteBuffer data);

    private static native void drawLine(short x0, short y0, short x1, short y1, int color, short lineWidth, short stride, ByteBuffer data);

    private static native void fromBitmap(Bitmap bitmap, ByteBuffer data);

    private void markDirty(int x, int y, int width, int height) {
        if (width <= 0 || height <= 0 || this.width <= 0 || this.height <= 0) return;
        int left = Mathf.clamp(x, 0, this.width);
        int top = Mathf.clamp(y, 0, this.height);
        int right = Mathf.clamp(x + width, 0, this.width);
        int bottom = Mathf.clamp(y + height, 0, this.height);
        if (right <= left || bottom <= top) return;
        synchronized (dirtyRegionLock) {
            if (dirtyRight <= dirtyLeft || dirtyBottom <= dirtyTop) {
                dirtyLeft = left;
                dirtyTop = top;
                dirtyRight = right;
                dirtyBottom = bottom;
            }
            else {
                dirtyLeft = Math.min(dirtyLeft, left);
                dirtyTop = Math.min(dirtyTop, top);
                dirtyRight = Math.max(dirtyRight, right);
                dirtyBottom = Math.max(dirtyBottom, bottom);
            }
        }
    }

    /** Copies and clears the accumulated changed rectangle. */
    public boolean consumeDirtyRegion(int[] output) {
        if (output == null || output.length < 4) return false;
        synchronized (dirtyRegionLock) {
            if (dirtyRight <= dirtyLeft || dirtyBottom <= dirtyTop) return false;
            output[0] = dirtyLeft;
            output[1] = dirtyTop;
            output[2] = dirtyRight - dirtyLeft;
            output[3] = dirtyBottom - dirtyTop;
            dirtyLeft = dirtyTop = dirtyRight = dirtyBottom = 0;
            return true;
        }
    }
}

//package com.winlator.cmod.xserver;
//
//import android.graphics.Bitmap;
//import com.winlator.cmod.core.Callback;
//import com.winlator.cmod.math.Mathf;
//import com.winlator.cmod.renderer.GPUImage;
//import com.winlator.cmod.renderer.Texture;
//
//import java.nio.ByteBuffer;
//import java.nio.ByteOrder;
//
///**
// * Merged Drawable class based on original + new Smali changes:
// * - Adds a 'blank' field (default true).
// * - Adds a 'useSharedData' field (default false).
// * - Adds a new method 'forceUpdate()' that sets the texture to need an update,
// *   sets blank = false, and triggers onDrawListener if present.
// * - Adds isBlank(), isUseSharedData(), setUseSharedData(...) from Smali.
// */
//public class Drawable extends XResource {
//    public final short width;
//    public final short height;
//    public final Visual visual;
//
//    // The texture bound to this Drawable.
//    private Texture texture = new Texture();
//
//    // Pixel data for this Drawable (e.g., RGBA).
//    private ByteBuffer data;
//
//    // Optional callback if something needs to be run after a draw.
//    private Runnable onDrawListener;
//
//    // Optional callback if something needs to be run on destroy.
//    private Callback<Drawable> onDestroyListener;
//
//    /**
//     * Locks concurrency for rendering. In many places, code calls synchronized(renderLock).
//     */
//    public final Object renderLock = new Object();
//
//    /**
//     * Whether this Drawable is "blank" (unused).
//     * Smali indicates it starts true, then set to false once we write or draw to it.
//     */
//    private boolean blank = true;
//
//    /**
//     * Whether this Drawable is using shared data externally, introduced in new Smali.
//     */
//    private boolean useSharedData = false;
//
//    static {
//        System.loadLibrary("winlator");
//    }
//
//    /**
//     * Main constructor. Allocates a ByteBuffer for the image data sized width*height*4.
//     */
//    public Drawable(int id, int width, int height, Visual visual) {
//        super(id);
//        this.width = (short) width;
//        this.height = (short) height;
//        this.visual = visual;
//
//        // Allocate local buffer (4 bytes per pixel)
//        this.data = ByteBuffer
//                .allocateDirect(width * height * 4)
//                .order(ByteOrder.LITTLE_ENDIAN);
//    }
//
//    /**
//     * Creates a Drawable from a Bitmap by copying its data into a newly allocated buffer.
//     * Also sets blank = false in the new Smali code.
//     */
//    public static Drawable fromBitmap(Bitmap bitmap) {
//        Drawable drawable = new Drawable(
//                0,
//                bitmap.getWidth(),
//                bitmap.getHeight(),
//                null
//        );
//        fromBitmap(bitmap, drawable.data);
//        drawable.blank = false; // Smali sets blank to false once we fill data
//        return drawable;
//    }
//
//    /**
//     * Force the Texture to be updated on the next render pass (based on new Smali).
//     * Also sets blank = false and calls onDrawListener if not null.
//     */
//    public void forceUpdate() {
//        texture.setNeedsUpdate(true);
//        blank = false;
//        if (onDrawListener != null) {
//            onDrawListener.run();
//        }
//    }
//
//    // -------------------------------------------------------------------------
//    // Getters & Setters
//    // -------------------------------------------------------------------------
//
//    public Texture getTexture() {
//        return texture;
//    }
//
//    /**
//     * If the Texture is a GPUImage, we also sync its ByteBuffer with this Drawable’s data.
//     */
//    public void setTexture(Texture texture) {
//        if (texture instanceof GPUImage) {
//            this.data = ((GPUImage) texture).getVirtualData();
//        }
//        this.texture = texture;
//    }
//
//    public ByteBuffer getData() {
//        return data;
//    }
//
//    public void setData(ByteBuffer data) {
//        this.data = data;
//        this.blank = false; // If we manually set data, it's no longer blank
//    }
//
//    /**
//     * New from Smali: isBlank() returns whether this Drawable has never been drawn to.
//     */
//    public boolean isBlank() {
//        return blank;
//    }
//
//    /**
//     * New from Smali: track whether we share data externally. Default is false.
//     */
//    public boolean isUseSharedData() {
//        return useSharedData;
//    }
//
//    public void setUseSharedData(boolean useSharedData) {
//        this.useSharedData = useSharedData;
//    }
//
//    public Runnable getOnDrawListener() {
//        return onDrawListener;
//    }
//
//    public void setOnDrawListener(Runnable onDrawListener) {
//        this.onDrawListener = onDrawListener;
//    }
//
//    public Callback<Drawable> getOnDestroyListener() {
//        return onDestroyListener;
//    }
//
//    public void setOnDestroyListener(Callback<Drawable> onDestroyListener) {
//        this.onDestroyListener = onDestroyListener;
//    }
//
//    // -------------------------------------------------------------------------
//    // Drawing & Copy Methods
//    // -------------------------------------------------------------------------
//
//    /**
//     * Draw an image into this Drawable.
//     * Depth 1 => drawBitmap(), Depth 24/32 => copy color data, etc.
//     */
//    public void drawImage(short srcX, short srcY, short dstX, short dstY,
//                          short width, short height, byte depth,
//                          ByteBuffer data, short totalWidth, short totalHeight) {
//        if (depth == 1) {
//            drawBitmap(width, height, data, this.data);
//        } else if (depth == 24 || depth == 32) {
//            dstX = (short) Mathf.clamp(dstX, 0, this.width - 1);
//            dstY = (short) Mathf.clamp(dstY, 0, this.height - 1);
//            if ((dstX + width) > this.width) width = (short) (this.width - dstX);
//            if ((dstY + height) > this.height) height = (short) (this.height - dstY);
//
//            copyArea(srcX, srcY, dstX, dstY, width, height,
//                    totalWidth, getStride(), data, this.data);
//        }
//
//        this.data.rewind();
//        data.rewind();
//
//        forceUpdate(); // Replaces older setNeedsUpdate + onDrawListener run
//    }
//
//    /**
//     * Extract an image from this Drawable.
//     */
//    public ByteBuffer getImage(short x, short y, short width, short height) {
//        ByteBuffer dstData = ByteBuffer
//                .allocateDirect(width * height * 4)
//                .order(ByteOrder.LITTLE_ENDIAN);
//
//        x = (short) Mathf.clamp(x, 0, this.width - 1);
//        y = (short) Mathf.clamp(y, 0, this.height - 1);
//        if ((x + width) > this.width) width = (short) (this.width - x);
//        if ((y + height) > this.height) height = (short) (this.height - y);
//
//        copyArea(x, y, (short) 0, (short) 0, width, height,
//                getStride(), width, this.data, dstData);
//
//        this.data.rewind();
//        dstData.rewind();
//        return dstData;
//    }
//
//    /**
//     * Copy from another Drawable into this Drawable, possibly applying a GC function.
//     */
//    public void copyArea(short srcX, short srcY, short dstX, short dstY,
//                         short width, short height, Drawable drawable) {
//        copyArea(srcX, srcY, dstX, dstY, width, height, drawable, GraphicsContext.Function.COPY);
//    }
//
//    public void copyArea(short srcX, short srcY, short dstX, short dstY,
//                         short width, short height, Drawable drawable,
//                         GraphicsContext.Function gcFunction) {
//        dstX = (short) Mathf.clamp(dstX, 0, this.width - 1);
//        dstY = (short) Mathf.clamp(dstY, 0, this.height - 1);
//        if ((dstX + width) > this.width) width = (short) (this.width - dstX);
//        if ((dstY + height) > this.height) height = (short) (this.height - dstY);
//
//        if (gcFunction == GraphicsContext.Function.COPY) {
//            copyArea(srcX, srcY, dstX, dstY, width, height,
//                    drawable.getStride(), getStride(),
//                    drawable.data, this.data);
//        } else {
//            copyAreaOp(srcX, srcY, dstX, dstY, width, height,
//                    drawable.getStride(), getStride(),
//                    drawable.data, this.data,
//                    gcFunction.ordinal());
//        }
//
//        this.data.rewind();
//        drawable.data.rewind();
//
//        forceUpdate();
//    }
//
//    public void fillColor(int color) {
//        fillRect(0, 0, width, height, color);
//    }
//
//    public void fillRect(int x, int y, int width, int height, int color) {
//        x = (short) Mathf.clamp(x, 0, this.width - 1);
//        y = (short) Mathf.clamp(y, 0, this.height - 1);
//        if ((x + width) > this.width) width = (short) (this.width - x);
//        if ((y + height) > this.height) height = (short) (this.height - y);
//
//        fillRect((short) x, (short) y, (short) width, (short) height,
//                color, getStride(), this.data);
//        this.data.rewind();
//
//        forceUpdate();
//    }
//
//    public void drawLines(int color, int lineWidth, short... points) {
//        for (int i = 2; i < points.length; i += 2) {
//            drawLine(points[i - 2], points[i - 1], points[i], points[i + 1], color, lineWidth);
//        }
//    }
//
//    public void drawLine(int x0, int y0, int x1, int y1, int color, int lineWidth) {
//        x0 = Mathf.clamp(x0, 0, width - lineWidth);
//        y0 = Mathf.clamp(y0, 0, height - lineWidth);
//        x1 = Mathf.clamp(x1, 0, width - lineWidth);
//        y1 = Mathf.clamp(y1, 0, height - lineWidth);
//
//        drawLine((short) x0, (short) y0, (short) x1, (short) y1,
//                color, (short) lineWidth, getStride(), this.data);
//
//        this.data.rewind();
//
//        forceUpdate();
//    }
//
//    public void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue,
//                                      byte backRed, byte backGreen, byte backBlue,
//                                      Drawable srcDrawable, Drawable maskDrawable) {
//        drawAlphaMaskedBitmap(foreRed, foreGreen, foreBlue,
//                backRed, backGreen, backBlue,
//                srcDrawable.data, maskDrawable.data, this.data);
//        this.data.rewind();
//
//        forceUpdate();
//    }
//
//    // -------------------------------------------------------------------------
//    // Private / Native Helpers
//    // -------------------------------------------------------------------------
//
//    private short getStride() {
//        return (texture instanceof GPUImage)
//                ? ((GPUImage) texture).getStride()
//                : width;
//    }
//
//    private static native void drawBitmap(short width, short height,
//                                          ByteBuffer srcData, ByteBuffer dstData);
//
//    private static native void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue,
//                                                     byte backRed, byte backGreen, byte backBlue,
//                                                     ByteBuffer srcData, ByteBuffer maskData,
//                                                     ByteBuffer dstData);
//
//    private static native void copyArea(short srcX, short srcY, short dstX, short dstY,
//                                        short width, short height,
//                                        short srcStride, short dstStride,
//                                        ByteBuffer srcData, ByteBuffer dstData);
//
//    private static native void copyAreaOp(short srcX, short srcY, short dstX, short dstY,
//                                          short width, short height,
//                                          short srcStride, short dstStride,
//                                          ByteBuffer srcData, ByteBuffer dstData,
//                                          int gcFunction);
//
//    private static native void fillRect(short x, short y, short width, short height,
//                                        int color, short stride, ByteBuffer data);
//
//    private static native void drawLine(short x0, short y0, short x1, short y1,
//                                        int color, short lineWidth,
//                                        short stride, ByteBuffer data);
//
//    private static native void fromBitmap(Bitmap bitmap, ByteBuffer data);
//}
