package com.winlator.cmod;

/** UI thread only. A burst during a scan requires one fresh snapshot at most. */
final class DeskRefreshGate {
    private boolean running;
    private boolean pending;

    boolean request() {
        if (running) { pending = true; return false; }
        running = true;
        return true;
    }

    boolean finished() {
        boolean refresh = pending;
        pending = false;
        running = false;
        return refresh;
    }
}
