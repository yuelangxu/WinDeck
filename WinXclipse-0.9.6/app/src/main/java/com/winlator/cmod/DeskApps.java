package com.winlator.cmod;
import android.content.Context;
import java.io.File;
import java.nio.file.Files;
import java.util.*;

final class DeskApps {
    final File root,drive;
    final Map<String,List<File>> games,installed;
    DeskApps(Context owner){
            root=DeskWorkspace.library(owner);
            File[] dirs=root.listFiles();
            games=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if(dirs!=null)for(File f:dirs)if(!f.getName().startsWith(".")&&!f.getName().equalsIgnoreCase("Desktop")&&!f.getName().equalsIgnoreCase("Downloads")&&!f.getName().equalsIgnoreCase("Programs")&&!f.getName().equals("Bench")&&!f.getName().equals("Puzzles")){
                List<File> paths=DeckFiles.programs(f);
                paths.removeIf(file->file.getName().matches("(?i)unins(t|tall|[0-9]*)?\\.exe"));
                if(!paths.isEmpty())games.put(f.getName(),paths);
            }
            installed=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            drive=mountedWindowsDrive(owner);
            if(drive!=null)for(String sub:new String[]{"Program Files","Program Files (x86)","users/xuser/AppData/Local/Programs"}){
                File parent=new File(drive,sub);
                if(!parent.isDirectory()||Files.isSymbolicLink(parent.toPath()))continue;
                File[] folders=parent.listFiles();if(folders==null)continue;
                for(File f:folders){
                    if(f.getName().matches("(?i)Common Files|Internet Explorer|Windows.*|Wine.*|Accessories|Microsoft.*|Reference Assemblies"))continue;
                    List<File> paths=DeckFiles.programs(f);
                    paths.removeIf(file->file.getName().matches("(?i)(unins.*|updat.*|setup|installer|7z|7zg|7zG|repair)\\.exe"));
                    if(!paths.isEmpty())installed.put(f.getName(),paths);
                }
            }
            if(games.containsKey("Arena") && games.get("Arena").stream().anyMatch(q->q.getName().equalsIgnoreCase("armagetronad.exe"))){
                games.remove("Armagetron Advanced");games.put("Armagetron Advanced",games.remove("Arena"));
            }
            for(String name:installed.keySet())if(games.containsKey(name)&&games.get(name).size()==1&&games.get(name).get(0).getName().equalsIgnoreCase("Setup.exe"))games.remove(name);

    }

    /** A missing or damaged Windows mount cannot block the desktop or D:. */
    private static File mountedWindowsDrive(Context owner){
        File home = new File(owner.getFilesDir(),"imagefs/home");
        if(!home.isDirectory()||Files.isSymbolicLink(home.toPath()))return null;
        try {
            com.winlator.cmod.container.Container c=DeckEngine.existing(owner,new com.winlator.cmod.container.ContainerManager(owner));
            if(c==null||c.getRootDir()==null)return null;
            File wine=new File(c.getRootDir(),".wine");
            File drive=new File(wine,"drive_c");
            if(Files.isSymbolicLink(c.getRootDir().toPath())||Files.isSymbolicLink(wine.toPath())
                    ||Files.isSymbolicLink(drive.toPath())||!drive.isDirectory())return null;
            return drive;
        }catch(RuntimeException error){
            android.util.Log.w("DeskCatalog","Windows volume unavailable: "+error.getClass().getSimpleName());
            return null;
        }
    }
}
