package scholarchain.adversarial

import java.nio.charset.StandardCharsets
import java.util.concurrent.{Callable, Executors}
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.hadoop.dblp.{DblpParseFailure, DblpRawRecord, DblpRecordParser}

/** The DBLP parser now reuses one XML factory per thread. Nothing of one record (entities, errors,
  * encoding, namespaces) may reach the next one, on the same thread or on another.
  */
class DblpFactoryReuseSpec extends AnyFunSuite:
  import Adv.*

  private def parse(xml: String): Either[DblpParseFailure, DblpRawRecord] =
    DblpRecordParser.parseString(xml, entities)

  private def record(key: String, title: String): String =
    s"""<article key="$key"><author>Zoë 李</author><title>$title</title><year>2001</year></article>"""

  private val astral = "𝔘"

  private val good: Vector[String] = Vector(
    record("journals/u/1", s"Astral $astral and combining é"),
    record("journals/u/2", "RTL אב ‮ override and zero​width"),
    record("journals/u/3", "Numeric &#x1D518; &#946; and &amp;lt; stays escaped"),
    record("journals/u/4", "<![CDATA[a < b & &uuml; literal]]>"),
    record("journals/u/5", "DTD entity &uuml; resolved"),
    record("journals/u/6", "x" * 200000),
    """<article key="journals/u/7"><ns:author>pre fix</ns:author><title>T</title></article>"""
  )

  private val bad: Vector[String] = Vector(
    record("journals/b/1", "NUL \u0000 char"),
    record("journals/b/2", "vertical tab \u000B"),
    record("journals/b/3", "surrogate ref &#xD800;"),
    record("journals/b/4", "out of range &#x110000;"),
    record("journals/b/5", "lone ampersand & here"),
    record("journals/b/6", "unknown &nosuchentity; here"),
    """<article key="journals/b/7"><title>unterminated <![CDATA[ x</title></article>""",
    """<article key="a" key="b"><title>duplicate attribute</title></article>""",
    """<article key="journals/b/9"><title>two roots</title></article><article/>""",
    """<article key="journals/b/10"><title>""",
    "<<<>>>",
    ""
  )

  test("hostile records are rejected and never thrown") {
    bad.foreach(x => assert(parse(x).isLeft, x.take(120)))
  }

  test("Unicode survives exactly and CDATA is not re-expanded") {
    def title(x: String) = parse(x).fold(f => fail(f.toString), _.first("title").get)
    assert(title(good(0)) == s"Astral $astral and combining é")
    assert(title(good(2)) == s"Numeric $astral β and &lt; stays escaped")
    assert(title(good(4)) == "DTD entity ü resolved")
    assert(title(good(5)).length == 200000)
  }

  test("an internal DTD subset is never expanded and its entities do not persist") {
    val xxe = """<!DOCTYPE article [<!ENTITY leak SYSTEM "file:///etc/hostname">]>""" +
      record("journals/x/1", "&leak;")
    assert(parse(xxe).isLeft)
    val internal = """<!DOCTYPE article [<!ENTITY amp2 "INJECTED">]>""" +
      record("journals/x/2", "&amp2;")
    assert(parse(internal).isLeft)
    assert(parse(record("journals/x/3", "&amp2;")).isLeft)
    assert(parse(record("journals/x/4", "&leak;")).isLeft)
  }

  test("interleaved good and bad records on many threads parse like on a fresh thread") {
    def onFreshThread(x: String): Either[DblpParseFailure, DblpRawRecord] =
      val pool = Executors.newSingleThreadExecutor()
      try pool.submit((() => parse(x)): Callable[Either[DblpParseFailure, DblpRawRecord]]).get()
      finally { pool.shutdown(); () }
    val expected = good.map(onFreshThread)
    assert(expected.forall(_.isRight), expected.filter(_.isLeft))
    val pool = Executors.newFixedThreadPool(8)
    try
      val tasks = (0 until 8).map { t =>
        (() => {
          (0 until 120).count { i =>
            val g = (i + t) % good.size
            val broken = parse(bad((i * 7 + t) % bad.size))
            broken.isRight || parse(good(g)) != expected(g)
          }
        }): Callable[Int]
      }
      val wrong = pool.invokeAll(tasks.asJava).asScala.map(_.get()).sum
      assert(wrong == 0, s"$wrong records parsed differently under reuse")
    finally { pool.shutdown(); () }
  }

  test("strict decoding still rejects malformed bytes after earlier successful records") {
    val prefix = "<article key=\"journals/e/1\"><title>".getBytes(StandardCharsets.UTF_8)
    val suffix = "</title></article>".getBytes(StandardCharsets.UTF_8)
    val broken = prefix ++ Array(0xc3.toByte, 0x28.toByte) ++ suffix
    assert(parse(good.head).isRight)
    val r = DblpRecordParser.parse(broken, broken.length, StandardCharsets.UTF_8, entities)
    assert(r.isLeft, r)
    val latin = DblpRecordParser.parse(broken, broken.length, StandardCharsets.ISO_8859_1, entities)
    assert(latin.map(_.first("title")) == Right(Some("Ã(")), latin)
  }
