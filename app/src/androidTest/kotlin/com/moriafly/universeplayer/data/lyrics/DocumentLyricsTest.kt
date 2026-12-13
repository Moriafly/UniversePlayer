package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentLyricsTest {
    @Test fun markdownTitleAndVisibleLyricsOnly() {
        val source = """
            # 夜幕 #

            *First* [line](https://example.org/a)
            > Second &amp; third<br>Fourth
            ~~~sh
            echo hidden
            ~~~
            <!-- private comment -->
            <script>hidden()</script>
        """.trimIndent()
        assertEquals("[ti:夜幕]\nFirst line\nSecond & third\nFourth", decodeDocumentLyrics(source, "md"))
        assertEquals("[ti:My song]\nI sing", decodeDocumentLyrics("My song\n=======\nI sing", "md"))
    }

    @Test fun restructuredTextTitleAndDirectives() {
        val source = """
            Lyrical
            =======
            First *line*
            .. include:: private.rst

            .. code-block:: python

               hidden()

            A `link <https://example.org/>`_ in a line
        """.trimIndent()
        assertEquals("[ti:Lyrical]\nFirst line\nA link in a line", decodeDocumentLyrics(source, "rst"))
    }

    @Test fun asciidocTitleLinksAttributesAndListing() {
        val source = """
            = Morning
            :toc:

            *First* &amp; https://example.org[second] +
            Third
            include::private.adoc[]
            [source,shell]
            ----
            echo hidden
            ----
        """.trimIndent()
        assertEquals("[ti:Morning]\nFirst & second\nThird", decodeDocumentLyrics(source, "adoc"))
    }

    @Test fun latexTitleAndVerseButNoCommandExecution() {
        val source = """
            \documentclass{article}
            \title{Rain \& Sun}
            \begin{document}
            \maketitle
            \begin{verse}
            First \emph{line}\\
            \input{private.tex}
            \write18{echo hidden}
            \begin{verbatim}
            Hidden raw text
            \end{verbatim}
            The \href{https://example.org}{last} line % comment
            \end{verse}
            \end{document}
            Outside the document
        """.trimIndent()
        val lyrics = decodeDocumentLyrics(source, "tex")
        assertEquals(listOf("[ti:Rain & Sun]", "First line", "The last line"), lyrics?.lineSequence()?.filter { it.isNotBlank() }?.toList())
    }

    @Test fun rejectsInputWithoutLyricBodyAndBoundedInput() {
        assertNull(decodeDocumentLyrics("# Title only", "md"))
        assertNull(decodeDocumentLyrics("\\input{secret.tex}", "tex"))
        assertNull(decodeDocumentLyrics("x".repeat(8200), "md"))
        assertNull(decodeDocumentLyrics("a\u0000b", "adoc"))
    }
}

private fun decodeDocumentLyrics(source: String, extension: String): String? =
    decodeLyricFile(source.encodeToByteArray(), "lyrics.$extension")
