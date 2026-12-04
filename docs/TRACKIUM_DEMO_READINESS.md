# Trackium demo readiness

Core baseline is merged main `712948c`. Gateway baseline is merged main
`70941678b87b7fc55d1a94ab8bb2dd648b6dad7f`. The supplied Minima AI Skill
v1.2.0 is a compatibility reference. The bundled JAR and Gateway contract
determine what the application can actually execute.

## Compatibility matrix

| Operation | Minima reference | Bundled implementation | Trackium behavior and verdict | Required change and evidence |
| --- | --- | --- | --- | --- |
| Node access | Use compatible native transport and limit commands and responses | `app/libs/minima.jar`, `GlobalParams.MINIMA_VERSION` evaluates to `1.1.2` | `EmbeddedCorePort` uses the host's in-process DirectNodeApi and only permits fixed read commands. The historical publisher requires `1.1.2.31-euro4`. | Keep wallet writes gated. Prove the embedded status payload and prove a local publication capability bound to one approved job. Base field is distinct from the runtime microversion. The isolated node reported `1.1.2-TEST.31-euro4`; Android host runtime readiness remains a separate gate. |
| Construction and commitment | Native token `0x00`, exact amounts and change, one transaction STATE | JAR contains the manual transaction classes | Existing ProofProtocol validates signed job, state and transaction invariants. The historical publisher uses a 0.001 self-transfer, bounded inputs and no requested burn. | Preserve wire format and independently pin the deployment's issuer. Exercise real input selection, conservation and state persistence in an isolated wallet first. Source inspection only. |
| Wallet signing and MMR | Conventional manual order `txnsign → txnbasics → txnpost`. Node owns WOTS counters. | JAR `txnbasics` calls `txnutils.setMMRandScripts`. `txnsign` signs the transaction ID. | Historical NativePublisher does state, basics, durable `SIGN_REQUESTED`, then signs. It uses mine/post rather than conventional txnpost. | The exact JAR accepted state → basics → sign on the private solo chain. Android journal, key-use and process interruption still require end-to-end validation. |
| Validate before posting | Read nested scripts and MMR verdicts, amounts and signatures | JAR `txncheck` emits `valid.scripts`, `valid.mmrproofs`, `validamounts`, `allsignaturesvalid` and `validtransaction` | NativePublisher fails closed unless the aggregate, amount, signature, script and MMR verdicts are all positive. | Synthetic rejection test separates script count from verdict. Validate genuinely valid and invalid transactions privately before enabling writes. |
| Mine and submit | Preserve exact identifiers and reconcile timeouts without re-signing | Both `txnmine` and `txnminepost` are in the JAR. `txnmine` emits `txpowid` and artifact data. | NativePublisher has durable signing/mining checkpoints and an unknown-outcome path for its historical transport. | The private JAR run mined, posted and found the fixture transaction with the on-chain query. The Android host and Gateway reconciliation were outside that run. |
| Chain inclusion | Query node on-chain and corroborate independently. Retain evidence past pruning. | Existing Gateway has separate reader and proof verification APIs. | Core exposes the reported depth alongside an explicit verification result. TxPoW links require live mode, Mainnet and a syntactically valid ID. | Hardware demo must show independent inclusion and depth for a newly authorized event. Explorer host HTTP smoke and Android validation tests are separate from acceptance of any individual transaction. |

## Reproduce the isolated node check

Run `python3 scripts/test-minima-solo.py /path/to/java "app/libs/minima.jar:/path/to/h2-2.1.214.jar:/path/to/bcprov-jdk15on-1.69.jar:/path/to/bcpkix-jdk15on-1.69.jar:/path/to/bcutil-jdk15on-1.69.jar"`.
The script fixes the node to loopback solo mode, requires a runtime TEST
version before constructing a transaction, and starts with a disposable wallet.
It constructs a 0.001 self-transfer with fixture STATE 250, applies MMR and
script proofs, signs, checks the five verdicts, mines, posts, and polls
`txpow onchain` against that same private chain. This exercises node commands
and inclusion. It uses a fixture state and does not exercise a Gateway-issued
job, the Android wallet UI, a second independent verifier or Mainnet.
The empty transaction probe also showed why `validtransaction=true` is
insufficient: the same node reported `validamounts=false` for that transaction.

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

## PR 19 continuation

Fleet now builds a native MapLibre style from the Lite vector layers, discovers
the active release from the pinned Gateway's public workspace, validates its
coverage metadata, and uses the same PBF tiles and glyph URLs as Lite. The
Android style snapshot comes from Gateway main `7094167`,
`assets/v2/vector-basemap.js`. MapLibre Native Android 13.8.0 is distributed
under the BSD 2-Clause License. Vector data attribution remains OpenStreetMap
contributors and Protomaps. Route, checkpoint and AOVX observations are separate
GeoJSON overlays. Schematic linework remains available for offline and render
failures. CI has a dedicated geographic capture using the existing public Kyiv
Valhalla fixture and explicitly labelled emulator tracker observations.

Company QR sessions use the existing local-job, checkpoint and result endpoints
after company approval in Lite. The current approval endpoint does not accept
an expected publisher kind or transport. A Core-side approval call could race
a change to a server publisher policy and authorize the wrong signer. To add
approval directly in Core, extend the Gateway approval request with an
optional expected local publisher kind and transport and enforce these against
the locked policy row before approving. Existing Lite callers can omit them. The company policy must already select the local
`android_minimaapi` transport with a funded wallet address. A review fetches
the deployment signer fingerprint over the pinned authenticated Gateway and
checks the signed event chain and policy address. An explicit confirmation
pins that signer for subsequent publications in this company and authorizes
only the selected job. The embedded command capability is private to the
bundled app, bound to the job and its journal, and closes when the view or
grant changes. It sends no wallet secrets. The normal observation port still
has no wallet commands.

The Android host test runs the real APK node on a disposable private chain and
uses its in-process transport for the transaction. The signed-job command
policy and recovery cases run separately in JVM tests. A private-chain host
test is not an end-to-end Mainnet proof, a production Gateway policy check or
a physical AOVX acceptance result. Run the checklist above on a suitably
configured company and synchronized funded wallet, with explicit authorization
for its selected event. The production deployment and company roster contract
are unchanged.
