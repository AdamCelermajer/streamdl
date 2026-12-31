import XCTest

/// Starts the app on each main screen without an account and takes a screenshot (CI uploads
/// them). The screens must come up and the app must keep running; the content (catalogs from
/// Cinemeta) needs the network.
final class ScreenshotTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = true
    }

    func testMainScreens() {
        let screens: [(String, UInt32)] = [
            ("home", 15), ("discover", 12), ("search", 5), ("library", 5), ("downloads", 5), ("settings", 5),
            // Big Buck Bunny on Cinemeta.
            ("detail/movie/tt1254207", 12),
        ]
        for (route, wait) in screens {
            let app = XCUIApplication()
            app.launchArguments = ["-startRoute", route]
            app.launch()
            sleep(wait)
            // The simulator's one-time keyboard tip ("Speed up your typing...") covers the search screen.
            let tip = app.buttons["Continue"]
            if tip.exists && tip.isHittable { tip.tap(); sleep(1) }
            XCTAssertEqual(app.state, .runningForeground, "\(route): the app is not running")
            save(XCUIScreen.main.screenshot(), name: route.components(separatedBy: "/").first ?? route)
            app.terminate()
        }
    }

    /// The download path end to end, without an account: Settings -> "Download
    /// test clip" (debug builds: a 1 MB Creative Commons clip as a movie download). Rust resolves
    /// it, the background URLSession moves the bytes, Rust files it under Documents/Movies. Then
    /// the Downloads tab lists it under "Downloaded", and it plays offline in VLCKit.
    func testDownloadAndPlayOffline() {
        let app = XCUIApplication()
        app.launchArguments = ["-startRoute", "settings"]
        app.launch()
        sleep(5)

        // Where there is a small window (simulated: on the iPad only) the clip is drawn in the way for it, else as before.
        let small = element(app, label: "Picture in picture (beta)")
        var isSmall = false
        func turnOn() {
            if !isSmall && small.exists && small.isHittable { small.tap(); isSmall = true }
        }
        turnOn()
        let button = element(app, label: "Download test clip")
        var swipes = 0
        while !(button.exists && button.isHittable) && swipes < 12 {
            app.swipeUp()
            swipes += 1
            turnOn()
        }
        XCTAssertEqual(isSmall, UIDevice.current.userInterfaceIdiom == .pad, "the switch for picture in picture")
        guard button.exists else {
            save(XCUIScreen.main.screenshot(), name: "settings-bottom")
            XCTFail("no \"Download test clip\" button (a debug build has one)")
            return
        }
        // The developer card is the last item: scroll to the end so the button is above the
        // bottom bar, and let the scroll stop before tapping.
        app.swipeUp()
        app.swipeUp()
        sleep(2)
        let queued = element(app, label: "Queued: see the Downloads tab")
        for attempt in 1...2 {
            if button.isHittable { button.tap() } else { button.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
            if queued.waitForExistence(timeout: 10) { break }
            save(XCUIScreen.main.screenshot(), name: "settings-after-tap-\(attempt)")
            if attempt == 2 {
                // The card shows the error from startDownload in place of "Queued".
                let texts = app.descendants(matching: .any).matching(NSPredicate(format: "label != %@", "")).allElementsBoundByIndex.suffix(6).map { $0.label }
                XCTFail("the test clip was not queued; the end of Settings shows: \(texts)")
                return
            }
            sleep(2)
        }

        // The first download asks for notifications (for "download finished").
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 20) { allow.tap() }

        tapNavigation(app, "Downloads")
        let downloaded = element(app, label: "Downloaded")
        let done = downloaded.waitForExistence(timeout: 120)
        save(XCUIScreen.main.screenshot(), name: "downloads-finished")
        XCTAssertTrue(done, "the test clip did not finish downloading in 120 s")
        guard done else { return }

        // The finished movie's row ("Big Buck Bunny", "2008 · 1 MB") plays the file offline.
        let row = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "Big Buck Bunny")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "no downloaded row for the clip")
        row.tap()
        // The controls (title, clock) show for the first 5 s.
        sleep(3)
        let smallButton = element(app, label: "Picture in picture")
        var hasSmall = smallButton.exists
        save(XCUIScreen.main.screenshot(), name: "player-offline")
        let failure = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS[c] %@ OR label CONTAINS[c] %@ OR label CONTAINS[c] %@",
            "could not be played", "moved or deleted", "stopped before the end"))
        XCTAssertEqual(failure.count, 0, "the player shows an error for the downloaded file")
        XCTAssertEqual(app.state, .runningForeground, "the app is not running after playback started")
        // The 10 s clip plays to its end, and the player closes by itself: the Downloads tab is
        // back (its "Downloaded" label can be tapped again).
        let back = XCTWaiter().wait(for: [XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == true AND hittable == true"), object: downloaded)], timeout: 45)
        save(XCUIScreen.main.screenshot(), name: "after-playback")
        XCTAssertEqual(back, .completed, "the player did not close at the end of the 10 s clip")
        // On a device that was just started the system allows the small window only after the first film: once more then.
        if isSmall && !hasSmall && back == .completed {
            row.tap()
            hasSmall = smallButton.waitForExistence(timeout: 5)
            _ = XCTWaiter().wait(for: [XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "exists == true AND hittable == true"), object: downloaded)], timeout: 45)
        }
        XCTAssertEqual(hasSmall, isSmall, "the player's button for the small window")
        XCTAssertEqual(failure.count, 0, "the player shows an error")
        XCTAssertEqual(app.state, .runningForeground, "the app is not running after playback")
    }

    /// A torrent, from real people: Settings -> "Play test torrent" (debug builds: a Creative Commons film). It plays; then
    /// the app leaves the screen for long enough that iOS stops it, and the film goes on when the app is back.
    func testTorrentPlaysAndGoesOn() {
        let app = XCUIApplication()
        // (Without the small window, which it would go on in.)
        app.launchArguments = ["-startRoute", "settings", "-player.small_window", "NO"]
        app.launch()
        sleep(5)
        let button = element(app, label: "Play test torrent")
        var swipes = 0
        while !(button.exists && button.isHittable) && swipes < 12 {
            app.swipeUp()
            swipes += 1
        }
        guard button.exists else { return XCTFail("no \"Play test torrent\" button (a debug build has one)") }
        app.swipeUp()
        app.swipeUp()
        sleep(2)
        button.tap()

        let begun = Date()
        guard let first = wait(app, until: 5, seconds: 180) else { return }
        print("the film is at \(first) s after \(Int(Date().timeIntervalSince(begun))) s")
        save(XCUIScreen.main.screenshot(), name: "torrent")

        XCUIDevice.shared.press(.home)
        sleep(45)
        let stopped = app.state == .runningBackgroundSuspended
        print("away for 45 s; stopped by iOS: \(stopped), state \(app.state.rawValue)")
        app.activate()
        sleep(3)
        save(XCUIScreen.main.screenshot(), name: "torrent-back")
        // It was paused, and is moved while it is.
        guard let paused = wait(app, until: 0, seconds: 20) else { return }
        for _ in 0..<3 { press(app, "Forward 10 seconds") }
        guard let moved = wait(app, until: paused + 30, seconds: 10) else { return }
        XCTAssertLessThan(moved, paused + 32, "it is paused")
        // To the middle, where nothing is loaded yet: the people have to be found again.
        guard let place = clocks(app).min(by: { $0.seconds < $1.seconds }) else { return XCTFail("the player's clock is gone") }
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width / 2, dy: place.frame.minY - 22)).tap()
        guard let middle = wait(app, until: 300, seconds: 10) else { return }
        press(app, "Play")
        let back = Date()
        guard let later = wait(app, until: middle + 5, seconds: 60) else { return }
        print("stopped at \(paused) s, sent to \(middle) s, and at \(later) s after \(Int(Date().timeIntervalSince(back))) s")
        save(XCUIScreen.main.screenshot(), name: "torrent-goes-on")
        XCTAssertEqual(app.state, .runningForeground)
    }

    /// Waits until the player's clock has come to [until]. Nil, and a failure that says what is on the screen: it did not.
    private func wait(_ app: XCUIApplication, until: Int, seconds: TimeInterval) -> Int? {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end {
            // The place in the film and its length: the smaller one is the place.
            let found = clocks(app).map(\.seconds)
            if found.count > 1, let at = found.min(), at >= until { return at }
            // The controls go after 5 s; a tap on the picture brings them back.
            if found.isEmpty { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap() }
            sleep(1)
        }
        save(XCUIScreen.main.screenshot(), name: "torrent-failed")
        XCTFail("the film did not come to \(until) s within \(Int(seconds)) s; on the screen: \(labels(app).map(\.label).suffix(12))")
        return nil
    }

    private func press(_ app: XCUIApplication, _ label: String) {
        let button = element(app, label: label)
        if !button.waitForExistence(timeout: 2) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap()
            _ = button.waitForExistence(timeout: 5)
        }
        if button.exists { button.tap() } else { XCTFail("no \"\(label)\" button in the player") }
    }

    /// The player's times: "1:05" is 65.
    private func clocks(_ app: XCUIApplication) -> [(seconds: Int, frame: CGRect)] {
        labels(app).compactMap { e -> (seconds: Int, frame: CGRect)? in
            let parts = e.label.split(separator: ":", omittingEmptySubsequences: false).map { Int($0) }
            guard (2...3).contains(parts.count), !parts.contains(nil) else { return nil }
            return (parts.reduce(0) { $0 * 60 + ($1 ?? 0) }, e.frame)
        }
    }

    /// All that has words on the screen, at one moment (what is asked for one by one can be gone meanwhile).
    private func labels(_ app: XCUIApplication) -> [XCUIElementSnapshot] {
        guard let all = try? app.snapshot() else { return [] }
        var found: [XCUIElementSnapshot] = []
        func look(_ e: XCUIElementSnapshot) {
            if !e.label.isEmpty { found.append(e) }
            e.children.forEach(look)
        }
        look(all)
        return found
    }

    private func element(_ app: XCUIApplication, label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    /// The bottom bar (iPhone) or the rail (iPad) item [label].
    private func tapNavigation(_ app: XCUIApplication, _ label: String) {
        let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex
        let screen = app.frame
        let pad = UIDevice.current.userInterfaceIdiom == .pad
        let item = all.first { e in
            guard e.exists, e.isHittable else { return false }
            return pad ? e.frame.midX < 160 : e.frame.midY > screen.height * 0.8
        }
        if let item = item {
            item.tap()
        } else {
            // Where the item is when the tree does not say: the 4th of 5 tabs.
            let point = pad
                ? app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0)).withOffset(CGVector(dx: 40, dy: 255))
                : app.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.91))
            point.tap()
        }
        sleep(2)
    }

    private func save(_ shot: XCUIScreenshot, name: String) {
        let device = UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone"
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = "\(device)-\(name)"
        attachment.lifetime = .keepAlways
        add(attachment)
        // TEST_RUNNER_SCREENSHOT_DIR on the xcodebuild command line.
        if let dir = ProcessInfo.processInfo.environment["SCREENSHOT_DIR"] {
            try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
            let file = URL(fileURLWithPath: dir).appendingPathComponent("\(device)-\(name).png")
            try? shot.pngRepresentation.write(to: file)
        }
    }
}
