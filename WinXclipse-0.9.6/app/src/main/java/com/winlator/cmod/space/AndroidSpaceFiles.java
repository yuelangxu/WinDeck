package com.winlator.cmod.space;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** API 26+. No broad storage permission, persistent URI, exported service or command API. */
public final class AndroidSpaceFiles {
    private AndroidSpaceFiles() {}

    private static Path path(File file) { return file == null ? null : file.toPath(); }

    /**
     * Trusted host only. Supply canonical drive_c, Library and optional verified guest mappings
     * to Download or Pictures. Pass null for each unavailable root, never simulate a mount.
     */
    public static SpaceBridge attach(Context owner, File c, File d, File guestDownload, File guestPictures)
            throws IOException {
        return attach(owner,c,d,guestDownload,guestPictures,null);
    }
    /** The real host Download folder is never a guest mount. The system chooses its path. */
    public static SpaceBridge attachDevice(Context owner, File c, File d, boolean allowShared) throws IOException {
        Path download=null;
        if (allowShared && owner.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
                && owner.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED) {
            File f=android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
            if (f!=null && f.isDirectory() && f.canWrite() && f.equals(f.getCanonicalFile())) download=f.toPath();
        }
        return attach(owner,c,d,null,null,download);
    }
    private static SpaceBridge attach(Context owner,File c,File d,File guestDownload,File guestPictures,Path device) throws IOException {
        Path files = owner.getFilesDir().getCanonicalFile().toPath();
        if (d != null && !path(d).equals(files.resolve("Library"))) throw denied();
        if (c != null) {
            Path home = files.resolve("imagefs/home");
            if (!path(c).startsWith(home) ||
                !home.relativize(path(c)).toString().matches("xuser-[0-9]+/\\.wine/drive_c")) throw denied();
        }
        if (guestDownload != null) guestRoot(files, path(guestDownload), "Download");
        if (guestPictures != null) guestRoot(files, path(guestPictures), "Pictures");
        return new SpaceBridge(AndroidSpaceFiles::identity, path(c), path(d),
                               path(guestDownload), path(guestPictures),device);
    }

    private static void guestRoot(Path files, Path root, String folder) throws IOException {
        Path mounts = files.resolve("GuestShares");
        if (!root.startsWith(mounts) ||
            !mounts.relativize(root).toString().matches("[a-zA-Z0-9_-]{1,64}/" + folder)) throw denied();
    }

    private static String identity(Path path, boolean directory) throws IOException {
        try {
            StructStat stat = Os.lstat(path.toString());
            if (directory ? !OsConstants.S_ISDIR(stat.st_mode) :
                !OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1) throw denied();
            return stat.st_dev + "/" + stat.st_ino;
        } catch (ErrnoException e) { throw denied(); }
    }

    private static IOException denied() { return new IOException("Choose a regular local file in shared storage."); }

    public static Picker importDocument(SpaceBridge bridge, SpaceBridge.Area to) throws IOException {
        if (to == null || !to.windows()) throw denied();
        return new Picker(bridge, to, null);
    }

    public static Picker exportDocument(SpaceBridge bridge, SpaceBridge.Entry from) throws IOException {
        if (from == null || !from.area.windows()) throw denied();
        return new Picker(bridge, null, from);
    }

    /** Keep one picker per activity result request. Discard it on workspace change or cancellation. */
    public static final class Picker {
        private final SpaceBridge bridge;
        private final SpaceBridge.Area to;
        private final SpaceBridge.Entry from;
        private final AtomicBoolean used = new AtomicBoolean();
        private Picker(SpaceBridge bridge, SpaceBridge.Area to, SpaceBridge.Entry from) {
            this.bridge = bridge; this.to = to; this.from = from;
        }

        public Intent intent() {
            Intent i = new Intent(from == null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(from == null ? "*/*" : "application/octet-stream")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
            if (from != null) i.putExtra(Intent.EXTRA_TITLE, from.name);
            return i;
        }

        /** Only pass the result of this request from the system picker. Never accept a URI from JS. */
        public SpaceBridge.Offer result(Context context, int code, Intent data) throws IOException {
            if (!used.compareAndSet(false, true)) throw denied();
            if (code != Activity.RESULT_OK) return null;
            if (data == null || data.getData() == null || data.getClipData() != null) throw denied();
            Context app = context.getApplicationContext();
            Uri uri = data.getData();
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION |
                (from == null ? 0 : Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if ((data.getFlags() & flags) != flags) throw denied();
            checkGrant(app, uri, flags);
            String name;
            long bytes;
            try (Cursor row = app.getContentResolver().query(uri, new String[] {
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE }, null, null, null)) {
                if (row == null || !row.moveToFirst() || row.isNull(0) || row.isNull(1)) throw denied();
                name = SpaceBridge.leaf(row.getString(0));
                bytes = row.getLong(1);
                if (row.moveToNext()) throw denied();
            }
            String label = "Android document / " + name;
            if (from == null)
                return bridge.incoming(label, name, bytes, to,
                    () -> new ParcelFileDescriptor.AutoCloseInputStream(open(app, uri, flags, bytes, "r")), null);
            if (bytes != 0) throw new IOException("Create a new empty file.");
            return bridge.outgoing(from, label,
                () -> new ParcelFileDescriptor.AutoCloseOutputStream(open(app, uri, flags, 0, "rw")));
        }
    }

    private static void checkGrant(Context context, Uri uri, int flags) throws IOException {
        String authority = uri.getAuthority();
        if (!"content".equals(uri.getScheme()) || uri.getQuery() != null || uri.getFragment() != null ||
            !("com.android.externalstorage.documents".equals(authority) ||
              "com.android.providers.downloads.documents".equals(authority)) ||
            DocumentsContract.isTreeUri(uri) || !DocumentsContract.isDocumentUri(context, uri) ||
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(), flags)
                != PackageManager.PERMISSION_GRANTED) throw denied();
        ProviderInfo provider = context.getPackageManager().resolveContentProvider(authority, 0);
        if (provider == null || provider.applicationInfo == null ||
            provider.applicationInfo.uid == Process.myUid() ||
            (provider.applicationInfo.flags & (ApplicationInfo.FLAG_SYSTEM |
                ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) throw denied();
        if ("com.android.externalstorage.documents".equals(authority)) {
            String id = DocumentsContract.getDocumentId(uri);
            int colon = id.indexOf(':');
            if (colon < 1 || !id.substring(0, colon).matches("[a-zA-Z0-9-]+")) throw denied();
            String[] parts = id.substring(colon + 1).split("/", -1);
            if (parts.length > 64) throw denied();
            for (String part : parts) SpaceBridge.leaf(part);
        }
    }

    private static ParcelFileDescriptor open(Context app, Uri uri, int flags, long length, String mode)
            throws IOException {
        checkGrant(app, uri, flags);
        ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(uri, mode);
        if (fd == null) throw denied();
        boolean keep = false;
        try {
            StructStat s = Os.fstat(fd.getFileDescriptor());
            if (!OsConstants.S_ISREG(s.st_mode) || s.st_nlink != 1 || s.st_size != length ||
                Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_CUR) != 0) throw denied();
            keep = true;
            return fd;
        } catch (ErrnoException e) { throw denied(); }
        finally { if (!keep) fd.close(); }
    }
}
