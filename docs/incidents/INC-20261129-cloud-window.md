# INC-20261129-cloud-window

Four failures during the 2026-11-29 cloud window: a spend-limit pause, an EMR
cluster failure, a missing Neptune egress rule, and a service image (83eadcc)
that could start neither the loader nor the service. The environment was
destroyed on 2026-11-30. Nothing from this incident is serving.

| Field | Value |
|---|---|
| Incident ID | INC-20261129-cloud-window |
| Status | **OPEN for follow-ups only.** No live impact: the environment was destroyed on 2026-11-30 and cleanup is complete. Event 1 resolved. Events 2 to 4 were not fixed in source or Terraform. The last recorded smoke test **failed** (5 checks) |
| Environment | dev, us-east-2, account `<account-id>` (destroyed; see "Cleanup") |
| Start (UTC) | 2026-11-29T08:42:28Z (EMR cluster created; it failed 5 s later). The start of the spend-limit pause is not recorded |
| End (UTC) | Live impact ended with the teardown, no later than 2026-11-30T18:51Z (after-inventory). The last resource, the logs bucket, was removed at or after about 20:45Z. The follow-ups have not ended |
| Commit | 83eadcc (plan and images). Revision 12 of that build never served. Derived images `83eadcc-permfix` served afterwards (revisions 13 and 14). Served data was produced by Hadoop code 5977cd7 and ER and Spark code 8f98ceb |
| Report type | Written after the fact, last updated 2026-11-30. The author made no AWS call and took no recovery action |
| Author | incident-responder |

## Evidence and how to read it

| Label | Meaning |
|---|---|
| **Raw** | A log or status file under `docs/agent-runs/phase-16-partB/raw/` |
| **Demo** | A captured response or log under `docs/agent-runs/phase-16-partB/demo-evidence/` |
| **Cleanup** | A file under `docs/agent-runs/phase-17/cleanup/` |
| **Code** | Read in the repository at this worktree. It shows what is declared, not what is live |
| **Operator** | Reported in `docs/agent-runs/phase-16-partB/human-notes.md`, with no raw log. No agent verified it |
| **Operator-reported** | Reported by the human and relayed to the author in a work order; not in the operator log. No agent verified it |
| **Inference** | The author's reasoning. Not observed |

- `human-notes.md` is append-only. This report uses all 24 lines, SHA-256
  `43242e5d7b86525d6bbe17ea9f62a56e841e7be9519f60d454d226707c73eb5e`.
- `experiments/evaluation/derived/partB-83eadcc-20261129T215651Z/summary.md`
  covers an earlier part of the log. It was not rechecked for this update.
- The demo evidence is now in the repository, with the load balancer hostname
  and account ID replaced by placeholders: `rev10-2026-11-29/`,
  `rev13-14-2026-11-29/` and `neptune-bulkload-task.log`. The author read the
  rev13-14 files, the bulk load task log, and the rev10 smoke test, readiness,
  coauthor-query and neighbors responses. The other rev10 files were not read.
- The captured responses and smoke logs carry no timestamp. Their revision is
  taken from the folder name.
- Times marked CST are UTC-6. Operator lines mostly give no zone; they are read
  as CST. One line is explicitly UTC (21:42Z).

## Final state before teardown

On `query-api` revision 14 and `graph-evidence-api` revision 13, image
`83eadcc-permfix`. The 2026-11-30 09:40 demo was recorded on these revisions
(Operator).

| Check | Result | Source |
|---|---|---|
| Served run | `run:2bc12c5074ef4570693dbf38123b85cc92936eea1827b22c43199c9a3207838e`, snapshot 2026-11-01 | Demo (provenance of the ranking response) |
| `/readyz` | `ready`; 10 of 10 checks ok | Demo |
| `RESEARCHER_RANKING` 2000-2025 | 200, abstained, `NO_DETERMINISTIC_EVIDENCE`. **Cause open** | Demo |
| `DIRECT_COAUTHORS` | 422 `UNPROCESSABLE`, reason `MODEL_OUTPUT_INVALID`, stage `synthesis` | Demo |
| Synthesis model and logged reason | Model `claude-haiku-5-5`; why the output was invalid was not logged. **Open** | Operator-reported |
| Smoke test | **FAIL (5 checks)**: query, query-id, evidence, replay, idempotent-replay. `healthz`, `readyz`, 401 and 422 pass | Demo |
| Neighbors route | Cask signature defect. **Open** | Operator-reported; no rev13-14 capture of this route |

### How revisions 13 and 14 came about (2026-11-29 18:45-19:05 CST)

All of this is Operator-reported unless marked otherwise.

- **Root cause of the revision 12 start failure:** `/app/lib` in the 83eadcc
  images was `drwx------ root`, so uid 10001 could not read it.
- **Fix without a rebuild:** derived images `83eadcc-permfix`
  (`chmod -R a+rX /app`), registered by hand as revision 13. This is Terraform
  drift, and the images were not produced by the repository build.
- **Timeouts:** the default `stageTimeoutMillis` of 8000 gave 504 responses.
  The default and its override variable are confirmed in
  `modules/services/src/main/resources/scholarchain-services.conf:129-130`
  (Code). No 504 capture is in the evidence.
- **`query-api` revision 14** sets
  `SCHOLARCHAIN_SVC_STAGE_TIMEOUT_MILLIS=40000` and
  `SCHOLARCHAIN_OPS_SYNCHRONOUS_DEADLINE_MS=50000`, also registered by hand
  (Terraform drift).
- **Not fixed in source.** `docker/Dockerfile.service:17-20` still has no
  recursive permission change (Code). The fix remains a follow-up for
  build-engineer.

### Earlier state on revision 10 (16:39-16:54 CST)

Revision 10 (image 3c3e1a1, an older local build not in the pushed history,
Operator) served until revision 13 replaced it. It no longer serves.

- Smoke test FAIL, 5 checks, with 502 on query and replay (Demo, Operator).
- `DIRECT_COAUTHORS` returned 502 `DOWNSTREAM_FAILURE` at `stage=synthesis`
  (Demo). The reported cause is that `query-api:10` had no LLM or embedding
  provider variables and fell back to a blocked Bedrock (Operator-reported; no
  task definition or log was read).
- `GET /v1/graph/nodes/{id}/neighbors` returned 400
  `windowStartYear is required` without parameters (Demo), and a Cask
  `Unknown arguments` 400 with them (Operator-reported).
- `GET /v1/graph/nodes` returned 200 with real Neptune data (Operator).
- The 16:39 operator line labels the serving revision as 12. Later lines show
  that revision 12 never started, so, as an inference, the 16:39-16:50 results
  came from revision 10.

## Combined timeline

| UTC | CST | Event | Source |
|---|---|---|---|
| 11-29 08:41:26 | 11-29 02:41 | Plan dev-83eadcc generated (add 12, change 6, destroy 3); applied by the human | Raw, Operator |
| 11-29 08:42:28 | 02:42 | EMR cluster `j-009638610IM4DPX6TO6E` created | Raw |
| 11-29 08:42:33 | 02:42 | EMR cluster TERMINATED_WITH_ERRORS | Raw |
| 11-29 08:56:06 | 02:56 | Deploy record: revision 12 for all three services, previous revision 10 | Raw |
| 11-29 21:42 | 15:42 | Neptune found STOPPED; start denied; services on revision 10 | Operator |
| about 22:00 | about 16:00 | Spend limit raised to USD 50 | Operator |
| 22:10 | 16:10 | Neptune instance available (cluster backing-up) | Operator |
| 22:13 | 16:13 | LoadMain in the query-api:12 image fails with ClassNotFoundException | Operator |
| about 22:15 | about 16:15 | One-off bulk load task noted; query-api and graph-evidence-api moved to revision 12 | Operator |
| 22:17 | 16:17 | ECS stops the pending revision 12 task; revision 10 is kept | Operator |
| 22:20 | 16:20 | Fallback curl task; first `POST /loader` hangs (60 s timeout) | Operator, Demo |
| 22:23 | 16:23 | Manual Neptune egress rule added | Operator |
| 22:24 to 22:48 | 16:24 to 16:48 | Bulk load runs and ends LOAD_COMPLETED | Operator, Demo |
| 22:35 | 16:35 | Demo API key added by hand | Operator |
| 22:39 to 22:50 | 16:39 to 16:50 | `/readyz` all ok; ranking queries abstain | Operator |
| about 22:52 | 16:52 | Services on revision 10; smoke test FAIL; duplicate-row theory disproven | Operator |
| about 22:54 | 16:54 | Revision 12 start failure and its cause recorded | Operator |
| 11-30 00:45 to 01:05 | 18:45 to 19:05 | Permission fix images, revisions 13 and 14, retest; smoke test FAIL | Operator-reported, Demo |
| 11-30 15:40 | 11-30 09:40 | Cloud demo recorded on revision 14 / 13 | Operator |
| 11-30 about 18:44 | 11-30 12:44 | Three secrets scheduled for deletion | Cleanup |
| 11-30 by 18:51 | 11-30 by 12:51 | `cleanup.sh` teardown done; after-inventory taken; logs bucket remains | Cleanup |
| 11-30 about 20:45 | 11-30 about 14:45 | Logs bucket checked, contents downloaded, bucket emptied and deleted | Operator-reported |

The 16:13 failure and the "about 16:15" task start are separate log lines. How
they relate (same attempt or two) is not recorded.

## Detection source

All four events were found by the operator during manual work. No alarm,
notification or automated control is recorded as detecting any of them. Whether
a budget notification fired for event 1 is not recorded.

## Trace and run IDs

| Item | ID |
|---|---|
| Served and loaded run | `run:2bc12c5074ef4570693dbf38123b85cc92936eea1827b22c43199c9a3207838e` |
| Local pipeline run | `real-2026-11-cap30k` (mode local, not EMR; DBLP snapshot 2026-11-01) |
| Failed EMR cluster | `j-009638610IM4DPX6TO6E` |
| Approved plan SHA-256 | `dc69ec06ae8f69229ac82899462c42731d9bb013c9d80fed1adab5a17b0958d6` |
| Reviewed destroy plan SHA-256 (truncated, as reported) | `7c6c1be2...777b` |
| Fallback task family | `scholarchain-dev-neptune-bulkload` |
| Neptune loader job ID | `338bcd30-ffe6-4551-b746-dbb44106e2ae` |
| rev13-14 `DIRECT_COAUTHORS` | `trace-71d93e0e9fc140fcba1b14a3cbabf2aa`, `req-05f03318c62340f69ded1938f5200a86` |
| rev13-14 ranking | `trace-03e103eb3cdc48588e9d5b9b2261d9d8`, `job-f34c94a6283f489ab13387f39804e548` |
| rev10 `DIRECT_COAUTHORS` | `trace-2280c299e5974bf0be46b47c017a955e` |
| rev10 neighbors | `trace-cbd0b4d47d784972a9eae386aad33df4` |
| ECS task IDs | **Not recorded** |

## Event 1: spend-limit pause

**State: RESOLVED** (Operator).

| Time | Event |
|---|---|
| not recorded | AWS account spend limit pauses resources |
| 15:42 CST (21:42Z) | `scholarchain-dev-graph` found STOPPED; `rds:StartDBCluster` denied by an explicit deny in the pause SCP; instructor emailed |
| about 16:00 CST | Limit raised to USD 50 |
| 16:10 CST | Instance available |

**Impact.** The graph store was unavailable. Services failed `/readyz` on the
neptune check only (all other checks ok) and stayed on revision 10 after the
ECS circuit-breaker rollback. The Neptune load could not start before 16:10.

**Detection.** Manual. Source: Operator, no raw log.

**Root cause (Operator).** The account spend limit paused resources, and the
pause SCP blocked the restart. The SCP text was not read by any agent.

**Limit and forecast (Operator-reported).** The pause happened with the limit
at USD 44 and the forecast at USD 70.53. **Whether the forecast or the actual
spend triggered the pause is not verified.**

**Actions taken.** The operator emailed the instructor, and the limit was
raised. USD 50 is a limit, not a measured cost.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Before any future window, set the spend limit against the forecast as well as actual spend, and confirm which one triggers a pause | Human architect |
| Document the pause symptom (Neptune STOPPED, start denied) in the runbook | documentation-engineer (its current state was not checked) |

## Event 2: EMR cluster failure

**State: OPEN.** Not retried. The environment has since been destroyed.

| Time (CST) | Event |
|---|---|
| 02:42:28 | Cluster created |
| 02:42:33 | TERMINATED_WITH_ERRORS |

**Impact.** No EMR run. Experiments A (emr-baseline, emr-spark) were not run,
and the served data came from a local run. This is a negative result and is
kept.

**Detection.** Cluster state, saved as
`docs/agent-runs/phase-16-partB/raw/emr-failure-j-009638610IM4DPX6TO6E.json`
(SHA-256 `d9611b4b11bb4de560a1c5b926b58f412287844eeb8565e29ebbeda743ba7d9a`).
When the operator noticed it is not recorded.

**Root cause.**

- **Confirmed (Raw):** the state change reason says the assumed EMR service role
  `scholarchain-dev-emr-service` is not authorized to perform
  `ec2:CreateVpcEndpoint` while creating the `emr-service` endpoint in the VPC.
  The saved message is cut off, so any further detail in it is unknown.
- **Consistent (Code):** `infra/terraform/modules/iam/main.tf:490-506` gives the
  role the AWS managed policy `AmazonEMRServicePolicy_v2` and an inline policy
  with only `iam:PassRole` and KMS actions. The inline policy has no EC2 action.
  The managed policy's content and conditions were not examined.

**Actions taken.** None. Not retried for budget and deadline reasons
(Operator).

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Fix in Terraform: grant the narrowest endpoint permission needed, or create the endpoint in Terraform if EMR then accepts it (neither is tested) | infra-engineer. **IAM change: security review and human sign-off; human applies** |
| Check the next plan: the cluster is a Terraform resource (`modules/emr/main.tf:77`), so, as an inference, a plan with EMR still enabled would try to create it again | Human architect, infra-engineer |

Leftover EMR resources: no VPC remains (Cleanup), so, as an inference, no EMR
VPC endpoint remains. The after-inventory does not list EMR clusters.

## Event 3: Neptune security group had no egress rule

**State: Terraform defect OPEN.** The manual workaround is gone with the VPC.

| Time (CST) | Event |
|---|---|
| 16:20 | First `POST /loader` hangs; curl times out at 60 s |
| 16:23 | Egress rule added by hand: tcp/443 to the S3 prefix list |
| 16:24 | Bulk load running |
| 16:48 | LOAD_COMPLETED |

**Impact.** No bulk load was possible. The graph could not be populated until
the rule was added.

**Detection.** The hanging loader request (Operator; the timeout is in the task
log, Demo).

**Root cause.**

- **Confirmed in code:** `infra/terraform/modules/network/main.tf:213-220`
  defines the Neptune security group with no inline rule. The only rules that
  target it are two ingress rules (lines 309-325). No egress rule targets it.
  Terraform removes the AWS default allow-all egress rule from a security group
  it creates in a VPC.
- **Consistent:** the S3 gateway endpoint is associated with the data subnet
  route table (lines 130-136), so routing existed and the security group blocked
  the traffic. The loader role reads S3 from Neptune itself
  (`modules/neptune/main.tf:40-87`).
- **Observed effect (Operator, Demo):** the request hung before the rule and the
  load completed after it. The live rules were not read by any agent.

This defect is independent of event 4: as an inference, LoadMain would have met
the same block.

**Actions taken.** The manual rule above. It was drift outside Terraform, a
defect under CLAUDE.md "No direct cloud-console mutation as an implementation
path", and a security change made without the code review path.

**Rule removal.** The Neptune security group was a destroy target and no VPC
remains (Cleanup). A security group rule cannot outlive its VPC, so, as an
inference, the manual rule is gone. No separate check of the rule is recorded.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Add an egress rule from the Neptune group, tcp/443, to the S3 managed prefix list only, in the network module | infra-engineer. **Security change: code review and human sign-off; human applies** |

## Event 4: the 83eadcc image could not start

**State: OPEN.** Worked around twice by hand (fallback load task, then derived
images). The build is not fixed.

| Time (CST) | Event |
|---|---|
| 16:13 | LoadMain in the query-api:12 image fails: `ClassNotFoundException scholarchain.storage.loader.LoadMain` |
| 16:17 | ECS stops the pending revision 12 task; the circuit breaker keeps revision 10 |
| 16:20 | Fallback one-off task: query-api:12 image, curl with SigV4 to the Neptune loader API, task role `scholarchain-dev-loader` |
| 16:24 to 16:48 | Load completes |
| 18:45 to 19:05 | Derived `83eadcc-permfix` images registered by hand and served |

**Impact.** The supported load path was not used, and the load ran through an
unreviewed substitute. Revision 12 never served. The older revision 10 stayed
until revision 13 replaced it.

**Detection.** The task failure and the stopped revision 12 task (Operator). No
raw log of either is in the evidence.

**Root cause (Operator-reported).** `/app/lib` in the 83eadcc images was
`drwx------ root`, unreadable by the service user (uid 10001). The loader
failure and the failure of revision 12 to start have this one cause. That the
`chmod -R a+rX /app` images then started and reported ready is consistent with
it (Demo).

**What was not independently verified.**

- No image was inspected by any agent, and no ECS stop reason or task log of
  the failures was read.
- **Why** the directory had that mode is not established. As an inference from
  the code: `docker/Dockerfile.service:17-20` copies `payload/` as root-owned
  and calls it "world-readable", but only the two scripts get a `chmod`. The
  modes of `lib/` come from the files staged by `build.sbt:212-224`, and nothing
  sets or checks them. The image runs as 10001 (line 25), and
  `docker/launch.sh:16` uses `-cp "/app/lib/*"`.

**Deploy gate gap (Code).** `scripts/deploy.sh:205-216` waits with
`ecs wait services-stable` and then writes the release record. It does not check
that the stable deployment is the new revision. Inference: the wait can succeed
after a circuit-breaker rollback. This would explain a deploy record that lists
revision 12 although that revision could not start. How many rollbacks occurred,
and when the first one happened, is not established.

**Owner of packaging (docs/agents.md):** build-engineer owns `build.sbt`,
`Dockerfile*` and `docker/**`. storage-engineer owns LoadMain. infra-engineer
owns `scripts/deploy.sh`.

**Actions taken.** The fallback task, then the derived images. The task log
shows `format=opencypher mode=NEW failOnError=FALSE parallelism=MEDIUM` (Demo).
LoadMain uses `failOnError=true`
(`modules/storage/src/main/scala/scholarchain/storage/aws/NeptuneAdapters.scala:55`).
The other parameters were not compared. No script under `scripts/` is recorded
as creating this task family, so, as an inference, it was also made outside
Terraform and approved scripts.

**Bulk load result (Demo: `neptune-bulkload-task.log`; matches the operator
log).**

| Field | Value |
|---|---|
| Status | LOAD_COMPLETED |
| totalRecords | 6,941,610 |
| totalDuplicates | 94,368 |
| parsingErrors | 0 |
| datatypeMismatchErrors | 0 |
| insertErrors | 0 |
| totalTimeSpent | 1412 s (db.serverless, max 4 NCU per the operator) |

The log also shows that the first, timed-out request created no load job (the
loader's job list was empty before the second request).

**What the ledger and load manifests record for the fallback.**

- **Run ledger:** by code, nothing. A curl call does not go through the loader's
  ledger. The LoadMain `neptune` step writes no ledger entry either
  (`LoadMain.scala:100-146`; `LoadRunner` rejects that step at
  `LoadRunner.scala:214-217`), so this gap exists on the supported path too.
- The `load-neptune-csv` ledger entry records CSV staging only. The staging log
  says "no Neptune load started" and reports the entry as already recorded
  (`raw/load-s3nep.log`).
- **Manifests:** the Spark load manifest and the CSV export manifest are written
  before any load. No code path updates them with a bulk-load result.
- The record of the load is the task log and the operator log.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| **Not done:** fix the permissions in the build (`docker/Dockerfile.service` and, if needed, the staging step) so `/app` is readable by uid 10001, and rebuild | build-engineer |
| Run `docker/test/launch-args-image-test.sh` against each built image. It runs LoadMain as the image user and is not part of `sbt check`; no run for 83eadcc is recorded | build-engineer (test), infra-engineer (script gate) |
| Make `deploy.sh` fail when a service's primary deployment is not the newly registered revision | infra-engineer |
| Put the timeout settings used on revision 14 into reviewed configuration, or change the defaults | service-engineer (defaults), infra-engineer (task configuration) |
| Record the Neptune bulk load (job ID, parameters, `failOnError`, final counts) in the run ledger | storage-engineer |
| Provide a reviewed script for the one-off load task | infra-engineer |

## Cleanup (2026-11-30)

**Cleanup is complete: 213 of 213 targets are gone** (Operator-reported): 212
destroyed by `cleanup.sh`, and the logs bucket removed by hand after its
contents were exported.

| Fact | Source |
|---|---|
| The human executed the reviewed destroy plan (SHA-256 `7c6c1be2...777b`) through `scripts/cleanup.sh` | Operator-reported; the full checksum and the apply output are not in the evidence |
| 212 of 213 targets destroyed. The logs bucket remained (`BucketNotEmpty`; `force_destroy = false`) | Operator-reported. The target count of 213 and the remaining bucket are in Cleanup |
| Beforehand the human emptied the raw, graph and rag buckets and deleted all ECR images | Operator-reported |
| Log groups were exported locally and not committed | Operator-reported |
| At 12:51 CST: no Neptune cluster or snapshot, DynamoDB table, ECS cluster, load balancer, ECR repository or VPC remained. The only bucket listed was the logs bucket | Cleanup (`inventory-after.txt`) |
| Three secrets are scheduled for deletion: `api-keys` (holds the demo key), `voyage-api-key`, `anthropic-api-key` | Cleanup |
| The scheduled secrets purge automatically after the recovery window | Operator-reported. The window length is not recorded |
| All listed task-definition revisions are INACTIVE (deregistered), including revisions 13 and 14 and both `neptune-bulkload` revisions | Cleanup |
| Leftover CloudWatch log groups (Neptune audit, container insights) deleted by the human | Operator-reported |
| Anthropic and Voyage API keys revoked by the human | Operator-reported |
| 0 vectors were ever written; the vector indexes were deleted at cleanup | Operator-reported. The indexes and vector bucket are destroy targets (Cleanup) |
| About 14:45 CST: logs bucket checked, downloaded, emptied (all versions) and deleted. No ScholarChain S3 bucket remains | Operator-reported; no file in the evidence |

The after-inventory does not list IAM roles, KMS keys, queues, NAT gateways,
addresses, log groups or vector resources. For those, the destroy result rests
on the operator report.

### Logs bucket

- **Live check (Operator-reported):** after the `cleanup.sh` destroy, the
  bucket's lifecycle configuration, public access block and policy were gone.
  Its objects would therefore not have expired by the `expire-logs` rule
  (`modules/datalake/main.tf:134-146`), contrary to the earlier expectation
  that the retained objects would expire.
- Cause (Code, Cleanup): those settings are separate Terraform resources and
  were destroy targets, while the bucket itself could not be destroyed.
- The interval in which the bucket existed without them ran from the destroy
  (by 12:51 CST) to its deletion (at or after about 14:45 CST). Access to it in
  that interval was not examined.
- **Resolved:** the contents were downloaded locally (not committed), and the
  bucket was emptied and deleted.

### Task definitions replaced by the last apply

`query-api` revision 15, `graph-evidence-api` revision 14 and
`embedding-worker` revision 13 are the three task definitions Terraform
replaced in the `dev-4c75773` apply; that plan listed them as "must be
replaced" (Operator-reported; the plan is not in the evidence). All are
deregistered (Cleanup). Terraform does not deregister replaced revisions
(`modules/compute/main.tf:98`, `skip_destroy`; Code).

### Hand-added items listed earlier in this report

| Item | Supported statement |
|---|---|
| Neptune egress rule | Gone with the VPC (inference; see event 3) |
| Demo API key `demo-20261129` | Its secret is scheduled for deletion and purges automatically after the recovery window. Both API services are destroyed, so it cannot authenticate anywhere |
| `neptune-bulkload` task definitions | Revisions 1 and 2 deregistered. INACTIVE is not the same as deleted |
| Revisions 13 and 14 | Deregistered |
| `83eadcc-permfix` images | No ECR repository remains. Local copies are not recorded either way |

### Local copies

Local log exports stay off-repository and private, and will be deleted after
grading (Operator-reported). That deletion has not happened. The statement does
not say separately whether it covers the downloaded logs bucket contents. No
agent has examined any local copy.

## Related observations (not separate incidents)

### Demo API key added by hand

- 16:35 CST: key `demo-20261129` added to the API key secret, digest only
  (Operator). No secret value was read for this report.
- Setting this secret by hand is the documented method
  (`modules/security/main.tf:79-88`).
- INC-20261125 recorded an HTTP-only listener and a bearer token sent in clear.
  The destroy targets list an HTTP forward listener and no other listener
  (Cleanup). Treat any key used against it as exposed, and do not reuse it.

### RESEARCHER_RANKING abstains

- 16:39-16:50, `DISTINCT_COAUTHOR_COUNT` (Operator): window 2016-2020 returned
  200 abstained (window not stored; loaded 2000-2025). Window 2000-2025
  returned 200 abstained with `NO_DETERMINISTIC_EVIDENCE`. `GET /v1/explain`
  returned 200.
- The 2000-2025 abstention also occurred on revision 14 (Demo), so it is not
  specific to the older build.
- The suspected cause (metrics overlay loaded first, base rows counted as the
  94,368 duplicates) is **disproven**: at 16:52 `GET /v1/graph/nodes` showed
  `displayName`, `orcid` and the 2000-2025 metrics on one node.
- Inference: the 94,368 duplicates equal the researcher count and fit the
  overlay rows merging onto existing nodes, as the exporter intends
  (`NeptuneCsvExporter.scala:43-45`). This was not verified.
- **Cause open.** Owner to investigate: rag-engineer, with storage-engineer.

## User-visible impact

- While Neptune was stopped, services reported not ready. The length of that
  period is not recorded.
- On revision 10, ranking questions abstained, coauthor query and replay
  returned 502, and the neighbors endpoint returned 400.
- On revisions 14 and 13, ranking abstained and coauthor queries returned 422.
  Neither captured query operation produced an answer.
- No wrong answer is recorded.
- Request volume and the number of affected users are not recorded.

## Recovery action

| Action | By | Result |
|---|---|---|
| Raise the spend limit | Operator | Neptune available 16:10 |
| ECS circuit-breaker rollback (automatic) | ECS | Revision 10 kept; it served the older build |
| Manual Neptune egress rule | Operator | Load could reach S3 |
| Fallback curl bulk load | Operator | LOAD_COMPLETED |
| Derived permission-fix images, hand-registered revisions 13 and 14 | Operator | Services started and reported ready; smoke test still failed |
| Environment teardown, then manual removal of the logs bucket | Human | Complete; see "Cleanup" |

No agent took any recovery action. No rollback was requested or run by any
work order for this report.

## Data-integrity assessment

- **No evidence of data corruption.** This is not a verification: no store was
  queried by the author, and the stores no longer exist.
- Neptune: the loader reported 0 parsing, datatype and insert errors (Demo).
  With `failOnError=FALSE`, a load can complete despite failed records, so the
  zero counters are what supports completeness, not the completed status.
- Staged input was 128,737 node IDs and 557,068 relationships, with 0 rejected
  rows (Raw). **No node or relationship count from the loaded graph is
  recorded**, so the graph was never reconciled against the staging.
- Node reads returned real data with the overlay merged (Operator). This is a
  spot check only.
- DynamoDB: the load was stopped on purpose and was **partial**. The number of
  items in the tables was not measured; see conflicts 1-3 in the derived
  summary. `raw/load-dynamo-partial.log` records `connectivityStored=false` and
  no completion line for `researcher_collaboration`. Whether this relates to the
  abstentions is not examined.
- Vectors: 0 ever written (Operator-reported). The 16:04 ingest was rejected
  with HTTP 429; a rerun was refused because the per-run ingestion manifest is
  immutable (Operator). This is outside the four events.
- Provenance gap: the Neptune load has no ledger entry (event 4).
- Teardown removed the stores and bucket contents on purpose, by the human. No
  Neptune snapshot remains (Cleanup). The logs bucket contents survive only as
  the local download (Operator-reported).

## Follow-up owner

The human architect owns the incident. Per-event owners are in the tables
above. Other open items:

| Open item | Owner |
|---|---|
| Keep local log exports and downloads private and off the repository, and delete them after grading. See INC-20261125 | Human architect |
| `MODEL_OUTPUT_INVALID` at synthesis: log the rejection reason, then diagnose | rag-engineer, with service-engineer |
| `RESEARCHER_RANKING` abstention | rag-engineer, with storage-engineer |
| Neighbors route signature defect, and align the docs with the served API | service-engineer, documentation-engineer |
| Rerun the smoke test after any future deployment | deploy-engineer |

## Preventive test or control

1. **Neptune egress check** (infra-engineer): a Terraform test or policy check
   that fails when the Neptune security group has no 443 egress rule to the S3
   prefix list.
2. **EMR permission check** (infra-engineer): before creating a cluster, check
   or simulate the service role for the actions EMR needs, including
   `ec2:CreateVpcEndpoint`.
3. **Image gate** (build-engineer, infra-engineer): as uid 10001, require every
   file and directory under `/app/lib` to be readable, and both the service main
   class and LoadMain to start, on the image whose digest is deployed.
4. **Rollout gate** (infra-engineer): fail a deploy when the serving revision is
   not the registered one.
5. **Rollback target check** (infra-engineer): confirm that the revision kept as
   a fallback comes from a pushed commit and has the provider settings the
   environment needs.
6. **Load record** (storage-engineer): a test that the `neptune` step writes a
   ledger entry for both success and failure.
7. **Spend control** (human architect): check the forecast and actual spend
   against the limit before opening a cloud window.
8. **Synthesis diagnostics** (rag-engineer): a test that a rejected model output
   records a redacted validation reason.
9. **Teardown of a retained bucket** (infra-engineer): keep the retained logs
   bucket's expiry and access controls in place when the bucket itself cannot be
   destroyed.

These are proposals. None is implemented by this report.

## Investigation notes

- Sources were files in the worktree and statements relayed in work orders. No
  AWS call, script, build, rollback or commit.
- Earlier versions of this report said it used log lines 1-22 and then 1-23,
  said revision 10 was serving, said the demo evidence and loader job ID were
  not available, and listed the logs bucket and three task-definition revisions
  as unresolved. Those statements are superseded.
- `inventory-before.txt` and `targets.txt` contain personal contact and network
  identifiers. They are not quoted here.
- The guard blocked Bash commands by command form: `cat`, `cd` and `git -C` in
  the first version, and a compound `cd`, `git ls-files` and `git -c` in later
  updates. Files were read with the Read tool or allowed `git` forms. The guard
  was not changed.
