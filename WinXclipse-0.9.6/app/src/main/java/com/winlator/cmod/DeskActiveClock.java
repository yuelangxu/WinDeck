package com.winlator.cmod;

import java.util.function.LongSupplier;

/** Monotonic time only while the Wine session is allowed to run. */
final class DeskActiveClock {
    private final LongSupplier elapsed;
    private long suspendedAt = -1L;
    private long excluded;

    DeskActiveClock(LongSupplier elapsed) { this.elapsed = elapsed; }

    synchronized long now() {
        return (suspendedAt < 0 ? elapsed.getAsLong() : suspendedAt) - excluded;
    }
    synchronized boolean paused() { return suspendedAt >= 0; }

    synchronized void pause() {
        if (suspendedAt < 0) suspendedAt = elapsed.getAsLong();
    }

    synchronized void resume() {
        if (suspendedAt >= 0) {
            excluded += Math.max(0L, elapsed.getAsLong() - suspendedAt);
            suspendedAt = -1L;
        }
    }
}
