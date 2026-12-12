// SPDX-License-Identifier: MIT
// ABI declarations for this freestanding target, written here, no Apple headers.
#pragma once
typedef double CGFloat;
typedef long dispatch_once_t;
typedef struct { double x,y,w,h; } Rect;
extern void dispatch_once(dispatch_once_t *predicate,void (^block)(void));
extern void UIRectFill(Rect);
@interface UIColor
+ (id)colorWithRed:(double)r green:(double)g blue:(double)b alpha:(double)a;
- (void)setFill;
- (signed char)getRed:(CGFloat *)red green:(CGFloat *)green blue:(CGFloat *)blue alpha:(CGFloat *)alpha;
@end
@interface UIWindow
+ (id)alloc;
- (id)initWithFrame:(Rect)frame;
- (void)addSubview:(id)view;
- (void)makeKeyAndVisible;
@end
@interface UIButton
+ (id)buttonWithType:(unsigned long)type;
- (void)setFrame:(Rect)frame;
- (void)addTarget:(id)target action:(SEL)action forControlEvents:(unsigned long)events;
- (void)setTag:(long)tag;
- (long)tag;
@end
