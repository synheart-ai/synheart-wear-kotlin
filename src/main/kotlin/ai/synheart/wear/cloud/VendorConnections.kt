package ai.synheart.wear.cloud

import ai.synheart.wear.SynheartWearException
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.time.OffsetDateTime

/** State of a vendor connection on the wear service. */
enum class VendorConnectionStatus {
    /** The connection is working. */
    ACTIVE,

    /**
     * Disconnected. The service may still be retrying the revocation at the
     * vendor; do not offer a second disconnect.
     */
    REVOKED,

    /** Another user of the same app took over this vendor account. Offer to reconnect. */
    TRANSFERRED,

    /** A status this SDK version does not know. */
    UNKNOWN;

    internal companion object {
        fun parse(value: String?): VendorConnectionStatus = when (value) {
            "active" -> ACTIVE
            "revoked" -> REVOKED
            "transferred" -> TRANSFERRED
            else -> UNKNOWN
        }
    }
}

/**
 * One vendor connection of a user.
 *
 * @property vendor vendor name, for example `whoop` or `garmin`
 * @property projectId empty when the connection was made without a project
 * @property scopes OAuth scopes granted at the vendor
 */
data class VendorConnection(
    val vendor: String,
    val status: VendorConnectionStatus,
    val projectId: String = "",
    val scopes: List<String> = emptyList(),
    val connectedAt: Instant? = null,
    val updatedAt: Instant? = null,
)

/**
 * A device bound to a vendor connection.
 *
 * @property platform for example `android` or `ios`; null when not known
 * @property boundAt when this device completed the vendor authorization
 * @property current true for the device making the request; always false for a
 *   caller that authenticates with an API key
 */
data class VendorBoundDevice(
    val deviceId: String,
    val platform: String? = null,
    val boundAt: Instant? = null,
    val current: Boolean = false,
)

/**
 * A vendor connection and the devices bound to it.
 *
 * @property vendorUserId the account id at the vendor; null when not known
 * @property devices empty for a connection made before devices were bound
 */
data class VendorConnectionDevices(
    val vendor: String,
    val status: VendorConnectionStatus,
    val projectId: String = "",
    val vendorUserId: String? = null,
    val connectedAt: Instant? = null,
    val devices: List<VendorBoundDevice> = emptyList(),
) {
    /** The device making the request, when it is bound. */
    val currentDevice: VendorBoundDevice? get() = devices.firstOrNull { it.current }
}

/**
 * The wear service did not answer a connections request with a usable reply.
 *
 * @property statusCode HTTP status of the reply
 * @property body reply body, for logs and not for display
 */
class VendorConnectionsException(
    val statusCode: Int,
    val body: String,
) : SynheartWearException("The wear service did not return the connections (HTTP $statusCode)")

internal fun parseVendorConnections(statusCode: Int, body: String): List<VendorConnection> {
    val json = jsonObject(statusCode, body)
    return json.objects("connections").map {
        VendorConnection(
            vendor = it.string("vendor").orEmpty(),
            status = VendorConnectionStatus.parse(it.string("status")),
            projectId = it.string("project_id").orEmpty(),
            scopes = it.array("scopes").mapNotNull { s -> s.stringOrNull() },
            connectedAt = it.instant("connected_at"),
            updatedAt = it.instant("updated_at"),
        )
    }
}

/**
 * Null when there is no connection or this device is not bound to it; the
 * service answers both the same way.
 */
internal fun parseVendorConnectionDevices(statusCode: Int, body: String): VendorConnectionDevices? {
    if (statusCode == 404 && isConnectionNotFound(body)) return null
    val json = jsonObject(statusCode, body)
    return VendorConnectionDevices(
        vendor = json.string("vendor").orEmpty(),
        status = VendorConnectionStatus.parse(json.string("status")),
        projectId = json.string("project_id").orEmpty(),
        vendorUserId = json.string("vendor_user_id")?.ifEmpty { null },
        connectedAt = json.instant("connected_at"),
        devices = json.objects("devices").map {
            VendorBoundDevice(
                deviceId = it.string("device_id").orEmpty(),
                platform = it.string("platform")?.ifEmpty { null },
                boundAt = it.instant("bound_at"),
                current = it.string("current") == "true",
            )
        },
    )
}

private fun jsonObject(statusCode: Int, body: String): JsonObject {
    if (statusCode != 200) throw VendorConnectionsException(statusCode, body)
    val parsed = runCatching { JsonParser.parseString(body) }.getOrNull()
    return parsed as? JsonObject ?: throw VendorConnectionsException(statusCode, body)
}

private fun JsonElement.stringOrNull(): String? = if (isJsonPrimitive) asString else null

private fun JsonObject.string(key: String): String? = get(key)?.stringOrNull()

private fun JsonObject.array(key: String): List<JsonElement> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()

private fun JsonObject.objects(key: String): List<JsonObject> = array(key).filterIsInstance<JsonObject>()

private fun JsonObject.instant(key: String): Instant? =
    string(key)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
