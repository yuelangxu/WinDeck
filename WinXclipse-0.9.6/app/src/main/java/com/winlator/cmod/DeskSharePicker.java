package com.winlator.cmod;

import android.app.Activity;
import android.app.Fragment;
import android.content.Intent;
import com.winlator.cmod.space.AndroidSpaceFiles;

/** One short-lived, system-controlled selection. No persisted access or guest-supplied URI. */
@SuppressWarnings("deprecation")
public final class DeskSharePicker extends Fragment {
    private static final String TAG="WinDeck.Share.Picker";
    private DeskShare owner;
    private AndroidSpaceFiles.Picker picker;
    public DeskSharePicker(){}
    static void open(Activity host,DeskShare owner,AndroidSpaceFiles.Picker picker){
        if(host.getFragmentManager().findFragmentByTag(TAG)!=null)throw new IllegalStateException();
        DeskSharePicker fragment=new DeskSharePicker();
        fragment.owner=owner;fragment.picker=picker;
        host.getFragmentManager().beginTransaction().add(fragment,TAG).commitNow();
        try{fragment.startActivityForResult(picker.intent(),137);}
        catch(RuntimeException error){fragment.remove();throw error;}
    }
    @Override public void onActivityResult(int code,int result,Intent data) {
        if(code!=137)return;
        try{if(owner!=null&&picker!=null&&isAdded())owner.picked(picker,result,data);}
        finally{remove();}
    }
    private void remove(){
        owner=null;picker=null;
        if(isAdded())getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
    }
}
