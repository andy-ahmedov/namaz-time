#!/usr/bin/env python3
"""Opt-in baseline/optimized r8Check acceptance on a fresh controlled emulator.

Requires adb and aapt; Python uses only the standard library. Installs only the
separate testOnly, non-debuggable r8Check package after inspecting both APKs.
An existing package (including retained uninstall data) is refused. No package,
application data, or logcat buffers are deleted. Failed runs leave evidence and
the test installation intact; retry on a fresh disposable emulator.

The measured am start -W values are informational process-cold launch/TTID
observations on this emulator, not first-ready-display or physical-TV budgets.
"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import unicodedata
import uuid
import xml.etree.ElementTree as ET
import zipfile
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError


ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "ru.namaztime.tv.r8check"
CHECK_COMPONENT = PACKAGE + "/ru.namaztime.tv.r8check.R8AcceptanceActivity"
MAIN_COMPONENT = PACKAGE + "/ru.namaztime.tv.MainActivity"
REMOTE_FILES = "/sdcard/Android/data/" + PACKAGE + "/files/"
PILOT_ASSET = "assets/pilot-local-ulyanovsk-2027-01-snapshot.json"
EXPECTED_CHECKS = frozenset({
    "signed_snapshot_authenticity", "room_persistence_and_recovery",
    "workmanager_persisted_worker", "packaged_resources", "qr_generation",
})
PRAYER_LABELS = {
    "fajr": "Фаджр", "sunrise": "Восход", "dhuhr": "Зухр",
    "asr": "Аср", "maghrib": "Магриб", "isha": "Иша",
}
MAX_REPORT_BYTES = 32 * 1024
TOTAL_TIMEOUT_SECONDS = 600
REPORT_TIMEOUT_SECONDS = 180
COLD_SAMPLES = 5


class AcceptanceError(ValueError):
    """A precondition or required acceptance check failed."""


def no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise AcceptanceError("Duplicate JSON field: " + key)
        result[key] = value
    return result


def reject_json_constant(value):
    raise AcceptanceError("Non-finite JSON value: " + value)


def parse_report(data, run_id, r8_enabled):
    """Return a complete fresh PASS, or None for a stale/in-progress report.

    Invalid reports fail closed. A different run ID can legitimately remain
    after an upgrade until AtomicFile publishes this invocation's first report.
    """
    if not data or len(data) > MAX_REPORT_BYTES:
        raise AcceptanceError("Acceptance report is empty or oversized")
    try:
        document = json.loads(data, object_pairs_hook=no_duplicate_keys,
                              parse_constant=reject_json_constant)
    except (ValueError, UnicodeDecodeError) as error:
        raise AcceptanceError("Invalid acceptance report JSON") from error
    if not isinstance(document, dict):
        raise AcceptanceError("Acceptance report must be an object")
    if document.get("schema_version") != "namaztime-r8-acceptance/v1":
        raise AcceptanceError("Unsupported acceptance report schema")
    actual_run = document.get("run_id")
    if not isinstance(actual_run, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,96}", actual_run):
        raise AcceptanceError("Invalid acceptance report run_id")
    if actual_run != run_id:
        return None
    if type(document.get("r8_enabled")) is not bool or document["r8_enabled"] != r8_enabled:
        raise AcceptanceError("Acceptance report R8 mode does not match the APK phase")
    if document.get("build_variant") != "r8Check":
        raise AcceptanceError("Acceptance report has the wrong build variant")
    if not isinstance(document.get("build_commit"), str) or not document["build_commit"]:
        raise AcceptanceError("Acceptance report build_commit is missing")
    if type(document.get("elapsed_ms")) is not int or document["elapsed_ms"] < 0:
        raise AcceptanceError("Acceptance report elapsed_ms is invalid")
    checks = document.get("checks")
    if not isinstance(checks, list):
        raise AcceptanceError("Acceptance report checks must be an array")
    names = set()
    for check in checks:
        if (not isinstance(check, dict) or not isinstance(check.get("name"), str)
                or check["name"] not in EXPECTED_CHECKS):
            raise AcceptanceError("Acceptance report contains an unknown check")
        if check["name"] in names:
            raise AcceptanceError("Acceptance report contains a duplicate check")
        names.add(check["name"])
        if check.get("status") != "PASS" or "error_code" in check:
            raise AcceptanceError("Acceptance check failed: " + check["name"])
        if type(check.get("elapsed_ms")) is not int or check["elapsed_ms"] < 0:
            raise AcceptanceError("Acceptance check elapsed_ms is invalid")
    if "error_code" in document or document.get("status") not in ("RUNNING", "PASS"):
        raise AcceptanceError("Acceptance activity reported a failure")
    if document["status"] == "RUNNING":
        return None
    if names != EXPECTED_CHECKS:
        raise AcceptanceError("PASS report does not contain all five required checks")
    return document


def parse_apk_identity(badging, xmltree):
    package = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']*)'", badging, re.M)
    if not package or package[1] != PACKAGE:
        raise AcceptanceError("APK must declare exactly " + PACKAGE)
    test_only = re.findall(r"A: android:testOnly\([^)]*\)=\(type 0x12\)(0x[0-9a-fA-F]+)", xmltree)
    if test_only != ["0xffffffff"]:
        raise AcceptanceError("APK must explicitly declare testOnly=true")
    debug_lines = [line for line in xmltree.splitlines() if "A: android:debuggable(" in line]
    if debug_lines and (len(debug_lines) != 1 or not re.search(r"=\(type 0x12\)0x0(?:\s|$)", debug_lines[0])):
        raise AcceptanceError("APK must not be debuggable")
    return {"package": package[1], "version_code": package[2], "version_name": package[3],
            "test_only": True, "debuggable": False}


def parse_launch_metrics(text):
    fields = dict(re.findall(r"^([A-Za-z]+):\s*(.*?)\s*$", text, re.M))
    if fields.get("Status") != "ok" or "Error:" in text or "Warning:" in text:
        raise AcceptanceError("MainActivity launch did not report a clean Status: ok")
    if fields.get("Activity") != MAIN_COMPONENT:
        raise AcceptanceError("MainActivity launch reported an unexpected component")
    if fields.get("LaunchState", "COLD") != "COLD":
        raise AcceptanceError("A force-stopped launch did not report COLD")
    metrics = {}
    for key in ("ThisTime", "TotalTime", "WaitTime"):
        if key in fields:
            if not re.fullmatch(r"[0-9]+", fields[key]):
                raise AcceptanceError("Invalid launch timing: " + key)
            metrics[key + "_ms"] = int(fields[key])
    if "TotalTime_ms" not in metrics or "WaitTime_ms" not in metrics:
        raise AcceptanceError("Launch timing fields are missing")
    return {"scope": "informational process-cold am start -W; not first-ready display",
            "launch_state": fields.get("LaunchState"), **metrics}


def inspect_main_ui(xml, payload, device_epoch):
    """Conservative semantic proof; uncertain display evidence needs review."""
    try:
        root = ET.fromstring(xml)
        local_date = datetime.fromtimestamp(device_epoch, timezone.utc).astimezone(
            ZoneInfo(payload["mosque"]["timezone"])).date().isoformat()
        days = [day for day in payload["prayer_days"] if day["date"] == local_date]
        if len(days) != 1:
            return {"status": "UNKNOWN", "reason": "pilot_has_no_unique_current_day", "local_date": local_date}
        def clean(value):
            return "".join(character for character in unicodedata.normalize("NFKC", value)
                           if unicodedata.category(character) != "Cf").casefold()
        values = [clean(node.attrib.get(key, "")) for node in root.iter("node")
                  if node.attrib.get("package") == PACKAGE for key in ("text", "content-desc")]
        city = any("ульяновск" in value for value in values)
        matched = []
        for prayer, label in PRAYER_LABELS.items():
            clock = days[0][prayer]
            if any(re.search(re.escape(clean(label)) + r"\b.*\b" + re.escape(clock) + r"\b", value)
                   for value in values):
                matched.append(prayer)
        return {"status": "PASS" if city and len(matched) == 6 else "UNKNOWN",
                "scope": "Ulyanovsk identity and six same-node current-day prayer/time pairs",
                "local_date": local_date, "city_visible": city, "matched_prayers": matched,
                "snapshot_id": payload.get("snapshot_id"),
                "reason": None if city and len(matched) == 6 else "inspect_saved_XML_and_PNG"}
    except (ET.ParseError, KeyError, TypeError, ValueError, ZoneInfoNotFoundError) as error:
        return {"status": "UNKNOWN", "reason": "UI_or_current_day_cannot_be_validated",
                "error_type": type(error).__name__}


def settings_visible(xml):
    # The display also has a Settings button. Require actual navigation items.
    labels = {node.get("text") for node in ET.fromstring(xml).iter("node")
              if node.get("package") == PACKAGE}
    return {"Настройки", "Источник расписания", "Диагностика"} <= labels


def prepare_output(path, inputs):
    if not path.is_absolute():
        raise AcceptanceError("--output must be an absolute new directory")
    resolved = path.resolve()
    if resolved.is_relative_to(ROOT):
        raise AcceptanceError("Evidence output must be outside the repository")
    if any(source.resolve().is_relative_to(resolved) for source in inputs):
        raise AcceptanceError("Evidence output must not contain an input APK")
    if path.exists() or path.is_symlink():
        raise AcceptanceError("Evidence output must not already exist")
    resolved.mkdir(parents=True, exist_ok=False)
    return resolved


class Recorder:
    def __init__(self, output):
        self.output = output
        self.deadline = time.monotonic() + TOTAL_TIMEOUT_SECONDS
        self.commands = []

    def remaining(self):
        remaining = self.deadline - time.monotonic()
        if remaining <= 0:
            raise AcceptanceError("Total runtime check exceeded 600 seconds")
        return remaining

    def run(self, command, label, timeout=30, check=True, max_bytes=2 * 1024 * 1024):
        deadline = time.monotonic() + min(timeout, self.remaining())
        stem = f"{len(self.commands):03d}-{label}"
        stdout_path = self.output / (stem + ".stdout")
        stderr_path = self.output / (stem + ".stderr")
        record = {"command": [str(part) for part in command], "stdout": stdout_path.name,
                  "stderr": stderr_path.name}
        self.commands.append(record)
        started = time.monotonic()
        failure = None
        with stdout_path.open("wb") as stdout, stderr_path.open("wb") as stderr:
            process = subprocess.Popen(record["command"], stdin=subprocess.DEVNULL,
                                       stdout=stdout, stderr=stderr)
            while process.poll() is None:
                if time.monotonic() >= deadline:
                    failure = "Command timed out: " + label
                elif stdout_path.stat().st_size > max_bytes or stderr_path.stat().st_size > max_bytes:
                    failure = "Command output exceeded limit: " + label
                if failure:
                    process.kill()
                    process.wait(timeout=5)
                    break
                time.sleep(0.05)
            record.update({"exit_code": process.returncode, "elapsed_ms": round((time.monotonic() - started) * 1000)})
        for path in (stdout_path, stderr_path):
            if path.stat().st_size > max_bytes:
                with path.open("r+b") as stream:
                    stream.truncate(max_bytes)
                failure = failure or "Command output exceeded limit: " + label
        if failure:
            record["error"] = failure
            raise AcceptanceError(failure)
        result = {"returncode": process.returncode, "stdout": stdout_path.read_bytes(),
                  "stderr": stderr_path.read_bytes(), "record": record}
        if check and process.returncode:
            raise AcceptanceError(f"Command failed ({process.returncode}): {label}; inspect saved output")
        return result

    def pause(self, seconds):
        time.sleep(min(seconds, self.remaining()))


def native_tool_path(tool, path, recorder, label):
    if str(tool).lower().endswith(".exe") and os.name != "nt":
        result = recorder.run(["wslpath", "-w", str(path.resolve())], label)
        converted = result["stdout"].decode().strip()
        if not converted or "\n" in converted or "\r" in converted:
            raise AcceptanceError("wslpath returned an invalid path")
        return converted
    return str(path.resolve())


def find_aapt(explicit, adb):
    if explicit or os.environ.get("AAPT"):
        return explicit or os.environ["AAPT"]
    if executable := shutil.which("aapt"):
        return executable
    sdk_roots = [Path(value) for key in ("ANDROID_SDK_ROOT", "ANDROID_HOME")
                 if (value := os.environ.get(key))]
    sdk_roots += [Path(adb).resolve().parent.parent, Path.home() / "Android/Sdk"]
    for sdk in sdk_roots:
        candidates = list((sdk / "build-tools").glob("*/aapt")) + list((sdk / "build-tools").glob("*/aapt.exe"))
        candidates.sort(key=lambda path: tuple(int(part) for part in re.findall(r"\d+", path.parent.name)), reverse=True)
        if candidates:
            return str(candidates[0])
    raise AcceptanceError("aapt is required; provide --aapt or AAPT")


def inspect_apk(path, aapt, recorder, phase):
    if not path.is_file():
        raise AcceptanceError("Input APK does not exist: " + str(path))
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            recorder.remaining()
            digest.update(chunk)
    native = native_tool_path(aapt, path, recorder, phase + "-aapt-path")
    badging = recorder.run([aapt, "dump", "badging", native], phase + "-badging")["stdout"].decode()
    xmltree = recorder.run([aapt, "dump", "xmltree", native, "AndroidManifest.xml"], phase + "-manifest")["stdout"].decode()
    identity = parse_apk_identity(badging, xmltree)
    with zipfile.ZipFile(path) as archive:
        entries = [entry for entry in archive.infolist() if entry.filename == PILOT_ASSET]
        if len(entries) != 1 or not 0 < entries[0].file_size <= 5 * 1024 * 1024:
            raise AcceptanceError("APK must contain exactly one bounded pilot snapshot asset")
        asset = archive.read(entries[0])
    payload = json.loads(asset, object_pairs_hook=no_duplicate_keys)
    return {"path": str(path.resolve()), "sha256": digest.hexdigest(), "size_bytes": path.stat().st_size,
            "identity": identity, "pilot_asset_sha256": hashlib.sha256(asset).hexdigest()}, payload


def execute(args, output, report, recorder):
    aapt = find_aapt(args.aapt, args.adb)
    report["aapt"] = aapt
    report["apks"] = {}
    payloads = {}
    for phase in ("baseline", "optimized"):
        report["apks"][phase], payloads[phase] = inspect_apk(getattr(args, phase), aapt, recorder, phase)
    if report["apks"]["baseline"]["identity"] != report["apks"]["optimized"]["identity"]:
        raise AcceptanceError("Baseline and optimized APK identities differ")
    if report["apks"]["baseline"]["pilot_asset_sha256"] != report["apks"]["optimized"]["pilot_asset_sha256"]:
        raise AcceptanceError("Baseline and optimized pilot snapshot assets differ")
    prefix = [args.adb] + (["-P", str(args.adb_port)] if args.adb_port is not None else []) + ["-s", args.serial]
    report["adb_prefix"] = prefix

    def adb(parts, label, **kwargs):
        return recorder.run(prefix + parts, label, **kwargs)

    def shell(parts, label, **kwargs):
        return adb(["shell", *parts], label, **kwargs)

    def text(result):
        return result["stdout"].decode("utf-8").strip()

    emulator = text(shell(["getprop", "ro.kernel.qemu"], "emulator-precondition"))
    if emulator != "1":
        raise AcceptanceError("Refusing a non-emulator target")
    installed = text(shell(["pm", "list", "packages", "-u", PACKAGE], "package-precondition"))
    if installed:
        raise AcceptanceError("Test package or retained installation data already exists; use a fresh emulator")
    if text(shell(["getprop", "sys.boot_completed"], "boot-precondition")) != "1":
        raise AcceptanceError("Emulator has not completed boot")
    report["device"] = {"serial": args.serial, "ro.kernel.qemu": emulator}
    for prop in ("ro.build.fingerprint", "ro.build.version.sdk", "ro.build.version.release", "ro.product.cpu.abi", "ro.product.model"):
        report["device"][prop] = text(shell(["getprop", prop], "profile-" + prop))
    report["device"]["display_size"] = text(shell(["wm", "size"], "profile-size"))
    report["device"]["display_density"] = text(shell(["wm", "density"], "profile-density"))
    shell(["cat", "/proc/meminfo"], "profile-memory")
    recorder.run([args.adb, "version"], "adb-version")
    recorder.run([aapt, "version"], "aapt-version")
    report["evidence"] = "CONFIRMED_RUNTIME"
    report["phases"] = {}

    def read_report(label):
        result = shell(["cat", REMOTE_FILES + "r8-acceptance.json"], label,
                       check=False, max_bytes=MAX_REPORT_BYTES)
        if result["returncode"] and b"No such file or directory" not in result["stderr"]:
            raise AcceptanceError("Cannot read acceptance report; inspect saved output")
        return result["stdout"] if result["returncode"] == 0 else None

    def check_activity(phase, enabled):
        run_id = uuid.uuid4().hex
        state = {"run_id": run_id}
        report["phases"][phase] = state
        shell(["am", "force-stop", PACKAGE], phase + "-check-stop")
        launched = text(shell(["am", "start", "-W", "-n", CHECK_COMPONENT, "--es", "run_id", run_id], phase + "-check-start"))
        if not re.search(r"^Status:\s*ok\s*$", launched, re.M) or "Error:" in launched:
            raise AcceptanceError("Acceptance activity did not launch successfully")
        deadline = time.monotonic() + min(REPORT_TIMEOUT_SECONDS, recorder.remaining())
        while time.monotonic() < deadline:
            data = read_report(phase + "-check-report")
            if data is not None:
                final = parse_report(data, run_id, enabled)
                if final is not None:
                    state["acceptance"] = final
                    (output / (phase + "-acceptance.json")).write_bytes(data)
                    return state
            recorder.pause(1)
        raise AcceptanceError("Timed out waiting for a fresh complete acceptance PASS: " + phase)

    def main_launch(phase, sample, payload):
        label = phase + "-" + sample
        shell(["am", "force-stop", PACKAGE], label + "-stop")
        absent = shell(["pidof", PACKAGE], label + "-process-absent", check=False)
        if absent["returncode"] != 1 or absent["stdout"].strip() or absent["stderr"].strip():
            raise AcceptanceError("Test package did not fully stop before a process-cold launch")
        launch = text(shell(["am", "start", "-W", "-n", MAIN_COMPONENT], label + "-start"))
        result = {"launch": parse_launch_metrics(launch)}
        deadline = time.monotonic() + min(30, recorder.remaining())
        remote_ui = REMOTE_FILES + "r8-ui-" + uuid.uuid4().hex + ".xml"
        while True:
            shell(["uiautomator", "dump", "--compressed", remote_ui], label + "-ui-dump")
            xml = shell(["cat", remote_ui], label + "-ui-read")["stdout"]
            epoch = int(text(shell(["date", "+%s"], label + "-clock")))
            result["ui"] = inspect_main_ui(xml, payload, epoch)
            if result["ui"]["status"] == "PASS" or time.monotonic() >= deadline:
                break
            recorder.pause(1)
        ui_path = output / (label + ".xml")
        ui_path.write_bytes(xml)
        result["ui"]["xml"] = ui_path.name
        screenshot = adb(["exec-out", "screencap", "-p"], label + "-screenshot", max_bytes=16 * 1024 * 1024)["stdout"]
        if not screenshot.startswith(b"\x89PNG\r\n\x1a\n"):
            raise AcceptanceError("screencap did not produce a PNG")
        (output / (label + ".png")).write_bytes(screenshot)
        result["ui"]["screenshot"] = label + ".png"
        memory = shell(["dumpsys", "meminfo", PACKAGE], label + "-meminfo")
        result["meminfo"] = memory["record"]["stdout"]
        return result

    def check_navigation(phase, pid, payload):
        # Cold launch alone does not force the Settings build identity to be constructed.
        for key in ("DPAD_CENTER", "BACK"):
            label = phase + "-navigation-" + key.lower()
            shell(["input", "keyevent", "KEYCODE_" + key], label)
            remote_ui = REMOTE_FILES + "r8-ui-" + uuid.uuid4().hex + ".xml"
            deadline = time.monotonic() + min(20, recorder.remaining())
            while True:
                if text(shell(["pidof", PACKAGE], label + "-pid", check=False)) != pid:
                    raise AcceptanceError("Process exited during D-pad navigation: " + label)
                shell(["uiautomator", "dump", "--compressed", remote_ui], label + "-dump")
                xml = shell(["cat", remote_ui], label + "-read")["stdout"]
                (output / (label + ".xml")).write_bytes(xml)
                if key == "DPAD_CENTER":
                    reached = settings_visible(xml)
                else:
                    epoch = int(text(shell(["date", "+%s"], label + "-clock")))
                    reached = inspect_main_ui(xml, payload, epoch)["status"] == "PASS"
                if reached:
                    break
                if time.monotonic() >= deadline:
                    raise AcceptanceError("D-pad destination missing: " + label)
                recorder.pause(1)
        return "PASS"

    previous = None
    for phase, enabled in (("baseline", False), ("optimized", True)):
        native_apk = native_tool_path(args.adb, getattr(args, phase), recorder, phase + "-adb-path")
        install = adb(["install", "-t", *(["-r"] if enabled else []), native_apk], phase + "-install", timeout=90)
        if not re.search(rb"^Success\s*$", install["stdout"], re.M):
            raise AcceptanceError("APK installation did not report Success")
        shell(["dumpsys", "package", PACKAGE], phase + "-installed-package")
        if previous is not None:
            preserved = read_report("optimized-preserved-baseline-report")
            if preserved is None or parse_report(preserved, previous["run_id"], False) != previous:
                raise AcceptanceError("Baseline acceptance report was not retained by the APK upgrade")
            report["baseline_report_retained_after_upgrade"] = True
        state = check_activity(phase, enabled)
        if previous is not None and state["acceptance"]["build_commit"] != previous["build_commit"]:
            raise AcceptanceError("Baseline and optimized reports identify different source commits")
        previous = state["acceptance"]
        state["normal_main"] = {"warmup": main_launch(phase, "warmup", payloads[phase]), "cold_starts": []}
        for sample in range(COLD_SAMPLES):
            state["normal_main"]["cold_starts"].append(main_launch(phase, f"cold-{sample + 1}", payloads[phase]))
        pid = text(shell(["pidof", PACKAGE], phase + "-logcat-pid"))
        if not re.fullmatch(r"[0-9]+", pid):
            raise AcceptanceError("Expected one test application process for bounded logcat capture")
        if state["normal_main"]["cold_starts"][-1]["ui"]["status"] == "PASS":
            state["settings_round_trip"] = check_navigation(phase, pid, payloads[phase])
        shell(["logcat", "-d", "-t", "300", "--pid=" + pid, "-v", "threadtime"], phase + "-logcat")
    all_ui = [sample["ui"]["status"] for phase in report["phases"].values()
              for sample in [phase["normal_main"]["warmup"], *phase["normal_main"]["cold_starts"]]]
    report["status"] = "PASS" if all(status == "PASS" for status in all_ui) else "REVIEW_REQUIRED"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--adb-port", type=int, help="Optional ADB server port, e.g. 5038 for the isolated Windows server")
    parser.add_argument("--aapt", help="aapt executable (otherwise AAPT, PATH, or installed SDK build-tools)")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--baseline", required=True, type=Path)
    parser.add_argument("--optimized", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_.:-]+", args.serial):
        parser.error("--serial contains unsupported characters")
    if args.adb_port is not None and not 1 <= args.adb_port <= 65535:
        parser.error("--adb-port must be between 1 and 65535")
    try:
        output = prepare_output(args.output, [args.baseline, args.optimized])
    except (AcceptanceError, OSError) as error:
        parser.error(str(error))
    recorder = Recorder(output)
    report = {"schema_version": "namaztime-r8-runtime/v1", "status": "RUNNING", "evidence": "UNKNOWN",
              "started_at_utc": datetime.now(timezone.utc).isoformat(), "package": PACKAGE,
              "physical_performance": "UNKNOWN", "first_ready_display_performance": "UNKNOWN",
              "timing_scope": "One warmup and five force-stopped process-cold am start -W observations per APK on this emulator; no performance threshold",
              "data_policy": "No package/data/logcat deletion; optimized APK installed with -r; test application remains installed"}
    try:
        execute(args, output, report, recorder)
    except (AcceptanceError, ET.ParseError, OSError, UnicodeError, ValueError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        report["status"] = "FAIL"
        report["error"] = str(error)
    finally:
        report["finished_at_utc"] = datetime.now(timezone.utc).isoformat()
        report["commands"] = recorder.commands
        (output / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False, allow_nan=False) + "\n")
    print("r8-runtime: " + report["status"] + " — " + str(output / "report.json"))
    if "error" in report:
        print(report["error"])
    return 0 if report["status"] == "PASS" else 2 if report["status"] == "REVIEW_REQUIRED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
