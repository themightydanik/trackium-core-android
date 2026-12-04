package tech.trackium.cargo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.DashPathEffect
import android.view.View
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.GestureDetector
import kotlin.math.cos

/** Native offline linework and route geometry. Gaps between observations are left undrawn. */
internal class ObservationPlot(
    context: Context,
    latest: PhysicalPositions.Fix?,
    private val history: List<PhysicalPositions.Fix>,
    private val plan: List<LocalFieldPlan.Stop>,
    private val road: FieldRoads.Road?,
    private val offline: List<List<LocalFieldPlan.Stop>>,
    private val viewport: Viewport,
    private val planColor: Int,
    private val accent: Int,
    private val secondary: Int,
    private val cell: PhysicalPositions.Cell? = null,
    private val chart: ChartStyle? = null,
    roadTileTheme: Boolean? = null,
    private val onRoadBasemap: (Boolean) -> Unit = {},
    private val onCheckpoint: ((Int) -> Unit)? = null
) : View(context) {
    data class ChartStyle(val canvas: Int, val grid: Int, val gnss: Int, val surface: Int, val text: Int)
    private val tiles = roadTileTheme?.let { FleetRoadTiles(this,it) }
    private var showingRoadTiles = false
    private val checkpointCenters = mutableListOf<Pair<Float,Float>>()
    override fun onDetachedFromWindow() {
        tiles?.detach()
        super.onDetachedFromWindow()
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun stop(fix: PhysicalPositions.Fix) = LocalFieldPlan.Stop(fix.latitude,fix.longitude)
    private val latest = latest
    private val cellStop = cell?.let { LocalFieldPlan.Stop(it.latitude,it.longitude) }
    data class Viewport(var zoom: Float=1f,var x: Float=0f,var y: Float=0f,var fitRoute: Boolean=false)
    private val all = plan + (history + listOfNotNull(latest)).map(::stop) +
        road?.legs.orEmpty().flatten() + listOfNotNull(cellStop)
    private val anchorPoints = all.ifEmpty { offline.flatten() }
    private val fitPoints get() = if (viewport.fitRoute && road != null) road.legs.flatten() else anchorPoints
    private val scaleGesture = ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom(detector.scaleFactor)
            return true
        }
    })
    private val dragGesture = GestureDetector(context,object:GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e:MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val select = onCheckpoint ?: return false
            val reach = 22 * resources.displayMetrics.density
            val index = checkpointCenters.indexOfFirst { (x,y) ->
                kotlin.math.hypot(e.x - x,e.y - y) <= reach
            }
            if (index < 0) return false
            performClick()
            select(index)
            return true
        }
        override fun onScroll(first:MotionEvent?, current:MotionEvent, dx:Float, dy:Float): Boolean {
            if (!scaleGesture.isInProgress) {
                viewport.x -= dx; viewport.y -= dy
                invalidate()
            }
            return true
        }
    })
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent.requestDisallowInterceptTouchEvent(true)
        scaleGesture.onTouchEvent(event)
        dragGesture.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
            parent.requestDisallowInterceptTouchEvent(false)
        return true
    }
    fun zoom(factor: Float) {
        viewport.zoom = (viewport.zoom*factor).coerceIn(.25f,32f)
        invalidate()
    }
    fun fit(route: Boolean) {
        viewport.zoom=1f; viewport.x=0f; viewport.y=0f; viewport.fitRoute=route
        invalidate()
    }
    private val anchor = latest?.let(::stop) ?: anchorPoints.firstOrNull() ?: LocalFieldPlan.Stop(0.0,0.0)
    private val scale = if (tiles != null) 1.0 else cos(Math.toRadians(anchor.latitude)).coerceAtLeast(.05)
    private fun y(stop: LocalFieldPlan.Stop) = if (tiles != null) FleetRoadTiles.mercator(stop.latitude) else stop.latitude
    private fun x(stop: LocalFieldPlan.Stop) = (((stop.longitude-anchor.longitude+540) % 360)-180) * scale

    internal fun cellRadiusDegrees(): Double = (cell?.accuracy ?: 0.0) / 111195.0

    init {
        contentDescription = (cell?.let { "Unverified Cell/LBS estimate, accuracy radius ${it.accuracy} meters. " } ?: "") +
            "Local plan: ${plan.size} stops. Physical GPS observations: ${history.size} history points. " +
            if (latest == null) "Last known position unavailable." else
                "Last known fix ${latest.latitude}, ${latest.longitude} at ${latest.measured}."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val padding = (if (chart != null) 30 else 16) * density
        if (chart != null) {
            canvas.drawColor(chart.canvas)
            if (offline.isEmpty()) {
                paint.color = chart.grid
                paint.strokeWidth = density / 2
                val spacing = (24 * density).toInt().coerceAtLeast(1)
                for (x in spacing until width step spacing)
                    canvas.drawLine(x.toFloat(),0f,x.toFloat(),height.toFloat(),paint)
                for (y in spacing until height step spacing)
                    canvas.drawLine(0f,y.toFloat(),width.toFloat(),y.toFloat(),paint)
            }
        }
        val points = fitPoints
        if (points.isEmpty()) return
        val ring = cellRadiusDegrees() * if (tiles != null) 1 / cos(Math.toRadians(cellStop?.latitude?.coerceIn(-85.0,85.0) ?: 0.0)) else 1.0
        val includeRing = cellStop != null && !(viewport.fitRoute && road != null)
        val minX = points.minOf(::x).let { if (includeRing) minOf(it,x(cellStop!!) - ring) else it }
        val maxX = points.maxOf(::x).let { if (includeRing) maxOf(it,x(cellStop!!) + ring) else it }
        val minY = points.minOf(::y).let { if (includeRing) minOf(it,y(cellStop!!) - ring) else it }
        val maxY = points.maxOf(::y).let { if (includeRing) maxOf(it,y(cellStop!!) + ring) else it }
        val unit = minOf((width-2*padding).coerceAtLeast(1f)/(maxX-minX).coerceAtLeast(.0003),
            (height-2*padding).coerceAtLeast(1f)/(maxY-minY).coerceAtLeast(.0003))*viewport.zoom
        fun plotX(stop: LocalFieldPlan.Stop) = (width/2 + viewport.x + (x(stop)-(minX+maxX)/2)*unit).toFloat()
        fun plotY(stop: LocalFieldPlan.Stop) = (height/2 + viewport.y - (y(stop)-(minY+maxY)/2)*unit).toFloat()
        val visible = tiles?.draw(canvas,anchor.longitude + (minX+maxX)/2 - viewport.x/unit,
            (minY+maxY)/2 + viewport.y/unit,unit) == true
        if (visible != showingRoadTiles) {
            showingRoadTiles = visible
            post { onRoadBasemap(showingRoadTiles) }
        }
        fun line(points: List<LocalFieldPlan.Stop>) {
            for (i in 1 until points.size) {
                val a = points[i-1]; val b = points[i]
                if (kotlin.math.abs(x(a)-x(b)) < 180*scale)
                    canvas.drawLine(plotX(a),plotY(a),plotX(b),plotY(b),paint)
            }
        }
        paint.color = secondary
        paint.alpha = 95
        paint.strokeWidth = density
        offline.forEach(::line)
        paint.color = accent
        paint.strokeWidth = 4*density
        if (chart != null && road != null) {
            paint.color = chart.surface
            paint.strokeWidth = 8*density
            road.legs.forEach(::line)
            paint.color = accent
            paint.strokeWidth = 5*density
        }
        road?.legs?.forEach(::line)
        paint.color = planColor
        paint.strokeWidth = 2*density
        paint.pathEffect = DashPathEffect(floatArrayOf(6*density,5*density),0f)
        if (chart == null) {
            (road?.stops ?: plan).forEach { canvas.drawCircle(plotX(it),plotY(it),4*density,paint) }
            paint.pathEffect = null
        } else {
            if (road == null) line(plan)
            paint.pathEffect = null
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 11*density
            checkpointCenters.clear()
            plan.forEachIndexed { index, stop ->
                val px = plotX(stop)
                val py = plotY(stop)
                checkpointCenters.add(px to py)
                paint.color = chart.surface
                canvas.drawCircle(px,py,10*density,paint)
                paint.color = planColor
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(px,py,10*density,paint)
                paint.style = Paint.Style.FILL
                paint.color = chart.text
                canvas.drawText((index + 1).toString(),px,py - (paint.ascent() + paint.descent()) / 2,paint)
            }
        }
        fun point(fix: PhysicalPositions.Fix, color: Int, radius: Float, ring: Boolean) {
            paint.color = color
            paint.style = if (ring) Paint.Style.STROKE else Paint.Style.FILL
            paint.strokeWidth = 2*density
            canvas.drawCircle(plotX(stop(fix)),plotY(stop(fix)),radius*density,paint)
        }
        history.forEach { point(it,secondary,4f,it.buffered) }
        latest?.let { point(it,chart?.gnss ?: accent,if (chart == null) 7f else 5f,false) }
        cellStop?.let {
            val cx = plotX(it)
            val cy = plotY(it)
            paint.color = chart?.gnss ?: 0xff3675d3.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2*density
            paint.pathEffect = DashPathEffect(floatArrayOf(5*density,4*density),0f)
            canvas.drawCircle(cx,cy,(ring*unit).toFloat(),paint)
            paint.pathEffect = null
            canvas.drawRect(cx-5*density,cy-5*density,cx+5*density,cy+5*density,paint)
            paint.style = Paint.Style.FILL
        }
    }
}
