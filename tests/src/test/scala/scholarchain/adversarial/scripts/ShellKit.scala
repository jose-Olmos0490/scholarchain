package scholarchain.adversarial.scripts

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import java.security.MessageDigest
import scala.jdk.CollectionConverters.*
import scala.sys.process.{Process, ProcessLogger}
import scala.util.Using

/** Support for testing the operational shell scripts without ever executing one of them: single
  * functions and top-level blocks are cut out of the script text and run in a bash harness in which
  * every cloud or build command is a stub. The process environment is replaced, so no AWS setting
  * of the host reaches a harness.
  */
object ShellKit:

  /** The forked test JVM starts in the repository root. */
  val Repo: Path = Paths.get("").toAbsolutePath

  def scratch(name: String): Path =
    val base = Repo.resolve("tests/target/adv-scripts-scratch")
    Files.createDirectories(base)
    Files.createTempDirectory(base, name + "-")

  def read(p: Path): String = new String(Files.readAllBytes(p), StandardCharsets.UTF_8)

  def text(relative: String): String = read(Repo.resolve(relative))

  def write(p: Path, content: String): Path =
    Files.createDirectories(p.getParent)
    Files.write(p, content.getBytes(StandardCharsets.UTF_8))

  def sha256(p: Path): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(Files.readAllBytes(p))
      .map(b => f"${b & 0xff}%02x")
      .mkString

  def tree(p: Path): Vector[Path] =
    if !Files.exists(p) then Vector.empty
    else Using.resource(Files.walk(p))(_.iterator().asScala.toVector.sorted)

  final case class Result(exit: Int, out: String, err: String):
    def all: String = s"exit=$exit\n--- stdout\n$out\n--- stderr\n$err"

  def exec(
      command: Seq[String],
      env: Map[String, String] = Map.empty,
      stdin: String = "",
      cwd: Path = Repo
  ): Result =
    val out = new StringBuilder
    val err = new StringBuilder
    val logger = ProcessLogger(
      l => out.synchronized { out.append(l).append('\n'); () },
      l => err.synchronized { err.append(l).append('\n'); () }
    )
    val full = Vector(
      "env",
      "-i",
      "PATH=" + sys.env.getOrElse("PATH", "/usr/bin:/bin"),
      "LANG=C.UTF-8"
    ) ++ env.toVector.sorted.map((k, v) => s"$k=$v") ++ command
    val code = Process(full, cwd.toFile)
      .#<(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)))
      .!(logger)
    Result(code, out.toString, err.toString)

  /** The one match of `regex` (multi-line, dot matches newline) in `script`. */
  def cut(script: String, regex: String): String =
    ("(?ms)" + regex).r
      .findFirstIn(script)
      .getOrElse(throw new AssertionError(s"script block not found: $regex"))

  /** A shell function without a heredoc. */
  def function(script: String, name: String): String =
    if ("(?m)^" + name + "\\(\\) \\{.*\\}\\s*$").r.findFirstIn(script).isDefined then
      cut(script, "^" + name + "\\(\\) \\{[^\\n]*\\}\\s*?$")
    else cut(script, "^" + name + "\\(\\) \\{\\n.*?^\\}$")

  /** A shell function that ends with a Python heredoc. */
  def heredocFunction(script: String, name: String): String =
    cut(script, "^" + name + "\\(\\) \\{\\n.*?^PY\\n\\}$")

  /** The strict-mode preamble of the scripts plus their shared library. */
  def preamble: String =
    "set -euo pipefail\nIFS=$'\\n\\t'\n" +
      s"source '${Repo.resolve("scripts/lib/common.sh")}'\n" +
      "aws() { echo 'REAL-AWS-CALLED' >&2; exit 99; }\n" +
      "sbt() { echo 'REAL-SBT-CALLED' >&2; exit 99; }\n"

  def bash(program: String, env: Map[String, String] = Map.empty): Result =
    val dir = scratch("harness")
    val file = write(dir.resolve("harness.sh"), program)
    exec(Seq("bash", file.toString), env + ("HOME" -> dir.toString) + ("TMPDIR" -> dir.toString))

  def quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
