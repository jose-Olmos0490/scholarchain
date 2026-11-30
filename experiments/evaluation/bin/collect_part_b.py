#!/usr/bin/env python3
"""Part B collection: freezes what exists into a new raw directory. No network, no AWS, no JVM.

    experiments/evaluation/bin/collect_part_b.py --run-id partB-<commit>-<utc> --pipeline <local run dir>

Reads the human-owned phase-16-partB evidence (checksummed, never changed), extracts selected fields
from the local pipeline outputs (read only, no researcher names), and runs the factory extractors.
Refuses an existing run directory. SC_REPO overrides the repository that is read.
"""

import argparse
import glob
import json
import os
import subprocess
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
EXPERIMENTS_DIR = os.path.dirname(os.path.dirname(HERE))
REPO = os.environ.get("SC_REPO") or os.path.dirname(EXPERIMENTS_DIR)
REPO_BIN = os.path.join(REPO, "experiments", "evaluation", "bin")
sys.path.insert(0, REPO_BIN)
from part_a_common import sha256_file  # noqa: E402

EVIDENCE = "docs/agent-runs/phase-16-partB"


def one(pattern):
    found = glob.glob(pattern)
    if len(found) != 1:
        sys.exit("expected exactly one file for %s, found %d" % (pattern, len(found)))
    return found[0]


def count_lines(path):
    total = 0
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            total += block.count(b"\n")
    return total


def evidence_files(repo):
    names = [EVIDENCE + "/human-notes.md"]
    names += sorted(EVIDENCE + "/raw/" + n for n in os.listdir(os.path.join(repo, EVIDENCE, "raw")))
    return names


def local_facts(pipeline):
    """Selected fields only. Records each source path (relative to the run dir) with its SHA-256."""
    sources = {}

    def load(pattern):
        path = one(os.path.join(pipeline, pattern))
        sources[os.path.relpath(path, pipeline)] = sha256_file(path)
        with open(path) as handle:
            return json.load(handle)

    spark = "spark/graph/"
    summary = load(spark + "runs/run_id=*/run-summary.json")
    manifest = load(spark + "runs/run_id=*/run-manifest.json")
    hadoop = load("hadoop/scholarchain/run_manifest/*/*/run-manifest.json")
    er = load("er/run_id=*/summary.json")
    export = load(spark + "semantic-jsonl/export-manifest.json")
    keep = ("windowStartYear", "windowEndYear", "allYearsWindow", "researcherCount", "workCount", "coauthorEdgeCount",
            "componentCount", "largestComponentSize", "singletonComponentCount", "communityCount", "maxCoreness",
            "selfPairsDropped", "oversizeTeamWorkCount")
    stats = summary["statistics"]
    facts = {
        "sparkRunId": summary["runId"],
        "sparkCodeVersion": summary["codeVersion"],
        "hadoopRun": summary["hadoopRun"],
        "hadoopCodeVersion": hadoop["codeVersion"],
        "hadoopParameters": hadoop["parameters"],
        "sparkParameters": manifest["parameters"],
        "windows": [{k: w[k] for k in keep} for w in summary["windows"]],
        "outputs": [{k: o.get(k) for k in ("name", "rows", "files", "contractViolations")} for o in summary["outputs"]],
        "statistics": {k: stats[k] for k in (
            "researchersByIdSource", "identityGroupsByStatus", "identityConflicts", "identityConflictsByReason",
            "integrityRejectsByReason", "selfPairsDropped", "wtInvariant")},
        "loadManifests": {},
        "erRunId": er["runId"],
        "erDecisionFileLines": {},
        "semanticExportFiles": export["files"],
    }
    for target in ("dynamodb", "neptune", "s3", "s3vectors-input"):
        tables = load(spark + "load-manifests/target=%s/run_id=*/load-manifest.json" % target)["tables"]
        facts["loadManifests"][target] = {t["tableName"]: t["rowCount"] for t in tables}
    for outcome in ("accepted", "conflict", "rejected", "unresolved"):
        path = one(os.path.join(pipeline, "er/run_id=*/decisions/%s.jsonl" % outcome))
        facts["erDecisionFileLines"][outcome] = count_lines(path)
    facts["sourceSha256"] = sources
    return facts


# Statements by the human operator that no raw file backs, or that raw files only partly back.
# Source: the phase-16-partB work order given to experiment-engineer, and human-notes.md.
OPERATOR_FACTS = [
    ("emr", "EMR attempt ended TERMINATED_WITH_ERRORS because the service role lacks ec2:CreateVpcEndpoint; not retried",
     "work order; emr-failure json backs state and reason"),
    ("deploy", "plan dev-83eadcc applied with 0 stateful replacements; deploy.sh pushed SHA-tagged images (revision 12)",
     "work order; plan summary and deploy record back counts and revision"),
    ("dynamo", "DynamoDB load streams at about 2,000 items per minute from one laptop client; partial at the deadline",
     "work order and human-notes; no raw file records a rate"),
    ("embeddings", "IngestMain with Voyage voyage-4-lite into S3 Vectors, --limit 10000; final count TODO (human)",
     "work order and human-notes; no raw log"),
    ("rag-limits", "SCHOLARCHAIN_RAG_ MAX_UNTRUSTED_CODE_POINTS=1000, MAX_ABSTRACT_CODE_POINTS=4000, MAX_TOKENS=512, "
     "CHUNK_TOKENS=256, CHUNK_OVERLAP_TOKENS=32, set by hand", "human-notes; no raw file"),
    ("neptune", "cluster found STOPPED; rds:StartDBCluster denied by the organization SCP; instructor emailed",
     "work order and current human-notes; no raw file. An earlier version of human-notes read by this agent said "
     "'started by hand 2026-11-29T21:42:58Z'; that line was replaced during this work order"),
    ("readyz", "services fail /readyz only on the neptune check; the ECS circuit breaker kept them on revision 10",
     "work order and current human-notes; no raw file. The deploy record lists revision 12 (previous 10)"),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--pipeline", required=True)
    args = parser.parse_args()
    raw = os.path.join(EXPERIMENTS_DIR, "evaluation", "raw", args.run_id)
    os.makedirs(raw)

    with open(os.path.join(raw, "EVIDENCE_SHA256SUMS"), "x") as handle:
        for name in evidence_files(REPO):
            handle.write("%s  %s\n" % (sha256_file(os.path.join(REPO, name)), name))
    with open(os.path.join(raw, "local-pipeline-facts.json"), "x") as handle:
        json.dump(local_facts(os.path.abspath(args.pipeline)), handle, indent=1, sort_keys=True)
        handle.write("\n")
    with open(os.path.join(raw, "operator-facts.json"), "x") as handle:
        json.dump([dict(zip(("topic", "statement", "backing"), row)) for row in OPERATOR_FACTS], handle, indent=1)
        handle.write("\n")
    environment = dict(os.environ, SC_REPO=REPO)
    for script, name in ((os.path.join(REPO_BIN, "factory_extract.py"), "factory-phase-00-15"),
                         (os.path.join(HERE, "part_b_factory.py"), "factory-phase-16-17")):
        subprocess.run([sys.executable, "-B", script, "--out", os.path.join(raw, name)],
                       check=True, stdout=subprocess.DEVNULL, env=environment)

    lines = []
    for dirpath, _, files in os.walk(raw):
        for name in files:
            path = os.path.join(dirpath, name)
            lines.append("%s  %s\n" % (sha256_file(path), os.path.relpath(path, raw)))
    with open(os.path.join(raw, "SHA256SUMS"), "x") as handle:
        handle.writelines(sorted(lines, key=lambda line: line.split("  ", 1)[1]))
    print("raw: " + raw)


if __name__ == "__main__":
    main()
