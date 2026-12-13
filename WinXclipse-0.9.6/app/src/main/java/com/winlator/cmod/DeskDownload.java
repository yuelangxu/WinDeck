package com.winlator.cmod;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Attachment naming belongs to the desktop. It must not change an ELF, a
 * package or a document into a Windows file just because of its MIME type. */
final class DeskDownload {
    private static final Pattern UTF8=Pattern.compile("(?i)(?:^|;)\\s*filename\\*\\s*=\\s*UTF-8'[^']*'([^;]+)");
    private static final Pattern PLAIN=Pattern.compile("(?i)(?:^|;)\\s*filename\\s*=\\s*(?:\"([^\"]+)\"|([^;]+))");
    private static final Pattern INVALID=Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cf}]");
    private static final Pattern RESERVED=Pattern.compile("(?i)(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³]) *(\\..*)?|Android|System Volume Information");
    private DeskDownload(){}
    private static String header(String content){
        if(content==null||content.length()>8192)return null;
        Matcher utf=UTF8.matcher(content),plain=PLAIN.matcher(content);
        if(utf.find())try{
            String name=URLDecoder.decode(utf.group(1).trim().replace("+","%2B"),"UTF-8");
            if(!name.isEmpty())return name;
        }catch(Exception invalid){/* Try the ASCII fallback. */}
        if(plain.find())return plain.group(1)!=null?plain.group(1):plain.group(2).trim();
        return null;
    }
    static String filename(String path,String disposition,String guess){
        String name=header(disposition);
        if(name==null||name.isEmpty()){
            // A real URL basename wins over a platform-generated .bin or .zip.
            String last=path==null?"":path.trim();
            String safe=guess==null?"":guess;
            if(last.contains(".")||safe.isEmpty()||safe.equals(last+".bin"))name=last;
            else name=safe;
        }
        int slash=Math.max(name.lastIndexOf('/'),name.lastIndexOf('\\'));
        if(slash>=0)name=name.substring(slash+1);
        name=INVALID.matcher(name).replaceAll("_").replaceAll("^[ .-]+|[ .]+$","");
        int dot=name.lastIndexOf('.');
        String low=name.toLowerCase(Locale.ROOT);
        if(low.matches(".*\\.tar\\.(gz|xz|bz2|zst|lz4)$"))dot=low.lastIndexOf(".tar.");
        String end=dot>0&&name.length()-dot<=18?name.substring(dot):"";
        String stem=name.substring(0,name.length()-end.length());
        if(stem.codePointCount(0,stem.length())>100)stem=stem.substring(0,stem.offsetByCodePoints(0,100));
        while((stem+end).getBytes(StandardCharsets.UTF_8).length>222)
            stem=stem.substring(0,stem.offsetByCodePoints(stem.length(),-1));
        stem=stem.replaceAll("[ .]+$","");
        if(stem.isEmpty())stem="Download";
        if(RESERVED.matcher(stem).matches())stem="_"+stem;
        return stem+end;
    }
}

