package com.winlator.cmod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Desktop-owned associations. This class has no Android UI, Wine, WebView,
 * process or VM dependency. Each adapter contributes a set of actions for
 * one file. No adapter is a fallback for, or the parent of, any other.
 */
final class DeskRuntimeRegistry {
    enum Platform { DESKTOP, ANDROID, IOS, LINUX, MACOS, WINDOWS }
    enum Action {
        DETAILS(Platform.DESKTOP,"Properties","app"),
        FOLDER(Platform.DESKTOP,"Open folder","folder"),
        LINK(Platform.DESKTOP,"Open shortcut","folder"),
        MEDIA(Platform.DESKTOP,"Media viewer","music"),
        TEXT(Platform.DESKTOP,"Text Editor","notepad"),
        EXTRACT(Platform.DESKTOP,"Extract all","archive"),
        ANDROID_PACKAGE(Platform.ANDROID,"Install Android app","android"),
        ANDROID_ENTRY(Platform.ANDROID,"Android app","android"),
        IOS_ENTRY(Platform.IOS,"iOS program","app"),
        MAC_ENTRY(Platform.MACOS,"macOS program","monitor"),
        LINUX_ENTRY(Platform.LINUX,"Linux program","run"),
        IOS_APP(Platform.IOS,"iOS application","app"),
        MAC_APP(Platform.MACOS,"macOS application","app"),
        TABLE_DESK(Platform.MACOS,"Table Desk","documents"),
        QUERY_DESK(Platform.MACOS,"Query Desk","documents"),
        POCKET_NOTES(Platform.MACOS,"Pocket Notes","notepad"),
        TABKIT(Platform.MACOS,"TabKit","notepad"),
        LINUX_INFO(Platform.LINUX,"Linux package inspector","run"),
        LINUX_TEXT(Platform.LINUX,"Linux Tools","run"),
        LITE(Platform.LINUX,"Lite Editor","notepad"),
        LITE_XL(Platform.LINUX,"Lite XL","notepad"),
        WORD_COUNT(Platform.LINUX,"Word Count","documents"),
        WINDOWS(Platform.WINDOWS,"Windows application","monitor");
        final Platform platform;
        final String title,icon;
        Action(Platform p,String t,String i){platform=p;title=t;icon=i;}
    }
    /** Launch descriptors contain no command, URL, arguments or filesystem destination.
     * A renamed copy must match both a registered program and its platform extension. */
    enum Program {
        LITE("Lite Editor",Platform.LINUX,"linuxlite"),
        LITE_XL("Lite XL",Platform.LINUX,"linuxxl"),
        LINUX_TOOLS("Linux Tools",Platform.LINUX,"linuxapps"),
        LINUX_TOUCH("Linux Touch",Platform.LINUX,"linuxtouch"),
        INK_PAD("Ink pad",Platform.LINUX,"linuxink"),
        LBREAKOUT_HD("LBreakoutHD",Platform.LINUX,"linuxbreakout"),
        BASIC("Basic",Platform.IOS,"Basic"),
        PRESSURE("Pressure",Platform.IOS,"Pressure"),
        TEMPERATURE("Temperature",Platform.IOS,"Temperature"),
        TIP("Tip",Platform.IOS,"Tip"),
        HYDRATE_MATE("HydrateMate",Platform.IOS,"HydrateMate"),
        TABLE("Table Desk",Platform.MACOS,"TableDesk.app"),
        QUERY("Query Desk",Platform.MACOS,"QueryDesk.app"),
        TALLY("Tally",Platform.MACOS,"Tally.app"),
        POCKET_NOTES("Pocket Notes",Platform.MACOS,"PocketNotes.app"),
        TABKIT("TabKit",Platform.MACOS,"TabKit.app");
        final Platform platform;
        final String title,id,group,suffix;
        Program(String title,Platform platform,String id){
            this.title=title;this.platform=platform;this.id=id;
            switch(platform){
                case LINUX:group="Linux";suffix=".lexe";break;
                case IOS:group="iOS";suffix=".iosexe";break;
                case MACOS:group="macOS";suffix=".macexe";break;
                default:throw new IllegalArgumentException("Missing desktop entry format");
            }
        }
        String descriptor(){return "{\"version\":1,\"kind\":\""+group+"\",\"program\":\""+name()+"\"}";}
        static Program match(String name,String source){
            if(name==null||source==null)return null;
            for(Program p:values())if(name.toLowerCase(Locale.ROOT).endsWith(p.suffix)&&p.descriptor().equals(source))return p;
            return null;
        }
    }
    enum Kind { OTHER, ELF, DEB, MACH, PE, ZIP, OLE, GZIP, SQLITE }
    static final class FileType {
        final String name,ext;
        final Kind kind;
        final boolean folder,iosBundle,macBundle,local;
        final long size;
        FileType(String basename,boolean folder,boolean local,long size,Kind kind,boolean ios,boolean mac){
            this.name=basename.toLowerCase(Locale.ROOT);
            this.folder=folder;this.local=local;this.size=size;this.kind=kind;
            ext=extension(name);iosBundle=ios;macBundle=mac;
        }
    }
    static final class Choice {
        final List<Action> actions;
        final String group,warning;
        Choice(List<Action> actions,String group,String warning){
            this.actions=Collections.unmodifiableList(actions);
            this.group=group;this.warning=warning;
        }
        Action selected(String saved){
            if(actions.size()==1)return actions.get(0);
            for(Action action:actions)if(action.name().equals(saved))return action;
            return null;
        }
    }
    interface Adapter { void offer(FileType f,List<Action> out); }
    private static Set<String> types(String ext){return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(ext.split(" "))));}
    private static final Set<String> ANDROID=types("apk xapk apks apkm apkx");
    private static final Set<String> LINUX=types("deb elf appimage rpm flatpak snap");
    private static final Set<String> MAC=types("macho mach-o dmg pkg mpkg");
    private static final Set<String> WINDOWS=types("exe msi msix msixbundle appx appxbundle");
    private static final Set<String> MEDIA=types("jpeg jpg png webp bmp gif heic heif avif mp3 m4a aac wav ogg flac opus");
    static final int DATABASE_LIMIT=512*1024;
    static boolean databaseName(String name){return DATABASE.contains(extension(name));}
    private static final Set<String> DATABASE=types("db sqlite sqlite3");
    private static final Set<String> TEXT=types("sql txt ini conf log cfg json xml md csv bat cmd js html css yaml yml reg nfo");
    private static final Set<String> DOCUMENT=types("txt md log csv json sql");
    private static final Set<String> ARCHIVES=types("zip rar 7z tar tgz gz bz2 tbz tbz2 txz xz zst lz4 tarball iso");
    private static final Set<String> OTHER_DOWNLOAD=types("ipa qoi aab ar bin run jar whl flatpakref flatpakrepo exe64 wasm img vhd vhdx qcow2 torrent");
    static String extension(String name){
        int dot=name.lastIndexOf('.');
        return dot<=0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);
    }
    /** Should the browser offer Save on a plain, top-level navigation?
     * Response attachments are accepted regardless of extension. */
    static boolean directDownload(String name){
        if(name==null)return false;
        String ext=extension(name);
        return ANDROID.contains(ext)||LINUX.contains(ext)||MAC.contains(ext)||WINDOWS.contains(ext)
                ||ARCHIVES.contains(ext)||DATABASE.contains(ext)||"sql".equals(ext)||OTHER_DOWNLOAD.contains(ext)
                ||"jpeg".equals(ext)||"jpg".equals(ext)||"png".equals(ext)||"webp".equals(ext)
                ||"mp3".equals(ext)||"flac".equals(ext)||"ogg".equals(ext)||"wav".equals(ext);
    }
    static String groupForName(String basename){
        String n=basename.toLowerCase(Locale.ROOT),e=extension(n);
        if(ANDROID.contains(e)||e.equals("aexe"))return "Android";
        if(LINUX.contains(e)||e.equals("lexe"))return "Linux";
        if(MAC.contains(e)||n.endsWith(".app.zip")||e.equals("macexe"))return "macOS";
        if(e.equals("ipa")||e.equals("iosexe"))return "iOS";
        if(WINDOWS.contains(e))return "Windows";
        return "Desktop";
    }
    static Kind sniff(byte[] b,int length){
        if(b==null||length<2||length>b.length)return Kind.OTHER;
        int hi=(b[0]&255)<<8|(b[1]&255);
        if(hi==0x4d5a)return Kind.PE;
        if(hi==0x1f8b)return Kind.GZIP;
        if(length<4)return Kind.OTHER;
        int word=(hi<<16)|((b[2]&255)<<8)|(b[3]&255);
        switch(word){
            case 0x7f454c46:return Kind.ELF;
            case 0x504b0304:case 0x504b0506:case 0x504b0708:return Kind.ZIP;
            case 0xd0cf11e0:return Kind.OLE;
            case 0xfeedface:case 0xcefaedfe:case 0xfeedfacf:case 0xcffaedfe:
            case 0xcafebabe:case 0xbebafeca:case 0xcafebabf:case 0xbfbafeca:return Kind.MACH;
            case 0x53514c69: {
                String magic="SQLite format 3\0";
                // Matching v2 flags identify a WAL database, not permission to read its log.
                if(length<20||b[18]!=b[19]||(b[18]!=1&&b[18]!=2))return Kind.OTHER;
                for(int i=4;i<magic.length();i++)if(b[i]!=(byte)magic.charAt(i))return Kind.OTHER;
                int page=(b[16]&255)*256+(b[17]&255);
                return page==1||page>=512&&(page&(page-1))==0?Kind.SQLITE:Kind.OTHER;
            }
            case 0x213c6172:
                String header="!<arch>\ndebian-binary";
                if(length<header.length())return Kind.OTHER;
                for(int i=4;i<header.length();i++)if(b[i]!=(byte)header.charAt(i))return Kind.OTHER;
                return Kind.DEB;
            default:return Kind.OTHER;
        }
    }
    private static void desktop(FileType f,List<Action> actions){
        if(f.folder){
            if(!f.iosBundle&&!f.macBundle)actions.add(Action.FOLDER);
            return;
        }
        if(f.ext.equals("wdl"))actions.add(Action.LINK);
        if(MEDIA.contains(f.ext))actions.add(Action.MEDIA);
        if(f.size<=1048576&&(TEXT.contains(f.ext)||f.name.startsWith("readme")||f.name.startsWith("license")))actions.add(Action.TEXT);
        if(f.ext.equals("zip")&&!f.name.endsWith(".app.zip"))actions.add(Action.EXTRACT);
    }
    private static void android(FileType f,List<Action> actions){
        if(f.folder)return;
        if(ANDROID.contains(f.ext)&&f.kind==Kind.ZIP)actions.add(Action.ANDROID_PACKAGE);
        if(f.ext.equals("aexe"))actions.add(Action.ANDROID_ENTRY);
    }
    private static void ios(FileType f,List<Action> actions){
        if(!f.folder&&f.ext.equals("iosexe"))actions.add(Action.IOS_ENTRY);
        if(f.folder?f.iosBundle:f.ext.equals("ipa")&&f.kind==Kind.ZIP||f.ext.equals("qoi"))actions.add(Action.IOS_APP);
    }
    private static void mac(FileType f,List<Action> actions){
        if(!f.folder&&f.ext.equals("macexe"))actions.add(Action.MAC_ENTRY);
        if(f.folder?f.macBundle:f.name.endsWith(".app.zip")&&f.kind==Kind.ZIP||
                f.kind==Kind.MACH&&(f.ext.equals("macho")||f.ext.equals("mach-o")))actions.add(Action.MAC_APP);
        if(!f.folder&&f.kind==Kind.SQLITE&&DATABASE.contains(f.ext)&&f.size>=512&&f.size<=DATABASE_LIMIT)
            actions.add(Action.TABLE_DESK);
        if(!f.folder&&f.ext.equals("json")&&f.size<=8192)actions.add(Action.QUERY_DESK);
        if(!f.folder&&DOCUMENT.contains(f.ext)&&f.size<=8192){
            actions.add(Action.POCKET_NOTES);actions.add(Action.TABKIT);
        }
    }
    private static void linux(FileType f,List<Action> actions){
        if(!f.folder&&f.ext.equals("lexe"))actions.add(Action.LINUX_ENTRY);
        if(f.folder)return;
        if(f.kind==Kind.DEB||f.kind==Kind.ELF||f.kind==Kind.GZIP&&f.ext.equals("apk"))actions.add(Action.LINUX_INFO);
        if(DOCUMENT.contains(f.ext)){
            if(f.local&&f.size<=65536)actions.add(Action.LITE);
            if(f.local&&f.size<=32768)actions.add(Action.LITE_XL);
            if(f.size<=16384)actions.add(Action.LINUX_TEXT);
            if(f.size<=8192)actions.add(Action.WORD_COUNT);
        }
    }
    private static void windows(FileType f,List<Action> actions){
        if(f.folder)return;
        if(f.ext.equals("exe")&&f.kind==Kind.PE||f.ext.equals("msi")&&f.kind==Kind.OLE)actions.add(Action.WINDOWS);
    }
    static final List<Adapter> ADAPTERS=Collections.unmodifiableList(Arrays.asList(
            DeskRuntimeRegistry::desktop,DeskRuntimeRegistry::android,DeskRuntimeRegistry::ios,
            DeskRuntimeRegistry::linux,DeskRuntimeRegistry::mac,DeskRuntimeRegistry::windows));
    static Choice resolve(FileType file){return resolve(file,ADAPTERS);}
    static Choice resolve(FileType f,List<Adapter> adapters){
        List<Action> list=new ArrayList<>();
        for(Adapter adapter:adapters)adapter.offer(f,list);
        // Sorting affects presentation only. A second match always needs a user choice.
        Collections.sort(list,(x,y)->x.title.compareToIgnoreCase(y.title));
        String reason="";
        if(list.isEmpty()){
            if(ANDROID.contains(f.ext)||f.ext.equals("exe")||f.ext.equals("msi")||f.ext.equals("ipa")
                    ||f.ext.equals("deb")||f.ext.equals("elf")||f.ext.equals("appimage"))
                reason="The contents do not match the file type. Check the download before opening it.";
            else if(DATABASE.contains(f.ext))
                reason="Table Desk opens closed, standalone SQLite databases up to 512 KiB. Use a copy without a journal or WAL.";
            else if(directDownload(f.name))
                reason="This format can be saved and moved. No compatible handler is installed.";
            list.add(Action.DETAILS);
        }
        String group=f.ext.isEmpty()||f.ext.length()>24?"":(f.folder?"folder.":"file.")+f.ext+"."+f.kind;
        return new Choice(list,group,reason);
    }
    private DeskRuntimeRegistry(){}
}

