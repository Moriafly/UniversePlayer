package com.moriafly.universeplayer.lyrics

data class LyricWord(
    val timeMillis: Long,
    val start: Int,
    val end: Int,
    val endMillis: Long? = null,
)

enum class LyricCompanionKind { TRANSLATION, PRONUNCIATION, BACKGROUND }

data class LyricCompanion(val kind: LyricCompanionKind, val text: String)

data class LyricLine(
    val timeMillis: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val companions: List<LyricCompanion> = emptyList(),
    val endMillis: Long? = null,
)
