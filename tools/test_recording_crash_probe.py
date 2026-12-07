import json
import unittest

from recording_crash_probe import report_from_output, validate_target


class RecordingCrashProbeTest(unittest.TestCase):
    def test_only_owned_emulator_is_eligible(self):
        validate_target("emulator-5580", "1\n", "hellfire_fixture_api35\nOK\n")
        for target in [("physical123", "1", "hellfire_fixture_api35"),
                       ("emulator-5580", "0", "hellfire_fixture_api35"),
                       ("emulator-5580", "1", "personal_phone")]:
            with self.assertRaises(ValueError):
                validate_target(*target)

    def test_pass_needs_authenticated_chunk_and_real_fgs_evidence(self):
        result = {"status": "PASS", "actual_microphone_fgs": True, "first_authenticated_chunk_preserved": True,
                  "authenticated_bytes_retained": 65536, "physical_device_tested": False}
        output = "INSTRUMENTATION_RESULT: recording_crash_report=" + json.dumps(result)
        self.assertEqual("PASS", report_from_output(output)["status"])
        result["authenticated_bytes_retained"] = 0
        with self.assertRaises(ValueError):
            report_from_output("INSTRUMENTATION_RESULT: recording_crash_report=" + json.dumps(result))

    def test_missing_completion_and_timeout_never_become_success(self):
        with self.assertRaises(ValueError):
            report_from_output("INSTRUMENTATION_STATUS: recording_crash_state=READY")
        self.assertEqual("BLOCKED", report_from_output('INSTRUMENTATION_RESULT: recording_crash_report={"status":"BLOCKED"}')["status"])


if __name__ == "__main__":
    unittest.main()
