// SPDX-License-Identifier: MIT
#import <UIKit/UIKit.h>
@interface AVAudioPlayer : NSObject
- (instancetype)initWithContentsOfURL:(NSURL *)url error:(NSError * __autoreleasing *)error;
- (BOOL)play;
@end
