package ai.synheart.wear.cloud

import ai.synheart.wear.SynheartWearException

/** What a disconnect removes. */
enum class VendorDisconnectScope(internal val wire: String) {
    /**
     * The whole vendor connection: tokens are revoked at the vendor and every
     * device bound to it is unbound.
     */
    ALL("all"),

    /** Only this device's binding. The connection and its other devices stay. */
    DEVICE("device"),
}

/** What the wear service reported for a disconnect it accepted. */
enum class VendorDisconnectOutcome {
    /** The connection was removed. */
    DISCONNECTED,

    /** Only this device was unbound; the vendor connection itself stays. */
    DEVICE_UNBOUND,

    /**
     * The connection is off, and the service is still retrying the revocation
     * at the vendor. Treat it as disconnected.
     */
    REVOCATION_PENDING,

    /**
     * There was no connection to remove: it was already disconnected, belongs
     * to another project, or this device is not bound to it. Treat it as
     * disconnected.
     */
    ALREADY_DISCONNECTED,
}

/**
 * The wear service did not accept a disconnect, so the vendor connection may
 * still exist. Keep showing it as connected and let the user retry.
 *
 * @property vendor vendor name, for example `whoop`
 * @property statusCode HTTP status of the reply
 * @property body reply body, for logs and not for display
 */
class VendorDisconnectException(
    val vendor: String,
    val statusCode: Int,
    val body: String,
) : SynheartWearException("The wear service refused to disconnect $vendor (HTTP $statusCode)")

/**
 * The outcome of a disconnect reply, or null when the service did not accept
 * it. A 404 means already disconnected only when the service says so; a 404 of
 * the gateway (a route that does not exist) says nothing about the connection.
 */
internal fun vendorDisconnectOutcome(statusCode: Int, body: String): VendorDisconnectOutcome? =
    when (statusCode) {
        200 -> if (body.contains("device_unbound")) {
            VendorDisconnectOutcome.DEVICE_UNBOUND
        } else {
            VendorDisconnectOutcome.DISCONNECTED
        }
        204 -> VendorDisconnectOutcome.DISCONNECTED
        202 -> VendorDisconnectOutcome.REVOCATION_PENDING
        404 -> VendorDisconnectOutcome.ALREADY_DISCONNECTED.takeIf { isConnectionNotFound(body) }
        else -> null
    }

internal fun isConnectionNotFound(body: String): Boolean =
    body.contains("connection not found", ignoreCase = true)
