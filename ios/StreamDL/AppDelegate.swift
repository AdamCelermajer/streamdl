import AVFoundation
import UIKit
import UserNotifications
import StreamDLShared

// The iOS app is a thin shell (docs/IOS_DESIGN.md): the UI, the view models, the platform code
// (Keychain, background transfers, network) and the player screen are Kotlin in
// StreamDLShared.framework. Swift starts it, forwards the app delegate's events, and provides
// the VLCKit player (VlcEngine.swift).
@main
final class AppDelegate: UIResponder, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    var window: UIWindow?

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Video sound plays also with the ring/silent switch on silent (the session is activated
        // by VLC when a video plays, so other apps' audio is not stopped at launch).
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        StreamDLAppKt.startApp(engines: VlcEngineFactory())
        UNUserNotificationCenter.current().delegate = self
        // "-startRoute discover" (the UI tests): open on that tab.
        let start = UserDefaults.standard.string(forKey: "startRoute")
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = StreamDLAppKt.mainViewController(startRoute: start)
        window.overrideUserInterfaceStyle = .dark
        window.makeKeyAndVisible()
        self.window = window
        return true
    }

    // A stremio:// link tapped in the browser, also the one that started the app. The app shows what
    // it is; nothing is installed without the user. Never logged: it can hold an addon's keys.
    func application(
        _ app: UIApplication,
        open url: URL,
        options: [UIApplication.OpenURLOptionsKey: Any] = [:]
    ) -> Bool {
        guard url.scheme?.lowercased() == "stremio" else { return false }
        StreamDLAppKt.openLink(link: url.absoluteString)
        return true
    }

    // iOS relaunched the app for the background downloads' session.
    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        StreamDLAppKt.handleBackgroundSessionEvents(identifier: identifier, completion: completionHandler)
    }

    // A tap on a "download finished" notification opens the Downloads tab.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        StreamDLAppKt.openDownloads()
        completionHandler()
    }

    // Shown also while the app is open.
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound])
    }
}
