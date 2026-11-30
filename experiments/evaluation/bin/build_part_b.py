#!/usr/bin/env python3
"""Regenerates every Part B table and summary.md from frozen raw data. No network, no AWS, no JVM.

    experiments/evaluation/regenerate-part-b.sh <run-id>

Verifies the raw SHA256SUMS and the pinned phase-16-partB evidence checksums first and refuses any
difference. human-notes.md is an append-only operator log: it is not pinned, and its checksum at
regeneration time is recorded in provenance/operator-log.csv. Facts reported after raw/ was frozen are
read from experiments/evaluation/later-operator-facts/<run-id>.json. Same inputs give byte-identical
outputs. SC_REPO overrides the repository that is read.
"""

import argparse
import collections
import json
import os
import re
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
EXPERIMENTS_DIR = os.path.dirname(os.path.dirname(HERE))
REPO = os.environ.get("SC_REPO") or os.path.dirname(EXPERIMENTS_DIR)
sys.path.insert(0, os.path.join(REPO, "experiments", "evaluation", "bin"))
from part_a_common import read_csv, sha256_file, write_csv  # noqa: E402

EVIDENCE = "docs/agent-runs/phase-16-partB"
EV = EVIDENCE + "/raw/"
OPERATOR_LOG = EVIDENCE + "/human-notes.md"
SEVERITIES = ("critical", "blocker", "major", "minor", "nit")


def read_sums(path):
    with open(path) as handle:
        return {name: digest for digest, name in (line.split("  ", 1) for line in handle.read().splitlines() if line)}


def verify(raw, repo):
    """Returns (raw files verified, pinned evidence files verified). The operator log is not pinned."""
    expected = read_sums(os.path.join(raw, "SHA256SUMS"))
    actual = {}
    for dirpath, _, files in os.walk(raw):
        for name in files:
            relative = os.path.relpath(os.path.join(dirpath, name), raw)
            if relative != "SHA256SUMS":
                actual[relative] = sha256_file(os.path.join(dirpath, name))
    if actual != expected:
        sys.exit("raw data differs from SHA256SUMS")
    evidence = read_sums(os.path.join(raw, "EVIDENCE_SHA256SUMS"))
    pinned = {n: d for n, d in evidence.items() if n != OPERATOR_LOG}
    changed = sorted(n for n, d in pinned.items() if sha256_file(os.path.join(repo, n)) != d)
    if changed:
        sys.exit("phase-16-partB evidence changed: " + ", ".join(changed))
    return len(actual), len(pinned)


def operator_log(out, raw, repo):
    """The append-only operator log: its checksum is captured now and recorded, not compared."""
    path = os.path.join(repo, OPERATOR_LOG)
    with open(path, "rb") as handle:
        lines = handle.read().count(b"\n")
    write_csv(out, "provenance/operator-log.csv",
              ("file", "treatment", "sha256_at_this_regeneration", "lines_at_this_regeneration",
               "sha256_at_raw_collection"),
              [(OPERATOR_LOG, "append-only operator log; not pinned", sha256_file(path), lines,
                read_sums(os.path.join(raw, "EVIDENCE_SHA256SUMS"))[OPERATOR_LOG])])


def parse_load_log(text):
    """Returns (targets, completion lines as (step, table, manifest rows, created, unchanged, rejected))."""
    targets = re.search(r"--targets (\S+)", text).group(1)
    step, rows = "", []
    for line in text.splitlines():
        found = re.match(r"== step (\S+)", line)
        if found:
            step = found.group(1)
            continue
        found = re.match(r"\s+(\S+)\s+rows=\s*(\d+) created=(\d+) unchanged=(\d+) rejected=(\d+)", line)
        if found:
            rows.append((step, found.group(1)) + tuple(int(v) for v in found.groups()[1:]))
    return targets, rows


def dynamo_breakdown(log, manifest):
    """Splits the DynamoDB manifest total (rows LISTED, not loaded) by what the logged run shows.

    Returns (listed total, listed rows in tables with a completion line, listed rows in skipped
    tables that no DynamoDB loader writes, remaining listed rows).
    """
    _, rows = parse_load_log(log)
    completed = {r[1] for r in rows if r[0] == "dynamo"}
    skipped = set(re.findall(r"skipped (\S+): not a graph read model table", log))
    never = skipped - {"researcher_collaboration"}  # DynamoLoader writes this one
    total = sum(manifest.values())
    with_line = sum(manifest[t] for t in completed)
    not_written = sum(manifest[t] for t in never)
    return total, with_line, not_written, total - with_line - not_written


def neptune_totals(tables):
    nodes = sum(tables[t] for t in ("researcher", "work", "venue", "topic", "institution"))
    relationships = sum(tables[t] for t in ("authored", "has_topic", "coauthored_with"))
    return nodes, relationships


def graph(out, repo, facts):
    source = "local-pipeline-facts.json"
    all_years = [w for w in facts["windows"] if w["allYearsWindow"]][0]
    columns = list(all_years)
    write_csv(out, "graph/windows.csv", columns + ["source"],
              [[w[k] for k in columns] + [source] for w in facts["windows"]])
    write_csv(out, "graph/tables.csv", ("table", "rows", "files", "contract_violations", "source"),
              [(o["name"], o["rows"], o["files"], o["contractViolations"], source) for o in facts["outputs"]])
    stats = facts["statistics"]
    rows = [("integrity_reject rows", facts["loadManifests"]["s3"]["integrity_reject"]),
            ("integrity reject reasons listed", len(stats["integrityRejectsByReason"])),
            ("self pairs dropped", stats["selfPairsDropped"]),
            ("W/T invariant failures", stats["wtInvariant"]["failures"]),
            ("identity conflicts (groups)", stats["identityConflicts"])]
    for field, label in (("identityConflictsByReason", "identity conflicts"),
                         ("identityGroupsByStatus", "identity groups"),
                         ("researchersByIdSource", "researchers by ID source")):
        rows += [("%s: %s" % (label, item["key"][0]), item["count"]) for item in stats[field]]
    write_csv(out, "graph/integrity-and-identity.csv", ("measure", "value", "source"), [r + (source,) for r in rows])

    nodes, relationships = neptune_totals(facts["loadManifests"]["neptune"])
    with open(os.path.join(repo, EV, "load-s3nep.log")) as handle:
        log = handle.read()
    found = re.search(r"validated: nodeIds=(\d+) relationships=(\d+) files=(\d+) rejectedRows=(\d+)", log)
    staged = [int(v) for v in found.groups()]
    objects = re.search(r"objects created=(\d+) skipped=(\d+)", log)
    uploads = re.search(r"uploaded=(\d+) skipped=(\d+)", log)
    log_name = EV + "load-s3nep.log"
    write_csv(out, "load/s3-neptune-staging.csv", ("measure", "value", "source"), [
        ("neptune CSV node IDs", staged[0], log_name),
        ("neptune node rows implied by load manifest", nodes, source),
        ("neptune CSV relationships", staged[1], log_name),
        ("neptune relationship rows implied by load manifest", relationships, source),
        ("neptune CSV files validated", staged[2], log_name),
        ("neptune CSV rejected rows", staged[3], log_name),
        ("neptune CSV objects uploaded in this invocation", int(uploads.group(1)), log_name),
        ("neptune CSV objects skipped as present", int(uploads.group(2)), log_name),
        ("S3 objects created in this invocation", int(objects.group(1)), log_name),
        ("S3 objects skipped as present", int(objects.group(2)), log_name),
        ("ledger 'already recorded' lines", log.count("already recorded for this run"), log_name),
        ("Neptune bulk load started by this invocation", "no", log_name),
    ])
    return all_years, staged


def er(out, repo, facts):
    with open(os.path.join(repo, EV, "er-summary.json")) as handle:
        summary = json.load(handle)
    source = EV + "er-summary.json"
    rows = []
    for field in ("decisionsByKindAndOutcome", "decisionsByKindAndPath"):
        rows += [(field, key, value, source) for key, value in summary[field].items()]
    rows += [("pairs", k, summary["pairs"][k], source)
             for k in ("total", "fromMatchCandidates", "fromExactOutcomesOnly")]
    rows += [("inputs", k, v, source) for k, v in summary["inputs"].items() if not isinstance(v, dict)]
    rows += [("unresolvedRate", k, "%.6f" % v, source) for k, v in summary["unresolvedRateByKind"].items()]
    rows += [("llmBand", k, v, source) for k, v in summary["llmBand"].items()]
    rows.append(("config", "adjudicator", summary["adjudicator"], source))
    write_csv(out, "er/decisions.csv", ("group", "key", "value", "source"), rows)
    totals = collections.Counter()
    for key, value in summary["decisionsByKindAndOutcome"].items():
        totals[key.split("/")[1].lower()] += value
    write_csv(out, "er/crosscheck.csv", ("outcome", "summary_count", "decision_file_lines", "equal"),
              [(o, totals[o], n, "yes" if totals[o] == n else "no")
               for o, n in sorted(facts["erDecisionFileLines"].items())])
    return summary


def loads(out, repo, facts, later):
    with open(os.path.join(repo, EV, "load-dynamo-partial.log")) as handle:
        log = handle.read()
    targets, rows = parse_load_log(log)
    source = EV + "load-dynamo-partial.log"
    write_csv(out, "load/dynamo-progress.csv",
              ("step", "table", "manifest_rows", "items_created", "unchanged", "rejected", "source"),
              [r + (source,) for r in rows])
    created = sum(r[3] for r in rows)
    total, with_line, not_written, pending = dynamo_breakdown(log, facts["loadManifests"]["dynamodb"])
    if later["values"]["dynamoFigureGivenByNote"] != total:
        sys.exit("the operator-reported DynamoDB figure differs from the load manifest total")
    manifest = "local-pipeline-facts.json"
    both = manifest + " + " + source
    write_csv(out, "load/dynamo-summary.csv", ("measure", "value", "source"), [
        ("--targets in the logged command", targets, source),
        ("load manifest total: rows LISTED over all tables (NOT an amount loaded)", total, manifest),
        ("listed rows in tables with a completion line", with_line, both),
        ("items created in the completed read-model pass", created, source),
        ("rejected in the completed read-model pass", sum(r[5] for r in rows), source),
        ("listed rows in skipped tables that no DynamoDB loader writes", not_written, both + " + DynamoLoader.scala"),
        ("listed rows the loader writes with no completion line (researcher_collaboration)", pending, both),
        ("cross_community_edge rows (second pass, Neptune manifest, outside the total) with no completion line",
         facts["loadManifests"]["neptune"]["cross_community_edge"], manifest),
        ("items in the DynamoDB table when the load was stopped", "not measured", "-"),
    ])
    first = later["values"]["embeddingsFirstRun"]
    reported = "later-operator-facts (operator-reported; no raw log)"
    write_csv(out, "load/embeddings.csv", ("run", "measure", "value", "source"),
              [("first 16:04", k, first[k], reported) for k in
               ("limit", "vectorsWritten", "providerRejected", "renderRejects", "voyageTokens")]
              + [(r["run"], "outcome", r["outcome"], reported) for r in later["values"]["embeddingsReruns"]]
              + [("all runs", "vectors at last report", later["values"]["vectorsAtLastReport"], reported),
                 ("all runs", "final vector count", "TODO(human)", reported)])
    write_csv(out, "load/neptune-bulk-load.csv", ("measure", "value", "source"),
              [(k, v, reported) for k, v in later["values"]["neptuneBulkLoad"].items()])
    write_csv(out, "load/semantic-export.csv", ("file", "lines", "source"),
              [(f["name"], f["lines"], EV + "semantic-export-manifest.json") for f in facts["semanticExportFiles"]])
    return targets, created, (total, with_line, not_written, pending)


def deploy(out, repo):
    def load(name):
        with open(os.path.join(repo, EV, name)) as handle:
            return json.load(handle)

    plan = load("plan-summary.json")
    record = load("deploy-record-dev-83eadcc.json")
    emr = load("emr-failure-j-009638610IM4DPX6TO6E.json")
    run = load("pipeline-run-real-2026-11-cap30k.json")
    p, d, e, r = ("plan-summary.json", "deploy-record-dev-83eadcc.json", "emr-failure-j-009638610IM4DPX6TO6E.json",
                  "pipeline-run-real-2026-11-cap30k.json")
    rows = [("plan", k, plan["counts"][k], p) for k in ("add", "change", "destroy")]
    rows += [("plan", k, plan[k], p) for k in ("commitSha", "dirty", "region", "generatedAtUtc", "planSha256")]
    rows.append(("plan", "IAM changes", len(plan["iamChanges"]), p))
    rows += [("plan", "stateful " + "/".join(a["actions"]), a["address"], p) for a in plan["statefulResourceActions"]]
    rows += [("deploy", k, record[k], d) for k in ("gitSha", "region", "deployedAtUtc", "approvedPlanSha256")]
    rows.append(("deploy", "approved checksum equals plan checksum",
                 "yes" if record["approvedPlanSha256"] == plan["planSha256"] else "no", p + " + " + d))
    for service in record["services"]:
        rows.append(("deploy", service["service"] + " revision (previous)",
                     "%d (%d)" % (service["taskDefinitionRevision"], service["previousTaskDefinitionRevision"]), d))
        rows.append(("deploy", service["service"] + " image digest", service["digest"], d))
    reason = emr["StateChangeReason"]["Message"]
    rows += [("emr", "state", emr["State"], e),
             ("emr", "denied action", re.search(r"not authorized to perform: (\S+)", reason).group(1), e),
             ("emr", "created", emr["Timeline"]["CreationDateTime"], e),
             ("emr", "ended", emr["Timeline"]["EndDateTime"], e)]
    rows += [("local-run", k, run[k], r)
             for k in ("name", "mode", "commitSha", "status", "startedAtUtc", "endedAtUtc")]
    rows.append(("local-run", "stages", ",".join(run["stages"]), r))
    write_csv(out, "deploy/facts.csv", ("group", "item", "value", "source_file_in_phase_16_partB_raw"), rows)


def factory(raw, out):
    a, b = os.path.join(raw, "factory-phase-00-15"), os.path.join(raw, "factory-phase-16-17")

    def both(name):
        return [(label, read_csv(os.path.join(d, name))) for label, d in (("00-15", a), ("16-17", b))]

    rows = []

    def add(measure, per_range, flagged):
        rows.append((measure, per_range["00-15"], per_range["16-17"], per_range["00-15"] + per_range["16-17"],
                     "yes" if flagged else "no"))

    def tally(measure, name, keep, weight=lambda r: 1):
        totals, flagged = {}, False
        for label, table in both(name):
            picked = [r for r in table if keep(r)]
            totals[label] = sum(weight(r) for r in picked)
            flagged = flagged or any(r.get("needs_confirmation") == "yes" for r in picked)
        add(measure, totals, flagged)

    tally("BLOCKED-ON results", "blocked_on.csv", lambda r: True)
    for mechanism in ("guard", "stop-hook", "permission"):
        tally("%s block events (approximate)" % mechanism, "hook_blocks.csv",
              lambda r, m=mechanism: r["mechanism"] == m, lambda r: int(r["count"]))
    for category in ("blocked-write", "refused-by-agent", "landed", "unresolved"):
        tally("ownership or authority: " + category, "ownership.csv", lambda r, c=category: r["category"] == c)
    for category in ("unplanned", "gate-action", "process"):
        tally("manual interventions: " + category, "interventions.csv", lambda r, c=category: r["category"] == c)
    # Only "landed" was coded for phases 16-17; the other categories must not read as a measured zero.
    rows = [(m, a15, "not coded", "%d (00-15 only)" % a15, f)
            if m in ("ownership or authority: " + c for c in ("blocked-write", "refused-by-agent", "unresolved"))
            else (m, a15, b17, total, f) for m, a15, b17, total, f in rows]
    # Part A repairs.csv has repair_rounds_documented too.
    tally("repair rounds documented", "repairs.csv", lambda r: True, lambda r: int(r["repair_rounds_documented"]))
    for severity in SEVERITIES:
        # parsed finding rows; a re-review can restate a finding, so these always need confirmation
        add("review finding rows: " + severity,
            {label: sum(1 for r in table if r["severity"] == severity) for label, table in both("review_findings.csv")},
            True)
    write_csv(out, "factory/summary.csv",
              ("measure", "phases_00_15", "phases_16_17", "total", "needs_human_confirmation"), rows)

    per_phase = collections.defaultdict(collections.Counter)
    for name, key, weight in (("blocked_on.csv", "blocked_on", None), ("hook_blocks.csv", "block_events", "count"),
                              ("repairs.csv", "repair_rounds", "repair_rounds_documented"),
                              ("interventions.csv", "interventions", None)):
        for _, table in both(name):
            for r in table:
                per_phase[r["phase"]][key] += int(r[weight]) if weight else 1
    keys = ("blocked_on", "repair_rounds", "block_events", "interventions")
    write_csv(out, "factory/by-phase.csv", ("phase",) + keys,
              [[p] + [per_phase[p][k] for k in keys] for p in sorted(per_phase)])

    agents = collections.defaultdict(collections.Counter)
    for r in read_csv(os.path.join(a, "work_orders.csv")):
        agents[r["agent"]][r["first_pass"]] += 1
    write_csv(out, "factory/first-pass-by-agent-phases-00-15.csv",
              ("agent", "yes", "no", "unknown", "needs_human_confirmation"),
              [(n, c["yes"], c["no"], c["unknown"], "yes") for n, c in sorted(agents.items())])

    flagged = []
    for directory in (a, b):
        for name in ("blocked_on.csv", "hook_blocks.csv", "ownership.csv", "interventions.csv", "repairs.csv"):
            for r in read_csv(os.path.join(directory, name)):
                if r["needs_confirmation"] == "yes":
                    detail = "; ".join("%s=%s" % (k, v) for k, v in r.items()
                                       if k not in ("needs_confirmation", "source_file", "source_line", "anchor") and v)
                    flagged.append((name[:-4], detail, r["source_file"], r["source_line"]))
    write_csv(out, "factory/needs-human-confirmation.csv", ("table", "row", "source_file", "source_line"), flagged)
    return rows


REASONS = ("budget", "spend-limit pause", "rate limit", "deadline", "other (evidence)", "to be confirmed by human")
OTHER = "other (evidence)"
CONFIRM = "to be confirmed by human"
MANUAL = ("The manual queries and the failed smoke test of 2026-11-29 (operator-reported) are not an evaluation. Also "
          "recorded, not established as the reason: 0 vectors at the last report")

# group, item, status, reason category ("-" if not a NOT RUN item), reason or pointer
STATUS = [
    ("1 entity resolution", "precision, recall, F1, confusion matrix, by path, on the gold set", "RUN IN PART A", "-",
     "experiments/evaluation/derived/partA-1b0e893-20261126T014300Z/er/; not rerun"),
    ("1 entity resolution", "unresolved rate and decisions by path, real-data run", "REPORTED HERE", "-",
     "er/decisions.csv"),
    ("1 entity resolution", "precision, recall, F1 on the real-data run", "NOT RUN", OTHER,
     "no human labels for pairs of this run in experiments/evaluation/labels/ or the evidence"),
    ("1 entity resolution", "LLM adjudication of the pairs in the LLM band", "NOT RUN", CONFIRM,
     "adjudicator was off for this run (er-summary.json); why it was off is not recorded"),
    ("2 graph correctness", "integrity rejects, W/T invariant, identity conflicts, real-data run", "REPORTED HERE",
     "-", "graph/integrity-and-identity.csv"),
    ("2 graph correctness", "known small-graph tests; duplicate, orphan, support, provenance audit (sample run)",
     "RUN IN PART A", "-", "partA derived/graph/ and derived/tests/; not rerun at 83eadcc"),
    ("2 graph correctness", "duplicate rate, orphan rate, edge support rate, provenance audit, real-data run",
     "NOT RUN", "deadline", "not computed when this bundle was built (time box; memory reserved for the live loads)"),
    ("3 retrieval", "recall@K, precision@K, MRR, nDCG for graph-only, vector-only, fused", "NOT RUN", OTHER,
     "no human relevance labels in experiments/evaluation/labels/. " + MANUAL),
    ("3 retrieval", "OpenSearch comparison (optional)", "NOT RUN", OTHER,
     "the optional OpenSearch tier is not implemented (docs/architecture.md)"),
    ("4 answer quality", "claim support, edge/path/publication validity, identifier and numeric accuracy, "
     "contradiction rate, abstention, human rating", "NOT RUN", OTHER,
     "no rated answers or expected answers in experiments/evaluation/labels/. " + MANUAL),
    ("5 performance and elasticity", "scaling, drain time, errors (Experiment C, 2026-11-25)", "RUN IN PART A", "-",
     "partA derived/perf/; that run FAILED with NO_VECTORS_WRITTEN"),
    ("5 performance and elasticity", "query throughput, p50, p95, p99, error rate", "NOT RUN", OTHER,
     "Experiment D manifest not approved; why it was not approved is to be confirmed by human"),
    ("5 performance and elasticity", "recovery time", "NOT RUN", OTHER,
     "Experiment F manifest is blocked (no staged run of its own) and not approved"),
    ("5 performance and elasticity", "estimated cost of the Part B window", "NOT RUN", CONFIRM,
     "no cost record in the evidence; the USD 50 figure is a spend limit, not a cost"),
    ("6 agentic factory", "BLOCKED-ON, findings, repairs, interventions, blocks (phases 00-17)", "REPORTED HERE", "-",
     "factory/; counts not confirmed by a human"),
    ("6 agentic factory", "first-pass acceptance by agent", "PARTIAL", "-",
     "phases 00-15 only; phases 16-17 not coded (needs human rulings)"),
    ("6 agentic factory", "artifacts needing substantial human rewrite", "PARTIAL", "-",
     "Part A coded none for 00-15; not coded for 16-17"),
    ("7 reproducibility", "clean-checkout build", "RUN IN PART A", "-", "at 1b0e893 only; not rerun at 83eadcc"),
    ("7 reproducibility", "replay of the bounded pipeline with output comparison", "NOT RUN", CONFIRM,
     "no reason recorded in the evidence"),
    ("7 reproducibility", "deployment from approved plan", "REPORTED HERE", "-",
     "deploy/facts.csv; partly failed: the 83eadcc revision 12 could not start and revision 10 served; smoke test "
     "failed (operator-reported)"),
    ("7 reproducibility", "regenerate reported tables", "REPORTED HERE", "-",
     "experiments/evaluation/regenerate-part-b.sh <run-id>"),
]

# id, manifest, status, reason category, reason or pointer
EXPERIMENTS = [
    ("A", "A-emr-baseline and A-emr-spark", "NOT RUN", "budget; deadline",
     "manifests approved; EMR cluster ended TERMINATED_WITH_ERRORS (service role lacks ec2:CreateVpcEndpoint); not "
     "retried for budget/deadline (human-notes). The local run real-2026-11-cap30k is not Experiment A"),
    ("B", "B-emr-burst", "NOT RUN", OTHER,
     "skipped by human decision in the Phase 16c work order; manifest blocked: the pipeline runner cannot select a "
     "larger input or partition count"),
    ("C", "C-embedding-backlog", "RAN 2026-11-25 (FAILED)", "-",
     "experiments/raw/C-embedding-backlog/C-embedding-backlog-6ce56c9-20261125T171458Z: NO_VECTORS_WRITTEN; retained"),
    ("C2", "C2-embedding-backlog-voyage", "NOT RUN", OTHER,
     "manifest PENDING_HUMAN_APPROVAL; its precondition needs a staged, unindexed run. The Part B IngestMain load is "
     "not Experiment C2"),
    ("D", "D-query-load", "NOT RUN", OTHER,
     "manifest PENDING_HUMAN_APPROVAL; why it was not approved is to be confirmed by human. Phase 15 record "
     "(docs/evaluation.md): D, E, F Bedrock-dependent or blocked by the acknowledge-on-reject defect"),
    ("E", "E-retrieval-modes", "NOT RUN", OTHER,
     "manifest PENDING_HUMAN_APPROVAL; same Phase 15 record as D; why not approved is to be confirmed by human"),
    ("F", "F-poison-message", "NOT RUN", OTHER,
     "manifest blocked: no staged run of its own (stage-only mode not built); PENDING_HUMAN_APPROVAL"),
]


def summary_md(out, run_id, facts, all_years, staged, er_summary, targets, created, dynamo, factory_rows, later,
               later_sha):
    total, with_line, not_written, pending = dynamo
    first = later["values"]["embeddingsFirstRun"]
    stats = facts["statistics"]
    outcome = er_summary["decisionsByKindAndOutcome"]
    window_edges = sum(w["coauthorEdgeCount"] for w in facts["windows"])
    coauthor_rows = facts["loadManifests"]["neptune"]["coauthored_with"]
    lines = [
        "# Evaluation Part B: %s" % run_id,
        "",
        "Generated by build_part_b.py. Do not edit. Measured facts only; no interpretation.",
        "Served data run: %s (local mode, not EMR). Hadoop code %s; ER and Spark code %s; deploy commit 83eadcc."
        % (facts["sparkRunId"], facts["hadoopCodeVersion"], facts["sparkCodeVersion"]),
        "",
        "## Graph, all-years window (raw local-pipeline-facts.json, from the Spark run-summary)",
        "",
        "- Researchers: %d" % all_years["researcherCount"],
        "- Coauthor edges: %d" % all_years["coauthorEdgeCount"],
        "- Components: %d (largest %d, singletons %d)" % (
            all_years["componentCount"], all_years["largestComponentSize"], all_years["singletonComponentCount"]),
        "- Communities: %d; max coreness: %d" % (all_years["communityCount"], all_years["maxCoreness"]),
        "- coauthored_with rows: %d. The table is partitioned by window; coauthorEdgeCount summed over all %d windows "
        "(all-years plus five periods) is %d. %d is the all-years window alone." % (
            coauthor_rows, len(facts["windows"]), window_edges, all_years["coauthorEdgeCount"]),
        "- Integrity reject rows: %d. W/T invariant failures: %d. Identity conflict groups: %d." % (
            facts["loadManifests"]["s3"]["integrity_reject"], stats["wtInvariant"]["failures"],
            stats["identityConflicts"]),
        "- has_topic edges: %d." % facts["loadManifests"]["neptune"]["has_topic"],
        "",
        "## Entity resolution (phase-16-partB/raw/er-summary.json)",
        "",
        "- Pairs: %d. Adjudicator: %s." % (er_summary["pairs"]["total"], er_summary["adjudicator"]),
        "- Researcher: accepted %d, rejected %d, unresolved %d, conflict %d." % tuple(
            outcome["researcher/" + k] for k in ("ACCEPTED", "REJECTED", "UNRESOLVED", "CONFLICT")),
        "- Work: accepted %d, rejected %d, conflict %d." % tuple(
            outcome["work/" + k] for k in ("ACCEPTED", "REJECTED", "CONFLICT")),
        "- These are decision counts, not accuracy measures.",
        "",
        "## Loads",
        "",
        "- Neptune CSV staging (load-s3nep.log): %d node IDs, %d relationships, %d files, %d rejected rows. Staging "
        "only; this invocation started no Neptune bulk load." % tuple(staged),
        "- The s3nep log is a repeat invocation: 0 objects created, and the ledger says load-s3 and load-neptune-csv "
        "were already recorded. The log of the first upload is not in the evidence.",
        "- Neptune bulk load, 16:24-16:48 (operator-reported, no raw log): %(status)s, totalRecords "
        "%(totalRecords)d, totalDuplicates %(totalDuplicates)d, parsingErrors %(parsingErrors)d, insertErrors "
        "%(insertErrors)d, %(totalTimeSpentSeconds)d s." % later["values"]["neptuneBulkLoad"],
        "  - It ran through a fallback curl SigV4 ECS task with failOnError=FALSE, after LoadMain failed in the "
        "83eadcc image (packaging defect) and after a manual Neptune security-group egress rule (drift outside "
        "Terraform).",
        "- DynamoDB load manifest total: %d rows LISTED over all tables. This is NOT an amount loaded." % total,
        "  - %d listed rows are in tables with a completion line; those lines report %d items created."
        % (with_line, created),
        "  - %d listed rows are in tables the log marks skipped and no DynamoDB loader writes." % not_written,
        "  - %d listed rows (researcher_collaboration) are written by the loader and have no completion line; the "
        "cross-community pass has none either." % pending,
        "  - The load was stopped on purpose (operator-reported). The log (--targets %s) has no timestamps; the number "
        "of items in the table when stopped was not measured." % targets,
        "- Embeddings, first run 16:04 (operator-reported, no raw log): --limit %d, vectors written %d, rejected %d "
        "with Voyage HTTP 429 after 3 attempts (rate limit; free tier 3 RPM and 10K TPM), voyage tokens %d, render "
        "rejects %d." % (first["limit"], first["vectorsWritten"], first["providerRejected"], first["voyageTokens"],
                         first["renderRejects"]),
    ] + ["- Embeddings, %s (operator-reported): %s." % (r["run"], r["outcome"])
         for r in later["values"]["embeddingsReruns"]] + [
        "- Vectors at the last report: %d. **TODO(human): final S3 Vectors count.**"
        % later["values"]["vectorsAtLastReport"],
        "- Five SCHOLARCHAIN_RAG_* limits were set by hand and are in no deployed configuration.",
        "",
        "## Deploy, plan, EMR, services",
        "",
        "- Plan, deploy record and EMR failure: deploy/facts.csv.",
        "- **83eadcc never served.** query-api and graph-evidence-api were moved to revision 12 at ~16:15, but it could "
        "not start (/app/lib not readable by the service user) and revision 10 was kept (operator-reported, 16:54).",
        "- 16:39-16:50: /readyz all ok; RESEARCHER_RANKING returned 200 abstained; GET /v1/explain returned 200. The "
        "16:39 note labels this revision 12; since the 16:54 note says revision 12 never started, attribution to "
        "revision 10 is an inference.",
        "- The suspected duplicate-row cause of the abstentions was disproven (16:52). The cause is not established.",
        "- Smoke test at 16:52: **FAIL** (5 checks). DIRECT_COAUTHORS returned 502 at stage=synthesis. No raw smoke "
        "output is in the evidence: TODO(human).",
        "- These manual calls are not a retrieval, answer-quality or load evaluation.",
        "",
        "## Later operator-reported facts (not raw data)",
        "",
        "Input: experiments/evaluation/later-operator-facts/%s.json (SHA-256 %s). Newer than raw/operator-facts.json, "
        "which is frozen and out of date on neptune, readyz, dynamo and embeddings." % (run_id, later_sha),
        "The operator log human-notes.md is append-only and not pinned; its checksum at regeneration is in "
        "provenance/operator-log.csv.",
        "",
        "| topic | time | statement | source |",
        "|---|---|---|---|",
    ] + ["| %s |" % " | ".join((f["topic"], f["time"], f["statement"], f["source"])) for f in later["facts"]] + [
        "",
        "## Conflicts and mismatches (for the human; no evidence file was edited by an agent)",
        "",
        "1. DynamoDB figure: the 16:08 note gives it as the load manifest's %d rows. That is the total listed in the "
        "manifest, not rows loaded: %d of them belong to tables no DynamoDB loader writes, and completion lines report "
        "%d created items." % (total, not_written, created),
        "2. DynamoDB command: human-notes say the load ran with --targets dynamo; the evidence log shows --targets %s, "
        "the same targets as the stray process killed at 16:08. Whether the log is from that process is not "
        "established." % targets,
        "3. DynamoDB size: human-notes also say about 2.3M rows did not finish. That figure is not traced to an artifact "
        "and exceeds the manifest total of %d." % total,
        "4. Services: the deploy record (2026-11-29T08:56:06Z) lists revision 12 for all three services, yet revision "
        "12 could not start. The 16:39 note calls the serving revision 12; the 16:52 note says services are back on 10 "
        "after a rollback of 12; the 16:54 note says the pending revision 12 task was stopped at 16:17. No statement "
        "gives the embedding-worker revision. Part A repro/plan-vs-deployed.csv maps revision 10 to commit 3c3e1a1.",
        "5. The S3/Neptune log shows ledger 'already recorded' skips; human-notes do not say it was a repeat.",
        "6. human-notes head the window 'commit 83eadcc'; the served data was produced by Hadoop code %s and ER/Spark "
        "code %s." % (facts["hadoopCodeVersion"], facts["sparkCodeVersion"]),
        "7. The pipeline run record covers stages er,spark only and says dblpMaxWorks dev.conf; the Hadoop run "
        "manifest says maxWorks %s." % facts["hadoopParameters"]["datasets.dblpSubset.maxWorks"],
        "",
        "## Evaluation groups",
        "",
        "Reason categories for items not run: %s." % ", ".join(REASONS),
        "",
        "| group | item | status | reason category | reason or pointer |",
        "|---|---|---|---|---|",
    ]
    lines += ["| %s |" % " | ".join(row) for row in STATUS]
    lines += ["", "## Experiments A-F", "", "| id | manifest | status | reason category | reason or pointer |",
              "|---|---|---|---|---|"]
    lines += ["| %s |" % " | ".join(row) for row in EXPERIMENTS]
    lines += ["", "## Factory metrics (not confirmed by a human)", "",
              "| measure | phases 00-15 | phases 16-17 | total | has flagged rows |", "|---|---|---|---|---|"]
    lines += ["| %s |" % " | ".join(str(v) for v in row) for row in factory_rows]
    lines += [
        "",
        "## Limitations",
        "",
        "- One local run per stage and no repeats: no variability or confidence interval for Part B.",
        "- 30,000-work DBLP cap (Hadoop run manifest); enrichment inputs are committed samples (phase-16c).",
        "- Local pipeline outputs are not in the repository; the SHA-256 of each JSON read is in raw.",
        "- Factory rows are read from prose; some archived reports were condensed (phase-16b human gate) and summary "
        "sections can repeat an event, so block counts are approximate.",
        "- Blocks met while producing this Part B bundle are not in the factory counts (no phase record yet).",
        "- Cost of the Part B window: not measured.",
        "- Operator actions after raw/ was frozen (limit raise, process kill, bulk load task, security-group change, "
        "service update) are not in the factory counts.",
        "- Neptune contents were not independently verified after the bulk load; failOnError was FALSE.",
        "",
    ]
    with open(os.path.join(out, "summary.md"), "w") as handle:
        handle.write("\n".join(lines))
    write_csv(out, "status/evaluation-groups.csv",
              ("group", "item", "status", "reason_category", "reason_or_pointer"), STATUS)
    write_csv(out, "status/experiments.csv",
              ("id", "manifest", "status", "reason_category", "reason_or_pointer"), EXPERIMENTS)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--out")
    args = parser.parse_args()
    raw = os.path.join(EXPERIMENTS_DIR, "evaluation", "raw", args.run_id)
    out = os.path.abspath(args.out) if args.out else os.path.join(EXPERIMENTS_DIR, "evaluation", "derived", args.run_id)
    print("verified %d raw files and %d evidence files" % verify(raw, REPO))
    with open(os.path.join(raw, "local-pipeline-facts.json")) as handle:
        facts = json.load(handle)
    later_path = os.path.join(EXPERIMENTS_DIR, "evaluation", "later-operator-facts", args.run_id + ".json")
    with open(later_path) as handle:
        later = json.load(handle)
    operator_log(out, raw, REPO)
    all_years, staged = graph(out, REPO, facts)
    er_summary = er(out, REPO, facts)
    targets, created, dynamo = loads(out, REPO, facts, later)
    deploy(out, REPO)
    factory_rows = factory(raw, out)
    summary_md(out, args.run_id, facts, all_years, staged, er_summary, targets, created, dynamo, factory_rows, later,
               sha256_file(later_path))
    print("derived outputs: " + out)


if __name__ == "__main__":
    main()
