package tech.trackium.cargo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoreOperationalWorkspaceTest {
    @After fun reset() { TrackiumCoreAccess.install { false } }

    private fun hierarchy(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup)
            for (index in 0 until view.childCount) yieldAll(hierarchy(view.getChildAt(index)))
    }

    private fun root(activity: MainActivity): View =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun labels(activity: MainActivity) =
        hierarchy(root(activity)).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun press(activity: MainActivity, name: String) {
        hierarchy(root(activity)).first { view ->
            view.isClickable && (view.contentDescription?.toString()?.substringBefore(". ") == name ||
                (view as? Button)?.text == name)
        }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun capture(activity: MainActivity, name: String) {
        val directory = System.getenv("TRACKIUM_CORE_WORKSPACE_SCREENSHOTS") ?: return
        val content = root(activity)
        content.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        content.layout(0, 0, 360, 800)
        val image = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        content.draw(Canvas(image))
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun workspaceDestinationSurvivesRecreationAndBackReturnsHome() {
        TrackiumCoreAccess.install { true }
        val first = Robolectric.buildActivity(MainActivity::class.java).create()
        val state = android.os.Bundle()
        try {
            press(first.get(),"Fleet")
            assertTrue(labels(first.get()).contains("Connect a company to open this workspace."))
            first.saveInstanceState(state)
        } finally {
            first.destroy()
        }
        val restored = Robolectric.buildActivity(MainActivity::class.java).create(state)
        try {
            assertTrue(labels(restored.get()).contains("Connect a company to open this workspace."))
            @Suppress("DEPRECATION")
            restored.get().onBackPressed()
            assertTrue(labels(restored.get()).contains("Standalone Core"))
        } finally {
            restored.destroy()
        }
    }

    @Test fun nativeHomeDeviceNavigationAndBackUseTheSameDetailBoundary() {
        // Authorize only the in-process view fixture. OnResume is deliberately
        // omitted so this test does not start an embedded node or read a Gateway.
        TrackiumCoreAccess.install { true }
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            assertTrue("Standalone Core" in labels(activity))
            press(activity, "More")
            press(activity, "Settings")
            press(activity, "Tracker activation, field maps and advanced diagnostics")
            val spinner = hierarchy(root(activity)).filterIsInstance<Spinner>().first()
            assertEquals(listOf("Home", "Devices", "Cargo", "Evidence", "Settings"),
                (0 until spinner.count).map { spinner.getItemAtPosition(it) })
            val home = labels(activity)
            assertTrue(home.indexOf("Embedded Minima") in 0 until home.indexOf("Gateway workspace"))
            assertTrue("Embedded Core not observed yet" in home)
            capture(activity, "home-unobserved")
            press(activity, "Open Devices")
            assertTrue("My devices" in labels(activity))

            val fixture = cellFixture().put("official_installation", "fixture-installation")
                .put("field_offline", true).put("label", "Fixture tracker")
            activity.detail("Device · Fixture tracker", fixture)
            val details = labels(activity)
            assertTrue(details.indexOf("Device · Fixture tracker") in 0 until details.indexOf("Field Map"))
            assertTrue("Last known Cell/LBS · unverified" in details)
            assertTrue(details.any { "accuracy radius: 900" in it })
            assertTrue(details.any { "Provider resolution (UTC)" in it })
            assertTrue("No eligible GNSS fix" in details)
            assertEquals(1, hierarchy(root(activity)).filterIsInstance<ObservationPlot>().count())
            capture(activity, "device-cell-last-known")

            press(activity, "Back to Devices")
            assertTrue("My devices" in labels(activity))
            assertFalse(labels(activity).any { "Fixture tracker" in it })
            activity.detail("Device · Fixture tracker", fixture)
            @Suppress("DEPRECATION")
            activity.onBackPressed()
            assertTrue("My devices" in labels(activity))
            assertFalse(labels(activity).any { "Fixture tracker" in it })

            @Suppress("DEPRECATION")
            activity.onBackPressed()
            press(activity, "Open local Field Map")
            assertTrue("Edit local waypoint plan" in labels(activity))
            press(activity, "Back to Home")
            assertTrue("Embedded Core not observed yet" in labels(activity))
        } finally {
            controller.destroy()
        }
    }
}
