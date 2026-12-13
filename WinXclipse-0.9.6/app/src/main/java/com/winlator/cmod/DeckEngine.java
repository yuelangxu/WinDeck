package com.winlator.cmod;
import static com.winlator.cmod.DeskWorkspace.library;
import static com.winlator.cmod.DeskWorkspace.prefs;

import android.app.ActivityManager;
import android.content.*;
import android.content.pm.FeatureInfo;
import android.os.Build;
import android.util.Log;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.contents.ContentProfile;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.StringUtils;
import com.winlator.cmod.core.WineInfo;
import com.winlator.cmod.core.WineRuntimeLayout;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

final class DeckEngine {
    static final AtomicBoolean busy=new AtomicBoolean();
    static final String[] names={"Automatic","Light","Balanced","Performance","Compatibility"};
    static final String[] notes={"Match memory and GPU","960 × 600   ·   DXVK   ·   GLES display","1280 × 720   ·   DXVK   ·   Balanced","1600 × 900   ·   DXVK   ·   Performance","960 × 600   ·   WineD3D   ·   GLES display"};
    static final String BOX_WINE_VERSION="9.0-x86_64";
    static final String BOX_WINE_ASSET="Proton-"+BOX_WINE_VERSION+".wcp";
    static final String BOX_WINE="Proton-"+BOX_WINE_VERSION+"-0";
    private static final String ARM_WINE="Proton-"+ContentsManager.BAKED_IN_PROTON_VERNAME+"-"+ContentsManager.BAKED_IN_PROTON_VERCODE;
    private static final String BOX_MARKER="x86_64-box64", ARM_MARKER="arm64ec-fex";

    // The Redmi Pad SE (xun) has no LSE atomics. Other AArch64 devices can
    // report their process capabilities via the kernel-provided aux vector.
    // Treat a hidden or unreadable feature list as unknown, never as missing.
    private static boolean detectBoxDevice(){
        if("xun".equalsIgnoreCase(Build.DEVICE)||Build.MODEL.startsWith("23073RPBF"))return true;
        if(Build.SUPPORTED_ABIS.length==0||!"arm64-v8a".equals(Build.SUPPORTED_ABIS[0])
                ||!android.os.Process.is64Bit())return false;
        try(DataInputStream stream=new DataInputStream(new BufferedInputStream(new FileInputStream("/proc/self/auxv")))){
            for(int i=0;i<128;i++){
                long tag=Long.reverseBytes(stream.readLong()), flags=Long.reverseBytes(stream.readLong());
                if(tag==0)break;
                // AT_HWCAP and AArch64 HWCAP_ATOMICS (Linux UAPI).
                if(tag==16 && flags!=0)return (flags&(1L<<8))==0;
            }
        }catch(IOException|SecurityException ignored){}
        try(BufferedReader input=new BufferedReader(new FileReader("/proc/cpuinfo"))){
            String line;
            while((line=input.readLine())!=null){
                if(!line.startsWith("Features")||line.indexOf(':')<0)continue;
                List<String> features=Arrays.asList(line.substring(line.indexOf(':')+1).trim().split("\\s+"));
                if(features.contains("asimd"))return !features.contains("atomics");
            }
        }catch(IOException|SecurityException ignored){}
        return false;
    }
    private static final boolean NEEDS_BOX=detectBoxDevice();
    static boolean needsBox(){return NEEDS_BOX;}
    static boolean useBox(Context context){return needsBox()&&!prefs(context).getBoolean("forceArm",false);}
    private static String dxvk(boolean box,Context owner){
        return box?Container.DEFAULT_DXWRAPPERCONFIG.replace(DefaultVersion.DXVK,prefs(owner).getBoolean("sarek",false)?"sarek-1.14.1":DefaultVersion.DXVK_X86)
                :Container.DEFAULT_DXWRAPPERCONFIG;
    }
    static int vulkan(Context c) {
        for(FeatureInfo feature:c.getPackageManager().getSystemAvailableFeatures())
            if("android.hardware.vulkan.version".equals(feature.name))return feature.version;
        return 0;
    }
    static int auto(Context c) {
        ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        if(vulkan(c)<0x401000) return 4;
        if(needsBox()
                || Build.BOARD.equalsIgnoreCase("bengal") || m.totalMem<6500L*1024*1024) return 1;
        return 2;
    }
    static int effective(Context c,int profile){return profile==0?auto(c):profile;}
    static void profile(Container c, Context ctx,int choice) {
        int p=effective(ctx,choice);
        boolean light=p==1 || p==4;
        boolean box=BOX_WINE.equalsIgnoreCase(c.getWineVersion());
        c.setScreenSize(light?"960x600":p==3?"1600x900":"1280x720");
        c.setFEXCorePreset(p==4?"COMPATIBILITY":p==3?"PERFORMANCE":"INTERMEDIATE");
        if(box)c.setBox64Preset(light?"COMPATIBILITY":p==3?"PERFORMANCE":"INTERMEDIATE");
        c.setGraphicsDriver("wrapper-default");
        String config=Container.DEFAULT_GRAPHICSDRIVERCONFIG;
        int vk=vulkan(ctx);
        if (vk>0 && vk<0x403000)
            config=config.replace("vulkanVersion=1.3","vulkanVersion=1."+((vk>>12)&1023)).replace("vulkanVersionAuto=1","vulkanVersionAuto=0");
        if(light)config=config.replace("maxDeviceMemory=0","maxDeviceMemory=2048")+";bcnXclipseOptimized=0;bcnEmulation=auto;bcnEmulationType=compute";
        for(String pair:c.getGraphicsDriverConfig().split(";"))if(pair.startsWith("version=")&&pair.length()>8){
            config=config.replace("version="+DefaultVersion.WRAPPER,pair);
            if(!pair.equals("version="+DefaultVersion.WRAPPER)) {
                for(String extra:c.getGraphicsDriverConfig().split(";"))if(extra.startsWith("driverApiVersion=")){
                    config=config.replace("vulkanVersionAuto=0","vulkanVersionAuto=1")+";"+extra; break;
                }
                if(pair.startsWith("version=mesa-turnip-"))config=config.replace("experimentalBcn=1","experimentalBcn=0");
            }
            break;
        }
        c.setGraphicsDriverConfig(config);
        c.setDXWrapper(p==4?"wined3d":"dxvk");
        c.setDXWrapperConfig(dxvk(box,ctx));
        c.putExtra("displayRenderer",light?"gl":"vulkan");
        c.putExtra("renderer",p==4?"gl":"vulkan");
        c.putExtra("deckProfile",String.valueOf(choice));
    }
    private static boolean shippedWindowHelper(File file)throws IOException{
        if(file.length()!=14848L||Files.isSymbolicLink(file.toPath()))return false;
        try{
            byte[] d=java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()));
            return new java.math.BigInteger(1,d).toString(16).equals(
                    "820bcdbdda86f9083f9f45247902e25168a17eed09ca14f211063858888da088");
        }catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
    }
    static void ensureFiles(Context ctx) throws IOException {
        Files.createDirectories(new File(library(ctx),".launch").toPath());
        for(String path:new String[]{"Bench/Orbit.exe","Bench/D3D11.exe","Bench/WinSwitch.exe","Puzzles/Fifteen.exe","Puzzles/Mines.exe","Puzzles/LICENCE.txt"}) {
            File f=new File(library(ctx),path);
            Files.createDirectories(f.getParentFile().toPath());
            // Update only the bundled window manager. Do not replace old games or user files.
            if(f.isFile()&&(!path.startsWith("Bench/")||prefs(ctx).getInt("probeRevision",0)==7)){
                if(!path.equals("Bench/WinSwitch.exe")||!shippedWindowHelper(f))continue;
            }
            File stage=File.createTempFile("wdlib", ".tmp",ctx.getFilesDir());
            try (InputStream in=ctx.getAssets().open("deck/"+f.getName())) {
                Files.copy(in,stage.toPath(),StandardCopyOption.REPLACE_EXISTING);
                Files.move(stage.toPath(),f.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally {stage.delete();}
        }
        prefs(ctx).edit().putInt("probeRevision",7).apply();
    }
    // Prefix architecture is immutable. The app's D: library is portable,
    // but users' registries, installed programs and saves on C: stay separate.
    private static boolean matches(Container c,boolean box){
        if(c==null||!"1".equals(c.getExtra("deck")))return false;
        String marker=c.getExtra("deckRuntime"), wine=c.getWineVersion();
        if(box)return BOX_MARKER.equals(marker)&&BOX_WINE.equalsIgnoreCase(wine);
        // WinDeck 1.0 did not write deckRuntime. Accept that legacy format
        // only if its actual runtime identifier is the ARM64EC one.
        return (marker.isEmpty()||ARM_MARKER.equals(marker))
                && (ARM_WINE.equalsIgnoreCase(wine)||WineInfo.MAIN_WINE_VERSION.identifier().equalsIgnoreCase(wine));
    }
    static Container existing(Context ctx,ContainerManager mgr) {
        boolean box=useBox(ctx);
        Container c=mgr.getContainerById(prefs(ctx).getInt(box?"idBox":"id",-1));
        if(matches(c,box))return c;
        for(Container other:mgr.getContainers())if(matches(other,box))return other;
        return null;
    }
    static void launch(DeckFragment page,String target) {
        MainActivity a=(MainActivity)page.requireActivity();
        long accepted=android.os.SystemClock.elapsedRealtime();
        Log.i("DeskStartup","accepted t="+accepted);
        page.beginOpening(target);
        if(!a.windowsReady())page.phase("Checking Windows files…");
        page.requestWindows(ok->{
            if(!ok){
                page.cancelOpen();
                page.status("Windows setup could not finish. Check free space and try again.");
                return;
            }
            if(!busy.compareAndSet(false,true)){
                page.cancelOpen();
                page.status("Another Windows program is starting. Try again in a moment.");
                return;
            }
            long queued=android.os.SystemClock.elapsedRealtime();
            Log.i("DeskStartup","validated elapsedMs="+(queued-accepted));
            prepareWorkspace(page,a,target,queued);
        });
    }
    private static void prepareWorkspace(DeckFragment page,MainActivity a,String target,long queued) {
        DeskWorkers.WINDOWS.execute(()->{
            try{
                Log.i("DeskStartup","work queueMs="+(android.os.SystemClock.elapsedRealtime()-queued));
                ensureFiles(a);
                ContainerManager mgr=new ContainerManager(a);
                Container found=existing(a,mgr);
                if(found!=null){ open(page,a,found,target);return;}
                ContentsManager contents=new ContentsManager(a);
                contents.syncContents();
                boolean box=useBox(a);
                if(box && contents.getInstalledProfileByEntryName(BOX_WINE)==null)
                    throw new IOException("The bundled x86-64 Proton runtime is unavailable. Reopen WinDeck to finish setup.");
                JSONObject data=new JSONObject().put("wineVersion",box?BOX_WINE:WineInfo.MAIN_WINE_VERSION.identifier())
                    .put("name",box?"WinDeck Box64":"WinDeck").put("dxwrapperConfig",dxvk(box,a))
                    .put("graphicsDriverConfig",Container.DEFAULT_GRAPHICSDRIVERCONFIG)
                    .put("drives","D:"+library(a).getAbsolutePath())
                    .put("emulator",box?"Box64":"FEXCore").put("box64Version",DefaultVersion.BOX64)
                    .put("showFPS",false).put("hudMode","none")
                    .put("lc_all","en_US.UTF-8").put("exclusiveXInput",false)
                    .put("extraData",new JSONObject().put("deck","1").put("deckRuntime",box?BOX_MARKER:ARM_MARKER)
                        .put("rendererFilterMode","2"));
                a.runOnUiThread(()->page.phase("Creating your Windows workspace…"));
                mgr.createContainerAsync(data,contents,created->DeskWorkers.WINDOWS.execute(()->{
                    try{if(created==null)throw new IOException("Could not create the workspace. Check free space.");
                        open(page,a,created,target);
                    }catch(Exception x){fail(page,a,x);}
                }));
            }catch(Exception x){fail(page,a,x);}
        });
    }
    static void fail(DeckFragment page,MainActivity a,Exception x) {
        Log.e("WinDeck","Launch failed",x);
        a.runOnUiThread(()->{
            busy.set(false);
            if(page.openCancelled())page.cancelledOpenFinished();
            else {page.cancelOpen();page.status("Launch failed. "+x.getMessage());}
        });
    }
    private static void open(DeckFragment page,MainActivity a,Container c,String target)throws Exception{
        SharedPreferences settings=prefs(a);
        boolean box=useBox(a);
        if(!matches(c,box))throw new IOException("Workspace changed. Open the program again.");
        int choice=settings.getInt("profile",0);
        // The Powder Toy stopped before first draw with the Vulkan compositor on SM-S942B.
        // Apply the tested Light profile for this launch only. Keep the user's choice intact.
        if(choice==0 && "The Powder Toy/Powder.exe".equals(target) && auto(a)==2)choice=1;
        if(!"1".equals(c.getExtra("deckPalette"))){
            // Legacy Win32 apps often use black ink over the system ButtonFace brush.
            c.setDesktopTheme("LIGHT,IMAGE,#17274e");
            c.putExtra("deckPalette","1");
            if(!c.saveData()) throw new IOException("Could not save desktop theme.");
        }
        if(box&&"dxvk".equals(c.getDXWrapper())&&settings.contains("sarek")&&
             !c.getDXWrapperConfig().startsWith(dxvk(true,a).split(",")[0]+",")){
            c.setDXWrapperConfig(dxvk(true,a));
            if(!c.saveData())throw new IOException("Could not save DXVK selection.");
        }
        if(!String.valueOf(choice).equals(c.getExtra("deckProfile"))){
            profile(c,a,choice);
            if(!c.saveData()) throw new IOException("Could not save settings.");
        }
        settings.edit().putInt(box?"idBox":"id",c.id).apply();
        // Use the font already on the Android device. Some Android builds omit it.
        try {
            File font=new File("/system/fonts/NotoSansCJK-Regular.ttc");
            File dest=new File(c.getRootDir(),".wine/drive_c/windows/Fonts/NotoSansCJK-Regular.ttc");
            if(font.canRead()&&!dest.exists() && dest.getParentFile().isDirectory()){
                File stage=File.createTempFile("font",".tmp",a.getFilesDir());
                try {
                    Files.copy(font.toPath(),stage.toPath(),StandardCopyOption.REPLACE_EXISTING);
                    Files.move(stage.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE);
                } finally { stage.delete(); }
            }
        } catch(IOException ignored) {}
        Intent intent=new Intent(a,XServerDisplayActivity.class).putExtra("container_id",c.id);
        if(target!=null){
            boolean driveC=target.startsWith("C:/");
            String rel=driveC?target.substring(3):target;
            File base=driveC?new File(c.getRootDir(),".wine/drive_c"):library(a);
            File f=new File(base,rel);
            if(!f.getCanonicalPath().startsWith(base.getCanonicalPath()+"/")||target.contains("\n")||target.contains("\r")
                    ||target.indexOf('"')>=0||target.indexOf('\\')>=0
                    ||!(target.toLowerCase(Locale.ROOT).endsWith(".exe")||target.toLowerCase(Locale.ROOT).endsWith(".msi")))throw new IOException("Invalid program path");
            if(driveC && !f.isFile() && rel.matches("windows/system32/[a-zA-Z0-9_]+\\.exe"))
                restoreUtility(a,c,f);
            if(!f.isFile())throw new IOException("Missing program: "+f.getName());
            String name=f.getName().substring(0,f.getName().length()-4);
            File folder=new File(a.getFilesDir(),"QuickLaunch");
            Files.createDirectories(folder.toPath());
            File link=new File(folder,(name.length()>90?UUID.nameUUIDFromBytes(target.getBytes(StandardCharsets.UTF_8)).toString():name)+".desktop");
            String command=StringUtils.escapeFileDOSPath((driveC?"C:\\":"D:\\")+rel.replace('/','\\'));
            String content="[Desktop Entry]\nType=Application\nName="+name+"\nExec=wine "+command+"\n[Extra Data]\ncontainer_id="+c.id+"\n";
            if(target.equals("The Powder Toy/Powder.exe"))content+="screenSize=672x480\n";
            else if(target.equals("Bench/Orbit.exe") || target.equals("Bench/D3D11.exe"))content+="screenSize=864x512\n";
            if(target.equals("Puzzles/Fifteen.exe") || target.equals("Puzzles/Mines.exe") ||
                    target.equals("C:/windows/system32/notepad.exe") || target.equals("C:/windows/system32/winefile.exe") ||
                    target.equals("C:/windows/system32/taskmgr.exe") ||
                    target.toLowerCase(Locale.ROOT).matches(".*/(7zfm|notepad\\+\\+)\\.exe"))content+="deck2d=1\n";
            if(box)content+="deckDirect=1\n";
            Files.write(link.toPath(),content.getBytes(StandardCharsets.UTF_8));
            intent.putExtra("shortcut_path",link.getAbsolutePath()).putExtra("shortcut_name",name);
        }
        a.runOnUiThread(()->{
            busy.set(false);
            if(page.openCancelled()){page.cancelledOpenFinished();return;}
            if(!page.isResumed()){page.cancelOpen();return;}
            if(!matches(c,useBox(a))){page.cancelOpen();page.status("Workspace changed. Open the program again.");return;}
            intent.putExtra("deckShell",page.shellActive()).putExtra("deckTarget",target==null?"":target);
            Log.i("WinDeck","Launching "+(target==null?"desktop":target)+" desktop preset "+c.getScreenSize()+" "+c.getDXWrapper()
                    +" workspace="+c.id+" runtime="+c.getWineVersion()+" translator="+(box?"Box64":"FEXCore"));
            settings.edit().putBoolean("pending",true).apply();
            page.phase("Starting Windows…");
            page.offerDesktop(intent,()->{
                if(!page.isResumed()||page.openCancelled()||a.isFinishing()||a.isDestroyed()){
                    settings.edit().putBoolean("pending",false).apply();
                    if(page.openCancelled())page.cancelledOpenFinished();else page.cancelOpen();
                    return;
                }
                Log.i("DeskStartup","activity t="+android.os.SystemClock.elapsedRealtime());
                a.startActivity(intent);
                if(page.shellActive())a.overridePendingTransition(0,0);
            });
        });
    }
    // A minimal prefix can omit Wine's own utilities. Restore only the
    // requested system32 executable from this exact runtime, never another
    // workspace or ABI. Normal installs have already populated this folder.
    private static void restoreUtility(Context context,Container container,File exe)throws IOException {
        ContentsManager contents=new ContentsManager(context);
        contents.syncContents();
        String version=container.getWineVersion();
        ContentProfile runtime=WineInfo.findInstalledRuntimeProfile(contents,version);
        if(runtime==null||runtime.wineLibPath==null)return;
        File library=ContentsManager.getSourceFile(context,runtime,runtime.wineLibPath);
        String module=BOX_WINE.equalsIgnoreCase(version)?"x86_64-windows":"aarch64-windows";
        File source=new File(WineRuntimeLayout.modules(library,module),exe.getName());
        if(!source.isFile()||source.length()==0||Files.isSymbolicLink(source.toPath()))return;
        Files.createDirectories(exe.getParentFile().toPath());
        Files.copy(source.toPath(),exe.toPath());
    }
}

