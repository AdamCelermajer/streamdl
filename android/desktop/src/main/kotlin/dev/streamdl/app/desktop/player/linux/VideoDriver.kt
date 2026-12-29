package dev.streamdl.app.desktop.player.linux

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import dev.streamdl.app.desktop.FileSettings
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Times
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/**
 * What decodes videos on the graphics card (VA-API): the system's own driver wherever it can do all that the card can. Some
 * systems leave H.264 and H.265 out of it, or AV1, although the card has them: for these there is a part of ours in the app's own
 * folder, used by this process alone. Without either the processor decodes. (NVIDIA's cards have their own way, which mpv finds.)
 */
internal object VideoDriver {
    /** What [part] has: the drivers under the names libva looks for, and SHA256SUMS. */
    private val part = Folders.natives?.resolve("video-driver")

    /** The parts by the card's name in the system's core. */
    private val NAMES = mapOf("amdgpu" to "radeonsi_drv_video.so", "i915" to "iHD_drv_video.so", "xe" to "iHD_drv_video.so")

    enum class Answer { SYSTEM, PART, NONE }

    /** What the drivers decode on a card (numbers of VA-API's profiles). [part]: null: there is none for it. */
    internal class Choice(val system: Set<Int>, part: () -> Set<Int>?) {
        /** (Not even loaded where nothing is missing.) */
        val part by lazy { if (system.containsAll(WANTED)) null else part() }
        private val gains get() = part.orEmpty().any { it in WANTED && it !in system }
        private val loses get() = system.any { it in WANTED && it !in part.orEmpty() }

        companion object {
            /** One answer holds for all cards of a computer: the part has to be better somewhere, and nowhere worse. */
            fun of(cards: List<Choice>): Answer = when {
                cards.any { it.gains } && cards.none { it.loses } -> Answer.PART
                cards.any { card -> card.system.any { it in WANTED } } -> Answer.SYSTEM
                else -> Answer.NONE
            }
        }
    }

    private val settings get() = FileSettings.of("player")

    /** What was found out about these cards, their driver and this part. Null: nothing yet, or something of it is new. */
    private fun known(): Answer? = settings.getString(KNOWN)?.takeIf { it.substringBefore(' ') == about }?.let { said -> Answer.entries.find { it.name == said.substringAfter(' ') } }

    @Volatile
    private var isUsed = false

    /** Still what was tried out. (It takes some milliseconds: [tryOut] has looked before a film needs it.) */
    private val isWhole by lazy { cards().mapNotNull { NAMES[Card(it).kernel] }.distinct().let { names -> names.isNotEmpty() && names.all { partIsWhole(part, it) } } }

    /**
     * Before each start of mpv, on its thread. Mostly the starter has said it already (packaging/linux/streamdl, by [NOTE]): with
     * an older C library no program may change its surroundings while others of its threads look at them.
     */
    fun use() {
        if (isUsed || IS_SET || known() != Answer.PART || !isWhole || !canChange) return
        isUsed = true
        C.instance.setenv(PLACE, part!!.path, 1)
    }

    /**
     * Once for each part, card and driver of the system: is ours better, and does it work on this very card? Another process
     * finds out ([VideoTrial]): a driver that falls over takes that one with it, not the app. Until then, and if anything goes
     * wrong, the system's own is used. Takes a second or two.
     */
    fun tryOut() {
        known()?.let {
            note(if (it == Answer.PART && isWhole) it else Answer.SYSTEM)
            return
        }
        val answer = if (cards().isEmpty()) Answer.NONE else VideoTrial.ask()
        if (Times.on) System.err.println("DECODER $answer")
        settings.putString(KNOWN, "$about $answer")
        note(answer)
    }

    /** For the starter, at the next start. */
    private fun note(answer: Answer) {
        val file = Folders.data.resolve(NOTE)
        runCatching { if (answer == Answer.PART) file.writeText("${System.getProperty("jpackage.app-version")}\n") else file.delete() }
    }

    /** Since version 2.41 of the C library. */
    private val canChange by lazy { runCatching { C.instance.gnu_get_libc_version().split('.').map(String::toInt).let { (big, small) -> big > 2 || small >= 41 } }.getOrDefault(false) }

    /** Changes with the part, the cards, and the system's driver (which people add when they miss something). */
    private val about: String by lazy {
        val drivers = LIBRARIES.flatMap { folder -> NAMES.values.distinct().map { File(folder, it) } }.filter { it.exists() }
        val all = listOf(runCatching { part!!.resolve("SHA256SUMS").readText() }.getOrDefault(""), if (IS_SET) "" else System.getenv(PLACE).orEmpty()) +
            cards().map { "${it.name} ${runCatching { it.resolve("device/uevent").readText() }.getOrDefault("")}" } + drivers.map { "$it ${it.length()} ${it.lastModified()}" }
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(all.joinToString("\n").toByteArray()), 0, 8)
    }

    private fun cards() = File("/sys/class/drm").listFiles { file -> file.name.startsWith("renderD") }.orEmpty().sorted()

    /** What the part said that it decodes ([compare]). */
    fun partDecodes(): Set<Int> = decodes
    private var decodes = emptySet<Int>()

    /** In the other process: which driver has more. The part is in use afterwards if it is that. */
    fun compare(): Answer {
        val cards = cards().map(::Card).filter { it.opens() }
        val choices = cards.map { card -> Choice(card.decodes(null)) { if (partIsWhole(part, NAMES[card.kernel])) card.decodes(part!!.path) else null } }
        val found = Choice.of(choices)
        if (found == Answer.PART) C.instance.setenv(PLACE, part!!.path, 1)
        decodes = choices.flatMap { it.part.orEmpty() }.toSet()
        if (Times.on) System.err.println("DECODER $found? ${cards.indices.joinToString { "${cards[it].kernel}: system=${choices[it].system} part=${choices[it].part}" }}")
        return found
    }

    /** As it was made with this version of the app. Half a file would take the app down with it, and a driver may do all that the app may. */
    internal fun partIsWhole(folder: File?, name: String?): Boolean = runCatching {
        val sum = folder!!.resolve("SHA256SUMS").readLines().first { it.endsWith("  $name") }.substringBefore(' ')
        val found = folder.resolve(name!!).inputStream().use { DigestInputStream(it, MessageDigest.getInstance("SHA-256")).apply { copyTo(OutputStream.nullOutputStream()) }.messageDigest.digest() }
        sum.length == 64 && HexFormat.of().formatHex(found) == sum
    }.getOrDefault(false)

    private class Card(place: File) {
        private val node = "/dev/dri/${place.name}"
        val kernel: String = runCatching { place.resolve("device/driver").canonicalFile.name }.getOrDefault("")

        /** Not on a server, in a container or without the right to use it: then no driver helps. */
        fun opens() = runCatching { C.instance.open(node, READ_WRITE).also { if (it >= 0) C.instance.close(it) } >= 0 }.getOrDefault(false)

        /** The profiles that the driver in [folder] (null: the system's own) decodes on this card. */
        fun decodes(folder: String?): Set<Int> = runCatching {
            val file = C.instance.open(node, READ_WRITE)
            if (file < 0) return emptySet()
            val before = System.getenv(PLACE)
            if (folder != null) C.instance.setenv(PLACE, folder, 1)
            try {
                profiles(file)
            } finally {
                if (folder != null) if (before != null) C.instance.setenv(PLACE, before, 1) else C.instance.unsetenv(PLACE)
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
    }

    /** Where libva looks for drivers first. */
    const val PLACE = "LIBVA_DRIVERS_PATH"
    private const val NOTE = "decoder"

    /** The starter has set [PLACE] to the part. */
    const val STARTER = "STREAMDL_DECODER"
    val IS_SET = System.getenv(STARTER) == "part"
    private const val KNOWN = "decoder"
    private val LIBRARIES = listOf("/usr/lib/x86_64-linux-gnu/dri", "/usr/lib64/dri", "/usr/lib64/dri-freeworld", "/usr/lib/dri")

    /** H.264 High, H.265 Main and Main 10, VP9 0 and 2, AV1 0: what films are. */
    internal val WANTED = setOf(7, 17, 18, 19, 21, 32)
    private const val READ_WRITE = 2
    private const val DECODE = 1

    @Suppress("FunctionName")
    private interface C : Library {
        fun open(path: String, flags: Int): Int
        fun close(file: Int): Int
        fun setenv(name: String, value: String, replace: Int): Int
        fun unsetenv(name: String): Int
        fun gnu_get_libc_version(): String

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
