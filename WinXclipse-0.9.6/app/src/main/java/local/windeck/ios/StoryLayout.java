// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;
import static local.windeck.ios.MachImage.*;

/** Read the reviewed Interface Builder source. No nib bytecode, DTDs or external resources. */
final class StoryLayout {
    final String controller,title,sceneName,sceneDelegate;
    final Map<String,Long> constraintOutlets=new LinkedHashMap<>();
    final boolean hasFields,modern;
    final int padTop;
    final int width,height,background;
    final Item[] items;
    static final long FIRST=0x2000;
    static final class Item {
        final String outlet,setter,action,text,placeholder;
        final int x,y,w,h,font,lines,bg,fg;
        final boolean button,field,centered,slider,onEnd;
        final int minimum,maximum,start;
        final long handle;
        Item(long handle,Node element,String vc,String outlet,ObjCTypes.Kind type,int width,int height,
                boolean archivedFrames,boolean modern) {
            this.handle=handle;
            this.outlet=outlet;
            setter=outlet==null?null:setter(outlet);
            if(setter!=null)type.method(setter,"v24@0:8@16");
            button=element.tag.equals("button");
            field=element.tag.equals("textField");
            slider=modern && element.tag.equals("slider");
            centered=button || "center".equals(element.attrs.get("textAlignment"));
            placeholder=field?element.attr("placeholder"):"";
            require((button || field || slider || element.tag.equals("label")) &&
                (archivedFrames || "YES".equals(element.attr("fixedFrame"))),"LAYOUT_CONTROL");
            if(field){
                String keyboard=element.one("textInputTraits").attr("keyboardType");
                require(outlet!=null && ("decimalPad".equals(keyboard) ||
                        modern && ("phonePad".equals(keyboard) || "numberPad".equals(keyboard))),"LAYOUT_FIELD");
            }
            Node rect=element.one("rect");
            x=rect.integer("x",0,width);y=rect.integer("y",0,height);
            w=rect.integer("width",8,width-x);h=rect.integer("height",8,height-y);
            Node config=modern && button?element.one("buttonConfiguration"):null;
            Node fragment=config==null?null:config.one("attributedString").one("fragment");
            if(fragment!=null){
                Node fontNode=null;
                for(Node a:fragment.one("attributes").children)if(a.tag.equals("font") && "NSFont".equals(a.attr("key"))){
                    require(fontNode==null,"CONFIG_FONT");fontNode=a;
                }
                require(fontNode!=null && "configuration".equals(config.attr("key")) && "plain".equals(config.attr("style"))
                        && "attributedTitle".equals(config.one("attributedString").attr("key")),"CONFIG_TITLE");
                font=fontNode.integer("size",8,64);
                bg=config.one("backgroundConfiguration").color("backgroundColor",0xff007aff);
            } else {
                font=slider?16:element.one("fontDescription").integer("pointSize",8,96);
                bg=element.color("backgroundColor",0);
            }
            minimum=slider?element.integer("minValue",0,999):0;
            maximum=slider?element.integer("maxValue",minimum+1,1000):0;
            start=slider?element.integer("value",minimum,maximum):0;
            lines=button || !element.attrs.containsKey("numberOfLines") ? 1:element.integer("numberOfLines",1,6);
            if(button || slider) {
                onEnd=false;
                Node actionNode=element.one("connections").one("action");
                require((slider?"valueChanged":"touchUpInside").equals(actionNode.attr("eventType"))
                        && vc.equals(actionNode.attr("destination")),"LAYOUT_ACTION");
                action=actionNode.attr("selector");
                require(action.matches("[A-Za-z_][A-Za-z_0-9]{0,62}:"),"LAYOUT_SELECTOR");
                type.method(action,"v24@0:8@16");
                if(slider) {
                    require(w>=72 && h>=24 && outlet!=null && !element.attrs.containsKey("continuous"),"SLIDER_FRAME");
                    text="";fg=element.color("minimumTrackTintColor",0xff007aff);
                } else {
                    Node state=element.one("state");
                    require("normal".equals(state.attr("key")),"LAYOUT_ACTION");
                    text=fragment==null?state.attr("title"):fragment.attr("content");
                    fg=fragment==null?state.color("titleColor",0xff007aff):config.color("baseForegroundColor",0xffffffff);
                }
            } else if(field) {
                text="";fg=element.color("textColor",0xff161b23);
                Node links=element.maybe("connections");
                if(links==null){action=null;onEnd=false;}
                else {
                    Node node=links.one("action");
                    onEnd=modern && "editingDidEnd".equals(node.attr("eventType"));
                    require((onEnd || "editingChanged".equals(node.attr("eventType"))) && vc.equals(node.attr("destination")),"LAYOUT_EDIT");
                    action=node.attr("selector");
                    type.method(action,"v24@0:8@16");
                }
            } else {
                action=null;onEnd=false;
                text=element.attr("text");
                fg=element.color("textColor",0xff000000);
            }
            require(text.length()<=24,"LAYOUT_TEXT");
        }
        boolean hit(double px,double py){return px>=x && px<x+w && py>=y && py<y+h;}
    }
    static String setter(String outlet){return "set"+Character.toUpperCase(outlet.charAt(0))+outlet.substring(1)+":";}
    private static final class Node {
        final String tag;
        final Map<String,String> attrs=new HashMap<>();
        final List<Node> children=new ArrayList<>();
        Node(String tag){this.tag=tag;}
        String attr(String key){
            String v=attrs.get(key);
            require(v!=null && !v.isEmpty(),"LAYOUT_ATTRIBUTE");
            return v;
        }
        int integer(String key,int min,int max) {
            String s=attr(key);
            require(s.matches("[0-9]{1,4}([.]0)?"),"LAYOUT_INTEGER");
            int v=(int)Double.parseDouble(s);
            require(v>=min && v<=max,"LAYOUT_RANGE");
            return v;
        }
        Node maybe(String tag) {
            Node match=null;
            for(Node n:children)if(n.tag.equals(tag)){require(match==null,"LAYOUT_DUPLICATE");match=n;}
            return match;
        }
        Node one(String tag) {
            Node match=maybe(tag);
            require(match!=null,"LAYOUT_MISSING");
            return match;
        }
        private int channel(String k) {
            String s=attr(k);
            require(s.matches("[01]([.][0-9]{1,24})?"),"LAYOUT_COLOR");
            double v=Double.parseDouble(s);
            require(v<=1,"LAYOUT_COLOR");
            return (int)Math.round(v*255);
        }
        void resolveColors(Map<String,Node> colors) {
            if(tag.equals("color") && attrs.containsKey("systemColor")) {
                Node color=colors.get(attr("systemColor"));
                require(color!=null && !color.attrs.containsKey("systemColor"),"SCENE_COLOR");
                for(String k:new String[]{"red","green","blue","white","alpha"})
                    if(color.attrs.containsKey(k))attrs.put(k,color.attr(k));
            }
            for(Node n:children)n.resolveColors(colors);
        }
        int color(String key,int def) {
            for(Node c:children)if(c.tag.equals("color") && c.attr("key").equals(key)) {
                if("darkTextColor".equals(c.attrs.get("cocoaTouchSystemColor")))return 0xff000000;
                require(c.channel("alpha")==255,"LAYOUT_ALPHA");
                if(c.attrs.containsKey("white"))return 0xff000000|c.channel("white")*0x010101;
                return 0xff000000|c.channel("red")<<16|c.channel("green")<<8|c.channel("blue");
            }
            return def;
        }
    }
    private static final class Tree extends DefaultHandler {
        private final Node root=new Node("root");
        private final Deque<Node> parents=new ArrayDeque<>();
        private final Set<String> ids=new HashSet<>();
        private int nodes;
        final boolean modern;
        Tree(boolean modern){this.modern=modern;parents.push(root);}
        @Override public InputSource resolveEntity(String pub,String sys) throws SAXException {
            throw new SAXException("external reference");
        }
        @Override public void processingInstruction(String target,String data) throws SAXException {
            throw new SAXException("processing instruction");
        }
        @Override public void characters(char[] chars,int at,int n) {
            for(int i=at;i<at+n;i++)require(chars[i]<=32,"LAYOUT_CONTENT");
        }
        @Override public void startElement(String uri,String local,String name,Attributes attrs) {
            require(++nodes<=512 && parents.size()<=14 && attrs.getLength()<=32,"LAYOUT_SIZE");
            switch(name) {
                case "document":case "dependencies":case "plugIn":case "scenes":case "scene":case "objects":
                case "viewController":case "layoutGuides":case "viewControllerLayoutGuide":case "view":case "rect":
                case "autoresizingMask":case "subviews":case "button":case "label":case "fontDescription":
                case "state":case "connections":case "outlet":case "action":case "nil":case "color":
                case "textField":case "accessibility":case "textInputTraits":case "constraints":case "constraint":
                case "navigationItem":case "navigationController":case "navigationBar":case "segue":
                case "deployment":case "point":
                case "placeholder":case "simulatedMetricsContainer":case "simulatedStatusBarMetrics":
                case "simulatedOrientationMetrics":case "simulatedScreenMetrics":break;
                case "variation":case "slider":case "buttonConfiguration":case "backgroundConfiguration":
                case "attributedString":case "fragment":case "attributes":case "font":case "paragraphStyle":
                case "viewLayoutGuide":case "resources":case "image":case "systemColor":case "device":case "capability":
                    require(modern,"LAYOUT_ELEMENT");break;
                default:throw fault("LAYOUT_ELEMENT");
            }
            Node node=new Node(name);
            for(int i=0;i<attrs.getLength();i++) {
                String k=attrs.getQName(i),v=attrs.getValue(i);
                require(k.length()<=64 && v.length()<=128 && node.attrs.put(k,v)==null,"LAYOUT_FIELDS");
                if(k.equals("id"))require(ids.add(v),"LAYOUT_ID");
                require(!k.equals("customClass") || name.equals("viewController"),"LAYOUT_CUSTOM_CLASS");
            }
            parents.peek().children.add(node);
            parents.push(node);
        }
        @Override public void endElement(String uri,String local,String name){parents.pop();}
    }
    private static Node parse(byte[] scene,boolean modern) {
        require(scene!=null && scene.length>0 && scene.length<=DeckBundle.MAX_STORYBOARD_BYTES,"LAYOUT_SIZE");
        for(byte b:scene)require((b>=32 && b<=126 && b!='&') || b==9 || b==10 || b==13,"LAYOUT_BYTES");
        String s=new String(scene,StandardCharsets.US_ASCII);
        require(s.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"") && !s.replace("<!--","").contains("<!")
                && s.indexOf("<?",1)<0,"LAYOUT_XML");
        Tree t=new Tree(modern);
        try {
            SAXParserFactory factory=SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setValidating(false);
            factory.newSAXParser().parse(new ByteArrayInputStream(scene),t);
        } catch(IllegalArgumentException bad){throw bad;}
        catch(Exception bad){throw fault("LAYOUT_PARSE");}
        return t.root.one("document");
    }
    StoryLayout(byte[] scene,ObjCTypes types) {this(scene,types,null,null);}
    StoryLayout(byte[] scene,ObjCTypes types,String config,String delegate) {
        sceneName=config;sceneDelegate=delegate;
        modern=delegate!=null;
        Node doc=parse(scene,modern);
        if(modern) {
            Map<String,Node> colors=new HashMap<>();
            for(Node n:doc.one("resources").children) {
                if(n.tag.equals("systemColor"))require(colors.size()<16 && colors.put(n.attr("name"),n.one("color"))==null,"SCENE_COLOR");
                else require(n.tag.equals("image") && "system".equals(n.attr("catalog")) && n.children.isEmpty(),"SCENE_RESOURCE");
            }
            doc.resolveColors(colors);
            ObjCTypes.Kind kind=types.names.get(delegate);
            require(kind!=null && kind.parent==ObjCTypes.RESPONDER,"SCENE_DELEGATE");
            kind.method("scene:willConnectToSession:options:","v40@0:8@16@24@32");
        }
        require(doc.attr("type").equals("com.apple.InterfaceBuilder3.CocoaTouch.Storyboard.XIB")
                && doc.attr("targetRuntime").equals("iOS.CocoaTouch"),"LAYOUT_TYPE");
        Node vc=null,nav=null;
        for(Node section:doc.one("scenes").children) {
            Node objects=section.one("objects");
            if(objects.maybe("navigationController")!=null) {
                require(nav==null && objects.maybe("viewController")==null,"LAYOUT_NAV");
                nav=objects.one("navigationController");
            } else {require(vc==null,"LAYOUT_VC");vc=objects.one("viewController");}
        }
        require(vc!=null,"LAYOUT_VC");
        String id=vc.attr("id"),start=doc.attr("initialViewController");
        if(nav==null) {require(id.equals(start),"LAYOUT_INITIAL");title=null;}
        else {
            Node segue=nav.one("connections").one("segue");
            require(nav.attr("id").equals(start) && "relationship".equals(segue.attr("kind"))
                    && "rootViewController".equals(segue.attr("relationship")) && id.equals(segue.attr("destination")),"LAYOUT_ROOT");
            title=vc.one("navigationItem").attr("title");
            require(title.length()<=32,"LAYOUT_TITLE");
        }
        controller=vc.attr("customClass");
        ObjCTypes.Kind kind=types.names.get(controller);
        require(kind!=null && kind.parent==ObjCTypes.CONTROLLER,"LAYOUT_CONTROLLER");
        kind.method("viewDidLoad","v16@0:8");
        Node view=vc.one("view"),bounds=view.one("rect");
        width=bounds.integer("width",120,640);
        height=bounds.integer("height",120,modern?896:640);
        padTop=modern?height-316:304;
        require(width*height<=(modern?360000:240000) && bounds.integer("x",0,0)==0 && bounds.integer("y",0,0)==0,"LAYOUT_DIMENSIONS");
        background=view.color("backgroundColor",0xffffffff);
        Map<String,String> links=new HashMap<>();
        for(Node o:vc.one("connections").children) {
            String key=o.attr("property");
            require(o.tag.equals("outlet") && key.matches("[A-Za-z_][A-Za-z0-9_]{0,47}")
                    && !links.containsValue(key) && links.put(o.attr("destination"),key)==null,"LAYOUT_OUTLET");
        }
        List<Node> nodes=view.one("subviews").children;
        require(!nodes.isEmpty() && nodes.size()<=40,"LAYOUT_ITEMS");
        items=new Item[nodes.size()];
        int fields=0;
        for(int i=0;i<items.length;i++) {
            Node v=nodes.get(i);
            String outlet=links.remove(v.attr("id"));
            items[i]=new Item(FIRST+i,v,id,outlet,kind,width,height,nav!=null || modern,modern);
            if(items[i].field)fields++;
        }
        if(!links.isEmpty() && nav!=null) {
            for(Node row:view.one("constraints").children) {
                String out=links.remove(row.attr("id"));
                if(out!=null) {
                    kind.method(setter(out),"v24@0:8@16");
                    require(row.tag.equals("constraint") && constraintOutlets.size()<4,"LAYOUT_CONSTRAINT");
                    constraintOutlets.put(out,0x1200L+constraintOutlets.size());
                }
            }
        }
        require(links.isEmpty(),"LAYOUT_DESTINATION");
        hasFields=fields>0;
        if(modern) {
            require(hasFields && fields<=4 && width>=320 && width<=428 && height>=720 && nav==null,"SCENE_BOUNDS");
            int sliders=0;
            for(Item v:items) {
                if(v.field)require(v.y+v.h<=padTop && v.onEnd,"SCENE_FIELD");
                if(v.slider)require(++sliders<=4 && v.y+v.h<=padTop,"SLIDER_LIMIT");
                if(v.button)require(v.y>=padTop || v.y+v.h<=padTop,"SCENE_OCCLUSION");
            }
        } else if(hasFields) {
            require(fields<=4 && width==320 && height==568,"FORM_BOUNDS");
            for(Item v:items) {
                require(!v.button,"FORM_CONTROL");
                require(v.y+v.h<=padTop,"FORM_OCCLUSION");
            }
        }
        for(Item v:items)if(v.button || v.field || v.slider) {
            double x=v.x+v.w*.5,y=v.y+v.h*.5;
            require(hit(x,y)==v && (title==null || v.y>=64),"LAYOUT_OVERLAP");
        }
    }
    Item at(long handle) {
        return handle>=FIRST && handle<FIRST+items.length?items[(int)(handle-FIRST)]:null;
    }
    Item hit(double x,double y) {
        for(int i=items.length-1;i>=0;i--)if((items[i].button || items[i].field || items[i].slider) && items[i].hit(x,y))return items[i];
        return null;
    }
}
