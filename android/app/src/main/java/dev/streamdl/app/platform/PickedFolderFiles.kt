package dev.streamdl.app.platform

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import dev.streamdl.app.bridge.PickedFile
import dev.streamdl.app.bridge.PickedFolders
import dev.streamdl.app.bridge.PickedSpace
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * The core's hands in a folder the user picked (Storage Access Framework). Only for folders of the
 * device's shared storage and its cards: there a document's id is its path ("primary:Films/a.mkv"),
 * and the core makes the addresses of what is in a folder from that.
 */
internal class PickedFolderFiles(private val context: Context) : PickedFolders {
    private val resolver get() = context.contentResolver

    /** What does not work is null: the card is out, the permission was taken back, the disk is full. */
    private inline fun <T> tried(what: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        // (The message can name the file.)
        Log.w("StreamDL", "download folder: $what failed (${e.javaClass.simpleName})")
        null
    }

    override fun list(folder: String): List<PickedFile> = tried("list") {
        val at = Uri.parse(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(at, DocumentsContract.getDocumentId(at))
        resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val isDir = c.getString(1) == Document.MIME_TYPE_DIR
                    add(PickedFile(name = c.getString(0) ?: continue, isDir = isDir, size = if (isDir || c.isNull(2)) 0 else c.getLong(2)))
                }
            }
        }
    }.orEmpty()

    override fun read(file: String, max: Int): ByteArray? {
        val at = Uri.parse(file)
        if (sizeOf(at) == null) return null
        return tried("read") {
            resolver.openInputStream(at)?.use { from ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) return@use out.toByteArray()
                    if (out.size() + n > max) return@use null
                    out.write(buffer, 0, n)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        }
    }

    override fun write(folder: String, name: String, bytes: ByteArray): Boolean = tried("write") {
        val at = child(folder, name)
        val to = if (sizeOf(at) != null) at else create(folder, name) ?: return@tried false
        resolver.openOutputStream(to, "wt")?.use { it.write(bytes) } != null
    } ?: false

    override fun makeFolder(folder: String, name: String): Boolean = tried("make a folder") {
        val at = child(folder, name)
        typeOf(at) == Document.MIME_TYPE_DIR ||
            DocumentsContract.createDocument(resolver, Uri.parse(folder), Document.MIME_TYPE_DIR, name) != null
    } ?: false

    override fun copyIn(from: String, folder: String, name: String): String? {
        var made: Uri? = null
        val whole = tried("copy") {
            val to = create(folder, name) ?: return@tried false
            made = to
            val out = resolver.openFileDescriptor(to, "w") ?: return@tried false
            out.use {
                FileOutputStream(it.fileDescriptor).use { file ->
                    (open(from) ?: return@tried false).use { video -> copy(video, file) }
                    file.fd.sync()
                }
            }
            true
        } ?: false
        if (!whole) made?.let { remove(it.toString()) }
        return if (whole) made?.toString() else null
    }

    override fun copyOut(file: String, to: String): Boolean = tried("copy") {
        (open(file) ?: return@tried false).use { video ->
            FileOutputStream(to).use { out ->
                copy(video, out)
                out.fd.sync()
            }
        }
        true
    } ?: false

    override fun remove(address: String): Boolean = tried("remove") { DocumentsContract.deleteDocument(resolver, Uri.parse(address)) } ?: false

    override fun space(folder: String): PickedSpace = tried("free space") {
        val stat = StatFs(volumeOf(DocumentsContract.getDocumentId(Uri.parse(folder))).path)
        PickedSpace(free = stat.availableBytes, total = stat.totalBytes)
    } ?: PickedSpace(0, 0)

    private fun open(from: String): InputStream? = if (from.startsWith("/")) FileInputStream(from) else resolver.openInputStream(Uri.parse(from))

    private fun copy(from: InputStream, to: OutputStream) {
        from.copyTo(to, 1024 * 1024)
    }

    // (No kind of file is named: the system would add an ending of its own to some.)
    private fun create(folder: String, name: String): Uri? = DocumentsContract.createDocument(resolver, Uri.parse(folder), "application/octet-stream", name)

    private fun child(folder: String, name: String): Uri {
        val at = Uri.parse(folder)
        val id = DocumentsContract.getDocumentId(at)
        return DocumentsContract.buildDocumentUriUsingTree(at, if (id.endsWith(":")) id + name else "$id/$name")
    }

    private fun typeOf(at: Uri): String? = one(at, Document.COLUMN_MIME_TYPE)

    private fun sizeOf(at: Uri): String? = one(at, Document.COLUMN_SIZE)

    /** Null: it is not there. */
    private fun one(at: Uri, column: String): String? = try {
        resolver.query(at, arrayOf(column), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) ?: "" else null }
    } catch (e: Exception) {
        null
    }

    companion object {
        const val PROVIDER = "com.android.externalstorage.documents"
        private const val PRIMARY = "primary"

        /** The top folder of the storage a document is on. */
        @Suppress("DEPRECATION")
        fun volumeOf(documentId: String): File =
            documentId.substringBefore(':').let { if (it == PRIMARY) Environment.getExternalStorageDirectory() else File("/storage/$it") }

        /** "Download/StreamDL"; "SD card/Films". */
        fun nameOf(documentId: String): String {
            val path = documentId.substringAfter(':')
            return if (documentId.substringBefore(':') == PRIMARY) path.ifEmpty { "Internal storage" } else listOf("SD card", path).filter { it.isNotEmpty() }.joinToString("/")
        }
    }
}
