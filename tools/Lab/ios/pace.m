// SPDX-License-Identifier: MIT
// Original stopwatch. Small declarations only. The runtime supplies the drawing context.
// No private event entry points. All actions are registered through UIKit and NSTimer.
typedef struct { double x,y,w,h; } Rect;
typedef unsigned int U;
typedef signed char BOOL;
extern double CACurrentMediaTime(void);
extern void UIRectFill(Rect);
@interface UIWindow
+ (id)alloc;
- (id)initWithFrame:(Rect)rect;
- (void)addSubview:(id)view;
- (void)makeKeyAndVisible;
@end
@interface UIButton
+ (id)buttonWithType:(unsigned long)type;
- (void)setFrame:(Rect)rect;
- (void)addTarget:(id)target action:(SEL)action forControlEvents:(unsigned long)mask;
@end
@interface NSTimer
+ (NSTimer *)scheduledTimerWithTimeInterval:(double)seconds target:(id)target
    selector:(SEL)selector userInfo:(id)info repeats:(BOOL)repeats;
- (void)invalidate;
@end
@interface UIColor
+ (id)colorWithRed:(double)r green:(double)g blue:(double)b alpha:(double)a;
- (void)setFill;
@end
__attribute__((objc_root_class))
@interface Stopwatch
+ (Class)class;
+ (void)toggle:(id)sender;
+ (void)split:(id)sender;
+ (void)clear:(id)sender;
+ (void)refresh:(NSTimer *)timer;
@end

static NSTimer *clockTimer;
static U carried,started,mark;
static U now(void) { return (U)(CACurrentMediaTime()*1000.0+0.5); }
static U elapsed(void) { return clockTimer ? carried+(now()-started) : carried; }
static void ink(double r,double g,double b) { [[UIColor colorWithRed:r green:g blue:b alpha:1] setFill]; }
static void box(double x,double y,double w,double h) { UIRectFill((Rect){x,y,w,h}); }
static const unsigned char masks[]={63,6,91,79,102,109,125,7,127,111};
static __attribute__((noinline)) void digit(int n,double x,double y,double u) {
    U m=masks[n];
    if(m&1) box(x+u,y,4*u,u);
    if(m&2) box(x+5*u,y+u,u,4*u);
    if(m&4) box(x+5*u,y+6*u,u,4*u);
    if(m&8) box(x+u,y+10*u,4*u,u);
    if(m&16) box(x,y+6*u,u,4*u);
    if(m&32) box(x,y+u,u,4*u);
    if(m&64) box(x+u,y+5*u,4*u,u);
}
// MM:SS.t, wrapping at 100 minutes. Retain millisecond precision across pauses.
static __attribute__((noinline)) void digits(U ms,double x,double y,double u) {
    U t=ms/100;
    digit((t/6000)%10,x,y,u); digit((t/600)%10,x+8*u,y,u);
    box(x+16*u,y+3*u,u,u); box(x+16*u,y+7*u,u,u);
    digit((t/100)%6,x+19*u,y,u); digit((t/10)%10,x+27*u,y,u);
    box(x+35*u,y+10*u,u,u); digit(t%10,x+38*u,y,u);
}
static void draw(void) {
    U ms=elapsed();
    ink(.04,.07,.12); box(0,0,320,180);
    ink(.92,.96,1); digits(ms,28,12,6);
    ink(.12,.18,.26); box(28,86,264,3);
    ink(.16,.84,.72); box(28,86,(ms%1000)*.264,3);
    ink(.44,.73,1); digits(mark,116,98,2);
    box(96,99,2,18); box(98,99,10,7);
    if(clockTimer) ink(1,.66,.25); else ink(.16,.84,.72);
    box(16,130,88,40);
    ink(.15,.24,.36); box(116,130,88,40); box(216,130,88,40);
    ink(.04,.07,.12);
    if(clockTimer) { box(52,141,5,18); box(63,141,5,18); }
    else for(int i=0;i<8;i++) box(53+2*i,141+i,2,18-2*i);
    ink(.91,.95,1);
    box(152,140,3,21); box(155,140,14,10);
    box(252,142,16,16);
}
@implementation Stopwatch
+ (Class)class { return self; }
+ (void)toggle:(id)sender {
    if(clockTimer) {
        carried=elapsed();
        [clockTimer invalidate];
        clockTimer=(id)0;
    } else {
        started=now();
        clockTimer=[NSTimer scheduledTimerWithTimeInterval:.1 target:self
            selector:@selector(refresh:) userInfo:(id)0 repeats:1];
    }
    draw();
}
+ (void)split:(id)sender { mark=elapsed(); draw(); }
+ (void)clear:(id)sender {
    if(clockTimer) [clockTimer invalidate];
    clockTimer=(id)0; carried=0; mark=0; draw();
}
+ (void)refresh:(NSTimer *)timer { draw(); }
@end
static void button(UIWindow *window,double x,SEL action) {
    UIButton *control=[UIButton buttonWithType:0];
    [control setFrame:(Rect){x,130,88,40}];
    [control addTarget:[Stopwatch class] action:action forControlEvents:1UL<<6];
    [window addSubview:control];
}
int main(void) {
    UIWindow *window=[[UIWindow alloc] initWithFrame:(Rect){0,0,320,180}];
    button(window,16,@selector(toggle:)); button(window,116,@selector(split:));
    button(window,216,@selector(clear:));
    [window makeKeyAndVisible]; draw();
    return 0;
}
