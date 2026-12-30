import AVKit
import StreamDLShared
import UIKit

/// Where one player shows its videos: here, or in the system's small window over other apps (Kotlin: `VideoScreen`).
/// Main thread only.
final class VlcScreen: NSObject, SharedVideoScreen {
    private struct Now {
        var playing = false
        var positionMs: Int64 = 0
        var durationMs: Int64 = 0
        var speed: Float = 1
        var live = false
        var sound = false
    }

    private let surface = VideoSurface(frame: UIScreen.main.bounds)
    private var window: AVPictureInPictureController?
    private var suspended: NSKeyValueObservation?
    private var events: SharedSmallWindowEvents?
    private var now = Now()
    private var toldAt = CACurrentMediaTime()
    /// The window opens because its button was pressed.
    private var asked = false
    /// The window closes because the full player is back.
    private var goesBack = false
    private var bar: Timer?

    /// `small`: its videos can be shown in the small window.
    init(small: Bool) {
        surface.takes = small
        super.init()
    }

    var view: UIView { surface }

    func engine() -> SharedVideoEngine { VlcEngine(box: surface.newBox()) }

    func listen(events: SharedSmallWindowEvents) { self.events = events }

    func canBeSmall() -> Bool { surface.draws && window?.isPictureInPicturePossible == true }

    func isSmall() -> Bool { surface.small }

    /// A small window that cannot be seen: the phone is locked.
    func isHidden() -> Bool { window?.isPictureInPictureSuspended == true }

    func makeSmall() {
        asked = true
        window?.startPictureInPicture()
    }

    func makeFull() {
        goesBack = true
        window?.stopPictureInPicture()
    }

    func show(playing: Bool, positionMs: Int64, durationMs: Int64, speed: Float, live: Bool, sound: Bool) {
        now = Now(playing: playing, positionMs: positionMs, durationMs: durationMs, speed: speed, live: live, sound: sound)
        toldAt = CACurrentMediaTime()
        if window == nil, now.playing, !now.sound, surface.draws { prepare() }
        guard let window else { return }
        // Leaving the app opens the small window only while a film plays (and unless iOS is told not to).
        window.canStartPictureInPictureAutomaticallyFromInline = now.playing && !now.sound && surface.draws
        window.requiresLinearPlayback = now.live
        window.invalidatePlaybackState()
    }

    func dispose() {
        events = nil
        bar?.invalidate()
        suspended = nil
        window?.stopPictureInPicture()
        window?.delegate = nil
        window?.contentSource = nil
        window = nil
        surface.small = false
        surface.clear()
    }

    private func prepare() {
        guard AVPictureInPictureController.isPictureInPictureSupported() else { return }
        let made = AVPictureInPictureController(contentSource: .init(sampleBufferDisplayLayer: surface.videoLayer, playbackDelegate: self))
        made.delegate = self
        suspended = made.observe(\.isPictureInPictureSuspended) { [weak self] window, _ in
            DispatchQueue.main.async { self?.events?.hidden(on: window.isPictureInPictureSuspended) }
        }
        window = made
    }

    /// The window counts on by itself, also while the film is paused.
    private func keepBar(_ on: Bool) {
        bar?.invalidate()
        bar = on ? Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            guard let self, !self.now.playing else { return }
            self.window?.invalidatePlaybackState()
        } : nil
    }

    private func became(small: Bool) {
        surface.small = small
        keepBar(small)
    }
}

extension VlcScreen: AVPictureInPictureControllerDelegate {
    func pictureInPictureControllerWillStartPictureInPicture(_ controller: AVPictureInPictureController) {
        goesBack = false
        became(small: true)
        controller.invalidatePlaybackState()
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ controller: AVPictureInPictureController) {
        events?.opened(asked: asked)
        asked = false
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error) {
        asked = false
        became(small: false)
        events?.closed(back: false)
    }

    func pictureInPictureController(
        _ controller: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        goesBack = true
        guard let events else { return completionHandler(false) }
        events.back { completionHandler(true) }
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ controller: AVPictureInPictureController) {
        became(small: false)
        events?.closed(back: goesBack)
        goesBack = false
    }
}

extension VlcScreen: AVPictureInPictureSampleBufferPlaybackDelegate {
    func pictureInPictureController(_ controller: AVPictureInPictureController, setPlaying playing: Bool) {
        if playing { events?.play() } else { events?.pause() }
    }

    /// The layer's clock is the system's: the film began so long ago.
    func pictureInPictureControllerTimeRangeForPlayback(_ controller: AVPictureInPictureController) -> CMTimeRange {
        guard now.durationMs > 0, !now.live else { return CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity) }
        let clock = CACurrentMediaTime()
        let length = Double(now.durationMs) / 1000
        let at = Double(now.positionMs) / 1000 + (now.playing ? (clock - toldAt) * Double(now.speed) : 0)
        return CMTimeRange(
            start: CMTime(seconds: clock - min(max(at, 0), length), preferredTimescale: 1000),
            duration: CMTime(seconds: length, preferredTimescale: 1000)
        )
    }

    func pictureInPictureControllerIsPlaybackPaused(_ controller: AVPictureInPictureController) -> Bool { !now.playing }

    func pictureInPictureController(_ controller: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}

    func pictureInPictureController(_ controller: AVPictureInPictureController, skipByInterval skipInterval: CMTime, completion completionHandler: @escaping () -> Void) {
        events?.seekBy(ms: Int64(skipInterval.seconds * 1000))
        completionHandler()
    }

    /// Locked, the film stops as it does without the small window.
    func pictureInPictureControllerShouldProhibitBackgroundAudioPlayback(_ controller: AVPictureInPictureController) -> Bool { true }
}
