package com.winlator.cmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** One observer per visible desktop. It survives the same WebView moving between hosts. */
final class DeskBattery {
    private final Context app;
    private final Consumer<JSONObject> changed;
    private final IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
    private BroadcastReceiver receiver;
    private int level = -1;
    private boolean plugged, charging, initialized;

    DeskBattery(Context context, Consumer<JSONObject> changed) {
        app = context.getApplicationContext();
        this.changed = changed;
    }

    void visible(boolean enabled) {
        if (!enabled) {
            BroadcastReceiver old = receiver;
            receiver = null;
            if (old != null) {
                try { app.unregisterReceiver(old); } catch (RuntimeException ignored) {}
            }
            return;
        }
        if (receiver != null) return;
        BroadcastReceiver next = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent value) {
                if (receiver == this && value != null && Intent.ACTION_BATTERY_CHANGED.equals(value.getAction()))
                    update(value, true);
            }
        };
        receiver = next;
        Intent sticky;
        try {
            sticky = Build.VERSION.SDK_INT >= 33
                ? app.registerReceiver(next, filter, Context.RECEIVER_NOT_EXPORTED)
                : app.registerReceiver(next, filter);
        } catch (RuntimeException unavailable) {
            receiver = null;
            sticky = latest();
        }
        update(sticky, true);
    }

    private Intent latest() {
        try { return app.registerReceiver(null, filter); }
        catch (RuntimeException unavailable) { return null; }
    }

    private int property(int key) {
        try {
            BatteryManager bm = app.getSystemService(BatteryManager.class);
            return bm == null ? -1 : bm.getIntProperty(key);
        } catch (RuntimeException unavailable) { return -1; }
    }

    private void update(Intent data, boolean announce) {
        boolean present = data == null || data.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true);
        int pct = -1;
        boolean external = false, active = false;
        if (present) {
            int raw = data == null ? -1 : data.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = data == null ? -1 : data.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            pct = raw >= 0 && scale > 0 && raw <= scale
                ? (int)Math.round(raw * 100.0 / scale)
                : property(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (pct < 0 || pct > 100) pct = -1;
            int status = data == null ? -1 : data.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (status < BatteryManager.BATTERY_STATUS_CHARGING || status > BatteryManager.BATTERY_STATUS_FULL)
                status = property(BatteryManager.BATTERY_PROPERTY_STATUS);
            int source = data == null ? -1 : data.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
            // Explicit unplug wins even if a vendor reports the previous full/charging status.
            external = source >= 0 ? source != 0
                : status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
            active = external && status == BatteryManager.BATTERY_STATUS_CHARGING;
        }
        if (initialized && pct == level && external == plugged && active == charging) return;
        level = pct;
        plugged = external;
        charging = active;
        initialized = true;
        if (announce) {
            try { changed.accept(fields(new JSONObject())); }
            catch (JSONException ignored) {}
        }
    }

    private JSONObject fields(JSONObject target) throws JSONException {
        return target.put("battery", level).put("plugged", plugged).put("charging", charging);
    }

    void writeTo(JSONObject target) throws JSONException {
        if (!initialized || receiver == null) update(latest(), false);
        fields(target);
    }
}
