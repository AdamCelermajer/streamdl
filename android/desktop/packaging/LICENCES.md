# Licences: what goes into the packages and to a release

StreamDL is under the GPL-3.0. The desktop app comes with the work of others, listed in
[docs/DETAILS.md](../../../docs/DETAILS.md#licences-and-source).

## In every package (setup.exe, zip, dmg, deb and rpm)

In the app's folder `resources/licenses`:

| File | What | Why |
|---|---|---|
| `StreamDL-GPL-3.0.txt` | the `LICENSE` of this repository | the app itself; the LGPL-3.0 refers to it |
| `THIRD-PARTY.txt` | the overview, with the address of the source | |
| `LGPL-2.1.txt`, `LGPL-3.0.txt` | the texts | mpv, FFmpeg and libraries inside libmpv |
| `Apache-2.0.txt` | the text | Kotlin, Compose, OkHttp, JNA, librqbit and others |
| `NOTICES-MORE.txt` | texts of what is inside Skia, JNA, Kotlin, OkHttp, shaderc, and of the Rust parts of libmpv | MIT, BSD, IJG and Unicode ask for their text in binaries, too |
| the texts of all other parts of libmpv, of Skia, stremio-core and UniFFI | with their exact versions | the same, and GPL-2.0 and MPL-2.0 |
| the texts of the Rust libraries in the bridge | made from `rust/Cargo.lock` for each system | the same |

And, as they come: the folder `legal` of Java, and libmpv as a file of its own, so that another build of it can be put in
its place (LGPL).

## At every release

The exact source of each part under the GPL, LGPL or MPL, with the scripts that build it, attached to the release or at an address
its notes name:

- StreamDL: the tag of the version.
- libmpv for Windows: mpv, FFmpeg, and each GPL, LGPL or MPL library that is linked in, at the commit of that build.
- libmpv for Linux: all that is linked in, whatever its licence, at the versions in `linux/parts.txt`, with the parts for AMD and
  Intel cards and the scripts. mpv is under the GPL there, which its X11 window needs.
- libmpv for macOS: the same for the build of MPVKit, with its build repositories.
- Java: the source archive of exactly this Temurin version.
- UniFFI and option-ext (MPL-2.0), and the Public Suffix List inside OkHttp and libmpv (MPL-2.0).

A link to a project's front page is not enough: it has to be that version, and it has to stay there as long as the release does.

## When a version changes

- New libmpv: look at what is linked in (`mpv_get_property("ffmpeg-version")` and the configuration inside the file), and correct the
  lists. Nothing under the GPL version 2 **only** may be in it, and nothing that FFmpeg calls "nonfree": neither can go with the
  GPL-3.0.
- New Compose: Skia changes with it, and `NOTICES-MORE.txt` (its versions are in the file `DEPS` of JetBrains' Skia).
- New Java, OkHttp, Kotlin or JNA: their lines in the lists.
