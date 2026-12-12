// SPDX-License-Identifier: MIT
// A separate UIKit / CoreGraphics exercise. No deckTap or state shared with panel.m.
typedef struct { double x, y, width, height; } Rect;
typedef void *Context;
@interface UIScreen
+ (UIScreen *)mainScreen;
- (double)scale;
@end
extern Context UIGraphicsGetCurrentContext(void);
extern void CGContextSetRGBFillColor(Context, double, double, double, double);
extern void CGContextFillRect(Context, Rect);
extern void CGContextFillEllipseInRect(Context, Rect);
extern void CGContextSaveGState(Context);
extern void CGContextRestoreGState(Context);
extern void CGContextClipToRect(Context, Rect);
int main(void) {
    Context c=UIGraphicsGetCurrentContext();
    double s=[[UIScreen mainScreen] scale];
    const Rect all={0,0,320,180};
    CGContextSetRGBFillColor(c,.03125,.0625,.125,1);
    CGContextFillRect(c,all);
    CGContextSetRGBFillColor(c,1,.75,.25,1);
    CGContextSaveGState(c);
    CGContextClipToRect(c,(Rect){60,30,200,120});
    CGContextSetRGBFillColor(c,.125,.25,.5,1);
    CGContextFillRect(c,all);
    CGContextSaveGState(c);
    CGContextClipToRect(c,(Rect){160,0,160,180});
    CGContextSetRGBFillColor(c,.125,.875,.75,1);
    CGContextFillEllipseInRect(c,(Rect){80,10,160,160});
    CGContextRestoreGState(c);
    CGContextFillRect(c,(Rect){0,86,320,8});
    CGContextRestoreGState(c);
    CGContextFillRect(c,(Rect){24,16,s,148});
    CGContextFillRect(c,(Rect){295,16,s,148});
    return 73;
}
