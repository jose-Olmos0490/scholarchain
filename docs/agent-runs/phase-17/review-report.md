# Phase 17: code review report

Assembled by the orchestrator; verbatim.

---

## code-reviewer

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 17 documentation diff against 83eadcc, one read-only pass, claims checked against evidence (deadline 17:45 CST)
VERDICT: REQUEST_CHANGES
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: none (read-only tools only)

All paths are under /home/olmos/scholarchain-docs.

FINDINGS (0 critical, 5 major)

| # | Severity | File:line | Concrete failure input | Expected impact | Owning agent |
|---|---|---|---|---|---|
| M1 | major | docs/runbook.md:301-312 (section 11) | Cleanup order is: step 3 dry run (saves the destroy plan), step 4 apply `protect_stateful=false`, step 6 confirmed run. scripts/cleanup.sh:46-50 and :157-163, :219-220 execute only that saved plan and never re-plan. infra/terraform/README.md:442-447 and README.md:423 require the `protect_stateful=false` apply first. | Following the runbook, the saved plan predates a state change and still reflects deletion protection, so Terraform should reject it as stale (from Terraform behavior, not run). It fails safe, but cleanup does not work as written. Fix: apply `protect_stateful=false` and empty buckets, then dry run, then confirmed run. | documentation-engineer |
| M2 | major | docs/runbook.md:113-122; reports/final-report.md:519-520 | The documented way to reproduce the 30,000-work run is `run-bounded-pipeline.sh --local --input-root <dir>` "with a 5 GiB heap". Neither document, nor README.md, gives `DBLP_SUBSET_MAX_WORKS=30000` or the `--heap 5g` flag. modules/core/src/main/resources/scholarchain/conf/dev.conf:28 has `maxWorks = 100000`; the script's default heap is 4g (scripts/run-bounded-pipeline.sh:28-29, :148). | A reader runs at 100,000 works, where ER has no successful run (the runbook says so itself). The recorded run cannot be reproduced from the instructions. Also, Hadoop actually ran with 4g (phase-16c/agent-report.md, hadoop-engineer "Settings that succeeded"); 5g was for ER and Spark. | documentation-engineer |
| M3 | major | reports/final-report.md:13; docs/runbook.md:11; docs/service-limits.md:140-142; docs/architecture.md:121 | These cite docs/agent-runs/phase-16-partB/human-notes.md as the source of operator-reported facts. The file in this tree ends at line 10. It has no spend limit, 50 USD, 16:10 recovery, Voyage 429, killed loader, 16:15 Neptune load or move to revision 12. Line 10 still says Neptune STOPPED and services on :10. Those facts are only in /home/olmos/sc-human-notes.md:11-14 (outside the repository) and experiments/evaluation/later-operator-facts/partB-83eadcc-20261129T215651Z.json, which only evaluation.md cites. | Key statuses do not trace to the cited evidence. Fix: the human appends lines 11-14 to human-notes.md before the commit (lines 15-18 are duplicates), or the documents also cite the later-operator-facts file. | human (append) or documentation-engineer (re-cite) |
| M4 | major | reports/final-report.md:71 and :79-83 (also README.md "Enrichment from committed samples only") | ORCID is described as "one committed public record", and the three-dataset requirement as "met only nominally: they are processed". datasets/dataset-manifest.yaml:741 and :748 say the only ORCID record is of a fictitious person (Josiah Carberry) and gives "no meaningful ORCID identity evidence for real researchers". The 4 "ORCID outcomes" are identifier matches from DBLP, OpenAlex and Crossref mentions, not links to the ORCID dataset. | Overstates real-data linkage on a minimum acceptance criterion ("three additional real datasets are linked"). The report must say the ORCID input is a fictitious demonstration record that linked nothing, and that the requirement is arguably not met. | documentation-engineer |
| M5 | major | reports/final-report.md:445-458 (deviations), :529 (D01), :559-560 and :611 (release manifest); README.md:469 | docs/agent-runs/redaction-20261126/human-gate.md records a history rewrite, calls it a deviation from the spec, and states "the repository is public". No document in scope mentions either. sha-map.csv shows the manifest's commits were rewritten (6ce56c9 to ff21ab1, 3c3e1a1 to 8d94ad1, 1b0e893 to 5114570), so they will not resolve in current history. The table also drops two recorded deviations that the old README listed: the Free to Paid plan upgrade (phase-14/human-gate.md:11) and the 48-hour window extension (phase-16/human-gate.md:4). | Incomplete deviation list and a release manifest whose commits cannot be checked out. D01 calls the repository private against the latest record found. Fix: add the deviations, give the new hashes (keep the old ones as image tags and run names), and state visibility accurately. | documentation-engineer; human to confirm visibility |

MINOR AND NIT (recorded residual risks, one line each)

| # | Severity | File:line | Issue | Owner |
|---|---|---|---|---|
| m1 | minor | docs/evaluation.md:1277-1278 | The wrapper run is attributed to "the orchestrator"; per the human, experiment-engineer ran it. | documentation-engineer |
| m2 | minor | reports/final-report.md:401 | "Experiment A (failed EMR attempt)" contradicts "A not run" (:337-ish, section 17); the failed cluster came from the Terraform apply, not experiment A. | documentation-engineer |
| m3 | minor | docs/evaluation.md section 10.1 and 10.4; reports/final-report.md sections 17-18 | "reason to be confirmed" is an open placeholder outside the allowed TODO(human) set, so several NOT RUN rows (LLM adjudication, D, E, pipeline replay) have no supported reason. | documentation-engineer / human |
| m4 | minor | docs/threat-model.md:77 | T5e still says the account ID is in earlier tracked files; the 2026-11-26 redaction gate records 0 matches across all commits. | documentation-engineer |
| m5 | minor | docs/runbook.md:67 | `scripts/smoke-test.sh --env dev` alone lacks the required token and researcher ID variables and defaults to https, unlike the HTTP dev ALB (section 8 is fuller). | documentation-engineer |
| m6 | nit | reports/final-report.md section 6 "Missing records" | Does not mention that phase 16 Part B has no prompt, agent report or human gate in this tree. | documentation-engineer |

CHECKS THAT PASSED
- Graph, ER, Hadoop counter, Neptune CSV and DynamoDB figures match the raw and derived files. 2,130,254 is correctly described as listed rows, not rows loaded.
- The DynamoDB "no completion line" wording matches LoadRunner.scala and the log.
- The 2,634 test total equals the sum of the eight recorded totals.
- Image digests, plan SHA-256 and revisions match the deploy and plan records.
- No in-scope document claims 83eadcc is serving.
- Experiment statuses match the manifests.
- The final report has all 25 spec sections in order, and D01-D20 are listed.
- LoadMain usage and exit codes, IngestMain usage, and the rollback, smoke-test and cleanup flag names match the code.
- TODO markers in the nine files are only TODO(human) items from the allowed list (see m3 for the other placeholders).
- A pattern search of the diff for email addresses, 12-digit IDs, ALB hostnames and key formats found nothing.

TEST RESULTS: not run by reviewer
VALIDATION RESULTS: findings verified against files: M1 yes (stale-plan rejection is inferred from Terraform behavior, not executed); M2 yes; M3 yes; M4 yes; M5 yes (current GitHub visibility not checked); m1 yes for the text, the actor rests on the work order; m2-m6 yes (m6 from the file listing).
ASSUMPTIONS: The README and evaluation "replayed 2026-11-29" rows are the documentation agent's own report; I could not verify them. I did not recompute the SHA-256 values in appendix B, and did not check the Spark test counts (69 and 44). I read no tfstate, real tfvars or .env file.
RISKS: This was a single time-boxed pass, and anchors and links were only spot-checked. The aws-api MCP server announces end of development (unused here): https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md
MANUAL ACTION REQUIRED: Append the newer operator lines to human-notes.md (M3). Check the GitHub repository visibility now, since the spec requires it to be private unless the instructor authorizes publication (M5).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: documentation-engineer repairs M1-M5 (M3 may be closed by the human), then re-review.
