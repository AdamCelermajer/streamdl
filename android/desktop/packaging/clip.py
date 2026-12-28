"""The video that play.py plays (HEVC, 10 bits, two and a half minutes): made once, then kept in build/check.

    clip.py <system>      makes it, when it is not there
"""
import os, subprocess
from pathlib import Path
from machine import ffmpeg

KEPT = Path(__file__).resolve().parent.parent / "build/check/clip.mkv"


def clip():
    if not KEPT.exists():
        KEPT.parent.mkdir(parents=True, exist_ok=True)
        part = KEPT.with_name("part.mkv")
        subprocess.run([ffmpeg(), "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=24:d=150,format=yuv420p10le", "-f", "lavfi", "-i", "sine=440:d=150",
            "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:keyint=48", "-c:a", "aac", part], check=True, timeout=240)
        os.replace(part, KEPT)
    return KEPT


if __name__ == "__main__":
    print(clip())
