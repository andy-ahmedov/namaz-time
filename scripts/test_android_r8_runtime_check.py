"""Acceptance-evidence validation tests; no SDK, emulator, or installs."""

import copy
from datetime import datetime, timezone
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from xml.sax.saxutils import quoteattr


SPEC = importlib.util.spec_from_file_location(
    "android_r8_runtime_check", Path(__file__).with_name("android-r8-runtime-check.py"))
runtime = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runtime)


class R8RuntimeReportTest(unittest.TestCase):
    def report(self, enabled=False):
        return {
            "schema_version": "namaztime-r8-acceptance/v1", "run_id": "fresh-run-123",
            "status": "PASS", "r8_enabled": enabled, "build_variant": "r8Check",
            "build_commit": "1234567890abcdef-dirty", "elapsed_ms": 1200,
            "checks": [{"name": name, "status": "PASS", "elapsed_ms": 12}
                       for name in sorted(runtime.EXPECTED_CHECKS)],
        }

    def parse(self, document, enabled=False):
        return runtime.parse_report(json.dumps(document).encode(), "fresh-run-123", enabled)

    def test_accepts_each_mode_only_with_complete_fresh_pass(self):
        for enabled in (False, True):
            with self.subTest(enabled=enabled):
                document = self.report(enabled)
                self.assertEqual(document, self.parse(document, enabled))
                with self.assertRaises(runtime.AcceptanceError):
                    self.parse(document, not enabled)

    def test_stale_previous_mode_and_fresh_running_are_pending(self):
        stale = self.report(False)
        stale["run_id"] = "previous-invocation"
        self.assertIsNone(self.parse(stale, True))
        running = self.report()
        running["status"] = "RUNNING"
        running["checks"] = running["checks"][:2]
        self.assertIsNone(self.parse(running))

    def test_missing_duplicate_unknown_and_failed_checks_never_pass(self):
        cases = []
        missing = self.report()
        missing["checks"].pop()
        cases.append(missing)
        duplicate = self.report()
        duplicate["checks"][-1] = duplicate["checks"][0]
        cases.append(duplicate)
        unknown = self.report()
        unknown["checks"][0]["name"] = "unrelated_success"
        cases.append(unknown)
        failed = self.report()
        failed["checks"][0]["status"] = "FAIL"
        cases.append(failed)
        false_pass = self.report()
        false_pass["checks"][0]["error_code"] = "signature_invalid"
        cases.append(false_pass)
        for index, document in enumerate(cases):
            with self.subTest(case=index), self.assertRaises(runtime.AcceptanceError):
                self.parse(document)

    def test_report_schema_types_status_and_failure_codes_fail_closed(self):
        replacements = {
            "schema_version": [None, "future/v2"], "run_id": [None, "", "bad\nrun"],
            "r8_enabled": [0, 1, "false", None], "build_variant": [None, "release"],
            "build_commit": [None, ""], "elapsed_ms": [-1, True, "1", None],
            "checks": [None, {}, [None], [{"name": []}]],
            "status": [None, "FAIL", "UNKNOWN", []], "error_code": ["failure", None],
        }
        for key, values in replacements.items():
            for value in values:
                with self.subTest(key=key, value=value), self.assertRaises(runtime.AcceptanceError):
                    document = self.report()
                    document[key] = value
                    self.parse(document)
        for value in (-1, True, "12", None):
            document = self.report()
            document["checks"][0]["elapsed_ms"] = value
            with self.subTest(check_elapsed=value), self.assertRaises(runtime.AcceptanceError):
                self.parse(document)

    def test_invalid_duplicate_nonfinite_and_oversized_json_fail_closed(self):
        valid = json.dumps(self.report()).encode()
        cases = [b"", b"{", b"[]", b"\xff", valid + b"extra",
                 valid.replace(b'"r8_enabled": false', b'"r8_enabled": false, "r8_enabled": false'),
                 valid.replace(b'"elapsed_ms": 1200', b'"elapsed_ms": NaN'),
                 valid + b" " * runtime.MAX_REPORT_BYTES]
        for data in cases:
            with self.subTest(prefix=data[:30]), self.assertRaises(runtime.AcceptanceError):
                runtime.parse_report(data, "fresh-run-123", False)


class R8RuntimeIdentityTest(unittest.TestCase):
    def setUp(self):
        self.badging = "package: name='ru.namaztime.tv.r8check' versionCode='1' versionName='0.1-r8check' platformBuildVersionName='16'\n"
        self.xml = "E: manifest\n  E: application\n    A: android:testOnly(0x01010272)=(type 0x12)0xffffffff\n"

    def test_only_exact_test_package_without_debugging_is_accepted(self):
        self.assertTrue(runtime.parse_apk_identity(self.badging, self.xml)["test_only"])
        self.assertFalse(runtime.parse_apk_identity(
            self.badging, self.xml + "    A: android:debuggable(0x0101000f)=(type 0x12)0x0\n")["debuggable"])
        cases = [
            (self.badging.replace(".r8check", ""), self.xml),
            (self.badging.replace(".r8check", ".r8check.extra"), self.xml),
            (self.badging, "E: manifest\n"),
            (self.badging, self.xml.replace("0xffffffff", "0x0")),
            (self.badging, self.xml + self.xml),
            (self.badging, self.xml + "    A: android:debuggable(0x0101000f)=(type 0x12)0xffffffff\n"),
            (self.badging, self.xml + '    A: android:debuggable(0x0101000f)="false"\n'),
        ]
        for badging, xml in cases:
            with self.subTest(badging=badging, xml=xml), self.assertRaises(runtime.AcceptanceError):
                runtime.parse_apk_identity(badging, xml)

    def test_output_must_be_new_absolute_outside_repo_and_not_contain_inputs(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for output, inputs in [(Path("relative"), []), (root, []),
                                   (runtime.ROOT / "new-evidence", []),
                                   (root / "nested", [root / "nested/input.apk"])]:
                with self.subTest(output=output), self.assertRaises(runtime.AcceptanceError):
                    runtime.prepare_output(output, inputs)
            accepted = runtime.prepare_output(root / "new-evidence", [root / "input.apk"])
            self.assertTrue(accepted.is_dir())


class R8RuntimeObservationTest(unittest.TestCase):
    def test_launch_metrics_are_informational_and_reject_non_cold_or_failed_launches(self):
        launch = "Status: ok\nLaunchState: COLD\nActivity: " + runtime.MAIN_COMPONENT + "\nTotalTime: 245\nWaitTime: 257\nComplete\n"
        self.assertEqual(245, runtime.parse_launch_metrics(launch)["TotalTime_ms"])
        self.assertIn("not first-ready", runtime.parse_launch_metrics(launch)["scope"])
        for value in (launch.replace("COLD", "WARM"), launch.replace("Status: ok", "Status: timeout"),
                      launch.replace("245", "NaN"), launch.replace("TotalTime: 245\n", ""),
                      launch.replace(runtime.MAIN_COMPONENT, runtime.CHECK_COMPONENT),
                      launch + "Warning: Activity not started\n"):
            with self.subTest(value=value), self.assertRaises(runtime.AcceptanceError):
                runtime.parse_launch_metrics(value)

    def ui_fixture(self):
        day = {"date": "2026-09-22", "fajr": "05:01", "sunrise": "06:33", "dhuhr": "12:41",
               "asr": "16:22", "maghrib": "18:47", "isha": "20:19"}
        payload = {"snapshot_id": "synthetic-ui", "mosque": {"timezone": "Europe/Ulyanovsk"},
                   "prayer_days": [day]}
        def node(value):
            return '<node package="' + runtime.PACKAGE + '" content-desc=' + quoteattr(value) + '/>'
        xml = '<hierarchy>' + node("Ульяновск") + "".join(
            node(label + ", Азан " + day[key]) for key, label in runtime.PRAYER_LABELS.items()) + '</hierarchy>'
        # UTC is still September 21, but the mosque has reached September 22.
        epoch = int(datetime(2026, 9, 21, 21, 10, tzinfo=timezone.utc).timestamp())
        return payload, xml.encode(), epoch

    def test_settings_requires_real_navigation_items_from_test_package(self):
        def node(label, package=runtime.PACKAGE):
            return f'<node package="{package}" text="{label}"/>'
        title = node("Настройки")
        source = node("Источник расписания")
        self.assertFalse(runtime.settings_visible(title))
        self.assertFalse(runtime.settings_visible(
            "<hierarchy>" + title + source + node("Диагностика", "other") + "</hierarchy>"))
        self.assertTrue(runtime.settings_visible(
            "<hierarchy>" + title + source + node("Диагностика") + "</hierarchy>"))

    def test_ui_uses_mosque_date_and_requires_each_named_current_time_pair(self):
        payload, xml, epoch = self.ui_fixture()
        result = runtime.inspect_main_ui(xml, payload, epoch)
        self.assertEqual("PASS", result["status"])
        self.assertEqual("2026-09-22", result["local_date"])
        self.assertEqual(6, len(result["matched_prayers"]))
        for changed in (xml.replace(b"05:01", b"05:02"), xml.replace("Ульяновск".encode(), b"Elsewhere"),
                        xml.replace(runtime.PACKAGE.encode(), b"unrelated.package"), b"not XML"):
            with self.subTest(xml=changed):
                self.assertEqual("UNKNOWN", runtime.inspect_main_ui(changed, payload, epoch)["status"])
        wrong_date = copy.deepcopy(payload)
        wrong_date["prayer_days"][0]["date"] = "2026-09-21"
        self.assertEqual("UNKNOWN", runtime.inspect_main_ui(xml, wrong_date, epoch)["status"])


if __name__ == "__main__":
    unittest.main()
