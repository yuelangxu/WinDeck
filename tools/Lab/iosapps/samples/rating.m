// SPDX-License-Identifier: MIT
// Original host for an unmodified third-party UIControl. All artwork is drawn here.
#import "TVStarRatingControl.h"
static UIImage *symbol(double red,double green,double blue) {
    UIGraphicsBeginImageContext((CGSize){32,32});
    CGContextSetRGBFillColor(UIGraphicsGetCurrentContext(),red,green,blue,1);
#ifdef BLOCKS
    UIRectFill(CGRectMake(3,2,26,28));
#else
    UIRectFill(CGRectMake(14,0,4,26));
    UIRectFill(CGRectMake(12,5,8,20));
    UIRectFill(CGRectMake(0,11,32,3));
    UIRectFill(CGRectMake(3,14,26,3));
    UIRectFill(CGRectMake(6,17,20,3));
    UIRectFill(CGRectMake(9,10,14,16));
    UIRectFill(CGRectMake(7,21,5,8));
    UIRectFill(CGRectMake(20,21,5,8));
    UIRectFill(CGRectMake(5,28,4,3));
    UIRectFill(CGRectMake(23,28,4,3));
#endif
    UIImage *result=UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    return result;
}
static void row(UIWindow *window,double y,long count,double initial,UIImage *on,UIImage *off) {
    TVStarRatingControl *control=[[TVStarRatingControl alloc] initWithFrame:CGRectMake(20,y,280,64)];
    control.enabled=YES;
    control.starCount=count;
    control.foregroundImage=on;
    control.backgroundImage=off;
    [window addSubview:control];
    [control layoutSubviews];
    [control setScore:initial totalScore:8];
}
int main(void) {
    UIWindow *window=[[UIWindow alloc] initWithFrame:CGRectMake(0,0,320,180)];
    UIImage *off=symbol(.25,.3125,.375);
#ifdef BLOCKS
    row(window,16,4,4,symbol(.875,.25,.375),off);
    row(window,100,8,1,symbol(.125,.75,.5),off);
#else
    row(window,16,5,2,symbol(1,.75,.125),off);
    row(window,100,7,6,symbol(.125,.75,1),off);
#endif
    [window makeKeyAndVisible];
    return 0;
}
