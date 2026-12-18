# StudioBox 3.0 Professional Engineering Edition — candidate acceptance

## Scope

The redesign branch is a development candidate. The CI evidence package records one exact source revision, its signed debug APK, the actual automated test totals, the protected-overlay hashes, the four locked security checksums, the APK v2 signer certificate fingerprint, and the resolved debug runtime dependency inventory. It is not a production release approval. The existing 3.0-dev release policy remains unchanged.

## Verify the candidate before installation

1. Check the workflow run succeeded on `3.0-ui-redesign`.
2. Compare its head SHA with `verification.json`.
3. Verify the SHA-256 of every packaged file against the manifest, especially `StudioBox-Android-3.0-Dev.apk` and `StudioBox-3.0-Source.tar.gz`.
4. Verify the APK v2 signature and signer certificate identity. If persistent signing was unavailable, the manifest explicitly records that. Do not treat fallback debug signing as a stable production identity.
5. Retain the source snapshot and evidence together. The source snapshot contains the tracked Git revision, including the baseline source archive and overlays. It does not contain private signing credentials. A rebuild must use the workflow's extraction/build process, compatible SDK and dependencies, and the owner's authorized signing configuration.

## Backend integration and release gates

| Area | Required evidence |
|---|---|
| Navigation | Launch the professional shell, open Dashboard, Devices, Tools, Workspace, Activity, Health Center, Reports, and Settings. Back and forward must preserve the correct host route. |
| Visual acceptance | Compare all eight screens with the approved tablet references, including narrow and landscape layouts, color, typography, persistent security/session bar, scroll and touch controls. Record screenshots; unit tests do not prove rendered appearance. |
| Real inventory | Plug in a known authorized USB device, verify VID/PID, permission handling, detach and reconnect. Scan BLE, verify observed RSSI/name/service evidence; advertisements do not prove downstream identity. |
| Transport | Use an authorized test target for compatible read-only USB, UART/serial, and BLE diagnostics. Distinguish attachment, transport readiness and genuine downstream response. Test ADB/Fastboot only with the correct interfaces. |
| Device intelligence | Reopen a saved profile, verify it is metadata only until session revalidation; inspect available read-only commands and actual responses. Do not infer command support from a bridge descriptor. |
| Security | Verify the locked default, explicit target authorization, single-use confirmation, disarm, permission revocation, stale-target rejection and disconnect. Never simulate a successful hardware write or retry uncertain delivery. |
| Workspace | Create and reopen local project metadata; closing a project must not affect device authorization. Confirm existing file, firmware and command workspaces are accessible. |
| Activity and reports | Review persisted actual activity; use the existing sanitized export preview and explicitly selected document destination. Confirm reports contain no raw firmware, credentials or fabricated operation outcomes. |
| Health | Observe real resource readings, unavailable metrics, incident details and stale evidence. A refresh is not proof of recovery; never claim repair without post-recovery evidence. |
| Lifecycle and recovery | Exercise app background/resume, orientation changes, permission denial, target disconnect, interrupted document selection, and long-running operations on the authorized tablet. Record actual results. |

Physical tablet checks and final visual acceptance start as **PENDING**. They must be recorded from a real tablet and authorized hardware, not inferred from CI, source contracts or a mock transport.

## Known boundaries requiring explicit review

The Activity now projects actual coordinator-owned attachment, USB serial/BLE readiness and external authorization into the central lifecycle without granting writes. Native interfaces and USB descriptors are attachment evidence only. Physical permission loss, detach/reconnect, stale callback handling, and BLE disarm still require tablet acceptance. USB serial and BLE write observations cover transport completion and uncertain delivery within the current coordinator lifetime. They do not verify downstream execution. Open Health Center → Feature audit to review the 33 registry entries plus Workspace and Reports navigation. Verify each of the eight screens independently. Ready navigation does not imply that its hardware operations are available. Unverified items require additional evidence before release. Not all specialized hardware operations are available on every target or Android device. Maintain the original release gate; do not promote this candidate or modify another branch without authorization.

## Local project editor acceptance

Create a project, edit its name and optional objective, close and reopen it, then verify that its ID, creation time, selection and device authorization are unchanged. Reject invalid or stale edits without replacing the existing archive. The edit is local metadata only and never changes any attached device.

## Local report archive acceptance

Reports must reopen from the private archive with the same canonical checksum and sanitized summaries. The history size column measures the UTF-8 JSON export; an intact report still has an unknown operation outcome unless separately verified. Invalid UTF-8, trailing content, unexpected fields, invalid field types, duplicate records and oversized archives must be rejected without replacing the original archive. On a real tablet, generate a report, reload the history, compare the displayed byte count with the selected export, and verify that an unavailable archive cannot silently be overwritten. No hardware access or authorization is required for these checks.

## Bundled tool integrity acceptance

The build records SHA-256 digests of the final patched ADB and Fastboot executables in the signed APK. CI compares that manifest against the actual packaged library bytes. Open Tools → Bundled tools on an authorized tablet, refresh, and inspect the presence and checksum status of both files. Missing, unreadable or mismatched files remain unverified. A matching digest is not proof of executable version, dependency readiness, target compatibility or authorization; the check never launches a process or grants device access.

## BLE scan usability acceptance

Scan for known BLE peripherals on an authorized tablet. Confirm the device list and Devices screen both show observed RSSI in dBm with approximate strength bars. Select a scan result by name/address, then connect using the existing Nordic UART action without typing a MAC address. Confirm a stale selection from a previous scan cannot connect through the list alone; the explicit optional manual address remains available. RSSI bars are advertisement measurements, not verified distance, downstream identity, or authorization. Verify invalid addresses and missing permissions do not initiate a connection.

## Recovery checkpoint

Keep the source archive, workflow link, commit SHA, APK digest, signer fingerprint, and verification manifest. To recover, inspect the authorized repository branch and restore from the exact certified Git commit in an isolated workspace. Re-run the exact regression and protected-overlay checks; build and verify the APK again. Do not overwrite a user's configuration, rearm writes, replay device operations, force-push protected branches, or reuse an uncertain hardware operation.


## Dashboard visual regression acceptance (tablet and phone)

Use the installed candidate, not a generated preview. Capture the Dashboard in wide and narrow landscape layouts, then repeat with increased Android font size. The current MainActivity manifest explicitly locks orientation to sensorLandscape; portrait rendering is not an available mode in this candidate and must not be certified. Verify that:

- All default text on the navy surfaces and panel bodies is readable; muted text remains legible.
- The inventory cards occupy the available width, align within each row, and show an explicit readable "Unavailable" for unknown counts (never a fabricated zero).
- Connected devices, System health, Quick tools and Recent activity fit in the viewport or are reachable by vertical scrolling, without sideways scrolling the dashboard metrics.
- Navigation search, Activity and the Bluetooth permission/status action fit without obscuring the dashboard. Open the permission prompt only through the existing action.
- All eight destination actions, scan, more tools, back/forward, and the persistent disarm action remain reachable. Confirm status labels still distinguish observed inventory, transport readiness, unverified targets, authorization, and uncertain delivery.

The contrast and responsive-breakpoint tests are source/model checks, not rendered screenshot approval. Record actual device screenshots and any remaining rendering defects before approving the visual redesign.


## Automated visual evidence (separate workflow)

The **StudioBox Visual Evidence** workflow waits for the successful Build APK run on the exact same redesign commit and downloads its existing signed debug APK. It does not rebuild, modify, resign, or substitute an APK. It boots a disposable Android emulator with an explicitly located AVD, records reported ABIs, installs without automatically granting Bluetooth permissions, and captures the eight top-level destinations at tablet landscape size. It also attempts a narrow landscape dashboard and a larger-font dashboard. Each PNG is paired with UI hierarchy evidence, source/build identifiers and the APK hash.

A successful capture only establishes that the expected page appeared on the emulator; contrast, alignment, clipping, scrolling, touch targets and physical transport functionality remain separate acceptance checks. If the emulator cannot boot, the exact APK cannot install (including an unsupported native ABI), or the expected page cannot be confirmed, the visual workflow fails and uploads available diagnostics. The independent APK build/certification result is unchanged. Do not replace failed visual evidence with mock UI or infer tablet acceptance from a build.


### First-run Android full-screen tutorial

Build #353 successfully installed and rendered the real APK, but its initial screenshot showed Android's "Viewing full screen" tutorial over StudioBox. The accessibility tree belonged to Android even though StudioBox was reported as the resumed activity. That capture is diagnostic evidence, not visual acceptance. Before selecting a destination, the capture tool now requires the active UI hierarchy to belong to StudioBox. It may dismiss only the exact recognized Android tutorial title and enabled "Got it" button on the disposable emulator, records the original blocking window and screenshot, and waits for the actual app hierarchy. Other system dialogs, including Bluetooth and USB permission prompts, are never accepted automatically. Missing or ambiguous evidence fails explicitly.


### Compact navigation and local filter evidence

The visual workflow records the actual emulator display size, density and font scale for its acceptance configurations. At 960 × 640 it attempts a Dashboard → Devices → Settings → Dashboard roundtrip using the compact workspace menu. It must observe all eight interactable destination labels without scrolling or typing, the expected selected destination and the rendered body heading, and the observed inventory metric in the initial compact Devices view. It retains the actual popup screenshots and never taps an unidentified control. Smaller displays or larger text may still require menu scrolling or search; those modes are not covered by this compact acceptance check.

At the wide tablet size it also attempts Devices → Bluetooth filter → All devices and Tools → Diagnostic filter → All Tools. These are local display filters only; selecting the Bluetooth filter does not start a BLE scan. The capture requires the active StudioBox workspace, a unique app-owned enabled checkable chip for every expected filter label, and exactly one selected chip. Each transition must show the requested selected state and the expected visible content. It retains a PNG and UI hierarchy for each completed transition. An unexpected window, ambiguous selector, missing result or incorrect dimensions fails the visual workflow without authorizing or invoking hardware actions.

These automated observations do not confirm device communication, physical touch behavior, or every tool action. Record human approval of the actual tablet appearance and complete the authorized hardware checks above before final release. For every visual artifact, compare its exact commit and APK SHA-256 with the Build APK candidate manifest.

### SDK setup reliability

Build #358 passed APK certification, but visual run #6 stopped before launching StudioBox because Android SDK Manager could not extract the emulator archive. That run produced diagnostic logs only, not visual or local filter evidence. The disposable visual runner now verifies the required emulator and platform-tools executable versions and Android 34 image files, requests only missing or unusable SDK components, and retains all SDK attempt logs. Installation is bounded to three attempts of at most three minutes each, with short backoff. Missing prerequisites after the final attempt fail the workflow; they never skip or substitute the actual APK. Command-level retry tests use temporary fixtures and do not start an emulator or simulate StudioBox hardware responses.

Visual run #8 for Build #360 installed the SDK successfully but failed before boot because the Linux QEMU host lacked `libpulse.so.0`. The CI-only host preparation step now checks the exact x64 linker-cache entry and installs `libpulse0` from the runner's package repositories only when missing. Host setup logs are included in failed evidence artifacts. A missing runtime shared-library error now stops SDK provisioning immediately instead of repeating archive installation; the actual emulator still must launch and capture the exact APK to pass. This preparation step refuses to install packages outside the disposable x64 Linux CI runner.
