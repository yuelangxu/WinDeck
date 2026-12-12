// SPDX-License-Identifier: MIT
// Independent example for testing an additional host policy with the same JAR.
#import <UIKit/UIKit.h>
@interface Locator : UIControl {
    UIImageView *marker;
}
@end
@implementation Locator
- (instancetype)initWithFrame:(CGRect)frame {
    self=[super initWithFrame:frame];
    if (self) {
        UIView *plane=[[UIView alloc] initWithFrame:self.bounds];
        plane.clipsToBounds=YES;
        plane.userInteractionEnabled=NO;
        [self addSubview:plane];
        UIGraphicsBeginImageContext((CGSize){24,24});
        CGContextSetRGBFillColor(UIGraphicsGetCurrentContext(),1,.5,.25,1);
        UIRectFill(CGRectMake(10,0,4,24));
        UIRectFill(CGRectMake(0,10,24,4));
        UIImage *cursor=UIGraphicsGetImageFromCurrentImageContext();
        UIGraphicsEndImageContext();
        marker=[[UIImageView alloc] initWithImage:cursor];
        marker.contentMode=UIViewContentModeCenter;
        marker.frame=CGRectMake(128,58,24,24);
        [plane addSubview:marker];
    }
    return self;
}
- (void)place:(UITouch *)touch {
    CGPoint pt=[touch locationInView:self];
    marker.frame=CGRectMake(pt.x-12,pt.y-12,24,24);
    [self sendActionsForControlEvents:UIControlEventValueChanged];
}
- (BOOL)beginTrackingWithTouch:(UITouch *)touch withEvent:(UIEvent *)event {
    [self place:touch];
    return [super beginTrackingWithTouch:touch withEvent:event];
}
- (BOOL)continueTrackingWithTouch:(UITouch *)touch withEvent:(UIEvent *)event {
    if ([self isTouchInside]) [self place:touch];
    return [super continueTrackingWithTouch:touch withEvent:event];
}
@end
int main(void) {
    UIWindow *w=[[UIWindow alloc] initWithFrame:CGRectMake(0,0,320,180)];
    Locator *v=[[Locator alloc] initWithFrame:CGRectMake(20,20,280,140)];
    [w addSubview:v];
    [w makeKeyAndVisible];
    return 0;
}
