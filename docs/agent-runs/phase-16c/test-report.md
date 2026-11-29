# Phase 16c test report

Verbatim. The one failing test was repaired afterwards by `infra-engineer`
(see agent-report.md); `test-engineer` did not rerun.

---

## 1. test-engineer: Adversarial tests for phase 16c

Session c80ef2ee, agent a508c9f164e667809, started 2026-11-29T04:52:21Z.

STATUS: BLOCKED-ON
(One real defect, left failing, so `sbt check` fails on the current tree. A human action is also needed on untracked tfvars backups.)

OWNER: test-engineer

WORK ORDER: Phase 16c item 5, adversarial and cross-module testing of the phase diff (`git diff 5977cd7` plus the working tree).

FILES CREATED (all under `/home/olmos/scholarchain/tests/src/test/scala/scholarchain/adversarial/`):
- `DblpFactoryReuseSpec.scala`
- `er/ErBoundedMemoryAdvSpec.scala`
- `spark/SparkHasTopicAdvSpec.scala`
- `scripts/ShellKit.scala`
- `scripts/StageRawAdvSpec.scala`
- `scripts/LocalPipelineAdvSpec.scala`
- `scripts/ExperimentGuardAdvSpec.scala`
- `scripts/StageSelectionAdvSpec.scala`
- `scripts/RealDataInputsAdvSpec.scala`

FILES MODIFIED: none outside the new files. No production edit, no commit.

COMMANDS RUN (one sbt at a time):
- `sbt "adversarialTests/Test/scalafmt" "adversarialTests/testOnly <new suites>"` (the first two attempts failed to compile because of errors in my tests; I fixed them)
- `sbt check`
- `scripts/check.sh --skip-sbt --skip-terraform`
- `python3 -I -B datasets/scripts/lib/test_validators.py`
- Read-only `zcat`/`grep` over the existing real-run outputs in `target/pipeline-local/real-2026-11-cap30k/`

Guard blocks: the guard hook blocked three of my Bash calls (a helper script written to the scratchpad, an inline analysis combined with `sed` on a module file, and a compound check that included `terraform fmt -check`). I used the Read tool, read-only `grep`/`zcat` and the repository's `check.sh` instead.

TEST RESULTS (observed):
- `sbt check`: passed=2633 failed=1 skipped=24 (ScalaTest "ignored") errored=0. FAILED.
  - Per-project totals as printed: 382, 718, 237, 295, 168, 77, 69, and `adversarialTests` 688 (687 passed, 1 failed, 24 ignored).
  - `.claude/.last-test-run` was not updated by this run (timestamp 22:51, before it).
- New suites alone (already included above): 55 run, 54 passed, 1 failed.
- Python suites via `check.sh`: 58, 53 and 8 tests, all OK (119 passed, 0 failed).
- Dataset validator self-test: 45 passed, 0 failed.

VALIDATION RESULTS:
- `check.sh` gates agent-files, json, bash-syntax, shellcheck, contracts, schemas and python-tests: PASS.
- `sbt` gate: skipped there; run separately, and it FAILS.
- Terraform gate (fmt and validate): NOT RUN by me.
- `check.sh` result: INCOMPLETE (2 skipped). The work-order gate "check.sh PASS" is not met.

DEFECTS FOUND (test | failing input | expected | observed | owner):
1. `LocalPipelineAdvSpec`, "a run that used external match decisions records which ones (provenance)" | `run_local` with `--input-root`, `--stages spark`, `--match-decisions <dir>/run_id=feedface` | the run record names the decision directory Spark consumed | the record says SUCCEEDED but never names it. It still says `erAdjudicator: "off"` and lists `outputs.er = <this run>/er`, where nothing was produced | `infra-engineer` (`/home/olmos/scholarchain/scripts/run-bounded-pipeline.sh`, the `config`/`outputs` strings in `run_local`).
   - Severity is low: Spark's own run manifest records the decision files and checksums (`GraphPipeline.scala` line 161), so lineage is not lost.
   - The successful 30k rehearsal ran `er,spark`, so I do not expect it was affected.

HAS_TOPIC OBSERVATION: not a defect.
- All 84 source HAS_TOPIC edges start at `work:openalex:*` works.
- The graph holds DBLP works only, and re-anchors a topic only through a direct ACCEPTED work link (`modules/spark/JOBS.md` lines 220-221).
- The real run has 9 accepted work-work decisions, all DOI (Crossref) to OpenAlex, and none involving a DBLP work.
- Across the DBLP work tables (27,286 works with a DOI) and the 35 OpenAlex works, there are 0 shared DOIs and 0 shared normalized titles.
- Fixtures confirm the mechanism: a direct accepted link gives one edge with evidence. No link, a non-accepted link or a Crossref chain gives none. An unknown topic is rejected.
- Consequence to record as a limitation: this graph supports no topic traversal or TOPIC facts. EMR on the same inputs should show the same. A design change, if wanted, belongs to `spark-engineer`; the write-up to `documentation-engineer`.

COVERAGE BY REQUIREMENT (all pass except defect 1):
- `stage-raw.sh`:
  - Strict mode.
  - Refuses an existing object or sidecar before any upload.
  - Conditional put protects against a race after the listing.
  - Failed list, put or checksum read-back fails the run.
  - A second DBLP XML is refused.
  - A bad sha256, missing or mismatched sidecar, empty file, unsafe name, wrong date or duplicate means zero calls.
  - Every committed sample declared in the manifest stages at its declared label.
- `--input-root` and run record:
  - Layout, symlink, extension, XML-count and DTD refusals.
  - Stage order and automatic ER.
  - A failing stage stops later ones and leaves a FAILED record.
  - Snapshot labels and input list are recorded.
  - `dblpMaxWorks` comes from the setting or the reused manifest, otherwise `unknown`.
- Experiment guards:
  - All committed manifests parse and are refused while unapproved.
  - Approval does not unblock a blocked one; hostile approval, `blocked` and `stages` values are refused.
  - The two A manifests agree with each other, the dataset manifest and the tfvars example.
  - These stay valid after the human approves the manifests.
- ER bounded memory:
  - No pair lost, invented or repeated at 1 to 3000 partitions.
  - Output bytes and counters do not depend on partition count.
  - Duplicate rows, zero candidates, wholly empty input, rerun and write-once refusal.
  - No staging left after success, a clash, a corrupt gzip or an invalid row.
- DBLP parser: hostile and truncated XML, Unicode, internal DTD/XXE, 8-thread reuse, strict decoding.
- Manifest validator: 12 tampered run-snapshot variants are refused.
- Stage selection: the script's input JSON was walked through the Terraform `locals`, evaluated by `terraform console` (no init, plan or apply). `hadoop`, `spark` and both run exactly those steps; other values reach `UnknownStage`.
- Config: the commented `pipeline_environment` block alone loads the Hadoop and Spark configuration, and every key in it is one the loader reads.

ASSUMPTIONS:
- "Run no live script" means no script under test is executed. `stage-raw.sh`, `run-bounded-pipeline.sh` and `run-experiment.sh` were never invoked. Their functions and blocks were cut out and run with `aws_call`, `aws` and `sbt` stubbed. No AWS call and no real-data pipeline run.
- I did not read tfstate, real tfvars, the tfvars backups or `.env` files.

RISKS (not exercised, or read from code only):
- Not covered by these tests: argument parsing, `--dry-run`, Region and approval resolution, the cloud trap path of the scripts, and the real `run_er_stage` / `run_real_spark` command lines.
- The cut-out tests depend on the script text and will need updating if those blocks are reshaped.
- ER heap use was not measured; the only evidence is the human's 30k rehearsal. 100000 remains unproven.
- `sbt check` now also needs `terraform`, `python3` with PyYAML and `bash` on the test host.
- From code, untested:
  - In `stage-raw.sh`, if the data upload succeeds and the sidecar upload fails, a rerun is refused and the sidecar stays missing (`infra-engineer`).
  - A local rerun with the same `--name` overwrites the earlier run record (`infra-engineer`).
  - `approval_problems` in `load-tests/sclib.py` would miss a BLOCKED precondition written as a plain string instead of a list. `blocked: false` is still required (`experiment-engineer`).
- Process note: only the old `LoggingCanaryProbe` (PID 138764, started 20:56) is present. It did not recur after the full `sbt check`, and I did not kill it. No sbt process is left running.

MANUAL ACTION REQUIRED:
1. URGENT, before any commit or Saturday's window: three untracked files exist that were not in the starting git status:
   - `/home/olmos/scholarchain/infra/terraform/environments/dev/terraform.tfvars.bak-1795928469`
   - `/home/olmos/scholarchain/infra/terraform/environments/dev/terraform.tfvars.bak-1795928588`
   - `/home/olmos/scholarchain/infra/terraform/environments/dev/terraform.tfvars.bak-1795928681`
   - By their names they are copies of the real tfvars. I did not open them.
   - `.gitignore` has `*.tfvars`, which does not match `.bak-<n>`, so `git add -A` would commit them.
   - They also make `require_clean_tree` refuse, which blocks the cloud pipeline run and `run-experiment.sh`.
   - The human should move them out of the repository. `build-engineer` can add an ignore pattern.
2. Decide whether defect 1 is repaired before the window. Until it is, `sbt check` stays red.

BLOCKED-ON OWNER: infra-engineer (defect 1); human architect (tfvars backups).

BLOCKED-ON EVIDENCE: `sbt check` reports `Failed tests: scholarchain.adversarial.scripts.LocalPipelineAdvSpec` and `(adversarialTests / Test / test) sbt.TestsFailedException`. `git status --porcelain --untracked-files=all` lists the three `.bak-*` files.

NEXT GATE: owner repair, then test rerun (`sbt check` and `scripts/check.sh`), then `code-reviewer` on the whole phase diff.

Tooling note for the orchestrator to pass to the user at the end of the conversation: the aws-api MCP server reports it is entering end of development and recommends migrating to the AWS MCP Server (guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md). I did not use it.
