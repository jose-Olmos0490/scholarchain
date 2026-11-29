package scholarchain.adversarial.er

import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPOutputStream
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}
import scholarchain.core.ids.{StableIds, WorkNamespace}
import scholarchain.core.json.WireCodec
import scholarchain.core.model.*
import scholarchain.core.schema.SchemaVersions
import scholarchain.er.run.ResolveSample

/** Entity resolution with candidates spilled to partitions, over hand-built Phase 4 tables. The
  * expected set of pairs is computed here from the fixture, independently of the module: every
  * distinct candidate pair with known ends, plus every pair of an exact-identifier group that is
  * not two slots of one work.
  */
class ErBoundedMemoryAdvSpec extends AnyFunSuite:
  import ErAdv.ok

  private val RunHex = "d" * 64
  private val FeatureVersion = "hadoop-blocking-features-v2"
  private val Snapshot = "2026-11-01"

  private def prov(rec: String, ds: SourceType = SourceType.DBLP) =
    Provenance(
      SchemaVersions.Provenance,
      ds,
      rec,
      Snapshot,
      "run:" + RunHex,
      None,
      None,
      None,
      Vector.empty
    )

  final private case class Paper(i: Int):
    val key = s"conf/adv/p$i"
    val workId = ok(StableIds.workId(WorkNamespace.Dblp, key))
    val title =
      Vector("Graphes évolutifs 𝔘 研究", "Sketch joins", "Stream windows, \"quoted\"")(i % 3) +
        s" part ${i / 3}"
    val mentions = Vector(1, 2).map { pos =>
      val name = if pos == 1 then s"Zoë Ünal ${i % 4}" else s"李 丹 ${i % 5}"
      AuthorMention(
        SchemaVersions.AuthorMention,
        ok(StableIds.mentionId(workId, pos)),
        workId,
        pos,
        name,
        name.toLowerCase,
        Some(name),
        None,
        prov(key)
      )
    }
    val record = WorkRecord(
      SchemaVersions.WorkRecord,
      workId,
      SourceType.DBLP,
      key,
      "inproceedings",
      title,
      title.toLowerCase,
      Some(2000 + i % 6),
      None,
      None,
      None,
      mentions,
      None,
      prov(key)
    )

  private val papers = Vector.tabulate(18)(Paper(_))

  private def candidate(kind: MatchEntityType, x: String, y: String): MatchCandidate =
    val (l, r) = if x < y then (x, y) else (y, x)
    MatchCandidate(
      SchemaVersions.MatchCandidate,
      ok(StableIds.matchCandidateId(kind, l, r, FeatureVersion)),
      kind,
      l,
      r,
      "block",
      Map("titleTokenJaccard" -> 0.5),
      FeatureVersion,
      prov(l, SourceType.SCHOLARCHAIN)
    )

  private val absent = ok(StableIds.workId(WorkNamespace.Dblp, "conf/adv/absent"))
  private val mentionIds = papers.flatMap(_.mentions.map(_.mentionId))

  private val workCandidates =
    for i <- papers.indices.toVector; j <- (i + 1) until math.min(i + 4, papers.size)
    yield candidate(MatchEntityType.WORK, papers(i).workId, papers(j).workId)
  private val researcherCandidates =
    for i <- (0 until mentionIds.size - 3 by 2).toVector
    yield candidate(MatchEntityType.RESEARCHER, mentionIds(i), mentionIds(i + 2))
  private val unknownCandidates =
    Vector(candidate(MatchEntityType.WORK, papers(0).workId, absent))
  private val candidates = workCandidates ++ researcherCandidates ++ unknownCandidates

  private def outcome(
      idType: ExactIdType,
      value: String,
      refs: Vector[String],
      result: ExactIdOutcome = ExactIdOutcome.MATCH
  ) =
    ExactIdentifierOutcome(
      SchemaVersions.ExactIdentifierOutcome,
      ok(StableIds.exactIdOutcomeId(idType, value)),
      idType,
      value,
      refs.sorted,
      result,
      prov(value, SourceType.SCHOLARCHAIN)
    )

  // Exact groups: one spans the whole ref range, one overlaps candidates, one has no candidate,
  // one holds two slots of one work, one names a record that has no view.
  private val exactWorks = Vector(0, 1, 9, 17).map(papers(_).workId)
  private val outcomes = Vector(
    outcome(ExactIdType.DOI, "10.1000/adv.1", exactWorks),
    outcome(ExactIdType.DOI, "10.1000/adv.2", Vector(papers(3).workId, papers(14).workId)),
    outcome(
      ExactIdType.ORCID,
      "0000-0002-1825-0097",
      Vector(mentionIds(0), mentionIds(1), mentionIds(35))
    ),
    outcome(ExactIdType.DOI, "10.1000/adv.3", Vector(papers(5).workId, absent))
  )

  private def combos(refs: Vector[String]): Vector[(String, String)] =
    val s = refs.sorted
    for i <- s.indices.toVector; j <- (i + 1) until s.size yield (s(i), s(j))

  private val known: Set[String] = (papers.map(_.workId) ++ mentionIds).toSet

  private val expected: Set[(String, String, String)] =
    val fromCandidates = candidates
      .filter(c => known(c.leftRef) && known(c.rightRef))
      .map(c => (c.entityType.toString, c.leftRef, c.rightRef))
    val sameWork = Set((mentionIds(0), mentionIds(1)), (mentionIds(1), mentionIds(0)))
    val fromExact = outcomes.flatMap { o =>
      val kind = if o.idType == ExactIdType.ORCID then "RESEARCHER" else "WORK"
      combos(o.recordRefs).collect {
        case (a, b) if known(a) && known(b) && !sameWork((a, b)) => (kind, a, b)
      }
    }
    (fromCandidates ++ fromExact).toSet

  private def part(root: Path, dataset: String, table: String, name: String, text: String): Path =
    val dir = root.resolve(s"$dataset/$table/snapshot=$Snapshot/run_id=$RunHex")
    Files.createDirectories(dir)
    val file = dir.resolve(name)
    if name.endsWith(".gz") then
      Using.resource(new GZIPOutputStream(new FileOutputStream(file.toFile)))(
        _.write(text.getBytes(StandardCharsets.UTF_8))
      )
    else Files.write(file, text.getBytes(StandardCharsets.UTF_8))
    file

  private def lines[A: upickle.default.Writer](xs: Seq[A]): String =
    xs.map(x => upickle.default.write(x) + "\n").mkString

  /** Candidates are spread over a gzip part (CRLF, blank lines), a plain part without a final
    * newline, and an empty part.
    */
  private def fixture(
      cands: Vector[MatchCandidate] = candidates,
      exact: Vector[ExactIdentifierOutcome] = outcomes
  ): Path =
    val root = Files.createTempDirectory("adv-p4")
    part(
      root,
      "dblp",
      "work",
      "part-r-00000",
      papers.map(p => WireCodec.encode(p.record) + "\n").mkString
    )
    val (a, b) = cands.splitAt(cands.size / 2)
    part(
      root,
      "scholarchain",
      "match_candidate",
      "part-r-00000.gz",
      a.map(c => WireCodec.encode(c) + "\r\n\r\n").mkString
    )
    part(
      root,
      "scholarchain",
      "match_candidate",
      "part-r-00001",
      b.map(WireCodec.encode(_)).mkString("\n")
    )
    part(root, "scholarchain", "match_candidate", "part-r-00002", "")
    part(
      root,
      "scholarchain",
      "exact_identifier_outcome",
      "part-r-00000",
      exact.map(o => WireCodec.encode(o) + "\n").mkString
    )
    root

  private def resolve(root: Path, out: Path, partitions: Int): Either[String, String] =
    val env = ErAdv.erEnv() ++ Map(
      "SCHOLARCHAIN_LLM_PROVIDER" -> "bedrock",
      "SYNTHESIS_MODEL_ID" -> "unused",
      "VERIFICATION_MODEL_ID" -> "unused"
    )
    ResolveSample.run(
      Seq(
        "--hadoop-root",
        root.toString,
        "--output-root",
        out.toString,
        "--adjudicator",
        "off",
        "--decided-at",
        ErAdv.decidedAt,
        "--er-policy-properties",
        ErAdv.cutoffsFile.toString
      ),
      env,
      partitions
    )

  private def files(root: Path): Map[String, Vector[Byte]] =
    Using.resource(Files.walk(root))(
      _.iterator().asScala
        .filter(Files.isRegularFile(_))
        .map(p => root.relativize(p).toString -> Files.readAllBytes(p).toVector)
        .toMap
    )

  private def staging(out: Path): Vector[String] =
    if !Files.exists(out) then Vector.empty
    else
      Using.resource(Files.walk(out))(
        _.iterator().asScala.map(_.toString).filter(_.contains(".staging-")).toVector
      )

  final private case class Out(summary: ujson.Value, dir: Path):
    def text(name: String): String =
      new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8)
    def index: Vector[(String, String, String)] =
      text("decision-index.csv")
        .split("\r\n")
        .toVector
        .drop(1)
        .map(_.split(",", -1))
        .map(f => (f(2).toUpperCase, f(3), f(4)))
    def decisions: Vector[ujson.Value] =
      Vector("accepted", "rejected", "unresolved", "conflict").flatMap(n =>
        text(s"decisions/$n.jsonl").linesIterator.map(ujson.read(_)).toVector
      )

  private def succeed(
      root: Path,
      partitions: Int,
      out: Path = Files.createTempDirectory("adv-er")
  ): Out =
    val summary = ujson.read(ok[String](resolve(root, out, partitions)))
    Out(summary, Path.of(summary("outputDir").str))

  test("no pair is lost, invented or repeated, for any partition count") {
    val root = fixture()
    for partitions <- Seq(1, 2, 3, 7, 36, 37, 128, 3000) do
      val r = succeed(root, partitions)
      val pairs = r.index
      assert(pairs.size == pairs.distinct.size, s"partitions=$partitions: repeated pairs")
      assert(pairs.toSet == expected, s"partitions=$partitions: ${expected -- pairs} missing")
      assert(
        r.decisions.map(d => (d("sourceId").str, d("targetId").str)).sorted ==
          pairs.map(p => (p._2, p._3)).sorted,
        s"partitions=$partitions: decision files and index disagree"
      )
      assert(r.summary("pairs")("total").num.toInt == expected.size)
      assert(r.summary("inputs")("matchCandidates").num.toInt == candidates.size)
      assert(r.summary("inputs")("exactIdentifierOutcomes").num.toInt == outcomes.size)
  }

  test("every output byte and every counter is independent of the partition count, in order") {
    val root = fixture()
    val results = Seq(1, 5, 128).map(succeed(root, _))
    val bytes = results.map(r => files(r.dir) - "summary.json")
    assert(bytes.distinct.size == 1)
    val summaries = results.map { r =>
      r.summary.obj.remove("outputDir")
      r.summary
    }
    assert(summaries.distinct.size == 1, summaries)
    val order = results.head.index.map((k, a, b) => (k, a, b))
    assert(order == order.sorted, "rows are not in (kind, left, right) order")
    // Pairs with an absent record and the two-slots-of-one-work pair are counted exactly once.
    val s = summaries.head("pairs")
    assert(s("unknownRefs").num.toInt == 2, s)
    assert(s("skippedSameWorkMentions").num.toInt == 1, s)
  }

  test("a candidate row repeated across part files decides its pair once") {
    val root = fixture(cands = candidates ++ workCandidates ++ researcherCandidates)
    val results = Seq(1, 64).map(succeed(root, _))
    results.foreach { r =>
      assert(r.index.size == expected.size && r.index.toSet == expected)
      assert(
        r.summary("inputs")("matchCandidates").num.toInt ==
          candidates.size + workCandidates.size + researcherCandidates.size
      )
    }
    assert(results.map(r => files(r.dir) - "summary.json").distinct.size == 1)
  }

  test("no candidates at all: exact groups are still decided, in every partition") {
    val root = fixture(cands = Vector.empty)
    val exactOnly = expected.filter { case (_, a, b) =>
      outcomes.exists(o => o.recordRefs.contains(a) && o.recordRefs.contains(b))
    }
    for partitions <- Seq(1, 128) do
      val r = succeed(root, partitions)
      assert(r.index.toSet == exactOnly, s"partitions=$partitions")
      assert(r.summary("inputs")("matchCandidates").num.toInt == 0)
  }

  test("nothing to decide: header-only index, empty decision files, no rate, nothing staged") {
    val out = Files.createTempDirectory("adv-er")
    val r = succeed(fixture(Vector.empty, Vector.empty), 128, out)
    assert(r.index.isEmpty && r.decisions.isEmpty)
    assert(r.text("decision-index.csv").startsWith("decision_id,candidate_id,"))
    assert(r.summary("pairs")("total").num.toInt == 0)
    assert(r.summary("unresolvedRateByKind").obj.isEmpty)
    assert(staging(out).isEmpty, staging(out))
  }

  test("a rerun is idempotent; a differing existing output refuses everything") {
    val root = fixture()
    val out = Files.createTempDirectory("adv-er")
    val first = succeed(root, 16, out)
    val before = files(out)
    val again = succeed(root, 3, out)
    assert(again.dir == first.dir && files(out) == before)
    Files.write(first.dir.resolve("decision-index.csv"), "tampered".getBytes("UTF-8"))
    Files.delete(first.dir.resolve("decisions/accepted.jsonl"))
    val tampered = files(out)
    val result = resolve(root, out, 16)
    assert(result.left.exists(_.contains("refusing to overwrite")), result)
    assert(files(out) == tampered, "a refused run wrote or changed an output")
    assert(staging(out).isEmpty, staging(out))
  }

  test("a corrupt gzip candidate part decides nothing and leaves no spill behind") {
    val root = fixture()
    val gz = Using.resource(Files.walk(root))(
      _.iterator().asScala.find(_.toString.endsWith("part-r-00000.gz")).get
    )
    val bytes = Files.readAllBytes(gz)
    Files.write(gz, bytes.take(bytes.length / 2))
    val out = Files.createTempDirectory("adv-er")
    val result = Try(resolve(root, out, 8))
    assert(result.fold(_ => true, _.isLeft), result)
    assert(files(out).keys.forall(!_.contains("run_id=")), files(out).keys)
    assert(staging(out).isEmpty, staging(out))
  }

  test("an invalid candidate in a late part refuses the whole run after earlier rows spilled") {
    val root = fixture()
    part(root, "scholarchain", "match_candidate", "part-r-00009", "{\"schemaVersion\":\"x\"}\n")
    val out = Files.createTempDirectory("adv-er")
    val result = resolve(root, out, 8)
    assert(result.left.exists(_.contains("scholarchain/match_candidate=1")), result)
    assert(files(out).isEmpty, files(out).keys)
    assert(staging(out).isEmpty, staging(out))
  }
