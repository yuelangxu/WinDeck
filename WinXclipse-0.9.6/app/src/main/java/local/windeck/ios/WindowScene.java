// SPDX-License-Identifier: MIT
package local.windeck.ios;

import static local.windeck.ios.MachImage.require;

/** A single reviewed application-role window. No UIKit objects or host resources escape this session. */
final class WindowScene {
    static final long CONFIG=0x1300, ROLE=0x1301, SESSION=0x1302, OPTIONS=0x1303, SCENE=0x1304, WHITE=0x1305;
    private static final long LAYERS=0x1400;
    private final StoryApp app;
    private final StoryLayout layout;
    private long delegate;
    private boolean initialized;
    final int[] borderWidth,borderColor;
    final float[] values;
    WindowScene(StoryApp app,StoryLayout layout) {
        this.app=app;this.layout=layout;
        int n=layout.items.length;
        values=new float[n];borderWidth=new int[n];borderColor=new int[n];
        for(int i=0;i<n;i++)values[i]=layout.items[i].start;
    }
    void connect(Display f) {
        long result=app.send(app.delegate,"application:configurationForConnectingSceneSession:options:",
                "@40@0:8@16@24@32",StoryApp.APPLICATION,SESSION,OPTIONS,0,f);
        require(initialized && result==CONFIG && delegate==0,"SCENE_CONFIG");
        ObjCTypes.Kind cls=app.types.names.get(layout.sceneDelegate);
        require(cls!=null && cls.parent==ObjCTypes.RESPONDER && cls!=app.heap.kind(app.delegate),"SCENE_DELEGATE");
        delegate=app.heap.alloc(cls);
        app.send(delegate,"setWindow:","v24@0:8@16",StoryApp.WINDOW,0,f);
        app.send(delegate,"scene:willConnectToSession:options:","v40@0:8@16@24@32",SCENE,SESSION,OPTIONS,0,f);
    }
    void notify(String selector,Display f) {
        if(app.heap.kind(delegate).methods.containsKey(selector))app.send(delegate,selector,"v24@0:8@16",SCENE,0,f);
    }
    boolean message(String key,long[] x,long[] fp) {
        long self=x[0],value=x[2];
        StoryLayout.Item item=layout.at(self);
        if(self==SESSION && key.equals("role"))x[0]=ROLE;
        else if(self==CONFIG && key.equals("initWithName:sessionRole:")) {
            require(!initialized && app.heap.string(value).equals(layout.sceneName) && x[3]==ROLE,"SCENE_ROLE");
            initialized=true;
        } else if(self==ObjCTypes.COLOR && key.equals("whiteColor"))x[0]=WHITE;
        else if(item!=null && key.equals("layer"))x[0]=LAYERS+self-StoryLayout.FIRST;
        else if(self>=LAYERS && self<LAYERS+values.length) {
            int i=(int)(self-LAYERS);
            if(key.equals("setBorderColor:")) {
                require(value==WHITE,"LAYER_COLOR");borderColor[i]=0xffffffff;
            } else if(key.equals("setBorderWidth:")){
                double n=Display.arg(fp,0);
                require(n>=0 && n<=4 && n==(int)n,"LAYER_WIDTH");borderWidth[i]=(int)n;
            } else return false;
        } else if(item!=null && item.slider && key.equals("value"))
            fp[0]=Float.floatToRawIntBits(values[(int)(self-StoryLayout.FIRST)])&0xffffffffL;
        else return false;
        return true;
    }
    static int track(StoryLayout.Item item){return item.w-28;}
    static double share(StoryLayout.Item item,float value){return ((double)value-item.minimum)/(item.maximum-item.minimum);}
    void slide(int i,double x,Display f) {
        StoryLayout.Item item=layout.items[i];
        require(item.slider,"SLIDER_TARGET");
        double fraction=Math.max(0,Math.min(1,(x-item.x-14)/track(item)));
        float next=(float)(item.minimum+(item.maximum-item.minimum)*fraction);
        if(values[i]!=next) {
            values[i]=next;
            app.send(app.controller,item.action,"v24@0:8@16",item.handle,0,f);
        }
    }
}
