// SPDX-License-Identifier: MIT
// Local type declarations for the tiny programmatic UIKit profile. No platform headers.
#pragma once
#import "../../story/UIKit/UIKit.h"
#define MAX(a,b) __extension__ ({ __typeof__(a) _x=(a); __typeof__(b) _y=(b); _x>_y?_x:_y; })
#define NSMakeRange(a,b) ((NSRange){(a),(b)})
#define CGSizeMake(w,h) ((CGSize){(w),(h)})
#define ceil __builtin_ceil
typedef struct { CGFloat top,left,bottom,right; } UIEdgeInsets;
#define UIEdgeInsetsMake(t,l,b,r) ((UIEdgeInsets){(t),(l),(b),(r)})
typedef struct { CGFloat a,b,c,d,tx,ty; } CGAffineTransform;
#define CGAffineTransformMakeScale(s,t) ((CGAffineTransform){(s),0,0,(t),0,0})
@class NSArray,NSMutableArray, NSEnumerator, NSDate, NSDateFormatter, NSMutableDictionary;
@interface NSString (ScalarValues)
@property(nonatomic,readonly) NSUInteger length;
- (NSInteger)compare:(NSString *)other;
@end
@interface NSNumber (IntegralValues)
+ (NSNumber *)numberWithInteger:(NSInteger)n;
- (NSInteger)integerValue;
@end
typedef struct {unsigned long state;id __unsafe_unretained *itemsPtr;unsigned long *mutationsPtr;unsigned long extra[5];} NSFastEnumerationState;
@protocol NSFastEnumeration
- (NSUInteger)countByEnumeratingWithState:(NSFastEnumerationState *)s objects:(id __unsafe_unretained *)items count:(NSUInteger)count;
@end
@interface NSArray<__covariant T> : NSObject <NSFastEnumeration>
+ (instancetype)arrayWithObjects:(const id __unsafe_unretained [])values count:(NSUInteger)count;
@property(nonatomic,readonly) NSUInteger count;
- (NSArray *)sortedArrayUsingSelector:(SEL)selector;
- (NSArray *)subarrayWithRange:(NSRange)range;
- (NSEnumerator *)reverseObjectEnumerator;
- (T)objectAtIndexedSubscript:(NSUInteger)index;
- (NSString *)componentsJoinedByString:(NSString *)sep;
@end
@interface NSEnumerator : NSObject
- (NSArray *)allObjects;
@end
@interface NSMutableArray<T> : NSArray<T>
+ (instancetype)array;
- (void)addObject:(T)item;
@end
@interface NSDictionary<__covariant K, __covariant V> : NSObject
- (NSArray<K> *)allKeys;
- (id)mutableCopy;
- (V)objectForKeyedSubscript:(K)key;
@end
@interface NSMutableDictionary<K,V> : NSDictionary<K,V>
+ (instancetype)dictionary;
- (void)setObject:(V)v forKeyedSubscript:(K)k;
- (void)removeObjectForKey:(K)k;
@end
@interface NSUserDefaults : NSObject
+ (instancetype)standardUserDefaults;
- (NSInteger)integerForKey:(NSString *)key;
- (NSString *)stringForKey:(NSString *)key;
- (NSDictionary *)dictionaryForKey:(NSString *)key;
- (void)setInteger:(NSInteger)value forKey:(NSString *)key;
- (void)setObject:(id)value forKey:(NSString *)key;
- (BOOL)synchronize;
@end
@interface NSDate : NSObject
+ (instancetype)date;
@end
@interface NSDateFormatter : NSObject
@property(nonatomic,copy) NSString *dateFormat;
- (NSString *)stringFromDate:(NSDate *)date;
@end

enum {UIBarButtonSystemItemAction=9,UIButtonTypeSystem=1,UIControlStateNormal=0,
      UIControlEventTouchUpInside=1<<6,UIControlEventValueChanged=1<<12,UILayoutConstraintAxisVertical=1,
      UILayoutConstraintAxisHorizontal=0,UIStackViewDistributionFillEqually=1,UIStackViewAlignmentCenter=3,
      NSTextAlignmentCenter=1,NSTextAlignmentRight=2,UIProgressViewStyleDefault=0,UIImpactFeedbackStyleLight=0,
      UIAlertActionStyleDefault=0,UIAlertActionStyleCancel=1,UIAlertActionStyleDestructive=2,UIAlertControllerStyleAlert=1};
#define UIFontWeightRegular 0.0
#define UIFontWeightMedium 0.23
#define UIFontWeightSemibold 0.30
#define UIFontWeightBold 0.40
#define UIFontWeightHeavy 0.56
@interface UIScreen : NSObject
+ (UIScreen *)mainScreen;
@property(nonatomic,readonly) CGRect bounds;
@end
@interface UIColor (Paint)
+ (UIColor *)colorWithRed:(CGFloat)r green:(CGFloat)g blue:(CGFloat)b alpha:(CGFloat)a;
+ (UIColor *)colorWithWhite:(CGFloat)w alpha:(CGFloat)a;
+ (UIColor *)blackColor;
@property(nonatomic,readonly) CGColorRef CGColor;
@end
@interface CALayer (Effects)
@property(nonatomic) CGFloat cornerRadius,shadowRadius;
@property(nonatomic) CGColorRef shadowColor;
@property(nonatomic) float shadowOpacity;
@property(nonatomic) CGSize shadowOffset;
@end
@interface UIFont : NSObject
+ (instancetype)systemFontOfSize:(CGFloat)size;
+ (instancetype)systemFontOfSize:(CGFloat)size weight:(CGFloat)weight;
+ (instancetype)monospacedDigitSystemFontOfSize:(CGFloat)size weight:(CGFloat)weight;
@end
@interface NSLayoutAnchor : NSObject
- (NSLayoutConstraint *)constraintEqualToAnchor:(NSLayoutAnchor *)a;
- (NSLayoutConstraint *)constraintEqualToAnchor:(NSLayoutAnchor *)a constant:(CGFloat)n;
@end
@interface NSLayoutConstraint (Activation)
+ (void)activateConstraints:(NSArray *)constraints;
@end
@interface UILayoutGuide : NSObject
@property(nonatomic,readonly) NSLayoutAnchor *topAnchor;
@end
@interface UIView (Layout)
@property(nonatomic) BOOL translatesAutoresizingMaskIntoConstraints;
@property(nonatomic,strong) UIColor *backgroundColor;
@property(nonatomic) CGAffineTransform transform;
@property(nonatomic,readonly) UILayoutGuide *safeAreaLayoutGuide;
@property(nonatomic,readonly) NSLayoutAnchor *leadingAnchor,*topAnchor,*trailingAnchor,*bottomAnchor,*widthAnchor;
- (void)addSubview:(UIView *)view;
@end
@interface UIWindow (Root)
- (instancetype)initWithFrame:(CGRect)frame;
@property(nonatomic,strong) UIViewController *rootViewController;
- (void)makeKeyAndVisible;
@end
@interface UINavigationBar : UIView
@property(nonatomic) BOOL prefersLargeTitles;
@end
@interface UINavigationController : UIViewController
- (instancetype)initWithRootViewController:(UIViewController *)root;
@property(nonatomic,readonly) UINavigationBar *navigationBar;
@end
@interface UINavigationItem (Name)
@property(nonatomic,copy) NSString *title;
@end
@interface UIViewController (Modal)
@property(nonatomic,readonly) UINavigationController *navigationController;
- (void)presentViewController:(UIViewController *)other animated:(BOOL)animate completion:(void (^)(void))completion;
@end
@interface UIControl : UIView
- (void)addTarget:(id)target action:(SEL)action forControlEvents:(NSUInteger)events;
@end
@interface UIButton (Titles)
+ (instancetype)buttonWithType:(NSInteger)t;
- (void)setTitle:(NSString *)s forState:(NSUInteger)n;
- (void)setTitleColor:(UIColor *)c forState:(NSUInteger)n;
- (void)addTarget:(id)target action:(SEL)action forControlEvents:(NSUInteger)events;
@property(nonatomic,readonly) UILabel *titleLabel;
@property(nonatomic) UIEdgeInsets contentEdgeInsets;
@end
@interface UILabel (Type)
@property(nonatomic,strong) UIColor *textColor;
@property(nonatomic,strong) UIFont *font;
@property(nonatomic) NSInteger numberOfLines,textAlignment;
@end
@interface UIScrollView : UIView
@end
@interface UIStackView : UIView
- (instancetype)initWithArrangedSubviews:(NSArray *)views;
@property(nonatomic) NSInteger axis,distribution,alignment;
@property(nonatomic) CGFloat spacing;
@end
@interface UIProgressView : UIView
- (instancetype)initWithProgressViewStyle:(NSInteger)style;
@property(nonatomic,strong) UIColor *progressTintColor,*trackTintColor;
@property(nonatomic) float progress;
@end
@interface UIStepper : UIControl
@property(nonatomic) double minimumValue,maximumValue,value;
@end
@interface UISegmentedControl : UIControl
- (instancetype)initWithItems:(NSArray *)items;
@property(nonatomic) NSInteger selectedSegmentIndex;
@end
@interface UIImpactFeedbackGenerator : NSObject
- (instancetype)initWithStyle:(NSInteger)s;
- (void)impactOccurred;
@end
@interface UIAlertAction : NSObject
+ (instancetype)actionWithTitle:(NSString *)title style:(NSInteger)style handler:(void (^)(UIAlertAction *))callback;
@end
@interface UIAlertController : UIViewController
+ (instancetype)alertControllerWithTitle:(NSString *)title message:(NSString *)message preferredStyle:(NSInteger)style;
- (void)addAction:(UIAlertAction *)action;
@end
@interface UIActivityViewController : UIViewController
- (instancetype)initWithActivityItems:(NSArray *)items applicationActivities:(NSArray *)activities;
@end
