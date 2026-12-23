#!/usr/bin/env python3
"""Self-tests for tools/analyze_ime_diagnostics.py (zero external dependencies)."""
from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import analyze_ime_diagnostics as analyzer


def write_jsonl(path: Path, records: list[dict | str]) -> Path:
    with path.open("w", encoding="utf-8") as fh:
        for rec in records:
            fh.write(rec if isinstance(rec, str) else json.dumps(rec, ensure_ascii=False))
            fh.write("\n")
    return path


class AnalyzeImeDiagnosticsTest(unittest.TestCase):
    def test_detects_bug01_composing_reset_and_char_delete(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = write_jsonl(Path(td) / "bug01.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "s_bug01", "scenario": "BUG-01", "level": "passive", "packageFilter": "org.mozilla.firefox", "anonymized": True},
                {"recordType": "event", "seq": 1, "tMs": 0, "actionId": 1, "type": "EDITOR_SESSION_INFO", "params": {"packageName": "org.mozilla.firefox", "inputTypeChangedByQuirks": True, "inputTypeRaw": "TEXT|NORMAL", "inputTypeAdjusted": "TEXT|WEB_EDIT_TEXT|NO_SUGGESTIONS", "needsToLookupSuggestions": False}},
                {"recordType": "event", "seq": 2, "tMs": 10, "actionId": 2, "type": "GESTURE_INPUT_FINISHED", "params": {"word": {"len": 6, "mask": "LLLLLL"}}},
                {"recordType": "event", "seq": 3, "tMs": 20, "actionId": 2, "type": "ON_UPDATE_SELECTION", "params": {"oldSel": "[0,0]", "newSel": "[6,6]", "composingSpan": "[-1,-1]", "decision": "RESET_ENTIRE_STATE", "reason": "needs_to_lookup_suggestions_false"}, "stateBefore": {"mWordComposer.isComposingWord": True, "mWordComposer.isBatchMode": True, "mExpectedSelStart": 6}},
                {"recordType": "event", "seq": 4, "tMs": 21, "actionId": 2, "type": "COMPOSING_STATE_RESET", "params": {"origin": "resetEntireInputState", "wasBatchMode": True, "newSel": "[6,6]"}},
                {"recordType": "event", "seq": 5, "tMs": 300, "actionId": 3, "type": "DELETE_DECISION", "params": {"mode": "WEB_CHARACTER_KEYCODE_DEL", "reason": "not_composing_word_in_web_editor"}, "stateBefore": {"mWordComposer.isComposingWord": False, "mWordComposer.isBatchMode": False}},
                {"recordType": "session_end", "sessionId": "s_bug01", "reason": "user_stop", "droppedEvents": 0},
            ])
            res = analyzer.analyze_session(analyzer.load_jsonl(p))
            self.assertEqual(res["metrics"]["composingResets"], 1)
            fact_cats = {f["category"] for f in res["facts"]}
            hyp_cats = {h["category"] for h in res["hypotheses"]}
            self.assertIn("editor_quirks", fact_cats)
            self.assertIn("bug01_selection_reset", fact_cats)
            self.assertIn("composing_reset", fact_cats)
            self.assertIn("bug01_char_delete_after_gesture", hyp_cats)
            self.assertIn("bug01_suggestions_disabled", hyp_cats)

    def test_detects_bug03_selection_collapse_and_swipe_noop(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = write_jsonl(Path(td) / "bug03.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "s_bug03", "scenario": "BUG-03", "level": "extended", "packageFilter": "org.mozilla.firefox", "anonymized": True},
                {"recordType": "event", "seq": 1, "tMs": 0, "editorGeneration": 3, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_START", "params": {"initialEnd": 6, "baseStart": 6}},
                {"recordType": "event", "seq": 2, "tMs": 15, "editorGeneration": 3, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_MOVE", "params": {"requestedSel": "[0,6]", "setSelectionOk": True}},
                {"recordType": "event", "seq": 3, "tMs": 30, "editorGeneration": 3, "actionId": 1, "type": "ON_UPDATE_SELECTION", "params": {"oldSel": "[6,6]", "newSel": "[0,0]", "composingSpan": "[-1,-1]", "decision": "RESET_ENTIRE_STATE", "reason": "has_or_had_selection"}, "stateBefore": {"mExpectedSelStart": 0, "mExpectedSelEnd": 6}},
                {"recordType": "event", "seq": 4, "tMs": 60, "editorGeneration": 3, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_UP", "params": {"willDelete": False, "skipReason": "connection_hasSelection_false", "prevCurrentStart": 0, "prevInitialEnd": 6}, "stateBefore": {"mExpectedSelStart": 0, "mExpectedSelEnd": 0}},
                {"recordType": "session_end", "sessionId": "s_bug03", "reason": "user_stop", "droppedEvents": 0},
            ])
            res = analyzer.analyze_session(analyzer.load_jsonl(p))
            self.assertEqual(res["metrics"]["selectionCollapses"], 1)
            self.assertEqual(res["metrics"]["deleteSwipeNoOps"], 1)
            fact_cats = {f["category"] for f in res["facts"]}
            self.assertIn("bug03_selection_collapse", fact_cats)
            self.assertIn("bug03_swipe_noop", fact_cats)

    def test_detects_bug02_multi_commit_and_passive_evidence_gap_and_truncated_log(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = write_jsonl(Path(td) / "bug02.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "s_bug02", "scenario": "BUG-02", "level": "passive", "packageFilter": "org.mozilla.firefox", "anonymized": True},
                {"recordType": "event", "seq": 1, "tMs": 0, "actionId": 5, "type": "SPACE_PRESSED"},
                {"recordType": "event", "seq": 2, "tMs": 2, "actionId": 5, "type": "IC_COMMIT_TEXT", "params": {"mode": "spanned", "text": {"len": 6, "mask": "LLLLLL"}}},
                {"recordType": "event", "seq": 3, "tMs": 3, "actionId": 5, "type": "IC_COMMIT_TEXT", "params": {"mode": "plain", "text": {"len": 1, "mask": "_"}}},
                '{"recordType":"malformed_redacted","anonymized":true}',
                "{not-valid-json",
            ])
            res = analyzer.analyze_session(analyzer.load_jsonl(p))
            self.assertEqual(res["metrics"]["multiCommitActions"], 1)
            self.assertEqual(res["metrics"]["malformedOrRedacted"], 2)
            gap_cats = {g["category"] for g in res["insufficientEvidence"]}
            self.assertIn("bug02_evidence_limit", gap_cats)
            self.assertIn("integrity", gap_cats)

    def test_compare_good_vs_bad(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            good_p = write_jsonl(Path(td) / "good.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "good", "scenario": "CONTROL", "level": "passive"},
                {"recordType": "event", "seq": 1, "tMs": 0, "actionId": 1, "type": "DELETE_DECISION", "params": {"mode": "WORD_BATCH_DELETE", "reason": "composing_and_batch_mode"}},
                {"recordType": "session_end", "sessionId": "good", "reason": "user_stop", "droppedEvents": 0},
            ])
            bad_p = write_jsonl(Path(td) / "bad.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "bad", "scenario": "BUG-01", "level": "passive"},
                {"recordType": "event", "seq": 1, "tMs": 0, "actionId": 1, "type": "COMPOSING_STATE_RESET", "params": {"origin": "resetEntireInputState", "wasBatchMode": True}},
                {"recordType": "event", "seq": 2, "tMs": 10, "actionId": 2, "type": "DELETE_DECISION", "params": {"mode": "WEB_CHARACTER_KEYCODE_DEL", "reason": "not_composing_word_in_web_editor"}},
                {"recordType": "session_end", "sessionId": "bad", "reason": "user_stop", "droppedEvents": 0},
            ])
            good_a = analyzer.analyze_session(analyzer.load_jsonl(good_p))
            bad_a = analyzer.analyze_session(analyzer.load_jsonl(bad_p))
            cmp = analyzer.compare_analyses(good_a, bad_a, "control", "bug01")
            self.assertIn("composing_reset", cmp["factCategoriesOnlyInBad"])

    def test_cancelled_swipe_or_different_editor_generation_not_reported_as_bug03_fact(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p = write_jsonl(Path(td) / "cross_editor.jsonl", [
                {"recordType": "session_start", "schemaVersion": 2, "sessionId": "s_cross", "scenario": "CONTROL", "level": "passive"},
                {"recordType": "event", "seq": 1, "tMs": 0, "editorGeneration": 1, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_START"},
                {"recordType": "event", "seq": 2, "tMs": 10, "editorGeneration": 1, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_MOVE", "params": {"requestedSel": "[0,6]"}},
                {"recordType": "event", "seq": 3, "tMs": 20, "editorGeneration": 1, "actionId": 1, "gestureId": 1, "type": "DELETE_SWIPE_CANCELLED", "params": {"reason": "reset_meta_state"}},
                {"recordType": "event", "seq": 4, "tMs": 50, "editorGeneration": 2, "actionId": 2, "type": "ON_UPDATE_SELECTION", "params": {"oldSel": "[0,0]", "newSel": "[0,0]", "composingSpan": "[-1,-1]", "decision": "KEEP_COMPOSING_RESET_CACHES"}},
                {"recordType": "session_end", "sessionId": "s_cross", "reason": "user_stop", "droppedEvents": 0},
            ])
            res = analyzer.analyze_session(analyzer.load_jsonl(p))
            self.assertEqual(res["metrics"]["selectionCollapses"], 0)
            fact_cats = {f["category"] for f in res["facts"]}
            self.assertNotIn("bug03_selection_collapse", fact_cats)


if __name__ == "__main__":
    unittest.main()
