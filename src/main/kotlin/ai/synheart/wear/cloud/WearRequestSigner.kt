package ai.synheart.wear.cloud

/**
 * Builds the authentication headers of one request to the wear service, for
 * example a device proof. When [ai.synheart.wear.config.CloudConfig.signRequest]
 * is set, its headers are sent instead of the app id and key.
 *
 * Called off the main thread, once per request.
 */
fun interface WearRequestSigner {
    /**
     * @param method HTTP method, upper case
     * @param url absolute request URL, query included
     * @param bodyBytes exactly the bytes sent, or null for a request without a body
     */
    suspend fun sign(method: String, url: String, bodyBytes: ByteArray?): Map<String, String>
}
