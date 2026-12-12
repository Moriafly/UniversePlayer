package com.moriafly.universeplayer.ui.screen.player.lyrics

import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.moriafly.universeplayer.lyrics.LyricLine

internal const val KARAOKE_LIFT_MILLIS = 700L

internal fun LyricLine.toAccompanistSyncedLine(nextLineTime: Long?): SyncedLine {
    val start = timeMillis.coerceAtLeast(0).toAccompanistTime()
    val end = (endMillis ?: nextLineTime ?: timeMillis).toAccompanistTime()
    return SyncedLine(
        content = text,
        translation = null,
        start = start,
        end = end.coerceAtLeast(start),
    )
}

internal fun LyricLine.toAccompanistKaraokeLine(nextLineTime: Long?): KaraokeLine.MainKaraokeLine? {
    if (timeMillis < 0 || words.isEmpty()) {
        return null
    }

    val start = timeMillis.coerceIn(0, Int.MAX_VALUE.toLong() - 1).toInt()
    val syllables = buildList {
        var offset = 0
        words.forEachIndexed { index, word ->
            if (word.start < offset || word.start >= word.end || word.end > text.length) {
                return@forEachIndexed
            }
            val wordStart = word.timeMillis.coerceIn(start.toLong(), Int.MAX_VALUE.toLong() - 1).toInt()
            val nextWordTime = words.getOrNull(index + 1)?.timeMillis
            val wordEndTime = word.endMillis ?: nextWordTime ?: endMillis ?: nextLineTime ?: (wordStart + KARAOKE_LIFT_MILLIS)
            add(
                KaraokeSyllable(
                    content = text.substring(offset, word.end),
                    start = wordStart,
                    end = wordEndTime.toAccompanistTime().coerceAtLeast(wordStart + 1),
                ),
            )
            offset = word.end
        }
        if (isNotEmpty() && offset < text.length) {
            val last = last()
            this[lastIndex] = last.copy(content = last.content + text.substring(offset))
        }
    }
    if (syllables.isEmpty()) {
        return null
    }
    val lineEnd = (endMillis ?: nextLineTime ?: timeMillis).toAccompanistTime()
    return KaraokeLine.MainKaraokeLine(
        syllables = syllables,
        translation = null,
        alignment = KaraokeAlignment.Unspecified,
        start = start,
        end = maxOf(lineEnd, syllables.maxOf { it.end }),
    )
}

internal fun Long.toAccompanistTime(): Int =
    coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
