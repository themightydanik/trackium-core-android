package tech.trackium.cargo

import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class FleetVectorDeviceTest {
    @Test fun deployedVectorFeaturesRenderOverValhallaRouteInBothThemes() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val trip = instrument.context.assets.open("kyiv-valhalla.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONObject("trip")
        }
        val locations = trip.getJSONArray("locations")
        val stops = (0 until locations.length()).map { index ->
            val point = locations.getJSONObject(index)
            LocalFieldPlan.Stop(point.getDouble("lat"),point.getDouble("lon"))
        }
        val road = FieldRoads.fromTrip(trip,stops, FieldRoads.Provider(OfficialDeviceAccess.origin,
            "fixture","fixture-unused-credential","44850cd34dc802e77101349be1d44df3f0641c7f5856aed3eeb188d2aedc40f6"),
            "2026-11-24T00:00:00Z")
        TrackiumCoreAccess.install { true }
        try {
            for (dark in listOf(false,true)) {
                val drawn = CountDownLatch(1)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        val panel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                        panel.addView(TextView(activity).apply {
                            text = "Kyiv · Valhalla ${road.meters / 1000.0} km · ${(road.seconds+59)/60} min\n"
                                .plus("Emulator tracker fixture · © OpenStreetMap contributors · Protomaps")
                        })
                        val sample = road.legs.first()[road.legs.first().size / 2]
                        val now = Instant.now()
                        panel.addView(FleetVectorMap(activity,dark,road.legs,stops,
                            listOf(PhysicalPositions.Fix(sample.latitude,sample.longitude,now,now,false)),
                            PhysicalPositions.Cell(sample.latitude+0.002,sample.longitude+0.002,300.0,now,now,now,true),
                            null,{}, { _, _ -> },{ if (it) drawn.countDown() }),LinearLayout.LayoutParams(-1,0,1f))
                        TrackiumRuntime.get(activity.application).listener = null
                        activity.setContentView(panel)
                    }
                    assertTrue("MapLibre did not render deployed vector features",drawn.await(45,TimeUnit.SECONDS))
                    SystemClock.sleep(600)
                    val image = requireNotNull(instrument.uiAutomation.takeScreenshot())
                    scenario.onActivity {
                        val dir = File(it.getExternalFilesDir(null),"core-review").apply { mkdirs() }
                        File(dir,"fleet-vector-${if (dark) "dark" else "light"}.png").outputStream().use { output ->
                            image.compress(Bitmap.CompressFormat.PNG,100,output)
                        }
                    }
                    image.recycle()
                }
            }
        } finally {
            TrackiumCoreAccess.install { false }
        }
    }
}
