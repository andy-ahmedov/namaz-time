#!/usr/bin/env python3
"""Compare local APK bytes and verify R8 preserves the expected runtime assets.

This does not run Android tools, validate APK signatures, execute DEX, or measure
startup/memory. The caller supplies the baseline and optimized build identities.
"""

import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[1]
PILOT_ASSETS = ROOT / "apps/tv-android/src/pilot/assets"
GENERATED_PROFILE_ASSETS = frozenset({
    "assets/dexopt/baseline.prof",
    "assets/dexopt/baseline.profm",
})
DEX_NAME = re.compile(r"classes(?:[0-9]+)?\.dex\Z")


class ArtifactError(ValueError):
    """An artifact cannot support the requested comparison."""


def sha256_stream(stream):
    digest = hashlib.sha256()
    while chunk := stream.read(1024 * 1024):
        digest.update(chunk)
    return digest.hexdigest()


def expected_pilot_assets(directory=PILOT_ASSETS):
    """Hash the checked-in payloads; no operational bundle is an input."""
    result = {}
    for path in sorted(directory.rglob("*")):
        if path.is_symlink():
            raise ArtifactError("Pilot asset source must not contain symlinks")
        if not path.is_file():
            continue
        relative = path.relative_to(directory).as_posix()
        if "/" in relative or not relative.startswith("pilot-local-"):
            raise ArtifactError("Unexpected pilot asset source: " + relative)
        with path.open("rb") as source:
            result["assets/" + relative] = {
                "size_bytes": path.stat().st_size,
                "sha256": sha256_stream(source),
            }
    if not result:
        raise ArtifactError("Pilot asset source is missing or empty")
    return result


def inspect_apk(path):
    """Read every entry, checking CRCs and hashing assets without extraction."""
    categories = {
        name: {"entry_count": 0, "compressed_bytes": 0, "uncompressed_bytes": 0}
        for name in ("dex", "resources", "assets", "other")
    }
    assets = {}
    try:
        with path.open("rb") as source:
            apk_sha256 = sha256_stream(source)
            apk_size = source.tell()
            source.seek(0)
            with zipfile.ZipFile(source) as archive:
                names = set()
                for entry in archive.infolist():
                    name = entry.filename
                    if name in names:
                        raise ArtifactError("Duplicate ZIP entry: " + name)
                    names.add(name)
                    parts = name.rstrip("/").split("/")
                    if (not name or entry.orig_filename != name or "\\" in name
                            or any(part in ("", ".", "..") for part in parts)
                            or PurePosixPath(name).is_absolute()):
                        raise ArtifactError("Invalid ZIP entry path: " + repr(name))
                    if name.startswith("assets/") and "public-setup" in parts[1:]:
                        raise ArtifactError("Operational public-setup assets are forbidden")
                    if entry.is_dir():
                        continue
                    if name == "classes.dex" and not entry.file_size:
                        raise ArtifactError("APK classes.dex must not be empty")
                    category = "other"
                    if DEX_NAME.fullmatch(name):
                        category = "dex"
                    elif name == "resources.arsc" or name.startswith("res/"):
                        category = "resources"
                    elif name.startswith("assets/"):
                        category = "assets"
                    stats = categories[category]
                    stats["entry_count"] += 1
                    stats["compressed_bytes"] += entry.compress_size
                    stats["uncompressed_bytes"] += entry.file_size
                    with archive.open(entry) as member:
                        content_sha256 = sha256_stream(member)
                    if category == "assets":
                        assets[name] = {
                            "size_bytes": entry.file_size,
                            "sha256": content_sha256,
                        }
                if "classes.dex" not in names or not categories["dex"]["entry_count"]:
                    raise ArtifactError("APK must contain classes.dex")
                if "AndroidManifest.xml" not in names:
                    raise ArtifactError("APK must contain AndroidManifest.xml")
    except (OSError, zipfile.BadZipFile, RuntimeError, NotImplementedError, EOFError, zlib.error) as error:
        raise ArtifactError(f"Cannot read APK {path.name}: {error}") from error
    return {
        "file_name": path.name,
        "sha256": apk_sha256,
        "size_bytes": apk_size,
        "categories": categories,
        "runtime_assets": dict(sorted(
            (name, value) for name, value in assets.items()
            if name not in GENERATED_PROFILE_ASSETS
        )),
        "generated_profile_assets": dict(sorted(
            (name, value) for name, value in assets.items()
            if name in GENERATED_PROFILE_ASSETS
        )),
    }


def reduction_percent(baseline, optimized):
    return round((baseline - optimized) * 100 / baseline, 6) if baseline else None


def compare_variant(baseline_path, optimized_path, variant, pilot_assets):
    baseline = inspect_apk(baseline_path)
    optimized = inspect_apk(optimized_path)
    for role, artifact in (("baseline", baseline), ("optimized", optimized)):
        assets = artifact["runtime_assets"]
        pilot_names = {
            name for name in assets
            if name in pilot_assets or PurePosixPath(name).name.startswith("pilot-local-")
        }
        if variant == "release" and pilot_names:
            raise ArtifactError(f"{role} release contains pilot assets")
        if variant == "r8Check":
            if pilot_names != pilot_assets.keys():
                raise ArtifactError(f"{role} r8Check pilot asset inventory differs")
            if any(assets[name] != expected for name, expected in pilot_assets.items()):
                raise ArtifactError(f"{role} r8Check pilot asset content differs from source")
    if baseline["runtime_assets"] != optimized["runtime_assets"]:
        raise ArtifactError(f"{variant} runtime asset inventory or content changed")
    return {
        "baseline": baseline,
        "optimized": optimized,
        "size_reduction_percent": reduction_percent(
            baseline["size_bytes"], optimized["size_bytes"],
        ),
        "category_reduction_percent": {
            category: {
                metric: reduction_percent(
                    baseline["categories"][category][metric],
                    optimized["categories"][category][metric],
                )
                for metric in ("compressed_bytes", "uncompressed_bytes")
            }
            for category in baseline["categories"]
        },
    }


def build_report(baseline_release, optimized_release, baseline_check, optimized_check,
                 pilot_assets=None):
    if pilot_assets is None:
        pilot_assets = expected_pilot_assets()
    if not pilot_assets:
        raise ArtifactError("Expected pilot asset inventory must not be empty")
    return {
        "schema_version": "namaztime-r8-artifact-report/v1",
        "expected_pilot_assets": pilot_assets,
        "variants": {
            "release": compare_variant(
                baseline_release, optimized_release, "release", pilot_assets,
            ),
            "r8Check": compare_variant(
                baseline_check, optimized_check, "r8Check", pilot_assets,
            ),
        },
        "runtime_evidence": "UNKNOWN",
        "startup_memory_performance_evidence": "UNKNOWN",
        "apk_signature_checked": False,
        "limitations": [
            "Baseline/optimized build identity and R8 execution are supplied by the caller.",
            "ZIP integrity and byte sizes do not validate Android manifest or DEX semantics.",
            "No APK signature, installed application, startup, frame or memory checks are run.",
            "Size reductions are measurements, with no acceptance threshold or speed claim.",
            "Only assets/dexopt/baseline.prof and baseline.profm may differ as generated profiles; "
            "all runtime asset inventories and contents must match within each variant.",
            "ZIP category totals exclude archive headers and APK signing blocks.",
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("baseline-release", "optimized-release", "baseline-check", "optimized-check", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    inputs = (args.baseline_release, args.optimized_release, args.baseline_check, args.optimized_check)
    if args.output.resolve() in {path.resolve() for path in inputs}:
        parser.error("Report output must not overwrite an input APK")
    try:
        report = build_report(*inputs)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    except (ArtifactError, OSError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
