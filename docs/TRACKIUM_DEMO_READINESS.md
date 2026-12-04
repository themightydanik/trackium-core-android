# Trackium demo readiness

Core baseline is merged main `712948c`. Gateway baseline is merged main
`70941678b87b7fc55d1a94ab8bb2dd648b6dad7f`. The supplied Minima AI Skill
v1.2.0 is a compatibility reference. The bundled JAR and Gateway contract
determine what the application can actually execute.

## Compatibility matrix

| Operation | Minima reference | Bundled implementation | Trackium behavior and verdict | Required change and evidence |
| --- | --- | --- | --- | --- |
| Node access | Use compatible native transport and limit commands and responses | `app/libs/minima.jar`, `GlobalParams.MINIMA_VERSION` evaluates to `1.1.2` | `EmbeddedCorePort` uses the host's in-process DirectNodeApi and only permits fixed read commands. The historical publisher requires `1.1.2.31-euro4`. | Keep wallet writes gated. Prove the embedded status payload and prove a local publication capability bound to one approved job. JAR loaded on JDK 21, no wallet started. |
| Construction and commitment | Native token `0x00`, exact amounts and change, one transaction STATE | JAR contains the manual transaction classes | Existing ProofProtocol validates signed job, state and transaction invariants. The historical publisher uses a 0.001 self-transfer, bounded inputs and no requested burn. | Preserve wire format and independently pin the deployment's issuer. Exercise real input selection, conservation and state persistence in an isolated wallet first. Source inspection only. |
| Wallet signing and MMR | Conventional manual order `txnsign → txnbasics → txnpost`. Node owns WOTS counters. | JAR `txnbasics` calls `txnutils.setMMRandScripts`. `txnsign` signs the transaction ID. | Historical NativePublisher does state, basics, durable `SIGN_REQUESTED`, then signs. It uses mine/post rather than conventional txnpost. | Determine a working order with the exact JAR on a disposable network. Test key-use and crash recovery. Bytecode inspection does not establish the executable sequence. |
| Validate before posting | Read nested scripts and MMR verdicts, amounts and signatures | JAR `txncheck` emits `valid.scripts`, `valid.mmrproofs`, `validamounts`, `allsignaturesvalid` and `validtransaction` | NativePublisher fails closed unless the aggregate, amount, signature, script and MMR verdicts are all positive. | Synthetic rejection test separates script count from verdict. Validate genuinely valid and invalid transactions privately before enabling writes. |
| Mine and submit | Preserve exact identifiers and reconcile timeouts without re-signing | Both `txnmine` and `txnminepost` are in the JAR. `txnmine` emits `txpowid` and artifact data. | NativePublisher has durable signing/mining checkpoints and an unknown-outcome path for its historical transport. | Exercise current host callback, result reconciliation and restart behavior privately. No submission executed. |
| Chain inclusion | Query node on-chain and corroborate independently. Retain evidence past pruning. | Existing Gateway has separate reader and proof verification APIs. | Core exposes the reported depth alongside an explicit verification result. TxPoW links require live mode, Mainnet and a syntactically valid ID. | Hardware demo must show independent inclusion and depth for a newly authorized event. Explorer host HTTP smoke and Android validation tests are separate from acceptance of any individual transaction. |

## Gateway and map integration

Core uses its existing signed QR v2 company session, B3 routes, proof lists,
verification API and AOVX projections. No handset positioning is involved. The
native map draws public same-origin XYZ rasters when the Gateway serves them.
Map tile requests carry no company identity, headers or cookies. They reveal
the approximate viewport to the same Gateway. The tile renderer uses Mercator
for geometry alignment, gives OSM attribution and keeps schematic/offline
linework available. Dark tiles are preferred in dark mode with light tiles as
fallback. Trackers remain visibly separate from checkpoint visits.

The current live Gateway responded HTTP 404 to the Kyiv raster sample and
HTTP 200 to the regional vector coverage index. Therefore this Android build
requires a configured compatible Gateway XYZ mount for detailed cartography.
Native consumption of the deployed Protomaps vector release remains open.
An isolated deployment can set the existing `LITE_ROAD_TILES_DIR` and optional
dark tile directory. Production changes require separate authorization.

Company roster and new assignment recipients still require the Lite workspace.
The company installation can read and revoke existing assignments. No roster
API change is included. The verification UI uses existing Gateway access and
does not activate the separate embedded wallet publication capability.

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

No physical phone, AOVX field movement, funded wallet, publication, chain
inclusion or production TLS on a handset was exercised in this work.
