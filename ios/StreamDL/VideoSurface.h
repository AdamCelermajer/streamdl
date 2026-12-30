#import <AVFoundation/AVFoundation.h>
#import <UIKit/UIKit.h>

NS_ASSUME_NONNULL_BEGIN

/// What the videos of one player are drawn on: the system's own video layer, the only kind that can also be shown
/// in the small window over other apps. MobileVLCKit 3 draws with OpenGL, which cannot, so the app brings VLC a
/// display module of its own (VideoSurface.m). A video it does not take is drawn by VLC as before, in `newBox`.
@interface VideoSurface : UIView

/// Tells VLC of the module. Once, before the first player is made.
+ (void)addToVLC;

@property (nonatomic, readonly) AVSampleBufferDisplayLayer *videoLayer;

/// Videos are to be on `videoLayer`. Without this VLC draws them all as before.
@property (atomic) BOOL takes;

/// The video of now is on `videoLayer`.
@property (atomic, readonly) BOOL draws;

/// The small window shows nothing but the pictures: while it is there, the subtitles are drawn into them.
@property (atomic) BOOL small;

/// Where VLC is to draw the next video. The one before is not shown any more.
- (UIView *)newBox;

/// No picture.
- (void)clear;

@end

NS_ASSUME_NONNULL_END
