package tech.trackium.cargo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.time.Instant
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Sends real Keystore signatures to the pinned Gateway through a local test fixture. */
@RunWith(AndroidJUnit4::class)
class CompanyGatewayIntegrationDeviceTest {
    @Test fun mergedGatewayAcceptsTheAndroidClient() {
        val fixturePort = InstrumentationRegistry.getArguments().getString("gatewayFixturePort")
        assumeNotNull(fixturePort)
        require(fixturePort!!.matches(Regex("[0-9]{4,5}")))
        val fixture = "http://127.0.0.1:$fixturePort"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient.Builder().followRedirects(false).build()
        val gatewayHttp = http.newBuilder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals(OfficialDeviceAccess.origin.toHttpUrl().host,req.url.host)
            val url = (fixture + req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")).toHttpUrl()
            chain.proceed(req.newBuilder().url(url).build())
        }.build()
        val client = CompanyGateway(SecureStore(context),gatewayHttp)
        client.disconnect()
        val qr = ownerAction(http,fixture,"invite",JSONObject()).toString()
        val invitation = client.inspect(qr)
        assertEquals("Android integration fixture",invitation.name)
        client.register(invitation)
        assertEquals(409,(runCatching { client.claim(invitation) }.exceptionOrNull() as CompanyFailure).status)
        ownerAction(http,fixture,"approve",JSONObject().put("id",invitation.id).put("fingerprint",client.fingerprint()))
        client.claim(invitation)
        assertEquals("owner",client.call("/v1/session").getString("role"))

        val device = client.call("/v1/account/device","POST",JSONObject().put("label","Android test tracker"))
        val stops = listOf(JSONObject().put("latitude",0).put("longitude",0),
            JSONObject().put("latitude",0).put("longitude",0.001))
        val route = JSONArray(stops.mapIndexed { index, point -> JSONObject(point.toString()).put("name","Stop ${index + 1}") })
        val shipment = client.call("/v1/shipments","POST",JSONObject().put("name","Android fixture shipment")
            .put("device_id",device.getString("id")).put("route",route).put("conditions",
                JSONObject().put("temperature_min_c",0).put("temperature_max_c",8)))
        val path = "/v1/shipments/" + shipment.getString("id")
        client.call(path,"PATCH",JSONObject().put("name","Edited by Android")
            .put("expected_sequence",shipment.getString("event_sequence")))
        val details = client.call(path)
        assertEquals("Edited by Android",details.getString("name"))
        val calculation = CompanyProtocol.calculation(stops,"auto")
        assertEquals("polyline6",client.call("/v1/routes/calculate","POST",calculation).getJSONObject("route").getString("geometry_format"))
        val revisions = "$path/road-routes"
        val proposal = client.call(revisions,"POST",JSONObject().put("expected_generation",0)
            .put("request_id",UUID.randomUUID().toString()).put("calculation",calculation))
        val revision = proposal.getJSONObject("revision").getString("id")
        client.call("$revisions/$revision/approve","POST",JSONObject().put("expected_generation",1))
        client.call("$revisions/$revision/activate","POST",JSONObject().put("expected_generation",2))
        assertEquals(revision,client.call("$revisions/active").getString("active_revision_id"))
        client.call("$path/transitions","POST",JSONObject().put("status","active"))
        val occurred = java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now())
        val arrival = client.call("$path/operations","POST",JSONObject().put("kind","arrival")
            .put("request_id",UUID.randomUUID().toString()).put("expected_version",0).put("occurred_at",occurred)
            .put("reason","checkpoint_activity").put("checkpoint_id",details.getJSONArray("checkpoints").getJSONObject(0).getString("id")))
        assertEquals("MANUAL_USER",arrival.getJSONObject("event").getString("source"))
        assertEquals("arrival",client.call("$path/operations").getJSONArray("events").getJSONObject(0).getString("kind"))

        val secure = SecureStore(context)
        secure.write("company-connection",client.state().put("expires",1L))
        val restarted = CompanyGateway(SecureStore(context),gatewayHttp)
        assertEquals("Edited by Android",restarted.call(path).getString("name"))
        restarted.disconnect()
        assertFalse(restarted.connected())
        assertFalse(restarted.state().has("session"))
    }

    private fun ownerAction(http: OkHttpClient, fixture: String, action: String, body: JSONObject): JSONObject {
        val request = Request.Builder().url("$fixture/fixture/$action")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return http.newCall(request).execute().use {
            assertTrue("Owner fixture failed to $action (${it.code})",it.isSuccessful)
            JSONObject(requireNotNull(it.body).string())
        }
    }
}
