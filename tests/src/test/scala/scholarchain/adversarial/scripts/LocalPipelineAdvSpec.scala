package scholarchain.adversarial.scripts

import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import ShellKit.*

/** `run-bounded-pipeline.sh --local --input-root`: input checks, stage selection and the run
  * record, using the script's own functions with the sbt stages stubbed. The script is never
  * executed.
  */
class LocalPipelineAdvSpec extends AnyFunSuite:

  private val script = text("scripts/run-bounded-pipeline.sh")

  private def functions: String =
    Seq(
      heredocFunction(script, "write_run_record"),
      cut(script, "^local_done=true$"),
      function(script, "local_failed"),
      function(script, "check_input_root"),
      function(script, "single_er_run"),
      heredocFunction(script, "dblp_max_works"),
      function(script, "run_real_stages"),
      function(script, "run_local")
    ).mkString("", "\n", "\n")

  private def rawRoot(files: Seq[String]): Path =
    val root = scratch("raw")
    files.foreach(f => write(root.resolve(f), "x\n"))
    root

  private val Good = Seq(
    "dblp/snapshot=2026-11-01/dblp-2026-11-01.xml.gz",
    "dblp/snapshot=2026-11-01/dblp-2026-11-01.xml.gz.sha256",
    "dblp/snapshot=2026-11-01/dblp-2023-06-28.dtd",
    "openalex/snapshot=2026-10-14/openalex-works.jsonl",
    "openalex/snapshot=2026-11-20/openalex-works-api.jsonl",
    "orcid/snapshot=2026-11-20/record.xml",
    "crossref/snapshot=2026-11-20/works.jsonl"
  )

  // ------------------------------------------------------------------ input root

  private def check(root: Path, env: Map[String, String] = Map.empty): Result =
    bash(
      preamble + function(script, "check_input_root") +
        s"\nLOCAL_DTD=''\nINPUT_FILES_JSON='[]'\nINPUT_ROOT=${quote(root.toString)}\n" +
        "check_input_root\nprintf 'FILES=%s\\n' \"$INPUT_FILES_JSON\"\n" +
        "printf 'DTD=%s\\n' \"$LOCAL_DTD\"\n",
      env
    )

  private def refused(r: Result, needle: String): Unit =
    assert(r.exit == 1, r.all)
    assert(r.err.contains(needle), r.all)
    assert(!r.out.contains("FILES="), r.all)

  test("a raw root laid out like the raw zone is listed exactly, checksum files excluded") {
    val r = check(rawRoot(Good))
    assert(r.exit == 0, r.all)
    val json = r.out.linesIterator.find(_.startsWith("FILES=")).get.stripPrefix("FILES=")
    val listed = ujson.read(json).arr.map(_.str).toSet
    assert(listed == Good.filterNot(_.endsWith(".sha256")).toSet, listed)
    assert(r.out.contains("DTD="), r.all)
    assert(r.out.contains("dblp-2023-06-28.dtd"), r.all)
  }

  test("anything the driver would ignore or that is outside the layout is refused") {
    val cases = Seq(
      "README.txt" -> "not the raw layout",
      "dblp/dblp.dtd" -> "not the raw layout",
      "dblp/snapshot=latest/a.xml" -> "not the raw layout",
      "openalex/snapshot=2026-10-14/part/w.jsonl" -> "not the raw layout",
      "openalex/snapshot=2026-10-14/w w.jsonl" -> "not the raw layout",
      "semantic_scholar/snapshot=2026-10-14/w.jsonl" -> "not the raw layout",
      "openalex/snapshot=2026-10-14/w.JSONL" -> "silently ignore",
      "openalex/snapshot=2026-10-14/w.json" -> "silently ignore",
      "orcid/snapshot=2026-10-14/w.jsonl" -> "silently ignore",
      "dblp/snapshot=2026-11-01/second.xml" -> "found 2"
    )
    cases.foreach((extra, needle) => refused(check(rawRoot(Good :+ extra)), needle))
  }

  test("no DBLP XML, an empty root and a missing root are refused") {
    refused(check(rawRoot(Good.filterNot(_.endsWith(".xml.gz")))), "found 0")
    refused(check(scratch("raw")), "holds no file")
    refused(check(scratch("raw").resolve("absent")), "not a directory")
  }

  test("symbolic links and shell-hostile root paths are refused") {
    val root = rawRoot(Good)
    val target = write(scratch("elsewhere").resolve("w.jsonl"), "x\n")
    Files.createSymbolicLink(root.resolve("openalex/snapshot=2026-10-14/linked.jsonl"), target)
    refused(check(root), "symbolic links")
    val spaced = scratch("raw").resolve("has space")
    Good.foreach(f => write(spaced.resolve(f), "x\n"))
    refused(check(spaced), "may contain only")
  }

  test("the DTD must be unique under dblp unless it is configured") {
    val noDtd = rawRoot(Good.filterNot(_.endsWith(".dtd")))
    refused(check(noDtd), "expected one *.dtd")
    val configured = check(noDtd, Map("SCHOLARCHAIN_HADOOP_DBLP_DTD_PATH" -> "/x/y.dtd"))
    assert(configured.exit == 0 && configured.out.contains("DTD=/x/y.dtd"), configured.all)
    refused(check(rawRoot(Good :+ "dblp/snapshot=2023-01-01/other.dtd")), "found 2")
  }

  // ------------------------------------------------------------------ the whole local run

  final private case class Run(result: Result, work: Path, name: String):
    def record: ujson.Value = ujson.read(read(work.resolve(s"build/pipeline-run-$name.json")))
    def stages: Vector[String] =
      val log = work.resolve("stages.log")
      if Files.exists(log) then read(log).linesIterator.toVector else Vector.empty

  private def localRun(
      stages: String,
      env: Map[String, String] = Map.empty,
      matchDecisions: Option[String] = None,
      failStage: Option[String] = None,
      erRuns: Int = 1,
      work: Path = scratch("repo")
  ): Run =
    val name = "adv-run"
    val raw = rawRoot(Good)
    write(work.resolve("datasets/dataset-manifest.yaml"), text("datasets/dataset-manifest.yaml"))
    val out = s"target/pipeline-local/$name"
    val makeRuns = (1 to erRuns).map(i => s"\"$$1/er/run_id=$i\"").mkString(" ")
    val stubs =
      s"""SC_REPO_ROOT=${quote(work.toString)}
         |SC_BUILD_DIR="$$SC_REPO_ROOT/build"
         |require_cmd() { :; }
         |head_sha() { echo abc1234; }
         |sbt_forked() {
         |  printf '%s\\n' "$$1" >>"$$SC_REPO_ROOT/stages.log"
         |  [[ "$$1" != "$${FAIL_STAGE:-none}" ]] || return 7
         |}
         |run_er_stage() {
         |  echo er >>"$$SC_REPO_ROOT/stages.log"
         |  [[ "$${FAIL_STAGE:-none}" != er ]] || return 7
         |  ${if erRuns == 0 then ":" else "mkdir -p " + makeRuns.replace("$1", "$SC_REPO_ROOT/$1")}
         |}
         |run_real_spark() {
         |  printf 'spark %s\\n' "$$3" >>"$$SC_REPO_ROOT/stages.log"
         |  [[ "$${FAIL_STAGE:-none}" != spark ]] || return 7
         |}
         |""".stripMargin
    val globals =
      s"""MODE=local
         |INPUT_ROOT=${quote(raw.toString)}
         |INPUT_FILES_JSON='[]'
         |LOCAL_DTD=''
         |HEAP=4g
         |STAGE_TIMEOUT=60
         |RUN_NAME=$name
         |STAGES=${quote(stages)}
         |MATCH_DECISIONS=${quote(matchDecisions.getOrElse(""))}
         |SC_REGION=''
         |""".stripMargin
    Files.createDirectories(work.resolve(out))
    val result = bash(
      preamble + functions + stubs + globals + "cd \"$SC_REPO_ROOT\"\nrun_local\n",
      env ++ failStage.map("FAIL_STAGE" -> _)
    )
    Run(result, work, name)

  test("stage order: hadoop, then entity resolution automatically before spark") {
    val r = localRun("hadoop,spark")
    assert(r.result.exit == 0, r.result.all)
    assert(r.stages.map(_.takeWhile(_ != ' ')) == Vector("hadoop", "er", "spark"), r.stages)
    assert(r.stages.last.endsWith("er/run_id=1"), r.stages)
  }

  test("given match decisions, entity resolution does not run") {
    val decisions = scratch("er-run")
    Files.createDirectories(decisions.resolve("decisions"))
    val r = localRun("spark", matchDecisions = Some(decisions.toString))
    assert(r.result.exit == 0, r.result.all)
    assert(r.stages == Vector(s"spark ${decisions.toRealPath()}"), r.stages)
  }

  test("a decisions directory without decisions/, or several ER runs, stop before spark") {
    val bad = localRun("hadoop,spark", matchDecisions = Some(scratch("er-run").toString))
    assert(bad.result.exit == 1, bad.result.all)
    assert(bad.stages.isEmpty, bad.stages)
    assert(bad.record("status").str == "FAILED")
    val two = localRun("hadoop,spark", erRuns = 2)
    assert(two.result.exit != 0, two.result.all)
    assert(!two.stages.exists(_.startsWith("spark")), two.stages)
    assert(two.record("status").str == "FAILED")
    val none = localRun("spark", erRuns = 0)
    assert(none.result.exit != 0, none.result.all)
    assert(!none.stages.exists(_.startsWith("spark")), none.stages)
  }

  test("a failing stage stops later stages and leaves a FAILED record") {
    for (failed, ran) <- Seq(
        "hadoop" -> Vector("hadoop"),
        "er" -> Vector("hadoop", "er"),
        "spark" -> Vector("hadoop", "er", "spark")
      )
    do
      val r = localRun("hadoop,spark", failStage = Some(failed))
      assert(r.result.exit != 0, s"$failed: ${r.result.all}")
      assert(r.stages.map(_.takeWhile(_ != ' ')) == ran, s"$failed: ${r.stages}")
      assert(r.record("status").str == "FAILED", failed)
      assert(r.record("configuration")("exitCode").num != 0, failed)
  }

  test("the success record names the inputs, their snapshot labels and the cap passed to hadoop") {
    val r = localRun("hadoop", env = Map("DBLP_SUBSET_MAX_WORKS" -> "30000"))
    assert(r.result.exit == 0, r.result.all)
    val rec = r.record
    assert(rec("status").str == "SUCCEEDED" && rec("commitSha").str == "abc1234")
    assert(rec("configuration")("dblpMaxWorks").str == "30000")
    assert(
      rec("configuration")("inputFiles").arr.map(_.str).toSet ==
        Good.filterNot(_.endsWith(".sha256")).toSet
    )
    assert(rec("datasetSnapshots")("openalex")("date").str == "2026-10-14, 2026-11-20")
    assert(rec("datasetSnapshots")("dblp")("date").str == "2026-11-01")
  }

  test("a reused Hadoop output never takes its cap from the current environment") {
    val work = scratch("repo")
    write(
      work.resolve(
        "target/pipeline-local/adv-run/hadoop/scholarchain/run_manifest/snapshot=s/run_id=a/run-manifest.json"
      ),
      """{"parameters":{"datasets.dblpSubset.maxWorks":"30000"}}"""
    )
    val r = localRun("er,spark", env = Map("DBLP_SUBSET_MAX_WORKS" -> "100000"), work = work)
    assert(r.result.exit == 0, r.result.all)
    assert(r.record("configuration")("dblpMaxWorks").str == "30000")
    assert(localRun("er,spark").record("configuration")("dblpMaxWorks").str == "unknown")
  }

  test("a run that used external match decisions records which ones (provenance)") {
    val decisions = scratch("external-er").resolve("run_id=feedface")
    Files.createDirectories(decisions.resolve("decisions"))
    val r = localRun("spark", matchDecisions = Some(decisions.toString))
    assert(r.result.exit == 0, r.result.all)
    val record = ujson.write(r.record)
    assert(
      record.contains("run_id=feedface"),
      "the Spark stage consumed --match-decisions, but the run record never names it; it records " +
        s"configuration=${r.record("configuration")} outputs=${r.record("outputs")}"
    )
  }
