package tech.trackium.cargo

import java.time.Instant
import org.json.JSONObject

internal object PhysicalPositions {
    data class Fix(val latitude: Double, val longitude: Double, val measured: Instant,
                   val received: Instant, val buffered: Boolean)

    enum class CellAge { CURRENT, RECENT, HISTORICAL, UNKNOWN }

    data class Cell(val latitude: Double, val longitude: Double, val accuracy: Double,
                    val measured: Instant?, val received: Instant, val resolved: Instant,
                    val serverFresh: Boolean) {
        fun age(now: Instant): CellAge {
            val time = measured ?: return CellAge.UNKNOWN
            if (time > now) return CellAge.UNKNOWN
            if (!serverFresh || time < now.minusSeconds(300)) return CellAge.HISTORICAL
            return if (time >= now.minusSeconds(60)) CellAge.CURRENT else CellAge.RECENT
        }
    }

    fun cell(device: JSONObject): Cell? {
        if (!isPhysical(device) || disabled(device)) return null
        val estimate = device.optJSONObject("last_cell_position") ?: return null
        val point = estimate.optJSONObject("position") ?: return null
        if (estimate.optString("status") != "resolved" || point.optString("source") != "cell" ||
            point.optString("trust") != "unverified") return null
        val lat = (point.opt("latitude") as? Number)?.toDouble() ?: return null
        val lon = (point.opt("longitude") as? Number)?.toDouble() ?: return null
        val accuracy = (point.opt("accuracy_m") as? Number)?.toDouble() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0) ||
            !accuracy.isFinite() || accuracy <= 0 || accuracy > 20_000_000) return null
        val received = instant(estimate.optString("received_at")) ?: return null
        val resolved = instant(estimate.optString("resolved_at")) ?: return null
        if (resolved < received) return null
        val measured = instant(estimate.optString("measured_at"))?.takeIf { it <= received }
        return Cell(lat,lon,accuracy,measured,received,resolved,estimate.opt("fresh") == true)
    }

    fun cellSnapshot(previous: JSONObject?, previousScope: String?, scope: String): JSONObject? =
        previous?.takeIf { previousScope == scope && cell(it) != null }?.let { JSONObject(it.toString()) }

    /** A fallback only from the same open, authorized detail; never persists coordinates. */
    fun retainCell(previous: JSONObject?, failure: Throwable): JSONObject? {
        val networkFailure = failure is java.net.UnknownHostException || failure is java.net.SocketTimeoutException ||
            failure is java.net.ConnectException || failure is java.net.NoRouteToHostException
        if (!networkFailure || previous == null ||
            cell(previous) == null) return null
        return previous.optJSONObject("last_cell_position")
    }

    fun isPhysical(device: JSONObject) =
        device.optString("identity_kind") == "physical" || device.optString("mode") == "real"

    fun instant(raw: String): Instant? = runCatching { Instant.parse(raw) }.getOrNull()

    private fun fix(gps: JSONObject?, measured: String, received: String, buffered: Boolean): Fix? {
        if (gps == null) return null
        val lat = (gps.opt("latitude") as? Number)?.toDouble() ?: return null
        val lon = (gps.opt("longitude") as? Number)?.toDouble() ?: return null
        val time = instant(measured) ?: return null
        val receipt = instant(received) ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Fix(lat, lon, time, receipt, buffered)
    }

    private fun disabled(device: JSONObject) =
        !device.optBoolean("enabled",true) || device.optJSONObject("status")?.optBoolean("enabled",true) == false

    fun current(device: JSONObject): Fix? {
        if (!isPhysical(device) || disabled(device))
            return null
        val projection = device.optJSONObject("location") ?: return null
        if (projection.optString("device_id") != device.optString("id") || device.optString("id").isEmpty())
            return null
        val observation = projection.optJSONObject("location") ?: return null
        if (observation.optString("trust") != "unverified") return null
        return fix(observation.optJSONObject("gps"), observation.optString("occurred_at"),
            observation.optString("received_at"), false)
    }

    fun history(device: JSONObject): List<Fix> {
        if (!isPhysical(device) || disabled(device) ||
            device.optString("id").isBlank()) return emptyList()
        return CargoPresentation.records(device.optJSONObject("history")?.optJSONArray("events")).take(20)
            .mapNotNull { event ->
                val payload = event.optJSONObject("payload") ?: return@mapNotNull null
                val extra = payload.optJSONObject("extra") ?: return@mapNotNull null
                if (payload.optString("source") != "aovx-gal-v1" || payload.optString("trust") != "unverified" ||
                    payload.optString("device_id") != device.optString("id") || extra.opt("gnss_fix") != true)
                    return@mapNotNull null
                fix(payload.optJSONObject("gps"), payload.optString("device_measured_at"),
                    event.optString("received_at"), extra.opt("buffered") == true)
            }
    }
}
