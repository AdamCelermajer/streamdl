"""hdr.py <folder>: makes src/jvmMain/resources/hdr, the tables the player fits HDR colours to an ordinary screen with
(VideoQuality.kt). mpv itself calculates them: it is shown a picture that has each colour of the table once, and how it
would draw that is read back. Needs mpv (the version of natives.sh, with vo=gpu-next), ffmpeg with x265, and a screen of
at least 1100 x 40 points with an even number of them each way. To do again when mpv changes how it draws HDR."""
import gzip, json, os, socket, struct, subprocess, sys, tempfile, time

N = 33  # points for each of red, green and blue
OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)


def ask(path, *command):
    with socket.socket(socket.AF_UNIX) as s:
        s.connect(path)
        s.sendall(json.dumps({"command": command, "request_id": 1}).encode() + b"\n")
        for line in s.makefile():
            answer = json.loads(line)
            if answer.get("request_id") == 1:
                return answer.get("data")


with tempfile.TemporaryDirectory() as tmp:
    level = [round(i * 65535 / (N - 1)) for i in range(N)]
    picture = b"".join(struct.pack("<3H", level[r], level[g], level[b]) for b in range(N) for g in range(N) for r in range(N))
    for nits in (1000, 4000, 10000):
        film, shot, ipc = (f"{tmp}/{nits}.{end}" for end in ("mkv", "png", "ipc"))
        # As films are made: BT.2020, on a screen that shows P3.
        x265 = (f"log-level=none:lossless=1:colorprim=bt2020:transfer=smpte2084:colormatrix=gbr:range=full:max-cll=0,0:"
                f"master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L({nits}0000,50)")
        subprocess.run(["ffmpeg", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb48le", "-s", f"{N * N}x{N}", "-r", "1", "-i", "-",
                        "-vf", "pad=iw+1:ih+1", "-c:v", "libx265", "-pix_fmt", "gbrp12le", "-color_primaries", "bt2020", "-color_trc", "smpte2084",
                        "-colorspace", "rgb", "-color_range", "pc", "-x265-params", x265, film], input=picture, check=True)
        mpv = subprocess.Popen(["mpv", "--no-config", "--no-terminal", "--fs", "--pause", "--osd-level=0", "--vo=gpu-next", "--hwdec=no", "--hdr-compute-peak=no",
                                "--dither-depth=no", "--video-unscaled=yes", "--screenshot-high-bit-depth=yes", f"--input-ipc-server={ipc}", film])
        try:
            for _ in range(100):
                time.sleep(0.1)
                if os.path.exists(ipc) and ask(ipc, "get_property", "video-target-params/gamma"):
                    break
            time.sleep(0.5)
            ask(ipc, "screenshot-to-file", shot, "window")
        finally:
            mpv.kill()
        raw = subprocess.run(["ffmpeg", "-v", "error", "-i", shot, "-vf", f"crop={N * N + 1}:{N + 1},crop={N * N}:{N}:0:0:exact=1",
                              "-f", "rawvideo", "-pix_fmt", "rgb48le", "-"], stdout=subprocess.PIPE, check=True).stdout
        text = f"LUT_3D_SIZE {N}\n" + "".join("%.4g %.4g %.4g\n" % tuple(round(x / 65535, 4) for x in c) for c in struct.iter_unpack("<3H", raw))
        with open(f"{OUT}/{nits}.cube.gz", "wb") as file:
            file.write(gzip.compress(text.encode(), 9, mtime=0))
