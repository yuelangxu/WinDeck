// Original AppKit front end. The two linked filters are from text_cmds-199.
// No path, private framework, shell or subprocess is required.
typedef struct { double x,y,width,height; } Rect;
typedef struct { unsigned long offset,length; } Range;
typedef unsigned short Unit;
typedef void (*Action)(id,SEL,id);
extern Class objc_getClass(const char *);
extern Class objc_allocateClassPair(Class,const char *,unsigned long);
extern signed char class_addMethod(Class,SEL,Action,const char *);
extern void objc_registerClassPair(Class);
extern int filter_expand(int,char **);
extern int filter_unexpand(int,char **);
extern int puts(const char *);
@interface NSObject
+ (id)new;
+ (id)alloc;
@end
@interface NSString
+ (id)stringWithContentsOfURL:(id)url encoding:(unsigned long)enc error:(id *)error;
- (signed char)writeToURL:(id)url atomically:(signed char)atomic encoding:(unsigned long)enc error:(id *)error;
- (signed char)isEqualToString:(NSString *)text;
- (unsigned long)length;
- (void)getCharacters:(Unit *)buf range:(Range)r;
+ (id)stringWithCharacters:(const Unit *)p length:(unsigned long)n;
@end
@interface NSApplication
+ (id)sharedApplication;
- (void)run;
- (void)stop:(id)sender;
@end
@interface NSView : NSObject
- (void)setFrame:(Rect)frame;
- (void)addSubview:(NSView *)child;
@end
@interface NSWindow : NSObject
- (id)initWithContentRect:(Rect)rect styleMask:(unsigned long)mask backing:(unsigned long)kind defer:(signed char)flag;
- (void)setTitle:(NSString *)title;
- (NSView *)contentView;
- (void)makeKeyAndOrderFront:(id)sender;
@end
@interface NSTextView : NSView
- (id)initWithFrame:(Rect)rect;
- (void)setRichText:(signed char)rich;
- (void)setString:(NSString *)text;
- (NSString *)string;
@end
@interface NSTextField : NSView
+ (id)labelWithString:(NSString *)text;
- (void)setStringValue:(NSString *)text;
@end
@interface NSButton : NSView
+ (id)buttonWithTitle:(NSString *)title target:(id)target action:(SEL)action;
@end
@interface NSSavePanel
+ (id)savePanel;
- (long)runModal;
- (id)URL;
@end
@interface NSOpenPanel : NSSavePanel
+ (id)openPanel;
@end

// Private, per-image stream endpoints used only by the embedded filter objects.
// Both filters receive a fixed four-column option. Upstream parses the tab stops.
static Unit src[514],dst[2052];
static int size,pos,used,overflow;
int tab_optind;
char *tab_optarg;
int tab_getopt(int argc,char *const argv[],const char *spec){
    if(tab_optind==1 && argc==3){tab_optind=3;tab_optarg=argv[2];return 't';}
    return -1;
}
int tab_get(void){
    if(pos>=size)return -1;
    unsigned x=src[pos++];
    if(x>=0xd800 && x<=0xdbff && pos<size){
        unsigned y=src[pos++];
        return 0x10000+(x-0xd800)*1024+(y-0xdc00);
    }
    return x;
}
int tab_put(int code){
    if(used>=2050){overflow=1;return -1;}
    if(code>0xffff){
        unsigned cp=code-0x10000;
        dst[used++]=0xd800+(cp>>10);
        dst[used++]=0xdc00+(cp&1023);
    }else dst[used++]=code;
    return code;
}
static NSString *convert(NSString *text,int spaces){
    size=(int)[text length];
    if(size>512)return 0;
    [text getCharacters:src range:(Range){0,(unsigned)size}];
    // Flush pending trailing spaces at EOF without adding a newline to the document.
    int sentinel=size==0 || src[size-1]!='\n';
    if(sentinel)src[size++]='\n';
    pos=used=overflow=0;tab_optind=1;
    char *args[]={"filter","-t","4",0};
    int code=spaces?filter_expand(3,args):filter_unexpand(3,args);
    if(code || overflow || used<sentinel)return 0;
    return [NSString stringWithCharacters:dst length:(unsigned)(used-sentinel)];
}

static NSApplication *app;
static NSTextView *editor;
static NSTextField *status;
static NSButton *spaces,*tabs,*undo,*load,*save,*done;
static NSString *original,*previous;

static void perform(id self,SEL cmd,id sender){
    NSString *text=[editor string];
    if(sender==spaces || sender==tabs){
        NSString *result=convert(text,sender==spaces);
        if(!result){[status setStringValue:@"Select a note of up to 512 UTF-16 units."];return;}
        previous=text;[editor setString:result];
        [status setStringValue:sender==spaces?@"Tabs expanded to spaces":@"Spaces converted to tabs"];
    }else if(sender==undo){
        [editor setString:previous];previous=text;
        [status setStringValue:@"Previous text restored"];
    }else if(sender==save){
        NSSavePanel *panel=[NSSavePanel savePanel];
        long reply=[panel runModal];
        if(reply!=1){[status setStringValue:reply==0?@"Save cancelled":@"Save unavailable"];return;}
        if([text writeToURL:[panel URL] atomically:0 encoding:4 error:0]){
            original=text;
            [status setStringValue:@"Copy saved"];
        }else [status setStringValue:@"Could not save. Your draft is still here."];
    }else if(![original isEqualToString:text]){
        [status setStringValue:@"Save your changes before leaving."];
    }else if(sender==load){
        NSOpenPanel *panel=[NSOpenPanel openPanel];
        long reply=[panel runModal];
        if(reply!=1){[status setStringValue:reply==0?@"Open cancelled":@"Open unavailable"];return;}
        NSString *read=[NSString stringWithContentsOfURL:[panel URL] encoding:4 error:0];
        if(read){
            previous=original=read;[editor setString:read];
            [status setStringValue:@"Document ready"];
        }else [status setStringValue:@"Invalid document"];
    }else if(sender==done)[app stop:sender];
}
static NSButton *button(NSView *view,id target,SEL action,NSString *title,Rect rect){
    NSButton *b=[NSButton buttonWithTitle:title target:target action:action];
    [b setFrame:rect];[view addSubview:b];return b;
}
int main(void){
    app=[NSApplication sharedApplication];
    Class cls=objc_allocateClassPair(objc_getClass("NSObject"),"TabController",0);
    SEL action=@selector(perform:);
    if(!cls || !class_addMethod(cls,action,perform,"v@:@"))return 10;
    objc_registerClassPair(cls);
    id target=[cls new];
    NSWindow *window=[[NSWindow alloc] initWithContentRect:(Rect){80,80,440,424} styleMask:3 backing:2 defer:0];
    [window setTitle:@"TabKit"];
    NSView *view=[window contentView];
    original=previous=@"";
    editor=[[NSTextView alloc] initWithFrame:(Rect){16,176,408,232}];
    [editor setRichText:0];[editor setString:original];[view addSubview:editor];
    status=[NSTextField labelWithString:@"Tab stops every 4 columns"];
    [status setFrame:(Rect){16,132,408,36}];[view addSubview:status];
    spaces=button(view,target,action,@"To Spaces",(Rect){16,74,148,48});
    tabs=button(view,target,action,@"To Tabs",(Rect){174,74,134,48});
    undo=button(view,target,action,@"Undo",(Rect){318,74,106,48});
    load=button(view,target,action,@"Open",(Rect){16,16,148,48});
    save=button(view,target,action,@"Save As",(Rect){174,16,134,48});
    done=button(view,target,action,@"Done",(Rect){318,16,106,48});
    [window makeKeyAndOrderFront:target];
    [app run];
    puts("TabKit closed");
    return 0;
}
