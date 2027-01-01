// SPDX-License-Identifier: Apache-2.0

package ai.synheart.wear.backfill

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class SleepKind { SESSION, ASLEEP, LIGHT, DEEP, REM, AWAKE, IN_BED }

/** One recorded stretch of a night. */
internal data class SleepSegment(val kind: SleepKind, val start: Instant, val end: Instant)

private val NIGHT_GAP: Duration = Duration.ofMinutes(90)

/** Groups [segments] into nights and summarizes the longest one per wake day in [zone]. */
internal fun summarizeSleepNights(
    segments: List<SleepSegment>,
    zone: ZoneId,
): Map<LocalDate, SleepNightSummary> {
    val nights = mutableListOf<Night>()
    for (segment in segments.filter { it.end > it.start }.sortedBy { it.start }) {
        val last = nights.lastOrNull()
        if (last != null && segment.start <= last.end + NIGHT_GAP) last.add(segment) else nights += Night(segment)
    }
    return nights
        .groupBy { it.end.atZone(zone).toLocalDate() }
        .mapValues { (_, sameDay) -> sameDay.map { it.summary() }.maxBy { it.totalAsleepMinutes } }
}

private class Night(first: SleepSegment) {
    private val segments = mutableListOf(first)
    private val start = first.start
    var end: Instant = first.end
        private set

    fun add(segment: SleepSegment) {
        segments += segment
        end = maxOf(end, segment.end)
    }

    fun summary(): SleepNightSummary {
        val light = minutes(SleepKind.LIGHT)
        val deep = minutes(SleepKind.DEEP)
        val rem = minutes(SleepKind.REM)
        val staged = light + deep + rem
        val asleep = segments.filter { it.kind in ASLEEP_KINDS }
        val firstSleep = asleep.minOfOrNull { it.start }
        return SleepNightSummary(
            totalAsleepMinutes = when {
                staged > 0 -> staged
                asleep.isNotEmpty() -> covered(SleepKind.ASLEEP)
                else -> covered(SleepKind.SESSION)
            },
            deepMinutes = deep.takeIf { it > 0 },
            remMinutes = rem.takeIf { it > 0 },
            lightMinutes = light.takeIf { it > 0 },
            awakeMinutes = minutes(SleepKind.AWAKE),
            sleepLatencyMinutes = firstSleep?.takeIf { it > start }?.let { minutesBetween(start, it) },
            sleepStart = firstSleep ?: start,
            sleepEnd = asleep.maxOfOrNull { it.end } ?: end,
        )
    }

    private fun minutes(kind: SleepKind): Double =
        segments.filter { it.kind == kind }.sumOf { minutesBetween(it.start, it.end) }

    /** Time covered by [kind], counted once where two sources overlap. Segments are in start order. */
    private fun covered(kind: SleepKind): Double {
        var total = 0.0
        var until = Instant.MIN
        for (segment in segments.filter { it.kind == kind }) {
            val from = maxOf(segment.start, until)
            if (segment.end > from) {
                total += minutesBetween(from, segment.end)
                until = segment.end
            }
        }
        return total
    }
}

private val ASLEEP_KINDS = setOf(SleepKind.ASLEEP, SleepKind.LIGHT, SleepKind.DEEP, SleepKind.REM)

private fun minutesBetween(start: Instant, end: Instant): Double =
    Duration.between(start, end).toMillis() / 60_000.0
