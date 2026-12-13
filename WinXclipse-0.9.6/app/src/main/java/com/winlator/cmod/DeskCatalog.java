package com.winlator.cmod;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One identity map for the native launcher and the live window host. */
final class DeskCatalog {
    final Map<String,String> paths=new LinkedHashMap<>();
    final JSONArray entries=new JSONArray();

    DeskCatalog(DeskApps list){
        addEntries(list.drive,list.installed,true);
        addEntries(list.root,list.games,false);
    }
    /** Shared imports and the Steam client's helpers remain addressable via files and
     * old shortcuts, but discovery must not advertise them as standalone products. */
    static boolean auxiliary(String group,boolean installed,File file,File client){
        if(!installed)return "WinDeck Share".equalsIgnoreCase(group);
        if(client==null||file.equals(client))return false;
        File games=new File(new File(client.getParentFile(),"steamapps"),"common");
        return !file.toPath().startsWith(games.toPath());
    }
    private static File steamClient(String name,List<File> files){
        if(!"Steam".equalsIgnoreCase(name))return null;
        for(File file:files)if(file.getName().equalsIgnoreCase("steam.exe")
                &&file.getParentFile()!=null&&file.getParentFile().getName().equalsIgnoreCase(name))return file;
        return null;
    }
    private void addEntries(File root,Map<String,List<File>> group,boolean installed){
        for(Map.Entry<String,List<File>> g:group.entrySet()){
          File client=installed?steamClient(g.getKey(),g.getValue()):null;
          for(File f:g.getValue()){
            if(entries.length()>=600)return;
            String path=(installed?"C:/":"")+root.toPath().relativize(f.toPath()).toString();
            String key="run_"+UUID.nameUUIDFromBytes(path.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            paths.put(key,path);
            try{entries.put(new JSONObject().put("id",key).put("path",path)
              .put("name",g.getValue().size()==1?g.getKey():f.getName().replaceFirst("(?i)\\.exe$",""))
              .put("detail",f.getName()).put("installed",installed)
              .put("auxiliary",auxiliary(g.getKey(),installed,f,client)));}catch(JSONException ignored){}
          }
        }
    }
}
