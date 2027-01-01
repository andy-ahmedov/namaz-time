#!/usr/bin/env bash
# Build comparable artifacts without signing a pilot or installing an application.
set -Eeuo pipefail

readonly ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
cd "$ROOT"
[[ $# -eq 1 && "$1" == /* ]] || {
  echo "usage: $0 NEW_ABSOLUTE_OUTPUT_DIRECTORY_OUTSIDE_REPOSITORY" >&2
  exit 1
}
readonly OUT="$(realpath -m -- "$1")"
case "$OUT/" in "$ROOT/"*) echo "R8 evidence must remain outside the repository" >&2; exit 1;; esac
[[ ! -e "$OUT" ]] || { echo "R8 evidence output already exists: $OUT" >&2; exit 1; }
mkdir -m 700 -- "$OUT"

readonly BUILD_COMMIT="$(git rev-parse HEAD)"
readonly BUILD_STATE="$(if test -z "$(git status --porcelain)"; then echo clean; else echo dirty; fi)"
readonly VERSION_FILE=apps/tv-android/version.properties
readonly VERSION_CODE="$(sed -n 's/^versionCode=//p' "$VERSION_FILE")"
readonly VERSION_NAME="$(sed -n 's/^versionName=//p' "$VERSION_FILE")"
readonly REMOTE_SEQUENCE="$(sed -n 's/^remoteSequence=//p' "$VERSION_FILE")"
read -r -a gradle_flags <<< "${GRADLE_FLAGS:---no-daemon --no-build-cache}"

for mode in baseline optimized; do
  enabled=false
  [[ "$mode" != optimized ]] || enabled=true
  ./gradlew "${gradle_flags[@]}" --dependency-verification=strict \
    "-PnamaztimeR8=$enabled" \
    :apps:tv-android:assembleRelease :apps:tv-android:assembleR8Check \
    :apps:tv-android:lintRelease :apps:tv-android:lintR8Check \
    > "$OUT/build-$mode.log" 2>&1 || {
      tail -80 "$OUT/build-$mode.log" >&2
      exit 1
    }
  mkdir -- "$OUT/$mode"
  cp -- apps/tv-android/build/outputs/apk/release/tv-android-release-unsigned.apk "$OUT/$mode/release.apk"
  cp -- apps/tv-android/build/outputs/apk/r8Check/tv-android-r8Check.apk "$OUT/$mode/r8check.apk"
  bash scripts/android-build-identity-check.sh "$OUT/$mode/release.apk" \
    ru.namaztime.tv "$VERSION_CODE" "$VERSION_NAME-remote.$REMOTE_SEQUENCE" \
    release "$BUILD_STATE" "$BUILD_COMMIT" > "$OUT/$mode/release-identity.txt"
  bash scripts/android-build-identity-check.sh "$OUT/$mode/r8check.apk" \
    ru.namaztime.tv.r8check "$VERSION_CODE" "$VERSION_NAME-r8check" \
    r8Check "$BUILD_STATE" "$BUILD_COMMIT" > "$OUT/$mode/r8check-identity.txt"
  if [[ "$mode" == optimized ]]; then
    for variant in release r8Check; do
      mapping="apps/tv-android/build/outputs/mapping/$variant"
      test -s "$mapping/mapping.txt"
      test -s "$mapping/configuration.txt"
      rg -q '^# compiler: R8$' "$mapping/mapping.txt"
      if rg -q '^-(dontoptimize|dontobfuscate|dontshrink)([[:space:]]|$)' "$mapping/configuration.txt"; then
        echo "R8 optimizations are globally disabled in $variant" >&2
        exit 1
      fi
      cp -R -- "$mapping" "$OUT/$mode/$variant-mapping"
    done
  fi
done

python3 -B scripts/android-r8-artifact-report.py \
  --baseline-release "$OUT/baseline/release.apk" \
  --optimized-release "$OUT/optimized/release.apk" \
  --baseline-check "$OUT/baseline/r8check.apk" \
  --optimized-check "$OUT/optimized/r8check.apk" \
  --output "$OUT/artifact-report.json"
git diff --exit-code -- apps/tv-android/schemas
printf 'test-android-r8: PASS (artifact checks only; runtime acceptance is separate)\nEvidence: %s\n' "$OUT"
