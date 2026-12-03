package tech.trackium.cargo

import java.nio.charset.StandardCharsets.UTF_8
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CompanyProtocolTest {
    private val qr = """{"type":"trackium-core-company","version":2,"origin":"${OfficialDeviceAccess.origin}","invitation":"${"A".repeat(43)}"}"""

    @Test fun strictQrOnlyAcceptsTheIndependentlyTrustedOrigin() {
        assertEquals("A".repeat(43), CompanyProtocol.invitation(qr))
        for (invalid in listOf(
            qr.replace("production","malicious"), qr.replace("https:","http:"),
            qr.replace(OfficialDeviceAccess.origin,"${OfficialDeviceAccess.origin}/"),
            qr.replace("2,", "1,"), qr.replace("2,", "\"2\","),
            qr.replace("\"version\":2", "\"version\":2,\"version\":2"),
            qr.replace('"','\''), qr.replace("A".repeat(43),"A".repeat(42)),
            qr + "{}", qr.dropLast(1)
        )) {
            assertTrue(runCatching { CompanyProtocol.invitation(invalid) }.isFailure)
        }
    }

    @Test fun signsMethodExactTargetAndBodyWithGatewayDomain() {
        val grant = "00000000-0000-4000-8000-000000000001"
        val tenant = "00000000-0000-4000-8000-000000000002"
        val target = "/v1/shipments?limit=20"
        val token = "B".repeat(43)
        val payload = CompanyProtocol.requestPayload(grant,tenant,token,"GET",target,ByteArray(0))
        assertEquals(6,payload.split('\n').size)
        assertTrue(payload.endsWith("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
        assertTrue(payload.contains("\nGET\n$target\n"))
        val nonce = "00000000-0000-4000-8000-000000000003"
        val time = 1_796_299_200_000L
        val signatureInput = CompanyProtocol.message("request",nonce,time,payload).toString(UTF_8)
        assertEquals(listOf("trackium-core-device-v1","trackium:core-company:v2:${OfficialDeviceAccess.origin}",
            "request",nonce,time.toString(),CompanyProtocol.hash(payload.toByteArray())),signatureInput.split('\n'))
        assertNotEquals(payload,CompanyProtocol.requestPayload(grant,tenant,token,"DELETE",target,ByteArray(0)))
        assertNotEquals(payload,CompanyProtocol.requestPayload(grant,tenant,token,"GET",target.replace("20","21"),ByteArray(0)))
        assertNotEquals(payload,CompanyProtocol.requestPayload(grant,tenant,token,"GET",target,"{}".toByteArray()))
    }
}
