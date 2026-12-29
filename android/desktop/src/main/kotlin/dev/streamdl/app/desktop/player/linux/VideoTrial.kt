package dev.streamdl.app.desktop.player.linux

import com.sun.jna.Pointer
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.player.LibMpv
import dev.streamdl.app.desktop.player.linux.VideoDriver.Answer
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Tries out the driver part that came with the app, in a process of its own: it decodes a few small pictures of each kind on this
 * card, and they have to be the very same that the processor makes of them.
 */
internal object VideoTrial {
    /** The app started with this does nothing but the trial. */
    const val WORD = "--try-decoder"

    /** (Its end is the answer; any other end, as a crash, is none.) */
    private const val FIRST = 40
    private const val PATIENCE_S = 40L

    /** Asks the other process. SYSTEM also when that does not end well. */
    fun ask(): Answer = runCatching {
        val program = ProcessHandle.current().info().command().get()
        val words = if (System.getProperty("jpackage.app-path") != null) listOf(program, WORD) else listOf(
            program, "--enable-native-access=ALL-UNNAMED", "-Dstreamdl.natives=${Folders.natives}", "-cp", System.getProperty("java.class.path"), "dev.streamdl.app.desktop.MainKt", WORD,
        )
        val nice = ProcessBuilder(listOf("nice", "-n", "10") + words)
        // (It compares with the system's own.)
        if (VideoDriver.IS_SET) nice.environment().keys -= setOf(VideoDriver.PLACE, VideoDriver.STARTER)
        val other = nice.redirectErrorStream(true).redirectOutput(if (Times.on) ProcessBuilder.Redirect.INHERIT else ProcessBuilder.Redirect.DISCARD).start()
        if (!other.waitFor(PATIENCE_S, TimeUnit.SECONDS)) other.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        Answer.entries[other.exitValue() - FIRST]
    }.getOrDefault(Answer.SYSTEM)

    /** The other process: what it ends with. */
    fun run(): Int {
        val better = VideoDriver.compare()
        val folder = Files.createTempDirectory("streamdl").toFile()
        val works = try {
            better != Answer.PART || VideoDriver.partDecodes().all { it !in CLIPS || isRight(CLIPS.getValue(it), folder) }
        } finally {
            folder.deleteRecursively()
        }
        return FIRST + (if (works) better else Answer.SYSTEM).ordinal
    }

    /** One for each kind that films are made of (numbers of VA-API's profiles). */
    internal val CLIPS = mapOf(7 to "h264", 17 to "hevc", 18 to "hevc10", 19 to "vp9", 32 to "av1")

    private fun isRight(name: String, folder: File): Boolean {
        val clip = folder.resolve("$name.mkv")
        javaClass.getResourceAsStream("/decoder/$name.mkv")!!.use { from -> clip.outputStream().use(from::copyTo) }
        val (card, processor) = listOf("vaapi-copy", "no").map { way -> last(clip, way, folder.resolve("$name-$way.png")) }
        val same = card != null && processor != null && card.contentEquals(processor)
        if (Times.on) System.err.println("DECODER $name ${if (same) "is right" else "is wrong: ${card?.size} ${processor?.size}"}")
        return same
    }

    /** The last picture of [clip], as a file. Null: it was not decoded this [way]. */
    private fun last(clip: File, way: String, to: File): ByteArray? {
        val lib = LibMpv.instance
        val mpv = lib.mpv_create() ?: return null
        try {
            val options = mapOf("config" to "no", "terminal" to "no", "vo" to "null", "ao" to "null", "aid" to "no", "hwdec" to way, "untimed" to "yes", "framedrop" to "no", "keep-open" to "yes")
            for ((name, value) in options) lib.mpv_set_option_string(mpv, name, value)
            if (lib.mpv_initialize(mpv) < 0) return null
            lib.mpv_command(mpv, arrayOf("loadfile", clip.path, null))
            val until = System.nanoTime() + 8_000_000_000
            while (text(lib, mpv, "eof-reached") != "yes") {
                if (System.nanoTime() > until || lib.mpv_wait_event(mpv, 0.05).getInt(0) == LibMpv.EVENT_END_FILE) return null
            }
            if ((text(lib, mpv, "hwdec-current") ?: "no") != way) return null
            if (lib.mpv_command(mpv, arrayOf("screenshot-to-file", to.path, "video", null)) < 0) return null
            return to.readBytes()
        } finally {
            lib.mpv_terminate_destroy(mpv)
        }
    }

    private fun text(lib: LibMpv, mpv: Pointer, name: String): String? {
        val text = lib.mpv_get_property_string(mpv, name) ?: return null
        return text.getString(0, "UTF-8").also { lib.mpv_free(text) }
    }
}
