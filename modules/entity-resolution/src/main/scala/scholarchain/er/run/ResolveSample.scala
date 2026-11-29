package scholarchain.er.run

import java.io.{BufferedWriter, OutputStreamWriter, Writer}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import java.time.Instant
import scala.collection.immutable.TreeMap
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}
import scholarchain.core.config.*
import scholarchain.core.ids.StableIds
import scholarchain.core.json.WireCodec
import scholarchain.core.model.*
import scholarchain.core.schema.SchemaVersions
import scholarchain.core.validation.RecordContract.given
import scholarchain.er.adjudication.*
import scholarchain.er.io.*
import scholarchain.er.model.{EntityView, MatchPath}
import scholarchain.er.policy.*
import scholarchain.er.review.*

/** Local bounded entity-resolution run over Phase 4 output.
  *
  * {{{
  * SCHOLARCHAIN_ENV=dev SCHOLARCHAIN_ER_POLICY_VERSION=er-v1 SCHOLARCHAIN_ER_ACCEPT_THRESHOLD=…
  * SCHOLARCHAIN_ER_REJECT_THRESHOLD=… SCHOLARCHAIN_ER_LLM_BAND_MIN=… SCHOLARCHAIN_ER_LLM_BAND_MAX=…
  * SCHOLARCHAIN_LLM_PROVIDER=bedrock|anthropic (and that provider's settings)
  * sbt "entityResolution/runMain scholarchain.er.run.ResolveSample
  *   --hadoop-root <phase4 output root> [--hadoop-run-id <hex>]
  *   --output-root <dir> --adjudicator off|fake|llm|bedrock --decided-at <ISO instant>
  *   --er-policy-properties modules/entity-resolution/config/er-v1-thresholds.properties
  *   [--review-queue <csv> --review-key <csv> --queue-likely-match <n>
  *    --queue-likely-non-match <n> --queue-borderline <n>]"
  * }}}
  *
  * Thresholds and the policy version come only from configuration (core `ConfigLoader`,
  * section `entityResolution`). The three gating cutoffs come only from the properties file named
  * by the required `--er-policy-properties` argument ([[DecisionCutoffs.load]]); there is no
  * default path and no fallback value. `--adjudicator fake` uses [[FakeAdjudicator]] (not a model).
  * `--adjudicator bedrock` is refused: configuration has no adjudication model-ID key yet.
  *
  * Every run loads core's `llm.provider` section first, so an unknown or incompletely configured
  * provider stops the run before any output, whatever the adjudicator mode. `--adjudicator llm`
  * calls the model of that provider: with `anthropic`, [[AnthropicAdjudicator]] (key from the
  * environment variable `ANTHROPIC_API_KEY`, response bound `rag.llm.maxOutputTokens`, retry
  * delays `retry.baseDelayMs` and `retry.maxDelayMs`); with `bedrock` it is refused like
  * `--adjudicator bedrock`. Only `llm` mode adds the provider settings to the run manifest.
  *
  * `--decided-at` is required: it is the `decidedAt` of every decision, and a wall-clock default
  * would make the output differ between two runs of the same inputs (finding F8).
  *
  * The run ID covers the Phase 4 input checksums, the thresholds and cutoffs, the adjudicator
  * mode, the policy version and revision, the SHA-256 of the policy, generic-title and prompt
  * resources, and a fingerprint of this module's compiled classes and resources, the evaluator
  * package excluded ([[CodeFingerprint]]), so any change to policy content or decision code gives
  * a new run directory (finding F9). Outputs are write-once: if a file to be written already
  * exists with different bytes, the run fails before writing anything; identical bytes are left
  * as they are.
  *
  * Memory is bounded in the number of match candidates: they are spilled to
  * [[scholarchain.er.io.CandidateSpill]] partitions, decided one partition at a time and the
  * outputs streamed to a staging directory under `<output-root>`, which is removed at the end. The
  * partition count does not change any output byte. Views (one per record) stay in memory, and so
  * does every result when a review queue is requested.
  *
  * Outputs under `<output-root>/run_id=<hex>/`: `decisions/{accepted,rejected,unresolved,
  * conflict}.jsonl` (MatchDecision, `match-decision-v1`), `decision-index.csv`,
  * `run-manifest.json`, `summary.json`; the adjudication cache is
  * `<output-root>/adjudication-cache.jsonl`. Phase 4 inputs are only read.
  */
object ResolveSample:
  val PipelineStage = "entity-resolution"
  val CodeVersion = "scholarchain-entity-resolution-0.1.0-phase05-r2"

  /** Candidate partitions per entity type. An execution setting: outputs do not depend on it. */
  val DefaultPartitions = 128

  final case class Args(
      hadoopRoot: Path,
      hadoopRunId: Option[String],
      outputRoot: Path,
      adjudicator: String,
      decidedAt: String,
      policyProperties: Path,
      reviewQueue: Option[Path],
      reviewKey: Option[Path],
      quotas: Option[ReviewQueue.Quotas]
  )

  def parseArgs(args: Seq[String]): Either[String, Args] =
    val pairs = args.grouped(2).toVector
    if args.size % 2 != 0 || pairs.exists(p => !p.head.startsWith("--")) then
      Left("arguments must be --name value pairs")
    else
      val m = pairs.map(p => p(0).stripPrefix("--") -> p(1)).toMap
      val known = Set(
        "hadoop-root",
        "hadoop-run-id",
        "output-root",
        "adjudicator",
        "decided-at",
        "er-policy-properties",
        "review-queue",
        "review-key",
        "queue-likely-match",
        "queue-likely-non-match",
        "queue-borderline"
      )
      val unknown = m.keySet -- known
      def int(k: String) = m.get(k).flatMap(v => Try(v.toInt).toOption).filter(_ >= 0)
      val quotaKeys = Vector("queue-likely-match", "queue-likely-non-match", "queue-borderline")
      if unknown.nonEmpty then Left(s"unknown arguments: ${unknown.toVector.sorted.mkString(", ")}")
      else if !m.contains("hadoop-root") || !m.contains("output-root") then
        Left("--hadoop-root and --output-root are required")
      else if !m.get("adjudicator").exists(Set("off", "fake", "llm", "bedrock")) then
        Left("--adjudicator must be off, fake, llm or bedrock")
      else if !m.contains("decided-at") then
        Left("--decided-at <ISO-8601 instant> is required (decisions must be reproducible)")
      else if Try(Instant.parse(m("decided-at"))).isFailure then
        Left("--decided-at must be an ISO-8601 instant")
      else if !m.get("er-policy-properties").exists(_.trim.nonEmpty) then
        Left(
          "--er-policy-properties <path> is required (the er policy properties file holding " +
            DecisionCutoffs.Keys.mkString(", ") + "; there is no default)"
        )
      else if m.contains("review-queue") != m.contains("review-key") then
        Left("--review-queue and --review-key go together")
      else if m.contains("review-queue") && quotaKeys.exists(k => int(k).isEmpty) then
        Left(s"--review-queue needs ${quotaKeys.map("--" + _).mkString(", ")} (integers >= 0)")
      else
        Right(
          Args(
            Paths.get(m("hadoop-root")),
            m.get("hadoop-run-id"),
            Paths.get(m("output-root")),
            m("adjudicator"),
            m("decided-at"),
            Paths.get(m("er-policy-properties")),
            m.get("review-queue").map(Paths.get(_)),
            m.get("review-key").map(Paths.get(_)),
            if m.contains("review-queue") then
              Some(
                ReviewQueue.Quotas(
                  int("queue-likely-match").get,
                  int("queue-likely-non-match").get,
                  int("queue-borderline").get
                )
              )
            else None
          )
        )

  private def datasetOf(dir: String): SourceType = dir match
    case "dblp" => SourceType.DBLP
    case "openalex" => SourceType.OPENALEX
    case "crossref" => SourceType.CROSSREF
    case "orcid" => SourceType.ORCID
    case "semantic_scholar" => SourceType.SEMANTIC_SCHOLAR
    case _ => SourceType.SCHOLARCHAIN

  /** The run manifest. Inputs are the Phase 4 part files with their checksums; parameters are
    * the configured thresholds, the gating cutoffs with their source, and the adjudicator mode;
    * policy versions include the revision and the resource hashes; the code version carries the
    * module fingerprint. Any change to one of them gives a new run ID.
    */
  def manifest(
      files: Vector[TableFile],
      policy: Policy,
      adjudicatorMode: String,
      service: Option[AdjudicationService],
      codeFingerprint: String,
      modelParameters: Map[String, String] = Map.empty
  ): Either[String, RunManifest] =
    val th = policy.thresholds
    val cut = policy.cutoffs
    for
      policySha <- Policy.resourceSha256(Policy.resourcePath(policy.policyVersion))
      titlesSha <- Policy.resourceSha256(policy.parameters.genericTitlesResource)
    yield RunManifest(
      schemaVersion = SchemaVersions.RunManifest,
      pipelineStage = PipelineStage,
      codeVersion = s"$CodeVersion@$codeFingerprint",
      inputs = files.map(f =>
        RunInput(datasetOf(f.dataset), f.snapshot, f.relative, Phase4Input.checksum(f.path))
      ),
      parameters = Map(
        "entityResolution.acceptThreshold" -> th.acceptThreshold.toString,
        "entityResolution.rejectThreshold" -> th.rejectThreshold.toString,
        "entityResolution.llmBandMin" -> th.llmBandMin.toString,
        "entityResolution.llmBandMax" -> th.llmBandMax.toString,
        "entityResolution.cutoffsSourceSha256" -> cut.sourceSha256,
        "adjudicator" -> adjudicatorMode,
        "hadoopRunId" -> files.headOption.map(_.runIdHex).getOrElse("")
      ) ++ DecisionCutoffs.Keys.flatMap(k =>
        Seq(
          s"entityResolution.$k" -> cut.valueOf(k).toString,
          s"entityResolution.$k.source" -> cut.sources(k)
        )
      ) ++ modelParameters,
      policyVersions = Map(
        "entityResolutionPolicyVersion" -> policy.policyVersion,
        "entityResolutionPolicyRevision" -> policy.policyRevision,
        "entityResolutionPolicySha256" -> policySha,
        "genericTitlesResource" -> policy.parameters.genericTitlesResource,
        "genericTitlesSha256" -> titlesSha,
        "erFeatureVersion" -> policy.parameters.featureVersion,
        "adjudicationResponseSchema" -> AdjudicationSchema.Version
      ) ++ service.toVector.flatMap(s =>
        Seq(
          "adjudicationPromptVersion" -> s.promptVersion,
          "adjudicationPromptSha256" -> s.promptSha256,
          "adjudicationModelVersion" -> s.modelVersion
        )
      )
    )

  def main(argv: Array[String]): Unit =
    run(argv.toSeq, sys.env) match
      case Left(err) =>
        System.err.println(s"ResolveSample: $err")
        sys.exit(1)
      case Right(summary) => println(summary)

  def run(
      argv: Seq[String],
      env: Map[String, String],
      partitions: Int = DefaultPartitions
  ): Either[String, String] =
    var staging = Option.empty[Path]
    try
      resolve(argv, env) { outputRoot =>
        Files.createDirectories(outputRoot)
        val dir = Files.createTempDirectory(outputRoot, ".staging-")
        staging = Some(dir)
        dir
      }(partitions)
    finally staging.foreach(delete)

  private def delete(dir: Path): Unit =
    Using.resource(Files.walk(dir))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))

  /** What stays in memory of the Phase 4 tables once the candidates are on disk. */
  final private case class Inputs(
      files: Vector[TableFile],
      views: Map[String, EntityView],
      exactOutcomes: Vector[ExactIdentifierOutcome],
      spill: CandidateSpill,
      works: Int,
      candidates: Int,
      researcherNodes: Int,
      staging: Path
  )

  private def load(args: Args, staging: Path, partitions: Int): Either[String, Inputs] =
    Phase4Input.discover(args.hadoopRoot, args.hadoopRunId).flatMap { files =>
      var views = Map.empty[String, EntityView]
      var spill = Option.empty[CandidateSpill]
      var candidates = 0
      val loaded =
        try
          Phase4Input.stream(files) { tables =>
            views = ViewBuilder.views(tables)
            val s = CandidateSpill(staging, views, partitions)
            spill = Some(s)
            (c, line) =>
              s.add(c, line)
              candidates += 1
          }
        finally spill.foreach(_.close())
      loaded.map(d =>
        Inputs(
          files,
          views,
          d.exactOutcomes,
          spill.get,
          d.works.size,
          candidates,
          d.researcherNodes.size,
          staging
        )
      )
    }

  private def resolve(argv: Seq[String], env: Map[String, String])(
      newStaging: Path => Path
  )(partitions: Int): Either[String, String] =
    for
      args <- parseArgs(argv)
      policy <- Policy.load(env, args.policyProperties)
      llm <- ConfigLoader.loadSection(LlmProviderConfig, env).left.map(_.message)
      data <- load(args, newStaging(args.outputRoot), partitions)
      cache = JsonlAdjudicationCache(args.outputRoot.resolve("adjudication-cache.jsonl"))
      model <- args.adjudicator match
        case "off" => Right(None)
        case "fake" => Right(Some(ModelChoice(FakeAdjudicator())))
        case "llm" => configuredModel(llm, env).map(Some(_))
        case _ =>
          Left(
            s"--adjudicator bedrock is not available: ${ConfiguredAdjudicator.BedrockUnavailable}"
          )
      service <- model match
        case None => Right(None)
        case Some(chosen) =>
          Prompt.adjudication.map(p =>
            Some(AdjudicationService(chosen.adjudicator, cache, p, policy.cacheVersion))
          )
      fingerprint <- CodeFingerprint.of(classOf[Policy])
      parameters = model.fold(Map.empty[String, String])(_.parameters)
      m <- manifest(data.files, policy, args.adjudicator, service, fingerprint, parameters)
      runId <- StableIds.runId(m)
      summary <- execute(args, policy, data, service, m, runId)
    yield
      cache.flush()
      summary

  /** The adjudicator of a run and the settings of it that the run manifest records. */
  final private case class ModelChoice(
      adjudicator: Adjudicator,
      parameters: Map[String, String] = Map.empty
  )

  private def configuredModel(
      llm: LlmProviderConfig,
      env: Map[String, String]
  ): Either[String, ModelChoice] =
    def section[A](s: ConfigSection[A]): Either[String, A] =
      ConfigLoader.loadSection(s, env).left.map(_.message)
    val key = env.getOrElse(ConfiguredAdjudicator.AnthropicKeyVariable, "")
    for
      limits <- section(RagLlmConfig)
      retry <- section(RetryPolicyConfig)
      adjudicator <- ConfiguredAdjudicator(
        llm,
        () => key,
        limits.maxOutputTokens,
        retry.baseDelayMs.toLong,
        retry.maxDelayMs.toLong
      ).left.map(e => s"--adjudicator llm is not available for ${llm.provider.wire}: $e")
      // Without a key every pair would end LLM_UNAVAILABLE, so the run does not start.
      _ <- Either.cond(
        key.trim.nonEmpty,
        (),
        s"--adjudicator llm needs ${ConfiguredAdjudicator.AnthropicKeyVariable}"
      )
    yield
      val apiVersion = llm match
        case LlmProviderConfig.Anthropic(settings) => Map("llm.apiVersion" -> settings.apiVersion)
        case _: LlmProviderConfig.Bedrock => Map.empty[String, String]
      ModelChoice(
        adjudicator,
        Map(
          "llm.provider" -> llm.provider.wire,
          "llm.maxOutputTokens" -> limits.maxOutputTokens.toString
        ) ++ apiVersion
      )

  /** Moves every staged output to its target, write-once: when any target exists with different
    * bytes, nothing is written and the run fails (a run ID never silently replaces earlier
    * decisions). Targets whose bytes are already identical are left untouched.
    *
    * @param outputs
    *   (target, staged file)
    */
  def commit(outputs: Vector[(Path, Path)]): Either[String, Unit] =
    val clashes = outputs.collect {
      case (target, staged) if Files.exists(target) && Files.mismatch(target, staged) != -1L =>
        target
    }
    if clashes.nonEmpty then
      Left(
        "refusing to overwrite existing output with different content: " +
          clashes.map(_.toString).mkString(", ") +
          " (the same run ID must reproduce the same bytes; choose a new --output-root)"
      )
    else
      outputs.foreach { (target, staged) =>
        if !Files.exists(target) then
          Option(target.getParent).foreach(Files.createDirectories(_))
          Files.move(staged, target)
      }
      Right(())

  // Unmappable characters are replaced, as by `String.getBytes`.
  private def writer(path: Path): Writer =
    new BufferedWriter(
      new OutputStreamWriter(Files.newOutputStream(path), StandardCharsets.UTF_8),
      1 << 16
    )

  /** One CSV line as [[ReviewQueue.csv]] writes it. */
  private def csvLine(fields: Vector[String]): String =
    fields.map(ReviewQueue.csvField).mkString("", ",", "\r\n")

  private val IndexColumns = Vector(
    "decision_id",
    "candidate_id",
    "kind",
    "left_ref",
    "right_ref",
    "match_path",
    "decision",
    "score",
    "confidence",
    "reason_codes"
  )

  /** Running totals of the summary. */
  final private class Totals:
    var pairs = 0
    var stats = ViewBuilder.PairStats(0, 0, 0, 0)
    var byKindAndOutcome = TreeMap.empty[String, Int]
    var byKindAndPath = TreeMap.empty[String, Int]
    var byKind = TreeMap.empty[String, Int]
    var unresolvedByKind = TreeMap.empty[String, Int]
    var pairsInBand = 0
    var adjudicated = 0
    var decidedByLlm = 0
    var answers = 0
    var modelVersions = Set.empty[String]
    var inputTokens = 0L
    var outputTokens = 0L

    private def bump(m: TreeMap[String, Int], k: String, by: Int = 1) =
      m.updated(k, m.getOrElse(k, 0) + by)

    def add(s: ViewBuilder.PairStats): Unit =
      stats = ViewBuilder.PairStats(
        stats.fromCandidates + s.fromCandidates,
        stats.fromExactOutcomesOnly + s.fromExactOutcomesOnly,
        stats.unknownRefs + s.unknownRefs,
        stats.skippedSameWork + s.skippedSameWork
      )

    def add(p: PairInput, r: DecisionResult): Unit =
      val kind = ReviewQueue.kindLabel(p.kind)
      val unresolved = r.decision.decision == MatchOutcome.UNRESOLVED
      pairs += 1
      byKindAndOutcome = bump(byKindAndOutcome, s"$kind/${r.decision.decision}")
      byKindAndPath = bump(byKindAndPath, s"$kind/${r.path}")
      byKind = bump(byKind, kind)
      unresolvedByKind = bump(unresolvedByKind, kind, if unresolved then 1 else 0)
      if r.decision.rulesFired.contains("SCORE_IN_LLM_BAND") then pairsInBand += 1
      if r.adjudication.isDefined then adjudicated += 1
      if r.path == MatchPath.LLM_ADJUDICATED && !unresolved then decidedByLlm += 1
      r.adjudication.filter(_.rawOutput.isDefined).foreach { a =>
        answers += 1
        modelVersions += a.modelVersion
        a.usage.foreach { u =>
          inputTokens += u.inputTokens
          outputTokens += u.outputTokens
        }
      }

  private def counts(m: TreeMap[String, Int]): ujson.Obj =
    ujson.Obj.from(m.toSeq.map((k, v) => k -> ujson.Num(v)))

  /** Decides every pair, one partition at a time, in pair order, handing each result to `emit`. */
  private def decideAll(data: Inputs, ctx: DecisionContext, totals: Totals)(
      emit: (PairInput, DecisionResult) => Unit
  ): Option[String] =
    var error = Option.empty[String]
    val keys = data.spill.keys.iterator
    while error.isEmpty && keys.hasNext do
      val key = keys.next()
      val partition = Phase4Data(
        works = Vector.empty,
        workNodes = Vector.empty,
        mentionNodes = Vector.empty,
        researcherNodes = Vector.empty,
        venues = Vector.empty,
        institutions = Vector.empty,
        candidates = data.spill.read(key),
        exactOutcomes = data.exactOutcomes,
        files = data.files,
        invalidRows = Map.empty
      )
      val (pairs, stats) = ViewBuilder.pairs(
        partition,
        data.views,
        (kind, left) => kind == key._1 && data.spill.partitionOf(kind, left) == key._2
      )
      totals.add(stats)
      val next = pairs.iterator
      while error.isEmpty && next.hasNext do
        val p = next.next()
        MatchPolicy.decide(p, ctx) match
          case Left(e) => error = Some(e)
          case Right(r) => emit(p, r)
    error

  private def execute(
      args: Args,
      policy: Policy,
      data: Inputs,
      service: Option[AdjudicationService],
      m: RunManifest,
      runId: String
  ): Either[String, String] =
    val outputs = Vector.newBuilder[(Path, Path)]
    var staged = 0
    def stage(target: Path): Path =
      staged += 1
      val file = data.staging.resolve(s"output-$staged")
      outputs += (target -> file)
      file
    def write(path: Path, text: String): Unit =
      Files.write(stage(path), text.getBytes(StandardCharsets.UTF_8))
    val ctx = DecisionContext(policy, runId, args.decidedAt, service)
    val runDir = args.outputRoot.resolve("run_id=" + runId.stripPrefix("run:"))
    val totals = Totals()
    // Results are kept only for the review queue, which selects over all of them.
    val entries = Vector.newBuilder[QueueEntry]
    val decisionFiles = MatchOutcome.values.toVector.map { o =>
      o -> writer(stage(runDir.resolve("decisions").resolve(o.toString.toLowerCase + ".jsonl")))
    }.toMap
    val index = writer(stage(runDir.resolve("decision-index.csv")))
    val error =
      try
        index.write(csvLine(IndexColumns))
        decideAll(data, ctx, totals) { (p, r) =>
          WireCodec.encodeValidated(r.decision) match
            case Left(e) => throw new IllegalStateException(s"invalid decision: $e")
            case Right(line) =>
              val w = decisionFiles(r.decision.decision)
              w.write(line)
              w.write("\n")
          index.write(
            csvLine(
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
          totals.add(p, r)
          if args.reviewQueue.isDefined then
            entries += QueueEntry(
              ReviewQueue.pairId(p),
              ReviewQueue.stratum(p, r, policy.thresholds),
              p,
              r
            )
        }
      finally
        decisionFiles.values.foreach(_.close())
        index.close()
    error match
      case Some(err) => Left(err)
      case None =>
        StableIds
          .canonicalManifestJson(m)
          .foreach(j =>
            write(runDir.resolve("run-manifest.json"), ujson.read(j).render(indent = 2) + "\n")
          )
        val queueSummary: ujson.Value = (args.reviewQueue, args.reviewKey, args.quotas) match
          case (Some(q), Some(k), Some(quotas)) =>
            val all = entries.result()
            val chosen = ReviewQueue.select(all, quotas)
            write(q, ReviewQueue.csv(ReviewQueue.QueueColumns, chosen.map(ReviewQueue.queueRow)))
            write(k, ReviewQueue.csv(ReviewQueue.KeyColumns, chosen.map(ReviewQueue.keyRow)))
            ujson.Obj(
              "queuePath" -> q.toString,
              "keyPath" -> k.toString,
              "requested" -> quotas.total,
              "available" -> all.size,
              "selected" -> chosen.size,
              "shortfall" -> math.max(0, quotas.total - chosen.size),
              "selectedByStratum" -> tally(chosen.map(_.stratum.toString)),
              "selectedByKind" -> tally(chosen.map(e => ReviewQueue.kindLabel(e.pair.kind)))
            )
          case _ => ujson.Null
        val summary = ujson.Obj(
          "runId" -> runId,
          "policyVersion" -> policy.policyVersion,
          "policyRevision" -> policy.policyRevision,
          "featureVersion" -> policy.parameters.featureVersion,
          "thresholds" -> ujson.Obj(
            "acceptThreshold" -> policy.thresholds.acceptThreshold,
            "rejectThreshold" -> policy.thresholds.rejectThreshold,
            "llmBandMin" -> policy.thresholds.llmBandMin,
            "llmBandMax" -> policy.thresholds.llmBandMax
          ),
          "cutoffs" -> ujson.Obj(
            "minSurnameSimilarity" -> policy.cutoffs.minSurnameSimilarity,
            "minSharedIdTitleSimilarity" -> policy.cutoffs.minSharedIdTitleSimilarity,
            "llmMinConfidence" -> policy.cutoffs.llmMinConfidence,
            "sources" -> ujson.Obj.from(
              policy.cutoffs.sources.toSeq.sorted.map((k, v) => k -> ujson.Str(v))
            ),
            "sourceSha256" -> policy.cutoffs.sourceSha256,
            "propertiesFile" -> args.policyProperties.toString
          ),
          "adjudicator" -> args.adjudicator,
          "adjudicationModelVersion" -> service
            .map(s => ujson.Str(s.modelVersion))
            .getOrElse(ujson.Null),
          "adjudicationPromptVersion" ->
            service.map(s => ujson.Str(s.promptVersion)).getOrElse(ujson.Null),
          "adjudicatorIsFake" -> (args.adjudicator == "fake"),
          "inputs" -> ujson.Obj(
            "files" -> data.files.size,
            "works" -> data.works,
            "matchCandidates" -> data.candidates,
            "exactIdentifierOutcomes" -> data.exactOutcomes.size,
            "researcherNodes" -> data.researcherNodes,
            // A run with an invalid row is refused at load.
            "invalidRows" -> ujson.Obj()
          ),
          "pairs" -> ujson.Obj(
            "total" -> totals.pairs,
            "fromMatchCandidates" -> totals.stats.fromCandidates,
            "fromExactOutcomesOnly" -> totals.stats.fromExactOutcomesOnly,
            "unknownRefs" -> totals.stats.unknownRefs,
            "skippedSameWorkMentions" -> totals.stats.skippedSameWork
          ),
          "decisionsByKindAndOutcome" -> counts(totals.byKindAndOutcome),
          "decisionsByKindAndPath" -> counts(totals.byKindAndPath),
          "unresolvedRateByKind" -> ujson.Obj.from(
            totals.byKind.toSeq.map { (k, n) =>
              k -> ujson.Num(totals.unresolvedByKind(k).toDouble / n)
            }
          ),
          "llmBand" -> ujson.Obj(
            "pairsInBand" -> totals.pairsInBand,
            // Cache hits are deliberately not reported here: they depend on cache state, and
            // summary.json must be identical for a warm and a cold cache (finding F8).
            "adjudicated" -> totals.adjudicated,
            "decidedByLlm" -> totals.decidedByLlm
          ),
          "reviewQueue" -> queueSummary,
          "outputDir" -> runDir.toString
        )
        // Only a model run reports these. They describe the answers used, cached or not, so they
        // are the same for a warm and a cold cache.
        if args.adjudicator == "llm" then
          summary("adjudicationProvider") = m.parameters("llm.provider")
          summary("adjudicationAnswers") = ujson.Obj(
            "count" -> totals.answers,
            "modelVersions" -> ujson.Arr.from(
              totals.modelVersions.toVector.sorted.map(ujson.Str(_))
            ),
            "inputTokens" -> totals.inputTokens.toDouble,
            "outputTokens" -> totals.outputTokens.toDouble
          )
        val text = summary.render(indent = 2)
        write(runDir.resolve("summary.json"), text + "\n")
        commit(outputs.result()).map(_ => text)

  private def tally(xs: Vector[String]): ujson.Obj =
    ujson.Obj.from(xs.groupBy(identity).toSeq.sortBy(_._1).map((k, v) => k -> ujson.Num(v.size)))
