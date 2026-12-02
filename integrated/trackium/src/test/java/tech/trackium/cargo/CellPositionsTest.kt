package tech.trackium.cargo

import java.net.SocketTimeoutException
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun cellFixture() = JSONObject("""
    {"id":"fixture-device","identity_kind":"physical",
      "last_cell_position":{"status":"resolved","fresh":true,
        "measured_at":"2026-12-02T11:44:00Z","received_at":"2026-12-02T11:44:03Z",
        "resolved_at":"2026-12-02T11:44:05Z",
        "position":{"source":"cell","trust":"unverified","latitude":49,"longitude":18,"accuracy_m":900}},
      "radio_positions":[{"status":"unresolved","failure":"provider_no_matches"}]}
""".trimIndent())

class CellPositionsTest {
    @Test fun agesLocallyAndKeepsGnssSeparate() {
        val device = cellFixture()
        val cell = PhysicalPositions.cell(device)!!
        val reference = Instant.parse("2026-12-02T11:44:00Z")
        assertEquals(PhysicalPositions.CellAge.CURRENT,cell.age(reference.plusSeconds(30)))
        assertEquals(PhysicalPositions.CellAge.RECENT,cell.age(reference.plusSeconds(110)))
        assertEquals(PhysicalPositions.CellAge.HISTORICAL,cell.age(reference.plusSeconds(301)))
        assertEquals(900.0,cell.accuracy,0.0)
        assertNull(PhysicalPositions.current(device))
        device.getJSONObject("last_cell_position").put("measured_at",JSONObject.NULL)
        assertEquals(PhysicalPositions.CellAge.UNKNOWN,PhysicalPositions.cell(device)!!.age(reference))
    }

    @Test fun oldResponsesRevokeAndNetworkFailureAreDistinct() {
        val device = cellFixture()
        assertNotNull(PhysicalPositions.retainCell(device,SocketTimeoutException()))
        assertNull(PhysicalPositions.retainCell(null,SocketTimeoutException()))
        assertNull(PhysicalPositions.retainCell(device,IllegalArgumentException("Gateway HTTP 404")))
        assertNull(PhysicalPositions.retainCell(device,javax.net.ssl.SSLHandshakeException("untrusted")))
        device.put("enabled",false)
        assertNull(PhysicalPositions.cell(device))
        assertNull(PhysicalPositions.retainCell(device,SocketTimeoutException()))
        device.put("enabled",true)
        device.remove("last_cell_position")
        assertNull(PhysicalPositions.cell(device))
    }

    @Test fun snapshotCannotCrossDeviceTenantOrCredentialScope() {
        val device = cellFixture()
        val scope = "gateway/tenant/session/installation"
        val snapshot = PhysicalPositions.cellSnapshot(device,scope,scope)
        assertNotNull(snapshot)
        device.remove("last_cell_position")
        assertNotNull(PhysicalPositions.retainCell(snapshot,SocketTimeoutException()))
        for (different in listOf("gateway/other/session/installation","gateway/tenant/replaced/installation",
            "gateway/tenant/session/other")) {
            assertNull(PhysicalPositions.cellSnapshot(snapshot,scope,different))
        }
    }

    @Test fun rejectsUnresolvedOrInvalidRadiusAndOtherSources() {
        val device = cellFixture()
        val estimate = device.getJSONObject("last_cell_position")
        val position = estimate.getJSONObject("position")
        position.put("accuracy_m",0)
        assertNull(PhysicalPositions.cell(device))
        position.put("accuracy_m",900).put("source","wifi")
        assertNull(PhysicalPositions.cell(device))
        position.put("source","cell")
        estimate.put("status","unresolved")
        assertNull(PhysicalPositions.cell(device))
    }
}
