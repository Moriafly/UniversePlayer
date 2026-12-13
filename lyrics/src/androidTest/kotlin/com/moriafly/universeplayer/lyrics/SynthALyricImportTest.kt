package com.moriafly.universeplayer.lyrics

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SynthALyricImportTest {
    @Test fun authoredNativeProjectNotesReachTheLyricDecoder() {
        for ((name, fixture) in fixtures) {
            val bytes = Base64.getDecoder().decode(fixture)
            val source = requireNotNull(decodeLyricFile(bytes, name)) { name }
            val lines = parseLyrics(source)
            val first = lines.first()
            assertEquals(name, if (name.endsWith(".svp")) 250L else 500L, first.timeMillis)
            assertTrue(name, first.text.contains("moon", ignoreCase = true) || first.text == "月光")
            assertTrue(name, first.words.isNotEmpty())
            if (name.endsWith(".svp")) {
                assertTrue(lines.any { it.timeMillis == 1500L && it.text.contains("group") })
                assertEquals(1000L, first.endMillis)
            }
        }
    }

    @Test fun signaturesAndSchemaAreRequired() {
        val arbitrary = """{"tracks":[{"notes":[{"text":"A note is not a verified format","onset":0}]}]}""".toByteArray()
        for (suffix in listOf("ds", "dspx", "dv", "sk", "mtp", "nn", "ppsf", "s5p", "svp", "svip3", "gj")) {
            assertNull(suffix, decodeLyricFile(arbitrary, "fake.$suffix"))
        }
        val dv = Base64.getDecoder().decode(fixtures.getValue("moon.dv"))
        assertNull(decodeLyricFile(dv.copyOf(dv.size - 1), "bad.dv"))
        val protobuf = Base64.getDecoder().decode(fixtures.getValue("moon.svip3"))
        assertNull(decodeLyricFile(protobuf.copyOf(protobuf.size - 4), "bad.svip3"))
    }

    // Self-authored native layouts, with real Zstandard/ZIP encodings where required;
    // every fixture is compact and has an independently calculable first vocal onset.
    private val fixtures = mapOf(
        "moon.ds" to "W3sidGV4dCI6ICJNb29uIGxpZ2h0IiwgInBoX3NlcSI6ICJtIHV3IG4gbCBheSB0IiwgIm5vdGVfc2VxIjogIkM0IEQ0IEU0IiwgIm5vdGVfZH" +
            "VyIjogIjAuMjAgMC4zMCAwLjEwIiwgIm5vdGVfc2x1ciI6ICIwIDAgMSIsICJvZmZzZXQiOiAiMC41IiwgImlucHV0X3R5cGUiOiAicGhvbmVt" +
            "ZSJ9XQ==",
        "moon.dspx" to "eyJ2ZXJzaW9uIjogIjEuMC4wIiwgImNvbnRlbnQiOiB7InRpbWVsaW5lIjogeyJ0ZW1wb3MiOiBbeyJwb3MiOiAwLCAidmFsdWUiOiAxMjB9XX" +
            "0sICJ0cmFja3MiOiBbeyJuYW1lIjogIlZvaWNlIiwgImNsaXBzIjogW3sidHlwZSI6ICJzaW5naW5nIiwgInRpbWUiOiB7ImNsaXBTdGFydCI6" +
            "IDEyMCwgImNsaXBMZW4iOiA5NjAsICJwb3MiOiA0ODAsICJsZW5ndGgiOiA4NDB9LCAibm90ZXMiOiBbeyJwb3MiOiAxMjAsICJsZW5ndGgiOi" +
            "AyNDAsICJrZXlOdW0iOiA2MCwgImx5cmljIjogIk1vb24gRFNQWCJ9XX1dfV19fQ==",
        "packed.dspx" to "KLUv/WQnAFUGAGJKIiBQaasDhC5CQbMrhFI+waT1UDciMcQm0L+Poq0kmZlZTzGmmGKKRzA4CCQ7R/BEX/saluhNUdBoIkG0HZ/EkOgJrbAyQw" +
            "IQoAPI8VQfFF6Fl1maXpbpWnfwpvgQkVjq9dOIKR7kUDC1eBrnEJHojFuaKi/Ttn2Y6M3a7NbT+CmcwvFEZ7fM08VhGQBTkCMzoNISRgxgZUcK" +
            "JtIrIMFMmAnceoE1EVQMnHhBSgPcOJCDgaDMgDZ+3ACxlJ9RBBVqqMBZhhcMswycDbuc",
        "moon.dv" to "U0hBUlBLRVkFAAAAzwAAAAwAAAABAAAAAAAAAOAuAAAQAAAAAQAAAAAAAAAEAAAABAAAAAEAAAAAAAAABQAAAHZvaWNlAAAAAAAAAAAAAIwAAA" +
            "ABAAAAgAcAAMADAAAEAAAAcGFydAUAAAB2b2ljZVMAAAABAAAA4AEAAPAAAAA8AAAAAAAAAAQAAABtb29uDgAAAE1vb24gRGVlcFZvY2FsABgA" +
            "AAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAA==",
        "moon.sk" to "U0hBUlBLRVkFAAAAzwAAAAwAAAABAAAAAAAAAOAuAAAQAAAAAQAAAAAAAAAEAAAABAAAAAEAAAAAAAAABQAAAHZvaWNlAAAAAAAAAAAAAIwAAA" +
            "ABAAAAgAcAAMADAAAEAAAAcGFydAUAAAB2b2ljZVMAAAABAAAA4AEAAPAAAAA8AAAAAAAAAAQAAABtb29uDgAAAE1vb24gRGVlcFZvY2FsABgA" +
            "AAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAA==",
        "moon.gj" to "eyJnamdqVmVyc2lvbiI6IDIsICJQcm9qZWN0U2V0dGluZyI6IHsiRGVub21pbmF0b3IiOiA0fSwgIlRlbXBvTWFwIjogeyJUaWNrc1BlclF1YX" +
            "J0ZXJOb3RlIjogNDgwLCAiVGVtcG9zIjogW3siVGltZSI6IDAsICJNaWNyb3NlY29uZHNQZXJRdWFydGVyTm90ZSI6IDUwMDAwMH1dLCAiVGlt" +
            "ZVNpZ25hdHVyZSI6IFt7IlRpbWUiOiAwLCAiTnVtZXJhdG9yIjogNCwgIkRlbm9taW5hdG9yIjogNH1dfSwgIlRyYWNrcyI6IFt7Ik5hbWUiOi" +
            "AiVm9pY2UiLCAiQmVhdEl0ZW1zIjogW3siSUQiOiAwLCAiTHlyaWMiOiAiTW9vbiBHSiIsICJQaW55aW4iOiAibW9vbiIsICJTdGFydFRpY2si" +
            "OiAyNDAwLCAiRHVyYXRpb24iOiAyNDAsICJUcmFjayI6IDYwfV19XX0=",
        "moon.mtp" to "ZQAAAAoBAAAACgAAAADgLgAACgEAAAAKAAAAAAQAAAAEAAAACgEAAAAKAgAAAAEAAAAKAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAK8AAAAMADAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "CgEAAAAK8AAAAPAAAABIAAAACGdJUQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAACgAAAAAKAAAAAAoAAAAACgAAAAAKAAAAAAoAAAAACgAAAAAKAAAAAAo=",
        "moon.nn" to "MTIwLjAwIDQgNCAxIDE5IDAgMCAwIDAgMAoyCiBtb29uIG1vb24gOCA0IDYwIDAgNTAgMCAwIDAgMCAxLDUwIDEsNTAgMQogbGlnaHQgbGlnaH" +
            "QgMTIgNCA2MiAwIDUwIDAgMCAwIDAgMSw1MCAxLDUwIDEK",
        "moon.ppsf" to "UEsDBBQAAAAIAB0Ojl0Yvwm0qgAAACMBAAAJAAAAcHBzZi5qc29uhU/RCsIwDPyV0WeRbQ4R/0HwXaR0NdNpl9Y2HcjYv9t0+LAn05e7S3q5TM" +
            "K50IljMWUgR/CJiN22FptCOG+foCm3CQZnM9IWA2tVXXKluRhABnhHQA2p0SkTYE76bTSSvNKvJF4mASMghQU7y6A58HcDeKdHonWT6cf3mlOc" +
            "rMXi3KsUg9OgJZAYhzZn3PMooGoNryQfeePPd+ValSvXIRL8s1suuKY3z19QSwECFAMUAAAACAAdDo5dGL8JtKoAAAAjAQAACQAAAAAAAAAAAA" +
            "AAgAEAAAAAcHBzZi5qc29uUEsFBgAAAAABAAEANwAAANEAAAAAAA==",
        "moon.s5p" to "eyJ2ZXJzaW9uIjogNywgInRlbXBvIjogW3sicG9zaXRpb24iOiAwLCAiYmVhdFBlck1pbnV0ZSI6IDEyMH1dLCAidHJhY2tzIjogW3sibmFtZS" +
            "I6ICJWb2ljZSIsICJub3RlcyI6IFt7Im9uc2V0IjogNzA1NjAwMDAwLCAiZHVyYXRpb24iOiAzNTI4MDAwMDAsICJwaXRjaCI6IDYwLCAibHly" +
            "aWMiOiAiTW9vbiBTNVAifV19XX0=",
        "moon.svp" to "eyJ2ZXJzaW9uIjogMTAwLCAidGltZSI6IHsidGVtcG8iOiBbeyJwb3NpdGlvbiI6IDAsICJicG0iOiAxMjB9LCB7InBvc2l0aW9uIjogNzA1Nj" +
            "AwMDAwLCAiYnBtIjogNjB9XX0sICJsaWJyYXJ5IjogW3sidXVpZCI6ICJyZWYiLCAibm90ZXMiOiBbeyJvbnNldCI6IDAsICJkdXJhdGlvbiI6" +
            "IDM1MjgwMDAwMCwgInBpdGNoIjogNjAsICJseXJpY3MiOiAiTW9vbiBTVlAgZ3JvdXAifV19XSwgInRyYWNrcyI6IFt7Im1haW5Hcm91cCI6IH" +
            "sibm90ZXMiOiBbeyJvbnNldCI6IDM1MjgwMDAwMCwgImR1cmF0aW9uIjogNzA1NjAwMDAwLCAicGl0Y2giOiA2MCwgImx5cmljcyI6ICJNb29u" +
            "IFNWUCJ9XX0sICJtYWluUmVmIjoge30sICJncm91cHMiOiBbeyJncm91cElEIjogInJlZiIsICJibGlja09mZnNldCI6IDE0MTEyMDAwMDB9XX" +
            "1dfQ==",
        "moon.svip3" to "IgMQ4F0yVwoudHlwZS5nb29nbGVhcGlzLmNvbS94c3R1ZGlvLnByb3RvLlNpbmdpbmdUcmFjaxIlOAJCIRACGPABIOADMOADQhQI8AEQ8AEYPC" +
            "IKTW9vbiBTVklQMw==",
    )
}
