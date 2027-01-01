package ai.synheart.wear.backfill

import ai.synheart.wear.backfill.SleepKind.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SleepNightsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wakeDay = LocalDate.of(2026, 10, 29)

    private fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        LocalDateTime.of(2026, 10, day, hour, minute).atZone(zone).toInstant()

    private fun seg(kind: SleepKind, start: Instant, end: Instant) = SleepSegment(kind, start, end)

    private val night = listOf(
        seg(LIGHT, at(28, 23), at(29, 1)),
        seg(DEEP, at(29, 1), at(29, 3)),
        seg(AWAKE, at(29, 3), at(29, 3, 20)),
        seg(REM, at(29, 3, 20), at(29, 7)),
    )

    private fun only(vararg segments: SleepSegment): SleepNightSummary =
        summarizeSleepNights(segments.toList(), zone).getValue(wakeDay)

    @Test
    fun `a night across midnight stays whole, on its wake day`() {
        val out = summarizeSleepNights(night, zone)
        assertEquals(
            mapOf(wakeDay to SleepNightSummary(460.0, 120.0, 220.0, 120.0, 20.0, null, at(28, 23), at(29, 7))),
            out,
        )
    }

    @Test
    fun `a nap does not add to the night`() {
        val s = only(*night.toTypedArray(), seg(LIGHT, at(29, 14), at(29, 14, 40)))
        assertEquals(460.0, s.totalAsleepMinutes)
        assertEquals(at(29, 7), s.sleepEnd)
    }

    @Test
    fun `in-bed time is not sleep`() {
        val s = only(seg(IN_BED, at(28, 23), at(29, 7)))
        assertEquals(0.0, s.totalAsleepMinutes)
        assertEquals(at(28, 23), s.sleepStart)
    }

    @Test
    fun `a session without stages gives its length`() {
        val s = only(seg(SESSION, at(28, 23, 30), at(29, 6, 45)))
        assertEquals(435.0, s.totalAsleepMinutes)
        assertNull(s.deepMinutes)
    }

    @Test
    fun `a session around its stages adds nothing`() {
        assertEquals(460.0, only(seg(SESSION, at(28, 23), at(29, 7)), *night.toTypedArray()).totalAsleepMinutes)
    }

    @Test
    fun `two sources for one night count it once`() {
        val sessions = only(seg(SESSION, at(28, 23), at(29, 7)), seg(SESSION, at(28, 23, 10), at(29, 6, 50)))
        assertEquals(480.0, sessions.totalAsleepMinutes)
        val asleep = only(seg(ASLEEP, at(28, 23), at(29, 3)), seg(ASLEEP, at(29, 2), at(29, 6)))
        assertEquals(420.0, asleep.totalAsleepMinutes)
    }

    @Test
    fun `a gap between sleep is not counted`() {
        val s = only(seg(ASLEEP, at(28, 23), at(29, 2)), seg(ASLEEP, at(29, 2, 30), at(29, 7)))
        assertEquals(450.0, s.totalAsleepMinutes)
    }

    @Test
    fun `latency runs from lights out to the first sleep`() {
        val s = only(seg(AWAKE, at(28, 22, 40), at(28, 23)), *night.toTypedArray())
        assertEquals(20.0, s.sleepLatencyMinutes)
        assertEquals(at(28, 23), s.sleepStart)
    }
}
