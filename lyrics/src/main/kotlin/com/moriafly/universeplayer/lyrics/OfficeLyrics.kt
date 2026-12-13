package com.moriafly.universeplayer.lyrics

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

private const val MAX_PACKAGE = 128L * 1024 * 1024
private const val MAX_MEMBERS = 8192
private const val MAX_XML = 8 * 1024 * 1024
private const val MAX_INDEX = 16 * 1024 * 1024
private const val MAX_VBA = 8 * 1024 * 1024
private const val MAX_OUTPUT = 1_048_576

/** Read only known parts. No images, style, attachments, ZIP extraction, external relationships, or macro execution. */
internal fun readOfficeLyrics(
    file: File,
    extension: String,
    readMacroLyrics: ((ByteArray) -> String?)? = null,
): String? {
    if (file.length() !in 1L..MAX_PACKAGE) return null
    return try {
        ZipFile(file).use { zip ->
            if (zip.size() > MAX_MEMBERS) return null
            when (extension.lowercase()) {
                "docx", "docm" -> {
                    val body = zip.officeMember("word/document.xml", MAX_XML)?.let { readOfficeXml(it, OfficeXmlKind.WORD) }
                    val vba = if (extension.equals("docm", true) && readMacroLyrics != null) {
                        zip.officeMember("word/vbaProject.bin", MAX_VBA)?.let(readMacroLyrics)
                    } else null
                    listOfNotNull(body, vba?.takeIf { it.isNotBlank() })
                        .distinct().joinToString("\n\n").takeIf { it.isNotBlank() && it.length <= MAX_OUTPUT }
                }
                "odt" -> zip.officeMember("content.xml", MAX_XML)?.let { readOfficeXml(it, OfficeXmlKind.ODF) }
                "pages" -> {
                    // New packages put the body object under Index/Document.iwa. Older IWA
                    // packages may put the same part in an inner Index.zip.
                    val prefix = pagesPackagePrefix(zip) ?: return null
                    val modern = zip.officeMember(prefix + "Index/Document.iwa", MAX_INDEX)
                        ?: zip.officeMember(prefix + "Index.zip", MAX_INDEX)?.let(::nestedPagesDocument)
                    if (modern != null) readPagesIwaLyrics(modern)
                    else zip.officeMember(prefix + "index.xml", MAX_XML)?.let { readOfficeXml(it, OfficeXmlKind.PAGES) }
                }
                else -> null
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: XmlPullParserException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

// Finder archives sometimes wrap the package in its one top-level .pages directory.
private fun pagesPackagePrefix(zip: ZipFile): String? {
    val documentMembers = setOf("Index/Document.iwa", "Index.zip", "index.xml")
    if (documentMembers.any { zip.getEntry(it) != null }) return ""
    val prefixes = mutableSetOf<String>()
    val entries = zip.entries()
    while (entries.hasMoreElements()) {
        val name = entries.nextElement().name
        val folder = name.substringBefore('/')
        if (folder.endsWith(".pages", true) && name.substringAfter('/', "") in documentMembers) {
            prefixes += "$folder/"
        }
    }
    return prefixes.singleOrNull()
}

private fun ZipFile.officeMember(name: String, maximum: Int): ByteArray? {
    val entry = getEntry(name) ?: return null
    if (entry.isDirectory || entry.size > maximum) return null
    return getInputStream(entry).use { it.officeBounded(maximum) }
}

private fun InputStream.officeBounded(maximum: Int): ByteArray? {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (n > maximum - result.size()) return null
        result.write(buffer, 0, n)
    }
    return result.toByteArray()
}

private fun nestedPagesDocument(bytes: ByteArray): ByteArray? {
    ZipInputStream(ByteArrayInputStream(bytes)).use { stream ->
        var total = 0
        val scratch = ByteArray(8192)
        repeat(MAX_MEMBERS) {
            val entry = stream.nextEntry ?: return null
            if (!entry.isDirectory && entry.name in setOf("Document.iwa", "Index/Document.iwa")) {
                return stream.officeBounded(MAX_INDEX - total)
            }
            while (true) {
                val n = stream.read(scratch)
                if (n < 0) break
                total += n
                if (total >= MAX_INDEX) return null
            }
        }
    }
    return null
}

private enum class OfficeXmlKind { WORD, ODF, PAGES }

private val wordNamespaces = setOf(
    "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
    "http://purl.oclc.org/ooxml/wordprocessingml/main",
)
private const val ODF_OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
private const val ODF_TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
private const val PAGES_TEXT = "http://developer.apple.com/namespaces/sf"

private fun readOfficeXml(bytes: ByteArray, kind: OfficeXmlKind): String? {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    // Some XmlPullParser implementations reject setting this already-disabled feature.
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    }
    parser.setInput(ByteArrayInputStream(bytes), null)
    val result = StringBuilder()
    var body = -1
    var paragraph = -1
    var paragraphStart = 0
    var run = -1
    var ignored = -1
    var inBodyText = kind != OfficeXmlKind.PAGES
    var events = 0
    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
        if (++events > 250_000 || parser.depth > 96 || result.length > MAX_OUTPUT) return null
        when (parser.eventType) {
            XmlPullParser.DOCDECL -> return null
            XmlPullParser.START_TAG -> {
                if (ignored < 0) {
                    val name = parser.name
                    val ns = parser.namespace
                    val depth = parser.depth
                    when (kind) {
                        OfficeXmlKind.WORD -> if (ns in wordNamespaces) {
                            when {
                                name == "body" && depth == 2 -> body = depth
                                body < 0 -> Unit
                                name in setOf("del", "moveFrom", "txbxContent") -> ignored = depth
                                name == "p" && paragraph < 0 -> paragraph = depth
                                paragraph >= 0 && name == "t" -> run = depth
                                paragraph >= 0 && name in setOf("br", "cr") -> result.append('\n')
                                paragraph >= 0 && name == "tab" -> result.append('\t')
                            }
                        }
                        OfficeXmlKind.ODF -> when {
                            ns == ODF_OFFICE && name == "text" && depth == 3 -> body = depth
                            body < 0 -> Unit
                            ns == ODF_OFFICE && name == "annotation" -> ignored = depth
                            ns == ODF_TEXT -> when {
                                name in setOf("tracked-changes", "note", "ruby-text") -> ignored = depth
                                name in setOf("p", "h") && paragraph < 0 -> paragraph = depth
                                paragraph >= 0 && name == "line-break" -> result.append('\n')
                                paragraph >= 0 && name == "tab" -> result.append('\t')
                                paragraph >= 0 && name == "s" -> {
                                    val count = parser.getAttributeValue(ODF_TEXT, "c")?.toIntOrNull() ?: 1
                                    if (count !in 1..4096) return null
                                    repeat(count) { result.append(' ') }
                                }
                            }
                        }
                        OfficeXmlKind.PAGES -> if (ns == PAGES_TEXT) {
                            when {
                                name == "text-storage" && depth == 2 && parser.getAttributeValue(PAGES_TEXT, "kind") == "body" -> body = depth
                                body < 0 -> Unit
                                name == "text-body" -> inBodyText = true
                                name in setOf("attachment", "footnote", "annotation") -> ignored = depth
                                inBodyText && name == "p" && paragraph < 0 -> {
                                    paragraph = depth
                                    paragraphStart = result.length
                                }
                                paragraph >= 0 && name in setOf("br", "line-break") -> result.append('\n')
                                paragraph >= 0 && name == "tab" -> result.append('\t')
                            }
                        }
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                val depth = parser.depth
                if (ignored == depth) ignored = -1
                else if (ignored < 0) {
                    if (run == depth) run = -1
                    if (paragraph == depth) {
                        // Pages '09 commonly writes a terminal <sf:br/> inside each paragraph.
                        if (kind != OfficeXmlKind.PAGES || result.length == paragraphStart || result.last() != '\n') {
                            result.append('\n')
                        }
                        paragraph = -1
                    }
                    if (body == depth) {
                        body = -1
                        if (kind == OfficeXmlKind.PAGES) inBodyText = false
                    }
                }
            }
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                if (ignored < 0 && paragraph >= 0 && (kind != OfficeXmlKind.WORD || run >= 0)) {
                    if (parser.eventType == XmlPullParser.ENTITY_REF) {
                        val entity = parser.name.orEmpty()
                        if (entity !in setOf("amp", "apos", "quot", "gt", "lt") && !entity.startsWith('#')) return null
                    }
                    parser.text?.let(result::append)
                }
            }
        }
        parser.nextToken()
    }
    return result.toString().trim().takeIf { it.isNotBlank() && it.length <= MAX_OUTPUT }
}
