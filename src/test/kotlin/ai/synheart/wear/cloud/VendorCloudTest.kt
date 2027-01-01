package ai.synheart.wear.cloud

import ai.synheart.wear.SynheartWearException
import ai.synheart.wear.adapters.GarminProvider
import ai.synheart.wear.adapters.WhoopProvider
import ai.synheart.wear.config.CloudConfig
import ai.synheart.wear.models.MetricType
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cloud providers against a real HTTP server, through the client apps get. */
class VendorCloudTest {

    private val server = MockWebServer()
    private val context = mockk<Context>()
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)
    private val prefs = mockk<SharedPreferences>()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        server.start()
        every { context.getSharedPreferences(any(), any()) } returns prefs
        every { prefs.edit() } returns editor
        every { editor.putString(any(), any()) } returns editor
        every { editor.remove(any()) } returns editor
        every { prefs.getString(any(), any()) } returns null
        every { prefs.getString("user_id", null) } returns "u1"
    }

    @After
    fun tearDown() {
        server.shutdown()
        unmockkAll()
    }

    private fun config(signer: WearRequestSigner? = null, projectId: String? = null) = CloudConfig(
        baseUrl = server.url("/wear").toString(),
        appId = "app1",
        apiKey = "key1",
        projectId = projectId,
        signRequest = signer,
    )

    private fun whoop(config: CloudConfig = config()) = WhoopProvider(context, config)

    private fun reply(code: Int, body: String = "") {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    }

    private fun sent(): RecordedRequest = server.takeRequest()

    private fun redirect(vararg query: Pair<String, String>): Uri = mockk {
        every { isHierarchical } returns true
        every { getQueryParameter(any()) } answers { query.toMap()[firstArg()] }
    }

    // ── requests ──

    @Test
    fun `the default address keeps its path`() {
        assertEquals("https://api.synheart.ai/wear/", WearServiceClient.normalizedBaseUrl(CloudConfig(appId = "a").baseUrl))
        assertEquals("https://h/wear/", WearServiceClient.normalizedBaseUrl("https://h/wear/v1/"))
        // Retrofit used to reject it here
        WhoopProvider(context, CloudConfig(appId = "a"))
    }

    @Test
    fun `connect asks the service with the app id and key`() = runBlocking {
        reply(200, """{"authorization_url":"https://vendor/login","state":"s"}""")

        assertEquals("https://vendor/login", whoop().connect("me"))

        val request = sent()
        assertEquals("POST", request.method)
        assertEquals("/wear/v1/auth/connect/whoop", request.path)
        assertEquals("app1", request.getHeader("x-app-id"))
        assertEquals("key1", request.getHeader("x-app-key"))
        val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals("app1", body["app_id"].asString)
        assertEquals("me", body["user_id"].asString)
        assertEquals("synheart://oauth/callback", body["redirect_uri"].asString)
    }

    @Test
    fun `a signer replaces the key and sees the exact request`() = runBlocking {
        reply(200, """{"authorization_url":"https://vendor/login"}""")
        lateinit var seen: Triple<String, String, ByteArray?>
        val signer = WearRequestSigner { method, url, body ->
            seen = Triple(method, url, body)
            mapOf("x-proof" to "signed")
        }

        GarminProvider(context, config(signer)).connect()

        val request = sent()
        assertEquals("signed", request.getHeader("x-proof"))
        assertNull(request.getHeader("x-app-key"))
        assertNull(request.getHeader("x-app-id"))
        assertEquals("POST", seen.first)
        assertEquals(server.url("/wear/v1/auth/connect/garmin").toString(), seen.second)
        assertContentEquals(request.body.readByteArray(), seen.third)
    }

    @Test
    fun `a failing signer is an ordinary error and sends nothing`(): Unit = runBlocking {
        val provider = whoop(config(signer = { _, _, _ -> error("no device key") }))
        val e = assertFailsWith<SynheartWearException> { provider.fetchSleep() }
        assertTrue(e.message!!.contains("no device key"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a config never prints its key`() {
        assertFalse(config().toString().contains("key1"))
    }

    // ── redirect ──

    @Test
    fun `the redirect connects the user`() {
        every { prefs.getString("user_id", null) } returns null
        val provider = whoop()
        assertEquals("u9", provider.handleDeepLinkCallback(redirect("success" to "true", "user_id" to "u9")))
        assertEquals("u9", provider.getUserId())
        verify { editor.putString("user_id", "u9") }
    }

    @Test
    fun `a failed or unrelated redirect connects nobody`() {
        every { prefs.getString("user_id", null) } returns null
        val provider = whoop()
        val e = assertFailsWith<SynheartWearException> {
            provider.handleDeepLinkCallback(redirect("status" to "error", "error" to "access_denied"))
        }
        assertTrue(e.message!!.contains("access_denied"))
        assertNull(provider.handleDeepLinkCallback(redirect("page" to "home")))
        assertFalse(provider.isConnected())
    }

    // ── disconnect ──

    private fun disconnectWith(code: Int, body: String): Pair<VendorDisconnectOutcome, WhoopProvider> = runBlocking {
        reply(code, body)
        val provider = whoop()
        provider.disconnect(VendorDisconnectScope.ALL) to provider
    }

    @Test
    fun `every accepted disconnect signs the user out`() {
        val replies = listOf(
            Triple(200, """{"status":"disconnected"}""", VendorDisconnectOutcome.DISCONNECTED),
            Triple(202, """{"status":"revocation_pending"}""", VendorDisconnectOutcome.REVOCATION_PENDING),
            Triple(404, """{"error":"connection not found"}""", VendorDisconnectOutcome.ALREADY_DISCONNECTED),
        )
        for ((code, body, outcome) in replies) {
            val (actual, provider) = disconnectWith(code, body)
            assertEquals(outcome, actual)
            assertFalse(provider.isConnected())
            val request = sent()
            assertEquals("DELETE", request.method)
            assertEquals("/wear/v1/whoop/oauth/disconnect?user_id=u1&app_id=app1&scope=all", request.path)
        }
    }

    @Test
    fun `a refused disconnect keeps the user connected`(): Unit = runBlocking {
        for ((code, body) in listOf(404 to "404 page not found", 401 to "{}", 500 to "")) {
            reply(code, body)
            val provider = whoop()
            val e = assertFailsWith<VendorDisconnectException> { provider.disconnect() }
            assertEquals(code, e.statusCode)
            assertEquals("u1", provider.getUserId())
        }
        verify(exactly = 0) { editor.remove("user_id") }
    }

    @Test
    fun `one device can be unbound`() = runBlocking {
        reply(200, """{"status":"device_unbound"}""")
        val outcome = GarminProvider(context, config()).disconnect(VendorDisconnectScope.DEVICE, deviceId = "d1")
        assertEquals(VendorDisconnectOutcome.DEVICE_UNBOUND, outcome)
        assertEquals("/wear/v1/garmin/oauth/disconnect?user_id=u1&app_id=app1&scope=device&device_id=d1", sent().path)
    }

    // ── lists ──

    @Test
    fun `connections are listed, an unknown status included`() = runBlocking {
        reply(
            200,
            """{"connections":[
              {"vendor":"whoop","status":"active","project_id":"p","scopes":["read:sleep"],"connected_at":"2026-12-16T10:00:00Z"},
              {"vendor":"garmin","status":"paused","connected_at":null}]}""",
        )
        val list = whoop().listConnections()
        assertEquals("/wear/v1/connections?app_id=app1&user_id=u1", sent().path)
        assertEquals(listOf(VendorConnectionStatus.ACTIVE, VendorConnectionStatus.UNKNOWN), list.map { it.status })
        assertEquals(Instant.parse("2026-12-16T10:00:00Z"), list[0].connectedAt)
        assertEquals(listOf("read:sleep"), list[0].scopes)
        assertNull(list[1].connectedAt)
    }

    @Test
    fun `devices are listed, with this one marked`() = runBlocking {
        reply(
            200,
            """{"vendor":"whoop","status":"active","vendor_user_id":42,"devices":[
              {"device_id":"d1","platform":"ios","current":false},
              {"device_id":"d2","platform":"","bound_at":"2026-12-16T10:00:00+03:00","current":true}]}""",
        )
        val devices = whoop().listDevices()!!
        assertEquals("/wear/v1/connections/whoop/devices?app_id=app1&user_id=u1", sent().path)
        assertEquals("42", devices.vendorUserId)
        assertEquals("d2", devices.currentDevice?.deviceId)
        assertNull(devices.currentDevice?.platform)
        assertEquals(Instant.parse("2026-12-16T07:00:00Z"), devices.currentDevice?.boundAt)
    }

    @Test
    fun `no connection is null, a missing route is an error`(): Unit = runBlocking {
        reply(404, """{"error":"Connection not found"}""")
        assertNull(whoop().listDevices())
        reply(404, "404 page not found")
        assertEquals(404, assertFailsWith<VendorConnectionsException> { whoop().listDevices() }.statusCode)
        reply(200, "<html>")
        assertFailsWith<VendorConnectionsException> { whoop().listConnections() }
    }

    // ── data ──

    @Test
    fun `a Garmin backfill names its dates as the service expects`() = runBlocking {
        reply(202, """{"status":"accepted"}""")
        val start = java.util.Date.from(Instant.parse("2026-12-01T00:00:00Z"))
        val end = java.util.Date.from(Instant.parse("2026-12-02T00:00:00Z"))
        assertTrue(GarminProvider(context, config()).requestBackfill(GarminProvider.SummaryType.SLEEPS, start, end))
        val request = sent()
        assertEquals("/wear/v1/garmin/backfill/u1/sleeps", request.path)
        val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals("2026-12-01T00:00:00Z", body["start_time"].asString)
        assertEquals("2026-12-02T00:00:00Z", body["end_time"].asString)
    }

    @Test
    fun `a scored WHOOP recovery gives HRV and heart rate`() = runBlocking {
        reply(
            200,
            """{"data":[{"cycle_id":1,"created_at":"2026-12-16T06:00:00Z","score_state":"SCORED",
              "score":{"recovery_score":61,"resting_heart_rate":52,"hrv_rmssd_milli":48.5,"spo2_percentage":null}}]}""",
        )
        val metrics = whoop(config(projectId = "p1")).fetchRecovery(null, null, 1, null).single()
        assertEquals("/wear/v1/whoop/data/u1/recovery?app_id=app1&limit=1&project_id=p1", sent().path)
        assertEquals(48.5, metrics.getMetric(MetricType.HRV_RMSSD))
        assertEquals(52.0, metrics.getMetric(MetricType.HR))
        assertEquals("61.0", metrics.meta["recovery_score"])
    }

    @Test
    fun `a scored WHOOP night gives its stages`() = runBlocking {
        reply(
            200,
            """{"records":[{"start":"2026-12-16T00:00:00Z","score":{"sleep_performance_percentage":88,
              "sleep_efficiency_percentage":91.5,"stage_summary":{"total_light_sleep_time_milli":14400000,
              "total_slow_wave_sleep_time_milli":5400000,"total_rem_sleep_time_milli":7200000}}}]}""",
        )
        val meta = whoop().fetchSleep().single().meta
        assertEquals("7.5", meta["sleep_duration_hours"])
        assertEquals("120.0", meta["rem_duration_minutes"])
        assertEquals("90.0", meta["deep_duration_minutes"])
        assertEquals("88.0", meta["sleep_score"])
        assertEquals("91.5", meta["sleep_efficiency"])
    }
}
