package com.moriafly.universeplayer.data.library

import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalPlaylistFilesTest {
    @Test
    fun m3uReadsUnicodeLocationsInOrderAndIgnoresMetadataLines() {
        val input = "\uFEFF#EXTM3U\r\n#PLAYLIST:夜间歌单\r\n#EXTINF:3,第一首\r\n../目录 A/夜.wav\r\n" +
            "\r\n# Comment\r\n./#开始.wav\r\nfile:///sdcard/Music/Caf%C3%A9.wav\r\n"
        assertEquals(
            M3u("夜间歌单", listOf("../目录 A/夜.wav", "./#开始.wav", "file:///sdcard/Music/Caf%C3%A9.wav").map { M3uEntry(it) }),
            M3u.parse(input.lineSequence()),
        )
        assertThrows(IllegalStateException::class.java) {
            M3u.parse(sequenceOf("#EXTM3U", "#EXT-X-MEDIA-SEQUENCE:0", "segment0001.ts"))
        }
    }

    @Test
    fun sharedStorageResolvesRelativeAndFileUrisToTheSameExactLocation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val paths = SharedPlaylistPaths(context)
        val base = StoragePath(MediaStore.VOLUME_EXTERNAL_PRIMARY, Paths.get("Music/Playlists"))
        val first = paths.resolve("../Recorded/夜.wav", base)
        val encoded = paths.resolve("file:///sdcard/Music/Recorded/%E5%A4%9C.wav", base)
        assertEquals(StoragePath(MediaStore.VOLUME_EXTERNAL_PRIMARY, Paths.get("Music/Recorded/夜.wav")), first)
        assertEquals(first, encoded)
        assertEquals(first, paths.resolve("..\\Recorded\\夜.wav", base))
        assertNull(paths.resolve("../../../Other/夜.wav", base))
        assertNull(paths.resolve("https://example.com/夜.wav", base))
        assertNull(paths.resolve("file://otherserver/Music/夜.wav", base))
        assertNull(paths.resolve("C:\\Music\\夜.wav", base))

        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music/Playlists/#夜.wav")
        assertEquals("./#夜.wav", paths.exportLocation(uri, base))
    }
}
