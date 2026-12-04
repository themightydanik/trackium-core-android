# Trackium demo readiness

Gateway reference is `70941678b87b7fc55d1a94ab8bb2dd648b6dad7f`. The bundled
Minima JAR reports `1.1.2.31-euro4` in standard mode and
`1.1.2-TEST.31-euro4` on the disposable solo chain.

## Compatibility matrix

| Operation | Current Core implementation | Acceptance evidence |
| --- | --- | --- |
| Geographic Fleet map | MapLibre Native 13.8.0 uses the pinned Gateway's deployed Protomaps vector release, the Lite layer styles and shared glyphs. Native overlays show Valhalla routes, checkpoints and AOVX observations. | Light and dark emulator captures show the public Kyiv Valhalla route. Tracker overlays in these captures are labelled fixtures. An unavailable basemap leaves a clearly labelled schematic. |
| Company approval | The existing Lite owner approval selects the `local` / `android_minimaapi` policy. Core reads the signed job and asks for separate wallet consent. | The acceptance fixture calls the production Gateway approval endpoints using a disposable company administrator key. It then retrieves the signed job using an Android Keystore-backed company session. The plain customer cookie has no proof-admin scope in this pinned Gateway. |
| Embedded signing | The observation port remains read-only. The restricted EmbeddedPublication port binds NativePublisher to the selected job, issuer, tenant, wallet address, foreground authorization and encrypted journal. The node owns WOTS+ and key-use state. | The acceptance fixture uses the actual app node and command transport. Its explicit private consent is available only with a TEST node on a disconnected emulator. |
| Construction and validation | Token `0x00`, exact amounts, same-address change, input cap, zero requested burn and STATE 250 commitment. NativePublisher requires positive amount, signature, script, MMR and transaction verdicts before mining. | The solo-chain and Android host tests exercise the bundled command sequence. The connected fixture compares the exact signed job, mined artifact, checkpoint and broadcast transaction. |
| Ambiguous outcomes | NativePublisher records signing intent before dispatch and preserves the signed/mined identity, checkpoint and post attempts. | CI deliberately discards the completed sign and post replies and restarts the Android process at each boundary. It checks the restored signature and transaction, exact TxPoW identity and command counts. |
| Inclusion and independent verification | Embedded inclusion is checked against the block and transaction. Gateway reconstructs and independently verifies proof evidence from its read-only chain connection, and Core requires agreement on the inclusion block. | The connected fixture compares Gateway's verdict, local inclusion and the identity rendered by the actual Core Evidence screen. The Gateway fixture reads live responses from the isolated validating node through a read-only port. |
| Public Explorer | Core builds a public link only for valid Mainnet proof records. | Private fixture evidence suppresses the public link. A real Mainnet transaction and Explorer lookup still require operator acceptance. |

A Core-side company approval action would need a Gateway precondition that
checks the expected publisher kind and transport against the locked policy
row. Existing Lite callers may keep their current contract. Company roster
and new assignment recipients still require Lite.

## Reproduce the connected private acceptance

The Android emulator job in `.github/workflows/trackium-core-debug.yml` starts
the pinned Gateway with a disposable PostgreSQL schema and ephemeral job
signing key. It starts a fresh Android solo wallet in airplane mode and
runs `GatewayPublicationAcceptanceTest` on the actual application in three
processes. The phases are `sign`, `post` and `verify`. The fixture uses
ADB reverse for Gateway and a loopback forward to a read-only Android
chain reader. The bundled solo node uses header chain ID `0x00`, but
the test asserts TEST runtime, a fresh isolated genesis and zero peers
before wallet execution. The fixture exports only public evidence.

The standalone command check remains available as
`python3 scripts/test-minima-solo.py JAVA JAR_CLASSPATH`. Use the bundled
Minima JAR, H2 and Bouncy Castle JARs from the Android build. It is an
isolated node check, with no Gateway or Android UI.

## Physical acceptance checklist

1. Use an approved device and an AOVX with a company binding. Install the
   review APK without clearing the existing wallet or journal. Verify the
   embedded node starts, reaches peers, syncs and reports its exact version.
2. On the approved HTTPS Gateway, generate a company QR in Lite. Scan it in Core,
   compare fingerprints, approve, claim and relaunch. Check company selection
   and verify that revocation cuts off old data and renewal.
3. Create or edit a shipment, assign the physical tracker, calculate a real
   Valhalla route and record distance, duration and graph provenance. Propose,
   approve and activate the revision. Verify it against the on-device geographic
   basemap. Move the physical tracker and compare measurement, receipt, and
   resolution timestamps, uncertainty and stale states in Lite and Core.
4. Record one logistics event and confirm its immutable identifier and provenance
   in both clients. Keep physical observations distinct from manual actions.
5. Stop before Mainnet until the embedded signing and recovery gate in the matrix
   is complete. A separately authorized operator must use the designated funded
   publishing address on a synced node, check the event commitment and opt in
   explicitly to a single publication. Preserve the journal if broadcast times
   out. Reconcile the existing mined artifact before considering any new action.
6. Record the actual TxPoW ID, height, block ID and depth from a trusted verifying
   node and compare the independent Gateway verification in Lite and Core. Open
   the corresponding public Explorer page. Explorer visibility alone is not
   confirmation. Retain the verification evidence for later pruning.

Physical QR camera pairing, AOVX field observations, production handset TLS,
a funded Mainnet wallet publication and public Explorer visibility require
separate device acceptance. CI never uses an operator wallet.
