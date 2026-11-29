package scholarchain.adversarial.spark

import org.apache.spark.sql.{Encoders, Row}
import scholarchain.adversarial.spark.SparkAdv.*
import scholarchain.core.ids.{StableIds, TopicNamespace, WorkNamespace}
import scholarchain.core.json.WireCodec
import scholarchain.core.model.*
import scholarchain.core.schema.SchemaVersions
import scholarchain.spark.Schemas
import scholarchain.spark.graph.{GraphBuilder, GraphOutputs}

/** HAS_TOPIC edges: OpenAlex asserts them on OpenAlex works; the graph holds DBLP works only and
  * re-anchors an edge through a direct ACCEPTED work link (modules/spark/JOBS.md, job 1). Written
  * for the real-data observation of topic nodes with no has_topic edge.
  */
class SparkHasTopicAdvSpec extends SparkSuite:

  private val dblp = Work("topic-paper", Some(2012), Vector("Ann Topic", "Bo Topic"))
  private val openAlex = oaWorkId(7)
  private val crossref = ok(StableIds.workId(WorkNamespace.Doi, "10.1000/topic"))
  private val topic = ok(StableIds.topicId(TopicNamespace.OpenAlex, "T100"))
  private val missingTopic = ok(StableIds.topicId(TopicNamespace.OpenAlex, "T999"))

  private def hasTopicLine(from: String, to: String): String =
    val evidence = Vector(from)
    val policy = "hadoop-source-asserted-edges-v1"
    WireCodec.encode(
      GraphEdge(
        SchemaVersions.GraphEdge,
        ok(StableIds.graphEdgeId(EdgeType.HAS_TOPIC, from, to, policy, evidence)),
        from,
        EdgeType.HAS_TOPIC,
        to,
        Map("assertedBy" -> "openalex-topics"),
        policy,
        evidence,
        prov(SourceType.OPENALEX, "W7")
      )
    )

  private def link(a: String, b: String, outcome: MatchOutcome = MatchOutcome.ACCEPTED) =
    if a < b then decision(a, b, outcome) else decision(b, a, outcome)

  private def graph(decisions: Vector[String], to: String = topic): GraphOutputs =
    def frame(lines: Vector[String], schema: org.apache.spark.sql.types.StructType) =
      spark.read
        .schema(schema)
        .option("mode", "FAILFAST")
        .json(spark.createDataset(java.util.Arrays.asList(lines*))(Encoders.STRING))
    val topics = Vector(
      WireCodec.encode(
        Topic(SchemaVersions.Topic, topic, "Graph theory", None, prov(SourceType.OPENALEX, "T100"))
      )
    )
    val in = inputs(tables(Vector(dblp), decisions = decisions)).copy(
      topics = frame(topics, Schemas.Topic),
      graphEdges = frame(Vector(hasTopicLine(openAlex, to)), Schemas.GraphEdge)
    )
    GraphBuilder.build(spark, in, params())

  private def edges(out: GraphOutputs): Vector[Row] = out.hasTopic.collect().toVector

  private def topicRejects(out: GraphOutputs): Long =
    out.rejects.toJSON.collect().count(_.contains("HAS_TOPIC_TOPIC_MISSING")).toLong

  test("a direct ACCEPTED link re-anchors the OpenAlex edge onto the DBLP work, with evidence") {
    val d = link(dblp.workId, openAlex)
    val found = edges(graph(Vector(d)))
    assert(found.size == 1, found)
    assert(str(found.head, "fromId") == dblp.workId)
    assert(str(found.head, "toId") == topic)
    val decisionId = ujson.read(d)("decisionId").str
    assert(strs(found.head, "sourceEvidenceIds").contains(decisionId))
    assert(strs(found.head, "sourceEvidenceIds").size == 2)
  }

  test("without a work link the topic node stays and no has_topic edge is invented") {
    val out = graph(Vector.empty)
    assert(out.topics.count() == 1)
    assert(edges(out).isEmpty)
    assert(topicRejects(out) == 0)
  }

  test("links that were not accepted never carry a topic") {
    for outcome <- Seq(MatchOutcome.REJECTED, MatchOutcome.UNRESOLVED, MatchOutcome.CONFLICT) do
      val out = graph(Vector(link(dblp.workId, openAlex, outcome)))
      assert(edges(out).isEmpty, outcome)
  }

  test("an accepted chain through Crossref is not a direct link: no edge") {
    val onlyCrossref = graph(Vector(link(crossref, openAlex)))
    assert(edges(onlyCrossref).isEmpty)
    val chain = graph(Vector(link(dblp.workId, crossref), link(crossref, openAlex)))
    assert(edges(chain).isEmpty)
  }

  test("a linked edge to an unknown topic is a reject, not a dangling edge") {
    val out = graph(Vector(link(dblp.workId, openAlex)), to = missingTopic)
    assert(edges(out).isEmpty)
    assert(topicRejects(out) == 1)
  }
