package scholarchain.adversarial.scripts

import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import ShellKit.*

/** The raw-zone staging script: its local verification block, key check and upload loop, cut out of
  * the script and run against a directory-backed fake object store. The script itself is never
  * executed and no AWS command exists in the harness.
  */
class StageRawAdvSpec extends AnyFunSuite:

  private val script = text("scripts/stage-raw.sh")
  private val Snapshot = "2026-11-20"

  private val fakeStore =
    """aws_call() {
      |  local op="$2" key="" body="" inm="" sum="" a prefix=""
      |  shift 2
      |  while [[ $# -gt 0 ]]; do
      |    case "$1" in
      |      --key) key="$2"; shift 2 ;;
      |      --body) body="$2"; shift 2 ;;
      |      --prefix) prefix="$2"; shift 2 ;;
      |      --if-none-match) inm="$2"; shift 2 ;;
      |      --checksum-sha256) sum="$2"; shift 2 ;;
      |      *) shift ;;
      |    esac
      |  done
      |  printf '%s %s inm=%s sum=%s\n' "$op" "${key:-$prefix}" "$inm" "$sum" >>"$FAKE/calls.log"
      |  case "$op" in
      |    list-objects-v2)
      |      [[ -z "${FAIL_LIST:-}" ]] || return 255
      |      local found=""
      |      if [[ -z "${HIDE_LIST:-}" && -d "$FAKE/objects/$prefix" ]]; then
      |        found="$(cd "$FAKE/objects" && find "${prefix%/}" -type f | LC_ALL=C sort)"
      |      fi
      |      if [[ -n "$found" ]]; then printf '%s\n' "$found"; else echo None; fi ;;
      |    put-object)
      |      [[ -z "${FAIL_PUT:-}" || "$key" != *"$FAIL_PUT" ]] || return 255
      |      if [[ "$inm" == '*' && -e "$FAKE/objects/$key" ]]; then return 254; fi
      |      mkdir -p "$(dirname "$FAKE/objects/$key")" "$(dirname "$FAKE/sums/$key")"
      |      cp -- "$body" "$FAKE/objects/$key"
      |      printf '%s' "$sum" >"$FAKE/sums/$key" ;;
      |    head-object)
      |      if [[ -n "${CORRUPT_HEAD:-}" ]]; then echo "AAAA"; else cat "$FAKE/sums/$key"; echo; fi ;;
      |    *) echo "unexpected operation $op" >&2; return 99 ;;
      |  esac
      |}
      |""".stripMargin

  final private case class Staged(result: Result, store: Path):
    def calls: Vector[String] =
      val log = store.resolve("calls.log")
      if Files.exists(log) then read(log).linesIterator.toVector else Vector.empty
    def puts: Vector[String] = calls.filter(_.startsWith("put-object "))
    def objects: Vector[String] =
      val root = store.resolve("objects")
      tree(root).filter(Files.isRegularFile(_)).map(p => root.relativize(p).toString)

  private def stage(
      dataset: String,
      files: Seq[Path],
      snapshot: String = Snapshot,
      store: Path = scratch("store"),
      env: Map[String, String] = Map.empty
  ): Staged =
    val program = preamble + fakeStore +
      s"""DATASET=${quote(dataset)}
         |SNAPSHOT=${quote(snapshot)}
         |PREFIX="$$DATASET/snapshot=$$SNAPSHOT"
         |SAMPLES_DIR="$$SC_REPO_ROOT/datasets/samples"
         |SC_REGION=us-east-2
         |SC_PROFILE=""
         |ACCOUNT=""
         |BUCKET=fake-bucket
         |DRY_RUN=false
         |UPLOAD_TIMEOUT=60
         |MAX_PUT_BYTES=5368709120
         |declare -a FILES=(${files.map(f => quote(f.toString)).mkString(" ")})
         |""".stripMargin +
      Seq("check_name", "expected_sha256", "show_cmd", "run_aws", "put_new")
        .map(function(script, _))
        .mkString("", "\n", "\n") +
      cut(
        script,
        "^step \"verify the local files.*?^\\[\\[ \"\\$xml_count\" -le 1 \\]\\][^\\n]*\\n"
      ) +
      cut(script, "^step \"check that no target key.*?(?=^WORK=)") +
      cut(script, "^WORK=.*?(?=^if \\[\\[ \"\\$DRY_RUN\" == true \\]\\]; then\\n  step)") +
      "echo HARNESS-DONE\n"
    Staged(bash(program, env + ("FAKE" -> store.toString)), store)

  private def file(name: String, content: String, sidecar: Boolean = true): Path =
    val dir = scratch("src")
    val f = write(dir.resolve(name), content)
    if sidecar then write(dir.resolve(name + ".sha256"), s"${sha256(f)}  $name\n")
    f

  private def succeeded(s: Staged): Unit =
    assert(s.result.exit == 0 && s.result.out.contains("HARNESS-DONE"), s.result.all)

  private def refused(s: Staged, needle: String): Unit =
    assert(s.result.exit == 1, s.result.all)
    assert(s.result.err.contains(needle), s.result.all)
    assert(!s.result.out.contains("HARNESS-DONE"), s.result.all)
    assert(!s.result.err.contains("REAL-AWS-CALLED"), s.result.all)

  test("the script runs in strict mode with a null-safe IFS") {
    assert(script.linesIterator.contains("set -euo pipefail"))
    assert(script.linesIterator.contains("IFS=$'\\n\\t'"))
    assert(exec(Seq("bash", "-n", "scripts/stage-raw.sh")).exit == 0)
  }

  test("a verified file is uploaded with its sidecar, create-only and checksum-bound") {
    val f = file("works.jsonl", "{\"a\":\"Gödel 𝔘\"}\n")
    val s = stage("openalex", Seq(f))
    succeeded(s)
    val key = s"openalex/snapshot=$Snapshot/works.jsonl"
    assert(s.objects.toSet == Set(key, key + ".sha256"), s.objects)
    assert(read(s.store.resolve("objects/" + key + ".sha256")) == s"${sha256(f)}  works.jsonl\n")
    val b64 = java.util.Base64.getEncoder.encodeToString(
      java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f))
    )
    assert(s.puts.size == 2 && s.puts.forall(_.contains("inm=* ")), s.puts)
    assert(s.puts.head.endsWith(s"sum=$b64"), s.puts)
    assert(s.result.out.contains(s"STAGED $key sha256=${sha256(f)}"), s.result.all)
  }

  test("an existing data object or sidecar refuses the run before any upload") {
    for suffix <- Seq("", ".sha256") do
      val store = scratch("store")
      val old = write(store.resolve(s"objects/openalex/snapshot=$Snapshot/b.jsonl$suffix"), "OLD")
      val s = stage("openalex", Seq(file("a.jsonl", "a\n"), file("b.jsonl", "b\n")), store = store)
      refused(s, "refusing to overwrite")
      assert(s.puts.isEmpty, s.calls)
      assert(read(old) == "OLD")
  }

  test("an object created after the listing is not overwritten (conditional put)") {
    val store = scratch("store")
    val old = write(store.resolve(s"objects/openalex/snapshot=$Snapshot/a.jsonl"), "OLD")
    val s =
      stage("openalex", Seq(file("a.jsonl", "a\n")), store = store, env = Map("HIDE_LIST" -> "1"))
    refused(s, "nothing is overwritten")
    assert(read(old) == "OLD")
    assert(s.puts.size == 1, "the sidecar must not be written after a failed data put")
    assert(!s.result.out.contains("STAGED "), s.result.all)
  }

  test("a failed listing, a failed upload and a differing S3 checksum all fail the run") {
    val listing = stage("openalex", Seq(file("a.jsonl", "a\n")), env = Map("FAIL_LIST" -> "1"))
    refused(listing, "cannot list the raw bucket")
    assert(listing.puts.isEmpty)
    val second = stage(
      "openalex",
      Seq(file("a.jsonl", "a\n"), file("b.jsonl", "b\n")),
      env = Map("FAIL_PUT" -> "/b.jsonl")
    )
    refused(second, "upload failed")
    assert(second.result.out.contains("STAGED openalex/snapshot=2026-11-20/a.jsonl"))
    assert(!second.result.out.contains("b.jsonl sha256="), second.result.all)
    val corrupt = stage("openalex", Seq(file("a.jsonl", "a\n")), env = Map("CORRUPT_HEAD" -> "1"))
    refused(corrupt, "checksum")
    assert(!corrupt.result.out.contains("STAGED "), corrupt.result.all)
  }

  test("a second DBLP XML is refused under any key; other datasets only warn") {
    val store = scratch("store")
    write(store.resolve("objects/dblp/snapshot=2001-01-01/older.xml.gz"), "OLD")
    val dblp = stage("dblp", Seq(file("dblp.xml", "<dblp/>\n")), store = store)
    refused(dblp, "already holds a DBLP XML")
    assert(dblp.puts.isEmpty)
    val other = scratch("store")
    write(other.resolve("objects/openalex/snapshot=2001-01-01/older.jsonl"), "OLD")
    val s = stage("openalex", Seq(file("a.jsonl", "a\n")), store = other)
    succeeded(s)
    assert(s.result.err.contains("will also be read by the pipeline"), s.result.all)
  }

  test("verification is all or nothing: one bad file means no AWS call at all") {
    val good = file("a.jsonl", "a\n")
    val tampered = file("b.jsonl", "b\n")
    Files.write(tampered, "tampered\n".getBytes("UTF-8"))
    val noSum = file("c.jsonl", "c\n", sidecar = false)
    val otherName = file("d.jsonl", "d\n", sidecar = false)
    write(otherName.resolveSibling("d.jsonl.sha256"), s"${sha256(otherName)}  z.jsonl\n")
    val hashOnly = file("e.jsonl", "e\n", sidecar = false)
    write(hashOnly.resolveSibling("e.jsonl.sha256"), sha256(hashOnly) + "\n")
    val empty = file("f.jsonl", "")
    val cases = Seq(
      tampered -> "sha256 mismatch",
      noSum -> "no recorded sha256",
      otherName -> "no recorded sha256",
      hashOnly -> "no recorded sha256",
      empty -> "empty file"
    )
    cases.foreach { (bad, needle) =>
      val s = stage("openalex", Seq(good, bad))
      refused(s, needle)
      assert(s.calls.isEmpty, s"$bad: ${s.calls}")
    }
  }

  test("names the driver would ignore, unsafe names, wrong dates and duplicates are refused") {
    val cases = Seq(
      ("openalex", "a.json", "would ignore"),
      ("orcid", "a.jsonl", "would ignore"),
      ("dblp", "dblp.xml.zip", "would ignore"),
      ("openalex", "a b.jsonl", "unsafe file name"),
      ("openalex", "-rf.jsonl", "unsafe file name"),
      ("openalex", ".hidden.jsonl", "unsafe file name"),
      ("openalex", "w$(id).jsonl", "unsafe file name"),
      ("openalex", "w-2026-10-14.jsonl", "carries the date 2026-10-14")
    )
    cases.foreach { (dataset, name, needle) =>
      val s = stage(dataset, Seq(file(name, "x\n")))
      refused(s, needle)
      assert(s.calls.isEmpty, s"$name: ${s.calls}")
    }
    val twice = stage("openalex", Seq(file("a.jsonl", "1\n"), file("a.jsonl", "2\n")))
    refused(twice, "given twice")
    val twoXml = stage("dblp", Seq(file("a.xml", "1\n"), file("b.xml", "2\n")))
    refused(twoXml, "more than one DBLP XML")
    assert(twice.calls.isEmpty && twoXml.calls.isEmpty)
  }

  test("a missing path and a directory are refused") {
    val dir = scratch("src")
    refused(stage("openalex", Seq(dir.resolve("absent.jsonl"))), "not a file")
    refused(stage("openalex", Seq(dir)), "not a file")
  }

  test("every committed sample the dataset manifest declares for the run can be staged as is") {
    val listing = exec(
      Seq(
        "python3",
        "-I",
        "-c",
        "import yaml\n" +
          "d = yaml.safe_load(open('datasets/dataset-manifest.yaml'))\n" +
          "for n in d['selected_datasets']:\n" +
          "    for e in d['datasets'][n]['real_data_run_snapshots']:\n" +
          "        for f in e['files']:\n" +
          "            print(n, e['snapshot'], f['name'], f['sha256'])\n"
      )
    )
    assert(listing.exit == 0, listing.all)
    val declared = listing.out.linesIterator.map(_.split(' ')).toVector
    val samples =
      declared.filter(a => Files.exists(Repo.resolve(s"datasets/samples/${a(0)}/${a(2)}")))
    assert(samples.map(_(0)).toSet == Set("dblp", "openalex", "orcid", "crossref"), samples.size)
    samples.groupBy(a => (a(0), a(1))).foreach { case ((dataset, snapshot), rows) =>
      val paths = rows.map(a => Repo.resolve(s"datasets/samples/$dataset/${a(2)}"))
      rows.zip(paths).foreach((a, p) => assert(sha256(p) == a(3), s"manifest sha256 of $p"))
      val s = stage(dataset, paths, snapshot = snapshot)
      succeeded(s)
      assert(s.puts.size == 2 * rows.size, s.calls)
    }
  }
