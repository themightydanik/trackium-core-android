package tech.trackium.cargo

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** MapLibre owns tile decoding, Mercator camera, glyph placement and drawing. */
internal class FleetVectorMap(
    context: Context,
    private val dark: Boolean,
    private val route: List<List<LocalFieldPlan.Stop>>,
    private val stops: List<LocalFieldPlan.Stop>,
    private val fixes: List<PhysicalPositions.Fix>,
    private val cell: PhysicalPositions.Cell?,
    private val restore: CameraPosition?,
    private val save: (CameraPosition) -> Unit,
    private val selected: (String, Int) -> Unit,
    private val ready: (Boolean) -> Unit,
    private val latestFix: PhysicalPositions.Fix? = fixes.lastOrNull(),
) : FrameLayout(context) {
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null
    private var generation = 0
    private var painted = false
    private var cameraInitialized = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val token = ++generation
        executor.execute {
            val style = runCatching { style() }.getOrNull()
            post {
                if (token == generation && isAttachedToWindow && style != null) create(style)
            }
        }
    }

    override fun onDetachedFromWindow() {
        generation++
        if (cameraInitialized) map?.cameraPosition?.let(save)
        map = null
        mapView?.let { it.onPause(); it.onStop(); it.onDestroy(); removeView(it) }
        mapView = null
        painted = false
        cameraInitialized = false
        super.onDetachedFromWindow()
    }

    private fun create(json: String) {
        MapLibre.getInstance(context.applicationContext)
        val view = MapView(context, MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true).tiltGesturesEnabled(false).rotateGesturesEnabled(false)
            .logoEnabled(false).attributionEnabled(false))
        mapView = view
        view.alpha = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> view.parent?.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        addView(view, LayoutParams(-1,-1))
        view.onCreate(null)
        view.onStart()
        view.onResume()
        view.getMapAsync { controller ->
            if (mapView !== view) return@getMapAsync
            map = controller
            controller.addOnCameraIdleListener { if (map === controller && cameraInitialized) save(controller.cameraPosition) }
            controller.addOnMapClickListener { location ->
                val point: PointF = controller.projection.toScreenLocation(location)
                val marker = controller.queryRenderedFeatures(
                    RectF(point.x-12,point.y-12,point.x+12,point.y+12),
                    "fleet-marker","fleet-checkpoint-label"
                ).firstOrNull()
                if (marker == null) false else {
                    selected(marker.getStringProperty("kind"),marker.getNumberProperty("index").toInt())
                    true
                }
            }
            controller.setStyle(Style.Builder().fromJson(json)) {
                if (restore == null) fit(false) else controller.cameraPosition = restore
                cameraInitialized = true
                save(controller.cameraPosition)
            }
            view.addOnDidBecomeIdleListener {
                if (!painted && map === controller && controller.queryRenderedFeatures(
                    RectF(0f,0f,view.width.toFloat(),view.height.toFloat()),
                    "m1-road-fill","m1-settlement","m1-water","m1-parks"
                ).isNotEmpty()) {
                    painted = true
                    view.alpha = 1f
                    ready(true)
                }
            }
        }
    }

    fun controls(zoom: Float): Boolean {
        if (!painted) return false
        if (zoom <= 0) fit(zoom == -1f)
        else map?.animateCamera(CameraUpdateFactory.zoomBy(if (zoom > 1f) 1.0 else -1.0))
        return true
    }

    private fun fit(onlyRoute: Boolean) {
        val data = route.flatten() + if (onlyRoute) emptyList() else stops +
            fixes.map { LocalFieldPlan.Stop(it.latitude,it.longitude) } +
            listOfNotNull(cell?.let { LocalFieldPlan.Stop(it.latitude,it.longitude) })
        val coordinates = data.map { LatLng(it.latitude.coerceIn(-85.0,85.0),it.longitude) }.distinct()
        when (coordinates.size) {
            0 -> Unit
            1 -> map?.moveCamera(CameraUpdateFactory.newLatLngZoom(coordinates.first(),14.0))
            else -> map?.moveCamera(CameraUpdateFactory.newLatLngBounds(
                LatLngBounds.Builder().includes(coordinates).build(),36))
        }
    }

    private fun style(): String {
        val origin = OfficialDeviceAccess.origin
        val html = read("$origin/app/",1_000_000)
        val release = Regex("""data-vector-tile-release="([a-zA-Z0-9-]{1,80})"""")
            .find(html)?.groupValues?.get(1) ?: error("No vector release")
        val base = "$origin/app/assets/vector-tiles/$release"
        val coverage = JSONObject(read("$base/coverage.json",350_000))
        val min = coverage.getInt("minZoom")
        val max = coverage.getInt("maxZoom")
        require(coverage.getString("release") == release && min in 8..15 && max in min..15)
        val layers = context.assets.open("fleet-basemap-layers.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray(if (dark) "dark" else "light")
        }
        val features = JSONArray()
        fun pair(stop: LocalFieldPlan.Stop) = JSONArray().put(stop.longitude).put(stop.latitude)
        fun feature(kind: String, index: Int, type: String, coordinates: JSONArray) {
            features.put(JSONObject().put("type","Feature").put("properties",
                JSONObject().put("kind",kind).put("index",index).put("label",(index+1).toString()))
                .put("geometry",JSONObject().put("type",type).put("coordinates",coordinates)))
        }
        route.filter { it.size > 1 }.forEach { feature("route",0,"LineString",JSONArray(it.map(::pair))) }
        stops.forEachIndexed { index, stop -> feature("checkpoint",index,"Point",pair(stop)) }
        fixes.forEachIndexed { index, fix ->
            feature(if (fix == latestFix) "gnss" else "historical",index,"Point",pair(LocalFieldPlan.Stop(fix.latitude,fix.longitude)))
        }
        cell?.let {
            feature("radio",0,"Point",pair(LocalFieldPlan.Stop(it.latitude,it.longitude)))
            val latitude = Math.toRadians(it.latitude)
            val longitude = Math.toRadians(it.longitude)
            val distance = it.accuracy / 6_371_008.8
            val ring = (0..64).map { step ->
                val bearing = step * 2 * Math.PI / 64
                val lat = kotlin.math.asin(kotlin.math.sin(latitude)*kotlin.math.cos(distance) +
                    kotlin.math.cos(latitude)*kotlin.math.sin(distance)*kotlin.math.cos(bearing))
                val lon = longitude + kotlin.math.atan2(kotlin.math.sin(bearing)*kotlin.math.sin(distance)*kotlin.math.cos(latitude),
                    kotlin.math.cos(distance)-kotlin.math.sin(latitude)*kotlin.math.sin(lat))
                JSONArray().put((Math.toDegrees(lon)+540)%360-180).put(Math.toDegrees(lat))
            }
            feature("uncertainty",0,"Polygon",JSONArray().put(JSONArray(ring)))
        }
        fun overlay(json: String) { layers.put(JSONObject(json).put("source","fleet")) }
        overlay("""{"id":"fleet-uncertainty","type":"fill","filter":["==",["get","kind"],"uncertainty"],"paint":{"fill-color":"#d89232","fill-opacity":0.23,"fill-outline-color":"#ad6b17"}}""")
        overlay("""{"id":"fleet-route","type":"line","filter":["==",["get","kind"],"route"],"paint":{"line-color":"#007c9c","line-width":5},"layout":{"line-join":"round","line-cap":"round"}}""")
        overlay("""{"id":"fleet-marker","type":"circle","filter":["==",["geometry-type"],"Point"],"paint":{"circle-color":["match",["get","kind"],"checkpoint","#215054","radio","#be7624","historical","#8090a3","#237cdd"],"circle-radius":["match",["get","kind"],"checkpoint",9,"radio",8,"historical",4,6],"circle-stroke-color":"#ffffff","circle-stroke-width":2}}""")
        overlay("""{"id":"fleet-checkpoint-label","type":"symbol","filter":["==",["get","kind"],"checkpoint"],"layout":{"text-font":["NotoSansRegular"],"text-field":["get","label"],"text-size":11,"text-allow-overlap":true},"paint":{"text-color":"#ffffff"}}""")
        return JSONObject().put("version",8).put("glyphs","$base/glyphs/{fontstack}/{range}.pbf")
            .put("sources",JSONObject()
                .put("roads",JSONObject().put("type","vector").put("tiles",JSONArray().put("$base/{z}/{x}/{y}.pbf"))
                    .put("minzoom",min).put("maxzoom",max))
                .put("fleet",JSONObject().put("type","geojson").put("data",
                    JSONObject().put("type","FeatureCollection").put("features",features))))
            .put("layers",layers).toString()
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
        private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(5,TimeUnit.SECONDS).build()
        private fun read(url: String, limit: Long): String =
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                require(response.isSuccessful)
                val source = requireNotNull(response.body).source()
                require(!source.request(limit+1))
                source.readUtf8()
            }
    }
}
