// SPDX-License-Identifier: GPL-3.0-only
package local.windeck.bridge;

import android.app.ActivityManager.RunningTaskInfo;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.ActivityManager.RunningServiceInfo;
import android.content.pm.ApplicationInfo;
import android.content.AttributionSource;
import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.*;
import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Boot-lifetime, user-started shell helper. No TCP sockets, boot service, general IPC
 * commands or arbitrary paths. A UID-filtered wakeup is only a hint. Both ends
 * must agree on a pending one-time request via the WinDeck provider.
 */
public final class WinDeckBridge {
    private static final int SHELL=2000;
    private static final String AUTH="local.windeck.mobile.display", SOCKET="windeck.local.v1";
    private static final String SERVER="/data/local/tmp/windeck-scrcpy-4.0.jar";
    private static final ConcurrentHashMap<String,Lease> leases=new ConcurrentHashMap<>();
    private static final Pattern CLOSE=Pattern.compile("^CLOSE ([0-9a-f]{32})$");
    private static final Pattern REQUEST=Pattern.compile("^LOCAL ([0-9a-f]{32})$");
    private static final Pattern SCREEN=Pattern.compile(".*New display: 1280x800/200 \\(id=([1-9][0-9]{0,8})\\).*");
    private static final SecureRandom random=new SecureRandom();
    private static final Semaphore slots=new Semaphore(3);
    private static final Set<Process> children=Collections.newSetFromMap(new ConcurrentHashMap<Process,Boolean>());
    private static volatile boolean stopping;
    private static int appUid;

    static void log(String text) { System.out.println("WinDeckBridge "+text); System.out.flush(); }
    static void interrupted(Throwable error) { error.printStackTrace(System.err); }

    // These are the shell's existing external-provider APIs (Android 12+).
    // No hidden API settings are changed, and no provider is kept alive after delivery.
    private static final class Ticket implements AutoCloseable {
        final Object service, provider;
        final Method invoke,release;
        final IBinder token=new Binder();
        final String nonce;
        String pkg;
        final AttributionSource caller=new AttributionSource.Builder(SHELL).setPackageName("com.android.shell").build();
        Ticket(String nonce) throws Exception {
            this.nonce=nonce;
            service=Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            Class<?> manager=Class.forName("android.app.IActivityManager");
            release=manager.getMethod("removeContentProviderExternal",String.class,IBinder.class);
            invoke=Class.forName("android.content.IContentProvider").getMethod("call",AttributionSource.class,
                    String.class,String.class,String.class,Bundle.class);
            Object holder=manager.getMethod("getContentProviderExternal",String.class,int.class,IBinder.class,String.class)
                    .invoke(service,AUTH,appUid/100000,token,null);
            if(holder==null)throw new IOException("No WinDeck provider");
            try {
                android.content.pm.ProviderInfo info=(android.content.pm.ProviderInfo) holder.getClass().getField("info").get(holder);
                if(info.applicationInfo.uid!=appUid || !"local.windeck.mobile".equals(info.packageName))
                    throw new SecurityException("Unexpected display provider");
                provider=holder.getClass().getField("provider").get(holder);
            } catch(Exception e){close();throw e;}
        }
        boolean call(String method,Bundle extras) throws Exception {
            Bundle result=(Bundle)invoke.invoke(provider,caller,AUTH,method,nonce,extras);
            if(result==null||!result.getBoolean("ok")||result.getInt("uid")!=appUid)return false;
            if("claim".equals(method))pkg=result.getString("pkg");
            return true;
        }
        public void close() {
            try {release.invoke(service,AUTH,token);} catch(Exception e){interrupted(e);}
        }
    }
    static LocalSocket accept(LocalServerSocket server, int pid, long end) throws Exception {
        StructPollfd poll=new StructPollfd();
        poll.fd=server.getFileDescriptor();
        poll.events=(short)OsConstants.POLLIN;
        while(!stopping) {
            int timeout=(int)(end-SystemClock.elapsedRealtime());
            if(timeout<=0 || Os.poll(new StructPollfd[]{poll},timeout)==0)break;
            LocalSocket s=server.accept();
            Credentials c=s.getPeerCredentials();
            if(c!=null && c.getUid()==SHELL && (pid==0 || c.getPid()==pid))return s;
            s.close();
        }
        throw new IOException("No verified local peer");
    }
    private static Process server(String id) throws Exception {
        ProcessBuilder pb=new ProcessBuilder("/system/bin/app_process","/","com.genymobile.scrcpy.Server","4.0",
                "new_display=1280x800/200","flex_display=true","scid="+id,"tunnel_forward=false",
                "video=true","video_codec=h264","max_fps=60","video_bit_rate=15000000",
                "capture_orientation=@0","display_ime_policy=local","vd_system_decorations=false","vd_destroy_content=true",
                "control=true","audio=false","clipboard_autosync=false","cleanup=false","power_on=false","downsize_on_error=false",
                "send_device_meta=false","send_dummy_byte=false","send_stream_meta=true","send_frame_meta=true");
        pb.environment().put("CLASSPATH",SERVER);
        return pb.redirectErrorStream(true).start();
    }
    // START_APP may move an existing singleTask to the new display. Refuse that
    // case before sending the control channel. Never stop or remove an existing task.
    private static boolean owns(android.content.ComponentName name,String pkg) {
        return name!=null && pkg.equals(name.getPackageName());
    }
    private static RunningTaskInfo task(String pkg) throws Exception {
        Class<?> atm=Class.forName("android.app.ActivityTaskManager");
        Object manager=atm.getMethod("getInstance").invoke(null);
        Object value=atm.getMethod("getTasks",int.class).invoke(manager,256);
        boolean hostVisible=false;
        if(((List<?>)value).size()>=256)throw new IOException("Partial tasks");
        for(Object row:(List<?>)value) {
            android.app.ActivityManager.RunningTaskInfo t=(android.app.ActivityManager.RunningTaskInfo)row;
            if(t.numActivities<=0)continue;
            if(owns(t.baseActivity,"local.windeck.mobile") || owns(t.topActivity,"local.windeck.mobile"))
                hostVisible=true;
            if(owns(t.baseActivity,pkg)||owns(t.topActivity,pkg)||
                (t.baseIntent!=null && (owns(t.baseIntent.getComponent(),pkg) || pkg.equals(t.baseIntent.getPackage()))))
                return t;
        }
        if(!hostVisible)throw new IOException("Cannot verify host tasks");
        return null;
    }
    // A cached process is not a running task. Only the explicit X action can
    // request cache reclamation, and only for a freshly launched, ordinary,
    // single-process package whose UID, task and PID we observed on our display.
    // No force-stop, task removal, PID signals, or package commands from IPC.
    private static final class Lease {
        final String pkg;
        volatile boolean closed;
        boolean fresh;
        int uid=-1,pid=-1,screen;
        Lease(String pkg,int screen) {
            this.pkg=pkg;
            this.screen=screen;
            try {fresh=processes().isEmpty();}
            catch(Exception ignored){fresh=false;}
            log("display="+screen+" fresh="+fresh);
        }
        private static Object am() throws Exception {
            return Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        }
        private List<RunningAppProcessInfo> processes() throws Exception {
            List<?> all=(List<?>)Class.forName("android.app.IActivityManager")
                .getMethod("getRunningAppProcesses").invoke(am());
            boolean visible=false;
            List<RunningAppProcessInfo> matches=new ArrayList<>();
            for(Object item:all) {
                RunningAppProcessInfo p=(RunningAppProcessInfo)item;
                if(p.uid==appUid)visible=true;
                if(p.uid/100000!=appUid/100000)continue;
                if(p.uid==uid || pkg.equals(p.processName) || p.processName.startsWith(pkg+":")
                        || (p.pkgList!=null && Arrays.asList(p.pkgList).contains(pkg)))matches.add(p);
            }
            if(!visible)throw new IOException("Partial process list");
            return matches;
        }
        private boolean onlyPackage() throws Exception {
            Object pm=Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null);
            String[] names=(String[])Class.forName("android.content.pm.IPackageManager")
                    .getMethod("getPackagesForUid",int.class).invoke(pm,uid);
            return names!=null && names.length==1 && pkg.equals(names[0]);
        }
        private boolean noServices() throws Exception {
            List<?> services=(List<?>)Class.forName("android.app.IActivityManager")
                    .getMethod("getServices",int.class,int.class).invoke(am(),1024,0);
            if(services==null||services.isEmpty()||services.size()>=1024)return false;
            for(Object item:services) {
                RunningServiceInfo service=(RunningServiceInfo)item;
                if(service.uid==uid || service.pid==pid || owns(service.service,pkg))return false;
            }
            return true;
        }
        private RunningAppProcessInfo single() throws Exception {
            List<RunningAppProcessInfo> all=processes();
            if(all.size()!=1)return null;
            RunningAppProcessInfo p=all.get(0);
            return p.pid>0 && p.uid==uid && p.pkgList!=null && p.pkgList.length==1 &&
                    pkg.equals(p.pkgList[0]) && pkg.equals(p.processName) ? p : null;
        }
        private boolean ordinary(int flags) {
            if((flags&ApplicationInfo.FLAG_PERSISTENT)!=0)return false;
            if((flags&(ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==0)return true;
            // These ordinary tools can be bundled in the system image on tablets.
            return "com.miui.calculator".equals(pkg)||"com.google.android.calculator".equals(pkg)
                    ||"com.android.calculator2".equals(pkg)||"com.sec.android.app.popupcalculator".equals(pkg);
        }
        void observe(Process server) {
            if(!fresh)return;
            try {
                for(int delay:new int[]{700,800,1600,2800}) {
                    if(stopping||closed||server.waitFor(delay,TimeUnit.MILLISECONDS))return;
                    RunningTaskInfo t=task(pkg);
                    if(t==null)continue;
                    int where=t.getClass().getField("displayId").getInt(t);
                    android.content.pm.ActivityInfo info=(android.content.pm.ActivityInfo)t.getClass().getField("topActivityInfo").get(t);
                    if(where!=screen || t.taskId<=0 || !owns(t.baseActivity,pkg) || !owns(t.topActivity,pkg)
                            || info==null || info.applicationInfo==null)return;
                    ApplicationInfo app=info.applicationInfo;
                    uid=app.uid;
                    if(uid==appUid || uid/100000!=appUid/100000 || uid%100000<10000 || uid%100000>19999
                            || !pkg.equals(app.packageName) || !ordinary(app.flags) || !onlyPackage())return;
                    RunningAppProcessInfo p=single();
                    if(p==null || p.importance>RunningAppProcessInfo.IMPORTANCE_VISIBLE)return;
                    pid=p.pid;
                    log("display="+screen+" owned task="+t.taskId+" pid="+pid);
                    return;
                }
            }catch(Exception e){interrupted(e);}
        }
        void release() {
            if(pid<=0||stopping)return;
            try {
                Thread.sleep(650); // allow the explicit-close hint and display teardown to arrive
                if(!closed||stopping||task(pkg)!=null||!onlyPackage()||!noServices())return;
                RunningAppProcessInfo p=single();
                if(p==null || p.pid!=pid || p.importance!=RunningAppProcessInfo.IMPORTANCE_CACHED)return;
                if(stopping||task(pkg)!=null)return;
                // Same ActivityManager policy as "am kill --user <current>", never a force-stop.
                Class.forName("android.app.IActivityManager")
                    .getMethod("killBackgroundProcesses",String.class,int.class).invoke(am(),pkg,uid/100000);
                Thread.sleep(400);
                log("display="+screen+" cached pid="+pid+" released="+processes().isEmpty());
            }catch(Exception e){interrupted(e);}
        }
    }
    private static void serve(String nonce) {
        Process proc=null;
        boolean delivered=false;
        Lease lease=null;
        try {
            try(Ticket ticket=new Ticket(nonce)){
                if(!ticket.call("claim",null))return;
                if(ticket.pkg!=null) {
                    try{
                        if(ticket.pkg.length()>255 || !ticket.pkg.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+"))
                            throw new IOException("Bad launcher package");
                        if(task(ticket.pkg)!=null){
                            log("Preserved an existing task");
                            ticket.call("busy",null);
                            return;
                        }
                    }catch(Exception e){
                        interrupted(e);
                        ticket.call("refused",null);
                        return;
                    }
                }
                String id=String.format(Locale.ROOT,"%08x",random.nextInt()&0x7fffffff);
                try(LocalServerSocket listener=new LocalServerSocket("scrcpy_"+id)) {
                    if(stopping)return;
                    proc=server(id);
                    children.add(proc);
                    final Process child=proc;
                    ArrayBlockingQueue<Integer> display=new ArrayBlockingQueue<>(1);
                    Thread status=new Thread(()->{
                        try(BufferedReader r=new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                            String line;
                            while((line=r.readLine())!=null) {
                                Matcher m=SCREEN.matcher(line);
                                if(m.matches())display.offer(Integer.parseInt(m.group(1)));
                                if(line.contains(" ERROR:"))log("Server error: "+line);
                            }
                        }catch(IOException ignored){} finally {display.offer(-1);}
                    },"WinDeck-server-status");
                    status.setDaemon(true);status.start();
                    long until=SystemClock.elapsedRealtime()+5200;
                    // The only listening socket is private to this one session.
                    // scrcpy connects as a client. Android apps cannot impersonate shell.
                    try(LocalSocket video=accept(listener,0,until);
                        LocalSocket control=accept(listener,video.getPeerCredentials().getPid(),until);
                        ParcelFileDescriptor frames=ParcelFileDescriptor.dup(video.getFileDescriptor());
                        ParcelFileDescriptor events=ParcelFileDescriptor.dup(control.getFileDescriptor())) {
                        Integer screen=display.poll(3900,TimeUnit.MILLISECONDS);
                        if(screen==null || screen<=0)throw new IOException("Server did not report a new display");
                        Bundle b=new Bundle();
                        b.putInt("screen",screen); b.putParcelable("frames",frames); b.putParcelable("events",events);
                        if(ticket.pkg!=null) {
                            // Recheck because creation of a display is asynchronous.
                            if(task(ticket.pkg)!=null){ticket.call("busy",null);return;}
                            lease=new Lease(ticket.pkg,screen);
                            leases.put(nonce,lease);
                        }
                        delivered=ticket.call("display",b);
                        log("display="+screen+" delivered="+delivered);
                    }
                }
            }
            if(delivered && !stopping){
                if(lease!=null)lease.observe(proc);
                log("window closed, status="+proc.waitFor());
                if(lease!=null)lease.release();
            }
        }catch(Exception e){interrupted(e);}
        finally{
            if(proc!=null){if(proc.isAlive())proc.destroy();children.remove(proc);}
            leases.remove(nonce);
            slots.release();
        }
    }
    private static void command(String arg) throws Exception {
        try(LocalSocket s=new LocalSocket()) {
            s.connect(new LocalSocketAddress(SOCKET));
            if(s.getPeerCredentials().getUid()!=SHELL)throw new SecurityException("Unexpected bridge UID");
            s.setSoTimeout(2000);
            s.getOutputStream().write("stop".equals(arg)?2:1);
            DataInputStream in=new DataInputStream(s.getInputStream());
            log("uid="+in.readInt()+" sessions="+in.readInt());
        }
    }
    public static void main(String[] args) throws Exception {
        if(android.os.Process.myUid()!=SHELL || args.length!=1)throw new SecurityException("Requires ADB shell");
        if("status".equals(args[0]) || "stop".equals(args[0])){command(args[0]);return;}
        appUid=Integer.parseInt(args[0]);
        if(appUid<10000 || appUid%100000<10000)throw new SecurityException("Invalid WinDeck UID");
        try(LocalServerSocket supervisor=new LocalServerSocket(SOCKET)){
            Process reader=new ProcessBuilder("/system/bin/logcat","-b","main","--uid="+appUid,"-v","raw",
                    "-T","1","-s","WinDeckScreen:I").redirectErrorStream(true).start();
            Thread monitor=new Thread(()->{
                try(BufferedReader lines=new BufferedReader(new InputStreamReader(reader.getInputStream()))) {
                    String line;
                    while(!stopping && (line=lines.readLine())!=null){
                        Matcher close=CLOSE.matcher(line);
                        if(close.matches()){
                            Lease lease=leases.get(close.group(1));
                            if(lease!=null){lease.closed=true;log("display="+lease.screen+" explicit close");}
                            continue;
                        }
                        Matcher match=REQUEST.matcher(line);
                        if(!match.matches() || !slots.tryAcquire())continue;
                        String nonce=match.group(1);
                        new Thread(()->serve(nonce),"WinDeck-session").start();
                    }
                }catch(IOException e){if(!stopping)interrupted(e);}
                finally {stopping=true;try{supervisor.close();}catch(IOException ignored){}}
            },"WinDeck-wakeup");
            monitor.setDaemon(true);monitor.start();
            log("ready uid="+appUid);
            try {
                while(!stopping){
                    try(LocalSocket s=supervisor.accept()) {
                        if(s.getPeerCredentials().getUid()!=SHELL)continue;
                        s.setSoTimeout(1000);
                        int op=s.getInputStream().read();
                        if(op!=1 && op!=2)continue;
                        DataOutputStream out=new DataOutputStream(s.getOutputStream());
                        out.writeInt(appUid);out.writeInt(3-slots.availablePermits());out.flush();
                        if(op==2)stopping=true;
                    }catch(IOException e){if(!stopping)interrupted(e);}
                }
            } finally{
                stopping=true;
                reader.destroy();
                for(Process p:children)p.destroy();
                log("stopped");
            }
        }
    }
}
