package tech.trackium.cargo

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CellPlotTest {
    @Test fun rendersAccuracyCircleAlongsideGnssAndPlannedStops() {
        val cell = PhysicalPositions.cell(cellFixture())!!
        val time = Instant.parse("2026-12-02T11:44:00Z")
        val plot = ObservationPlot(RuntimeEnvironment.getApplication(),
            PhysicalPositions.Fix(49.004,18.012,time,time,false),emptyList(),
            listOf(LocalFieldPlan.Stop(49.008,18.001)),null,emptyList(),
            ObservationPlot.Viewport(),0xffb26a00.toInt(),0xff047857.toInt(),0xff64748b.toInt(),cell)
        val screenshot = Bitmap.createBitmap(640,400,Bitmap.Config.ARGB_8888)
        screenshot.eraseColor(0xfff8fafc.toInt())
        plot.layout(0,0,640,400)
        plot.draw(Canvas(screenshot))
        assertEquals(900.0/111195.0,plot.cellRadiusDegrees(),0.000001)
        assertTrue(plot.contentDescription.contains("Unverified Cell/LBS estimate"))
        assertTrue((0 until screenshot.width).any { x ->
            (0 until screenshot.height).any { y -> screenshot.getPixel(x,y) == 0xff3675d3.toInt() }
        })
        System.getenv("TRACKIUM_CELL_MAP_SCREENSHOTS")?.let { directory ->
            File(directory,"cell-and-gnss.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG,100,it) }
            val unknown = ObservationPlot(RuntimeEnvironment.getApplication(),null,emptyList(),emptyList(),
                null,emptyList(),ObservationPlot.Viewport(),0xffb26a00.toInt(),0xff047857.toInt(),
                0xff64748b.toInt(),cell.copy(measured=null))
            screenshot.eraseColor(0xfff8fafc.toInt())
            unknown.layout(0,0,640,400)
            unknown.draw(Canvas(screenshot))
            File(directory,"cell-only.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG,100,it) }
        }
    }
}
