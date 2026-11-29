"""Dataset snapshots in the pipeline run record (the bounded-pipeline script in scripts/).

The live script is never executed: only the Python record writer embedded in its
write_run_record function is extracted and run, against the committed manifest.
"""

import json
import os
import re
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SCRIPT = os.path.join(ROOT, "scripts", "run-bounded-pipeline.sh")
MANIFEST = os.path.join(ROOT, "datasets", "dataset-manifest.yaml")


def read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


class RunRecordSnapshots(unittest.TestCase):
    def setUp(self):
        found = re.search(r"^write_run_record\(\) \{\n.*?(^  python3 [^\n]*)<<'PY'\n(.*?)^PY$",
                          read(SCRIPT), re.S | re.M)
        self.assertIsNotNone(found, "write_run_record heredoc not found")
        self.invocation, self.writer = found.group(1), found.group(2)
        self.manifest = yaml.safe_load(read(MANIFEST))

    def record(self, mode, input_root="", input_files=()):
        with tempfile.TemporaryDirectory() as tmp:
            out = os.path.join(tmp, "record.json")
            argv = [MANIFEST, out, "n", mode, "abc1234", "t0", "t1", "SUCCEEDED", "hadoop",
                    "{}", "{}", "{}", "", input_root, json.dumps(list(input_files))]
            subprocess.run([sys.executable, "-I", "-"] + argv, input=self.writer, text=True,
                           check=True, timeout=60)
            return json.loads(read(out))["datasetSnapshots"]

    def test_the_shell_passes_the_input_root_and_files(self):
        self.assertIn('"$@" "$INPUT_ROOT" "${INPUT_FILES_JSON:-[]}"', self.invocation)

    def test_cloud_run_reports_the_staged_snapshots_not_the_full_corpus_ones(self):
        snapshots = self.record("cloud")
        self.assertTrue(snapshots["orcid"]["date"])
        self.assertNotIn("2026-10-13", snapshots["orcid"]["date"])
        self.assertNotIn("2026-10-13", [s["snapshot"] for s in snapshots["orcid"]["snapshots"]])
        for name in self.manifest["selected_datasets"]:
            declared = self.manifest["datasets"][name]["real_data_run_snapshots"]
            self.assertEqual(snapshots[name]["snapshots"], declared, name)
            self.assertEqual(snapshots[name]["date"],
                             ", ".join(s["snapshot"] for s in declared), name)
            self.assertIn("not proof", snapshots[name]["basis"], name)
            self.assertEqual(snapshots[name]["sourceSnapshot"]["date"],
                             self.manifest["datasets"][name]["snapshot"]["date"], name)

    def test_local_input_root_run_reports_the_files_read(self):
        snapshots = self.record("local", "/raw", [
            "dblp/snapshot=2001-02-03/a.xml", "openalex/snapshot=2002-01-01/w.jsonl",
            "openalex/snapshot=2003-01-01/x.jsonl"])
        self.assertEqual(snapshots["dblp"]["snapshots"],
                         [{"snapshot": "2001-02-03", "files": ["a.xml"]}])
        self.assertEqual(snapshots["openalex"]["date"], "2002-01-01, 2003-01-01")
        self.assertIsNone(snapshots["orcid"]["date"])
        self.assertEqual(snapshots["orcid"]["snapshots"], [])

    def test_local_sample_run_claims_no_snapshot_label(self):
        for name, snapshot in self.record("local").items():
            self.assertIsNone(snapshot["date"], name)
            self.assertEqual(snapshot["snapshots"], [], name)
            self.assertIn("datasets/samples", snapshot["basis"], name)


if __name__ == "__main__":
    unittest.main()
