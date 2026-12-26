package dev.streamdl.app.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadedFileTest {
    @Test
    fun aPathOnThisDeviceIsAFile() {
        for (path in listOf("/data/films/a.mkv", "C:\\Users\\me\\Videos\\a.mkv", "d:/films/a.mkv", "\\\\nas\\films\\a.mkv")) assertTrue(isDownloadedFile(path), path)
    }

    @Test
    fun anAddressIsNot() {
        for (address in listOf("https://a.example/a.mkv", "http://127.0.0.1:1/a", "c:a.mkv", "")) assertFalse(isDownloadedFile(address), address)
    }
}
