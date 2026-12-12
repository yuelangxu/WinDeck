package com.winlator.cmod;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.view.WindowManager;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Host controls for the local desktop. Called on the UI thread by DeskWeb. */
final class DeskSettings {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private static final String UNKNOWN = "unknown";
    private final Activity activity;

    DeskSettings(Activity activity) {
        this.activity = activity;
    }

    // A denied or unavailable service should only affect its own controls.
    private static <T> T query(Supplier<T> read, T unavailable) {
        try { return read.get(); }
        catch (RuntimeException denied) { return unavailable; }
    }

    private boolean canWrite() {
        return query(() -> Settings.System.canWrite(activity), false);
    }

    private int displaySetting(String key) {
        return query(() -> Settings.System.getInt(activity.getContentResolver(), key, -1), -1);
    }

    private static boolean systemSlider(boolean allowed, int mode, int raw) {
        // Some vendors expose a different raw range. Avoid writing a 1..255
        // value to a display whose units we cannot safely interpret.
        return allowed && mode == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                && raw >= 0 && raw <= 255;
    }

    private static int minVolume(AudioManager audio) {
        return Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(MUSIC) : 0;
    }

    /** The cold taskbar only needs media volume and connectivity. */
    JSONObject tray() {
        Map<String,Object> state=new HashMap<>();
        AudioManager audio=activity.getSystemService(AudioManager.class);
        state.put("volume",query(()->audio.getStreamVolume(MUSIC),0));
        state.put("volumeMax",query(()->audio.getStreamMaxVolume(MUSIC),0));
        ConnectivityManager cm=activity.getSystemService(ConnectivityManager.class);
        state.put("network",query(()->{
            Network active=cm.getActiveNetwork();
            return active==null?"offline":transport(cm.getNetworkCapabilities(active));
        },UNKNOWN));
        return new JSONObject(state);
    }

    JSONObject read() {
        Map<String, Object> state = new HashMap<>();
        AudioManager audio = activity.getSystemService(AudioManager.class);
        state.put("volume", query(() -> audio.getStreamVolume(MUSIC), 0));
        state.put("volumeMin", query(() -> minVolume(audio), 0));
        state.put("volumeMax", query(() -> audio.getStreamMaxVolume(MUSIC), 0));
        state.put("volumeFixed", query(() -> audio.isVolumeFixed(), true));

        int raw = displaySetting(Settings.System.SCREEN_BRIGHTNESS);
        int mode = displaySetting(Settings.System.SCREEN_BRIGHTNESS_MODE);
        boolean allowed = canWrite();
        float override = activity.getWindow().getAttributes().screenBrightness;
        int percent = raw < 0 ? -1 : Math.round(Math.min(255, raw) * 100f / 255f);
        state.put("canWriteSettings", allowed);
        state.put("autoBrightness", mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
        state.put("autoBrightnessAvailable", mode >= 0);
        state.put("systemBrightness", percent);
        state.put("windowOverride", override >= 0);
        state.put("brightness", override >= 0 ? Math.round(100 * override) : percent);
        state.put("brightnessScope", systemSlider(allowed, mode, raw) ? "system" : "window");

        ConnectivityManager cm = activity.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = null;
        String transport = UNKNOWN;
        if (cm != null) {
            try {
                Network active = cm.getActiveNetwork();
                if (active != null) caps = cm.getNetworkCapabilities(active);
                transport = active == null ? "offline" : transport(caps);
            } catch (RuntimeException unavailable) {
                // A denied network query is different from a confirmed offline state.
            }
        }
        state.put("network", transport);
        NetworkCapabilities snapshot = caps;
        state.put("wifi", query(() -> wifi(cm, snapshot), UNKNOWN));
        state.put("bluetooth", query(this::bluetooth, UNKNOWN));
        state.put("android", Build.VERSION.RELEASE);
        state.put("sdk", Build.VERSION.SDK_INT);
        state.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        StatFs disk = query(() -> new StatFs(activity.getDataDir().getAbsolutePath()), null);
        state.put("storageTotal", disk == null ? 0L : disk.getTotalBytes());
        state.put("storageFree", disk == null ? 0L : disk.getAvailableBytes());
        ActivityManager.MemoryInfo memory = query(() -> {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            activity.getSystemService(ActivityManager.class).getMemoryInfo(info);
            return info;
        }, null);
        state.put("ramTotal", memory == null ? 0L : memory.totalMem);
        state.put("ramFree", memory == null ? 0L : memory.availMem);
        return new JSONObject(state);
    }

    private static String transport(NetworkCapabilities caps) {
        if (caps == null) return UNKNOWN;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "vpn";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "cellular";
        return "other";
    }

    @SuppressWarnings("deprecation")
    private String wifi(ConnectivityManager cm, NetworkCapabilities active) {
        if (active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "connected";
        WifiManager manager = activity.getApplicationContext().getSystemService(WifiManager.class);
        if (manager == null) return UNKNOWN;
        int state = manager.getWifiState();
        if (state == WifiManager.WIFI_STATE_DISABLED) return "off";
        if (state != WifiManager.WIFI_STATE_ENABLED) return UNKNOWN;
        // Wi-Fi can be associated while another route (e.g. VPN) is the default.
        // Snapshot only. No scans, SSIDs, addresses, or long-lived callbacks.
        if (cm != null) {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(network);
                if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "connected";
            }
        }
        return "on";
    }

    private String bluetooth() {
        if (activity.checkSelfPermission(Manifest.permission.BLUETOOTH) != PackageManager.PERMISSION_GRANTED
                && (Build.VERSION.SDK_INT < 31 || activity.checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)) return UNKNOWN;
        BluetoothManager manager = activity.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return UNKNOWN;
        int state = adapter.getState();
        if (state == BluetoothAdapter.STATE_OFF) return "off";
        if (state != BluetoothAdapter.STATE_ON) return UNKNOWN;
        // "on" means powered up. Only claim a connection when a public profile
        // reports one. Never scan, pair, or send device identities to the page.
        if (adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
                || adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED
                || query(() -> !manager.getConnectedDevices(BluetoothProfile.GATT).isEmpty(), false))
            return "connected";
        return "on";
    }

    private boolean interactive() {
        return Looper.myLooper() == Looper.getMainLooper() && !activity.isFinishing()
                && !activity.isDestroyed() && activity.hasWindowFocus();
    }

    private void windowBrightness(float value) {
        WindowManager.LayoutParams params = activity.getWindow().getAttributes();
        params.screenBrightness = value;
        activity.getWindow().setAttributes(params);
    }

    /** Only explicitly selected controls are writable. Never accept an Android
     * setting name, URI, stream type, or Intent supplied by the page. */
    boolean apply(String key, String value) {
        if (!interactive() || key == null || value == null || value.length() > 5) return false;
        try {
            switch (key) {
                case "volume":
                    AudioManager audio = activity.getSystemService(AudioManager.class);
                    int level = Integer.parseInt(value);
                    if (audio == null || audio.isVolumeFixed() || level < minVolume(audio)
                            || level > audio.getStreamMaxVolume(MUSIC)) return false;
                    audio.setStreamVolume(MUSIC, level, 0);
                    return audio.getStreamVolume(MUSIC) == level;
                case "brightness":
                    int percent = Integer.parseInt(value);
                    if (percent < 0 || percent > 100) return false;
                    if (!systemSlider(canWrite(), displaySetting(Settings.System.SCREEN_BRIGHTNESS_MODE),
                            displaySetting(Settings.System.SCREEN_BRIGHTNESS))) {
                        windowBrightness(Math.max(1f / 255f, percent / 100f));
                        return true;
                    }
                    if (!Settings.System.putInt(activity.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS, Math.max(1, Math.round(percent * 255f / 100f))))
                        return false;
                    break;
                case "autoBrightness":
                    if (!canWrite() || !("true".equals(value) || "false".equals(value))
                            || displaySetting(Settings.System.SCREEN_BRIGHTNESS_MODE) < 0) return false;
                    int mode = "true".equals(value) ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                            : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
                    if (!Settings.System.putInt(activity.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS_MODE, mode)) return false;
                    break;
                case "brightnessReset":
                    if (!"true".equals(value)) return false;
                    break;
                default:
                    return false;
            }
            windowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
            return true;
        } catch (RuntimeException denied) {
            return false;
        }
    }

    /** Called only by the dedicated system-brightness permission button. */
    boolean showGrant() {
        if (!interactive()) return false;
        if (canWrite()) return true;
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.fromParts("package", activity.getPackageName(), null)));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
