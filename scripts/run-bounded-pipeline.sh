#!/usr/bin/env bash
# run-bounded-pipeline.sh - run the Hadoop (and optionally Spark) pipeline, locally or on EMR.
#
#   scripts/run-bounded-pipeline.sh --local [--name <run name>] [--stages hadoop[,spark]]
#   scripts/run-bounded-pipeline.sh --local --input-root <dir> [--name <run name>]
#                                   [--stages hadoop[,er][,spark]] [--heap <n>g]
#                                   [--stage-timeout <seconds>] [--decided-at <ISO instant>]
#                                   [--match-decisions <ER run dir>]
#   scripts/run-bounded-pipeline.sh --env dev [--stages hadoop|spark|hadoop,spark]
#                                   [--git-sha <sha>] [--wait-timeout <seconds>]
#                                   [--profile <name>] [--region <region>]
#
# --local: no AWS. Runs the packaged-source drivers through sbt on the committed samples
#          (datasets/samples), writing under target/pipeline-local/<name>/ (git-ignored).
#          The spark stage uses modules/spark/config/local-run.properties exactly as the Spark
#          module documents (its input root and run ID must exist from an earlier hadoop run).
# --local --input-root <dir>: no AWS. Reads a real raw root laid out exactly like the S3 raw
#          zone: <dir>/<dblp|openalex|orcid|crossref>/snapshot=<YYYY-MM-DD>/<file>, one DBLP
#          XML file, the DTD beside it (or SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH). Symbolic links
#          are refused (use hard links or copies). Outputs: <name>/{hadoop,er,spark}; the
#          default name is real-<sha>.
#            er stage   entity resolution on this run's Hadoop output with adjudicator "off"
#                       (no model call) and the er-v1 thresholds file. It runs automatically
#                       before spark unless --match-decisions names an existing ER run dir.
#                       --decided-at defaults to the HEAD commit time (reproducible).
#            spark      local-run.properties for the algorithm values; input, decision, output
#                       and checkpoint locations point into this run; shuffle partitions 32.
#          --heap sets -Xmx of the Hadoop, ER and Spark JVMs (default 4g; ER and Spark on the
#          real input at 30000 works are proven only with --heap 5g, 4g is unverified).
#          --stage-timeout bounds each stage (default 21600 s; 3600 s without --input-root).
#          Settings passed through from the environment (defaults: SCHOLARCHAIN_ENV=dev,
#          dev.conf): DBLP_SUBSET_MAX_WORKS, DBLP_SUBSET_RECORD_TYPES, DBLP_SUBSET_START_YEAR,
#          DBLP_SUBSET_END_YEAR, SCHOLARCHAIN_HADOOP_* (reducers default 8),
#          SCHOLARCHAIN_SPARK_SHUFFLE_PARTITIONS. An interrupted Hadoop job leaves output that
#          the driver refuses to reuse: choose a new --name.
# --env:   cloud run through the Step Functions state machine created by Terraform when
#          enable_emr=true. The jars are built from the clean HEAD (sbt packageJobs), uploaded to
#          the artifacts bucket under jobs/<git sha>/, and the execution is bounded by the state
#          machine's per-step timeouts and by this script's --wait-timeout. The input volume is
#          bounded by the configured DBLP_SUBSET_MAX_WORKS and the raw prefixes, never here.
#          --stages (default hadoop,spark) sends the input field "stage" for a single stage;
#          the run record lists the stages that were requested. Entity resolution is not a
#          cloud stage: run it between a hadoop and a spark execution.
#
# The cluster itself is never created or resized here: it must already exist (enable_emr).
#
# Required environment variables: none for --local. For --env: SCHOLARCHAIN_APPROVED_ENVS (set
#   by the human; must list --env). AWS credentials come from the standard chain or --profile
#   (AWS_PROFILE). Bucket names are derived from the Terraform naming convention
#   scholarchain-<env>-<area>-<account>-<region>; SC_ARTIFACTS_BUCKET, SC_RAW_BUCKET and
#   SC_CURATED_BUCKET override them.
# Region: --region, else AWS_REGION, AWS_DEFAULT_REGION, or the profile's configured Region
#   (cloud only); there is no built-in default.
# Exit codes: 0 pipeline succeeded, 1 refused or failed (the execution is stopped at the wait
#   timeout), 2 usage error, 130/143 interrupted by INT/TERM (the cloud path still stops the Step
#   Functions execution and writes the run record before exiting).
# Human approval points (cloud): the EMR cost and bounds (cluster size, managed-scaling limits,
#   per-step timeouts, --wait-timeout) and the approved environment list, before /run-pipeline.
# Evidence: build/pipeline-run-<name>.json with the dataset snapshots, the commit SHA, the run
#   IDs (execution ARN and name), the configuration (stages, step arguments, timeouts) and the
#   output S3 prefixes or local directories, plus start and end UTC times and final status.
#   datasetSnapshots.<dataset> holds the run's snapshot=<label> value(s) in "date", a "basis",
#   a "snapshots" list with the files, and the manifest's full-corpus date and label under
#   "sourceSnapshot" (not what was run). --env: from the manifest's real_data_run_snapshots
#   (the declared input, not proof of the bucket contents). --local --input-root: from the
#   files listed under that root. --local on the samples: no snapshot label.
#   --local --input-root configuration.dblpMaxWorks: with the hadoop stage, the setting passed
#   to it ("dev.conf" if unset); without it, the value in the reused Hadoop output's run
#   manifest, else "unknown".
#   --local --input-root provenance: configuration.matchDecisions is the decision directory the
#   Spark stage was given (null if it was not started) and matchDecisionsSource says whether it
#   came from --match-decisions or this run's er stage; erAdjudicator is "off" if the er stage
#   ran here, else "not run" (how external decisions were adjudicated is not recorded);
#   reusedHadoopOutput names the earlier Hadoop output when the hadoop stage was not requested.
#   outputs lists only the stages of a successful run. A FAILED record also gives
#   requestedMatchDecisions, and lists the hadoop directory only if requested and present.
# Rollback behavior: none for data. A run writes under a prefix keyed by the commit SHA and
#   never overwrites an earlier run's prefix; a run that exceeds --wait-timeout is stopped.
# Signals and failures (cloud): an EXIT/TERM/INT trap stops the Step Functions execution if it is
#   still RUNNING (idempotent, 30 s timeout per call) and writes the run record with the status
#   (SUCCEEDED, STOPPED_AT_WAIT_TIMEOUT, STOPPED_ON_ERROR_OR_SIGNAL, STOP_FAILED_STILL_RUNNING,
#   UNKNOWN or the Step Functions status). If the stop call itself fails the record says so and
#   the human must stop the execution (its ARN is in the record and on the EXECUTION_ARN line).
# Needs python3 with PyYAML (preflight-checked) to write the run record.

# Each local stage exports its settings inside its own ( ... ) subshell on purpose.
# shellcheck disable=SC2030,SC2031
set -euo pipefail
IFS=$'\n\t'

# shellcheck source=lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"

MODE=""
ENV_NAME=""
RUN_NAME=""
STAGES=""
INPUT_ROOT=""
HEAP=""
STAGE_TIMEOUT=""
ER_DECIDED_AT=""
MATCH_DECISIONS=""
GIT_SHA=""
SC_PROFILE=""
SC_REGION=""
WAIT_TIMEOUT=14400
POLL_SECONDS=30

# shellcheck disable=SC2034  # SC_PROFILE is read by aws_call in lib/common.sh
while [[ $# -gt 0 ]]; do
  case "$1" in
    --local) MODE="local"; shift ;;
    --env) ENV_NAME="${2:?--env needs a value}"; MODE="cloud"; shift 2 ;;
    --name) RUN_NAME="${2:?--name needs a value}"; shift 2 ;;
    --stages) STAGES="${2:?--stages needs hadoop[,er][,spark]}"; shift 2 ;;
    --input-root) INPUT_ROOT="${2:?--input-root needs a directory}"; shift 2 ;;
    --heap) HEAP="${2:?--heap needs a size such as 4g}"; shift 2 ;;
    --stage-timeout) STAGE_TIMEOUT="${2:?--stage-timeout needs seconds}"; shift 2 ;;
    --decided-at) ER_DECIDED_AT="${2:?--decided-at needs an ISO instant}"; shift 2 ;;
    --match-decisions) MATCH_DECISIONS="${2:?--match-decisions needs a directory}"; shift 2 ;;
    --git-sha) GIT_SHA="${2:?--git-sha needs a value}"; shift 2 ;;
    --wait-timeout) WAIT_TIMEOUT="${2:?--wait-timeout needs seconds}"; shift 2 ;;
    --profile) SC_PROFILE="${2:?--profile needs a value}"; shift 2 ;;
    --region) SC_REGION="${2:?--region needs a value}"; shift 2 ;;
    -h | --help) print_help ;;
    *) usage_error "unknown argument: $1" ;;
  esac
done

[[ -n "$MODE" ]] || usage_error "give --local or --env <name>"
[[ -z "$STAGES" || "$STAGES" =~ ^(hadoop|er|spark)(,(hadoop|er|spark))*$ ]] ||
  usage_error "--stages is a comma list of hadoop, er, spark"
[[ "$WAIT_TIMEOUT" =~ ^[0-9]+$ ]] || usage_error "--wait-timeout must be a number of seconds"
if [[ "$MODE" == "cloud" ]]; then
  [[ -z "$INPUT_ROOT$HEAP$STAGE_TIMEOUT$ER_DECIDED_AT$MATCH_DECISIONS" ]] ||
    usage_error "--input-root, --heap, --stage-timeout, --decided-at and --match-decisions are for --local only"
  [[ -n "$STAGES" ]] || STAGES="hadoop,spark"
  [[ "$STAGES" == "hadoop" || "$STAGES" == "spark" || "$STAGES" == "hadoop,spark" ]] ||
    usage_error "--stages with --env is hadoop, spark or hadoop,spark (er is not a cloud stage)"
else
  [[ -n "$STAGES" ]] || STAGES="hadoop"
  if [[ -z "$INPUT_ROOT" ]]; then
    [[ ",$STAGES," != *",er,"* && -z "$ER_DECIDED_AT$MATCH_DECISIONS" ]] ||
      usage_error "the er stage, --decided-at and --match-decisions need --input-root"
    [[ -n "$STAGE_TIMEOUT" ]] || STAGE_TIMEOUT=3600
  else
    [[ -n "$STAGE_TIMEOUT" ]] || STAGE_TIMEOUT=21600
    [[ -n "$HEAP" ]] || HEAP=4g
  fi
  [[ "$STAGE_TIMEOUT" =~ ^[1-9][0-9]*$ ]] || usage_error "--stage-timeout must be a number of seconds"
  [[ -z "$HEAP" || "$HEAP" =~ ^[1-9][0-9]*[mg]$ ]] || usage_error "--heap must look like 4g or 4096m"
  [[ -z "$ER_DECIDED_AT" || "$ER_DECIDED_AT" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] ||
    usage_error "--decided-at must be YYYY-MM-DDTHH:MM:SSZ"
fi
[[ "$MODE" == "local" ]] || resolve_region
require_cmd git timeout python3
# The run record needs PyYAML; fail before any work rather than after a long run.
python3 -I -c 'import yaml' 2>/dev/null || die "python3 module 'yaml' (PyYAML) is required to write the run record; install it first"

# write_run_record <file> <name> <started> <status> <stages> <run ids json> <config json> <outputs json>
# Writes the run record (dataset snapshots: see "Evidence" in the header). The globals INPUT_ROOT
# and INPUT_FILES_JSON (set by check_input_root) select the local --input-root form.
write_run_record() {
  mkdir -p "$SC_BUILD_DIR"
  python3 -I - "$SC_REPO_ROOT/datasets/dataset-manifest.yaml" "$@" "$INPUT_ROOT" "${INPUT_FILES_JSON:-[]}" <<'PY'
import json
import sys

import yaml

manifest, out, name, mode, sha, started, ended, status, stages, run_ids, config, outputs, region = sys.argv[1:14]
input_root, input_files = sys.argv[14], json.loads(sys.argv[15])
doc = yaml.safe_load(open(manifest))
snapshots = {}
for ds in doc.get("selected_datasets", []):
    entry = doc["datasets"].get(ds) or {}
    source = entry.get("snapshot") or {}
    if mode == "cloud":
        basis = ("declared input (manifest real_data_run_snapshots); "
                 "not proof of the raw bucket contents")
        used = entry.get("real_data_run_snapshots") or []
    elif input_root:
        basis = ("files listed under --input-root; a stage that reuses earlier output "
                 "does not re-read or re-verify them")
        by_label = {}
        for rel in input_files:
            dataset, segment, file_name = rel.split("/")
            if dataset == ds:
                by_label.setdefault(segment.split("=", 1)[1], []).append(file_name)
        used = [{"snapshot": label, "files": names} for label, names in sorted(by_label.items())]
    else:
        basis = "committed samples (datasets/samples); no raw-zone snapshot label"
        used = []
    # "date" (read by experiments/bin) is the run's own label(s), never the full-corpus date.
    snapshots[ds] = {
        "date": ", ".join(str(item["snapshot"]) for item in used) or None,
        "basis": basis,
        "snapshots": used,
        "sourceSnapshot": {"date": source.get("date"), "label": source.get("label")},
    }
record = {
    "name": name, "mode": mode, "commitSha": sha, "region": region or None,
    "startedAtUtc": started, "endedAtUtc": ended, "status": status,
    "stages": stages.split(","),
    "datasetSnapshots": snapshots,
    "runIds": json.loads(run_ids),
    "configuration": json.loads(config),
    "outputs": json.loads(outputs),
}
with open(out, "w") as fh:
    json.dump(record, fh, indent=2, default=str)
    fh.write("\n")
PY
}

local_done=true
# local_failed <name> <sha> <started> <out>: EXIT trap of the local run; writes a FAILED record
# unless the run completed.
local_failed() {
  local rc=$?
  [[ "$local_done" == true ]] && return 0
  set +e
  local outputs="{}" requested used
  [[ ",$STAGES," != *",hadoop,"* || ! -d "$SC_REPO_ROOT/$4/hadoop" ]] ||
    outputs="{\"hadoop\": \"$SC_REPO_ROOT/$4/hadoop\"}"
  requested="$(python3 -I -c 'import json,sys; print(json.dumps(sys.argv[1] or None))' "${MATCH_DECISIONS:-}")"
  used="$(python3 -I -c 'import json,sys; print(json.dumps(sys.argv[1] or None))' "${USED_DECISIONS:-}")"
  write_run_record "$SC_BUILD_DIR/pipeline-run-$1.json" "$1" local "$2" "$3" "$(utc_now)" FAILED "$STAGES" \
    "{\"localRunName\": \"$1\"}" \
    "{\"stages\": \"$STAGES\", \"exitCode\": $rc, \"requestedMatchDecisions\": $requested, \"matchDecisions\": $used}" \
    "$outputs" "" ||
    warn "could not write the FAILED run record"
  return 0
}

# ---- local --input-root run -------------------------------------------------------------
LOCAL_DTD=""
INPUT_FILES_JSON="[]"

# check_input_root: the directory must be laid out exactly like the S3 raw zone, because the
# driver reads every matching file under it and silently ignores unknown names. Sets
# INPUT_ROOT (absolute), LOCAL_DTD and INPUT_FILES_JSON.
check_input_root() {
  [[ -d "$INPUT_ROOT" ]] || die "--input-root is not a directory: $INPUT_ROOT"
  INPUT_ROOT="$(realpath -e -- "$INPUT_ROOT")"
  [[ "$INPUT_ROOT" =~ ^[A-Za-z0-9._/+-]+$ ]] || die "--input-root path may contain only letters, digits, . _ + - /"
  local links files f rel ds xml=0 dtds=0 dtd="" names=""
  links="$(find "$INPUT_ROOT" -type l -print)" || die "cannot list $INPUT_ROOT"
  [[ -z "$links" ]] || die "symbolic links under --input-root are refused (use hard links or copies): $links"
  files="$(find "$INPUT_ROOT" -type f -print | LC_ALL=C sort)" || die "cannot list $INPUT_ROOT"
  [[ -n "$files" ]] || die "--input-root holds no file"
  while IFS= read -r f; do
    rel="${f#"$INPUT_ROOT"/}"
    [[ "$rel" =~ ^(dblp|openalex|orcid|crossref)/snapshot=[0-9]{4}-[0-9]{2}-[0-9]{2}/[A-Za-z0-9._+-]+$ ]] ||
      die "not the raw layout <dataset>/snapshot=<YYYY-MM-DD>/<file>: $rel"
    ds="${rel%%/*}"
    [[ "$rel" != *.sha256 && "$rel" != *.md5 ]] || continue
    case "$ds:$rel" in
      dblp:*.xml | dblp:*.xml.gz | dblp:*.xml.bz2) xml=$((xml + 1)) ;;
      dblp:*.dtd) dtds=$((dtds + 1)); dtd="$f" ;;
      openalex:*.jsonl | openalex:*.jsonl.gz | openalex:*.jsonl.bz2) ;;
      crossref:*.jsonl | crossref:*.jsonl.gz | crossref:*.jsonl.bz2) ;;
      orcid:*.xml | orcid:*.xml.gz | orcid:*.xml.bz2) ;;
      *) die "the driver would silently ignore this file: $rel" ;;
    esac
    names="$names${names:+, }\"$rel\""
  done <<<"$files"
  [[ "$xml" -eq 1 ]] || die "expected exactly one DBLP XML file under $INPUT_ROOT/dblp, found $xml"
  if [[ -n "${SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH:-}" ]]; then
    LOCAL_DTD="$SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH"
  else
    [[ "$dtds" -eq 1 ]] || die "expected one *.dtd under $INPUT_ROOT/dblp (found $dtds), or set SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH"
    LOCAL_DTD="$dtd"
  fi
  for ds in openalex orcid crossref; do
    [[ "$files" == *"$INPUT_ROOT/$ds/snapshot="* ]] || warn "no $ds file under --input-root"
  done
  INPUT_FILES_JSON="[$names]"
}

# sbt_forked <project> <command>: a stage whose main runs in a forked JVM (hadoop, spark).
sbt_forked() {
  local project="$1" command="$2"
  local -a args=(-batch)
  [[ -z "$HEAP" ]] || args+=("set $project / Compile / run / javaOptions += \"-Xmx$HEAP\"")
  timeout --foreground "$STAGE_TIMEOUT" sbt "${args[@]}" "$command"
}

# single_er_run <er output root>: the one run_id=<hex> directory under it.
single_er_run() {
  local -a runs=()
  local d
  for d in "$1"/run_id=*; do
    [[ ! -d "$d" ]] || runs+=("$d")
  done
  [[ "${#runs[@]}" -eq 1 ]] ||
    die "expected exactly one ER run under $1, found ${#runs[@]}; choose a new --name or pass --match-decisions"
  printf '%s' "${runs[0]}"
}

# run_er_stage <out>: entity resolution on this run's Hadoop output. ResolveSample runs inside
# the sbt JVM, so --heap is given to sbt itself. Adjudicator "off" calls no model; the tool
# still requires a complete LLM provider setting, so unused placeholders are given.
run_er_stage() {
  local out="$1" decided="$ER_DECIDED_AT"
  [[ -n "$decided" ]] ||
    decided="$(TZ=UTC git -C "$SC_REPO_ROOT" log -1 --date=format-local:%Y-%m-%dT%H:%M:%SZ --format=%cd)"
  step "local entity-resolution stage (adjudicator off, decided-at $decided) -> $out/er"
  (
    cd "$SC_REPO_ROOT"
    local line
    while IFS= read -r line; do
      [[ -z "$line" || "$line" == \#* ]] && continue
      export "${line?}"
    done <modules/entity-resolution/config/er-v1-thresholds.properties
    export SCHOLARCHAIN_ENV=dev SCHOLARCHAIN_LLM_PROVIDER=bedrock \
      SYNTHESIS_MODEL_ID=unused-adjudicator-off VERIFICATION_MODEL_ID=unused-adjudicator-off
    timeout --foreground "$STAGE_TIMEOUT" sbt -batch "-J-Xmx$HEAP" \
      "entityResolution/runMain scholarchain.er.run.ResolveSample --hadoop-root $out/hadoop --output-root $out/er --adjudicator off --decided-at $decided --er-policy-properties modules/entity-resolution/config/er-v1-thresholds.properties"
  )
}

# run_real_spark <out> <sha> <decisions dir>: algorithm values from local-run.properties; every
# location points into this run. The fixed sample run ID of that file is dropped.
run_real_spark() {
  local out="$1" sha="$2" decisions="$3"
  local partitions="${SCHOLARCHAIN_SPARK_SHUFFLE_PARTITIONS:-32}"
  step "local Spark stage on $out/hadoop with decisions $decisions -> $out/spark"
  (
    cd "$SC_REPO_ROOT"
    local line
    while IFS= read -r line; do
      [[ -z "$line" || "$line" == \#* || "$line" == SCHOLARCHAIN_SPARK_* ]] && continue
      export "${line?}"
    done <modules/spark/config/local-run.properties
    unset SCHOLARCHAIN_SPARK_HADOOP_RUN_ID
    export SCHOLARCHAIN_SPARK_HADOOP_INPUT_ROOT="$out/hadoop" \
      SCHOLARCHAIN_SPARK_MATCH_DECISIONS_DIR="$decisions" \
      SCHOLARCHAIN_SPARK_OUTPUT_ROOT="$out/spark" \
      SCHOLARCHAIN_SPARK_CHECKPOINT_DIR="$out/spark-checkpoints" \
      SCHOLARCHAIN_SPARK_CHECKPOINT_INTERVAL="${SCHOLARCHAIN_SPARK_CHECKPOINT_INTERVAL:-3}" \
      SCHOLARCHAIN_SPARK_SHUFFLE_PARTITIONS="$partitions"
    sbt_forked sparkAnalytics \
      "sparkAnalytics/runMain scholarchain.spark.run.GraphPipeline --local --code-version $sha"
  )
}

# dblp_max_works <hadoop output root>: the cap to put in the run record. When this run includes
# the hadoop stage it is the setting passed to it (DBLP_SUBSET_MAX_WORKS, else "dev.conf").
# Otherwise the Hadoop output is reused and the current settings say nothing about it: the value
# comes from its run manifest(s), and is "unknown" if none is readable or they disagree.
dblp_max_works() {
  if [[ ",$STAGES," == *",hadoop,"* ]]; then
    printf '%s' "${DBLP_SUBSET_MAX_WORKS:-dev.conf}"
    return 0
  fi
  python3 -I - "$1" <<'PY'
import json
import pathlib
import sys

values = set()
for path in pathlib.Path(sys.argv[1]).glob("scholarchain/run_manifest/snapshot=*/run_id=*/run-manifest.json"):
    try:
        value = str(json.loads(path.read_text())["parameters"]["datasets.dblpSubset.maxWorks"])
    except (OSError, ValueError, KeyError, TypeError):
        value = "unknown"
    values.add(value if value.isascii() and value.isdigit() else "unknown")
print(values.pop() if len(values) == 1 else "unknown", end="")
PY
}

# run_real_stages <out> <sha>
# Sets for the run record: USED_ER_RAN (true once the er stage succeeded) and USED_DECISIONS
# (the decision directory handed to the Spark stage, empty if Spark was not started).
run_real_stages() {
  USED_ER_RAN=false
  USED_DECISIONS=""
  local out="$1" sha="$2" decisions="$MATCH_DECISIONS"
  local reducers="${SCHOLARCHAIN_HADOOP_NUM_REDUCERS:-8}"
  local name
  for name in DBLP_SUBSET_MAX_WORKS DBLP_SUBSET_RECORD_TYPES DBLP_SUBSET_START_YEAR DBLP_SUBSET_END_YEAR; do
    info "$name=${!name:-<unset: dev.conf>}"
  done
  info "reducers=$reducers heap=$HEAP stage-timeout=${STAGE_TIMEOUT}s dtd=$LOCAL_DTD"
  if [[ -n "$decisions" ]]; then
    [[ -d "$decisions/decisions" ]] || die "--match-decisions has no decisions/ directory: $decisions"
    decisions="$(realpath -e -- "$decisions")"
  fi

  if [[ ",$STAGES," == *",hadoop,"* ]]; then
    step "local Hadoop stage on $INPUT_ROOT -> $out/hadoop"
    (
      cd "$SC_REPO_ROOT"
      export SCHOLARCHAIN_ENV="${SCHOLARCHAIN_ENV:-dev}" \
        SCHOLARCHAIN_HADOOP_NUM_REDUCERS="$reducers" \
        SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH="$LOCAL_DTD"
      sbt_forked hadoop \
        "hadoop/runMain scholarchain.hadoop.driver.PipelineDriver --local --input-root $INPUT_ROOT --output-root $out/hadoop --code-version $sha"
    )
  fi

  if [[ ",$STAGES," == *",er,"* ]] || [[ ",$STAGES," == *",spark,"* && -z "$decisions" ]]; then
    run_er_stage "$out"
    USED_ER_RAN=true
  fi

  if [[ ",$STAGES," == *",spark,"* ]]; then
    [[ -n "$decisions" ]] || decisions="$(single_er_run "$SC_REPO_ROOT/$out/er")"
    USED_DECISIONS="$decisions"
    run_real_spark "$out" "$sha" "$decisions"
  fi
}

run_local() {
  require_cmd sbt
  local prefix="local"
  if [[ -n "$INPUT_ROOT" ]]; then
    require_cmd realpath find
    check_input_root
    prefix="real"
  fi
  [[ -n "$RUN_NAME" ]] || RUN_NAME="$prefix-$(head_sha)"
  [[ "$RUN_NAME" =~ ^[A-Za-z0-9._-]+$ ]] || die "--name may contain only letters, digits, . _ -"
  local out="target/pipeline-local/$RUN_NAME"
  local sha started
  sha="$(head_sha)"
  started="$(utc_now)"
  local_done=false
  # A failed or interrupted local run still leaves a record, with status FAILED.
  # shellcheck disable=SC2064  # values are fixed now on purpose
  trap "local_failed '$RUN_NAME' '$sha' '$started' '$out'" EXIT

  local config outputs
  if [[ -n "$INPUT_ROOT" ]]; then
    run_real_stages "$out" "$sha"
    local max_works
    max_works="$(dblp_max_works "$SC_REPO_ROOT/$out/hadoop")"
    # Provenance: name only what this run consumed and what it produced.
    local er_state="not run" used_json source_json="null" reused_json="null" produced=""
    [[ "$USED_ER_RAN" != true ]] || er_state="off"
    used_json="$(python3 -I -c 'import json,sys; print(json.dumps(sys.argv[1] or None))' "$USED_DECISIONS")"
    if [[ -n "$USED_DECISIONS" ]]; then
      source_json="\"er stage of this run\""
      [[ -z "$MATCH_DECISIONS" ]] || source_json="\"--match-decisions\""
    fi
    if [[ ",$STAGES," == *",hadoop,"* ]]; then
      produced="\"hadoop\": \"$SC_REPO_ROOT/$out/hadoop\""
    else
      reused_json="\"$SC_REPO_ROOT/$out/hadoop\""
    fi
    [[ "$USED_ER_RAN" != true ]] || produced+="${produced:+, }\"er\": \"$SC_REPO_ROOT/$out/er\""
    [[ ",$STAGES," != *",spark,"* ]] || produced+="${produced:+, }\"spark\": \"$SC_REPO_ROOT/$out/spark\""
    config="{\"stages\": \"$STAGES\", \"hadoopReducers\": \"${SCHOLARCHAIN_HADOOP_NUM_REDUCERS:-8}\", \"inputRoot\": \"$INPUT_ROOT\", \"inputFiles\": $INPUT_FILES_JSON, \"heap\": \"$HEAP\", \"dblpMaxWorks\": \"$max_works\", \"erAdjudicator\": \"$er_state\", \"matchDecisions\": $used_json, \"matchDecisionsSource\": $source_json, \"reusedHadoopOutput\": $reused_json, \"sparkConfig\": \"modules/spark/config/local-run.properties (locations overridden)\"}"
    outputs="{$produced}"
  else
    if [[ ",$STAGES," == *",hadoop,"* ]]; then
      step "local Hadoop stage on datasets/samples -> $out/hadoop"
      (
        cd "$SC_REPO_ROOT"
        export SCHOLARCHAIN_ENV=dev \
          SCHOLARCHAIN_HADOOP_NUM_REDUCERS=2 \
          SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH=datasets/samples/dblp/dblp-2023-06-28.dtd
        sbt_forked hadoop \
          "hadoop/runMain scholarchain.hadoop.driver.PipelineDriver --local --input-root datasets/samples --output-root $out/hadoop --code-version $sha"
      )
    fi

    if [[ ",$STAGES," == *",spark,"* ]]; then
      step "local Spark stage with modules/spark/config/local-run.properties"
      (
        cd "$SC_REPO_ROOT"
        local line
        while IFS= read -r line; do
          [[ -z "$line" || "$line" == \#* ]] && continue
          export "${line?}"
        done <modules/spark/config/local-run.properties
        sbt_forked sparkAnalytics \
          "sparkAnalytics/runMain scholarchain.spark.run.GraphPipeline --local --code-version $sha"
      )
    fi
    config="{\"stages\": \"$STAGES\", \"hadoopReducers\": 2, \"inputRoot\": \"datasets/samples\", \"sparkConfig\": \"modules/spark/config/local-run.properties\"}"
    outputs="{}"
    [[ ",$STAGES," != *",hadoop,"* ]] || outputs="{\"hadoop\": \"$SC_REPO_ROOT/$out/hadoop\"}"
  fi
  local_done=true
  local record="$SC_BUILD_DIR/pipeline-run-$RUN_NAME.json"
  write_run_record "$record" "$RUN_NAME" local "$sha" "$started" "$(utc_now)" SUCCEEDED "$STAGES" \
    "{\"localRunName\": \"$RUN_NAME\"}" "$config" "$outputs" ""
  info "PIPELINE_RUN_RECORD=$record"
  step "local run complete: outputs under $SC_REPO_ROOT/$out"
}

# ---- cloud run bookkeeping: shared by the normal path and the EXIT/TERM/INT trap ----
C_EXEC_ARN=""
C_EXEC_NAME=""
C_STARTED=""
C_MACHINE_ARN=""
C_PREFIX=""
C_BUCKET_ARTIFACTS=""
C_BUCKET_RAW=""
C_BUCKET_CURATED=""
C_RECORD=""
C_STATUS="UNKNOWN"
C_REASON=""
C_FINALIZED=false
C_INPUT=""

# cloud_finalize: idempotent. If the Step Functions execution is still RUNNING (wait timeout,
# error, or signal) it is stopped (30 s timeout per call), then the run record is written with the
# resulting status. Safe to call from the trap and from the normal path; the second call is a no-op.
cloud_finalize() {
  [[ "$C_FINALIZED" == false && -n "$C_EXEC_ARN" ]] || return 0
  C_FINALIZED=true
  local st="" rc=0
  case "$C_STATUS" in
    SUCCEEDED | FAILED | TIMED_OUT | ABORTED) st="$C_STATUS" ;;
    *) st="$(SC_AWS_TIMEOUT=30 aws_call stepfunctions describe-execution --execution-arn "$C_EXEC_ARN" \
      --query status --output text 2>/dev/null)" || st="" ;;
  esac
  if [[ "$st" == "RUNNING" ]]; then
    [[ -n "$C_REASON" ]] || C_REASON="error-or-signal"
    warn "stopping the Step Functions execution $C_EXEC_ARN ($C_REASON)"
    if SC_AWS_TIMEOUT=30 aws_call stepfunctions stop-execution --execution-arn "$C_EXEC_ARN" \
      --cause "run-bounded-pipeline: $C_REASON" >/dev/null; then
      if [[ "$C_REASON" == "wait-timeout" ]]; then C_STATUS="STOPPED_AT_WAIT_TIMEOUT"; else C_STATUS="STOPPED_ON_ERROR_OR_SIGNAL"; fi
    else
      C_STATUS="STOP_FAILED_STILL_RUNNING"
      warn "stop-execution FAILED; stop it by hand: aws stepfunctions stop-execution --execution-arn $C_EXEC_ARN"
    fi
  elif [[ -n "$st" ]]; then
    C_STATUS="$st"
  else
    C_STATUS="UNKNOWN"
    warn "could not read the execution status; check $C_EXEC_ARN by hand"
  fi
  write_run_record "$C_RECORD" "$C_EXEC_NAME" cloud "$GIT_SHA" "$C_STARTED" "$(utc_now)" "$C_STATUS" "$STAGES" \
    "{\"executionArn\": \"$C_EXEC_ARN\", \"executionName\": \"$C_EXEC_NAME\"}" \
    "{\"stateMachineArn\": \"$C_MACHINE_ARN\", \"waitTimeoutSeconds\": $WAIT_TIMEOUT, \"pollSeconds\": $POLL_SECONDS, \"jars\": \"s3://$C_BUCKET_ARTIFACTS/$C_PREFIX/\", \"stepInputIsRecorded\": \"executionArn input\", \"stopReason\": \"$C_REASON\"}" \
    "{\"hadoop\": \"s3://$C_BUCKET_CURATED/hadoop/$GIT_SHA/\", \"artifacts\": \"s3://$C_BUCKET_ARTIFACTS/$C_PREFIX/\", \"rawInput\": \"s3://$C_BUCKET_RAW/\"}" \
    "$SC_REGION" || rc=$?
  [[ "$rc" -eq 0 ]] || warn "could not write the run record $C_RECORD (status was $C_STATUS)"
  return "$rc"
}

# cloud_exit <exit status>: EXIT trap of the cloud run (TERM and INT convert to exit 143/130 first).
cloud_exit() {
  local rc="$1"
  trap - EXIT TERM INT
  set +e
  [[ -z "$C_INPUT" ]] || rm -f "$C_INPUT"
  cloud_finalize || { [[ "$rc" -ne 0 ]] || rc=1; }
  exit "$rc"
}

run_cloud() {
  validate_env_name "$ENV_NAME"
  require_cmd aws sbt python3
  step "refuse a dirty tree and an unapproved environment"
  require_clean_tree
  require_approved_env "$ENV_NAME"
  local head
  head="$(head_sha)"
  [[ -n "$GIT_SHA" ]] || GIT_SHA="$head"
  [[ "$GIT_SHA" == "$head" ]] || die "--git-sha $GIT_SHA is not HEAD ($head)"

  step "resolve the account, buckets and state machine"
  local account bucket_artifacts bucket_raw bucket_curated machine_arn
  account="$(account_id)"
  [[ "$account" =~ ^[0-9]{12}$ ]] || die "could not resolve the AWS account"
  bucket_artifacts="$(bucket_name "$ENV_NAME" artifacts "$account")"
  bucket_raw="$(bucket_name "$ENV_NAME" raw "$account")"
  bucket_curated="$(bucket_name "$ENV_NAME" curated "$account")"
  machine_arn="arn:aws:states:$SC_REGION:$account:stateMachine:scholarchain-$ENV_NAME-bounded-pipeline"
  retry 3 aws_call stepfunctions describe-state-machine --state-machine-arn "$machine_arn" >/dev/null ||
    die "state machine not found: $machine_arn (apply with enable_emr=true first, human-only)"

  step "package the jobs from HEAD ($GIT_SHA)"
  (cd "$SC_REPO_ROOT" && timeout --foreground 3600 sbt -batch packageJobs)
  local hadoop_jar spark_jar
  hadoop_jar="$(newest_file "$SC_REPO_ROOT/modules/hadoop/target" 'scholarchain-hadoop-assembly-*.jar')"
  spark_jar="$(newest_file "$SC_REPO_ROOT/modules/spark/target" 'scholarchain-spark-analytics-assembly-*.jar')"
  [[ -f "$hadoop_jar" && -f "$spark_jar" ]] || die "assembly jars not found after packageJobs"

  step "upload the jars to s3://$bucket_artifacts/jobs/$GIT_SHA/ (idempotent: same key, same file)"
  local prefix="jobs/$GIT_SHA"
  retry 3 aws_call s3 cp "$hadoop_jar" "s3://$bucket_artifacts/$prefix/$(basename "$hadoop_jar")" --only-show-errors
  retry 3 aws_call s3 cp "$spark_jar" "s3://$bucket_artifacts/$prefix/$(basename "$spark_jar")" --only-show-errors

  step "start the bounded execution (not retried: a second start would be a second run)"
  local input exec_name started
  started="$(utc_now)"
  exec_name="run-$GIT_SHA-$(date -u +%Y%m%dT%H%M%SZ)"
  input="$(mktemp)"
  C_INPUT="$input"
  python3 -I - "$input" "$bucket_artifacts" "$prefix" "$(basename "$hadoop_jar")" "$(basename "$spark_jar")" \
    "$bucket_raw" "$bucket_curated" "$GIT_SHA" "$STAGES" <<'PY'
import json
import sys

out, artifacts, prefix, hjar, sjar, raw, curated, sha, stages = sys.argv[1:10]
# "hadoop jar" opens its jar as a local file, so the step copies it from S3 first. The jar's
# manifest names the main class: a class name here would reach the driver as an argument.
# The shell text is constant; every value is a positional parameter, never part of it.
fetch_and_run = (
    'set -euo pipefail; dir="$(mktemp -d)"; trap \'rm -rf -- "$dir" || true\' EXIT; '
    'timeout 600 aws s3 cp "$1" "$dir/job.jar" --only-show-errors; shift; '
    'hadoop jar "$dir/job.jar" "$@"'
)
doc = {
    "hadoopStepArgs": [
        "bash", "-c", fetch_and_run, "hadoop-step", f"s3://{artifacts}/{prefix}/{hjar}",
        "--input-root", f"s3://{raw}/", "--output-root", f"s3://{curated}/hadoop/{sha}/",
        "--code-version", sha,
    ],
    "sparkStepArgs": [
        "spark-submit", "--deploy-mode", "cluster",
        "--class", "scholarchain.spark.run.GraphPipeline",
        f"s3://{artifacts}/{prefix}/{sjar}", "--code-version", sha,
    ],
}
# No "stage" field means both steps (the state machine's SelectStages choice).
if stages != "hadoop,spark":
    doc["stage"] = stages
json.dump(doc, open(out, "w"))
PY
  # The execution ARN is derivable from the name, so a signal that arrives before start-execution
  # returns can still find and stop the execution.
  C_EXEC_ARN="arn:aws:states:$SC_REGION:$account:execution:scholarchain-$ENV_NAME-bounded-pipeline:$exec_name"
  C_EXEC_NAME="$exec_name"
  C_STARTED="$started"
  C_MACHINE_ARN="$machine_arn"
  C_PREFIX="$prefix"
  C_BUCKET_ARTIFACTS="$bucket_artifacts"
  C_BUCKET_RAW="$bucket_raw"
  C_BUCKET_CURATED="$bucket_curated"
  C_RECORD="$SC_BUILD_DIR/pipeline-run-$ENV_NAME-$exec_name.json"
  C_STATUS="UNKNOWN"
  trap 'cloud_exit $?' EXIT
  trap 'exit 143' TERM
  trap 'exit 130' INT
  local exec_arn
  exec_arn="$(aws_call stepfunctions start-execution --state-machine-arn "$machine_arn" --name "$exec_name" \
    --input "file://$input" --query executionArn --output text)"
  C_EXEC_ARN="$exec_arn"
  C_STATUS="RUNNING"
  info "EXECUTION_ARN=$exec_arn"

  step "wait for the execution (poll every ${POLL_SECONDS}s, give up after ${WAIT_TIMEOUT}s)"
  local waited=0 status=""
  while [[ "$waited" -lt "$WAIT_TIMEOUT" ]]; do
    status="$(retry 3 aws_call stepfunctions describe-execution --execution-arn "$exec_arn" --query status --output text)"
    C_STATUS="$status"
    info "status: $status (${waited}s)"
    [[ "$status" != "RUNNING" ]] && break
    sleep "$POLL_SECONDS"
    waited=$((waited + POLL_SECONDS))
  done
  if [[ "$status" == "RUNNING" || -z "$status" ]]; then
    warn "still running after ${WAIT_TIMEOUT}s; stopping the execution"
    C_REASON="wait-timeout"
  fi

  step "stop if still running, then record the run"
  cloud_finalize
  info "PIPELINE_RUN_RECORD=$C_RECORD"
  [[ "$C_REASON" != "wait-timeout" ]] || die "execution stopped at the wait timeout"
  [[ "$C_STATUS" == "SUCCEEDED" ]] || die "execution ended with status $C_STATUS ($exec_arn)"
  step "pipeline succeeded (stages $STAGES); Hadoop output root s3://$bucket_curated/hadoop/$GIT_SHA/"
}

case "$MODE" in
  local) run_local ;;
  cloud) run_cloud ;;
esac
