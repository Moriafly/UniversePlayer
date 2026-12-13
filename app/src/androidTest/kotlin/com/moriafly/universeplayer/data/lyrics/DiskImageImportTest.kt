package com.moriafly.universeplayer.data.lyrics

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiskImageImportTest {
    @Test
    fun importsLyricTextFromTenActualImageContainers() = runBlocking {
        withContext(Dispatchers.IO) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val work = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "disk-lyrics-test").toFile()
            val seen = mutableSetOf<String>()
            try {
                ZipInputStream(instrumentation.context.assets.open("lyric-disk-images.zip")).use { zip ->
                    while (true) {
                        val member = zip.nextEntry ?: break
                        val suffix = member.name.substringAfterLast('.')
                        check(suffix in extensions)
                        val image = File(work, "song.$suffix")
                        image.outputStream().use { zip.copyTo(it) }
                        val imported = readImportedLyrics(context, listOf(Uri.fromFile(image)))
                        assertTrue(suffix, imported != null && canSaveLyrics(imported.source))
                        assertTrue(suffix, seen.add(suffix))
                        image.delete()
                        zip.closeEntry()
                    }
                }
                assertEquals(extensions, seen)
            } finally {
                work.deleteRecursively()
            }
        }
    }

    companion object {
        // Fixtures generated from original test lyrics: pycdlib ISO, PyFatFS + QEMU disks,
        // QEMU-verified UDIF, wimlib-imagex LZX WIM and solid LZMS ESD.
        private val extensions = setOf("iso", "img", "vhd", "vhdx", "vmdk", "vdi", "qcow2", "dmg", "wim", "esd")
    }
}
