/* What libmpv asks of the system's Wayland and PipeWire and Ubuntu 22.04 and Debian 12 do not have yet.
   Where the system has it, its own is called. Linked into libmpv, and seen by nothing else. */
#define _GNU_SOURCE
#include <X11/Xlib.h>
#include <dlfcn.h>
#include <errno.h>
#include <stdint.h>
#include <string.h>
#include <time.h>
#include <pipewire/stream.h>
#include <wayland-client-core.h>

#define SYSTEM(name) ((__typeof__(&name))dlsym(RTLD_NEXT, #name))

struct wl_event_queue *wl_display_create_queue_with_name(struct wl_display *display, const char *name) {
    __typeof__(&wl_display_create_queue_with_name) own = SYSTEM(wl_display_create_queue_with_name);
    return own ? own(display, name) : wl_display_create_queue(display);
}

uint64_t pw_stream_get_nsec(struct pw_stream *stream) {
    __typeof__(&pw_stream_get_nsec) own = SYSTEM(pw_stream_get_nsec);
    if (own) return own(stream);
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t)now.tv_sec * 1000000000u + (uint64_t)now.tv_nsec;
}

/* (Up to 0.3.49 the struct was shorter: the rest of it stays 0.) */
int pw_stream_get_time_n(struct pw_stream *stream, struct pw_time *time, size_t size) {
    __typeof__(&pw_stream_get_time_n) own = SYSTEM(pw_stream_get_time_n);
    if (own) return own(stream, time, size);
    int (*older)(struct pw_stream *, struct pw_time *) = (int (*)(struct pw_stream *, struct pw_time *))dlsym(RTLD_NEXT, "pw_stream_get_time");
    memset(time, 0, size);
    return older ? older(stream, time) : -ENOSYS;
}

/* While it draws, mpv hears of the errors of X11 in place of the program around it. After that it goes back to the way of Xlib itself,
   which ends the program at the next error, however small. That of the program was there before: it is put back.
   (mpv calls this in place of XSetErrorHandler: libmpv.sh links it so.) */
XErrorHandler __real_XSetErrorHandler(XErrorHandler handler);

XErrorHandler __wrap_XSetErrorHandler(XErrorHandler handler) {
    static XErrorHandler before;
    if (!handler) return __real_XSetErrorHandler(before);
    XErrorHandler last = __real_XSetErrorHandler(handler);
    if (last != handler) before = last;
    return last;
}
