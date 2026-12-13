package com.moriafly.universeplayer.lyrics

import org.junit.Test

class EditorProjectLyricImportTest {
    @Test fun readsNativeEditorTextWithoutOpeningProjectReferences() {
        val fcp = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE fcpxml>
            <fcpxml version="1.11"><library><event><project><sequence tcStart="3600s"><spine>
              <asset-clip offset="3605s" start="20s" duration="20s">
                <caption offset="41/2s" duration="3/2s"><text><text-style>你好</text-style><text-style>World</text-style></text></caption>
                <title offset="21s" duration="1s"><text><text-style>Ignore title because captions exist</text-style></text></title>
              </asset-clip>
            </spine></sequence></project></event></library></fcpxml>
        """.trimIndent()
        val expected = listOf(LyricLine(5500, "你好World", endMillis = 7000))
        check(readFcpxmlLyrics(fcp) == expected) { readFcpxmlLyrics(fcp) }
        check(decodeEditorProjectLyricSource(fcp.toByteArray(), ".fcpxml")?.contains("5500ms") == true)
        check(readFcpxmlLyrics(fcp.replace("<!DOCTYPE fcpxml>", "<!DOCTYPE fcpxml SYSTEM 'file:///skip'>")).isEmpty())
        val godot = """
            [gd_scene load_steps=2 format=3]
            [ext_resource type="Script" path="res://evil.gd" id="1"]
            [node name="Label" type="Label"]
            script = ExtResource("1")
            text = "第一行\nsecond"
            [node name="Data" type="Node"]
            text = "not visible"
            [node name="Label3D" type="Label3D"]
            text = "第三行"
        """.trimIndent()
        check(decodeEditorProjectLyricSource(godot.toByteArray(), "tscn") == "第一行\nsecond\n第三行")
        val tres = """
            ; exporter comment
            [gd_resource type="TextMesh" format=3]
            [resource]
            text = "字形"
        """.trimIndent()
        check(decodeEditorProjectLyricSource(tres.toByteArray(), "tres") == "字形")
        val unity = """
            %YAML 1.1
            %TAG !u! tag:unity3d.com,2011:
            --- !u!114 &12
            MonoBehaviour:
              m_Script: {fileID: 11500000, guid: f4688fdb7df04437aeb418b961361dc5, type: 3}
              m_text: "\u4F60\u597D"
            --- !u!114 &13
            MonoBehaviour:
              m_Script: {fileID: 11500000, guid: 000000007df04437aeb418b961361dc5, type: 3}
              m_text: "not visible"
            --- !u!102 &14
            TextMesh:
              m_Text: |-
                first
                second
        """.trimIndent()
        check(decodeEditorProjectLyricSource(unity.toByteArray(), "unity") == "你好\nfirst\nsecond")
        check(decodeEditorProjectLyricSource(unity.toByteArray(), "uasset") == null)
    }
}
