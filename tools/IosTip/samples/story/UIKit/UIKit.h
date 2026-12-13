// SPDX-License-Identifier: MIT
// Local ABI declarations, no platform headers or implementations.
#pragma once
#define YES ((_Bool)1)
#define NO ((_Bool)0)
#define nil 0
typedef _Bool BOOL;
typedef long NSInteger;
typedef unsigned long NSUInteger;
typedef double CGFloat;
typedef struct CGPoint {CGFloat x,y;} CGPoint;
typedef struct CGSize {CGFloat width,height;} CGSize;
typedef struct CGRect {CGPoint origin;CGSize size;} CGRect;
typedef NSInteger UIEventSubtype;
enum {UIEventSubtypeMotionShake=1};
BOOL CGRectContainsPoint(CGRect r,CGPoint p);
@class NSDictionary, NSError, UIEvent, UIApplication, NSString, NSCharacterSet;
typedef struct _NSRange {NSUInteger location,length;} NSRange;
typedef NSInteger UIInterfaceOrientation;
typedef double NSTimeInterval;
#define UIInterfaceOrientationIsPortrait(o) ((o)==1 || (o)==2)
#define round __builtin_round
#define fabs __builtin_fabs
#define MIN(a,b) ((a)<(b)?(a):(b))
void NSLog(NSString *format,...);
__attribute__((objc_root_class))
@interface NSObject { long _abi; }
+ (Class)class;
+ (instancetype)alloc;
- (instancetype)init;
- (BOOL)isEqual:(id)other;
@end
@interface NSString : NSObject
+ (instancetype)stringWithFormat:(NSString *)format, ...;
- (NSString *)stringByAppendingString:(NSString *)other;
- (BOOL)isEqualToString:(NSString *)other;
- (NSString *)stringByTrimmingCharactersInSet:(NSCharacterSet *)set;
- (NSString *)stringByReplacingCharactersInRange:(NSRange)range withString:(NSString *)str;
- (float)floatValue;
- (double)doubleValue;
@end
@interface NSNumber : NSObject
+ (NSNumber *)numberWithInt:(int)n;
+ (NSNumber *)numberWithDouble:(double)n;
- (NSString *)stringValue;
- (double)doubleValue;
@end
@interface NSSet<__covariant ObjectType> : NSObject
- (id)anyObject;
@end
@interface NSBundle : NSObject
+ (NSBundle *)mainBundle;
- (NSString *)resourcePath;
@end
@interface NSURL : NSObject
+ (instancetype)fileURLWithPath:(NSString *)path;
@end
@interface UIResponder : NSObject
@end
@protocol UIApplicationDelegate
@end
@interface NSNull : NSObject
+ (NSNull *)null;
@end
@interface NSCharacterSet : NSObject
+ (NSCharacterSet *)whitespaceAndNewlineCharacterSet;
@end
@interface UIGestureRecognizer : NSObject
- (instancetype)initWithTarget:(id)target action:(SEL)action;
@end
@interface UITapGestureRecognizer : UIGestureRecognizer
@end
@class UIScene, UISceneConnectionOptions;
@protocol UIWindowSceneDelegate
@end
@interface UISceneSession : NSObject
@property(nonatomic,readonly) NSString *role;
@end
@interface UISceneConfiguration : NSObject
- (instancetype)initWithName:(NSString *)name sessionRole:(NSString *)role;
@end
typedef const struct WDColor *CGColorRef;
@interface UIColor : NSObject
+ (UIColor *)whiteColor;
@end
@interface CALayer : NSObject
@property(nonatomic) CGColorRef borderColor;
@property(nonatomic) CGFloat borderWidth;
@end
@interface UIView : UIResponder
@property(nonatomic,readonly) CALayer *layer;
- (void)addGestureRecognizer:(UIGestureRecognizer *)gesture;
- (BOOL)endEditing:(BOOL)force;
@property(nonatomic) CGRect frame;
@end
@interface UIWindow : UIView
@end
@interface UIButton : UIView
@property(nonatomic,readonly) NSString *currentTitle;
@end
@interface UILabel : UIView
@property(nonatomic,copy) NSString *text;
@property(nonatomic) BOOL adjustsFontSizeToFitWidth;
@end
@protocol UITextFieldDelegate
@end
@interface UISlider : UIView
@property(nonatomic) float value;
@end
enum {UIKeyboardTypeDecimalPad=8};
@interface UITextField : UIView
@property(nonatomic) NSInteger keyboardType;
- (BOOL)resignFirstResponder;
@property(nonatomic,weak) id<UITextFieldDelegate> delegate;
@property(nonatomic,copy) NSString *text;
- (BOOL)becomeFirstResponder;
@end
@interface NSLayoutConstraint : NSObject
@property(nonatomic) CGFloat constant;
@end
enum {UIBarButtonSystemItemDone=0};
@interface UIBarButtonItem : NSObject
- (instancetype)initWithBarButtonSystemItem:(NSInteger)item target:(id)target action:(SEL)action;
@end
@interface UINavigationItem : NSObject
@property(nonatomic,strong) UIBarButtonItem *rightBarButtonItem;
@end
@interface UIViewController : UIResponder
@property(nonatomic,readonly) UINavigationItem *navigationItem;
- (instancetype)initWithNibName:(NSString *)name bundle:(NSBundle *)bundle;
@property(nonatomic,strong) UIView *view;
- (void)viewDidLoad;
- (void)didReceiveMemoryWarning;
@end
@interface UITouch : NSObject
@property(nonatomic,readonly) NSUInteger tapCount;
- (CGPoint)locationInView:(UIView *)view;
@end
NSString *NSStringFromClass(Class cls);
int UIApplicationMain(int argc,char **argv,NSString *principal,NSString *delegate);
