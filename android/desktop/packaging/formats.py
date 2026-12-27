#!/usr/bin/env python3
"""Can the libmpv that comes with the app play what films come in? formats.py <system> <the library> [<folder of the clips>]

Small clips in all usual kinds of video, sound, subtitles and files, from a server on this computer: opened, played, a jump
to a later part, a picture with the subtitles on it. To be run after each change of libmpv; smoke.py does.
"""
import ctypes, http.server, re, subprocess, sys, threading, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from machine import ffmpeg, work

library = sys.argv[2]
folder = Path(sys.argv[3]) if len(sys.argv) > 3 else work / "formats"
SECONDS = 6
HDR = ["-vf", "format=yuv420p10le,setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc"]
X265 = ["-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=24"]
X264 = ["-c:v", "libx264", "-preset", "ultrafast", "-g", "24"]
# File, how it is made, and what mpv calls its video, sound and subtitles.
CLIPS = [
    ("h264-aac-srt.mkv", [*X264, "-c:a", "aac", "-c:s", "srt"], "h264", "aac", "subrip"),
    ("h264-10-flac-ass.mkv", [*X264, "-pix_fmt", "yuv420p10le", "-c:a", "flac", "-c:s", "ass"], "h264", "flac", "ass"),
    ("hevc-hdr-eac3-ass.mkv", [*X265, *HDR, "-c:a", "eac3", "-c:s", "ass"], "hevc", "eac3", "ass"),
    ("hevc-truehd.mkv", [*X265, *HDR, "-c:a", "truehd", "-strict", "-2", "-sn"], "hevc", "truehd", None),
    ("h264-dts.mkv", [*X264, "-c:a", "dca", "-strict", "-2", "-ac", "2", "-sn"], "h264", "dts", None),
    ("av1-hdr-opus-vtt.webm", ["-c:v", "libaom-av1", "-usage", "realtime", "-cpu-used", "8", "-g", "24", *HDR, "-c:a", "libopus", "-c:s", "webvtt"], "av1", "opus", "webvtt-webm"),
    ("vp9-vorbis.webm", ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-g", "24", "-c:a", "libvorbis", "-sn"], "vp9", "vorbis", None),
    ("vp8-vorbis.webm", ["-c:v", "libvpx", "-deadline", "realtime", "-cpu-used", "8", "-g", "24", "-c:a", "libvorbis", "-sn"], "vp8", "vorbis", None),
    ("h264-aac-text.mp4", [*X264, "-c:a", "aac", "-c:s", "mov_text"], "h264", "aac", "mov_text"),
    ("hevc-ac3.mp4", [*X265, "-tag:v", "hvc1", "-c:a", "ac3", "-sn"], "hevc", "ac3", None),
    ("h264-alac.mov", [*X264, "-c:a", "alac", "-sn"], "h264", "alac", None),
    ("h264-ac3.ts", [*X264, "-c:a", "ac3", "-sn"], "h264", "ac3", None),
    ("h264-pcm.m2ts", [*X264, "-c:a", "pcm_bluray", "-sn"], "h264", "pcm_bluray", None),
    ("mpeg2-mp2.mpg", ["-c:v", "mpeg2video", "-c:a", "mp2", "-sn"], "mpeg2video", "mp2", None),
    ("mpeg4-mp3.avi", ["-c:v", "mpeg4", "-g", "24", "-c:a", "libmp3lame", "-sn"], "mpeg4", "mp3", None),
    ("wmv2-wma.wmv", ["-c:v", "wmv2", "-g", "24", "-c:a", "wmav2", "-sn"], "wmv2", "wmav2", None),
    ("h264-aac.flv", [*X264, "-c:a", "aac", "-sn"], "h264", "aac", None),
    ("list.m3u8", [*X264, "-c:a", "aac", "-sn", "-hls_time", "2", "-hls_playlist_type", "vod"], "h264", "aac", None),
]
folder.mkdir(exist_ok=True)
(folder / "text.srt").write_text("".join(f"{n + 1}\n00:00:0{n},000 --> 00:00:0{n + 1},000\nWWW {n} WWW\n\n" for n in range(SECONDS)))


def make(clip):
    if (folder / clip[0]).exists():
        return
    subprocess.run([ffmpeg(), "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=s=320x180:r=24:d={SECONDS},format=yuv420p", "-f", "lavfi", "-i",
        f"sine=440:r=48000:d={SECONDS},aformat=channel_layouts=stereo", "-i", folder / "text.srt", "-map", "0", "-map", "1", "-map", "2", *clip[1], folder / clip[0]],
        check=True, timeout=120)


class Server(http.server.BaseHTTPRequestHandler):
    """Gives parts of files, as the servers of films do, and only to who sends the header."""
    protocol_version = "HTTP/1.1"
    later = set()

    def do_GET(self):
        file = folder / self.path.lstrip("/")
        if self.headers.get("X-Test") != "a, b" or not file.is_file():
            return self.send_error(403)
        data, asked = file.read_bytes(), re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        first = int(asked[1]) if asked else 0
        last = min(int(asked[2]) if asked and asked[2] else len(data) - 1, len(data) - 1)
        if first:
            self.later.add(file.name)
        self.send_response(206 if asked else 200)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(last - first + 1))
        if asked:
            self.send_header("Content-Range", f"bytes {first}-{last}/{len(data)}")
        self.end_headers()
        try:
            self.wfile.write(data[first:last + 1])
        except OSError:  # (It has enough of it.)
            self.close_connection = True

    def log_message(self, *_):
        pass


class Quiet(http.server.ThreadingHTTPServer):
    def handle_error(self, *_):  # (mpv closes what it does not need any more.)
        pass


mpv = ctypes.CDLL(library)
P, S = ctypes.c_void_p, ctypes.c_char_p
mpv.mpv_create.restype = P
mpv.mpv_initialize.argtypes = mpv.mpv_terminate_destroy.argtypes = [P]
mpv.mpv_set_option_string.argtypes = [P, S, S]
mpv.mpv_command.argtypes = [P, ctypes.POINTER(S)]
mpv.mpv_get_property_string.argtypes, mpv.mpv_get_property_string.restype = [P, S], P
mpv.mpv_free.argtypes = [P]


class Node(ctypes.Structure):  # (mpv_node: the value, or where it is, and its kind)
    _fields_ = [("value", P), ("kind", ctypes.c_int)]


class Nodes(ctypes.Structure):
    _fields_ = [("count", ctypes.c_int), ("values", ctypes.POINTER(Node)), ("keys", ctypes.POINTER(S))]


class Bytes(ctypes.Structure):
    _fields_ = [("data", P), ("size", ctypes.c_size_t)]


mpv.mpv_command_ret.argtypes = [P, ctypes.POINTER(S), ctypes.POINTER(Node)]
mpv.mpv_free_node_contents.argtypes = [ctypes.POINTER(Node)]


def play(clip):
    name, _, *wanted = clip
    player = mpv.mpv_create()

    def get(what):
        found = mpv.mpv_get_property_string(player, what.encode())
        text = ctypes.string_at(found).decode() if found else None
        mpv.mpv_free(found)
        return text

    def do(*words):
        return mpv.mpv_command(player, (S * (len(words) + 1))(*[str(w).encode() for w in words], None))

    def picture(kind):  # (As it is: not every library can write a PNG.)
        answer = Node()
        error = mpv.mpv_command_ret(player, (S * 3)(b"screenshot-raw", kind.encode(), None), answer)
        assert error >= 0, f"no picture: {error}"
        parts = ctypes.cast(answer.value, ctypes.POINTER(Nodes)).contents
        data = next(parts.values[i].value for i in range(parts.count) if parts.keys[i] == b"data")
        found = ctypes.cast(data, ctypes.POINTER(Bytes)).contents
        found = ctypes.string_at(found.data, found.size)
        mpv.mpv_free_node_contents(answer)
        return found

    def until(what, true, seconds=20):
        begun = time.monotonic()
        while not true():
            if time.monotonic() - begun > seconds:
                raise TimeoutError(f"not {what}: at {get('time-pos')}, {get('video-format')} {get('audio-codec-name')}")
            time.sleep(0.02)

    try:
        for option in ("config=no", "vo=null", "ao=null", "hwdec=no", "keep-open=yes", "cache=yes", "hr-seek=yes", "sid=1",
                       "demuxer-lavf-o=protocol_whitelist=[http,https,httpproxy,tcp,tls,crypto,data]"):
            mpv.mpv_set_option_string(player, *(part.encode() for part in option.split("=", 1)))
        assert mpv.mpv_initialize(player) >= 0
        do("change-list", "http-header-fields", "append", "X-Test: a, b")
        do("loadfile", f"http://127.0.0.1:{server.server_port}/{name}")
        until("playing", lambda: float(get("time-pos") or 0) > 0.3)
        do("seek", "4.5", "absolute+exact")
        until("at the later part", lambda: float(get("time-pos") or 0) >= 4.5 and get("seeking") == "no")
        found = [get("video-format"), get("audio-codec-name"), get("current-tracks/sub/codec")]
        assert found == wanted, f"{found}, not {wanted}"
        assert get("audio-params/samplerate"), "no sound"
        do("set", "pause", "yes")
        if "hdr" in name:
            assert (get("video-params/gamma"), get("video-params/primaries")) == ("pq", "bt.2020"), "no HDR"
        if wanted[2]:
            until("its subtitles", lambda: "WWW 4 WWW" in (get("sub-text") or ""), 5)
            assert picture("video") != picture("subtitles"), "the subtitles are not drawn"
        do("set", "pause", "no")
        until("at the end", lambda: get("eof-reached") == "yes")
        return None
    except Exception as error:
        return f"{type(error).__name__}: {error}"
    finally:
        mpv.mpv_terminate_destroy(player)


if not all((folder / clip[0]).exists() for clip in CLIPS):
    ffmpeg()  # (Fetched here, once, and not by four at a time.)
with ThreadPoolExecutor(4) as pool:
    list(pool.map(make, CLIPS))
    server = Quiet(("127.0.0.1", 0), Server)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    said = list(pool.map(play, CLIPS))
server.shutdown()
if not Server.later:
    said.append("no part of a file was asked for")
for (name, *_), wrong in zip([*CLIPS, ("parts of files",)], said):
    print(f"  {'FAILS' if wrong else 'ok   '} {name} {wrong or ''}")
print("all formats play" if not any(said) else "FAILED")
sys.exit(1 if any(said) else 0)
