package dev.streamdl.app.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PathsTest {
    @Test
    fun filesOfEverySystemAreToldFromAddresses() {
        for (path in listOf("/data/Movies/a.mkv", "C:\\Users\\me\\a b.mkv", "d:/Videos/a.mkv", "\\\\nas\\Videos\\a.mkv")) {
            assertTrue(isPath(path), path)
            assertTrue(isDownloadedFile(path), path)
        }
        for (address in listOf("", "https://example.org/a.mkv", "http://127.0.0.1:1/x", "C:", "c:a.mkv", "a.mkv", "magnet:?xt=urn:btih:1")) {
            assertFalse(isPath(address), address)
        }
        assertTrue(isDownloadedFile("content://documents/tree/1/document/2"))
        assertFalse(isPath("content://documents/tree/1/document/2"))
        assertFalse(isDownloadedFile("https://example.org/C:/a.mkv"))
    }
}
