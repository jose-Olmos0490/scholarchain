"""Dataset snapshots, the DBLP work cap and input/output provenance in the pipeline run record
(the bounded-pipeline script in scripts/).

The live script is never executed: only the Python record writer embedded in its
write_run_record function (run against the committed manifest), its dblp_max_works function
(run against temporary run manifests) and its local-run functions (every stage replaced by a
stub, in a temporary directory) are extracted and run.
"""

import json
import os
import re
import shutil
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


class RecordedWorkCap(unittest.TestCase):
    """configuration.dblpMaxWorks of a --local --input-root run record."""

    def setUp(self):
        self.script = read(SCRIPT)

    def cap(self, stages, manifests, setting=None):
        found = re.search(r"^dblp_max_works\(\) \{\n.*?^PY\n\}$", self.script, re.S | re.M)
        self.assertIsNotNone(found, "dblp_max_works function not found")
        with tempfile.TemporaryDirectory() as root:
            for index, text in enumerate(manifests):
                run = os.path.join(root, "scholarchain", "run_manifest", "snapshot=2001-01-01",
                                   "run_id=%d" % index)
                os.makedirs(run)
                with open(os.path.join(run, "run-manifest.json"), "w", encoding="utf-8") as handle:
                    handle.write(text)
            env = {"PATH": os.environ["PATH"], "STAGES": stages}
            if setting is not None:
                env["DBLP_SUBSET_MAX_WORKS"] = setting
            code = "set -euo pipefail\n" + found.group(0) + '\ndblp_max_works "$1"\n'
            return subprocess.run(["bash", "-c", code, "bash", root], env=env, text=True,
                                  capture_output=True, check=True, timeout=60).stdout

    @staticmethod
    def manifest(value):
        return json.dumps({"parameters": {"datasets.dblpSubset.maxWorks": value}})

    def test_the_record_uses_the_function(self):
        self.assertIn('max_works="$(dblp_max_works "$SC_REPO_ROOT/$out/hadoop")"', self.script)
        self.assertIn(r'\"dblpMaxWorks\": \"$max_works\"', self.script)

    def test_reused_hadoop_output_reports_its_own_cap(self):
        self.assertEqual(self.cap("er,spark", [self.manifest("30000")]), "30000")
        # the current setting did not build the reused output
        self.assertEqual(self.cap("spark", [self.manifest("30000")], "100000"), "30000")

    def test_reused_hadoop_output_without_one_clear_cap_is_unknown(self):
        for manifests in ([], ["not json"], ['{"parameters": {}}'], [self.manifest('1"x')],
                          [self.manifest("30000"), self.manifest("100000")]):
            self.assertEqual(self.cap("er,spark", manifests), "unknown", manifests)

    def test_a_run_with_the_hadoop_stage_reports_the_setting_passed_to_it(self):
        old = [self.manifest("100000")]
        self.assertEqual(self.cap("hadoop,spark", old, "30000"), "30000")
        self.assertEqual(self.cap("hadoop", old), "dev.conf")


class RecordedProvenance(unittest.TestCase):
    """What a local run record says was consumed and produced."""

    STUBS = """
require_cmd() { :; }
head_sha() { echo abc1234; }
check_input_root() { :; }
sbt_forked() { [[ "$1" != "$FAIL_STAGE" ]] || return 7; }
run_er_stage() { [[ "$FAIL_STAGE" != er ]] || return 7; mkdir -p "$SC_REPO_ROOT/$1/er/run_id=own"; }
run_real_spark() { [[ "$FAIL_STAGE" != spark ]] || return 7; }
"""

    def setUp(self):
        self.script = read(SCRIPT)

    def cut(self, pattern):
        found = re.search(pattern, self.script, re.S | re.M)
        self.assertIsNotNone(found, pattern)
        return found.group(0)

    def run_local(self, stages, decisions="", input_root=True, fail="none"):
        functions = [self.cut(r"^write_run_record\(\) \{\n.*?^PY\n\}$"), "local_done=true",
                     self.cut(r"^dblp_max_works\(\) \{\n.*?^PY\n\}$")]
        functions += [self.cut(r"^%s\(\) \{\n.*?^\}$" % name)
                      for name in ("local_failed", "single_er_run", "run_real_stages", "run_local")]
        with tempfile.TemporaryDirectory() as root:
            root = os.path.realpath(root)
            os.makedirs(os.path.join(root, "datasets"))
            shutil.copy(MANIFEST, os.path.join(root, "datasets"))
            # read by the sample run's Spark stage
            os.makedirs(os.path.join(root, "modules", "spark", "config"))
            open(os.path.join(root, "modules", "spark", "config", "local-run.properties"), "w").close()
            if decisions:
                decisions = os.path.join(root, decisions)
                os.makedirs(os.path.join(decisions, "decisions"))
            code = "\n".join(
                ["set -euo pipefail", "IFS=$'\\n\\t'", 'source "$1"'] + functions + [self.STUBS]
                + ['SC_REPO_ROOT="$2"', 'SC_BUILD_DIR="$2/build"', "run_local"])
            env = {"PATH": os.environ["PATH"], "FAIL_STAGE": fail, "STAGES": stages,
                   "MATCH_DECISIONS": decisions, "INPUT_ROOT": "/raw" if input_root else "",
                   "INPUT_FILES_JSON": "[]", "RUN_NAME": "n", "HEAP": "4g", "LOCAL_DTD": "/raw/d",
                   "STAGE_TIMEOUT": "60", "SC_REGION": ""}
            done = subprocess.run(
                ["bash", "-c", code, "bash", os.path.join(ROOT, "scripts", "lib", "common.sh"), root],
                env=env, text=True, capture_output=True, timeout=60, check=False)
            self.assertEqual(done.returncode == 0, fail == "none", done.stderr)
            record = json.loads(read(os.path.join(root, "build", "pipeline-run-n.json")))
        out = os.path.join(root, "target", "pipeline-local", "n")
        return record, decisions, out

    def test_external_decisions_are_named_and_no_er_output_is_claimed(self):
        record, decisions, out = self.run_local("spark", 'ext "q"/run_id=feedface')
        config = record["configuration"]
        self.assertEqual(config["matchDecisions"], decisions)
        self.assertEqual(config["matchDecisionsSource"], "--match-decisions")
        self.assertEqual(config["erAdjudicator"], "not run")
        self.assertEqual(config["reusedHadoopOutput"], out + "/hadoop")
        self.assertEqual(record["outputs"], {"spark": out + "/spark"})

    def test_a_full_run_names_its_own_decisions_and_all_outputs(self):
        record, _, out = self.run_local("hadoop,spark")
        config = record["configuration"]
        self.assertTrue(config["matchDecisions"].endswith("/n/er/run_id=own"), config)
        self.assertEqual(config["matchDecisionsSource"], "er stage of this run")
        self.assertEqual(config["erAdjudicator"], "off")
        self.assertIsNone(config["reusedHadoopOutput"])
        self.assertEqual(record["outputs"],
                         {name: out + "/" + name for name in ("hadoop", "er", "spark")})

    def test_er_with_external_decisions_for_spark_reports_both(self):
        record, decisions, _ = self.run_local("er,spark", "run_id=feedface")
        self.assertEqual(record["configuration"]["matchDecisions"], decisions)
        self.assertEqual(record["configuration"]["erAdjudicator"], "off")
        self.assertEqual(sorted(record["outputs"]), ["er", "spark"])

    def test_decisions_not_consumed_without_the_spark_stage(self):
        record, _, _ = self.run_local("hadoop", "run_id=feedface")
        self.assertIsNone(record["configuration"]["matchDecisions"])
        self.assertIsNone(record["configuration"]["matchDecisionsSource"])
        self.assertEqual(record["configuration"]["erAdjudicator"], "not run")
        self.assertEqual(sorted(record["outputs"]), ["hadoop"])

    def test_a_failed_spark_run_still_names_the_decisions(self):
        record, decisions, _ = self.run_local("spark", "run_id=feedface", fail="spark")
        self.assertEqual(record["status"], "FAILED")
        self.assertEqual(record["configuration"]["requestedMatchDecisions"], decisions)
        self.assertEqual(record["configuration"]["matchDecisions"], decisions)
        self.assertEqual(record["outputs"], {})

    def test_a_sample_run_without_hadoop_claims_no_hadoop_output(self):
        record, _, _ = self.run_local("spark", input_root=False)
        self.assertEqual(record["outputs"], {})


class CloudHadoopStep(unittest.TestCase):
    """The generated hadoopStepArgs, executed as EMR would with stub aws and hadoop commands."""

    STUBS = {
        "aws": '#!/bin/sh\nprintf "%s\\n" "$@" >"$LOG/aws"\n[ "$AWS_RC" = 0 ] || exit "$AWS_RC"\n: >"$4"\n',
        "hadoop": '#!/bin/sh\nprintf "%s\\n" "$@" >"$LOG/hadoop"\n'
                  '[ -f "$2" ] || exit 99\nexit "$HADOOP_RC"\n',
    }

    def step_args(self, artifacts="art"):
        found = re.search(r'^  python3 -I - "\$input" [^\n]*\\\n[^\n]*<<\'PY\'\n(.*?)^PY$',
                          read(SCRIPT), re.S | re.M)
        self.assertIsNotNone(found, "execution input heredoc not found")
        with tempfile.TemporaryDirectory() as tmp:
            out = os.path.join(tmp, "input.json")
            argv = [out, artifacts, "jobs/abc1234", "h.jar", "s.jar", "raw", "curated",
                    "abc1234", "hadoop"]
            subprocess.run([sys.executable, "-I", "-"] + argv, input=found.group(1), text=True,
                           check=True, timeout=60)
            return json.loads(read(out))["hadoopStepArgs"]

    def execute(self, args, hadoop_rc=0, aws_rc=0):
        """Returns the exit status, each stub's arguments and what is left in TMPDIR."""
        with tempfile.TemporaryDirectory() as root:
            bin_dir, log, tmp = (os.path.join(root, name) for name in ("bin", "log", "tmp"))
            for path in (bin_dir, log, tmp):
                os.mkdir(path)
            for name, body in self.STUBS.items():
                with open(os.path.join(bin_dir, name), "w", encoding="utf-8") as handle:
                    handle.write(body)
                os.chmod(os.path.join(bin_dir, name), 0o755)
            env = {"PATH": bin_dir + os.pathsep + os.environ["PATH"], "LOG": log, "TMPDIR": tmp,
                   "HADOOP_RC": str(hadoop_rc), "AWS_RC": str(aws_rc)}
            done = subprocess.run(args, env=env, cwd=root, timeout=60, check=False)
            calls = {name: read(os.path.join(log, name)).splitlines() for name in os.listdir(log)}
            return done.returncode, calls, os.listdir(tmp)

    def test_the_jar_is_copied_locally_and_run_without_a_class_name(self):
        code, calls, leftovers = self.execute(self.step_args())
        self.assertEqual(code, 0)
        local_jar = calls["aws"][3]
        self.assertEqual(calls["aws"][:3], ["s3", "cp", "s3://art/jobs/abc1234/h.jar"])
        self.assertTrue(os.path.isabs(local_jar), local_jar)
        self.assertEqual(calls["hadoop"], [
            "jar", local_jar, "--input-root", "s3://raw/",
            "--output-root", "s3://curated/hadoop/abc1234/", "--code-version", "abc1234"])
        self.assertEqual(leftovers, [], "the temporary jar directory is removed")

    def test_the_step_exits_with_the_status_of_hadoop(self):
        self.assertEqual(self.execute(self.step_args(), hadoop_rc=7)[0], 7)

    def test_a_failed_copy_stops_before_hadoop(self):
        code, calls, _ = self.execute(self.step_args(), aws_rc=5)
        self.assertEqual(code, 5)
        self.assertNotIn("hadoop", calls)

    def test_values_are_arguments_and_never_part_of_the_shell_text(self):
        hostile = "a$(exit 3);b"
        plain, args = self.step_args(), self.step_args(hostile)
        self.assertEqual(args[:2], ["bash", "-c"])
        self.assertEqual(args[2], plain[2])
        _, calls, _ = self.execute(args)
        self.assertEqual(calls["aws"][2], "s3://%s/jobs/abc1234/h.jar" % hostile)


if __name__ == "__main__":
    unittest.main()
