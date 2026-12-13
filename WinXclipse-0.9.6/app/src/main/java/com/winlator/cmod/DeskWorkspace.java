package com.winlator.cmod;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;

/**
 * The desktop owns the common volume and shell preferences. Keep the original
 * on-disk names so upgrades never migrate or duplicate an existing library.
 * C: is an optional mount contributed by Windows, not the home of the shell.
 */
final class DeskWorkspace {
    private DeskWorkspace() {}
    static File library(Context c) { return library(c.getFilesDir()); }
    static File library(File files) { return new File(files, "Library"); }
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("windeck", Context.MODE_PRIVATE);
    }
}

