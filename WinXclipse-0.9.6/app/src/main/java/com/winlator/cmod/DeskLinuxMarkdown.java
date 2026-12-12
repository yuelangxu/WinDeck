package com.winlator.cmod;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Exact Alpine cmark binary plus its musl dependency closure.
 * The result is HTML source, carried as inert UTF-8 text, never trusted markup.
 */
final class DeskLinuxMarkdown {
    private DeskLinuxMarkdown() {}
    static final int MAX_BYTES=16384;
    static final DeskLinuxApps.Filter FILTER=new DeskLinuxApps.Filter(
            "linuxmarkdown","text/plain",MAX_BYTES,65536,
            new DeskLinuxApps.Pin("ld-musl-aarch64.so.1",723480,
                    "42fb025bc758b76e60e7b3b0fcdcfab93b6ba1694b363244c2e8e6f51847e28c"),
            new DeskLinuxApps.Pin("cmark",67312,
                    "fcb9a64d22b4bde57248e4b2102168e04d837af37d195130311c951433774f4e"),
            new DeskLinuxApps.Pin("libcmark.so.0.31.1",198416,
                    "6c386d6a5c3b74ec959aa7af34389299ed2b56b9b02f87e339f6aee6e393efe1")) {
        @Override byte[] decode(byte[] raw) throws IOException {
            // Blank documents legitimately produce an empty result.
            String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            if (text.indexOf(0)>=0) throw new IOException("Invalid converter output.");
            return raw;
        }
    };

    static DeskLinuxApps.Job convert(String markdown) {
        return new DeskLinuxApps.Job(FILTER,markdown);
    }

    // Optional native preview input for Android Html.fromHtml ONLY. Construct a new
    // subset from literal tokens, dropping attributes, anchors, comments and images.
    // Never pass the original or the preview to WebView.loadData or innerHTML.
    static String forNativePreview(String source) throws IOException {
        if (source.length()>65536) throw new IOException("Preview too large.");
        StringBuilder out=new StringBuilder(source.length());
        int tags=0;
        for (int i=0;i<source.length();) {
            char ch=source.charAt(i++);
            if (ch!='<') { out.append(ch); continue; }
            int end=source.indexOf('>',i);
            if (end<0 || ++tags>1024) throw new IOException("Preview unavailable.");
            String tag=source.substring(i,end);
            i=end+1;
            switch (tag) {
                case "h1": case "/h1": case "h2": case "/h2": case "h3": case "/h3":
                case "h4": case "/h4": case "h5": case "/h5": case "h6": case "/h6":
                case "p": case "/p": case "em": case "/em": case "strong": case "/strong":
                case "blockquote": case "/blockquote": case "ul": case "/ul":
                case "li": case "/li": case "br": case "br /":
                    out.append('<').append(tag).append('>'); break;
                case "code": out.append("<tt>"); break;
                case "/code": out.append("</tt>"); break;
                case "pre": case "/pre": out.append("<br>"); break;
                case "hr /": out.append("<br>---<br>"); break;
                default:
                    if (tag.startsWith("img ")) out.append("[Image omitted]");
                    else if (tag.startsWith("code ")) out.append("<tt>");
            }
        }
        return out.toString();
    }
}
