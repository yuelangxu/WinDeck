// Small UTF-8 plain-text editor. Self-contained declarations, LP64 macOS ABI.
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
+ (id)stringWithContentsOfURL:(id)url encoding:(unsigned long)enc error:(id *)error;
- (signed char)writeToURL:(id)url atomically:(signed char)atomic encoding:(unsigned long)enc error:(id *)error;
- (signed char)isEqualToString:(NSString *)text;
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

static NSApplication *app;
static NSTextView *editor;
static NSTextField *status;
static NSButton *openButton, *saveButton, *revertButton, *doneButton;
static NSString *original;
static void perform(id self, SEL cmd, id sender) {
    NSString *text = [editor string];
    if (sender == revertButton) {
        [editor setString:original];
        [status setStringValue:@"Reverted to the last saved text"];
        return;
    }
    if (sender == saveButton) {
        NSSavePanel *panel = [NSSavePanel savePanel];
        long response = [panel runModal];
        if (response != 1) {
            [status setStringValue:response == 0 ? @"Save cancelled" : @"Save denied"];
        } else if ([text writeToURL:[panel URL] atomically:0 encoding:4 error:0]) {
            original = text;
            [status setStringValue:@"Saved as UTF-8"];
        } else {
            [status setStringValue:@"Save failed. Your changes are still here."];
        }
        return;
    }
    if (![original isEqualToString:text]) {
        [status setStringValue:@"Unsaved changes. Save As or Revert first."];
        return;
    }
    if (sender == doneButton) {
        [app stop:sender];
        return;
    }
    if (sender == openButton) {
        NSOpenPanel *panel = [NSOpenPanel openPanel];
        long response = [panel runModal];
        if (response != 1) {
            if (response == -1002) [status setStringValue:@"Open failed. Limit: 8 KiB."];
            else [status setStringValue:response == 0 ? @"Open cancelled" : @"Open denied"];
            return;
        }
        NSString *read = [NSString stringWithContentsOfURL:[panel URL] encoding:4 error:0];
        if (read) {
            original = read;
            [editor setString:read];
            [status setStringValue:@"Opened UTF-8 text"];
        } else {
            [status setStringValue:@"Cannot read this UTF-8 document"];
        }
    }
}
int main(int argc, char **argv) {
    app = [NSApplication sharedApplication];
    Class cls = objc_allocateClassPair(objc_getClass("NSObject"), "NoteController", 0);
    SEL action = @selector(perform:);
    if (!cls || !class_addMethod(cls, action, perform, "v@:@")) return 10;
    objc_registerClassPair(cls);
    id controller = [cls new];
    NSWindow *window = [[NSWindow alloc] initWithContentRect:(Rect){80,80,440,368}
        styleMask:3 backing:2 defer:0];
    [window setTitle:@"Pocket Notes"];
    NSView *view = [window contentView];
    original = @"";
    editor = [[NSTextView alloc] initWithFrame:(Rect){16,118,408,234}];
    [editor setRichText:0];
    [editor setString:original];
    status = [NSTextField labelWithString:@"New note · UTF-8"];
    [status setFrame:(Rect){16,74,408,36}];
    openButton = [NSButton buttonWithTitle:@"Open" target:controller action:action];
    saveButton = [NSButton buttonWithTitle:@"Save As" target:controller action:action];
    revertButton = [NSButton buttonWithTitle:@"Revert" target:controller action:action];
    doneButton = [NSButton buttonWithTitle:@"Done" target:controller action:action];
    [openButton setFrame:(Rect){16,16,88,48}];
    [saveButton setFrame:(Rect){114,16,108,48}];
    [revertButton setFrame:(Rect){232,16,96,48}];
    [doneButton setFrame:(Rect){338,16,86,48}];
    [view addSubview:editor]; [view addSubview:status];
    [view addSubview:openButton]; [view addSubview:saveButton];
    [view addSubview:revertButton]; [view addSubview:doneButton];
    [window makeKeyAndOrderFront:controller];
    [app run];
    puts("Editor closed");
    return 0;
}
