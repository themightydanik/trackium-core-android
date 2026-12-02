# A9.1b native Core Cell/LBS

Baseline Core main `dd8c938ea62402d3546e8d5b707568d9ca82e6ec`. Gateway A9.1a is merged at `3d98034f728a9850cfe8ff165828e3f956f9f6d5`. Both signed PostgreSQL contract tests were executed on the same source tree as that merge. This does not establish the production deployment revision.

## Field Map and security

Devices → Open device observation opens the existing native Field Map. The plot adds a dashed blue accuracy circle and square center for an unverified Cell/LBS estimate. GNSS remains the mint marker with its existing breadcrumb history. Cell estimates do not enter GNSS route-deviation logic or modify local stops, Cargo or evidence. The plotted radius uses the native map's local degree-to-meter approximation.

Only the dedicated resolved `last_cell_position` field is read from the existing signed installation response or the native-session `/location` response. The bounded mixed radio history is never used to replace that estimate. Missing/null is safe on an older or disabled Gateway. Measurements age locally into Current, Recent and Historical using the 60-second and five-minute thresholds. A server indication of stale cannot become fresh on the client. Unknown measurement time stays Last known, and receipt time and provider resolution time are displayed independently.

Selected estimates live in memory only. A temporary DNS, connection or timeout failure may reuse the prior estimate for the same foreground device and authorization context, marked Last known and offline. Native context includes Gateway, tenant, signed session identity and device. Installation context includes the fixed Gateway, installation grant and device. Session identity is held privately for comparison. API rejection, disabled device, invalid or successful empty response does not permit offline fallback. Changing selection, leaving the detail, changing scope or backgrounding clears the estimate or discards pending results. On reconnect the newly authorized response replaces the old one. A remote revocation cannot be detected during an outage. The next denied response removes the estimate. Existing SecureStore, installation signing, PoP and embedded Minima operations remain in place.

## Reproduce a review APK locally

Use the JDK and Android SDK pins and existing debug workflow setup in [CI_DEBUG_APK.md](CI_DEBUG_APK.md). Install the pinned SDK and dependencies, initialize a local debug identity as documented, then run from repository root:

```bash
bash scripts/fetch-robolectric-jars.sh /tmp/trackium-robolectric
export TRACKIUM_ROBOLECTRIC_JARS=/tmp/trackium-robolectric
./gradlew --no-daemon --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process \
  :integrated-trackium:testDebugUnitTest :app:assembleBlockDebug
sha256sum app/build/outputs/apk/block/debug/app-block-debug.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --print-certs \
  app/build/outputs/apk/block/debug/app-block-debug.apk
```

The recipe reproduces a build from the same source and toolchain. Debug keys differ by workstation, so signed checksums can differ. No production signing or external APK distribution is requested.

## Synthetic render evidence and test scope

Native Canvas captures produced by Robolectric using synthetic coordinates show [Cell/LBS, GNSS and a local stop](assets/a9-1b/cell-and-gnss.png) and [Cell/LBS without GNSS](assets/a9-1b/cell-only.png). These are plot component screenshots. Handset rendering, live Gateway replay and peer synchronization remain separate acceptance gates.

To regenerate captures, set `TRACKIUM_CELL_MAP_SCREENSHOTS` to an existing directory and run the integrated unit task with `--rerun`. The Canvas test checks the 900 m radius conversion and draws the native plot, and separate model tests cover freshness, malformed/legacy payloads and transport fallback. Existing embedded adapter/lock tests exercise the code boundary using fixtures; they do not start a live Minima node.

## Handset acceptance

1. Record the APK source, SHA-256, signer, package/version, ABI and OS. Install on a supported spare handset with a disposable wallet. Check signature compatibility before upgrading; preserve any existing wallet and host data.
2. Pair with an authorized installation. Confirm marker and radius for an approved same-binding Cell/LBS estimate with GNSS off. Compare its provenance and accuracy with Lite. Confirm Last known after five minutes, including separate receipt/resolution timestamps and unknown measurement time.
3. Open a device with both GNSS and Cell/LBS. Verify distinct markers, map fit, local plan and offline basemap. Later unresolved reports should not displace the last successful estimate.
4. Disconnect within the authorized detail and check the offline label. Reconnect; verify the latest result or explicit empty state. Repeat across background/resume, tenant/session switch and another installation. Confirm no previous marker crosses scope or appears after grant revoke and refresh.
5. On the same device, exercise embedded host startup, sync status and authorized read-only observation. Confirm pause/lock and reconnect boundaries. No signing, publication or production provider calls are needed for a fixture rehearsal. Physical Cell/LBS acceptance needs an independently corroborated live estimate.
