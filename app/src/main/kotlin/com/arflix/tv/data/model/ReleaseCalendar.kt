package com.arflix.tv.data.model

import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

const val CALENDAR_OUT_NOW_DAYS = 14L
const val CALENDAR_OUT_NOW_FILM_DAYS = 30L
const val CALENDAR_AGENDA_PAST_DAYS = 7L
const val CALENDAR_FUTURE_DAYS = 120L
private const val EPISODE_DAYS_AHEAD = 45L
private const val FILM_DAYS_AHEAD = 14L
private const val FILM_LATER_DAYS_AHEAD = 180L

enum class ReleaseCalendarSource(val id: String, val label: String) {
    ALL("all", "All watchlists"),
    LOCAL("local", "MUVIO watchlist"),
    TRAKT("trakt", "Trakt"),
    SIMKL("simkl", "SIMKL")
}

enum class CalendarReleaseKind(val label: String) {
    EPISODE("Episode"),
    MOVIE("Release")
}

val calendarReleaseOrder: Comparator<CalendarRelease> = compareBy<CalendarRelease> { it.date }
    .thenBy { it.media.title.lowercase(Locale.ROOT) }
    .thenBy { it.seasonNumber ?: 0 }
    .thenBy { it.episodeNumber ?: 0 }

data class CalendarRelease(
    val id: String,
    val media: MediaItem,
    val date: LocalDate,
    val kind: CalendarReleaseKind,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val stillUrl: String? = null,
    val sourceIds: Set<String> = emptySet(),
    val runtimeMinutes: Int? = null,
    val previousEpisode: Pair<Int, Int>? = null
)

data class CalendarPeriod(val first: LocalDate, val last: LocalDate) {
    operator fun contains(date: LocalDate): Boolean = date in first..last
}

fun YearMonth.asPeriod(): CalendarPeriod = CalendarPeriod(atDay(1), atEndOfMonth())

fun calendarUpcomingPeriod(today: LocalDate): CalendarPeriod =
    CalendarPeriod(today.minusDays(CALENDAR_OUT_NOW_FILM_DAYS), today.plusDays(FILM_LATER_DAYS_AHEAD))

/** Unified Nuvio-style window: previous month start through 6 months ahead. */
fun calendarUnifiedPeriod(today: LocalDate): CalendarPeriod {
    val start = YearMonth.from(today).minusMonths(1).atDay(1)
    val fourMonthsOut = YearMonth.from(today).plusMonths(4).atEndOfMonth()
    val filmHorizon = today.plusDays(FILM_LATER_DAYS_AHEAD)
    val end = if (fourMonthsOut.isAfter(filmHorizon)) fourMonthsOut else filmHorizon
    return CalendarPeriod(start, end)
}

fun CalendarRelease.isPremiere(): Boolean =
    kind == CalendarReleaseKind.EPISODE && seasonNumber == 1 && episodeNumber == 1

fun CalendarRelease.isNewSeasonPremiere(): Boolean =
    kind == CalendarReleaseKind.EPISODE && (seasonNumber ?: 0) >= 2 && episodeNumber == 1

fun CalendarRelease.episodeCode(): String? {
    if (kind != CalendarReleaseKind.EPISODE) return null
    val s = seasonNumber ?: return null
    val e = episodeNumber ?: return null
    return "S${s.toString().padStart(2, '0')} E${e.toString().padStart(2, '0')}"
}

fun nextCalendarDayWithReleases(
    entriesByDate: Map<LocalDate, List<CalendarRelease>>,
    after: LocalDate
): LocalDate? = entriesByDate.keys.filter { it.isAfter(after) }.minOrNull()

fun calendarFocusDayIndex(days: List<CalendarDaySection>, today: LocalDate): Int {
    val upcoming = days.indexOfFirst { !it.date.isBefore(today) }
    return if (upcoming >= 0) upcoming else days.lastIndex.coerceAtLeast(0)
}

/**
 * Builds chronological day sections (matching Nuvio's Agenda timeline) starting from
 * [pastDays] before [today] forward through all loaded releases.
 */
fun calendarTimelineDays(
    entries: List<CalendarRelease>,
    watched: CalendarWatched,
    today: LocalDate,
    pastDays: Long = CALENDAR_AGENDA_PAST_DAYS,
    hideWatched: Boolean = false
): List<CalendarDaySection> {
    val start = today.minusDays(pastDays)
    val filtered = entries
        .filter { it.date >= start }
        .filter { !hideWatched || !watched.isWatched(it) }
        .sortedWith(calendarReleaseOrder)

    return filtered
        .groupBy { it.date }
        .toSortedMap()
        .map { (date, releases) ->
            CalendarDaySection(
                date = date,
                cards = releases.map { release ->
                    CalendarCard(
                        releases = listOf(release),
                        outNow = date < today && !watched.isWatched(release),
                        watched = watched.isWatched(release)
                    )
                }
            )
        }
}

/** What the profile has watched. Episode keys follow "show_tmdb:<show>:<season>:<episode>". */
data class CalendarWatched(
    val movies: Set<Int> = emptySet(),
    val episodes: Set<String> = emptySet()
) {
    fun isWatched(release: CalendarRelease): Boolean = if (release.media.mediaType == MediaType.MOVIE) {
        release.media.id in movies
    } else {
        release.seasonNumber != null && release.episodeNumber != null &&
            hasWatched(release.media.id, release.seasonNumber, release.episodeNumber)
    }

    fun hasWatched(showId: Int, season: Int, episode: Int): Boolean =
        "show_tmdb:$showId:$season:$episode" in episodes
}

data class CalendarCard(
    val releases: List<CalendarRelease>,
    val outNow: Boolean = false,
    val watched: Boolean = false,
    val upToDate: Boolean = false
) {
    val lead: CalendarRelease get() = releases.first()
    val media: MediaItem get() = lead.media
    val key: String get() = (if (outNow) "now:" else "") + lead.id
    val isEpisode: Boolean get() = lead.kind == CalendarReleaseKind.EPISODE
    val episodeCount: Int get() = if (isEpisode) releases.size else 0
    val isWholeSeason: Boolean
        get() = !outNow && episodeCount >= 3 && lead.episodeNumber == 1 &&
            releases.all { it.seasonNumber == lead.seasonNumber }
    val isNewSeason: Boolean
        get() = isEpisode && lead.episodeNumber == 1 && (lead.seasonNumber ?: 0) >= 2
    val isPremiere: Boolean
        get() = isEpisode && lead.episodeNumber == 1 && lead.seasonNumber == 1
}

data class CalendarDaySection(
    val date: LocalDate,
    val cards: List<CalendarCard>
)

data class CalendarAgenda(
    val outNow: List<CalendarCard> = emptyList(),
    val days: List<CalendarDaySection> = emptyList(),
    val later: List<CalendarCard> = emptyList()
) {
    val isEmpty: Boolean get() = outNow.isEmpty() && days.isEmpty() && later.isEmpty()
}

private val CalendarRelease.titleKey: Pair<MediaType, Int>
    get() = media.mediaType to media.id

private fun calendarDayCards(
    releases: List<CalendarRelease>,
    watched: CalendarWatched,
    outNow: Boolean = false
): List<CalendarCard> = releases
    .groupBy { it.titleKey to it.kind }
    .values
    .map { group ->
        val sorted = group.sortedWith(calendarReleaseOrder)
        CalendarCard(
            releases = sorted,
            outNow = outNow,
            watched = sorted.all(watched::isWatched)
        )
    }

fun calendarAgenda(
    entries: List<CalendarRelease>,
    watched: CalendarWatched,
    today: LocalDate,
    hideWatched: Boolean = false
): CalendarAgenda {
    val ordered = entries.sortedWith(calendarReleaseOrder)
    val recentStart = today.minusDays(CALENDAR_OUT_NOW_DAYS)
    val filmRecentStart = today.minusDays(CALENDAR_OUT_NOW_FILM_DAYS)

    // Unwatched recent releases stay in "Out now".
    val outNowReleases = ordered.filter { release ->
        val minDate = if (release.kind == CalendarReleaseKind.EPISODE) recentStart else filmRecentStart
        release.date >= minDate && release.date < today && !watched.isWatched(release)
    }
    val outIds = outNowReleases.map { it.id }.toSet()
    val outNow = if (hideWatched) {
        calendarDayCards(outNowReleases, watched, outNow = true)
    } else {
        calendarDayCards(outNowReleases, watched, outNow = true)
    }

    val coming = ordered.filter { release ->
        release.date >= today && release.id !in outIds && (!hideWatched || !watched.isWatched(release))
    }
    val waitingTitles = outNow.map { it.lead.titleKey }.toSet()
    val upToDateIds = coming
        .filter { it.kind == CalendarReleaseKind.EPISODE && !watched.isWatched(it) }
        .groupBy { it.titleKey }
        .filter { (title, list) ->
            title !in waitingTitles &&
                list.first().previousEpisode?.let { (s, e) -> watched.hasWatched(title.second, s, e) } == true
        }
        .values
        .map { it.first().id }
        .toSet()

    val days = coming
        .filter { release ->
            val ahead = if (release.kind == CalendarReleaseKind.EPISODE) EPISODE_DAYS_AHEAD else FILM_DAYS_AHEAD
            release.date <= today.plusDays(ahead)
        }
        .groupBy { it.date }
        .toSortedMap()
        .map { (date, releases) ->
            CalendarDaySection(
                date = date,
                cards = calendarDayCards(releases, watched).map { card ->
                    card.copy(upToDate = card.releases.any { it.id in upToDateIds })
                }
            )
        }

    val later = coming
        .filter {
            it.kind != CalendarReleaseKind.EPISODE &&
                it.date > today.plusDays(FILM_DAYS_AHEAD) &&
                it.date <= today.plusDays(FILM_LATER_DAYS_AHEAD)
        }
        .groupBy { Triple(it.media.mediaType, it.media.id, it.date) }
        .values
        .map { list -> CalendarCard(list, watched = list.all(watched::isWatched)) }

    return CalendarAgenda(outNow = outNow, days = days, later = later)
}
