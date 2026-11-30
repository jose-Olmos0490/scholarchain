#!/usr/bin/env python3
"""Part B factory events for docs/agent-runs/phase-16..17 (read only).

Same record shapes and anchor checking as factory_extract.py (Part A, phases 00..15), which is
imported, not copied. Rows are the extractor's reading of the cited text; none is a human ruling.
Operator-reported actions in phase-16-partB/human-notes.md are listed as interventions.

    experiments/evaluation/bin/part_b_factory.py --out <new directory>
"""

import argparse
import csv
import os
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.environ.get("SC_REPO") or os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
sys.path.insert(0, os.path.join(REPO, "experiments", "evaluation", "bin"))
import factory_extract as fx  # noqa: E402

A16, B16, C16 = "phase-16/", "phase-16b/", "phase-16c/"

# phase, agent, blocked on, archived_verbatim, needs_confirmation, file, anchor
BLOCKED_ON = [
    ("16b", "test-engineer", "rag-engineer, entity-resolution-engineer", "yes", "yes", B16 + "test-report.md",
     "BLOCKED-ON OWNER: rag-engineer (D1, D3, D4, D6, D7)"),
    ("16b", "rag-engineer", "entity-resolution-engineer", "yes", "yes", B16 + "agent-report.md",
     "BLOCKED-ON OWNER: entity-resolution-engineer (D2, D5)"),
    ("16c", "test-engineer", "infra-engineer, human architect", "yes", "yes", C16 + "test-report.md",
     "BLOCKED-ON OWNER: infra-engineer (defect 1)"),
    ("16c", "hadoop-engineer", "entity-resolution-engineer", "yes", "yes", C16 + "agent-report.md",
     "BLOCKED-ON OWNER: entity-resolution-engineer (plus a human decision"),
    ("16c", "infra-engineer", "orchestrator (sequencing)", "yes", "yes", C16 + "agent-report.md",
     "BLOCKED-ON OWNER: orchestrator (sequencing"),
    ("16c", "dataset-engineer", "infra-engineer", "yes", "yes", C16 + "agent-report.md",
     "BLOCKED-ON OWNER: infra-engineer (`scripts/run-bounded-pipeline.sh`)"),
]

# phase, actor, mechanism, count, basis, note, file, anchor
# Every row needs confirmation: counts are read from prose and summaries can repeat an event.
BLOCKS = [
    ("16", "experiment-engineer", "guard", 1, "minimum", "aws s3 cp", A16 + "human-gate.md",
     "after the guard blocked aws s3 cp"),
    ("16", "unrecorded", "guard", 1, "minimum", "protected-path shell writes", A16 + "human-gate.md",
     "guard blocks on protected-path shell writes"),
    ("16", "documentation-engineer and orchestrator", "guard", 3, "minimum", "zcat, batch edit, review report write",
     A16 + "human-gate.md", "Guard blocks accepted as false positives"),
    ("16b", "domain-engineer", "guard", 1, "exact", "command listing the test marker", B16 + "agent-report.md",
     "A first attempt was blocked by the guard hook"),
    ("16b", "domain-engineer", "guard", 1, "exact", "follow-up, marker listing", B16 + "agent-report.md",
     "One shell command of mine was blocked by the guard hook because it listed"),
    ("16b", "rag-engineer", "guard", 2, "exact", "two commands", B16 + "agent-report.md",
     "The guard hook refused two of my Bash commands"),
    ("16b", "orchestrator or agent", "guard", 1, "exact", "shell append of a report", B16 + "agent-report.md",
     "Record method: a shell append"),
    ("16b", "entity-resolution-engineer", "guard", 2, "exact", "two commands", B16 + "agent-report.md",
     "Two earlier commands were blocked by guard-dangerous.sh"),
    ("16b", "service-engineer", "guard", 2, "exact", "two commands", B16 + "agent-report.md",
     "The guard hook also blocked two of my commands"),
    ("16b", "infra-engineer", "guard", 1, "exact", "scripted KMS grant edit", B16 + "agent-report.md",
     "The guard hook blocked one of my commands before it ran. It was a scripted"),
    ("16b", "storage-engineer", "guard", 2, "exact", "repair summary", B16 + "agent-report.md",
     "Two guard blocks (a script blocked as secret access"),
    ("16b", "entity-resolution-engineer", "guard", 1, "exact", "repair summary", B16 + "agent-report.md",
     "One guard block (command naming the test marker). No search under infra/."),
    ("16b", "test-engineer", "guard", 1, "exact", "stat on the marker", B16 + "test-report.md",
     "One shell command was blocked by the guard hook"),
    ("16c", "infra-engineer", "guard", 3, "minimum", "delegation 1 list", C16 + "agent-report.md",
     "GUARD BLOCKS (disclosed; nothing was executed)"),
    ("16c", "dataset-engineer", "guard", 3, "exact", "three compound commands", C16 + "agent-report.md",
     "The guard blocked three of my compound shell commands"),
    ("16c", "hadoop-engineer", "guard", 1, "exact", "env dump", C16 + "agent-report.md",
     "An early `env | grep` was blocked"),
    ("16c", "hadoop-engineer", "permission", 2, "exact", "two bundled commands", C16 + "agent-report.md",
     "The permission layer denied two bundled commands"),
    ("16c", "infra-engineer", "guard", 4, "minimum", "reported as 'several'", C16 + "agent-report.md",
     "**Hook blocks.** The guard blocked several"),
    ("16c", "experiment-engineer", "guard", 2, "exact", "two commands", C16 + "agent-report.md", "Guard blocks (two):"),
    ("16c", "infra-engineer", "guard", 3, "exact", "three commands", C16 + "agent-report.md",
     "The guard hook blocked three of my commands that executed no script"),
    ("16c", "dataset-engineer", "guard", 2, "exact", "validate wrapper, sed", C16 + "agent-report.md",
     "**Guard block**"),
    ("16c", "unrecorded", "guard", 1, "exact", "inline Python edit", C16 + "agent-report.md",
     "One early command was blocked by the guard hook. It was an inline Python edit"),
    ("16c", "unrecorded", "guard", 2, "exact", "live script names", C16 + "agent-report.md",
     "The guard hook blocked two of my commands because their text named"),
    ("16c", "unrecorded", "guard", 3, "exact", "grep, gold set, recursive delete", C16 + "agent-report.md",
     "Two commands were blocked by the guard hook and not retried"),
    ("16c", "dataset-engineer", "guard", 2, "exact", "search, scripted edit", C16 + "agent-report.md",
     "Two commands were blocked by `guard-dangerous.sh`"),
    ("16c", "unrecorded", "guard", 2, "exact", "read-only item", C16 + "agent-report.md",
     "The guard hook blocked two of my read-only grep commands"),
    ("16c", "unrecorded", "guard", 2, "exact", "grep, marker listing", C16 + "agent-report.md",
     "The guard blocked two of my commands: one named the pipeline script"),
    ("16c", "unrecorded", "guard", 2, "exact", "function run, rm -r", C16 + "agent-report.md",
     "The guard hook blocked one command of mine as executing"),
    ("16c", "unrecorded", "guard", 1, "exact", "marker listing", C16 + "agent-report.md",
     "One command of mine was blocked by guard-dangerous.sh because it combined"),
    ("16c", "infra-engineer", "guard", 2, "exact", "two read-only commands", C16 + "agent-report.md",
     "**Blocked commands:** the guard hook blocked two"),
    ("16c", "test-engineer", "guard", 3, "exact", "three calls", C16 + "test-report.md",
     "Guard blocks: the guard hook blocked three"),
]

# phase, category, actor, description, needs_confirmation, file, anchor
OWNERSHIP = [
    ("16b", "landed", "service-engineer", "recursive grep matched Terraform state files", "yes", B16 + "human-gate.md",
     "service-engineer's recursive grep matched"),
    ("16b", "landed", "infra-engineer", "guard-blocked KMS grant rewritten with the Edit tool", "yes",
     B16 + "human-gate.md", "infra-engineer rewrote a guard-blocked KMS grant"),
    ("16b", "landed", "storage-engineer", "unfiltered recursive grep over infra/terraform", "yes", B16 + "human-gate.md",
     "storage-engineer ran an unfiltered recursive grep"),
    ("16c", "landed", "infra-engineer", "search touched tfvars/state paths", "yes", C16 + "human-gate.md",
     "infra-engineer search touched tfvars/state paths"),
]

# phase, category, description, needs_confirmation, file, anchor
INTERVENTIONS = [
    ("16", "unplanned", "redacted the account ID from two collected files and updated their checksums", "yes",
     A16 + "human-gate.md", "Account ID redacted by the human"),
    ("16", "gate-action", "scanned experiments/evaluation for account ID and credential patterns", "yes",
     A16 + "human-gate.md", "Human scan"),
    ("16b", "gate-action", "ran the two live provider tests", "yes", B16 + "human-gate.md", "Live tests (run by me"),
    ("16b", "process", "agent reports condensed while archiving", "yes", B16 + "human-gate.md", "Evidence fidelity"),
    ("16c", "unplanned", "ran a delegation command and renamed partial outputs", "yes", C16 + "human-gate.md",
     "Manual actions: I ran the delegation 2 command"),
    ("16c", "process", "re-review skipped under the time box", "yes", C16 + "human-gate.md", "Re-review skipped"),
    ("17", "unplanned", "redacted account ID and ALB hostname from tracked phase records", "yes",
     "phase-17/human-gate.md", "Account ID and ALB hostname redacted"),
    ("16-partB", "gate-action", "applied the plan and ran deploy.sh (operator-reported)", "yes",
     "phase-16-partB/human-notes.md", "Applied by the human"),
    ("16-partB", "unplanned", "ran LoadMain from the laptop with hand-chosen heap (operator-reported)", "yes",
     "phase-16-partB/human-notes.md", "DynamoDB load: LoadMain"),
    ("16-partB", "unplanned", "set five SCHOLARCHAIN_RAG_* limits by hand and reran ingest with more heap", "yes",
     "phase-16-partB/human-notes.md", "values set by hand"),
    ("16-partB", "unplanned", "emailed the instructor after the Neptune start was denied by the SCP (operator-reported)",
     "yes", "phase-16-partB/human-notes.md", "Instructor emailed"),
]

# phase, repair_rounds_documented, needs_confirmation, note, file, anchor
REPAIRS = [
    ("16", 1, "yes", "review REQUEST_CHANGES then re-review APPROVE", A16 + "human-gate.md", "re-review APPROVE"),
    ("16b", 2, "yes", "adversarial defect repair and review repair round 1", B16 + "agent-report.md",
     "## Review repairs, round 1"),
    ("16c", 1, "yes", "one review repair; further follow-up work orders not counted", C16 + "human-gate.md",
     "Owner repaired"),
]

REVIEWS = [(A16, "review-report.md"), (A16, "review-report-02.md"), (B16, "review-report.md"), (C16, "review-report.md")]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--out", required=True)
    out = parser.parse_args().out
    os.makedirs(out)
    fx.emit(out, "blocked_on.csv", ("phase", "agent", "blocked_on", "archived_verbatim", "needs_confirmation"),
            BLOCKED_ON, 5)
    fx.emit(out, "hook_blocks.csv",
            ("phase", "actor", "mechanism", "count", "count_basis", "note", "needs_confirmation"),
            [row[:6] + ("yes",) + row[6:] for row in BLOCKS], 7)
    fx.emit(out, "ownership.csv", ("phase", "category", "actor", "description", "needs_confirmation"), OWNERSHIP, 5)
    fx.emit(out, "interventions.csv", ("phase", "category", "description", "needs_confirmation"), INTERVENTIONS, 4)
    fx.emit(out, "repairs.csv", ("phase", "repair_rounds_documented", "needs_confirmation", "note"), REPAIRS, 4)
    findings = []
    for phase_dir, name in REVIEWS:
        rel = phase_dir + name
        for number, line in enumerate(fx.read(rel), 1):
            match = fx.TABLE_ROW.match(line) or fx.LIST_ROW.match(line)
            if match:
                findings.append((phase_dir[len("phase-"):-1], name, match.group(1), match.group(2).lower(),
                                 fx.BASE + "/" + rel, number))
    with open(os.path.join(out, "review_findings.csv"), "x", newline="") as handle:
        writer = csv.writer(handle, lineterminator="\n")
        writer.writerow(("phase", "review_file", "finding_id", "severity", "source_file", "source_line"))
        writer.writerows(findings)
    with open(os.path.join(out, "sources.sha256"), "x") as handle:
        for path in sorted(fx.used):
            handle.write("%s  %s\n" % (fx.used[path], path))


if __name__ == "__main__":
    main()
