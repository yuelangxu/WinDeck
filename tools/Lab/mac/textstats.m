// A tiny macOS utility. Declarations are local so no Apple SDK is needed.
@interface NSString
+ (id)stringWithUTF8String:(const char *)bytes;
+ (id)stringWithFormat:(NSString *)format, ...;
- (unsigned long)length;
- (const char *)UTF8String;
@end
@interface NSApplication
+ (id)sharedApplication;
@end
@interface NSTextField
+ (id)textFieldWithString:(NSString *)string;
- (NSString *)stringValue;
@end
@interface NSAlert
+ (id)new;
- (void)setMessageText:(NSString *)s;
- (void)setInformativeText:(NSString *)s;
- (void)setAccessoryView:(id)control;
- (id)addButtonWithTitle:(NSString *)name;
- (long)runModal;
- (void)release;
@end
extern int puts(const char *);
extern unsigned long strlen(const char *);

int main(int argc, char **argv) {
    [NSApplication sharedApplication];
    NSString *initial = argc>1 ? [NSString stringWithUTF8String:argv[1]] : @"Example";
    NSTextField *field = [NSTextField textFieldWithString:initial];
    NSAlert *editor = [NSAlert new];
    [editor setMessageText:@"Measure text"];
    [editor setInformativeText:@"Edit the phrase — spaces count."];
    [editor setAccessoryView:field];
    [editor addButtonWithTitle:@"Count"];
    [editor addButtonWithTitle:@"Cancel"];
    if ([editor runModal] != 1000) {
        [editor release];
        puts("Cancelled");
        return 2;
    }
    NSString *value = [field stringValue];
    int units = (int)[value length];
    int bytes = (int)strlen([value UTF8String]);
    NSString *result = [NSString stringWithFormat:@"UTF-16 units = %d\nUTF-8 bytes = %d", units, bytes];
    [editor release];
    NSAlert *summary = [NSAlert new];
    [summary setMessageText:@"Text length"];
    [summary setInformativeText:result];
    [summary addButtonWithTitle:@"Done"];
    [summary runModal];
    puts([result UTF8String]);
    [summary release];
    return 0;
}
