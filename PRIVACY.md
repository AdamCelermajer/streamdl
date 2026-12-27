# Privacy

StreamDL has no server of its own. It has no advertising, no analytics, no crash reports and no
tracking of any kind. The people who make it get no data from it.

**What stays on your device:** the list of your addons, your library and progress (without an account),
downloads, settings, and the details of the last 100 titles you opened. The session of a Stremio account and the addresses of your addons are encrypted
with a key of the system (Android Keystore, iOS and macOS Keychain, Windows data protection). On Android none of this is in the phone's backup. Removing the app deletes it.
Downloads are deleted with it on iPhone; on Android they stay in the phone's `Download/StreamDL` folder, or the one you
chose, unless you keep them only in the app. That folder has the names and descriptions of the videos, no links.

**On Windows and macOS** removing the app leaves its data and your downloads. To remove them too, delete:

- Windows: `%LOCALAPPDATA%\StreamDL`
- macOS: `~/Library/Application Support/StreamDL`, `~/Library/Caches/StreamDL`, and the entry `StreamDL` in Keychain Access
- the downloads: `StreamDL` in your Downloads folder, or in the folder you chose

**What the app sends, and to whom:**

- **Addons you install:** what you open, search and play, so that they can answer. The app comes with
  Stremio's default addons. Every addon has its own rules.
- **Stremio**, only if you sign in: on Stremio's own page in your browser, where the app does not see your
  password, or with your e-mail address and password in the app, which does not keep the password. Then your
  addons, library and progress, so that they are the same on your other devices. If the
  account has a picture, it is loaded from the address Stremio gives for it. To delete that account and its
  data, use Stremio's own site.
- **Servers of videos, pictures and subtitles:** a normal request for the file.
- **Torrents** (Android, Windows, macOS), only if you play or download one: everybody who shares or gets the same torrent, and its
  trackers, can see your internet address, and parts of the video are sent to them while it arrives.

Everybody the app talks to sees your internet address, as with any app or browser.

Questions: open an issue in this repository. Do not put keys or addon addresses in it. A security
problem: see [SECURITY.md](SECURITY.md).
