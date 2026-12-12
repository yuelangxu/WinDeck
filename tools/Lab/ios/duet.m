// SPDX-License-Identifier: MIT
// Original driver. Uses the unmodified third-party UIColor category in a separate translation unit.
#import "UIColor+FlatColors.h"
__attribute__((objc_root_class))
@interface Duet
+ (Class)class;
+ (void)select:(UIButton *)button;
+ (void)apply:(UIButton *)button;
@end
static int left=4,right=19,active=0;
static UIColor *colors[20];
static void loadColors(void) {
    colors[0]=[UIColor flatTurquoiseColor];
    colors[1]=[UIColor flatGreenSeaColor];
    colors[2]=[UIColor flatEmeraldColor];
    colors[3]=[UIColor flatNephritisColor];
    colors[4]=[UIColor flatPeterRiverColor];
    colors[5]=[UIColor flatBelizeHoleColor];
    colors[6]=[UIColor flatAmethystColor];
    colors[7]=[UIColor flatWisteriaColor];
    colors[8]=[UIColor flatWetAsphaltColor];
    colors[9]=[UIColor flatMidnightBlueColor];
    colors[10]=[UIColor flatSunFlowerColor];
    colors[11]=[UIColor flatOrangeColor];
    colors[12]=[UIColor flatCarrotColor];
    colors[13]=[UIColor flatPumpkinColor];
    colors[14]=[UIColor flatAlizarinColor];
    colors[15]=[UIColor flatPomegranateColor];
    colors[16]=[UIColor flatCloudsColor];
    colors[17]=[UIColor flatSilverColor];
    colors[18]=[UIColor flatConcreteColor];
    colors[19]=[UIColor flatAsbestosColor];
}
static void box(double x,double y,double w,double h) { UIRectFill((Rect){x,y,w,h}); }
static const unsigned char masks[]={63,6,91,79,102,109,125,7,127,111,119,124,57,94,121,113};
static __attribute__((noinline)) void glyph(unsigned n,int x) {
    unsigned m=masks[n];
    if(m&1)box(x+2,58,8,2);
    if(m&2)box(x+10,60,2,7);
    if(m&4)box(x+10,69,2,7);
    if(m&8)box(x+2,76,8,2);
    if(m&16)box(x,69,2,7);
    if(m&32)box(x,60,2,7);
    if(m&64)box(x+2,67,8,2);
}
static __attribute__((noinline)) void pair(double value,int x) {
    unsigned v=(unsigned)(value*255+0.5);
    glyph(v>>4,x); glyph(v&15,x+16);
}
static __attribute__((noinline)) void preview(int x,UIColor *bg,UIColor *fg) {
    [bg setFill]; box(x,8,148,40);
    [fg setFill];
    // A large letter and two sample lines to compare the selected pair.
    box(x+15,16,4,24); box(x+31,16,4,24); box(x+19,16,12,4); box(x+19,27,12,4);
    box(x+46,20,84,4); box(x+46,31,56,4);
    double r,g,b;
    [bg getRed:&r green:&g blue:&b alpha:(CGFloat*)0];
    [[UIColor flatCloudsColor] setFill];
    box(x+12,64,14,2); box(x+12,70,14,2); box(x+15,60,2,16); box(x+21,60,2,16);
    pair(r,x+34); pair(g,x+68); pair(b,x+102);
}
static void draw(void) {
    loadColors();
    [[UIColor colorWithRed:.035 green:.06 blue:.11 alpha:1] setFill];
    box(0,0,320,180);
    preview(8,colors[left],colors[right]); preview(164,colors[right],colors[left]);
    [[UIColor flatCloudsColor] setFill];
    box(active?164:8,85,148,3);
    for(int i=0;i<10;i++){
        [colors[i*2] setFill]; box(7+i*31,98,27,34);
        [colors[i*2+1] setFill]; box(7+i*31,136,27,34);
    }
}
@implementation Duet
+ (Class)class { return self; }
+ (void)select:(UIButton *)button { active=(int)[button tag]; draw(); }
+ (void)apply:(UIButton *)button {
    int choice=(int)[button tag];
    if(active) right=choice; else left=choice;
    draw();
}
@end
static void control(UIWindow *window,Rect frame,long tag,SEL action) {
    UIButton *b=[UIButton buttonWithType:0];
    [b setFrame:frame]; [b setTag:tag];
    [b addTarget:[Duet class] action:action forControlEvents:64];
    [window addSubview:b];
}
int main(void) {
    UIWindow *w=[[UIWindow alloc] initWithFrame:(Rect){0,0,320,180}];
    control(w,(Rect){8,8,148,80},0,@selector(select:));
    control(w,(Rect){164,8,148,80},1,@selector(select:));
    for(int i=0;i<10;i++) {
        control(w,(Rect){7+i*31,98,27,34},2*i,@selector(apply:));
        control(w,(Rect){7+i*31,136,27,34},2*i+1,@selector(apply:));
    }
    [w makeKeyAndVisible]; draw(); return 0;
}
