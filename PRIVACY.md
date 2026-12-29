# Privacy

StreamDL has no server of its own. It has no advertising, no analytics, no crash reports and no
tracking of any kind. The people who make it get no data from it.

**What stays on your device:** the list of your addons, your library and progress (without an account),
downloads, settings, and the details of the last 100 titles you opened. The session of a Stremio account, the addresses
of your addons and the links of what you played or are downloading are encrypted with a key that the system keeps for the app
(Android Keystore, iOS and macOS Keychain, the keyring of a Linux desktop) or locks for your user (Windows data protection). The list of your downloads, the
settings and saved pictures are not encrypted.

If you set up an IPTV subscription, the names in its lists are kept on the device too, not encrypted; the login is part of the
addon's address, so it is.

The folder of the downloads has the names and descriptions of the videos, no links.

**When you remove the app:**

- **Android:** its data goes. Downloads stay in the phone's `Download/StreamDL` folder, or the one you chose, unless you
  keep them only in the app. None of the app's data is in the phone's backup.
- **iPhone and iPad:** its data and the downloads go.
- **Windows, Mac and Linux:** everything stays. To remove it, delete
  - Windows: the folder `%LOCALAPPDATA%\StreamDL`
  - Mac: the folders `~/Library/Application Support/StreamDL` and `~/Library/Caches/StreamDL`, and the entry `StreamDL` in
    the app Keychain Access
  - Linux: the folders `~/.local/share/streamdl` and `~/.cache/streamdl`, and the entry `StreamDL` in the keyring
  - the downloads: the folder `StreamDL` in your Downloads folder, or in the one you chose

  A backup of the computer, such as Time Machine, can contain all of this. If the app has an error, it notes the
  kind of error and the place in its code in `errors.txt` in the first of these folders (on Windows in `data` inside it),
  without names or addresses. That file is sent to nobody.

**What the app sends, and to whom:**

- **Addons you install:** what you open, search and play, so that they can answer. The app comes with
  Stremio's default addons. Every addon has its own rules.
- **Stremio**, only if you sign in: on Stremio's own page in your browser, where the app does not see your
  password, or with your e-mail address and password in the app, which does not keep the password. Then your
  addons, library and progress, so that they are the same on your other devices. If the
  account has a picture, it is loaded from the address Stremio gives for it. To delete that account and its
  data, use Stremio's own site.
- **Your IPTV provider**, only if you set one up: your login and what you open or play of it. If you are signed in to Stremio,
  the login goes there with the addresses of your other addons, so that your other devices have it.
- **Servers of videos, pictures and subtitles:** a normal request for the file.
- **GitHub**, only on Windows, macOS and Linux: once an hour the app asks there whether it has a new version, and gets it when you want it.
- **Torrents**, only if you play or download one: everybody who shares or gets the same torrent, and the public servers and
  directory through which they find each other (trackers, DHT), can see your internet address, and parts of the video are sent to them while it arrives.

Everybody the app talks to sees your internet address, as with any app or browser, and many also the name and version of
the app and the kind of system.

Questions: open an issue in this repository. Do not put keys or addon addresses in it. A security
problem: see [SECURITY.md](SECURITY.md).
