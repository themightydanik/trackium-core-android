package tech.trackium.cargo

internal object ProofExplorer {
    private val txpow = Regex("0x[0-9a-fA-F]{64}")

    fun mainnetUrl(mode: String, network: String, id: String): String? {
        if (mode != "live" || network != "0x00" || !txpow.matches(id)) return null
        return "https://explorer.minima.global/transactions/$id"
    }
}
