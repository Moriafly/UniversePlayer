package com.moriafly.universeplayer.lyrics

import java.io.File
import java.math.RoundingMode
import java.util.Locale

internal data class LyricSheet(val name: String, val rows: List<List<String>>)

internal val tabularExtensions = setOf("xls", "xlsx", "xlsm", "xlsb", "ods", "numbers", "parquet", "feather", "avro", "dbf")

/** Imports local cell values or records, not formulas or macro logic. */
fun decodeTabularLyrics(file: File, fileName: String): String? {
    if (file.length() !in 1L..MAX_TABULAR_LYRIC_BYTES) return null
    val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val sheets = when (extension) {
        "xlsx", "xlsm", "ods" -> readZipSpreadsheet(file, extension)
        "xls", "xlsb" -> readBinarySpreadsheet(file, extension)
        "numbers" -> readNumbersLyricSheets(file)
        "parquet" -> readParquetLyricSheets(file)
        "feather" -> readFeatherLyricSheets(file)
        "avro", "dbf" -> readRecordSpreadsheet(file, extension)
        else -> return null
    }
    return fitTabularSource(mapLyricSheets(sheets))
}

internal fun mapDelimitedLyricSheet(sheet: LyricSheet): String? {
    val header = sheet.rows.firstOrNull { row -> row.any(String::isNotBlank) } ?: return null
    if (header.mapIndexedNotNull { index, cell -> columnFor(cell, index) }.none { it.kind == ColumnKind.LYRICS }) return null
    return fitTabularSource(mapLyricSheets(listOf(sheet)))
}

// Playback storage is bounded even when the container is much larger. Keep a whole-line prefix.
private fun fitTabularSource(lines: List<LyricLine>): String? {
    fun source(count: Int): String? = karaokeImportSource(lines.take(count))
        ?.takeIf { '\u0000' !in it && it.toByteArray(Charsets.UTF_8).size <= 1_048_576 }
    source(lines.size)?.let { return it }
    var first = 1
    var last = lines.size - 1
    var fitted: String? = null
    while (first <= last) {
        val middle = first + (last - first) / 2
        val candidate = source(middle)
        if (candidate == null) {
            last = middle - 1
        } else {
            fitted = candidate
            first = middle + 1
        }
    }
    return fitted
}

const val MAX_TABULAR_LYRIC_BYTES = 512L * 1024 * 1024
private const val MAX_MAPPED_LINES = 12_000
private const val MAX_LYRIC_CELL = 8_192

private enum class ColumnKind { LYRICS, TRANSLATION, ROMANIZATION, START, END }
private enum class TimeUnit { SECONDS, MILLIS }
private data class Column(val kind: ColumnKind, val index: Int, val unit: TimeUnit = TimeUnit.SECONDS)
private data class SheetLyric(val ordinal: Int, val line: LyricLine)
private data class MappedSheet(val companionKind: LyricCompanionKind?, val lines: List<SheetLyric>)

private val tabularLyricNames = setOf("lyric", "lyrics", "text", "line", "lyricline", "original", "originaltext", "content", "歌词", "原文", "歌词原文", "文本")
private val translationNames = setOf("translation", "translations", "translated", "translatedtext", "trans", "翻译", "译文", "译词", "歌词译文")
private val romanizationNames = setOf("romanization", "romanisation", "pronunciation", "transliteration", "pinyin", "音译", "罗马音", "拼音")
private val startNames = setOf("time", "start", "timestamp", "starttime", "begin", "offset", "at", "开始", "时间", "开始时间", "时间戳", "起点", "秒", "毫秒")
private val endNames = setOf("end", "endtime", "stoptime", "stop", "until", "结束", "结束时间", "终点")
private val metadataHeaders = setOf("song", "songname", "songtitle", "title", "artist", "album", "trackid", "id", "language", "歌名", "歌曲", "歌手", "专辑")
private val headerPunctuation = Regex("""[\s_.():/\-（）]+""")
private val clockPattern = Regex("""(?:([0-9]{1,3}):)?([0-9]{1,4}):([0-5]?[0-9])(?:[.,]([0-9]{1,9}))?""")
private val decimalPattern = Regex("""[0-9]{1,10}(?:[.,][0-9]{1,9})?""")

private fun normalizeHeading(value: String) =
    headerPunctuation.replace(value.trim().lowercase(Locale.ROOT), "")

private fun companionHeading(key: String): ColumnKind? = when {
    key in translationNames || key.startsWith("translation") || key.startsWith("translated") ||
        key.startsWith("译文") || key.startsWith("翻译") -> ColumnKind.TRANSLATION
    key in romanizationNames || key.startsWith("romanization") || key.startsWith("音译") -> ColumnKind.ROMANIZATION
    else -> null
}

private fun columnFor(value: String, index: Int): Column? {
    val key = normalizeHeading(value)
    if (key in tabularLyricNames) return Column(ColumnKind.LYRICS, index)
    companionHeading(key)?.let { return Column(it, index) }
    if (key in startNames) return Column(ColumnKind.START, index, if (key == "毫秒") TimeUnit.MILLIS else TimeUnit.SECONDS)
    if (key in endNames) return Column(ColumnKind.END, index)
    for ((suffix, unit) in listOf(
        "milliseconds" to TimeUnit.MILLIS, "millisecond" to TimeUnit.MILLIS, "毫秒" to TimeUnit.MILLIS, "ms" to TimeUnit.MILLIS,
        "seconds" to TimeUnit.SECONDS, "second" to TimeUnit.SECONDS, "sec" to TimeUnit.SECONDS, "秒" to TimeUnit.SECONDS, "s" to TimeUnit.SECONDS,
    )) {
        if (!key.endsWith(suffix)) continue
        val stem = key.removeSuffix(suffix)
        if (stem in startNames || stem.isEmpty()) return Column(ColumnKind.START, index, unit)
        if (stem in endNames) return Column(ColumnKind.END, index, unit)
    }
    return null
}

private fun mapLyricSheets(sheets: List<LyricSheet>): List<LyricLine> {
    var remaining = MAX_MAPPED_LINES * 2
    val mapped = buildList {
        for (sheet in sheets.take(128)) {
            if (remaining <= 0) break
            val parsed = mapLyricSheet(sheet, remaining.coerceAtMost(MAX_MAPPED_LINES))
            remaining -= parsed.lines.size
            if (parsed.lines.isNotEmpty()) add(parsed)
        }
    }
    val primarySheets = mapped.filter { it.lines.isNotEmpty() && it.companionKind == null }
    if (primarySheets.isEmpty()) return mapped.flatMap { it.lines }.take(MAX_MAPPED_LINES).map(SheetLyric::line)
    val separate = mapped.filter { it.lines.isNotEmpty() && it.companionKind != null }
    if (separate.isEmpty()) return primarySheets.flatMap { it.lines }.take(MAX_MAPPED_LINES).map(SheetLyric::line)
    val indexed = separate.map { translations ->
        Triple(
            translations,
            translations.lines.filter { it.line.timeMillis >= 0 }.groupBy { it.line.timeMillis },
            translations.lines.associateBy(SheetLyric::ordinal),
        )
    }
    return buildList {
        for (sheet in primarySheets) {
            for (row in sheet.lines) {
                if (size >= MAX_MAPPED_LINES) return@buildList
                val companions = buildList {
                    addAll(row.line.companions)
                    for ((other, byTime, byRow) in indexed) {
                        val stamp = row.line.timeMillis
                        val aligned = if (stamp >= 0 && byTime.isNotEmpty()) {
                            byTime[stamp].orEmpty()
                        } else if (primarySheets.size == 1 && sheet.lines.size == other.lines.size) {
                            listOfNotNull(byRow[row.ordinal])
                        } else emptyList()
                        for (match in aligned) {
                            val candidate = LyricCompanion(requireNotNull(other.companionKind), match.line.text)
                            if (candidate.text != row.line.text && candidate !in this) add(candidate)
                        }
                    }
                }
                add(row.line.copy(companions = companions))
            }
        }
    }
}

private fun mapLyricSheet(sheet: LyricSheet, limit: Int): MappedSheet {
    val sheetKind = when (companionHeading(normalizeHeading(sheet.name))) {
        ColumnKind.TRANSLATION -> LyricCompanionKind.TRANSLATION
        ColumnKind.ROMANIZATION -> LyricCompanionKind.PRONUNCIATION
        else -> null
    }
    val first = sheet.rows.indexOfFirst { row -> row.any(String::isNotBlank) }
    if (first < 0) return MappedSheet(sheetKind, emptyList())
    val header = sheet.rows[first]
    val columns = header.mapIndexedNotNull { index, value -> columnFor(value, index) }
    val hasHeader = columns.any { it.kind in setOf(ColumnKind.LYRICS, ColumnKind.TRANSLATION, ColumnKind.ROMANIZATION) } ||
        columns.any { it.kind == ColumnKind.START } && header.count(String::isNotBlank) > 1
    val stored = buildList {
        val lyricColumn = columns.firstOrNull { it.kind == ColumnKind.LYRICS }
        val companionCols = columns.filter { it.kind == ColumnKind.TRANSLATION || it.kind == ColumnKind.ROMANIZATION }
        val start = columns.firstOrNull { it.kind == ColumnKind.START }
        val end = columns.firstOrNull { it.kind == ColumnKind.END }
        val skip = columns.map(Column::index).toSet() +
            header.indices.filter { normalizeHeading(header[it]) in metadataHeaders }
        val startRow = if (hasHeader) first + 1 else first
        for (index in startRow until minOf(sheet.rows.size, startRow + limit)) {
            val cells = sheet.rows[index]
            fun value(column: Int) = cells.getOrNull(column)?.trim()?.take(MAX_LYRIC_CELL).orEmpty()
            val detected = cells.firstOrNull()?.let(::realClock)
            val word = if (hasHeader && lyricColumn != null) value(lyricColumn.index)
                else if (hasHeader && sheetKind != null && companionCols.isNotEmpty()) value(companionCols.first().index)
                else if (hasHeader && companionCols.isNotEmpty() && cells.indices.all { it in skip || value(it).isEmpty() })
                    value(companionCols.first().index)
                else cells.indices.asSequence().filter { col -> if (hasHeader) col !in skip else col != 0 || detected == null }
                    .map(::value).filter(String::isNotEmpty).take(32).joinToString(" ")
            if (word.isBlank()) continue
            val stamp = if (hasHeader) start?.let { timestamp(value(it.index), it.unit) } else detected
            val stop = if (hasHeader) end?.let { timestamp(value(it.index), it.unit) } else null
            val companions = if (!hasHeader) emptyList() else companionCols.mapNotNull { column ->
                val text = value(column.index)
                if (text.isBlank() || text == word) null else LyricCompanion(
                    if (column.kind == ColumnKind.ROMANIZATION) LyricCompanionKind.PRONUNCIATION else LyricCompanionKind.TRANSLATION,
                    text,
                )
            }.distinct()
            add(SheetLyric(index - startRow, LyricLine(stamp ?: -1, word, companions = companions, endMillis = stop?.takeIf { stamp != null && it > stamp })))
        }
    }
    return MappedSheet(sheetKind, stored)
}

private fun realClock(value: String): Long? {
    val match = clockPattern.matchEntire(value.trim().removeSurrounding("[", "]")) ?: return null
    val hours = match.groupValues[1].toLongOrNull()
    val minutes = match.groupValues[2].toLong()
    if (hours != null && minutes >= 60) return null
    val seconds = match.groupValues[3].toLong()
    val millis = match.groupValues[4].take(3).padEnd(3, '0').toLong()
    return ((hours.orZero() * 60 + minutes) * 60 + seconds) * 1000 + millis
}

private fun Long?.orZero() = this ?: 0L

private fun timestamp(value: String, unit: TimeUnit): Long? {
    realClock(value)?.let { return it }
    if (!decimalPattern.matches(value)) return null
    val number = value.replace(',', '.').toBigDecimal()
    return (if (unit == TimeUnit.SECONDS) number.movePointRight(3) else number)
        .setScale(0, RoundingMode.HALF_UP).toLong().takeIf { it <= 86_400_000L }
}
