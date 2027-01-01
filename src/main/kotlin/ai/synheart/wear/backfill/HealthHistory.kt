// SPDX-License-Identifier: Apache-2.0
//
// Historical Health Connect read contract. Consumed by
// `ai.synheart.core.backfill.HealthConnectRuntimeSink` in synheart-core
// to seed the runtime SRM from Android Health Connect history at
// install / login.
//
// Parallels Flutter's `HealthAdapter.fetchSleepNights` /
// `fetchOvernightPhysiology` in synheart_wear — wear owns Health
// Connect SDK calls, core owns aggregation and runtime push.

package ai.synheart.wear.backfill

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Summary of one night, keyed by local wake-day (the day it ended in
 * [ZoneId]). Sleep less than 90 minutes apart is one night; a day with more
 * than one, such as a nap, keeps the longest.
 *
 * @property totalAsleepMinutes the sleep stages added up, else the time
 *   recorded as asleep, else the length of the session. Time recorded only as
 *   awake or in bed never counts.
 * @property deepMinutes null when the source recorded none
 * @property remMinutes null when the source recorded none
 * @property lightMinutes null when the source recorded none
 * @property sleepLatencyMinutes time from the start of the night to the first
 *   sleep; null when the source doesn't show one
 * @property sleepStart first sleep, or the start of the night when nothing in
 *   it says asleep
 * @property sleepEnd end of the last sleep, or of the night
 */
data class SleepNightSummary(
    val totalAsleepMinutes: Double,
    val deepMinutes: Double?,
    val remMinutes: Double?,
    val lightMinutes: Double? = null,
    val awakeMinutes: Double = 0.0,
    val sleepLatencyMinutes: Double? = null,
    val sleepStart: Instant? = null,
    val sleepEnd: Instant? = null,
)

/**
 * Per-night overnight physiology keyed by local wake-day.
 *
 * [overnightHrBpm] and [hrvRmssdMs] are averaged over the sleep window(s)
 * for that day. [restingHrBpm] is Health Connect's resting-heart-rate
 * record for the day (the median when there are several); it is null when
 * the store has none or the app can't read it, and is never derived from
 * the sleep samples. Before 0.4.5 it carried the mean heart rate asleep,
 * which is now [overnightHrBpm].
 *
 * A field is null when there was nothing to read — the runtime treats
 * nulls as "missing for this day" rather than zero.
 */
data class OvernightPhysiologySummary(
    val hrvRmssdMs: Double?,
    val restingHrBpm: Double?,
    val overnightHrBpm: Double? = null,
)

/**
 * Reader contract for historical Health Connect data. Implemented by
 * `HealthConnectAdapter`; abstracted so synheart-core can depend on
 * the shape without importing the Health Connect SDK.
 *
 * Both fetch methods bucket by **local wake-day** (the day the sleep
 * session ended) using the caller-supplied [zone]. An empty map is a
 * valid "no data" response — callers should not treat it as an error.
 */
interface HealthHistoryReader {
    /** True when Health Connect is installed, supported, and ready to read. */
    suspend fun isAvailable(): Boolean

    suspend fun fetchSleepNights(
        start: Instant,
        end: Instant,
        zone: ZoneId,
    ): Map<LocalDate, SleepNightSummary>

    suspend fun fetchOvernightPhysiology(
        start: Instant,
        end: Instant,
        zone: ZoneId,
    ): Map<LocalDate, OvernightPhysiologySummary>
}
