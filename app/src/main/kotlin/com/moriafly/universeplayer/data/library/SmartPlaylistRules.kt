package com.moriafly.universeplayer.data.library

import androidx.room.TypeConverter
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

internal enum class SmartRuleOperator {
    IS, IS_NOT, CONTAINS, DOES_NOT_CONTAIN, AT_LEAST, AT_MOST, IN_LAST_DAYS, NOT_IN_LAST_DAYS,
}

internal enum class SmartRuleInput(val operators: List<SmartRuleOperator>) {
    TEXT(listOf(SmartRuleOperator.CONTAINS, SmartRuleOperator.DOES_NOT_CONTAIN, SmartRuleOperator.IS, SmartRuleOperator.IS_NOT)),
    FAVORITE(listOf(SmartRuleOperator.IS, SmartRuleOperator.IS_NOT)),
    NUMBER(listOf(SmartRuleOperator.AT_LEAST, SmartRuleOperator.AT_MOST, SmartRuleOperator.IS)),
    DAYS(listOf(SmartRuleOperator.IN_LAST_DAYS, SmartRuleOperator.NOT_IN_LAST_DAYS)),
}

internal enum class SmartRuleField(val input: SmartRuleInput) {
    TITLE(SmartRuleInput.TEXT),
    ARTIST(SmartRuleInput.TEXT),
    ALBUM(SmartRuleInput.TEXT),
    GENRE(SmartRuleInput.TEXT),
    FOLDER(SmartRuleInput.TEXT),
    FAVORITE(SmartRuleInput.FAVORITE),
    PLAY_COUNT(SmartRuleInput.NUMBER),
    DURATION(SmartRuleInput.NUMBER),
    ADDED(SmartRuleInput.DAYS),
    LAST_PLAYED(SmartRuleInput.DAYS),
}

internal data class SmartPlaylistRule(
    val field: SmartRuleField,
    val operator: SmartRuleOperator = field.input.operators.first(),
    val value: String = "",
) {
    val isValid: Boolean
        get() = operator in this.field.input.operators && when (this.field.input) {
            SmartRuleInput.FAVORITE -> true
            SmartRuleInput.TEXT -> value.isNotBlank()
            SmartRuleInput.NUMBER -> value.trim().toLongOrNull()?.let { it >= 0 } == true
            SmartRuleInput.DAYS -> value.trim().toLongOrNull()?.let { it > 0 } == true
        }
}

internal enum class SmartPlaylistOrder {
    TITLE, ARTIST, ALBUM, ADDED, LAST_PLAYED, PLAY_COUNT, DURATION,
}

internal data class SmartPlaylistRules(
    val rules: List<SmartPlaylistRule>,
    val matchAny: Boolean = false,
    val order: SmartPlaylistOrder = SmartPlaylistOrder.TITLE,
    val descending: Boolean = false,
    val trackLimit: Int? = null,
    val minutesLimit: Int? = null,
) {
    val isValid: Boolean
        get() = rules.isNotEmpty() && rules.all(SmartPlaylistRule::isValid) &&
            (trackLimit == null || trackLimit > 0) && (minutesLimit == null || minutesLimit > 0)

    val usesGenres: Boolean
        get() = rules.any { it.field == SmartRuleField.GENRE }

    val usesTime: Boolean
        get() = rules.any { it.field.input == SmartRuleInput.DAYS }

    fun evaluate(songs: List<Song>, genres: Map<UUID, List<String>>, now: Long): List<Song> {
        if (!isValid) return emptyList()
        val comparators = when (order) {
            SmartPlaylistOrder.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::title)
            SmartPlaylistOrder.ARTIST -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::artist)
            SmartPlaylistOrder.ALBUM -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::album)
            SmartPlaylistOrder.ADDED -> compareBy(Song::addedAtEpochMillis)
            SmartPlaylistOrder.LAST_PLAYED -> compareBy(Song::lastPlayedAtEpochMillis)
            SmartPlaylistOrder.PLAY_COUNT -> compareBy(Song::playCount)
            SmartPlaylistOrder.DURATION -> compareBy(Song::durationMillis)
        }
        val ordered = (if (descending) comparators.reversed() else comparators)
            .thenBy(String.CASE_INSENSITIVE_ORDER, Song::title)
            .thenBy(Song::id)
        val checks = rules.map { it.predicate(genres, now) }
        val matching = songs.filter { song ->
            if (matchAny) checks.any { it(song) } else checks.all { it(song) }
        }.sortedWith(ordered)
        var remaining = minutesLimit?.let { TimeUnit.MINUTES.toMillis(it.toLong()) } ?: Long.MAX_VALUE
        return buildList {
            for (song in matching) {
                if (size == trackLimit) break
                if (minutesLimit == null || song.durationMillis in 1..remaining) {
                    add(song)
                    remaining -= song.durationMillis
                }
            }
        }
    }
}

private fun SmartPlaylistRule.predicate(genres: Map<UUID, List<String>>, now: Long): (Song) -> Boolean {
    val operand = value.trim()
    val threshold = operand.toLongOrNull() ?: 0
    val earliest = (now - TimeUnit.DAYS.toMillis(threshold)).coerceAtLeast(1)
    return when (field) {
        SmartRuleField.TITLE -> { song -> listOf(song.title).matchesText(operand, operator) }
        SmartRuleField.ARTIST -> { song -> listOf(song.artist).matchesText(operand, operator) }
        SmartRuleField.ALBUM -> { song -> listOf(song.album).matchesText(operand, operator) }
        SmartRuleField.GENRE -> { song -> genres[song.id].orEmpty().matchesText(operand, operator) }
        SmartRuleField.FOLDER -> { song -> listOf(song.folder).matchesText(operand, operator) }
        SmartRuleField.FAVORITE -> { song -> song.isFavorite == (operator == SmartRuleOperator.IS) }
        SmartRuleField.PLAY_COUNT -> { song -> song.playCount.matchesNumber(threshold, operator) }
        SmartRuleField.DURATION -> { song ->
            song.durationMillis > 0 && TimeUnit.MILLISECONDS.toSeconds(song.durationMillis).matchesNumber(threshold, operator)
        }
        SmartRuleField.ADDED, SmartRuleField.LAST_PLAYED -> { song ->
            val time = if (field == SmartRuleField.ADDED) song.addedAtEpochMillis else song.lastPlayedAtEpochMillis
            (time in earliest..now) == (operator == SmartRuleOperator.IN_LAST_DAYS)
        }
    }
}

private fun List<String>.matchesText(value: String, operator: SmartRuleOperator): Boolean = when (operator) {
    SmartRuleOperator.IS -> any { it.equals(value, ignoreCase = true) }
    SmartRuleOperator.IS_NOT -> none { it.equals(value, ignoreCase = true) }
    SmartRuleOperator.CONTAINS -> any { it.contains(value, ignoreCase = true) }
    SmartRuleOperator.DOES_NOT_CONTAIN -> none { it.contains(value, ignoreCase = true) }
    else -> false
}

private fun Long.matchesNumber(threshold: Long, operator: SmartRuleOperator): Boolean = when (operator) {
    SmartRuleOperator.IS -> this == threshold
    SmartRuleOperator.AT_LEAST -> this >= threshold
    SmartRuleOperator.AT_MOST -> this <= threshold
    else -> false
}

internal class SmartPlaylistRuleConverter {
    @TypeConverter
    fun encode(value: SmartPlaylistRules): String = JSONObject()
        .put("rules", JSONArray().apply {
            value.rules.forEach { rule ->
                put(JSONObject().put("field", rule.field.name).put("operator", rule.operator.name).put("value", rule.value))
            }
        })
        .put("matchAny", value.matchAny)
        .put("order", value.order.name)
        .put("descending", value.descending)
        .put("trackLimit", value.trackLimit)
        .put("minutesLimit", value.minutesLimit)
        .toString()

    @TypeConverter
    fun decode(value: String): SmartPlaylistRules = runCatching {
        val objectValue = JSONObject(value)
        val items = objectValue.getJSONArray("rules")
        SmartPlaylistRules(
            rules = List(items.length()) { index ->
                val rule = items.getJSONObject(index)
                SmartPlaylistRule(
                    field = SmartRuleField.valueOf(rule.getString("field")),
                    operator = SmartRuleOperator.valueOf(rule.getString("operator")),
                    value = rule.getString("value"),
                )
            },
            matchAny = objectValue.getBoolean("matchAny"),
            order = SmartPlaylistOrder.valueOf(objectValue.getString("order")),
            descending = objectValue.getBoolean("descending"),
            trackLimit = if (objectValue.has("trackLimit")) objectValue.getInt("trackLimit") else null,
            minutesLimit = if (objectValue.has("minutesLimit")) objectValue.getInt("minutesLimit") else null,
        )
    }.getOrElse { SmartPlaylistRules(emptyList()) }
}
