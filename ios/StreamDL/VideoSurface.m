// The display module needs VLC's own headers (ios/vlc, of the version in project.yml) and reads the picture that its
// decoder attaches: look at both when MobileVLCKit gets a new version.
#import "VideoSurface.h"
#import <VideoToolbox/VideoToolbox.h>

#define MODULE_STRING "systemlayer"
#define MODULE_NAME systemlayer
#include <vlc_common.h>
#include <vlc_picture_pool.h>
#include <vlc_plugin.h>
#include <vlc_subpicture.h>
#include <vlc_vout_display.h>

#pragma mark - A line of subtitles

/// A picture of text and its place, from 0 to 1 as a part of the video.
@interface SubtitlePicture : NSObject {
@public
    CGImageRef image;
    CGRect place;
    CGFloat alpha;
}
@end

@implementation SubtitlePicture
- (void)dealloc {
    CGImageRelease(image);
}
@end

static CGImageRef ImageOf(const picture_t *pic, CGFloat white) {
    const video_format_t *f = &pic->format;
    const plane_t *p = &pic->p[0];
    if (f->i_chroma != VLC_CODEC_RGBA || !f->i_visible_width || !f->i_visible_height) return NULL;
    const size_t row = f->i_visible_width * 4;
    NSMutableData *data = [NSMutableData dataWithLength:row * f->i_visible_height];
    uint8_t *to = data.mutableBytes;
    for (unsigned y = 0; y < f->i_visible_height; y++, to += row) {
        memcpy(to, p->p_pixels + (y + f->i_y_offset) * p->i_pitch + f->i_x_offset * 4, row);
        // (White of a film in HDR is far brighter than the white of a text should be.)
        if (white < 1) for (size_t x = 0; x < row; x++) if (x % 4 != 3) to[x] = (uint8_t)(to[x] * white);
    }
    CGDataProviderRef from = CGDataProviderCreateWithCFData((__bridge CFDataRef)data);
    CGColorSpaceRef space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    CGImageRef image = CGImageCreate(f->i_visible_width, f->i_visible_height, 8, 32, row, space, (CGBitmapInfo)kCGImageAlphaLast, from, NULL, false, kCGRenderingIntentDefault);
    CGColorSpaceRelease(space);
    CGDataProviderRelease(from);
    return image;
}

static NSArray<SubtitlePicture *> *PicturesOf(const subpicture_t *sub, CGFloat white) {
    const CGFloat width = sub->i_original_picture_width, height = sub->i_original_picture_height;
    NSMutableArray *all = [NSMutableArray array];
    if (width <= 0 || height <= 0) return all;
    for (const subpicture_region_t *r = sub->p_region; r; r = r->p_next) {
        CGImageRef image = r->p_picture ? ImageOf(r->p_picture, white) : NULL;
        if (!image) continue;
        SubtitlePicture *one = [SubtitlePicture new];
        one->image = image;
        one->place = CGRectMake(r->i_x / width, r->i_y / height, CGImageGetWidth(image) / width, CGImageGetHeight(image) / height);
        one->alpha = sub->i_alpha * r->i_alpha / (255.0 * 255.0);
        [all addObject:one];
    }
    return all;
}

/// In the small window a line at the bottom is larger, as far as it fits.
static CGRect SmallPlace(CGRect place, BOOL alone) {
    const BOOL line = alone && CGRectGetMinY(place) > 0.6 && fabs(CGRectGetMidX(place) - 0.5) < 0.06 && place.size.height < 0.3 && place.size.width > 0;
    if (!line) return place;
    const CGFloat by = MAX(1, MIN(1.4, 0.97 / place.size.width));
    const CGFloat width = place.size.width * by, height = place.size.height * by;
    const CGFloat bottom = MIN(0.98, CGRectGetMaxY(place) + (height - place.size.height) / 4);
    return CGRectMake(0.5 - width / 2, bottom - height, width, height);
}

static CGContextRef Canvas(void *pixels, size_t width, size_t height, size_t row) {
    CGColorSpaceRef space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
    CGContextRef context = CGBitmapContextCreate(pixels, width, height, 8, row, space, (CGBitmapInfo)kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Little);
    CGColorSpaceRelease(space);
    return context;
}

/// One picture of all of them for a small window of `size`; its place is in Core Graphics' pixels, which count from the bottom.
static SubtitlePicture *Together(NSArray<SubtitlePicture *> *lines, CGSize size) {
    CGRect all = CGRectNull;
    CGRect places[lines.count + 1];
    for (NSUInteger i = 0; i < lines.count; i++) {
        const CGRect p = SmallPlace(lines[i]->place, lines.count == 1);
        places[i] = CGRectMake(p.origin.x * size.width, (1 - CGRectGetMaxY(p)) * size.height, p.size.width * size.width, p.size.height * size.height);
        all = CGRectUnion(all, places[i]);
    }
    all = CGRectIntersection(CGRectIntegral(all), CGRectMake(0, 0, size.width, size.height));
    if (CGRectIsEmpty(all)) return nil;
    CGContextRef context = Canvas(NULL, all.size.width, all.size.height, 0);
    if (!context) return nil;
    CGContextTranslateCTM(context, -all.origin.x, -all.origin.y);
    for (NSUInteger i = 0; i < lines.count; i++) {
        CGContextSetAlpha(context, lines[i]->alpha);
        CGContextDrawImage(context, places[i], lines[i]->image);
    }
    SubtitlePicture *one = [SubtitlePicture new];
    one->image = CGBitmapContextCreateImage(context);
    one->place = all;
    one->alpha = 1;
    CGContextRelease(context);
    return one->image ? one : nil;
}

#pragma mark - The view

/// What VLC is given to draw in. Its OpenGL view goes into it where the module does not take the video.
@interface VideoBox : UIView
@property (atomic, weak) VideoSurface *surface;
@end

@implementation VideoBox
- (void)layoutSubviews {
    [super layoutSubviews];
    for (UIView *view in self.subviews) view.frame = self.bounds;
}
@end

@interface VideoLayerView : UIView
@end

@implementation VideoLayerView
+ (Class)layerClass {
    return AVSampleBufferDisplayLayer.class;
}
@end

@class VideoDisplay;

@interface VideoSurface ()
- (void)tellSize;
@property (atomic, readwrite) BOOL draws;
/// The box of the video of now.
@property (atomic, weak) VideoBox *box;
/// VLC's side of it.
@property (atomic, weak) VideoDisplay *display;
/// Its size in pixels: VLC makes the letters of subtitles as large as they are shown.
@property (atomic) CGSize pixels;
- (void)taken:(BOOL)taken by:(VideoBox *)box;
- (void)enqueue:(CMSampleBufferRef)sample;
- (void)showLines:(nullable NSArray<SubtitlePicture *> *)lines shape:(CGSize)shape;
@end

/// One opened display: VLC calls it on its own thread.
@interface VideoDisplay : NSObject {
@public
    vout_display_t *vd;
    VideoSurface *surface;
    VideoBox *box;
    picture_pool_t *pool;
}
- (void)show:(picture_t *)pic with:(subpicture_t *)sub;
- (void)linesOf:(subpicture_t *)sub;
/// On any thread.
- (void)fitTo:(CGSize)pixels;
- (void)closed;
@end

@implementation VideoSurface {
    VideoLayerView *_layerView;
    UIView *_linesView;
    NSArray<SubtitlePicture *> *_lines;
    CGSize _shape;
    CMSampleBufferRef _last;
}

- (instancetype)initWithFrame:(CGRect)frame {
    if (!(self = [super initWithFrame:frame])) return nil;
    self.backgroundColor = UIColor.blackColor;
    self.clipsToBounds = YES;
    self.userInteractionEnabled = NO;
    _layerView = [[VideoLayerView alloc] initWithFrame:self.bounds];
    _layerView.hidden = YES;
    self.videoLayer.videoGravity = AVLayerVideoGravityResizeAspect;
    // (Platform/Awake.kt says when the screen stays on.)
    self.videoLayer.preventsDisplaySleepDuringVideoPlayback = NO;
    _linesView = [[UIView alloc] initWithFrame:self.bounds];
    [self addSubview:_layerView];
    [self addSubview:_linesView];
    [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(seenAgain) name:UIApplicationWillEnterForegroundNotification object:nil];
    return self;
}

- (void)dealloc {
    [NSNotificationCenter.defaultCenter removeObserver:self];
    if (_last) CFRelease(_last);
}

- (AVSampleBufferDisplayLayer *)videoLayer {
    return (AVSampleBufferDisplayLayer *)_layerView.layer;
}

- (UIView *)newBox {
    VideoBox *box = [[VideoBox alloc] initWithFrame:self.bounds];
    box.backgroundColor = UIColor.blackColor;
    box.surface = self;
    self.box = box;
    [self insertSubview:box atIndex:0];
    // (The small window keeps the last picture until the next video has one.)
    if (!self.small) [self clear];
    [self setNeedsLayout];
    return box;
}

- (void)taken:(BOOL)taken by:(VideoBox *)box {
    dispatch_async(dispatch_get_main_queue(), ^{
        if (self.box != box) return;
        self.draws = taken;
        self->_layerView.hidden = !taken;
    });
}

- (void)layoutSubviews {
    [super layoutSubviews];
    [CATransaction begin];
    CATransaction.disableActions = YES;
    for (UIView *view in self.subviews) view.frame = self.bounds;
    [self placeLines];
    [CATransaction commit];
    const CGFloat scale = self.window.screen.scale ?: UIScreen.mainScreen.scale;
    self.pixels = CGSizeMake(self.bounds.size.width * scale, self.bounds.size.height * scale);
    [self tellSize];
}

#pragma mark The pictures

/// (The layer itself may only be used on the main thread since iOS 17, its renderer on any.)
- (id<AVQueuedSampleBufferRendering>)renderer {
    if (@available(iOS 17.0, *)) return self.videoLayer.sampleBufferRenderer;
    return self.videoLayer;
}

- (void)enqueue:(CMSampleBufferRef)sample {
    @synchronized(self) {
        id<AVQueuedSampleBufferRendering> renderer = self.renderer;
        if ([self isStuck:renderer]) [renderer flush];
        [renderer enqueueSampleBuffer:sample];
        CFRetain(sample);
        if (_last) CFRelease(_last);
        _last = sample;
    }
}

- (BOOL)isStuck:(id<AVQueuedSampleBufferRendering>)renderer {
    if (@available(iOS 17.0, *)) {
        AVSampleBufferVideoRenderer *video = (AVSampleBufferVideoRenderer *)renderer;
        return video.status == AVQueuedSampleBufferRenderingStatusFailed || video.requiresFlushToResumeDecoding;
    }
    AVSampleBufferDisplayLayer *layer = (AVSampleBufferDisplayLayer *)renderer;
    return layer.status == AVQueuedSampleBufferRenderingStatusFailed || layer.requiresFlushToResumeDecoding;
}

/// The system takes the picture away while the app is not on the screen: a paused film has no other one.
- (void)seenAgain {
    @synchronized(self) {
        id<AVQueuedSampleBufferRendering> renderer = self.renderer;
        if (!_last || ![self isStuck:renderer]) return;
        [renderer flush];
        [renderer enqueueSampleBuffer:_last];
    }
}

- (void)clear {
    @synchronized(self) {
        if (@available(iOS 17.0, *)) [self.videoLayer.sampleBufferRenderer flushWithRemovalOfDisplayedImage:YES completionHandler:nil];
        else [self.videoLayer flushAndRemoveImage];
        if (_last) CFRelease(_last);
        _last = NULL;
    }
    [self showLines:nil shape:_shape];
}

#pragma mark The subtitles

- (void)showLines:(NSArray<SubtitlePicture *> *)lines shape:(CGSize)shape {
    _lines = lines;
    _shape = shape;
    [CATransaction begin];
    CATransaction.disableActions = YES;
    NSMutableArray *layers = [NSMutableArray array];
    for (SubtitlePicture *line in lines) {
        CALayer *layer = [CALayer layer];
        layer.contents = (__bridge id)line->image;
        layer.opacity = line->alpha;
        [layers addObject:layer];
    }
    _linesView.layer.sublayers = layers;
    [self placeLines];
    [CATransaction commit];
}

- (void)placeLines {
    if (_shape.width <= 0 || _shape.height <= 0) return;
    const CGRect video = AVMakeRectWithAspectRatioInsideRect(_shape, self.bounds);
    [_linesView.layer.sublayers enumerateObjectsUsingBlock:^(CALayer *layer, NSUInteger i, BOOL *stop) {
        const CGRect p = self->_lines[i]->place;
        layer.frame = CGRectMake(video.origin.x + p.origin.x * video.size.width, video.origin.y + p.origin.y * video.size.height, p.size.width * video.size.width, p.size.height * video.size.height);
    }];
}

- (void)tellSize {
    [self.display fitTo:self.pixels];
}

+ (void)addToVLC {
    extern void AddSystemLayer(void);
    static dispatch_once_t once;
    dispatch_once(&once, ^{ AddSystemLayer(); });
}

@end

#pragma mark - VLC's side

/// The beginning of what VLC's decoder and converter attach to a picture (modules/codec/vt_utils.c).
struct attached {
    picture_context_t s;
    CVPixelBufferRef buffer;
};

enum { MOST_REGIONS = 16, SMALL_WIDTH = 1280 };

@implementation VideoDisplay {
    CMVideoFormatDescriptionRef _format;
    CVPixelBufferRef _shown;
    // The subtitles that are shown: held, so that a new one cannot have the address of an old one.
    picture_t *_held[MOST_REGIONS];
    int _heldPlace[MOST_REGIONS][3];
    int _heldCount;
    // Pictures with their subtitles in them, for the small window.
    BOOL _mixes;
    VTPixelTransferSessionRef _copier;
    CVPixelBufferPoolRef _copies;
    CGSize _copySize;
    /// All the lines of now in one picture, as large as it is drawn.
    SubtitlePicture *_mixed;
}

- (void)dealloc {
    if (pool) picture_pool_Release(pool);
    if (_format) CFRelease(_format);
    CVPixelBufferRelease(_shown);
    [self letGo];
    if (_copier) {
        VTPixelTransferSessionInvalidate(_copier);
        CFRelease(_copier);
    }
    if (_copies) CVPixelBufferPoolRelease(_copies);
}

- (void)fitTo:(CGSize)pixels {
    @synchronized(self) {
        if (vd && pixels.width >= 1 && pixels.height >= 1) vout_display_SendEventDisplaySize(vd, (int)pixels.width, (int)pixels.height);
    }
}

- (void)closed {
    @synchronized(self) {
        vd = NULL;
    }
}

- (void)letGo {
    for (int i = 0; i < _heldCount; i++) picture_Release(_held[i]);
    _heldCount = 0;
}

/// The size of the video as it is seen.
- (CGSize)shape {
    const video_format_t *f = &vd->source;
    const CGFloat width = f->i_visible_width, height = f->i_visible_height;
    return f->i_sar_num && f->i_sar_den ? CGSizeMake(width * f->i_sar_num / f->i_sar_den, height) : CGSizeMake(width, height);
}

- (void)show:(picture_t *)pic with:(subpicture_t *)sub {
    if (!pic->context || surface.box != box) return;
    CVPixelBufferRef buffer = ((struct attached *)pic->context)->buffer;
    if (!buffer || CFGetTypeID(buffer) != CVPixelBufferGetTypeID()) return;
    [self describe:buffer];
    CVPixelBufferRef mixed = NULL;
    BOOL sameLines = YES;
    if (surface.small) {
        // (From the first line on all of them: the pictures stay alike.)
        if (!_mixes && sub && sub->p_region) {
            [self tell:nil];
            [self letGo];
            _mixes = YES;
        }
        if (_mixes) sameLines = [self isHeld:sub];
    } else if (_mixes) {
        _mixes = sameLines = NO;
        [self letGo];
    }
    // VLC shows the picture of a paused film again and again.
    if (buffer == _shown && sameLines) return;
    if (_mixes) mixed = [self mix:buffer with:sub same:sameLines];
    CVPixelBufferRetain(buffer);
    CVPixelBufferRelease(_shown);
    _shown = buffer;
    [self enqueue:mixed ?: buffer at:pic->date];
    if (mixed) CVPixelBufferRelease(mixed);
}

- (void)enqueue:(CVPixelBufferRef)buffer at:(vlc_tick_t)date {
    if (!_format || !CMVideoFormatDescriptionMatchesImageBuffer(_format, buffer)) {
        if (_format) CFRelease(_format);
        _format = NULL;
        if (CMVideoFormatDescriptionCreateForImageBuffer(NULL, buffer, &_format)) return;
    }
    // VLC's clock is the layer's. What is late, or shown while the film is paused, comes at once.
    const vlc_tick_t now = mdate();
    if (date < now || date > now + CLOCK_FREQ / 5) date = now;
    const CMSampleTimingInfo time = { kCMTimeInvalid, CMTimeMake(date, CLOCK_FREQ), kCMTimeInvalid };
    CMSampleBufferRef sample = NULL;
    if (CMSampleBufferCreateReadyWithImageBuffer(NULL, buffer, _format, &time, &sample) || !sample) return;
    [surface enqueue:sample];
    CFRelease(sample);
}

/// What a decoder of VLC's own does not say with the picture: its shape and its colours.
- (void)describe:(CVPixelBufferRef)buffer {
    const video_format_t *f = &vd->source;
    if (f->i_sar_num && f->i_sar_den && f->i_sar_num != f->i_sar_den) {
        NSDictionary *shape = @{(id)kCVImageBufferPixelAspectRatioHorizontalSpacingKey: @(f->i_sar_num), (id)kCVImageBufferPixelAspectRatioVerticalSpacingKey: @(f->i_sar_den)};
        CVBufferSetAttachment(buffer, kCVImageBufferPixelAspectRatioKey, (__bridge CFDictionaryRef)shape, kCVAttachmentMode_ShouldPropagate);
    }
    if (CVBufferHasAttachment(buffer, kCVImageBufferYCbCrMatrixKey) || CVBufferHasAttachment(buffer, kCVImageBufferColorPrimariesKey)) return;
    const BOOL large = f->i_visible_height > 576;
    CFStringRef primaries = large ? kCVImageBufferColorPrimaries_ITU_R_709_2 : kCVImageBufferColorPrimaries_SMPTE_C;
    if (f->primaries == COLOR_PRIMARIES_BT2020) primaries = kCVImageBufferColorPrimaries_ITU_R_2020;
    else if (f->primaries == COLOR_PRIMARIES_BT709) primaries = kCVImageBufferColorPrimaries_ITU_R_709_2;
    else if (f->primaries == COLOR_PRIMARIES_BT601_625) primaries = kCVImageBufferColorPrimaries_EBU_3213;
    else if (f->primaries == COLOR_PRIMARIES_DCI_P3) primaries = kCVImageBufferColorPrimaries_P3_D65;
    CFStringRef transfer = kCVImageBufferTransferFunction_ITU_R_709_2;
    if (f->transfer == TRANSFER_FUNC_SMPTE_ST2084) transfer = kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ;
    else if (f->transfer == TRANSFER_FUNC_HLG) transfer = kCVImageBufferTransferFunction_ITU_R_2100_HLG;
    CFStringRef matrix = large ? kCVImageBufferYCbCrMatrix_ITU_R_709_2 : kCVImageBufferYCbCrMatrix_ITU_R_601_4;
    if (f->space == COLOR_SPACE_BT2020) matrix = kCVImageBufferYCbCrMatrix_ITU_R_2020;
    else if (f->space == COLOR_SPACE_BT709) matrix = kCVImageBufferYCbCrMatrix_ITU_R_709_2;
    else if (f->space == COLOR_SPACE_BT601) matrix = kCVImageBufferYCbCrMatrix_ITU_R_601_4;
    CVBufferSetAttachment(buffer, kCVImageBufferColorPrimariesKey, primaries, kCVAttachmentMode_ShouldPropagate);
    CVBufferSetAttachment(buffer, kCVImageBufferTransferFunctionKey, transfer, kCVAttachmentMode_ShouldPropagate);
    CVBufferSetAttachment(buffer, kCVImageBufferYCbCrMatrixKey, matrix, kCVAttachmentMode_ShouldPropagate);
}

/// The same subtitles as the time before. If not, these are held from now on.
- (BOOL)isHeld:(const subpicture_t *)sub {
    int count = 0;
    BOOL same = YES;
    for (const subpicture_region_t *r = sub ? sub->p_region : NULL; r && count < MOST_REGIONS; r = r->p_next) {
        if (!r->p_picture) continue;
        const int *was = _heldPlace[count];
        if (count >= _heldCount || _held[count] != r->p_picture || was[0] != r->i_x || was[1] != r->i_y || was[2] != sub->i_alpha * r->i_alpha) same = NO;
        count++;
    }
    if (same && count == _heldCount) return YES;
    [self letGo];
    for (const subpicture_region_t *r = sub ? sub->p_region : NULL; r && _heldCount < MOST_REGIONS; r = r->p_next) {
        if (!r->p_picture) continue;
        _heldPlace[_heldCount][0] = r->i_x;
        _heldPlace[_heldCount][1] = r->i_y;
        _heldPlace[_heldCount][2] = sub->i_alpha * r->i_alpha;
        _held[_heldCount++] = picture_Hold(r->p_picture);
    }
    return NO;
}

- (void)linesOf:(subpicture_t *)sub {
    if (surface.box != box) return;
    if (surface.small) {
        if (_mixes) return;
        sub = NULL;
    }
    if (![self isHeld:sub]) [self tell:sub ? PicturesOf(sub, 1) : nil];
}

/// The lines over the video, from now on.
- (void)tell:(NSArray<SubtitlePicture *> *)lines {
    const CGSize shape = self.shape;
    VideoSurface *to = surface;
    VideoBox *from = box;
    dispatch_async(dispatch_get_main_queue(), ^{
        if (to.box == from) [to showLines:lines shape:shape];
    });
}

/// A copy of the picture with the subtitles in it, no larger than the small window needs.
- (CVPixelBufferRef)mix:(CVPixelBufferRef)buffer with:(const subpicture_t *)sub same:(BOOL)same {
    const CGSize shape = self.shape;
    if (shape.width < 2 || shape.height < 2) return NULL;
    const CGFloat by = MIN(1, SMALL_WIDTH / shape.width);
    const CGSize size = CGSizeMake(round(shape.width * by / 2) * 2, round(shape.height * by / 2) * 2);
    if (!_copier && VTPixelTransferSessionCreate(NULL, &_copier)) return NULL;
    if (!_copies || !CGSizeEqualToSize(size, _copySize)) {
        if (_copies) CVPixelBufferPoolRelease(_copies);
        _copies = NULL;
        _copySize = size;
        NSDictionary *kind = @{
            (id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_32BGRA), (id)kCVPixelBufferWidthKey: @(size.width), (id)kCVPixelBufferHeightKey: @(size.height),
            (id)kCVPixelBufferIOSurfacePropertiesKey: @{},
        };
        if (CVPixelBufferPoolCreate(NULL, NULL, (__bridge CFDictionaryRef)kind, &_copies)) return NULL;
    }
    CVPixelBufferRef copy = NULL;
    if (CVPixelBufferPoolCreatePixelBuffer(NULL, _copies, &copy)) return NULL;
    if (VTPixelTransferSessionTransferImage(_copier, buffer, copy)) {
        CVPixelBufferRelease(copy);
        return NULL;
    }
    CVBufferRemoveAttachment(copy, kCVImageBufferPixelAspectRatioKey);
    CVBufferRemoveAttachment(copy, kCVImageBufferCleanApertureKey);
    if (!same) _mixed = sub ? Together(PicturesOf(sub, [self whiteOf:copy]), size) : nil;
    if (_mixed) [self draw:_mixed on:copy];
    return copy;
}

- (CGFloat)whiteOf:(CVPixelBufferRef)buffer {
    CFTypeRef transfer = CVBufferCopyAttachment(buffer, kCVImageBufferTransferFunctionKey, NULL);
    CGFloat white = 1;
    if (transfer && CFEqual(transfer, kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ)) white = 0.58;
    else if (transfer && CFEqual(transfer, kCVImageBufferTransferFunction_ITU_R_2100_HLG)) white = 0.75;
    if (transfer) CFRelease(transfer);
    return white;
}

- (void)draw:(SubtitlePicture *)lines on:(CVPixelBufferRef)buffer {
    if (CVPixelBufferLockBaseAddress(buffer, 0)) return;
    CGContextRef context = Canvas(CVPixelBufferGetBaseAddress(buffer), CVPixelBufferGetWidth(buffer), CVPixelBufferGetHeight(buffer), CVPixelBufferGetBytesPerRow(buffer));
    if (context) {
        CGContextDrawImage(context, lines->place, lines->image);
        CGContextRelease(context);
    }
    CVPixelBufferUnlockBaseAddress(buffer, 0);
}

@end

static VideoDisplay *Of(vout_display_t *vd) {
    return (__bridge VideoDisplay *)(void *)vd->sys;
}

static picture_pool_t *Pool(vout_display_t *vd, unsigned count) {
    VideoDisplay *display = Of(vd);
    if (!display->pool) display->pool = picture_pool_NewFromFormat(&vd->fmt, count);
    return display->pool;
}

static void Prepare(vout_display_t *vd, picture_t *pic, subpicture_t *sub) {
    @autoreleasepool {
        [Of(vd) show:pic with:sub];
    }
}

static void Display(vout_display_t *vd, picture_t *pic, subpicture_t *sub) {
    @autoreleasepool {
        [Of(vd) linesOf:sub];
    }
    picture_Release(pic);
    if (sub) subpicture_Delete(sub);
}

static int Control(vout_display_t *vd, int query, va_list args) {
    (void)vd;
    (void)args;
    // (The layer places the picture by itself.)
    return query == VOUT_DISPLAY_CHANGE_VIEWPOINT || query == VOUT_DISPLAY_RESET_PICTURES ? VLC_EGENERIC : VLC_SUCCESS;
}

/// The layer takes the pictures of the system's decoder as they are; those of VLC's own decoders are copied into the
/// same kind. 0: VLC's OpenGL view can do more with it.
static vlc_fourcc_t ChromaFor(const video_format_t *f) {
    if (f->orientation != ORIENT_NORMAL || f->projection_mode != PROJECTION_MODE_RECTANGULAR) return 0;
    switch (f->i_chroma) {
        case VLC_CODEC_CVPX_NV12:
        case VLC_CODEC_CVPX_P010:
        case VLC_CODEC_CVPX_BGRA:
        case VLC_CODEC_CVPX_UYVY:
        case VLC_CODEC_CVPX_I420:
            return f->i_chroma;
    }
    if (f->b_color_range_full || f->i_x_offset || f->i_y_offset) return 0;
    switch (f->i_chroma) {
        case VLC_CODEC_I420:
        case VLC_CODEC_NV12:
            return VLC_CODEC_CVPX_NV12;
        case VLC_CODEC_I420_10L:
        case VLC_CODEC_P010:
            return VLC_CODEC_CVPX_P010;
    }
    return 0;
}

static int Open(vlc_object_t *object) {
    vout_display_t *vd = (vout_display_t *)object;
    @autoreleasepool {
        id drawable = (__bridge id)var_InheritAddress(vd, "drawable-nsobject");
        if (![drawable isKindOfClass:VideoBox.class]) return VLC_EGENERIC;
        VideoBox *box = drawable;
        VideoSurface *surface = box.surface;
        const vlc_fourcc_t chroma = surface.takes ? ChromaFor(&vd->source) : 0;
        [surface taken:chroma != 0 by:box];
        if (!chroma) return VLC_EGENERIC;
        VideoDisplay *display = [VideoDisplay new];
        display->vd = vd;
        display->surface = surface;
        display->box = box;
        vd->fmt.i_chroma = chroma;
        static const vlc_fourcc_t subtitles[] = { VLC_CODEC_RGBA, 0 };
        vd->info.has_pictures_invalid = false;
        vd->info.subpicture_chromas = subtitles;
        vd->sys = (vout_display_sys_t *)(__bridge_retained void *)display;
        vd->pool = Pool;
        vd->prepare = Prepare;
        vd->display = Display;
        vd->control = Control;
        surface.display = display;
        [surface tellSize];
        return VLC_SUCCESS;
    }
}

static void Close(vlc_object_t *object) {
    vout_display_t *vd = (vout_display_t *)object;
    @autoreleasepool {
        VideoDisplay *display = (__bridge_transfer VideoDisplay *)(void *)vd->sys;
        vd->sys = NULL;
        [display closed];
    }
}

typedef int (*module_entry)(int (*)(void *, void *, int, ...), void *);

/// MobileVLCKit's list of its modules.
extern module_entry vlc_static_modules[];

/// VLC's own OpenGL display, which the module is added to.
static module_entry openGL;

static int Entry(vlc_set_cb vlc_set, void *opaque) {
    const int result = openGL(vlc_set, opaque);
    if (result) return result;
    module_t *module;
    if (vlc_plugin_set(VLC_MODULE_CREATE, &module) || vlc_module_set(VLC_MODULE_NAME, MODULE_STRING)) goto error;
    set_description("the system's video layer")
    // (Above OpenGL's 300: it is asked first.)
    set_capability("vout display", 400)
    set_callbacks(Open, Close)
    return 0;
error:
    return -1;
}

/// Asks a module only for its name.
static int NameOf(void *opaque, void *target, int property, ...) {
    (void)target;
    const char **name = opaque;
    va_list args;
    va_start(args, property);
    if (property == VLC_MODULE_CREATE) {
        *va_arg(args, void **) = opaque;
    } else if (property == VLC_CONFIG_CREATE) {
        (void)va_arg(args, int);
        *va_arg(args, void **) = opaque;
    } else if (property == VLC_MODULE_NAME && !*name) {
        *name = va_arg(args, const char *);
    }
    va_end(args);
    return 0;
}

void AddSystemLayer(void) {
    for (module_entry *entry = vlc_static_modules; *entry; entry++) {
        const char *name = NULL;
        (*entry)(NameOf, &name);
        if (!name || strcmp(name, "ios")) continue;
        openGL = *entry;
        *entry = (module_entry)Entry;
        return;
    }
}
