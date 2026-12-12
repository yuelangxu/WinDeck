package com.winlator.cmod;

import android.app.Activity;
import android.app.Fragment;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.JSONObject;

/** Scope imports to the official runner's own app directory. Never extract or execute IPA content here. */
@SuppressWarnings("deprecation")
public final class DeskIos extends Fragment {
    static final String RUNNER="org.touchhle.android";
    private static final String AUTH=RUNNER+".provider", FOLDER="root/touchHLE_apps";
    private static final int PICK=212;
    private static final String TAG="WinDeck.TouchHLE.Import";
    private DeskWeb web;
    private DeskStorage storage;
    private String path;
    private int seq;
    public DeskIos(){}
    private static boolean valid(Uri tree){
        return tree!=null&&"content".equals(tree.getScheme())&&AUTH.equals(tree.getAuthority())&&
               DocumentsContract.isTreeUri(tree)&&FOLDER.equals(DocumentsContract.getTreeDocumentId(tree));
    }
    static void inspect(Activity owner,DeskWeb web,DeskStorage storage,String path,int seq){
        DeckEngine.work.execute(()->{
            try{
                boolean directory=path.endsWith(".app");
                File ipa=directory?null:source(storage,path);
                if(directory||ipa.length()<=local.windeck.ios.DeckBundle.MAX_IPA_BYTES){
                    try{
                        local.windeck.ios.DeckBundle bundle=LabIosProgram.read(storage,owner.getCacheDir(),path);
                        JSONObject ready=new JSONObject().put("seq",seq).put("approved",bundle.name);
                        web.post(()->web.iosEvent(ready));return;
                    }catch(IOException|IllegalArgumentException unsupported){
                        if(directory){
                            storage.mediaFile(path+"/Contents/Info.plist");
                            JSONObject mac=new JSONObject().put("seq",seq).put("mac",true);
                            web.post(()->web.iosEvent(mac));return;
                        }
                    }
                }
                JSONObject data=DeskIpa.inspect(ipa);
                data.put("seq",seq).put("installed",owner.getPackageManager().getLaunchIntentForPackage(RUNNER)!=null);
                web.post(()->web.iosEvent(data));
            }catch(Exception e){web.post(()->web.iosNotice(seq,"Unsupported or damaged app. Check the file format and storage access.",false));}
        });
    }
    private static File source(DeskStorage storage,String path)throws IOException{
        File f=storage.mediaFile(path);
        if(!f.getName().toLowerCase(Locale.ROOT).endsWith(".ipa")||f.length()<1||f.length()>(2L<<30))
            throw new IOException("Unsupported file.");
        return f;
    }
    static void choose(Activity owner,DeskWeb web,DeskStorage storage,String path,int seq){
        try{
            for(UriPermission grant:owner.getContentResolver().getPersistedUriPermissions()){
                if(grant.isReadPermission()&&grant.isWritePermission()&&valid(grant.getUri())){
                    transfer(owner,web,storage,path,seq,grant.getUri());return;
                }
            }
            if(owner.getFragmentManager().findFragmentByTag(TAG)!=null)return;
            DeskIos f=new DeskIos();f.web=web;f.path=path;f.storage=storage;f.seq=seq;
            owner.getFragmentManager().beginTransaction().add(f,TAG).commitNow();
            try{
                f.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri(AUTH,FOLDER))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),PICK);
            }catch(RuntimeException e){f.detach();throw e;}
        }catch(Exception e){web.iosNotice(seq,"Open touchHLE once, then select its touchHLE_apps folder.",false);}
    }
    private void detach(){
        if(isAdded())getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
    }
    @Override public void onActivityResult(int code,int status,Intent result){
        if(code!=PICK)return;
        try{
            if(web==null||storage==null||!isAdded())return;
            Uri tree=status==Activity.RESULT_OK&&result!=null?result.getData():null;
            if(!valid(tree)){
                web.iosNotice(seq,"Import cancelled. Choose only touchHLE / touchHLE_apps.",false);return;
            }
            try{
                getActivity().getContentResolver().takePersistableUriPermission(tree,
                   Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }catch(SecurityException transientOnly){}
            transfer(getActivity(),web,storage,path,seq,tree);
        }catch(Exception e){if(web!=null)web.iosNotice(seq,"Unable to use the selected folder.",false);}
        finally{detach();}
    }
    private static byte[] stream(InputStream input,OutputStream output,long size)throws Exception{
        if(input==null)throw new IOException();
        MessageDigest digest=MessageDigest.getInstance("SHA-256");long count=0;
        byte[] buffer=new byte[65536];
        for(int n;(n=input.read(buffer))!=-1;){
            count+=n;if(count>size)throw new IOException();
            digest.update(buffer,0,n);if(output!=null)output.write(buffer,0,n);
        }
        if(count!=size)throw new IOException();
        return digest.digest();
    }
    private static void transfer(Context owner,DeskWeb web,DeskStorage storage,String path,int seq,Uri tree){
        Context app=owner.getApplicationContext();
        web.iosNotice(seq,"Checking the package and touchHLE library…",false);
        DeckEngine.work.execute(()->{
            File tmp=null;Uri created=null;
            ContentResolver cr=app.getContentResolver();String message;boolean ok=false;
            try{
                File original=source(storage,path);long size=original.length();
                String name=original.getName();
                if(name.contains("\\")||name.length()>200||name.startsWith("."))throw new IOException();
                tmp=File.createTempFile("wd-ios-",".ipa",app.getCacheDir());
                byte[] digest;
                try(InputStream in=Files.newInputStream(original.toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
                    OutputStream out=new FileOutputStream(tmp)){digest=stream(in,out,size);}
                if(!DeskIpa.inspect(tmp).getBoolean("candidate"))throw new IOException();
                String id=null;
                try(Cursor c=cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,FOLDER),
                    new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null,null,null)){
                    if(c==null)throw new IOException();
                    while(c.moveToNext()){
                        if(name.equals(c.getString(1))){id=c.getString(0);break;}
                    }
                }
                Uri file;
                if(id!=null)file=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                else{
                    created=DocumentsContract.createDocument(cr,DocumentsContract.buildDocumentUriUsingTree(tree,FOLDER),
                            "application/octet-stream",name);
                    if(created==null)throw new IOException();
                    file=created;
                    try(InputStream in=new FileInputStream(tmp);OutputStream out=cr.openOutputStream(created,"w")){
                        if(out==null||!MessageDigest.isEqual(digest,stream(in,out,size)))throw new IOException();
                    }
                }
                try(InputStream in=cr.openInputStream(file)){
                    if(!MessageDigest.isEqual(digest,stream(in,null,size)))throw new IOException();
                }
                created=null;ok=true;
                message="Verified in touchHLE. Select the app in its picker. If the picker was already open, restart it first.";
            }catch(Exception e){
                message="Import failed. Check free space and folder access. If a different file has this name, rename this copy.";
            }finally{
                if(tmp!=null)tmp.delete();
                if(created!=null)try{DocumentsContract.deleteDocument(cr,created);}catch(Exception ignored){}
            }
            final boolean done=ok;final String detail=message;
            web.post(()->web.iosNotice(seq,detail,done));
        });
    }
}
