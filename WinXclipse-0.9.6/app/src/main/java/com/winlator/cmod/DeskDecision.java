package com.winlator.cmod;

import java.util.UUID;
import java.util.function.IntConsumer;

/** One live, single-use reply on the desktop UI thread. A document change invalidates it. */
final class DeskDecision {
    private String token;
    private IntConsumer callback;
    private int count;

    String begin(int options, IntConsumer accept) {
        if (options < 0 || options > 32 || accept == null) throw new IllegalArgumentException();
        if (callback != null) return null;
        count = options;
        callback = accept;
        token = UUID.randomUUID().toString();
        return token;
    }

    void answer(String reply) {
        if (callback == null || reply == null || !reply.startsWith(token + "/")) return;
        String key = reply.substring(token.length() + 1);
        if ("no".equals(key)) {
            clear();
            return;
        }
        int selected = -1;
        if (count == 0 && "yes".equals(key)) selected = 0;
        for (int i = 0; i < count; ++i) {
            if (Integer.toString(i).equals(key)) {
                selected = i;
                break;
            }
        }
        if (selected < 0) return;
        IntConsumer accept = callback;
        clear();
        accept.accept(selected);
    }

    void clear() {
        callback = null;
        token = null;
        count = 0;
    }
}
