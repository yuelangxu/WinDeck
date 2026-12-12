// SPDX-License-Identifier: MIT
// Self-authored declarations and drawing logic. No SDK, frameworks or Apple files.
typedef struct { double x, y; } Point;
typedef struct { double w, h; } Size;
typedef struct { Point origin; Size size; } Rect;
typedef void *Context;
@interface UIScreen
+ (UIScreen *)mainScreen;
- (Rect)bounds;
@end
extern Context UIGraphicsGetCurrentContext(void);
extern void CGContextSetRGBFillColor(Context, double, double, double, double);
extern void CGContextFillRect(Context, Rect);
extern void CGContextFillEllipseInRect(Context, Rect);
extern _Bool CGRectContainsPoint(Rect, Point);
static void fill(Context c, Rect box, double r, double g, double b) {
    CGContextSetRGBFillColor(c, r,g,b,1);
    CGContextFillRect(c, box);
}
static volatile int active = 1;
static int paint(void) {
    Context c = UIGraphicsGetCurrentContext();
    Rect screen = [[UIScreen mainScreen] bounds];
    fill(c,screen,.050,.090,.175);
    fill(c,(Rect){{16,16},{screen.size.w-32,4}},.265,.805,.855);
    fill(c,(Rect){{16,38},{116,10}},.906,.934,.989);
    fill(c,(Rect){{16,56},{76,4}},.37,.48,.62);
    fill(c,(Rect){{16,84},{screen.size.w-32,76}},.102,.170,.285);
    if (active) {
        fill(c,(Rect){{50,104},{40,36}},.22,.82,.74);
        CGContextFillEllipseInRect(c,(Rect){{32,104},{36,36}});
        CGContextFillEllipseInRect(c,(Rect){{72,104},{36,36}});
        CGContextSetRGBFillColor(c,.98,1,1,1);
        CGContextFillEllipseInRect(c,(Rect){{76,108},{28,28}});
        fill(c,(Rect){{140,115},{screen.size.w-178,14}},.22,.82,.74);
    } else {
        fill(c,(Rect){{50,104},{40,36}},.33,.42,.55);
        CGContextFillEllipseInRect(c,(Rect){{32,104},{36,36}});
        CGContextFillEllipseInRect(c,(Rect){{72,104},{36,36}});
        CGContextSetRGBFillColor(c,.98,1,1,1);
        CGContextFillEllipseInRect(c,(Rect){{36,108},{28,28}});
        fill(c,(Rect){{140,115},{36,14}},.33,.42,.55);
    }
    return active;
}
int main(void) { return paint(); }
// Custom host bridge for this sample. No UIApplication event loop.
int deckTap(double x, double y) {
    if (CGRectContainsPoint((Rect){{16,84},{288,76}},(Point){x,y}))
        active = !active;
    return paint();
}
