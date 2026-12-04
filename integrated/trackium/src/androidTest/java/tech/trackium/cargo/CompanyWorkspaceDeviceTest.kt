package tech.trackium.cargo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import tech.trackium.designsystem.ThemePreference

@RunWith(AndroidJUnit4::class)
class CompanyWorkspaceDeviceTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrument.targetContext.applicationContext as Application
    private val id = "00000000-0000-4000-8000-000000000001"
    private val tenant = "00000000-0000-4000-8000-000000000002"
    private val ship = "00000000-0000-4000-8000-000000000003"
    private val tracker = "00000000-0000-4000-8000-000000000004"
    private val invitation = "A".repeat(43)
    private var session = "B".repeat(43)
    private var revoked = false
    private var denied = false
    private var approved = false
    private var signedWrites = 0
    private var name = "North depot delivery"
    private val nonces = mutableSetOf<String>()

    @Test fun platformKeystoreSignedLifecycleAndWorkspaceScreens() {
        TrackiumCoreAccess.install { true }
        val installed = TrackiumRuntime::class.java.getDeclaredField("controller").apply { isAccessible = true }
        try {
            val controller = AppController.withCompanyClient(app) { store -> CompanyGateway(store, fixture()) }
            installed.set(null,controller)
            val gateway = controller.company
            gateway.disconnect()
            captureWorkspace(controller,"light-disconnected")
            val qr = """{"type":"trackium-core-company","version":2,"origin":"${OfficialDeviceAccess.origin}","invitation":"$invitation"}"""
            assertTrue(runCatching { gateway.inspect(qr.replace("production","untrusted")) }.isFailure)
            val modules = QRCodeWriter().encode(qr,BarcodeFormat.QR_CODE,480,480)
            val pixels = IntArray(480 * 480) { if (modules[it % 480,it / 480]) 0xff000000.toInt() else -1 }
            val decoded = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(480,480,pixels)))).text
            val offer = gateway.inspect(decoded)
            assertEquals("Northline Logistics", offer.name)
            captureScanner()
            gateway.register(offer)
            captureWorkspace(controller,"light-pending", "Company")
            assertEquals(409, (runCatching { gateway.claim(offer) }.exceptionOrNull() as CompanyFailure).status)
            approved = true
            gateway.claim(offer)
            val reopened = CompanyGateway(SecureStore(app), fixture())
            assertEquals("Northline Logistics", reopened.name())
            val forcedRenewal = reopened.state().put("expires",1L)
            SecureStore(app).write("company-connection",forcedRenewal)
            assertEquals(ship,reopened.call("/v1/shipments?limit=30").getJSONArray("shipments").getJSONObject(0).getString("id"))
            val created = reopened.call("/v1/shipments","POST",JSONObject().put("name","Created on Android"))
            assertEquals(ship,created.getString("id"))
            reopened.call("/v1/shipments/$ship","PATCH",JSONObject().put("name","North depot delivery"))
            assertEquals(2,signedWrites)
            exerciseNavigation()
            captureWorkspace(controller,"light-connected")
            captureWorkspace(controller,"light-shipments","Shipments")
            captureWorkspace(controller,"light-shipment","Shipment",ship)
            captureWorkspace(controller,"light-routes-checkpoints","Shipment",ship, section = "Route")
            captureWorkspace(controller,"light-operations","Shipment",ship, section = "Operations")
            captureWorkspace(controller,"light-fleet","Fleet",ship)
            captureWorkspace(controller,"light-devices","Devices")
            captureWorkspace(controller,"light-device","Device", device = tracker)
            captureWorkspace(controller,"light-activity","Activity",ship)
            captureWorkspace(controller,"light-evidence","Evidence",ship)
            captureWorkspace(controller,"light-minima","Minima")
            captureWorkspace(controller,"light-settings","Settings")
            captureWorkspace(controller,"light-more","More")
            ThemePreference.set(app,"dark")
            captureWorkspace(controller,"dark-connected")
            captureWorkspace(controller,"dark-fleet","Fleet",ship)
            captureWorkspace(controller,"dark-more","More")
            captureWorkspace(controller,"dark-shipments","Shipments")
            captureWorkspace(controller,"dark-shipment","Shipment",ship)
            captureWorkspace(controller,"dark-operations","Shipment",ship,section = "Operations")
            captureWorkspace(controller,"dark-devices","Devices")
            captureWorkspace(controller,"dark-activity","Activity",ship)
            captureWorkspace(controller,"dark-evidence","Evidence",ship)
            captureWorkspace(controller,"dark-settings","Settings")
            denied = true
            assertEquals(401,(runCatching { reopened.call("/v1/session") }.exceptionOrNull() as CompanyFailure).status)
            assertFalse(reopened.connected())
            denied = false
            reopened.register(reopened.inspect(qr))
            reopened.claim(offer.copy(expires = reopened.pending()!!.expires))
            reopened.disconnect()
            assertTrue(revoked)
            assertFalse(reopened.connected())
        } finally {
            installed.set(null,null)
            ThemePreference.set(app,"system")
            TrackiumCoreAccess.install { false }
        }
    }

    private fun exerciseNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun press(name: String) {
                val deadline = SystemClock.elapsedRealtime() + 5000
                var clicked = false
                while (!clicked && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { activity ->
                        val root = activity.findViewById<View>(android.R.id.content)
                        val target = descend(root).firstOrNull {
                            it.isClickable && (it.contentDescription?.toString()?.substringBefore(". ") == name ||
                                (it as? TextView)?.text == name)
                        }
                        clicked = target?.performClick() == true
                    }
                    if (!clicked) SystemClock.sleep(50)
                }
                assertTrue("Unable to open $name", clicked)
            }
            press("More")
            press("Settings")
            @Suppress("DEPRECATION")
            scenario.onActivity { it.onBackPressed() }
            press("Shipments")
            press(name)
            press("Operations")
            scenario.recreate()
            press("Route")
            @Suppress("DEPRECATION")
            scenario.onActivity { it.onBackPressed() }
            press(name)
            press("Overview")
        }
    }

    private fun captureScanner() {
        instrument.uiAutomation.grantRuntimePermission(app.packageName,android.Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                com.google.zxing.integration.android.IntentIntegrator(activity).apply {
                    setRequestCode(CompanyWorkspace.SCAN_REQUEST)
                    setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
                    setPrompt("Scan a Trackium company invitation")
                    setBeepEnabled(false)
                    initiateScan()
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 5000
            var scanner: android.app.Activity? = null
            do {
                instrument.runOnMainSync {
                    scanner = ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .firstOrNull { it is com.journeyapps.barcodescanner.CaptureActivity }
                }
                if (scanner == null) SystemClock.sleep(100)
            } while (scanner == null && SystemClock.elapsedRealtime() < deadline)
            val capture = requireNotNull(scanner) { "QR scanner did not open" }
            val dir = File(app.getExternalFilesDir(null),"core-review").apply { mkdirs() }
            val image = requireNotNull(instrument.uiAutomation.takeScreenshot())
            File(dir,"light-qr-scanner.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
            instrument.runOnMainSync { capture.finish() }
            instrument.waitForIdleSync()
        }
    }

    private fun captureWorkspace(controller: AppController, filename: String, page: String = "Home",
        shipment: String? = null, device: String? = null, section: String = "Overview") {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val settle = SystemClock.elapsedRealtime() + 5000
            while (controller.busy.get() && SystemClock.elapsedRealtime() < settle) SystemClock.sleep(50)
            instrument.waitForIdleSync()
            lateinit var workspace: CompanyWorkspace
            scenario.onActivity { activity ->
                workspace = CompanyWorkspace(activity,controller) {}
                workspace.restore(android.os.Bundle().apply {
                    putString("company.page",page)
                    putString("company.shipment",shipment)
                    putString("company.device",device)
                    putString("company.section",section)
                })
                workspace.resume()
            }
            val deadline = SystemClock.elapsedRealtime() + 5000
            var loaded = false
            do {
                instrument.waitForIdleSync()
                scenario.onActivity { activity ->
                    val root = activity.findViewById<ViewGroup>(android.R.id.content)
                    loaded = labels(root).any { it == page } &&
                        (!controller.company.connected() || page in listOf("Settings","Minima","More") ||
                            labels(root).any { it.contains("Gateway · updated") })
                }
                if (!loaded) SystemClock.sleep(100)
            } while (!loaded && SystemClock.elapsedRealtime() < deadline)
            assertTrue("Native workspace did not load $page",loaded)
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val data = labels(root)
                if (page == "Shipment") {
                    val heading = when (section) {
                        "Route" -> "Road routes"
                        "Operations" -> "Operational reports"
                        else -> "Shipment actions"
                    }
                    assertTrue("Missing shipment section $section", heading in data)
                }
                if (page == "Device") assertTrue("Position observations" in data)
                if (page == "Fleet") {
                    assertTrue(data.any { it.contains("Calculated road route") })
                    assertTrue(data.any { it.startsWith("GNSS ·") })
                    assertTrue(data.any { it.startsWith("Approximate Cell/LBS ·") })
                }
                if (page == "Evidence") {
                    assertTrue("TEST ONLY" in data)
                    assertTrue("Publication · pending" in data)
                }
                val image = Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(image))
                val dir = File(activity.getExternalFilesDir(null),"core-review").apply { mkdirs() }
                File(dir,"$filename.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
                image.recycle()
                workspace.pause()
            }
        }
    }

    private fun descend(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descend(view.getChildAt(i)))
    }

    private fun labels(view: View): List<String> = when (view) {
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        is TextView -> listOf(view.text.toString())
        else -> emptyList()
    }

    private fun scopes() = JSONArray(listOf("read","shipments","admin","publish","simulate"))
    private fun expiry() = Instant.now().plusSeconds(180).toString()
    private fun access() = JSONObject().put("id",id).put("tenant_id",tenant).put("role","owner")
        .put("scopes",scopes()).put("expires_at",expiry())

    private fun fixture(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        val body = Buffer().also { req.body?.writeTo(it) }.readByteArray()
        val payload = body.toString(Charsets.UTF_8)
        val json = if (payload.isEmpty()) JSONObject() else JSONObject(payload)
        var status = 200
        val result = when (path) {
            "/v1/core-company/inspect" -> {
                assertEquals(invitation,json.getString("invitation"))
                access().put("origin",OfficialDeviceAccess.origin).put("audience",CompanyProtocol.audience)
                    .put("company_name","Northline Logistics")
            }
            "/v1/core-company/register", "/v1/core-company/claim", "/v1/core-company/renew" -> {
                val operation = path.substringAfterLast('/')
                val key = json.getString("public_key")
                verify(key,json.getString("signature"),operation,json.getString("nonce"),
                    json.getLong("timestamp"),json.getString("payload"))
                when {
                    operation == "register" -> JSONObject().put("id",id).put("fingerprint",
                        CompanyProtocol.hash(Base64.getUrlDecoder().decode(key)))
                    operation == "claim" && !approved -> JSONObject().put("error","Waiting for approval").also { status = 409 }
                    operation == "renew" && (denied || !approved || revoked) -> JSONObject().also { status = 401 }
                    else -> {
                        if (operation == "renew") session = "C".repeat(43)
                        access().put("session",session)
                    }
                }
            }
            else -> {
                val token = requireNotNull(req.header("X-Trackium-Core-Session"))
                assertEquals(session,token)
                val target = path + (req.url.encodedQuery?.let { "?$it" } ?: "")
                verify(req.header("X-Trackium-Core-Key")!!,req.header("X-Trackium-Core-Signature")!!,
                    "request",req.header("X-Trackium-Core-Nonce")!!,req.header("X-Trackium-Core-Time")!!.toLong(),
                    listOf(id,tenant,hash(session.toByteArray()),req.method,target,hash(body)).joinToString("\n"))
                if (denied || revoked) JSONObject().also { status = 401 }
                else if (req.method == "DELETE" && path == "/v1/session") {
                    assertEquals(0,body.size)
                    revoked = true
                    JSONObject().put("revoked",true)
                } else {
                    if (req.method in setOf("POST","PATCH")) {
                        name = json.getString("name")
                        signedWrites++
                    }
                    logistics(path)
                }
            }
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
            .body(result.toString().toResponseBody()).build()
    }.build()

    private fun hash(value: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(it) }

    private fun verify(key: String, signature: String, operation: String, nonce: String, at: Long, payload: String) {
        assertTrue("Each HTTP attempt uses a unique nonce",synchronized(nonces) { nonces.add(nonce) })
        val decoder = Base64.getUrlDecoder()
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoder.decode(key)))
        val digest = hash(payload.toByteArray())
        val signed = listOf("trackium-core-device-v1","trackium:core-company:v2:" + OfficialDeviceAccess.origin,
            operation,nonce,at.toString(),digest).joinToString("\n").toByteArray()
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(signed)
            verify(decoder.decode(signature))
        })
    }

    private fun logistics(path: String): JSONObject {
        val start = JSONObject().put("name","Depot").put("latitude",0).put("longitude",0)
        val end = JSONObject().put("name","Terminal").put("latitude",0).put("longitude",0.001)
        val points = JSONArray(listOf(start,end))
        val shipment = JSONObject().put("id",ship).put("name",name).put("status","draft")
            .put("device_id",tracker).put("route",points).put("checkpoints",points)
            .put("event_sequence",1).put("workspace_version",0).put("source_trust","unverified")
        val observedAt = Instant.now().minusSeconds(45).toString()
        val cell = JSONObject().put("status","resolved").put("fresh",true)
            .put("received_at",observedAt).put("resolved_at",observedAt).put("measured_at",observedAt)
            .put("position",JSONObject().put("source","cell").put("trust","unverified")
                .put("latitude",0.00025).put("longitude",0.0007).put("accuracy_m",34))
        val device = JSONObject().put("id",tracker).put("label","Northline tracker").put("mode","real")
            .put("enabled",true).put("last_cell_position",cell)
        val fix = JSONObject().put("trust","unverified").put("occurred_at",observedAt).put("received_at",observedAt)
            .put("gps",JSONObject().put("latitude",-0.00015).put("longitude",0.00045))
        val summary = JSONObject().put("distance_m",110).put("estimated_duration_s",20)
        val leg = JSONObject().put("shape","???o}@")
        val route = JSONObject(summary.toString()).put("geometry_format","polyline6").put("legs",JSONArray(listOf(leg)))
        val calculation = JSONObject().put("profile","auto").put("route",route).put("calculated_at",expiry())
            .put("graph",JSONObject().put("id","1".repeat(64)).put("engine_version","3.6.3").put("osm_snapshot","2026-01-01"))
        return when (path) {
            "/v1/session" -> access()
            "/v1/shipments" -> JSONObject().put("id",ship).put("shipments",JSONArray(listOf(shipment)))
            "/v1/shipments/$ship" -> shipment
            "/v1/shipments/$ship/road-routes/active" -> JSONObject().put("revision",JSONObject().put("calculation",calculation))
            "/v1/shipments/$ship/road-routes" -> JSONObject().put("generation",0).put("revisions",JSONArray())
            "/v1/shipments/$ship/completion" -> JSONObject().put("cargo_status","draft").put("unmet_conditions",JSONArray())
            "/v1/shipments/$ship/operations" -> JSONObject().put("version",0).put("events",JSONArray())
            "/v1/shipments/$ship/events" -> JSONObject().put("events",JSONArray(listOf(
                JSONObject().put("event_type","shipment_created").put("event_time",expiry()).put("source_trust","unverified"))))
            "/v1/shipments/$ship/proofs" -> JSONObject().put("proofs",JSONArray(listOf(
                JSONObject().put("id","00000000-0000-4000-8000-000000000005").put("mode","test")
                    .put("event_type","Shipment record").put("state","submitted").put("updated_at",observedAt),
                JSONObject().put("id","00000000-0000-4000-8000-000000000006").put("mode","live")
                    .put("event_type","Checkpoint record").put("state","pending").put("updated_at",observedAt))))
            "/v1/devices" -> JSONObject().put("devices",JSONArray(listOf(device)))
            "/v1/devices/$tracker" -> device
            "/v1/devices/$tracker/location" -> JSONObject().put("device_id",tracker).put("location",fix).put("last_cell_position",cell)
            "/v1/devices/$tracker/radio-positions" -> JSONObject().put("positions",JSONArray(listOf(cell)))
            "/v1/devices/$tracker/diagnostics" -> JSONObject().put("binding","bound").put("packet_recency","recent")
            "/v1/proof-publisher" -> JSONObject().put("enabled",false)
            else -> JSONObject()
        }
    }
}
