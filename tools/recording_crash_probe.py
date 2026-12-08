#!/usr/bin/env python3
"""Interrupt real visible AAC recording only in the owned fixture emulator, then verify authenticated recovery."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time


PACKAGE = "com.hellfire.ass.emulator"
AVD = "hellfire_fixture_api35"
RUNNER = f"{PACKAGE}.test/com.hellfire.ass.PredeviceRunner"
PERMISSIONS = ("android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS")


def validate_target(serial, qemu, avd):
    if not re.fullmatch(r"emulator-\d+", serial) or qemu.strip() != "1" or (avd.splitlines() or [""])[0].strip() != AVD:
        raise ValueError("Recording crash checks are restricted to the owned hellfire_fixture_api35 emulator")


def report_from_output(text):
    matches = re.findall(r"^INSTRUMENTATION_RESULT: recording_crash_report=(.+)$", text, re.M)
    if not matches:
        raise ValueError("Instrumentation did not return a recording recovery report")
    report = json.loads(matches[-1])
    if not isinstance(report, dict):
        raise ValueError("The recording probe report must be an object")
    retained = report.get("authenticated_bytes_retained")
    if report.get("status") == "PASS" and not (
        report.get("actual_microphone_fgs") is True and report.get("first_authenticated_chunk_preserved") is True
        and isinstance(retained, int) and not isinstance(retained, bool) and retained >= 65536 and report.get("physical_device_tested") is False
    ):
        raise ValueError("A pass requires real fixture recording and an authenticated recovered chunk")
    if report.get("status") not in {"PASS", "BLOCKED", "FAIL"}:
        raise ValueError("Unknown recording probe result")
    return report


def run(serial, adb, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    report = {"status": "BLOCKED", "evidence_class": "emulator_attempt", "physical_device_tested": False}
    changed = []
    setup = None

    def call(*args, check=True, timeout=30):
        return subprocess.run([str(adb), "-s", serial, *args], check=check, capture_output=True, text=True, timeout=timeout)

    def kill_target():
        pid = call("shell", "pidof", "-s", PACKAGE, check=False).stdout.strip()
        if re.fullmatch(r"\d+", pid):
            call("shell", "run-as", PACKAGE, "kill", "-9", pid)

    try:
        # The serial is checked before any device command, including read-only inventory.
        if not re.fullmatch(r"emulator-\d+", serial):
            raise ValueError("A fixture emulator serial is required")
        validate_target(serial, call("shell", "getprop", "ro.kernel.qemu").stdout,
                        call("emu", "avd", "name").stdout)
        call("shell", "run-as", PACKAGE, "pwd")
        details = call("shell", "dumpsys", "package", PACKAGE).stdout
        for permission in PERMISSIONS:
            if not re.search(re.escape(permission) + r":[^\n]*granted=true", details):
                call("shell", "pm", "grant", PACKAGE, permission)
                changed.append(permission)
        setup_log = output.with_suffix(".setup.log")
        with setup_log.open("w") as log:
            setup = subprocess.Popen([str(adb), "-s", serial, "shell", "am", "instrument", "-r", "-w",
                "-e", "recording_crash_phase", "setup", RUNNER], stdout=log, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 150
            ready = False
            while time.monotonic() < deadline:
                text = setup_log.read_text()
                if re.search(r"^INSTRUMENTATION_STATUS: recording_crash_state=READY\s*$", text, re.M):
                    ready = True
                    break
                if setup.poll() is not None:
                    break
                time.sleep(0.5)
            if not ready:
                if setup.poll() is not None:
                    report = report_from_output(setup_log.read_text())
                else:
                    report["reason"] = "No authenticated AAC chunk became ready before the setup deadline"
            else:
                kill_target()
                setup.wait(timeout=20)  # An interrupted instrumentation process is expected in setup only.
                recovered = call("shell", "am", "instrument", "-r", "-w", "-e", "recording_crash_phase", "recover", RUNNER,
                                 check=False, timeout=90)
                output.with_suffix(".recover.log").write_text(recovered.stdout + recovered.stderr)
                report = report_from_output(recovered.stdout)
                report["process_killed_by_fixture_harness"] = True
                report["permission_evidence"] = "ADB test grants on the owned fixture AVD; not owner/OEM grants"
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        report["reason"] = str(error)[:500]
    finally:
        if setup is not None and setup.poll() is None:
            try:
                kill_target()
            except (OSError, subprocess.SubprocessError):
                pass
            setup.terminate()
            try:
                setup.wait(timeout=10)
            except subprocess.TimeoutExpired:
                setup.kill()
        for permission in changed:
            try:
                call("shell", "pm", "revoke", PACKAGE, permission, check=False)
            except (OSError, subprocess.SubprocessError):
                pass
        output.write_text(json.dumps(report, indent=2) + "\n")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--adb", type=Path, default=Path(os.getenv("ANDROID_HOME", "/home/dev/android-sdk")) / "platform-tools/adb")
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1] / "android/build/reports/predevice/recording-crash.json")
    args = parser.parse_args()
    report = run(args.serial, args.adb, args.output)
    print(json.dumps(report))
    raise SystemExit(0 if report["status"] == "PASS" else 2)


if __name__ == "__main__":
    main()
