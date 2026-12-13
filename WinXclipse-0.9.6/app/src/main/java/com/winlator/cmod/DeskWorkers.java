package com.winlator.cmod;

import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * No global VM queue. Preserve ordering within a service without waiting for
 * unrelated boot, app discovery or frame compression. Each lane owns at most
 * one worker. Empty lanes release the thread on memory-constrained devices.
 * Disk mutations still use DeskStorage's shared transaction lock. macOS and
 * Linux graphical sessions already own their own cancellable event loops.
 */
final class DeskWorkers {
    private DeskWorkers() {}
    static final Executor FILES = serial("Files");
    static final Executor CATALOG = serial("Catalog");
    static final Executor PREVIEW = serial("Preview");
    static final Executor WINDOWS = serial("Windows");
    static final Executor ANDROID = serial("Android");
    static final Executor ANDROID_INDEX = serial("Apps");
    static final Executor LINUX = serial("Linux");
    static final Executor IOS = serial("iOS");

    private static Executor serial(String service) {
        ThreadPoolExecutor queue = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), task -> new Thread(task, "WD-" + service));
        queue.allowCoreThreadTimeOut(true);
        return queue;
    }
}

