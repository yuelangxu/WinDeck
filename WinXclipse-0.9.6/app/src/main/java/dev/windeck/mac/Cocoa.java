package dev.windeck.mac;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.windeck.mac.Fault.check;

/** Small Objective-C / AppKit bridge. All identifiers and string addresses are guest values. */
final class Cocoa {
    private static final Set<String> CLASSES=new HashSet<>(Arrays.asList(
        "NSApplication","NSAlert","NSString","NSAutoreleasePool","NSTextField","NSButton","NSWindow","NSObject",
        "NSTextView","NSOpenPanel","NSSavePanel","NSData","NSPipe","NSFileHandle","NSTask","NSArray","NSBundle"));
    GuestTool.Binding tools=new GuestTool.Binding(null);
    private static final class Task {
        long input,output,error;
        GuestTool executable;
        boolean started,finished;
        int exit;
        String[] args=new String[0];
    }
    private static final class Obj {
        final String kind;
        String value;
        byte[] bytes;
        String[] args;
        Task task;
        DocumentRequest.Export export;
        boolean sealed,consumed,defaultAction;
        boolean enabled=true;
        long field,utf8,target,action;
        int[] rect;
        Scene.Kind kindOfView;
        boolean registered;
        int instanceSize;
        final Map<Long,Long> statics=new HashMap<>();
        final Set<Long> actionMethods=new HashSet<>();
        final Map<Long,Long> methods=new HashMap<>();
        String title="",detail="";
        final ArrayList<String> buttons=new ArrayList<>();
        Obj(String kind,String value){this.kind=kind;this.value=value;}
    }
    private final Memory mem;
    private final Runner.Window window;
    private final Map<Long,Obj> objects=new HashMap<>();
    private final Map<String,Long> ids=new HashMap<>();
    private long next=0x7ffff8000000L;
    private Memory.Region strings;
    private int used;
    private Memory.Region instances;
    private int instanceBytes;
    private static final class Pool {
        final long token;
        final List<Long> releases=new ArrayList<>();
        Pool(long token){this.token=token;}
    }
    private final Deque<Pool> pools=new ArrayDeque<>();
    final DocumentBridge documents=new DocumentBridge();
    int windows;
    boolean running;
    private long active,content;
    private boolean visible,started;
    private final List<Long> views=new ArrayList<>();
    private final java.util.function.LongToIntFunction copyLength;
    Cocoa(MachO image,Runner.Window window,java.util.function.LongToIntFunction copyLength){
        this.copyLength=copyLength;
        mem=image.mem;this.window=window;
        for(Map.Entry<Long,String> binding:image.imports.entrySet()){
            String symbol=binding.getValue();
            if(!symbol.startsWith(MachO.CLASS))continue;
            String cls=symbol.substring(MachO.CLASS.length());
            check(CLASSES.contains(cls),"Unsupported class: "+cls);
            put(binding.getKey(),new Obj("class",cls));
            ids.put("class/"+cls,binding.getKey());
        }
        for(long slot:image.classSlots)loadClass(new ObjcClasses(image,slot));
        for(long a:image.literals)loadLiteral(image,a);
        for(long slot:image.selectors){
            String name=mem.utf8(mem.read(slot,8));
            mem.write(slot,8,intern("sel",name));
        }
    }
    private void loadClass(ObjcClasses cls){
        check(!CLASSES.contains(cls.name) && !ids.containsKey("class/"+cls.name),"Class name conflict");
        Obj type=new Obj("dynamic",cls.name);
        type.instanceSize=cls.size;
        for(ObjcClasses.Method m:cls.instance){
            long selector=intern("sel",m.selector);
            type.methods.put(selector,m.code);
            if(m.action())type.actionMethods.add(selector);
        }
        for(ObjcClasses.Method m:cls.statics)type.statics.put(intern("sel",m.selector),m.code);
        put(cls.address,type);register(cls.address);
    }
    long pushPool(){
        check(pools.size()<16,"Autorelease pool depth exceeded");
        long token=next;next+=16;pools.push(new Pool(token));return token;
    }
    void popPool(long token){
        check(!pools.isEmpty() && pools.peek().token==token,"Invalid autorelease pool");
        for(long id:pools.pop().releases)objects.remove(id);
    }
    private long temporary(long id){
        if(!pools.isEmpty())pools.peek().releases.add(id);
        return id;
    }
    private void loadLiteral(MachO image,long address) {
        // __cfstring on LP64: isa pointer, flags and padding, bytes pointer, code unit count.
        long isa=mem.read(address,8), flags=mem.read(address+8,8);
        long chars=mem.read(address+16,8), count=mem.read(address+24,8);
        check(MachO.CONSTANT.equals(image.imports.get(isa)),"Invalid constant string class");
        check(flags==0x7c8 || flags==0x7d0,"Unsupported constant string flags");
        check(count>=0 && count<=8192,"Invalid constant string length");
        boolean wide=flags==0x7d0;
        byte[] raw=mem.bytes(chars,(int)count*(wide?2:1));
        try{
            String value=(wide?StandardCharsets.UTF_16LE:StandardCharsets.US_ASCII)
                .newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            put(address,new Obj("NSString",value));
        }catch(CharacterCodingException ex){throw new Fault("Malformed constant string");}
    }
    private void put(long id,Obj object) {
        check(objects.size()<512 && !objects.containsKey(id),"Invalid or excessive Objective-C objects");
        objects.put(id,object);
    }
    private long create(String kind,String value) {
        check(value.length()<=8192,"Object text too long");
        long id=next;next+=16;put(id,new Obj(kind,value));
        switch(kind){
            case "NSString":case "uninitialized string":case "NSData":case "NSURL":
            case "NSOpenPanel":case "NSSavePanel":case "NSPipe":case "NSFileHandle":
            case "NSArray":case "tool URL":return temporary(id);
            default:return id;
        }
    }
    private long intern(String kind,String value){
        check(value.length()<=128,"Name too long");
        String key=kind+"/"+value;
        if(!ids.containsKey(key))ids.put(key,create(kind,value));
        return ids.get(key);
    }
    long lookup(long ptr){
        String cls=mem.utf8(ptr);
        Long cached=ids.get("class/"+cls);
        if(cached!=null)return cached;
        return CLASSES.contains(cls)?intern("class",cls):0;
    }
    long allocateClass(long parent,long ptr,long extra){
        check(object(parent,"class").value.equals("NSObject") && extra==0,"Unsupported class layout");
        String name=mem.utf8(ptr);
        check(!name.isEmpty() && name.length()<=128 && !CLASSES.contains(name) &&
            !ids.containsKey("class/"+name),"Invalid Objective-C class name");
        return create("dynamic",name);
    }
    long addMethod(long cls,long selector,long imp,long types){
        Obj type=object(cls,"dynamic");
        String sel=object(selector,"sel").value;
        check("v@:@".equals(mem.utf8(types)) && sel.endsWith(":") && sel.indexOf(':')==sel.length()-1,
            "Only void target actions with one sender are supported");
        mem.fetch(imp,1);
        if(type.methods.containsKey(selector))return 0;
        check(type.methods.size()<32,"Method limit exceeded");
        type.methods.put(selector,imp);type.actionMethods.add(selector);
        return 1;
    }
    void register(long cls){
        Obj type=object(cls,"dynamic");
        check(!type.registered && !ids.containsKey("class/"+type.value),"Duplicate class");
        ids.put("class/"+type.value,cls);type.registered=true;
    }
    long allocate(long cls){
        Obj type=object(cls,null);
        if(type.kind.equals("dynamic") && type.registered){
            Obj instance=new Obj("instance",type.value);instance.target=cls;
            check(type.instanceSize>0,"Expected compiled Objective-C class");
            if(instances==null)instances=mem.map(0x610000000000L,65536,Memory.R|Memory.W);
            int length=(type.instanceSize+15)&~15;
            check(length<=instances.data.length-instanceBytes,"Instance storage limit exceeded");
            long address=instances.start+instanceBytes;instanceBytes+=length;
            mem.write(address,8,cls);put(address,instance);return address;
        }
        check(type.kind.equals("class"),"Expected Objective-C class");
        if(type.value.equals("NSString"))return create("uninitialized string","");
        if(type.value.equals("NSTask")){
            long task=create("NSTask","");object(task,"NSTask").task=new Task();return task;
        }
        if(type.value.equals("NSTextView"))return control("NSTextView",Scene.Kind.EDITOR,"",0,0);
        check(type.value.equals("NSWindow") && active==0,"Only one NSWindow is supported");
        active=create("NSWindow","");
        return active;
    }
    private long control(String type,Scene.Kind kind,String text,long target,long action){
        long id=create(type,text);
        Obj view=object(id,type);
        view.kindOfView=kind;view.target=target;view.action=action;
        return id;
    }
    private int[] rect(Cpu cpu){
        int[] values=new int[4];
        for(int i=0;i<4;i++){
            // On x86-64 the 32-byte NSRect is stack-passed, after the return address.
            double v=cpu instanceof Arm64 ? ((Arm64)cpu).rectPart(i) : Double.longBitsToDouble(cpu.arg(6+i));
            check(Double.isFinite(v) && v>=0 && v<=4096 && v==Math.rint(v) && (i<2||v>0),
                "Unsupported window geometry");
            values[i]=(int)v;
        }
        return values;
    }
    Scene snapshot(int revision,int steps,int calls){
        Obj w=object(active,"NSWindow");
        int width=w.rect[2],height=w.rect[3];
        check(w.title.length()<=256,"Window title too long");
        List<Scene.Control> controls=new ArrayList<>();
        int fieldLimit=documents.workspace==null?Session.MAX_EDIT:Session.MAX_WORKSPACE_EDIT;
        for(long id:views){
            Obj v=object(id,null);
            int[] r=v.rect;
            check(r!=null && r[0]+r[2]<=width && r[1]+r[3]<=height,"View outside content bounds");
            boolean multiline=v.kindOfView==Scene.Kind.EDITOR || v.kindOfView==Scene.Kind.PREVIEW;
            check(v.value.length()<=(multiline?DocumentRequest.MAX_BYTES:v.kindOfView==Scene.Kind.FIELD?fieldLimit:1024),"View text too long");
            if(multiline)
                check(v.value.indexOf(0)<0 && v.value.getBytes(StandardCharsets.UTF_8).length<=DocumentRequest.MAX_BYTES,
                    "Invalid document view text");
            controls.add(new Scene.Control(controls.size()+1,v.kindOfView,v.value,r,height,v.enabled,v.defaultAction));
        }
        return new Scene(w.title,width,height,revision,steps,calls,controls,fieldLimit);
    }
    Cpu action(Cpu main,Scene.Event event){
        long sender=views.get(event.id-1);
        Obj control=object(sender,null);
        if(event.text!=null)control.value=event.text;
        if(control.kindOfView==Scene.Kind.EDITOR)return null; // NSTextView edits have no button action
        Obj target=object(control.target,"instance");
        Obj cls=object(target.target,"dynamic");
        Long imp=cls.methods.get(control.action);
        check(imp!=null && cls.actionMethods.contains(control.action),"Unregistered target action");
        return main.callback(imp,control.target,control.action,sender);
    }
    long selector(long ptr){return intern("sel",mem.utf8(ptr));}
    private Obj object(long id,String kind){
        Obj o=objects.get(id);
        check(o!=null && (kind==null || kind.equals(o.kind)),"Invalid Objective-C object");
        return o;
    }
    private String string(long id){return object(id,"NSString").value;}
    private long utf8(Obj o) {
        if(o.utf8!=0)return o.utf8;
        if(strings==null)strings=mem.map(MachO.GLOBALS-65536,65536,Memory.R);
        byte[] bytes=o.value.getBytes(StandardCharsets.UTF_8);
        check(bytes.length<=8192 && bytes.length<strings.data.length-used,"UTF-8 storage limit exceeded");
        System.arraycopy(bytes,0,strings.data,used,bytes.length);
        o.utf8=strings.start+used;used+=bytes.length+1;
        return o.utf8;
    }
    void release(long id) {
        if(id==0)return;
        Obj obj=object(id,null);
        if(obj.kind.equals("NSAlert") || obj.kind.equals("NSAutoreleasePool") || obj.kind.equals("NSTask"))objects.remove(id);
        // Constant strings and class objects last for the image lifetime.
    }
    String describe(long receiver,long selector){
        if(receiver==0)return "objc_msgSend(nil)";
        Obj o=object(receiver,null);
        String method=object(selector,"sel").value;
        if(o.kind.equals("dynamic") && o.instanceSize>0)return "+["+o.value+" "+method+"]";
        if(o.kind.equals("instance"))return "-["+o.value+" "+method+"]";
        return (o.kind.equals("class")?"+["+o.value:"-["+o.kind)+" "+method+"]";
    }
    boolean init(Cpu cpu,long receiver){
        Obj instance=object(receiver,"instance");
        long selector=intern("sel","init");
        Long imp=object(instance.target,"dynamic").methods.get(selector);
        if(imp==null)return false;
        ((Arm64)cpu).dispatch(imp,receiver,selector);return true;
    }
    long superSend(long descriptor,long selector){
        long receiver=mem.read(descriptor,8),cls=mem.read(descriptor+8,8);
        check(object(receiver,"instance").target==cls && object(cls,"dynamic").instanceSize>0 &&
            object(selector,"sel").value.equals("init"),"Unsupported superclass message");
        return receiver;
    }
    boolean dispatch(Cpu cpu,long receiver,long selector){
        if(receiver==0)return false;
        Obj o=object(receiver,null);
        if(o.kind.equals("instance")){
            Obj cls=object(o.target,"dynamic");
            if(cls.instanceSize==0)return false;
            Long imp=cls.methods.get(selector);
            if(imp==null)return false;
            ((Arm64)cpu).dispatch(imp,receiver,selector);return true;
        }
        if(!o.kind.equals("dynamic") || o.instanceSize==0)return false;
        Long imp=o.statics.get(selector);
        if(imp!=null){((Arm64)cpu).dispatch(imp,receiver,selector);return true;}
        String message=object(selector,"sel").value;
        if(!message.equals("new") && !message.equals("alloc"))return false;
        long instance=allocate(receiver);
        if(message.equals("alloc") || !init(cpu,instance))cpu.returned(instance);
        return true;
    }
    private long data(byte[] bytes){
        if(documents.workspace!=null && bytes.length>DocumentRequest.MAX_BYTES){
            // Multiple NSData objects may refer to one immutable snapshot (for
            // example input-1 and baseline). Count each backing array only once.
            int active=bytes.length;
            IdentityHashMap<byte[],Boolean> distinct=new IdentityHashMap<>();
            distinct.put(bytes,Boolean.TRUE);
            for(Obj other:objects.values())if(other.kind.equals("NSData") && other.bytes!=null &&
                distinct.put(other.bytes,Boolean.TRUE)==null)active+=other.bytes.length;
            check(active<=4*GuestVolume.MAX_TOTAL,"Too many live binary snapshots");
        }
        long id=create("NSData","");
        object(id,"NSData").bytes=bytes;return id;
    }
    private long text(byte[] bytes){
        if(bytes.length>DocumentRequest.MAX_BYTES)return 0;
        try{
            String value=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return value.indexOf(0)<0?create("NSString",value):0;
        }catch(CharacterCodingException bad){return 0;}
    }
    private long pipeHandle(long pipe,boolean write){
        long id=create("NSFileHandle","");
        Obj handle=object(id,"NSFileHandle");
        handle.target=pipe;handle.action=write?1:0;
        return id;
    }
    private long pipeMessage(Obj handle,String selector,long arg){
        Obj pipe=object(handle.target,"NSPipe");
        if(selector.equals("closeFile") && handle.action==1){
            pipe.sealed=true;return 0;
        }
        if(selector.equals("writeData:") && handle.action==1){
            check(!pipe.sealed && !pipe.consumed,"Closed input pipe");
            byte[] bytes=object(arg,"NSData").bytes;
            check(bytes.length<=DocumentRequest.MAX_BYTES-pipe.bytes.length,"Pipe input too large");
            int offset=pipe.bytes.length;
            byte[] joined=Arrays.copyOf(pipe.bytes,copyLength.applyAsInt(offset+bytes.length));
            System.arraycopy(bytes,0,joined,offset,bytes.length);
            pipe.bytes=joined;return 0;
        }
        if(selector.equals("readDataToEndOfFile") && handle.action==0){
            check(pipe.sealed,"Pipe not complete");
            byte[] bytes=pipe.bytes;
            pipe.bytes=new byte[0];pipe.consumed=true;
            return data(bytes);
        }
        throw new Fault("Unsupported pipe message");
    }
    private long taskMessage(Task task,String selector,long arg){
        if(selector.equals("waitUntilExit") || selector.equals("terminationStatus")){
            check(task.finished,"Task did not finish");
            return selector.equals("terminationStatus")?task.exit:0;
        }
        check(!task.started,"Task already started");
        switch(selector){
            case "setExecutableURL:":
                Obj target=arg==0?null:object(arg,null);
                task.executable=target!=null && target.kind.equals("tool URL")?tools.resolve(target.value):null;return 0;
            case "setArguments:":task.args=object(arg,"NSArray").args;return 0;
            case "setStandardInput:":object(arg,"NSPipe");task.input=arg;return 0;
            case "setStandardOutput:":object(arg,"NSPipe");task.output=arg;return 0;
            case "setStandardError:":object(arg,"NSPipe");task.error=arg;return 0;
            case "launchAndReturnError:":
                check(arg==0,"Expected nil error pointer");
                task.started=true;
                if(task.executable==null){tools.deny();return 0;}
                Obj in=object(task.input,"NSPipe"),out=object(task.output,"NSPipe"),err=object(task.error,"NSPipe");
                check(in!=out && in!=err && out!=err && in.sealed && !in.consumed && !out.sealed &&
                    !err.sealed && out.bytes.length==0 && err.bytes.length==0,"Expected three independent pipes");
                in.consumed=true;
                Runner.Result result=tools.run(task.executable,task.args,in.bytes);
                in.bytes=new byte[0];
                if(result==null)return 0;
                task.finished=true;task.exit=result.exitCode;
                out.bytes=result.stdout;err.bytes=result.stderr;
                out.sealed=err.sealed=true;
                return 1;
            default:throw new Fault("Unsupported task message: "+selector);
        }
    }
    long send(Cpu cpu){
        long receiver=cpu.arg(0),selector=cpu.arg(1),arg=cpu.arg(2);
        if(receiver==0)return 0;
        Obj o=object(receiver,null);
        String s=object(selector,"sel").value;
        if(o.kind.equals("instance") && s.equals("init"))return receiver;
        if(o.kindOfView!=null && s.equals("setFrame:")){o.rect=rect(cpu);return 0;}
        if(o.kind.equals("dynamic") && o.registered && s.equals("new")){
            long instance=create("instance",o.value);
            object(instance,"instance").target=receiver;
            return instance;
        }
        if(o.kind.equals("NSBundle") && s.equals("URLForAuxiliaryExecutable:")){
            GuestTool tool=arg==0?null:tools.resolve(string(arg));
            if(tool==null){tools.deny();return 0;}
            return create("tool URL",tool.name);
        }
        if(o.kind.equals("NSTask")){
            if(s.equals("init"))return receiver;
            if(s.equals("release")){release(receiver);return 0;}
            return taskMessage(o.task,s,arg);
        }
        if(o.kind.equals("NSPipe")){
            if(s.equals("fileHandleForReading"))return pipeHandle(receiver,false);
            if(s.equals("fileHandleForWriting"))return pipeHandle(receiver,true);
        }
        if(o.kind.equals("NSFileHandle"))return pipeMessage(o,s,arg);
        if(o.kind.equals("class")){
            if(o.value.equals("NSBundle") && s.equals("mainBundle"))return intern("NSBundle","");
            if(o.value.equals("NSTask") && (s.equals("new")||s.equals("alloc")))return allocate(receiver);
            if(o.value.equals("NSPipe") && s.equals("pipe")){
                long pipe=create("NSPipe","");object(pipe,"NSPipe").bytes=new byte[0];return pipe;
            }
            if(o.value.equals("NSArray") && s.equals("arrayWithObjects:count:")){
                long count=cpu.arg(3);
                check(count>=0 && count<=16,"Invalid task argument count");
                String[] args=new String[(int)count];int total=0;
                for(int k=0;k<count;k++){
                    String value=string(mem.read(arg+8L*k,8));
                    int n=value.getBytes(StandardCharsets.UTF_8).length;
                    check(value.indexOf(0)<0 && n<=1024 && n<=4096-total,"Invalid task argument");
                    args[k]=value;total+=n;
                }
                long array=create("NSArray","");object(array,"NSArray").args=args;return array;
            }
            if((o.value.equals("NSWindow") || o.value.equals("NSTextView") || o.value.equals("NSString")) && s.equals("alloc"))
                return allocate(receiver);
            if((o.value.equals("NSOpenPanel") && s.equals("openPanel")) ||
                (o.value.equals("NSSavePanel") && s.equals("savePanel")))return create(o.value,"");
            if(o.value.equals("NSButton") && s.equals("buttonWithTitle:target:action:"))
                return control("NSButton",Scene.Kind.BUTTON,string(arg),cpu.arg(3),cpu.arg(4));
            if(o.value.equals("NSTextField") && s.equals("labelWithString:"))
                return control("NSTextField",Scene.Kind.LABEL,string(arg),0,0);
            if(o.value.equals("NSData") && s.equals("dataWithContentsOfFile:")){
                String name=string(arg);
                byte[] bytes=documents.lookup(name);
                if(bytes==null)return 0;
                long id=data(bytes);object(id,"NSData").value=name;return id;
            }
            if(o.value.equals("NSData") && s.equals("dataWithContentsOfURL:")){
                byte[] bytes=documents.readData(arg);
                if(bytes==null)return 0;
                return data(bytes);
            }
            if(o.value.equals("NSString")){
                if(s.equals("stringWithCharacters:length:")){
                    long count=cpu.arg(3);
                    check(count>=0 && count<=8192,"Invalid UTF-16 length");
                    try{
                        String text=StandardCharsets.UTF_16LE.newDecoder().decode(
                            ByteBuffer.wrap(mem.bytes(arg,(int)count*2))).toString();
                        return create("NSString",text);
                    }catch(CharacterCodingException error){throw new Fault("Malformed UTF-16 text");}
                }
                if(s.equals("stringWithContentsOfURL:encoding:error:")){
                    check(cpu.arg(3)==4 && cpu.arg(4)==0,"Expected UTF-8 with nil error pointer");
                    String text=documents.read(arg);
                    return text==null?0:create("NSString",text);
                }
                if(s.equals("stringWithUTF8String:"))return create("NSString",mem.utf8(arg));
                if(s.equals("stringWithFormat:")){
                    byte[] format=string(arg).getBytes(StandardCharsets.UTF_8);
                    byte[] text=PrintFormat.render(cpu,3,format,8192,this::string);
                    return create("NSString",new String(text,StandardCharsets.UTF_8));
                }
            }
            if(o.value.equals("NSTextField") && s.equals("textFieldWithString:"))
                return control("NSTextField",Scene.Kind.FIELD,string(arg),0,0);
            if(o.value.equals("NSApplication") && s.equals("sharedApplication"))return intern("NSApplication","");
            if((o.value.equals("NSAlert")||o.value.equals("NSAutoreleasePool")) && s.equals("new"))
                return create(o.value,"");
        }else if(o.kind.equals("NSData")){
            if(s.equals("length"))return o.bytes.length;
            if(s.equals("isEqualToData:"))return arg!=0 && Arrays.equals(o.bytes,object(arg,"NSData").bytes)?1:0;
            if(s.equals("writeToFile:atomically:")){
                check((cpu.arg(3)&255)==0,"Expected a direct snapshot write");
                return documents.install(string(arg),o.value,o.bytes);
            }
            if(s.equals("writeToURL:atomically:")){
                check((cpu.arg(3)&255)==0,"Expected a direct document write");
                return documents.writeData(arg,o.bytes,tools);
            }
            if(s.equals("getBytes:length:")){
                long count=cpu.arg(3);
                check(count>=0 && count<=o.bytes.length,"Invalid NSData read length");
                if(count>0)mem.put(arg,o.bytes,copyLength.applyAsInt(count));
                return 0;
            }
        }else if(o.kind.equals("uninitialized string") && s.equals("initWithData:encoding:")){
            check(cpu.arg(3)==4,"Expected UTF-8");
            return arg==0?0:text(object(arg,"NSData").bytes);
        }else if(o.kind.equals("uninitialized string") && s.equals("initWithBytes:length:encoding:")){
            long count=cpu.arg(3);
            check(count>=0 && count<=DocumentRequest.MAX_BYTES && cpu.arg(4)==4,"Expected bounded UTF-8 bytes");
            try{
                String text=count==0?"":StandardCharsets.UTF_8.newDecoder().decode(
                    ByteBuffer.wrap(mem.bytes(arg,(int)count))).toString();
                return text.indexOf(0)<0?create("NSString",text):0;
            }catch(CharacterCodingException bad){return 0;}
        }else if(o.kind.equals("NSString")){
            if(s.equals("dataUsingEncoding:")){
                check(arg==4,"Expected UTF-8");
                byte[] data=o.value.getBytes(StandardCharsets.UTF_8);
                return data.length>DocumentRequest.MAX_BYTES?0:data(data);
            }
            if(s.equals("release")){release(receiver);return 0;}
            if(s.equals("getCString:maxLength:encoding:")){
                long count=cpu.arg(3);
                check(cpu.arg(4)==4 && count>=0 && count<=DocumentRequest.MAX_BYTES+1,"Expected bounded UTF-8 buffer");
                byte[] bytes=o.value.getBytes(StandardCharsets.UTF_8);
                if(bytes.length>=count || o.value.indexOf(0)>=0)return 0;
                mem.put(arg,Arrays.copyOf(bytes,bytes.length+1));
                return 1;
            }
            if(s.equals("writeToURL:atomically:encoding:error:")){
                check((cpu.arg(3)&255)==0 && cpu.arg(4)==4 && cpu.arg(5)==0,"Expected plain UTF-8 save");
                return documents.write(arg,o.value);
            }
            if(s.equals("getCharacters:range:")){
                long offset=cpu.arg(3),count=cpu.arg(4);
                check(offset>=0 && count>=0 && count<=o.value.length() && offset<=o.value.length()-count,
                    "Invalid NSString range");
                for(int i=0;i<count;i++)mem.write(arg+2L*i,2,o.value.charAt((int)offset+i));
                return 0;
            }
            if(s.equals("length"))return o.value.length();
            if(s.equals("UTF8String"))return utf8(o);
            if(s.equals("isEqualToString:"))return arg!=0 && o.value.equals(string(arg))?1:0;
            if(s.equals("stringByAppendingString:"))return create("NSString",o.value+string(arg));
        }else if(o.kind.equals("NSOpenPanel") || o.kind.equals("NSSavePanel")){
            if(o.kind.equals("NSSavePanel") && s.equals("setAllowedFileTypes:")){
                String[] types=object(arg,"NSArray").args;
                check(types.length==1 && documents.workspace!=null,"Expected a single export format");
                o.export=DocumentRequest.Export.forExtension(types[0]);return 0;
            }
            if(s.equals("runModal"))return documents.show(receiver,o.kind.equals("NSSavePanel"),o.export);
            if(s.equals("URL"))return documents.url(receiver,()->create("NSURL",""));
        }else if(o.kind.equals("NSTextView")){
            if(s.equals("initWithFrame:")){o.rect=rect(cpu);return receiver;}
            if(s.equals("setRichText:") && (arg&255)==0)return 0;
            if(s.equals("setEditable:")){
                check(!started,"Cannot change an active editor role");
                o.kindOfView=(arg&255)==0?Scene.Kind.PREVIEW:Scene.Kind.EDITOR;return 0;
            }
            if(s.equals("setString:")){o.value=string(arg);return 0;}
            if(s.equals("string"))return create("NSString",o.value);
        }else if(o.kind.equals("NSWindow")){
            switch(s){
                case "initWithContentRect:styleMask:backing:defer:":
                    check(o.rect==null && cpu.arg(3)==2 && (cpu.arg(4)&255)==0,"Unsupported NSWindow setup");
                    o.rect=rect(cpu);content=create("NSView","");return receiver;
                case "contentView":return content;
                case "setTitle:":o.title=string(arg);return 0;
                case "makeKeyAndOrderFront:":check(content!=0,"Uninitialized window");visible=true;return 0;
                case "close":
                    if(documents.workspace==null || !documents.workspace.dirty()){visible=false;running=false;}
                    return 0;
            }
        }else if(o.kind.equals("NSView") && s.equals("addSubview:")){
            check(receiver==content && object(arg,null).kindOfView!=null && !views.contains(arg),"Invalid subview");
            check(views.size()<Session.MAX_CONTROLS,"Control limit exceeded");views.add(arg);return 0;
        }else if(o.kind.equals("NSButton")){
            if(s.equals("setTitle:")){o.value=string(arg);return 0;}
            if(s.equals("setEnabled:")){o.enabled=(arg&255)!=0;return 0;}
            if(s.equals("isEnabled"))return o.enabled?1:0;
            if(s.equals("setKeyEquivalent:")){
                String key=string(arg);
                check(key.isEmpty() || key.equals("\r"),"Only the Return key equivalent is available");
                o.defaultAction=!key.isEmpty();return 0;
            }
        }else if(o.kind.equals("NSTextField")){
            if(s.equals("setTarget:")){o.target=arg;return 0;}
            if(s.equals("setAction:")){o.action=arg;return 0;}
            if(s.equals("stringValue"))return create("NSString",o.value);
            if(s.equals("setStringValue:")){o.value=string(arg);return 0;}
        }else if(o.kind.equals("NSApplication")){
            if(s.equals("run")){
                check(visible && !started,"Expected one visible application window");
                started=running=true;return 0;
            }
            if(s.equals("stop:")){
                if(documents.workspace==null || !documents.workspace.dirty())running=false;
                return 0;
            }
            if(s.equals("activateIgnoringOtherApps:"))return 0;
            if(s.equals("setActivationPolicy:"))return 1;
        }else if(o.kind.equals("NSAutoreleasePool") && s.equals("drain")){
            release(receiver);return 0;
        }else if(o.kind.equals("NSAlert")){
            switch(s){
                case "release":release(receiver);return 0;
                case "setMessageText:":o.title=string(arg);return 0;
                case "setInformativeText:":o.detail=string(arg);return 0;
                case "setAccessoryView:":
                    if(arg!=0)object(arg,"NSTextField");
                    o.field=arg;return 0;
                case "addButtonWithTitle:":
                    check(o.buttons.size()<3,"At most three buttons supported");
                    String title=string(arg);
                    o.buttons.add(title);return create("NSButton",title);
                case "runModal":return modal(o);
                default:break;
            }
        }
        throw new Fault("Unsupported Objective-C message: "+o.kind+" "+s);
    }
    private long modal(Obj alert) {
        check(window!=null,"A window host is required");
        check(++windows<=8,"Dialog limit exceeded");
        if(alert.buttons.isEmpty())alert.buttons.add("OK");
        List<String> buttons=Collections.unmodifiableList(new ArrayList<>(alert.buttons));
        int selected;
        if(alert.field!=0){
            check(window instanceof Runner.TextWindow,"A text input host is required");
            Obj field=object(alert.field,"NSTextField");
            Runner.Answer answer=((Runner.TextWindow)window).edit(alert.title,alert.detail,buttons,field.value);
            check(answer!=null && answer.choice>=0,"Dialog dismissed");
            check(answer.text!=null && answer.text.length()<=8192 && answer.text.indexOf(0)<0 &&
                answer.text.getBytes(StandardCharsets.UTF_8).length<=8192,"Invalid field text");
            field.value=answer.text;selected=answer.choice;
        }else selected=window.choose(alert.title,alert.detail,buttons);
        check(selected>=0 && selected<buttons.size(),"Dialog dismissed");
        return 1000+selected;
    }
}
