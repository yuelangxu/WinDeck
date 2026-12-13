package com.winlator.cmod;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.winlator.cmod.space.AndroidSpaceFiles;
import com.winlator.cmod.space.SpaceBridge;
import com.winlator.cmod.space.SpaceExchange;
import com.winlator.cmod.space.SpaceBridge.Area;
import com.winlator.cmod.space.SpaceBridge.Entry;
import com.winlator.cmod.space.SpaceBridge.Offer;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Native bounded file exchange. No URI, path or authorization token is accepted from the shell. */
final class DeskShare extends LinearLayout implements AutoCloseable {
    private final DeskWeb desktop;
    private final DeskStorage storage;
    private final ExecutorService files=Executors.newSingleThreadExecutor(r->new Thread(r,"WinDeck shares"));
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final LinearLayout tabs,actions;
    private final TextView address,description,status;
    private final ListView list;
    private final Rows adapter=new Rows();
    private final Button c,d,phone,guest;
    private final DeskLinkedFolders linked=new DeskLinkedFolders();
    private List<SpaceExchange.Item> remote=Collections.emptyList();
    private boolean usingLink;
    private Area area=Area.D;
    private SpaceBridge bridge;
    private File rootC,rootD;
    private volatile boolean closed;
    private boolean busy;
    private int generation;
    private List<Entry> entries=Collections.emptyList();
    private Offer offer;
    private final Runnable expire=()->cancel("Confirmation expired. Choose the file again.");

    DeskShare(DeskWeb web, DeskStorage storage) {
        super(web.getContext());
        desktop=web;this.storage=storage;
        setOrientation(VERTICAL);setBackgroundColor(Color.WHITE);
        tabs=row(0xffedf4fc);tabs.setPadding(dp(6),dp(5),dp(6),dp(5));addView(tabs,-1,-2);
        c=button(tabs,"Local Disk (C:)",()->select(Area.C));
        d=button(tabs,"Library (D:)",()->select(Area.D));
        phone=button(tabs,"This device",()->select(Area.DEVICE));
        guest=button(tabs,"Android Space",()->select(Area.DOWNLOAD));
        guest.setVisibility(DeskStream.spaces.hasFiles()?VISIBLE:GONE);
        address=label(15,0xff174879);address.setTypeface(Typeface.DEFAULT_BOLD);
        address.setPadding(dp(13),dp(9),dp(13),dp(5));addView(address,-1,-2);
        description=label(13,0xff415c73);description.setPadding(dp(13),0,dp(13),dp(9));addView(description,-1,-2);
        list=new ListView(getContext());list.setAdapter(adapter);list.setDividerHeight(1);
        list.setOnItemClickListener((p,v,n,id)->{
            if(busy||n<0||n>=adapter.getCount())return;
            if(area==Area.DOWNLOAD)chooseRemote(remote.get(n));else choose(entries.get(n));
        });
        addView(list,new LayoutParams(-1,0,1));
        status=label(13,0xff193950);status.setBackgroundColor(0xfff4f8fd);
        status.setPadding(dp(12),dp(6),dp(12),dp(6));addView(status,-1,-2);
        actions=row(0xffedf4fc);actions.setPadding(dp(6),dp(4),dp(6),dp(4));addView(actions,-1,-2);
        address.setText("Shared folders");description.setText("Checking the active Windows workspace…");
        loading("Reading folders…");
        run(()->{
            rootD=storage.shareRoot(false);
            try{rootC=storage.shareRoot(true);}catch(IOException off){rootC=null;}
            SpaceBridge next;
            try{next=AndroidSpaceFiles.attachDevice(getContext(),rootC,rootD,true);}
            catch(IOException|SecurityException unavailable){
                try {next=AndroidSpaceFiles.attachDevice(getContext(),rootC,rootD,false);}
                catch(IOException|SecurityException off){
                    rootC=null;
                    try{next=AndroidSpaceFiles.attachDevice(getContext(),null,rootD,true);}
                    catch(IOException|SecurityException noDevice){
                        next=AndroidSpaceFiles.attachDevice(getContext(),null,rootD,false);
                    }
                }
            }
            bridge=next;
            android.util.Log.i("DeskShare","Mounted C="+next.connected(Area.C)+" D="+next.connected(Area.D)
                    +" Android="+next.connected(Area.DEVICE));
            done(()->select(Area.D));
        });
    }

    private interface Work {void execute() throws Exception;}
    private void run(Work work) {
        if(closed)return;
        try{
            files.execute(()->{
                if(closed)return;
                try{work.execute();}
                catch(Exception problem){
                    android.util.Log.w("DeskShare","Transfer rejected "+problem.getClass().getSimpleName());
                    boolean duplicate=problem instanceof java.nio.file.FileAlreadyExistsException;
                    boolean retry=usingLink&&!duplicate;
                    if(retry)linked.drop();
                    done(()->{
                        if(retry&&area==Area.DOWNLOAD){
                            remote=Collections.emptyList();
                            adapter.notifyDataSetChanged();
                        }
                        cancel(retry?"File unavailable. Check the USB link and refresh the folder.":duplicate?
                            "That name already exists. Rename the source and try again.":
                            "Cannot use this file. Check the folder, permissions, name and 64 MiB limit.");
                    });
                }
            });
        }catch(RejectedExecutionException ignored){}
    }
    private void done(Runnable result){
        ui.post(()->{if(!closed)result.run();});
    }
    private void current()throws IOException{
        if(closed || bridge==null || !rootD.equals(storage.shareRoot(false)))throw new IOException();
        if(rootC!=null&&!rootC.equals(storage.shareRoot(true)))throw new IOException();
    }
    private void loading(String text) {
        busy=true;status.setText(text);actions.removeAllViews();
        c.setEnabled(false);d.setEnabled(false);phone.setEnabled(false);guest.setEnabled(false);
        list.setEnabled(false);
    }
    private void select(Area selected) {
        if(bridge==null||selected!=Area.DOWNLOAD&&!bridge.connected(selected))return;
        area=selected;
        int ticket=++generation;
        usingLink=selected==Area.DOWNLOAD;
        address.setText(usingLink?"Android Space / Download / WinDeck":selected.label);
        description.setText(usingLink?
                "Tap a file to copy it to Windows. This folder belongs to the linked Android space.":
                selected==Area.DEVICE?
                "Tap a file to copy it to Windows. Only regular files in this Android folder are shown.":
                "Choose a file to copy to this device or export. The original stays in place.");
        entries=Collections.emptyList();remote=Collections.emptyList();adapter.notifyDataSetChanged();
        loading(usingLink?"Connecting to Android Space…":"Refreshing…");
        run(()->{
            current();
            List<Entry> snapshot=selected!=Area.DOWNLOAD?bridge.list(selected):Collections.emptyList();
            List<SpaceExchange.Item> other=selected==Area.DOWNLOAD?linked.connect().list():Collections.emptyList();
            done(()->{
                if(ticket!=generation)return;
                entries=snapshot;remote=other;adapter.notifyDataSetChanged();
                int count=adapter.getCount();
                showList(count==0?"This folder is empty.":count+(count==1?" file":" files"));
            });
        });
    }
    private void showList(String text){
        busy=false;usingLink=false;
        if(bridge==null){
            status.setText("Storage unavailable. Reopen Shared folders.");return;
        }
        list.setEnabled(true);
        c.setEnabled(bridge.connected(Area.C));d.setEnabled(bridge.connected(Area.D));
        phone.setEnabled(bridge.connected(Area.DEVICE));
        guest.setEnabled(DeskStream.spaces.hasFiles());
        guest.setVisibility(guest.isEnabled()||area==Area.DOWNLOAD?VISIBLE:GONE);
        mark(guest,area==Area.DOWNLOAD);
        mark(c,area==Area.C);mark(d,area==Area.D);mark(phone,area==Area.DEVICE);
        if(!c.isEnabled())text+="  C: Documents is unavailable.";
        status.setText(text);
        actions.removeAllViews();
        if(area==Area.C||area==Area.D)button(actions,"Import file…",()->picker(null));
        if(area!=Area.DOWNLOAD)button(actions,"Open folder",()->desktop.showShare(area));
        button(actions,"Refresh",()->select(area));
    }
    private void chooseRemote(SpaceExchange.Item item){
        loading(item.name+"   ·   "+size(item.bytes));
        if(bridge.connected(Area.C))button(actions,"Copy to C:",()->receive(item,Area.C));
        button(actions,"Copy to D:",()->receive(item,Area.D));
        button(actions,"Cancel",()->cancel("No file was copied."));
    }
    private void receive(SpaceExchange.Item item,Area destination){
        usingLink=true;
        loading("Checking destination…");
        run(()->{
            current();Offer next=linked.connect().receive(bridge,item,destination);
            done(()->preview(next));
        });
    }
    private void choose(Entry entry) {
        loading(entry.name+"   ·   "+size(entry.bytes));
        if(area==Area.DEVICE){
            if(bridge.connected(Area.C))button(actions,"Copy to C:",()->prepare(entry,Area.C));
            button(actions,"Copy to D:",()->prepare(entry,Area.D));
        }else{
            if(bridge.connected(Area.DEVICE))button(actions,"To this device",()->prepare(entry,Area.DEVICE));
            if(DeskStream.spaces.hasFiles())button(actions,"To Android Space",()->prepare(entry,Area.DOWNLOAD));
            button(actions,"Export as…",()->picker(entry));
        }
        button(actions,"Cancel",()->cancel("No file was copied."));
    }
    private void prepare(Entry entry,Area to){
        usingLink=to==Area.DOWNLOAD;
        loading("Checking destination…");
        run(()->{
            current();Offer next=to==Area.DOWNLOAD?linked.connect().send(bridge,entry):bridge.copy(entry,to);
            done(()->preview(next));
        });
    }
    private void picker(Entry entry){
        loading("Choose one local file in Android.");
        try{
            AndroidSpaceFiles.Picker pick=entry==null?AndroidSpaceFiles.importDocument(bridge,area):
                    AndroidSpaceFiles.exportDocument(bridge,entry);
            DeskSharePicker.open(desktop.ownerActivity(),this,pick);
        }catch(Exception denied){cancel("The Android file picker is unavailable.");}
    }
    void picked(AndroidSpaceFiles.Picker picker,int code,Intent data){
        if(closed)return;
        run(()->{
            current();
            Offer next=picker.result(getContext(),code,data);
            done(()->{
                if(next==null)cancel("Selection cancelled.");
                else preview(next);
            });
        });
    }
    private void preview(Offer next){
        offer=next;
        loading("From   "+next.source+"\nTo        "+next.destination+"\n"+size(next.bytes)+"   ·   The original stays in place.");
        ui.postDelayed(expire,120000);
        button(actions,"Copy file",()->confirm(next));
        button(actions,"Cancel",()->cancel("No file was copied."));
    }
    private void confirm(Offer next){
        if(next!=offer||closed)return;
        ui.removeCallbacks(expire);offer=null;
        loading("Copying…");
        final Area shown=area;
        final int ticket=generation;
        run(()->{
            current();
            SpaceBridge.Receipt saved=next.confirm();
            android.util.Log.i("DeskShare","Copied "+saved.bytes+" bytes");
            // A successful import changes the current local list. Re-read on the file
            // worker, and report the copy independently of any refresh failure.
            List<Entry> latest=null;
            boolean changed=shown!=Area.DOWNLOAD && saved.destination.startsWith(shown.label+"/");
            if(changed)try{latest=bridge.list(shown);}catch(IOException|SecurityException unavailable){}
            List<Entry> snapshot=latest;
            done(()->{
                desktop.downloadsChanged();
                if(ticket!=generation||shown!=area)return;
                if(snapshot!=null){entries=snapshot;adapter.notifyDataSetChanged();}
                showList("Copied "+size(saved.bytes)+" to "+saved.destination+"."
                        +(changed&&snapshot==null?" Refresh to see the new file.":""));
            });
        });
    }
    private void cancel(String text){
        Offer old=offer;offer=null;
        ui.removeCallbacks(expire);
        if(old!=null)run(old::cancel);
        if(!closed)showList(text);
    }
    @Override public void close(){
        if(closed)return;
        closed=true;generation++;ui.removeCallbacks(expire);linked.close();
        files.execute(()->{if(offer!=null)offer.cancel();if(bridge!=null)bridge.close();});
        files.shutdown();
    }
    private int dp(int px){return Math.round(px*getResources().getDisplayMetrics().density);}
    private static String size(long bytes){return bytes==1?"1 byte":bytes+" bytes";}
    private TextView label(int size,int color){
        TextView t=new TextView(getContext());t.setTextSize(size);t.setTextColor(color);return t;
    }
    private LinearLayout row(int bg){
        LinearLayout r=new LinearLayout(getContext());r.setOrientation(HORIZONTAL);r.setBackgroundColor(bg);return r;
    }
    private Button button(LinearLayout row,String name,Runnable fn){
        Button b=new Button(getContext());b.setTextSize(14);b.setText(name);b.setAllCaps(false);
        b.setMinHeight(dp(38));b.setMinimumHeight(dp(38));b.setGravity(Gravity.CENTER);b.setPadding(dp(4),dp(4),dp(4),dp(4));
        b.setOnClickListener(ignored->fn.run());
        LayoutParams layout=new LayoutParams(0,-2,1);layout.setMargins(dp(3),0,dp(3),0);row.addView(b,layout);
        mark(b,false);return b;
    }
    private void mark(Button b,boolean selected){
        GradientDrawable shape=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                selected?new int[]{0xffe3f4ff,0xffa7dbff}:new int[]{0xffffffff,0xffe6edf4});
        shape.setStroke(dp(1),selected?0xff4084bc:0xff9fb4c6);
        shape.setCornerRadius(dp(3));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x25308ddb),shape,null));
        b.setTextColor(b.isEnabled()?0xff112e4a:0xff8393a3);
    }
    private final class Rows extends BaseAdapter {
        @Override public int getCount(){return area==Area.DOWNLOAD?remote.size():entries.size();}
        @Override public Object getItem(int i){return area==Area.DOWNLOAD?remote.get(i):entries.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public View getView(int n,View previous,ViewGroup parent){
            TextView t=previous instanceof TextView?(TextView)previous:label(15,0xff172732);
            t.setPadding(dp(14),dp(12),dp(10),dp(12));
            t.setMinHeight(dp(46));
            if(area==Area.DOWNLOAD){
                SpaceExchange.Item item=remote.get(n);
                t.setText(item.name+"     ·     "+size(item.bytes));
                return t;
            }
            Entry item=entries.get(n);
            t.setText(item.name+"     ·     "+size(item.bytes));
            return t;
        }
    }
}
