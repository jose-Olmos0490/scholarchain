# ScholarChain final report

CS441 course project. Individual submission: Jose Olmos (identity as in the
[README](../README.md)). Written 2026-11-29 by the `documentation-engineer`
agent from repository state and archived evidence. A read-only
[code review](../docs/agent-runs/phase-17/review-report.md) of an earlier draft
returned `REQUEST_CHANGES` with five major findings, which were then repaired. No
re-review is recorded, and later edits are not reviewed. Updated 2026-11-30 after
cleanup.

**Bottom line.** A real-data coauthorship graph was built locally from DBLP with
Hadoop, entity resolution and Spark, and bulk-loaded into Neptune. The cloud
system was only partly completed: the EMR run failed, the `83eadcc` images could
start only after a hand-made permission fix, the DynamoDB load is partial, no
vectors were recorded as written, no evidence-backed answer from the deployed
system is recorded, the last smoke test failed, retrieval and answer quality were
not evaluated, and spend was 7.14 USD over 25 USD. **The cloud environment was
destroyed on 2026-11-30.** "Operator-reported" means stated by the operator with
no raw log behind it: in the human's final Phase 17 work order, which is not a
repository file (events after 18:45 CST on 2026-11-29, costs, cleanup, video, tag
and visibility), in
[phase-16-partB/human-notes.md](../docs/agent-runs/phase-16-partB/human-notes.md)
or, for the later events of the 2026-11-29 window (spend limit, Neptune resume,
first embedding run, process kill, Neptune load start, service update), in the
[later-operator-facts file](../experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json)
transcribed from the operator's notes.

## 1. Problem and motivation

Counting papers by a literal author string cannot say who has the broadest
collaboration network, how two researchers are connected through intermediate
coauthors, or who bridges otherwise separate communities. Those questions need
researcher identity resolution, coauthor-pair generation, large graph
construction, temporal analysis and auditable evidence. ScholarChain turns
publication metadata into an evidence-bearing temporal coauthorship graph and
puts a verified question-answering layer on it, in which code checks every claim
and a language model only selects which verified facts to present. A second aim
is to build the software with a controlled agent workflow, so that ownership,
review, repair and approval are explicit.

## 2. The three collaboration research questions and required metrics

1. Which researchers have the broadest collaboration networks, and which publish
   papers with the largest author teams?
2. How connected are researchers through direct and indirect coauthorship?
3. Which researchers connect otherwise separate collaboration communities?

| Quantity | Field or output |
|---|---|
| P_r publications | `publicationCount` |
| C_r distinct coauthors | `distinctCoauthorCount` |
| T_r total coauthor occurrences | `totalCoauthorOccurrences` |
| A_r average coauthors per paper | `averageCoauthorsPerPaper` |
| M_r maximum coauthors on one paper | `maximumCoauthorsOnOnePaper`, with `maximumTeamWorkIds` |
| W_r weighted degree | `weightedDegree` |
| Edge attributes | joint publication count, first and last year, representative works (`coauthor-edge-v1`) |
| d(u,v) | path evidence (`path-evidence-v1`) |
| Component and size | `componentId`, `componentSize` |
| Community | `community-membership-v1` (synchronous label propagation) |
| Bridge measures | cross-community degree, communities connected, participation coefficient. **Betweenness is not implemented** |
| Density | k-core coreness |
| Time | all-years window 2000-2025 plus five periods |

Sources: `modules/core/src/main/scala/scholarchain/core/model/`,
[modules/spark/JOBS.md](../modules/spark/JOBS.md).

**What was answered.** The real-data run computed these tables. This report
gives only graph-level aggregates (section 9). The Spark outputs are not in the
repository, and **no ranked researcher answer to any of the three questions is
reported.** The deployed ranking query abstained on both builds (section 21).

## 3. Dataset selection and licenses

DBLP is the seed because it is a curated computer-science bibliography with
ordered author lists and a published XML DTD. OpenAlex adds author and
institution identifiers and topics; ORCID is meant to add identifier evidence
(it did not in this run, see below); Crossref adds DOI metadata.

| Dataset | License (manifest) | Snapshot used by the real-data run | Extent used |
|---|---|---|---|
| DBLP XML | CC0-1.0 (ODC-BY-1.0 secondary) | 2026-11-01 | full download, capped to 30,000 works (29,924 kept), 2000-2025, articles and conference papers |
| OpenAlex | CC0-1.0 | 2026-10-14 and 2026-11-20 | committed samples only |
| ORCID | CC0-1.0 | 2026-11-20 | one committed record, of a **fictitious** demonstration person |
| Crossref | facts not subject to copyright; Crossref-generated data CC0-1.0; abstracts remain publisher or author copyright | 2026-11-20 | committed sample |

Manifest and checksums:
[datasets/dataset-manifest.yaml](../datasets/dataset-manifest.yaml); run inputs:
[run record](../docs/agent-runs/phase-16-partB/raw/pipeline-run-real-2026-11-cap30k.json).

**Negative result.** Linkage between the capped DBLP works and enrichment is
close to zero: 0 DOI outcomes link a DBLP work to enrichment
([phase-16c](../docs/agent-runs/phase-16c/agent-report.md)).

**The ORCID dataset contributes no evidence about real researchers.** Its only
record is ORCID's fictitious demonstration person
([manifest](../datasets/dataset-manifest.yaml)). The 4 "ORCID outcomes" spanning
DBLP and OpenAlex or Crossref are exact matches of ORCID iD values carried on
DBLP, OpenAlex and Crossref author mentions
([ExactIdentifierJob](../modules/hadoop/src/main/scala/scholarchain/hadoop/jobs/ExactIdentifierJob.scala)),
**not links to the ORCID dataset**. The same applies to the researcher IDs
derived from ORCID iDs in the graph.

The criterion "at least three additional real datasets are linked" is therefore
**arguably not met**: OpenAlex and Crossref are small samples barely connected to
the corpus, and the ORCID input describes no real researcher.

## 4. Agentic software factory architecture

The main Claude Code session is the orchestrator. It writes a work order, sends
it to exactly one owning subagent, reads a fixed-format report and routes
findings and `BLOCKED-ON` results. Subagents never call each other. Why: a
single writer per artifact makes defects attributable, and a separate reviewer
without write tools cannot approve its own fix. Eighteen agent definitions are in
[.claude/agents/](../.claude/agents/). Diagram:
[architecture.md](../docs/architecture.md#1-build-time-the-agent-factory).

The deterministic floor is a pre-tool guard that blocks destructive commands and
out-of-territory writes, a formatting and validation hook, a Stop hook that
refuses completion while the test marker is stale, and permission rules. Hooks
were chosen over instructions alone because a prompt cannot enforce anything.
They match command text, so they produce false positives and have gaps
(section 21).

## 5. Authority and ownership design

The ownership map is [docs/agents.md](../docs/agents.md). Territories are path
globs. The one shared file, `project/Dependencies.scala`, is split by field.
Terraform apply, destroy, cleanup, commits and the entity-resolution gold labels
are human-only. Infrastructure authors never apply; the deploy operator never
authors. Module boundaries mirror ownership: Hadoop, entity resolution and Spark
share only versioned file schemas defined in `core`.

## 6. Human gates and repair loops

Each phase ends with a human gate and, normally, an accepted commit hash in
[docs/agent-runs/](../docs/agent-runs/). Review returns `APPROVE` or
`REQUEST_CHANGES`; findings go back to the owner.

| Evidence | Value |
|---|---|
| Repair rounds documented, phases 00-17 | 36 (not human-confirmed) |
| Manual interventions: unplanned / gate action / process | 27 / 8 / 5 (not human-confirmed) |
| Review not run or skipped | Phases 08, 10, 10b; re-review skipped in 16c |
| Missing records | Phases 01 and 15 have no `prompt.md`; 08 and 09 prompts hold placeholders; several repair files are not archived |

Authorship categories required by the course:

| Category | What the records show |
|---|---|
| Agent-generated, accepted without code change | Most source, tests, Terraform, scripts and documents. **No per-file ledger exists** |
| Agent-generated, repaired after findings | Recorded per phase in review and repair records; repairs were made by agents |
| Agent-generated, manually edited | A human edit of `factory-engineer` after review in Phase 00 (flagged, unconfirmed); redaction of the account ID and hostname in raw and phase records (phases 16, 17) |
| Human-authored | Course specification, work orders (some drafted with help from a chat assistant and adapted, [phase-16b gate](../docs/agent-runs/phase-16b/human-gate.md)), gold-set labels, gate and repair records, git history, `terraform.tfvars`, secret values |

Known departures: in Phase 08 the orchestrator did specialist work inline; some
archived reports were condensed (phase 16b).

## 7. Hadoop pipeline

MapReduce is used for the stage that is naturally map, shuffle and reduce over a
file too large to handle record by record in one process: XML parsing,
normalization, exact-identifier grouping, blocking, candidate generation and
coauthor-pair expansion. Jobs J01 to J09 and their contracts are in
[JOBS.md](../modules/hadoop/JOBS.md). Blocking uses a size limit with re-keying;
large teams are counted and bounded; rejects carry typed reasons; run IDs derive
from input checksums and parameters.

Real-data run at 30,000 works, **local** (LocalJobRunner), from
[phase-16c](../docs/agent-runs/phase-16c/agent-report.md):

| Counter | Value |
|---|--:|
| DBLP records read | 8,495,209 |
| Distinct subset works | 7,408,109 |
| Works kept | 29,924 |
| Emitted coauthor pairs | 226,761 |
| Maximum team size / largest pair expansion | 184 / 16,836 |
| Largest blocking group before re-keying (limit 200) | 411 |
| Match candidates | 787,605 |
| Rejects | 5 (`MISSING_TITLE`, OpenAlex) |
| Duration | 5024 s |

One mapper reads the single gzip DBLP file, so it dominates and a larger cluster
would not shorten it. A parser defect found during this run (an XML factory
created per record) was fixed. **EMR: attempted and failed** (section 21).

## 8. Entity-resolution method and evaluation

Exact identifiers decide first; then deterministic bibliographic rules; then a
feature score with accept at 0.8, reject at 0.45 and an LLM band between 0.6 and
0.8. Disagreement between identifiers gives `CONFLICT`, never a silent merge, and
name equality alone is not identity evidence. Spark merges `ACCEPTED` links
only.

Gold-set evaluation (92 human-labelled pairs, sample data;
[evaluation.md section 1](../docs/evaluation.md#1-entity-resolution),
[derived tables](../experiments/evaluation/derived/partA-1b0e893-20261126T014300Z/er/)):

| Kind | Precision | Recall | F1 |
|---|---|---|---|
| overall | 1.0000 | 0.8750 [0.8068, 0.9342] | 0.9333 [0.8931, 0.9660] |
| researcher | 1.0000 | 0.8676 [0.7746, 0.9420] | 0.9291 [0.8730, 0.9701] |
| work | 1.0000 | 0.9000 [0.7619, 1.0000] | 0.9474 [0.8649, 1.0000] |

Precision 1.000 is weak: only 4 pairs are DIFFERENT, and the set is below the
200-pair target. LLM adjudication was evaluated with a fake only.

Real-data run, adjudicator `off`
([derived](../experiments/evaluation/derived/partB-83eadcc-20261129T215651Z/er/decisions.csv)):
787,738 pairs; researcher 6,121 accepted, 141,773 rejected, 636,767 unresolved,
65 conflict; work 9 accepted, 2,992 rejected, 11 conflict. These are counts, not
accuracy. A first implementation ran out of memory at this size; candidates are
now spilled with bounded memory
([phase-16c gate](../docs/agent-runs/phase-16c/human-gate.md)).

## 9. Spark coauthorship graph and analytics

Spark is used because components, label propagation, k-core and shortest paths
are iterative joins over a graph that must not be collected on the driver.
Output schemas and algorithms: [data lineage](../docs/data-lineage.md).

Real-data run
`run:2bc12c5074ef4570693dbf38123b85cc92936eea1827b22c43199c9a3207838e`,
**local, not EMR**, 1378 s
([windows.csv](../experiments/evaluation/derived/partB-83eadcc-20261129T215651Z/graph/windows.csv)):

| Window | Researchers | Coauthor edges | Components | Largest | Communities | Max coreness |
|---|--:|--:|--:|--:|--:|--:|
| 2000-2025 | 94,368 | 224,113 | 18,573 | 19,304 | 24,167 | 183 |
| 2000-2005 | 6,860 | 8,614 | 2,485 | 16 | 2,533 | 15 |
| 2006-2010 | 11,368 | 16,683 | 3,611 | 25 | 3,741 | 15 |
| 2011-2015 | 16,988 | 29,176 | 4,823 | 53 | 5,044 | 22 |
| 2016-2020 | 25,940 | 69,725 | 6,374 | 221 | 6,868 | 183 |
| 2021-2025 | 40,799 | 100,893 | 7,744 | 3,401 | 9,418 | 43 |

Also 30 path-evidence rows, 31,106 cross-community edge rows, 248,122 semantic
facts, 151,509 temporal change rows, 0 integrity rejects, 0 W/T invariant
failures, 84 identity conflict groups, and **0 topic edges**.

Components, label propagation and k-core reported convergence below their
iteration limits in every window. **Interpretation:** the larger later windows
are consistent with growth of collaboration, but the input is a capped
hash-bucket subset, so no trend claim about the field is made.

Correctness evidence comes from known small graphs (69 Spark tests and 44
adversarial Spark tests) and an independent recomputation on the sample graph
with 0 of 1,496 mismatches
([evaluation.md 2](../docs/evaluation.md#2-graph-correctness)). The real-data
graph was **not** independently recomputed.

## 10. Storage architecture

| Store | Why |
|---|---|
| Ordinary S3 | Authoritative text and Spark Parquet; cheap, immutable per run |
| Neptune Serverless | Traversal: direct coauthors and bounded paths, through allowlisted openCypher |
| DynamoDB | Key lookups at request time: run ledger, sessions, jobs, evidence, registry, graph read model, metric cache; conditional writes give idempotency |
| S3 Vectors | Embeddings with compact metadata and S3 pointers, without an always-on search cluster |
| SQS with DLQ | Decouples embedding work and drives worker scaling |

Loaders verify manifest checksums before writing and write conditionally.

State of the real-data run
([evaluation.md 10.5](../docs/evaluation.md#105-loads-and-embeddings)):

| Store | State |
|---|---|
| S3 | present (the recorded invocation skipped 2,163 existing objects) |
| Neptune CSV | staged: 128,737 nodes, 557,068 relationships, 0 rejects |
| Neptune | bulk load `LOAD_COMPLETED` (operator-reported): 6,941,610 records, 94,368 duplicates, 0 parsing and 0 insert errors, 1412 s (section 21) |
| DynamoDB | **partial**: 950,120 items created in four tables with completion lines (940,536 listed rows); the amount present when stopped was not measured |
| S3 Vectors | **0**: no vectors were ever written (operator-reported); the indexes were deleted at cleanup |

All of these cloud stores were destroyed on 2026-11-30, and no ScholarChain S3
bucket remains (operator-reported, section 25).

## 11. S3 Vectors and optional OpenSearch design

Five indexes (researcher profile, collaboration community, paper abstract,
collaboration path, topic-institution summary), dimension 1024, cosine.
Non-filterable metadata: `textS3Uri`, `textHash`, `embeddingModel`,
`embeddingModelVersion`, `runId`, `schemaVersion`. Long text stays in S3. Keys
are versioned (`vector-key-v1`), so an unchanged text and model are skipped.
Exact numbers never come from similarity search. Embeddings use Voyage
`voyage-4-lite` (instructor-approved). Abstracts are null in this pipeline.

**OpenSearch is not implemented** and was not deployed. The tier is optional,
and an always-on cluster would have needed its own evaluation and budget.

## 12. Runtime collaboration-analysis agents

Planner, researcher resolver, metrics, direct-coauthor, path, community and
semantic-context agents feed an evidence builder; a synthesis agent asks the
model for structured assertions; a deterministic verifier checks each against
the bundle and writes the text. Without deterministic evidence the model is not
called and the answer abstains. Diagram:
[architecture.md](../docs/architecture.md#4-query-workflow). Prompts:
[prompts/manifest.json](../prompts/manifest.json).

Providers: Anthropic for generation and Voyage for embeddings; Bedrock remains
configurable but is blocked for this account. One live Anthropic test and one
live Voyage test passed
([phase-16b gate](../docs/agent-runs/phase-16b/human-gate.md)). Full successful
runs of the workflow have happened **only with fakes**. In the deployed system
ranking queries abstained and a direct-coauthor query failed at the synthesis
stage: 502 on revision 10, then 422 `MODEL_OUTPUT_INVALID` on revision 14 (model
`claude-haiku-5-5`, operator-reported; reason not logged). No live answer with
evidence is recorded.

## 13. Microservice architecture and API

Three independently deployed ECS Fargate services: `query-api` (query, jobs,
explain), `graph-evidence-api` (graph and evidence reads) and `embedding-worker`
(queue consumer). They are split because their load and permissions differ: only
the query service calls the generation model, and the worker scales to zero.
Contract, errors, idempotency, authentication and health:
[API reference](../docs/api-reference.md). Limits: single tenant; asynchronous
jobs run in process; rate limits are per task. The last services deployed were
`query-api` revision 14 and `graph-evidence-api` revision 13, from derived
`83eadcc-permfix` images (operator-reported); they were destroyed on 2026-11-30.
The neighbors route is unusable: 400 without the window parameters, and a Cask
`Unknown arguments` 400 with them (the second case operator-reported). The defect
is **open**; the current Cask adapter appears to accept no query parameters
([runbook 9.7](../docs/runbook.md#97-neighbors-route-unusable-on-revision-10),
inference from code).

## 14. Terraform architecture

Fifteen modules under [infra/terraform](../infra/terraform/README.md): security,
foundation, network, datalake, dynamodb, vectors, messaging, logging, registry,
neptune, iam, compute, emr, pipeline, observability. Terraform was chosen so that
a plan can be reviewed and checksummed before a human applies it. State is local
(a recorded risk).

Last plan, `dev-83eadcc`: 12 add, 6 change, 3 destroy (task definitions only),
0 stateful replacements, applied by the human
([summary](../docs/agent-runs/phase-16-partB/raw/plan-83eadcc-summary.txt)).
Before cleanup the human applied plan `dev-4c75773` (`protect_stateful=false`,
`enable_emr=false`; 0 stateful replacements; operator-reported). Task revisions
13 and 14 were registered by hand and were never in Terraform.
Last recorded security scan: checkov on modules, 544 passed, 1 failed
(CKV_AWS_361, Neptune backup retention, accepted), 68 skipped
([phase-16c](../docs/agent-runs/phase-16c/agent-report.md)).

## 15. Build, deployment, experiment and reproduction automation

One sbt multi-project build with pinned versions; `sbt check` is the definition
of done. Scripts in [scripts/](../scripts/): check, package, plan, deploy,
rollback, smoke-test, stage-raw, run-bounded-pipeline, run-experiment,
archive-evidence, cleanup. Images are tagged by Git SHA and deploy records their
digests. Experiments need an approved manifest. GitHub Actions: not implemented.

Gaps: the loader and ingest need configuration values and heap sizes that no
artifact documents (section 21); no script runs the Neptune load as an ECS task;
the packaged images could not start (`/app/lib` was unreadable) and the build is
not fixed;
no final `sbt clean check` from a clean checkout of the submitted commit is
recorded. Release manifest: appendix B.

## 16. Security and threat model

Full table: [threat model](../docs/threat-model.md). Main controls: untrusted
text is sanitized and delimited; model output is schema-validated; queries are
allowlisted and bounded; secrets stay in Secrets Manager; task roles are scoped;
destructive agent commands are blocked.

Open or never met:
[INC-20261125](../docs/incidents/INC-20261125-debug-credential-logging.md) is
contained, not resolved; the dev ALB was plain HTTP while it existed; the Neptune
audit log captured signing headers; operators and experiments used an
administrator identity; Terraform state is local; query text and evidence were
sent to third-party model providers. Agent process breaches included searches
that touched Terraform state files.

After cleanup (operator-reported): the Neptune egress rule went with its security
group. The `api-keys` secret is scheduled for deletion and the services are
destroyed, so no issued API token can authenticate anywhere. On 2026-11-30 the
human revoked the Anthropic and Voyage API keys and deleted the leftover
CloudWatch log groups (Neptune audit, container insights). The local log exports,
including the logs-bucket download, stay off the repository and private and will
be deleted after grading; they may hold incident material (not checked)
([threat model 6](../docs/threat-model.md#6-after-cleanup-2026-11-30)).

## 17. Elasticity experiments

| ID | Result |
|---|---|
| A EMR baseline | not run: EMR cluster failed at creation |
| B EMR burst | not run: skipped by human decision; manifest blocked |
| C embedding backlog | run 2026-11-25 on `6ce56c9`: **FAILED**, `NO_VECTORS_WRITTEN` |
| C2 Voyage backlog | not run: not approved; needs a staged, unindexed run |
| D query load | not run: not approved; reason to be confirmed |
| E retrieval modes | not run: not approved; reason to be confirmed |
| F poison message | not run: manifest blocked and not approved |

Experiment C scaled the worker from 0 to 2 tasks 153.4 s after the first send and
back to 0, 409.3 s after the first empty poll. 300 messages were acknowledged and
90,600 item writes failed
([measures](../experiments/evaluation/derived/partA-1b0e893-20261126T014300Z/perf/c-measures.csv),
[plots](../experiments/derived/C-embedding-backlog/),
[raw](../experiments/raw/C-embedding-backlog/)). It shows scale-out and scale-in,
**not** embedding throughput. EMR managed scaling and API autoscaling were never
measured.

## 18. Retrieval and answer evaluation

**Not run.** There are no recall, precision, MRR or nDCG figures for graph-only,
vector-only or fused retrieval, and no claim-support, validity, accuracy,
contradiction, abstention or human-rating figures. No relevance labels or rated
answers exist, and no evidence-backed answer from the deployed system is
recorded. 30 benchmark questions exist only as test fixtures. Why the evaluation
was not done: reason to be confirmed. Claim verification and abstention are
covered by automated tests with a fake model, which says nothing about quality
with a real one.

A few manual calls were made (section 21): ranking queries abstained, and a
direct-coauthor query returned 502 on revision 10 and 422 on revision 14. They
are not an evaluation.

Latest deployed check, on revision 14: the smoke test **failed**
([log](../docs/agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/smoke-test.log)).
PASS: `healthz`, `readyz`, `no-token` (401), `bad-operation` (422). FAIL:
`query` (422), `query-id`, `evidence`, `replay` (422), `idempotent-replay`.
`SMOKE RESULT: FAIL (5 check(s) failed)`.

## 19. Agentic factory evaluation

Source: [factory/summary.csv](../experiments/evaluation/derived/partB-83eadcc-20261129T215651Z/factory/summary.csv)
and [evaluation.md 4 and 10.7](../docs/evaluation.md#107-agentic-factory-phases-00-to-17).
Phases 00-17, hand-coded from records, **not human-confirmed**.

| Measure | Count |
|---|--:|
| First-pass acceptance (phases 00-15) | 8 of 30 classified work orders |
| BLOCKED-ON results | 20 |
| Guard block events (approximate) | 117 |
| Stop-hook / permission blocks | 2 / 5 |
| Ownership or authority events that landed | 8 |
| Review finding rows: critical / major / minor / nit | 2 / 53 / 186 / 17 |
| Repair rounds | 36 |
| Manual interventions | 40 |
| Artifacts needing substantial human rewrite | none documented for 00-15; not coded for 16-17 |

**Interpretation.** Independent review and testing found real defects, including
two critical EMR step errors before the cloud window, and hooks stopped many
actions. The same numbers show a high repair and intervention load, and several
blocks were false positives. The counts support description, not comparison of
agents.

## 20. Cost analysis

Operator-reported, from the account billing page as of **2026-11-30 14:12 CST**:

| Account figure | Value |
|---|---|
| Month to date | **32.14 USD** |
| Month-end forecast | 34.53 USD |
| Amount due | 0.00 USD (covered by account credits) |

**Budget.** The instructor allows 25 USD plus "a few dollars if documented".
Month to date is **7.14 USD over** 25 USD, documented here; whether that is
within the allowance is the instructor's decision. A per-service breakdown was
**not captured**, so no line below has a billed figure and none is estimated from the
total.

| Item | Billed cost | Estimate or limit on record |
|---|---|---|
| Month to date on 2026-11-25 | 8.17 USD, covered by credits (human-checked, [phase-16 gate](../docs/agent-runs/phase-16/human-gate.md)) | |
| Failed EMR cluster attempt | not captured | |
| Experiment A | not run | approved cap 6 USD |
| Experiment B | not run | |
| Experiment C | not captured | about 1.50 USD estimate against a 1.00 cap |
| Experiments C2, D, E, F | not run | |
| Part B window: Neptune | not captured | about 117 USD per month at minimum (unverified list price) |
| Part B window: NAT, ALB, Fargate | not captured | about 33, 16 and 54 USD per month (unverified) |
| Part B window: DynamoDB writes | not captured | |
| Part B window: S3, S3 Vectors, logs, KMS, secrets, ECR | not captured | |
| Anthropic and Voyage (outside AWS Budgets) | not captured (not part of the account figures above) | no code cap |

**Causes of the spend above 25 USD** (operator-reported; their individual costs were not
captured):

- a streaming DynamoDB load of about 13 hours from one laptop client;
- Neptune Serverless running about 20 hours, including the bulk load at up to
  4 NCU;
- the environment kept up overnight after the deadline extension.

**Spend-limit event** (operator-reported). The limit of 44 USD paused resources:
Neptune was stopped and `rds:StartDBCluster` was denied by the pause SCP. The
limit was raised to 50 USD at about 16:00 CST on 2026-11-29 and set back to
44 USD after cleanup. **These are limits, not costs.** It is operator-reported
that the pause happened with the limit at 44 USD and the forecast at 70.53 USD;
whether the pause was triggered by the forecast or by actual spend is not
verified.

**Largest cost drivers.** No billed breakdown exists. By the
[unverified estimates](../infra/terraform/README.md#estimated-monthly-cost-us-east-2-order-of-magnitude-unverified-list-prices),
the always-on items dominate (Neptune, then Fargate and NAT), about 230 USD per
month at baseline. In experiment C the main driver was CloudWatch log ingestion
(2.8 GB) caused by DEBUG logging.

## 21. Failures and incident analysis

| Failure | Cause | Outcome |
|---|---|---|
| Bedrock `NOT_AUTHORIZED` account-wide | account restriction, not IAM or SCP by simulation | switched to Anthropic and Voyage |
| Experiment C wrote no vectors | Bedrock block; rejects were also acknowledged | acknowledgement fixed in code (16b), not run live |
| Credentials in DEBUG logs | no production `logback.xml` | fixed (`3c3e1a1`); **contained, not resolved** |
| ER out of memory at real scale | all pairs and output held in memory | fixed; success at 30,000 works only |
| EMR step arguments wrong (2 critical) | found by review before the window | repaired; repair not re-reviewed |
| EMR cluster `TERMINATED_WITH_ERRORS` | service role lacks `ec2:CreateVpcEndpoint` | **not retried** |
| Spend limit paused Neptune | account spend limit (44 USD; forecast 70.53 USD; trigger not verified); start denied by the pause SCP | limit raised to 50 USD; available 16:10 CST (operator-reported) |
| `83eadcc` services rolled back (first time) | `/readyz` failed on the stopped Neptune | revision 10 |
| Revision 12 could not start (second time) | `/app/lib` in the `83eadcc` images `drwx------` root, unreadable by uid 10001 (packaging defect, operator-reported) | circuit breaker kept revision 10; later worked around by derived `83eadcc-permfix` images (`chmod -R a+rX /app`), hand-registered as revision 13; **not fixed in source** |
| Queries returned 504 | default stage timeout 8000 ms (operator-reported) | `query-api` revision 14, hand-registered: 40000 ms stage timeout, 50000 ms synchronous deadline; not in source or Terraform |
| Synthesis refused on revision 14 | 422 `MODEL_OUTPUT_INVALID`; reason not logged | **open** |
| LoadMain `ClassNotFoundException` | same packaging defect | fallback task |
| Loader request hung | Neptune security group had no egress rules, so Neptune could not reach S3 | manual rule (drift); Terraform not fixed |
| Ranking queries abstain | unknown; still abstains on revision 14 with the loaded run | **open** |
| Query 502 at synthesis on revision 10, smoke test failed | human-stated: `query-api:10` sets neither `SCHOLARCHAIN_LLM_PROVIDER` nor `SCHOLARCHAIN_EMBEDDING_PROVIDER` (revision 12 sets `anthropic`, `voyage`), so revision 10 used the blocked Bedrock. Task definitions and old image not verified ([runbook 9.6](../docs/runbook.md#96-query-returns-502-at-synthesis-on-revision-10)) | superseded by later revisions |
| Neighbors route fails | Cask route-signature defect ([runbook 9.7](../docs/runbook.md#97-neighbors-route-unusable-on-revision-10)) | **open** |
| Revision 10 query responses labelled with the sample run | saved revision 10 query and explain responses carry `run:f6023de3...`, the saved graph node `run:2bc12c50...` | the saved revision 14 ranking response carries `run:2bc12c50...` and still abstains |
| Embedding reruns | `VOYAGE_API_KEY` not set; then `STORAGE_REFUSED` on the immutable run manifest | no vectors were ever written |
| DynamoDB load did not finish | about 2,000 items per minute from one client | stopped on purpose, partial |
| First embedding run wrote 0 vectors | Voyage HTTP 429, free-tier rate limit (operator-reported) | reruns also failed; no vectors were ever written; the indexes were deleted at cleanup |
| Loader and ingest heap and configuration | undocumented values; 1.5 GiB insufficient for ingest; dry run out of memory | **defect**, owners `storage-engineer`, `rag-engineer` |
| Smoke `evidence` check | no evidence ID returned | open in the last recorded run |

Incident reports:
[INC-20261125](../docs/incidents/INC-20261125-debug-credential-logging.md)
(credential logging, contained, not resolved) and
[INC-20261129](../docs/incidents/INC-20261129-cloud-window.md) (the 2026-11-29
cloud window: spend-limit pause, EMR failure, missing Neptune egress rule, and
the `83eadcc` image that could start neither the loader nor the service, with the
502 cause and the neighbors defect; updated on 2026-11-30 with the permission
fix, revisions 13 and 14 and the teardown. It is open for follow-ups only, with
no live impact). Operating notes:
[runbook section 9](../docs/runbook.md#9-incidents).

**Neptune bulk load (operator-reported).** `LOAD_COMPLETED` 16:24-16:48 CST:
totalRecords 6,941,610, totalDuplicates 94,368, parsingErrors 0, insertErrors 0,
1412 s on `db.serverless` with at most 4 NCU. It was reached only after (a)
LoadMain failed to start from the service image, (b) a fallback `curl` SigV4
one-off ECS task was used, with LoadMain's parameters except
`failOnError=FALSE`, and (c) its first request hung until an egress rule was
added by hand. "Records" is the loader's unit, not a node or edge count.

**After the load, on revision 10.** Sources: operator notes, and operator demo
evidence in
[rev10-2026-11-29/](../docs/agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/).
At 16:39 `/readyz` passed all checks. The
operator note gives served run `run:2bc12c50...838e`, and the saved graph node
carries it, **but the saved query and explain responses carry
`run:f6023de3...`**, the Phase 14 sample run; the saved readiness response holds
no run ID. `RESEARCHER_RANKING` by distinct
coauthor count returned 200 abstained: for 2016-2020 because that window is not
stored (2000-2025 was loaded), and for 2000-2025 with
`NO_DETERMINISTIC_EVIDENCE`. `GET /v1/explain` returned 200 (0 evidence items, 0
model tokens, verification `UNSUPPORTED`). The note labels these revision 12; the
later notes state that revision 12 never started, so this report attributes them
to revision 10. A suspected duplicate-row cause was **disproven**
(a node carries name, ORCID and 2000-2025 metrics). The cause of the abstention
was **not found**. `GET /v1/graph/nodes` returned real Neptune data,
`DIRECT_COAUTHORS` returned 502 `DOWNSTREAM_FAILURE` at `stage=synthesis` (cause
as stated by the human: revision 10 used the blocked Bedrock, table above), the
neighbors route failed, and the smoke test failed.

**After 18:45 CST, on revisions 13 and 14** (operator-reported revision labels;
[saved responses](../docs/agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/);
table in
[evaluation 10.10](../docs/evaluation.md#1010-after-1845-cst-revisions-13-and-14-costs-and-cleanup)).
After the permission and timeout workarounds, `/readyz` returned 10 of 10 `ok`.
`RESEARCHER_RANKING` for 2000-2025 returned 200 abstained, now labelled with
`run:2bc12c50...838e`. `DIRECT_COAUTHORS` returned 422 `MODEL_OUTPUT_INVALID` at
synthesis. The smoke test failed 5 checks. The video's cloud segment was recorded
against these revisions on 2026-11-30 (operator-reported).

**Deviations** from the specification or plan:

| Deviation | Approval on record |
|---|---|
| Anthropic and Voyage instead of Bedrock | instructor |
| Submission deadline 2026-11-29, then the morning of 2026-11-30 | instructor extensions: to 11-29 ([phase-17 gate](../docs/agent-runs/phase-17/human-gate.md)); to the morning of 11-30 (operator-reported) |
| Spend above 25 USD: 32.14 USD month to date, 7.14 USD over | instructor allows 25 USD plus "a few dollars if documented"; whether this amount is within it is the instructor's decision |
| Bedrock blocked | external restriction |
| DBLP capped at 30,000 works | human decision; instructor approval not recorded |
| Enrichment from committed samples | human decision; instructor approval not recorded |
| Gold set of 92 pairs | approval requested; none recorded |
| Region us-east-2 | forced by organization policy |
| AWS account upgraded from Free to Paid plan (Free rejected the Neptune engine) | human action ([phase-14 gate](../docs/agent-runs/phase-14/human-gate.md)); instructor approval not recorded |
| 48-hour dev environment window extended to 2026-11-29 | human decision ([phase-16 gate](../docs/agent-runs/phase-16/human-gate.md)); instructor approval not recorded |
| Public Git history rewritten once, 2026-11-26 (see below) | human action; **no instructor approval recorded** |
| Repository public, although the specification requires private unless the instructor authorizes publication | **the student's (Jose Olmos's) own decision** to keep it public; no instructor authorization recorded |
| Derived images and task revisions 13 and 14 made by hand, outside Terraform and the scripts | human action; removed at cleanup |
| EMR failure, spend-limit pause, partial DynamoDB load, Voyage 429 | incidents, not approved deviations |
| B, C2, D, E, F skipped or not run; A not run | B by human decision; others none recorded |
| Neptune security-group egress rule added by hand (drift outside Terraform; against the project rule that infrastructure changes go through Terraform) | human action; removed with the security group at cleanup |
| Neptune load through a hand-made one-off task with `failOnError=FALSE`, not through LoadMain or a reviewed script | human action |
| Demo API key `demo-20261129` added to the secret by hand (digest only) | human action; the secret is scheduled for deletion |

**History rewrite and visibility.** The
[redaction record](../docs/agent-runs/redaction-20261126/human-gate.md) states
that on 2026-11-26 the human rewrote history to remove account, personal and
network identifiers, found no credentials, and that the repository **is
public**. The specification says not to rewrite public history and to keep the
repository private until the instructor authorizes publication. The repository
**stays public by the student's (Jose Olmos's) own decision**; no instructor
authorization is claimed or recorded. Commits from Phase 14 onward
have new hashes
([sha-map.csv](../docs/agent-runs/redaction-20261126/sha-map.csv)); older phase
records, image tags and run names still show the old ones. The record also says
the earlier `final-submission` tag was rewritten. The submission tag is
`v1.0-submission`.

## 22. Threats to validity

- The gold set is small, has 4 negatives and is not a random sample; some labels
  were revised after review.
- The real-data graph is a hash-bucket subset of DBLP: degrees, components and
  communities understate and distort real collaboration.
- With near-zero enrichment linkage, identity resolution rests almost entirely on
  DBLP itself; 81% of researcher pairs are unresolved.
- One run per measurement; no variance except the entity-resolution bootstrap.
- The code that ran Hadoop was slightly ahead of its recorded commit.
- Several facts are operator-reported; factory counts are hand-coded.
- Evaluation and documentation were produced by agents of the same factory they
  describe.

## 23. Limitations

- Course minimums not met: 30,000 of 100,000 works; 224,113 of 1,000,000 edges;
  92 of 200 gold pairs; 0 vectors (none ever written; the indexes were deleted
  at cleanup).
- No successful EMR run; entity resolution has no EMR entry point.
- DynamoDB load partial.
- The `83eadcc` images could not start (`/app/lib` unreadable by the service
  user); only hand-made derived images ran, and the Dockerfile is not fixed. The
  8000 ms default stage timeout is also unchanged.
- The loader could not be run from the service image; the Neptune load used a
  fallback task with `failOnError=FALSE`, and loaded node and relationship counts
  were not reconciled.
- `RESEARCHER_RANKING` abstained on the loaded graph; **cause open**. Direct
  coauthors returned 422 `MODEL_OUTPUT_INVALID` (open), and the smoke test
  failed.
- The neighbors route is unusable (Cask route-signature defect, open).
- The Neptune egress rule that was added by hand is still missing from Terraform.
- Spend 7.14 USD over 25 USD, with no per-service cost breakdown; whether it is
  within the instructor's allowance is the instructor's decision (section 20).
- A failed ingest run leaves an immutable manifest that blocks a rerun of the
  same run ID.
- No evidence-backed answer from the deployed system is recorded.
- Retrieval and answer quality not evaluated.
- Only experiment C ran, and it failed.
- No topic edges; betweenness not implemented; OpenSearch not implemented.
- Nothing in the application enqueues embedding work.
- 24 ignored tests, including 5 deferred MAJOR defects.
- Plain HTTP (while deployed), local Terraform state, administrator identity,
  open incident items. After cleanup the provider keys were revoked and no
  issued API token can authenticate anywhere (operator-reported).
- Cleanup had no earlier rehearsal, and its after-inventory does not query every
  resource type.
- No final repository review or final test run of the submitted commit is
  recorded, and instructor access to the repository is not verified here.

## 24. Lessons learned

These are the author's reading of the records.

- Check account-level permissions (model access, service-role actions, spend
  limits) with a cheap real call early. Terraform validation and plans showed
  none of the three blockers.
- Fail fast on the smallest real input. Memory limits in entity resolution and
  loaders appeared only with real data.
- A loader that runs from a laptop is a production component: its configuration,
  heap and throughput need to be written down, and bulk loads belong near the
  store.
- A deploy record is not evidence of what serves; read the running revision.
  On 2026-11-29 revision 12 was recorded but never started, and readings first
  attributed to it came from revision 10.
- Start every packaged entry point from the built image, as the service user,
  before a cloud window. Tests of the classpath inside sbt do not show that
  `/app/lib` is readable.
- A security group without egress is invisible until a service has to reach out.
  Test the Neptune-to-S3 path before the load, and put the rule in Terraform
  rather than adding it by hand.
- Acknowledge-on-reject hid a total failure behind a drained queue. Success
  should be defined by items written.
- Defaults matter: a missing logging file became a credential incident.
- Narrow agent ownership and independent review worked, at the price of many
  routing steps and guard false positives.

## 25. Reproduction and cleanup instructions

Without the cloud: follow the README
([build and test](../README.md#build-test-and-package),
[bounded local run](../README.md#bounded-local-data-run-no-cloud),
[agent replay](../README.md#reproducing-the-agentic-workflow)) and regenerate
evaluation tables
([evaluation.md 5.4](../docs/evaluation.md#54-regeneration),
[10.8](../docs/evaluation.md#108-reproducibility)). With the cloud:
[runbook](../docs/runbook.md). The 30,000-work real-data run needs the full DBLP
download (dataset scripts), `DBLP_SUBSET_MAX_WORKS=30000` (the `dev.conf` default
is 100000, which has no successful entity-resolution run), a 4 GiB heap for
Hadoop and a 5 GiB heap for entity resolution and Spark. Command form, not
replayed: [runbook 6.1](../docs/runbook.md#61-local-pipeline-the-path-that-has-worked).

**Cleanup** was run by the human on 2026-11-30 (operator-reported):

1. evidence archived as `evidence/4c75773` (local only, `SHA256SUMS` OK, second
   copy off the repository); log groups exported locally (not committed);
2. plan `dev-4c75773` applied (`protect_stateful=false`, `enable_emr=false`);
3. raw, graph and rag buckets emptied (all versions) and all ECR images deleted;
4. `cleanup.sh` executed the reviewed plan (SHA-256 `7c6c1be2...777b`): 212 of
   213 targets destroyed; the logs bucket was retained (`BucketNotEmpty`);
5. remaining task-definition revisions deregistered;
6. about 14:45 CST, logs bucket: a live check confirmed that its lifecycle
   configuration, public access block and policy were gone after the destroy; its
   contents were downloaded locally (not committed); it was emptied (all
   versions) and deleted.

**Cleanup is complete: all 213 targets are gone** (212 by `cleanup.sh`, the logs
bucket by hand after export), and no ScholarChain S3 bucket remains
(operator-reported). `query-api` revision 15, `graph-evidence-api` revision 14 and
`embedding-worker` revision 13 are the three task definitions that Terraform
replaced in the `dev-4c75773` apply (the plan listed them as "must be replaced");
all are deregistered. Scheduled secrets purge automatically after the recovery
window. The after-inventory below is the earlier 12:51 CST listing and still
shows the logs bucket.

The [after-inventory](../docs/agent-runs/phase-17/cleanup/inventory-after.txt)
(12:51 CST, before the logs bucket was deleted)
shows no Neptune cluster or snapshot, DynamoDB table, ECS cluster, load balancer,
ECR repository or VPC; one S3 bucket (logs); and 3 secrets scheduled for deletion
(including the demo API key). The cleanup records were not yet committed when this
was written. The before and after table, with the resource types that were not
queried, is in
[runbook section 11](../docs/runbook.md#11-cleanup-human-only).

## Appendix A. Deliverable index

| ID | Deliverable | Path | State |
|---|---|---|---|
| D01 | Private repository | `github.com/jose-Olmos0490/scholarchain` | **public by the student's own decision** (section 21); the specification requires private unless the instructor authorizes publication; no authorization recorded; instructor access not verified; tag `v1.0-submission` |
| D02 | Agentic constitution | [CLAUDE.md](../CLAUDE.md), [docs/agents.md](../docs/agents.md), [.claude/](../.claude/), [.mcp.json](../.mcp.json), [README](../README.md#agent-catalog) | present |
| D03 | Agent run evidence | [docs/agent-runs/](../docs/agent-runs/) | present with gaps (section 6); phases 16, 16c, 16 Part B and 17 have no `commit.txt` |
| D04 | Deterministic build | [build.sbt](../build.sbt), [project/](../project/), [.scalafmt.conf](../.scalafmt.conf) | present |
| D05 | Dataset package | [datasets/](../datasets/) | present |
| D06 | Hadoop | [modules/hadoop](../modules/hadoop/) | local real-data run; no EMR run |
| D07 | Entity resolution | [modules/entity-resolution](../modules/entity-resolution/) | gold set below minimum |
| D08 | Spark | [modules/spark](../modules/spark/) | local real-data run; outputs not committed |
| D09 | Storage | [modules/storage](../modules/storage/) | present; OpenSearch missing (optional); Neptune loaded by a fallback task, DynamoDB partial, no vectors |
| D10 | Runtime analysis | [modules/rag](../modules/rag/), [prompts/](../prompts/) | tested with fakes |
| D11 | Microservices | [modules/services](../modules/services/) | present; last served from derived images (revisions 14 and 13), now destroyed |
| D12 | Terraform | [infra/terraform](../infra/terraform/README.md) | present; validation and scan results in phase records; environment destroyed |
| D13 | Automation | [scripts/](../scripts/) | present; `cleanup.sh` executed once; CI workflows missing (optional) |
| D14 | Deployment package | appendix B, [deploy record](../docs/agent-runs/phase-16-partB/raw/deploy-record-dev-83eadcc.json), [INC-20261129](../docs/incidents/INC-20261129-cloud-window.md) | smoke `FAIL (5 check(s) failed)` ([log](../docs/agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/smoke-test.log)). Circuit-breaker rollback only, no `rollback.sh` execution recorded; `reports/deployments/` missing |
| D15 | Experiments | [experiments/](../experiments/), [load-tests/](../load-tests/) | only C, failed |
| D16 | Evaluation | [docs/evaluation.md](../docs/evaluation.md), [experiments/evaluation/](../experiments/evaluation/) | retrieval and answer evaluation missing |
| D17 | Documentation | [README](../README.md), [architecture](../docs/architecture.md), [lineage](../docs/data-lineage.md), [threat model](../docs/threat-model.md), [limits](../docs/service-limits.md), [runbook](../docs/runbook.md), [evaluation](../docs/evaluation.md), [API](../docs/api-reference.md) | present |
| D18 | Final report | this file | present |
| D19 | Demonstration video | [video](https://youtu.be/Blwo8iQ-swo), [script](../docs/demo-script.md) | linked; cloud segment recorded 2026-11-30 (operator-reported); content not checked |
| D20 | Cleanup evidence | [runbook 11](../docs/runbook.md#11-cleanup-human-only), [after-inventory](../docs/agent-runs/phase-17/cleanup/inventory-after.txt) | present (not yet committed when written) |

## Appendix B. Release manifest

**Commits**

Hashes changed by the 2026-11-26 rewrite are mapped with
[sha-map.csv](../docs/agent-runs/redaction-20261126/sha-map.csv). Image tags and
run names keep the old hash. The other commits do not appear in the map.

| Role | Hash in tags, run names and records | Commit in rewritten history |
|---|---|---|
| Deployed images and plan | `83eadcc` | `83eadcc` (not mapped) |
| Hadoop code of the served-data run | `5977cd7` | `5977cd7` (not mapped) |
| Entity resolution and Spark code | `8f98ceb` | `8f98ceb` (not mapped) |
| Experiment C | `6ce56c9` | `ff21ab1` |
| Revision 10 images | `3c3e1a1` | `8d94ad1` |
| Part A evaluation run | `1b0e893` | `5114570` |
| Submitted tag and commit | `v1.0-submission` | the commit that the tag points to |
| Cleanup evidence archive | `4c75773` | `4c75773` |

The tag `final-submission` is older (from before the redaction) and is not the
submission. The human creates `v1.0-submission`; it was not checked here.

**Images** (region us-east-2; account omitted;
[record](../docs/agent-runs/phase-16-partB/raw/deploy-record-dev-83eadcc.json))

| Service | Tag, revision | Digest |
|---|---|---|
| query-api | `83eadcc`, 12 | `sha256:14015aab3e22e84a2c5ec209f42c3fd39fa244388466f08a1a4534c9e884434c` |
| graph-evidence-api | `83eadcc`, 12 | `sha256:051681a6362d7965896dc9edca934316a05316faf43dcb4100203a0a7f46a204` |
| embedding-worker | `83eadcc`, 12 | `sha256:3599fd198faf8bc9e78de98b39d06589e227448d9e29c3f0350abcaa3b534be7` |

**These images were pushed and recorded; the API services never served them as
built:** revision 12 could not start (operator-reported). `query-api` and
`graph-evidence-api` stayed on revision 10 (`3c3e1a1` tag, which the operator
describes as an older local build not in the pushed history) until, after 18:45
CST on 2026-11-29, derived images `83eadcc-permfix` were registered by hand as
revision 13, followed by `query-api` revision 14 with longer timeouts
(operator-reported). **The derived images have no recorded digest.** The
`embedding-worker` revision that served is not reported. All ECR images were
deleted at cleanup, so none of these images can be pulled from the registry.

**Terraform plan:** `dev-83eadcc`, SHA-256
`dc69ec06ae8f69229ac82899462c42731d9bb013c9d80fed1adab5a17b0958d6`. Cleanup:
plan `dev-4c75773` applied, then the reviewed removal plan with SHA-256
`7c6c1be2...777b` (abbreviated as reported).

**Dataset snapshots:** DBLP 2026-11-01 (`dblp-2026-11-01.xml.gz`, SHA-256
`0376ad019b216553faff0a14e1757b2d4c7a3b84c1beacf0511ef83695211b18`); OpenAlex
2026-10-14 and 2026-11-20; ORCID 2026-11-20; Crossref 2026-11-20 (samples:
[SHA256SUMS](../datasets/samples/SHA256SUMS)).

**Run IDs**

| Run | ID |
|---|---|
| Hadoop | `run:b49e71ce6df224aa4850b38f44a2a530ca702757d4f4c7693a3404e48cb75e7d` |
| Entity resolution | `run:6ae00d0464c1a9921d2545820b26c7ca6efa2903951dd48825432d8a2970cb4e` |
| Spark (served-data run) | `run:2bc12c5074ef4570693dbf38123b85cc92936eea1827b22c43199c9a3207838e` |
| Sample run used by Part A and experiment C | `run:f6023de34a312366583b3eacbc2b2a689234cf1abe79e184fb66875bac297a60` |
| EMR cluster (failed) | `j-009638610IM4DPX6TO6E` |
| Experiment C | `C-embedding-backlog-6ce56c9-20261125T171458Z` |
| Evaluation | `partA-1b0e893-20261126T014300Z`, `partB-83eadcc-20261129T215651Z` |

On revision 10 the saved query and explain responses carry the sample run
`run:f6023de3...`; on revision 14 the saved ranking response carries
`run:2bc12c50...838e` (section 21).

**Prompt and schema versions** (hashes in
[prompts/manifest.json](../prompts/manifest.json)):
`query-planner-prompt-v1` / `query-plan-v1`;
`answer-synthesis-prompt-v3` / `answer-synthesis-v2`.

**Model and policy versions:** embeddings Voyage `voyage-4-lite`; generation
Anthropic, Terraform default `claude-haiku-5-5` (the deployed value in the
untracked `terraform.tfvars` was not read); entity-resolution adjudicator `off`;
policy `er-v1-r2`, features `er-features-v2`.

**Test counts** (none replayed for this report)

| Record | Passed / failed / ignored |
|---|---|
| Clean clone at `1b0e893` | 2391 / 0 / 24 |
| Phase 16b final check | 2574 / 0 / 24 |
| Latest recorded total, Phase 16c | 2634 / 0 / 24 |
| At the submitted commit | no record |

Python suites replayed 2026-11-30: `experiments/tests` 65 OK, `load-tests/tests`
53 OK.

**Artifact checksums** (SHA-256 of the index files)

| File | SHA-256 |
|---|---|
| `datasets/samples/SHA256SUMS` | `11dcdf8264197284f7d2429511e6c6bc16109fb79d06498bce1e21a48e17c594` |
| `prompts/manifest.json` | `c9d046b35a1c38850b2cb2de520be372922853fc8e2af55a83b71ff4a7face5a` |
| Part A raw `SHA256SUMS` | `a55efbb20d63723124dd4a5edf85ebde6717db65279edf1c17f3cce37cb00169` |
| Part B raw `SHA256SUMS` | `5ab4c35e9d1564e7585ca9bbd28291b3235ddb9f294014443869832db6a278c3` |
| Experiment C raw `SHA256SUMS` | `d57023b0a99a439af0e8e85873ca7b1cda9701e9094e95bfefe770af9b27c7a0` |

Checksums of the real-data Hadoop, entity-resolution and Spark manifests:
`sourceSha256` in
[local-pipeline-facts.json](../experiments/evaluation/raw/partB-83eadcc-20261129T215651Z/local-pipeline-facts.json).
Jar checksums for `83eadcc`: not recorded in the evidence read.
