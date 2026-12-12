@interface NSString
+ (id)stringWithUTF8String:(const char *)s;
@end
@interface NSApplication
+ (id)sharedApplication;
@end
@interface NSAlert
+ (id)new;
- (void)setMessageText:(id)s;
- (void)setInformativeText:(id)s;
- (id)addButtonWithTitle:(id)s;
- (long)runModal;
- (void)release;
@end
extern int puts(const char *);
int main(int argc, char **argv){
    [NSApplication sharedApplication];
    NSAlert *panel = [NSAlert new];
    [panel setMessageText:[NSString stringWithUTF8String:"Select an action"]];
    [panel setInformativeText:[NSString stringWithUTF8String:argc>1?argv[1]:"What should happen next?"]];
    [panel addButtonWithTitle:[NSString stringWithUTF8String:"Continue"]];
    [panel addButtonWithTitle:[NSString stringWithUTF8String:"Skip"]];
    long response=[panel runModal];
    [panel release];
    if(response==1000){puts("Continuing");return 0;}
    puts("Skipped");return 3;
}
