# ScholarChain runbook

Operating notes for the `dev` environment in us-east-2, written 2026-11-29 from
repository state and archived evidence and updated on 2026-11-30.
**The environment was destroyed on 2026-11-30 ([section 11](#11-cleanup-human-only)).**
Sections 3 to 10 are operating procedure for a future environment and a record of
what happened; none of them describes a running system. Related: [infra README](../infra/terraform/README.md),
[architecture](architecture.md), [threat model](threat-model.md),
[evaluation](evaluation.md), [service limits](service-limits.md).

**Nothing in this runbook that touches AWS was replayed by its author.** The
command forms come from the README, the infra README, entry-point usage text and
operator records. "Operator-reported" means stated by the operator with no raw
log behind it: in [human-notes.md](agent-runs/phase-16-partB/human-notes.md)
or, for the later events of the window (spend limit, Neptune resume, first
embedding run, process kill, Neptune load start, service update), in the
[later-operator-facts file](../experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json)
transcribed from the operator's notes.
Placeholders are written `<like-this>`. Never put a secret, token or account ID
into a file, a ticket or a command line.

## 1. Who may do what

| Action | Who | Gate |
|---|---|---|
| `terraform apply` / `destroy` | Human only | reviewed plan, checksum, account, Region, cost |
| Deploy | `deploy-engineer` (`/deploy`) or the human | approved plan checksum, clean tree, approved environment |
| Standalone rollback | `incident-responder` (`/rollback`) or the human | human approval; one target |
| Pipeline and experiments | `experiment-engineer` or the human | approved manifest |
| Data deletion, queue redrive, IAM, KMS, scale changes | Human only | escalation table in [agents.md](agents.md) |
| Cleanup | Human only, interactive terminal | section 11 |

Agents may run live scripts only for environments the human listed in
`SCHOLARCHAIN_APPROVED_ENVS` before starting Claude Code.

## 2. State on 2026-11-30 (after cleanup)

| Item | State |
|---|---|
| Environment | **Destroyed**: all 213 targets gone, 212 by `cleanup.sh` and the logs bucket by hand (operator-reported, [section 11](#11-cleanup-human-only)). Nothing is serving |
| Last serving revisions (operator-reported) | `query-api` revision 14, `graph-evidence-api` revision 13, from derived images `83eadcc-permfix`, registered by hand (Terraform drift). The `embedding-worker` revision is not reported |
| Earlier on 2026-11-29 | The `83eadcc` revision 12 could not start; revision 10 (older `3c3e1a1` image) served until the derived images were deployed after 18:45 CST (operator-reported) |
| Served run | `run:2bc12c5074ef4570693dbf38123b85cc92936eea1827b22c43199c9a3207838e` on revision 14 (operator-reported; the saved [ranking response](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/query-ranking-2000-2025.response.json) carries it). The saved revision 10 query responses carried the sample run `run:f6023de3...` |
| Last readiness | 10 of 10 checks `ok` ([readyz.json](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/readyz.json); it holds no run ID) |
| Last behaviour | ranking abstains; direct coauthors 422 `MODEL_OUTPUT_INVALID`; smoke test `FAIL` ([section 8](#8-smoke-test)) |
| Neptune load | `LOAD_COMPLETED` on 2026-11-29 16:48 CST (section 6.3); the cluster no longer exists |
| DynamoDB load | Partial, stopped on purpose; the tables no longer exist |
| Vectors | 0: no vectors were ever written (operator-reported); the indexes were deleted at cleanup |
| EMR | Attempt failed; no usable cluster |

## 3. Operate

- Health: `GET /healthz` (process) and `GET /readyz` (dependencies). The ALB
  routes both to `query-api` only; `graph-evidence-api` readiness is seen
  through its target group ([infra README](../infra/terraform/README.md#mismatches-between-the-code-and-the-infrastructure)).
- `/readyz` probes Neptune and, for a selected model provider, the presence of
  its key. A stopped Neptune cluster makes both API services unready.
- Logs: CloudWatch log groups `/scholarchain/dev/<service>`. Never copy raw log
  lines. The groups of the destroyed environment held material from
  [INC-20261125](incidents/INC-20261125-debug-credential-logging.md); treat the
  local export of them the same way.
- Capacity: `query-api` 1 to 3 tasks, `graph-evidence-api` 1 to 2,
  `embedding-worker` 0 to 2 on queue depth.
- Alarms and a dashboard are defined in
  [modules/observability](../infra/terraform/modules/observability/). Their
  behaviour during the 2026-11-29 window is not recorded.

## 4. Deploy

Not replayed.

```bash
export AWS_REGION=us-east-2
scripts/package.sh                          # or: sbt packageJobs dockerLocal
scripts/plan.sh --env dev                   # clean tree; prints plan sha256 and counts
# human: review, then apply that exact plan file by hand
APPROVED_PLAN_SHA256=<sha256> scripts/deploy.sh --env dev
scripts/smoke-test.sh --env dev
```

Before deploying:

1. Put the API-key digests and each selected provider key into the secrets named
   by the Terraform outputs `api_keys_secret_name` and
   `provider_secret_names`. `/readyz` fails without them.
2. Confirm that Neptune is `available`. `/readyz` depends on it; on 2026-11-29 a
   stopped cluster caused the new revision to be rolled back automatically.
3. Confirm that the account is not paused by its spend limit (section 9.1).

After deploying, compare the running task revision with the deploy record.
**A deploy record is not proof of what is serving:** the 2026-11-29 record lists
revision 12, but the revision 12 image could not start and revision 10 kept
serving (section 9.5).

Last recorded deploy ([record](agent-runs/phase-16-partB/raw/deploy-record-dev-83eadcc.json)):
plan SHA-256 `dc69ec06ae8f69229ac82899462c42731d9bb013c9d80fed1adab5a17b0958d6`,
commit `83eadcc`, revisions 10 to 12.

## 5. Rollback

- **Automatic:** the ECS deployment circuit breaker returns a service to the
  previous revision when new tasks do not become healthy (observed 2026-11-29,
  operator-reported). It does so silently for `deploy.sh`'s record, so check the
  running revision.
- Revision 10 is what ran after the failed `83eadcc` rollout. Its neighbors
  route did not work (section 9.7) and its synthesis stage failed (section 9.6).
- **Manual** (not replayed, and no execution of it is recorded):

  ```bash
  scripts/rollback.sh --env dev --to-sha <previous approved sha> --region us-east-2
  scripts/smoke-test.sh --env dev --region us-east-2 --base-url <url>
  ```

Cautions:

- `/rollback` expects the target to be recorded under `reports/deployments/`.
  **That directory does not exist in this repository**; use the deploy records
  and phase reports to identify the target, with human approval.
- Revisions older than the provider switch call Bedrock, and after the apply the
  task roles no longer hold Bedrock rights
  ([infra README](../infra/terraform/README.md#model-providers-phase-16b)).
  Revision 10 (`3c3e1a1`) is such a revision.
- Revision 8 (`6ce56c9`) and earlier restore the credential-logging defect.
- Rollback changes no data. A loaded graph, vectors and tables stay as they are.
- None of the revisions named in this runbook can be used again: the cleanup of
  2026-11-30 deregistered every task-definition revision and the ECR images were
  deleted.

## 6. Data pipeline and loads

### 6.1 Local pipeline (the path that has worked)

The local real-data run used a 7.6 GiB machine, DBLP capped at 30,000 works and
entity-resolution adjudicator `off`. It ran in two parts with different heaps:
Hadoop with **4 GiB**, then entity resolution and Spark with **5 GiB**, reusing
the Hadoop output
([run record](agent-runs/phase-16-partB/raw/pipeline-run-real-2026-11-cap30k.json),
[phase-16c, "Settings that succeeded"](agent-runs/phase-16c/agent-report.md)).

Command form, with the variable and flag names taken from
[run-bounded-pipeline.sh](../scripts/run-bounded-pipeline.sh). **Not replayed:**

```bash
# 1. Hadoop. Without DBLP_SUBSET_MAX_WORKS the dev.conf default of 100000 applies.
DBLP_SUBSET_MAX_WORKS=30000 scripts/run-bounded-pipeline.sh --local \
  --input-root <dir> --name <run name> --stages hadoop --heap 4g
# 2. Entity resolution and Spark on that output (same --name)
DBLP_SUBSET_MAX_WORKS=30000 scripts/run-bounded-pipeline.sh --local \
  --input-root <dir> --name <run name> --stages er,spark --heap 5g
```

`--heap` applies to every stage of one invocation (default 4g), hence the two
calls. `<dir>` must be laid out like the S3 raw zone
(`<dataset>/snapshot=<YYYY-MM-DD>/<file>`).

Recorded times: Hadoop 5024 s, entity resolution 335 s, Spark 1378 s
([phase-16c](agent-runs/phase-16c/agent-report.md)). At 100,000 works entity
resolution has no successful run.

The EMR path is described in the
[infra README, Real-data run](../infra/terraform/README.md#real-data-run). It has
**not succeeded** (section 9.2).

### 6.2 LoadMain (Spark output to stores)

Usage text of the entry point:

```text
LoadMain --spark-output <dir> --run-id <run:<64 hex>> --snapshot <label>
         [--dry-run] [--targets dynamo,s3,neptune-csv,neptune] [--work-dir <dir>]
         [--neptune-timeout-seconds <n>] [--neptune-poll-seconds <n>]
(--targets neptune alone needs only --run-id)
```

It is run through sbt (`storage/runMain scholarchain.storage.loader.LoadMain ...`).
Exit codes: 0 loaded, 1 failed, 2 bad arguments or configuration, 3 loaded with
rejects ([phase-14b report](agent-runs/phase-14b/agent-report.md)). A live run
needs the application configuration environment.

**Documentation gap (defect, owner `storage-engineer`):** the loader needs
production configuration values and specific heap sizes that **no repository
artifact documents**. What the operator used on 2026-11-29 (operator-reported):

| Run | Heap | Extra setting | Notes |
|---|---|---|---|
| `--targets dynamo` | 5 GiB | none recorded | a **dry run** ran out of memory, because its in-memory item store holds every item; the live path streams |
| `--targets s3,neptune-csv` | 1.5 GiB | `SCHOLARCHAIN_STORAGE_LOAD_LEDGER_SEQUENCE=1` | run in parallel with the DynamoDB load |

The configuration values were taken from the deployed task definitions. The exact
JVM option syntax is not recorded. The archived DynamoDB log shows
`--targets dynamo,s3,neptune-csv`, not `dynamo` alone.

DynamoDB expectations:

- About 2,000 items per minute from one laptop client (operator-reported). Plan
  for hours, not minutes.
- Writes are conditional, so a rerun reports already-present items as
  `unchanged`. Resuming after a stop was not tested on this data.
- Stop only by ending the process on purpose, then record that the load is
  partial. Check for stray loader processes: one had to be killed at 16:08 CST
  (operator-reported).
- The load manifest's row total is **not** the number of items loaded.

### 6.3 Neptune bulk load

1. Stage the CSV: `--targets neptune-csv` (done: 128,737 node IDs, 557,068
   relationships, 0 rejects,
   [log](agent-runs/phase-16-partB/raw/load-s3nep.log)).
2. Confirm the cluster is `available`, and that the Neptune security group allows
   egress tcp/443 to the S3 prefix list (section 9.4).
3. Start the load with `--targets neptune --run-id <run>`. Neptune is reachable
   only inside the VPC, so it cannot be run from a laptop. **No script or document
   defines the one-off ECS task that this needs.**

What happened on 2026-11-29 (operator-reported):

- 16:13: LoadMain in the `query-api:12` image failed to start (section 9.5).
- 16:20: fallback one-off ECS task (family
  `scholarchain-dev-neptune-bulkload`, `query-api:12` image, `curl` with SigV4 to
  the Neptune loader API, task role `scholarchain-dev-loader`), with the same
  parameters as LoadMain **except `failOnError=FALSE`**. The first request hung
  (section 9.4).
- 16:24 to 16:48, after the manual egress rule: `LOAD_COMPLETED`.

| Loader field | Value |
|---|--:|
| totalRecords | 6,941,610 |
| totalDuplicates | 94,368 |
| parsingErrors | 0 |
| insertErrors | 0 |
| totalTimeSpent (db.serverless, maximum 4 NCU) | 1412 s |

"Records" is the loader's own unit; it is not a node or edge count. Loaded node
and relationship counts were not recorded or reconciled with the staged CSV.

## 7. Embedding ingestion

Usage text:

```text
IngestMain --input-dir <dir> [--index <name>] [--limit <n>] [--dry-run]
           [--run-id <run:...>] [--snapshot <label>]
```

- A live run needs `--limit`, `--run-id`, `--snapshot`, the configuration
  environment, both provider selections and, for Voyage, `VOYAGE_API_KEY` in the
  process environment. `IngestMain` does not read Secrets Manager. Never write
  the key into a file or a logged command, and never set the JVM property
  `jdk.httpclient.HttpClient.log`.
- **Documentation gap (defect, owner `rag-engineer`):** five required
  `SCHOLARCHAIN_RAG_*` limits are in **no deployed configuration**, and no
  document gives their values or the heap needed. Values set by hand on
  2026-11-29 (operator-reported):

  | Variable | Value |
  |---|---:|
  | `SCHOLARCHAIN_RAG_MAX_UNTRUSTED_CODE_POINTS` | 1000 |
  | `SCHOLARCHAIN_RAG_MAX_ABSTRACT_CODE_POINTS` | 4000 |
  | `SCHOLARCHAIN_RAG_MAX_TOKENS` | 512 |
  | `SCHOLARCHAIN_RAG_CHUNK_TOKENS` | 256 |
  | `SCHOLARCHAIN_RAG_CHUNK_OVERLAP_TOKENS` | 32 |

- Heap: 1.5 GiB ran out of memory; the rerun used 3 GiB (operator-reported).
- Rate limit: the first run (`--limit 10000`) wrote **0 vectors**; all 10,000
  items were rejected after `Voyage API: HTTP 429 after 3 attempt(s)`. The
  operator attributes this to the free-tier limit of 3 requests and 10,000 tokens
  per minute. Before a larger run, check the provider account's limits, start
  with a small `--limit`, and check the token counter and reject count.
- Abstracts are null in this pipeline.
- Reruns between 16:31 and 16:46 CST also wrote nothing (operator-reported):
  first `VOYAGE_API_KEY` was not set; then `researcher-profile-v1 --limit 200`
  ended with `STORAGE_REFUSED`, because the per-run manifest
  `ingestion-manifests/<run>.json` is immutable and the 16:04 run had already
  written it. **A failed run therefore blocks a later ingest of the same run ID**;
  no supported recovery is documented (owners `storage-engineer`,
  `rag-engineer`). Do not delete the manifest without a human data decision.
- Final vector count: 0. No vectors were ever written (operator-reported); the
  indexes were deleted at cleanup.

## 8. Smoke test

Not replayed.

```bash
SCHOLARCHAIN_API_TOKEN=<token> SMOKE_RESEARCHER_ID=<researcher id> \
  scripts/smoke-test.sh --env dev --region us-east-2 --base-url <url>
```

- Check names seen in a recorded run: `healthz`, `readyz`, `query`, `evidence`,
  `replay`, `idempotent-replay`, `no-token`, `bad-operation`
  ([Phase 15 log](agent-runs/phase-15/smoke-test-transcribed.log)).
- The researcher ID must exist in the run the services are configured to serve.
- No recorded run has passed the `evidence` check.
- The dev ALB was plain HTTP, so a token crossed the network unencrypted.
  In a new environment, rotate any token used that way. No token issued for the
  destroyed environment can authenticate anywhere
  ([section 11](#11-cleanup-human-only)).

**Latest result**, on `query-api` revision 14 (revision label operator-reported;
[smoke-test.log](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/smoke-test.log),
which holds no timestamp):

```text
PASS healthz                GET /healthz -> 200
PASS readyz                 GET /readyz -> 200
FAIL query                  POST /v1/query -> 422 (expected 200)
FAIL query-id           no queryId in the response
FAIL evidence            the query returned no evidence ID to fetch
FAIL replay                 POST /v1/query -> 422 (expected 200)
FAIL idempotent-replay    queryId '' vs '' or no Idempotent-Replayed header
PASS no-token               POST /v1/query -> 401
PASS bad-operation          POST /v1/query -> 422
SMOKE RESULT: FAIL (5 check(s) failed)
```

Earlier result, about 16:52 CST on 2026-11-29 on revision 10
([smoke-test.log](agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/smoke-test.log)):

```text
PASS healthz                GET /healthz -> 200
PASS readyz                 GET /readyz -> 200
FAIL query                  POST /v1/query -> 502 (expected 200)
FAIL query-id           no queryId in the response
FAIL evidence            the query returned no evidence ID to fetch
FAIL replay                 POST /v1/query -> 502 (expected 200)
FAIL idempotent-replay    queryId '' vs '' or no Idempotent-Replayed header
PASS no-token               POST /v1/query -> 401
PASS bad-operation          POST /v1/query -> 422
SMOKE RESULT: FAIL (5 check(s) failed)
```

Manual queries are not a smoke-test run.

## 9. Incidents

Procedure (`/incident`, owner `incident-responder`): capture evidence read-only;
record the incident in `docs/incidents/<id>.md` with ID, start and end, detection
source, impact, trace and run IDs, timeline, root cause, recovery, data
integrity, follow-up owner and preventive control; escalate data, security and
destructive actions to the human.

Reports:
[INC-20261125](incidents/INC-20261125-debug-credential-logging.md) (credential
logging) and [INC-20261129](incidents/INC-20261129-cloud-window.md) (the
2026-11-29 cloud window: sections 9.1, 9.2, 9.4 and 9.5).

### 9.1 AWS account spend limit paused resources (resolved)

| Field | Record (operator-reported) |
|---|---|
| Symptom | Neptune cluster `scholarchain-dev-graph` found STOPPED at 2026-11-29T21:42Z (15:42 CST); services failed `/readyz` on the Neptune check only |
| Cause | The account spend limit paused resources; `rds:StartDBCluster` was denied by the pause service control policy. The pause happened with the limit at 44 USD and the forecast at 70.53 USD; whether the forecast or actual spend triggered it is not verified |
| Action | Instructor emailed; limit raised to 50 USD at about 16:00 CST |
| Recovery | Neptune resumed; instance available at 16:10 CST |
| Data integrity | No assessment recorded |

If it happens again: an explicit SCP deny cannot be fixed from inside the
project. Do not retry or look for another path. Stop loads, record the state, and
ask the account owner to review the limit. The 50 USD figure is a **limit**, not
a cost.

### 9.2 EMR cluster terminated at creation (not resolved)

| Field | Record |
|---|---|
| Cluster | `j-009638610IM4DPX6TO6E`, `TERMINATED_WITH_ERRORS`, about 5 s after creation ([status](agent-runs/phase-16-partB/raw/emr-failure-j-009638610IM4DPX6TO6E.json)) |
| Cause | The EMR service role lacks `ec2:CreateVpcEndpoint`; EMR tried to create its `emr-service` VPC endpoint |
| Action | Not retried (budget and deadline) |
| Impact | Experiment A not run; no EMR evidence for Hadoop, entity resolution or Spark |

Possible fixes, **neither tried nor verified**: grant the permission to the EMR
service role, or pre-create the endpoint in Terraform. Both are security or
infrastructure changes for `infra-engineer`, reviewed and applied by a human.

### 9.3 Other common failures

| Symptom | Cause seen before | Action |
|---|---|---|
| New revision rolled back | `/readyz` failing | read which check fails; fix the dependency, then redeploy |
| `query-api` exits at start | missing serving run ID or snapshot configuration ([phase-14](agent-runs/phase-14/human-gate.md)) | set the serving run, plan, human apply |
| Query returns 200 without evidence | no loaded graph or vectors for the served run | check loads and `/v1/explain/{queryId}` |
| Ranking query returns 200 abstained | seen 2026-11-29: window 2016-2020 not stored (2000-2025 loaded); for 2000-2025, `NO_DETERMINISTIC_EVIDENCE`, cause **open** | check the window, `/v1/explain` and the run ID in the response (section 2) |
| Query returns 502 `DOWNSTREAM_FAILURE`, `stage=synthesis` | revision 10 used the blocked Bedrock (human-stated, section 9.6) | deploy a startable build with provider settings |
| Query returns 504 | stage timeout default of 8000 ms too short (section 9.8) | raise both timeouts |
| Query returns 422 `MODEL_OUTPUT_INVALID`, `stage=synthesis` | **open**; the reason is not logged (section 9.9) | none known |
| Neighbors returns 400 with or without window parameters | Cask route-signature defect, **open** (section 9.7) | needs a code change |
| Plan or apply denied outside us-east-2 | organization policy | use us-east-2 |
| Dead-letter queue grows | rejected items, or a revoked provider key with a backlog | fix the cause first; a redrive is a human data operation (SQS console "Start DLQ redrive"; not rehearsed) |
| Hadoop refuses to run | incomplete output root | use a new output root; do not delete evidence |
| Job stays `RUNNING` | deferred defect T7 | no recovery exists in code |
| Large log ingestion cost | DEBUG logging (Phase 15) | confirm `logback.xml` is in the image |

### 9.4 Bulk load hung: Neptune security group had no egress rule

Operator-reported; full record in
[INC-20261129](incidents/INC-20261129-cloud-window.md).

- Symptom: `POST /loader` hung until the 60 s client timeout.
- Cause: the Neptune security group had no egress rules (Terraform removes the
  default egress), so Neptune could not reach S3 through the gateway endpoint.
- Action at 16:23 CST: egress tcp/443 to the S3 prefix list **added by hand**.
  This is drift outside Terraform and a deviation. The Neptune security group and
  its VPC were removed at cleanup.
- Permanent fix (not made): the rule in the Terraform network module, reviewed
  and applied by a human (`infra-engineer`).

### 9.5 Packaging defect: the `83eadcc` image cannot load classes

Operator-reported.

- Symptom: LoadMain in the `query-api:12` image failed with
  `ClassNotFoundException scholarchain.storage.loader.LoadMain`; revision 12
  could not start, and the circuit breaker kept revision 10.
- Root cause (operator-reported, established after 18:45 CST on 2026-11-29):
  `/app/lib` in the `83eadcc` images was `drwx------` and owned by root, so the
  service user (uid 10001) could not read it. The
  [incident report](incidents/INC-20261129-cloud-window.md) records the same
  operator-reported cause; no agent inspected an image.
- Workaround (operator-reported): derived images `83eadcc-permfix`
  (`chmod -R a+rX /app`), without rebuilding the code, registered by hand as
  revision 13 (Terraform drift).
- **Not fixed in source; a documented follow-up** (owner `build-engineer`):
  [Dockerfile.service](../docker/Dockerfile.service) still sets modes only on the
  two scripts, not on `/app/lib`. Before any new deploy, fix the build and check
  the built image as the service user.

### 9.6 Query returns 502 at synthesis on revision 10

**Cause (human-stated):** the `query-api:10` task definition has no
`SCHOLARCHAIN_LLM_PROVIDER` or `SCHOLARCHAIN_EMBEDDING_PROVIDER`, while revision
12 sets `anthropic` and `voyage`. Revision 10 therefore used Bedrock, which is
blocked for this account, and the synthesis stage failed.

| Checked in the repository | Result |
|---|---|
| Variable names | Confirmed: `SCHOLARCHAIN_LLM_PROVIDER`, `SCHOLARCHAIN_EMBEDDING_PROVIDER` ([env-overrides.conf](../modules/core/src/main/resources/scholarchain/env-overrides.conf); set by [main.tf](../infra/terraform/environments/dev/main.tf)) |
| Default in the **current** code | **None.** A missing provider is a configuration error ([ProviderConfig.scala](../modules/core/src/main/scala/scholarchain/core/config/ProviderConfig.scala), [reference.conf](../modules/core/src/main/resources/reference.conf)). So the Bedrock behaviour is not a fallback of the current code |
| Older builds | The [infra README](../infra/terraform/README.md#model-providers-phase-16b) states that revisions older than the provider change call Bedrock, and that the task roles no longer hold Bedrock rights after the apply |

**Not verified:** the live task definitions' environment, and the code of the
revision 10 image, which is an older local build not in the pushed history. No
task log is in the evidence.

Outcome (operator-reported): the derived images of section 9.5 started with the
provider settings. On revision 14 `/readyz` reports both provider keys `ok`, and
the 502 was replaced by the failures in sections 9.8 and 9.9.

### 9.7 Neighbors route unusable on revision 10

- Revision 10, without parameters: 400 `parameter 'windowStartYear' is required`
  ([graph-neighbors.json](agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/graph-neighbors.json)).
- With the parameters: a Cask `Unknown arguments` 400 (operator-reported; no
  saved response).
- The operator reports the Cask signature defect as still **open** after the
  `83eadcc-permfix` deploy; no revision 13 or 14 neighbors response is saved.
- Reading of the current code (inference, not run):
  [CaskServer.scala](../modules/services/src/main/scala/scholarchain/services/server/CaskServer.scala)
  declares a catch-all route whose handler takes only the request object, with no
  argument for query parameters, which would make Cask refuse a query string.
  [GraphService.scala](../modules/services/src/main/scala/scholarchain/services/graph/GraphService.scala)
  requires the window parameters, so neither form could succeed. Owner
  `service-engineer`.

### 9.8 Query returns 504 at the default stage timeout

Operator-reported.

- Symptom: 504 responses with the default `stageTimeoutMillis` of 8000
  ([scholarchain-services.conf](../modules/services/src/main/resources/scholarchain-services.conf)
  holds that default).
- Action: `query-api` revision 14, registered by hand, set
  `SCHOLARCHAIN_SVC_STAGE_TIMEOUT_MILLIS=40000` and
  `SCHOLARCHAIN_OPS_SYNCHRONOUS_DEADLINE_MS=50000`.
- **Not in Terraform**: the dev environment does not set the stage timeout, so a
  new apply would return to 8000 (owner `infra-engineer`).

### 9.9 Open at cleanup: abstention and synthesis refusal

| Request on revision 14 | Observed | State |
|---|---|---|
| `RESEARCHER_RANKING`, 2000-2025 | 200, abstained, `NO_DETERMINISTIC_EVIDENCE` ([response](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/query-ranking-2000-2025.response.json)) | cause **open** |
| `DIRECT_COAUTHORS`, 2000-2025 | 422 `MODEL_OUTPUT_INVALID`, `stage=synthesis` ([response](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/query-coauthors.response.json)) | **open**; generation model `claude-haiku-5-5` (operator-reported); the reason for the refusal is not logged |

No evidence-backed answer has been observed.

## 10. Cost watch

- Fixed costs of a running environment: Neptune Serverless minimum capacity,
  NAT gateway, ALB, Fargate tasks
  ([unverified estimates](../infra/terraform/README.md#estimated-monthly-cost-us-east-2-order-of-magnitude-unverified-list-prices)).
- Model-provider charges are outside AWS Budgets and no code caps them.
- Actual figures (operator-reported, account billing page, 2026-11-30 14:12 CST):
  month-to-date **32.14 USD**, month-end forecast 34.53 USD, amount due 0.00 USD
  (covered by account credits). The instructor allows 25 USD plus "a few dollars
  if documented"; month-to-date is **7.14 USD over** 25 USD, documented here, and
  whether that is within the allowance is the instructor's decision. A
  per-service breakdown was **not captured**. Causes and details:
  [final report section 20](../reports/final-report.md#20-cost-analysis).
- Spend limit (operator-reported): resources were paused with the limit at
  44 USD and the forecast at 70.53 USD (whether forecast or actual spend
  triggered it is not verified); raised to 50 USD about 16:00 CST on 2026-11-29;
  set back to 44 USD after cleanup.

## 11. Cleanup (human only)

**Executed by the human on 2026-11-30** (operator-reported; inventories below).
No earlier rehearsal is recorded. No agent ran any step.

What was done:

1. Evidence archived as `evidence/4c75773` (local only; `SHA256SUMS` OK; a second
   copy kept outside the repository). Not committed.
2. CloudWatch log groups exported locally. Not committed.
3. Plan `dev-4c75773` applied by hand with `protect_stateful=false` and
   `enable_emr=false`; 0 stateful replacements.
4. The raw, graph and rag buckets were emptied deliberately (all versions) and
   all ECR images deleted.
5. `cleanup.sh` executed the reviewed plan (SHA-256 `7c6c1be2...777b`):
   **212 of 213** targets destroyed.
6. `cleanup.sh` retained the logs bucket (`BucketNotEmpty`).
7. Remaining task-definition revisions deregistered, including the hand-made
   revisions 13 and 14 and the `scholarchain-dev-neptune-bulkload` family
   ([after-inventory](agent-runs/phase-17/cleanup/inventory-after.txt)).
8. About 14:45 CST, logs bucket: a live check confirmed that its lifecycle
   configuration, public access block and policy were gone after the destroy; its
   contents were downloaded locally (not committed); it was emptied (all
   versions) and deleted.

**Cleanup is complete: all 213 targets are gone** (212 by `cleanup.sh`, the logs
bucket by hand after export). No ScholarChain S3 bucket remains. `query-api`
revision 15, `graph-evidence-api` revision 14 and `embedding-worker` revision 13
are the three task definitions that Terraform replaced in the `dev-4c75773` apply
(the plan listed them as "must be replaced"); all are deregistered.

Records: [inventory-before.txt](agent-runs/phase-17/cleanup/inventory-before.txt),
[targets.txt](agent-runs/phase-17/cleanup/targets.txt),
[inventory-after.txt](agent-runs/phase-17/cleanup/inventory-after.txt) (not yet
committed when this was written). The before-list is a list of Terraform resource
addresses. The after-list is an AWS listing taken 2026-11-30 12:51 CST that covers
only some resource types. **It is the earlier listing and still shows the logs
bucket**, which was deleted later; no listing taken after that is saved.

| Category | Before (Terraform addresses) | After (12:51 CST listing) | Retained, and why |
|---|---|---|---|
| EMR (ephemeral) | no EMR cluster address; EMR IAM roles and security groups listed | not queried; those roles and groups are in the target list | none reported |
| ECS services and tasks | 1 cluster, 3 services, 3 task definitions | clusters: 0; INACTIVE task definitions: query-api 1-15, graph-evidence-api 1-14, embedding-worker 1-13, neptune-bulkload 1-2 (44) | deregistered revisions are still listed, as INACTIVE |
| ALB, VPC, NAT | 1 ALB, 1 VPC, 1 NAT gateway, 1 elastic IP | load balancers: none; VPCs: none; NAT gateway and elastic IP not queried (both in the target list) | none reported |
| Neptune and snapshots | 1 cluster, 1 instance; snapshots are not in the list | clusters: none; snapshots: none | none |
| DynamoDB tables | 7 | none | none |
| S3 Vectors indexes and bucket | 5 indexes, 1 vector bucket | **not queried**; all 6 are in the target list | none reported |
| SQS queues | 2 | not queried; both are in the target list | none reported |
| OpenSearch | none: not implemented | none | not applicable |
| ECR images | 3 repositories (images are not listed) | repositories: none; images deleted beforehand (operator-reported) | none |
| S3 buckets and evidence | 6 buckets | 1 at 12:51: the logs bucket | none: the logs bucket was exported, emptied and deleted about 14:45 CST (operator-reported). Evidence archive is local |
| Terraform state (local) | the after-file names a `state-before.json`, which is not among the files read | **cannot be derived** from these files | state is local; not read by any agent |
| KMS key and secrets (deletion windows) | 1 key and alias, 3 secrets | 3 secrets scheduled for deletion (API keys, including the demo key; Voyage; Anthropic). The KMS key was **not queried** (it is in the target list) | purge automatically after the recovery window (operator-reported) |
| CloudWatch log groups, including the Neptune audit group | 6 groups (5 service, EMR-step and pipeline groups, and the VPC flow log). **No Neptune audit group is in the list** | **not queried**; the 6 are in the target list | none: the leftover groups (Neptune audit, container insights) were deleted by the human later on 2026-11-30 (operator-reported; after this listing, no listing saved) |

Also done by the human on 2026-11-30 (operator-reported):

- the leftover CloudWatch log groups, which Terraform did not manage (Neptune
  audit, container insights), were deleted;
- the Anthropic and Voyage API keys were revoked.

Tokens, secrets and local copies (operator-reported):

- the `api-keys` secret is scheduled for deletion and the services are destroyed,
  so no issued API token can authenticate anywhere;
- scheduled secrets purge automatically after the recovery window;
- the local log exports, including the logs-bucket download, stay off the
  repository and private and **will be deleted after grading** (the one remaining
  action). They may hold material from
  [INC-20261125](incidents/INC-20261125-debug-credential-logging.md) (not
  checked).

Of the three items made by hand on 2026-11-29: the Neptune egress rule went with
its security group and VPC (inference; no separate check of the rule is
recorded); the demo API key `demo-20261129` is inside a secret
scheduled for deletion and cannot authenticate anywhere; the bulk-load task
definitions are deregistered.

For a future environment, follow the
[infra README, Cleanup](../infra/terraform/README.md#cleanup): lift protection by
a reviewed human change, empty buckets deliberately, review the plan saved by the
`cleanup.sh` dry run, then confirm it from the same commit with a clean tree.
`SCHOLARCHAIN_APPROVED_ENVS` must list the environment.
