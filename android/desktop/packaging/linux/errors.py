#!/usr/bin/env python3
"""Does the program around libmpv still hear of an error of X11 after a film? errors.py <libmpv.so> <video>, on a screen (DISPLAY).
Without that, Xlib ends the program at the first one, and small ones are usual: a window that is gone already."""
import ctypes, locale, sys, time
from ctypes import CFUNCTYPE, c_char_p, c_int, c_uint, c_ulong, c_void_p

x = ctypes.CDLL("libX11.so.6")
for name, gives, takes in (
        ("XOpenDisplay", c_void_p, [c_char_p]), ("XSetErrorHandler", c_void_p, [c_void_p]), ("XDefaultRootWindow", c_ulong, [c_void_p]),
        ("XCreateSimpleWindow", c_ulong, [c_void_p, c_ulong, c_int, c_int, c_uint, c_uint, c_uint, c_ulong, c_ulong]),
        ("XMapWindow", c_int, [c_void_p, c_ulong]), ("XDestroyWindow", c_int, [c_void_p, c_ulong]), ("XSync", c_int, [c_void_p, c_int])):
    getattr(x, name).restype, getattr(x, name).argtypes = gives, takes
x.XInitThreads()
screen = x.XOpenDisplay(None) or sys.exit("no screen")
heard = []
handler = CFUNCTYPE(c_int, c_void_p, c_void_p)(lambda *_: heard.append(1) or 0)
x.XSetErrorHandler(handler)
window = x.XCreateSimpleWindow(screen, x.XDefaultRootWindow(screen), 0, 0, 320, 180, 0, 0, 0)
x.XMapWindow(screen, window)
x.XSync(screen, 0)

locale.setlocale(locale.LC_NUMERIC, "C")
mpv = ctypes.CDLL(sys.argv[1])
mpv.mpv_create.restype = c_void_p
mpv.mpv_initialize.argtypes = mpv.mpv_terminate_destroy.argtypes = [c_void_p]
mpv.mpv_set_option_string.argtypes = [c_void_p, c_char_p, c_char_p]
mpv.mpv_command_string.argtypes = mpv.mpv_get_property_string.argtypes = [c_void_p, c_char_p]
mpv.mpv_get_property_string.restype = c_char_p
for film in 1, 2:  # (The second one begins with what the first one left behind.)
    player = mpv.mpv_create()
    for option, value in dict(config="no", ao="null", vo="x11", wid=str(window)).items():
        mpv.mpv_set_option_string(player, option.encode(), value.encode())
    assert mpv.mpv_initialize(player) == 0
    mpv.mpv_command_string(player, b'loadfile "%s"' % sys.argv[2].encode())
    until = time.time() + 20
    while not (drawn := mpv.mpv_get_property_string(player, b"current-vo")):
        time.time() < until or sys.exit("no picture")
        time.sleep(.05)
    assert drawn == b"x11", drawn
    mpv.mpv_terminate_destroy(player)
    before = len(heard)
    x.XDestroyWindow(screen, window + 999)
    x.XSync(screen, 0)
    len(heard) == before + 1 or sys.exit("an error after a film is not heard")
