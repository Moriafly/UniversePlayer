package com.moriafly.universeplayer.lyrics

import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebBookLyricsTest {
    private fun check(extension: String, contents: ByteArray, expected: String?) {
        val file = File.createTempFile("lyric-book-test", ".$extension")
        try {
            file.writeBytes(contents)
            assertEquals(expected, decodeWebBookLyrics(file, extension))
        } finally {
            file.delete()
        }
    }

    @Test
    fun nativeBookAndWebFixtures() {
        // book.chm (authored fixture).
        check("chm", Base64.getDecoder().decode(
                "SVRTRgMAAABgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAYAAA" +
                "AAAAAABUAgAAAAAAALQCAAAAAAAASVRTUAEAAABUAAAAAAAAAAACAAACAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUE1HTN8BAAAAAAAA//////////8JL29uZS5odG1sAAA5AAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAA8aHRtbD48Ym9keT5GaXJzdCBpbiBoZWxwPGJyPlNlY29uZCBpbiBoZWxwPC9ib2R5PjwvaHRtbD4="
        ), "First in help\nSecond in help")
        // book.djvu (authored fixture).
        check("djvu", Base64.getDecoder().decode(
                "QVQmVEZPUk0AAAA4REpWVUlORk8AAAAKACAAIBgALAEWAVRYVGEAAAAaAAAXRGpWdSBmaXJzdAtEalZ1IHNlY29uZAo="
        ), "DjVu first\nDjVu second")
        // book.epub (authored fixture).
        check("epub", Base64.getDecoder().decode(
                "UEsDBBQAAAAAAO8Ejl1vYassFAAAABQAAAAIAAAAbWltZXR5cGVhcHBsaWNhdGlvbi9lcHViK3ppcFBLAwQUAAAAAADvBI5dfT4B" +
                "YbUAAAC1AAAAFgAAAE1FVEEtSU5GL2NvbnRhaW5lci54bWw8Y29udGFpbmVyIHhtbG5zPSJ1cm46b2FzaXM6bmFtZXM6dGM6b3Bl" +
                "bmRvY3VtZW50OnhtbG5zOmNvbnRhaW5lciI+PHJvb3RmaWxlcz48cm9vdGZpbGUgZnVsbC1wYXRoPSJPUFMvYm9vay5vcGYiIG1l" +
                "ZGlhLXR5cGU9ImFwcGxpY2F0aW9uL29lYnBzLXBhY2thZ2UreG1sIi8+PC9yb290ZmlsZXM+PC9jb250YWluZXI+UEsDBBQAAAAA" +
                "AO8Ejl2SRiMzBAEAAAQBAAAMAAAAT1BTL2Jvb2sub3BmPHBhY2thZ2UgeG1sbnM9Imh0dHA6Ly93d3cuaWRwZi5vcmcvMjAwNy9v" +
                "cGYiPjxtYW5pZmVzdD48aXRlbSBpZD0iYSIgaHJlZj0ieC54aHRtbCIgbWVkaWEtdHlwZT0iYXBwbGljYXRpb24veGh0bWwreG1s" +
                "Ii8+PGl0ZW0gaWQ9ImIiIGhyZWY9InkueGh0bWwiIG1lZGlhLXR5cGU9ImFwcGxpY2F0aW9uL3hodG1sK3htbCIvPjwvbWFuaWZl" +
                "c3Q+PHNwaW5lPjxpdGVtcmVmIGlkcmVmPSJiIi8+PGl0ZW1yZWYgaWRyZWY9ImEiLz48L3NwaW5lPjwvcGFja2FnZT5QSwMEFAAA" +
                "AAAA7wSOXb2m+nwyAAAAMgAAAAsAAABPUFMveC54aHRtbDxodG1sPjxib2R5PjxwPkZpcnN0IGluIG1hbmlmZXN0PC9wPjwvYm9k" +
                "eT48L2h0bWw+UEsDBBQAAAAAAO8Ejl3rwAzwLwAAAC8AAAALAAAAT1BTL3kueGh0bWw8aHRtbD48Ym9keT48cD5GaXJzdCBpbiBz" +
                "cGluZTwvcD48L2JvZHk+PC9odG1sPlBLAQIUAxQAAAAAAO8Ejl1vYassFAAAABQAAAAIAAAAAAAAAAAAAACAAQAAAABtaW1ldHlw" +
                "ZVBLAQIUAxQAAAAAAO8Ejl19PgFhtQAAALUAAAAWAAAAAAAAAAAAAACAAToAAABNRVRBLUlORi9jb250YWluZXIueG1sUEsBAhQD" +
                "FAAAAAAA7wSOXZJGIzMEAQAABAEAAAwAAAAAAAAAAAAAAIABIwEAAE9QUy9ib29rLm9wZlBLAQIUAxQAAAAAAO8Ejl29pvp8MgAA" +
                "ADIAAAALAAAAAAAAAAAAAACAAVECAABPUFMveC54aHRtbFBLAQIUAxQAAAAAAO8Ejl3rwAzwLwAAAC8AAAALAAAAAAAAAAAAAACA" +
                "AawCAABPUFMveS54aHRtbFBLBQYAAAAABQAFACYBAAAEAwAAAAA="
        ), "First in spine\nFirst in manifest")
        // book.fb2 (authored fixture).
        check("fb2", Base64.getDecoder().decode(
                "PEZpY3Rpb25Cb29rIHhtbG5zPSJodHRwOi8vd3d3LmdyaWJ1c2VyLnJ1L3htbC9maWN0aW9uYm9vay8yLjAiPjxkZXNjcmlwdGlv" +
                "bi8+PGJvZHk+PHNlY3Rpb24+PHBvZW0+PHN0YW56YT48dj5WZXJzZSBvbmU8L3Y+PHY+VmVyc2UgPGVtcGhhc2lzPnR3bzwvZW1w" +
                "aGFzaXM+PC92Pjwvc3RhbnphPjwvcG9lbT48L3NlY3Rpb24+PC9ib2R5Pjxib2R5IG5hbWU9Im5vdGVzIj48c2VjdGlvbj48cD5O" +
                "T1RFUzwvcD48L3NlY3Rpb24+PC9ib2R5PjwvRmljdGlvbkJvb2s+"
        ), "Verse one\nVerse two")
        // book.html (authored fixture).
        check("html", Base64.getDecoder().decode(
                "PGh0bWw+PGhlYWQ+PHRpdGxlPkhpZGRlbiB0aXRsZTwvdGl0bGU+PC9oZWFkPjxib2R5PjxwPkZpcnN0ICZhbXA7IHNlY29uZDwv" +
                "cD48c2NyaXB0Pk5PX1NDUklQVDwvc2NyaXB0PjxwPlRoaXJkPGJyPkZvdXJ0aDwvcD48L2JvZHk+PC9odG1sPg=="
        ), "First & second\nThird\nFourth")
        // book.mhtml (authored fixture).
        check("mhtml", Base64.getDecoder().decode(
                "TUlNRS1WZXJzaW9uOiAxLjANCkNvbnRlbnQtVHlwZTogbXVsdGlwYXJ0L3JlbGF0ZWQ7IGJvdW5kYXJ5PWJvdW5kOw0KIHN0YXJ0" +
                "PSI8cm9vdD4iDQoNCi0tYm91bmQNCkNvbnRlbnQtVHlwZTogdGV4dC9wbGFpbg0KQ29udGVudC1JRDogPG90aGVyPg0KDQpJR05P" +
                "UkUNCi0tYm91bmQNCkNvbnRlbnQtVHlwZTogdGV4dC9odG1sOyBjaGFyc2V0PVVURi04DQpDb250ZW50LUlEOiA8cm9vdD4NCkNv" +
                "bnRlbnQtVHJhbnNmZXItRW5jb2Rpbmc6IGJhc2U2NA0KDQpQR2gwYld3K1BHaGxZV1ErUEhScGRHeGxQa2hwWkdSbGJpQjBhWFJz" +
                "WlR3dmRHbDBiR1UrUEM5b1pXRmtQanhpYjJSNVBqeHdQa1pwY25OMElDWmhiWEE3SUhObFkyOXVaRHd2Y0Q0OGMyTnlhWEIwUGs1" +
                "UFgxTkRVa2xRVkR3dmMyTnlhWEIwUGp4d1BsUm9hWEprUEdKeVBrWnZkWEowYUR3dmNENDhMMkp2WkhrK1BDOW9kRzFzUGc9PQ0K" +
                "LS1ib3VuZC0tDQo="
        ), "First & second\nThird\nFourth")
        // book1.mobi (authored fixture).
        check("mobi", Base64.getDecoder().decode(
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQk9PS01PQkkAAAAAAAAA" +
                "AAACAAAAbgAAAAAAAAFiAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQAAAAAAiwABEAAAAAAATU9CSQAAAOQAAAACAAD96QAAABEAAAAG" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAPGh0bWw+PGhlYWQ+PHRpdGxlPkhp" +
                "ZGRlbiB0aXRsZTwvdGl0bGU+PC9oZWFkPjxib2R5PjxwPkZpcnN0ICZhbXA7IHNlY29uZDwvcD48c2NyaXB0Pk5PX1NDUklQVDwv" +
                "c2NyaXB0PjxwPlRoaXJkPGJyPkZvdXJ0aDwvcD48L2JvZHk+PC9odG1sPg=="
        ), "First & second\nThird\nFourth")
        // book2.mobi (authored fixture).
        check("mobi", Base64.getDecoder().decode(
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQk9PS01PQkkAAAAAAAAA" +
                "AAACAAAAbgAAAAAAAAFiAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAAAAiwABEAAAAAAATU9CSQAAAOQAAAACAAD96QAAABEAAAAG" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACDxodG1sPjxoCGVhZD48dGl0CGxl" +
                "PkhpZGRlCG4gdGl0bGU8CC90aXRsZT48CC9oZWFkPjxiCG9keT48cD5GCGlyc3QgJmFtCHA7IHNlY29uCGQ8L3A+PHNjCHJpcHQ+" +
                "Tk9fCFNDUklQVDwvCHNjcmlwdD48CHA+VGhpcmQ8CGJyPkZvdXJ0CGg8L3A+PC9iCG9keT48L2h0A21sPg=="
        ), "First & second\nThird\nFourth")
        // bookFMT_BINARY.webarchive (authored fixture).
        check("webarchive", Base64.getDecoder().decode(
                "YnBsaXN0MDDSAQIDCl8QD1dlYk1haW5SZXNvdXJjZV8QD1dlYlN1YnJlc291cmNlc9MEBQYHCAlfEA9XZWJSZXNvdXJjZURhdGFf" +
                "EBNXZWJSZXNvdXJjZU1JTUVUeXBlXxAbV2ViUmVzb3VyY2VUZXh0RW5jb2RpbmdOYW1lTxCLPGh0bWw+PGhlYWQ+PHRpdGxlPkhp" +
                "ZGRlbiB0aXRsZTwvdGl0bGU+PC9oZWFkPjxib2R5PjxwPkZpcnN0ICZhbXA7IHNlY29uZDwvcD48c2NyaXB0Pk5PX1NDUklQVDwv" +
                "c2NyaXB0PjxwPlRoaXJkPGJyPkZvdXJ0aDwvcD48L2JvZHk+PC9odG1sPll0ZXh0L2h0bWxVVVRGLTihC9EEDE8QEUVYVEVSTkFM" +
                "X1JFU09VUkNFAAgADQAfADEAOABKAGAAfgEMARYBHAEeASEAAAAAAAACAQAAAAAAAAANAAAAAAAAAAAAAAAAAAABNQ=="
        ), "First & second\nThird\nFourth")
        // bookFMT_XML.webarchive (authored fixture).
        check("webarchive", Base64.getDecoder().decode(
                "PD94bWwgdmVyc2lvbj0iMS4wIiBlbmNvZGluZz0iVVRGLTgiPz4KPCFET0NUWVBFIHBsaXN0IFBVQkxJQyAiLS8vQXBwbGUvL0RU" +
                "RCBQTElTVCAxLjAvL0VOIiAiaHR0cDovL3d3dy5hcHBsZS5jb20vRFREcy9Qcm9wZXJ0eUxpc3QtMS4wLmR0ZCI+CjxwbGlzdCB2" +
                "ZXJzaW9uPSIxLjAiPgo8ZGljdD4KCTxrZXk+V2ViTWFpblJlc291cmNlPC9rZXk+Cgk8ZGljdD4KCQk8a2V5PldlYlJlc291cmNl" +
                "RGF0YTwva2V5PgoJCTxkYXRhPgoJCVBHaDBiV3crUEdobFlXUStQSFJwZEd4bFBraHBaR1JsYmlCMGFYUnNaVHd2ZEdsMGJHVStQ" +
                "QzlvWldGawoJCVBqeGliMlI1UGp4d1BrWnBjbk4wSUNaaGJYQTdJSE5sWTI5dVpEd3ZjRDQ4YzJOeWFYQjBQazVQWDFORAoJCVVr" +
                "bFFWRHd2YzJOeWFYQjBQanh3UGxSb2FYSmtQR0p5UGtadmRYSjBhRHd2Y0Q0OEwySnZaSGsrUEM5bwoJCWRHMXNQZz09CgkJPC9k" +
                "YXRhPgoJCTxrZXk+V2ViUmVzb3VyY2VNSU1FVHlwZTwva2V5PgoJCTxzdHJpbmc+dGV4dC9odG1sPC9zdHJpbmc+CgkJPGtleT5X" +
                "ZWJSZXNvdXJjZVRleHRFbmNvZGluZ05hbWU8L2tleT4KCQk8c3RyaW5nPlVURi04PC9zdHJpbmc+Cgk8L2RpY3Q+Cgk8a2V5Pldl" +
                "YlN1YnJlc291cmNlczwva2V5PgoJPGFycmF5PgoJCTxkaWN0PgoJCQk8a2V5PldlYlJlc291cmNlRGF0YTwva2V5PgoJCQk8ZGF0" +
                "YT4KCQkJUlZoVVJWSk9RVXhmVWtWVFQxVlNRMFU9CgkJCTwvZGF0YT4KCQk8L2RpY3Q+Cgk8L2FycmF5Pgo8L2RpY3Q+CjwvcGxp" +
                "c3Q+Cg=="
        ), "First & second\nThird\nFourth")
    }

    @Test
    fun refusesExternalAndRelabeledInputs() {
        val doctyped = "<!DOCTYPE FictionBook SYSTEM \"file:///data/local/tmp/lyrics\">" +
            "<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\"><body><p>private</p></body></FictionBook>"
        check("fb2", doctyped.toByteArray(), null)
        check("mobi", "<html><body>not a Palm database</body></html>".toByteArray(), null)
        check("html", "just plain text".toByteArray(), null)
        assertNull(decodeWebBookLyrics(File("non-existent-book.epub"), "epub"))
    }
}
