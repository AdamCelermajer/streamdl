# Installing StreamDL on an iPhone or iPad from a Windows PC (SideStore, free Apple ID)

StreamDL for iOS is not on the App Store. CI builds an **unsigned** `.ipa`. **SideStore**, an app
installer that runs on the iPhone, signs it with your own Apple ID and installs it. A free Apple
ID is enough. The catch: apps signed with a free Apple ID stop opening after **7 days** unless
SideStore refreshes them (part 6). Refreshing takes a few seconds and keeps all data.

The PC is needed once, to put SideStore on the phone. After that everything happens on the
phone.

These steps follow SideStore's official guide ([docs.sidestore.io](https://docs.sidestore.io),
December 2026: iloader + LocalDevVPN). SideStore changes often; if a screen looks different,
the official guide wins. The IPA itself was built and tested on CI simulators (iPhone and iPad);
the steps on a real device below have not been tried by the author of this page.

## What you need

- An iPhone or iPad with **iOS 16 or later** (StreamDL's minimum) and a passcode set.
- An **Apple ID**. A free one works. It does not have to be the one the phone uses; a second
  Apple ID just for sideloading is fine.
- A **Windows 10 or 11 PC, 64-bit** (not Windows on ARM), and a USB cable for the phone.
- **Wi-Fi** on the phone (SideStore does not sign over mobile data).
- The file **`StreamDL-ios-<version>.ipa`**: from this repository's Releases, or a newer build
  from GitHub Actions (part 3).

## Part 1: prepare the PC and the phone (once)

1. **On the iPhone: install LocalDevVPN** from the App Store
   ([link](https://apps.apple.com/app/localdevvpn/id6755608044)). Open it, tap **Connect**, then
   **Allow** on "Allow VPN Configurations", and enter your passcode. It is not a real VPN: it
   lets SideStore talk to the phone itself. It must be connected whenever SideStore installs or
   refreshes an app.
2. **On the PC: install iTunes.** SideStore recommends Apple's own installer:
   [apple.com/itunes/download/win64](https://www.apple.com/itunes/download/win64). The Microsoft
   Store version, or the "Apple Devices" app, also work if that one does not. It brings the
   driver that lets the PC see the iPhone.
3. **On the PC: install iloader**, SideStore's installer:
   [iloader-windows-x64.msi](https://github.com/nab138/iloader/releases/latest/download/iloader-windows-x64.msi)
   (recommended) or the
   [.exe](https://github.com/nab138/iloader/releases/latest/download/iloader-windows-x64.exe).
   Run the installer.

## Part 2: install SideStore (once)

On the PC:

1. Plug the iPhone in with the USB cable and unlock it. If it asks **Trust This Computer?**,
   tap **Trust** and enter your passcode.
2. Open **iloader**.
3. Sign in with your Apple ID. The password is case-sensitive. If your Apple ID has two-factor
   authentication, enter the code it sends.
4. Select your iPhone in the device list.
5. Click **Install SideStore (Stable)** and wait until it is done. iloader also puts the
   "pairing file" on the phone. This file lets SideStore work later without the PC.

On the iPhone:

6. **Trust your Apple ID as a developer.** Settings -> General -> **VPN & Device Management**
   -> under "Developer App", tap your Apple ID -> **Trust "<your Apple ID>"** -> **Trust**. On
   iOS 18 and later the button is **Allow & Restart** instead: tap it, let the phone restart, and
   enter your passcode when it asks.
7. **Turn on Developer Mode** (iOS 16 and later). Settings -> **Privacy & Security** -> scroll
   to the bottom -> **Developer Mode** -> on -> **Restart**. After the restart, unlock the phone
   and tap **Turn On** when it asks again. The switch appears only after an app like SideStore
   has been installed. Without Developer Mode, sideloaded apps do not open.
8. Open **LocalDevVPN** and tap **Connect**.
9. Open **SideStore** and sign in with the **same Apple ID** you used in iloader.
10. In SideStore, go to **My Apps** and tap the **7 DAYS** button next to SideStore. This
    refreshes SideStore once. If it asks to revoke or create a signing certificate, tap
    **Yes** / **Refresh Now**.

You can unplug the phone now.

## Part 3: get StreamDL's .ipa onto the iPhone

The `.ipa` is about 60 to 80 MB, too big for most email. Pick one way:

- **iCloud Drive in a browser** (no software needed): on the PC, open
  [icloud.com/iclouddrive](https://www.icloud.com/iclouddrive), sign in with the Apple ID **the
  iPhone uses**, and upload the `.ipa` (drag it into the page). On the iPhone it appears in the
  **Files** app under **iCloud Drive**.
- **OneDrive or Google Drive**: upload it on the PC; on the iPhone, open the file in the
  OneDrive or Google Drive app, then **Share -> Save to Files -> On My iPhone**.
- **LocalSend** (free, same Wi-Fi, no account): install LocalSend on the PC
  ([localsend.org](https://localsend.org)) and from the App Store on the iPhone, open it on
  both, and send the file. Save it to Files.

Where the `.ipa` comes from:

- **Releases** of this repository: `StreamDL-ios-<version>.ipa`.
- **GitHub Actions** (newer builds): the repository -> **Actions** -> workflow **iOS** -> the newest
  run with a green **iOS (simulator test, framework, unsigned IPA)** job -> **Artifacts** ->
  **StreamDL-ipa**. GitHub hands it out as a `.zip`; unzip it to get `StreamDL.ipa`. Artifacts
  are kept for 14 days. With the GitHub CLI: `gh run download <run-id> -n StreamDL-ipa`.

## Part 4: install StreamDL with SideStore

1. Make sure the iPhone is on **Wi-Fi** and **LocalDevVPN** is connected.
2. Open **SideStore** -> **My Apps** -> the **+** button at the top left.
3. Pick the `.ipa` in the file picker (iCloud Drive, On My iPhone, wherever you saved it).
4. Wait. SideStore signs the app with your Apple ID and installs it; this takes a minute. If it
   asks about app extensions or optimising, accept the defaults: StreamDL has no extensions.
5. StreamDL appears on the home screen and in **My Apps** with its own 7-day counter.

SideStore may add your team id to the app's id (`io.github.adamcelermajer.streamdl.XXXXXXXXXX`). That is
normal; StreamDL reads its ids at run time.

## Part 5: first start

- **Stremio account:** Settings -> Account: sign in with your Stremio email and password. Your
  addons, library and progress sync. Without an account the standard catalogs still work, but most
  streams come from addons, so sign in or install addons (Settings -> Addons).
- **Torrents:** they are downloaded only while StreamDL is open: iOS stops the app when you leave it. The download goes on
  when you open it again. Other downloads go on by themselves.
- **Notifications:** the first time you download something, iOS asks whether StreamDL may send
  notifications. Allow it to get "Download finished".
- **Where downloads go:** the **Files** app -> **On My iPhone** (or iPad) -> **StreamDL** ->
  `Movies` / `Shows/<Show>/Season NN`. They play offline from the **Downloads** tab, also in
  flight mode.
- **Sound:** videos play with the ring/silent switch on silent.

## Part 6: refresh every 7 days

A free Apple ID's signature lasts 7 days, for StreamDL and for SideStore itself. After that the
app does not open (its data is kept).

- Every few days: connect to Wi-Fi, connect **LocalDevVPN**, open **SideStore** -> **My Apps** ->
  **Refresh All**. This refreshes SideStore and StreamDL together. The counters go back to 7
  days.
- SideStore can also refresh in the background, but only when LocalDevVPN is connected. Do not
  rely on it: refresh by hand when the counter gets low.
- If StreamDL expired: just refresh it in SideStore; it opens again with all its data.
- If **SideStore itself** expired: plug the phone into the PC and run iloader again (part 2,
  steps 1 to 5). StreamDL and its data stay; refresh it afterwards.

## Updating StreamDL

Install the newer `.ipa` the same way (part 4: **My Apps -> +**). Do **not** delete the old app
first: installing over it keeps your downloads, settings and sign-in.

**Deleting StreamDL deletes its downloads** (they live inside the app's folder). Copy anything
you want to keep out of Files -> On My iPhone -> StreamDL first.

## Troubleshooting

| Problem | What to do |
|---|---|
| iloader does not see the iPhone | Use Apple's iTunes (part 1), unlock the phone, tap **Trust**, try another cable or USB port, restart iloader. |
| SideStore: "AFC Connection Failure", or it hangs on install or refresh | Wi-Fi on and **LocalDevVPN connected** (switch to LocalDevVPN if you used WireGuard or StosVPN before); turn off DNS blockers / ad-blocking VPNs; close and reopen SideStore and LocalDevVPN. Still failing: make a new pairing file with iloader. |
| SideStore login errors (503, -22441, -45063) | SideStore -> Settings -> Anisette: pick another server (for example "SideStore (new)"), then sign in again. |
| "Maximum number of apps" / "App ID limit" | A free Apple ID may have **3** sideloaded apps at once (SideStore counts as one) and register **10 app ids per 7 days**. Remove a sideloaded app you do not need, or wait for the 7 days to pass. StreamDL uses one app id (no extensions). |
| The app opens and closes at once | It expired (refresh it, part 6), or Developer Mode is off (part 2, step 7). |
| "Untrusted Developer" | Settings -> General -> VPN & Device Management -> trust your Apple ID (part 2, step 6). |
| "Could not locate signing certificate" when refreshing StreamDL | **My Apps -> +** and install the same `.ipa` again over it (keeps the data). |
| Downloads stop | iOS runs them in its background download service: they continue when you leave the app or iOS closes it, but **swiping StreamDL away in the app switcher stops them**. When you open StreamDL again they start again by themselves: from where they stopped if iOS kept the partial file (it does when the server supports resuming), else from the start. If one shows an error, tap Retry in the Downloads tab. |
| "This stream needs request headers that the iOS player cannot send yet" | The iOS player (VLC) can send only a User-Agent and a Referer. Pick another stream. |
| Signed in on a new Apple ID, or reinstalled after deleting the app | The Keychain is tied to the signing Apple ID: sign in to Stremio again. |

## What iOS does differently from Android

- **Background downloads** use iOS's own download service (a background URLSession), one
  connection per file, so they can be slower than Android's segmented downloads. They keep going
  while the app is in the background or closed by iOS. Swiping the app away stops them until it
  is opened again; they then go on from where they stopped if the server supports resuming.
- **The player is VLC (MobileVLCKit 3).** It plays almost every format, with audio and subtitle
  track choice, addon subtitles, subtitle size and playback speed.
- **Picture in picture (beta)** is off until you turn it on in Settings. It begins when you leave the app while a film plays, or
  with the button in the player. The film stops when you lock the screen.
- **Control Center, the lock screen and AirPods** show what plays, with play, pause and 10 s back and forward. Taking the
  AirPods out pauses. Play on the lock screen goes on with the sound of a film alone.
- **iPad:** the same screens with a side rail instead of the bottom bar, and wider grids; all
  orientations and Split View.
