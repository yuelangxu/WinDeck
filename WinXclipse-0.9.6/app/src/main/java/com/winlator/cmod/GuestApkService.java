package com.winlator.cmod;

import android.annotation.TargetApi;
import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Private isolatedProcess service for one explicit APK selection. No callbacks,
 * host tokens, paths, Intent extras or application-defined parcelables cross Binder.
 * The caller runs synchronous requests on its own worker thread.
 */
public final class GuestApkService extends Service {
    public static final String DESCRIPTOR = "com.winlator.cmod.GuestApkService";
    public static final int START = IBinder.FIRST_CALL_TRANSACTION;
    public static final int INPUT = START + 1;
    public static final int FRAME = START + 2;
    public static final int START_PARTS = START + 3;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object serial = new Object();
    private boolean started;
    private GuestApkRuntime runtime;

    private static boolean isolated() {
        return Build.VERSION.SDK_INT >= 28 && Process.isIsolated();
    }

    @Override public IBinder onBind(Intent intent) {
        return isolated() ? endpoint : null;
    }

    @Override public boolean onUnbind(Intent intent) {
        // The guest might have retained threads or static state. Never reuse its VM.
        if (isolated()) Process.killProcess(Process.myPid());
        return false;
    }

    private static void result(Parcel reply, String status, GuestApkRuntime.Frame frame) {
        reply.writeInt(frame == null ? 0 : 1);
        reply.writeInt(Process.myUid());
        reply.writeString(status.length() <= 400 ? status : status.substring(0, 400));
        if (frame != null) {
            reply.writeInt(frame.width);
            reply.writeInt(frame.height);
            reply.writeByteArray(frame.pixels);
        }
    }

    private final Binder endpoint = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(DESCRIPTOR);
                return true;
            }
            if (code < START || code > START_PARTS || reply == null || (flags & FLAG_ONEWAY) != 0)
                return false;
            data.enforceInterface(DESCRIPTOR);
            if (!isolated() || data.dataSize() > 4096 || Looper.myLooper() == Looper.getMainLooper()) {
                result(reply, "An isolated Android process is required.", null);
                return true;
            }
            synchronized (serial) {
                execute(code, data, reply);
            }
            return true;
        }
    };

    @TargetApi(28)
    private void execute(int code, Parcel data, Parcel reply) {
        ParcelFileDescriptor input = null;
        GuestSplitInputs group = null;
        boolean initial=code==START || code==START_PARTS;
        try {
            final FutureTask<GuestApkRuntime.Frame> request;
            if (initial) {
                if (started) throw new IllegalStateException("Only one APK is allowed per session.");
                started = true;
                if(code==START_PARTS)group=GuestSplitInputs.read(data);
                else input=data.readFileDescriptor();
                final GuestSplitInputs resources=group;
                if(group!=null)input=group.files[0];
                if (input == null) throw new IOException("Missing read-only APK.");
                final ParcelFileDescriptor fd = input;
                final String pkg = data.readString(), name = data.readString();
                final int width = data.readInt(), height = data.readInt();
                request = new FutureTask<>(() -> {
                    runtime = new GuestApkRuntime();
                    runtime.launch(GuestApkService.this, fd, pkg, name, width, height, resources);
                    return runtime.draw();
                });
            } else {
                if (runtime == null || !runtime.ready()) throw new IllegalStateException("Open an APK first.");
                if (code == INPUT) {
                    final int action = data.readInt();
                    final float x = data.readFloat(), y = data.readFloat();
                    final long when = data.readLong();
                    request = new FutureTask<>(() -> {
                        runtime.touch(action, x, y, when);
                        return runtime.draw();
                    });
                } else {
                    request = new FutureTask<>(runtime::draw);
                }
            }
            if (data.dataAvail() != 0) throw new IllegalArgumentException("Unexpected request data.");
            if (!main.post(request)) throw new IllegalStateException("Activity thread unavailable.");
            GuestApkRuntime.Frame frame = request.get(initial ? 8 : 3, TimeUnit.SECONDS);
            result(reply, "Isolated Android activity", frame);
        } catch (TimeoutException timeout) {
            // The isolated main looper may be wedged and unable to process unbind.
            if (isolated()) Process.killProcess(Process.myPid());
        } catch (Exception failure) {
            Throwable cause = failure instanceof java.util.concurrent.ExecutionException ?
                    failure.getCause() : failure;
            String stage = runtime == null ? "request" : runtime.stage;
            // Keep failure details on this side of the boundary. Never reply with a Throwable.
            Log.e("GuestApk", "Activity failed at " + stage, cause);
            String reason = cause == null ? "Error" : cause.getClass().getSimpleName();
            result(reply, "This APK could not run at " + stage + " (" + reason + ").", null);
        } finally {
            if(group!=null)group.close();
            else if (input != null) try { input.close(); } catch (IOException ignored) { }
        }
    }
}