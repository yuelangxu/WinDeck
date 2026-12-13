package com.winlator.cmod;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Native Android entries in the offline WinDeck desktop. */
final class DeskAndroid {
    private DeskAndroid() {}

    // System images often bundle these user-facing tools. Other system
    // components stay out of the launcher, even when they have setup screens.
    private static final Set<String> TOOLS = new HashSet<>(Arrays.asList(
            DeskPlay.STORE, "com.android.calculator2", "com.google.android.calculator", "com.miui.calculator",
            "com.sec.android.app.popupcalculator", "com.android.deskclock",
            "com.google.android.deskclock", "com.sec.android.app.clockpackage",
            "com.android.calendar", "com.google.android.calendar", "com.samsung.android.calendar",
            "com.android.camera", "com.android.camera2", "com.google.android.GoogleCamera",
            "com.sec.android.app.camera", "com.android.gallery3d", "com.miui.gallery",
            "com.sec.android.gallery3d", "com.google.android.apps.photos",
            "com.android.fileexplorer", "com.mi.android.globalFileexplorer",
            "com.google.android.apps.nbu.files", "com.sec.android.app.myfiles",
            "com.android.soundrecorder", "com.sec.android.app.voicenote",
            "com.miui.notes", "com.samsung.android.app.notes", "com.google.android.keep"
    ));

    private static boolean excluded(Activity a, String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255 || pkg.equals(a.getPackageName()))
            return true;
        // Include companion packages and variant builds in the exclusion.
        String key = pkg.toLowerCase(Locale.ROOT) + ".";
        return key.startsWith("local.mint.tablet.") || key.startsWith("org.freedos.pocket.community.")
                || key.equals("org.freedos.pocket.")
                || key.startsWith("com.termux.") || key.startsWith("org.termux.");
    }

    private static Intent launcher() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    }

    private static boolean accessible(Activity a, ActivityInfo info) {
        return info != null && info.exported && info.enabled && info.applicationInfo != null
                && info.applicationInfo.enabled && (info.applicationInfo.flags & ApplicationInfo.FLAG_SUSPENDED) == 0
                && (info.permission == null || a.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED);
    }

    private static boolean listed(Activity a, ActivityInfo info) {
        if (!accessible(a, info) || excluded(a, info.packageName)) return false;
        int system = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        return (info.applicationInfo.flags & system) == 0 || TOOLS.contains(info.packageName);
    }

    /** Run on the caller's worker thread. Only a package and label leave this method. */
    static JSONArray apps(Activity a) {return apps(a,null);}
    static JSONArray apps(Activity a,String requested) {
        PackageManager pm = a.getPackageManager();
        Map<String, String> labels = new HashMap<>();
        for (ResolveInfo match : pm.queryIntentActivities(launcher().setPackage(requested), 0)) {
            ActivityInfo info = match.activityInfo;
            if (!listed(a, info) || labels.containsKey(info.packageName)) continue;
            String name = info.packageName;
            try {
                CharSequence label = match.loadLabel(pm);
                if (label != null) {
                    String text = label.toString().replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]", " ").trim();
                    if (!text.isEmpty()) name = text;
                }
            } catch (RuntimeException unavailable) {
                // An application may have been removed since the initial query.
            }
            labels.put(info.packageName, name);
        }
        ArrayList<String> packages = new ArrayList<>(labels.keySet());
        Collator order = Collator.getInstance();
        packages.sort((left, right) -> {
            int byLabel = order.compare(labels.get(left), labels.get(right));
            return byLabel == 0 ? left.compareTo(right) : byLabel;
        });
        JSONArray result = new JSONArray();
        for (String pkg : packages) {
            Map<String, String> row = new HashMap<>();
            row.put("pkg", pkg);
            row.put("name", labels.get(pkg));
            result.put(new JSONObject(row));
        }
        return result;
    }

    /** Resolve again on each click. Neither the component nor arbitrary intent data
     * can be supplied by a shortcut or by the page. */
    static void launch(Activity a, String pkg) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            a.runOnUiThread(() -> launch(a, pkg));
            return;
        }
        if (a.isFinishing() || a.isDestroyed()) return;
        try {
            if (!excluded(a, pkg)) {
                PackageManager pm = a.getPackageManager();
                for (ResolveInfo match : pm.queryIntentActivities(launcher().setPackage(pkg), 0)) {
                    ActivityInfo info = match.activityInfo;
                    if (!listed(a, info) || !pkg.equals(info.packageName)) continue;
                    Intent intent = Intent.makeMainActivity(new ComponentName(pkg, info.name))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    Rect area = new Rect();
                    a.getWindow().getDecorView().getWindowVisibleDisplayFrame(area);
                    // Bounds are a hint. Android selects the actual windowing mode.
                    if (!area.isEmpty() && (pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
                            || pm.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))) {
                        area.inset(area.width() / 10, area.height() / 10);
                        try {
                            ActivityOptions options = ActivityOptions.makeBasic().setLaunchBounds(area);
                            a.startActivity(intent, options.toBundle());
                            return;
                        } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException noBounds) {
                            // Some vendors reject bounds for non-resizable activities.
                        }
                    }
                    a.startActivity(intent);
                    return;
                }
            }
        } catch (RuntimeException unavailable) {
            // Android can revoke access between resolving and launching the activity.
        }
        Toast.makeText(a, "This Android app is unavailable.", Toast.LENGTH_SHORT).show();
    }

    private static Uri stagedApk(Activity a, File apk) throws IOException {
        // Match DeskStorage.prepareApk even when Android aliases the app's data directory.
        File root = new File(a.getFilesDir().getCanonicalFile(), "DeckApks");
        if (apk == null || !apk.getName().toLowerCase(Locale.ROOT).endsWith(".apk")
                || !root.getAbsoluteFile().equals(apk.getAbsoluteFile().getParentFile())
                || Files.isSymbolicLink(root.toPath())
                || !Files.isRegularFile(apk.toPath(), LinkOption.NOFOLLOW_LINKS)
                || !root.getCanonicalFile().equals(apk.getCanonicalFile().getParentFile())
                || apk.length() == 0) throw new IOException("Invalid staged package");
        Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".fileprovider", apk);
        // The shared provider also serves existing export features. Require its
        // specific APK mapping, and only one filename below that mapping.
        if (uri.getPathSegments().size() != 2 || !"deck_apks".equals(uri.getPathSegments().get(0)))
            throw new IOException("Invalid package mapping");
        return uri;
    }

    /** Only hand off a user-selected APK. Android owns the confirmation and
     * unknown-source permission flow. No install session or persistent URI grant. */
    @SuppressWarnings("deprecation")
    static void install(Activity a, File apk) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            a.runOnUiThread(() -> install(a, apk));
            return;
        }
        if (a.isFinishing() || a.isDestroyed()) return;
        try {
            Uri uri = stagedApk(a, apk);
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            PackageManager pm = a.getPackageManager();
            int flags = PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY;
            for (ResolveInfo match : pm.queryIntentActivities(intent, flags)) {
                ActivityInfo installer = match.activityInfo;
                if (!accessible(a, installer) || pm.checkPermission(Manifest.permission.INSTALL_PACKAGES,
                        installer.packageName) != PackageManager.PERMISSION_GRANTED) continue;
                intent.setComponent(new ComponentName(installer.packageName, installer.name));
                a.startActivity(intent);
                return;
            }
        } catch (IOException | RuntimeException unavailable) {
            // Never fall back to a public file URI or an arbitrary APK handler.
        }
        Toast.makeText(a, "Could not open the Android package installer.", Toast.LENGTH_LONG).show();
    }
}
