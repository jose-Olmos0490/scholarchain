# ScholarChain demonstration script

Updated 2026-11-30. Video: <https://youtu.be/Blwo8iQ-swo>

Operator-reported: the cloud segment was recorded live on 2026-11-30 against
`query-api` revision 14 and `graph-evidence-api` revision 13; the local segment
was recorded after cleanup. **The documentation author has not watched the
video**, so this script states what the saved evidence of revisions 13 and 14
showed, not what appears on screen.

**The cloud environment has been destroyed** ([runbook 11](runbook.md#11-cleanup-human-only)).
Nothing marked RECORDED or ARCHIVED can be run again.

| Mode | Meaning |
|---|---|
| LOCAL | A command or view that needs no cloud |
| RECORDED | Belongs to the recorded cloud segment; the saved response is the evidence |
| ARCHIVED | Only a recorded file can be shown |

Saved responses of the last deployed state:
[demo-evidence/rev13-14-2026-11-29/](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/).
The files do not state a revision number; the revision labels are
operator-reported. Earlier revision 10 responses:
[demo-evidence/rev10-2026-11-29/](agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/).

## Before recording the local segment

1. Start in the repository root.
2. Run `sbt clean check` and the
   [bounded local run](../README.md#bounded-local-data-run-no-cloud) in advance
   (about 40 minutes). Neither was replayed after the latest code changes. If
   either fails, show the failure or the last recorded result and say so.
3. Hide account IDs, tokens, endpoints and log content. Do not open the
   incident's log groups or the local log export. Do not show
   `inventory-before.txt` or `targets.txt` from the cleanup records.

## What is shown

Numbers refer to the specification's list of 22 items.

| # | Item | Mode | Show | Say |
|---|---|---|---|---|
| 1 | Repository structure | LOCAL | `ls`, repository page | modules, infra, scripts, experiments, docs, reports. The repository is public by the student's decision; the specification requires private unless the instructor authorizes publication |
| 2 | Agent ownership map | LOCAL | [docs/agents.md](agents.md) | one writer per artifact; one shared file |
| 3 | An agent role file | LOCAL | `.claude/agents/code-reviewer.md` | no write tools, no shell |
| 4 | Hook blocks a probe | LOCAL | `.claude/hooks/validate-agent-files.sh --all` (`PASS=396`, replayed 2026-11-30), then the manual probe in the [README](../README.md#reproducing-the-agentic-workflow) | exit 2, nothing executed |
| 5 | Test-stop gate | LOCAL | README replay exercise steps 3 and 4 | Stop is refused while the marker is stale; the stale case was not rehearsed |
| 6 | Phase report and repair record | LOCAL | `docs/agent-runs/phase-14b/agent-report.md`, `repair-01.md`, review reports | REQUEST_CHANGES, repair, APPROVE |
| 7 | Clean `sbt check` | LOCAL (pre-run) | tail of the run from step 2 | counts as observed; 24 tests ignored and why |
| 8 | Manifest and real samples | LOCAL | `datasets/dataset-manifest.yaml`, `sha256sum -c SHA256SUMS` in `datasets/samples/` | four datasets, licenses, snapshots; enrichment is samples only |
| 9 | Hadoop execution and counters | ARCHIVED (real data, local); LOCAL small run | [phase-16c report](agent-runs/phase-16c/agent-report.md): 29,924 works, 226,761 pairs, max team 184 | **local, not EMR** |
| 10 | Spark execution and graph outputs | ARCHIVED (real data, local); LOCAL small run | [evaluation 10.3](evaluation.md#103-graph-built-from-real-data): 94,368 researchers, 224,113 edges, 18,573 components | **local, not EMR**; no topic edges |
| 11 | Neptune graph query through the API | ARCHIVED | revision 10 [graph-node.json](agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/graph-node.json) | a real Neptune node with 2000-2025 metrics and provenance `run:2bc12c50...838e`. No node read on revision 13 is saved. **Neighbors is not demonstrated**: Cask route defect, open |
| 14 (partial) | A user query through the API | RECORDED; **not a complete answer** | `/readyz` ([10 of 10 ok](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/readyz.json)); `RESEARCHER_RANKING` 2000-2025 ([response](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/query-ranking-2000-2025.response.json)); `DIRECT_COAUTHORS` ([response](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/query-coauthors.response.json)) | ranking returns 200 and **abstains** (`NO_DETERMINISTIC_EVIDENCE`), cause open. Coauthors returns **422 `MODEL_OUTPUT_INVALID`** at synthesis; the reason is not logged. **No evidence-backed answer** |
| 15 (partial) | Explain endpoint | ARCHIVED | revision 10 [explain.json](agent-runs/phase-16-partB/demo-evidence/rev10-2026-11-29/explain.json) | stages and timings, 0 evidence items, 0 model tokens, verification `UNSUPPORTED`; there is no evidence ID to fetch. No revision 14 explain response is saved |
| 12 | DynamoDB run or query record | ARCHIVED | [load log](agent-runs/phase-16-partB/raw/load-dynamo-partial.log) | the load was **partial**; the tables are gone |
| 16 | Claim verification, unsupported claim | LOCAL test with a **fake** model | the claim-verification specs in `modules/rag/src/test` (`sbt rag/test`, not replayed for this script) | the verifier removes unsupported claims; no real model involved |
| 17 | Scripts, replay instructions, clean-checkout bounded run | LOCAL | README sections; `scripts/`; the local run | cloud scripts are not run |
| 18 | Terraform plan or deployed resources | ARCHIVED | [plan summary](agent-runs/phase-16-partB/raw/plan-83eadcc-summary.txt), [deploy record](agent-runs/phase-16-partB/raw/deploy-record-dev-83eadcc.json); `terraform fmt -check` locally | 0 stateful replacements; the last revisions were registered by hand and are not in Terraform |
| 20 | Scale-out and scale-in | ARCHIVED | plots under `experiments/derived/C-embedding-backlog/`; [evaluation 3](evaluation.md#3-performance-and-elasticity) | 0 to 2 to 0 tasks, but the workload **failed** |
| 21 | One failure and recovery | ARCHIVED | [incident report](incidents/INC-20261125-debug-credential-logging.md); [spend-limit event](runbook.md#91-aws-account-spend-limit-paused-resources-resolved); [image permission defect](runbook.md#95-packaging-defect-the-83eadcc-image-cannot-load-classes) | credential logging: **contained, not resolved**; spend limit: resolved; image: worked around by derived images, not fixed in source (operator-reported) |
| 22 | Cleanup and resource inventory | ARCHIVED | [inventory-after.txt](agent-runs/phase-17/cleanup/inventory-after.txt); [runbook 11 table](runbook.md#11-cleanup-human-only) | all 213 targets gone: 212 by `cleanup.sh`, the logs bucket by hand after export (operator-reported). The saved 12:51 listing is earlier and still shows that bucket |

The smoke test on revision 14 **failed**
([log](agent-runs/phase-16-partB/demo-evidence/rev13-14-2026-11-29/smoke-test.log)):
`healthz`, `readyz`, `no-token` (401) and `bad-operation` (422) pass;
`SMOKE RESULT: FAIL (5 check(s) failed)`.

## Not demonstrated (limitations)

| # | Item | Why |
|---|---|---|
| 13 | S3 Vectors query with source pointers | no query is recorded; no vectors were ever written (count 0); the indexes were deleted at cleanup |
| 14 | **Complete** user query through the API | no evidence-backed answer has been observed; the smoke test fails `query`, `query-id`, `evidence`, `replay`, `idempotent-replay` |
| 15 | **Evidence** endpoint for an answer | no real evidence ID is recorded. The shapes in [api-reference.md](api-reference.md) are illustrative fixtures |
| 19 | CloudWatch elasticity dashboard | not verified to display the experiment data |

Also state: the EMR attempt failed (missing `ec2:CreateVpcEndpoint`), retrieval
and answer quality were not evaluated, only experiment C ran, the last services
ran derived `83eadcc-permfix` images registered by hand, and spend was 32.14 USD
month to date, 7.14 USD over 25 USD (operator-reported; the instructor allows "a
few dollars if documented" and decides whether this is within it).

## Suggested order and timing (illustrative)

1. Problem and architecture (2 min): [architecture.md](architecture.md).
2. Agent factory: items 1-6 (5 min).
3. Build and data: items 7-10, 17 (6 min).
4. Cloud: items 11, 12, 14, 15, 16, 18 (5 min).
5. Operations: items 20, 21, 22 (3 min).
6. Limitations: the table above (2 min).

## Questions to be ready for

- Difference between distinct coauthors, weighted degree, team size and bridge
  measures.
- Why an UNRESOLVED pair counts as a true negative, and why precision 1.000 is
  weak ([evaluation.md 1](evaluation.md#1-entity-resolution)).
- How an edge traces to a DBLP record.
- Why the model cannot state a number that is not in the evidence.
- What went wrong: Bedrock block, credential logging, plain HTTP, EMR
  permission, spend limit, spend above 25 USD, partial load, embedding rate limit,
  unreadable image, stage timeouts, synthesis refusal.
