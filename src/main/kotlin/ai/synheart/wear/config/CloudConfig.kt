package ai.synheart.wear.config

import ai.synheart.wear.cloud.WearRequestSigner

/**
 * Configuration for cloud wearable integration
 *
 * @property baseUrl Base URL of the Synheart Wear Service backend, without the version
 * @property appId Application ID for multi-tenant support
 * @property redirectUri OAuth redirect URI for deep link callback (default: synheart://oauth/callback)
 * @property organizationId Organization ID (optional)
 * @property enableDebugLogging Enable HTTP debug logging
 * @property apiKey App key, sent with every request unless [signRequest] is set
 * @property projectId Project to read vendor data from (optional)
 * @property signRequest Signs each request instead of sending [appId] and [apiKey] as headers (optional)
 */
data class CloudConfig(
    val baseUrl: String = "https://api.synheart.ai/wear",
    val appId: String,
    val redirectUri: String = "synheart://oauth/callback",
    val organizationId: String? = null,
    val enableDebugLogging: Boolean = false,
    val apiKey: String? = null,
    val projectId: String? = null,
    val signRequest: WearRequestSigner? = null,
) {
    /** Without the key, so logging a config never leaks it. */
    override fun toString(): String =
        "CloudConfig(baseUrl=$baseUrl, appId=$appId, redirectUri=$redirectUri, " +
            "organizationId=$organizationId, enableDebugLogging=$enableDebugLogging, " +
            "apiKey=${if (apiKey.isNullOrEmpty()) "none" else "set"}, projectId=$projectId, " +
            "signRequest=${if (signRequest == null) "none" else "set"})"
}
