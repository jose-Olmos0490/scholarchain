package scholarchain.adversarial.scripts

import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.config.*
import scholarchain.spark.SparkAnalyticsSettings
import ShellKit.*

/** Two inputs of the real-data run: the commented `pipeline_environment` block of the tfvars
  * example against the loaders the EMR jobs use, and the dataset manifest validator against
  * tampered run-snapshot blocks.
  */
class RealDataInputsAdvSpec extends AnyFunSuite:

  private val pipelineEnvironment: Map[String, String] =
    val block = cut(
      text("infra/terraform/environments/dev/terraform.tfvars.example"),
      "^# pipeline_environment = \\{\\n.*?^# \\}"
    )
    val entry = "^#\\s+([A-Z][A-Z0-9_]*)\\s*=\\s*\"([^\"]*)\"".r
    val pairs = block.linesIterator.flatMap { line =>
      entry.findFirstMatchIn(line).map(m => m.group(1) -> m.group(2))
    }.toVector
    assert(pairs.map(_._1).distinct.size == pairs.size, "a key is set twice")
    pairs
      .map((k, v) => k -> v.replace("<ACCOUNT_ID>", "123456789012").replace("<GIT_SHA>", "abc1234"))
      .toMap

  // main.tf adds these to every job environment.
  private val env =
    pipelineEnvironment ++ Map("SCHOLARCHAIN_ENV" -> "dev", "AWS_REGION" -> "us-east-2")

  private def load[A](section: ConfigSection[A], e: Map[String, String] = env): A =
    ConfigLoader.loadSection(section, e).fold(err => fail(err.message), identity)

  test("the example block alone satisfies the Hadoop and Spark job configuration") {
    load(HadoopConfig)
    load(DatasetConfig)
    val spark = load(SparkAnalyticsSettings)
    assert(spark.spark.shufflePartitions == 32)
    assert(spark.spark.matchDecisionsDir.endsWith("er/abc1234/run"))
    assert(spark.spark.hadoopInputRoot.endsWith("hadoop/abc1234/"))
  }

  test("every key of the example block is one the configuration loader actually reads") {
    val bound = ConfigLoader.boundVariables().fold(e => fail(e.toString), identity)
    val unknown = pipelineEnvironment.keySet -- bound
    assert(unknown.isEmpty, s"misspelled or unread keys: $unknown")
    assert(bound.contains("SCHOLARCHAIN_STORAGE_PUT_VECTORS_BATCH_SIZE"))
  }

  test("the block's local-run algorithm values equal modules/spark/config/local-run.properties") {
    val local = text("modules/spark/config/local-run.properties").linesIterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))
      .map(l => l.takeWhile(_ != '=') -> l.dropWhile(_ != '=').drop(1))
      .toMap
    val shared = pipelineEnvironment.keySet
      .intersect(local.keySet)
      .filter(k => k.startsWith("SCHOLARCHAIN_GRAPH_") || k.startsWith("SCHOLARCHAIN_COMMUNITY_"))
      .filter(_ != "SCHOLARCHAIN_GRAPH_WINDOWS")
    assert(shared.size >= 10, shared)
    shared.foreach(k => assert(pipelineEnvironment(k) == local(k), k))
  }

  // ------------------------------------------------------------------ manifest validator

  private def copyTree(from: Path, to: Path): Unit =
    tree(from).foreach { p =>
      val target = to.resolve(from.relativize(p).toString)
      if Files.isDirectory(p) then Files.createDirectories(target)
      else
        Files.createDirectories(target.getParent)
        Files.copy(p, target)
    }

  /** Applies `mutation` (Python over `d['datasets']` as `ds`) to a copy and validates it. */
  private def validate(mutation: String): Result =
    val dir = scratch("datasets")
    copyTree(Repo.resolve("datasets/samples"), dir.resolve("samples"))
    val manifest = dir.resolve("dataset-manifest.yaml")
    val edit = exec(
      Seq("python3", "-I", "-", "datasets/dataset-manifest.yaml", manifest.toString),
      stdin = "import sys, yaml\nd = yaml.safe_load(open(sys.argv[1]))\nds = d['datasets']\n" +
        mutation + "\nyaml.safe_dump(d, open(sys.argv[2], 'w'), sort_keys=False)\n"
    )
    assert(edit.exit == 0, edit.all)
    exec(
      Seq(
        "python3",
        "-I",
        "-B",
        "datasets/scripts/lib/validate_manifest.py",
        manifest.toString,
        dir.resolve("samples").toString
      )
    )

  test("the unchanged manifest copy passes the validator") {
    val r = validate("pass")
    assert(r.exit == 0, r.all)
  }

  test("tampered run-snapshot blocks fail the validator, naming the run snapshots") {
    val run0 = "ds['%s']['real_data_run_snapshots'][0]"
    val mutations = Seq(
      "null block" -> "ds['openalex']['real_data_run_snapshots'] = None",
      "empty block" -> "ds['crossref']['real_data_run_snapshots'] = []",
      "mapping instead of list" -> "ds['crossref']['real_data_run_snapshots'] = {'a': 1}",
      "no files" -> (run0.format("orcid") + "['files'] = []"),
      "files key missing" -> (run0.format("orcid") + ".pop('files')"),
      "file without sha256" -> (run0.format("crossref") + "['files'][0].pop('sha256')"),
      "unknown file" -> (run0.format("crossref") + "['files'][0]['name'] = 'other.jsonl'"),
      "sha of another sample" -> (run0.format("orcid") + "['files'][0]['sha256'] = " +
        run0.format("crossref") + "['files'][0]['sha256']"),
      "unpadded label" -> (run0.format("orcid") + "['snapshot'] = '2026-11-2'"),
      "label with suffix" -> (run0.format("orcid") + "['snapshot'] = '2026-11-20/x'"),
      "dblp label differs from the file date" -> (run0.format(
        "dblp"
      ) + "['snapshot'] = '2026-12-01'"),
      "second openalex entry mislabelled" ->
        "ds['openalex']['real_data_run_snapshots'][1]['snapshot'] = '2026-10-14'"
    )
    mutations.foreach { (label, mutation) =>
      val r = validate(mutation)
      assert(r.exit != 0, s"$label was accepted: ${r.all}")
      assert((r.out + r.err).contains("real_data_run_snapshots"), s"$label: ${r.all}")
    }
  }
