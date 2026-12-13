// Table Desk. The controller, SQL text, tool invocations and view updates run as guest ARM64.
#include "MinimalKit.h"

enum { UTF8=4, Limit=8192 };
static void place(NSView *parent, NSView *child, Rect frame){
    [child setFrame:frame];[parent addSubview:child];
}
static NSData *file(NSString *name){return [NSData dataWithContentsOfFile:name];}
static Flag dirty(void){return ![file(@"input-1") isEqualToData:file(@"baseline")];}

@interface TableController : NSObject {
    NSApplication *app;
    NSWindow *window;
    NSTextField *summary,*query,*status,*caption;
    NSTextView *result;
    NSButton *history,*revertButton,*exportButton,*infoButton,*journalButton,*zipButton,*zlibButton;
    NSTextField *journal;
    Flag useWal;
    int mode,formatHint;
}
- (void)start;
- (void)refresh;
- (void)invoke:(NSString *)sql compare:(Flag)compare;
- (void)opened;
- (void)choose:(id)sender;
- (void)save:(id)sender;
- (void)exportResult:(id)sender;
- (void)toggle:(id)sender;
- (void)archive:(id)sender;
- (void)clear;
- (void)edited:(id)sender;
- (void)run:(id)sender;
- (void)cycle:(id)sender;
- (void)info:(id)sender;
- (void)schema:(id)sender;
- (void)check:(id)sender;
- (void)diff:(id)sender;
- (void)step:(id)sender;
- (void)revert:(id)sender;
- (void)finish:(id)sender;
@end

@implementation TableController
- (void)start {
    app=[NSApplication sharedApplication];
    window=[[NSWindow alloc] initWithContentRect:(Rect){40,40,594,602} styleMask:3 backing:2 defer:0];
    NSView *view=[window contentView];
    summary=[NSTextField labelWithString:@""];
    place(view,summary,(Rect){18,542,210,44});
    infoButton=[NSButton buttonWithTitle:@"Info" target:self action:@selector(info:)];
    place(view,infoButton,(Rect){235,542,77,44});
    place(view,[NSButton buttonWithTitle:@"Open DB" target:self action:@selector(choose:)],(Rect){322,542,118,44});
    place(view,[NSButton buttonWithTitle:@"Save As" target:self action:@selector(save:)],(Rect){450,542,126,44});
    journal=[NSTextField labelWithString:@""];
    place(view,journal,(Rect){18,486,178,44});
    journalButton=[NSButton buttonWithTitle:@"Use WAL" target:self action:@selector(toggle:)];
    place(view,journalButton,(Rect){202,486,144,44});
    zipButton=[NSButton buttonWithTitle:@"ZIP" target:self action:@selector(archive:)];
    place(view,zipButton,(Rect){356,486,105,44});
    zlibButton=[NSButton buttonWithTitle:@"zlib" target:self action:@selector(archive:)];
    place(view,zlibButton,(Rect){471,486,105,44});
    place(view,[NSButton buttonWithTitle:@"Schema" target:self action:@selector(schema:)],(Rect){18,430,106,44});
    place(view,[NSButton buttonWithTitle:@"Check" target:self action:@selector(check:)],(Rect){134,430,91,44});
    place(view,[NSButton buttonWithTitle:@"Changes" target:self action:@selector(diff:)],(Rect){235,430,114,44});
    history=[NSButton buttonWithTitle:@"Undo" target:self action:@selector(step:)];
    place(view,history,(Rect){359,430,95,44});
    revertButton=[NSButton buttonWithTitle:@"Revert" target:self action:@selector(revert:)];
    place(view,revertButton,(Rect){464,430,112,44});
    place(view,[NSTextField labelWithString:@"SQL"],(Rect){18,365,41,46});
    query=[NSTextField textFieldWithString:@""];
    [query setTarget:self];[query setAction:@selector(edited:)];
    place(view,query,(Rect){62,365,418,46});
    NSButton *execute=[NSButton buttonWithTitle:@"Run" target:self action:@selector(run:)];
    [execute setKeyEquivalent:@"\r"];
    place(view,execute,(Rect){490,365,86,46});
    caption=[NSTextField labelWithString:@"Results"];
    place(view,caption,(Rect){18,307,309,44});
    exportButton=[NSButton buttonWithTitle:@"Export" target:self action:@selector(exportResult:)];
    place(view,exportButton,(Rect){332,307,112,44});
    [exportButton setEnabled:0];
    place(view,[NSButton buttonWithTitle:@"Columns" target:self action:@selector(cycle:)],(Rect){454,307,122,44});
    result=[[NSTextView alloc] initWithFrame:(Rect){18,78,558,218}];
    [result setRichText:0];[result setEditable:0];[view addSubview:result];
    status=[NSTextField labelWithString:@""];
    place(view,status,(Rect){18,16,450,46});
    place(view,[NSButton buttonWithTitle:@"Done" target:self action:@selector(finish:)],(Rect){476,16,100,46});
    [window makeKeyAndOrderFront:self];
    [self opened];
}
- (void)refresh {
    NSData *snapshot=file(@"input-1");
    Size bytes=[snapshot length];
    useWal=0;
    if(bytes>=20){
        unsigned char header[20];
        [snapshot getBytes:header length:20];
        useWal=header[18]==2 && header[19]==2;
    }
    [journal setStringValue:useWal?@"Journal   /   WAL":@"Journal   /   Rollback"];
    [journalButton setTitle:useWal?@"Use rollback":@"Use WAL"];
    [journalButton setEnabled:bytes!=0];
    [zipButton setEnabled:bytes!=0];[zlibButton setEnabled:bytes!=0];
    Flag changed=dirty();
    [window setTitle:changed?@"Table Desk  *":@"Table Desk"];
    [summary setStringValue:[NSString stringWithFormat:@"%@   /   %lu bytes",
        changed?@"Unsaved":bytes?@"SQLite":@"New database",bytes]];
    Flag canRedo=file(@"redo")!=0;
    [infoButton setEnabled:bytes!=0];
    [history setTitle:canRedo?@"Redo":@"Undo"];
    [history setEnabled:canRedo || file(@"undo")!=0];
    [revertButton setEnabled:changed];
}
- (void)opened {
    [self refresh];[self clear];
    [caption setStringValue:@"Results"];
    if([file(@"input-1") length]){
        [query setStringValue:@"SELECT name, type FROM sqlite_schema;"];
        [self invoke:[query stringValue] compare:0];
    }else{
        [query setStringValue:@"CREATE TABLE notes(id INTEGER PRIMARY KEY, body TEXT);"];
        [result setString:@"Open a closed SQLite database (up to 512 KiB), or run the statement above to create a new one.\n\nEach run works on a private copy. Use Save As to keep your changes in a new file."];
        [status setStringValue:@"Ready   /   No files open"];
    }
}
- (void)choose:(id)sender {
    @autoreleasepool {
        if(dirty()){[status setStringValue:@"Save or revert before opening another database"];return;}
        NSOpenPanel *panel=[NSOpenPanel openPanel];
        long choice=[panel runModal];
        if(choice!=1){[status setStringValue:choice==0?@"Open cancelled":@"Cannot open file   /   Limit 512 KiB"];return;}
        NSData *picked=[NSData dataWithContentsOfURL:[panel URL]];
        if(!picked || ![picked writeToFile:@"input-1" atomically:0]){
            [status setStringValue:@"Select a valid database and confirm its WAL"];return;
        }
        [self opened];
    }
}
- (void)save:(id)sender {
    @autoreleasepool {
        NSData *bytes=file(@"input-1");
        if(![bytes length]){[status setStringValue:@"Create or open a database before saving"];return;}
        NSSavePanel *panel=[NSSavePanel savePanel];
        long choice=[panel runModal];
        if(choice!=1){[status setStringValue:choice==0?@"Save cancelled":@"Save unavailable"];return;}
        Flag written=[bytes writeToURL:[panel URL] atomically:0];
        [self refresh];
        if(written && formatHint==4){[self clear];[caption setStringValue:@"Results"];}
        [status setStringValue:written?@"Saved a new copy":@"Save failed   /   Your copy is still here"];
    }
}
- (void)toggle:(id)sender {
    @autoreleasepool {
        [caption setStringValue:@"Journal mode"];
        [self invoke:useWal?@"PRAGMA journal_mode=DELETE;":@"PRAGMA journal_mode=WAL;" compare:0];
    }
}
- (void)archive:(id)sender {
    @autoreleasepool {
        if(![file(@"input-1") length])return;
        NSSavePanel *panel=[NSSavePanel savePanel];
        NSString *type=sender==zipButton?@"zip":@"zlib";
        [panel setAllowedFileTypes:@[type]];
        long choice=[panel runModal];
        if(choice!=1){[status setStringValue:choice==0?@"Export cancelled":@"Export unavailable"];return;}
        Flag ok=[file(@"input-1") writeToURL:[panel URL] atomically:0];
        [status setStringValue:ok?@"Compressed copy exported":@"Archive failed   /   Try a new file or ZIP"];
    }
}
- (void)exportResult:(id)sender {
    @autoreleasepool {
        if(!formatHint)return;
        NSSavePanel *panel=[NSSavePanel savePanel];
        NSString *extension=formatHint==2?@"json":formatHint==3?@"csv":formatHint==4?@"sql":@"txt";
        [panel setAllowedFileTypes:@[extension]];
        long choice=[panel runModal];
        if(choice!=1){[status setStringValue:choice==0?@"Export cancelled":@"Export unavailable"];return;}
        Flag ok=[[result string] writeToURL:[panel URL] atomically:0 encoding:UTF8 error:0];
        [status setStringValue:ok?@"Output exported   /   Database unchanged":@"Export failed   /   Try a new file"];
    }
}
- (void)clear {
    [exportButton setEnabled:0];formatHint=0;
    [result setString:@""];
}
- (void)edited:(id)sender {
    [caption setStringValue:@"Results"];[self clear];
    [status setStringValue:@"Press Run to execute the statement"];
}
- (void)cycle:(id)sender {
    mode=(mode+1)%3;
    [sender setTitle:mode==1?@"JSON":mode==2?@"CSV":@"Columns"];
    [self edited:sender];
}
- (void)invoke:(NSString *)sql compare:(Flag)compare {
    [self clear];
    if(!compare && ![sql length]){[status setStringValue:@"Enter SQL first"];return;}
    id url=[[NSBundle mainBundle] URLForAuxiliaryExecutable:compare?@"sqldiff":@"sqlite3"];
    if(!url){[status setStringValue:@"Tool unavailable"];return;}
    NSPipe *in=[NSPipe pipe],*out=[NSPipe pipe],*err=[NSPipe pipe];
    NSFileHandle *writer=[in fileHandleForWriting];
    if(!compare)[writer writeData:[sql dataUsingEncoding:UTF8]];
    [writer closeFile];
    NSTask *task=[NSTask new];
    [task setExecutableURL:url];
    NSString *format=mode==1?@"-json":mode==2?@"-csv":@"-column";
    [task setArguments:compare?@[@"input-1",@"input-2"]:
        @[@"-batch",@"-noinit",@"-bail",@"-safe",@"-cmd",
          @"PRAGMA trusted_schema=OFF; PRAGMA foreign_keys=ON;",@"-header",format,@"input-1"]];
    [task setStandardInput:in];[task setStandardOutput:out];[task setStandardError:err];
    if(![task launchAndReturnError:0]){
        [task release];[status setStringValue:@"Run stopped   /   No changes applied"];return;
    }
    [task waitUntilExit];
    int code=[task terminationStatus];
    NSData *bytes=[[(code?err:out) fileHandleForReading] readDataToEndOfFile];
    [task release];[self refresh];
    if([bytes length]>Limit){[status setStringValue:@"Result over 8 KiB   /   Try LIMIT"];return;}
    NSString *text=[[NSString alloc] initWithData:bytes encoding:UTF8];
    if(!text){[status setStringValue:@"Cannot display output   /   Try hex()"];return;}
    [result setString:text];[text release];
    if(code)[status setStringValue:@"Tool error   /   No changes applied"];
    else if([bytes length]){
        formatHint=compare?4:mode+1;
        [exportButton setEnabled:1];
        [status setStringValue:[NSString stringWithFormat:@"%@   /   %lu bytes",compare?@"sqldiff   /   Review triggers before replay":@"Complete",[bytes length]]];
    }else [status setStringValue:compare?@"No changes reported by sqldiff":@"Complete   /   No rows returned"];
}
- (void)run:(id)sender {
    @autoreleasepool { [caption setStringValue:@"Results"];[self invoke:[query stringValue] compare:0]; }
}
- (void)info:(id)sender {
    @autoreleasepool {
        [caption setStringValue:@"Database info"];[self invoke:@".dbinfo" compare:0];
        if(formatHint)formatHint=1;
    }
}
- (void)schema:(id)sender {
    @autoreleasepool {
        [caption setStringValue:@"Database schema"];[self invoke:@".schema" compare:0];
        if(formatHint)formatHint=4;
    }
}
- (void)check:(id)sender {
    @autoreleasepool { [caption setStringValue:@"Integrity check"];[self invoke:@"PRAGMA integrity_check;" compare:0]; }
}
- (void)diff:(id)sender {
    @autoreleasepool {
        [caption setStringValue:@"Changes since open or save"];
        [self invoke:@"" compare:1];
    }
}
- (void)step:(id)sender {
    @autoreleasepool {
        NSData *restore=file(@"undo");
        Flag undo=restore!=0;
        if(!restore)restore=file(@"redo");
        if(!restore || ![restore writeToFile:@"input-1" atomically:0]){
            [status setStringValue:@"No earlier edit to undo"];return;
        }
        [self refresh];[caption setStringValue:@"Results"];[self clear];
        [status setStringValue:undo?@"Edit undone":@"Edit redone"];
    }
}
- (void)revert:(id)sender {
    @autoreleasepool {
        if(!dirty()){[status setStringValue:@"No unsaved changes"];return;}
        if([file(@"baseline") writeToFile:@"input-1" atomically:0]){
            [self refresh];[caption setStringValue:@"Results"];[self clear];
            [status setStringValue:@"Reverted   /   Use Undo to restore your edit"];
        }
    }
}
- (void)finish:(id)sender {
    @autoreleasepool {
        if(dirty())[status setStringValue:@"Save or revert before closing"];
        else [app stop:sender];
    }
}
@end

int main(void){
    @autoreleasepool {
        TableController *controller=[TableController new];
        [controller start];
        [[NSApplication sharedApplication] run];
    }
    return 0;
}
