# ScholarChain demonstration script

State on 2026-11-29. Covers only what can be shown. Items of the course
specification's "Demonstration requirements" that cannot be shown are listed in
[Limitations](#not-demonstrated-limitations). Video: TODO(human): video link

**LIVE** means a command or view run during the demonstration. **ARCHIVED**
means only a recorded file can be shown; say so on camera. The script was not
rehearsed by its author, and nothing here that needs AWS was run.

## Before recording

1. Start in the repository root.
2. Run `sbt clean check` and the
   [bounded local run](../README.md#bounded-local-data-run-no-cloud) in advance
   (about 40 minutes). Neither was replayed after the latest code changes. If
   either fails, show the failure or the last recorded result and say so.
3. Hide account IDs, tokens, endpoints and log content. Do not open the
   incident's log groups. Do not send a token over HTTP on screen.

## What is shown

Numbers refer to the specification's list of 22 items.

| # | Item | Mode | Show | Say |
|---|---|---|---|---|
| 1 | Private repository structure | LIVE | `ls`, repository page | modules, infra, scripts, experiments, docs, reports |
| 2 | Agent ownership map | LIVE | [docs/agents.md](agents.md) | one writer per artifact; one shared file |
| 3 | An agent role file | LIVE | `.claude/agents/code-reviewer.md` | no write tools, no shell |
| 4 | Hook blocks a probe | LIVE | `.claude/hooks/validate-agent-files.sh --all` (`PASS=396`, replayed 2026-11-29), then the manual probe in the [README](../README.md#reproducing-the-agentic-workflow) | exit 2, nothing executed |
| 5 | Test-stop gate | LIVE | README replay exercise steps 3 and 4 | Stop is refused while the marker is stale; the stale case was not rehearsed |
| 6 | Phase report and repair record | LIVE | `docs/agent-runs/phase-14b/agent-report.md`, `repair-01.md`, review reports | REQUEST_CHANGES, repair, APPROVE |
| 7 | Clean `sbt check` | LIVE (pre-run) | tail of the run from step 2 | counts as observed; 24 tests ignored and why |
| 8 | Manifest and real samples | LIVE | `datasets/dataset-manifest.yaml`, `sha256sum -c SHA256SUMS` in `datasets/samples/` | four datasets, licenses, snapshots; enrichment is samples only |
| 9 | Hadoop execution and counters | ARCHIVED (real data, local); LIVE small local run | [phase-16c report](agent-runs/phase-16c/agent-report.md): 29,924 works, 226,761 pairs, max team 184 | **local, not EMR** |
| 10 | Spark execution and graph outputs | ARCHIVED (real data, local); LIVE small local run | [evaluation 10.3](evaluation.md#103-graph-built-from-real-data): 94,368 researchers, 224,113 edges, 18,573 components | **local, not EMR**; no topic edges |
| 11 | Neptune graph query, through the API | LIVE if the environment is still up (not rehearsed); else ARCHIVED `graph-node.json` | `GET /v1/graph/nodes/<researcher id>` only. **Do not demonstrate neighbors**: it fails on revision 10 | a real Neptune node with name, ORCID, 2000-2025 metrics and provenance `run:2bc12c50...838e`; bulk load completed through a fallback task and a manual network fix |
| 14 (partial) | A user query through the API | LIVE if up; else ARCHIVED `query-ranking-2000-2025.response.json`; **not a complete answer** | `/readyz` (`readyz.json`), `POST /v1/query` `RESEARCHER_RANKING` by `DISTINCT_COAUTHOR_COUNT`, window 2000-2025 | it **abstains** (`NO_DETERMINISTIC_EVIDENCE`), cause under investigation. The response is labelled with the sample run `run:f6023de3...`, not the loaded run: say so. `DIRECT_COAUTHORS` returns 502 at synthesis (blocked Bedrock on revision 10, human-stated) |
| 15 (partial) | Explain endpoint | LIVE if up; else ARCHIVED `explain.json` | `GET /v1/explain/<queryId>` of the ranking query | stages and timings, 0 evidence items, 0 model tokens, verification `UNSUPPORTED`; there is no evidence ID to fetch |
| 12 | DynamoDB run or query record | LIVE if the account is active (not rehearsed); else ARCHIVED | one read-only item from the run ledger or read model; [load log](agent-runs/phase-16-partB/raw/load-dynamo-partial.log) | the load is **partial** |
| 16 | Claim verification, unsupported claim | LIVE test with a **fake** model | the claim-verification specs in `modules/rag/src/test` (`sbt rag/test`, not replayed today) | the verifier removes unsupported claims; no real model involved |
| 17 | Scripts, replay instructions, clean-checkout bounded run | LIVE (local) | README sections; `scripts/`; the local run | cloud scripts are not run on camera |
| 18 | Terraform plan or deployed resources | ARCHIVED | [plan summary](agent-runs/phase-16-partB/raw/plan-83eadcc-summary.txt), [deploy record](agent-runs/phase-16-partB/raw/deploy-record-dev-83eadcc.json); `terraform fmt -check` live | 0 stateful replacements; a recorded revision is not proof of what serves |
| 20 | Scale-out and scale-in | ARCHIVED | plots under `experiments/derived/C-embedding-backlog/`; [evaluation 3](evaluation.md#3-performance-and-elasticity) | 0 to 2 to 0 tasks, but the workload **failed** |
| 21 | One failure and recovery | ARCHIVED | [incident report](incidents/INC-20261125-debug-credential-logging.md); [spend-limit event](runbook.md#91-aws-account-spend-limit-paused-resources-resolved), [INC-20261129](incidents/INC-20261129-cloud-window.md) | credential logging: **contained, not resolved**; spend limit: resolved (operator-reported) |

The ARCHIVED files named in rows 11, 14 and 15 are operator demo evidence, to be
copied into `docs/agent-runs/phase-16-partB/`. Do not show line 2 of
`smoke-test.log` (load balancer hostname).

## Not demonstrated (limitations)

| # | Item | Why |
|---|---|---|
| 13 | S3 Vectors query with source pointers | no query is recorded; 0 vectors at the last report. TODO(human): vector count |
| 14 | **Complete** user query through the API | no evidence-backed answer has been observed; the smoke test result is `FAIL (5 check(s) failed)`: `query`, `query-id`, `evidence`, `replay`, `idempotent-replay` |
| 15 | **Evidence** endpoint for an answer | no real evidence ID is recorded. The shapes in [api-reference.md](api-reference.md) are illustrative fixtures |
| 19 | CloudWatch elasticity dashboard | not verified to display the experiment data |
| 22 | Cleanup or resource inventory | cleanup not run or rehearsed. TODO(human): cleanup inventory |

Also state: the EMR attempt failed (missing `ec2:CreateVpcEndpoint`), retrieval
and answer quality were not evaluated, only experiment C ran, and the running
services are the older revision 10, **not** `83eadcc`, whose image could not
start. Do not send the demo token on screen; the ALB is plain HTTP.

## Suggested order and timing (illustrative)

1. Problem and architecture (2 min): [architecture.md](architecture.md).
2. Agent factory: items 1-6 (5 min).
3. Build and data: items 7-10, 17 (6 min).
4. Cloud: items 11, 12, 14, 15, 16, 18 (5 min).
5. Operations: items 20, 21 (3 min).
6. Limitations: the table above (2 min).

## Questions to be ready for

- Difference between distinct coauthors, weighted degree, team size and bridge
  measures.
- Why an UNRESOLVED pair counts as a true negative, and why precision 1.000 is
  weak ([evaluation.md 1](evaluation.md#1-entity-resolution)).
- How an edge traces to a DBLP record.
- Why the model cannot state a number that is not in the evidence.
- What went wrong: Bedrock block, credential logging, plain HTTP, EMR
  permission, spend limit, partial load, embedding rate limit.
