package com.winlator.cmod;

import android.app.Activity;
import com.winlator.cmod.core.PreloaderDialog;
import java.util.function.Consumer;

/** Route installer progress to the existing program window. No modal surface. */
final class DeskInstallProgress extends PreloaderDialog {
    private final Activity owner;
    private final Consumer<String> stage;
    private volatile boolean closed;
    private String message;
    private int percent = -1;

    DeskInstallProgress(Activity owner, Consumer<String> stage) {
        super(owner);
        this.owner = owner;
        this.stage = stage;
    }
    @Override public void show(int resource) { setMessage(resource); }
    @Override public synchronized void setMessage(int resource) {
        String next = owner.getString(resource);
        if(next.equals(message)) return;
        message = next;
        percent = -1;
        publish(next);
    }
    @Override public synchronized void setProgress(int value) {
        if(value < 0 || value == percent || message == null) return;
        percent = Math.min(100, value);
        publish(message + "  " + percent + "%");
    }
    private void publish(String text) {
        if(closed) return;
        owner.runOnUiThread(() -> {
            if(!closed && !owner.isFinishing() && !owner.isDestroyed()) stage.accept(text);
        });
    }
    @Override public void close(){ closed = true; }
}

