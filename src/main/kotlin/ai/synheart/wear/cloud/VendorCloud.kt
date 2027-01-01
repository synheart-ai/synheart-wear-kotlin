package ai.synheart.wear.cloud

import ai.synheart.wear.SynheartWearException
import ai.synheart.wear.cloud.models.ConnectRequest
import ai.synheart.wear.config.CloudConfig
import okhttp3.ResponseBody
import retrofit2.Response

/** Connecting, disconnecting and listing, which are the same for every vendor. */
internal class VendorCloud(
    private val vendor: String,
    private val api: WearServiceAPI,
    private val config: CloudConfig,
) {
    /** The page to open in a browser. The service finishes the sign-in and returns to the redirect URI. */
    suspend fun authorizationUrl(userId: String?): String {
        val response = api.connect(
            vendor,
            ConnectRequest(
                appId = config.appId,
                userId = userId?.ifEmpty { null },
                redirectUri = config.redirectUri.ifEmpty { null },
            ),
        )
        if (!response.isSuccessful) {
            throw SynheartWearException("the wear service answered ${response.code()} ${response.message()}")
        }
        return response.body()?.authorizationUrl?.ifEmpty { null }
            ?: throw SynheartWearException("the wear service sent no authorization URL")
    }

    suspend fun disconnect(
        userId: String,
        scope: VendorDisconnectScope,
        deviceId: String?,
    ): VendorDisconnectOutcome {
        val response = api.disconnect(
            vendor = vendor,
            userId = userId,
            appId = config.appId,
            scope = scope.wire,
            deviceId = deviceId?.ifEmpty { null },
        )
        val body = response.text()
        return vendorDisconnectOutcome(response.code(), body)
            ?: throw VendorDisconnectException(vendor, response.code(), body)
    }

    suspend fun connections(userId: String): List<VendorConnection> {
        val response = api.getConnections(config.appId, userId)
        return parseVendorConnections(response.code(), response.text())
    }

    suspend fun devices(userId: String): VendorConnectionDevices? {
        val response = api.getConnectionDevices(vendor, config.appId, userId)
        return parseVendorConnectionDevices(response.code(), response.text())
    }

    private fun Response<ResponseBody>.text(): String =
        (if (isSuccessful) body() else errorBody())?.string().orEmpty()
}

/**
 * The user id in the redirect that ends a sign-in, or null when the redirect
 * says nothing about one. Throws when the sign-in failed.
 */
internal fun connectedUserId(
    vendor: String,
    status: String?,
    success: String?,
    userId: String?,
    error: String?,
): String? {
    if ((status == "success" || success == "true") && !userId.isNullOrEmpty()) return userId
    if (status == "error" || success == "false" || error != null) {
        throw SynheartWearException("$vendor sign-in failed: ${error ?: "unknown error"}")
    }
    return null
}
