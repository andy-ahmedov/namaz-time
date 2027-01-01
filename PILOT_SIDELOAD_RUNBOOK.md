# Offline pilot installation and updates

This runbook is for the first mosque pilot selected in D-001. It deliberately
uses a signed APK copied by USB and a verified schedule bundled in that APK.
It needs no domain, public API, Google Play release, remote administration or
cloud KMS.

## One-time choices before the first mosque installation

1. Use the accepted application ID `ru.namaztime.tv`. Do not change it after
   installing the first retained mosque copy: a different ID is a different
   Android app.
2. Generate one Android APK signing keystore outside this repository. Keep its
   password outside shell history and Git. Store two offline backups in
   different places. Every later APK must use this same key.
3. Configure a dedicated signed `pilot` build. Do not deploy the
   ordinary debug key as the long-term mosque identity.
4. Retain the generated versioned handover manifest and checksum. They record
   the APK certificate and file SHA-256, application ID, version/code, exact
   clean Git commit, build variant/state and schedule snapshot identity/hash.
   Add the target and installation date to the operator handover record.

The APK key is not the prayer-schedule key. Android uses the APK key to decide
whether a new file is allowed to update the installed app. The app uses an
Ed25519 schedule key to prove that the bundled schedule is the reviewed one.
For this offline pilot both keys may be files kept offline; neither requires a
cloud KMS. Neither private key may be committed or copied into the APK.

The current build workstation stores the generated keystore and its protected
Gradle properties outside the repository under `/home/andy/.config/namaztime/`.
Its public certificate SHA-256 is
`da463b2e623024c49c833a1f23c289fd64753e83d3d1e5eea46e973838472be9`.
This is `CONFIRMED_RUNTIME` local workstation evidence, not evidence that two
offline backups exist. Before the first mosque installation, copy the keystore
and properties file together to two access-controlled offline locations.

Build and verify the installable APK with:

```bash
NAMAZTIME_PILOT_SIGNING_PROPERTIES=/home/andy/.config/namaztime/pilot-signing.properties \
make build-android-pilot
```

The verified handover output is an outside-repository directory named
`../namaztime-artifacts/android/namaztime-<version>-code<code>-<commit>/` by
default. It contains the versioned APK, a SHA-256 file suitable for
`sha256sum -c`, and a JSON identity manifest. An operator may set
`ANDROID_PILOT_ARTIFACT_DIR` to an explicit approved outside-repository or
handover-media path. The intermediate Gradle APK remains under
`apps/tv-android/build/outputs/apk/pilot/`. Packaging fails closed when the
external signing file is absent, the Git tree is dirty, or embedded identity,
certificate, snapshot or trust assets differ. Debug uses the separate
`ru.namaztime.tv.debug` application ID and debug key, so it cannot accidentally
occupy the retained mosque application's identity.

The current handover version is `0.7.0-pilot.1` with `versionCode=12`.
The [January 2027 schedule](fixtures/pilot/ulyanovsk-2027-01/README.md)
uses the regional authority’s city table. Diagnostics should show Ulyanovsk,
Europe/Ulyanovsk and qualified coverage through January 31. The 2026
mosque approval and its signed iqamah and Friday rules expired with that
schedule. Device settings persist. Without a verified successor, February 1
shows schedule unavailable. The Settings header warns from January 24 in
mosque time. Check the date on the device and install a verified successor.
Retry on the read-error panel only reopens the local schedule subscription.
No database migration or key rotation is involved. To roll back the UI after
installation, rebuild the prior UI with a higher version code and the current
signed schedule. Preserve application data.

Read version values from `apps/tv-android/version.properties`. Keep the
generated APK filename and handover manifest together.

## Device-local image selection

Appearance and Donation first use a resolvable Android document picker, then
the system Photo Picker. On a TV with neither, NamazTime opens a D-pad image
browser backed only by MediaStore. The last path may request read access after
the operator presses the image action: legacy image/media read through API 32,
or `READ_MEDIA_IMAGES` on API 33+. Denial leaves the current image unchanged;
Back/cancel is silent. Never grant or expect write/all-files access. A selected
JPEG/PNG/WebP is validated and copied into app-private storage, so removing the
USB drive or revoking the source URI does not remove the displayed local copy.

## First installation

1. Commit the intended source and documentation, and confirm the working tree
   is clean. Run `make build-android-pilot`; it verifies the application ID,
   Android version/build identity, signature, certificate fingerprint and all
   authenticated schedule/trust assets.
2. Run `sha256sum -c` against the generated `.sha256` file. Copy the exact APK,
   `.sha256` and `.manifest.json` files to the USB handover media.
3. For the first install, confirm that `ru.namaztime.tv` is not already present.
   For an intentional update, keep the existing app and use the update flow
   below.
4. Open NamazTime, verify the city or mosque, timezone, snapshot ID, coverage end,
   qualification or approval and several known dates against the original source.
5. Reboot the TV/box and confirm that the local schedule still renders without
   network access. Record the physical device model and Android version.

## Updating the app or schedule

1. Preserve the application ID and APK signing key.
2. Increase `versionCode` for every delivered APK and update the base semantic
   version or pilot sequence according to ADR 0017. Android upgrade ordering is
   controlled only by the integer code.
3. For schedule changes, produce a new qualified or approved, signed immutable snapshot and
   bundle its public trust data. Use a new snapshot ID beginning with
   `ulyanovsk-second-cathedral-pilot-local-` and a later signed `generated_at`.
4. Build and verify the new signed pilot APK.
5. Install it as an update. Do **not** uninstall the old app and do not clear its
   data: uninstalling destroys Room/DataStore state and removes the opportunity
   to verify the in-place upgrade.
6. Confirm that Android reports an update rather than a separate app, local
   settings remain, and the expected snapshot ID is active. In Diagnostics,
   compare version/code and variant/commit/state with the handover manifest.

Updates require a known predecessor or a member of this pilot family,
an unchanged timezone and a later signed generation time. Family updates
outside the explicit predecessor list also require the same display identity.
Any rejection leaves the last-known-good Room snapshot active.
The exact 2026 pilot IDs can migrate to the January city identity. The old
asset remains for authenticated legacy setup. It cannot cover a 2027 date.
To correct a release, issue a higher APK code and a newer signed snapshot
with verified coverage. Preserve Room and device settings.

## What is deferred

Pairing, a public API/domain, remote schedule delivery, remote app updates,
Google Play and production KMS custody are a different deployment mode. They
are not prerequisites for this offline pilot. Revisit them only when remote
operation or wider distribution is actually requested.

## T045 physical-TV QR retest

Status: `PHYSICAL_QR_RETEST_REQUIRED`. The owner reported a camera scan failure
on a physical television before T045. Its cause is `UNKNOWN`; the central
30-percent badge and nonuniform rescaling were code-level risks, not a proven
physical root cause. T045 removes both, keeps at least four quiet-zone modules,
and supplies a new code-7 APK without changing the signed schedule.

1. Install the exact `0.6.2-pilot.1` handover APK in place. Verify Diagnostics
   and the external manifest agree on commit, version/code and snapshot hash.
2. Record TV/box model, OS, panel resolution/scaling/overscan, picture mode,
   sharpness, brightness, camera/phone model and lighting. Keep the existing
   operator's approved HTTPS destination; no external shortening service is used.
3. Scan STANDARD, RIGHT_SIDE_COMPACT and Donation from near distance and from
   representative hall seating. Test short, medium and long valid HTTPS test
   payloads separately. Record decoded target, distance, time to acquire and
   repeated success/failure count. Do not treat launching a payment as required.
4. Confirm the whole square QR and four-module white border remain visible.
   If scanning fails, record the exact scenario/payload length and a photo of
   the TV for comparison; change one display/camera variable at a time.
5. In Икамат, toggle the public-display switch OFF and ON; verify the summary
   and values disappear/return and the saved local values survive app restart.
   In Appearance switch both layouts; verify six rows, clock/date and Settings,
   and that the compact left half remains background-only through retention shift.
6. Record physical scan results as `CONFIRMED_RUNTIME` only after reproduction
   on the named TV/camera. Emulator results do not close this retest.

No Room migration is introduced. Layout and visibility are additive DataStore
keys with STANDARD/true defaults. To undo the presentation change, choose
Standard and turn Iqamah ON. A code rollback must be repackaged with a higher
versionCode using the retained signing key; do not uninstall or erase data.
The existing schedule/provenance/signature/approval flow is unchanged.
