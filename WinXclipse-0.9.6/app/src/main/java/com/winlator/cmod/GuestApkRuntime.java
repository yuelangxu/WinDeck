package com.winlator.cmod;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Binder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.view.ContextThemeWrapper;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;



/** Standard Android views only. Runs on the main thread of an isolated service.
 * No app install, ActivityManager registration, host APK class loader or native library path.
 */
@TargetApi(28)
final class GuestApkRuntime {
    private static final int MAX_APK = 32 << 20, MAX_EXPANDED = 64 << 20, MAX_DEX = 16 << 20;
    private static final int THEME = android.R.style.Theme_Material_Light_NoActionBar;
    private int width, height;
    private Activity activity;
    private View root, button;
    private Bitmap bitmap;
    private long down = -1;
    private boolean inside;
    volatile String stage = "validation";

    static final class Frame {
        final int width, height;
        final byte[] pixels;
        Frame(Bitmap bitmap) {
            width = bitmap.getWidth();
            height = bitmap.getHeight();
            pixels = new byte[width * height * 2];
            bitmap.copyPixelsToBuffer(ByteBuffer.wrap(pixels));
        }
    }

    boolean ready() { return root != null && bitmap != null; }

    private static final class GuestContext extends ContextThemeWrapper {
        final ApplicationInfo info = new ApplicationInfo();
        private final ClassLoader loader;
        Application app;
        // Local, empty settings for framework window defaults. There is no
        // forwarding to a tablet content provider or to the WinDeck process.
        private final android.test.mock.MockContentResolver local;
        @Override public android.content.ContentResolver getContentResolver(){ return local; }
        GuestContext(Context base, ClassLoader loader, String pkg) {
            super(base, THEME);
            this.loader = loader;
            local=new android.test.mock.MockContentResolver(this);
            info.packageName = pkg;
            info.processName = pkg;
            info.uid = Process.myUid();
            info.theme = THEME;
            info.targetSdkVersion = Build.VERSION.SDK_INT;
            android.content.pm.ProviderInfo provider=new android.content.pm.ProviderInfo();
            provider.authority="settings";
            provider.applicationInfo=info;
            android.content.ContentProvider empty=new android.content.ContentProvider(){
                public boolean onCreate(){return true;}
                public String getType(android.net.Uri uri){return null;}
                public android.os.Bundle call(String method,String arg,android.os.Bundle extras){return new android.os.Bundle();}
                public android.database.Cursor query(android.net.Uri uri,String[] projection,String s,String[] v,String sort){
                    return new android.database.MatrixCursor(projection==null?new String[]{"name","value"}:projection);
                }
                public android.net.Uri insert(android.net.Uri uri,android.content.ContentValues values){return null;}
                public int delete(android.net.Uri uri,String s,String[] v){return 0;}
                public int update(android.net.Uri uri,android.content.ContentValues c,String s,String[] v){return 0;}
            };
            empty.attachInfo(this,provider);
            local.addProvider("settings",empty);
        }
        @Override public ClassLoader getClassLoader() { return loader; }
        @Override public String getPackageName() { return info.packageName; }
        @Override public ApplicationInfo getApplicationInfo() { return info; }
        @Override public Context getApplicationContext() { return app == null ? this : app; }
        @Override public String getPackageCodePath() { return ""; }
        @Override public String getPackageResourcePath() { return ""; }
        @Override public File getDataDir() { throw new UnsupportedOperationException("No guest storage"); }
        @Override public File getFilesDir() { throw new UnsupportedOperationException("No guest storage"); }
        @Override public File getCacheDir() { throw new UnsupportedOperationException("No guest storage"); }
        @Override public File getCodeCacheDir() { throw new UnsupportedOperationException("No guest storage"); }
        @Override public File getExternalFilesDir(String kind) { return null; }
        @Override public File getExternalCacheDir() { return null; }
    }

    private boolean resources;
    private ByteBuffer dex(ParcelFileDescriptor file) throws Exception {
        if ((Os.fcntlInt(file.getFileDescriptor(), OsConstants.F_GETFL, 0) & OsConstants.O_ACCMODE)
                != OsConstants.O_RDONLY || file.getStatSize() < 100 || file.getStatSize() > MAX_APK)
            throw new IOException("Invalid input descriptor");
        ByteBuffer result = null;
        byte[] block = new byte[32768];
        int count = 0, total = 0;
        try (ParcelFileDescriptor.AutoCloseInputStream input =
                     new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(file.getFileDescriptor()))) {
            input.getChannel().position(0);
            try (ZipInputStream zip = new ZipInputStream(input)) {
                ZipEntry e;
                while ((e = zip.getNextEntry()) != null) {
                    if (++count > 4096) throw new IOException("Too many archive entries");
                    String n = e.getName();
                    // AAPT emits a 40-byte resources.arsc even for a Java-only APK.
                    // Request a resources provider only when a package table or assets exist.
                    if (n.startsWith("assets/") && !e.isDirectory()) resources = true;
                    boolean code = "classes.dex".equals(n);
                    if (code && result != null || !code && n.matches("classes[0-9]+\\.dex") ||
                            n.startsWith("lib/") && n.endsWith(".so"))
                        throw new IOException("Requires a single pure Java dex file");
                    ByteArrayOutputStream bytes = code ? new ByteArrayOutputStream() : null;
                    int entryBytes = 0;
                    for (int got; (got = zip.read(block)) != -1;) {
                        total += got;
                        if (total > MAX_EXPANDED) throw new IOException("Expanded APK too large");
                        if (n.equals("resources.arsc") && entryBytes < 12) {
                            for (int i = Math.max(0, 8 - entryBytes); i < got && i + entryBytes < 12; i++)
                                if (block[i] != 0) resources = true;
                        }
                        entryBytes += got;
                        if (bytes != null) {
                            if (bytes.size() + got > MAX_DEX) throw new IOException("DEX too large");
                            bytes.write(block, 0, got);
                        }
                    }
                    if (bytes != null) result = ByteBuffer.wrap(bytes.toByteArray());
                }
            }
        }
        if (result == null || result.remaining() < 112 || result.getInt(0) != 0x6465780a)
            throw new IOException("No standard DEX header");
        return result;
    }

    @TargetApi(30)
    private static void resources(Context context, ParcelFileDescriptor file) throws IOException {
        ResourcesLoader loader = new ResourcesLoader();
        loader.addProvider(ResourcesProvider.loadFromApk(file));
        context.getResources().addLoaders(loader);
    }

    void launch(Context service, ParcelFileDescriptor file, String pkg, String name, int w, int h, GuestSplitInputs parts)
            throws Exception {
        if (!Process.isIsolated()) throw new SecurityException("Not isolated");
        if (pkg == null || pkg.length() > 255 || !pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+") ||
                name == null || name.length() > 512 || !name.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+") ||
                w < 96 || (w & 1) != 0 || w > 1024 || h < 96 || h > 1024 || w * h > 280000)
            throw new IllegalArgumentException("Invalid APK class or window dimensions");
        width = w;
        height = h;

        ByteBuffer classes;
        if(parts!=null){
            stage="resource APK verification";
            classes=parts.verify(pkg);
        }else{
            stage = "DEX read";
            classes = dex(file);
        }
        stage = "class loading";
        ClassLoader loader = parts==null ? GuestViewAdapter.load(classes) : GuestViewAdapter.load(classes,true);
        Class<? extends Activity> type = Class.forName(name, false, loader).asSubclass(GuestActivity.class);
        if (type.getClassLoader() != loader) throw new SecurityException("Not a guest class");

        stage = "resources";
        Context base = service.createConfigurationContext(new Configuration());
        if(parts!=null){
            parts.attach(base);
            parts.close();
        }else{
            if (resources && Build.VERSION.SDK_INT >= 30) resources(base, file);
            file.close();
        }
        GuestContext context = new GuestContext(base, loader, pkg);
        stage = "application";
        context.app = Instrumentation.newApplication(Application.class, context);
        ActivityInfo info = new ActivityInfo();
        info.name = name;
        info.packageName = pkg;
        info.applicationInfo = context.info;
        info.theme = THEME;
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(pkg, name);
        Instrumentation instrumentation = new Instrumentation();
        Thread.currentThread().setContextClassLoader(loader);
        stage = "activity attachment";
        activity = instrumentation.newActivity(type, context, new Binder(), context.app, intent,
                info, name, null, null, null);
        // This detached activity has no tablet task or task description.
        // Supply the existing off-screen theme without updating the system task.
        stage = "local theme";
        activity.setTheme(context.getTheme());
        stage = "onCreate";
        GuestActivity guest = (GuestActivity) activity;
        guest.createOffscreen();
        stage = "content view";
        if (guest.content().getChildCount()==0) throw new IOException("No local view");
        root = guest.content();
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
    }

    Frame draw() {
        stage = "layout";
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        root.jumpDrawablesToCurrentState();
        stage = "drawing";
        bitmap.eraseColor(0xffffffff);
        root.draw(new Canvas(bitmap));
        return new Frame(bitmap);
    }

    private static View clickTarget(View v, float x, float y) {
        if (v.getVisibility() != View.VISIBLE || !v.isEnabled() || v.getAlpha() <= 0 ||
                x < 0 || y < 0 || x >= v.getWidth() || y >= v.getHeight()) return null;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View c = group.getChildAt(i);
                View found = clickTarget(c, x + v.getScrollX() - c.getX(), y + v.getScrollY() - c.getY());
                if (found != null) return found;
            }
        }
        return v.isClickable() && v.hasOnClickListeners() ? v : null;
    }

    void touch(int action, float x, float y, long when) {
        stage = "input";
        if (action < 0 || action > MotionEvent.ACTION_CANCEL || !Float.isFinite(x) || !Float.isFinite(y))
            throw new IllegalArgumentException("Expected one pointer");
        long time = when <= 0 ? SystemClock.uptimeMillis() : Math.min(when, SystemClock.uptimeMillis());
        if (action == MotionEvent.ACTION_DOWN) {
            if (button != null) button.setPressed(false);
            down = time;
            inside = true;
            button = clickTarget(root, x, y);
        }
        if (down < 0) return;
        if (button != null) {
            // Detached Views keep posted clicks queued until attachment. Deliver a confirmed
            // tap synchronously via the public click API and honor drag-off/cancel.
            inside &= action != MotionEvent.ACTION_CANCEL && clickTarget(root, x, y) == button;
            button.setPressed(inside && action != MotionEvent.ACTION_UP);
            if (action == MotionEvent.ACTION_UP && inside) button.performClick();
        } else {
            MotionEvent event = MotionEvent.obtain(down, Math.max(time, down), action, x, y, 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { root.dispatchTouchEvent(event); } finally { event.recycle(); }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            button = null;
            down = -1;
        }
    }
}
