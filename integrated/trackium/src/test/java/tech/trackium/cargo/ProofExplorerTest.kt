package tech.trackium.cargo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProofExplorerTest {
    @Test fun onlyLiveMainnetRecordsWithCanonicalTxPowIdsLinkToExplorer() {
        val id = "0x" + "ab".repeat(32)
        assertEquals("https://explorer.minima.global/transactions/$id",
            ProofExplorer.mainnetUrl("live","0x00",id))
        assertNull(ProofExplorer.mainnetUrl("test","0x00",id))
        assertNull(ProofExplorer.mainnetUrl("live","0x01",id))
        assertNull(ProofExplorer.mainnetUrl("live","0x00","$id/.."))
        assertNull(ProofExplorer.mainnetUrl("live","0x00",""))
    }
}
