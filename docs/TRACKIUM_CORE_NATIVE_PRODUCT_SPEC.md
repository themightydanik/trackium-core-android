# Trackium Core native product specification

Android baseline `db9ba8aa2dff380cb88bad16878a06f9fa1ab70c`. Merged Gateway baseline
`70941678b87b7fc55d1a94ab8bb2dd648b6dad7f`, including Core company pairing v2.

## Inventory and architecture

The host MainActivity unlocks Core and owns Minima, Wallet and the native shell.
The integrated Trackium MainActivity uses the presentation-only CoreShellNavigation
bridge. Its previous Gateway workspace uses a manually paired HMAC NativeGateway
and provides shipment/device summaries and evidence. CoreConnectionActivity handles
activated-tracker app links. OfficialDeviceAccess has the installation P-256 key,
QR tracker activation and signed tracker observations. LocalFieldPlan and FieldRoads
persist independent field routes and decode road shapes. ObservationPlot distinguishes
planned and road geometry from physical observation types. SecureStore encrypts atomic
files with Android Keystore and excludes them from backup. The existing host service
owns foreground startup and node lifecycle. EmbeddedCorePort only permits fixed local
observations. NativePublisher's live wallet path remains disabled in the host.
The existing Gradle workflow verifies sources, lint, tests and a review APK.

The native workspace uses the existing Activity and host navigation. Home, Fleet,
Shipments and Devices are fixed destinations. More opens Activity, Company, Evidence,
Minima, Wallet and Settings. Shipment details group Overview, Route and Operations,
and Back restores the previous shipment context. The Fleet map labels its schematic
mode when an offline basemap is unavailable. Existing tracker activation, local routes
and diagnostics remain available through the local workspace.

## Gateway operations and acceptance

| Screen | Existing contract | Acceptance |
| --- | --- | --- |
| Company | `POST /v1/core-company/{inspect,register,claim,renew}`, signed `GET/DELETE /v1/session` | Reject malformed or untrusted QR before network. Show authoritative company and installation fingerprint. Register after consent, claim after owner approval, recover after restart and revoke on explicit disconnect. |
| Home | `GET /v1/session`, `GET /v1/shipments` | Disconnected view exposes local node and connection. Connected view summarizes the loaded company page without implying whole-fleet counts. |
| Fleet | Shipment details, `/road-routes/active`, `/v1/devices/{id}/location` | Select shipment, plot checkpoints, road and available observations with separate provenance. Preserve selected shipment across navigation and recreation. |
| Shipments | `/v1/shipments`, `/{id}/transitions`, `/workspace/{archive,restore,delete}` | Create a draft, edit it, inspect checkpoints, transition, archive/restore and confirm deletion using server versions. |
| Routes | `/v1/routes/calculate`, `/v1/shipments/{id}/road-routes` | Calculate and propose against the current generation, review revisions, approve and activate or surface conflicts. |
| Operations | Shipment `/operations`, `/assignments`, `/completion` | Submit reports, review, confirm independent receipt and complete manually or exceptionally using server versions. Read the receipt. |
| Devices | `/v1/devices`, `/{id}/{location,events,diagnostics,radio-positions}`, documented account device actions | Register, rename, enable, activate or enroll where authorized. Distinguish GNSS from approximate radio positions and show freshness. Preserve existing physical tracker field flow. |
| Activity | Shipment `/events`, `/evidence-timeline` | Select the related shipment, filter events and retain their source and time. |
| Evidence | Shipment `/proofs`, `/v1/proofs/{id}/{verify,bundle}`, configured Integritas | Present provenance and publication state, verify and export through Gateway. Live wallet signing stays gated by the existing host capability. |
| Minima | Existing host and EmbeddedCorePort | Launch disconnected, observe real local status, navigate to Wallet and leave node lifecycle unchanged. |
| Settings | Existing theme preference and local tools | Apply light/dark, access standalone tools, and return without duplicating the host back stack. |

Gateway remains authoritative for write validation, independent receipt confirmation,
publisher policy and feature availability. There is no global tenant event feed in
this contract, so Activity uses the selected shipment. Physical tracker provisioning
outside the documented company/device API remains an operator workflow.

## Offline, trust and Android lifecycle

Company connection requires the independently configured official HTTPS origin and
platform certificate validation. Company data lives separately from local Minima and
field plans. Display a company snapshot only within its authorization deadline and
only for its own grant. Mark connectivity failures as offline, invalidate on verified
revocation and never queue offline writes. Keep credentials in SecureStore and the
existing non-exportable installation key. Back and rotation restore destination and
non-secret identifiers. Backgrounding detaches presentation work and does not stop
the host service. There is no new runtime permission beyond the camera permission
used by the existing QR scanner. Internet and the existing foreground-service
permissions belong to the host.

Validate signing and strict QR parsing in JVM tests, verify the owner-approved path
against a disposable Gateway, and exercise native screens, Back, rotation, offline,
relaunch and theme on Android. Record emulator, Gateway fixture and physical-device
results separately. Physical tracker and release acceptance remain explicit gates.

## Review builds and evidence

Run `scripts/ci-debug.sh` with the existing pinned Android SDK and JDK setup.
The PR workflow uploads the debug review APK and, after the native instrumentation
job, `trackium-core-native-screenshots-<run-id>`. The view images are drawn from
the Android emulator with disposable mocked company records. Live location and
wallet views keep the host's secure-window policy.

The Android instrumentation exercises Keystore-backed pairing signatures, claim
before and after simulated owner approval, secure restart, renewal, signed writes,
revocation and explicit disconnection. The company workspace loses access when
a renewal is rejected. The mock supplies data for the screenshot stages. A separate emulator scenario
uses the pinned merged Gateway and a disposable PostgreSQL instance to exercise
owner approval, signed creation and editing, readback, renewal and disconnect.
It uses adb reverse for the test transport. Production certificate validation,
physical scans and tracker measurements require separate acceptance.

## PR 4 cross-repository limitation

The current Gateway contract omits the company roster from installation
credentials. Core displays and revokes existing field assignments. Selecting a
recipient for a new assignment remains in the web workspace until Gateway has
an authorized directory with display labels. The host's existing local proof
export and test evidence are available. Live local wallet signing remains
disabled by the established host capability gate.

Offline company snapshots are bounded in-memory and never persisted. Closing
the process clears them. The encrypted connection can resume on relaunch.
A request interrupted without its response must be reconciled through the
existing idempotency key or a fresh server read. There is no offline write queue.
