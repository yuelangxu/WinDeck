package com.winlator.cmod;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.winlator.cmod.xenvironment.ImageFs;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Select Wine dialog metrics before wineserver starts. Never change the Android display density. */
final class DeskDensity {
    private DeskDensity(){}
    static boolean choice(String value){
        return "0".equals(value)||"96".equals(value)||"120".equals(value)||"144".equals(value)
                ||"168".equals(value)||"192".equals(value);
    }
    static int auto(int width,int height){
        int w=Math.max(width,height),h=Math.min(width,height);
        return w>=1920&&h>=1080?144:w>=1440&&h>=900?120:96;
    }
    private static int existing(Context context){
        File user=new File(ImageFs.find(context).getRootDir(),ImageFs.WINEPREFIX+"/user.reg");
        if(!user.isFile())return 0;
        try(BufferedReader input=new BufferedReader(new InputStreamReader(
                new FileInputStream(user),StandardCharsets.UTF_8),32768)){
            boolean desktop=false;
            String s;
            while((s=input.readLine())!=null){
                if(s.startsWith("[")){
                    if(desktop)break;
                    desktop=s.startsWith("[Control Panel\\\\Desktop]");
                }
                if(desktop&&s.startsWith("\"LogPixels\"=")){
                    if(!s.matches("\"LogPixels\"=dword:[a-fA-F0-9]{8}"))return -1;
                    return Integer.parseInt(s.substring(s.length()-8),16);
                }
            }
            return 0;
        }catch(IOException|RuntimeException e){return -1;}
    }
    static int apply(Context c,int width,int height){
        SharedPreferences prefs=DeskWorkspace.prefs(c);
        int requested=prefs.getInt("wineDpi",0);
        int before=existing(c);
        if(requested==0){
            // Respect a density set in winecfg unless WinDeck owns this value.
            if(before!=0&&before!=96&&before!=prefs.getInt("lastWineDpi",0))return 0;
            requested=auto(width,height);
        }
        if(!choice(Integer.toString(requested)))return 0;
        Log.i("DeskFrame","Wine DPI "+before+" -> "+requested);
        prefs.edit().putInt("lastWineDpi",requested).apply();
        return requested;
    }
}
