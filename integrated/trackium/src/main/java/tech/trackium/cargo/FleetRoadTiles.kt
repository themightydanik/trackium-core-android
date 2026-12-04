package tech.trackium.cargo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import android.view.View
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.tan
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Bounded native renderer for Gateway's public XYZ road tiles. It uses no company credentials. */
internal class FleetRoadTiles(private val view: View, private val dark: Boolean) {
    private data class Tile(val z: Int, val x: Int, val y: Int)
    private val missing = LruCache<Tile, Boolean>(64)
    private val pending = mutableMapOf<Tile, Call>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(canvas: Canvas, centerX: Double, centerY: Double, pixelsPerDegree: Double): Boolean {
        val pixels = 360 * pixelsPerDegree
        val z = floor(log2(pixels / 256)).toInt().coerceIn(0,18)
        val count = 1 shl z
        val size = pixels / count
        val left = (centerX + 180) / 360 * count - view.width / (2 * size)
        val top = (180 - centerY) / 360 * count - view.height / (2 * size)
        val lastX = ceil(left + view.width / size).toInt()
        val lastY = ceil(top + view.height / size).toInt().coerceAtMost(count)
        var shown = false
        for (y in floor(top).toInt().coerceAtLeast(0) until lastY) {
            for (x in floor(left).toInt() until lastX) {
                val tile = Tile(z,Math.floorMod(x,count),y)
                val bitmap = cache.get(dark to tile)
                if (bitmap == null) {
                    if (view.isAttachedToWindow && missing.get(tile) == null && pending.size < 8 && tile !in pending) load(tile)
                    continue
                }
                val px = ((x - left) * size).toFloat()
                val py = ((y - top) * size).toFloat()
                canvas.drawBitmap(bitmap,null,RectF(px,py,px + size.toFloat(),py + size.toFloat()),paint)
                shown = true
            }
        }
        return shown
    }

    fun detach() {
        pending.values.forEach(Call::cancel)
        pending.clear()
    }

    private fun load(tile: Tile) {
        request(tile, dark)
    }

    private fun request(tile: Tile, useDark: Boolean) {
        val theme = if (useDark) "dark/" else ""
        val url = "${OfficialDeviceAccess.origin}/app/assets/road-tiles/$theme${tile.z}/${tile.x}/${tile.y}.png"
        val call = http.newCall(Request.Builder().url(url).build())
        pending[tile] = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { finish(null) }
            override fun onResponse(call: Call, response: Response) {
                val bitmap = response.use {
                    if (!it.isSuccessful || it.header("Content-Type") != "image/png") null
                    else runCatching {
                        val body = requireNotNull(it.body)
                        val source = body.source()
                        if (source.request(256L * 1024 + 1)) return@runCatching null
                        val bytes = source.readByteArray()
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                        if (bounds.outWidth == 256 && bounds.outHeight == 256)
                            BitmapFactory.decodeByteArray(bytes,0,bytes.size) else null
                    }.getOrNull()
                }
                finish(bitmap)
            }
            private fun finish(bitmap: Bitmap?) {
                view.post {
                    if (pending[tile] !== call) return@post
                    pending.remove(tile)
                    if (bitmap != null) cache.put(dark to tile,bitmap)
                    else if (useDark) { request(tile,false); return@post }
                    else missing.put(tile,true)
                    view.invalidate()
                }
            }
        })
    }

    companion object {
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(5,java.util.concurrent.TimeUnit.SECONDS).build()
        private val cache = LruCache<Pair<Boolean, Tile>, Bitmap>(48)
        fun mercator(latitude: Double): Double =
            ln(tan(PI / 4 + Math.toRadians(latitude.coerceIn(-85.05112878,85.05112878)) / 2)) * 180 / PI
    }
}
