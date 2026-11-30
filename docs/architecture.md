# ScholarChain architecture

Written from the repository at commit `5862b7b` and updated on 2026-11-29 for
commit `83eadcc` and the archived evidence, and on 2026-11-30 after cleanup. The
updates replayed nothing in the cloud. **The cloud environment was destroyed on
2026-11-30** ([runbook 11](runbook.md#11-cleanup-human-only)); section 3
describes the system as it was built. Related documents:
[data lineage](data-lineage.md), [API reference](api-reference.md),
[threat model](threat-model.md), [service limits](service-limits.md),
[evaluation](evaluation.md), [ownership map](agents.md) (owned by
`factory-engineer`, referenced here, not rewritten).

Status words used below:

| Word | Meaning |
|---|---|
| Implemented | Code exists and has automated tests with fakes or local runs |
| Observed | Seen to run in the cloud or locally; the evidence file is cited |
| Not wired | Code exists, but nothing in the runtime or deployment calls it |
| Not run | Designed or coded, never executed against the real service |
| Not implemented | No code |

## 1. Build time: the agent factory

```mermaid
flowchart TD
    H[Human architect] -->|work order docs/agent-runs/phase-NN/prompt.md| O[Orchestrator: main Claude Code session]
    O -->|one work order, one owner| A[Owning subagent: .claude/agents/*.md]
    A -->|structured report| O
    O -->|diff| T[test-engineer]
    O -->|diff| R[code-reviewer, read-only]
    T --> O
    R -->|APPROVE or REQUEST_CHANGES| O
    O -->|findings and BLOCKED-ON routed to owner| A
    O --> G[Human gate: human-gate.md, commit, commit.txt]

    subgraph Floor [Deterministic floor]
      P[PreToolUse guard-dangerous.sh]
      F[PostToolUse format-scala.sh and validate-agent-files.sh]
      S[Stop and SubagentStop verify-tests-ran.sh]
      D[.claude/settings.json allow, ask, deny]
    end
    A -.tool calls checked by.-> Floor
```

Rules (source: [agents.md](agents.md), [CLAUDE.md](../CLAUDE.md)):
one writer per artifact, subagents never call each other, reviewers have no
write tools, `terraform apply`/`destroy` and git commits are human-only.
`project/Dependencies.scala` is the one file with two writers, split by field.

The agent catalog is in the [README](../README.md#agent-catalog). How often the
factory blocked, repaired or needed manual action is in
[evaluation.md section 4](evaluation.md#4-agentic-factory).

## 2. Module graph

```mermaid
flowchart LR
    core
    hadoop --> core
    entityResolution --> core
    sparkAnalytics --> core
    storage --> core
    rag --> core
    rag --> storage
    services --> core
    services --> rag
    services --> storage
    adversarialTests[tests/] --> hadoop & entityResolution & sparkAnalytics & storage & rag & services & core
```

Source: [build.sbt](../build.sbt). `hadoop`, `entityResolution` and
`sparkAnalytics` never depend on each other; they exchange versioned files whose
schemas are in `core`. The ports-only rule for `rag` over `storage` is enforced
by review, not by the build
([phase-08 gate](agent-runs/phase-08/human-gate.md)).

## 3. Runtime and data architecture as built

Solid arrows are paths that exist in code and have been observed at least once.
Dashed arrows are implemented but not observed, or not wired.

```mermaid
flowchart TD
    subgraph Batch [Batch pipeline: run locally only]
      RAW[datasets/samples] --> HD[Hadoop PipelineDriver, LocalJobRunner]
      HD --> ER[Entity resolution ResolveSample, local, fake adjudicator]
      HD --> SP[Spark GraphPipeline, local master]
      ER --> SP
    end
    SP --> LD[LoadMain, run by the human from a shell]
    LD --> DDB[(DynamoDB: graph read model, metric cache, run ledger)]
    LD --> S3[(S3: Spark Parquet copy)]
    LD -. bulk load by a fallback one-off task, once .-> NEP[(Neptune Serverless)]
    SP -. IngestMain run by hand .-> VEC[(S3 Vectors, 5 indexes)]
    Q[SQS embedding queue] -. no producer in the code .- SP
    LT[load-tests experiment C] --> Q
    Q --> EW[ECS embedding-worker]
    EW -. no successful write recorded .-> VEC

    C[Client, one allowed IP] -->|plain HTTP in dev| ALB[ALB]
    ALB --> QA[ECS query-api :8080]
    ALB --> GE[ECS graph-evidence-api :8081]
    QA --> DDB
    QA -.-> NEP
    QA -.-> VEC
    QA -. no live workflow call recorded .-> LLM[Anthropic API and Voyage AI, via NAT]
    GE -.-> NEP
    GE --> DDB
```

### 3.1 What is observed, and what is not

| Component | State | Evidence |
|---|---|---|
| Hadoop MapReduce pipeline | Observed locally on samples and on real DBLP (30,000-work cap). **No EMR run** | [phase-16c report](agent-runs/phase-16c/agent-report.md) |
| Entity resolution | Observed locally: `fake` adjudicator on samples, `off` on real data. No EMR entry point | [evaluation.md 1](evaluation.md#1-entity-resolution) and [10.2](evaluation.md#102-entity-resolution-on-real-data) |
| Spark graph analytics | Observed locally on samples and real data. **No EMR run** | [evaluation.md 10.3](evaluation.md#103-graph-built-from-real-data) |
| EMR cluster, Step Functions pipeline | Cluster attempted 2026-11-29 and **failed** (`ec2:CreateVpcEndpoint` denied) | [status](agent-runs/phase-16-partB/raw/emr-failure-j-009638610IM4DPX6TO6E.json) |
| DynamoDB load | Sample run: 843 items. Real-data run: **partial** | [evaluation.md 10.5](evaluation.md#105-loads-and-embeddings) |
| S3 copy of Spark output | First attempt failed; a later copy matched the local manifest for 21 of 21 tables | [load-live.log](agent-runs/phase-14b/load-live.log), [evaluation.md 2.1](evaluation.md#21-input-and-copy-integrity) |
| Neptune | Real-data bulk load completed (fallback task, manual network fix); a node read through the API | [evaluation.md 10.5](evaluation.md#105-loads-and-embeddings), [INC-20261129](incidents/INC-20261129-cloud-window.md) |
| S3 Vectors | 0 vectors: none was ever written; the indexes were deleted at cleanup | operator-reported, [later-operator-facts](../experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json) |
| Bedrock | **Blocked** account-wide (`NOT_AUTHORIZED`) | [bedrock-evidence.txt](agent-runs/phase-15/bedrock-evidence.txt) |
| Anthropic and Voyage (instructor-approved) | One live test each passed. No live query workflow recorded | [phase-16b gate](agent-runs/phase-16b/human-gate.md) |
| query-api, graph-evidence-api | Last served as revisions 14 and 13 from derived `83eadcc-permfix` images (operator-reported). Earlier: the `83eadcc` revision 12 could not start and revision 10 served. Destroyed on 2026-11-30 | [evaluation.md 10.10](evaluation.md#1010-after-1845-cst-revisions-13-and-14-costs-and-cleanup) |
| Evidence-backed query answer | **Never observed.** Revision 14: ranking abstained; direct coauthors 422 `MODEL_OUTPUT_INVALID` at synthesis; smoke test failed | [saved responses](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/) |
| embedding-worker | Scaled 0 to 2 to 0 once; processed no item successfully | [experiment C report](agent-runs/phase-15/experiment-C-report.md) |
| Embedding queue producer | **Not implemented**: nothing in the application enqueues work items | [infra README, mismatch 1](../infra/terraform/README.md) |
| Researcher name directory, edge support, analytics readers | Wired to the DynamoDB graph read model | `modules/services/src/main/scala/scholarchain/services/entrypoint/QueryApiMain.scala` |
| `maxConcurrentLlmCalls`, verification model ID | Loaded from configuration, **not used** by any runtime code | search of `modules/*/src/main` |
| OpenSearch (optional) | **Not implemented**, not deployed | [infra README](../infra/terraform/README.md) |
| OpenTelemetry (optional) | **Not implemented** | no dependency in `project/Dependencies.scala` |
| GitHub Actions (optional) | **Not implemented** | no `.github/` directory |
| TLS on the dev ALB | **Not enabled** (no certificate) | [threat model](threat-model.md) |

## 4. Query workflow

```mermaid
flowchart TD
    REQ[POST /v1/query] --> V[validate, authenticate, rate limit, idempotency]
    V --> PL[QueryPlannerAgent]
    PL --> RR[ResearcherResolverAgent]
    RR --> M[CollaborationMetricsAgent] & CO[DirectCoauthorsAgent] & PF[PathFinderAgent] & CA[CommunityAnalystAgent] & SC[SemanticContextAgent]
    M & CO & PF & CA & SC --> EB[EvidenceBuilderAgent]
    EB -->|no deterministic evidence or refusal| AB[abstaining answer, model not called]
    EB --> SY[AnswerSynthesisAgent: model selects assertions]
    SY --> VF[ClaimVerificationAgent: deterministic, writes all text]
    VF --> AU[audit store]
    AB --> AU
```

Sources: `modules/rag/src/main/scala/scholarchain/rag/workflow/AnswerWorkflow.scala`,
`answer/AnswerSynthesisAgent.scala`, `answer/ClaimVerificationAgent.scala`.
Exercised with a scripted fake model only
([phase-09 gate](agent-runs/phase-09/human-gate.md)).

Design points:

- Graph facts and semantic context are separate sections of the evidence bundle.
  Counts, paths, components, communities and bridge measures come from graph or
  metric stores, never from vector similarity.
- The model returns structured assertions, not prose. Code verifies each one
  against the bundle and renders every sentence.
- Planner prompt `query-planner-prompt-v1` (schema `query-plan-v1`); synthesis
  prompt `answer-synthesis-prompt-v3` (schema `answer-synthesis-v2`); hashes in
  [prompts/manifest.json](../prompts/manifest.json).
- Asynchronous jobs are stored in DynamoDB and run **in process**; there is no
  job queue. A job can stay `RUNNING` forever (deferred defect T7,
  [phase-11 gate](agent-runs/phase-11/human-gate.md)).

## 5. Services and store roles

| Service | Port | Routes | Needs |
|---|---|---|---|
| query-api | 8080 | `/v1/query`, `/v1/jobs/...`, `/v1/explain/...` | DynamoDB, Neptune, S3, S3 Vectors, the selected model providers, Secrets Manager |
| graph-evidence-api | 8081 | `/v1/graph/...`, `/v1/evidence/...` | Neptune, DynamoDB, Secrets Manager |
| embedding-worker | 8082 | health only | SQS, S3, DynamoDB, S3 Vectors, the embedding provider, Secrets Manager |

| Store | Role |
|---|---|
| Neptune | Topology, direct coauthors, bounded paths (read-only runtime role) |
| DynamoDB | Run ledger, query sessions and jobs, evidence, artifact registry, entity-link cache, graph read model, researcher metric cache (seven tables) |
| S3 | Authoritative text and objects; raw, curated, graph, rag, artifacts, logs buckets |
| S3 Vectors | Embeddings with compact metadata in five indexes |

Elasticity: query-api 1-3 tasks and graph-evidence-api 1-2 tasks on CPU target
tracking; embedding-worker 0-2 tasks on SQS depth step scaling
([infra README](../infra/terraform/README.md)).
