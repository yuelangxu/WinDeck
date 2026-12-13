// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import static local.windeck.ios.MachImage.*;

/** Only a denied notification domain and an offline activity preview. No services are invoked. */
final class ProgramServices {
    private static final long CENTER=0x2450, SOUND=0x2451;
    private final StoryApp app;
    private final ObjCHeap heap;
    private final MachImage image;
    private long permissionBlock;
    private boolean deniedThisTurn;
    String notice="";
    private boolean launched;
    Sheet sheet;
    static final class Action {
        final String title;
        final long style;
        final long[] block;
        Action(String t,long s,long[] b){title=t;style=s;block=b;}
    }
    static final class Sheet {
        String title="",message="";
        final List<Action> actions=new ArrayList<>();
    }
    private static final class CalendarItem {long hour=-1,minute=-1;}
    private static final class Content {String title,body;boolean sound;}
    private static final class Request {}
    ProgramServices(StoryApp a,MachImage image){app=a;heap=a.heap;this.image=image;}
    private String signature(long addr){
        int off=image.offset(addr,1,1);return image.name(off,Math.min(off+64,image.data.capacity()));
    }
    private long load(long a){return image.data.getLong(image.offset(a,8,1));}
    // Only clang's fixed permission completion and one captured controller may be called.
    private void checkGlobal(long ptr){
        require(image.globalBlocks.contains(ptr)&&load(ptr)==0x601&&load(ptr+8)==0x50000000L,"PROGRAM_GLOBAL");
        long desc=load(ptr+24);
        require(load(desc)==0&&load(desc+8)==32&&"v20@?0B8@\"NSError\"12".equals(signature(load(desc+16))),"GLOBAL_TYPE");
        image.fetch(load(ptr+16));
    }
    private long[] copyAction(Core cpu,long ptr){
        if(ptr==0)return null;
        long[] block=cpu.words(ptr,5);
        require(block[0]==ProgramProfile.STACK_BLOCK&&block[1]==0xc2000000L&&block[4]==app.controller,"CAPTURE_LAYOUT");
        long desc=block[3];
        require(load(desc)==0&&load(desc+8)==40&&"v16@?0@\"UIAlertAction\"8".equals(signature(load(desc+32))),"CAPTURE_TYPE");
        image.fetch(block[2]);
        return block;
    }
    private void invoke(Core cpu,Display f,long pc){
        cpu.visited=app.visited;
        try{cpu.run(pc,0,0,Core.STEP_LIMIT-app.steps);}
        finally{app.steps+=cpu.steps;}
    }
    void permission(Display f){
        if(permissionBlock==0)return;
        long ptr=permissionBlock;permissionBlock=0;
        checkGlobal(ptr);
        Core cpu=new Core(image,f);
        cpu.message(ptr,0,0,0);
        f.record("permission completion denied");
        invoke(cpu,f,load(ptr+16));
    }
    void choose(int index,Display f){
        require(sheet!=null&&index>=0&&index<sheet.actions.size(),"SHEET_ACTION");
        Action action=sheet.actions.get(index);sheet=null;
        if(action.block!=null){
            Core cpu=new Core(image,f);
            cpu.captured(action.block,heap.box(action));
            f.record("captured action");
            invoke(cpu,f,action.block[2]);
        }
    }
    long alloc(String kind,Display f){
        switch(kind){
            case "UIActivityViewController":return heap.box(new Sheet());
            case "UIImpactFeedbackGenerator":f.record("haptics unavailable");return 0;
            case "NSDateComponents":return heap.box(new CalendarItem());
            case "UNMutableNotificationContent":return heap.box(new Content());
            default:throw fault("PROGRAM_ALLOCATION");
        }
    }
    boolean message(String key,long[] x,Core cpu,Display f){
        long self=x[0],a=x[2],b=x[3],c=x[4];
        String type=ProgramProfile.kind(self);
        if(type!=null){
            switch(type){
                case "UNUserNotificationCenter":
                    require(key.equals("currentNotificationCenter"),"CENTER_CLASS");x[0]=CENTER;break;
                case "UNNotificationSound":
                    require(key.equals("defaultSound"),"SOUND_CLASS");x[0]=SOUND;break;
                case "UNCalendarNotificationTrigger":{
                    require(key.equals("triggerWithDateMatchingComponents:repeats:")&&heap.get(a) instanceof CalendarItem&&b==1,"CALENDAR_TRIGGER");
                    CalendarItem time=(CalendarItem)heap.get(a);
                    require(time.hour>=0&&time.hour<24&&time.minute>=0&&time.minute<60,"CALENDAR_TIME");
                    x[0]=a;break;
                }
                case "UNNotificationRequest":
                    require(key.equals("requestWithIdentifier:content:trigger:")&&heap.string(a).length()<=64
                        && heap.get(b) instanceof Content&&heap.get(c) instanceof CalendarItem,"NOTICE_REQUEST");
                    x[0]=heap.box(new Request());break;
                case "UIAlertController":{
                    require(key.equals("alertControllerWithTitle:message:preferredStyle:")&&c==1,"SHEET_STYLE");
                    Sheet s=new Sheet();s.title=heap.string(a);s.message=heap.string(b);x[0]=heap.box(s);break;
                }
                case "UIAlertAction":
                    require(key.equals("actionWithTitle:style:handler:")&&b>=0&&b<=2,"ACTION_STYLE");
                    x[0]=heap.box(new Action(heap.string(a),b,copyAction(cpu,c)));break;
                default:return false;
            }
            return true;
        }
        if(self==CENTER){
            switch(key){
                case "setDelegate:":require(a==app.delegate,"CENTER_DELEGATE");break;
                case "requestAuthorizationWithOptions:completionHandler:":
                    require(a==6&&permissionBlock==0,"CENTER_OPTIONS");checkGlobal(b);permissionBlock=b;break;
                case "removeAllPendingNotificationRequests":break; // no requests are retained
                case "addNotificationRequest:withCompletionHandler:":
                    require(heap.get(a) instanceof Request && b==0,"CENTER_HANDLER");
                    deniedThisTurn=true;f.record("notification denied");break;
                default:throw fault("CENTER_SELECTOR");
            }
            return true;
        }
        Object value=heap.get(self);
        if(value instanceof CalendarItem){
            if(key.equals("setHour:"))((CalendarItem)value).hour=a;
            else if(key.equals("setMinute:"))((CalendarItem)value).minute=a;
            else throw fault("DATE_COMPONENT");
        }else if(value instanceof Content){
            Content content=(Content)value;
            if(key.equals("setTitle:"))content.title=heap.string(a);
            else if(key.equals("setBody:"))content.body=heap.string(a);
            else if(key.equals("setSound:"))content.sound=a==SOUND;
            else throw fault("NOTICE_CONTENT");
        }else if(value instanceof Sheet){
            Sheet s=(Sheet)value;
            if(key.equals("addAction:")){
                require(s.actions.size()<2 && heap.get(a) instanceof Action,"SHEET_CAP");
                s.actions.add((Action)heap.get(a));
            }else if(key.equals("initWithActivityItems:applicationActivities:")){
                require(b==0&&heap.get(a) instanceof long[]&&((long[])heap.get(a)).length==1,"ACTIVITY_ITEMS");
                s.message=heap.string(((long[])heap.get(a))[0]);
                s.title="Preview only · Sharing unavailable";
                s.actions.add(new Action("Done",0,null));
                f.record("activity local preview");
            }else throw fault("SHEET_SELECTOR");
        }else if(self==app.controller&&key.equals("presentViewController:animated:completion:")){
            require(sheet==null&&heap.get(a) instanceof Sheet&&c==0,"PROGRAM_PRESENT");
            Sheet requested=(Sheet)heap.get(a);
            require(!requested.actions.isEmpty(),"SHEET_EMPTY");
            if(deniedThisTurn){
                // A denied request cannot be followed by a false success sheet in the same event.
                // Keep a host notice instead. Do not change the guest's labels or saved values.
                notice="Notifications unavailable";
                f.record("suppressed alert after denial");
                if(launched){
                    sheet=new Sheet();sheet.title=notice;
                    sheet.message="No reminders were scheduled.";
                    sheet.actions.add(new Action("Done",0,null));
                }
            }else sheet=requested;
        }else return false;
        return true;
    }
    void finish(){deniedThisTurn=false;launched=true;}
}
