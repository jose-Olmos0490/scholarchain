package scholarchain.er

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scholarchain.core.json.WireCodec
import scholarchain.core.model.*
import scholarchain.core.validation.RecordContract.given
import scholarchain.er.io.{CandidateSpill, Phase4Data, Phase4Input, ViewBuilder}
import scholarchain.er.policy.{DecisionContext, MatchPolicy, Policy}
import scholarchain.er.review.ReviewQueue
import scholarchain.er.run.ResolveSample

/** The partitioned, streaming run gives the bytes of deciding everything in memory at once. */
class BoundedMemorySpec extends AnyFunSuite with Matchers:

  private val fixture: Path =
    Paths.get(getClass.getClassLoader.getResource("phase4-fixture").toURI)

  private val env = Map(
    "SCHOLARCHAIN_ENV" -> "er-test",
    "SCHOLARCHAIN_LLM_PROVIDER" -> "bedrock",
    "SYNTHESIS_MODEL_ID" -> "test-synthesis-model",
    "VERIFICATION_MODEL_ID" -> "test-verification-model",
    "SCHOLARCHAIN_ER_POLICY_VERSION" -> "er-v1",
    "SCHOLARCHAIN_ER_ACCEPT_THRESHOLD" -> "0.80",
    "SCHOLARCHAIN_ER_REJECT_THRESHOLD" -> "0.45",
    "SCHOLARCHAIN_ER_LLM_BAND_MIN" -> "0.60",
    "SCHOLARCHAIN_ER_LLM_BAND_MAX" -> "0.80"
  )

  private val DecidedAt = "2026-11-20T00:00:00Z"

  private def runWith(root: Path, out: Path, partitions: Int) =
    ResolveSample.run(
      Seq(
        "--hadoop-root",
        root.toString,
        "--output-root",
        out.toString,
        "--adjudicator",
        "off",
        "--decided-at",
        DecidedAt,
        "--er-policy-properties",
        TestData.erPropertiesFile.toString
      ),
      env,
      partitions
    )

  private def list(p: Path): Vector[Path] =
    Using.resource(Files.list(p))(_.iterator().asScala.toVector)

  private def read(p: Path) = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)

  private def data: Phase4Data = TestData.ok(Phase4Input.load(fixture, None))

  /** The fixture plus a second, differing row for one candidate pair in a later part file. */
  private def withDuplicatePair(): Path =
    val root = Files.createTempDirectory("p4-dup")
    Using.resource(Files.walk(fixture))(_.iterator().asScala.toVector).foreach { p =>
      val target = root.resolve(fixture.relativize(p).toString)
      if Files.isDirectory(p) then Files.createDirectories(target) else Files.copy(p, target)
    }
    val d = data
    val first = d.candidates.head
    val file = d.files.filter(_.table == "match_candidate").last
    val dir = root.resolve(file.relative).getParent
    val again = first.copy(features = first.features.updated("yearDelta", 7.0))
    Files.write(dir.resolve("part-r-99999"), (WireCodec.encode(again) + "\n").getBytes("UTF-8"))
    root

  /** Outputs of the all-in-memory computation: all pairs at once, whole files as strings. */
  private def reference(root: Path, runId: String): Map[String, String] =
    val d = TestData.ok(Phase4Input.load(root, None))
    val (pairs, _) = ViewBuilder.pairs(d, ViewBuilder.views(d))
    val policy = TestData.ok(Policy.load(env, TestData.erPropertiesFile))
    val ctx = DecisionContext(policy, runId, DecidedAt, None)
    val results = pairs.map(p => p -> TestData.ok(MatchPolicy.decide(p, ctx)))
    val files = MatchOutcome.values.toVector.map { o =>
      s"decisions/${o.toString.toLowerCase}.jsonl" -> results
        .filter(_._2.decision.decision == o)
        .map((_, r) => WireCodec.encodeValidated(r.decision).toOption.get + "\n")
        .mkString
    }
    val index = ReviewQueue.csv(
      ("decision_id,candidate_id,kind,left_ref,right_ref,match_path,decision,score," +
        "confidence,reason_codes").split(",").toVector,
      results.map((p, r) =>
        Vector(
          r.decision.decisionId,
          p.candidateId,
          ReviewQueue.kindLabel(p.kind),
          p.left.ref,
          p.right.ref,
          r.path.toString,
          r.decision.decision.toString,
          f"${r.score}%.6f",
          f"${r.decision.confidence}%.6f",
          r.decision.reasonCodes.mkString(";")
        )
      )
    )
    (files :+ ("decision-index.csv" -> index)).toMap

  test("small partitions give byte-identical decisions, index and counts; nothing is left behind") {
    val root = withDuplicatePair()
    val d = TestData.ok(Phase4Input.load(root, None))
    val (pairs, stats) = ViewBuilder.pairs(d, ViewBuilder.views(d))
    val summaries = Vector(1, 2, 7, 128, 4096).map { n =>
      val out = Files.createTempDirectory("er-bounded")
      val summary = ujson.read(runWith(root, out, n).toOption.get)
      val runDir = Paths.get(summary("outputDir").str)
      reference(root, summary("runId").str).foreach { (name, text) =>
        withClue(s"partitions=$n $name: ")(read(runDir.resolve(name)) shouldBe text)
      }
      list(out).map(_.getFileName.toString).toSet shouldBe
        Set("adjudication-cache.jsonl", runDir.getFileName.toString)
      summary("pairs")("total").num.toInt shouldBe pairs.size
      summary("pairs")("fromMatchCandidates").num.toInt shouldBe stats.fromCandidates
      summary("pairs")("fromExactOutcomesOnly").num.toInt shouldBe stats.fromExactOutcomesOnly
      summary("pairs")("skippedSameWorkMentions").num.toInt shouldBe stats.skippedSameWork
      summary("inputs")("matchCandidates").num.toInt shouldBe d.candidates.size
      summary.obj.remove("outputDir")
      summary
    }
    summaries.distinct.size shouldBe 1
  }

  test("partitions hold only a part of the candidates and are ranges in pair order") {
    val d = data
    val views = ViewBuilder.views(d)
    val spill = CandidateSpill(Files.createTempDirectory("spill"), views, 8)
    d.candidates.foreach(c => spill.add(c, WireCodec.encode(c)))
    spill.close()
    val parts = spill.keys.map(spill.read)
    parts.flatten.size shouldBe d.candidates.size
    parts.map(_.size).max should be < d.candidates.size / 2
    val ordered = parts.flatMap(_.map(c => (c.entityType.toString, c.leftRef)).sorted)
    ordered shouldBe ordered.sorted
  }

  test("an invalid candidate row refuses the run and removes the staging directory") {
    val root = withDuplicatePair()
    val bad = TestData
      .ok(Phase4Input.discover(root, None))
      .filter(_.table == "match_candidate")
      .last
    Files.write(bad.path, "{\"not\":\"a candidate\"}\n".getBytes("UTF-8"))
    val out = Files.createTempDirectory("er-bounded")
    val result = runWith(root, out, 3)
    result.left.toOption.get should include("scholarchain/match_candidate=1")
    list(out) shouldBe empty
  }
