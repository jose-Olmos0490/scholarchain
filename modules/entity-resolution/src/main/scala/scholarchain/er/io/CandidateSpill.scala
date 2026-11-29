package scholarchain.er.io

import java.io.{BufferedWriter, OutputStreamWriter}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scholarchain.core.json.WireCodec
import scholarchain.core.model.*
import scholarchain.core.validation.RecordContract.given
import scholarchain.er.model.EntityView

/** Match candidates held on disk in `partitions` ranges of left refs per entity type, so that only
  * one range is in memory at a time. The ranges follow the pair order of [[ViewBuilder.pairs]]
  * (entity type name, then left ref): deciding the partitions in the order of [[keys]] and sorting
  * inside each one gives exactly the order of sorting all pairs at once. All candidates of one
  * pair fall in one partition and keep their input order.
  */
final class CandidateSpill(dir: Path, views: Map[String, EntityView], partitions: Int):
  require(partitions > 0, "partitions must be positive")

  // Range bounds only: the sorted view refs of each entity type, so ranges are about equal.
  private val refs: Map[MatchEntityType, Array[AnyRef]] =
    MatchEntityType.values.map { k =>
      k -> views.iterator
        .collect { case (ref, v) if v.kind == k => ref }
        .toVector
        .sorted
        .toArray[AnyRef]
    }.toMap

  private val writers = scala.collection.mutable.Map.empty[(MatchEntityType, Int), BufferedWriter]

  /** Every partition, in pair order. */
  val keys: Vector[(MatchEntityType, Int)] =
    for
      k <- MatchEntityType.values.toVector.sortBy(_.toString)
      i <- (0 until partitions).toVector
    yield (k, i)

  /** The partition of a pair; non-decreasing in `leftRef`. A ref without a view has one too. */
  def partitionOf(kind: MatchEntityType, leftRef: String): Int =
    val bounds = refs(kind)
    val found = java.util.Arrays.binarySearch(bounds, leftRef: AnyRef)
    val rank = if found >= 0 then found else -found - 1
    math.min(partitions - 1L, rank.toLong * partitions / math.max(1, bounds.length)).toInt

  private def file(key: (MatchEntityType, Int)): Path = dir.resolve(s"${key._1}-${key._2}.jsonl")

  def add(c: MatchCandidate, line: String): Unit =
    val key = (c.entityType, partitionOf(c.entityType, c.leftRef))
    val w = writers.getOrElseUpdate(
      key,
      new BufferedWriter(
        new OutputStreamWriter(Files.newOutputStream(file(key)), StandardCharsets.UTF_8)
      )
    )
    w.write(line)
    w.write('\n')

  /** Ends writing; call before [[read]]. */
  def close(): Unit =
    writers.values.foreach(_.close())

  /** The candidates of one partition, in the order they were added. */
  def read(key: (MatchEntityType, Int)): Vector[MatchCandidate] =
    val rows = Vector.newBuilder[MatchCandidate]
    if Files.exists(file(key)) then
      Phase4Input.foreachLine(file(key)) { line =>
        // The row passed this decode before it was written.
        rows += WireCodec
          .decode[MatchCandidate](line)
          .fold(e => throw new IllegalStateException(s"unreadable spilled candidate: $e"), identity)
      }
    rows.result()
