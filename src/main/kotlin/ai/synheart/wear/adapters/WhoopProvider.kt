package ai.synheart.wear.adapters

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import ai.synheart.wear.SynheartWearException
import ai.synheart.wear.cloud.VendorCloud
import ai.synheart.wear.cloud.VendorConnection
import ai.synheart.wear.cloud.VendorConnectionDevices
import ai.synheart.wear.cloud.VendorConnectionsException
import ai.synheart.wear.cloud.VendorDisconnectException
import ai.synheart.wear.cloud.VendorDisconnectOutcome
import ai.synheart.wear.cloud.VendorDisconnectScope
import ai.synheart.wear.cloud.WearServiceAPI
import ai.synheart.wear.cloud.WearServiceClient
import ai.synheart.wear.cloud.connectedUserId
import ai.synheart.wear.config.CloudConfig
import ai.synheart.wear.models.DeviceAdapter
import ai.synheart.wear.models.MetricType
import ai.synheart.wear.models.WearMetrics
import ai.synheart.wear.models.WearMetricsBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.InternalSerializationApi
import java.text.SimpleDateFormat
import java.util.*

/**
 * WHOOP wearable device provider
 *
 * Handles OAuth connection and data fetching from WHOOP devices
 * via the Wear Service backend.
 *
 * Based on iOS Swift implementation for consistency across platforms.
 */
@OptIn(InternalSerializationApi::class)
class WhoopProvider internal constructor(
    private val context: Context,
    private val cloudConfig: CloudConfig,
    apiOverride: WearServiceAPI?
) : WearableProvider {

    constructor(context: Context, cloudConfig: CloudConfig) : this(context, cloudConfig, null)

    override val vendor: DeviceAdapter = DeviceAdapter.WHOOP

    private val api: WearServiceAPI = apiOverride ?: WearServiceClient.create(cloudConfig)
    private val cloud = VendorCloud("whoop", api, cloudConfig)
    private var userId: String? = null

    private val sharedPrefs: SharedPreferences by lazy {
        context.getSharedPreferences("synheart_whoop_${cloudConfig.appId}", Context.MODE_PRIVATE)
    }

    init {
        // Try to load existing user ID
        userId = loadUserId()
    }

    // ============= WearableProvider Interface =============

    override fun isConnected(): Boolean = userId != null

    override fun getUserId(): String? = userId

    /**
     * Start connecting the user's WHOOP account.
     *
     * Open the returned page in a browser. The wear service finishes the
     * sign-in and returns to [CloudConfig.redirectUri]; pass that deep link to
     * [handleDeepLinkCallback].
     */
    override suspend fun connect(): String = connect(userId = userId)

    /**
     * Start connecting, naming your own id for the user.
     *
     * @param userId your app's id for the user, or null to let the service choose
     */
    suspend fun connect(userId: String?): String = request("start the WHOOP sign-in") {
        cloud.authorizationUrl(userId)
    }

    /**
     * Not supported any more: the wear service exchanges the code itself and
     * returns to the app with the user id.
     *
     * @throws SynheartWearException always
     */
    @Deprecated("Pass the redirect to handleDeepLinkCallback(uri) instead.")
    override suspend fun connectWithCode(code: String, state: String, redirectUri: String): String =
        throw SynheartWearException(
            "WHOOP sign-in no longer returns a code. Pass the redirect to handleDeepLinkCallback(uri).",
        )

    /**
     * Mark [userId] as connected, for an app that reads the redirect itself
     * instead of passing it to [handleDeepLinkCallback].
     */
    fun markConnected(userId: String) {
        this.userId = userId
        saveUserId(userId)
    }

    /**
     * Read the redirect that ends the sign-in.
     *
     * @param uri the deep link your app was opened with
     * @return the connected user id, or null when [uri] is not such a redirect
     * @throws SynheartWearException when the sign-in failed
     */
    fun handleDeepLinkCallback(uri: Uri): String? {
        if (!uri.isHierarchical) return null
        return connectedUserId(
            vendor = "WHOOP",
            status = uri.getQueryParameter("status"),
            success = uri.getQueryParameter("success"),
            userId = uri.getQueryParameter("user_id"),
            error = uri.getQueryParameter("error"),
        )?.also(::markConnected)
    }

    /**
     * Remove the whole connection, on every device.
     *
     * @throws SynheartWearException when the service refused or could not be
     *   reached. The user then stays connected, so a retry is possible.
     */
    override suspend fun disconnect() {
        disconnect(VendorDisconnectScope.ALL)
    }

    /**
     * Disconnect, and say how the service accepted it.
     *
     * @param scope the whole connection, or only this device
     * @param deviceId this device's id. Needed for [VendorDisconnectScope.DEVICE]
     *   when authenticating with an API key; a signed request identifies the device.
     * @throws ai.synheart.wear.cloud.VendorDisconnectException when the service
     *   refused. The user then stays connected, because the connection may still exist.
     */
    suspend fun disconnect(
        scope: VendorDisconnectScope,
        deviceId: String? = null,
    ): VendorDisconnectOutcome = request("disconnect WHOOP") {
        val user = userId ?: return@request VendorDisconnectOutcome.ALREADY_DISCONNECTED
        cloud.disconnect(user, scope, deviceId).also {
            userId = null
            clearUserId()
        }
    }

    /**
     * The user's vendor connections, every vendor included. Empty when there
     * are none or nobody is connected. With a signed request, only the
     * connections this device completed.
     */
    suspend fun listConnections(): List<VendorConnection> = request("list connections") {
        userId?.let { cloud.connections(it) }.orEmpty()
    }

    /**
     * The devices bound to the user's WHOOP connection. Null when there is no
     * connection, or this device is not bound to it; the service answers both
     * the same way.
     */
    suspend fun listDevices(): VendorConnectionDevices? = request("list WHOOP devices") {
        userId?.let { cloud.devices(it) }
    }

    private suspend fun <T> request(what: String, block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: VendorDisconnectException) {
                throw e
            } catch (e: VendorConnectionsException) {
                throw e
            } catch (e: Exception) {
                throw SynheartWearException("Failed to $what: ${e.message}", e)
            }
        }

    override suspend fun fetchRecovery(
        startDate: Date?,
        endDate: Date?,
        limit: Int?,
        cursor: String?
    ): List<WearMetrics> {
        val user = requireUserId()

        return withContext(Dispatchers.IO) {
            try {
                val response = api.getRecoveryData(
                    vendor = "whoop",
                    userId = user,
                    appId = cloudConfig.appId,
                    start = startDate?.toRFC3339(),
                    end = endDate?.toRFC3339(),
                    limit = limit,
                    cursor = cursor,
                    projectId = cloudConfig.projectId
                )

                if (!response.isSuccessful) {
                    throw SynheartWearException(
                        "Failed to fetch recovery data: ${response.code()} ${response.message()}"
                    )
                }

                val envelope = response.body()
                    ?: throw SynheartWearException("Empty response from wear service")

                // Convert records to WearMetrics
                envelope.records.mapNotNull { record ->
                    convertDataRecordToMetrics(record, "recovery", "whoop", user)
                }
            } catch (e: Exception) {
                throw SynheartWearException("Failed to fetch recovery data: ${e.message}", e)
            }
        }
    }

    // ============= Additional Data Fetching Methods =============

    /**
     * Fetch sleep data from WHOOP
     */
    suspend fun fetchSleep(
        startDate: Date? = null,
        endDate: Date? = null,
        limit: Int? = null,
        cursor: String? = null
    ): List<WearMetrics> {
        val user = requireUserId()

        return withContext(Dispatchers.IO) {
            try {
                val response = api.getSleepData(
                    vendor = "whoop",
                    userId = user,
                    appId = cloudConfig.appId,
                    start = startDate?.toRFC3339(),
                    end = endDate?.toRFC3339(),
                    limit = limit,
                    cursor = cursor,
                    projectId = cloudConfig.projectId
                )

                if (!response.isSuccessful) {
                    throw SynheartWearException(
                        "Failed to fetch sleep data: ${response.code()} ${response.message()}"
                    )
                }

                val envelope = response.body()
                    ?: throw SynheartWearException("Empty response from wear service")

                envelope.records.mapNotNull { record ->
                    convertDataRecordToMetrics(record, "sleep", "whoop", user)
                }
            } catch (e: Exception) {
                throw SynheartWearException("Failed to fetch sleep data: ${e.message}", e)
            }
        }
    }

    /**
     * Fetch workout data from WHOOP
     */
    suspend fun fetchWorkouts(
        startDate: Date? = null,
        endDate: Date? = null,
        limit: Int? = null,
        cursor: String? = null
    ): List<WearMetrics> {
        val user = requireUserId()

        return withContext(Dispatchers.IO) {
            try {
                val response = api.getWorkoutData(
                    vendor = "whoop",
                    userId = user,
                    appId = cloudConfig.appId,
                    start = startDate?.toRFC3339(),
                    end = endDate?.toRFC3339(),
                    limit = limit,
                    cursor = cursor,
                    projectId = cloudConfig.projectId
                )

                if (!response.isSuccessful) {
                    throw SynheartWearException(
                        "Failed to fetch workout data: ${response.code()} ${response.message()}"
                    )
                }

                val envelope = response.body()
                    ?: throw SynheartWearException("Empty response from wear service")

                envelope.records.mapNotNull { record ->
                    convertDataRecordToMetrics(record, "workout", "whoop", user)
                }
            } catch (e: Exception) {
                throw SynheartWearException("Failed to fetch workout data: ${e.message}", e)
            }
        }
    }

    /**
     * Fetch cycle data from WHOOP
     */
    suspend fun fetchCycles(
        startDate: Date? = null,
        endDate: Date? = null,
        limit: Int? = null,
        cursor: String? = null
    ): List<WearMetrics> {
        val user = requireUserId()

        return withContext(Dispatchers.IO) {
            try {
                val response = api.getCycleData(
                    vendor = "whoop",
                    userId = user,
                    appId = cloudConfig.appId,
                    start = startDate?.toRFC3339(),
                    end = endDate?.toRFC3339(),
                    limit = limit,
                    cursor = cursor,
                    projectId = cloudConfig.projectId
                )

                if (!response.isSuccessful) {
                    throw SynheartWearException(
                        "Failed to fetch cycle data: ${response.code()} ${response.message()}"
                    )
                }

                val envelope = response.body()
                    ?: throw SynheartWearException("Empty response from wear service")

                envelope.records.mapNotNull { record ->
                    convertDataRecordToMetrics(record, "cycle", "whoop", user)
                }
            } catch (e: Exception) {
                throw SynheartWearException("Failed to fetch cycle data: ${e.message}", e)
            }
        }
    }

    // ============= Private Helper Methods =============

    /**
     * Convert a data record to WearMetrics
     * Matches iOS implementation logic
     */
    private fun convertDataRecordToMetrics(
        rawRecord: Map<String, Any>,
        dataType: String,
        vendor: String,
        userId: String
    ): WearMetrics? {
        try {
            val record = flattened(rawRecord)

            // Extract timestamp
            val timestamp = extractTimestamp(record) ?: System.currentTimeMillis()

            // Extract device ID
            val deviceId = extractString(record, listOf("device_id", "deviceId", "id"))
                ?: "${vendor}_${userId.take(8)}"

            // Build metrics based on data type
            val builder = WearMetrics.builder()
                .timestamp(timestamp)
                .deviceId(deviceId)
                .source("${vendor}_$dataType")
                .metaData("data_type", dataType)
                .metaData("vendor", vendor)

            when (dataType) {
                "recovery" -> extractRecoveryMetrics(record, builder)
                "sleep" -> extractSleepMetrics(record, builder)
                "workout" -> extractWorkoutMetrics(record, builder)
                "cycle" -> extractCycleMetrics(record, builder)
                else -> extractGenericMetrics(record, builder)
            }

            return builder.build()
        } catch (e: Exception) {
            android.util.Log.w("WhoopProvider", "Failed to convert record: ${e.message}")
            return null
        }
    }

    /**
     * WHOOP puts the numbers of a scored record under `score`, and a night's
     * stages one level deeper. Lift both up; a top-level value wins.
     */
    private fun flattened(record: Map<String, Any>): Map<String, Any> {
        val score = record["score"].asStringMap() ?: return record
        val stages = score["stage_summary"].asStringMap().orEmpty()
        return stages + score + (record - "score")
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asStringMap(): Map<String, Any>? =
        (this as? Map<String, Any?>)?.filterValues { it != null } as? Map<String, Any>

    /**
     * Extract timestamp from record (matches iOS logic)
     */
    private fun extractTimestamp(record: Map<String, Any>): Long? {
        val timestampKeys = listOf("timestamp", "created_at", "start_time", "end_time", "date", "time")

        for (key in timestampKeys) {
            val value = record[key] ?: continue

            when (value) {
                is String -> {
                    try {
                        // Try ISO8601 format
                        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                        formatter.timeZone = TimeZone.getTimeZone("UTC")
                        return formatter.parse(value)?.time
                    } catch (e: Exception) {
                        try {
                            // Try without milliseconds
                            val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                            formatter.timeZone = TimeZone.getTimeZone("UTC")
                            return formatter.parse(value)?.time
                        } catch (e: Exception) {
                            // Ignore and try next key
                        }
                    }
                }
                is Number -> return value.toLong()
            }
        }

        return null
    }

    /**
     * Extract string value from record
     */
    private fun extractString(record: Map<String, Any>, keys: List<String>): String? {
        for (key in keys) {
            val value = record[key]
            if (value is String) return value
        }
        return null
    }

    /**
     * Extract double value from record
     */
    private fun extractDouble(record: Map<String, Any>, keys: List<String>): Double? {
        for (key in keys) {
            val value = record[key] ?: continue
            when (value) {
                is Number -> return value.toDouble()
                is String -> value.toDoubleOrNull()?.let { return it }
            }
        }
        return null
    }

    /**
     * Extract recovery-specific metrics (matches iOS logic)
     */
    private fun extractRecoveryMetrics(record: Map<String, Any>, builder: WearMetricsBuilder) {
        // Recovery score
        extractDouble(record, listOf("score", "recovery_score", "recoveryScore"))?.let {
            builder.metaData("recovery_score", it.toString())
        }

        // HRV metrics
        extractDouble(record, listOf("hrv", "hrv_rmssd", "hrvRmssd", "rmssd", "hrv_rmssd_milli"))?.let {
            builder.metric(MetricType.HRV_RMSSD, it)
        }
        extractDouble(record, listOf("hrv_sdnn", "hrvSdnn", "sdnn"))?.let {
            builder.metric(MetricType.HRV_SDNN, it)
        }

        // Heart rate
        extractDouble(record, listOf("hr", "heart_rate", "heartRate", "resting_heart_rate", "restingHeartRate"))?.let {
            builder.metric(MetricType.HR, it)
        }

        // Strain
        extractDouble(record, listOf("strain", "strain_score", "strainScore"))?.let {
            builder.metaData("strain", it.toString())
        }
    }

    /**
     * Extract sleep-specific metrics (matches iOS logic)
     */
    private fun extractSleepMetrics(record: Map<String, Any>, builder: WearMetricsBuilder) {
        // Sleep duration (convert to hours)
        extractDouble(record, listOf("duration", "sleep_duration", "sleepDuration", "total_sleep_time", "totalSleepTime"))?.let {
            builder.metaData("sleep_duration_hours", (it / 3600.0).toString())
        }

        // Sleep efficiency
        extractDouble(record, listOf("efficiency", "sleep_efficiency", "sleepEfficiency"))?.let {
            builder.metaData("sleep_efficiency", it.toString())
        }

        // Sleep score
        extractDouble(record, listOf("score", "sleep_score", "sleepScore"))?.let {
            builder.metaData("sleep_score", it.toString())
        }

        // Sleep stages
        extractDouble(record, listOf("rem", "rem_duration", "remDuration"))?.let {
            builder.metaData("rem_duration_minutes", (it / 60.0).toString())
        }
        extractDouble(record, listOf("deep", "deep_duration", "deepDuration", "slow_wave", "slowWave"))?.let {
            builder.metaData("deep_duration_minutes", (it / 60.0).toString())
        }
        extractDouble(record, listOf("light", "light_duration", "lightDuration"))?.let {
            builder.metaData("light_duration_minutes", (it / 60.0).toString())
        }

        // A WHOOP night: milliseconds per stage, and percentages
        val stages = listOf(
            "rem_duration_minutes" to extractDouble(record, listOf("total_rem_sleep_time_milli")),
            "deep_duration_minutes" to extractDouble(record, listOf("total_slow_wave_sleep_time_milli")),
            "light_duration_minutes" to extractDouble(record, listOf("total_light_sleep_time_milli")),
        ).mapNotNull { (key, ms) -> ms?.let { key to it } }
        stages.forEach { (key, ms) -> builder.metaData(key, (ms / 60_000.0).toString()) }
        if (stages.isNotEmpty()) {
            builder.metaData("sleep_duration_hours", (stages.sumOf { it.second } / 3_600_000.0).toString())
        }
        extractDouble(record, listOf("sleep_efficiency_percentage"))?.let {
            builder.metaData("sleep_efficiency", it.toString())
        }
        extractDouble(record, listOf("sleep_performance_percentage"))?.let {
            builder.metaData("sleep_score", it.toString())
        }
    }

    /**
     * Extract workout-specific metrics (matches iOS logic)
     */
    private fun extractWorkoutMetrics(record: Map<String, Any>, builder: WearMetricsBuilder) {
        // Duration
        extractDouble(record, listOf("duration", "workout_duration", "workoutDuration"))?.let {
            builder.metaData("workout_duration_minutes", (it / 60.0).toString())
        }

        // Calories
        extractDouble(record, listOf("calories", "calories_burned", "caloriesBurned", "energy"))?.let {
            builder.metric(MetricType.CALORIES, it)
        }

        // Heart rate
        extractDouble(record, listOf("avg_hr", "avgHr", "average_heart_rate", "averageHeartRate"))?.let {
            builder.metric(MetricType.HR, it)
        }
        extractDouble(record, listOf("max_hr", "maxHr", "max_heart_rate", "maxHeartRate"))?.let {
            builder.metaData("max_hr", it.toString())
        }

        // Distance
        extractDouble(record, listOf("distance", "distance_meters", "distanceMeters"))?.let {
            builder.metric(MetricType.DISTANCE, it)
        }

        // Workout type
        extractString(record, listOf("type", "workout_type", "workoutType", "sport"))?.let {
            builder.metaData("workout_type", it)
        }
    }

    /**
     * Extract cycle-specific metrics (matches iOS logic)
     */
    private fun extractCycleMetrics(record: Map<String, Any>, builder: WearMetricsBuilder) {
        // Cycle day
        extractDouble(record, listOf("day", "cycle_day", "cycleDay"))?.let {
            builder.metaData("cycle_day", it.toString())
        }

        // Strain
        extractDouble(record, listOf("strain", "strain_score", "strainScore"))?.let {
            builder.metaData("strain", it.toString())
        }

        // Recovery
        extractDouble(record, listOf("recovery", "recovery_score", "recoveryScore"))?.let {
            builder.metaData("recovery_score", it.toString())
        }
    }

    /**
     * Extract generic metrics (fallback)
     */
    private fun extractGenericMetrics(record: Map<String, Any>, builder: WearMetricsBuilder) {
        for ((key, value) in record) {
            when (value) {
                is Number -> builder.metaData(key, value.toString())
                is String -> builder.metaData(key, value)
            }
        }
    }

    private fun requireUserId(): String =
        userId ?: throw SynheartWearException("Not connected to WHOOP. Call connect() first.")

    private fun saveUserId(userId: String) {
        sharedPrefs.edit().putString("user_id", userId).apply()
    }

    private fun loadUserId(): String? {
        return sharedPrefs.getString("user_id", null)
    }

    private fun clearUserId() {
        sharedPrefs.edit().remove("user_id").apply()
    }

    private fun Date.toRFC3339(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(this)
    }
}

