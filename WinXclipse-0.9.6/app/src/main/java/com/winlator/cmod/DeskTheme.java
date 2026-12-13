package com.winlator.cmod;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Closed resources and preferences for the offline desktop, including local video seeking. */
final class DeskTheme {
    static final String WALL = "WinDeck.wallpaper.v1";
    private static final Pattern FILE = Pattern.compile(
        "(?:mac/(?:golden/|sequoia/|leopard/)?|wallpapers/|win11/)[A-Za-z0-9_-]+(?:[.][A-Za-z0-9_-]+){0,4}[.](png|jpg|webp|svg|mp4)");
    private static final Pattern RANGE = Pattern.compile("(?i)bytes=([0-9]{0,18})-([0-9]{0,18})");

    static boolean accepts(String id) {
        if (id==null) return false;
        switch (id) {
            case "aero": case "meadow": case "win11": case "win95": case "win98": case "win2000":
            case "mac": case "mac-golden": case "mac-sequoia": case "mac-leopard": return true;
            default: return false;
        }
    }

    static boolean preference(String key) {
        return WALL.equals(key) || "WinDeck.win11.start.v1".equals(key) || "WinDeck.mac.desktop.v1".equals(key) || "WinDeck.mac.widgets.v1".equals(key);
    }

    static String mime(String name) {
        if (name==null || name.length()>160) return null;
        switch (name) {
            case "mac/styles.js": case "wallpapers/list.js": return "text/javascript";
            case "mac/styles.css": return "text/css";
        }
        Matcher m=FILE.matcher(name);
        if (!m.matches()) return null;
        switch (m.group(1)) {
            case "mp4": return name.startsWith("wallpapers/") ? "video/mp4" : null;
            case "jpg": return "image/jpeg";
            case "webp": return "image/webp";
            case "png": return "image/png";
            case "svg": return "image/svg+xml";
            default: return null;
        }
    }

    static final class Range {
        final long first,count;
        final int status;
        Range(long start, long size, int code) {
            first=start;count=size;status=code;
        }
        String contentRange(long length) {
            return status==416 ? "bytes */"+length : "bytes "+first+"-"+(first+count-1)+"/"+length;
        }
        /** The descriptor's stream owns its fd. Deliver only the requested range, including under skip(). */
        InputStream slice(InputStream resource) throws IOException {
            try {
                long n=first;
                while (n>0) {
                    long skipped=resource.skip(n);
                    if (skipped>0) n-=skipped;
                    else if (resource.read()>=0) n--;
                    else throw new IOException("Asset shorter than declared.");
                }
            } catch (IOException | RuntimeException e) { resource.close(); throw e; }
            return new FilterInputStream(resource) {
                private long remaining=count;
                @Override public int read() throws IOException {
                    if (remaining==0) return -1;
                    int value=super.read();
                    if (value>=0) remaining--;
                    return value;
                }
                @Override public int read(byte[] dst,int offset,int len) throws IOException {
                    if (offset<0 || len<0 || len>dst.length-offset) throw new IndexOutOfBoundsException();
                    if (len==0) return 0;
                    if (remaining==0) return -1;
                    int n=in.read(dst,offset,(int)Math.min(remaining,len));
                    if (n>0) remaining-=n;
                    return n;
                }
                @Override public long skip(long n) throws IOException {
                    long skipped=in.skip(Math.max(0,Math.min(n,remaining)));
                    if (skipped>0) remaining-=skipped;
                    return skipped;
                }
                @Override public int available() throws IOException {
                    return (int)Math.min(remaining,in.available());
                }
                @Override public boolean markSupported(){return false;}
                @Override public void mark(int limit){}
                @Override public void reset() throws IOException{throw new IOException("Seek with a new range.");}
            };
        }
    }

    static Range range(String header,long size) {
        if (size<0) throw new IllegalArgumentException("Unknown resource size.");
        if (header==null) return new Range(0,size,200);
        Range denied=new Range(0,0,416);
        if (size==0 || header.length()>64) return denied;
        Matcher m=RANGE.matcher(header.trim());
        if (!m.matches()) return denied;
        String start=m.group(1),end=m.group(2);
        if (start.isEmpty()) {
            if (end.isEmpty()) return denied;
            long count=Math.min(size,Long.parseLong(end));
            return count==0?denied:new Range(size-count,count,206);
        }
        long pos=Long.parseLong(start);
        long last=end.isEmpty()?size-1:Math.min(size-1,Long.parseLong(end));
        return pos>last?denied:new Range(pos,last-pos+1,206);
    }
    private DeskTheme(){}
}
