// Decodes a video on the processor and draws it with the graphics chip: for what a device has no video chip for.
//
// FFmpeg does the decoding; its libraries are those that nextlib brings into the app, found when this one is opened. What is
// different from nextlib's own renderer: the processor does nothing with a finished picture but hand it over. Colours, HDR,
// the size on the screen and rotation are a few lines for the graphics chip, and a picture is given with the time at which it
// is to be seen. And the decoder can be told to leave out work (`speed`) when the processor cannot keep up.
//
// Threads: open, send, receive, flush, speed on the decoding thread; draw and letGo on the player's. close after both.

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/pixdesc.h>
}

#define LOG(...) __android_log_print(ANDROID_LOG_WARN, "StreamDL", "film: " __VA_ARGS__)

namespace {

// ---- FFmpeg, as it is in the app ----

struct Ffmpeg {
#define FF(name) decltype(&::name) name = nullptr
    FF(avcodec_version);
    FF(avcodec_find_decoder_by_name);
    FF(avcodec_alloc_context3);
    FF(avcodec_open2);
    FF(avcodec_free_context);
    FF(avcodec_send_packet);
    FF(avcodec_receive_frame);
    FF(avcodec_flush_buffers);
    FF(av_packet_alloc);
    FF(av_packet_free);
    FF(av_frame_alloc);
    FF(av_frame_free);
    FF(av_mallocz);
    FF(av_pix_fmt_desc_get);
#undef FF
    bool ready = false;

    Ffmpeg() {
        void *codec = dlopen("libavcodec.so", RTLD_NOW), *util = dlopen("libavutil.so", RTLD_NOW);
        if (!codec || !util) return;
        bool all = true;
#define FF(from, name) all &= (name = reinterpret_cast<decltype(name)>(dlsym(from, #name))) != nullptr
        FF(codec, avcodec_version);
        FF(codec, avcodec_find_decoder_by_name);
        FF(codec, avcodec_alloc_context3);
        FF(codec, avcodec_open2);
        FF(codec, avcodec_free_context);
        FF(codec, avcodec_send_packet);
        FF(codec, avcodec_receive_frame);
        FF(codec, avcodec_flush_buffers);
        FF(codec, av_packet_alloc);
        FF(codec, av_packet_free);
        FF(util, av_frame_alloc);
        FF(util, av_frame_free);
        FF(util, av_mallocz);
        FF(util, av_pix_fmt_desc_get);
#undef FF
        // The structures are those of cpp/ffmpeg: another major version may have others.
        ready = all && avcodec_version() >> 16 == LIBAVCODEC_VERSION_MAJOR;
    }
};

const Ffmpeg &ff() {
    static const Ffmpeg it;
    return it;
}

// ---- The program for the graphics chip ----

constexpr char VERTEX[] = R"(
attribute vec2 at;
attribute vec2 from;
uniform vec4 luma;   // how much of the texture is picture (its rows are longer), and nothing
uniform vec4 chroma; // the same for the colours, and by how much they lie to the left
varying vec2 y;
varying vec2 c;
void main() {
    gl_Position = vec4(at, 0.0, 1.0);
    y = from * luma.xy;
    c = from * chroma.xy + chroma.zw;
}
)";

// (mediump is all that small chips have. A 4K picture needs more for its coordinates, and every chip that is fit for it has it.)
constexpr char FRAGMENT[] = R"(
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 y;
varying vec2 c;
uniform sampler2D ys;
uniform sampler2D us;
uniform sampler2D vs;
uniform mat3 colours;
uniform vec3 zero;
#ifdef HDR
uniform sampler2D curve;
uniform mat3 gamut;
#endif
void main() {
    vec3 yuv = vec3(texture2D(ys, y).r, texture2D(us, c).r, texture2D(vs, c).r);
    vec3 rgb = clamp(colours * (yuv - zero), 0.0, 1.0);
#ifdef HDR
    rgb = vec3(texture2D(curve, vec2(rgb.r, 0.5)).r, texture2D(curve, vec2(rgb.g, 0.5)).r, texture2D(curve, vec2(rgb.b, 0.5)).r);
    rgb = sqrt(clamp(gamut * (rgb * rgb), 0.0, 1.0));
#endif
    gl_FragColor = vec4(rgb, 1.0);
}
)";

GLuint shader(GLenum kind, const std::string &text) {
    GLuint id = glCreateShader(kind);
    const char *source = text.c_str();
    glShaderSource(id, 1, &source, nullptr);
    glCompileShader(id);
    GLint good = 0;
    glGetShaderiv(id, GL_COMPILE_STATUS, &good);
    if (!good) {
        char why[512] = "";
        glGetShaderInfoLog(id, sizeof why, nullptr, why);
        LOG("shader: %s", why);
    }
    return id;
}

// ---- Colours ----

/** From Y'CbCr to R'G'B', by columns, for 8-bit values as 0..1. */
void matrixOf(const AVFrame &frame, float out[9], float zero[3]) {
    float kr = 0.2126f, kb = 0.0722f;
    if (frame.colorspace == AVCOL_SPC_BT470BG || frame.colorspace == AVCOL_SPC_SMPTE170M || frame.colorspace == AVCOL_SPC_FCC) kr = 0.299f, kb = 0.114f;
    else if (frame.colorspace == AVCOL_SPC_BT2020_NCL || frame.colorspace == AVCOL_SPC_BT2020_CL) kr = 0.2627f, kb = 0.0593f;
    else if (frame.colorspace == AVCOL_SPC_UNSPECIFIED && frame.height <= 576) kr = 0.299f, kb = 0.114f;
    const bool full = frame.color_range == AVCOL_RANGE_JPEG || frame.format == AV_PIX_FMT_YUVJ420P || frame.format == AV_PIX_FMT_YUVJ422P || frame.format == AV_PIX_FMT_YUVJ444P;
    const float kg = 1 - kr - kb, l = full ? 1 : 255 / 219.f, s = full ? 1 : 255 / 224.f;
    const float matrix[9] = {
        l, l, l,
        0, -2 * kb * (1 - kb) / kg * s, 2 * (1 - kb) * s,
        2 * (1 - kr) * s, -2 * kr * (1 - kr) / kg * s, 0,
    };
    std::copy(matrix, matrix + 9, out);
    zero[0] = full ? 0 : 16 / 255.f;
    zero[1] = zero[2] = 128 / 255.f;
}

bool isHdr(const AVFrame &frame) { return frame.color_trc == AVCOL_TRC_SMPTE2084 || frame.color_trc == AVCOL_TRC_ARIB_STD_B67; }

/**
 * What an HDR value is on a screen without HDR, both as they are stored. Up to about half of the white of a page everything
 * stays as bright as it is; what is brighter is pressed into the rest, the more the brighter it is.
 */
std::vector<uint8_t> curveOf(AVColorTransferCharacteristic kind) {
    constexpr double WHITE = 203, BRIGHTEST = 1000 / WHITE, KNEE = 0.5;
    constexpr double slope = (1 - KNEE) / (BRIGHTEST - KNEE), bend = slope / (1 - slope);
    std::vector<uint8_t> out(256);
    for (int i = 0; i < 256; i++) {
        const double e = i / 255.0;
        double nits;
        if (kind == AVCOL_TRC_SMPTE2084) {
            const double p = std::pow(e, 1 / 78.84375);
            nits = 10000 * std::pow(std::max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p), 1 / 0.1593017578125);
        } else {
            const double scene = e <= 0.5 ? e * e / 3 : (std::exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12;
            nits = 1000 * std::pow(scene, 1.2);
        }
        double x = std::min(nits / WHITE, BRIGHTEST);
        if (x > KNEE) {
            const double over = (x - KNEE) / (BRIGHTEST - KNEE);
            x = KNEE + (1 - KNEE) * over * (1 + bend) / (over + bend);
        }
        out[i] = static_cast<uint8_t>(std::lround(255 * std::sqrt(x)));  // (the shader squares it again)
    }
    return out;
}

/** The colours of BT.2020 as those of an ordinary screen (BT.709), by columns, in linear light. */
constexpr float GAMUT[9] = {1.6605f, -0.1246f, -0.0182f, -0.5876f, 1.1329f, -0.1006f, -0.0728f, -0.0083f, 1.1187f};

/**
 * One row with more than 8 bits as 8 bits. What is cut off is not lost altogether: a small pattern is added before, and
 * a dark sky has no steps in it.
 */
void narrow(uint8_t *to, const uint16_t *from, int n, int shift, int row) {
    static constexpr uint8_t PATTERN[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
    uint16_t add[8];
    for (int i = 0; i < 8; i++) add[i] = static_cast<uint16_t>((PATTERN[row & 3][i & 3] << shift) >> 4);
    int i = 0;
#if defined(__ARM_NEON)
    const uint16x8_t more = vld1q_u16(add);
    const int16x8_t by = vdupq_n_s16(static_cast<int16_t>(-shift));
    for (; i + 16 <= n; i += 16) {
        const uint16x8_t a = vshlq_u16(vaddq_u16(vld1q_u16(from + i), more), by), b = vshlq_u16(vaddq_u16(vld1q_u16(from + i + 8), more), by);
        vst1q_u8(to + i, vcombine_u8(vqmovn_u16(a), vqmovn_u16(b)));
    }
#endif
    for (; i < n; i++) to[i] = static_cast<uint8_t>(std::min((from[i] + add[i & 7]) >> shift, 255));
}

// ---- The screen ----

class Screen {
public:
    ~Screen() { letGo(); }

    /** The surface is free for somebody else after this, a video chip for example. */
    void letGo() {
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (target != EGL_NO_SURFACE) eglDestroySurface(display, target);
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        }
        if (window) ANativeWindow_release(window);
        window = nullptr;
        target = EGL_NO_SURFACE;
        context = EGL_NO_CONTEXT;
        program = 0;
        kind = -1;
        for (Planes &p : ring) p = Planes();
    }

    /** Takes `next` (a window of its own reference). */
    bool show(ANativeWindow *next, const AVFrame &frame, const AVPixFmtDescriptor &format, int64_t atNs, int turned) {
        if (next == window) ANativeWindow_release(next);
        else {
            letGo();
            window = next;
            whole[0] = ANativeWindow_getWidth(window);
            whole[1] = ANativeWindow_getHeight(window);
        }
        if (target == EGL_NO_SURFACE && !take(frame, turned)) return false;
        if (eglGetCurrentContext() != context && !eglMakeCurrent(display, target, target, context)) return false;
        const int wanted = isHdr(frame) ? frame.color_trc : 0;
        if ((kind != wanted || !program) && !prepare(wanted)) return false;
        fit(frame, turned);

        Planes &planes = ring[turn = (turn + 1) % RING];
        const int across = -((-frame.width) >> format.log2_chroma_w), down = -((-frame.height) >> format.log2_chroma_h);
        const bool colour = format.nb_components >= 3;
        load(planes, 0, frame, frame.width, frame.height, format.comp[0].depth);
        for (int i = 1; i < 3; i++) {
            if (colour) load(planes, i, frame, across, down, format.comp[i].depth);
            else grey(planes, i);
        }

        glUseProgram(program);
        float matrix[9], zero[3];
        matrixOf(frame, matrix, zero);
        glUniformMatrix3fv(place("colours"), 1, GL_FALSE, matrix);
        glUniform3fv(place("zero"), 1, zero);
        glUniform4f(place("luma"), static_cast<float>(frame.width) / planes.wide[0], 1, 0, 0);
        // (The colours are those of the left of two columns, unless the picture says that they lie between them.)
        const bool between = frame.chroma_location == AVCHROMA_LOC_CENTER || !format.log2_chroma_w;
        glUniform4f(place("chroma"), colour ? static_cast<float>(frame.width) / (1 << format.log2_chroma_w) / planes.wide[1] : 1, 1, between || !colour ? 0 : 0.25f / planes.wide[1], 0);

        // Corners of the screen, and which corner of the picture is there after a turn.
        static constexpr float AT[8] = {-1, 1, 1, 1, -1, -1, 1, -1};
        static constexpr float FROM[4][8] = {
            {0, 0, 1, 0, 0, 1, 1, 1}, {0, 1, 0, 0, 1, 1, 1, 0}, {1, 1, 0, 1, 1, 0, 0, 0}, {1, 0, 1, 1, 0, 0, 0, 1},
        };
        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, AT);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 0, FROM[(turned / 90) & 3]);
        glViewport(0, 0, size[0], size[1]);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

        if (when && atNs) when(display, target, atNs);
        if (eglSwapBuffers(display, target)) return true;
        const EGLint error = eglGetError();
        letGo();
        // (A surface that went away while the picture was drawn: the player says so in a moment.)
        return error == EGL_BAD_SURFACE || error == EGL_BAD_NATIVE_WINDOW;
    }

private:
    static constexpr int RING = 3;  // the graphics chip may still read the picture before

    struct Planes {
        GLuint id[3] = {};
        int wide[3] = {}, high[3] = {};
    };

    /** The surface is as large as the picture, or as its place on the screen if that is smaller: nothing is drawn that nobody sees. */
    bool fit(const AVFrame &frame, int turned) {
        int w = frame.width, h = frame.height;
        if (turned % 180) std::swap(w, h);
        if (whole[0] > 0 && whole[1] > 0 && static_cast<int64_t>(whole[0]) * whole[1] < static_cast<int64_t>(w) * h) w = whole[0], h = whole[1];
        if (w == size[0] && h == size[1]) return false;
        size[0] = w;
        size[1] = h;
        ANativeWindow_setBuffersGeometry(window, w, h, 0);
        return true;
    }

    bool take(const AVFrame &frame, int turned) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return false;
        const EGLint wanted[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE};
        EGLConfig config;
        EGLint found = 0;
        if (!eglChooseConfig(display, wanted, &config, 1, &found) || !found) return false;
        const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
        if (context == EGL_NO_CONTEXT) return false;
        size[0] = size[1] = 0;
        target = eglCreateWindowSurface(display, config, window, nullptr);
        fit(frame, turned);
        when = reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(eglGetProcAddress("eglPresentationTimeANDROID"));
        if (target != EGL_NO_SURFACE && eglMakeCurrent(display, target, target, context)) return true;
        LOG("no surface to draw on: %x", eglGetError());
        letGo();
        return false;
    }

    bool prepare(int wanted) {
        if (program) glDeleteProgram(program);
        program = glCreateProgram();
        const GLuint parts[] = {shader(GL_VERTEX_SHADER, VERTEX), shader(GL_FRAGMENT_SHADER, (wanted ? "#define HDR\n" : "") + std::string(FRAGMENT))};
        for (GLuint part : parts) {
            glAttachShader(program, part);
            glDeleteShader(part);
        }
        glBindAttribLocation(program, 0, "at");
        glBindAttribLocation(program, 1, "from");
        glLinkProgram(program);
        GLint good = 0;
        glGetProgramiv(program, GL_LINK_STATUS, &good);
        if (!good) return false;
        kind = wanted;
        glUseProgram(program);
        glUniform1i(place("ys"), 0);
        glUniform1i(place("us"), 1);
        glUniform1i(place("vs"), 2);
        if (wanted) {
            const std::vector<uint8_t> curve = curveOf(static_cast<AVColorTransferCharacteristic>(wanted));
            glUniform1i(place("curve"), 3);
            glUniformMatrix3fv(place("gamut"), 1, GL_FALSE, GAMUT);
            GLuint id;
            glGenTextures(1, &id);
            glActiveTexture(GL_TEXTURE3);
            texture(id, 256, 1, curve.data());
        }
        return true;
    }

    GLint place(const char *name) const { return glGetUniformLocation(program, name); }

    static void texture(GLuint id, int wide, int high, const void *data) {
        glBindTexture(GL_TEXTURE_2D, id);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        for (GLenum what : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(GL_TEXTURE_2D, what, GL_LINEAR);
        for (GLenum what : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(GL_TEXTURE_2D, what, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, wide, high, 0, GL_LUMINANCE, GL_UNSIGNED_BYTE, data);
    }

    /** Makes the texture of plane `i` if it is not there in this size, and binds it. */
    static void room(Planes &planes, int i, int wide, int high) {
        glActiveTexture(GL_TEXTURE0 + i);
        if (planes.wide[i] == wide && planes.high[i] == high) {
            glBindTexture(GL_TEXTURE_2D, planes.id[i]);
            return;
        }
        if (!planes.id[i]) glGenTextures(1, &planes.id[i]);
        texture(planes.id[i], wide, high, nullptr);
        planes.wide[i] = wide;
        planes.high[i] = high;
    }

    void load(Planes &planes, int i, const AVFrame &frame, int w, int h, int depth) {
        const uint8_t *data = frame.data[i];
        // The rows of the texture are as long as those of the decoder, so that a plane goes over in one piece.
        int wide = frame.linesize[i];
        if (depth > 8) {
            wide = (w + 15) & ~15;
            spare.resize(static_cast<size_t>(wide) * h);
            for (int y = 0; y < h; y++) {
                narrow(&spare[static_cast<size_t>(wide) * y], reinterpret_cast<const uint16_t *>(data + static_cast<ptrdiff_t>(frame.linesize[i]) * y), w, depth - 8, y);
            }
            data = spare.data();
        }
        room(planes, i, wide, h);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        // (The last row alone: behind its picture there may be no memory, if the decoder has cut off an edge.)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, wide, h - 1, GL_LUMINANCE, GL_UNSIGNED_BYTE, data);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, h - 1, w, 1, GL_LUMINANCE, GL_UNSIGNED_BYTE, data + static_cast<ptrdiff_t>(wide) * (h - 1));
    }

    static void grey(Planes &planes, int i) {
        if (planes.wide[i] == 1) return room(planes, i, 1, 1);
        room(planes, i, 1, 1);
        const uint8_t middle = 128;
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 1, 1, GL_LUMINANCE, GL_UNSIGNED_BYTE, &middle);
    }

    ANativeWindow *window = nullptr;
    int whole[2] = {}, size[2] = {};
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface target = EGL_NO_SURFACE;
    PFNEGLPRESENTATIONTIMEANDROIDPROC when = nullptr;
    GLuint program = 0;
    int kind = -1, turn = 0;
    Planes ring[RING];
    std::vector<uint8_t> spare;
};

struct Film {
    AVCodecContext *codec = nullptr;
    AVPacket *packet = nullptr;
    Screen screen;

    ~Film() {
        if (packet) ff().av_packet_free(&packet);
        if (codec) ff().avcodec_free_context(&codec);
    }
};

Film *film(jlong at) { return reinterpret_cast<Film *>(at); }

/** Planes of up to 16 bits in the processor's order: every kind of video but a few that no film is in. */
bool canDraw(const AVPixFmtDescriptor *format) {
    if (!format || format->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_BE | AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_BITSTREAM | AV_PIX_FMT_FLAG_HWACCEL | AV_PIX_FMT_FLAG_FLOAT)) return false;
    for (int i = 0; i < std::min<int>(format->nb_components, 3); i++) {
        const AVComponentDescriptor &c = format->comp[i];
        if (c.plane != i || c.shift || c.step != (c.depth > 8 ? 2 : 1)) return false;
    }
    return true;
}

}  // namespace

#define FILM(type, name) extern "C" JNIEXPORT type JNICALL Java_dev_streamdl_app_player_Film_##name

// What `send` and `receive` answer beside 0. The same numbers are in SoftVideo.kt.
constexpr jint AGAIN = -1, END = -2, DAMAGED = -3, FAILED = -4, CANNOT_DRAW = -5;

FILM(jboolean, isThere)(JNIEnv *, jobject) { return ff().ready; }

FILM(jlong, open)(JNIEnv *env, jobject, jstring name, jbyteArray extra, jint threads, jboolean grain) {
    const char *text = env->GetStringUTFChars(name, nullptr);
    const AVCodec *codec = ff().avcodec_find_decoder_by_name(text);
    env->ReleaseStringUTFChars(name, text);
    if (!codec) return 0;
    auto it = std::make_unique<Film>();
    it->packet = ff().av_packet_alloc();
    it->codec = ff().avcodec_alloc_context3(codec);
    if (!it->packet || !it->codec) return 0;
    if (const jsize size = extra ? env->GetArrayLength(extra) : 0) {
        it->codec->extradata = static_cast<uint8_t *>(ff().av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE));
        if (!it->codec->extradata) return 0;
        it->codec->extradata_size = size;
        env->GetByteArrayRegion(extra, 0, size, reinterpret_cast<jbyte *>(it->codec->extradata));
    }
    it->codec->thread_count = threads;
    it->codec->err_recognition = AV_EF_IGNORE_ERR;
    if (!grain) it->codec->export_side_data |= AV_CODEC_EXPORT_DATA_FILM_GRAIN;
    if (ff().avcodec_open2(it->codec, codec, nullptr) < 0) return 0;
    return reinterpret_cast<jlong>(it.release());
}

FILM(void, close)(JNIEnv *, jobject, jlong at) { delete film(at); }

FILM(void, flush)(JNIEnv *, jobject, jlong at) { ff().avcodec_flush_buffers(film(at)->codec); }

/** 0: everything. 1: no smoothing of the pictures no other is made from. 2: no smoothing at all. 3: those pictures are left out as well. */
FILM(void, speed)(JNIEnv *, jobject, jlong at, jint step) {
    AVCodecContext *codec = film(at)->codec;
    codec->skip_loop_filter = step >= 2 ? AVDISCARD_ALL : step == 1 ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    codec->skip_frame = step >= 3 ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    if (step >= 2) codec->flags2 |= AV_CODEC_FLAG2_FAST;
    else codec->flags2 &= ~AV_CODEC_FLAG2_FAST;
}

/** `data` has room for FFmpeg's padding behind `size`. null: there is no more. AGAIN: take pictures first. */
FILM(jint, send)(JNIEnv *env, jobject, jlong at, jobject data, jint size, jlong timeUs) {
    Film *it = film(at);
    AVPacket *packet = nullptr;
    if (data) {
        packet = it->packet;
        packet->data = static_cast<uint8_t *>(env->GetDirectBufferAddress(data));
        if (!packet->data || env->GetDirectBufferCapacity(data) < static_cast<jlong>(size) + AV_INPUT_BUFFER_PADDING_SIZE) return FAILED;
        memset(packet->data + size, 0, AV_INPUT_BUFFER_PADDING_SIZE);
        packet->size = size;
        packet->pts = timeUs;
        packet->dts = AV_NOPTS_VALUE;
    }
    const int result = ff().avcodec_send_packet(it->codec, packet);
    if (result == AVERROR(EAGAIN)) return AGAIN;
    if (result == AVERROR_INVALIDDATA) return DAMAGED;
    return result < 0 && result != AVERROR_EOF ? FAILED : 0;
}

/** `out`: the picture (to be given to `free`), its time, width, height and bytes. */
FILM(jint, receive)(JNIEnv *env, jobject, jlong at, jlongArray out) {
    AVFrame *frame = ff().av_frame_alloc();
    if (!frame) return FAILED;
    const int result = ff().avcodec_receive_frame(film(at)->codec, frame);
    if (result < 0 || !canDraw(ff().av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format)))) {
        if (result >= 0) LOG("pictures of kind %d cannot be drawn", frame->format);
        ff().av_frame_free(&frame);
        return result == AVERROR(EAGAIN) ? AGAIN : result == AVERROR_EOF ? END : result == AVERROR_INVALIDDATA ? DAMAGED : result < 0 ? FAILED : CANNOT_DRAW;
    }
    jlong bytes = 0;
    for (AVBufferRef *part : frame->buf) if (part) bytes += static_cast<jlong>(part->size);
    const jlong values[] = {reinterpret_cast<jlong>(frame), frame->pts, frame->width, frame->height, bytes};
    env->SetLongArrayRegion(out, 0, 5, values);
    return 0;
}

FILM(void, free)(JNIEnv *, jobject, jlong picture) {
    auto *frame = reinterpret_cast<AVFrame *>(picture);
    ff().av_frame_free(&frame);
}

/** `atNs`: when it is to be seen, by System.nanoTime(); 0: now. `turned`: by how many degrees, clockwise. */
FILM(jboolean, draw)(JNIEnv *env, jobject, jlong at, jobject surface, jlong picture, jlong atNs, jint turned) {
    const auto *frame = reinterpret_cast<const AVFrame *>(picture);
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (!window) return false;
    return film(at)->screen.show(window, *frame, *ff().av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format)), atNs, turned);
}

FILM(void, letGo)(JNIEnv *, jobject, jlong at) { film(at)->screen.letGo(); }
