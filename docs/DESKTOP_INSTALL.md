# Installing StreamDL on Windows or a Mac

StreamDL is **not signed** with a certificate of Microsoft or Apple. Both systems therefore stop it the
first time and say that they do not know it. That says nothing about the app itself, good or bad:
allow it only if you got the file from the Releases page of this repository.

The clicks below follow Microsoft's and Apple's own pages (December 2026). A newer system can name a
button differently.

## Which file

From [Releases](../../../releases/latest):

| Computer | File |
|---|---|
| Windows 10 (1809 or newer) or 11, 64-bit | `StreamDL-<version>-windows-x64-setup.exe` |
| The same, without installing | `StreamDL-<version>-windows-x64.zip` |
| Mac with an Apple chip (M1 and newer), macOS 12 or newer | `StreamDL-<version>-macos-arm64.dmg` |
| Mac with an Intel processor, macOS 12 or newer | `StreamDL-<version>-macos-x64.dmg` |

Which Mac you have: Apple menu -> **About This Mac**, "Chip" or "Processor".

Nothing else is needed: Java and the player are inside.

**To be sure that the file is the right one**, compare its SHA-256 with the one GitHub shows beside it on the
Releases page:

```
certutil -hashfile StreamDL-<version>-windows-x64-setup.exe SHA256     (Windows, Command Prompt)
shasum -a 256 StreamDL-<version>-macos-arm64.dmg                       (Mac, Terminal)
```

## Windows

1. Download the `setup.exe`. If Edge says that it "isn't commonly downloaded": **...** beside the
   file -> **Keep** -> **Show more** -> **Keep anyway**.
2. Open it. A blue window says **"Windows protected your PC"**. Click **More info**, then **Run anyway**.
   (The button is there only after "More info".)
3. Follow the installer. It installs for you only and does not ask for an administrator.

From then on StreamDL starts like any other app, from the Start menu.

**With the zip:** right-click it -> **Properties** -> tick **Unblock** -> **OK**. Then **Extract All** and open
`StreamDL.exe` in the new folder. The "Install" buttons of addon pages do not open this one.

### If Windows does not let you

- **"Smart App Control blocked an app that may be unsafe"** (some PCs with Windows 11): it has no exception for a single app.
  StreamDL runs only when Smart App Control is off, for the whole PC: **Windows Security** -> **App & browser control**
  -> **Smart App Control settings**. That takes away a protection from every other program too. If you
  do not want that, do not install StreamDL on this PC.
- **There is no "Run anyway"**: the PC is managed by a school or a company, and only they can allow it.

## Mac

1. Open the `.dmg` and drag **StreamDL** onto **Applications**. Start it from there, not from the disk image.
2. The first time macOS says that Apple could not verify it. Click **Done** (not "Move to Trash").
3. Open **System Settings** -> **Privacy & Security** and scroll down to **Security**. Beside the line about
   StreamDL click **Open Anyway**. The button is there for about an hour after you tried to open the app.
4. Enter your password, and click **Open Anyway** (or **Open**) when macOS asks once more.

On macOS 12 to 14 it is shorter: right-click StreamDL in **Applications** -> **Open** -> **Open**.

macOS remembers this. After you downloaded a new version yourself, it asks again.

What macOS can ask later:

- **Files in your Downloads folder**: allow it, finished videos go there.
- **"StreamDL wants to use your confidential information stored in 'StreamDL' in your keychain"**, after an update:
  enter the password of your Mac and click **Always Allow**. Your Stremio sign-in is encrypted with the key
  that lies there. macOS asks because without a certificate every version counts as another app.

## Where things are

- **Downloads:** `StreamDL` in your Downloads folder, or the folder chosen in Settings -> Downloads.
- **While something downloads**, StreamDL goes on when you close its window, with an icon beside the clock
  (Windows) or in the menu bar (Mac), and ends when it is done. Quit it there.
- **Settings and the rest:** see [Privacy](../PRIVACY.md).

## Updating

Install the new version over the old one: run the new `setup.exe`, or drag the new app onto
**Applications** and click **Replace**. Downloads, settings and your sign-in stay.

## Removing it

- **Windows:** Settings -> **Apps** -> **Installed apps** -> StreamDL -> **Uninstall**.
- **Mac:** quit it and move it from **Applications** to the Trash.

Your downloads and the app's data stay on the computer. What to delete by hand: [Privacy](../PRIVACY.md).
