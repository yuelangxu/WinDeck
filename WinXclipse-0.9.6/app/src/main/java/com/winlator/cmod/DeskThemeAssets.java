package com.winlator.cmod;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/** Serves only the offline theme resources. No fallback to a file URL or a network endpoint. */
final class DeskThemeAssets {
    private DeskThemeAssets(){}
    static WebResourceResponse serve(AssetManager assets,String name,WebResourceRequest req) {
        String type=DeskTheme.mime(name);
        if(type==null)return null;
        String file="desktop/"+name;
        try {
            if (!"video/mp4".equals(type))
                return new WebResourceResponse(type,type.startsWith("text/")?"utf-8":null,assets.open(file));
            AssetFileDescriptor descriptor=assets.openFd(file);
            boolean handedOff=false;
            try {
                long size=descriptor.getLength();
                String request=null;
                for(Map.Entry<String,String> header:req.getRequestHeaders().entrySet())
                    if("Range".equalsIgnoreCase(header.getKey())) request=header.getValue();
                DeskTheme.Range part=DeskTheme.range(request,size);
                Map<String,String> headers=new LinkedHashMap<>();
                headers.put("Accept-Ranges","bytes");
                headers.put("Content-Length",Long.toString(part.count));
                if(part.status!=200)headers.put("Content-Range",part.contentRange(size));
                String reason=part.status==206?"Partial Content":part.status==416?"Range Not Satisfiable":"OK";
                InputStream stream;
                if(part.status==416||"HEAD".equals(req.getMethod()))stream=new ByteArrayInputStream(new byte[0]);
                else {
                    stream=part.slice(descriptor.createInputStream());
                    handedOff=true;
                }
                return new WebResourceResponse(type,null,part.status,reason,headers,stream);
            } finally { if(!handedOff)descriptor.close(); }
        } catch(IOException|RuntimeException error) {
            android.util.Log.w("DeskTheme","Cannot serve packaged "+type+" ("+error.getClass().getSimpleName()+")");
            return new WebResourceResponse("text/plain","utf-8",404,"Not Found",
                    java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
        }
    }
}
