import hashlib
import os
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
EXPERIMENTS_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(EXPERIMENTS_DIR, "evaluation", "bin"))

import build_part_b  # noqa: E402


class PartBTest(unittest.TestCase):
    def test_load_log_keeps_only_completion_lines(self):
        log = ("[info] running LoadMain --targets dynamo,s3 --work-dir /x\n== step dynamo\n"
               "   coauthored_with              rows=  449204 files=192\n"
               "   researcher rows=3 created=5 unchanged=0 rejected=1\n")
        self.assertEqual(build_part_b.parse_load_log(log), ("dynamo,s3", [("dynamo", "researcher", 3, 5, 0, 1)]))

    def test_neptune_totals_exclude_metric_tables(self):
        tables = {"researcher": 1, "work": 2, "venue": 3, "topic": 4, "institution": 5, "authored": 10,
                  "has_topic": 0, "coauthored_with": 20, "components": 999}
        self.assertEqual(build_part_b.neptune_totals(tables), (15, 30))

    def test_every_experiment_is_listed_and_only_c_ran(self):
        status = {row[0]: row[2] for row in build_part_b.EXPERIMENTS}
        self.assertEqual(sorted(status), ["A", "B", "C", "C2", "D", "E", "F"])
        self.assertEqual([k for k, v in status.items() if v != "NOT RUN"], ["C"])

    def test_every_not_run_item_has_an_allowed_reason_category(self):
        for row in build_part_b.STATUS + build_part_b.EXPERIMENTS:
            self.assertEqual(len(row), 5, row)
            if row[2] == "NOT RUN":
                self.assertTrue(set(row[3].split("; ")) <= set(build_part_b.REASONS), row)
                self.assertTrue(row[4], row)

    def test_manual_queries_do_not_turn_evaluations_into_runs(self):
        rows = [r for r in build_part_b.STATUS
                if r[0] in ("3 retrieval", "4 answer quality") or "throughput" in r[1] or r[1] == "recovery time"]
        self.assertEqual([r[2] for r in rows], ["NOT RUN"] * 5)
        for row in build_part_b.STATUS + build_part_b.EXPERIMENTS:
            self.assertNotIn("not ready", row[4])

    def test_dynamo_manifest_total_is_split_and_not_taken_as_loaded(self):
        log = ("running LoadMain --targets dynamo\n== step dynamo\n"
               "   researcher rows=3 created=5 unchanged=0 rejected=0\n"
               "   skipped coreness: not a graph read model table; another loader owns it\n"
               "   skipped researcher_collaboration: not a graph read model table; another loader owns it\n")
        manifest = {"researcher": 3, "coreness": 7, "researcher_collaboration": 11}
        self.assertEqual(build_part_b.dynamo_breakdown(log, manifest), (21, 3, 7, 11))

    def test_operator_log_may_grow_but_other_evidence_stays_pinned(self):
        with tempfile.TemporaryDirectory() as directory:
            raw, repo = os.path.join(directory, "raw"), os.path.join(directory, "repo")
            log, pinned = build_part_b.OPERATOR_LOG, build_part_b.EV + "pinned.json"

            def write(path, content):
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with open(path, "wb") as handle:
                    handle.write(content)

            def digest(content):
                return hashlib.sha256(content).hexdigest()

            def captured(name):
                out = os.path.join(directory, name)
                build_part_b.operator_log(out, raw, repo)
                with open(os.path.join(out, "provenance", "operator-log.csv")) as handle:
                    return handle.read()

            write(os.path.join(repo, log), b"one\n")
            write(os.path.join(repo, pinned), b"{}\n")
            sums = ("%s  %s\n%s  %s\n" % (digest(b"one\n"), log, digest(b"{}\n"), pinned)).encode()
            write(os.path.join(raw, "EVIDENCE_SHA256SUMS"), sums)
            write(os.path.join(raw, "SHA256SUMS"), ("%s  EVIDENCE_SHA256SUMS\n" % digest(sums)).encode())

            self.assertEqual(build_part_b.verify(raw, repo), (1, 1))
            self.assertIn(digest(b"one\n") + ",1,", captured("before"))
            write(os.path.join(repo, log), b"one\ntwo\n")
            self.assertEqual(build_part_b.verify(raw, repo), (1, 1))
            self.assertIn(digest(b"one\ntwo\n") + ",2,", captured("after"))
            write(os.path.join(repo, pinned), b"[]\n")
            with self.assertRaises(SystemExit):
                build_part_b.verify(raw, repo)


if __name__ == "__main__":
    unittest.main()
