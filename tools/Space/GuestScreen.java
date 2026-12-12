package com.winlator.cmod.space;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import android.view.Display;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Relay for the selected package on a fresh secondary display. Before Android
 * confirms the package, drain the encoder without forwarding even a single frame.
 * Re-arm with a distinct video size. Unexpected activity or loss of the display
 * closes the stream. This does not change or filter the selected app's own UI.
 */
public final class GuestScreen {
    private static final int AVC=0x68323634, HELLO=0x57445332;
    private static final long SESSION=1L<<63;
    private final AtomicBoolean closed=new AtomicBoolean();
    private LocalSocket video,control,source,commands;
    private final String pkg;
    private final GuestPrograms.Tasks tasks;
    private int display;
    private final Set<String> trusted=new HashSet<>();
    private volatile boolean verified,forwarding;
    private volatile long deadline;
    private volatile int delivered,dropped;
    private final Context context;
    private final DisplayManager displays;
    private final Set<Integer> initial=new HashSet<>();
    private static IOException invalid(){return new IOException("Android Space display unavailable");}
    private GuestScreen(Context c,String pkg)throws Exception{
        this.pkg=pkg;context=c;tasks=new GuestPrograms.Tasks(c);
        displays=(DisplayManager)c.getSystemService(Context.DISPLAY_SERVICE);
        for(Display d:displays.getDisplays())initial.add(d.getDisplayId());
        trusted.add(pkg);
        PackageManager pm=c.getPackageManager();
        for(String owner:new String[]{"com.google.android.gms","com.google.android.gsf.login"}){
            if(pm.checkSignatures(SpacePrograms.STORE,owner)==PackageManager.SIGNATURE_MATCH)trusted.add(owner);
        }
    }
    private void end(){
        if(closed.getAndSet(true))return;
        for(LocalSocket socket:new LocalSocket[]{video,control,source,commands}){
            if(socket==null)continue;
            try{socket.shutdownInput();}catch(IOException ignored){}
            try{socket.shutdownOutput();}catch(IOException ignored){}
            try{socket.close();}catch(IOException ignored){}
        }
    }
    private static LocalSocket accept(LocalServerSocket server)throws IOException{
        LocalSocket s=server.accept();
        if(s.getPeerCredentials().getUid()!=2000){s.close();throw invalid();}
        return s;
    }
    private static LocalSocket scrcpy(String scid)throws IOException{
        LocalSocketAddress a=new LocalSocketAddress("scrcpy_"+scid,LocalSocketAddress.Namespace.ABSTRACT);
        long end=SystemClock.elapsedRealtime()+3300;
        while(SystemClock.elapsedRealtime()<end){
            LocalSocket socket=new LocalSocket();
            try{
                socket.connect(a);
                if(socket.getPeerCredentials().getUid()==2000)return socket;
            }catch(IOException wait){SystemClock.sleep(35);}
            socket.close();
        }
        throw invalid();
    }
    private boolean permitted()throws Exception{
        String top=tasks.top(display);
        return top!=null&&trusted.contains(top);
    }
    private void watch(){
        try{
            int missing=0;
            boolean sent=false;
            while(!closed.get()){
                String top=tasks.top(display);
                if(!verified){
                    if(!sent&&pkg.equals(top)){
                        sent=true;
                        // No packet from the initial 1280x800 session can reach the client.
                        verified=true;
                        commands.getOutputStream().write(ByteBuffer.allocate(5).put((byte)21)
                                .putShort((short)1152).putShort((short)720).array());
                        System.out.println("APPROVED display="+display);
                    }else if(top!=null&&!pkg.equals(top)){System.out.println("UNEXPECTED_START");break;}
                }else if(top==null){
                    if(++missing>=5)break;
                }else if(!trusted.contains(top)){System.out.println("LEFT_APP");break;}
                else missing=0;
                if(!forwarding&&SystemClock.elapsedRealtime()>deadline){System.out.println("NO_APP_FRAME");break;}
                SystemClock.sleep(forwarding?141:43);
            }
        }catch(Exception problem){System.out.println("WATCH "+problem.getClass().getSimpleName());}
        finally{end();}
    }
    private void controls(DataInputStream in){
        try{
            DataOutputStream out=new DataOutputStream(commands.getOutputStream());
            byte[] row=new byte[32];
            while(!closed.get()){
                int type=in.read();
                if(type<0)break;
                int size=type==0?14:type==2?32:type==21?5:0;
                if(size==0||!forwarding)break;
                row[0]=(byte)type;in.readFully(row,1,size-1);
                ByteBuffer b=ByteBuffer.wrap(row);
                if(type==0&&((row[1]&255)>1||b.getInt(2)!=4||b.getLong(6)!=0))break;
                if(type==2&&((row[1]&255)>3||b.getLong(2)<0||b.getLong(2)>31||b.getLong(24)!=0))break;
                if(type==21){
                    int w=b.getShort(1),h=b.getShort(3);
                    if(w<64||h<64||w>1920||h>1920||w*h>1920*1200)break;
                }
                if(!permitted())break;
                out.write(row,0,size);
            }
        }catch(Exception gone){/* normal client close */}
        finally{end();}
    }
    private void frames(DataInputStream in)throws Exception{
        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(video.getOutputStream(),65536));
        if(in.readInt()!=AVC)throw invalid();
        byte[] packet=new byte[65536];
        while(!closed.get()){
            long meta=in.readLong();
            int size=in.readInt();
            if((meta&SESSION)!=0){
                int w=(int)meta,h=size;
                if(w<16||h<16||w>1920||h>1920||w*h>1920*1200)throw invalid();
                if(!forwarding){
                    if(!verified||w!=1152||h!=720||!permitted())continue;
                    out.writeInt(AVC);
                    forwarding=true;
                    System.out.println("FRESH session="+w+"x"+h+" suppressed="+dropped);
                }
                out.writeLong(meta);out.writeInt(size);out.flush();
                continue;
            }
            if(size<1||size>4*1024*1024)throw invalid();
            if(packet.length<size)packet=new byte[size];
            in.readFully(packet,0,size);
            if(!forwarding){dropped++;continue;}
            // Check the guest task after receiving each encoded packet, including
            // key frames. No image is decoded, inspected or saved on the PC.
            if(!permitted()){System.out.println("HIDDEN");break;}
            out.writeLong(meta);out.writeInt(size);out.write(packet,0,size);out.flush();
            delivered++;
        }
    }
    private void serve(String scid,byte[] secret)throws Exception{
        if(tasks.busy(pkg))throw invalid();
        try(LocalServerSocket server=new LocalServerSocket("windeck_view_"+scid)){
            Thread timer=new Thread(()->{
                try{Thread.sleep(16500);server.close();}catch(Exception ignored){}
            });
            timer.setDaemon(true);timer.start();
            video=accept(server);
            video.getOutputStream().write(0);
            control=accept(server);timer.interrupt();
            if(control.getPeerCredentials().getPid()!=video.getPeerCredentials().getPid())throw invalid();
        }
        source=scrcpy(scid);
        DataInputStream in=new DataInputStream(new BufferedInputStream(source.getInputStream(),65536));
        if(in.read()!=0)throw invalid();
        commands=scrcpy(scid);
        if(commands.getPeerCredentials().getPid()!=source.getPeerCredentials().getPid())throw invalid();
        control.setSoTimeout(11000);
        DataInputStream data=new DataInputStream(new BufferedInputStream(control.getInputStream()));
        byte[] key=new byte[32];
        if(data.readInt()!=HELLO)throw invalid();
        data.readFully(key);
        if(!MessageDigest.isEqual(secret,key))throw invalid();
        display=data.readInt();
        Display d=displays.getDisplay(display);
        if(display<=0||initial.contains(display)||d==null||!d.isValid()||
                !d.getName().toLowerCase(Locale.ROOT).contains("scrcpy"))throw invalid();
        if(tasks.top(display)!=null||tasks.busy(pkg))throw invalid();
        control.setSoTimeout(0);
        byte[] name=pkg.getBytes(StandardCharsets.US_ASCII);
        commands.getOutputStream().write(ByteBuffer.allocate(2+name.length)
                .put((byte)16).put((byte)name.length).put(name).array());
        deadline=SystemClock.elapsedRealtime()+12500;
        Thread observer=new Thread(this::watch,"Space-task");
        observer.setDaemon(true);observer.start();
        Thread input=new Thread(()->controls(data),"Space-input");
        input.setDaemon(true);input.start();
        frames(in);
    }
    public static void main(String[] args){
        GuestScreen screen=null;
        try{
            if(args.length!=3||!args[0].matches("[a-f0-9]{8}"))throw invalid();
            byte[] secret=new byte[32];
            new DataInputStream(System.in).readFully(secret);
            Context c=GuestPrograms.context();
            if(!GuestPrograms.services(c)||!GuestPrograms.same(c,args[1],args[2]))throw invalid();
            screen=new GuestScreen(c,args[1]);
            screen.serve(args[0],secret);
        }catch(Exception problem){
            StackTraceElement[] trace=problem.getStackTrace();
            int n=trace.length==0?0:trace[Math.min(1,trace.length-1)].getLineNumber();
            System.out.println("END "+problem.getClass().getSimpleName()+" site="+n);
        }finally{
            if(screen!=null){
                screen.end();
                System.out.println("CLOSED display="+screen.display+" packets="+screen.delivered);
            }
        }
    }
}
