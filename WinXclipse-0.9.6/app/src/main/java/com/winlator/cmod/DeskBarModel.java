package com.winlator.cmod;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.regex.Pattern;

/** Value-only snapshot from the local shell. No filenames, packages or actions
 * supplied by a guest become executable commands in the presentation layer. */
final class DeskBarModel {
    private static final Pattern ICON = Pattern.compile("[A-Za-z0-9_-]{1,48}");
    static final int MAX_TASKS = 96;
    final int seq, revision, height, sound, network, selected;
    final float density;
    final boolean off, full, blocked, start, compact, narrow;
    final Task[] tasks;

    static final class Task {
        final String title, icon;
        final int count;
        final boolean active, attention;

        Task(JSONArray row) throws JSONException {
            if (row.length()!=4 && row.length()!=5) throw new JSONException("Invalid task");
            String caption=row.getString(0);
            if (caption.length()>180) throw new JSONException("Invalid caption");
            title=caption.replace('\n',' ').replace('\r',' ');
            String name=row.getString(1);
            icon=ICON.matcher(name).matches()?name:"app";
            count=bounded(row.getInt(2),0,4096);
            active=row.getBoolean(3);
            attention=row.length()==5 && row.getBoolean(4);
            if ((active||attention)&&count==0 || active&&attention) throw new JSONException("Invalid task status");
        }

        boolean same(Task other) {
            return other!=null&&count==other.count&&active==other.active&&attention==other.attention
                    &&title.equals(other.title)&&icon.equals(other.icon);
        }
    }

    private static int bounded(int value,int min,int max) throws JSONException {
        if (value<min||value>max) throw new JSONException("Invalid taskbar number");
        return value;
    }

    DeskBarModel(String data) throws JSONException {
        if (data==null||data.length()>65536) throw new JSONException("Taskbar snapshot too large");
        JSONObject o=new JSONObject(data);
        seq=bounded(o.getInt("seq"),1,Integer.MAX_VALUE);
        off=o.optBoolean("off",false);
        if (off) {
            revision=height=sound=network=0;
            selected=-1;
            density=1f;
            full=blocked=start=compact=narrow=false;
            tasks=new Task[0];
            return;
        }
        revision=bounded(o.getInt("rev"),0,Integer.MAX_VALUE);
        density=(float)o.getDouble("density");
        if (!(density>=0.5f&&density<=8f)) throw new JSONException("Invalid display scale");
        height=bounded(o.getInt("height"),Math.round(28*density),Math.round(92*density));
        sound=bounded(o.getInt("sound"),0,3);
        network=bounded(o.getInt("network"),0,2);
        full=o.getBoolean("full");
        blocked=o.getBoolean("blocked");
        start=o.getBoolean("start");
        compact=o.getBoolean("compact");
        narrow=o.getBoolean("narrow");
        JSONArray rows=o.getJSONArray("tasks");
        tasks=new Task[bounded(rows.length(),0,MAX_TASKS)];
        int active=-1;
        for (int i=0;i<tasks.length;i++) {
            tasks[i]=new Task(rows.getJSONArray(i));
            if (tasks[i].active) {
                if (active!=-1) throw new JSONException("Multiple foreground groups");
                active=i;
            }
        }
        selected=active;
    }

    int px(float dp) {return Math.round(dp*density);}
    int startWidth(){return px(compact?48:65);}
    int iconSize(){return px(compact?29:33);}
    int taskWidth(){return compact?px(46):Math.round(1.48f*height);}
    int moreWidth(){return compact?0:px(34);}
    int networkWidth(){return px(compact?29:34);}
    int soundWidth(){return narrow?0:networkWidth();}
    int clockWidth(){return px(compact?68:86);}
    int peekWidth(){return px(compact?20:17);}
    int fixedWidth(){
        return startWidth()+moreWidth()+networkWidth()+soundWidth()+clockWidth()+peekWidth()+px(4);
    }

    /** A move must cross a slot's midpoint. The pointer may start off-center. */
    int destination(int from,float dx) {
        return Math.max(0,Math.min(tasks.length-1,from+Math.round(dx/taskWidth())));
    }

    int scrollToShow(int scroll,int available) {
        int width=taskWidth(), max=Math.max(0,width*tasks.length-available);
        if (selected<0) return Math.max(0,Math.min(scroll,max));
        int a=selected*width,b=a+width;
        return Math.max(0,Math.min(max,Math.min(a,Math.max(scroll,b-available))));
    }
}
