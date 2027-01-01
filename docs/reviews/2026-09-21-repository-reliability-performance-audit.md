# Repository reliability and performance audit

Audit dates: 2026-09-20–2026-09-21, Europe/Moscow.

Baseline: `c88a7c604da885861ed8a87918f5ba2c77eb289b`.

This report preserves the seven findings and three additional improvement areas
from the repository audit. Source locations describe that baseline; later fixes
must record their own verification. The audit itself did not change application
behavior. A01–A07, A09 and A11 are DONE for local implementation
and verification; A08 is IN_PROGRESS (R8 evaluation) and A10 is IN_PROGRESS (portable CI parity
implemented; physical measurements UNKNOWN). A11 was found during A01 verification.
The 2026-09-22 follow-ups re-review A03 and implement A02/A04/A05/A06/A07/A09/A11
and the portable CI portion of A10; their
fresh checks and remaining limits are recorded at the end of this report.

## Scope, evidence and verification

The review covered Android display state, local persistence and recovery,
image handling, prayer-time computation, Go API/registry behavior, release
configuration and CI. It prioritizes schedule correctness and operation on
devices with limited CPU and memory. Remote-service findings apply to that
separate deployment mode, not to the offline USB pilot's display loop.

`INFERENCE` identifies a consequence derived from the cited repository code;
it does not claim reproduction on a physical TV. `PROPOSAL` identifies a change
or measurement to perform. `UNKNOWN` identifies missing runtime evidence.
`CONFIRMED_STATIC`, which this repository defines for supplied-APK analysis,
is not used for source-code findings in this report.

The audit session recorded successful local runs of `make test`, `make lint`,
`make test-go-race`, `make security-go` and `make test-postgres`. Android results
were 636 cases: 632 passed and four optional cases skipped. The skill suite
retained two skips. Android lint completed with 53 warnings; a passing gate
does not mean there were no diagnostics. These are baseline checks, not evidence
that the findings below have been fixed or that every described failure was
exercised. No new gates were run merely to write this report.

`UNKNOWN`: measured frame timing, peak memory, thermal behavior, long-running
operation and failure recovery on the final low-end physical TV/box. Existing
720p/1080p/4K geometry checks do not establish performance at those resolutions.

## Findings and status

| ID | Priority | Type | Finding | Status |
|---|---|---|---|---|
| A01 | P1 | Reliability / schedule correctness | Preference read failure becomes ordinary defaults | DONE |
| A02 | P2 | Local integrity / recovery | Persisted v1 rows lack a content-integrity recheck | DONE |
| A03 | P2 | Memory / rendering | Full-size image decoding for previews and duplicate consumers | DONE |
| A04 | P2 | CPU / UI responsiveness | Whole-schedule quadratic validation executes during composition | DONE |
| A05 | P2 | Lifecycle / recovery | External image-picker destination is lost on recreation | DONE |
| A06 | P2 | API recovery | Server timestamp breaks idempotent device selection retries | DONE |
| A07 | P2 | API correctness | Qualified staged choices advertise unsupported legacy actions | DONE |
| A08 | P2 | Optimization opportunity | Release and pilot builds disable shrinking and optimization | IN_PROGRESS — paired builds/runtime evaluation |
| A09 | P3 | Backend performance | Single-city requests repeatedly load and validate the full registry | DONE |
| A10 | P3 | Verification coverage | CI omits local gates and lacks low-end performance evidence | IN_PROGRESS — portable CI fixed; physical results UNKNOWN |
| A11 | P3 | Display layout | Secondary countdown can be truncated in the standard bottom strip | DONE |

### A01 — preference read failure becomes ordinary defaults

`INFERENCE`: an `IOException` from DataStore is caught and replaced with
`emptyPreferences()` in
[OperatorPreferencesRepository.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/repository/OperatorPreferencesRepository.kt)
(baseline lines 160–167). The ordinary mapping then supplies default values,
including local display and iqamah preferences. The UI also starts collection
with a default `OperatorPreferences` value in
[NamazTvApp.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/NamazTvApp.kt)
(baseline line 124). A failed or unfinished read is therefore indistinguishable
from successfully loaded default configuration. A transient read failure can
replace the operator's effective configuration on screen; this is not a claim
that the stored preferences were deleted.

`PROPOSAL`: implement the accepted A01 behavior below. Verify both an initial
failure and a failure after a successful read, including date rollover and
pending UI callbacks. Status: DONE for local implementation and verification;
fresh results and remaining hardware limits are recorded below.

### A02 — persisted v1 rows lack a content-integrity recheck

`INFERENCE`:
[SnapshotSelectionGuard.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/local/SnapshotSelectionGuard.kt)
(baseline line 67) checks row coverage, clock shape and flags. The v1 branch in
`PersistedSourceQualification.kt` (replaced by the A02 implementation below)
(baseline line 22) does not bind those persisted prayer rows to the original
signed content. A changed minute that remains syntactically valid can pass the
guard while the retained hash metadata still describes the original artifact.
This concerns detection of local corruption or an application-side write error;
it does not establish an external path to the private database.

`PROPOSAL`: verify persisted v1 content against authenticated retained material
or an equivalently authenticated materialization binding before selection.
Test valid-shaped row changes, unmodified legacy pilot bytes and recovery to a
verified predecessor. Design migration/rollback explicitly if new retained
material is needed; do not weaken legacy signature compatibility.
Status: DONE for the 2026-09-22 local implementation and verification below.

### A03 — full-size images are decoded for small previews and separate consumers

`INFERENCE`: background thumbnails use full drawable resources through
`painterResource` in
[SettingsShell.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/SettingsShell.kt)
(baseline line 1134). A 1672×941 image requires approximately 6 MiB at four bytes
per pixel, regardless of its small thumbnail bounds. The custom-image helper in
[TvDesignSystem.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/TvDesignSystem.kt)
(baseline line 373) decodes without a target size; separate backdrop and settings
consumers, including SettingsShell line 1017, can retain separate full images.
A 3840×2160 image is approximately 31.6 MiB per four-byte pixel buffer, so two
such buffers are approximately 63.3 MiB before other rendering allocations.
The schedule backdrop can also remain allocated beneath donation content.
These are pixel-storage estimates, not measured heap or GPU peaks.

`PROPOSAL`: decode previews to their required size, share bounded decoded assets
where consumers need the same image, and avoid loading fully hidden backdrops.
Measure settings navigation, custom 4K backgrounds and donation transitions;
verify image replacement, cancellation and fallback behavior.
Status: DONE for local implementation and verification; measured bitmap
allocation and remaining physical-device limits are recorded below.

### A04 — whole-schedule quadratic validation executes during composition

`INFERENCE`: NamazTvApp baseline line 738 calls `engine.validate(timeInput)`
inside `remember(timeInput)`. The validation loops in
[PrayerTimeEngine.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/domain/PrayerTimeEngine.kt)
(baseline lines 118, 148 and 154) include two quadratic passes: for 365 days,
`2 × 365² = 266450` checks. Work runs when the remembered input changes, including
relevant schedule/local-policy changes. The full validation is remembered; this
finding does not claim that all 266450 checks run every second.

`PROPOSAL`: separate validated immutable schedule preparation from clock-based
resolution and replace repeated range scans with indexed or linear passes.
Measure first display, policy changes and date rollover on a full-year schedule;
retain all ambiguity, ordering and iqamah validation behavior.
Status: DONE for the 2026-09-22 local implementation and verification below.

### A05 — external image-picker destination is lost on recreation

`INFERENCE`: NamazTvApp baseline lines 144–145 keep `pendingExternalSlot` and
`pendingPermissionSlot` in plain `remember`. Result handlers at lines 228 and
248 return immediately when the corresponding slot is absent. If the activity
is recreated while an external picker or permission dialog is open, a delivered
result can lose its intended background/donation destination and be ignored.

`PROPOSAL`: retain only the bounded destination/interaction state through saved
state, validate it when consuming a callback, and clear it after cancellation or
completion. Exercise recreation during both picker and permission flows, with
late and duplicate results. Do not expand URI retention or storage permissions.
Status: DONE for the 2026-09-22 local implementation and verification below.

### A06 — timestamp comparison breaks idempotent device selection retries

`INFERENCE`:
[device_setup.go](../../internal/devices/device_setup.go)
(baseline line 197) creates a new `RequestedAt` on every request, while
[postgres_device_setup.go](../../internal/devices/postgres_device_setup.go)
(baseline line 178) includes that timestamp in the equality check for an
existing `interaction_id`. Retrying the same selection after a lost response
therefore conflicts as soon as time advances. The manager's result validation
also requires the new and stored timestamps to match (device_setup line 222).
The retry unit test freezes `Now`, masking the changing-clock case.

`PROPOSAL`: compare stable request content, preserve the first accepted
timestamp and return the existing result. Test retries with advancing time,
PostgreSQL timestamp precision, duplicate concurrent submissions and genuinely
different payloads under the same interaction ID.
Status: DONE for the 2026-09-22 local implementation and verification below.

### A07 — qualified staged choices advertise unsupported legacy actions

`INFERENCE`: [http.go](../../internal/devices/http.go) advertises
`request_selection` and `request_binding` for any nonempty staged choice set
(baseline lines 725 and 969). Qualified public policies must have no mosque
binding, as enforced by [qualified.go](../../internal/registry/qualified.go)
(baseline line 89), but legacy binding-request tables require that binding.
[Migration 000009](../../internal/devices/migrations/000009_public_source_qualifications.up.sql)
explicitly retains these requests as the legacy pending-human-review path.
A staged qualified choice can consequently advertise a request that persistence
cannot accept; qualification must not fabricate a mosque or human approver.

`PROPOSAL`: align advertised actions and command admission with the supported
legacy branch; preserve the separate authenticated public activation contract.
Test qualified-only, legacy-only and mixed staged sets, plus direct unsupported
POST requests. Do not solve this by creating artificial mosque bindings.
Status: DONE for the 2026-09-22 server/client implementation and verification below.

### A08 — release and pilot builds disable shrinking and optimization

`PROPOSAL`: evaluate enabling R8 for release and inherited pilot builds.
[build.gradle.kts](../../apps/tv-android/build.gradle.kts) sets
`isMinifyEnabled = false` in release (baseline line 240), and pilot inherits that
configuration. This is an optimization opportunity, not proof of a current
failure or a promised amount of memory/startup improvement.

Verify release-specific serialization, reflection, Room, WorkManager, resource
retention, signature verification and startup before changing the default.
Compare APK size and measured startup/steady-state behavior. Keep debug and
signed-pilot acceptance distinct; no signing-key change is implied.

### A09 — single-city requests repeatedly load and validate the whole registry

`INFERENCE`: [reader.go](../../internal/registry/reader.go) loads the full
requested dataset for assessment and, for an explicit revision, loads the full
active dataset again only to establish its ID (baseline lines 95–114).
[postgres.go](../../internal/registry/postgres.go) loads all revision tables,
constructs/validates the registry and recomputes its hash (baseline lines
349–359); assessment constructs it again. Validation also loads timezones for
each city. Request cost therefore grows with the national catalog even when
only one city's choices are requested. No latency figure was measured.

`PROPOSAL`: read the active revision identifier separately and introduce a
bounded cache of verified immutable registries keyed by revision and content
hash. Reuse timezone objects and invalidate correctly on activation/rollback.
Benchmark full-catalog concurrent requests while retaining fail-closed admission.
This affects backend resources, not the offline TV clock loop.

### A10 — CI coverage and low-end performance evidence are incomplete

`INFERENCE`: [.github/workflows/ci.yml](../../.github/workflows/ci.yml)
(baseline line 24) enumerates checks without the local `test-research` and full
`test-skills` gates. Passing CI therefore does not establish the same coverage
as a complete local `make test` run. Existing resolution/geometry tests also
cannot establish low-end CPU, memory or frame-time behavior.

`PROPOSAL`: make CI cover the intended portable research/skill checks, with
explicit handling of unavailable optional inputs. Define and record a physical
low-end device profile and measure first display, settings/gallery navigation,
image transitions and sustained offline display. Hardware results remain
`UNKNOWN` until those measurements are performed.

Status: IN_PROGRESS. The 2026-09-22 implementation below closes portable CI
parity and defines the physical measurement protocol. Device selection,
per-device budgets and measured hardware results remain open.

### A11 — secondary countdown can be truncated in the standard bottom strip

The native-rendered Robolectric 720p Russian A01 fixture with a campaign,
Friday session and source warning shows the secondary countdown as `00:40:`
in the bottom strip while the primary card shows all of `00:40:00`.
This is local test-render evidence, not physical-device acceptance.

`INFERENCE`: `IqamahStatusStrip` in
[MainPrayerDisplay.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/MainPrayerDisplay.kt)
places an unweighted event label before the countdown inside a width-constrained
Row. The label consumes space needed by the digits. The A01 footer changes the
available height, not this row's width or allocation; the underlying horizontal
constraint predates A01. It is separate from the primary-card height clipping
corrected as part of A01.

`PROPOSAL`: reserve the complete secondary countdown width and ellipsize its
label within the remaining space. Verify long Russian/English labels with QR,
source warnings and Friday sessions at all three resolution profiles. Status:
DONE for the 2026-09-22 local implementation and verification recorded below.

## Accepted first implementation: A01

`PROPOSAL`: preserve the repository's raw `Flow<OperatorPreferences>` interface
and remove conversion of read failures into empty preferences. A retained
ViewModel exposes `Loading`, `Ready(value)` and `ReadError(lastKnownGood?)`.
It retains the last successfully read preferences in memory, retries read
failures after 1, 2 and 4 seconds, resets the retry budget after success, and
provides manual retry after exhaustion. Retry attempts must not overlap.

From the first frame, `Loading` and `ReadError(null)` display only the verified
signed adhan schedule and clock. They must not display local/default iqamah,
Jumu'ah, QR or donation content. `ReadError(lastKnownGood)` retains the accepted
preferences and recalculates the display for the current mosque-local date,
with a visible read-error warning. A later successful read clears the warning
and resumes the loaded configuration.

Preference editing, image imports and setup actions that start a mutation are
enabled only in `Ready`; callbacks arriving after readiness is lost must also
respect the guard. Recovery must not write defaults, reset stored preferences
or alter signed schedule/source data. No database or DataStore schema migration
is planned. Rollback reverts the state/retry/UI integration while preserving
existing persisted data; it restores the old behavior and therefore reopens A01.

Acceptance includes initial loading/failure, last-known-good retention, all
three retry delays, exhaustion/manual retry, successful recovery, cancellation
and recreation without parallel collectors, current-date rollover, blocked
mutations and late callbacks. Verification is recorded below.

## A01 implementation and verification

The raw repository no longer converts `IOException` into default preferences.
[OperatorPreferencesViewModel.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/OperatorPreferencesViewModel.kt)
owns the retained read state and retries; MainActivity supplies the retained
instance to NamazTvApp. The app applies the accepted adhan-only or last-good
projection, guards mutation starts using the current controller state, and
provides a localized recovery panel with retry and Back. The warning occupies
a separate footer; the standard next-event card adapts to its remaining height
so the complete primary countdown stays visible. QR preview invalidation is
limited to relevant content and whether preferences are available.

Fresh local verification:

- Focused repository/ViewModel/Compose run: PASS, 198 cases before the final two
  callback regressions were added.
- `make test lint test-android-all`: PASS, including Go, contracts, research,
  skills, Android tests, strict dependency verification, debug/release assembly
  and APK build identity checks.
- Full Android unit rerun after the callback additions: 666 cases, 662 passed,
  four optional production-bundle/Go-exporter cases skipped. Late editor save
  and permission delivery both pass; the permission result is delivered before
  recomposition can clear the pending slot, with zero catalog queries or imports.
- `make test-android-unit lint-android docs-check` after those additions: PASS.
- Skills retain two upstream-module skips. Debug/release lint reports contain
  53/49 warnings respectively and no errors; these gates are not warning-free.
- Native-rendered Robolectric matrix: both layouts, Russian/English and
  720p/1080p/4K profiles pass warning/card bounds and full primary-countdown text
  checks. Twelve captures remain outside Git at `/tmp/namaztime-a01-native`.
- No diff in Room schemas, contracts or signed snapshot assets. No dependencies,
  permissions or persistent preference format were changed.

The first focused attempt exposed a test coroutine-lifetime problem: a fixture
repeatedly emitted success and then failed while virtual time kept draining.
The fixture and owned-scope cleanup were corrected. An assertion that assumed
Dhuhr must be the next event was narrowed to the intended exact prayer times.
Visual inspection then exposed primary-countdown clipping under the new footer;
card adaptation and measured-text regression coverage resolved it. These earlier
failures do not remain in the passing suites.

Logs: `/tmp/namaztime-a01-focused-final.log`, `/tmp/namaztime-a01-gates.log` and
`/tmp/namaztime-a01-final-callback-gates.log`. No new PostgreSQL/security scan was
needed for this Android-only implementation; their earlier baseline results are
recorded separately. There was no device installation or deployment.
`UNKNOWN`: physical low-end timing, memory, process/power-loss acceptance and
long-running behavior of this change. A02–A11 were separate follow-ups when A01
completed; A03 was subsequently implemented and verified as recorded below.

## A03 implementation and verification

Status: DONE (local implementation and checks; physical performance remains UNKNOWN).

`PROPOSAL`: one composition-scoped local loader serves built-in/custom display
imagery, Appearance/Donation previews and filmstrips. Requests include source,
custom slot generation and measured physical target size. ARGB_8888 decoding
uses power-of-two sampling sufficient for crop coverage and runs off the main
thread; image composables perform no file access or decoding. A mutex serializes
decodes, equal requests reuse results, and an 8 MiB strong LRU plus at most 32
weak entries limits cache ownership. Large visible images can be shared through
weak references without remaining strongly owned by the cache.

The implemented path is in
[TvImageLoader.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/repository/TvImageLoader.kt)
and
[TvLocalImage.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/TvLocalImage.kt).
Only a selected custom slot is requested. Missing/corrupt custom content uses a
same-size packaged fallback; loading shows a flat dark placeholder, and valid
custom content does not also decode a fallback. Atomic import completion
advances slot generation before later preference writes/readiness guards.
New generations invalidate older targets and prevent old in-flight results from
publication or caching. Native decode cancellation is checked before publishing
because the decoder itself may finish its current blocking operation.

The atmospheric schedule image remains on normal display, settings/setup and
diagnostic routes. Valid standalone donation display does not retain that hidden
backdrop beneath its own image. The A01 warning band uses a solid background.
Loader and slot-generation state restart together with the theme composition.
No dependencies, permissions, schemas, packaged assets, signed snapshots,
source/provenance rules or persisted preference formats change. Rollback reverts
the loader/presentation integration while retaining preferences and imported
files; no migration is required.

Fresh local verification:

- Final focused loader run: PASS, 12 cases. Native tests cover sampled dimensions,
  crop coverage, actual allocation, off-main execution, request sharing, both
  cache limits, cancellation, replacement and stale-generation rejection.
  Loader construction/resource requests do not resolve `filesDir`; the first
  custom request resolves it once on the IO dispatcher.
- The new Compose suite passes 11 cases, including finite physical target sizes
  at 720p/1080p/4K profiles, conditional custom/fallback loading, cancellation
  and newest-image pixels, D-pad navigation and donation/diagnostic transitions.
  Completing an import after preference reads fail still advances the image
  generation, with zero preference writes and the read error retained.
- `make test lint test-android-all`: PASS, including Go, contracts, research,
  skills, Android tests, strict dependency verification, debug/release assembly
  and APK identity checks. Final Android result: 689 cases, 685 passed and four
  optional production-bundle/Go-exporter cases skipped. Skills retain two
  upstream-module skips. Debug/release lint has 53/49 warnings and no errors.
- Twelve native-rendered Robolectric captures cover both layouts,
  Russian/English and 720p/1080p/4K profiles at `/tmp/namaztime-a03-native`.
  Representative frames were visually reviewed for loaded backgrounds, primary
  countdown, clock, QR and recovery warning. A11 remains a separate open issue.
  These are local native renders, not physical-device or emulator acceptance.
- Final `make docs-check` and `git diff --check`: PASS. Room schemas, contracts
  and signed snapshot assets have no diff. No device installation or deployment
  occurred; no PostgreSQL or security rerun was needed for this Android-only scope.

The native synthetic-image test uses the same 3840×2160 source for both requests:

| Request, physical pixels | Decoded dimensions | `allocationByteCount` |
|---|---|---|
| 132×68 thumbnail | 240×135 | 129,600 bytes (126.6 KiB) |
| 3840×2160 display | 3840×2160 | 33,177,600 bytes (31.6 MiB) |

The sampled thumbnail therefore allocates 256 times fewer bitmap bytes in this
test. The measured values are native decoder allocations in Robolectric, not a
whole-process heap comparison or a frame-rate measurement.

The first focused run passed 135 of 136 cases and timed out waiting for a UI
replacement request. Explicitly flushing Android layout before polling corrected
the test synchronization; the subsequent 21-case retry and final full suite pass.
Final review then found the new loader's eager `filesDir` lookup; lazy IO-side
initialization and the twelfth loader regression test resolved it before the
final gates. Logs: `/tmp/namaztime-a03-focused.log`,
`/tmp/namaztime-a03-focused-retry.log`, `/tmp/namaztime-a03-construction.log` and
`/tmp/namaztime-a03-final-gates.log`.

`INFERENCE`: the pre-existing `AndroidOperatorImageAssetImporter` constructor
still resolves `context.filesDir` when the app remembers that importer. This
separate directory lookup remains outside A03's image-resolution/decoding path;
the change does not establish absence of all file access during app composition.

`UNKNOWN`: total heap and GPU peak, GC pauses, frame timing and long-running
navigation on the selected weak physical TV. The strong-cache limit is not a
whole-process memory budget; sampled decoder allocation and local UI checks
cannot establish an application-wide percentage improvement or FPS claim.

## A03 re-review and A11 implementation — 2026-09-22

Status: DONE (local implementation and verification; physical-TV limits remain UNKNOWN).

Changed code and tests:
[TvImageLoader.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/repository/TvImageLoader.kt),
[TvImageLoaderTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/repository/TvImageLoaderTest.kt),
[MainPrayerDisplay.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/MainPrayerDisplay.kt),
[IqamahStatusStripUiTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/IqamahStatusStripUiTest.kt)
and [NamazTvAppPreferencesRecoveryTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/NamazTvAppPreferencesRecoveryTest.kt).
This report, [PLANS.md](../../PLANS.md), [UI_UX_SPEC.md](../../UI_UX_SPEC.md) and
[TEST_STRATEGY.md](../../TEST_STRATEGY.md) record the updated behavior and checks.
Earlier uncommitted A01/A03 changes are preserved.

The owner requested an A03 quality recheck before further remediation. Separate
read-only loader/UI reviews and a fresh 23-case loader/Compose run found no new
blocking correctness defect. Sampling, crop coverage, image generations,
cancellation, request sharing, bounded cache ownership and hidden donation
backdrop handling remain covered. The existing measurements support reduced
preview bitmap allocation, not total process memory or physical-TV performance.

`INFERENCE`: A03 still checked cached requests only after acquiring the global
decode mutex. Returning to an already cached image could therefore wait behind
an unrelated native decode, including one whose caller had been cancelled.
`PROPOSAL`: check the cache under its lock before entering the IO/decode path;
retain generation validation both there and inside the mutex. The new controlled
decoder regression requires the cached bitmap to return before the cancelled
decode is released. Cache misses remain serialized; cache budgets do not change.

A11 was reproduced by adding an actual text-layout assertion to the existing
native 720p Russian A01 recovery fixture: the original implementation fails
with `secondary countdown overflows` for the expected `00:40:00`. This is a local
Robolectric render, not device runtime evidence.

`PROPOSAL`: measure the secondary numeric countdown before its event label.
Give the label the remaining width with ellipsis and preserve centering when
both fit. No countdown value, event selection, font size or prayer-time logic
changes. A dedicated native suite exercises Russian/English long labels, QR,
source/recovery warnings, Friday sessions, three-digit hours and unavailable
placeholders at 720p/1080p/4K. Assertions check exact text, laid-out characters,
visual overflow, ancestor bounds and separation from the label. The A01 recovery
matrix separately requires the complete secondary countdown with its footer.

Fresh verification:

- A03 recheck before changes: PASS, all 23 existing loader/Compose cases.
- Focused loader/A11/A01 recovery run: PASS, 19 cases, including the thirteenth
  loader test for cached return during an unrelated cancelled decode.
- `make test lint`: PASS. Android: 693 cases, 689 passed and four unchanged
  optional production-bundle/Go-exporter cases skipped. Skills retain two
  upstream-module skips; debug lint has 53 warnings and no errors.
- After the full gates, the A11 matrix was expanded to include the actual
  `SNAPSHOT_PREVIOUS_RESTORED` recovery-code branch and warning visibility.
  The final focused matrix passes all three resolution tests, each exercising
  36 Russian/English, QR, warning and countdown combinations. Application code
  did not change after the full gates.
- Native A01 app-shell capture run: PASS, three tests/twelve frames spanning
  both layouts, Russian/English and 720p/1080p/4K. Standard frames at all three
  resolutions were visually inspected for full countdowns, QR and warnings.
  Captures remain outside Git at `/tmp/namaztime-a11-native`.
- Final `make docs-check lint-android` and `git diff --check`: PASS after the
  expanded matrix; the final documentation status/links are checked separately.

Logs: `/tmp/namaztime-a03-recheck.log`, `/tmp/namaztime-a11-before.log`,
`/tmp/namaztime-a03-a11-focused.log`, `/tmp/namaztime-a11-native.log`,
`/tmp/namaztime-a03-a11-gates.log`, `/tmp/namaztime-a11-final-matrix.log` and
`/tmp/namaztime-a03-a11-final-checks.log`.
The initial A11 run failed on the intended overflow assertion before the label
fix; no failure remains in the passing runs above.

Rollback reverts the fast cache path and strip width allocation. Persisted
preferences, images, schemas, signed snapshots and source/provenance contracts
are unchanged and require no migration. No device installation or deployment.
`UNKNOWN`: physical-TV readability, total heap/GPU peaks, frame timing and
long-running navigation on a low-end TV. No PostgreSQL or signing-key gate is
required for this local image-cache and text-layout scope.

## A06/A07 implementation and verification — 2026-09-22

Status: DONE (local implementation and verification; deployed-fleet acceptance remains UNKNOWN).

`PROPOSAL`: A06 compares the stable device request identity and selection content,
excluding the timestamp generated for each call. Initial persistence uses
`INSERT ... RETURNING requested_at`; both the first public response and its
audit event use the stored UTC timestamp with PostgreSQL microsecond precision.
Retries return the first accepted request. Existing device/interaction advisory
locking prevents duplicate request and audit rows during concurrent submissions.
The manager still validates every stable result field plus a nonzero UTC time.

`PROPOSAL`: A07 restricts legacy review actions and command admission to eligible
staged approval-bound choices without public qualification. This covers device
choices, admin choices and the admin policy-options surface. Qualified choices
remain in discovery; mixed sets advertise a review action only because they
also contain a requestable legacy choice. Device/admin POST rejects the public
branch before request persistence. No mosque binding or human approval is
created to make a public choice fit the legacy tables.

The Android decoder previously required `request_selection` for every nonempty
staged set and applied the set-wide action to every choice. It now accepts
qualified-only staged discovery with no review action and marks only legacy
choices requestable in mixed sets. The existing ViewModel uses the authoritative
loaded choice, so a forged callback copy cannot submit a qualified choice.
Public source activation and its proof/signature checks are unchanged.

Changed backend files: [device_setup.go](../../internal/devices/device_setup.go),
[postgres_device_setup.go](../../internal/devices/postgres_device_setup.go),
[setup_admission.go](../../internal/devices/setup_admission.go),
[admin.go](../../internal/devices/admin.go) and [http.go](../../internal/devices/http.go).
Backend regressions are in [device_setup_test.go](../../internal/devices/device_setup_test.go),
[postgres_registry_integration_test.go](../../internal/devices/postgres_registry_integration_test.go),
[setup_qualification_test.go](../../internal/devices/setup_qualification_test.go),
[admin_test.go](../../internal/devices/admin_test.go) and [http_test.go](../../internal/devices/http_test.go).
Android changes are in [DeviceSetupClient.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/sync/DeviceSetupClient.kt),
[DeviceScheduleChoiceClientTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/sync/DeviceScheduleChoiceClientTest.kt)
and [DeviceSetupChoiceViewModelTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/DeviceSetupChoiceViewModelTest.kt).
This report, [PLANS.md](../../PLANS.md), [API_CONTRACT.md](../../API_CONTRACT.md),
[OpenAPI](../../contracts/openapi.yaml), [REGISTRY_OPERATOR_WORKFLOW.md](../../REGISTRY_OPERATOR_WORKFLOW.md),
[PERSISTED_POLICY_REGISTRY.md](../../PERSISTED_POLICY_REGISTRY.md),
[UI_UX_SPEC.md](../../UI_UX_SPEC.md) and [TEST_STRATEGY.md](../../TEST_STRATEGY.md)
record the corrected behavior and compatibility. Earlier A01/A03/A11 edits remain intact.

Fresh verification:

- The advancing-clock A06 regression failed before its fix. The A07 HTTP matrix
  separately reproduced unsupported advertised actions and public POSTs reaching
  the recording request repositories before admission was corrected.
- `go test ./internal/devices -count=1`: PASS after both backend fixes. The A07
  matrix covers staged/active × legacy-only/mixed/qualified-only, all three GET
  surfaces, direct device/admin POSTs and unchanged discoverability/proof branches.
- Focused Android client/ViewModel run: PASS, 27 cases. Coverage includes v1/v2
  legacy action requirements, qualified-only staged discovery, rejection of
  incorrect public actions and mixed-set callback admission.
- `CONFIRMED_RUNTIME`: `make test-postgres` PASS in disposable local PostgreSQL
  containers, including the backup/restore drill. First/retried device responses
  are byte-identical with the same persisted request/audit UTC timestamp; eight
  concurrent submissions produce one request and one audit. Changed choice/date
  under the same interaction return `device_setup_conflict`. Existing schema,
  authenticated registry, append-only, qualification and signed-pilot checks pass.
- Full `make test lint test-go-race`: PASS, including contracts, research, skills and Android.
  Android has 697 cases: 693 passed and four unchanged optional production-bundle/
  Go-exporter cases skipped. Skills retain two upstream-module skips. Debug lint
  has 53 warnings and no errors; Go race checks pass. Room schemas, PostgreSQL
  migrations and signed snapshot assets have no diff. Final documentation links
  and whitespace are checked after this status update.

Logs: `/tmp/namaztime-a07-before.log`, `/tmp/namaztime-a06-a07-go-focused.log`,
`/tmp/namaztime-a07-android-focused.log`, `/tmp/namaztime-a06-a07-postgres.log`
`/tmp/namaztime-a06-a07-gates.log` and `/tmp/namaztime-a06-a07-final-checks.log`.
Independent read-only review found no
actionable defect; its compatibility observations are retained below.

Compatibility/rollback: API v1/v2 shapes and persisted schemas are unchanged.
Deliver or revert the server and Android decoder together for staged public
discovery: older Android clients reject a qualified-only staged response without
the formerly advertised review action. Requests, audit rows and their timestamps
are retained; no data migration or deletion is needed. Device retries continue
to reassess requestability before reading the stored result, so activation of
the revision can still reject a later retry. This existing boundary is distinct
from the retained admin-retry contract and is not broadened by A06.

No operational source qualification, signed snapshot, signing key, dependency or
Android permission changed. No installation, publication or deployment occurred.
`UNKNOWN`: behavior on the deployed server/fleet and physical-TV acceptance of
the coordinated update; local PostgreSQL and JVM/Compose tests do not establish
those results. Remaining audit findings are separate work.

## A05 implementation and verification — 2026-09-22

Status: DONE (local implementation and verification; physical-device acceptance remains UNKNOWN).

`PROPOSAL`: replace the two unsaved picker destinations with one bounded saved
interaction: UUID, allowlisted image slot/route and cancellation flag. A separate
keyed ActivityResult registration accepts each interaction once, and a saved
launch flag prevents relaunch during recreation. No URI, image bytes or copied
preference values are written to the application's saved state.

A queued AndroidX result may arrive immediately during registration, before a
fresh process finishes reading preferences. Keep that result only in memory
until `Ready`; any `ReadError` invalidates it, including after later recovery.
If an invalidated launch has not returned yet, retain its cancelled registration
until the result is drained, preventing an orphaned URI in the framework's
pending-result queue. A new selection cannot overlap that outstanding request.
After delivery the request is omitted from saved state, so another recreation
cancels unfinished delivery/import without replaying a URI or leaving a stuck
interaction. Selecting again remains an explicit operator action.

Cancellation and permission denial restore the initiating slot's D-pad focus;
a failed external launch reports the existing inaccessible feedback and permits
retry. Current preference-read guards, validated atomic import, A03 cache
generation invalidation and all schedule/provenance behavior are preserved.

Changed implementation: [NamazTvApp.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/NamazTvApp.kt)
and [ExternalImageSelection.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/ExternalImageSelection.kt).
Regression coverage: [NamazTvAppImageSelectionRestorationTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/NamazTvAppImageSelectionRestorationTest.kt)
and [PendingExternalImageSelectionTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/PendingExternalImageSelectionTest.kt).
This report, [PLANS.md](../../PLANS.md), [ARCHITECTURE.md](../../ARCHITECTURE.md),
[UI_UX_SPEC.md](../../UI_UX_SPEC.md) and [TEST_STRATEGY.md](../../TEST_STRATEGY.md)
record the lifecycle contract and limits. Earlier audit changes remain intact.

The initial focused verification passed 29 cases: 23 app-level restoration/interaction
tests and six Saver tests. They cover both slots, document/Photo Picker/media permission,
queued raw ActivityResultRegistry save/restore, initial `Loading`, cancellation,
denial, error recovery, duplicate/old results, failed launch/retry and repeated
begin callbacks. A cancelled request survives restoration only to drain its late
result, with no selected URI left in the saved registry afterward. The Saver
round-trips all 16 slot/route/cancellation combinations and rejects malformed
records. Legacy permission identity is Saver-tested; the app matrix runs API 35.

The first attempted RED run failed at test navigation rather than picker
restoration; its six failures are not evidence of reproduction. The harness now
uses focused D-pad Enter. An intermediate nullable Saver compile error was also
corrected. A subsequent controlled regression run disabled only the pending
request's saved state (`rememberSaveable` to `remember`); all six restoration
success cases failed after restoration. The fixed source was restored before
running the full repository gates. This is a targeted regression control, not a
claim that the initial harness reproduced the old implementation.

The initial full `make test lint` run passed (726 Android cases, four skipped).
A subsequent stopped-lifecycle regression exposed a further gap: lifecycle-aware
UI collection can miss `ReadError → Ready` while a system picker covers the
Activity. The pending interaction now observes read failures independently of
that UI collection; a failure permanently cancels the outstanding request, even
if `Ready` returns before its result. This test failed at the no-import assertion
before the additional guard. Final focused checks pass all 30 cases (24 app and
six Saver tests) after that correction. Independent review found no remaining
blocker. Final `make test lint` PASS: Android 727 cases, 723 passed and four
unchanged optional production-bundle/Go-exporter skips; skills retain two
upstream-module skips. Debug lint has 53 warnings and no errors. Room schemas,
PostgreSQL migrations, manifest and signed snapshot assets have no diff.
Final documentation links and whitespace are checked after the status update.
No database, signing or installation boundary was changed by this batch.

Logs: `/tmp/namaztime-a05-before.log` (initial harness failure),
`/tmp/namaztime-a05-unsaved-control.log`, `/tmp/namaztime-a05-stopped-before.log`,
`/tmp/namaztime-a05-final-focused.log`, `/tmp/namaztime-a05-final-gates.log`
and `/tmp/namaztime-a05-final-checks.log`.

Compatibility/rollback: no Room/DataStore migration, API, manifest permission,
dependency, signing key or snapshot change. Rollback reverts the interaction
handling, abandons in-flight selection and retains imported images/preferences.
Restoring an older in-flight unsaved request cannot recover its missing
destination; selecting again is needed.
No device installation, publication or deployment is part of this work.
`UNKNOWN`: OEM picker behavior and physical-device/process-kill acceptance;
local Robolectric saved-state and ActivityResultRegistry tests do not establish
those results. Recreation after an external result was already delivered does
not resume its memory-only pending import.


## A04 implementation and verification — 2026-09-22

Status: DONE for local implementation and verification; physical-TV performance
remains UNKNOWN.

`PROPOSAL` implemented: separate a complete validated preparation from per-clock
resolution. The prepared object owns its countdown policy and contains immutable
resolved prayers, Friday sessions, sorted events and current-prayer anchors in
a date index. Preparation indexes exact-date overrides and parses policy ranges
once; it removes the two annual day scans nested within annual validation.
The compatibility overload resolving raw input still validates the current day
as before; importer/display full validation uses preparation.

Changed application files:

- [PrayerTimeEngine.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/domain/PrayerTimeEngine.kt):
  prepared API, indexed validation, immutable resolved collections and clock path.
- [DisplaySchedulePreparation.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/DisplaySchedulePreparation.kt):
  local projection and preparation on the background CPU dispatcher; exact
  input keys and cancellation guard.
- [NamazTvApp.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/NamazTvApp.kt):
  consume prepared state, retain truthful loading/settings and bootstrap
  recovery information, and reject malformed timezone values safely.

Changed/new tests:

- [PreparedPrayerScheduleTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/domain/PreparedPrayerScheduleTest.kt):
  13 cases, including 14,640 raw/prepared resolution comparisons across a leap
  year, eight policies and five clock boundaries; counting-list scaling;
  input/output immutability; future failures, support codes, override precedence,
  rule ambiguity and DST validation order/exclusions.
- [DisplaySchedulePreparationTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/DisplaySchedulePreparationTest.kt):
  ten cases for actual background row reads/projection, accessible loading,
  same-day reuse, mosque-local midnight, policy/preference/content changes,
  unchanged snapshot IDs and deliberately non-cooperative late completions.
- [ImmediateSchedulePreparation.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/ImmediateSchedulePreparation.kt)
  and the existing
  [app UI](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/NamazTvAppUiTest.kt),
  [preference recovery](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/NamazTvAppPreferencesRecoveryTest.kt)
  and [image UI](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/TvImageLoadingUiTest.kt)
  suites: deterministic real preparation for unrelated layout/focus assertions.

[ARCHITECTURE.md](../../ARCHITECTURE.md), [UI_UX_SPEC.md](../../UI_UX_SPEC.md),
[TEST_STRATEGY.md](../../TEST_STRATEGY.md) and [PLANS.md](../../PLANS.md) describe
state lifetime, loading behavior and verification boundaries. A01 preference
LKG/unknown distinction, A03 image loading, A05 selection lifecycle and A11
countdown geometry remain covered by the full regression suite.

Local verification:

- Existing engine, operator projection, app, recovery and image checks: 136 PASS,
  `/tmp/namaztime-a04-initial-focused.log`.
- First new domain/presentation/importer/pilot-bootstrap run: 58 passed, one
  new-test expectation failed. A Friday fixture expected Dhuhr after disabling
  iqamah, but the retained Friday policy correctly selected Jumu'ah; the test
  expectation was corrected. This was not evidence of a production regression.
  `/tmp/namaztime-a04-new-focused.log`.
- Standalone domain test development initially used an Asr override while
  testing Fajr ambiguity; that fixture was corrected before the Gradle check.
- Corrected focused run: 59 PASS (13 prepared-engine, ten preparation UI,
  28 importer and eight pilot bootstrap),
  `/tmp/namaztime-a04-final-focused.log`.
- Independent production review found no blocking defect; it explicitly noted
  the remaining linear lookup in the UI state mapper below.
- Final `make test lint` PASS after the final production/test changes:
  Android 750 cases, 746 passed and four unchanged optional skips (external
  anchored production-bundle and synthetic Go-exporter inputs, two API variants
  each). The 132-case skill suite retains two upstream-module skips. Go,
  contract, research and build-identity checks pass. Debug lint reports
  53 warnings and no errors. `/tmp/namaztime-a04-gates.log`.
- `make docs-check` and `git diff --check` PASS after final status updates,
  `/tmp/namaztime-a04-final-checks.log`. Schemas, manifest, migrations and signed
  assets have no diff. No production code changed after the full gates.

A saved original engine was compiled alongside the changed implementation with
cached Kotlin 2.0.21/JDK 17.0.20, outside Git. All 43,920 comparisons passed:
366 days × eight countdown policies × five clock boundaries × UTC, London and
Ulyanovsk. Deterministic counting-list control for 366 days measured 268,644
original day reads versus 1,098 prepared reads; exact-date override reads fell
from 670,512 to 1,098. The original exceeds the committed four-reads-per-element
regression bound; the prepared implementation passes it. Clock resolution after
preparation does not read these caller-owned collections again.

Informational engine-only measurements on WSL x86_64, i7-13700K, Java `-Xmx1g`:
eight warmups then median of 15 measured operations, synthetic annual timetable
with one range rule, one daily Asr override and one Friday session. Every measured
resolution is consumed through a volatile sink. These are warm JVM timings of
validation/preparation plus one resolution, not actual first-frame or cold
Android startup timings; repository projection, Compose rendering and device
scheduling are excluded.

| Engine operation | Original median | Prepared median |
|---|---:|---:|
| Initial consumption, 365 rows | 33.74 ms | 1.87 ms |
| Initial consumption, 366 rows | 37.99 ms | 1.44 ms |
| Changed range-rule offset, 366 rows | 30.46 ms | 1.46 ms |
| Reprepare with today/tomorrow overrides at rollover | 32.87 ms | 1.68 ms |

For the 366-row initial operation, JVM thread allocation counters measured
121,641,624 versus 4,388,640 bytes allocated during the operation. This measures
allocation traffic, not retained heap, Android memory peaks or GPU memory.
The final log is `/tmp/namaztime-a04-benchmark-final.log`; runner and compiler
helper are `/tmp/namaztime-a04-Benchmark.kt` and
`/tmp/namaztime-a04-kotlin.py`, with the original source retained as
`/tmp/namaztime-a04-baseline-PrayerTimeEngine.kt`. The earlier benchmark log
without a volatile result sink is superseded by this final measurement.

No Room/schema, source qualification, signature format, signed asset, key,
permission or dependency change. Rollback discards ephemeral prepared state and
rebuilds from existing local rows/preferences; no persisted migration is needed.
Range-rule/Friday-session matching still scales with policy count. The UI state
mapper retains one linear current-day row lookup per tick; indexed clock claims
refer specifically to the engine, not to every UI operation.

`UNKNOWN`: physical low-end first-display/frame timing, policy-change/midnight
latency, peak memory/thermal behavior and sustained display performance. The
prepared year trades retained derived objects for less repeated CPU work; local
unit timings do not establish device memory or startup behavior. No installation,
deployment or publication occurred.

## A02 implementation and verification — 2026-09-22

Status: DONE (local implementation and verification; physical-device acceptance UNKNOWN).

`INFERENCE`: the original v1 guard admitted syntactically valid changed prayer
minutes without binding rows to the signed document. Optional prayer values,
iqamah/Jumu'ah, provenance and other child fields also needed a complete binding.
Reconstructing arbitrary original JSON from old tables is not lossless: child
array order and omitted-versus-empty arrays were not retained. A new hash of
those rows would only bless the current database contents.

`PROPOSAL` implemented:

- [SnapshotAuthenticityVerifier.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/snapshot/SnapshotAuthenticityVerifier.kt)
  retains the exact immutable JSON admitted by the existing signature gate.
  [SnapshotImporter.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/local/SnapshotImporter.kt)
  derives rows from those bytes, atomically stores retained material before
  activation, and checks complete content on same-ID idempotent imports.
- [Room v5](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/local/NamazDatabase.kt)
  adds a document manifest and bounded chunks. Each chunk has at most 32 Ki
  UTF-16 code units without splitting surrogate pairs; the assembled document
  retains the existing 5 MiB UTF-8 limit. This avoids one oversized CursorWindow
  row. Snapshot foreign-key cascades include both new tables. Historical
  exported schemas remain unchanged; v5 is added.
- [PersistedSnapshotMaterialization.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/local/PersistedSnapshotMaterialization.kt)
  shares the import mapping with full persisted-field equality. It supersedes
  the narrower `PersistedSourceQualification.kt`; strict v2 qualification
  validation still runs through the retained decoder. Rule/query ordering and
  insignificant object formatting do not alter semantic comparison.
- [SnapshotSelectionGuard.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/data/local/SnapshotSelectionGuard.kt)
  reauthenticates retained production data under current trust, compares every
  field, and selects only a valid active or verified previous snapshot. Missing,
  changed or inconsistent new retention cannot be treated as legacy data.
- [PrayerScheduleRepository.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/repository/PrayerScheduleRepository.kt)
  reads all rows and retained material in one Room transaction. Production
  projection requires trust and signature verification. Authentication and
  projection run on `Dispatchers.Default`, not the collecting UI thread.
  [NamazTvApp.kt](../../apps/tv-android/src/main/kotlin/ru/namaztime/tv/presentation/NamazTvApp.kt)
  keeps its schedule subscription across ordinary recompositions and explicitly
  retries it when bootstrap changes state, allowing verified recovery after an
  early read failure. Pending legacy migration never exposes unverified rows.

Migration and recovery are deliberately bounded. The v4→v5 migration preserves
all old rows/pointers and inserts zero-count manifests only for old snapshots;
it does not manufacture retained bytes or authenticity. A single deterministic
legacy reconstruction is admitted only if its original canonical hash and
Ed25519 signature verify and every persisted field matches. The packaged
Ulyanovsk pilot format is compatible without modifying its asset, hash,
signature or public trust. Other historical signed array order/optional-empty
representations can fail closed and require the original authenticated bytes.
After guard rejection clears selection, an authenticated same-ID, same-hash
orphan can be atomically reimported. Corrupt active rows cannot return
`AlreadyActive`; unsigned/synthetic data cannot authorize that orphan repair.
Synthetic fixtures retain consistency checks without acquiring production trust.

`UNKNOWN`: physical-TV cursor/memory behavior, power-loss during migration and
startup latency on the target box. No device installation, signing-key change,
push, publication or deployment was performed. Room v5 has no destructive
fallback or automatic downgrade. Rollback requires a build that understands
v5 or a separately preserved pre-upgrade database and matching app; installing
an old v4-only APK over v5 is not a supported rollback. Failed local migration
and import transactions are tested without deleting user data.

Focused verification: **180 passed**, no failures or skips, after the final
production/test changes. This includes 46 new integrity cases (23 methods on
API 28/35), three app recovery/subscription cases, 12 migration cases and 119
existing importer, authenticity, repository, bootstrap, DAO and process-recovery
checks. The integrity matrix mutates 82 persisted fields per API while retaining
the original integrity metadata. The exact 5 MiB accepted document is stored,
reopened and authenticated through SQLite without a single oversized retained
row; a 5 MiB + 1 byte input is rejected. Surrogate-boundary and mutable caller
buffer/decoded-list tests preserve the admitted document. A signed negative-zero
theme opacity test pins SQLite's normalization to positive zero without changing
signed bytes. Actual final-device CursorWindow limits remain hardware evidence,
not something inferred solely from Robolectric.

The three UI cases cover both an initial content error and an initial I/O error,
then a bootstrap transition to a recovered previous snapshot. Clock, preference
and D-pad navigation recompositions do not reopen the schedule subscription.
A separate main-thread collector test records materialization reads on a worker
thread. Local tests do not establish physical-TV first-frame or power-loss
behavior.

Intermediate runs exposed stale expected diagnostic/schema assertions (two
flags-code cases and two v4 table/version cases), updated to the intended full
content diagnostic and v5 schema. Two new fixture mistakes produced four failed
API cases: removing only the trailing newline preserves canonical authenticity,
and an explicit JSON null is rejected at ingress before reaching legacy
reconstruction. Corrected tests truncate a JSON delimiter and use a valid
signed reversed rule array. These are distinguished from production defects;
independent review additionally caught the off-main, trust, bootstrap retry and
negative-zero issues fixed above. An intermediate docs check found the removed
helper's historical audit link; that reference now identifies the old file as
text and links the replacement. Fresh docs/whitespace checks pass.

Logs: `/tmp/namaztime-a02-existing-focused-final.log`,
`/tmp/namaztime-a02-integrity-new.log`,
`/tmp/namaztime-a02-combined-final-focused.log` and
`/tmp/namaztime-a02-docs-check-final.log`.
Final `make test lint` PASS after the final code/test changes:

- Android **805 cases: 801 passed, zero failures/errors, four unchanged skips**.
  The skips are the actual anchored production-bundle and external Go-exporter
  interoperability cases, each on API 28/35; required external inputs were absent.
- Skills: 132 cases with two unchanged upstream-module skips; Go, contracts,
  research and Android build-identity gates pass.
- Android debug lint: **53 warnings, zero errors** (unchanged warning count).
- Final `make docs-check` and `git diff --check` pass. Historical Room schemas
  v1–v4, Android manifest and signed pilot assets have no diff. New schema v5 is
  intentional. No production/test edits followed these full gates.

Full log: `/tmp/namaztime-a02-gates.log`;
final documentation/invariant checks: `/tmp/namaztime-a02-final-checks.log`.
Tests reside in
[PersistedSnapshotIntegrityTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/data/local/PersistedSnapshotIntegrityTest.kt),
[NamazDatabaseMigrationTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/data/local/NamazDatabaseMigrationTest.kt)
and [NamazTvAppSnapshotRecoveryTest.kt](../../apps/tv-android/src/test/kotlin/ru/namaztime/tv/presentation/NamazTvAppSnapshotRecoveryTest.kt).


## A09 implementation and verification — 2026-09-22

Status: DONE (local backend implementation and verification; production latency
and physical-TV performance remain UNKNOWN).

`PROPOSAL` implemented in [reader_cache.go](../../internal/registry/reader_cache.go),
[postgres.go](../../internal/registry/postgres.go),
[reader.go](../../internal/registry/reader.go),
[service.go](../../internal/registry/service.go),
[registry.go](../../internal/registry/registry.go) and
[assessment.go](../../internal/registry/assessment.go):

- Active revision metadata is read independently of dataset contents. Active
  requests join the pointer and revision in one statement on every call; a named
  assessment reads only active metadata to establish its state.
- Each PostgreSQL store retains at most two fully verified immutable registries,
  keyed by revision ID and canonical content hash, with all immutable metadata
  also compared. A miss verifies full schema, qualification/catalog bindings,
  domain data and canonical SHA-256 in a repeatable-read transaction. The compiled
  result is reused without reconstructing it during assessment.
- One cancellable cold load per store bounds concurrent catalog reconstruction;
  hot cache hits remain available during an unrelated cold load. Failed or
  cancelled results are not retained. LRU eviction and fresh metadata make
  cross-process activation and rollback independent of a TTL or local callback.
- Private city/region indices remove the catalog scan for one selected city.
  Dataset validation reuses successful timezone checks within that validation,
  preserving validation order and all other row checks. Response slices remain
  owned by callers.
- `Load`, `Active`, activation/rollback, fresh approval/snapshot evidence and
  transactional binding admission retain their full verification paths. Search,
  public contracts, published snapshots and authority rules are unchanged.

`CONFIRMED_RUNTIME`: local disposable PostgreSQL 18 tests cover metadata-only
warm reads through reader/service APIs, activation and rollback through a
separate store, mutable response isolation, cancelled warm requests, failed cold
hash/qualification verification and fresh approval/snapshot rejection after
warming. A controlled late child insertion cannot enter the original verified
warm value; direct loading and activation reject the resulting content-hash
mismatch. An independent valid staged revision can still be assessed without
loading the unrelated corrupt active dataset. `make test-postgres` and its clean
backup/restore drill pass; log `/tmp/namaztime-a09-postgres.log`.

Independent production review found no blocking issue. It checked cache bounds,
metadata failures, sampling during activation, cancellation, owned values and
unchanged admission paths. Eighteen new unit-test functions cover concurrent
same/different-revision loads, a hot hit during blocked loading, independent
cancellation, failed-owner retry, all immutable metadata fields, two-entry LRU,
input/output/nested qualification ownership, indexed identity, timezone/error
order and named-assessment metadata changes. All pass, including focused `-race`.
Five new PostgreSQL integration tests pass. Existing qualified-source, setup,
publication and signed-pilot regressions also pass. No test failure occurred in
this batch. Review hardened one test's synchronization to remove a short
wall-clock deadline before its waiter barrier.

Final `make test lint`, `make test-go-race` and `make test-postgres` PASS.
Android unit tests and lint analysis were `UP-TO-DATE` because Android inputs
were unchanged; this batch does not claim a fresh Android execution. Existing
reports retain 805 Android cases (801 passed, four external-input skips) and
53 lint warnings/no errors. Skills retain two upstream-module skips. New Go
unit/integration checks have no skips. Final documentation and whitespace
checks pass. Logs: `/tmp/namaztime-a09-gates.log`,
`/tmp/namaztime-a09-race.log`, `/tmp/namaztime-a09-cache-race-final.log`,
`/tmp/namaztime-a09-metadata-test.log`, `/tmp/namaztime-a09-postgres.log`
and `/tmp/namaztime-a09-final-checks.log`.

Informational local Go CPU benchmarks use Linux/amd64 on an i7-13700K with
`-cpu=2`, three runs and a wholly synthetic fixture: 166,559 cities, 204,641
aliases, 83 regions, four repeated timezones and one legacy manual-import
policy/source/authority/timetable. The selected city is the last catalog row.
The historical source is `registry.go`/`assessment.go` at
`c88a7c604da885861ed8a87918f5ba2c77eb289b`, loaded through a temporary Go overlay;
the shared working tree was not reverted. Reported medians:

| CPU operation | Before A09 | After A09 |
|---|---:|---:|
| Construct/validate and assess the whole dataset, sequential | 655.60 ms/op | 76.50 ms/op |
| Same operation, two workers | 452.07 ms/op | 57.75 ms/op |
| Reuse a compiled registry, sequential | 4.125 ms/op | 716.8 ns/op |
| Reuse a compiled registry, two workers | 2.030 ms/op | 535.5 ns/op |
| Warm cache lookup plus assessment, sequential | not present | 709.8 ns/op |
| Warm cache lookup plus assessment, two workers | not present | 562.1 ns/op |

Whole-dataset allocated bytes fall from 622.56 to 97.24 MB/op and allocation
count from 3,623,233 to 334,270. Reused assessment/cache lookup allocates 920
bytes in nine allocations per operation. The independent warmed series can
vary enough that the cache series appears slightly faster than the direct
series; that is measurement variation, not a negative cache overhead claim.
`-benchtime=500ms -count=3` gives only one old cold operation per run; its
parallel baseline therefore uses a separate `-benchtime=4x -count=3` run to
exercise both workers. Parallel ns/op is aggregate throughput, not per-request
latency. Reproduce current paths with:

```bash
go test ./internal/registry -run '^$' -bench '^BenchmarkFullCatalog(Assessment|CachedAssessment)$' -benchmem -benchtime=500ms -count=3 -cpu=2
```

Benchmark files: [assessment_benchmark_test.go](../../internal/registry/assessment_benchmark_test.go)
and [reader_cache_benchmark_test.go](../../internal/registry/reader_cache_benchmark_test.go).
Logs: `/tmp/namaztime-a09-registry-before-warmed.log`,
`/tmp/namaztime-a09-registry-before-parallel.log`,
`/tmp/namaztime-a09-registry-after.log` and
`/tmp/namaztime-a09-registry-cache-benchmark.log`. These CPU tests omit SQL,
transport, complete HTTP handling and executable admission; the cache benchmark
supplies fresh metadata from memory. Real PostgreSQL query tracing separately
proves that warmed reads do not load child tables. Neither test is a production
HTTP latency or many-policy scaling claim.

Limits and rollback: two retained revisions are a count limit, not a byte or
process-heap limit. One new value may be loading, and in-flight requests can
retain evicted values. Distinct cold requests queue behind the current load;
per-policy assessment work and cold full-catalog validation remain. The cache
stores verified content, not a continuous database integrity report. Existing
append-only triggers permit some privileged late child insertions; drift with
unchanged revision/hash is detected by cold loading or uncached admission,
whereas warm readers retain only previously verified contents. Read-only API
roles cannot perform that mutation. Active state is observed when metadata is
read, not guaranteed stable until response delivery. No schema migration or
persisted cache is introduced; reverting the code restores uncached reads.
Production HTTP latency, peak live memory and physical TV performance remain
`UNKNOWN`.

## A10 portable CI implementation and verification — 2026-09-22

Status: IN_PROGRESS. Portable CI parity is implemented and locally verified;
physical-device selection, numeric budgets and measured results remain open.

`PROPOSAL` implemented:

- [Makefile](../../Makefile) adds `test-portable`, shared by `make test` and
  [.github/workflows/ci.yml](../../.github/workflows/ci.yml). It includes docs,
  complete bundled skill tests, contracts, both research discovery roots and
  the synthetic APK-identity validator, including its rejection cases. The last
  check was also absent from CI even though actual APK identity checks ran in
  the separate Android job. Existing Go/race/security, Android and PostgreSQL
  jobs retain their coverage.
- CI installs system IANA tzdata explicitly with PyYAML/jsonschema. Research
  uses Python's standard library, generated/synthetic inputs and the installed
  Go parser helper. No authority request, competitor APK/database, external
  research corpus, signing key or Android SDK is required by the new target.
  Ordinary initial toolchain/module downloads remain possible on a fresh host.
- Verbose Python discovery makes the two existing upstream-tool skips visible:
  catalog-refresh tools and the relevance evaluator are not bundled. Required
  fixture/import/test failures remain fatal; there is no blanket skip or
  `continue-on-error` policy.
- [TEST_STRATEGY.md](../../TEST_STRATEGY.md#low-end-performance-acceptance-a10)
  defines a proposed low-end physical profile, exact build/data identity,
  first usable schedule versus first-frame timing, retained-data cold/warm
  starts, import/migration, navigation/image transitions and a seven-day
  offline soak. It requires predeclared per-device performance budgets and
  records unavailable metrics as `UNKNOWN`. Accelerated calendar testing no
  longer purports to replace elapsed-time performance evidence.

Local verification:

- `make CONTRACT_PYTHON=/usr/bin/python3 test-portable`: PASS. Research has
  38 + 12 = 50 passing tests; the skill suite has 132 cases, 130 passed and two
  documented skips. Skill packaging, three Python contract checks, focused Go
  schema checks and synthetic APK-identity checks pass.
- The same gate passes in a new isolated copy of the current tracked and
  nonignored untracked sources (900 files; local `git init`/index, no commit or
  remote). Ignored files, local SDK configuration and optional-input/signing
  environment are absent. Existing Go caches and the installed Go 1.26.7
  toolchain are reused; `GOTOOLCHAIN=local`, `GOPROXY=off`, `GOSUMDB=off` disable
  Go downloads. This is source portability evidence, not a fresh hosted runner.
- Initial isolated execution failed because the restricted PATH selected
  system Go 1.24.3 while go.mod requires 1.26.7. Selecting the already-installed
  required toolchain corrected the validation environment; no check was
  disabled. Initial and corrected logs are retained separately.
- `actionlint` 1.7.12: PASS. `make -n test-portable` and `make -n test` confirm
  the shared execution plan. No redundant test mirroring the YAML was added.
- `make test lint`: PASS. Android debug tests and lint analysis were
  `UP-TO-DATE`, not freshly executed: existing XML has 805 cases, 801 passed,
  four unchanged external-input skips; lint retains 53 warnings/no errors.
  Independent scoped review found no blocker.

Logs: `/tmp/namaztime-a10-portable.log`,
`/tmp/namaztime-a10-isolated-portable.log` (initial toolchain failure),
`/tmp/namaztime-a10-isolated-portable-final.log`,
`/tmp/namaztime-a10-workflow.log`, `/tmp/namaztime-a10-gates.log` and
`/tmp/namaztime-a10-final-checks.log`.

Limits and rollback: no remote GitHub Actions run or physical-device execution
was performed. The actual weakest device, budgets, first-display/frame timing,
memory, thermal and sustained offline results remain `UNKNOWN`; the proposed
protocol does not close that portion of A10. No application, database schema,
dependency version, signing material, device or deployment change. Revert the
Make/workflow changes to restore the previous gate selection; no data migration
is needed. A08 remains TODO.
