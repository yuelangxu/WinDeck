package com.winlator.cmod;

import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import com.winlator.cmod.core.ProcessHelper;
import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Locale;

/** One owner for foreground Wine signals in WinDeck's single-task process. */
final class WineSessionSignals {
    private static final Object LOCK = new Object();
    private static WineSessionSignals owner;
    private final long earliest;
    private boolean closing;

    WineSessionSignals() {
        long frequency = Os.sysconf(OsConstants._SC_CLK_TCK);
        synchronized (LOCK) {
            earliest = frequency > 0 ? SystemClock.elapsedRealtime() * frequency / 1000 : Long.MAX_VALUE;
            owner = this;
        }
    }

    private static final class Identity {
        final int pid;
        final String name;
        final long birth;
        final boolean stopped;
        Identity(int pid, String name, long birth, boolean stopped) {
            this.pid = pid;
            this.name = name;
            this.birth = birth;
            this.stopped = stopped;
        }
    }

    // The existing scan matches loose substrings. Never send a signal based on that alone.
    private Identity read(int pid) {
        if (pid <= 1 || pid == Process.myPid()) return null;
        String dir = "/proc/" + pid;
        try (BufferedReader reader = new BufferedReader(new FileReader(dir + "/stat"))) {
            String line = reader.readLine();
            if (line == null || !line.startsWith(pid + " (")) return null;
            int end = line.lastIndexOf(')');
            String name = ProcessHelper.resolveWineName(String.valueOf(pid),line.substring(line.indexOf('(') + 1, end)).toLowerCase(Locale.ROOT);
            if (!(name.endsWith(".exe") || name.equals("wine") || name.equals("wine64")
                    || name.equals("wineserver") || name.equals("wineserver64")
                    || name.startsWith("wine-preloader") || name.startsWith("wine64-preloade"))) return null;
            String[] fields = line.substring(end + 2).split(" +", 21);
            long birth = Long.parseLong(fields[19]); // field 22, following the parenthesized comm
            if (birth < earliest || "Z".equals(fields[0]) || "X".equals(fields[0])) return null;
            if (Os.stat(dir).st_uid != Process.myUid()) return null;
            return new Identity(pid, name, birth, "T".equals(fields[0]));
        } catch (Exception gone) { return null; }
    }

    private ArrayList<Identity> snapshot() {
        ArrayList<Identity> result = new ArrayList<>();
        for (String value : ProcessHelper.listRunningWineProcesses()) {
            try {
                Identity id = read(Integer.parseInt(value));
                if (id != null) result.add(id);
            } catch (NumberFormatException ignored) {}
        }
        return result;
    }

    private void send(Identity saved, int signal, boolean onlyStopped) {
        synchronized (LOCK) {
            if (this != owner || closing && signal == OsConstants.SIGSTOP) return;
            Identity now = read(saved.pid);
            if (now == null || saved.birth != now.birth || !saved.name.equals(now.name)
                    || onlyStopped && !now.stopped) return;
            try {
                Os.kill(now.pid, signal);
            } catch (android.system.ErrnoException gone) {
                if (gone.errno != OsConstants.ESRCH)
                    Log.w("WinDeck", "Wine signal skipped " + now.pid, gone);
            }
        }
    }

    void pause() {
        for (Identity id : snapshot()) send(id, OsConstants.SIGSTOP, false);
    }

    void resume() {
        for (Identity id : snapshot()) send(id, OsConstants.SIGCONT, true);
    }

    // Stop runs on the existing teardown executor. No delayed global scan after returning home.
    void finish() {
        synchronized (LOCK) {
            if (owner != this || closing) return;
            closing = true;
        }
        ArrayList<Identity> ids = snapshot();
        boolean hasDevice = false;
        for (Identity id : ids) {
            send(id, OsConstants.SIGTERM, false);
            // A suspended process cannot dispatch TERM until it is continued.
            send(id, OsConstants.SIGCONT, false);
            hasDevice |= "winedevice.exe".equals(id.name);
        }
        // A device worker can remain asleep even after the server exits.
        // After the grace period revalidate original UID, PID, start time and comm.
        if (hasDevice) {
            SystemClock.sleep(350);
            for (Identity id : ids) {
                if ("winedevice.exe".equals(id.name)) send(id, OsConstants.SIGKILL, false);
            }
        }
        synchronized (LOCK) { if (owner == this) owner = null; }
    }
}
