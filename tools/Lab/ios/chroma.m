// SPDX-License-Identifier: MIT
// Original guest. The host supplies a UITouch through one custom export.
// All color state, hit testing, cancellation, scene layout and drawing live here.
typedef struct { double x, y; } Point;
typedef struct { double x, y, width, height; } Rect;
typedef void *Context;
@interface UITouch
- (long)phase;
- (Point)locationInView:(id)view;
@end
@interface UIColor
+ (UIColor *)colorWithRed:(double)r green:(double)g blue:(double)b alpha:(double)a;
- (void)setFill;
@end
extern Context UIGraphicsGetCurrentContext(void);
extern void UIRectFill(Rect);
extern void CGContextFillEllipseInRect(Context, Rect);
extern _Bool CGRectContainsPoint(Rect, Point);
static volatile int red=64, green=156, blue=228;
static volatile int oldRed=64, oldGreen=156, oldBlue=228;

static void ink(double r, double g, double b) {
    [[UIColor colorWithRed:r green:g blue:b alpha:1] setFill];
}
static void dot(Rect frame) {
    CGContextFillEllipseInRect(UIGraphicsGetCurrentContext(),frame);
}
static __attribute__((noinline)) void rail(double y,int value,double r,double g,double b) {
    const double width=value*0.5;
    ink(.14,.18,.25);
    UIRectFill((Rect){32,y-3,128,6});
    ink(r,g,b);
    UIRectFill((Rect){32,y-3,width,6});
    dot((Rect){22+width,y-10,20,20});
    ink(.98,.99,1);
    dot((Rect){26+width,y-6,12,12});
}
static int draw(void) {
    ink(.047,.071,.12);
    UIRectFill((Rect){0,0,320,180});
    rail(42,red,1,.32,.36);
    rail(90,green,.2,.88,.59);
    rail(138,blue,.21,.59,1);
    ink(.095,.135,.21);
    UIRectFill((Rect){188,16,116,148});
    ink(red/255.,green/255.,blue/255.);
    UIRectFill((Rect){196,24,100,112});
    ink(.25,.61,.895);
    dot((Rect){233,143,12,12});
    ink(.91,.96,1);
    UIRectFill((Rect){249,147,10,4});
    return (red<<16)|(green<<8)|blue;
}
int main(void) { return draw(); }

int deckTouch(UITouch *touch) {
    long phase=[touch phase];
    if(phase==4) {
        red=oldRed; green=oldGreen; blue=oldBlue;
        return draw();
    }
    if(phase==0) {
        oldRed=red; oldGreen=green; oldBlue=blue;
    }
    Point p=[touch locationInView:(id)0];
    if(CGRectContainsPoint((Rect){32,18,128,144},p)) {
        int value=((int)p.x-32)*2;
        if(CGRectContainsPoint((Rect){32,18,128,48},p)) red=value;
        else if(CGRectContainsPoint((Rect){32,66,128,48},p)) green=value;
        else blue=value;
    } else if(phase==3 && CGRectContainsPoint((Rect){188,136,116,28},p)) {
        red=64; green=156; blue=228;
    }
    return draw();
}
