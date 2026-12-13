package com.winlator.cmod.xenvironment.components;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.EnvironmentManager;
import com.winlator.cmod.core.ProcessHelper;
import com.winlator.cmod.xconnector.UnixSocketConfig;
import com.winlator.cmod.xenvironment.EnvironmentComponent;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public class PulseAudioComponent extends EnvironmentComponent {
    private final UnixSocketConfig socketConfig;
    private final int volumePercent;
    private final boolean lowLatency;
    private static int pid = -1;
    private static final Object lock = new Object();

    static {
        System.loadLibrary("winlator");
    }

    public PulseAudioComponent(UnixSocketConfig socketConfig) {
        this(socketConfig, 100);
    }

    public PulseAudioComponent(UnixSocketConfig socketConfig, int volumePercent) {
        this(socketConfig, volumePercent, false);
    }

    /** Selection is immutable for this server, including sink reloads. */
    public PulseAudioComponent(UnixSocketConfig socketConfig, int volumePercent, boolean lowLatency) {
        this.lowLatency = lowLatency;
        this.socketConfig = socketConfig;
        this.volumePercent = Math.max(0, Math.min(100, volumePercent));
    }

    @Override
    public void start() {
        synchronized (lock) {
            stop();
            unlinkStaleSocket();
            pid = execPulseAudio();
        }
    }

    /** Recreates the daemon so its AAudio sink binds to the current route.
     * AAudio (mmap) streams die on audio-route changes (BT/headset/USB,
     * recorder submix) and nothing recreates them otherwise. */
    public void restart() {
        synchronized (lock) {
            stop();
            unlinkStaleSocket();
            pid = execPulseAudio();
        }
    }

    private void unlinkStaleSocket() {
        // SIGKILL leaves the unix socket file behind; the next server would
        // fail to bind ("Address already in use") and stay silent forever.
        try {
            if (socketConfig != null && socketConfig.path != null) new File(socketConfig.path).delete();
        }
        catch (Exception ignored) {}
    }

    @Override
    public void stop() {
        synchronized (lock) {
            if (pid != -1) {
                Process.killProcess(pid);
                pid = -1;
            }
        }
    }

    /** Keep the existing Wine clients during a route change. The AAudio
     * worker can also reopen a disconnected stream between route events. */
    public boolean reloadAaudioSink() {
        synchronized (lock) {
            if (pid == -1 || socketConfig == null || socketConfig.path == null) return false;
            try {
                boolean reloaded = nativeReloadAaudioSink(socketConfig.path, volumePercent);
                if (reloaded) Log.i("PulseAudioComponent", "module-aaudio-sink reloaded");
                else Log.e("PulseAudioComponent", "module-aaudio-sink reload failed");
                return reloaded;
            }
            catch (UnsatisfiedLinkError e) {
                Log.e("PulseAudioComponent", "PulseAudio reload bridge unavailable", e);
                return false;
            }
        }
    }

    private static native boolean nativeReloadAaudioSink(String serverPath, int volumePercent);
    
    /** Private files only. The signed APK is the only installation source.
     * The first six objects may have had their symbol tables stripped by AGP.
     * All inputs must match the pinned build before any replacements begin. */
    static final class AudioFiles {
        private static final String[][] OBJECTS = {
            {"libltdl.so", "831a0b37f36c0446e92d6d05a676a6dc85c90dd065652fc869e3bba199df6c4e", "1e9ed2c75eb3517003ebb7bd0b1314fab7aea4aadcd37f28aabddb8748dfc7ad"},
            {"libsndfile.so", "f4c59d705c2fb02dc09d81ba2c08b9291434437076984857a5469eef266088a0", "73ecd35a8f8a896aba1661f056e9d665926d4f8634d5eb050d3ad02a7c3dacff"},
            {"libpulsecommon-13.0.so", "6522a74b43ffca9126869b92e853a7048711412672083550e71597e88f5ba8d4", "25f54ec88ea58374a2625b0ea67aeeb6236f2e3126347e90691e02f7fc210362"},
            {"libpulse.so", "5e65398c4c714dd453beed5dab341c2b05c4d194f90c9b41cde9f5377bed14b5", "1aaf216b90aca2edccf48201c4fbc45c1ab1f3c58523e352be3e77e6d2c872bf"},
            {"libpulsecore-13.0.so", "a0b39398de4b5b84191324c0b77fdc0045beb224ba3581c63c4a1ca7c2563da7", "1337a4ca7b385f7e54bc6958448a0579c82adb878cf408a86e14ba632819339d"},
            {"libpulseaudio.so", "52dd97f550ea6b0c0205cb1b7f5a87bf3444e69caede4d5946581bdfee496eff", "8b014a46df94528c07846c3907f812e859d502b6665e81bee7403010dd149e31"},
            {"libprotocol-native.so", "7bfe559604a25902b48e3dd4d09b1a6aa22b6ac88a96658de53f20bf379d839f"},
            {"module-native-protocol-unix.so", "a23013c22aa639d956ce12fd5bc9f613b2023c2d879e186049e96896647cf945"},
            {"module-aaudio-sink.so", "22c2a084b48b30311a133fdc9785a9420963c59127d0cf648d9471b120b308cd"}
        };
        private static final int STOCK = 6;

        static File directory(File parent, String leaf) throws IOException {
            File dir = new File(parent, leaf);
            if (Files.isSymbolicLink(dir.toPath()) || (!dir.isDirectory() && !dir.mkdir()))
                throw new IOException("Invalid PulseAudio directory " + leaf);
            return dir;
        }

        private static String digest(File f) throws IOException {
            MessageDigest md;
            try {
                md = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException(e);
            }
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte b : md.digest()) {
                hex.append(Character.forDigit((b & 255) >>> 4, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        }

        private static boolean valid(File f, int i) throws IOException {
            if (Files.isSymbolicLink(f.toPath())) throw new IOException("Linked file " + f.getName());
            if (!f.isFile() || f.length() > 1024 * 1024 || f.length() < 4096) return false;
            String sum = digest(f);
            String[] o = OBJECTS[i];
            return o[1].equals(sum) || (o.length == 3 && o[2].equals(sum));
        }

        private static void stage(File target, InputStream in, Path[] pending, int i) throws IOException {
            if (in == null || pending[i] != null) throw new IOException("Invalid object " + target.getName());
            Path temp = Files.createTempFile(target.getParentFile().toPath(), ".wdpa-", ".tmp");
            pending[i] = temp;
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) != -1) {
                    if ((total += n) > 1024 * 1024) throw new IOException("Oversize PulseAudio object");
                    out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (!valid(temp.toFile(), i)) throw new IOException("Build mismatch for " + target.getName());
            if (!temp.toFile().canExecute() && !temp.toFile().setExecutable(true, true))
                throw new IOException("Cannot enable private executable " + target.getName());
        }

        static void ensure(Context context, File root, File modules) throws IOException {
            File[] targets = new File[OBJECTS.length];
            Path[] pending = new Path[targets.length];
            boolean[] stale = new boolean[targets.length];
            boolean needModules = false;
            try {
                for (int i = 0; i < targets.length; i++) {
                    File f = targets[i] = new File(i < STOCK ? root : modules, OBJECTS[i][0]);
                    stale[i] = !valid(f, i) || !f.canExecute();
                    if (!stale[i]) continue;
                    if (i >= STOCK) {
                        needModules = true;
                        continue;
                    }
                    File packaged = new File(context.getApplicationInfo().nativeLibraryDir, f.getName());
                    ClassLoader loader = PulseAudioComponent.class.getClassLoader();
                    try (InputStream in = packaged.isFile() ? new FileInputStream(packaged) :
                            (loader == null ? null : loader.getResourceAsStream("lib/arm64-v8a/" + f.getName()))) {
                        stage(f, in, pending, i);
                    }
                }
                if (needModules) {
                    try (InputStream asset = context.getAssets().open("pulseaudio.tzst");
                         InputStream decoded = new ZstdCompressorInputStream(new BufferedInputStream(asset));
                         TarArchiveInputStream tar = new TarArchiveInputStream(decoded)) {
                        TarArchiveEntry entry;
                        while ((entry = tar.getNextTarEntry()) != null) {
                            String name = entry.getName();
                            if (name.startsWith("./")) name = name.substring(2);
                            for (int i = STOCK; i < targets.length; i++) {
                                if (stale[i] && name.equals("modules/arm64/" + OBJECTS[i][0])) {
                                    if (!entry.isFile() || entry.isLink() || entry.isSymbolicLink())
                                        throw new IOException("Invalid module entry");
                                    stage(targets[i], tar, pending, i);
                                }
                            }
                        }
                    }
                }
                for (int i = 0; i < targets.length; i++)
                    if (stale[i] && pending[i] == null) throw new IOException("Missing " + targets[i].getName());
                for (int i = 0; i < targets.length; i++) {
                    if (pending[i] == null) continue;
                    Files.move(pending[i], targets[i].toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                    pending[i] = null;
                }
            } finally {
                for (Path path : pending) if (path != null) path.toFile().delete();
            }
        }

        static void config(File root, String socket, int volume) throws IOException {
            if (socket == null || !socket.startsWith("/") || socket.contains("\"") ||
                    socket.contains("\\") || socket.contains("\n") || socket.contains("\r"))
                throw new IOException("Invalid PulseAudio socket");
            String script = String.join("\n",
                    "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=0 socket=\"" + socket + "\"",
                    "load-module module-aaudio-sink",
                    "set-default-sink AAudioSink",
                    "set-sink-volume AAudioSink " + Math.round(65536f * volume / 100f),
                    "set-sink-mute AAudioSink no", "");
            Path temp = Files.createTempFile(root.toPath(), ".wdpa-", ".tmp");
            try {
                Files.write(temp, script.getBytes(StandardCharsets.UTF_8));
                Files.move(temp, new File(root, "windeck-audio.pa").toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                temp.toFile().delete();
            }
        }
    }

    private int execPulseAudio() {
        Context context = environment.getContext();
        try {
            if (!"arm64".equals(AppUtils.getArchName())) throw new IOException("ARM64 build required");
            File root = AudioFiles.directory(context.getFilesDir(), "pulseaudio");
            File modules = AudioFiles.directory(AudioFiles.directory(root, "modules"), "arm64");
            File runtime = AudioFiles.directory(root, "run");
            AudioFiles.ensure(context, root, modules);
            AudioFiles.config(root, socketConfig == null ? null : socketConfig.path, volumePercent);
            String[] env = {
                    "LD_LIBRARY_PATH=/system/lib64:" + modules + ":" + root,
                    "HOME=" + root,
                    "TMPDIR=" + environment.getTmpDir(),
                    "PULSE_RUNTIME_PATH=" + runtime,
                    "WINDECK_AAUDIO_MODE=" + (lowLatency ? "callback48" : "sync")
            };
            String command = new File(root, "libpulseaudio.so").getAbsolutePath()
                    + " --system=false --disable-shm=true --fail=false"
                    + " --dl-search-path=" + modules.getAbsolutePath()
                    + " -n --file=" + new File(root, "windeck-audio.pa").getAbsolutePath()
                    + " --daemonize=false --use-pid-file=false --exit-idle-time=-1";
            // ProcessHelper caches its last environment in a shared Java map.
            // Keep this server's mode out of the Wine wrapper and other launches.
            synchronized (EnvironmentManager.class) {
                java.util.Map<String,String> saved = EnvironmentManager.getEnvVars();
                String[] restore = new String[saved.size()];
                int i = 0;
                for (java.util.Map.Entry<String,String> pair : saved.entrySet())
                    restore[i++] = pair.getKey() + "=" + pair.getValue();
                try {
                    return ProcessHelper.exec(command, env, root);
                } finally {
                    EnvironmentManager.setEnvVars(restore);
                }
            }
        } catch (IOException | SecurityException e) {
            Log.e("PulseAudioComponent", "PulseAudio files unavailable", e);
            return -1;
        }
    }
}
