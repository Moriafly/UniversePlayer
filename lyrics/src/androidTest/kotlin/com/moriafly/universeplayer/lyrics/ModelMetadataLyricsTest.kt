package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelMetadataLyricsTest {
    @Test
    fun objReturnsCommentsNotGeometryOrPaths() {
        val obj = """
            # Blender 4.3.2
            mtllib untrusted.mtl
            o Example
            # unrelated header
            # 歌词：
            # 第一行
            # [00:03.12]第二行
            v 0 0 0
            v 1 0 0
            v 0 1 0
            f 1 2 3
        """.trimIndent()
        assertEquals("第一行\n[00:03.12]第二行", decodeLyricFile(obj.toByteArray(), "art.OBJ"))
        assertEquals("Plain mesh note", decodeLyricFile("# Plain mesh note\nv 0 0 0\n".toByteArray(), "art.obj"))
        assertNull(decodeLyricFile("# Blender 4.3.2\nv 0 0 0\n".toByteArray(), "art.obj"))
    }

    @Test
    fun gltfReturnsRecognizedMetadataOnlyAndPreservesExplicitTiming() {
        val gltf = """
            {"asset":{"version":"2.0","generator":"Not a lyric","extras":{"lyrics":"天亮了"}},
             "scene":0,"scenes":[{"nodes":[0]}],
             "nodes":[{"name":"Not a lyric","extras":{"other":"Ignored",
                 "lyricLines":[{"timeMs":207000,"text":"Still here"},
                               {"startMs":0.5,"text":"Don't guess timing"}]}}],
             "buffers":[{"uri":"file:///tmp/do-not-open","byteLength":12}]}
        """.trimIndent()
        assertEquals("天亮了\n[03:27.000]Still here\nDon't guess timing", decodeLyricFile(gltf.toByteArray(), "art.gltf"))
        assertNull(decodeLyricFile("""{"asset":{"version":"2.0"},"nodes":[{"name":"Not a lyric"}]}""".toByteArray(), "art.gltf"))
        assertNull(decodeLyricFile("""{"extras":{"lyrics":"Not glTF"}}""".toByteArray(), "art.gltf"))
        assertNull(decodeLyricFile(("[".repeat(80) + "]".repeat(80)).toByteArray(), "art.gltf"))
    }
}
