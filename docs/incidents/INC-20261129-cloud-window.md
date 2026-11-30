# INC-20261129-cloud-window

Four failures during the 2026-11-29 cloud window: a spend-limit pause, an EMR
cluster failure, a missing Neptune egress rule, and a service image (83eadcc)
that could start neither the loader nor the service.

| Field | Value |
|---|---|
| Incident ID | INC-20261129-cloud-window |
| Status | **OPEN**. Event 1 resolved; event 3 worked around by a manual change; events 2 and 4 open. The older revision 10 is serving and the smoke test fails |
| Environment | dev, us-east-2, account `<account-id>` |
| Start (UTC) | 2026-11-29T08:42:28Z (EMR cluster created; it failed 5 s later). The start of the spend-limit pause is not recorded |
| End (UTC) | Not ended. Latest log entry: about 2026-11-29T22:54Z |
| Commit | 83eadcc (plan and images; never served). Revision 10 serves image 3c3e1a1. Served data was produced by Hadoop code 5977cd7 and ER and Spark code 8f98ceb |
| Report type | Written after the fact. The author made no AWS call and took no recovery action |
| Author | incident-responder |

## Evidence and how to read it

| Label | Meaning |
|---|---|
| **Raw** | A log or status file under `docs/agent-runs/phase-16-partB/raw/` |
| **Code** | Read in the repository at this worktree. It shows what is declared, not what is live |
| **Operator** | Reported in `docs/agent-runs/phase-16-partB/human-notes.md`, with no raw log. No agent verified it |
| **Human-stated** | Stated by the human and relayed to the author in the work order; not in the operator log. No agent verified it |
| **Inference** | The author's reasoning. Not observed |

- `human-notes.md` is append-only. This report uses lines 1-23, SHA-256
  `79cd74c22652d0ae46530ab2503d3f6e6094027a2725a80e48215898f75757ed`.
- `experiments/evaluation/derived/partB-83eadcc-20261129T215651Z/summary.md`
  covers these log lines, including the bulk load and the failure of revision
  12 to start. It records the final vector count and the raw smoke output as
  still to be supplied.
- Operator demo evidence is in `~/demo-evidence-2026-11-29/` on the operator's
  machine, including `smoke-test.log` (SMOKE RESULT FAIL, 5 checks;
  Human-stated). The human is to copy it into
  `docs/agent-runs/phase-16-partB/`, without the load balancer hostname. **The
  author has not read it**, and it is not yet part of the repository evidence.
- Times marked CST are UTC-6. Operator lines mostly give no zone; they are read
  as CST. One line is explicitly UTC (21:42Z).

## Current state (latest record, 16:54 CST)

- **Revision 12 (image 83eadcc) could not start** (Operator). ECS stopped the
  pending task at 16:17, and the circuit breaker kept revision 10.
- **Revision 10 is serving.** Its image is 3c3e1a1, an older local build that is
  not in the pushed history (Operator; not verified).
- **Smoke test: FAIL (5 checks)** at 16:52 (Operator). `healthz`, `readyz`, 401
  and 422 pass. Query and replay return 502, and the evidence check was not
  reached.
- On revision 10 (Operator): `GET /v1/graph/nodes` returns 200 with real Neptune
  data; `POST /v1/query` DIRECT_COAUTHORS returns 502 `DOWNSTREAM_FAILURE` at
  `stage=synthesis`.
- The 16:39 line labels the serving revision as 12. The later lines show that
  revision 12 never started, so, as an inference, the 16:39-16:50 results came
  from revision 10.

### 502 at synthesis (Human-stated cause)

- `query-api:10` has no LLM or embedding provider variables. Revision 12 has the
  anthropic and voyage settings.
- Revision 10 therefore falls back to Bedrock, which is blocked.
- Not verified: no task definition or log was read. The statement covers the
  synthesis stage; whether the replay 502 has the same cause is not recorded.

### Neighbors endpoint defect in the old build (Human-stated)

- `GET /v1/graph/nodes/{id}/neighbors` returns 400 `windowStartYear is required`
  without parameters, and a Cask `Unknown arguments` 400 with them. So neither
  form works.
- The operator log (line 23) notes that the signature differs from the current
  docs (older API).
- Not verified, and not tested against 83eadcc.

## Combined timeline

| UTC (2026-11-29) | CST | Event | Source |
|---|---|---|---|
| 08:41:26 | 02:41 | Plan dev-83eadcc generated (add 12, change 6, destroy 3); applied by the human | Raw, Operator |
| 08:42:28 | 02:42 | EMR cluster `j-009638610IM4DPX6TO6E` created | Raw |
| 08:42:33 | 02:42 | EMR cluster TERMINATED_WITH_ERRORS | Raw |
| 08:56:06 | 02:56 | Deploy record: revision 12 for all three services, previous revision 10 | Raw |
| 21:42 | 15:42 | Neptune found STOPPED; start denied; services on revision 10 | Operator |
| about 22:00 | about 16:00 | Spend limit raised to USD 50 | Operator |
| 22:10 | 16:10 | Neptune instance available (cluster backing-up) | Operator |
| 22:13 | 16:13 | LoadMain in the query-api:12 image fails with ClassNotFoundException | Operator |
| about 22:15 | about 16:15 | One-off bulk load task noted; query-api and graph-evidence-api moved to revision 12 | Operator |
| 22:17 | 16:17 | ECS stops the pending revision 12 task; revision 10 is kept | Operator |
| 22:20 | 16:20 | Fallback curl task; first `POST /loader` hangs (60 s timeout) | Operator |
| 22:23 | 16:23 | Manual Neptune egress rule added | Operator |
| 22:24 to 22:48 | 16:24 to 16:48 | Bulk load runs and ends LOAD_COMPLETED | Operator |
| 22:35 | 16:35 | Demo API key added by hand | Operator |
| 22:39 to 22:50 | 16:39 to 16:50 | `/readyz` all ok; ranking queries abstain | Operator |
| about 22:52 | 16:52 | Services on revision 10; smoke test FAIL; duplicate-row theory disproven | Operator |
| about 22:54 | 16:54 | Revision 12 start failure and its cause recorded | Operator |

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
| Fallback task family | `scholarchain-dev-neptune-bulkload` |
| Neptune loader job ID | **Not recorded** |
| ECS task IDs, application trace IDs | **Not recorded** |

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
pause SCP blocked the restart. The SCP text was not read by any agent. Neither
the spend that reached the limit nor its previous value is recorded.

**Actions taken.** The operator emailed the instructor, and the limit was
raised. USD 50 is a limit, not a measured cost.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Decide the spend limit, and watch spend before the next window | Human architect |
| Document the pause symptom (Neptune STOPPED, start denied) in the runbook | documentation-engineer |

## Event 2: EMR cluster failure

**State: OPEN.** Not retried.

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
| Check for leftover EMR resources at cleanup | Human architect |

## Event 3: Neptune security group had no egress rule

**State: WORKED AROUND** by a manual change. The Terraform defect is open.

| Time (CST) | Event |
|---|---|
| 16:20 | First `POST /loader` hangs; curl times out at 60 s |
| 16:23 | Egress rule added by hand: tcp/443 to the S3 prefix list |
| 16:24 | Bulk load running |
| 16:48 | LOAD_COMPLETED |

**Impact.** No bulk load was possible. The graph could not be populated until
the rule was added.

**Detection.** The hanging loader request (Operator).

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
- **Observed effect (Operator):** the request hung before the rule and the load
  completed after it. The live rules were not read by any agent.

This defect is independent of event 4: as an inference, LoadMain would have met
the same block.

**Actions taken.** The manual rule above.

**This change is drift outside Terraform.** It is a defect under CLAUDE.md "No
direct cloud-console mutation as an implementation path", and a security change
made without the code review path. It is still in place as far as the log shows.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Remove the manual rule at cleanup and verify it is gone. Do not rely on a Terraform plan to show it: a standalone rule added out of band is not tracked by the per-rule resources | Human architect |
| Add an egress rule from the Neptune group, tcp/443, to the S3 managed prefix list only, in the network module | infra-engineer. **Security change: code review and human sign-off; human applies** |
| Before applying the fix, remove the manual rule, or the apply is expected to fail on a duplicate rule (inference) | Human architect |

## Event 4: the 83eadcc image could not start

**State: OPEN.** The load was worked around; revision 12 never served.

| Time (CST) | Event |
|---|---|
| 16:13 | LoadMain in the query-api:12 image fails: `ClassNotFoundException scholarchain.storage.loader.LoadMain` |
| 16:17 | ECS stops the pending revision 12 task; the circuit breaker keeps revision 10 |
| 16:20 | Fallback one-off task: query-api:12 image, curl with SigV4 to the Neptune loader API, task role `scholarchain-dev-loader` |
| 16:24 to 16:48 | Load completes |

**Impact.** The supported load path could not be used, and the load ran through
an unreviewed substitute. The 83eadcc code never served: the older revision 10
stayed, with the query failures and the neighbors defect described under
"Current state".

**Detection.** The task failure and the stopped revision 12 task (Operator). No
raw log of either is in the evidence.

**Root cause (Operator).** `/app/lib` in the 83eadcc image is not readable by
the service user (uid 10001). The loader failure and the failure of revision 12
to start have this one cause.

**What was not independently verified.**

- No image was inspected, and no ECS stop reason or task log was read by any
  agent. The file modes in the image are not recorded.
- **Why** the files are unreadable is not established. As an inference from the
  code: `docker/Dockerfile.service:17-20` copies `payload/` as root-owned and
  calls it "world-readable", but only the two scripts get a `chmod`. The modes
  of `lib/` come from the files staged by `build.sbt:212-224`, and nothing sets
  or checks them. The image runs as 10001 (line 25), and `docker/launch.sh:16`
  uses `-cp "/app/lib/*"`.
- Whether the other two 83eadcc images have the same defect is not recorded.
  They share the Dockerfile and the staging step (inference).

**Deploy gate gap (Code).** `scripts/deploy.sh:205-216` waits with
`ecs wait services-stable` and then writes the release record. It does not check
that the stable deployment is the new revision. Inference: the wait can succeed
after a circuit-breaker rollback. This would explain a deploy record that lists
revision 12 although that revision could not start. How many rollbacks occurred,
and when the first one happened, is not established.

**Owner of packaging (docs/agents.md):** build-engineer owns `build.sbt`,
`Dockerfile*` and `docker/**`. storage-engineer owns LoadMain. infra-engineer
owns `scripts/deploy.sh`.

**Actions taken.** The fallback task. Per the operator, it used the same
parameters as LoadMain except `failOnError=FALSE`; LoadMain uses
`failOnError=true`
(`modules/storage/src/main/scala/scholarchain/storage/aws/NeptuneAdapters.scala:55`).
The task script is not in the evidence, so the parameter match is not verified.
No script under `scripts/` is recorded as creating this task family, so, as an
inference, it is also a resource made outside Terraform and approved scripts.

**Bulk load result (Operator).**

| Field | Value |
|---|---|
| Status | LOAD_COMPLETED |
| totalRecords | 6,941,610 |
| totalDuplicates | 94,368 |
| parsingErrors | 0 |
| insertErrors | 0 |
| totalTimeSpent | 1412 s (db.serverless, max 4 NCU) |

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
- The ledger table itself was not read, and the notes record no manual entry.
- So the only record of the load in the evidence is the operator log, without a
  loader job ID or status payload.

**Follow-ups.**

| Follow-up | Owner |
|---|---|
| Record the file modes in the 83eadcc image, set modes explicitly in the build, and rebuild | build-engineer |
| Run `docker/test/launch-args-image-test.sh` against each built image. It runs LoadMain as the image user and is not part of `sbt check`; no run for 83eadcc is recorded | build-engineer (test), infra-engineer (script gate) |
| Make `deploy.sh` fail when a service's primary deployment is not the newly registered revision | infra-engineer |
| Redeploy a fixed image under a new commit tag, then run the smoke test | deploy-engineer (`/deploy` approval) |
| Record the Neptune bulk load (job ID, parameters, `failOnError`, final counts) in the run ledger | storage-engineer |
| Save the loader status payload and task logs before cleanup, if still available | Human architect |
| Deregister the one-off task definition family at cleanup | Human architect |
| Provide a reviewed script for the one-off load task | infra-engineer |

## Related observations (not separate incidents)

### Demo API key added by hand

- 16:35 CST: key `demo-20261129` added to the API key secret, digest only
  (Operator). No secret value was read for this report.
- Setting this secret by hand is the documented method
  (`modules/security/main.tf:79-88`). The key itself is temporary.
- Follow-up: **remove the key at cleanup** (human architect; security change).
- INC-20261125 recorded an HTTP-only listener and a bearer token sent in clear.
  The listener was not rechecked. If it is unchanged, treat any key used against
  it as exposed.

### RESEARCHER_RANKING abstains

- 16:39-16:50, `DISTINCT_COAUTHOR_COUNT` (Operator): window 2016-2020 returned
  200 abstained (window not stored; loaded 2000-2025). Window 2000-2025
  returned 200 abstained with `NO_DETERMINISTIC_EVIDENCE`. `GET /v1/explain`
  returned 200.
- As an inference, these ran on revision 10, the older build.
- The suspected cause (metrics overlay loaded first, base rows counted as the
  94,368 duplicates) is **disproven**: at 16:52 `GET /v1/graph/nodes` showed
  `displayName`, `orcid` and the 2000-2025 metrics on one node.
- Inference: the 94,368 duplicates equal the researcher count and fit the
  overlay rows merging onto existing nodes, as the exporter intends
  (`NeptuneCsvExporter.scala:43-45`). This was not verified.
- **Cause unknown.** Owner to investigate: rag-engineer, with storage-engineer.

## User-visible impact

- While Neptune was stopped, services reported not ready. The length of that
  period is not recorded.
- At 16:39-16:50, ranking questions abstained. No wrong answer is recorded.
- At 16:52-16:54, query and replay returned 502, and the neighbors endpoint
  returned 400. Graph node reads returned 200. This is the latest recorded
  state.
- Request volume and the number of affected users are not recorded.

## Recovery action

| Action | By | Result |
|---|---|---|
| Raise the spend limit | Operator | Neptune available 16:10 |
| ECS circuit-breaker rollback (automatic) | ECS | Revision 10 kept; it serves the older build |
| Manual Neptune egress rule | Operator | Load could reach S3 |
| Fallback curl bulk load | Operator | LOAD_COMPLETED |

No agent took any recovery action. No rollback was requested or run by this
work order.

## Data-integrity assessment

- **No evidence of data loss or corruption.** This is not a verification: no
  store was queried by the author.
- Neptune: the loader reported 0 parsing errors and 0 insert errors (Operator).
  With `failOnError=FALSE`, a load can complete despite failed records, so the
  two zero counters are what supports completeness, not the completed status.
- Staged input was 128,737 node IDs and 557,068 relationships, with 0 rejected
  rows (Raw). **No node or relationship count from the loaded graph is
  recorded**, so the graph has not been reconciled against the staging.
- Node reads returned real data with the overlay merged (Operator). This is a
  spot check only.
- DynamoDB: the load was stopped on purpose and is **partial**. The number of
  items in the tables was not measured; see conflicts 1-3 in the derived
  summary. `raw/load-dynamo-partial.log` records `connectivityStored=false` and
  no completion line for `researcher_collaboration`. Whether this relates to the
  abstentions is not examined.
- Vectors: 0 recorded at the last count. The 16:04 ingest was rejected with HTTP
  429; a rerun was refused because the per-run ingestion manifest is immutable
  (Operator). This is outside the four events.
- Provenance gap: the Neptune load has no ledger entry (event 4).

## Follow-up owner

The human architect owns the incident: cleanup, the manual security group rule,
the demo key, the one-off task definition, and approval of the IAM and security
group changes. Per-event owners are in the tables above. Not assigned to an
event:

| Open item | Owner |
|---|---|
| Copy the demo evidence into `docs/agent-runs/phase-16-partB/`, removing the load balancer hostname and account ID | Human architect |
| Synthesis 502: any revision that serves needs its provider settings; confirm from the task definition and logs | infra-engineer (task configuration), deploy-engineer (rollout) |
| Neighbors endpoint: check it on the fixed build, and align the docs with the served API | service-engineer, documentation-engineer |
| Rerun the smoke test after any change | deploy-engineer |

## Preventive test or control

1. **Neptune egress check** (infra-engineer): a Terraform test or policy check
   that fails when the Neptune security group has no 443 egress rule to the S3
   prefix list.
2. **EMR permission check** (infra-engineer): before creating a cluster, check
   or simulate the service role for the actions EMR needs, including
   `ec2:CreateVpcEndpoint`.
3. **Image gate** (build-engineer, infra-engineer): as uid 10001, require every
   file in `/app/lib` to be readable, and both the service main class and
   LoadMain to start, on the image whose digest is deployed.
4. **Rollout gate** (infra-engineer): fail a deploy when the serving revision is
   not the registered one.
5. **Rollback target check** (infra-engineer): confirm that the revision kept as
   a fallback comes from a pushed commit and has the provider settings the
   environment needs.
6. **Load record** (storage-engineer): a test that the `neptune` step writes a
   ledger entry for both success and failure.
7. **Spend control** (human architect): check remaining budget against the limit
   before opening a cloud window.

These are proposals. None is implemented by this report.

## Investigation notes

- Sources were files in the worktree and statements relayed in the work orders.
  No AWS call, script, build, rollback or commit.
- An earlier version of this report said it used log lines 1-22. The checksum it
  gave belongs to the 23-line file; line 23 was added after the author's read.
  That version also called the packaging cause not established and treated
  revision 12 as having served. Both are corrected here.
- The guard blocked five Bash commands by command form: `cat build.sbt`; a
  `cat` of raw evidence files; a `cd` into the evaluation directory;
  `git -C ... ls-files`; and `git -C ... log`. The files were read with the Read
  tool, as the work order directs. File history was not examined. The guard was
  not changed.
