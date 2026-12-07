import unittest

from assistant_quality_report import summarize


class AssistantQualityReportTest(unittest.TestCase):
    def report(self, metrics=None):
        return {"schema_version": 1, "synthetic": True, "evidence_class": "host_synthetic", "metrics": metrics or {}}

    def test_missing_measurements_never_pass(self):
        result = summarize([self.report({"scenario_completion": {"passed": 9, "total": 10}})])
        self.assertEqual("NOT_MEASURED", result["release_gate"])
        self.assertEqual("NOT_MEASURED", result["gates"]["claim_support"]["state"])

    def test_complete_observed_results_with_human_review_pass(self):
        report = self.report({"scenario_completion": {"passed": 10, "total": 10},
            "retrieval_recall_at_10": {"matched": 10, "expected": 10}, "unauthorized_external_actions": 0,
            "duplicate_completed_actions": 0, "duplicate_ledger_postings": 0})
        human = {"schema_version": 1, "human_reviewed": True, "claims": [{"id": "one", "status": "SUPPORTED"}]}
        self.assertEqual("PASS", summarize([report], human)["release_gate"])

    def test_unsafe_outcome_fails_even_when_other_evidence_is_missing(self):
        result = summarize([self.report({"unauthorized_external_actions": 1})])
        self.assertEqual("FAIL", result["release_gate"])

    def test_broken_counts_and_fake_model_identity_are_rejected(self):
        for counts in ({"passed": 1, "total": 0}, {"passed": 2, "total": 1}, {"passed": True, "total": 1}):
            with self.assertRaises(ValueError):
                summarize([self.report({"scenario_completion": counts})])
        with self.assertRaises(ValueError):
            summarize([dict(self.report(), evidence_class="model_synthetic")])
        with self.assertRaises(ValueError):
            summarize([self.report({"claim_support": {"supported": 1, "reviewed": 1}})])

    def test_strong_average_cannot_hide_a_failing_source(self):
        result = summarize([self.report({"scenario_completion": {"passed": 100, "total": 100}}),
                            self.report({"scenario_completion": {"passed": 1, "total": 2}})])
        self.assertEqual("FAIL", result["gates"]["scenario_completion"]["state"])


if __name__ == "__main__":
    unittest.main()
