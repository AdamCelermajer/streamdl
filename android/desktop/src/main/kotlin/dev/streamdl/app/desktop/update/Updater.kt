package dev.streamdl.app.desktop.update

import dev.streamdl.app.desktop.CrashLog
import dev.streamdl.app.platform.UpdateOffer
import dev.streamdl.app.platform.Updates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Looks for a newer version of the app at [address] and puts it in place of this one. What is started is only what the maker
 * has signed ([key], [Release]): a wrong server, a changed file or an older version does nothing.
 *
 * [running]: this version. [installation]: null when this copy cannot be replaced, then the offer names the page of the new
 * version. [folder]: for what is fetched, only for this user. [quit]: ends the app as its menu does.
 */
internal class Updater(
    private val running: String,
    private val system: String,
    private val installation: Installation?,
    private val folder: File,
    private val scope: CoroutineScope,
    private val address: String = ADDRESS,
    private val key: String = KEY,
    client: OkHttpClient = OkHttpClient(),
    private val quit: () -> Unit,
) : Updates {
    override val offer = MutableStateFlow<UpdateOffer?>(null)
    override val hidden = MutableStateFlow(false)
    override fun hide() {
        hidden.value = true
    }

    // https only, also where a server sends on to.
    private val client = client.newBuilder().connectionSpecs(listOf(ConnectionSpec.MODERN_TLS)).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    /** The version that was to be installed. Still there with this one running: it did not work. */
    private val note = folder.resolve("installing")
    private val begun = AtomicBoolean()
    private val busy = AtomicBoolean()

    /** Called when the window is there. */
    fun begin(online: Flow<Boolean>) {
        if (!begun.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            runCatching(::cleanUp)
            delay(AFTER_START_MS)
            while (true) {
                online.first { it }
                look()
                delay(HOUR_MS)
            }
        }
    }

    /** What an update has left, and what it did not manage. */
    fun cleanUp() {
        val tried = note.takeIf { it.isFile && it.length() < 100 }?.readText()?.takeIf { Version.isHigher(it, running) }
        // (A new version that was fetched and not installed yet is not fetched again.)
        val kept = folder.listFiles().orEmpty().filter { file -> Version.isHigher(file.name.removePrefix("StreamDL-").substringBefore('-'), running) && END.containsMatchIn(file.name) }
        folder.listFiles()?.filter { it !in kept }?.forEach(File::deleteAll)
        installation?.cleanUp()
        if (tried != null) offer.value = UpdateOffer(tried, page = page(), error = NOT_INSTALLED)
    }

    /** Is there a newer version? No answer, or a wrong one, is none. */
    fun look() {
        if (busy.get()) return
        val release = runCatching(::newest).getOrNull() ?: return
        if (busy.get() || offer.value?.version == release.version) return
        offer.value = UpdateOffer(release.version, page = page())
    }

    private fun page() = PAGE.takeIf { installation == null }

    override fun install() {
        val installation = installation ?: return
        if (!busy.compareAndSet(false, true)) return
        val version = offer.value?.version
        show(version, 0f)
        scope.launch(Dispatchers.IO) {
            var error = NOT_FETCHED
            try {
                // (Asked again: meanwhile there may be one that is newer still.)
                val release = newest() ?: throw IOException("no newer version")
                val file = fetch(release) { show(release.version, it) }
                error = NOT_INSTALLED
                installation.prepare(file, folder)
                note.writeText(release.version)
                if (!release.isRight(file)) throw IOException("the file was changed")
                installation.start(file, folder, note)
                quit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note.delete()
                CrashLog.write("update", e)
                offer.value = UpdateOffer(version.orEmpty(), error = error)
                busy.set(false)
            }
        }
    }

    private fun show(version: String?, progress: Float) {
        offer.value = UpdateOffer(version.orEmpty(), progress = progress)
    }

    /** Null: none that is newer than this one. */
    private fun newest(): Release? {
        val json = get(LIST, Release.MAX_BYTES)
        val release = Release.read(json, get("$LIST.sig", Release.MAX_SIGNATURE), key, system)
        return release?.takeIf { Version.isHigher(it.version, running) }
    }

    private fun get(name: String, most: Int): ByteArray = ask(name) { body ->
        body.readNBytes(most + 1).also { if (it.size > most) throw IOException("$name is too large") }
    }

    private fun <T> ask(name: String, read: (java.io.InputStream) -> T): T =
        client.newCall(Request.Builder().url("$address$name").header("User-Agent", "StreamDL").build()).execute().use { answer ->
            if (!answer.isSuccessful) throw IOException("$name: ${answer.code}")
            read(checkNotNull(answer.body).byteStream())
        }

    /** The file of [release], checked. It is not fetched twice. */
    private fun fetch(release: Release, onProgress: (Float) -> Unit): File {
        ownFolder()
        val file = folder.resolve(release.name)
        if (release.isRight(file)) return file
        val part = folder.resolve("${release.name}.part")
        ask(release.name) { input ->
            part.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                var got = 0L
                var percent = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    got += read
                    if (got > release.size) throw IOException("it is too large")
                    output.write(buffer, 0, read)
                    if (got * 100 / release.size > percent) {
                        percent = got * 100 / release.size
                        onProgress(percent / 100f)
                    }
                }
            }
        }
        if (!release.isRight(part)) {
            part.delete()
            throw IOException("it is not what was signed")
        }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return file
    }

    /** (On Windows it lies in the user's own folder, where nobody else may write.) */
    private fun ownFolder() {
        val path = folder.toPath()
        if (Files.isSymbolicLink(path)) Files.delete(path)
        Files.createDirectories(path)
        if ("posix" in path.fileSystem.supportedFileAttributeViews()) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
    }

    companion object {
        const val ADDRESS = "https://github.com/AdamCelermajer/streamdl/releases/latest/download/"
        const val PAGE = "https://github.com/AdamCelermajer/streamdl/releases/latest"

        /** Ed25519. The other half never leaves its owner's computer (packaging/update.py). */
        const val KEY = "MCowBQYDK2VwAyEAUiP+NZW0uKVFn2OxPd02z8gpZEoDLcj5fh2jDjYkn7U="
        const val LIST = "desktop.json"
        const val NOT_FETCHED = "The update could not be downloaded"
        const val NOT_INSTALLED = "The update could not be installed"
        private val END = Regex("-setup\\.exe$|\\.dmg$|\\.deb$")
        private const val AFTER_START_MS = 5_000L
        private const val HOUR_MS = 60 * 60_000L

        /** What this computer needs. Null: the app does not update itself there. */
        fun system(name: String = System.getProperty("os.name"), processor: String = System.getProperty("os.arch")): String? = when {
            name.startsWith("Windows") -> Release.WINDOWS
            name.startsWith("Mac") -> if (processor == "aarch64") "mac-arm64" else "mac-x64"
            name == "Linux" && processor == "amd64" -> Release.LINUX
            else -> null
        }
    }
}
