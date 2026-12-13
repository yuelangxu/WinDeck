package com.winlator.cmod;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Read-only catalog plus the layout preferences owned by this desktop.
 * Android file versions are opaque. The shell checks them again before use. */
final class DeskHomeModel {
    static final int MAX_ICONS=120;
    static final class Item {
        final String id,title,icon,detail,version;
        final boolean file,folder,link;
        Item(String id,String title,String icon,String detail,String version,boolean folder,boolean link) {
            this.id=id;this.title=title;this.icon=icon;this.detail=detail;
            this.version=version;this.file=id.startsWith("file:");this.folder=folder;this.link=link;
        }
        boolean matches(String query){
            return query.isEmpty()||(title+" "+detail).toLowerCase(Locale.ROOT).contains(query);
        }
        boolean target(){
            if(file)return folder;
            switch(id){
                case "homefolder":case "recycle":case "downloads":case "deviceDownloads":
                case "documents":case "drive":case "system":case "shared":return true;
                default:return false;
            }
        }
    }

    final Map<String,Item> items=new LinkedHashMap<>();
    final List<Item> icons=new ArrayList<>(),start=new ArrayList<>(),all=new ArrayList<>(),pinned=new ArrayList<>();
    final JSONObject positions;
    final int sound,network;
    int revision=1;

    private Item register(String id,String name,String icon,String detail){
        Item entry=new Item(id,name,icon,detail,"",false,false);
        items.put(id,entry);return entry;
    }

    static String programIcon(String name){
        String n=name.toLowerCase(Locale.ROOT);
        return n.contains("7-zip")?"archive":n.contains("notepad")?"notepad":n.contains("powder")?"powder":
            n.contains("armagetron")?"arena":n.contains("lix")?"games":n.contains("jpeg")?"wallpaper":"app";
    }

    static String fileIcon(String name,boolean folder){
        if(folder)return "folder";
        int dot=name.lastIndexOf('.');
        String ext=dot<0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);
        switch(ext){
            case "exe":case "apk":case "xapk":case "apkx":case "apks":case "apkm":case "aexe":case "msi":case "com":case "wdl":case "deb":
            case "ipa":case "pkg":case "dmg":case "appimage":case "macho":case "mach-o":return "app";
            case "zip":case "rar":case "7z":case "tar":case "gz":return "archive";
            case "png":case "gif":case "bmp":case "jpg":case "jpeg":case "webp":return "wallpaper";
            case "mp3":case "wav":case "flac":case "ogg":case "m4a":return "music";
            case "mp4":case "avi":case "webm":case "mkv":return "video";
            default:return "notepad";
        }
    }

    private static void append(Set<String> ids,JSONArray keys) throws JSONException {
        for(int i=0;i<keys.length();i++)ids.add(keys.getString(i));
    }

    DeskHomeModel(JSONObject manifest,JSONArray apps,JSONObject desktop,JSONObject trash,
                  JSONArray pins,JSONObject positions,JSONArray taskOrder,JSONObject system,boolean old) throws JSONException {
        if(!desktop.optBoolean("ok")||!trash.optBoolean("ok"))throw new JSONException("Desktop index unavailable");
        this.positions=positions;
        int volume=Math.max(0,system.optInt("volume")),max=Math.max(1,system.optInt("volumeMax"));
        sound=Math.min(3,(int)Math.ceil(3.0*volume/max));
        String transport=system.optString("network");
        network="ethernet".equals(transport)?2:"offline".equals(transport)||"off".equals(system.optString("wifi"))?0:1;
        boolean full=trash.getJSONArray("items").length()>0||trash.optInt("remaining",0)>0;
        JSONObject builtins=manifest.getJSONObject("items");
        ArrayList<Item> core=new ArrayList<>();
        for(Iterator<String> i=builtins.keys();i.hasNext();){
            String id=i.next();JSONArray info=builtins.getJSONArray(id);
            Item item=register(id,info.getString(0),"recycle".equals(id)&&full?"recycleFull":info.getString(1),info.optString(2));
            if(!"engine".equals(id)||old)core.add(item);
        }
        Item lab=register("lab","Compatibility Lab","app","Run iOS and Mac samples locally");
        Item drivers=register("drivers","Graphics drivers","monitor","Import a trusted driver ZIP");
        Item configure=register("configure","Workspace options","settings","Graphics driver and settings");
        register("clock","Calendar","calendar","Date and time");

        Set<String> keys=new LinkedHashSet<>();
        append(keys,manifest.getJSONArray("shortcuts"));
        JSONArray files=desktop.getJSONArray("items");
        for(int i=0;i<files.length();i++){
            JSONObject f=files.getJSONObject(i);
            String name=f.getString("name"),id="file:"+name;
            boolean folder=f.optBoolean("dir"),link=!folder&&name.toLowerCase(Locale.ROOT).endsWith(".wdl");
            Item item=new Item(id,link?name.substring(0,name.length()-4):name,fileIcon(name,folder),
                    f.getString("path"),f.getString("version"),folder,link);
            items.put(id,item);all.add(item);keys.add(id);
        }
        append(keys,pins);
        for(int i=0;i<apps.length();i++){
            JSONObject app=apps.getJSONObject(i);
            String name=app.getString("name"),id=app.getString("id");
            // Discovery populates Programs. Desktop placement requires a file or an explicit pin.
            Item program=register(id,name,programIcon(name),app.optString("detail"));
            if(!app.optBoolean("auxiliary"))all.add(program);
        }
        all.addAll(core);Collections.addAll(all,lab,drivers,configure);
        keys.add("lab");
        for(String key:keys)if(items.containsKey(key))icons.add(items.get(key));
        if(icons.size()>MAX_ICONS||desktop.optInt("next",-1)>=0)throw new JSONException("Use the full file view");
        Set<String> order=new LinkedHashSet<>(),allowed=new LinkedHashSet<>();
        append(allowed,manifest.getJSONArray("pinned"));
        append(order,taskOrder);order.addAll(allowed);
        for(String key:order)if(allowed.contains(key)&&items.containsKey(key))pinned.add(items.get(key));
        JSONArray launch=manifest.getJSONArray("start");
        for(int i=0;i<launch.length();i++){
            Item item=items.get(launch.getString(i));if(item!=null)start.add(item);
        }
    }

    Item[] layout(int rows,int columns){
        int cells=Math.max(1,rows)*Math.max(1,columns);
        Item[] order=new Item[Math.max(icons.size(),Math.min(cells,4096))];
        Set<String> placed=new HashSet<>();
        for(Item item:icons){
            Object pos=positions.opt(item.id);
            if(!(pos instanceof Number))continue;
            int n=((Number)pos).intValue();
            if(((Number)pos).doubleValue()==n&&n>=0&&n<order.length&&order[n]==null){
                order[n]=item;placed.add(item.id);
            }
        }
        int cursor=0;
        for(Item item:icons)if(!placed.contains(item.id)){
            while(order[cursor]!=null)cursor++;
            order[cursor++]=item;
        }
        return order;
    }

    void move(Item[] order,int from,int to)throws JSONException {
        if(from<0||to<0||from>=order.length||to>=order.length||order[from]==null||from==to)return;
        if(order[to]!=null)positions.put(order[to].id,from);
        positions.put(order[from].id,to);
    }

    String reorder(int from,int to){
        if(from<0||to<0||from>=pinned.size()||to>=pinned.size()||from==to)return null;
        pinned.add(to,pinned.remove(from));revision++;
        JSONArray next=new JSONArray();for(Item item:pinned)next.put(item.id);
        return next.toString();
    }

    DeskBarModel bar(float scale,int width,int height,boolean menu)throws JSONException {
        boolean compact=width<=600||height<=510;
        JSONArray list=new JSONArray();
        for(Item t:pinned)list.put(new JSONArray().put(t.title).put(t.icon).put(0).put(false));
        JSONObject model=new JSONObject().put("seq",revision).put("rev",revision)
            .put("density",scale).put("height",Math.round((compact?42:47)*scale))
            .put("full",false).put("blocked",false).put("start",menu)
            .put("compact",compact).put("narrow",width<=475)
            .put("network",network).put("sound",sound).put("tasks",list);
        return new DeskBarModel(model.toString());
    }
}
