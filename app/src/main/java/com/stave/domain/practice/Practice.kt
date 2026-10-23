package com.stave.domain.practice

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

data class Recording(
    val id: Long = 0,
    val scoreId: Long?,
    val title: String,
    /** Absolute path of the audio file. */
    val path: String,
    val durationMs: Long,
    val createdAt: Long,
    val waveform: List<Float>,
)

data class PracticeSession(val id: Long = 0, val scoreId: Long?, val startedAt: Long, val seconds: Int, val note: String = "")

/** A day in the heatmap. */
data class PracticeDay(val date: LocalDate, val minutes: Int)

object PracticeStats {
    /** Sessions shorter than this (a quick look at a score) don't count as practice. */
    const val MIN_SESSION_SECONDS = 30

    fun day(epochMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    /**
     * Consecutive days with practice, ending today, or yesterday if you haven't practised yet
     * today (so the streak doesn't look broken first thing in the morning).
     */
    fun streak(days: Set<LocalDate>, today: LocalDate): Int {
        var d = if (today in days) today else today.minusDays(1)
        var n = 0
        while (d in days) { n++; d = d.minusDays(1) }
        return n
    }

    /** Minutes per day, for [weeks] whole weeks (Monday first) ending with this week. */
    fun heatmap(sessions: List<PracticeSession>, today: LocalDate, zone: ZoneId, weeks: Int = 16): List<List<PracticeDay>> {
        val byDay = sessions.groupBy { day(it.startedAt, zone) }.mapValues { (_, s) -> s.sumOf { it.seconds } / 60 }
        val firstMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks((weeks - 1).toLong())
        return (0 until weeks).map { w ->
            (0 until 7).map { d ->
                val date = firstMonday.plusWeeks(w.toLong()).plusDays(d.toLong())
                PracticeDay(date, byDay[date] ?: 0)
            }
        }
    }

    fun minutesBetween(sessions: List<PracticeSession>, from: LocalDate, to: LocalDate, zone: ZoneId): Int =
        sessions.filter { day(it.startedAt, zone) in from..to }.sumOf { it.seconds } / 60

    /** Total seconds per score, most-practised first. */
    fun perScore(sessions: List<PracticeSession>): List<Pair<Long?, Int>> =
        sessions.groupBy { it.scoreId }.map { (id, s) -> id to s.sumOf { it.seconds } }.sortedByDescending { it.second }

    /** "1 h 05", "12 min", "45 s". */
    fun format(seconds: Int): String = when {
        seconds >= 3600 -> "%d h %02d".format(seconds / 3600, seconds % 3600 / 60)
        seconds >= 60 -> "${seconds / 60} min"
        else -> "$seconds s"
    }
}
