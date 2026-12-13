package com.winlator.cmod;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Environment;
import androidx.core.content.FileProvider;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A worker-only bridge. Web requests contain logical locations, never Android filenames or URIs. */
final class DeskStorage {
    private static final Object LOCK = new Object();
    private static final int TEXT_LIMIT = 1024 * 1024;
    private static final String LIBRARY = "library", DOWNLOADS = "downloads",
            DOCS = "documents", SHARED = "shared", DESKTOP = "desktop", SYSTEM = "system";
    private static final Pattern USER_FILES = Pattern.compile(
            "(?i)^system/users/(?:xuser|public)/(?:Desktop|Documents|Downloads|Music|Pictures|Videos|Favorites|Saved Games|Contacts|Searches)(?:/.*)?$");
    private static final Pattern RESERVED_C = Pattern.compile(
            "(?i)^(?:windows(?:\\.old)?|winnt|system32|syswow64|program files(?: \\([^)]*\\))?|programdata|users|documents and settings|perflogs|recovery|boot|bootmgr|system volume information|windowsapps|recycler|autoexec\\.bat|config\\.sys)$");
    private static final long LAUNCH_LIMIT = 12L << 30;
    private static final String PROGRAMS = SYSTEM + "/Programs";
    private static final String SHARED_PROGRAMS = LIBRARY + "/Programs";
    private static final String ANDROID_GROUP = " [Android]";
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern LAUNCH_NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} _.+()\\[\\]-]+");
    private static final Pattern TOKEN = Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private final Activity owner;
    private final SharedPreferences recycle;
    private final SharedPreferences systemFiles, openModes;
    // Scope the lookup to one serialized request. Never cache a selected C: across engine changes.
    private File driveC;
    private String workspace;
    private boolean checkedC;

    DeskStorage(Activity activity) {
        owner = activity;
        openModes = activity.getSharedPreferences("desk_open_modes", Context.MODE_PRIVATE);
        recycle = activity.getSharedPreferences("desk_recycle", Context.MODE_PRIVATE);
        systemFiles = activity.getSharedPreferences("desk_c_user_files", Context.MODE_PRIVATE);
    }

    private static final class Problem extends IOException {
        final String code;
        Problem(String code, String message) { super(message); this.code = code; }
    }

    private boolean allowed(String permission) {
        return owner.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean granted() {
        return allowed(Manifest.permission.READ_EXTERNAL_STORAGE);
    }
    private boolean sharedWrite() {
        return granted() && allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE);
    }
    private JSONObject result() throws JSONException {
        return new JSONObject().put("ok", true).put("granted", granted()).put("canWriteShared", sharedWrite());
    }
    private JSONObject error(String code, String message) {
        try {
            return result().put("ok", false).put("error", code).put("message", message);
        } catch (JSONException impossible) { return new JSONObject(); }
    }

    JSONObject handle(JSONObject request) {
        if (request == null) return error("invalid", "Missing file request.");
        JSONObject answer = handleLocked(request);
        try {
            if (request.has("requestId")) answer.put("requestId", request.get("requestId"));
        } catch (JSONException ignored) { }
        return answer;
    }

    private JSONObject handleLocked(JSONObject request) {
        synchronized (LOCK) {
            resetWorkspace();
            try {
                return execute(request);
            } catch (Problem e) {
                return error(e.code, e.getMessage());
            } catch (AccessDeniedException | SecurityException e) {
                return error("permission", "Android denied access to this location.");
            } catch (FileAlreadyExistsException e) {
                return error("exists", "A file or folder with that name already exists.");
            } catch (NoSuchFileException e) {
                return error("missing", "The file or folder no longer exists.");
            } catch (JSONException | IllegalArgumentException e) {
                return error("invalid", "Check the filename and location.");
            } catch (IOException | DirectoryIteratorException | UnsupportedOperationException e) {
                return error("io", "The operation could not be completed. Check access and free space.");
            }
        }
    }

    private static String rootId(String path) {
        int i = path.indexOf('/');
        return i < 0 ? path : path.substring(0, i);
    }
    private static String parent(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }
    private static String leaf(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static boolean external(String path) {
        return SHARED.equals(rootId(path)) || DOCS.equals(rootId(path));
    }
    private boolean storageRoot(String path) {
        if (parent(path).isEmpty() || "library/Desktop".equals(path)) return true;
        // An unrelated user directory at this address can coexist with legacy
        // downloads. Protect the alias only when it really is our download root.
        return "library/Downloads".equals(path) &&
                Files.isDirectory(new File(DeskWorkspace.library(owner), "Downloads").toPath(), NOFOLLOW_LINKS) &&
                !Files.exists(new File(owner.getFilesDir(), "BrowserDownloads").toPath(), NOFOLLOW_LINKS);
    }
    private static String label(String id) {
        switch (id) {
            case SYSTEM: return "Windows (C:)";
            case DESKTOP: return "Desktop";
            case LIBRARY: return "WinDeck Library (D:)";
            case DOWNLOADS: return "WinDeck Downloads";
            case DOCS: return "WinDeck Documents";
            case SHARED: return "Internal shared storage";
            default: return leaf(id);
        }
    }
    private static Problem invalid() {
        return new Problem("invalid", "This location is unavailable in WinDeck.");
    }

    /**
     * Keep IE and Explorer on one real directory so an installer sees its
     * adjacent CAB, DLL and data files. Never merge two pre-existing trees.
     * On older installs a same-filesystem rename retains every file and
     * logical downloads/... shortcut. Do not wait for large LOCK-held copies
     * on the browser UI thread, only serialize root selection and migration.
     */
    static synchronized File downloads(Activity activity) throws IOException {
        File files = activity.getFilesDir().getCanonicalFile();
        File library = DeskWorkspace.library(files);
        File legacy = new File(files, "BrowserDownloads");
        File target = new File(library, "Downloads");
        if (Files.notExists(library.toPath(), NOFOLLOW_LINKS)) library.mkdir();
        requireDirectory(library);
        boolean old = !Files.notExists(legacy.toPath(), NOFOLLOW_LINKS);
        if (old) requireDirectory(legacy);
        if (Files.notExists(target.toPath(), NOFOLLOW_LINKS)) {
            // Avoid introducing two names that resolve to one Windows path.
            boolean reserved = false;
            try (DirectoryStream<Path> children = Files.newDirectoryStream(library.toPath())) {
                for (Path p : children) if (p.getFileName().toString().equalsIgnoreCase("Downloads")) {
                    reserved = true;
                    break;
                }
            }
            if (!reserved) {
                try {
                    // No REPLACE_EXISTING or ATOMIC_MOVE: both can replace an
                    // existing destination. Both parents are on app storage.
                    if (old) Files.move(legacy.toPath(), target.toPath());
                    else Files.createDirectory(target.toPath());
                    return requireDirectory(target);
                } catch (IOException unavailable) {
                    // A competing creator or a failed rename leaves legacy
                    // downloads authoritative. Do not copy or delete entries.
                    if (old) return requireDirectory(legacy);
                }
            }
        } else if (!old && Files.isDirectory(target.toPath(), NOFOLLOW_LINKS)) {
            return requireDirectory(target);
        }
        if (!old) Files.createDirectory(legacy.toPath());
        return requireDirectory(legacy);
    }

    private static File requireDirectory(File dir) throws IOException {
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) || !dir.equals(dir.getCanonicalFile()))
            throw new Problem("offline", "Downloads storage is unavailable.");
        return dir;
    }

    private File root(String id) throws IOException {
        File dir;
        switch (id) {
            case SYSTEM: return systemRoot();
            case DESKTOP: dir = new File(root(LIBRARY), "Desktop"); break;
            case LIBRARY: dir = DeskWorkspace.library(owner); break;
            case DOWNLOADS: return downloads(owner);
            case DOCS: dir = owner.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS); break;
            case SHARED:
                if (!granted()) throw new Problem("permission", "Allow storage access to browse device files.");
                dir = Environment.getExternalStorageDirectory();
                break;
            default: throw invalid();
        }
        if (dir == null) throw new Problem("offline", "This storage location is unavailable.");
        if (LIBRARY.equals(id) && !Files.exists(dir.toPath(), NOFOLLOW_LINKS))
            dir.mkdir();
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS))
            throw new Problem("offline", "This folder is unavailable.");
        File canonical = dir.getCanonicalFile();
        if (LIBRARY.equals(id)) {
            // Also create the Desktop on direct D: visits, before the first roots request.
            File desktop = new File(canonical, "Desktop");
            if (!Files.exists(desktop.toPath(), NOFOLLOW_LINKS)) desktop.mkdir();
        }
        return canonical;
    }

    private void resetWorkspace() {
        driveC = null;
        workspace = null;
        checkedC = false;
    }

    private static File realDirectory(File parent, String name) throws IOException {
        File directory = new File(parent, name);
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) || !directory.equals(directory.getCanonicalFile()))
            throw new Problem("offline", "The Windows workspace is not available yet.");
        return directory;
    }

    /** Host-only, resolved at each attach and again before a transfer. Never crosses the JS boundary. */
    File shareRoot(boolean windows) throws IOException {
        synchronized(LOCK){
            resetWorkspace();
            if(!windows)return writableFolder(LIBRARY);
            File c=systemRoot();
            writableFolder("system/users/xuser/Documents");
            return c;
        }
    }

    private File systemRoot() throws IOException {
        if (driveC != null) return driveC;
        if (checkedC) throw new Problem("offline", "Open a Windows program first to create the C: drive.");
        checkedC = true;
        File files = owner.getFilesDir().getCanonicalFile();
        File home = realDirectory(realDirectory(files, "imagefs"), "home");
        // ContainerManager reads workspace metadata. Reject linked workspaces before that scan.
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(home.toPath(), "xuser-*")) {
            for (Path p : folders) {
                if (Files.isSymbolicLink(p) || Files.isSymbolicLink(p.resolve(".container")) ||
                        Files.isSymbolicLink(p.resolve(".container.bak")) || Files.isSymbolicLink(p.resolve(".wine")))
                    throw invalid();
            }
        }
        Container selected = DeckEngine.existing(owner, new ContainerManager(owner));
        if (selected == null || selected.getRootDir() == null)
            throw new Problem("offline", "Open a Windows program first to create the C: drive.");
        File container = realDirectory(home, "xuser-" + selected.id);
        if (!container.equals(selected.getRootDir().getCanonicalFile())) throw invalid();
        File c = realDirectory(realDirectory(container, ".wine"), "drive_c");
        workspace = selected.id + ":" + localIdentity(c) + ":";
        driveC = c;
        return c;
    }

    private static Problem protectedC() {
        return new Problem("protected", "This part of the Windows workspace is read-only in Explorer.");
    }

    private static String localIdentity(File f) throws IOException {
        Object key = attrs(f).fileKey();
        if (key != null) return key.toString();
        try {
            android.system.StructStat stat = android.system.Os.lstat(f.getPath());
            return stat.st_dev + ":" + stat.st_ino;
        } catch (android.system.ErrnoException e) {
            throw new IOException(e);
        }
    }

    /** Keep system folders and pre-existing C: root entries read-only. Directories created by
     * Explorer are identified by their inode in this particular Wine workspace, not just by name. */
    private boolean writableOnC(String path) {
        if (!SYSTEM.equals(rootId(path))) return true;
        if (workspace == null || driveC == null) return false;
        if (SYSTEM.equals(path) || USER_FILES.matcher(path).matches()) return true;
        String first = rootId(path.substring(SYSTEM.length() + 1));
        if (RESERVED_C.matcher(first).matches()) return false;
        String saved = systemFiles.getString(workspace + first, null);
        if (saved == null) return false;
        try {
            return saved.equals(localIdentity(new File(driveC, first)));
        } catch (IOException | SecurityException unavailable) { return false; }
    }

    private void noteRootItem(String path) {
        if (!SYSTEM.equals(parent(path)) || driveC == null || workspace == null) return;
        String name = leaf(path);
        if (RESERVED_C.matcher(name).matches()) return;
        try {
            String key = localIdentity(new File(driveC, name));
            systemFiles.edit().putString(workspace + name, key).apply();
        } catch (IOException | SecurityException unavailable) {
            systemFiles.edit().remove(workspace + name).apply();
        }
    }

    private static void checkDestination(String directory, String name) throws Problem {
        if (SYSTEM.equals(directory) && RESERVED_C.matcher(newName(name)).matches()) throw protectedC();
    }

    private static boolean visible(String name) {
        return !name.isEmpty() && !name.startsWith(".") && name.indexOf('/') < 0 &&
                name.indexOf('\\') < 0 && name.indexOf(0) < 0 &&
                !name.equalsIgnoreCase("Android") && !name.equalsIgnoreCase("lost+found") &&
                !name.equalsIgnoreCase("System Volume Information");
    }
    private static String newName(String name) throws Problem {
        if (!visible(name) || !name.equals(name.trim()) || name.endsWith(".") ||
                name.getBytes(StandardCharsets.UTF_8).length > 255 ||
                name.matches("(?s).*[\\p{Cntrl}<>:\"|?*].*") ||
                name.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9]) *(\\..*)?"))
            throw new Problem("name", "Choose a valid filename without slashes, hidden prefixes or reserved characters.");
        return name;
    }
    private static BasicFileAttributes attrs(File file) throws IOException {
        BasicFileAttributes a = Files.readAttributes(file.toPath(), BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!a.isRegularFile() && !a.isDirectory()) throw invalid();
        return a;
    }

    /** Check every existing component before descending. A canonicalized link must never become a valid path. */
    private File resolve(String path) throws IOException {
        if (path == null || path.length() > 4096) throw invalid();
        String[] parts = path.split("/", -1);
        if (parts.length > 96) throw invalid();
        File file = root(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            if (!visible(parts[i])) throw invalid();
            file = new File(file, parts[i]);
            if (!attrs(file).isDirectory() && i + 1 < parts.length) throw invalid();
        }
        if (!file.equals(file.getCanonicalFile())) throw invalid();
        return file;
    }
    // Explorer selections are short-lived. Resolve the folder and its identity under one
    // workspace lock. The picker only sends item indices and labels to the desktop.
    private static String noteIdentity(File file) throws IOException {
        String key=file.getPath()+"\n"+localIdentity(file);
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Resolve the folder under the same permission and link checks as a listing. */
    File watchFolder(String route)throws IOException{
        synchronized(LOCK){
            resetWorkspace();
            File selected=resolve(route);
            if(!Files.isDirectory(selected.toPath(),NOFOLLOW_LINKS))throw invalid();
            return selected;
        }
    }

    JSONObject notePage(String location,int first,int count) throws JSONException {
        synchronized (LOCK) {
            resetWorkspace();
            try {
                JSONObject page=list(location,first,count);
                if (!location.isEmpty()) page.put("folderId",noteIdentity(resolve(location)));
                return page;
            } catch (IOException | SecurityException | DirectoryIteratorException e) {
                return error("invalid","This folder is unavailable. Check storage access.");
            }
        }
    }

    OutputStream newNote(String folder,String name) throws IOException {
        return newNote(folder,name,null);
    }

    /** A fresh text document only. Never truncate an existing file, even if another app just created it. */
    OutputStream newNote(String folder, String name,String folderId) throws IOException {
        return newDocument(folder,name,folderId,"txt");
    }

    /** The chooser supplies a single extension from its active document request.
     * Neither a guest path nor a guest-supplied output filename is accepted. */
    OutputStream newDocument(String folder,String name,String folderId,String suffix) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            if(suffix==null||!suffix.matches("txt|csv|sql|json|db|zip|zlib")||
                    !DeskRuntimeRegistry.extension(name).equals(suffix))throw invalid();
            checkDestination(folder, name);
            File parent = writableFolder(folder);
            if (folderId!=null && !noteIdentity(parent).equals(folderId)) throw conflict();
            File dest = unused(parent, name);
            if(suffix.equals("db"))withoutSidecars(dest);
            OutputStream created=Files.newOutputStream(dest.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, NOFOLLOW_LINKS);
            noteRootItem(folder+"/"+name);
            return created;
        }
    }

    // Never import a live journal or try to merge an unknown snapshot. After
    // validation the interpreter only sees bytes; it never receives a path.
    private static void withoutSidecars(File file)throws IOException{
        for(String tail:new String[]{"-wal","-shm","-journal"})
            if(!Files.notExists(file.toPath().resolveSibling(file.getName()+tail),NOFOLLOW_LINKS))throw conflict();
    }

    // Snapshots are read under the same path and revision checks as Explorer.
    // Adjacent journal metadata can veto a choice. It never grants file access.
    static final int TABLE_LOG_LIMIT=1024*1024;
    static boolean logName(String name){
        String value=name.toLowerCase(java.util.Locale.ROOT);
        return value.length()>4&&(value.endsWith(".wal")||value.endsWith("-wal"));
    }
    static boolean archiveName(String name){
        String ext=DeskRuntimeRegistry.extension(name);
        return ext.equals("zip")||ext.equals("zlib");
    }
    static final class TableInput{
        final byte[] bytes;
        final boolean companionRequired;
        TableInput(byte[] bytes,boolean required){this.bytes=bytes;companionRequired=required;}
    }
    private static boolean companion(File file)throws IOException{
        Path p=file.toPath();
        for(String tail:new String[]{"-shm","-journal"})
            if(!Files.notExists(p.resolveSibling(file.getName()+tail),NOFOLLOW_LINKS))throw conflict();
        Path journal=p.resolveSibling(file.getName()+"-wal");
        if(Files.notExists(journal,NOFOLLOW_LINKS))return false;
        if(!Files.isRegularFile(journal,NOFOLLOW_LINKS))throw conflict();
        return true;
    }
    TableInput tableInput(String path,String version,boolean log)throws IOException{
        synchronized(LOCK){
            File file=mediaFile(path);
            String name=file.getName();
            boolean database=DeskRuntimeRegistry.databaseName(name);
            if(log?!logName(name):!database&&!archiveName(name))throw invalid();
            BasicFileAttributes before=attrs(file);
            if(before.size()<(log?32:database?512:8)||
                    before.size()>(log?TABLE_LOG_LIMIT:DeskRuntimeRegistry.DATABASE_LIMIT))throw invalid();
            if(!entryVersion(file,before).equals(version))throw conflict();
            boolean required=database&&companion(file);
            ByteArrayOutputStream copy=new ByteArrayOutputStream((int)before.size());
            digest(file.toPath(),before,copy);
            if(!file.equals(resolve(path))||!entryVersion(file,attrs(file)).equals(version))throw conflict();
            if(database&&required!=companion(file))throw conflict();
            byte[] bytes=copy.toByteArray();
            if(database){
                if(DeskRuntimeRegistry.sniff(bytes,bytes.length)!=DeskRuntimeRegistry.Kind.SQLITE)throw invalid();
                if(required&&bytes[18]!=2)throw conflict();
                int page=(bytes[16]&255)*256+(bytes[17]&255);
                if(bytes.length%(page==1?65536:page)!=0)throw invalid();
            }
            return new TableInput(bytes,required);
        }
    }
    // Existing callers do not possess an explicit WAL grant.
    InputStream databaseSnapshot(String path,String version)throws IOException{
        if(!DeskRuntimeRegistry.databaseName(path))throw invalid();
        TableInput f=tableInput(path,version,false);
        if(f.companionRequired||f.bytes[18]!=1)throw invalid();
        return new java.io.ByteArrayInputStream(f.bytes);
    }

    InputStream openNote(String path,String version) throws IOException {
        synchronized (LOCK) {
            File file=mediaFile(path);
            if (!entryVersion(file,attrs(file)).equals(version)) throw conflict();
            return Files.newInputStream(file.toPath(), NOFOLLOW_LINKS);
        }
    }

    /** A tool cannot replace a document, write outside Downloads, or choose an extension. */
    String saveToolResult(String name, String mime, byte[] bytes) throws IOException {
        if (!("QR.png".equals(name) && "image/png".equals(mime) ||
                "Markdown-source.txt".equals(name) && "text/plain".equals(mime)) ||
                bytes == null || bytes.length == 0 || bytes.length > 1048576) throw invalid();
        synchronized (LOCK) {
            resetWorkspace();
            File parent = writableFolder("downloads");
            String base = name.substring(0, name.lastIndexOf('.')), suffix = name.substring(base.length());
            for (int n = 0; n < 1000; ++n) {
                String next = n == 0 ? name : base + " (" + n + ")" + suffix;
                checkDestination("downloads", next);
                File dest = new File(parent, newName(next));
                // CREATE_NEW does the existence test and open together, including with another writer.
                try (OutputStream out = Files.newOutputStream(dest.toPath(), StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                    out.write(bytes);
                    out.flush();
                    return next;
                } catch (FileAlreadyExistsException occupied) {
                    // Try another name without touching the existing file.
                }
            }
            throw new IOException("Downloads is full.");
        }
    }

    /** Listing versions can differ from editor revisions. Validate the caller's listing version first. */
    private JSONObject linuxText(String path, String version) throws IOException, JSONException {
        File file = mediaFile(path);
        BasicFileAttributes before = attrs(file);
        if (!NOTE_TEXT.matcher(file.getName()).matches() || before.size() > 16 * 1024)
            throw new Problem("large", "Choose a UTF-8 text file up to 16 KiB.");
        if (!entryVersion(file, before).equals(version)) throw conflict();
        Document doc = new Document(file);
        if (!unchanged(before, attrs(resolve(path)))) throw conflict();
        return result().put("text", doc.text);
    }

    private static DeskRuntimeRegistry.Kind signature(File f) throws IOException {
        byte[] b=new byte[32];
        int total=0;
        try(InputStream in=Files.newInputStream(f.toPath(),NOFOLLOW_LINKS)){
            while(total<b.length){
                int n=in.read(b,total,b.length-total);
                if(n<=0)break;
                total+=n;
            }
        }
        return DeskRuntimeRegistry.sniff(b,total);
    }

    /** Recheck the file on a chooser response. Only actions offered for this
     * exact revision may run or become a preference. Never scan the directory
     * or start an engine to discover an association. */
    private JSONObject openPlan(JSONObject request,String path) throws IOException,JSONException {
        File file=resolve(path);
        BasicFileAttributes before=attrs(file);
        String name=file.getName(),version=entryVersion(file,before),asked=request.optString("version","");
        if(!asked.isEmpty()&&!version.equals(asked))throw conflict();
        boolean folder=before.isDirectory();
        int bundle=bundleType(file,folder);
        boolean mac=(bundle&BUNDLE_MAC)!=0,ios=(bundle&BUNDLE_IOS)!=0;
        boolean local=LIBRARY.equals(rootId(path))||DESKTOP.equals(rootId(path))
                ||DOWNLOADS.equals(rootId(path))||DOCS.equals(rootId(path));
        DeskRuntimeRegistry.FileType type=new DeskRuntimeRegistry.FileType(name,folder,local,before.size(),
                folder?DeskRuntimeRegistry.Kind.OTHER:signature(file),ios,mac);
        DeskRuntimeRegistry.Choice plan=DeskRuntimeRegistry.resolve(type);
        String key=request.optString("action","");
        boolean many=plan.actions.size()>1&&!plan.group.isEmpty();
        DeskRuntimeRegistry.Action selected=plan.selected(!key.isEmpty()?key:many?openModes.getString(plan.group,""):"");
        if(!key.isEmpty()&&(asked.isEmpty()||selected==null||!key.equals(selected.name())))throw conflict();
        JSONArray actions=new JSONArray();
        for(DeskRuntimeRegistry.Action action:plan.actions)
            actions.put(new JSONObject().put("key",action.name()).put("name",action.title)
                    .put("platform",action.platform.name()).put("icon",action.icon));
        JSONObject result=result().put("entry",entry(path,file,before,sharedWrite(),bundle))
                .put("handlers",actions).put("remember",many).put("warning",plan.warning)
                .put("selected",selected==null?"":selected.name());
        if(selected==DeskRuntimeRegistry.Action.IOS_ENTRY||selected==DeskRuntimeRegistry.Action.MAC_ENTRY
                ||selected==DeskRuntimeRegistry.Action.LINUX_ENTRY){
            if(before.size()>512)throw invalidLink();
            DeskRuntimeRegistry.Program program=DeskRuntimeRegistry.Program.match(name,new Document(file).text);
            if(program==null||program.platform!=selected.platform)throw new Problem("format","This program entry is damaged or unknown.");
            result.put("program",program.id);
        }
        if(!unchanged(before,attrs(resolve(path)))||!version.equals(entryVersion(file,attrs(file))))throw conflict();
        if(many&&!key.isEmpty()){
            if(request.optBoolean("remember",false))openModes.edit().putString(plan.group,key).apply();
            else if(request.optBoolean("forget",false))openModes.edit().remove(plan.group).apply();
        }
        return result;
    }

    /** Inspect just the selected revision. Parsers are bounded and never install or execute the input. */
    private JSONObject linuxInfo(String path, String version) throws IOException, JSONException {
        File f = mediaFile(path);
        BasicFileAttributes before = attrs(f);
        if (!entryVersion(f, before).equals(version)) throw conflict();
        DeskRuntimeRegistry.Kind kind=signature(f);
        boolean deb=kind==DeskRuntimeRegistry.Kind.DEB;
        if(kind==DeskRuntimeRegistry.Kind.GZIP&&f.getName().toLowerCase(Locale.ROOT).endsWith(".apk")){
            if(!unchanged(before,attrs(resolve(path))))throw conflict();
            return result().put("info","Gzip archive with an .apk extension\n"+before.size()+
                    " bytes\n\nThis may be an Alpine Linux package. An Android APK requires a ZIP container. No files were installed or run.");
        }
        if(!deb&&kind!=DeskRuntimeRegistry.Kind.ELF)throw new Problem("format","Choose a Debian package or an ELF file.");
        long max = deb ? DeskDeb.MAX_PACKAGE : DeskElf.MAX_BYTES;
        if (before.size() > max)
            throw new Problem("large", "Inspect a Debian package up to 4 MiB or an ARM64 ELF file up to 2 MiB.");
        String info;
        boolean canRun=false;
        try (InputStream in = Files.newInputStream(f.toPath(), NOFOLLOW_LINKS)) {
            if (deb) {
                DeskDeb.Report d = DeskDeb.inspect(in);
                canRun = DeskDebRun.supports(d);
                info = "Debian package\n" + d.name + "   " + d.version + "   " + d.architecture +
                        "\n" + d.files + " files   " + d.contentBytes + " bytes unpacked\nSHA-256   " + d.sha256;
            } else {
                DeskElf.Report e = DeskElf.inspect(in);
                info = "Linux ARM64   " + e.type + "\n" + e.bytes + " bytes\n" +
                        (e.interpreter == null ? "No dynamic loader" : "Loader   " + e.interpreter) +
                        (e.needed.isEmpty() ? "" : "\nLibraries   " + String.join(", ", e.needed));
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new Problem("format", deb ? "This Debian archive is invalid or uses an unsupported format." :
                    "This is not a supported ARM64 Linux executable.");
        }
        if (!unchanged(before, attrs(resolve(path)))) throw conflict();
        if (info.length() > 720) info = info.substring(0, 719) + "\u2026";
        return result().put("canRun",canRun).put("info", info + "\n\nRead-only inspection. No files were installed or run.");
    }

    /** Copy and verify one explicitly selected version. No path is passed to a process. */
    DeskDebRun.Job debSnapshot(String path, String version) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            File file=mediaFile(path);
            BasicFileAttributes before=attrs(file);
            if(version==null||version.isEmpty()||!entryVersion(file,before).equals(version))throw conflict();
            DeskDebRun.Job job;
            try(InputStream in=Files.newInputStream(file.toPath(),NOFOLLOW_LINKS)){
                job=DeskDebRun.prepare(in);
            }
            if(!unchanged(before,attrs(resolve(path)))||!version.equals(entryVersion(file,attrs(file))))throw conflict();
            return job;
        }
    }

    File mediaFile(String path) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            File file = resolve(path);
            if (!attrs(file).isRegularFile() || !file.canRead()) throw invalid();
            return file;
        }
    }

    /** Native-only paths. Never include these values in an Explorer JSON reply. */
    Map<String, File> terminalFolders(String cwd) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            File folder = resolve(cwd);
            if (!attrs(folder).isDirectory() || !folder.canRead()) throw invalid();
            Map<String, File> dirs = new java.util.LinkedHashMap<>();
            dirs.put("PWD", folder);
            dirs.put("WD_DESKTOP", root(DESKTOP));
            dirs.put("WD_D", root(LIBRARY));
            dirs.put("WD_DOWNLOADS", root(DOWNLOADS));
            dirs.put("WD_DOCUMENTS", root(DOCS));
            try {
                dirs.put("WD_C", root(SYSTEM));
            } catch (IOException unavailable) {
                // A new desktop may not yet have a Wine prefix.
            }
            return dirs;
        }
    }

    private boolean writable(File file, String path, boolean sharedWritable) {
        return (sharedWritable || !SHARED.equals(rootId(path))) && file.canWrite() && writableOnC(path);
    }
    private File writableFolder(String path) throws IOException {
        File dir = resolve(path);
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) throw invalid();
        if (!writable(dir, path, sharedWrite())) throw new Problem("permission", "This folder is read-only.");
        return dir;
    }
    private void mutable(String path, File f) throws IOException {
        if (storageRoot(path)) throw new Problem("protected", "A storage location cannot be moved or renamed.");
        if (!writableOnC(path)) throw protectedC();
        writableFolder(parent(path));
        if (!f.canWrite()) throw new Problem("permission", "This item is read-only.");
    }
    private static File unused(File dir, String name) throws IOException {
        File dest = new File(dir, newName(name));
        if (Files.exists(dest.toPath(), NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException(name);
        return dest;
    }

    private static String stamp(BasicFileAttributes a) {
        return a.lastModifiedTime().toMillis() + "-" + a.size();
    }
    private static String entryVersion(File file,BasicFileAttributes a) throws IOException {
        // Do not read document contents just to enumerate a directory.
        if(a.isRegularFile()&&(a.size()<=8192&&NOTE_TEXT.matcher(file.getName()).matches()
                ||a.size()<=DeskRuntimeRegistry.DATABASE_LIMIT&&(DeskRuntimeRegistry.databaseName(file.getName())||archiveName(file.getName()))
                ||a.size()<=TABLE_LOG_LIMIT&&logName(file.getName())))
            return stamp(a)+"-"+noteIdentity(file);
        return stamp(a);
    }

    private static final Pattern NOTE_TEXT=Pattern.compile("(?i).+\\.(txt|md|log|csv|json|sql)");
    private static final int BUNDLE_IOS=1,BUNDLE_MAC=2;
    // No plist parsing or directory scans for list rows. This is a format hint only.
    // Opening rechecks the layout, then the target handler validates the actual bundle.
    private static int bundleType(File file,boolean directory){
        if(!directory)return 0;
        String name=file.getName();
        if(!name.regionMatches(true,name.length()-4,".app",0,4))return 0;
        Path root=file.toPath(),contents=root.resolve("Contents");
        int flags=Files.isRegularFile(root.resolve("Info.plist"),NOFOLLOW_LINKS)?BUNDLE_IOS:0;
        if(Files.isDirectory(contents,NOFOLLOW_LINKS)&&Files.isRegularFile(contents.resolve("Info.plist"),NOFOLLOW_LINKS))
            flags|=BUNDLE_MAC;
        return flags;
    }
    private JSONObject entry(String path, File file, BasicFileAttributes a, boolean sharedWritable)
            throws JSONException, IOException {
        return entry(path,file,a,sharedWritable,bundleType(file,a.isDirectory()));
    }
    private JSONObject entry(String path, File file, BasicFileAttributes a, boolean sharedWritable,int bundle)
            throws JSONException, IOException {
        JSONObject row=new JSONObject().put("path", path).put("name", label(path)).put("dir", a.isDirectory())
                .put("size", a.isDirectory() ? 0 : a.size()).put("mtime", a.lastModifiedTime().toMillis())
                .put("version", entryVersion(file,a)).put("writable", writable(file, path, sharedWritable))
                .put("root", storageRoot(path));
        if(bundle!=0)row.put("bundle",bundle==BUNDLE_IOS?"IOS":bundle==BUNDLE_MAC?"MACOS":"BOTH");
        return row;
    }
    private JSONObject entry(String path) throws IOException, JSONException {
        File f = resolve(path);
        return entry(path, f, attrs(f), sharedWrite());
    }
    private JSONObject roots() throws JSONException {
        JSONArray items = new JSONArray();
        for (String id : new String[]{SYSTEM, LIBRARY, DESKTOP, DOWNLOADS, DOCS, SHARED}) {
            try {
                File file = root(id);
                items.put(entry(id, file, attrs(file), sharedWrite())
                        .put("free", file.getUsableSpace()).put("capacity", file.getTotalSpace()));
            } catch (IOException | SecurityException unavailable) { /* An unmounted volume is optional. */ }
        }
        return result().put("items", items).put("path", "").put("parent", "").put("name", "Computer")
                .put("writable", false);
    }

    private JSONObject list(String path, int offset, int limit) throws IOException, JSONException {
        if (path.isEmpty()) return roots();
        File folder = resolve(path);
        if (!Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS)) throw invalid();
        if (LIBRARY.equals(path)) {
            try { downloads(owner); } catch (IOException unavailable) { /* D: remains usable. */ }
        }
        boolean grant = sharedWrite();
        // A camera folder can hold tens of thousands of entries. Keep only the requested prefix.
        int start = Math.max(0, offset);
        int count = Math.min(2048, Math.max(1, limit));
        long wanted = (long) start + count;
        Comparator<JSONObject> order = Comparator.comparing((JSONObject row) -> !row.optBoolean("dir"))
                .thenComparing(row -> row.optString("name"), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.optString("name"));
        PriorityQueue<JSONObject> rows = new PriorityQueue<>(order.reversed());
        int total = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder.toPath())) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (!visible(name)) continue;
                try {
                    File file = child.toFile();
                    JSONObject row = entry(path + "/" + name, file, attrs(file), grant);
                    total++;
                    if (rows.size() < wanted) rows.add(row);
                    else if (order.compare(row, rows.peek()) < 0) {
                        rows.poll();
                        rows.add(row);
                    }
                } catch (IOException | SecurityException unavailable) { /* Inaccessible, link, or removed. */ }
            }
        }
        int end = rows.size();
        JSONArray page = new JSONArray();
        while (rows.size() > start) {
            int index = rows.size() - 1 - start;
            page.put(index, rows.remove());
        }
        return result().put("path", path).put("name", label(path)).put("parent", parent(path))
                .put("writable", writable(folder, path, grant)).put("items", page)
                .put("total", total).put("next", end == total ? -1 : end);
    }

    private static final class Document {
        final String text, version;
        final boolean bom;
        Document(File file) throws IOException {
            BasicFileAttributes before = attrs(file);
            if (!before.isRegularFile()) throw invalid();
            if (before.size() > TEXT_LIMIT) throw tooLarge();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (InputStream in = Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)) {
                byte[] block = new byte[8192];
                int n;
                while ((n = in.read(block)) >= 0) {
                    if (buffer.size() + n > TEXT_LIMIT) throw tooLarge();
                    buffer.write(block, 0, n);
                }
            }
            byte[] data = buffer.toByteArray();
            if (!stamp(before).equals(stamp(attrs(file))) || data.length != before.size()) throw conflict();
            String decoded;
            try {
                decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException e) {
                throw new Problem("text", "Only UTF-8 text files can be opened in this editor.");
            }
            if (decoded.indexOf(0) >= 0) throw new Problem("text", "This appears to be a binary file.");
            bom = decoded.startsWith("\uFEFF");
            text = bom ? decoded.substring(1) : decoded;
            try {
                byte[] sha = MessageDigest.getInstance("SHA-256").digest(data);
                StringBuilder hash = new StringBuilder(stamp(before)).append("-");
                for (byte value : sha) hash.append(Character.forDigit((value >>> 4) & 15, 16))
                        .append(Character.forDigit(value & 15, 16));
                version = hash.toString();
            } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        }
    }
    private static Problem tooLarge() {
        return new Problem("large", "Open or save a UTF-8 document up to 1 MiB.");
    }
    private static Problem conflict() {
        return new Problem("conflict", "The original has changed. Reload it or save your text as a new file.");
    }
    private JSONObject read(String path) throws IOException, JSONException {
        File f = resolve(path);
        Document doc = new Document(f);
        JSONObject item = entry(path).put("version", doc.version);
        return result().put("entry", item).put("path", path).put("parent", parent(path))
                .put("text", doc.text).put("version", doc.version).put("writable", item.getBoolean("writable"));
    }

    private static File stage(File parent) { return new File(parent, ".windeck-" + UUID.randomUUID()); }

    /** Write beside the destination. Only a matching revision can be replaced, using one atomic rename. */
    private void write(String path, File file, String text, String previous) throws IOException {
        if (text.indexOf(0) >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(text))
            throw new Problem("text", "Only UTF-8 text can be saved.");
        if (previous != null) {
            Document old = new Document(file);
            if (!old.version.equals(previous)) throw conflict();
            if (old.bom && !text.startsWith("\uFEFF")) text = "\uFEFF" + text;
            if (old.text.contains("\r\n") && !old.text.replace("\r\n", "").contains("\n")
                    && !text.contains("\r")) text = text.replace("\n", "\r\n");
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > TEXT_LIMIT) throw tooLarge();
        File tmp = stage(file.getParentFile());
        boolean created = false;
        try {
            try (OutputStream out = Files.newOutputStream(tmp.toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                created = true;
                out.write(bytes);
            }
            if (previous == null) {
                unused(writableFolder(parent(path)), file.getName());
                Files.move(tmp.toPath(), file.toPath());
            } else {
                if (!previous.equals(new Document(resolve(path)).version)) throw conflict();
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            }
            created = false;
        } finally {
            if (created) tmp.delete();
        }
    }

    /** Preserve C:/ programs in place. All other results are relative to D:. Never starts a process. */
    String prepareLaunch(String path) throws IOException {return prepareLaunch(path,null);}
    String prepareLaunch(String path,String expected) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            if (path == null || path.isEmpty()) throw invalid();
            File source = resolve(path);
            BasicFileAttributes before = attrs(source);
            if(expected!=null&&!expected.equals(entryVersion(source,before)))throw conflict();
            String name = source.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            boolean msi = lower.endsWith(".msi");
            if (!before.isRegularFile() || !source.canRead() || (!msi && !lower.endsWith(".exe")))
                throw new Problem("type", "Choose a readable Windows EXE or MSI file.");
            if (before.size() < 128 || before.size() > LAUNCH_LIMIT)
                throw new Problem("large", "Choose a complete Windows program up to 12 GiB.");

            boolean system = SYSTEM.equals(rootId(path));
            File library = root(system ? SYSTEM : LIBRARY);
            boolean local = source.toPath().startsWith(library.toPath());
            String relative = local ? library.toPath().relativize(source.toPath()).toString().replace(File.separatorChar, '/') : name;
            for (String part : relative.split("/")) {
                if (part.startsWith("-") || !LAUNCH_NAME.matcher(newName(part)).matches())
                    throw new Problem("name", "Use a simple program name without shell punctuation.");
            }
            validateInstaller(source.toPath(), msi, before.size());
            if (!unchanged(before, attrs(source))) throw conflict();
            if (system && !local) throw invalid();
            if (local) return system ? "C:/" + relative : relative;
            File cached = cachedCopy(source, before, new File(library, ".launch"), msi ? ".msi" : ".exe");
            return ".launch/" + cached.getName();
        }
    }

    com.winlator.cmod.aexe.AexeInstaller.Source snapshotAexe(String path) throws IOException {return snapshotAexe(path,null);}
    com.winlator.cmod.aexe.AexeInstaller.Source snapshotAexe(String path,String expected) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            File source=resolve(path);
            BasicFileAttributes before=attrs(source);
            if(expected!=null&&!expected.equals(entryVersion(source,before)))throw conflict();
            if(!before.isRegularFile() || !source.canRead() ||
                    !com.winlator.cmod.aexe.AexeSet.accepts(source.getName())) throw invalid();
            com.winlator.cmod.aexe.AexeInstaller.Source result=
                com.winlator.cmod.aexe.AexeInstaller.capture(owner,source);
            try {
                if(!unchanged(before,attrs(resolve(path)))) throw conflict();
                return result;
            } catch(IOException | RuntimeException error) {result.close();throw error;}
        }
    }

    /** Make a read-only handoff possible through the app FileProvider, without starting an installer. */
    File prepareApk(String path) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            if (path == null || path.isEmpty()) throw invalid();
            File source = resolve(path);
            BasicFileAttributes before = attrs(source);
            if (!before.isRegularFile() || !source.canRead() ||
                    !source.getName().toLowerCase(Locale.ROOT).endsWith(".apk"))
                throw new Problem("type", "Select a single Android APK file.");
            if (before.size() < 22 || before.size() > (2L << 30))
                throw new Problem("large", "Choose a complete APK up to 2 GiB.");
            checkApk(source);
            if (!unchanged(before, attrs(source))) throw conflict();
            return cachedCopy(source, before, new File(owner.getFilesDir().getCanonicalFile(), "DeckApks"), ".apk");
        }
    }

    private static void checkApk(File file) throws IOException {
        // No extraction. The Android installer owns signature, package and platform checks.
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry manifest = zip.getEntry("AndroidManifest.xml");
            if (manifest == null || manifest.isDirectory() || manifest.getSize() < 8 ||
                    manifest.getSize() > 16L * 1024 * 1024) throw new IOException();
            try (InputStream in = zip.getInputStream(manifest)) {
                if (in.read() != 3 || in.read() != 0 || in.read() != 8 || in.read() != 0) throw new IOException();
            }
        } catch (IOException e) {
            throw new Problem("type", "The APK is missing a valid Android manifest.");
        }
    }

    private static File cachedCopy(File source, BasicFileAttributes before, File cache, String extension)
            throws IOException {

            // A short ASCII name also fits the legacy running-session command buffer.
            // The prefix only selects a cache slot. Always match its full digest before reuse.
            if (!Files.exists(cache.toPath(), NOFOLLOW_LINKS)) Files.createDirectory(cache.toPath());
            if (!Files.isDirectory(cache.toPath(), NOFOLLOW_LINKS) || !cache.equals(cache.getCanonicalFile()))
                throw invalid();
            byte[] hash = digest(source.toPath(), before, null);
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < 7; i++) key.append(Character.forDigit((hash[i] >>> 4) & 15, 16))
                    .append(Character.forDigit(hash[i] & 15, 16));
            File target = new File(cache, key + extension);
            if (Files.exists(target.toPath(), NOFOLLOW_LINKS)) {
                BasicFileAttributes existing = attrs(target);
                if (!existing.isRegularFile() || existing.size() != before.size() ||
                        !MessageDigest.isEqual(hash, digest(target.toPath(), existing, null)))
                    throw new Problem("conflict", "A different file occupies the launch cache slot.");
            } else {
                Path temporary = Files.createTempFile(cache.toPath(), ".copy-", ".tmp");
                try {
                    try (FileChannel out = FileChannel.open(temporary, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                        if (!MessageDigest.isEqual(hash, digest(source.toPath(), before, Channels.newOutputStream(out))))
                            throw conflict();
                        out.force(true);
                    }
                    if (".apk".equals(extension)) checkApk(temporary.toFile());
                    else validateInstaller(temporary, ".msi".equals(extension), before.size());
                    if (Files.exists(target.toPath(), NOFOLLOW_LINKS)) throw conflict();
                    Files.move(temporary, target.toPath());
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
            if (!target.equals(target.getCanonicalFile()) || !attrs(target).isRegularFile()) throw invalid();
            return target;
    }

    private static boolean unchanged(BasicFileAttributes before, BasicFileAttributes after) {
        return before.isRegularFile() == after.isRegularFile() && before.size() == after.size()
                && before.lastModifiedTime().equals(after.lastModifiedTime())
                && (before.fileKey() == null || before.fileKey().equals(after.fileKey()));
    }

    /** Copy or fingerprint one regular file. Do not chase a changing file indefinitely. */
    private static byte[] digest(Path source, BasicFileAttributes before, OutputStream out) throws IOException {
        if (!before.isRegularFile()) throw invalid();
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        long remaining = before.size();
        try (InputStream in = Files.newInputStream(source, NOFOLLOW_LINKS)) {
            byte[] buf = new byte[128 * 1024];
            int count;
            while ((count = in.read(buf)) != -1) {
                remaining -= count;
                if (remaining < 0) throw conflict();
                if (out != null) out.write(buf, 0, count);
                digest.update(buf, 0, count);
            }
        }
        if (remaining != 0 || !unchanged(before, attrs(source.toFile()))) throw conflict();
        return digest.digest();
    }

    private static Problem badPackage() {
        return new Problem("type", "Choose a valid x86 or x64 Windows program or a Windows Installer package.");
    }

    private static ByteBuffer block(FileChannel channel, long position, int bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        channel.position(position);
        while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) throw badPackage();
        return buffer;
    }

    /** PE executable validation mirrors DeckFiles. For MSI also verify the CFB root installer CLSID. */
    private static void validateInstaller(Path path, boolean msi, long length) throws IOException {
        try (FileChannel in = FileChannel.open(path, StandardOpenOption.READ, NOFOLLOW_LINKS)) {
            if (in.size() != length) throw conflict();
            ByteBuffer header = block(in, 0, 64);
            if (msi) {
                int major = header.getShort(26), shift = header.getShort(30);
                if (header.getLong(0) != 0xe11ab1a1e011cfd0L || header.getShort(28) != (short) 0xfffe ||
                        !((major == 3 && shift == 9) || (major == 4 && shift == 12)) ||
                        header.getShort(32) != 6 || header.getInt(44) <= 0) throw badPackage();
                long sector = 1L << shift;
                long directory = (1L + Integer.toUnsignedLong(header.getInt(48))) * sector;
                if (length % sector != 0 || directory > length - sector) throw badPackage();
                ByteBuffer root = block(in, directory, 128);
                if (root.get(66) != 5 || root.getShort(64) != 22 ||
                        root.getLong(80) != 0x00000000000c1084L || root.getLong(88) != 0x46000000000000c0L)
                    throw badPackage();
                return;
            }
            long pe = Integer.toUnsignedLong(header.getInt(60));
            if (header.getShort(0) != 0x5a4d || pe < 64 || pe > length - 96) throw badPackage();
            ByteBuffer data = block(in, pe, 96);
            int cpu = data.getShort(4) & 65535, count = data.getShort(6) & 65535;
            int optional = data.getShort(20) & 65535, flags = data.getShort(22) & 65535;
            int magic = data.getShort(24) & 65535, subsystem = data.getShort(92) & 65535;
            if (data.getInt(0) != 0x4550 || (flags & 0x2002) != 2 || count < 1 || count > 96
                    || !((cpu == 0x14c && magic == 0x10b && optional >= 96)
                      || (cpu == 0x8664 && magic == 0x20b && optional >= 112))
                    || (subsystem != 2 && subsystem != 3)) throw badPackage();
            long table = pe + 24 + optional;
            if (table + count * 40L > length) throw badPackage();
            ByteBuffer sections = block(in, table, count * 40);
            boolean hasData = false;
            for (int i = 0; i < count; i++) {
                long size = Integer.toUnsignedLong(sections.getInt(i * 40 + 16));
                long pos = Integer.toUnsignedLong(sections.getInt(i * 40 + 20));
                if (size == 0) continue;
                if (pos == 0 || pos + size > length) throw badPackage();
                hasData = true;
            }
            if (!hasData) throw badPackage();
        }
    }

    private File trashFile(String path, String token) throws IOException {
        if (!TOKEN.matcher(token).matches() || path.length() > 4096) throw invalid();
        // Before D:\Downloads became a root, it could be an ordinary recycled
        // item. Keep old records visible but never accept a new trash request.
        if (storageRoot(path) && !("library/Downloads".equals(path) &&
                path.equals(recycle.getString(token, null)))) throw invalid();
        String[] parts = path.split("/", -1);
        if (parts.length > 96 || !(LIBRARY.equals(parts[0]) || DESKTOP.equals(parts[0]) || SYSTEM.equals(parts[0])
                || DOWNLOADS.equals(parts[0]) || DOCS.equals(parts[0]) || SHARED.equals(parts[0]))) throw invalid();
        for (int i = 1; i < parts.length; i++) if (!visible(parts[i])) throw invalid();
        if (SYSTEM.equals(parts[0])) {
            systemRoot();
            if (workspace == null || (recycle.contains(token) &&
                    !workspace.equals(recycle.getString("!" + token, null))))
                throw new Problem("offline", "Switch to the original Windows workspace to restore this item.");
        }
        // Keep recycled applications outside D: to prevent library scanners from rediscovering them.
        File base = external(path) ? root(rootId(path)) : owner.getFilesDir().getCanonicalFile();
        return new File(base, ".windeck-trash-" + token);
    }

    private String trash(String path, File f) throws IOException {
        mutable(path, f);
        String token = UUID.randomUUID().toString();
        File hidden = trashFile(path, token);
        if (Files.exists(hidden.toPath(), NOFOLLOW_LINKS)) throw conflict();
        // Reserve the restore record durably before removing the original directory entry.
        SharedPreferences.Editor record = recycle.edit().putString(token, path).putString("@" + token, identity(attrs(f)));
        if (SYSTEM.equals(rootId(path))) record.putString("!" + token, workspace);
        if (!record.commit())
            throw new Problem("io", "Could not record this item's restore location.");
        try {
            Files.move(f.toPath(), hidden.toPath());
        } catch (IOException | SecurityException e) {
            recycle.edit().remove(token).remove("@" + token).remove("!" + token).commit();
            throw e;
        }
        noteRootItem(path);
        return token;
    }

    private JSONObject trashList() throws JSONException {
        JSONArray items = new JSONArray();
        boolean grant = sharedWrite();
        for (Map.Entry<String, ?> record : recycle.getAll().entrySet()) {
            if (!TOKEN.matcher(record.getKey()).matches() || !(record.getValue() instanceof String)) continue;
            String path = String.valueOf(record.getValue());
            try {
                File hidden = trashFile(path, record.getKey());
                items.put(entry(path, hidden, attrs(hidden), grant).put("root", false).put("token", record.getKey()));
            } catch (IOException | SecurityException unavailable) { /* Retain records for unmounted volumes. */ }
        }
        return result().put("items", items).put("path", "").put("parent", "").put("writable", false);
    }

    private static String identity(BasicFileAttributes a) {
        return (a.isDirectory() ? "dir" : "file-" + stamp(a)) + ":" + String.valueOf(a.fileKey());
    }

    /**
     * Only the recorded UUID can name a bin item. Never enumerate the volume for matching prefixes.
     * Inspect the entire tree before deletion so an inaccessible child or link leaves the item intact.
     */
    private JSONObject emptyTrash() throws JSONException {
        int removed = 0, remaining = 0;
        for (Map.Entry<String, ?> record : recycle.getAll().entrySet()) {
            String token = record.getKey();
            if (!TOKEN.matcher(token).matches()) continue;
            remaining++;
            if (!(record.getValue() instanceof String)) continue;
            String path = (String) record.getValue();
            if (SHARED.equals(rootId(path)) && !sharedWrite()) continue;
            try {
                File hidden = trashFile(path, token);
                BasicFileAttributes original = attrs(hidden);
                if (!hidden.equals(hidden.getCanonicalFile())) continue;
                // Legacy entries have only their private index and exact UUID filename.
                String expected = recycle.getString("@" + token, null);
                if (expected != null && !expected.equals(identity(original))) continue;
                Path bin = hidden.toPath();
                inspectOrPurge(bin, false);
                if (!path.equals(recycle.getString(token, null)) ||
                        !unchanged(original, attrs(hidden))) continue;
                inspectOrPurge(bin, true);
                if (!Files.notExists(bin, NOFOLLOW_LINKS)) continue;
                if (recycle.edit().remove(token).remove("@" + token).remove("!" + token).commit()) {
                    removed++;
                    remaining--;
                }
            } catch (IOException | SecurityException | DirectoryIteratorException | ClassCastException inaccessible) {
                // Keep the index, including entries on volumes for which permission has been revoked.
            }
        }
        String message = remaining == 0 ? "Recycle Bin emptied."
                : "Removed " + removed + ". Kept " + remaining + " unavailable or changed item(s).";
        return trashList().put("path", "recycle").put("removed", removed)
                .put("remaining", remaining).put("message", message);
    }

    private static void inspectOrPurge(Path bin, boolean purge) throws IOException {
        inspectOrPurge(bin, purge, null);
    }

    private static void inspectOrPurge(Path bin, boolean purge, Path published) throws IOException {
        Files.walkFileTree(bin, new SimpleFileVisitor<Path>() {
            private void check(Path child, BasicFileAttributes seen) throws IOException {
                if (!child.startsWith(bin) || seen.isSymbolicLink() || seen.isOther() ||
                        !child.toFile().equals(child.toFile().getCanonicalFile())) throw invalid();
                BasicFileAttributes now = attrs(child.toFile());
                if (seen.isDirectory() != now.isDirectory() ||
                        (seen.fileKey() != null && !seen.fileKey().equals(now.fileKey()))) throw conflict();
            }

            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                check(dir, a);
                if (!Files.isWritable(dir) || !Files.isReadable(dir)) throw new AccessDeniedException("Recycle Bin");
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                check(file, a);
                if (!a.isRegularFile() || !Files.isReadable(file)) throw invalid();
                if (purge && published != null) {
                    // The guest or another Android app may have edited either tree since publication.
                    // Never delete a changed file, or one newly added to a recycled directory.
                    Path restored = published.resolve(bin.relativize(file));
                    BasicFileAttributes dest = attrs(restored.toFile());
                    if (!restored.toFile().equals(restored.toFile().getCanonicalFile()) ||
                            !dest.isRegularFile() || a.size() != dest.size() ||
                            !MessageDigest.isEqual(digest(restored, dest, null), digest(file, a, null)) ||
                            !unchanged(dest, attrs(restored.toFile()))) throw conflict();
                }
                if (purge) Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                if (purge) {
                    if (!Files.isDirectory(dir, NOFOLLOW_LINKS) ||
                            !dir.toFile().equals(dir.toFile().getCanonicalFile())) throw invalid();
                    if (published != null) {
                        Path restored = published.resolve(bin.relativize(dir));
                        if (!Files.isDirectory(restored, NOFOLLOW_LINKS) ||
                                !restored.toFile().equals(restored.toFile().getCanonicalFile())) throw conflict();
                    }
                    Files.delete(dir);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** A plain Restore uses the recorded location. A drag names only the destination
     * folder and optionally a replacement leaf. Never treat the old path as the source. */
    private JSONObject restore(JSONObject request) throws IOException, JSONException {
        String token = request.getString("token");
        if (!TOKEN.matcher(token).matches()) throw invalid();
        String path = recycle.getString(token, "");
        if (path.isEmpty()) throw new Problem("missing", "This item is no longer in the Recycle Bin.");
        if (SHARED.equals(rootId(path)) && !sharedWrite())
            throw new Problem("permission", "Allow storage access to restore this item.");
        File hidden = trashFile(path, token);
        BasicFileAttributes before = attrs(hidden);
        String expected = recycle.getString("@" + token, null);
        if (!hidden.equals(hidden.getCanonicalFile()) ||
                (expected != null && !expected.equals(identity(before)))) throw conflict();

        boolean drop = request.has("dest");
        if (request.has("name") && !drop) throw invalid();
        String folder = drop ? request.getString("dest") : parent(path);
        String name = request.has("name") ? newName(request.getString("name")) : leaf(path);
        // Some pre-existing Android names cannot be newly created through Explorer.
        if (!visible(name)) throw invalid();
        if (!folder.equals(parent(path))) newName(name);
        checkDestination(folder, name);
        File dir = writableFolder(folder);
        File dest = new File(dir, name);
        if (!drop && "library/Downloads".equals(path) && storageRoot(path)) {
            name = duplicateName(dir, dest);
            dest = new File(dir, name);
        }
        String id = folder + "/" + name;
        if (id.length() > 4096 || id.split("/", -1).length > 96) throw invalid();
        if (Files.exists(dest.toPath(), NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(name);
        if (rootId(path).equals(rootId(id)) || (!external(path) && !external(id))) {
            Files.move(hidden.toPath(), dest.toPath());
        } else {
            // Documents and shared Android storage may be separate mounts. Publish
            // a complete, verified copy before retiring any part of the bin item.
            inspectOrPurge(hidden.toPath(), false);
            copy(hidden, dest);
            try {
                if (!unchanged(before, attrs(hidden)) || !path.equals(recycle.getString(token, null)))
                    throw conflict();
                inspectOrPurge(hidden.toPath(), true, dest.toPath());
            } catch (IOException | SecurityException | DirectoryIteratorException unavailable) {
                return changed(id, "Restored a copy. Check the remaining Recycle Bin item.")
                        .put("restoredPath", id).put("copiedOnly", true);
            }
        }
        recycle.edit().remove(token).remove("@" + token).remove("!" + token).apply();
        return changed(id, "Restored.").put("restoredPath", id);
    }

    private static String duplicateName(File dir, File source) throws IOException {
        String original = source.getName();
        int split = source.isDirectory() ? -1 : original.lastIndexOf('.');
        String base = split > 0 ? original.substring(0, split) : original;
        String ext = split > 0 ? original.substring(split) : "";
        for (int i = 1; i <= 9999; i++) {
            String candidate = base + " - Copy" + (i == 1 ? "" : " (" + i + ")") + ext;
            if (!Files.exists(new File(dir, candidate).toPath(), NOFOLLOW_LINKS)) return newName(candidate);
        }
        throw new Problem("exists", "Choose a different name for the copy.");
    }

    private static void copyFile(Path src, Path dst, BasicFileAttributes before) throws IOException {
        if (!before.isRegularFile()) throw invalid();
        byte[] hash;
        try (FileChannel out = FileChannel.open(dst, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
            hash = digest(src, before, Channels.newOutputStream(out));
            out.force(true);
        }
        if (Files.size(dst) != before.size() ||
                !MessageDigest.isEqual(hash, digest(dst, attrs(dst.toFile()), null))) throw conflict();
    }

    /** Never publish partially copied trees. Cleanup only touches the private, newly created staging folder. */
    private static void copy(File f, File dest) throws IOException {
        Path src = f.toPath();
        Path temp = Files.createDirectory(stage(dest.getParentFile()).toPath());
        Path target = temp.resolve("copy");
        try {
            Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                    // The validated root may be the hidden UUID of a Recycle Bin item.
                    if ((!src.equals(dir) && !visible(dir.getFileName().toString())) ||
                            src.relativize(dir).getNameCount() > 96)
                        throw invalid();
                    Files.createDirectory(target.resolve(src.relativize(dir)));
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                    if ((!src.equals(file) && !visible(file.getFileName().toString())) || !a.isRegularFile())
                        throw invalid();
                    copyFile(file, target.resolve(src.relativize(file)), a);
                    return FileVisitResult.CONTINUE;
                }
            });
            unused(dest.getParentFile(), dest.getName());
            Files.move(target, dest.toPath());
        } finally {
            removeStaging(temp);
        }
    }

    private static void removeStaging(Path path) {
        try {
            Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(f);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                    if (failure == null) Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | SecurityException ignored) { /* Never remove anything outside staging. */ }
    }

    private JSONObject changed(String path, String message) throws JSONException {
        noteRootItem(path);
        JSONObject out;
        try {
            out = list(parent(path), 0, 1024);
        } catch (IOException | SecurityException e) {
            out = result().put("path", parent(path)).put("parent", parent(parent(path))).put("refresh", true);
        }
        try {
            out.put("entry", entry(path));
        } catch (IOException | SecurityException removed) { /* A recycled item has no live entry. */ }
        return out.put("message", message);
    }

    private static Problem invalidLink() {
        return new Problem("link", "Choose a valid WinDeck shortcut target and icon.");
    }

    private static String linkValue(JSONObject link, String key, int limit) throws Problem {
        Object value = link.opt(key);
        if (!(value instanceof String)) throw invalidLink();
        String text = (String) value;
        if (text.isEmpty() || text.length() > limit || !text.equals(text.trim())
                || text.matches("(?s).*[\\p{Cntrl}<>:\"|?*].*")) throw invalidLink();
        return text;
    }

    /** Only provision the program index in the selected, existing Wine workspace.
     * Never claim a directory that already existed when WinDeck first saw this workspace. */
    private Path programIndex() throws IOException {
        File c;
        try {
            c = writableFolder(SYSTEM);
        } catch (Problem problem) {
            if ("offline".equals(problem.code))
                throw new Problem("offline", "Open a Windows program first to create the C: drive.");
            throw problem;
        }
        checkDestination(SYSTEM, "Programs");
        // Wine resolves names case-insensitively even on a case-sensitive filesystem.
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(c.toPath())) {
            for (Path entry : entries) {
                String existing = entry.getFileName().toString();
                if ("Programs".equalsIgnoreCase(existing) && !"Programs".equals(existing))
                    throw protectedC();
            }
        }
        Path index = c.toPath().resolve("Programs");
        if (!Files.exists(index, NOFOLLOW_LINKS)) {
            Files.createDirectory(index);
            noteRootItem(PROGRAMS);
        }
        if (!Files.isDirectory(index, NOFOLLOW_LINKS) || !writableOnC(PROGRAMS))
            throw new Problem("protected", "C:\\Programs already exists and is protected.");
        return writableFolder(PROGRAMS).toPath();
    }

    /** The shared index is in private D: storage. A missing or changing Wine
     * prefix, including a read-only C:\Programs, has no effect on this path. */
    private Path desktopPrograms() throws IOException {
        Path dir=writableFolder(LIBRARY).toPath(),index=dir.resolve("Programs");
        checkDestination(LIBRARY,"Programs");
        try(DirectoryStream<Path> rows=Files.newDirectoryStream(dir)){
            for(Path row:rows){
                String s=row.getFileName().toString();
                if("Programs".equalsIgnoreCase(s)&&!"Programs".equals(s))
                    throw new Problem("name","A different Programs folder already exists on D:.");
            }
        }
        if(!Files.exists(index,NOFOLLOW_LINKS))Files.createDirectory(index);
        if(!Files.isDirectory(index,NOFOLLOW_LINKS))throw invalid();
        return writableFolder(SHARED_PROGRAMS).toPath();
    }

    private JSONObject programFolders() throws IOException, JSONException {
        Path index=desktopPrograms();
        Set<String> reserved=new HashSet<>();
        try(DirectoryStream<Path> rows=Files.newDirectoryStream(index)){
            for(Path row:rows)reserved.add(row.getFileName().toString().toLowerCase(Locale.ROOT));
        }
        int added=0;
        for(DeskRuntimeRegistry.Program p:DeskRuntimeRegistry.Program.values()){
            String group=p.title+" ["+p.group+"]";
            if(!reserved.add(group.toLowerCase(Locale.ROOT)))continue;
            String id=programGroup(index,SHARED_PROGRAMS,p.title,p.group,true),name=p.title+p.suffix;
            write(id+"/"+name,unused(writableFolder(id),name),p.descriptor(),null);
            added++;
        }
        return result().put("path",SHARED_PROGRAMS).put("added",added);
    }

    private String programGroup(Path index,String prefix,String stem,String platform,boolean exclusive) throws IOException {
        String group = newName(stem + " [" + platform + "]");
        Path folder = index.resolve(group);
        if (exclusive || !Files.exists(folder, NOFOLLOW_LINKS)) Files.createDirectory(folder);
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw protectedC();
        return prefix + "/" + group;
    }

    private static boolean validPackage(String pkg) {
        return pkg != null && pkg.length() <= 255 && PACKAGE_NAME.matcher(pkg).matches();
    }

    private static String androidTitle(String name, String pkg) throws IOException {
        String title = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}<>:\"/\\\\|?*]", "_").trim();
        if (title.isEmpty() || !StandardCharsets.UTF_8.newEncoder().canEncode(title)) title = pkg;
        // At most 55 Unicode code points leave space even for four-byte characters,
        // the collision suffix and the group name on a 255-byte filesystem.
        if (title.codePointCount(0, title.length()) > 55)
            title = title.substring(0, title.offsetByCodePoints(0, 55));
        title = title.replaceFirst("[. ]+$", "");
        if (title.isEmpty()) title = "App";
        try {
            newName(title + ".aexe");
            return newName(title);
        } catch (Problem reserved) {
            return newName("_" + title);
        }
    }

    /**
     * Scan one mounted workspace once per refresh. Reserve all names, including unrelated
     * and malformed entries. Revalidate any launcher at the point it is read or run.
     */
    private final class AndroidIndex {
        final Path index;
        final Set<String> occupied=new HashSet<>();
        final java.util.Map<String,java.util.List<String>> candidates=new java.util.HashMap<>();
        private final Pattern suffix=Pattern.compile(" \\([0-9]{1,4}\\)$");

        AndroidIndex() throws IOException {
            index=desktopPrograms();
            try(DirectoryStream<Path> entries=Files.newDirectoryStream(index)){
                for(Path entry:entries)remember(entry.getFileName().toString());
            }
        }
        private void remember(String group){
            occupied.add(group.toLowerCase(Locale.ROOT));
            if(!group.endsWith(ANDROID_GROUP))return;
            String stem=group.substring(0,group.length()-ANDROID_GROUP.length());
            candidates.computeIfAbsent(stem,k->new java.util.ArrayList<>()).add(stem);
            String base=suffix.matcher(stem).replaceFirst("");
            if(!base.equals(stem))candidates.computeIfAbsent(base,k->new java.util.ArrayList<>()).add(stem);
        }
        String ensure(String name,String pkg)throws IOException,JSONException {
            if(!validPackage(pkg))throw invalidLink();
            String title=androidTitle(name,pkg);
            for(String stem:candidates.getOrDefault(title,java.util.Collections.emptyList())){
                String id=SHARED_PROGRAMS+"/"+stem+ANDROID_GROUP+"/"+stem+".aexe";
                try { if(pkg.equals(readAndroidEntry(id)))return id; }
                catch(IOException unavailable){ /* The name is still reserved. */ }
            }
            String json=new JSONObject().put("version",1).put("kind","android").put("packageName",pkg).toString();
            for(int n=1;n<=1000;n++){
                String stem=n==1?title:title+" ("+n+")",dir=stem+ANDROID_GROUP;
                if(occupied.contains(dir.toLowerCase(Locale.ROOT)))continue;
                try{
                    String group=programGroup(index,SHARED_PROGRAMS,stem,"Android",true);
                    remember(dir);
                    String filename=stem+".aexe",id=group+"/"+filename;
                    write(id,unused(writableFolder(group),filename),json,null);
                    return id;
                }catch(FileAlreadyExistsException occupiedMeanwhile){
                    occupied.add(dir.toLowerCase(Locale.ROOT));
                }
            }
            throw new Problem("exists","Choose a different Android app name.");
        }
    }

    String ensureAndroidEntry(String name,String pkg)throws IOException,JSONException {
        synchronized(LOCK){resetWorkspace();if(!validPackage(pkg))throw invalidLink();return new AndroidIndex().ensure(name,pkg);}
    }

    int indexAndroidApps(JSONArray rows)throws IOException {
        synchronized(LOCK){
            resetWorkspace();
            if(rows.length()==0)return 0;
            AndroidIndex index=new AndroidIndex();
            int indexed=0;
            for(int k=0;k<rows.length();k++){
                try{
                    JSONObject row=rows.getJSONObject(k);
                    row.put("path",index.ensure(row.getString("name"),row.getString("pkg")));
                    indexed++;
                }catch(IOException|JSONException ignored){ /* Only this item has no folder action. */ }
            }
            return indexed;
        }
    }

    /** A copied entry is still data. The launch bridge must recheck LAUNCHER visibility. */
    String androidPackage(String path) throws IOException {return androidPackage(path,null);}
    String androidPackage(String path,String expected) throws IOException {
        synchronized (LOCK) {
            resetWorkspace();
            if(expected!=null){
                File source=resolve(path);
                if(!expected.equals(entryVersion(source,attrs(source))))throw conflict();
            }
            return readAndroidEntry(path);
        }
    }

    private String readAndroidEntry(String path) throws IOException {
        if (path == null || !path.toLowerCase(Locale.ROOT).endsWith(".aexe")) throw invalidLink();
        File file = resolve(path);
        BasicFileAttributes before = attrs(file);
        if (!before.isRegularFile() || before.size() > 2048) throw invalidLink();
        Document document = new Document(file);
        if (!unchanged(before, attrs(file))) throw conflict();
        // Android's JSONObject parser accepts duplicate keys and non-JSON syntax.
        // Read a single object with the exact field types and no extra arguments.
        try (JsonReader reader = new JsonReader(new StringReader(document.text))) {
            reader.setLenient(false);
            if (reader.peek() != JsonToken.BEGIN_OBJECT) throw invalidLink();
            reader.beginObject();
            boolean version = false, android = false;
            String pkg = null;
            while (reader.hasNext()) {
                String key = reader.nextName();
                if ("version".equals(key) && !version && reader.peek() == JsonToken.NUMBER
                        && "1".equals(reader.nextString())) version = true;
                else if ("kind".equals(key) && !android && reader.peek() == JsonToken.STRING
                        && "android".equals(reader.nextString())) android = true;
                else if ("packageName".equals(key) && pkg == null && reader.peek() == JsonToken.STRING)
                    pkg = reader.nextString();
                else throw invalidLink();
            }
            reader.endObject();
            if (!version || !android || !validPackage(pkg) || reader.peek() != JsonToken.END_DOCUMENT)
                throw invalidLink();
            return pkg;
        } catch (IllegalStateException invalidJson) {
            throw invalidLink();
        }
    }

    /** Store data only. The opener must independently validate arbitrary imported or edited links. */
    private JSONObject shortcut(JSONObject request, String path, String name) throws IOException, JSONException {
        JSONObject link = request.optJSONObject("link");
        if (link == null || link.length() != 4 || !(request.opt("name") instanceof String)
                || (request.has("path") && !(request.opt("path") instanceof String))) throw invalidLink();
        if (!newName(name).toLowerCase(Locale.ROOT).endsWith(".wdl"))
            throw new Problem("name", "Choose a shortcut name ending in .wdl.");
        String stem = newName(name.substring(0, name.length() - 4));
        String kind = linkValue(link, "kind", 7);
        String target = linkValue(link, "target", 4096);
        String icon = linkValue(link, "icon", 64);
        String platform = linkValue(link, "platform", 32);
        if (!icon.matches("[A-Za-z0-9_][A-Za-z0-9_-]*")
                || !platform.matches("[\\p{L}\\p{M}\\p{N} .+()_·-]+")) throw invalidLink();
        switch (kind) {
            case "app":
                if (!target.matches("[A-Za-z][A-Za-z0-9_-]{0,95}")) throw invalidLink();
                break;
            case "android":
                if (!validPackage(target)) throw invalidLink();
                break;
            case "folder":
            case "file":
                if (attrs(resolve(target)).isDirectory() != kind.equals("folder")) throw invalidLink();
                if (kind.equals("file") && target.matches("(?i).*\\.(wdl|lnk|url|js|mjs|cjs|jse|vbs|vbe|wsf|wsh|hta|html?|bat|cmd|ps1|sh)$"))
                    throw invalidLink();
                break;
            default: throw invalidLink();
        }
        String json = new JSONObject().put("version", 1).put("kind", kind).put("target", target)
                .put("icon", icon).put("platform", platform).toString();
        if (path.isEmpty()) path = DESKTOP;
        if(path.equals("catalog")||path.equals("programs")&&!"Windows".equals(platform))
            path=programGroup(desktopPrograms(),SHARED_PROGRAMS,stem,platform,false);
        else if(path.equals("programs"))path=programGroup(programIndex(),PROGRAMS,stem,platform,false);
        File dir = writableFolder(path);
        for (int i = 1; i <= 1000; i++) {
            String candidate = i == 1 ? name : stem + " (" + i + ").wdl";
            checkDestination(path, candidate);
            String id = path + "/" + candidate;
            try {
                write(id, unused(dir, candidate), json, null);
            } catch (FileAlreadyExistsException duplicate) {
                continue;
            }
            return changed(id, "Shortcut created.");
        }
        throw new Problem("exists", "Choose a different shortcut name.");
    }

    private JSONObject execute(JSONObject request) throws IOException, JSONException {
        String op = request.optString("op", "roots");
        String path = request.optString("path", "");
        String name = request.optString("name", "");
        switch (op) {
            case "openPlan": return openPlan(request,path);
            case "programFolders": return programFolders();
            case "roots": return roots();
            case "list": return list(path, request.optInt("offset", 0), request.optInt("limit", 1024));
            case "shortcut": return shortcut(request, path, name);
            case "trashList": return trashList();
            case "emptyTrash": return emptyTrash();
            case "restore": return restore(request);
            case "linuxText": return linuxText(path, request.optString("version"));
            case "linuxInfo": return linuxInfo(path, request.optString("version"));
            case "read": return read(path);
            case "stat": return result().put("entry", entry(path)).put("path", path).put("parent", parent(path));
            case "mkdir":
            case "create": {
                checkDestination(path, name);
                File dest = unused(writableFolder(path), name);
                String id = path + "/" + name;
                if (op.equals("mkdir")) Files.createDirectory(dest.toPath());
                else write(id, dest, request.optString("text", ""), null);
                JSONObject out = changed(id, "Created.");
                if (op.equals("create")) out.put("version", new Document(dest).version);
                return out;
            }
        }
        File file = resolve(path);
        BasicFileAttributes before = attrs(file);
        if (op.equals("import")) {
            String lower = file.getName().toLowerCase(Locale.ROOT);
            if (!before.isRegularFile() || !(lower.endsWith(".exe") || lower.endsWith(".zip")))
                throw new Problem("import", "Choose an EXE or ZIP file.");
            root(LIBRARY);
            try {
                File installed = DeckFiles.install(owner, FileProvider.getUriForFile(owner,
                        owner.getPackageName() + ".fileprovider", file), null, null);
                String id = LIBRARY + "/" + installed.getName();
                return result().put("path", id).put("parent", LIBRARY).put("entry", entry(id))
                        .put("message", "Added to Library.");
            } catch (IOException e) {
                String why = e.getMessage();
                throw new Problem("import", why == null || why.contains("/") ?
                        "The package could not be imported. Check the format and free space." : why);
            }
        }
        if (op.equals("save")) {
            mutable(path, file);
            if (!before.isRegularFile() || !request.has("version") || request.isNull("text")) throw conflict();
            write(path, file, request.getString("text"), request.getString("version"));
            noteRootItem(path);
            return read(path).put("message", "Saved.");
        }
        if (storageRoot(path)) throw invalid();
        String version = request.optString("version", "");
        if (!version.isEmpty() && !version.equals(entryVersion(file,before)) &&
                (!before.isRegularFile() || !version.equals(new Document(file).version))) throw conflict();
        if (op.equals("zip") || op.equals("extract")) {
            mutable(path, file);
            if (op.equals("extract") && file.getName().length() > 4)
                checkDestination(parent(path), file.getName().substring(0, file.getName().length() - 4));
            File result = DeskArchive.create(file, op.equals("extract"));
            return changed(parent(path) + "/" + result.getName(), "Done.");
        }
        if (op.equals("trash")) {
            String token = trash(path, file);
            return changed(path, "Moved to the Recycle Bin.").put("token", token);
        }
        boolean rename = op.equals("rename");
        boolean move = op.equals("move") || rename;
        boolean duplicate = op.equals("duplicate");
        if (!move && !duplicate && !op.equals("copy")) throw invalid();
        if (move) mutable(path, file);
        String target = (rename || duplicate) ? parent(path) : request.getString("dest");
        File dir = writableFolder(target);
        boolean same = Files.isSameFile(file.getParentFile().toPath(), dir.toPath());
        if (name.isEmpty() && !rename)
            name = same && !move ? duplicateName(dir, file) : file.getName();
        if (same && move && name.equals(file.getName())) return changed(path, "Already in this folder.");
        checkDestination(target, name);
        File dest = unused(dir, name);
        String id = target + "/" + name;
        if (before.isDirectory() && dir.toPath().startsWith(file.toPath()))
            throw new Problem("invalid", "A folder cannot be placed inside itself.");
        // Android may put shared storage and the app's external documents on different mounts.
        if (move && (rootId(path).equals(rootId(id)) || (!external(path) && !external(id)))) {
            Files.move(file.toPath(), dest.toPath());
            noteRootItem(path);
            return changed(id, rename ? "Renamed." : "Moved.");
        }
        copy(file, dest);
        if (!move) return changed(id, "Copied.");
        // Across volumes, preserve the old copy in the Recycle Bin instead of deleting it.
        String token;
        try {
            if (!unchanged(before, attrs(file))) throw conflict();
            token = trash(path, file);
        } catch (IOException | SecurityException unavailable) {
            return changed(id, "Copied. The original could not be recycled and remains in place.")
                    .put("copiedOnly", true);
        }
        return changed(id, "Moved. The original is in the Recycle Bin.").put("token", token);
    }
}

