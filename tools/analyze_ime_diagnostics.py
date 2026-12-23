#!/usr/bin/env python3
"""Standalone zero-dependency analyzer for LeanType IME Diagnostics JSONL logs.

Reads exported JSONL session files (schema v1/v2, raw or anonymized), reconstructs
chronological timelines by action/gesture/editor-generation, detects known anomalies
for BUG-01, BUG-02, and BUG-03, supports comparing good vs bad sessions, and strictly
separates ESTABLISHED FACTS from HYPOTHESES and INSUFFICIENT EVIDENCE.

Usage:
  python3 tools/analyze_ime_diagnostics.py session.jsonl
  python3 tools/analyze_ime_diagnostics.py --compare good.jsonl bad.jsonl
  python3 tools/analyze_ime_diagnostics.py --json session.jsonl
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


SEL_RE = re.compile(r"\[(-?\d+),(-?\d+)\]")


def parse_sel(val: Any) -> Optional[Tuple[int, int]]:
    if not isinstance(val, str):
        return None
    m = SEL_RE.fullmatch(val.strip())
    if not m:
        return None
    return int(m.group(1)), int(m.group(2))


@dataclass
class Finding:
    category: str
    kind: str  # "FACT" | "HYPOTHESIS" | "INSUFFICIENT_EVIDENCE"
    summary: str
    event_seqs: List[int] = field(default_factory=list)
    details: Dict[str, Any] = field(default_factory=dict)


@dataclass
class ParsedSession:
    path: str
    session_start: Optional[Dict[str, Any]]
    session_end: Optional[Dict[str, Any]]
    events: List[Dict[str, Any]]
    malformed_lines: int
    redacted_lines: int


def load_jsonl(path: Path) -> ParsedSession:
    session_start: Optional[Dict[str, Any]] = None
    session_end: Optional[Dict[str, Any]] = None
    events: List[Dict[str, Any]] = []
    malformed = 0
    redacted = 0

    with path.open("r", encoding="utf-8", errors="replace") as fh:
        for raw_line in fh:
            line = raw_line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except json.JSONDecodeError:
                malformed += 1
                continue
            if not isinstance(obj, dict):
                malformed += 1
                continue
            rt = obj.get("recordType")
            if rt == "session_start":
                session_start = obj
            elif rt == "session_end":
                session_end = obj
            elif rt == "event":
                events.append(obj)
            elif rt == "malformed_redacted":
                redacted += 1
            else:
                malformed += 1

    return ParsedSession(
        path=str(path),
        session_start=session_start,
        session_end=session_end,
        events=events,
        malformed_lines=malformed,
        redacted_lines=redacted,
    )


def analyze_session(session: ParsedSession) -> Dict[str, Any]:
    facts: List[Finding] = []
    hypotheses: List[Finding] = []
    gaps: List[Finding] = []

    meta = session.session_start or {}
    end = session.session_end or {}
    events = session.events

    # Integrity / completeness checks
    if session.session_start is None:
        gaps.append(Finding(
            category="integrity",
            kind="INSUFFICIENT_EVIDENCE",
            summary="Missing session_start record; session metadata unavailable.",
        ))
    if session.session_end is None:
        gaps.append(Finding(
            category="integrity",
            kind="INSUFFICIENT_EVIDENCE",
            summary="Missing session_end record (log may be truncated or captured while recording was active).",
        ))
    dropped = int(end.get("droppedEvents", 0) or 0)
    if dropped > 0:
        gaps.append(Finding(
            category="integrity",
            kind="INSUFFICIENT_EVIDENCE",
            summary=f"{dropped} event(s) were dropped due to queue/size limits.",
            details={"droppedEvents": dropped},
        ))
    if session.malformed_lines > 0 or session.redacted_lines > 0:
        gaps.append(Finding(
            category="integrity",
            kind="INSUFFICIENT_EVIDENCE",
            summary=f"Log contained {session.malformed_lines} malformed and {session.redacted_lines} redacted line(s).",
            details={"malformed": session.malformed_lines, "redacted": session.redacted_lines},
        ))

    editor_sessions: List[Dict[str, Any]] = []
    composing_resets: List[Dict[str, Any]] = []
    cursor_divergences: List[Dict[str, Any]] = []
    unexpected_selection_collapses: List[Dict[str, Any]] = []
    oversized_deletes: List[Dict[str, Any]] = []
    multi_commit_actions: Dict[int, List[Dict[str, Any]]] = defaultdict(list)
    delete_swipe_noops: List[Dict[str, Any]] = []
    delete_decisions: List[Dict[str, Any]] = []
    actions_timeline: Dict[int, List[Dict[str, Any]]] = defaultdict(list)

    # (seq, start, end, editor_gen_or_none, gesture_id)
    last_swipe_requested_sel: Optional[Tuple[int, int, int, Optional[int], int]] = None
    active_swipe_gesture: Optional[int] = None
    schema_version = int(meta.get("schemaVersion", 1) or 1)
    had_gesture_finished = False
    had_space_pressed = False
    had_extended_snapshot = False

    for ev in events:
        seq = int(ev.get("seq", 0) or 0)
        etype = str(ev.get("type", ""))
        params = ev.get("params") or {}
        state_before = ev.get("stateBefore") or {}
        state_after = ev.get("stateAfter") or {}
        action_id = int(ev.get("actionId", 0) or 0)
        gesture_id = int(ev.get("gestureId", 0) or 0)
        ev_editor_gen = ev.get("editorGeneration")
        ev_gen_int = int(ev_editor_gen) if isinstance(ev_editor_gen, int) else None

        if action_id > 0:
            actions_timeline[action_id].append(ev)

        if etype in ("LIFECYCLE_ON_FINISH_INPUT", "LIFECYCLE_ON_START_INPUT", "DELETE_SWIPE_CANCELLED"):
            # Clear pending delete-swipe correlation across lifecycle boundaries or cancellation
            last_swipe_requested_sel = None
            active_swipe_gesture = None

        if etype == "EDITOR_SESSION_INFO":
            last_swipe_requested_sel = None
            active_swipe_gesture = None
            editor_sessions.append({"seq": seq, "params": params})
            if params.get("inputTypeChangedByQuirks") is True:
                facts.append(Finding(
                    category="editor_quirks",
                    kind="FACT",
                    summary=(
                        f"AppQuirksManager altered inputType from {params.get('inputTypeRaw')} "
                        f"to {params.get('inputTypeAdjusted')} (needsToLookupSuggestions={params.get('needsToLookupSuggestions')})."
                    ),
                    event_seqs=[seq],
                    details={"packageName": params.get("packageName")},
                ))
            if params.get("needsToLookupSuggestions") is False:
                hypotheses.append(Finding(
                    category="bug01_suggestions_disabled",
                    kind="HYPOTHESIS",
                    summary=(
                        "needsToLookupSuggestions=false in this editor; any non-belated onUpdateSelection "
                        "will take the !needsToLookupSuggestions branch and reset WordComposer (potentially losing batch mode)."
                    ),
                    event_seqs=[seq],
                ))

        elif etype == "GESTURE_INPUT_FINISHED":
            had_gesture_finished = True

        elif etype == "SPACE_PRESSED":
            had_space_pressed = True

        elif etype == "EXTENDED_SNAPSHOT":
            had_extended_snapshot = True

        elif etype == "COMPOSING_STATE_RESET":
            was_batch = bool(params.get("wasBatchMode", state_before.get("mWordComposer.isBatchMode", False)))
            composing_resets.append({
                "seq": seq,
                "origin": params.get("origin"),
                "wasBatchMode": was_batch,
                "wasComposing": params.get("wasComposing", state_before.get("mWordComposer.isComposingWord")),
                "newSel": params.get("newSel"),
            })
            facts.append(Finding(
                category="composing_reset",
                kind="FACT",
                summary=(
                    f"Composing state reset at seq={seq} (origin={params.get('origin')}, "
                    f"wasBatchMode={was_batch}, newSel={params.get('newSel')})."
                ),
                event_seqs=[seq],
            ))

        elif etype == "ON_UPDATE_SELECTION":
            decision = params.get("decision")
            reason = params.get("reason")
            old_sel = parse_sel(params.get("oldSel"))
            new_sel = parse_sel(params.get("newSel"))
            comp_span = parse_sel(params.get("composingSpan"))

            if decision == "RESET_ENTIRE_STATE" and state_before.get("mWordComposer.isComposingWord"):
                facts.append(Finding(
                    category="bug01_selection_reset",
                    kind="FACT",
                    summary=(
                        f"onUpdateSelection reset active composing word (batch={state_before.get('mWordComposer.isBatchMode')}) "
                        f"with reason={reason}, oldSel={params.get('oldSel')}, newSel={params.get('newSel')}, "
                        f"composingSpan={params.get('composingSpan')}."
                    ),
                    event_seqs=[seq],
                ))

            # Check for selection collapse while a delete swipe requested a non-empty selection
            if last_swipe_requested_sel is not None and new_sel is not None:
                req_seq, req_s, req_e, req_gen, req_gid = last_swipe_requested_sel
                gen_matches = (req_gen is not None and ev_gen_int is not None and req_gen == ev_gen_int)
                gen_missing = (req_gen is None or ev_gen_int is None)
                if req_s != req_e and new_sel[0] == new_sel[1] and new_sel[0] == req_s:
                    if gen_matches:
                        unexpected_selection_collapses.append({
                            "seq": seq,
                            "requestedSeq": req_seq,
                            "requestedSel": f"[{req_s},{req_e}]",
                            "reportedSel": f"[{new_sel[0]},{new_sel[1]}]",
                            "editorGeneration": req_gen,
                            "gestureId": req_gid,
                        })
                        facts.append(Finding(
                            category="bug03_selection_collapse",
                            kind="FACT",
                            summary=(
                                f"Editor reported collapsed selection [{new_sel[0]},{new_sel[1]}] at seq={seq} "
                                f"after delete swipe requested [{req_s},{req_e}] at seq={req_seq} "
                                f"(same editorGeneration={req_gen}, gestureId={req_gid})."
                            ),
                            event_seqs=[req_seq, seq],
                        ))
                    elif gen_missing and schema_version < 2:
                        hypotheses.append(Finding(
                            category="bug03_selection_collapse_unverified_gen",
                            kind="HYPOTHESIS",
                            summary=(
                                f"Schema v{schema_version} log lacks editorGeneration; collapsed selection [{new_sel[0]},{new_sel[1]}] "
                                f"at seq={seq} followed delete swipe [{req_s},{req_e}] at seq={req_seq} (cannot prove same editor session)."
                            ),
                            event_seqs=[req_seq, seq],
                        ))

            # Persistent expected vs reported divergence when state_before starts a new update
            exp_s = state_before.get("mExpectedSelStart")
            if new_sel is not None and isinstance(exp_s, int) and exp_s >= 0 and new_sel[0] != exp_s and decision != "BELATED_IGNORED":
                cursor_divergences.append({
                    "seq": seq,
                    "expectedSelStart": exp_s,
                    "reportedSelStart": new_sel[0],
                    "decision": decision,
                })

            if comp_span == (-1, -1) and state_before.get("mWordComposer.isComposingWord"):
                hypotheses.append(Finding(
                    category="bug01_composing_span_lost",
                    kind="HYPOTHESIS",
                    summary=(
                        f"Editor reported composingSpan=[-1,-1] while IME was composing "
                        f"(webReclaimAttempted={params.get('webReclaimAttempted')}, "
                        f"webReclaimSucceeded={params.get('webReclaimSucceeded')}). "
                        "This is consistent with the editor dropping or normalizing the DOM composition."
                    ),
                    event_seqs=[seq],
                ))

        elif etype == "DELETE_DECISION":
            delete_decisions.append({"seq": seq, "params": params, "stateBefore": state_before})
            mode = params.get("mode")
            reason = params.get("reason")
            facts.append(Finding(
                category="delete_decision",
                kind="FACT",
                summary=f"Backspace decision at seq={seq}: mode={mode}, reason={reason}.",
                event_seqs=[seq],
            ))
            if had_gesture_finished and mode in ("WEB_CHARACTER_KEYCODE_DEL", "NONWEB_CHARACTER", "COMPOSING_CHARACTER"):
                hypotheses.append(Finding(
                    category="bug01_char_delete_after_gesture",
                    kind="HYPOTHESIS",
                    summary=(
                        f"Single-character delete ({mode}) occurred after a gesture word in this session "
                        f"because composing/batch state was absent (comp={state_before.get('mWordComposer.isComposingWord')}, "
                        f"batch={state_before.get('mWordComposer.isBatchMode')})."
                    ),
                    event_seqs=[seq],
                ))

        elif etype == "IC_DELETE_SURROUNDING_TEXT":
            before_n = int(params.get("before", 0) or 0)
            after_n = int(params.get("after", 0) or 0)
            comp_before = state_before.get("mWordComposer.utf16Len")
            if isinstance(comp_before, int) and comp_before > 0 and before_n > comp_before:
                oversized_deletes.append({"seq": seq, "before": before_n, "after": after_n, "wordLen": comp_before})
                facts.append(Finding(
                    category="oversized_delete",
                    kind="FACT",
                    summary=f"deleteSurroundingText(before={before_n}, after={after_n}) exceeded current composing length ({comp_before}).",
                    event_seqs=[seq],
                ))

        elif etype == "IC_COMMIT_TEXT":
            if action_id > 0:
                multi_commit_actions[action_id].append(ev)

        elif etype == "DELETE_SWIPE_START":
            active_swipe_gesture = gesture_id or action_id
            last_swipe_requested_sel = None

        elif etype == "DELETE_SWIPE_MOVE":
            req = parse_sel(params.get("requestedSel"))
            if req is not None:
                last_swipe_requested_sel = (seq, req[0], req[1], ev_gen_int, gesture_id or (active_swipe_gesture or 0))

        elif etype == "DELETE_SWIPE_UP":
            will_delete = params.get("willDelete")
            if will_delete is False:
                delete_swipe_noops.append({"seq": seq, "params": params, "stateBefore": state_before})
                facts.append(Finding(
                    category="bug03_swipe_noop",
                    kind="FACT",
                    summary=(
                        f"Delete swipe released at seq={seq} WITHOUT sending delete "
                        f"(skipReason={params.get('skipReason')}, prevRange=[{params.get('prevCurrentStart')},{params.get('prevInitialEnd')}], "
                        f"expSel=[{state_before.get('mExpectedSelStart')},{state_before.get('mExpectedSelEnd')}])."
                    ),
                    event_seqs=[seq],
                ))
                hypotheses.append(Finding(
                    category="bug03_root_cause",
                    kind="HYPOTHESIS",
                    summary=(
                        "Delete swipe left cursor moved without deleting text because expected selection "
                        "collapsed before finger-up (connection.hasSelection()==false)."
                    ),
                    event_seqs=[seq],
                ))
            last_swipe_requested_sel = None
            active_swipe_gesture = None

    # Multi-commit actions (e.g. commitChosenWord + commitCodePoint(SPACE))
    repeated_commit_summary: List[Dict[str, Any]] = []
    for aid, commits in sorted(multi_commit_actions.items()):
        if len(commits) >= 2:
            seqs = [int(c.get("seq", 0)) for c in commits]
            modes = [str((c.get("params") or {}).get("mode", "")) for c in commits]
            lens = [((c.get("params") or {}).get("text") or {}).get("len") for c in commits]
            repeated_commit_summary.append({"actionId": aid, "seqs": seqs, "modes": modes, "lens": lens})
            facts.append(Finding(
                category="multi_commit_action",
                kind="FACT",
                summary=(
                    f"Action A{aid:03d} sent {len(commits)} IC_COMMIT_TEXT calls (seqs={seqs}, modes={modes}, lens={lens}). "
                    "Note: multiple commits in one Space action (word + space) are standard in LeanType and do not by themselves prove duplicate insertion."
                ),
                event_seqs=seqs,
            ))

    if had_space_pressed and not had_extended_snapshot:
        gaps.append(Finding(
            category="bug02_evidence_limit",
            kind="INSUFFICIENT_EVIDENCE",
            summary=(
                "Session ran without EXTENDED_SNAPSHOT records (or Passive mode). "
                "Rendered HTML list markers (<li>/ol/ul) may not appear in InputConnection text; "
                "correlate with user-visible outcome annotation and run Extended mode to inspect post-Space editor text."
            ),
        ))

    if cursor_divergences:
        facts.append(Finding(
            category="cursor_divergence",
            kind="FACT",
            summary=(
                f"Observed {len(cursor_divergences)} non-belated onUpdateSelection event(s) where editor-reported "
                f"selStart differed from IME mExpectedSelStart (first at seq={cursor_divergences[0]['seq']}: "
                f"expected={cursor_divergences[0]['expectedSelStart']}, reported={cursor_divergences[0]['reportedSelStart']})."
            ),
            event_seqs=[d["seq"] for d in cursor_divergences[:10]],
        ))

    return {
        "path": session.path,
        "sessionId": meta.get("sessionId", Path(session.path).stem),
        "schemaVersion": meta.get("schemaVersion", 1),
        "scenario": meta.get("scenario", "UNKNOWN"),
        "level": meta.get("level", "unknown"),
        "packageFilter": meta.get("packageFilter", "unknown"),
        "anonymized": bool(meta.get("anonymized", False) or not meta.get("includeTextSnippets", False)),
        "metrics": {
            "totalEvents": len(events),
            "actionsCount": len(actions_timeline),
            "editorSessions": len(editor_sessions),
            "composingResets": len(composing_resets),
            "cursorDivergences": len(cursor_divergences),
            "selectionCollapses": len(unexpected_selection_collapses),
            "oversizedDeletes": len(oversized_deletes),
            "multiCommitActions": len(repeated_commit_summary),
            "deleteSwipeNoOps": len(delete_swipe_noops),
            "droppedEvents": dropped,
            "malformedOrRedacted": session.malformed_lines + session.redacted_lines,
        },
        "facts": [f.__dict__ for f in facts],
        "hypotheses": [h.__dict__ for h in hypotheses],
        "insufficientEvidence": [g.__dict__ for g in gaps],
    }


def compare_analyses(good: Dict[str, Any], bad: Dict[str, Any], good_label: str, bad_label: str) -> Dict[str, Any]:
    diffs = []
    gm = good["metrics"]
    bm = bad["metrics"]
    for key in sorted(set(gm.keys()) | set(bm.keys())):
        gv = gm.get(key)
        bv = bm.get(key)
        if gv != bv:
            diffs.append({"metric": key, good_label: gv, bad_label: bv})

    good_cats = {f["category"] for f in good["facts"]}
    bad_cats = {f["category"] for f in bad["facts"]}
    only_in_bad = sorted(bad_cats - good_cats)
    only_in_good = sorted(good_cats - bad_cats)

    return {
        "goodSession": good["sessionId"],
        "badSession": bad["sessionId"],
        "metricDiffs": diffs,
        "factCategoriesOnlyInBad": only_in_bad,
        "factCategoriesOnlyInGood": only_in_good,
    }


def format_report_text(analysis: Dict[str, Any]) -> str:
    lines: List[str] = []
    lines.append(f"=== IME Diagnostics Analysis: {analysis['sessionId']} ===")
    lines.append(
        f"Scenario: {analysis['scenario']} | Mode: {analysis['level']} | "
        f"Schema: v{analysis['schemaVersion']} | Filter: {analysis['packageFilter']} | "
        f"Anonymized: {analysis['anonymized']}"
    )
    m = analysis["metrics"]
    lines.append(
        "Metrics: "
        f"events={m['totalEvents']}, actions={m['actionsCount']}, composingResets={m['composingResets']}, "
        f"cursorDivergences={m['cursorDivergences']}, selectionCollapses={m['selectionCollapses']}, "
        f"oversizedDeletes={m['oversizedDeletes']}, multiCommitActions={m['multiCommitActions']}, "
        f"deleteSwipeNoOps={m['deleteSwipeNoOps']}, dropped={m['droppedEvents']}"
    )
    lines.append("")
    lines.append("[ESTABLISHED FACTS]")
    if not analysis["facts"]:
        lines.append("  (none detected)")
    else:
        for f in analysis["facts"]:
            refs = f" [seq={','.join(map(str, f['event_seqs']))}]" if f["event_seqs"] else ""
            lines.append(f"  - ({f['category']}){refs} {f['summary']}")

    lines.append("")
    lines.append("[HYPOTHESES (require verification / correlation)]")
    if not analysis["hypotheses"]:
        lines.append("  (none)")
    else:
        for h in analysis["hypotheses"]:
            refs = f" [seq={','.join(map(str, h['event_seqs']))}]" if h["event_seqs"] else ""
            lines.append(f"  - ({h['category']}){refs} {h['summary']}")

    lines.append("")
    lines.append("[INSUFFICIENT EVIDENCE / LOG LIMITS]")
    if not analysis["insufficientEvidence"]:
        lines.append("  (none)")
    else:
        for g in analysis["insufficientEvidence"]:
            lines.append(f"  - ({g['category']}) {g['summary']}")

    return "\n".join(lines)


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Analyze LeanType IME Diagnostics JSONL logs.")
    parser.add_argument("files", nargs="*", help="JSONL diagnostic file(s) to analyze.")
    parser.add_argument("--compare", nargs=2, metavar=("GOOD", "BAD"), help="Compare a good/control session against a failing session.")
    parser.add_argument("--good-label", default="good", help="Label for the good session in --compare output.")
    parser.add_argument("--bad-label", default="bad", help="Label for the bad session in --compare output.")
    parser.add_argument("--json", action="store_true", help="Emit JSON output instead of human-readable text.")
    args = parser.parse_args(argv)

    if args.compare:
        good_a = analyze_session(load_jsonl(Path(args.compare[0])))
        bad_a = analyze_session(load_jsonl(Path(args.compare[1])))
        cmp = compare_analyses(good_a, bad_a, args.good_label, args.bad_label)
        if args.json:
            print(json.dumps({"good": good_a, "bad": bad_a, "comparison": cmp}, indent=2, ensure_ascii=False))
        else:
            print(format_report_text(good_a))
            print("\n" + format_report_text(bad_a))
            print("\n=== COMPARISON ===")
            print(f"Only in {args.bad_label}: {', '.join(cmp['factCategoriesOnlyInBad']) or '(none)'}")
            print(f"Only in {args.good_label}: {', '.join(cmp['factCategoriesOnlyInGood']) or '(none)'}")
            for d in cmp["metricDiffs"]:
                print(f"  {d['metric']}: {args.good_label}={d[args.good_label]} vs {args.bad_label}={d[args.bad_label]}")
        return 0

    if not args.files:
        parser.print_help(sys.stderr)
        return 2

    results = [analyze_session(load_jsonl(Path(f))) for f in args.files]
    if args.json:
        print(json.dumps(results if len(results) > 1 else results[0], indent=2, ensure_ascii=False))
    else:
        for i, res in enumerate(results):
            if i > 0:
                print("\n" + "=" * 60 + "\n")
            print(format_report_text(res))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
