# Phase 16c review report

Verbatim. Single review pass (human time box). Verdict: REQUEST_CHANGES.

---

## 1. code-reviewer: Review whole phase 16c diff

Session c80ef2ee, agent a82b631c6550b3ecb, started 2026-11-29T07:45:02Z.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: /home/olmos/scholarchain/docs/agent-runs/phase-16c/prompt.md (whole Phase 16c diff, single review pass)
VERDICT: REQUEST_CHANGES
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: none (read-only tools only)

FINDINGS:

| # | Severity | File:line | Concrete failure input | Expected impact | Owning agent |
|---|---|---|---|---|---|
| F1 | CRITICAL | /home/olmos/scholarchain/scripts/run-bounded-pipeline.sh:603-608, run through command-runner.jar at /home/olmos/scholarchain/infra/terraform/modules/pipeline/main.tf:22-24 | The Hadoop step runs `hadoop jar s3://<artifacts>/jobs/<sha>/<jar> ...` | Upstream Hadoop `RunJar` opens the jar argument as a local file (`new File(...)`) and does not fetch S3. The step would fail with "JAR does not exist or is not a normal file", so Experiment A cannot run. | infra-engineer |
| F2 | CRITICAL (conditional, check first) | /home/olmos/scholarchain/scripts/run-bounded-pipeline.sh:605; /home/olmos/scholarchain/modules/hadoop/src/main/scala/scholarchain/hadoop/driver/PipelineDriver.scala:64; /home/olmos/scholarchain/build.sbt:110-120 | The arguments after the jar are `scholarchain.hadoop.driver.PipelineDriver --input-root ...` | If the assembly manifest has `Main-Class`, `RunJar` uses it and passes the class name to `main`. `DriverArgs.parse` then returns "unknown argument 'scholarchain.hadoop.driver.PipelineDriver'" and exits 2. sbt normally writes `Main-Class` when there is exactly one main class, and PipelineDriver is the only one. | infra-engineer (build-engineer only if the manifest is to change) |
| M1 | MINOR | /home/olmos/scholarchain/scripts/run-bounded-pipeline.sh:540 | `--stages spark` cloud run | The run record lists `outputs.hadoop` although this execution produced no Hadoop output, and it never names the Spark output root. This is misleading provenance for A-emr-spark. No repair required. | infra-engineer |

Both F1 and F2 predate this diff (the step arguments are unchanged). I report them because I found no record that an EMR step has ever run, this phase plans the one cloud run on these arguments, and neither is in the known-items list. No test covers them: local runs use `sbt runMain`, and StageSelectionAdvSpec checks which states run and the argument key names, not how the jar is launched.

What is and is not verified:
- F1: the argument shape is verified in the files. The `RunJar` behaviour is from my knowledge of Apache Hadoop. I could not verify it against EMR's Hadoop build, because I have no AWS documentation tool and cannot run anything.
- F2: the parser rejection is verified in the file. The manifest content is not, because I cannot open the jar. The orchestrator can settle it with one local command:
  `unzip -p /home/olmos/scholarchain/modules/hadoop/target/scala-3.3.7/scholarchain-hadoop-assembly-0.1.0.jar META-INF/MANIFEST.MF`
  If there is no `Main-Class` line, drop F2. Run it against a jar freshly built by `sbt packageJobs` if the existing one may be stale.

Suggested repair direction for the owner (script only, no Terraform change):
- Make `hadoopStepArgs` a `["bash", "-c", ...]` command that copies the jar with `aws s3 cp` to a local temporary path and then runs `hadoop jar <local path>`.
- Pass the class name only if the manifest has no `Main-Class`.
- The EMR instance role already has `s3:GetObject` on the artifacts bucket (/home/olmos/scholarchain/infra/terraform/modules/iam/main.tf:520-528).
- Add a test on the generated Hadoop arguments.
- The same command form appears at /home/olmos/scholarchain/modules/hadoop/JOBS.md:22 (hadoop-engineer, documentation only).
- The Spark step (`spark-submit --class ... s3://...`) is not affected.

Timing: the repair must be committed before the human approves and commits the A manifests, sets `git_sha` and `<GIT_SHA>` in terraform.tfvars, or creates the cluster. A later commit changes the SHA that keys the S3 prefixes and the job environment.

Human decision needed: none for the repair itself. The existing human gates still apply (manifest approval, the proposed cost cap raise from 4.0 to 6.0 USD, the EMR release check).

Checked with no critical or major finding:
- Entity-resolution spill and partitioning: pair order, canonical `leftRef < rightRef` so exact-identifier merging lands in the same partition, and write-once commit.
- DBLP XML factory reuse.
- The Step Functions stage-selection choices and the runner's `stages` guard.
- The tfvars real-data block against the Hadoop and Spark config loaders.
- EMR instance IAM for the raw, curated, graph and artifacts paths.
- stage-raw.sh no-overwrite and checksum behaviour.
- The 14400 s step and 16200 s experiment limits.
- The 30,000 cap disclosures, including that it is below the 100,000 requirement.
- No secrets in the diff, and no change to `project/Dependencies.scala`.
- The new adversarial specs use stubbed `aws` and `sbt` or a fake store, so I saw no path to a real AWS call.

None of the known recorded items rises to critical or major on what I read.

TEST RESULTS: not run by reviewer. The orchestrator reports scripts/check.sh exit 0 with nine gates PASS.
VALIDATION RESULTS: findings verified against files: F1 partly (arguments yes, Hadoop runtime behaviour no); F2 partly (parser yes, jar manifest no); M1 yes.
ASSUMPTIONS: The supplied diff matches the working tree. No EMR step has run before (based on a search of docs/agent-runs, not on AWS). I opened no tfstate, real tfvars, tfvars backup or .env file.
RISKS:
- Even after the repair, no part of the EMR path has run. The EMR release and application list, Spark memory defaults and durations are still unmeasured (known items).
- The aws-api MCP server announces that it is nearing end of development and recommends the AWS MCP Server. Migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md. Please pass this on to the user. Any change to .mcp.json goes through factory-engineer and human ratification.
MANUAL ACTION REQUIRED: run the manifest check for F2, route F1 and F2 to infra-engineer, then commit before manifest approval.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: infra-engineer repair of F1 and F2, scripts/check.sh, then a narrow re-review of the Hadoop step arguments.

---

## Orchestrator note (not part of the review)

F1 and F2 were routed to `infra-engineer` and repaired after this review (see
agent-report.md, "Fix EMR Hadoop step arguments"). F2 was first confirmed from
the assembly jar manifest. The repair has **not** been reviewed. M1 was not
fixed.
