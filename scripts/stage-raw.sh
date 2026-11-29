#!/usr/bin/env bash
# stage-raw.sh - put verified local files into the S3 raw zone, for ONE dataset and ONE
# snapshot date. HUMAN ONLY: it writes to S3. Agents never execute it.
#
#   scripts/stage-raw.sh --env dev --dataset <dblp|openalex|orcid|crossref>
#                        --snapshot <YYYY-MM-DD> --file <path> [--file <path> ...]
#                        [--profile <name>] [--region <region>] [--dry-run]
#
# Layout written (the layout PipelineDriver reads under s3://<raw bucket>/):
#   <dataset>/snapshot=<YYYY-MM-DD>/<file name>
#   <dataset>/snapshot=<YYYY-MM-DD>/<file name>.sha256   ("<hex>  <file name>")
# File names are checked, because the driver silently ignores unknown ones: dblp *.xml[.gz|
# .bz2] or *.dtd; openalex and crossref *.jsonl[.gz|.bz2]; orcid *.xml[.gz|.bz2]. A calendar
# date in a data file name must equal --snapshot.
#
# Verification before any upload: the sha256 of each file must equal the one recorded in
# <file>.sha256 beside it (written by the full download), or, for a file under
# datasets/samples/, in datasets/samples/SHA256SUMS. A file with no recorded checksum is
# refused. S3 verifies the same sha256 on upload (full-object checksum, single PUT, so one
# file may be at most 5 GiB).
#
# Never overwrites: every target key must be absent, and each PUT carries --if-none-match '*'.
# dblp is also refused when the bucket already holds a DBLP XML under any key, because the
# driver reads all of them. For the other datasets existing objects are listed with a
# warning: the pipeline reads those too. After a partial failure, run again with only the
# --file arguments that were not staged.
#
# Output: every aws command is printed (AWS_CMD: lines) with the account ID masked as
# <account-id> (error text from the AWS CLI itself is not masked). Markers: ==> [stage-raw.sh] STEP: ..., SHA256 <hex> <file>, STAGED <key>
# sha256=<hex>. Record: build/raw-stage-<env>-<dataset>-<snapshot>-<UTC>.json (git-ignored).
# --dry-run: verifies the local files and prints the commands; makes no AWS call; exit 3.
#
# Required environment variables: SCHOLARCHAIN_APPROVED_ENVS (set by the human; must list
#   --env; not needed with --dry-run). Credentials come from the standard chain or --profile.
#   SC_RAW_BUCKET overrides the derived bucket scholarchain-<env>-raw-<account>-<region>.
#   SC_UPLOAD_TIMEOUT: seconds per upload (default 3600).
# Region: --region, else AWS_REGION, AWS_DEFAULT_REGION or the profile's Region; no default.
# Exit codes: 0 all files staged, 1 refused or failed, 2 usage error, 3 dry run.
# Human approval points: the human runs it. Rollback behavior: none; it never deletes.

set -euo pipefail
IFS=$'\n\t'

# shellcheck source=lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"

ENV_NAME=""
DATASET=""
SNAPSHOT=""
SC_PROFILE=""
SC_REGION=""
DRY_RUN=false
UPLOAD_TIMEOUT="${SC_UPLOAD_TIMEOUT:-3600}"
MAX_PUT_BYTES=5368709120
declare -a FILES=()

# shellcheck disable=SC2034  # SC_PROFILE is read by aws_call in lib/common.sh
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) ENV_NAME="${2:?--env needs a value}"; shift 2 ;;
    --dataset) DATASET="${2:?--dataset needs a value}"; shift 2 ;;
    --snapshot) SNAPSHOT="${2:?--snapshot needs YYYY-MM-DD}"; shift 2 ;;
    --file) FILES+=("${2:?--file needs a path}"); shift 2 ;;
    --profile) SC_PROFILE="${2:?--profile needs a value}"; shift 2 ;;
    --region) SC_REGION="${2:?--region needs a value}"; shift 2 ;;
    --dry-run) DRY_RUN=true; shift ;;
    -h | --help) print_help ;;
    *) usage_error "unknown argument: $1" ;;
  esac
done

[[ -n "$ENV_NAME" ]] || usage_error "--env is required"
[[ "$DATASET" =~ ^(dblp|openalex|orcid|crossref)$ ]] || usage_error "--dataset must be dblp, openalex, orcid or crossref"
[[ "$SNAPSHOT" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || usage_error "--snapshot must be YYYY-MM-DD"
[[ "${#FILES[@]}" -gt 0 ]] || usage_error "give at least one --file"
[[ "$UPLOAD_TIMEOUT" =~ ^[1-9][0-9]*$ ]] || usage_error "SC_UPLOAD_TIMEOUT must be seconds"
validate_env_name "$ENV_NAME"
require_cmd git python3 sha256sum stat realpath date timeout
[[ "$(date -u -d "$SNAPSHOT" +%Y-%m-%d 2>/dev/null)" == "$SNAPSHOT" ]] || usage_error "--snapshot is not a calendar date"

PREFIX="$DATASET/snapshot=$SNAPSHOT"
SAMPLES_DIR="$SC_REPO_ROOT/datasets/samples"

# check_name <file name>: only names the driver reads for this dataset (plus the DTD).
check_name() {
  local name="$1"
  [[ "$name" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || die "unsafe file name: $name"
  case "$DATASET:$name" in
    dblp:*.dtd) return 0 ;;
    dblp:*.xml | dblp:*.xml.gz | dblp:*.xml.bz2) ;;
    openalex:*.jsonl | openalex:*.jsonl.gz | openalex:*.jsonl.bz2) ;;
    crossref:*.jsonl | crossref:*.jsonl.gz | crossref:*.jsonl.bz2) ;;
    orcid:*.xml | orcid:*.xml.gz | orcid:*.xml.bz2) ;;
    *) die "the pipeline would ignore '$name' for dataset $DATASET" ;;
  esac
  # An ORCID iD is not a date; only a full YYYY-MM-DD is compared.
  if [[ "$name" =~ (^|[^0-9])([0-9]{4}-[0-9]{2}-[0-9]{2})([^0-9]|$) ]]; then
    [[ "${BASH_REMATCH[2]}" == "$SNAPSHOT" ]] ||
      die "$name carries the date ${BASH_REMATCH[2]}, not --snapshot $SNAPSHOT"
  fi
}

# expected_sha256 <absolute path>: the recorded checksum, or nothing.
expected_sha256() {
  local path="$1" name rel
  name="$(basename "$path")"
  if [[ -f "$path.sha256" ]]; then
    awk -v n="$name" '{ f = $2; sub(/^\*/, "", f); sub(/^.*\//, "", f); if (f == n) { print $1; exit } }' "$path.sha256"
  elif [[ "$path" == "$SAMPLES_DIR/"* && -f "$SAMPLES_DIR/SHA256SUMS" ]]; then
    rel="${path#"$SAMPLES_DIR"/}"
    awk -v n="$rel" '{ f = $2; sub(/^\*/, "", f); if (f == n) { print $1; exit } }' "$SAMPLES_DIR/SHA256SUMS"
  fi
}

step "verify the local files against their recorded sha256 (nothing is uploaded yet)"
declare -a PATHS=() NAMES=() SHAS=() SIZES=()
declare -A SEEN=()
xml_count=0
for f in "${FILES[@]}"; do
  [[ -f "$f" ]] || die "not a file: $f"
  path="$(realpath -e -- "$f")"
  name="$(basename "$path")"
  check_name "$name"
  [[ -z "${SEEN[$name]:-}" ]] || die "file name given twice: $name"
  SEEN[$name]=1
  size="$(stat -c %s "$path")"
  [[ "$size" -gt 0 ]] || die "empty file: $path"
  [[ "$size" -le "$MAX_PUT_BYTES" ]] || die "$name is larger than the 5 GiB single-PUT limit"
  want="$(expected_sha256 "$path")"
  [[ "$want" =~ ^[0-9a-f]{64}$ ]] ||
    die "no recorded sha256 for $path (need $name.sha256 beside it, or a datasets/samples entry)"
  have="$(sha256_of "$path")"
  [[ "$have" == "$want" ]] || die "sha256 mismatch for $path: recorded $want, computed $have"
  printf 'SHA256 %s %s\n' "$have" "$name"
  if [[ "$DATASET" == "dblp" && "$name" != *.dtd ]]; then xml_count=$((xml_count + 1)); fi
  PATHS+=("$path")
  NAMES+=("$name")
  SHAS+=("$have")
  SIZES+=("$size")
done
[[ "$xml_count" -le 1 ]] || die "more than one DBLP XML file: the pipeline would read all of them"

[[ "$DRY_RUN" == true ]] || require_approved_env "$ENV_NAME"
resolve_region

ACCOUNT=""
if [[ "$DRY_RUN" == true ]]; then
  BUCKET="${SC_RAW_BUCKET:-$(bucket_name "$ENV_NAME" raw '<account-id>')}"
else
  require_cmd aws
  step "resolve the account and the raw bucket"
  ACCOUNT="$(account_id)"
  [[ "$ACCOUNT" =~ ^[0-9]{12}$ ]] || die "could not resolve the AWS account"
  BUCKET="$(bucket_name "$ENV_NAME" raw "$ACCOUNT")"
fi

# show_cmd <aws arguments...>: prints the command with the account ID masked.
show_cmd() {
  local text="aws --region $SC_REGION" a
  [[ -z "$SC_PROFILE" ]] || text="$text --profile $SC_PROFILE"
  for a in "$@"; do text="$text $(printf '%q' "$a")"; done
  [[ -z "$ACCOUNT" ]] || text="${text//$ACCOUNT/<account-id>}"
  printf 'AWS_CMD: %s\n' "$text" >&2
}

run_aws() {
  show_cmd "$@"
  aws_call "$@"
}

# put_new <local file> <key> <hex sha256>: creates the object only if the key is absent.
put_new() {
  local file="$1" key="$2" hex="$3" b64
  b64="$(python3 -I -c 'import base64,sys; print(base64.b64encode(bytes.fromhex(sys.argv[1])).decode())' "$hex")"
  local -a args=(s3api put-object --bucket "$BUCKET" --key "$key" --body "$file"
    --if-none-match '*' --checksum-sha256 "$b64" --metadata "sha256=$hex" --output json)
  if [[ "$DRY_RUN" == true ]]; then
    show_cmd "${args[@]}"
    return 0
  fi
  SC_AWS_TIMEOUT="$UPLOAD_TIMEOUT" run_aws "${args[@]}" >/dev/null ||
    die "upload failed or the key already exists (nothing is overwritten): $key"
  local remote
  remote="$(run_aws s3api head-object --bucket "$BUCKET" --key "$key" --checksum-mode ENABLED \
    --query ChecksumSHA256 --output text)" || die "cannot read back $key"
  [[ "$remote" == "$b64" ]] || die "S3 checksum of $key differs from the local sha256"
}

step "check that no target key exists under s3 prefix $DATASET/"
declare -a LIST=(s3api list-objects-v2 --bucket "$BUCKET" --prefix "$DATASET/"
  --query 'Contents[].[Key]' --output text)
if [[ "$DRY_RUN" == true ]]; then
  show_cmd "${LIST[@]}"
else
  existing="$(run_aws "${LIST[@]}")" || die "cannot list the raw bucket; refused"
  while IFS= read -r key; do
    [[ -n "$key" && "$key" != "None" ]] || continue
    for name in "${NAMES[@]}"; do
      [[ "$key" != "$PREFIX/$name" && "$key" != "$PREFIX/$name.sha256" ]] ||
        die "object already exists, refusing to overwrite: $key"
    done
    if [[ "$xml_count" -gt 0 && ("$key" == *.xml || "$key" == *.xml.gz || "$key" == *.xml.bz2) ]]; then
      die "the bucket already holds a DBLP XML file ($key); the pipeline would read both"
    fi
    warn "already under $DATASET/ and will also be read by the pipeline: $key"
  done <<<"$existing"
fi

WORK="$(mktemp -d)"
trap 'rm -rf -- "$WORK"' EXIT
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
declare -a STAGED=()

for i in "${!PATHS[@]}"; do
  name="${NAMES[$i]}"
  key="$PREFIX/$name"
  step "upload $name (${SIZES[$i]} bytes) to $key"
  put_new "${PATHS[$i]}" "$key" "${SHAS[$i]}"
  printf '%s  %s\n' "${SHAS[$i]}" "$name" >"$WORK/$name.sha256"
  put_new "$WORK/$name.sha256" "$key.sha256" "$(sha256_of "$WORK/$name.sha256")"
  [[ "$DRY_RUN" == true ]] || printf 'STAGED %s sha256=%s\n' "$key" "${SHAS[$i]}"
  STAGED+=("$key" "${SHAS[$i]}" "${SIZES[$i]}")
done

if [[ "$DRY_RUN" == true ]]; then
  step "dry run complete: no AWS call was made"
  exit 3
fi

step "record the staged objects"
mkdir -p "$SC_BUILD_DIR"
RECORD="$SC_BUILD_DIR/raw-stage-$ENV_NAME-$DATASET-$SNAPSHOT-$STAMP.json"
python3 -I - "$RECORD" "$ENV_NAME" "$DATASET" "$SNAPSHOT" "$SC_REGION" "$(head_sha)" "$(utc_now)" "${STAGED[@]}" <<'PY'
import json
import sys

out, env, dataset, snapshot, region, sha, at = sys.argv[1:8]
rest = sys.argv[8:]
objects = [{"key": rest[i], "sha256": rest[i + 1], "bytes": int(rest[i + 2])} for i in range(0, len(rest), 3)]
record = {"environment": env, "dataset": dataset, "snapshot": snapshot, "region": region,
          "commitSha": sha, "stagedAtUtc": at, "bucketArea": "raw", "objects": objects}
with open(out, "w") as fh:
    json.dump(record, fh, indent=2)
    fh.write("\n")
PY
info "RAW_STAGE_RECORD=$RECORD"
step "staged ${#PATHS[@]} file(s) under $PREFIX/"
