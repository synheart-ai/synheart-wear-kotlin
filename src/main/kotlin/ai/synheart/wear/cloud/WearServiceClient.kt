package ai.synheart.wear.cloud

import ai.synheart.wear.config.CloudConfig
import com.google.gson.GsonBuilder
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Builds the client every cloud provider talks to the wear service with. */
internal object WearServiceClient {

    fun create(config: CloudConfig): WearServiceAPI {
        val client = OkHttpClient.Builder()
            // Before the auth headers are added, so it never logs them.
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (config.enableDebugLogging) {
                        HttpLoggingInterceptor.Level.BODY
                    } else {
                        HttpLoggingInterceptor.Level.NONE
                    }
                },
            )
            .addInterceptor(AuthInterceptor(config))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(normalizedBaseUrl(config.baseUrl))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(GsonBuilder().setLenient().create()))
            .build()
            .create(WearServiceAPI::class.java)
    }

    /**
     * Retrofit needs a trailing slash to keep the base URL's path. The routes
     * carry the version, so a base URL that ends in it is accepted too.
     */
    fun normalizedBaseUrl(baseUrl: String): String =
        baseUrl.trim().trimEnd('/').removeSuffix("/v1") + "/"
}

/** Adds the signer's headers, or the app id and key without one. */
internal class AuthInterceptor(private val config: CloudConfig) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val signer = config.signRequest
        val headers = if (signer == null) {
            buildMap {
                if (config.appId.isNotEmpty()) put("x-app-id", config.appId)
                config.apiKey?.takeIf { it.isNotEmpty() }?.let { put("x-app-key", it) }
            }
        } else {
            val body = request.body?.let { b -> Buffer().also(b::writeTo).readByteArray() }
            try {
                runBlocking { signer.sign(request.method, request.url.toString(), body) }
            } catch (e: Exception) {
                // OkHttp only reports an IOException to the caller; anything else
                // would crash its thread.
                throw IOException("Could not sign the request: ${e.message}", e)
            }
        }
        val signed = request.newBuilder()
        headers.forEach { (name, value) -> signed.header(name, value) }
        return chain.proceed(signed.build())
    }
}
