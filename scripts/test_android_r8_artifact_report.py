"""Synthetic ZIP checks for the local R8 artifact report; no SDK or devices."""

import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile


SCRIPT = Path(__file__).with_name("android-r8-artifact-report.py")
SPEC = importlib.util.spec_from_file_location("android_r8_artifact_report", SCRIPT)
reporter = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(reporter)


class R8ArtifactReportTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.pilot = {f"assets/pilot-local-fixture-{i}.json": f"synthetic-{i}".encode() for i in range(5)}
        self.expected = {
            name: {"size_bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
            for name, data in self.pilot.items()
        }

    def apk(self, name, assets=None, dex=b"synthetic dex", extra=()):
        path = self.root / name
        entries = [("AndroidManifest.xml", b"synthetic manifest"), ("resources.arsc", b"table"),
                   ("res/drawable/banner.xml", b"resource")]
        if dex is not None:
            entries.append(("classes.dex", dex))
        entries.extend((assets or {}).items())
        entries.extend(extra)
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                for entry, content in entries:
                    archive.writestr(entry, content)
        return path

    def pair(self, baseline_assets=None, optimized_assets=None):
        return (self.apk("baseline.apk", baseline_assets), self.apk("optimized.apk", optimized_assets))

    def test_report_records_actual_bytes_hashes_and_category_totals(self):
        release = self.pair()
        baseline_check = self.apk("baseline-check.apk", self.pilot, dex=b"0123456789" * 1000)
        optimized_check = self.apk("optimized-check.apk", self.pilot, dex=b"0123456789")
        result = reporter.build_report(*release, baseline_check, optimized_check, self.expected)
        pair = result["variants"]["r8Check"]
        baseline = pair["baseline"]
        self.assertEqual(hashlib.sha256(baseline_check.read_bytes()).hexdigest(), baseline["sha256"])
        self.assertEqual(baseline_check.stat().st_size, baseline["size_bytes"])
        self.assertEqual(10000, baseline["categories"]["dex"]["uncompressed_bytes"])
        self.assertEqual(2, baseline["categories"]["resources"]["entry_count"])
        self.assertEqual(5, baseline["categories"]["assets"]["entry_count"])
        with zipfile.ZipFile(baseline_check) as archive:
            expected_compressed = sum(i.compress_size for i in archive.infolist() if i.filename.startswith("assets/"))
        self.assertEqual(expected_compressed, baseline["categories"]["assets"]["compressed_bytes"])
        self.assertEqual(99.9, pair["category_reduction_percent"]["dex"]["uncompressed_bytes"])
        expected_reduction = round((1 - optimized_check.stat().st_size / baseline_check.stat().st_size) * 100, 6)
        self.assertEqual(expected_reduction, pair["size_reduction_percent"])
        self.assertIsNone(result["variants"]["release"]["category_reduction_percent"]["assets"]["compressed_bytes"])
        self.assertFalse(result["apk_signature_checked"])
        self.assertEqual("UNKNOWN", result["runtime_evidence"])
        json.dumps(result, allow_nan=False)

    def test_generated_profiles_may_change_but_remain_measured(self):
        baseline_assets = dict(self.pilot, **{"assets/dexopt/baseline.prof": b"old", "assets/dexopt/baseline.profm": b"old metadata"})
        optimized_assets = dict(self.pilot, **{"assets/dexopt/baseline.prof": b"new optimized"})
        pair = reporter.compare_variant(*self.pair(baseline_assets, optimized_assets), "r8Check", self.expected)
        self.assertEqual(self.expected, pair["optimized"]["runtime_assets"])
        self.assertEqual(6, pair["optimized"]["categories"]["assets"]["entry_count"])
        self.assertNotEqual(pair["baseline"]["generated_profile_assets"], pair["optimized"]["generated_profile_assets"])

    def test_changed_or_missing_pilot_payload_fails_even_if_both_apks_agree(self):
        for change in ("tamper", "missing", "extra"):
            with self.subTest(change=change):
                assets = self.pilot.copy()
                first = next(iter(assets))
                if change == "tamper":
                    assets[first] = b"tampered"
                elif change == "missing":
                    del assets[first]
                else:
                    assets["assets/pilot-local-unexpected.json"] = b"unexpected"
                with self.assertRaisesRegex(reporter.ArtifactError, "pilot asset"):
                    reporter.compare_variant(*self.pair(assets, assets), "r8Check", self.expected)

    def test_release_rejects_known_and_unknown_pilot_assets(self):
        for name in (next(iter(self.pilot)), "assets/pilot-local-unexpected.json", "assets/nested/pilot-local-other.json"):
            with self.subTest(name=name), self.assertRaisesRegex(reporter.ArtifactError, "release contains pilot"):
                reporter.compare_variant(*self.pair({name: b"payload"}, {name: b"payload"}), "release", self.expected)

    def test_runtime_asset_tampering_and_inventory_changes_fail(self):
        for replacement in ({"assets/custom.txt": b"changed"}, {}, {"assets/dexopt/other.prof": b"data"}):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(reporter.ArtifactError, "runtime asset"):
                reporter.compare_variant(*self.pair({"assets/custom.txt": b"original"}, replacement), "release", self.expected)

    def test_operational_bundle_is_rejected_in_either_variant(self):
        for variant in ("release", "r8Check"):
            for name in ("assets/public-setup/manifest.json", "assets/nested/public-setup/catalog.sqlite", "assets/public-setup", "assets/public-setup/"):
                with self.subTest(variant=variant, name=name), self.assertRaisesRegex(reporter.ArtifactError, "public-setup"):
                    assets = dict(self.pilot if variant == "r8Check" else {}, **{name: b"forbidden"})
                    reporter.compare_variant(*self.pair(assets, assets), variant, self.expected)

    def test_duplicate_missing_dex_and_invalid_zip_fail(self):
        duplicate = self.apk("duplicate.apk", extra=[("classes.dex", b"duplicate")])
        no_dex = self.apk("no-dex.apk", dex=None, extra=[("assets/classes.dex", b"not executable")])
        empty_dex = self.apk("empty-dex.apk", dex=b"")
        bad_zip = self.root / "invalid.apk"
        bad_zip.write_bytes(b"not a zip")
        for path in (duplicate, no_dex, empty_dex, bad_zip, self.root / "missing.apk"):
            with self.subTest(path=path.name), self.assertRaises(reporter.ArtifactError):
                reporter.inspect_apk(path)

    def test_corrupt_entry_crc_is_rejected(self):
        path = self.root / "crc.apk"
        marker = b"unique synthetic dex marker"
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("AndroidManifest.xml", b"manifest")
            archive.writestr("classes.dex", marker)
        data = path.read_bytes()
        self.assertEqual(1, data.count(marker))
        path.write_bytes(data.replace(marker, marker[:-1] + b"!"))
        with self.assertRaises(reporter.ArtifactError):
            reporter.inspect_apk(path)

    def test_unsafe_zip_paths_and_missing_manifest_are_rejected(self):
        for name in ("../escape", "/absolute", "assets//public-setup/file", "assets\\public-setup\\file"):
            with self.subTest(name=name), self.assertRaisesRegex(reporter.ArtifactError, "ZIP entry path"):
                reporter.inspect_apk(self.apk("unsafe.apk", extra=[(name, b"bad")]))
        path = self.root / "no-manifest.apk"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("classes.dex", b"synthetic")
        with self.assertRaisesRegex(reporter.ArtifactError, "AndroidManifest"):
            reporter.inspect_apk(path)

    def test_cli_outputs_json_using_all_current_pilot_sources(self):
        pilot = {"assets/" + p.name: p.read_bytes() for p in reporter.PILOT_ASSETS.iterdir() if p.is_file()}
        release = self.pair()
        check = (self.apk("check-baseline.apk", pilot), self.apk("check-optimized.apk", pilot))
        output = self.root / "report.json"
        command = [sys.executable, "-B", str(SCRIPT)]
        for flag, path in zip(("baseline-release", "optimized-release", "baseline-check", "optimized-check", "output"), (*release, *check, output)):
            command.extend(("--" + flag, str(path)))
        subprocess.run(command, check=True, capture_output=True, text=True, timeout=20)
        report = json.loads(output.read_text())
        self.assertEqual(reporter.expected_pilot_assets(), report["expected_pilot_assets"])
        command[-1] = str(release[0])
        original = release[0].read_bytes()
        refused = subprocess.run(command, capture_output=True, text=True, timeout=20)
        self.assertNotEqual(0, refused.returncode)
        self.assertEqual(original, release[0].read_bytes())


if __name__ == "__main__":
    unittest.main()
