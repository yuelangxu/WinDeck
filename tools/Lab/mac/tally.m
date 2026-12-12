// A real Objective-C target/action window, with local LP64 declarations only.
typedef struct { double x, y, width, height; } Rect;
typedef void (*Action)(id, SEL, id);
extern Class objc_getClass(const char *);
extern Class objc_allocateClassPair(Class, const char *, unsigned long);
extern signed char class_addMethod(Class, SEL, Action, const char *);
extern void objc_registerClassPair(Class);
extern int puts(const char *);
@interface NSObject
+ (id)new;
+ (id)alloc;
@end
@interface NSString
+ (id)stringWithUTF8String:(const char *)s;
+ (id)stringWithFormat:(NSString *)format, ...;
- (const char *)UTF8String;
@end
@interface NSApplication
+ (id)sharedApplication;
- (void)run;
- (void)stop:(id)sender;
@end
@interface NSView
- (void)setFrame:(Rect)frame;
- (void)addSubview:(NSView *)child;
@end
@interface NSWindow : NSObject
- (id)initWithContentRect:(Rect)rect styleMask:(unsigned long)mask backing:(unsigned long)kind defer:(signed char)flag;
- (void)setTitle:(NSString *)title;
- (NSView *)contentView;
- (void)makeKeyAndOrderFront:(id)sender;
@end
@interface NSTextField : NSView
+ (id)textFieldWithString:(NSString *)text;
+ (id)labelWithString:(NSString *)text;
- (void)setTarget:(id)target;
- (void)setAction:(SEL)action;
- (void)setStringValue:(NSString *)text;
- (NSString *)stringValue;
@end
@interface NSButton : NSView
+ (id)buttonWithTitle:(NSString *)title target:(id)target action:(SEL)action;
@end

static NSApplication *app;
static NSTextField *name, *label;
static NSButton *plus, *minus, *reset, *finish;
static int count;
static void update(id self, SEL cmd, id sender) {
    if (sender == plus) ++count;
    if (sender == minus) --count;
    if (sender == reset) count = 0;
    if (sender == finish) { [app stop:sender]; return; }
    [label setStringValue:[NSString stringWithFormat:@"%@ = %d", [name stringValue], count]];
}

int main(int argc, char **argv) {
    app = [NSApplication sharedApplication];
    Class cls = objc_allocateClassPair(objc_getClass("NSObject"), "TallyController", 0);
    SEL action = @selector(update:);
    if (!cls || !class_addMethod(cls, action, update, "v@:@")) return 10;
    objc_registerClassPair(cls);
    id controller = [cls new];
    NSWindow *window = [[NSWindow alloc] initWithContentRect:(Rect){80,80,360,190}
        styleMask:3 backing:2 defer:0];
    [window setTitle:@"Tally"];
    NSView *view = [window contentView];
    name = [NSTextField textFieldWithString:argc>1?[NSString stringWithUTF8String:argv[1]]:@"Steps"];
    [name setTarget:controller];
    [name setAction:action];
    label = [NSTextField labelWithString:@""];
    plus = [NSButton buttonWithTitle:@"+1" target:controller action:action];
    minus = [NSButton buttonWithTitle:@"-1" target:controller action:action];
    reset = [NSButton buttonWithTitle:@"Reset" target:controller action:action];
    finish = [NSButton buttonWithTitle:@"Done" target:controller action:action];
    [name setFrame:(Rect){16,128,328,46}];
    [label setFrame:(Rect){16,76,328,40}];
    [plus setFrame:(Rect){16,16,72,48}];
    [minus setFrame:(Rect){100,16,72,48}];
    [reset setFrame:(Rect){184,16,76,48}];
    [finish setFrame:(Rect){268,16,76,48}];
    [view addSubview:name];
    [view addSubview:label];
    [view addSubview:plus];
    [view addSubview:minus];
    [view addSubview:reset];
    [view addSubview:finish];
    update(controller,action,name);
    [window makeKeyAndOrderFront:controller];
    [app run];
    puts([[label stringValue] UTF8String]);
    return 0;
}
