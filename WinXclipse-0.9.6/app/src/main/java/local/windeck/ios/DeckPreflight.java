// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import static local.windeck.ios.MachImage.*;

/** Worker-thread, offline, non-executing inspection. A pending selection owns an immutable
 * reviewed file snapshot. Nothing reopens caller paths when the person confirms the selection. */
public final class DeckPreflight implements AutoCloseable {
    public enum Status { UNSUPPORTED, UNREVIEWED, AWAITING_SELECTION }
    public final Status status;
    public final String reason,name,bundleId,profile,plistSha256,executableSha256,selectionId;
    public final int executableBytes;
    public final String storyboardSha256;
    /** Available on reviewed inputs so a host can choose a window before launching. */
    public final int width,height;
    private DeckBundle pending;
    private DeckPreflight(String error) {
        status=Status.UNSUPPORTED;reason=error;
        name=bundleId=profile=plistSha256=executableSha256=selectionId=storyboardSha256="";executableBytes=width=height=0;
    }
    private DeckPreflight(DeckBundle.Parts p,DeckBundle bundle,String kind,boolean approved) {
        status=approved?Status.AWAITING_SELECTION:Status.UNREVIEWED;
        reason=approved?"REVIEWED_PAIR":"NO_REVIEW";
        name=bundle.name;bundleId=bundle.bundleId;profile=kind;
        plistSha256=DeckBundle.digest(p.info);executableSha256=bundle.executableSha256;
        executableBytes=p.code.length;
        storyboardSha256=p.story==null?"":DeckBundle.digest(p.story);
        width=approved?bundle.width():0;height=approved?bundle.height():0;
        selectionId=approved?DeckBundle.digest((plistSha256+" "+executableSha256).getBytes(StandardCharsets.US_ASCII)):"";
        pending=approved?bundle:null;
    }
    public static DeckPreflight inspectIpa(byte[] bytes,DeckCatalog policy) {
        try {
            require(bytes!=null && bytes.length>=22 && bytes.length<=DeckBundle.MAX_IPA_BYTES,"IPA_SIZE");
            return inspect(IpaReader.parse(bytes.clone(),true),policy);
        } catch(IllegalArgumentException e){return new DeckPreflight(e.getMessage());}
    }
    public static DeckPreflight readIpa(InputStream in,DeckCatalog policy) throws IOException {
        require(in!=null,"IPA_STREAM");
        byte[] bytes;
        try { bytes=DeckBundle.bounded(in,DeckBundle.MAX_IPA_BYTES); }
        catch(IllegalArgumentException e){return new DeckPreflight("READ_LIMIT");}
        return inspectIpa(bytes,policy);
    }
    /** Use an app-private, quiescent staging directory. I/O failures abort inspection. */
    public static DeckPreflight inspectApp(Path directory,DeckCatalog policy) throws IOException {
        try {return inspect(DeckBundle.parts(directory,true),policy);}
        catch(IllegalArgumentException e) {return new DeckPreflight(e.getMessage());}
    }
    private static DeckPreflight inspect(DeckBundle.Parts p,DeckCatalog policy) {
        if(DeckBundle.known(p.stem))return new DeckPreflight(p,p.legacy(),"LEGACY",true);
        if(p.story!=null)return story(p,policy==null?DeckCatalog.EMPTY:policy);
        Map<String,String> fields=identity(p);
        String id=fields.get("CFBundleIdentifier");
        String info=DeckBundle.digest(p.info),code=DeckBundle.digest(p.code);
        if(ProgramProfile.PLIST.equals(info)||ProgramProfile.CODE.equals(code)){
            require(ProgramProfile.PLIST.equals(info)&&ProgramProfile.CODE.equals(code),"PAIR_MISMATCH");
            boolean approved=(policy==null?DeckCatalog.EMPTY:policy).reviewed(info,code);
            MachImage program=new MachImage(p.code,2,true);
            new Imports(program);
            new ObjCTypes(program);
            require("13.0".equals(fields.get("MinimumOSVersion")),"PLIST_PLATFORM");
            return new DeckPreflight(p,new DeckBundle(p,id,false),"PROGRAM_UI_1",approved);
        }
        MachImage image=new MachImage(p.code);
        new Imports(image);
        require(!image.storyProfile,"APP_LAYOUT_REQUIRED");
        if(image.resourceProfile)ImageReader.validate(image);
        else new ControlViews(image);
        require((image.resourceProfile?"14.0":"10.0").equals(fields.get("MinimumOSVersion")),"PLIST_PLATFORM");
        boolean approved=(policy==null?DeckCatalog.EMPTY:policy).reviewed(DeckBundle.digest(p.info),DeckBundle.digest(p.code));
        return new DeckPreflight(p,new DeckBundle(p,id,image.resourceProfile),image.resourceProfile?"IMAGE_READER_1":"UI_CONTROL_1",approved);
    }
    private static DeckPreflight story(DeckBundle.Parts p,DeckCatalog policy) {
        BinaryPlist plist=new BinaryPlist(p.info);
        Map<String,String> fields=plist.fields();
        boolean modern=plist.sceneDelegate!=null;
        validate(p,fields);
        require(fields.size()==13 && "Main".equals(fields.get(modern?"UIApplicationSceneManifest":"UIMainStoryboardFile"))
                && fields.containsKey("UIMainStoryboardFile")!=modern &&
                fields.containsKey("MinimumOSVersion") &&
                fields.containsKey("WinDeckComponentLicense") && fields.containsKey("WinDeckComponentSource"),"APP_PLIST");
        require(DeckBundle.digest(p.story).equals(fields.get("WinDeckStoryboardSHA256")),"APP_LAYOUT_HASH");
        MachImage image=new MachImage(p.code);
        new Imports(image);
        ObjCTypes types=new ObjCTypes(image);
        require((image.minimum==IOS_SCENE)==modern && (modern?"16.4":image.chains==0?"14.0":"16.0").equals(fields.get("MinimumOSVersion")),"PLIST_PLATFORM");
        boolean approved=policy.reviewed(DeckBundle.digest(p.info),DeckBundle.digest(p.code));
        // XML is parsed only after authenticating the exact plist, executable and layout.
        StoryLayout layout=approved?new StoryLayout(p.story,types,plist.sceneName,plist.sceneDelegate):null;
        return new DeckPreflight(p,new DeckBundle(p,fields.get("CFBundleIdentifier"),false,layout),modern?"SCENE_1":"STORYBOARD_1",approved);
    }
    // Strict LF-only plistlib string dictionary subset. No XML parser, DTD access, entities or binary plist.
    private static Map<String,String> identity(DeckBundle.Parts p) {
        for(byte b:p.info)require(b==10 || b==9 || (b>=32 && b<=126),"PLIST_ASCII");
        String s=new String(p.info,StandardCharsets.US_ASCII);
        String header="<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"+
            "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"+
            "<plist version=\"1.0\">\n<dict>\n",tail="</dict>\n</plist>\n";
        require(s.startsWith(header) && s.endsWith(tail) && !s.contains("&"),"PLIST_PROFILE");
        String open="\t<key>",sep="</key>\n\t<string>",end="</string>\n";
        Map<String,String> map=new HashMap<>();
        int at=header.length(),limit=s.length()-tail.length();
        while(at<limit) {
            require(s.startsWith(open,at) && map.size()<12,"PLIST_FIELDS");
            int a=at+open.length(),b=s.indexOf(sep,a);
            require(b>a && b-a<=40,"PLIST_KEY");
            String key=s.substring(a,b);
            switch(key) {
                case "CFBundleExecutable":case "CFBundleName":case "CFBundleDisplayName":
                case "CFBundleIdentifier":case "CFBundlePackageType":case "CFBundleInfoDictionaryVersion":
                case "CFBundleShortVersionString":case "CFBundleVersion":case "MinimumOSVersion":
                case "WinDeckComponentLicense":case "WinDeckComponentSource":break;
                default:throw fault("PLIST_KEY");
            }
            int c=b+sep.length(),d=s.indexOf(end,c);
            require(d>c && d-c<=2048,"PLIST_VALUE");
            String value=s.substring(c,d);
            require(!value.contains("<") && !value.contains(">") && map.put(key,value)==null,"PLIST_VALUE");
            at=d+end.length();
        }
        require(at==limit,"PLIST_ID");
        validate(p,map);
        return map;
    }
    private static void validate(DeckBundle.Parts p,Map<String,String> map) {
        String id=map.get("CFBundleIdentifier");
        require(p.stem.equals(map.get("CFBundleExecutable")) && p.stem.equals(map.get("CFBundleName"))
            && p.stem.equals(map.get("CFBundleDisplayName")) && "APPL".equals(map.get("CFBundlePackageType"))
            && "6.0".equals(map.get("CFBundleInfoDictionaryVersion")) && map.containsKey("MinimumOSVersion")
            && id!=null && id.length()<=128 && id.matches("[A-Za-z][A-Za-z0-9-]*(\\.[A-Za-z0-9-]+){1,12}")
            && map.getOrDefault("CFBundleVersion","").matches("[0-9]{1,9}")
            && map.getOrDefault("CFBundleShortVersionString","").matches("[0-9]{1,5}(\\.[0-9]{1,5}){0,2}"),"PLIST_ID");
    }
    /** Call only from the positive selection handler with the ID captured by that dialog.
     * This binds content, it cannot authenticate a UI gesture. Any attempt consumes the ticket. */
    public synchronized DeckBundle confirmSelection(String displayedId) {
        DeckBundle selected=pending;pending=null;
        if(selected==null)throw new IllegalStateException("NO_SELECTION");
        require(selectionId.equals(displayedId),"SELECTION_MISMATCH");
        return selected;
    }
    @Override public synchronized void close(){pending=null;}
}
