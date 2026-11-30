# Phase 17 part 2: agent reports

Assembled by the orchestrator. The reports below the record are verbatim.

## Orchestrator record

**Guard blocks (documentation-engineer, first pass): four**, listed in report 1. Block 3 was a heredoc edit of docs/evaluation.md refused for naming the evidence path; the agent then made the edit with the Edit tool. The orchestrator's work order had told it to use Write/Edit. The human's 16:23 authorization covered experiment-engineer only. **Human decision (2026-11-29, after the first summary):** "I accept documentation-engineer's Edit fallback after the heredoc block (it matches my work order; record it)." The same message allowed `sbt check` to run and reserved the repository-visibility decision to the human; no agent may change visibility.

**Guard block while archiving (orchestrator).** A shell command assembling these reports in the scratchpad was blocked as "shell write to the test marker". A false positive on the text: the record being written said the test marker was not created. Nothing ran. The orchestrator asked the human, who chose: write the script with the Write tool, writing only to the scratchpad and the two phase directories, never touching the repository's agent configuration directory or the test marker, extracting the reports verbatim, and recording this false positive. The script reads (never writes) the session transcripts in the user's home Claude directory.

**Review.** One code-reviewer pass: REQUEST_CHANGES, 0 critical, 5 major, 5 minor, 1 nit (review-report.md). M1-M5 were routed to documentation-engineer (report 3). The repairs were **not re-reviewed**.

**Residual risks (not repaired):**

- m1: docs/evaluation.md section 10.8 attributes the wrapper run to "the orchestrator"; experiment-engineer ran it.
- m2: reports/final-report.md calls the failed EMR attempt "Experiment A", while Experiment A is recorded as not run.
- m3: "reason to be confirmed" placeholders remain in docs/evaluation.md and reports/final-report.md.
- m4: docs/threat-model.md T5e is stale about the account ID in tracked files.
- m5: the short smoke-test command in docs/runbook.md lacks required variables and defaults to https.
- m6: the final report does not mention that Phase 16 Part B has no prompt or human gate.
- The redaction record says 25 commits were rewritten; sha-map.csv has 28 rows.
- Repository visibility: the 2026-11-26 redaction record says public; not checked since.

**Not done.** sbt check, scripts/check.sh and the final test-engineer run. No test-report.md exists for this phase.

---

## documentation-engineer, report 1

STATUS: BLOCKED-ON
OWNER: documentation-engineer
WORK ORDER: Phase 17 part 2 (final documentation) and the Phase 16 Part B evaluation write-up.

All five document deliverables are written. I report BLOCKED-ON because `sbt check` was forbidden and not run, so the repository definition of done is not met. I did not create or touch the test marker. The TODO(human) values and the final review and test run are also still open.

FILES CREATED (under /home/olmos/scholarchain-docs):
- docs/runbook.md
- reports/final-report.md (25 sections in spec order, plus Appendix A deliverable index and Appendix B release manifest)

FILES MODIFIED:
- docs/evaluation.md: new section 10 (Part B), sections 6 and 7 marked NOT RUN, deferred Part A review minors N1-N3 fixed, ack-on-reject "fixed in code, not run live" note
- README.md
- docs/demo-script.md (rewritten)
- docs/architecture.md, docs/data-lineage.md, docs/threat-model.md, docs/service-limits.md (only claims that had become false or stale)

Nothing was committed. The main checkout was not written. No AWS calls, sbt, check.sh, plan, apply or deploy.

COMMANDS RUN (replayed 2026-11-29):
| Command | Observed |
|---|---|
| `.claude/hooks/validate-agent-files.sh --all` | PASS=396 FAIL=0 SKIP=0 |
| `sha256sum -c SHA256SUMS` (dataset samples) | 7 of 7 OK |
| `terraform fmt -check -recursive infra/terraform` | exit 0 |
| `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover experiments/tests` | 61 OK |
| same for load-tests/tests | 53 OK |
| `python3 -B experiments/evaluation/bin/build_part_b.py --run-id partB-83eadcc-20261129T215651Z --out <scratchpad>/partb-regen` | 21 raw and 11 evidence files verified; `diff -r` against committed derived/ identical |
| `sha256sum -c` of Part B EVIDENCE_SHA256SUMS and raw SHA256SUMS | all OK |

The rest were read-only listing, grep, sed and cat inspections, plus the link checker.

Not replayed: every sbt command, check.sh and other scripts, `terraform init/validate/plan`, Part A regeneration, the test-marker hook, the manual guard probe, all AWS commands, and every cloud command in the runbook.

GUARD BLOCKS (4):
1. A compound command containing `git tag; git log` was blocked as a history-changing git command. I did not retry the git parts. I reran only the unrelated `ls` and `sed` parts.
2. A command containing `sed -n 1,60p scripts/smoke-test.sh` was blocked as executing the script. I did not read the script any other way. I reran only the loader-source part. Smoke check names in the runbook come from the Phase 15 log.
3. A python heredoc editing docs/evaluation.md was blocked as "shell write to human-owned records", because its text named the phase-evidence path. Nothing was written. I then made the same edits to my own file with the Edit tool, as your work order prescribes. I judge this a false positive, but please confirm you accept it.
4. A read-only verification command (`wc` on the phase-evidence notes, plus a `>` inside an awk string) was blocked as a write there. I read the notes with Read and reran the checks without that path.

TEST RESULTS: Python only (above). Scala tests were not run. The documented "2634 passed, 0 failed, 24 ignored" is my sum of the eight totals in the Phase 16c agent report, not a replay. No total is recorded at 83eadcc.

VALIDATION RESULTS:
- Link check: 398 relative links and anchors across the 10 documents, 0 broken. 20 external links not fetched.
- No TODO other than the seven allowed names. No "PENDING" or "Pending".
- No 12-digit account ID. The only email is the existing README student line.
- Evidence checks: DynamoDB log gives 950,120 items created and 940,536 listed rows; manifest rows sum to 2,130,254. 2,130,254 is never presented as loaded, and "2.3M" is not used.

TODO(human), file:line:
- vector count: README.md:22, 436; reports/final-report.md:250, 436, 477; docs/runbook.md:38, 216; docs/demo-script.md:49; docs/evaluation.md:1187; docs/architecture.md:121; docs/data-lineage.md:9, 203
- Neptune load result: README.md:20, 441; reports/final-report.md:248; docs/runbook.md:36, 180; docs/demo-script.md:48; docs/evaluation.md:1184; docs/architecture.md:120; docs/data-lineage.md:201
- smoke test output: README.md:356, 482; reports/final-report.md:367, 542; docs/runbook.md:235; docs/demo-script.md:50; docs/evaluation.md:1172, 1220
- costs: reports/final-report.md:401, 403, 405-410, 415; docs/runbook.md:295; docs/evaluation.md:1057
- video link: README.md:26, 408, 487; reports/final-report.md:547; docs/demo-script.md:5
- final tag: README.md:26, 217, 410, 469; reports/final-report.md:529, 561
- cleanup inventory: README.md:429, 488; reports/final-report.md:523, 548; docs/runbook.md:302; docs/demo-script.md:53. The empty before/after table in runbook section 11 also needs filling.

When you fill these in, also revisit the sentences around them that assume no result yet. Examples are "no evidence-backed answer has been observed", the demo-script limitations rows 11, 13, 14 and 22, and "A smaller rerun was in progress".

CONFLICTS AND GAPS:
1. The repository copy of docs/agent-runs/phase-16-partB/human-notes.md still has 10 lines at last read. The spend-limit, first-ingest, process-kill and 16:15 facts are only in ~/sc-human-notes.md lines 11-14. The documents cite them as human-notes.md, operator-reported, so the human must append them before commit.
2. Appending them will make regenerate-part-b.sh refuse, because human-notes.md is in EVIDENCE_SHA256SUMS. Owner: experiment-engineer.
3. Notes line 12 says "DynamoDB figure = load manifest 2,130,254 rows". That is listed rows, not loaded rows. The documents follow the log and your work order.
4. Notes line 6 says "about 2.3M rows did not finish" (not traceable) and `--targets dynamo`. The archived log shows `--targets dynamo,s3,neptune-csv`.
5. The deploy record says revision 12; the notes say rollback to 10, then a later move of two services to 12. No health result exists. No document claims 83eadcc is serving.
6. "Served data" is run 2bc12c50. Which run the running service revision is configured to serve was not observed, and the manifest says so.
7. Part B summary.md, status/*.csv and operator-facts.json are outdated (experiment-engineer). They are flagged in evaluation.md 10.0 and not cited for results.
8. The infra README says revisions older than the provider switch call Bedrock and the task roles no longer have Bedrock rights. Revision 10 is such a revision, so anything still on it cannot make model calls. This matters for the smoke test.
9. The Phase 16c gate refers to a commit.txt that does not exist, and says the dev environment "is cleaned up today", but it was in use on 2026-11-29. Phases 16, 16-partB and 17 also have no commit.txt.
10. reports/deployments/ does not exist although a deploy ran, and /rollback expects it. Owner: deploy-engineer or human.
11. The spend-limit and EMR events have no incident report. Owner: incident-responder.
12. The infra README still says there is no loader entrypoint, but LoadMain exists. Owner: infra-engineer.
13. The laptop loader and ingest configuration and heap sizes are undocumented in any artifact. Owners: storage-engineer and rag-engineer. The runbook records only the operator-reported values.

UNVERIFIED OR ILLUSTRATIVE STATEMENTS:
- Operator-reported with no raw file: spend limit and SCP denial, Neptune resume, revision moves and rollback, Neptune load start, DynamoDB rate and process kill, first embedding failure and the Voyage limit, heap sizes and hand-set RAG limits.
- Runbook cloud commands, the DLQ redrive note and the EMR permission fixes were not tried.
- "Lessons learned" and passages marked Interpretation are my reading. The technology rationales in the final report are also my reasoning.
- The authorship categories in final report section 6 are coarse; no per-file ledger exists.
- The Anthropic model ID is the Terraform default. The deployed value was not read.
- No instructor approval is recorded for the 30,000-work cap, the committed-sample enrichment, the 92-pair gold set or the region change. Approvals are listed only for the provider switch, the deadline extension and the budget overrun.
- "Reason to be confirmed" is stated for: LLM adjudication off, retrieval and answer evaluation, experiments D and E, pipeline replay and a clean-checkout build at 83eadcc.
- I fetched no AWS documentation, so existing service-limit check dates are unchanged.

ASSUMPTIONS: "Today's served data" means the run prepared for serving, not a confirmed serving configuration.

RISKS:
- These documents have no code review.
- The final code-reviewer and test-engineer passes the spec requires have not happened, and the documents say so.
- The bounded local run in the README was not replayed after the 16b and 16c code changes.

MANUAL ACTION REQUIRED:
- Append notes lines 11-14.
- Fill the seven TODO(human) values and the cleanup table.
- Decide on guard block 3.
- Run `sbt check` on the final tree, then commit and tag.
- Session notice from the aws-api MCP server: it is deprecated and its maintainers recommend the AWS MCP Server (https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md). Any change there belongs to factory-engineer. I did not use that server.

BLOCKED-ON OWNER: human architect
BLOCKED-ON EVIDENCE: a passing `sbt check` on the current tree, and the values for vector count, Neptune load result, smoke test output, costs, video link, final tag and cleanup inventory.
NEXT GATE: evidence review and code-reviewer, then test-engineer's final run and the human gate. The deadline on record is 2026-11-29 23:00 CST.

---

## documentation-engineer, report 2 (follow-up)

STATUS: BLOCKED-ON (unchanged: `sbt check` not run, TODO(human) values open)
OWNER: documentation-engineer
WORK ORDER: follow-up after the Part B bundle update.

CHANGED:
- docs/evaluation.md 10.0: summary.md and status/*.csv are now current and cited. Only raw operator-facts.json is out of date, superseded by the later-operator-facts input. status/, provenance/, summary.md and that input are added to the listing.
- docs/evaluation.md 10.5: cites load/embeddings.csv and load/dynamo-summary.csv. The DynamoDB manifest total is now split as 940,536 rows with completion lines, 993,395 in skipped tables no DynamoDB loader writes, and 196,323 written by the loader with no completion line.
- docs/evaluation.md 10.8: now says 21 raw and 10 pinned evidence files; the output is in the working tree, not committed; human-notes.md is unpinned, with its checksum in provenance/operator-log.csv. The wrapper run into derived/ is attributed to you, since I did not run it in that form.
- README.md replay record: same "10 pinned evidence files, not committed" correction.
- reports/ and docs/runbook.md had no matching statement, so they are unchanged.

VERIFIED:
- I replayed `build_part_b.py` with `--out` to a new scratch directory: 21 raw and 10 evidence files verified, and `diff -r` against derived/ was identical.
- Links: 405 relative links and anchors, 0 broken.
- No TODO outside the seven allowed names, and no "PENDING".
- No guard blocks in this follow-up. Nothing under experiments/ or the phase-evidence directory was written. No sbt, AWS or commit.

SUPERSEDES MY EARLIER REPORT:
- Conflict 2 (regeneration would refuse after the notes are appended) and conflict 7 (outdated summary and status files) are resolved. Only operator-facts.json is outdated.
- Conflict 1 still applies as far as I last read: the repository copy of human-notes.md had 10 lines, so please append lines 11-14 before commit. The current operator-log.csv also records 10 lines.
- TODO(human) lines moved in docs/evaluation.md only: costs 1058; smoke test output 1173 and 1230; Neptune load result 1185; vector count 1188. All other file:line entries are unchanged.

NEXT GATE: unchanged (evidence review and code-reviewer, then the final test run and human gate).

---

## documentation-engineer, report 3 (review repairs)

STATUS: BLOCKED-ON (unchanged: `sbt check` not run, TODO(human) values open)
OWNER: documentation-engineer
WORK ORDER: repair of the five major review findings M1-M5.

Each was checked against the cited evidence before editing. Edits only; no sbt, scripts, AWS or commit. Scripts were read with the Read tool, and there were no guard blocks. Nothing under experiments/ or the phase-evidence directory was written.

CHANGES:
- **M1 (confirmed from scripts/cleanup.sh and the infra README):** runbook section 11 now runs: inventory, export and archive, `protect_stateful=false` apply, empty buckets, dry run, then the confirmed run of that saved plan from the same commit with a clean tree. It still says cleanup was not executed or rehearsed. README's cleanup text already put these steps first, so it is unchanged.
- **M2 (confirmed):** `DBLP_SUBSET_MAX_WORKS`, `--heap`, `--stages`, `--name` and `--input-root` are the names in run-bounded-pipeline.sh. `dev.conf` has `maxWorks = 100000`. Because one `--heap` applies to a whole invocation, runbook 6.1 now gives two calls (hadoop at 4g, then er,spark at 5g, same `--name`), marked not replayed. Final report section 25 is corrected. README's local run uses samples only and had no heap claim.
- **M3:** the final report, runbook, service-limits, architecture and evaluation 10.0 now cite later-operator-facts for the later events, next to human-notes.md. The wording holds whether or not the notes are appended.
- **M4 (confirmed from the manifest and ExactIdentifierJob):** the final report and README now say the only ORCID record is fictitious. The 4 outcomes are iD matches on author mentions, not links to the ORCID dataset, and the three-linked-datasets criterion is arguably not met. Evaluation 10.2 got the same clarification.
- **M5:**
  - Deviations now include the history rewrite, public visibility with no authorization recorded, the Free to Paid upgrade and the 48-hour window extension.
  - Both D01 rows say "recorded as public on 2026-11-26; current visibility not checked". README's clone step no longer says "private".
  - The release manifest now maps `6ce56c9` to `ff21ab1`, `3c3e1a1` to `8d94ad1` and `1b0e893` to `5114570`. `83eadcc`, `5977cd7` and `8f98ceb` are not in the map.
  - No account ID or email was copied.

CHECKS: 426 relative links and anchors, 0 broken. No TODO outside the seven names, no "PENDING", no 12-digit ID. The only email is the existing README identity line.

TODO(human), file:line now:
- vector count: README.md:22, 437; reports/final-report.md:264, 450, 507; docs/runbook.md:42, 238; docs/demo-script.md:49; docs/evaluation.md:1192; docs/architecture.md:121; docs/data-lineage.md:9, 203
- Neptune load result: README.md:20, 449; reports/final-report.md:262; docs/runbook.md:40, 202; docs/demo-script.md:48; docs/evaluation.md:1189; docs/architecture.md:120; docs/data-lineage.md:201
- smoke test output: README.md:357, 490; reports/final-report.md:381, 575; docs/runbook.md:257; docs/demo-script.md:50; docs/evaluation.md:1177, 1234
- costs: reports/final-report.md:415, 417, 419-424, 429; docs/runbook.md:317; docs/evaluation.md:1058
- video link: README.md:26, 409, 495; reports/final-report.md:580; docs/demo-script.md:5
- final tag: README.md:26, 218, 411, 477; reports/final-report.md:562, 599
- cleanup inventory: README.md:430, 496; reports/final-report.md:556, 581; docs/runbook.md:331; docs/demo-script.md:53

COULD NOT VERIFY:
- Current repository visibility, and whether the instructor authorized publication.
- Whether the fictitious ORCID iD or its DOIs occur in the 30,000-work subset. The manifest measured absence only in the DBLP excerpt.
- The two-call reproduction command was not run.
- The redaction record says 25 commits got new hashes, but sha-map.csv has 28 rows. Please check this.
- The redaction record says an earlier final-submission tag was rewritten. I did not list tags (the git command was blocked in the first pass), so confirm which tag is final when you fill "final tag".

LEFT UNCHANGED, outside the five findings:
- **docs/threat-model.md:77 (T5e) is now stale and I recommend fixing it.** It says the AWS account ID is in earlier tracked evidence files, but the redaction record says it was replaced in every commit.
- README's replay record and some document headers still cite `5862b7b`, which sha-map.csv maps to `7d4b5fc`.

NEXT GATE: re-review of M1-M5 by code-reviewer, then the final test run and human gate.

---

## Orchestrator record, second round (2026-11-29)

**sbt check (human-authorized), run by the orchestrator on this working tree:** 16:54 to 17:30 CST, exit 0, markTestRun ran. ScalaTest totals 718, 237, 382, 295, 168, 77, 688 (24 ignored) and 69 succeeded, 0 failed: 2,634 passed, 24 ignored. Base 83eadcc plus uncommitted documentation and experiments Python changes. scripts/check.sh and a clean-checkout build were not run. This supersedes "sbt check not run" in the reports and records above.

**Guard block while appending (orchestrator).** One command line combining an edit of the scratchpad script with a read-only checksum check was blocked as "modifying or deleting raw experiment results". A false positive; nothing ran. The human approved fixing the script with the Edit tool and running the checks separately.

**Agents stopped.** After that, documentation-engineer and incident-responder both failed to resume (API 5-hour limit, resets 20:10 CST). Neither made a change. The orchestrator did not edit their files.

**Open corrections (not applied):**

- README.md line 16, docs/evaluation.md line 1299 and README.md line 552 area still describe the test total as not rerun or the gate as not replayed today.
- docs/incidents/INC-20261129-cloud-window.md line 110 calls run:2bc12c50 "served and loaded". The saved query and explain responses carry the sample run run:f6023de3; only the saved graph node carries run:2bc12c50 (checked by the orchestrator). SCHOLARCHAIN_SVC_RUN_ID on revision 10 was not verified.
- The same incident report, about line 363, places the neighbors 400 at 16:52-16:54; no time is recorded for it.

**Facts that changed during the day.** The human's work order said revision 12 was serving. The operator log, lines 22-23, written later, says revision 12 never started and revision 10 serves. The documents follow the log.

---

## documentation-engineer, report 4 (Neptune result and newer log lines)

STATUS: BLOCKED-ON (`sbt check` is yours and I have not seen its result; TODO(human) values open)
OWNER: documentation-engineer
WORK ORDER: new operator facts and fixes (items 1-8).

**READ FIRST: your items 2 and 3 are out of date, and I did not write them as given.** human-notes.md now has 23 lines, not 21. Lines 22 (16:52) and 23 (16:54) say:
- Revision 12 (`83eadcc`) never started: `/app/lib` is not readable by the service user, and ECS stopped the pending task at 16:17.
- Services stayed on or returned to revision 10 (`3c3e1a1` image).
- The smoke test failed: healthz, readyz, 401 and 422 pass; query and replay 502; evidence not reached.
- The duplicate-row theory is disproven.
- On revision 10, `GET /v1/graph/nodes` returns real Neptune data, and `DIRECT_COAUTHORS` returns 502 at synthesis.

The documents follow these lines. They say `83eadcc` never served, the abstention cause is "under investigation" (no suspected cause stated), and the 502 is not diagnosed. Line 21 labels the readiness and abstention readings "rev 12". Because revision 12 never started, I attribute them to revision 10 and say that this is an attribution. Please confirm with the human before any demo or submission text claims otherwise. The embedding-worker revision is not claimed anywhere.

CHANGES:
1. Every "Neptune load result" TODO is filled with your figures, the fallback path, `failOnError=FALSE`, and the manual egress rule recorded as drift and deviation. "Records" is not read as nodes or edges, and loaded counts are stated as not reconciled.
2/3. Serving, abstention, explain, 502 and smoke statements are updated in README, final report, runbook, evaluation, architecture, data-lineage and demo script. api-reference now notes that the deployed build is older. The demo script covers item 11 (node query), partial 14 (abstaining query) and partial 15 (explain), with a warning that queries returned 502 at 16:52. The egress rule, demo key and one-off task family are in the cleanup list.
4. Vector count is stated as 0 at the last report, with both rerun failures and the immutable-manifest consequence. TODO kept.
5. T5e is rewritten from the redaction record.
6. The failed EMR attempt is no longer called "Experiment A"; the cost table now has separate rows.
7. INC-20261129 is linked from the final report, runbook and D14 (also threat model, architecture, demo script and service limits).
8. The six remaining TODO names are kept. Visibility statements are unchanged.
- The packaging defect and the unreachable loader are in failures, lessons, limitations and runbook 9.4/9.5.
- The final report and evaluation headers no longer say "no recorded review"; they cite your review report and say no re-review is recorded.

CHECKS: 443 relative links and anchors, 0 broken. No TODO outside the six remaining names, no "PENDING", no 12-digit ID. The only email is the existing README line. Part B regeneration to scratch at 17:00 was identical to derived/. No guard blocks, sbt, AWS or commit, and nothing written under the phase-evidence directory, experiments/ or docs/incidents/.

TODO(human), file:line now (the "Neptune load result" ones are gone):
- vector count: README.md:22, 443; reports/final-report.md:267, 470, 555; docs/runbook.md:44, 270; docs/demo-script.md:51; docs/architecture.md:121; docs/data-lineage.md:9, 203; docs/evaluation.md:1206
- smoke test output: README.md:359, 501; reports/final-report.md:394, 641; docs/demo-script.md:52; docs/runbook.md:293; docs/evaluation.md:1191, 1250 (the operator's FAIL summary is written next to them; only the raw output is missing)
- costs: reports/final-report.md:428, 431, 433-438, 443; docs/runbook.md:383; docs/evaluation.md:1065
- video link: reports/final-report.md:646; docs/demo-script.md:5; README.md:26, 413, 506
- final tag: reports/final-report.md:628, 665; README.md:26, 218, 415, 488
- cleanup inventory: README.md:434, 507; reports/final-report.md:622, 647; docs/runbook.md:397; docs/demo-script.md:55

FOR OTHER OWNERS:
- **incident-responder:** INC-20261129 used notes lines 1-22 only. It records the packaging root cause as "not established" and argues the services could not have started with an unreadable `lib/`. Line 23 says they did not start. The documents note this difference.
- **experiment-engineer:** the Part B summary.md, status files and later-operator-facts still say "Neptune result: TODO" and "whether revision 12 is serving: TODO". evaluation.md 10.0 says the later note lines supersede them. summary.md also carries `TODO(human)` strings outside my scope.

COULD NOT VERIFY:
- Every item 1-4 fact is operator-reported, with no loader job ID, status payload, task log or query output in the evidence.
- That the packaging problem explains both failures is the operator's statement; no image was inspected.
- The 502 cause. The runbook mentions revision 10's Bedrock calls only as an unverified possibility.
- "SMOKE FAIL (5 checks)": I report it as a failure and list only the checks the note names.
- The demo node query, abstaining query and explain call were not rehearsed, and the environment may have changed since 16:54.

NEXT GATE: your `sbt check`, re-review of the repairs and these updates, then the human gate.

---

## documentation-engineer, report 5 (502 cause, demo evidence)

STATUS: BLOCKED-ON (`sbt check` result not seen by me; remaining TODO(human) values open)
OWNER: documentation-engineer
WORK ORDER: 502 cause, neighbors defect, demo evidence, incident and summary follow-ups.

**NEW CONFLICT, check this before the demo.** In the demo evidence, the ranking query responses and `explain.json` carry `run:f6023de3...`, the old Phase 14 sample run. Only `graph-node.json` carries `run:2bc12c50...838e`. The operator note says the served run is 2bc, and `readyz.json` holds no run ID. So the query path on revision 10 appears to be configured for the sample run. That could explain the ranking abstention, but I did not verify it and the documents leave the cause as under investigation. They state the conflict (runbook section 2, final report 21 and appendix B, evaluation 10.4 and 10.6, data-lineage, demo script). The human should check `SCHOLARCHAIN_SVC_RUN_ID` on revision 10, and not say on camera that queries are served from run 2bc.

CHANGES:
1. **502 cause:** "not diagnosed" is replaced with the human-stated cause (runbook 9.6, README, final report, evaluation, architecture).
   - Confirmed in the repo: the names are `SCHOLARCHAIN_LLM_PROVIDER` and `SCHOLARCHAIN_EMBEDDING_PROVIDER`, and Terraform sets both.
   - The **current code has no default**: a missing provider is a configuration error. So "falls back to Bedrock" cannot describe the current code. It is consistent with the older build, since the infra README says earlier revisions call Bedrock and their roles lost Bedrock rights.
   - Not verified: the live task definitions, the revision 10 image code (older local build not in pushed history), and any task log.
2. **Neighbors defect:** added to runbook 9.7, api-reference, demo script, final report and README, keeping the builds separate. The current code reads the window from the query string and requires the same two parameters, so the 400 without them is expected there. The defect is the "Unknown arguments" 400 with them (operator-reported only). The current code has not been observed deployed.
3. **Demo evidence:** cited as operator demo evidence "to be copied into docs/agent-runs/phase-16-partB/", with no links to it.
   - Every smoke TODO is filled from `smoke-test.log`; runbook 8 holds the PASS/FAIL lines without line 2.
   - The demo script now uses only what the files show and drops neighbors. Rows 11, 14 and 15 have archived fallbacks.
   - No hostname, account ID or key was copied. I also left out the researcher's name and ORCID iD from `graph-node.json`.
4. evaluation 10.0 now says the Part B summary and status files are current through the 16:54 note, and that they predate the demo evidence. They still say no raw smoke output exists.

CHECKS: 453 relative links and anchors, 0 broken. No TODO outside the five allowed names and no "PENDING". No hostname, 12-digit ID or new email. The only pattern hit is an existing sentence in evaluation.md that names "AKIA/ASIA" as a scan pattern. No guard blocks, sbt, AWS or commit; nothing written under the phase-evidence directory, experiments/ or docs/incidents/.

TODO(human), file:line now:
- vector count: reports/final-report.md:267, 476, 569; README.md:22, 448; docs/runbook.md:45, 271; docs/data-lineage.md:9, 203; docs/evaluation.md:1211; docs/architecture.md:121; docs/demo-script.md:55
- costs: reports/final-report.md:432, 435, 437-442, 447; docs/runbook.md:430; docs/evaluation.md:1065
- video link: reports/final-report.md:663; README.md:26, 418, 514; docs/demo-script.md:5
- final tag: reports/final-report.md:645, 682; README.md:26, 218, 420, 496
- cleanup inventory: README.md:439, 515; reports/final-report.md:639, 664; docs/demo-script.md:59; docs/runbook.md:444

STILL OPEN:
- **INC-20261129 had not been updated at 17:04** (last written 16:56, lines 1-22, packaging root cause "NOT ESTABLISHED"). I therefore kept the two notes about that difference, in runbook 9.5 and final report section 21. Once it is updated, remove or adjust them. incident-responder should also see the run-ID conflict and the human-stated 502 cause.
- Copy the demo evidence into docs/agent-runs/phase-16-partB/ before commit, with line 2 of `smoke-test.log` redacted; the documents cite it there as "to be copied". Check the other files for identifiers too. `graph-node.json` contains a real researcher's name and ORCID iD.
- `evidence.json` (404 "no such route") does not record which request produced it, so I made no claim from it.
- None of the demo steps was rehearsed, and the environment may have changed since the files were saved.

NEXT GATE: your `sbt check`, re-review, then the human gate.

---

## documentation-engineer, report 6 (stale incident notes)

STATUS: BLOCKED-ON (unchanged: `sbt check` result not seen by me; remaining TODO(human) values open)
OWNER: documentation-engineer

- Removed both stale difference notes. Runbook 9.5 now says INC-20261129 records the same operator-stated packaging cause and that no image was inspected. Final report section 21 describes the incident's updated scope. A grep found no other such note.
- Links: 454 relative links and anchors, 0 broken. No TODO outside the five allowed names.
- No guard blocks; nothing written under the phase-evidence directory, experiments/ or docs/incidents/.

TODO lines that moved by a line or so:
- vector count: reports/final-report.md:568 (was 569)
- costs: docs/runbook.md:431 (was 430)
- video link: reports/final-report.md:662 (was 663)
- final tag: reports/final-report.md:644, 681 (were 645, 682)
- cleanup inventory: reports/final-report.md:638, 663 (were 639, 664); docs/runbook.md:445 (was 444)

All others are unchanged.

Still worth your attention: INC-20261129 does not mention the run-ID conflict in the demo evidence. Its author had not read that evidence. The saved query and explain responses carry the sample run `run:f6023de3...`, while the saved graph node carries `run:2bc12c50...`. Please route it to incident-responder and check `SCHOLARCHAIN_SVC_RUN_ID` on revision 10 before the demo.
