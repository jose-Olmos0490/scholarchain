package scholarchain.adversarial.scripts

import org.scalatest.funsuite.AnyFunSuite
import ShellKit.*

/** Cloud stage selection across the pipeline script and the Terraform state machine, with no AWS:
  * the module's `locals` are evaluated by `terraform console` in a directory with no provider and
  * no resource (no init, plan or apply), the execution input is built by the script's own Python
  * block, and the choice states are interpreted here.
  */
class StageSelectionAdvSpec extends AnyFunSuite:

  private lazy val definition: ujson.Value =
    val module = text("infra/terraform/modules/pipeline/main.tf")
    val locals = cut(module, "^locals \\{.*?(?=^resource )")
    val dir = scratch("tf")
    write(dir.resolve("main.tf"), locals)
    write(dir.resolve("variables.tf"), text("infra/terraform/modules/pipeline/variables.tf"))
    val r = exec(
      Seq("terraform", "console"),
      env = Map(
        "HOME" -> dir.toString,
        "TF_IN_AUTOMATION" -> "1",
        "CHECKPOINT_DISABLE" -> "1",
        "TF_VAR_enabled" -> "true",
        "TF_VAR_name_prefix" -> "adv",
        "TF_VAR_role_arn" -> "role",
        "TF_VAR_cluster_id" -> "j-ADV",
        "TF_VAR_log_group_arn" -> "log",
        "TF_VAR_step_timeout_seconds" -> "14400"
      ),
      stdin = "jsonencode(local.definition)\n",
      cwd = dir
    )
    assert(r.exit == 0, r.all)
    ujson.read(ujson.read(r.out.trim).str)

  private def matches(rule: ujson.Value, input: ujson.Value): Boolean =
    val o = rule.obj
    if o.contains("Not") then !matches(o("Not"), input)
    else if o.contains("And") then o("And").arr.forall(matches(_, input))
    else
      val field = o("Variable").str.stripPrefix("$.")
      val value = input.obj.get(field)
      if o.contains("IsPresent") then value.isDefined == o("IsPresent").bool
      else
        // Step Functions fails the execution when a compared path is missing.
        value.getOrElse(fail(s"runtime error: $field is missing")) match
          case ujson.Str(s) => s == o("StringEquals").str
          case _ => false

  /** The task states visited and the terminal state. */
  private def walk(input: ujson.Value): (Vector[String], String) =
    var name = definition("StartAt").str
    var tasks = Vector.empty[String]
    var steps = 0
    var terminal = Option.empty[String]
    while terminal.isEmpty && steps < 20 do
      steps += 1
      val state = definition("States")(name)
      state("Type").str match
        case "Choice" =>
          name = state("Choices").arr
            .find(matches(_, input))
            .map(_("Next").str)
            .getOrElse(state("Default").str)
        case "Task" =>
          tasks :+= name
          name = state("Next").str
        case _ => terminal = Some(name)
    (tasks, terminal.getOrElse(fail("the state machine does not terminate")))

  private def inputFor(stages: String): ujson.Value =
    val script = text("scripts/run-bounded-pipeline.sh")
    val heredoc = cut(script, "^  python3 -I - \"\\$input\" .*?^PY$")
    val code = heredoc.linesIterator.toVector
      .dropWhile(l => !l.endsWith("<<'PY'"))
      .drop(1)
      .dropRight(1)
      .mkString("", "\n", "\n")
    val out = scratch("input").resolve("input.json")
    val r = exec(
      Seq(
        "python3",
        "-I",
        "-",
        out.toString,
        "art",
        "jobs/abc",
        "h.jar",
        "s.jar",
        "raw",
        "curated",
        "abc1234",
        stages
      ),
      stdin = code
    )
    assert(r.exit == 0, r.all)
    ujson.read(read(out))

  private val Both = Vector("HadoopIngestion", "SparkGraph")

  test("the script's input for each --stages value runs exactly those steps") {
    assert(walk(inputFor("hadoop")) == (Vector("HadoopIngestion"), "PipelineSucceeded"))
    assert(walk(inputFor("spark")) == (Vector("SparkGraph"), "PipelineSucceeded"))
    assert(walk(inputFor("hadoop,spark")) == (Both, "PipelineSucceeded"))
    assert(!inputFor("hadoop,spark").obj.contains("stage"))
  }

  test("any other stage value fails before a step runs") {
    val others: Seq[ujson.Value] =
      Seq("er", "", "HADOOP", "Spark", "hadoop,spark", "spark ", ujson.Null, 1, ujson.True)
    others.foreach { v =>
      val input = inputFor("spark")
      input("stage") = v
      assert(walk(input) == (Vector.empty[String], "UnknownStage"), s"stage=$v")
    }
    assert(definition("States")("UnknownStage")("Type").str == "Fail")
  }

  test("each step passes its own arguments, has the configured timeout and no retry") {
    val states = definition("States")
    for (name, args) <- Seq("HadoopIngestion" -> "hadoopStepArgs", "SparkGraph" -> "sparkStepArgs")
    do
      val s = states(name)
      assert(s("Parameters")("Step")("HadoopJarStep")("Args.$").str == "$." + args)
      assert(s("TimeoutSeconds").num == 14400)
      assert(!s.obj.contains("Retry"))
      assert(s("Catch").arr.map(_("Next").str) == Seq("PipelineFailed"))
      assert(inputFor("hadoop").obj.contains(args))
  }

  test("AfterHadoop still sees the stage field: the step result does not replace the input") {
    assert(definition("States")("HadoopIngestion")("ResultPath").str == "$.hadoopResult")
  }
