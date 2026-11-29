package scholarchain.adversarial.scripts

import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ShellKit.*

/** The experiment runner's manifest gates (approval, blocked, environment, stages) applied to the
  * committed manifests and to hostile variants. Only the Python heredocs of the runner are run.
  * The assertions on committed manifests stay true after the human approves them.
  */
class ExperimentGuardAdvSpec extends AnyFunSuite:

  private val script = text("scripts/run-experiment.sh")

  private val gate = cut(
    script,
    "^python3 -I - \"\\$MANIFEST\" \"\\$SC_REPO_ROOT/load-tests\".*?^PY$"
  ).linesIterator.toVector
    .drop(1)
    .dropRight(1)
    .mkString("", "\n", "\n")

  private val parser = cut(
    script,
    "^PARSED=\"\\$\\(python3 -I - \"\\$MANIFEST\" <<'PY'\\n.*?^PY$"
  ).linesIterator.toVector
    .drop(1)
    .dropRight(1)
    .mkString("", "\n", "\n")

  private val manifests: Vector[Path] =
    Using
      .resource(Files.list(Repo.resolve("experiments/manifests")))(_.iterator().asScala.toVector)
      .filter(_.toString.endsWith(".yaml"))
      .sorted

  private def python(code: String, args: String*): Result =
    exec(Seq("python3", "-I", "-B", "-") ++ args, stdin = code)

  private def yaml(p: Path): ujson.Value =
    val r = python(
      "import json, sys, yaml\nprint(json.dumps(yaml.safe_load(open(sys.argv[1])), default=str))\n",
      p.toString
    )
    assert(r.exit == 0, r.all)
    ujson.read(r.out)

  private def save(doc: ujson.Value): Path =
    write(scratch("manifest").resolve("m.yaml"), ujson.write(doc))

  private def gated(doc: ujson.Value, env: String = "dev"): Result =
    python(gate, save(doc).toString, Repo.resolve("load-tests").toString, env)

  private def parsed(doc: ujson.Value): Result = python(parser, save(doc).toString)

  private def approved(doc: ujson.Value): ujson.Value =
    val copy = ujson.read(ujson.write(doc))
    copy("approval") =
      ujson.Obj("status" -> "APPROVED", "approved_by" -> "A Person", "approved_on" -> "2026-11-28")
    copy

  private def minimal: ujson.Value = ujson.Obj(
    "name" -> "adv",
    "runner" -> "pipeline",
    "environment" -> "dev",
    "blocked" -> false,
    "limits" -> ujson.Obj("max_duration_seconds" -> 60),
    "approval" -> ujson.Obj(
      "status" -> "APPROVED",
      "approved_by" -> "A Person",
      "approved_on" -> "2026-11-28"
    )
  )

  test("every committed manifest parses and is refused while it is not approved") {
    assert(manifests.size >= 8, manifests)
    manifests.foreach { m =>
      val doc = yaml(m)
      val p = parsed(doc)
      assert(p.exit == 0, s"$m: ${p.all}")
      if doc("approval")("status").str != "APPROVED" then
        val r = gated(doc)
        assert(r.exit == 1 && r.err.contains("approval.status"), s"$m: ${r.all}")
    }
  }

  test("approval alone never unblocks a blocked manifest, and the environment must match") {
    manifests.foreach { m =>
      val doc = approved(yaml(m))
      val preconditions = doc.obj.get("preconditions").map(_.arr.toVector).getOrElse(Vector.empty)
      val blocked = doc("blocked") != ujson.False ||
        preconditions.exists(_.toString.toUpperCase.startsWith("\"BLOCKED"))
      val r = gated(doc)
      assert((r.exit == 1) == blocked, s"$m blocked=$blocked: ${r.all}")
      assert(gated(doc, "prod").exit == 1, m)
    }
  }

  test("hostile approval and blocked values are refused") {
    assert(gated(minimal).exit == 0, gated(minimal).all)
    val mutations: Seq[(String, ujson.Value => Unit)] = Seq(
      "blocked missing" -> (d => { d.obj.remove("blocked"); () }),
      "blocked true" -> (d => d("blocked") = true),
      "blocked string false" -> (d => d("blocked") = "false"),
      "blocked zero" -> (d => d("blocked") = 0),
      "blocked null" -> (d => d("blocked") = ujson.Null),
      "no approval" -> (d => { d.obj.remove("approval"); () }),
      "lower-case status" -> (d => d("approval")("status") = "approved"),
      "pending" -> (d => d("approval")("status") = "PENDING_HUMAN_APPROVAL"),
      "blank approver" -> (d => d("approval")("approved_by") = "  "),
      "null approver" -> (d => d("approval")("approved_by") = ujson.Null),
      "impossible date" -> (d => d("approval")("approved_on") = "2026-02-30"),
      "future date" -> (d => d("approval")("approved_on") = "2099-01-01"),
      "blocked precondition" -> (d => d("preconditions") = ujson.Arr("ok", " blocked: later"))
    )
    mutations.foreach { (label, mutate) =>
      val doc = minimal
      mutate(doc)
      val r = gated(doc)
      assert(r.exit == 1, s"$label was accepted: ${r.all}")
    }
  }

  test("stages is accepted only in its three spellings and only for the pipeline runner") {
    def stagesOf(value: Option[ujson.Value], runner: String = "pipeline"): Result =
      val doc = minimal
      doc("runner") = runner
      doc("target") = "query_load.py"
      value.foreach(v => doc("stages") = v)
      parsed(doc)
    for ok <- Seq("hadoop", "spark", "hadoop,spark") do
      val r = stagesOf(Some(ok))
      assert(r.exit == 0 && ujson.read(r.out)("stages").str == ok, r.all)
    assert(ujson.read(stagesOf(None).out)("stages").str == "hadoop,spark")
    val bad: Seq[ujson.Value] =
      Seq("spark,hadoop", "er", "hadoop, spark", "", "Hadoop", ujson.Arr("hadoop"), 1)
    bad.foreach(v => assert(stagesOf(Some(v)).exit != 0, s"accepted stages=$v"))
    assert(stagesOf(Some("hadoop"), "load-test").exit != 0)
  }

  test("the two A manifests agree with each other and with the dataset manifest") {
    val a = yaml(Repo.resolve("experiments/manifests/A-emr-baseline.yaml"))
    val b = yaml(Repo.resolve("experiments/manifests/A-emr-spark.yaml"))
    assert(a("stages").str == "hadoop" && b("stages").str == "spark")
    assert(a("dblp_subset")("max_works") == b("dblp_subset")("max_works"))
    assert(a("resource_bounds")("emr") == b("resource_bounds")("emr"))
    assert(a("dataset_snapshot") == b("dataset_snapshot"))
    val data = yaml(Repo.resolve("datasets/dataset-manifest.yaml"))
    data("selected_datasets").arr.map(_.str).foreach { name =>
      val labels =
        data("datasets")(name)("real_data_run_snapshots").arr.map(_("snapshot").str).toSet
      val declared = a("dataset_snapshot")(name) match
        case ujson.Arr(xs) => xs.map(_.str).toSet
        case other => Set(other.str)
      assert(declared == labels, name)
    }
  }

  test("the A manifests, the tfvars real-data block and the time limits agree") {
    val tfvars = text("infra/terraform/environments/dev/terraform.tfvars.example")
    def commented(key: String): String =
      ("(?m)^#\\s+" + key + "\\s*=\\s*\"?([A-Za-z0-9._-]+)\"?").r
        .findFirstMatchIn(tfvars)
        .getOrElse(fail(s"$key is not in the tfvars example"))
        .group(1)
    for m <- Seq("A-emr-baseline", "A-emr-spark") do
      val doc = yaml(Repo.resolve(s"experiments/manifests/$m.yaml"))
      val emr = doc("resource_bounds")("emr")
      assert(doc("dblp_subset")("max_works").num.toInt == commented("DBLP_SUBSET_MAX_WORKS").toInt)
      assert(emr("step_timeout_seconds").num.toInt == commented("emr_step_timeout_seconds").toInt)
      assert(emr("idle_timeout_seconds").num.toInt == commented("emr_idle_timeout_seconds").toInt)
      assert(
        emr("managed_scaling_max_units").num.toInt == commented("emr_scaling_max_units").toInt
      )
      assert(commented("emr_scaling_max_units").toInt <= 4)
      assert(
        doc("limits")("max_duration_seconds").num > emr("step_timeout_seconds").num,
        s"$m: the experiment limit must be above the step timeout"
      )
      assert(doc("cost_cap_usd").num >= doc("cost_estimate_usd")("worst_case").num, m)
  }
