import UIKit
import MobileVLCKit
import StreamDLShared

/// Makes what each player shows its videos on (Kotlin: `VideoEngineFactory`).
final class VlcEngineFactory: NSObject, SharedVideoEngineFactory {
    override init() {
        VideoSurface.addToVLC()
        super.init()
    }

    func screen(small: Bool) -> SharedVideoScreen { VlcScreen(small: small) }
}

/// VLCKit (MobileVLCKit 3) behind Kotlin's `VideoEngine`: the Compose player screen
/// (IosPlayer.kt) draws its controls over the video and asks this for the state 4 times a second.
/// Main thread only.
final class VlcEngine: NSObject, SharedVideoEngine {
    private let player = VLCMediaPlayer()
    private let box: UIView

    /// `box`: where VLC draws (VideoSurface.h).
    init(box: UIView) {
        self.box = box
        super.init()
        player.drawable = box
    }

    func open(url: String, userAgent: String?, referrer: String?, startMs: Int64, subtitleScale: Int32) {
        guard let link = URL(string: url) else { return }
        pictureOff = nil
        let media = VLCMedia(url: link)
        // The only request headers VLC sends (the player refuses streams that need others).
        if let ua = userAgent { media.addOption(":http-user-agent=\(ua)") }
        if let ref = referrer { media.addOption(":http-referrer=\(ref)") }
        if startMs > 0 { media.addOption(":start-time=\(Double(startMs) / 1000.0)") }
        media.addOption(":sub-text-scale=\(subtitleScale)")
        player.media = media
        player.play()
    }

    func addSubtitle(url: String, select: Bool) {
        guard let link = URL(string: url) else { return }
        _ = player.addPlaybackSlave(link, type: .subtitle, enforce: select)
    }

    func play() { player.play() }
    func pause() { player.pause() }
    func stop() { player.stop() }

    private var disposed = false
    private static let disposeQueue = DispatchQueue(label: "dev.streamdl.vlc.dispose")

    /// Stopping can wait for a stalled network stream, so it runs on a queue of its own. The
    /// block keeps the player (and the box it draws into) alive until it has stopped, then lets
    /// go of both on the main thread, where UIKit objects must be released.
    func dispose() {
        if disposed { return }
        disposed = true
        let player = self.player
        let box = self.box
        Self.disposeQueue.async {
            player.stop()
            DispatchQueue.main.async {
                box.removeFromSuperview()
                withExtendedLifetime(player) {}
            }
        }
    }

    func seekTo(ms: Int64) {
        player.time = VLCTime(number: NSNumber(value: ms))
    }

    func positionMs() -> Int64 {
        Int64(player.time.intValue)
    }

    func durationMs() -> Int64 {
        Int64(player.media?.length.intValue ?? 0)
    }

    func state() -> Int32 {
        Int32(player.state.rawValue)
    }

    func isPlaying() -> Bool { player.isPlaying }

    func hasPicture() -> Bool {
        player.hasVideoOut || tracks(player.videoTrackIndexes, player.videoTrackNames).contains { $0.id >= 0 }
    }

    /// The picture that was turned off, by VLC's number.
    private var pictureOff: Int32?

    func showPicture(on: Bool) {
        if on {
            if let track = pictureOff { player.currentVideoTrackIndex = track }
            pictureOff = nil
        } else if pictureOff == nil, player.currentVideoTrackIndex >= 0 {
            pictureOff = player.currentVideoTrackIndex
            player.currentVideoTrackIndex = -1
        }
    }

    func setRate(rate: Float) { player.rate = rate }

    func audioTracks() -> [SharedEngineTrack] {
        let known = (player.media?.tracksInformation as? [[String: Any]]) ?? []
        return tracks(player.audioTrackIndexes, player.audioTrackNames).map { track in
            guard let sound = known.first(where: { ($0[VLCMediaTracksInformationId] as? NSNumber)?.int32Value == track.id }) else { return track }
            let codec = (sound[VLCMediaTracksInformationCodec] as? NSNumber)?.uint32Value ?? 0
            let channels = (sound[VLCMediaTracksInformationAudioChannelsNumber] as? NSNumber)?.int32Value ?? 0
            return SharedEngineTrack(id: track.id, name: track.name, codec: Int32(bitPattern: codec), channels: channels)
        }
    }

    func currentAudio() -> Int32 { player.currentAudioTrackIndex }

    func selectAudio(id: Int32) { player.currentAudioTrackIndex = id }

    func subtitleTracks() -> [SharedEngineTrack] {
        tracks(player.videoSubTitlesIndexes, player.videoSubTitlesNames).filter { $0.id >= 0 }
    }

    func currentSubtitle() -> Int32 { player.currentVideoSubTitleIndex }

    func selectSubtitle(id: Int32) { player.currentVideoSubTitleIndex = id }

    /// (VLC counts in microseconds.)
    func delaySubtitles(ms: Int32) { player.currentVideoSubTitleDelay = Int(ms) * 1000 }
    func delaySound(ms: Int32) { player.currentAudioPlaybackDelay = Int(ms) * 1000 }

    func chapters() -> [SharedEngineChapter] {
        // (-1: of the title that plays.)
        let found = (player.chapterDescriptions(ofTitle: -1) as [Any]?) ?? []
        return found.compactMap { entry in
            guard let chapter = entry as? [String: Any],
                  let start = chapter[VLCChapterDescriptionTimeOffset] as? NSNumber else { return nil }
            return SharedEngineChapter(startMs: start.int64Value, name: chapter[VLCChapterDescriptionName] as? String)
        }
    }

    private func tracks(_ ids: [Any]?, _ names: [Any]?) -> [SharedEngineTrack] {
        let ids = ids ?? []
        let names = names ?? []
        var out: [SharedEngineTrack] = []
        for (i, value) in ids.enumerated() {
            guard let id = (value as? NSNumber)?.int32Value else { continue }
            let name = i < names.count ? ((names[i] as? String) ?? "Track \(i + 1)") : "Track \(i + 1)"
            out.append(SharedEngineTrack(id: id, name: name, codec: 0, channels: 0))
        }
        return out
    }
}
