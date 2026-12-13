// SPDX-License-Identifier: MIT
// Declarations for compilation only. The host has no notification service.
#pragma once
#import <UIKit/UIKit.h>
typedef NSUInteger UNNotificationPresentationOptions;
enum {UNAuthorizationOptionAlert=4,UNAuthorizationOptionSound=2,
      UNNotificationPresentationOptionBanner=16,UNNotificationPresentationOptionSound=2};
@protocol UNUserNotificationCenterDelegate
@end
@class UNNotification, UNNotificationRequest;
@interface NSDateComponents : NSObject
@property(nonatomic) NSInteger hour,minute;
@end
@interface UNUserNotificationCenter : NSObject
+ (instancetype)currentNotificationCenter;
@property(nonatomic,weak) id<UNUserNotificationCenterDelegate> delegate;
- (void)requestAuthorizationWithOptions:(NSUInteger)options completionHandler:(void (^)(BOOL,NSError *))callback;
- (void)removeAllPendingNotificationRequests;
- (void)addNotificationRequest:(UNNotificationRequest *)request withCompletionHandler:(void (^)(NSError *))callback;
@end
@interface UNNotificationSound : NSObject
+ (instancetype)defaultSound;
@end
@interface UNMutableNotificationContent : NSObject
@property(nonatomic,copy) NSString *title,*body;
@property(nonatomic,strong) UNNotificationSound *sound;
@end
@interface UNCalendarNotificationTrigger : NSObject
+ (instancetype)triggerWithDateMatchingComponents:(NSDateComponents *)date repeats:(BOOL)repeats;
@end
@interface UNNotificationRequest : NSObject
+ (instancetype)requestWithIdentifier:(NSString *)identifier content:(UNMutableNotificationContent *)content trigger:(UNCalendarNotificationTrigger *)trigger;
@end
