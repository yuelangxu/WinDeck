package com.winlator.cmod;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Local client for the official scrcpy 4.0 server running as the authorized ADB shell.
 * ADB reverse + forward tunnel, H.264 with stream and frame metadata, no audio or clipboard.
 * See Genymobile/scrcpy v4.0: DesktopConnection, Streamer and ControlMessageReader.
 */
final class DeskStream implements AutoCloseable {
    private static final String TAG = "WinDeckScreen";
    private static final int SHELL_UID = 2000;
    private static final int MAX_PACKET = 4 * 1024 * 1024;
    private static final int AVC = 0x68323634;
    private static final long SESSION = 1L << 63, CONFIG = 1L << 62, KEY = 1L << 61;
    private final DisplayManager displays;
    private final String socketName, pkg;
    private final Surface surface; // Borrowed. The view owner releases it.
    private final int width, height;
    private final Consumer<String> stopped;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean();
    private final ArrayBlockingQueue<byte[]> controls = new ArrayBlockingQueue<>(64);
    private volatile LocalSocket video, control, connecting;
    private volatile Thread writer;
    private volatile Display screen;
    private final java.util.function.IntConsumer onRotation;
    private int rotation, presentation;
    private final DisplayManager.DisplayListener rotationListener=new DisplayManager.DisplayListener(){
        public void onDisplayAdded(int id){}
        public void onDisplayRemoved(int id){}
        public void onDisplayChanged(int id){
            Display d=screen;
            if(d==null||id!=d.getDisplayId()||closed.get()||!d.isValid())return;
            int value=d.getRotation();
            android.graphics.Point size=new android.graphics.Point();
            d.getRealSize(size);
            // Natural orientation may change after a flex-display request.
            int next=value|(size.y>size.x?4:0);
            if(next!=presentation){
                rotation=value;presentation=next;
                Log.d(TAG,"Display "+id+" rotation="+value+" logical="+size.x+"x"+size.y);
                onRotation.accept(next);
            }
        }
    };
    private volatile boolean ready;
    private volatile Decoder current;
    private Decoder visible; // UI thread only, published when that session renders a frame
    private int requestedWidth, requestedHeight, sentWidth, sentHeight;
    private volatile long lastResize;
    private final Runnable applySize = this::sendResize;
    private int pointers;
    private final Runnable startupTimeout = () -> {
        if (!ready) finish("The Android window did not start in time.", null);
    };

    DeskStream(Context context, String socketName, Surface surface, int width, int height,
               String pkg, Consumer<String> stopped, java.util.function.IntConsumer onRotation) {
        this.onRotation=onRotation;
        this.displays = context.getSystemService(DisplayManager.class);
        this.socketName = socketName;
        this.surface = surface;
        this.width = width;
        this.height = height;
        requestedWidth = sentWidth = width;
        requestedHeight = sentHeight = height;
        this.pkg = pkg;
        this.stopped = stopped;
    }

    void start() {
        if (!started.compareAndSet(false, true) || closed.get()) return;
        main.postDelayed(startupTimeout, 20000);
        new Thread(this::run, "WinDeck-Video").start();
    }

    private void run() {
        try {
            if (displays == null || !surface.isValid() || width != 1280 || height != 800
                    || !socketName.matches("(?:scrcpy|windeck)_[0-7][0-9a-f]{7}") || pkg.length() > 255
                    || !pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+"))
                throw new IOException("Invalid window parameters");
            Set<Integer> existing = new HashSet<>();
            for (Display display : displays.getDisplays()) existing.add(display.getDisplayId());
            if (closed.get()) return;
            String scid = socketName.substring(socketName.length() - 8);
            LocalSocketAddress address = new LocalSocketAddress("windeck_" + scid, LocalSocketAddress.Namespace.ABSTRACT);
            Log.i(TAG, "REQUEST " + scid);
            video = connect(address, null);
            Credentials peer = video.getPeerCredentials();
            // scrcpy accepts the control socket only after sending the video dummy byte.
            control = connect(address, peer);
            Log.i(TAG, "Video and control connected, adbd uid=" + peer.getUid() + " pid=" + peer.getPid());
            screen = awaitScreen(existing);
            main.post(()->{
                if(closed.get())return;
                displays.registerDisplayListener(rotationListener,main);
                rotationListener.onDisplayChanged(screen.getDisplayId());
            });
            if (closed.get()) return;
            // START_APP uses the virtual display without force-stop or fuzzy name lookup.
            byte[] name = pkg.getBytes(StandardCharsets.US_ASCII);
            OutputStream output = control.getOutputStream();
            output.write(ByteBuffer.allocate(name.length + 2).put((byte) 16).put((byte) name.length).put(name).array());
            Log.i(TAG, "START_APP sent, display=" + screen.getDisplayId());
            writer = new Thread(() -> writeControls(output), "WinDeck-Control");
            writer.start();
            decode(new DataInputStream(new BufferedInputStream(video.getInputStream(), 65536)));
        } catch (Exception e) {
            finish(e.getMessage()!=null&&e.getMessage().contains("tunnel")?
                    "The computer helper is not connected. Check ADB and start Android Windows, then select Try again.":
                    "The Android display connection ended. Check the helper or try opening this app on the device.", e);
        } finally {
            finish(null, null);
            // An explicit close may have raced connect() before the socket was published.
            disconnect(video);
            disconnect(control);
        }
    }

    private LocalSocket connect(LocalSocketAddress address, Credentials first) throws Exception {
        // The reverse endpoint may exist before the host forward or the server is listening.
        // Until we have the single video handshake byte an EOF is a transient connection.
        long deadline = SystemClock.elapsedRealtime() + (first == null ? 12500 : 2500);
        int attempts = 0;
        IOException last = null;
        while (!closed.get() && SystemClock.elapsedRealtime() < deadline) {
            LocalSocket socket = new LocalSocket();
            connecting = socket;
            boolean success = false;
            try {
                if (closed.get()) break;
                socket.connect(address);
                Credentials c = socket.getPeerCredentials();
                if (c == null || (c.getUid() != SHELL_UID && c.getUid() != 0) || c.getPid() <= 0
                        || (first != null && (c.getUid() != first.getUid() || c.getPid() != first.getPid())))
                    throw new SecurityException("Unexpected ADB tunnel peer");
                if (first == null) {
                    StructPollfd fd = new StructPollfd();
                    fd.fd = socket.getFileDescriptor();
                    fd.events = (short) OsConstants.POLLIN;
                    if (Os.poll(new StructPollfd[]{fd}, 1800) == 0 || (fd.revents & OsConstants.POLLIN) == 0)
                        throw new IOException("ADB forward is not ready");
                    int b = socket.getInputStream().read();
                    if (b < 0) throw new IOException("Waiting for the video tunnel");
                    if (b != 0) throw new SecurityException("Unexpected scrcpy handshake");
                    Log.i(TAG, "Video handshake received, retries=" + attempts);
                }
                if (closed.get()) break;
                success = true;
                return socket;
            } catch (IOException failure) {
                last = failure;
                if (++attempts == 1 || attempts % 20 == 0)
                    Log.i(TAG, "Waiting for " + (first == null ? "video" : "control") + " tunnel: " + failure.getMessage());
            } finally {
                connecting = null;
                if (!success) disconnect(socket);
            }
            Thread.sleep(125);
        }
        throw new IOException("ADB window tunnel unavailable", last);
    }

    private Display awaitScreen(Set<Integer> existing) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 6000;
        Set<String> logged = new HashSet<>();
        while (!closed.get() && SystemClock.elapsedRealtime() < deadline) {
            Display found = null;
            for (Display candidate : displays.getDisplays()) {
                int id = candidate.getDisplayId();
                if (id <= Display.DEFAULT_DISPLAY || existing.contains(id) || !candidate.isValid()) continue;
                Display.Mode mode = candidate.getMode();
                int w = mode.getPhysicalWidth(), h = mode.getPhysicalHeight();
                int flags = candidate.getFlags();
                String status = !"scrcpy".equals(candidate.getName()) ? "unexpected name"
                        : (flags & Display.FLAG_PRESENTATION) == 0 ? "no presentation flag"
                        : (flags & Display.FLAG_PRIVATE) != 0 ? "private display"
                        : (w != width || h != height) ? "unexpected size" : "verified";
                String message = "New display id=" + id + " size=" + w + "x" + h
                        + " flags=0x" + Integer.toHexString(flags) + " " + status;
                if (logged.add(message)) Log.i(TAG, message);
                if (!"verified".equals(status)) continue;
                if (found != null) throw new IOException("Ambiguous virtual displays");
                found = candidate;
            }
            if (found != null) return found;
            Thread.sleep(50);
        }
        throw new IOException("No new public scrcpy presentation display was verified");
    }

    void resize(int w, int h) {
        int longer=Math.max(w,h),shorter=Math.min(w,h);
        if (closed.get() || longer < 1024 || longer > 1728 || shorter < 640 || shorter > 1080 || ((w | h) & 1) != 0) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> resize(w, h));
            return;
        }
        requestedWidth = w;
        requestedHeight = h;
        // scrcpy also coalesces requests on its side. Keep only the latest pending size here.
        main.removeCallbacks(applySize);
        main.postDelayed(applySize, 50);
    }

    private void sendResize() {
        if (closed.get() || !ready || current != visible || pointers != 0
                || (requestedWidth == sentWidth && requestedHeight == sentHeight)) return;
        byte[] data = ByteBuffer.allocate(5).put((byte) 21)
                .putShort((short) requestedWidth).putShort((short) requestedHeight).array();
        if (!controls.offer(data)) {
            main.postDelayed(applySize, 100);
            return;
        }
        sentWidth = requestedWidth;
        sentHeight = requestedHeight;
        lastResize = SystemClock.elapsedRealtime();
        Log.i(TAG, "RESIZE_DISPLAY " + sentWidth + "x" + sentHeight);
    }

    private void decode(DataInputStream stream) throws Exception {
        if (stream.readInt() != AVC) throw new IOException("Expected scrcpy 4.0 H.264 stream header");
        HandlerThread output = new HandlerThread("WinDeck-AVC");
        output.start();
        try {
            Handler callbacks = new Handler(output.getLooper());
            byte[] packet = new byte[65536];
            while (!closed.get()) {
                long meta = stream.readLong();
                int size = stream.readInt();
                if ((meta & SESSION) != 0) {
                    // A session header occupies the same 12 bytes as a frame header. There is no payload.
                    int flags = (int) (meta >>> 32);
                    int w = (int) meta, h = size;
                    if ((flags & ~1) != 0x80000000 || w < 16 || h < 16 || w > 1920 || h > 1920
                            || w * h > 1920 * 1200) throw new IOException("Invalid AVC session dimensions");
                    if (!screen.isValid()) throw new IOException("Virtual display removed");
                    long now = SystemClock.elapsedRealtime();
                    boolean resized = (flags & 1) != 0;
                    Log.i(TAG, "AVC session " + w + "x" + h + " resize=" + resized
                            + (resized && lastResize != 0 ? " after " + (now - lastResize) + "ms" : ""));
                    releaseDecoder();
                    if (closed.get()) break;
                    Decoder next = new Decoder(w, h, now);
                    current = next;
                    next.start(callbacks);
                    continue;
                }
                Decoder decoder = current;
                if (decoder == null || size < 1 || size > MAX_PACKET)
                    throw new IOException("Invalid AVC packet before or within session");
                if (size > packet.length) packet = new byte[size];
                stream.readFully(packet, 0, size);
                if (!closed.get()) decoder.submit(meta, packet, size);
            }
        } finally {
            try { releaseDecoder(); } finally { output.quitSafely(); }
        }
    }

    private void releaseDecoder() {
        Decoder old = current;
        current = null;
        ready = false;
        if (old != null) old.codec.release();
    }

    /** Each encoder session owns its input slots; callbacks from a released codec cannot affect the next one. */
    private final class Decoder extends MediaCodec.Callback {
        final int w, h;
        final long began;
        final MediaCodec codec;
        final LinkedBlockingQueue<Integer> inputs = new LinkedBlockingQueue<>();
        private long measuredAt;
        private int frames;

        Decoder(int w, int h, long began) throws IOException {
            this.w = w;
            this.h = h;
            this.began = began;
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        }

        void start(Handler callbacks) {
            codec.setCallback(this, callbacks);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, w * h * 2);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
            codec.configure(format, surface, null, 0);
            codec.start();
            Log.i(TAG, "H.264 decoder " + codec.getName() + " " + w + "x" + h);
        }

        void submit(long meta, byte[] packet, int size) throws Exception {
            Integer index = inputs.poll(4, TimeUnit.SECONDS);
            if (index == null) throw new IOException("Decoder did not return an input slot");
            ByteBuffer input = codec.getInputBuffer(index);
            if (input == null || input.capacity() < size) throw new IOException("Video packet exceeds decoder capacity");
            input.clear();
            input.put(packet, 0, size);
            int flags = (meta & CONFIG) != 0 ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                    : (meta & KEY) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            codec.queueInputBuffer(index, 0, size, meta & ~(SESSION | CONFIG | KEY), flags);
        }

        @Override public void onInputBufferAvailable(MediaCodec c, int index) {
            if (current == this && !closed.get()) inputs.offer(index);
        }

        @Override public void onOutputBufferAvailable(MediaCodec c, int index, MediaCodec.BufferInfo info) {
            if (current != this || closed.get()) return;
            try {
                boolean frame = (info.flags & (MediaCodec.BUFFER_FLAG_CODEC_CONFIG | MediaCodec.BUFFER_FLAG_END_OF_STREAM)) == 0;
                c.releaseOutputBuffer(index, frame);
                if (!frame || current != this || closed.get()) return;
                long now = SystemClock.elapsedRealtime();
                if (measuredAt == 0) {
                    if (!screen.isValid()) throw new IllegalStateException("Virtual display removed");
                    measuredAt = now;
                    Log.i(TAG, "First decoded frame " + w + "x" + h + " in " + (now - began)
                            + "ms, display=" + screen.getDisplayId());
                    main.post(() -> {
                        if (current != this || closed.get()) return;
                        visible = this;
                        pointers = 0;
                        ready = true;
                        main.removeCallbacks(startupTimeout);
                        sendResize();
                    });
                } else {
                    frames++;
                    long elapsed = now - measuredAt;
                    if (elapsed >= 5000) {
                        Log.i(TAG, "Decoded " + w + "x" + h + " " + frames + " frames in " + elapsed
                                + "ms, " + Math.round(frames * 1000f / elapsed) + " fps");
                        frames = 0;
                        measuredAt = now;
                    }
                }
            } catch (RuntimeException e) {
                if (current == this && !closed.get()) finish("The Android window stopped displaying video.", e);
            }
        }

        @Override public void onError(MediaCodec c, MediaCodec.CodecException error) {
            if (current == this) finish("Android video decoding failed.", error);
        }

        @Override public void onOutputFormatChanged(MediaCodec c, MediaFormat f) {
            if (current == this && !closed.get())
                Log.i(TAG, "Decoded size " + f.getInteger(MediaFormat.KEY_WIDTH) + "x" + f.getInteger(MediaFormat.KEY_HEIGHT));
        }
    }

    private void writeControls(OutputStream output) {
        try {
            while (!closed.get()) {
                byte[] message = controls.take();
                if (closed.get()) break;
                if (!screen.isValid()) throw new IOException("Virtual display removed");
                output.write(message);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            finish("The Android window stopped accepting input.", e);
        }
    }

    private void enqueue(byte[] message, boolean move) {
        if (!ready || closed.get()) return;
        // Keep capacity for DOWN/UP while the shell is busy. Never block the UI thread.
        if (move && controls.remainingCapacity() < 8) return;
        if (!controls.offer(message)) finish("The Android window stopped accepting input.", null);
    }

    boolean touch(MotionEvent event, int viewWidth, int viewHeight) {
        Decoder image = visible;
        if (!ready || image == null || current != image || closed.get() || viewWidth <= 0 || viewHeight <= 0) return true;
        // Use the actual screen size advertised by the current session, even if the encoder
        // constrained the requested size. Both coordinates and the scrcpy packet size must match.
        int width = image.w, height = image.h;
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        boolean move = action == MotionEvent.ACTION_MOVE;
        boolean cancel = action == MotionEvent.ACTION_CANCEL;
        if (action == MotionEvent.ACTION_POINTER_DOWN) action = MotionEvent.ACTION_DOWN;
        if (action == MotionEvent.ACTION_POINTER_UP) action = MotionEvent.ACTION_UP;
        if (!move && !cancel && action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP) return true;
        int count = event.getPointerCount();
        if (count <= 0 || count > 32) return true;
        for (int i = 0; i < count; i++) {
            if (!move && !cancel && i != index) continue;
            int id = event.getPointerId(i);
            if (id < 0 || id > 31) continue;
            int mask = 1 << id;
            if (action == MotionEvent.ACTION_DOWN) pointers |= mask;
            if ((pointers & mask) == 0) continue;
            // Server locks capture to the original orientation. Undo only the
            // local presentation rotation before converting to packet pixels.
            float u=event.getX(i)/viewWidth, v=event.getY(i)/viewHeight;
            float tx=rotation==3?v:rotation==2?1-u:rotation==1?1-v:u;
            float ty=rotation==3?1-u:rotation==2?1-v:rotation==1?u:v;
            int x = Math.min(width - 1, Math.max(0, (int) (tx * width)));
            int y = Math.min(height - 1, Math.max(0, (int) (ty * height)));
            if (cancel) {
                // Cancel before releasing: scrcpy forgets its pointer slot only on UP.
                if (i == 0) enqueue(touchPacket(MotionEvent.ACTION_CANCEL, id, x, y, 0, width, height), false);
                action = MotionEvent.ACTION_UP;
            }
            int pressure = action == MotionEvent.ACTION_UP ? 0
                    : Math.min(65535, Math.max(1, Math.round(event.getPressure(i) * 65535)));
            enqueue(touchPacket(action, id, x, y, pressure, width, height), move);
            if (action == MotionEvent.ACTION_UP) pointers &= ~mask;
        }
        if (cancel) pointers = 0;
        if (pointers == 0) sendResize();
        return true;
    }

    private byte[] touchPacket(int action, long id, int x, int y, int pressure, int width, int height) {
        return ByteBuffer.allocate(32).put((byte) 2).put((byte) action).putLong(id)
                .putInt(x).putInt(y).putShort((short) width).putShort((short) height)
                .putShort((short) pressure).putInt(0).putInt(0).array();
    }

    void back() {
        if (!ready || closed.get()) return;
        // Plain BACK only, never BACK_OR_SCREEN_ON or a global Android action.
        ByteBuffer keys = ByteBuffer.allocate(28);
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP})
            keys.put((byte) 0).put((byte) action).putInt(KeyEvent.KEYCODE_BACK).putInt(0).putInt(0);
        enqueue(keys.array(), false);
    }

    private static void disconnect(LocalSocket socket) {
        if (socket == null) return;
        try { socket.shutdownInput(); } catch (IOException ignored) {}
        try { socket.shutdownOutput(); } catch (IOException ignored) {}
        try { socket.close(); } catch (IOException ignored) {}
    }

    private void finish(String message, Throwable error) {
        if (!closed.compareAndSet(false, true)) return;
        ready = false;
        main.removeCallbacks(startupTimeout);
        main.removeCallbacks(applySize);
        main.post(()->{if(displays!=null)displays.unregisterDisplayListener(rotationListener);});
        Thread thread = writer;
        if (thread != null) thread.interrupt();
        controls.clear();
        disconnect(connecting);
        disconnect(control);
        disconnect(video);
        if (message != null) {
            Log.w(TAG, message, error);
            main.post(() -> stopped.accept(message));
        } else {
            Log.i(TAG, "Window stream closed");
        }
    }

    @Override public void close() {
        finish(null, null);
    }
}
