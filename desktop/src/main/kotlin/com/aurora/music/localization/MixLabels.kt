package com.aurora.music.localization

import com.aurora.music.R
import com.aurora.music.foryou.DayPart
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MixKind
import com.aurora.music.foryou.MixName
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

fun GeneratedMix.mixTitle(): String = when (kind) {
    MixKind.DAILY -> appString(R.string.foryou_daily, index)
    MixKind.RECOMMENDED -> appString(R.string.foryou_recommended)
    MixKind.DISCOVER -> appString(R.string.foryou_discover)
    MixKind.STATION -> appString(R.string.foryou_station, artists.firstOrNull().orEmpty())
    MixKind.SONG -> appString(R.string.foryou_station, name)
    MixKind.GENRE -> appString(R.string.foryou_genre, name)
    MixKind.REPEAT -> appString(R.string.foryou_repeat)
    MixKind.REWIND -> appString(R.string.foryou_rewind)
    MixKind.TIME -> appString(when (part) {
        DayPart.MORNING -> R.string.foryou_morning
        DayPart.AFTERNOON -> R.string.foryou_afternoon
        DayPart.NIGHT -> R.string.foryou_night
        else -> R.string.foryou_evening
    })
}

// an artist's station is named after them, so the line under it names the others
fun GeneratedMix.mixSubtitle(): String = (if (kind == MixKind.STATION) artists.drop(1) else artists).let { names ->
    if (names.isEmpty()) appString(R.string.foryou_title) else appString(R.string.foryou_artists_more, names.joinToString(", "))
}

// the home row a mix belongs to, named by the row's title
fun GeneratedMix.rowTitle(): Int = when (kind) {
    MixKind.GENRE -> R.string.foryou_setting_genres
    MixKind.STATION -> R.string.foryou_stations
    MixKind.SONG -> R.string.foryou_song_stations
    else -> R.string.foryou_title
}

private val MIX_ROWS = listOf(R.string.foryou_title, R.string.foryou_setting_genres, R.string.foryou_stations, R.string.foryou_song_stations)

// the rows that have something in them, in the order home shows them
fun mixRowsOf(mixes: List<GeneratedMix>): List<Pair<Int, List<GeneratedMix>>> =
    mixes.groupBy { it.rowTitle() }.let { rows -> MIX_ROWS.mapNotNull { title -> rows[title]?.let { title to it } } }

// the saved copy carries its date, so copies of later editions sit side by side
fun GeneratedMix.mixName(): MixName =
    MixName(mixTitle(), mixSubtitle(), "${mixTitle()} · ${LocalDate.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}")

fun GeneratedMix.asPlaylist() = com.aurora.music.model.Playlist(id, mixTitle(), mixSubtitle(), coverUrl, songs.size, com.aurora.music.util.accentArgbFor(slot))
