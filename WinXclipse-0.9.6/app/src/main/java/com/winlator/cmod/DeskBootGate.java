package com.winlator.cmod;

import java.util.ArrayList;
import java.util.function.Consumer;

/**
 * Single-flight, lazy runtime preparation. Owned by the desktop UI thread.
 * A failed attempt can be retried. Once destroyed, a former activity cannot
 * start a guest or run a pending navigation, even if preparation finishes.
 */
final class DeskBootGate {
    interface Start { void begin(Consumer<Boolean> finish); }
    private final ArrayList<Consumer<Boolean>> waiting = new ArrayList<>();
    private boolean ready, running, disposed;
    private long attempt;

    boolean ready(){ return ready && !disposed; }

    void request(Start installer, Consumer<Boolean> whenDone) {
        if(disposed) return;
        if(ready){ whenDone.accept(true); return; }
        waiting.add(whenDone);
        if(running) return;
        running = true;
        long token = ++attempt;
        installer.begin(ok -> finish(token, Boolean.TRUE.equals(ok)));
    }

    private void finish(long token, boolean ok) {
        if(disposed || !running || token != attempt) return;
        running = false;
        ready = ok;
        ArrayList<Consumer<Boolean>> callbacks = new ArrayList<>(waiting);
        waiting.clear();
        for(Consumer<Boolean> callback : callbacks) {
            if(disposed) break;
            callback.accept(ok);
        }
    }

    void dispose() {
        disposed = true;
        waiting.clear();
    }
}

