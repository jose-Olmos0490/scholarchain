# ScholarChain infrastructure (Terraform)

Owner: `infra-engineer`. Agents author and plan; **a human applies**. Nothing in this
repository applies, destroys or mutates AWS. All infrastructure lives here; there is no
CloudFormation, CDK or console-only resource.

## Layout

```text
infra/terraform/
  README.md                         this file
  .checkov.yaml                     scan configuration, every skip justified
  environments/dev/
    versions.tf                     Terraform >= 1.10.0, aws provider = 6.74.0 (exact)
    providers.tf                    provider, allowed_account_ids, default_tags
    variables.tf  main.tf  outputs.tf
    backend.tf.example              S3 backend with use_lockfile (not active)
    terraform.tfvars.example        placeholders only, no secrets
  modules/
    security/       KMS key, Secrets Manager secret NAMES (no values)
    foundation/     alarm SNS topic, AWS Budgets alert
    network/        VPC, 2 AZ, subnets, 1 NAT, S3+DynamoDB gateway endpoints, security groups
    datalake/       raw, curated, graph, rag, artifacts, logs buckets
    dynamodb/       the seven tables the code uses
    vectors/        S3 Vectors bucket and the five indexes
    messaging/      embedding work queue + dead-letter queue
    logging/        CloudWatch log groups
    registry/       ECR repositories (immutable tags, scan on push)
    neptune/        Neptune Serverless + bulk-loader role     (enable_neptune)
    iam/            task, execution, loader, EMR, Step Functions, deployment roles
    compute/        ECS cluster, Fargate services, ALB, Cloud Map, auto scaling
    emr/            EMR cluster with managed scaling          (enable_emr)
    pipeline/       Step Functions state machine              (enable_emr)
    observability/  dashboard and alarms
```

Module dependency graph (an arrow means "uses outputs of"):

```text
security --> foundation, network, datalake, dynamodb, messaging, logging, registry, neptune, emr
network  --> neptune, compute, emr
datalake --> neptune, iam, compute (ALB log bucket), emr (log URI)
dynamodb --> iam, observability          vectors --> iam
messaging --> iam, compute, observability   logging --> iam, compute, pipeline
registry --> iam, compute                neptune --> iam
iam      --> compute, emr, pipeline      emr --> iam (cluster ARN scopes the Step Functions role)
compute  --> observability               foundation --> observability
```

The `iam <-> emr` edge is not a cycle at resource level: the EMR cluster needs the EMR
roles, and only the Step Functions role policy needs the cluster ARN.

## How to use (human steps)

1. `cp environments/dev/terraform.tfvars.example environments/dev/terraform.tfvars`, edit it.
2. `scripts/plan.sh --env dev` (a `--allow-dirty` plan is written as `<env>-<sha>.DIRTY.tfplan`, marked `dirty=true`, and `deploy.sh` refuses it; `deploy.sh` also refuses an owner tag of `CHANGE_ME`; writes `/tmp/scholarchain-plans/dev-<sha>.tfplan`, prints
   the full plan, the sha256, add/change/destroy counts, IAM and stateful changes).
3. The human reviews the plan, checks the account, Region and cost, and **applies that exact
   plan file by hand** (`terraform -chdir=... apply <plan file>`). No script and no agent
   does this.
4. Put the API-key digests into the secret named by the output `api_keys_secret_name`, and
   each provider API key (a plain string holding only the key) into the secrets named by the
   output `provider_secret_names` (all out of band; Terraform never sees a value). Do this
   **before** deploying: the ALB health check is `/readyz`, which fails while the key of a
   selected provider is missing.
5. `APPROVED_PLAN_SHA256=<sha256> scripts/deploy.sh --env dev` pushes images tagged by Git
   SHA and rolls the services. Then `scripts/smoke-test.sh --env dev`.

First apply creates ECS services with desired count 0 and no image. Until `deploy.sh` pushes the
first images the target groups have no healthy targets, so the no-healthy-targets alarm is
expected to fire once.

## Model providers (Phase 16b)

Bedrock is not authorized for the account; the instructor approved the Anthropic API
(generation) and Voyage AI `voyage-4-lite` (embeddings). Bedrock stays selectable.

| Topic | Behaviour |
|---|---|
| Selection | `llm_provider` and `embedding_provider` are required, with no default. They select the environment variables and the IAM rights. |
| Secrets | `scholarchain/<env>/anthropic-api-key` and `scholarchain/<env>/voyage-api-key`, encrypted with the environment key. Both always exist; Terraform holds no value. |
| IAM, query-api | `GetSecretValue` on exactly the secrets of the selected providers. `bedrock:InvokeModel` only for a provider set to `bedrock`. |
| IAM, embedding-worker | With `voyage`: `GetSecretValue` on the Voyage secret, and key decrypt through Secrets Manager for that secret only. |
| IAM, graph-evidence-api | No provider secret and no model. |
| Network | No rule changed. The services security group already allows egress on 443 to `0.0.0.0/0` through the NAT gateway; it is not limited to the provider hosts. |
| Put batch | With `voyage`, the embedding worker gets `SCHOLARCHAIN_STORAGE_PUT_VECTORS_BATCH_SIZE` from `voyage_settings.batch_size` (128), the same value as the Voyage batch size, so one put batch is one Voyage request. With `bedrock` it is not set (code default 500). |
| Embedding identity | With `voyage`, `EMBEDDING_MODEL_ID` and `EMBEDDING_MODEL_VERSION` come from the `voyage_*` variables. Index names stay `-v1` (no vector had been written). Changing the model after vectors exist needs new index versions. |
| Cost | Provider charges are outside AWS Budgets and no code caps them; they are tracked by hand. |

Request fan-out of one query with the defaults: at most 8 Anthropic requests (2 model stages x
(1 + `llm_max_retries` 1) x (1 + Anthropic `max_retries` 1) x (1 + `max_workflow_retries` 0))
and 2 Voyage requests (1 + `query_max_retries` 1). A client that resubmits starts a new count.
`max_workflow_retries = 0` also means a retryable failure of any stage, stores included, is
returned to the caller instead of re-running the workflow.

Local tools: `IngestMain` (module `rag`; no script here runs it) does not read Secrets Manager.
It needs both provider variables and their settings, and a live Voyage run needs
`VOYAGE_API_KEY` in its environment. Never write a key into a file or a logged command. Never
set the JVM property `jdk.httpclient.HttpClient.log`: it can print key headers.

Rollback: task definition revisions older than this change call Bedrock, and after an apply
with the external providers the task roles no longer have Bedrock rights.

## Real-data run

`aws_region` has no default; the plan script passes the resolved Region.

### S3 raw layout the pipeline reads

The state machine passes `--input-root s3://<raw bucket>/` to `PipelineDriver`. The driver
(`modules/hadoop`, `driver/PipelineDriver.scala`, `discoverInputs`) lists that root
recursively and takes **every** matching file:

```text
s3://scholarchain-<env>-raw-<account>-<region>/
  dblp/snapshot=2026-11-01/dblp-2026-11-01.xml.gz
  dblp/snapshot=2026-11-01/dblp-2023-06-28.dtd     (path set by SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH)
  openalex/snapshot=<date>/*.jsonl[.gz|.bz2]
  orcid/snapshot=<date>/*.xml[.gz|.bz2]
  crossref/snapshot=<date>/*.jsonl[.gz|.bz2]
  <any of the above>.sha256                        (ignored by the driver)
```

| Rule | Behaviour of the code |
|---|---|
| Dataset | The first path segment: `dblp`, `openalex`, `orcid`, `crossref`. A file directly under the root is ignored. |
| Kind | From the file name. `dblp` and `orcid`: XML suffixes. `openalex` and `crossref`: JSON Lines suffixes; an OpenAlex name containing `author` is read as authors, else works. Anything else is silently ignored. |
| Snapshot label | The `snapshot=<label>` segment (else a date in the file name, else a hash). |
| DBLP | Exactly one distinct DBLP snapshot, or the run fails. Two XML files under one snapshot are both read. |

`scripts/stage-raw.sh` (**human only**) puts verified files into this layout: one dataset and
one snapshot date per call; local sha256 checked against `<file>.sha256` or
`datasets/samples/SHA256SUMS`; upload with an S3 SHA-256 checksum and `--if-none-match '*'`
(never overwrites); a `.sha256` object beside each file and a record under `build/`.
`--dry-run` makes no AWS call. Files for this run:

| Dataset | `--snapshot` | Files |
|---|---|---|
| dblp | 2026-11-01 | `~/sc-raw/dblp/dblp-2026-11-01.xml.gz`, `datasets/samples/dblp/dblp-2023-06-28.dtd` |
| openalex | 2026-10-14 | the two `openalex-*-snapshot-2026-10-14-excerpt.jsonl` samples |
| openalex | 2026-11-20 | `openalex-works-api-linked.jsonl` (live API sample retrieved 2026-11-20) |
| orcid | 2026-11-20 | `orcid-0000-0002-1825-0097-record.xml` (API sample retrieved 2026-11-20, not the Public Data File) |
| crossref | 2026-11-20 | `crossref-works-api-linked.jsonl` (retrieved 2026-11-20) |

Do not stage the DBLP excerpt next to the full file. Check what the raw bucket already holds
before the run: the driver reads all of it.

### Stage selection

The state machine reads one optional input field, `stage`:

| Execution input | Steps that run |
|---|---|
| no `stage` field | Hadoop, then Spark |
| `"stage": "hadoop"` | Hadoop only; the execution succeeds when the step succeeds |
| `"stage": "spark"` | Spark only |
| any other value | none; the execution fails with `UnknownStage` |

`scripts/run-bounded-pipeline.sh --env dev --stages hadoop|spark` sends it, and the run record
(`build/pipeline-run-dev-run-<sha>-<stamp>.json`, field `stages`) lists the requested stages. A
manifest of `scripts/run-experiment.sh` selects them with the key `stages`. In the human window,
go through `run-experiment.sh` (below): a direct call of the pipeline script checks no manifest
approval and writes no experiment record.

### Before the cluster is created: EMR release check (read-only)

```bash
aws emr describe-release-label --release-label emr-spark-8.1.0 --region us-east-2
```

The public release page for `emr-spark-8.1.0` lists these applications: AmazonCloudWatchAgent,
Delta, Hudi, Iceberg, JupyterEnterpriseGateway, Livy, Spark. **Hadoop is not in that list**,
while the cluster requests `["Hadoop", "Spark"]` by default. Read `Applications[].Name` in the
output:

| Result | Action |
|---|---|
| `Hadoop` listed | Keep the default. |
| `Hadoop` not listed, `Spark` listed | Set `emr_applications = ["Spark"]` in `terraform.tfvars`, then plan and review. The same page lists Hadoop Java versions and Hadoop configuration classifications, so the Hadoop libraries appear to ship with the release; that `hadoop jar` works on such a cluster is **unverified**. The first Hadoop execution proves it: if it fails for that reason, remove the cluster. |
| Label unknown | Stop. Run `aws emr list-release-labels --region us-east-2`. Another release can mean another Spark version, which is a build change (`build-engineer`), not a tfvars edit. |

### The human window: Hadoop, entity resolution, Spark

Entity resolution has no EMR step and no cluster entry point. All parts use **one commit**:
output prefixes are keyed by its short SHA, which `terraform.tfvars` also holds. Commit
everything first; a later commit changes the SHA. Run from the repository root.

**Before planning:** both A manifests (`experiments/manifests/A-emr-baseline.yaml`, Hadoop, and
`experiments/manifests/A-emr-spark.yaml`, Spark) must be **approved by the human and committed**.
Their `dblp_subset.max_works` and `resource_bounds` must match `terraform.tfvars`, and
`limits.max_duration_seconds` must exceed `emr_step_timeout_seconds` plus packaging and upload
time (16200 suggested for 14400): the run is stopped at that limit. `run-experiment.sh` also needs
a clean tree and `SCHOLARCHAIN_APPROVED_ENVS` listing `dev`; add `--profile <name>` if the default
credentials are not the intended ones.

**DBLP cap.** The human decision is cap 100000, fallback 30000. **Only 30000 is proven end to
end locally**: Hadoop, then entity resolution and Spark on that output (the last two in one run
that reused the Hadoop output). 100000 is **unproven past Hadoop**. The real-data block of
`terraform.tfvars.example` (`DBLP_SUBSET_MAX_WORKS = "30000"`) and both A manifests
(`dblp_subset.max_works: 30000`) are set to the proven value. The entity-resolution memory fix is
done (commit `8f98ceb`); the planned commit must contain it.

**Duration.** Reported local Hadoop times: 6482 s (100000 works) and 5024 s (30000). At 30000,
local entity resolution took 335 s and Spark 1378 s (sbt "Total time", 7.6 GiB machine); neither
is measured at 100000.
One mapper reads the single gzip DBLP file and dominates, so a larger cluster does not shorten
it. The real-data block sets `emr_step_timeout_seconds = 14400`; EMR durations are unmeasured.

```bash
export AWS_REGION=us-east-2
SHA="$(git rev-parse --short HEAD)"
ACCOUNT="$(aws sts get-caller-identity --query Account --output text)"
RAW="scholarchain-dev-raw-$ACCOUNT-us-east-2"
CURATED="scholarchain-dev-curated-$ACCOUNT-us-east-2"
```

**0. Check what is already there (read-only), before staging.** The driver reads every matching
file in the raw bucket, including files from earlier phases.

```bash
aws s3api list-objects-v2 --bucket "$RAW" --query 'Contents[].[Key,Size,LastModified]' --output text
aws s3 ls "s3://$CURATED/hadoop/$SHA/"   # expect no output (exit code 1 on an empty prefix)
aws s3 ls "s3://$CURATED/er/$SHA/"       # expect no output
```

The only acceptable keys under `dblp/`, `openalex/`, `orcid/`, `crossref/` are those of the table
above (and their `.sha256` objects). A second DBLP snapshot fails the run; a second DBLP XML in
the same snapshot, or an extra file of another dataset, is silently read. The script cannot narrow
the input root. If there is anything else, stop: moving or deleting it is a human data decision.
`stage-raw.sh` also refuses a key that already exists; do not re-stage a file that is already
there with the expected `.sha256`.

**1. Stage, create the cluster, run Hadoop.** If the raw bucket already exists from an earlier
deployment, stage before the cluster is created, so the cluster does not wait for the uploads.

```bash
scripts/stage-raw.sh --env dev --dataset dblp --snapshot 2026-11-01 \
  --file ~/sc-raw/dblp/dblp-2026-11-01.xml.gz --file datasets/samples/dblp/dblp-2023-06-28.dtd
scripts/stage-raw.sh --env dev --dataset openalex --snapshot 2026-10-14 \
  --file datasets/samples/openalex/openalex-works-snapshot-2026-10-14-excerpt.jsonl \
  --file datasets/samples/openalex/openalex-authors-snapshot-2026-10-14-excerpt.jsonl
scripts/stage-raw.sh --env dev --dataset openalex --snapshot 2026-11-20 \
  --file datasets/samples/openalex/openalex-works-api-linked.jsonl
scripts/stage-raw.sh --env dev --dataset orcid --snapshot 2026-11-20 \
  --file datasets/samples/orcid/orcid-0000-0002-1825-0097-record.xml
scripts/stage-raw.sh --env dev --dataset crossref --snapshot 2026-11-20 \
  --file datasets/samples/crossref/crossref-works-api-linked.jsonl
```

Then plan with `enable_emr = true` and the real-data block, review, and create the cluster by the
human steps of "How to use". Then:

```bash
scripts/run-experiment.sh --env dev --manifest experiments/manifests/A-emr-baseline.yaml
```

Go on only if the execution `SUCCEEDED`. Keep both records: `build/experiment-A-emr-baseline-*.json`
and `build/pipeline-run-dev-*.json`.

**2. Entity resolution off the cluster** (same commit, adjudicator `off`: no model call). The
cluster is idle and billed during this part. Locally at 30000 works the step took 335 s; the
download and upload around it are unmeasured.

Use a 5 GiB heap (`-J-Xmx5g`). The only proven success used 5g on a 7.6 GiB machine, at 30000
works; 4g or less is unverified, and so is any heap at 100000 works. The local rehearsal script
(`run-bounded-pipeline.sh --local --input-root`) defaults to 4g: pass `--heap 5g`.

```bash
ER_WORK="$HOME/sc-er/$SHA"            # outside the repository, no spaces in the path
mkdir -p "$ER_WORK/hadoop"
aws s3 sync "s3://$CURATED/hadoop/$SHA/" "$ER_WORK/hadoop/" --only-show-errors

DECIDED_AT="$(TZ=UTC git log -1 --date=format-local:%Y-%m-%dT%H:%M:%SZ --format=%cd)"
env $(grep -v '^#' modules/entity-resolution/config/er-v1-thresholds.properties | xargs) \
  SCHOLARCHAIN_ENV=dev SCHOLARCHAIN_LLM_PROVIDER=bedrock \
  SYNTHESIS_MODEL_ID=unused-adjudicator-off VERIFICATION_MODEL_ID=unused-adjudicator-off \
  sbt -batch -J-Xmx5g "entityResolution/runMain scholarchain.er.run.ResolveSample --hadoop-root $ER_WORK/hadoop --output-root $ER_WORK/er --adjudicator off --decided-at $DECIDED_AT --er-policy-properties modules/entity-resolution/config/er-v1-thresholds.properties"
```

The LLM provider values are unused placeholders that the configuration loader requires. If the
tool reports several Hadoop runs under the root, add `--hadoop-run-id <64 hex>` (the Hadoop step
log prints `run ID run:<hex>`).

Record the ER run ID. Spark records only the directory name `run`, not this ID:

```bash
ER_RUN_DIR="$(ls -d "$ER_WORK"/er/run_id=*)"   # must be exactly one directory
echo "ER run ID: run:${ER_RUN_DIR##*run_id=}"
mkdir -p build
cp "$ER_RUN_DIR/summary.json" "build/er-summary-dev-$SHA.json"          # holds runId
cp "$ER_RUN_DIR/run-manifest.json" "build/er-run-manifest-dev-$SHA.json"
```

Upload the run directory's **contents** to the configured `SCHOLARCHAIN_SPARK_MATCH_DECISIONS_DIR`:

```bash
aws s3 ls "s3://$CURATED/er/$SHA/run/"   # expect no output: never overwrite
aws s3 cp "$ER_RUN_DIR/" "s3://$CURATED/er/$SHA/run/" --recursive --only-show-errors
aws s3 ls "s3://$CURATED/er/$SHA/run/decisions/"
# expect accepted.jsonl, conflict.jsonl, rejected.jsonl, unresolved.jsonl
```

**3. Spark, on the same cluster and commit.** First confirm the cluster is still there
(`<cluster id>` is the Terraform output `emr_cluster_id`):

```bash
aws emr describe-cluster --cluster-id <cluster id> --query Cluster.Status.State --output text
# expect WAITING
scripts/run-experiment.sh --env dev --manifest experiments/manifests/A-emr-spark.yaml
```

**4. Remove the cluster** by the reviewed human path with `enable_emr = false`.

**Idle auto-termination during the ER gap.** EMR counts the cluster as idle when it has no active
YARN application and no pending step (and HDFS use is under 10%), so all of part 2 counts. Its
total duration (transfers included) is unmeasured. Set `emr_idle_timeout_seconds = 14400` (4 h, in the
real-data block); with 3600 the cluster can terminate before part 3. For a forgotten cluster the
longer value costs up to 3 more hours: about 1.44 USD at 2 nodes, 3.60 USD if it stayed at 5
(unverified list prices). If the cluster terminated anyway, the Hadoop output and the decisions
are still in S3: plan again at the same commit and have the human create the cluster again
(expected, unverified: a new cluster and an updated state machine), then run part 3 only.

## Decisions and trade-offs

| Topic | Decision | Why / cost of the choice |
|---|---|---|
| State | Local state in dev | Course environment. No locking, no history: one applier only, state kept out of the repository. `backend.tf.example` shows the S3 backend with `use_lockfile = true` for persistent environments. |
| Provider pins | Terraform `>= 1.10.0`, aws `= 6.74.0` | 6.74.0 provides `aws_s3vectors_vector_bucket` and `aws_s3vectors_index` (verified by `terraform validate`). |
| Account | `aws_account_id` variable, provider `allowed_account_ids` | Nothing hardcoded; a wrong account makes the provider refuse. `offline_plan` turns the check off for review plans that can never be applied. |
| NAT | One NAT gateway | Cost bound. Single point of failure for egress; tasks reach Anthropic, Voyage AI, Bedrock, S3 Vectors, SQS, Secrets Manager and ECR through it. S3 and DynamoDB use gateway endpoints. |
| Encryption | One customer-managed KMS key for S3, DynamoDB, SQS, SNS, Neptune, logs, ECR, secret | One key to review. The logs bucket uses SSE-S3 because ALB and S3 log delivery cannot write SSE-KMS objects. The vector bucket uses default SSE-S3 (S3 Vectors key-policy needs not verified). |
| Buckets | `raw`, `curated`, `graph`, `rag`, `artifacts`, `logs` | The code names four buckets (raw, curated, graph, rag). `reports/` and `neptune-export/` are **prefixes of the rag bucket**, exactly as the services lay them out (`ObjectLayout`). `force_destroy = false` everywhere. |
| Deletion protection | `protect_stateful` (default `true`, independent of the environment name) | When true: Neptune `deletion_protection=true`, `skip_final_snapshot=false` with a final snapshot identifier; DynamoDB `deletion_protection_enabled=true` on every table; ALB deletion protection. PITR stays on the run-ledger, query-session, evidence-bundle and artifact-registry tables. Cleanup needs a reviewed apply with `protect_stateful=false` first (see Cleanup). |
| ALB ingress | `alb_ingress_cidrs`: required, no default | Validation rejects `0.0.0.0/0` and `::/0` in the environment and the network module. Set it to your own public IP /32 (`terraform.tfvars.example` shows `203.0.113.10/32`); `plan.sh` also accepts `--alb-ingress-cidr`. |
| Fargate | query-api 1 vCPU/2 GB (1-3), graph-evidence-api 0.5/1 (1-2), embedding-worker 0.5/1 (0-2) | Bounded min/max, CPU target tracking for the APIs. The worker uses step scaling on SQS depth: +1 or +2 on visible messages, to 0 after 5 minutes with nothing visible or in flight. On-demand Fargate only. |
| Rollout | Terraform owns the baseline task definition; `deploy.sh` registers revisions | `aws_ecs_service` ignores `task_definition` and `desired_count`; task definition revisions are never deregistered (`skip_destroy`) so rollback targets exist. |
| EMR | Variable defaults: 1 primary + 2 core (m5.xlarge), managed scaling 2-4; the real-data block of `terraform.tfvars.example` uses 1 core, 1-4. Idle auto-termination 1 h by default (4 h in the real-data block), no task group | Spot was left out: a reclaimed node loses shuffle output and the steps have no restart story. |
| Pipeline | Step Functions: Hadoop step then Spark step, or one of them by the input field `stage`; `emr_step_timeout_seconds` each (default 2 h, 4 h in the real-data block), no retry | A re-run is a new run. Entity resolution is not an EMR step (no cluster entry point exists). |
| OpenSearch | **Not deployed.** The optional tier is not implemented in the code. | No cost, no resources. |

## Mismatches between the code and the infrastructure

1. **No producer for the embedding queue.** The worker consumes `EmbeddingWorkItem`s from SQS
   but nothing in the code enqueues them. The queue and DLQ exist; the producer is missing.
2. **No async-job queue.** Asynchronous query jobs are stored in DynamoDB (`querySession`
   table) and run in-process (`DynamoJobStore`); no job queue was created.
3. **No loader entrypoint.** `DynamoLoader`, `S3Loader`, `GraphReadModelLoader`,
   `GraphLoadWorkflow` and `NeptuneBulkLoader` are library classes with no `main`. The loader
   role and security group exist and are unused until an entrypoint exists. `NEPTUNE_LOADER_ROLE_ARN`
   is bound in `env-overrides.conf` but `NeptuneConfig.read` never reads it.
4. **`graphReadModel` has no environment binding.** The table name is derived as
   `<tablePrefix>-<environment>-graph-read-model`; the table is named that way. `researcherMetricCache`
   exists only when its name is configured; Terraform creates it and sets the variable.
5. **Index mode.** `aws_s3vectors_index` has no index-mode argument. Vector buckets created on or
   after 2026-09-30 default to ENHANCED and cannot hold CLASSIC indexes, while the code default is
   CLASSIC. The services get `SCHOLARCHAIN_VECTOR_INDEX_<NAME>_TYPE=ENHANCED`; `S3VectorsIndex.describe`
   compares it with the deployed index, so verify with `get-index` after the first apply.
6. **Non-filterable keys.** The code (`IndexDefinition.NonFilterableMetadataKeys`) declares six:
   `textS3Uri`, `textHash`, `embeddingModel`, `embeddingModelVersion`, `runId`, `schemaVersion`.
   Terraform creates all six, not only the two named in the work order.
7. **Embedding shape.** `reference.conf` defaults dimension 1024 and cosine. With
   `embedding_provider = voyage` the requested output dimension is `vector_dimension`. With
   `bedrock` the embedder sends `{inputText, dimensions, normalize}` (Titan Text Embeddings V2,
   default `amazon.titan-embed-text-v2:0`).
8. **Required values with no code default.** Retrieval limits, context budget, fusion policy
   version and operations limits (`runtime_settings`), the provider selection, the Bedrock synthesis
   and verification model IDs,
   `SCHOLARCHAIN_SVC_RUN_ID` and `SCHOLARCHAIN_SVC_SNAPSHOT`, and every Hadoop, ER, graph, bridge,
   community and Spark key (`pipeline_environment`) are application decisions. Defaults here are
   assumptions for the owning engineers to confirm.
9. **Readiness depends on Neptune.** The query and graph services probe Neptune in `/readyz`.
   With `enable_neptune = false` they never become ready.
10. **Health routes.** The ALB routes `/healthz` and `/readyz` to the query API only. The graph
    API's `/readyz` is used by its target group; it has no public health URL.
11. **Cloud Map is not used by the code.** No service calls another; the namespace is provisioned
    because the work order asks for discovery.
12. **Work order vs constitution.** The work order lets `deploy.sh` gate "any apply". The
    constitution forbids any apply wrapper, so `deploy.sh` only rolls the application and uses the
    plan checksum as evidence that a reviewed plan exists for this commit, account and environment.
    `cleanup.sh` (human-only) is the single script that can execute a destroy plan, and only after
    the exact `CONFIRM_CLEANUP=<env>-<account-id>` string.

## Unverified items (no read-only AWS profile was available)

The named profile `scholarchain-readonly` was not configured in the authoring session, so nothing
below was checked against AWS: Neptune `engine_version` and parameter-group family
(`1.4.0.0` / `neptune1.4`), the EMR release label (`emr-spark-8.1.0` as an EC2 cluster label), the
worker step-scaling behaviour from zero, and S3 Vectors quotas. They are
variables; confirm before the first apply.

## Estimated monthly cost (us-east-2, order of magnitude, unverified list prices)

| Item | Default | Approx. USD / month |
|---|---|---|
| NAT gateway | 1, always on | 33 + 0.045 per GB |
| Neptune Serverless | min 1 NCU, max 4 | 117 at the minimum, 470 if held at the maximum (+ storage, I/O) |
| ALB | 1 | 16 + LCU usage |
| Fargate | 1 + 1 + 0 tasks, max 3 + 2 + 2 | 54 at the minimum, about 180 at the maximum |
| EMR | off (`enable_emr = false`) | about 0.72 USD/hour with 1 + 2 nodes, 1.20 at the 4-node ceiling, only while a cluster exists |
| KMS, secret, logs, dashboard, DynamoDB on-demand, S3, ECR | small | 10-25 |

With Neptune enabled the baseline is roughly 230 USD per month; without it, roughly 115. The
variable default of the budget alert is 250 USD; `terraform.tfvars.example` sets
`budget_limit_usd = 25`, the project budget, which this baseline exceeds within days if the
environment stays up. The two provider secrets add about 0.80 USD per month (unverified list
price).

## Security scan

`checkov -d infra/terraform` (3.4.8) has no global skips: `.checkov.yaml` contains no `skip-check`.
Every accepted finding is skipped inline next to its resource with a reason (`grep -rn
checkov:skip infra/terraform/modules`). They fall into: for_each false positives (S3 and DynamoDB
settings live in separate for_each resources checkov cannot follow; verified in the plan JSON),
checks that do not apply (no replication, no event notifications, no X-Ray, secret rotation by a
human) and accepted trade-offs (no WAF, 30-day logs, KMS root statement, HTTP from ALB to task,
dev-only HTTP listener). Accepted DynamoDB trade-off: `entity_link_cache`, `graph_read_model` and
`researcher_metric_cache` have PITR disabled because they are regenerable from pipeline outputs.
Without any skips the scan reports 559 passed and 59 failed; with the inline skips it reports
552 passed, 0 failed, 66 skipped (repair-01 run).

## Cleanup

`scripts/cleanup.sh --env dev` is a human-only dry run that writes a destroy plan and lists every
target. Running it with `CONFIRM_CLEANUP=<env>-<account-id>` (environment name, hyphen, the 12-digit
account) executes that plan. The script compares your value with the account it resolves from
STS but never prints the resolved value (it would put the account ID into logs): read the account
yourself with `aws sts get-caller-identity`. Cleanup
policy: state is preserved (the script never deletes or edits it and saves a copy to
`build/cleanup/<env>-<sha>/state-before.json` first); log groups are deleted only when the human
sets `CLEANUP_LOGS_PRESERVED=yes` after exporting them; inventories and the target list go to
`build/cleanup/<env>-<sha>/` (a failed before-inventory stops the script; a failed after-inventory
is written as an explicit `UNAVAILABLE` marker). Evidence gate: a confirmed run requires a clean
tree and an evidence archive from the archiving script (`scripts/archive-evidence.sh`) that it
checks as follows: `SHA256SUMS` exists and verifies the archived files, `MISSING.txt` exists and
has no `tests:` entry (no test reports at all), and `release/evidence-location.txt` is an `s3://`
location whose `SHA256SUMS` object exists, or `local-only` together with the explicit
`CLEANUP_LOCAL_EVIDENCE_ACK=yes`. The script verifies integrity and location only; whether the
evidence is sufficient is the human's judgment. Before it:

- Empty the buckets you intend to lose, deliberately (buckets are `force_destroy = false`).
- The vector indexes, DynamoDB tables and secret hold data; the secret has a 7-day recovery window.
- `protect_stateful` defaults to `true`. Cleanup requires a reviewed apply with
  `protect_stateful=false` first (removes Neptune, DynamoDB and ALB deletion protection and lets
  Neptune skip its final snapshot); only then does the destroy plan succeed.
- `cleanup.sh` refuses to run unless stdin and stdout are TTYs. The dry run saves the destroy plan
  and prints its sha256; the confirmed run needs `CONFIRM_CLEANUP=<env>-<account-id>` and
  `APPROVED_DESTROY_SHA256=<sha256>` and executes only that saved plan, with no re-plan.
- Region for every live script: `--region`, else `AWS_REGION`, `AWS_DEFAULT_REGION`, or the Region
  configured for the profile. There is no built-in default; the script fails if none resolves.
- After cleanup list the account for leftovers: ECR images, CloudWatch log groups, the KMS key
  (30-day deletion window), Neptune snapshots, S3 object versions.
