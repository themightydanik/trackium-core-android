package tech.trackium.cargo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PublisherTest {
    private fun f() = JSONObject(javaClass.getResource("/protocol.json")!!.readText())

    private class Store : PublisherStore {
        var state: JSONObject? = null
        var released = false

        override fun load(id: String) = state?.let { JSONObject(it.toString()) }

        override fun save(id: String, state: JSONObject) {
            this.state = JSONObject(state.toString())
        }

        override fun reserve(id: String, limit: Int) {
            check(limit == 1)
        }

        override fun release(id: String) {
            released = true
        }
    }

    private class Core(val f: JSONObject) : CorePort {
        override val binding = "reviewed-installation"
        override var enabled = true
        override var admin = true
        val calls = mutableListOf<String>()
        var exists = false
        var signed = false
        var scriptsValid = true
        var lostSign = false
        var lostPost = false
        var posted = false
        val tx
            get() = JSONObject(f.getJSONObject("transaction").toString())

        override fun call(command: String): Any {
            calls.add(command)
            return when (command.substringBefore(' ')) {
                "status" ->
                    JSONObject()
                        .put("version", ProofProtocol.ENGINE)
                        .put("network", JSONObject().put("connected", 2))
                        .put(
                            "chain",
                            JSONObject().put("block", 100).put("hash", f.getString("txpow")),
                        )
                "txpow" ->
                    if (command.contains("block:"))
                        JSONObject()
                            .put("txpowid", f.getString("txpow"))
                            .put(
                                "header",
                                JSONObject()
                                    .put("timemilli", System.currentTimeMillis().toString())
                                    .put("chainid", "0x00"),
                            )
                    else {
                        if (!posted) throw CoreMissing("not found")
                        JSONObject()
                            .put("txpowid", f.getString("txpow"))
                            .put("body", JSONObject().put("txn", tx))
                    }
                "scripts" ->
                    JSONObject()
                        .put(
                            "address",
                            tx.getJSONArray("inputs").getJSONObject(0).getString("address"),
                        )
                        .put("simple", true)
                        .put(
                            "script",
                            f.getJSONObject("witness")
                                .getJSONArray("scripts")
                                .getJSONObject(0)
                                .getString("script"),
                        )
                "coins" -> tx.getJSONArray("inputs")
                "txnlist" -> {
                    if (!exists) throw CoreMissing("missing")
                    JSONObject().put("transaction", tx).put("witness", f.getJSONObject("witness"))
                }
                "txncreate",
                "txnimport" -> {
                    exists = true
                    JSONObject()
                }
                "txnstate",
                "txnbasics",
                "txnaddamount" -> JSONObject()
                "txnsign" -> {
                    signed = true
                    if (lostSign) {
                        lostSign = false
                        throw UnknownOutcome("lost")
                    }
                    JSONObject()
                }
                "txncheck" ->
                    JSONObject().put("validtransaction", signed).put("allsignaturesvalid", signed)
                        .put("validamounts",signed)
                        .put("scripts",1)
                        .put("valid",JSONObject().put("scripts",scriptsValid).put("mmrproofs",signed))
                "txnexport" ->
                    JSONObject()
                        .put("data", "0x4567")
                        .put(
                            "txn",
                            JSONObject()
                                .put("transaction", tx)
                                .put("witness", f.getJSONObject("witness")),
                        )
                "txnmine" ->
                    JSONObject()
                        .put("data", f.getString("mined"))
                        .put("txpowid", f.getString("txpow"))
                "txnminepost" -> {
                    posted = true
                    if (lostPost) {
                        lostPost = false
                        throw UnknownOutcome("lost post")
                    }
                    JSONObject()
                        .put(
                            "data",
                            JSONObject()
                                .put("txpowid", f.getString("txpow"))
                                .put("body", JSONObject().put("txn", tx)),
                        )
                }
                else -> error("Unexpected command")
            }
        }
    }

    private class Gateway(val f: JSONObject) : GatewayPort {
        override val origin = "https://gateway.test"
        override val tenant = "33333333-3333-4333-8333-333333333333"
        var verified = true
        var down = false

        override fun checkpoint(id: String, input: JSONObject): JSONObject {
            if (down) throw Exception("offline")
            assertEquals(f.getString("mined"), input.getString("mined_data"))
            return f.getJSONObject("checkpoint")
        }

        override fun result(id: String, input: JSONObject) =
            JSONObject()
                .put("verification", JSONObject().put("verified", verified))
                .put("ack", f.getJSONObject("confirmed"))
    }

    private fun run(f: JSONObject, s: Store, c: Core, g: Gateway, fg: () -> Boolean = { true }) =
        NativePublisher(s, c, g, fg)
            .run(
                f.getJSONObject("job"),
                f.getString("pin"),
                "PUBLISH MAINNET 11111111-1111-4111-8111-111111111111",
                true,
                true,
                1,
            )

    private fun fails(block: () -> Unit) {
        try {
            block()
            fail("Expected failure")
        } catch (e: Exception) {}
    }

    @Test
    fun signedJobRestrictsEmbeddedCommandsAndJournalArtifacts() {
        val fixture = f()
        val job = ProofProtocol.job(fixture.getJSONObject("job"),fixture.getString("pin"))
        val store = Store()
        val policy = PublicationCommands(job,store)
        val custom = "trk_" + job.wire.substring(14)
        val sign = "txnsign id:$custom publickey:auto"
        assertTrue(policy.allows("status",false))
        assertEquals("scripts address:0x" + job.address.substring(2).uppercase(java.util.Locale.ROOT),
            policy.nodeCommand("scripts address:${job.address}"))

        assertFalse(policy.allows(sign,true))
        store.save(job.id,JSONObject().put("proof_id",job.id).put("wire",job.wire)
            .put("phase","SIGN_REQUESTED").put("sign_requested",true))
        assertFalse(policy.allows(sign,false))
        assertTrue(policy.allows(sign,true))
        for (command in listOf("$sign;status","txnsign id:other publickey:auto","send amount:1",
            "txnstate id:$custom port:250 value:${job.wire}","vault","txncreate id:$custom",
            "txnminepost data:0xab","txnimport id:$custom data:0xab")) {
            assertFalse(command,policy.allows(command,true))
        }
        store.save(job.id,requireNotNull(store.state).put("phase","POST_REQUESTED")
            .put("checkpoint_ack",JSONObject()).put("mined_data","0x1234"))
        assertFalse(policy.allows(sign,true))
        assertTrue(policy.allows("txnminepost data:0x1234",true))
        assertFalse(policy.allows("txnminepost data:0x1235",true))
    }

    @Test
    fun nodeGoldenCommitmentAndAuthentication() {
        val f = f()
        assertEquals(78, ProofProtocol.job(f.getJSONObject("job"), f.getString("pin")).wire.length)
        val a = f.getJSONObject("auth")
        val key =
            NativeAuth.key(a.getString("proof"), a.getString("challenge"), a.getString("token"))
        assertArrayEquals(NativeAuth.hex(a.getString("key")), key)
        assertEquals(
            a.getString("mac"),
            NativeAuth.mac(
                key,
                "POST",
                a.getString("path"),
                a.getString("time"),
                a.getString("nonce"),
                a.getString("body"),
            ),
        )
        assertEquals("https://gateway.test", NativeAuth.origin("https://GATEWAY.test:443/"))
        fails { NativeAuth.origin("http://gateway.test") }
        fails { NativeAuth.origin("https://a@host") }
    }

    @Test
    fun tamperedJobAndPinFailClosed() {
        val f = f()
        fails { ProofProtocol.job(f.getJSONObject("job"), "00".repeat(32)) }
        f.getJSONObject("job").getJSONObject("payload").put("max_input", "1")
        fails { ProofProtocol.job(f.getJSONObject("job"), f.getString("pin")) }
    }

    @Test
    fun walletSpendRestrictions() {
        val f = f()
        val job = ProofProtocol.job(f.getJSONObject("job"), f.getString("pin"))
        val tx = f.getJSONObject("transaction")
        ProofProtocol.transaction(tx, job)
        tx.getJSONArray("outputs").getJSONObject(0).put("address", "0x" + "ff".repeat(32))
        fails { ProofProtocol.transaction(tx, job) }
        assertEquals(
            "0.00000000000000000000000000000000000000000001",
            ProofProtocol.amount(
                ProofProtocol.units("0.00000000000000000000000000000000000000000001")
            ),
        )
        fails { ProofProtocol.units("1e-3") }
    }

    @Test
    fun duplicateAndReorgNeverResign() {
        val f = f()
        val s = Store()
        val c = Core(f)
        val g = Gateway(f)
        assertEquals("CONFIRMED", run(f, s, c, g).getString("phase"))
        assertTrue(s.released)
        run(f, s, c, g)
        assertEquals(1, c.calls.count { it.startsWith("txnsign ") })
        assertEquals(1, c.calls.count { it.startsWith("txnminepost ") })
        g.verified = false
        assertEquals("AWAITING_VERIFICATION", run(f, s, c, g).getString("phase"))
        assertEquals(1, c.calls.count { it.startsWith("txnsign ") })
    }

    @Test
    fun positiveScriptCountDoesNotOverrideRejectedScriptVerdict() {
        val fixture = f()
        val store = Store()
        val core = Core(fixture).apply { scriptsValid = false }
        val gateway = Gateway(fixture)
        fails { run(fixture,store,core,gateway) }
        assertTrue(store.state!!.getBoolean("sign_requested"))
        assertTrue(core.calls.none { it.startsWith("txnmine ") || it.startsWith("txnminepost ") })
    }

    @Test
    fun lostSignatureReplyRecoversExistingSignature() {
        val f = f()
        val s = Store()
        val c = Core(f).apply { lostSign = true }
        val g = Gateway(f)
        fails { run(f, s, c, g) }
        assertTrue(s.state!!.getBoolean("sign_requested"))
        run(f, s, c, g)
        assertEquals(1, c.calls.count { it.startsWith("txnsign ") })
    }

    @Test
    fun lostSignatureAndMissingRowNeedsManualReview() {
        val f = f()
        val s = Store()
        val c = Core(f).apply { lostSign = true }
        val g = Gateway(f)
        fails { run(f, s, c, g) }
        c.exists = false
        fails { run(f, s, c, g) }
        assertEquals(1, c.calls.count { it.startsWith("txnsign ") })
        assertFalse(c.calls.any { it.startsWith("txnmine ") })
    }

    @Test
    fun lostPostReconcilesKnownId() {
        val f = f()
        val s = Store()
        val c = Core(f).apply { lostPost = true }
        val g = Gateway(f)
        fails { run(f, s, c, g) }
        assertTrue(s.state!!.has("mined_data"))
        run(f, s, c, g)
        assertEquals(1, c.calls.count { it.startsWith("txnminepost ") })
        assertEquals(1, c.calls.count { it.startsWith("txnsign ") })
    }

    @Test
    fun gatewayOfflineKeepsArtifactWithoutPosting() {
        val f = f()
        val s = Store()
        val c = Core(f)
        val g = Gateway(f).apply { down = true }
        fails { run(f, s, c, g) }
        assertTrue(s.state!!.has("mined_data"))
        assertFalse(c.calls.any { it.startsWith("txnminepost ") })
        g.down = false
        run(f, s, c, g)
        assertEquals(1, c.calls.count { it.startsWith("txnmine ") })
    }

    @Test
    fun lifecycleAndPermissionsBlockWrites() {
        val f = f()
        val s = Store()
        val c = Core(f)
        val g = Gateway(f)
        fails { run(f, s, c, g) { false } }
        assertTrue(c.calls.isEmpty())
        c.admin = false
        fails { run(f, s, c, g) }
        assertFalse(c.calls.any { it.startsWith("txncreate ") })
    }
}
