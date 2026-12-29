package dev.streamdl.app.desktop.player.linux

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Times
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/**
 * What decodes videos on the graphics card (VA-API). The one of the system is used wherever it can do H.264 and H.265. Some
 * systems leave those two out of it although the card has them: for these there is a part of ours in the app's own folder, used
 * by this process alone. Without either the processor decodes.
 */
internal object VideoDriver {
    /** What [part] has: the driver under the name libva looks for. */
    private val part = Folders.data.resolve("video-driver")

    /**
     * The parts that go with this version of the app, by the card's name in the system's core: file, and its sha256. Nothing else is
     * ever loaded: half a file would take the app down with it, and a driver may do all that the app may.
     */
    private val PARTS = mapOf(
        "amdgpu" to ("radeonsi_drv_video.so" to "df36a14c140e96a0f0cdfe5aa34469f14088274e5e70eaf68d543b81623d27a9"),
        "i915" to ("iHD_drv_video.so" to "7c8a3b036395dbbf703c7ec0559fd1f5ac221aa0c635c5e0d3dbab4be5e3d54b"),
        "xe" to ("iHD_drv_video.so" to "7c8a3b036395dbbf703c7ec0559fd1f5ac221aa0c635c5e0d3dbab4be5e3d54b"),
    )

    enum class Answer { SYSTEM, PART, MISSING, NONE }

    /** Before mpv is loaded. MISSING: the card can do more than the system's driver, and the part is not there (or does not work). */
    val answer: Answer by lazy {
        val cards = File("/sys/class/drm").listFiles { file -> file.name.startsWith("renderD") }.orEmpty().sorted().map(::Card).filter { it.opens() }
        val weak = cards.filter { !hasBoth(it.system) && it.couldDoBoth() }
        val found = when {
            cards.isEmpty() -> Answer.NONE
            weak.isEmpty() -> if (cards.any { hasBoth(it.system) }) Answer.SYSTEM else Answer.NONE
            // (It says itself what this card can do: one that is not made for it is as good as none.)
            weak.any { it.partIsWhole() && hasBoth(it.decodes(part.path)) } -> Answer.PART.also { setEnvironment("LIBVA_DRIVERS_PATH", part.path) }
            else -> Answer.MISSING
        }
        if (Times.on) System.err.println("DECODER $found ${cards.joinToString { "${it.kernel}: system=${it.system} card=${it.couldDoBoth()}" }}")
        found
    }

    private fun hasBoth(profiles: Set<Int>) = H264_HIGH in profiles && HEVC_MAIN in profiles

    private class Card(place: File) {
        private val node = "/dev/dri/${place.name}"
        val kernel: String = runCatching { place.resolve("device/driver").canonicalFile.name }.getOrDefault("")

        /** What the system's own driver decodes. */
        val system: Set<Int> by lazy { decodes(null) }

        fun partIsWhole(): Boolean {
            val (name, sum) = PARTS[kernel] ?: return false
            val file = part.resolve(name).takeIf { it.isFile } ?: return false
            val found = runCatching { file.inputStream().use { DigestInputStream(it, MessageDigest.getInstance("SHA-256")).apply { copyTo(OutputStream.nullOutputStream()) }.messageDigest.digest() } }
            return found.getOrNull()?.let { HexFormat.of().formatHex(it) } == sum
        }

        /** Not on a server, in a container or without the right to use it: then no driver helps. */
        fun opens() = runCatching { C.instance.open(node, READ_WRITE).also { if (it >= 0) C.instance.close(it) } >= 0 }.getOrDefault(false)

        /** The profiles that the driver in [folder] (null: the system's own) decodes on this card. */
        fun decodes(folder: String?): Set<Int> = runCatching {
            val file = C.instance.open(node, READ_WRITE)
            if (file < 0) return emptySet()
            val before = System.getenv("LIBVA_DRIVERS_PATH")
            if (folder != null) setEnvironment("LIBVA_DRIVERS_PATH", folder)
            try {
                profiles(file)
            } finally {
                if (folder != null) if (before != null) setEnvironment("LIBVA_DRIVERS_PATH", before) else C.instance.unsetenv("LIBVA_DRIVERS_PATH")
                C.instance.close(file)
            }
        }.getOrDefault(emptySet())

        private fun profiles(file: Int): Set<Int> {
            val va = Va.instance
            val display = Native.load("libva-drm.so.2", VaDrm::class.java).vaGetDisplayDRM(file) ?: return emptySet()
            if (!Times.on) va.vaSetInfoCallback(display, null, null)
            try {
                if (va.vaInitialize(display, IntByReference(), IntByReference()) != 0) return emptySet()
                val list = Memory(4L * va.vaMaxNumProfiles(display))
                val points = Memory(4L * va.vaMaxNumEntrypoints(display))
                val count = IntByReference()
                if (va.vaQueryConfigProfiles(display, list, count) != 0) return emptySet()
                return list.getIntArray(0, count.value).filterTo(HashSet()) { profile ->
                    va.vaQueryConfigEntrypoints(display, profile, points, count) == 0 && DECODE in points.getIntArray(0, count.value)
                }
            } finally {
                va.vaTerminate(display)
            }
        }

        /** Asked of the system's core, not of the driver that may have left it out. */
        fun couldDoBoth(): Boolean = when (kernel) {
            "amdgpu" -> runCatching(::amdDecodesBoth).getOrDefault(false)
            // (H.265 since Skylake, the sixth generation. On an older one the part finds nothing, and nothing changes.)
            "i915", "xe" -> true
            else -> false
        }

        /** AMDGPU_INFO_VIDEO_CAPS (amdgpu_drm.h, Linux 5.13 and newer). */
        private fun amdDecodesBoth(): Boolean {
            val file = C.instance.open(node, READ_WRITE)
            if (file < 0) return false
            try {
                val caps = Memory(8L * CODEC_SIZE).apply { clear() }
                val question = Memory(32).apply {
                    clear()
                    setPointer(0, caps)
                    setInt(8, caps.size().toInt())
                    setInt(12, 0x21)
                    // (16: 0, what it decodes.)
                }
                if (NativeLibrary.getProcess().getFunction("ioctl").invokeInt(arrayOf<Any>(file, IOCTL_AMDGPU_INFO, question)) != 0) return false
                return listOf(3L, 4L).all { caps.getInt(it * CODEC_SIZE) != 0 }
            } finally {
                C.instance.close(file)
            }
        }
    }

    private fun setEnvironment(name: String, value: String) = C.instance.setenv(name, value, 1)

    private const val READ_WRITE = 2
    private const val H264_HIGH = 7
    private const val HEVC_MAIN = 17
    private const val DECODE = 1
    private const val CODEC_SIZE = 24L
    private const val IOCTL_AMDGPU_INFO = 0x40206445L

    private interface C : Library {
        fun open(path: String, flags: Int): Int
        fun close(file: Int): Int
        fun setenv(name: String, value: String, replace: Int): Int
        fun unsetenv(name: String): Int

        companion object {
            val instance: C by lazy { Native.load(null, C::class.java) }
        }
    }

    @Suppress("FunctionName")
    private interface VaDrm : Library {
        fun vaGetDisplayDRM(file: Int): Pointer?
    }

    @Suppress("FunctionName")
    private interface Va : Library {
        fun vaSetInfoCallback(display: Pointer, call: Pointer?, data: Pointer?): Pointer?
        fun vaInitialize(display: Pointer, major: IntByReference, minor: IntByReference): Int
        fun vaMaxNumProfiles(display: Pointer): Int
        fun vaMaxNumEntrypoints(display: Pointer): Int
        fun vaQueryConfigProfiles(display: Pointer, list: Pointer, count: IntByReference): Int
        fun vaQueryConfigEntrypoints(display: Pointer, profile: Int, list: Pointer, count: IntByReference): Int
        fun vaTerminate(display: Pointer): Int

        companion object {
            val instance: Va by lazy { Native.load("libva.so.2", Va::class.java) }
        }
    }
}
