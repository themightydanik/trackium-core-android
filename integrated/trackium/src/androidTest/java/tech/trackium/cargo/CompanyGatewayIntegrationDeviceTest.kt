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
        val route = JSONArray(listOf(JSONObject().put("name","Depot").put("latitude",50).put("longitude",30),
            JSONObject().put("name","Terminal").put("latitude",51).put("longitude",30)))
        val shipment = client.call("/v1/shipments","POST",JSONObject().put("name","Android fixture shipment")
            .put("device_id",device.getString("id")).put("route",route).put("conditions",
                JSONObject().put("temperature_min_c",0).put("temperature_max_c",8)))
        val path = "/v1/shipments/" + shipment.getString("id")
        client.call(path,"PATCH",JSONObject().put("name","Edited by Android")
            .put("expected_sequence",shipment.getString("event_sequence")))
        assertEquals("Edited by Android",client.call(path).getString("name"))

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
