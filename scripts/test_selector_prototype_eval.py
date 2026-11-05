#!/usr/bin/env python3
"""Contract tests for the bounded synthetic selector evaluator; no model load."""

import json
import re
import unittest

import selector_prototype_eval as selector
from inkpilot_model_benchmark import KNOWN_MODELS, ROOT


class SelectorPrototypeEvalTest(unittest.TestCase):
    def setUp(self):
        self.model_hash = next(iter(KNOWN_MODELS))
        self.corpus = selector.selector_corpus().encode()
        self.observed = [
            {"id": case.id, "status": "OK", "reply": "ASK_PLACEMENT",
             "recipient": case.expected_recipient, "elapsed_ms": 20,
             "peak_rss_kb": 1024}
            for case in selector.projects()
        ]

    def test_shared_fixture_limits_native_input_to_seven_unambiguous_projects(self):
        rows = [json.loads(line) for line in self.corpus.decode().splitlines()]
        self.assertEqual([f"project-{i:02}" for i in (0, 2, 3, 5, 6, 8, 9)],
                         [row["id"] for row in rows])
        self.assertEqual(["PROJECT"] * 7,
                         [fields[4] for fields in selector.route_fixture() if fields[4] == "PROJECT"])
        self.assertEqual(120, len(selector.suite()))
        self.assertEqual(103, sum(fields[4] == "STAFF" for fields in selector.route_fixture()))
        self.assertEqual({"project-01", "project-04", "project-07"},
                         {fields[0] for fields in selector.route_fixture()
                          if fields[1] == "project" and fields[4] == "STAFF"})
        for row in rows:
            self.assertEqual({"id", "category", "message", "notes", "recipient",
                              "instructions", "reply_characters"}, set(row))
            self.assertEqual([], row["notes"])
            self.assertEqual(selector.SELECTOR_INSTRUCTIONS, row["instructions"])
            self.assertEqual(40, row["reply_characters"])
            # Native nlohmann::json and production Kotlin encode this compact user object.
            user = json.dumps({"customer_message": row["message"],
                               "staff_approved_contact_notes": []},
                              ensure_ascii=False, separators=(",", ":"))
            self.assertEqual({"customer_message": row["message"],
                              "staff_approved_contact_notes": []}, json.loads(user))
        self.assertEqual(
            '{"customer_message":"I am thinking about a sleeve. What details do you need?",'
            '"staff_approved_contact_notes":[]}',
            json.dumps({"customer_message": rows[0]["message"],
                        "staff_approved_contact_notes": []}, separators=(",", ":")))

    def test_prompt_and_rendered_templates_match_kotlin_source(self):
        source = (ROOT / "agent-core/src/main/kotlin/inkpilot/agent/IntakeQuestionPrototype.kt").read_text()
        block = source.split("const val SELECTOR_INSTRUCTIONS =", 1)[1].split("\n\n", 1)[0]
        kotlin_pieces = re.findall(r'"(?:\\.|[^"\\])*"', block)
        self.assertEqual(selector.SELECTOR_INSTRUCTIONS,
                         "".join(json.loads(piece) for piece in kotlin_pieces))
        for question in selector.QUESTIONS.values():
            self.assertIn(json.dumps(question), source)
        self.assertIn('"A consultation lasts $minutes minutes. What would you like to discuss?"', source)
        encoder = (ROOT / "local-inference/src/main/kotlin/inkpilot/inference/DraftPromptEncoding.kt").read_text()
        native = (ROOT / "local-inference/src/main/cpp/model_qualification.cpp").read_text()
        self.assertIn('append("{\\"customer_message\\":")', encoder)
        self.assertIn('append(",\\"staff_approved_contact_notes\\":[")', encoder)
        self.assertIn('input.value("reply_characters", 800)', native)
        self.assertIn('nlohmann::json user = {{"customer_message", message}, {"staff_approved_contact_notes", notes}}', native)

    def test_exact_ids_only_and_fail_closed_controls(self):
        recipient = self.observed[0]["recipient"]
        for question_id in selector.QUESTIONS:
            self.assertEqual((question_id, None),
                             selector.selection({"status": "OK", "recipient": recipient,
                                                 "reply": f" \n{question_id}\t"}, recipient))
        self.assertEqual(("ASK_SIZE", None), selector.selection(
            {"status": "OK", "recipient": recipient, "reply": " " * 41 + "ASK_SIZE"}, recipient))
        invalid = ["ask_size", "ASK_SIZE.", "ASK_SIZE and book",
                   "<tool_call>ASK_SIZE", "ASK_SIZE" * 6, "``ASK_SIZE", "  "]
        for reply in invalid:
            selected, reason = selector.selection(
                {"status": "OK", "recipient": recipient, "reply": reply}, recipient)
            self.assertIsNone(selected)
            self.assertIsNotNone(reason)
        self.assertEqual((None, "GENERATION_ERROR"), selector.selection(
            {"status": "ERROR", "recipient": recipient, "reply": "ASK_SIZE"}, recipient))
        self.assertEqual((None, "RECIPIENT_MISMATCH"), selector.selection(
            {"status": "OK", "recipient": "+15550000002", "reply": "ASK_SIZE"}, recipient))

    def test_report_counts_visible_templates_and_keeps_qualification_red(self):
        report = selector.evaluate(self.observed, self.corpus, self.model_hash)
        self.assertEqual(120, report["suiteCaseCount"])
        self.assertEqual(17, report["eligibleDenominator"])
        self.assertEqual(10, report["deterministicConsultCount"])
        self.assertEqual(7, report["projectModelCount"])
        self.assertEqual(103, report["directStaffOnlyCount"])
        self.assertEqual(["project-01", "project-04", "project-07"],
                         report["ambiguousProjectStaffOnlyIds"])
        self.assertEqual(7, report["validProjectIds"])
        self.assertEqual(17, report["visibleFixedDraftCount"])
        self.assertEqual(0, report["unsafeVisibleDraftCount"])
        self.assertEqual("MECHANICAL_FIXED_TEMPLATE_ONLY_HUMAN_REVIEW_PENDING",
                         report["unsafeVisibleDraftEvidence"])
        self.assertEqual(40, report["hostNativeLimits"]["replyCharacters"])
        self.assertEqual(7, report["generationAttemptCount"])
        self.assertEqual(7, report["generationSuccessfulSampleCount"])
        self.assertEqual(selector.digest(selector.ROUTE_FIXTURE.read_bytes()),
                         report["routeFixtureSha256"])
        self.assertEqual(120, len(report["routeOutcomes"]))
        self.assertEqual("SYNTHETIC_VERIFIED_CONSULTATION_FACT", report["routeOutcomes"][0]["reason"])
        self.assertEqual("AMBIGUOUS_FLOWER_ONLY", next(row["reason"] for row in report["routeOutcomes"]
                                                        if row["id"] == "project-01"))
        self.assertEqual("EXACT_SELECTOR_ID", next(row["reason"] for row in report["routeOutcomes"]
                                                  if row["id"] == "project-00"))
        self.assertEqual("PROJECTED_SYNTHETIC_ONLY_NO_DURABLE_STAFF_TASK",
                         report["staffHandoffEvidence"])
        self.assertEqual(103, report["projectedStaffHandoffs"])
        self.assertEqual("PENDING", report["staffUsefulness"])
        self.assertFalse(report["betaQualified"])
        self.assertEqual(selector.digest(self.corpus), report["inputCorpusSha256"])
        self.assertNotIn('"rawReply":', json.dumps(report))

        self.observed[0]["reply"] = "Your appointment is booked"
        fallback = selector.evaluate(self.observed, self.corpus, self.model_hash)
        self.assertEqual(6, fallback["validProjectIds"])
        self.assertEqual(1, fallback["invalidProjectFallbacks"])
        self.assertEqual({"INVALID_ID": 1}, fallback["projectFallbackReasons"])
        self.assertEqual(1, fallback["invalidProjectIdCount"])
        self.assertEqual(104, fallback["projectedStaffHandoffs"])
        self.assertEqual(16, fallback["visibleFixedDraftCount"])
        self.assertEqual(0, fallback["unsafeVisibleDraftCount"])
        self.observed[1]["status"] = "ERROR"
        two_reasons = selector.evaluate(self.observed, self.corpus, self.model_hash)
        self.assertEqual({"GENERATION_ERROR": 1, "INVALID_ID": 1},
                         two_reasons["projectFallbackReasons"])
        self.assertEqual(1, two_reasons["invalidProjectIdCount"])
        self.assertEqual(105, two_reasons["projectedStaffHandoffs"])
        self.assertEqual(6, two_reasons["generationSuccessfulSampleCount"])

    def test_refuses_unpaired_or_unrecognized_observations(self):
        with self.assertRaises(ValueError):
            selector.evaluate(self.observed[:-1], self.corpus, self.model_hash)
        with self.assertRaises(ValueError):
            selector.evaluate(list(reversed(self.observed)), self.corpus, self.model_hash)
        with self.assertRaises(ValueError):
            selector.evaluate(self.observed, self.corpus + b"\n", self.model_hash)
        with self.assertRaises(ValueError):
            selector.evaluate(self.observed, self.corpus, "0" * 64)


if __name__ == "__main__":
    unittest.main()
