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
    final String controller,title;
    final Map<String,Long> constraintOutlets=new LinkedHashMap<>();
    final boolean hasFields;
    final int width,height,background;
    final Item[] items;
    static final long FIRST=0x2000;
    static final class Item {
        final String outlet,setter,action,text,placeholder;
        final int x,y,w,h,font,lines,bg,fg;
        final boolean button,field,centered;
        final long handle;
        Item(long handle,Node element,String vc,String outlet,ObjCTypes.Kind type,int width,int height,boolean archivedFrames) {
            this.handle=handle;
            this.outlet=outlet;
            setter=outlet==null?null:setter(outlet);
            if(setter!=null)type.method(setter,"v24@0:8@16");
            button=element.tag.equals("button");
            field=element.tag.equals("textField");
            centered=button || "center".equals(element.attrs.get("textAlignment"));
            placeholder=field?element.attr("placeholder"):"";
            require((button || field || element.tag.equals("label")) && (archivedFrames || "YES".equals(element.attr("fixedFrame"))),"LAYOUT_CONTROL");
            if(field)require(outlet!=null && "decimalPad".equals(element.one("textInputTraits").attr("keyboardType")),"LAYOUT_FIELD");
            Node rect=element.one("rect");
            x=rect.integer("x",0,width);y=rect.integer("y",0,height);
            w=rect.integer("width",8,width-x);h=rect.integer("height",8,height-y);
            font=element.one("fontDescription").integer("pointSize",8,96);
            bg=element.color("backgroundColor",0);
            lines=button || !element.attrs.containsKey("numberOfLines") ? 1:element.integer("numberOfLines",1,6);
            if(button) {
                Node state=element.one("state"),actionNode=element.one("connections").one("action");
                require("normal".equals(state.attr("key")) && "touchUpInside".equals(actionNode.attr("eventType"))
                        && vc.equals(actionNode.attr("destination")),"LAYOUT_ACTION");
                action=actionNode.attr("selector");
                require(action.matches("[A-Za-z_][A-Za-z_0-9]{0,62}:"),"LAYOUT_SELECTOR");
                type.method(action,"v24@0:8@16");
                text=state.attr("title");
                fg=state.color("titleColor",0xff007aff);
            } else if(field) {
                text="";fg=element.color("textColor",0xff161b23);
                Node links=element.maybe("connections");
                if(links==null)action=null;
                else {
                    Node node=links.one("action");
                    require("editingChanged".equals(node.attr("eventType")) && vc.equals(node.attr("destination")),"LAYOUT_EDIT");
                    action=node.attr("selector");
                    type.method(action,"v24@0:8@16");
                }
            } else {
                action=null;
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
        Tree(){parents.push(root);}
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
    private static Node parse(byte[] scene) {
        require(scene!=null && scene.length>0 && scene.length<=DeckBundle.MAX_STORYBOARD_BYTES,"LAYOUT_SIZE");
        for(byte b:scene)require((b>=32 && b<=126 && b!='&') || b==9 || b==10 || b==13,"LAYOUT_BYTES");
        String s=new String(scene,StandardCharsets.US_ASCII);
        require(s.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"") && !s.replace("<!--","").contains("<!")
                && s.indexOf("<?",1)<0,"LAYOUT_XML");
        Tree t=new Tree();
        try {
            SAXParserFactory factory=SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setValidating(false);
            factory.newSAXParser().parse(new ByteArrayInputStream(scene),t);
        } catch(IllegalArgumentException bad){throw bad;}
        catch(Exception bad){throw fault("LAYOUT_PARSE");}
        return t.root.one("document");
    }
    StoryLayout(byte[] scene,ObjCTypes types) {
        Node doc=parse(scene);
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
        height=bounds.integer("height",120,640);
        require(width*height<=240000 && bounds.integer("x",0,0)==0 && bounds.integer("y",0,0)==0,"LAYOUT_DIMENSIONS");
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
            items[i]=new Item(FIRST+i,v,id,outlet,kind,width,height,nav!=null);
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
        if(hasFields) {
            require(fields<=4 && width==320 && height==568,"FORM_BOUNDS");
            for(Item v:items)require(v.y+v.h<=DecimalPad.TOP,"FORM_OCCLUSION");
        }
    }
    Item at(long handle) {
        return handle>=FIRST && handle<FIRST+items.length?items[(int)(handle-FIRST)]:null;
    }
    Item hit(double x,double y) {
        for(int i=items.length-1;i>=0;i--)if((items[i].button || items[i].field) && items[i].hit(x,y))return items[i];
        return null;
    }
}
