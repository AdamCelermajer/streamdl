package dev.streamdl.app.desktop.update

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.io.File
import java.util.Base64

/** The newest version as its maker describes it, for one system. Its values come from a file with the maker's signature. */
internal class Release private constructor(val version: String, val name: String, val size: Long, private val sha256: String) {
    /** [file] is exactly what was signed for. */
    fun isRight(file: File): Boolean = file.isFile && file.length() == size && sha256 == file.sha256()

    companion object {
        const val MAX_BYTES = 64 * 1024
        const val MAX_SIGNATURE = 64
        private const val MAX_FILE = 1L shl 30

        /**
         * Reads desktop.json (packaging/update.py). Nothing of [json] is looked at before its [signature] was found to be made
         * with the other half of [key]. Throws when anything about it is not as it should be; null: it has nothing for [system].
         */
        fun read(json: ByteArray, signature: ByteArray, key: String, system: String): Release? {
            check(isSigned(json, signature, key)) { "not signed" }
            val text = json.decodeToString()
            val version = checkNotNull(Regex("\"version\"\\s*:\\s*\"(${Version.FORM})\"").find(text)) { "no version" }.groupValues[1]
            val part = Regex("\"${Regex.escape(system)}\"\\s*:\\s*\\{([^{}]*)\\}").find(text)?.groupValues?.get(1) ?: return null
            fun value(name: String, form: String) = checkNotNull(Regex("\"$name\"\\s*:\\s*$form").find(part)) { "no $name" }.groupValues[1]
            val name = value("name", "\"([^\"]*)\"")
            // The one name it can have: it is no path, and the version is in it.
            check(name == nameOf(version, system)) { "wrong name" }
            val size = value("size", "(\\d{1,12})").toLong()
            check(size in 1..MAX_FILE) { "wrong size" }
            return Release(version, name, size, value("sha256", "\"([0-9a-f]{64})\""))
        }

        /** As packaging/pack.py calls it. */
        fun nameOf(version: String, system: String): String = when (system) {
            WINDOWS -> "StreamDL-$version-windows-x64-setup.exe"
            LINUX -> "StreamDL-$version-linux-x64.deb"
            else -> "StreamDL-$version-${system.replace("mac-", "macos-")}.dmg"
        }

        const val WINDOWS = "windows-x64"

        /** (One file for all of them: the app takes only its own folder out of the package.) */
        const val LINUX = "linux-x64"

        private fun isSigned(bytes: ByteArray, signature: ByteArray, key: String): Boolean {
            if (signature.size != MAX_SIGNATURE) return false
            val check = Signature.getInstance("Ed25519")
            check.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key))))
            check.update(bytes)
            return check.verify(signature)
        }
    }
}

internal object Version {
    const val FORM = "\\d{1,5}(?:\\.\\d{1,5}){1,3}"
    private val whole = Regex(FORM)

    /** [a] is a higher version than [b]: 0.10 is higher than 0.9. False when one of them is none. */
    fun isHigher(a: String, b: String): Boolean {
        if (!whole.matches(a) || !whole.matches(b)) return false
        val (x, y) = listOf(a, b).map { it.split('.').map(String::toInt) }
        for (i in 0 until maxOf(x.size, y.size)) {
            val difference = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (difference != 0) return difference > 0
        }
        return false
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHexString()
}
