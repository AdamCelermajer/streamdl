package dev.streamdl.app.desktop.update

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import dev.streamdl.app.platform.UpdateOffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdaterTest {
    private val folder = Files.createTempDirectory("update").toFile()
    private val own = folder.resolve("own")
    private val scope = CoroutineScope(Dispatchers.IO)

    // A key and a certificate of the test's own.
    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val key = Base64.getEncoder().encodeToString(keys.public.encoded)
    private val certificate = certificate()

    /** What the server has: the path and its bytes; null: it sends on to [to]. */
    private val files = HashMap<String, ByteArray>()
    private val sendsOn = HashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()
    private val server = serve(HttpsServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        httpsConfigurator = HttpsConfigurator(certificate.first)
    })
    private val address = "https://localhost:${server.address.port}/"

    private val setup = ByteArray(300_000) { (it * 7).toByte() }
    private val started = CopyOnWriteArrayList<File>()
    @Volatile
    private var quits = 0
    private var fails = false
    private val installation = object : Installation {
        override fun prepare(file: File, folder: File) {
            if (fails) throw java.io.IOException("no room")
        }

        override fun start(file: File, folder: File, note: File) {
            assertTrue(note.isFile)
            assertContentEquals(setup, file.readBytes())
            started += file
        }
    }

    private fun updater(running: String = "0.7.5", by: Installation? = installation, at: String = address) =
        Updater(running, "windows-x64", by, own, scope, at, key, OkHttpClient.Builder().sslSocketFactory(certificate.first.socketFactory, certificate.second).build()) { quits++ }

    private fun name(version: String) = "StreamDL-$version-windows-x64-setup.exe"

    private fun publish(version: String = "0.8.0", name: String = name(version), size: Int = setup.size, sha: String = sha(setup), sign: Boolean = true) {
        val json = """
            {
              "version": "$version",
              "windows-x64": {
                "name": "$name",
                "size": $size,
                "sha256": "$sha"
              }
            }
        """.trimIndent().encodeToByteArray()
        files["/desktop.json"] = json
        if (sign) files["/desktop.json.sig"] = signed(json)
        files["/$name"] = setup
    }

    private fun signed(bytes: ByteArray) = Signature.getInstance("Ed25519").run {
        initSign(keys.private)
        update(bytes)
        sign()
    }

    private fun Updater.found(): UpdateOffer? {
        look()
        return offer.value
    }

    private fun Updater.installed(): UpdateOffer? = runBlocking {
        val before = quits
        install()
        withTimeout(10_000) { while (quits == before && (offer.value?.error == null)) delay(10) }
        offer.value
    }

    @AfterTest
    fun end() {
        scope.cancel()
        server.stop(0)
        folder.deleteRecursively()
    }

    @Test
    fun `a newer version is offered, fetched and started, and the app ends`() {
        publish()
        val updater = updater()
        assertEquals(UpdateOffer("0.8.0"), updater.found())
        assertNull(updater.installed()?.error)
        assertEquals(listOf(own.resolve(name("0.8.0"))), started)
        assertEquals(1, quits)
        assertEquals("0.8.0", own.resolve("installing").readText())
    }

    @Test
    fun `only a higher version counts`() {
        for (version in listOf("0.7.5", "0.7.4", "0.6.10", "0.7")) {
            publish(version)
            assertNull(updater().found(), version)
        }
        publish("0.10.0")
        assertEquals("0.10.0", updater("0.9.9").found()?.version)
        assertFalse(Version.isHigher("0.9.0", "0.10.0"))
        assertFalse(Version.isHigher("0.8.0", ""))
        assertTrue(Version.isHigher("1.0", "0.99.99"))
        // (An older one does not get in by the button either.)
        val updater = updater()
        assertNotNull(updater.found())
        publish("0.7.4")
        assertEquals(Updater.NOT_FETCHED, updater.installed()?.error)
        assertEquals(0, started.size)
    }

    @Test
    fun `a wrong signature, or a changed list, is no update`() {
        publish()
        val json = files.getValue("/desktop.json")
        files["/desktop.json"] = json.decodeToString().replace("0.8.0", "0.9.0").encodeToByteArray()
        assertNull(updater().found())
        files["/desktop.json"] = json + '\n'.code.toByte()
        assertNull(updater().found())
        files["/desktop.json"] = json
        files["/desktop.json.sig"] = ByteArray(64)
        assertNull(updater().found())
        files["/desktop.json.sig"] = ByteArray(0)
        assertNull(updater().found())
        // Another key.
        files["/desktop.json.sig"] = Signature.getInstance("Ed25519").run {
            initSign(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().private)
            update(json)
            sign()
        }
        assertNull(updater().found())
        files.remove("/desktop.json.sig")
        assertNull(updater().found())
        files["/desktop.json.sig"] = signed(json)
        assertNotNull(updater().found())
    }

    @Test
    fun `a name that is a path, or not of this version, is no update`() {
        for (name in listOf("../setup.exe", "C:\\\\setup.exe", "https://example.com/setup.exe", "a/${name("0.8.0")}", name("0.7.9"), "")) {
            publish(name = name)
            assertNull(updater().found(), name)
        }
    }

    @Test
    fun `a file that is not what was signed is not started`() {
        publish(sha = sha(ByteArray(3)))
        assertEquals(Updater.NOT_FETCHED, updater().installed()?.error)
        publish(size = setup.size + 1)
        assertEquals(Updater.NOT_FETCHED, updater().installed()?.error)
        publish(size = setup.size - 1)
        assertEquals(Updater.NOT_FETCHED, updater().installed()?.error)
        assertEquals(0, started.size)
        assertEquals(0, quits)
        assertEquals(emptyList(), own.list().orEmpty().filter { it.endsWith(".exe") })
    }

    @Test
    fun `a file that is changed after it was fetched is not started`() {
        publish()
        val changing = object : Installation by installation {
            override fun prepare(file: File, folder: File) = file.appendText("x")
        }
        assertEquals(Updater.NOT_INSTALLED, updater(by = changing).installed()?.error)
        assertEquals(0, started.size)
        assertFalse(own.resolve("installing").exists())
    }

    @Test
    fun `a download that breaks off can be tried again`() {
        publish()
        files["/${name("0.8.0")}"] = setup.copyOf(100_000)
        breaksOff = true
        val updater = updater()
        updater.look()
        assertEquals(Updater.NOT_FETCHED, updater.installed()?.error)
        breaksOff = false
        files["/${name("0.8.0")}"] = setup
        assertNull(updater.installed()?.error)
        assertEquals(1, started.size)
    }

    @Test
    fun `what is there already is not fetched again`() {
        publish()
        fails = true
        val updater = updater()
        updater.look()
        assertEquals(Updater.NOT_INSTALLED, updater.installed()?.error)
        fails = false
        // Also after a new start.
        val next = updater()
        next.cleanUp()
        next.installed()
        assertEquals(1, asked.count { it.endsWith(".exe") })
        assertEquals(1, started.size)
    }

    @Test
    fun `no server, no file and too much of it are nothing to speak of`() {
        assertNull(updater().found())
        assertNull(updater(at = "https://localhost:1/").found())
        publish()
        files["/desktop.json"] = files.getValue("/desktop.json") + ByteArray(Release.MAX_BYTES) { ' '.code.toByte() }
        files["/desktop.json.sig"] = signed(files.getValue("/desktop.json"))
        assertNull(updater().found())
    }

    @Test
    fun `nothing comes without https, also not where the server sends on to`() {
        publish()
        val open = serve(HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0))
        try {
            val plain = "http://localhost:${open.address.port}/"
            assertNull(updater(at = plain).found())
            sendsOn["/desktop.json"] = plain + "other.json"
            files["/other.json"] = files.getValue("/desktop.json")
            assertNull(updater().found())
            assertFalse("/other.json" in asked)
            // From one https address to another, as from the release to where its files lie.
            sendsOn["/desktop.json"] = address + "other.json"
            assertNotNull(updater().found())
        } finally {
            open.stop(0)
        }
    }

    @Test
    fun `an update that did not work is said at the next start, and what one has left goes`() {
        own.mkdirs()
        own.resolve("installing").writeText("0.8.0")
        own.resolve(name("0.8.0")).writeText("x")
        own.resolve(name("0.7.5")).writeText("x")
        own.resolve("setup.log").writeText("x")
        val old = updater()
        old.cleanUp()
        assertEquals(UpdateOffer("0.8.0", error = Updater.NOT_INSTALLED), old.offer.value)
        assertEquals(listOf(name("0.8.0")), own.list()!!.toList())
        own.resolve("installing").writeText("0.8.0")
        val new = updater("0.8.0")
        new.cleanUp()
        assertNull(new.offer.value)
        assertEquals(emptyList(), own.list()!!.toList())
    }

    /** The list as packaging/update.py writes it. The versions that know nothing of Linux read it the same way. */
    @Test
    fun `each system finds its own file in the list`() {
        val names = mapOf("windows-x64" to name("0.9.0"), "mac-arm64" to "StreamDL-0.9.0-macos-arm64.dmg", "mac-x64" to "StreamDL-0.9.0-macos-x64.dmg", "linux-x64" to "StreamDL-0.9.0-linux-x64.deb")
        val parts = names.entries.withIndex().map { (i, one) -> "  \"${one.key}\": {\n    \"name\": \"${one.value}\",\n    \"size\": ${i + 1},\n    \"sha256\": \"${"$i".repeat(64)}\"\n  }" }
        val json = "{\n  \"version\": \"0.9.0\",\n${parts.joinToString(",\n")}\n}\n".encodeToByteArray()
        for ((i, system) in names.keys.withIndex()) {
            val release = assertNotNull(Release.read(json, signed(json), key, system))
            assertEquals(listOf("0.9.0", names[system], i + 1L), listOf(release.version, release.name, release.size))
        }
    }

    @Test
    fun `a copy that cannot be replaced shows the page of the new version`() {
        publish()
        val updater = updater(by = null)
        assertEquals(UpdateOffer("0.8.0", page = Updater.PAGE), updater.found())
        updater.install()
        assertEquals(0, quits)
    }

    @Test
    fun `the program, its system and its folder`() {
        assertEquals("windows-x64", Updater.system("Windows 11", "amd64"))
        assertEquals("mac-arm64", Updater.system("Mac OS X", "aarch64"))
        assertEquals("mac-x64", Updater.system("Mac OS X", "x86_64"))
        assertEquals("linux-x64", Updater.system("Linux", "amd64"))
        assertNull(Updater.system("Linux", "aarch64"))
        val program = folder.resolve("StreamDL/StreamDL.exe")
        program.parentFile.resolve("app").mkdirs()
        // (From the zip: no uninstaller.)
        assertNull(WindowsInstallation.of(program))
        program.resolveSibling("unins000.exe").writeText("")
        program.resolveSibling("app/files.txt").writeText("")
        assertTrue("/reopen=${program.path}" in WindowsInstallation.of(program)!!.command(folder.resolve("x"), folder))
    }

    @Volatile
    private var breaksOff = false

    private fun <T : HttpServer> serve(server: T): T = server.apply {
        createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                asked += path
                val to = sendsOn[path]
                val body = files[path]
                when {
                    to != null -> {
                        exchange.responseHeaders["Location"] = to
                        exchange.sendResponseHeaders(302, -1)
                    }
                    body == null -> exchange.sendResponseHeaders(404, -1)
                    else -> {
                        val more = if (breaksOff && path.endsWith(".exe")) 200_000 else 0
                        exchange.sendResponseHeaders(200, body.size.toLong() + more)
                        exchange.responseBody.write(body)
                    }
                }
            }
        }
        start()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private fun certificate(): Pair<SSLContext, X509TrustManager> {
        val file = folder.resolve("certificate.p12")
        val command = listOf(
            System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=localhost",
            "-ext", "san=dns:localhost", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", "password",
        )
        assertEquals(0, ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor())
        val store = KeyStore.getInstance(file, "password".toCharArray())
        val mine = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "password".toCharArray()) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers
        return SSLContext.getInstance("TLS").apply { init(mine.keyManagers, trust, null) } to trust.filterIsInstance<X509TrustManager>().first()
    }
}
