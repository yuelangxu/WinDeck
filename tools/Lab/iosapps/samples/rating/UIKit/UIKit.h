// SPDX-License-Identifier: MIT
// Local declarations for the interpreter ABI. No platform headers.
#define IBInspectable
#define YES ((_Bool)1)
#define NO ((_Bool)0)
#define NSParameterAssert(p) do { if (!(p)) __builtin_trap(); } while (0)
typedef _Bool BOOL;
typedef long NSInteger;
typedef double CGFloat;
typedef struct { CGFloat x,y; } CGPoint;
typedef struct { CGFloat width,height; } CGSize;
typedef struct { CGPoint origin; CGSize size; } CGRect;
#define CGRectMake(a,b,c,d) ((CGRect){{a,b},{c,d}})
#define fminf __builtin_fminf
#define fmaxf __builtin_fmaxf
enum { UIViewAutoresizingFlexibleWidth=2, UIViewAutoresizingFlexibleHeight=16,
       UIViewContentModeCenter=4, UIControlEventValueChanged=4096 };
@class NSCoder, UIEvent, NSString;
@interface NSObject { long _reserved; }
+ (instancetype)alloc;
@end
@interface UIImage : NSObject
+ (instancetype)imageNamed:(NSString *)name;
@end
@interface UIView : NSObject
- (instancetype)initWithFrame:(CGRect)rect;
- (instancetype)initWithCoder:(NSCoder *)decoder;
@property(nonatomic) CGRect frame;
// The component expects a UIView geometry extension.
@property(nonatomic) CGFloat width, height;
@property(nonatomic,readonly) CGRect bounds;
@property(nonatomic) BOOL clipsToBounds, userInteractionEnabled;
@property(nonatomic) NSInteger contentMode, autoresizingMask;
- (void)addSubview:(UIView *)v;
- (void)layoutSubviews;
+ (void)animateWithDuration:(double)t animations:(void (^)(void))block;
@end
@interface UIImageView : UIView
- (instancetype)initWithImage:(UIImage *)image;
@end
@interface UIWindow : UIView
- (void)makeKeyAndVisible;
@end
@interface UITouch : NSObject
- (CGPoint)locationInView:(UIView *)v;
@end
@interface UIControl : UIView
@property(nonatomic,getter=isEnabled) BOOL enabled;
- (BOOL)isTouchInside;
- (BOOL)beginTrackingWithTouch:(UITouch *)touch withEvent:(UIEvent *)event;
- (BOOL)continueTrackingWithTouch:(UITouch *)touch withEvent:(UIEvent *)event;
- (void)sendActionsForControlEvents:(unsigned long)events;
@end
void UIGraphicsBeginImageContext(CGSize size);
UIImage *UIGraphicsGetImageFromCurrentImageContext(void);
void UIGraphicsEndImageContext(void);
void *UIGraphicsGetCurrentContext(void);
void CGContextSetRGBFillColor(void *ctx,double r,double g,double b,double alpha);
void UIRectFill(CGRect rect);
