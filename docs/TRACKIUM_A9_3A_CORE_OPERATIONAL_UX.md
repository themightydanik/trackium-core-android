# Trackium Core A9.3a · Operational navigation

Baseline Core `6de68e504081d66df77a8e52e6279b60db4e8f2f`, the merge of PR #16.

## Implementation inventory

| Existing surface | A9.3a change |
| --- | --- |
| Native Home and host node | Names the product Trackium Core. Home puts observed embedded Minima status above the separate Gateway session. Node status, wallet observation and return to the host use their existing actions. |
| Section selector | Home, Devices, Cargo, Evidence and Settings. Saved internal section keys remain compatible. |
| Devices and Field Map | Device entry names its destination. Detail shows the tracker name and authorized availability before the map, then source, accuracy and separate timestamps. Narrow screens use bounded map height and paired zoom/fit controls. |
| Local routes and stops | Home opens the existing independent Field Map directly. Existing offline basemap, route preview, activation and encrypted plans still apply. |
| Cargo, evidence and settings | Retain existing authorized views, pairing, export and publication workflows. Visible detail Back and Android Back share cleanup of the pending field epoch, scoped observation and road preview. |

The host and existing read-only node observer own node lifecycle/status. Core uses the reported node version, peers and height when available. The display can show that the node has yet to be observed or that the view lost its connection in the background. Peer count and Gateway session status cannot establish synchronization. Wallet locking, direct-node transport, synchronization, keys, signing and publication are outside this change.

## Screens and verification

The native Activity hierarchy was captured using Robolectric's native graphics backend at 360 × 800, with a disposable observation and no embedded-node connection. A full Android emulator and a physical handset were unavailable. These images are fixture captures of native views. The secure-window flag remains enabled.

- [Home, node unobserved and Gateway unpaired](assets/a9-3a/home-unobserved.png)
- [Device Field Map, offline last-known Cell/LBS estimate](assets/a9-3a/device-cell-last-known.png)

The added Activity regression exercises the real section labels, Home → Devices → Field Map, the rendered accuracy circle, visible and system Back handlers, and the existing local field plan entry. A9.1b fixture coverage continues to exercise GNSS coexistence, Cell/LBS freshness, unknown measurement time, timeout retention and revocation. Existing lock/identity, routing, embedded transport, and publisher regression suites are part of the review build.

## Reproducible review APK

Build from the PR head with JDK 21.0.13+9, Android platform 36/build-tools 35.0.0, the pinned wrapper and existing tools in [CI_DEBUG_APK](CI_DEBUG_APK.md).

```sh
scripts/ci-debug.sh
(cd dist && sha256sum -c SHA256SUMS)
```

The review artifact includes source revision, package/version, APK checksum and signing certificate. CI uses an ephemeral debug signing identity. Use an approved spare handset or a debug build signed by the same certificate for in-place upgrade. Preserve the existing app and wallet. The release blockers in [LICENSE_AUDIT](LICENSE_AUDIT.md) still apply.

## Handset acceptance

1. Record handset model, Android version, page size, review APK and signer fingerprints, and approved Gateway revision. Use an authorized test account and the existing native observation contract from A9.1a.
2. Unlock Core and observe the embedded Minima node on Home. Record the real version, peer count, height, observation time and host sync status. Exercise locked and disconnected states. Do not run a publication or spend.
3. Pair through the approved flow and open a granted physical tracker from Devices. Confirm source-specific GNSS or unverified Cell/LBS, radius, measurement time or unknown, receipt time and resolution time. Inspect the same scope through offline/reconnect and revocation.
4. Pan, zoom and use Fit all. Open the independent map and edit a disposable local waypoint plan. Verify back to Home, device detail to Devices, and access to Cargo, Evidence and Settings. Test portrait, landscape, light/dark, keyboard, font scaling and system Back.
5. Recheck the embedded host after returning. Record observed peer synchronization and actual proof availability separately. Mark any unavailable physical telemetry or Minima dependency as blocked. See [PHONE_ACCEPTANCE](PHONE_ACCEPTANCE.md) for the full security and compatibility checklist.

A future A9.3b change can address handset-confirmed predictive Back, search/keyboard or large-text layout defects. A9.3a leaves the host tab structure and account flows in place.
