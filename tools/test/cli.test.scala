//> using file ../project.scala
//> using dep org.scalameta::munit::1.3.4
//> using dep com.lihaoyi::os-lib:0.11.10

// CLI-CONTRACT tests: run each tool as a SUBPROCESS (`scala-cli run tools/<t>.scala -- <args>`) against
// fixtures generated in a temp dir, and assert exit code + stdout. Deliberately does NOT import the tools —
// that avoids the pre-monolith multi-@main clash AND tests the REAL command-line contract, so this suite
// stays valid across the planned monolith refactor (it is the golden "identical output before/after" net).
//
// Tool dir resolution (cwd-independent, config-in-ARGS not env — PRD: configInArgsNotEnv): a `-Dtt.tools=<dir>`
// property (passed as an explicit `scala-cli --java-prop tt.tools=<dir>` flag), else walk up from the cwd for a
// `tools/tt`. NO ambient env var. Run from the genscalator root:  scala-cli test tools
//   or from anywhere:  scala-cli test <root>/tools --java-prop tt.tools=<root>/tools

class CliSuite extends munit.FunSuite:

  private lazy val toolsDir: os.Path =
    sys.props.get("tt.tools").map(os.Path(_)).filter(d => os.exists(d / "tt")).getOrElse:
      Iterator.iterate(os.pwd)(_ / os.up).take(8)
        .find(d => os.exists(d / "tools" / "tt")).map(_ / "tools")
        .getOrElse(throw IllegalStateException(s"cannot locate tools/ (pass -Dtt.tools=<dir>); cwd=${os.pwd}"))

  // Parity mode (opt-in): -Dtt.native.bin=<path-to-native-dispatcher> runs every test through the
  // native-image binary (`<bin> <tool> <args...>`, the dispatcher contract) instead of a per-file
  // `scala-cli run` subprocess — the golden identical-output-before/after net for tt-graalify.
  private lazy val nativeBin: Option[os.Path] =
    sys.props.get("tt.native.bin").map(os.Path(_, os.pwd)).filter(os.exists)

  // ⚠ Windows: PATHEXT resolution is a SHELL feature and Java's ProcessBuilder does not do it, so a
  // bare "scala-cli" dies with CreateProcess error=2. The launcher installs scala-cli.bat. Same defect
  // deploy/buildnative.sc hit; this suite is simply the next process boundary to reach it.
  private val isWindows = System.getProperty("os.name", "").toLowerCase.contains("win")
  private val ScalaCli  = if isWindows then "scala-cli.bat" else "scala-cli"

  /** Normalise captured subprocess output: Windows println emits \r\n, and every expectation in this
    * suite is written with \n. Done at the ONE capture point rather than in 243 assertions. */
  private def normalizeEol(s: String): String = s.replace("\r\n", "\n").trim

  /** Stderr gets one more step than stdout: the build tool writes to it too (issue 050). Stripping the
    * toolchain's own lines is what lets `assertEquals(run(...), (0, "gs", ""))` below mean *the tool
    * wrote nothing* rather than *scala-cli happened to be quiet*. Applied to `err` ONLY — stdout is the
    * tool's own channel and must pass through untouched. See `ToolchainNoise`. */
  private def normalizeErr(s: String): String = normalizeEol(ToolchainNoise.strip(s))

  /** Escape a string for embedding inside a JSON string literal in a test payload.
    *
    * ⚠ Needed for PATHS. A Windows temp path is `C:\Users\RUNNER~1\AppData\...`, and dropping that raw
    * into `"transcript_path":"..."` produces JSON whose `\U`, `\A`, `\T` are not valid escapes. The
    * failure is quiet rather than loud: the surrounding object still parses, so the statusline renders
    * its other segments and only the PATH comes out mangled — the transcript file is never found and
    * the rot?/tired? segment simply does not appear, which reads as a broken tool rather than a broken
    * fixture.
    *
    * Same shape as `runStdin` above: the test was constructing input in a way the real caller never
    * does — Claude Code builds this JSON with an encoder, so production was never affected. */
  private def jsonEscape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

  /** Run a tool as a subprocess (scala-cli, or the native binary in parity mode); return (exit, stdout, stderr). */
  private def run(tool: String, args: String*): (Int, String, String) =
    val r = nativeBin match
      case Some(bin) =>
        os.proc(bin.toString, tool, args).call(check = false, stdout = os.Pipe, stderr = os.Pipe)
      case None =>
        os.proc(ScalaCli, "run", (toolsDir / s"$tool.scala").toString, "--", args)
          .call(check = false, stdout = os.Pipe, stderr = os.Pipe)
    (r.exitCode, normalizeEol(r.out.text()), normalizeErr(r.err.text()))

  /** Run a tool with its payload on STDIN, which is how the real caller feeds it.
    *
    * ⚠ Why this exists. statusline and guardcheck also accept their JSON as a positional argument, an
    * affordance their headers describe as "for testing", and the tests used it. That does not survive
    * Windows: a process there receives ONE command-line string, not an argv vector, so a payload
    * containing both spaces (`"Opus 4.8"`) and embedded double quotes has to be quoted and escaped on
    * the way out and re-split on the way in. It came back mangled, both tools degraded exactly as
    * designed — empty line, exit 0 — and that read as 21 unrelated assertion failures.
    *
    * The deeper point is not the quoting. It is that the tests were exercising a path the production
    * caller never takes: Claude Code pipes this JSON to stdin. The suite disagreed with reality and
    * only Windows charged for it. Feeding stdin fixes the platform bug and closes that gap at once.
    */
  private def runStdin(tool: String, stdinText: String, args: String*): (Int, String, String) =
    val r = nativeBin match
      case Some(bin) =>
        os.proc(bin.toString, tool, args)
          .call(check = false, stdin = stdinText, stdout = os.Pipe, stderr = os.Pipe)
      case None =>
        os.proc(ScalaCli, "run", (toolsDir / s"$tool.scala").toString, "--", args)
          .call(check = false, stdin = stdinText, stdout = os.Pipe, stderr = os.Pipe)
    (r.exitCode, normalizeEol(r.out.text()), normalizeErr(r.err.text()))

  /** The OTHER input that decides this suite's result, recorded beside the tools dir (issue 061).
    *
    * ⚠ WHY. `ScalaCli` is a bare name, so PATH picks the binary every assertion in this suite is made
    * against — ordinary shell behaviour, and not a defect. The defect was that nothing in a run's
    * output said which binary won. That cost a real exchange on issue 050: a green reading and a red
    * reading of the same suite, on the same commit, by two people, differing only on environment that
    * neither run described. Two installs on one machine is common (a package manager's and a
    * coursier launcher's), and they are not interchangeable — one is a ~140M native image, the other a
    * 1.2K shell script.
    *
    * NOT a guard. Any scala-cli on PATH is a legitimate thing to test against, so there is no wrong
    * answer to police and nothing here fails. The point is only that a pasted failure should be
    * interpretable without asking the reporter what their PATH was.
    *
    * Resolution reuses `WhichTool` rather than restating it: the toolbox already owns PATH lookup
    * (dir order, then PATHEXT within a dir — the shell's own order) and a second implementation here
    * would be precisely the drift class issue 061 is about. It also inherits that lookup's real-file
    * identity, so a merged-/usr box does not report one file as a phantom shadowed install
    * (issue 261011-which-merged-usr-duplicates).
    *
    * ⚠ IT CANNOT FAIL THE RUN. The whole body is guarded, not just the subprocesses: `pathDirs` calls
    * `Path.of` on every PATH entry, and a Windows entry containing a quote throws — inside `beforeAll`,
    * which aborts the entire suite. A diagnostic that kills the thing it is diagnosing is worse than no
    * diagnostic, so every failure degrades to a printed reason.
    *
    * EFFECTFUL: reads PATH, stats the hits, and runs the resolved binary twice (version, config). */
  private lazy val resolvedRunner: String =
    try nativeBin match
      case Some(bin) =>
        // In parity mode the binary's FRESHNESS is the thing that matters (issue 066), so its mtime
        // belongs here; scala-cli's version does not, because scala-cli is not in the loop at all.
        s"$bin  ${WhichTool.factsOf(bin.toNIO)}  (parity mode: scala-cli is not in the loop)"
      case None =>
        val hits = WhichTool.hitsFor(ScalaCli, WhichTool.pathDirs,
          WhichTool.pathExts(Option(System.getenv("PATHEXT")), WhichTool.isWindows))
        hits.headOption match
          case None => s"$ScalaCli — NOT FOUND on PATH (every subprocess below will fail)"
          case Some(p) =>
            // name the shadowed ones too: which install won is only interesting when there was a choice
            val shadowed = if hits.sizeIs > 1 then s"  (+${hits.size - 1} shadowed on PATH)" else ""
            s"$p  v${probe(p, "version", "--cli-version")}  ${WhichTool.factsOf(p)}$shadowed" +
              s"\n[CliSuite] suppress-warning.directives-in-multiple-files: ${suppressState(p)}"
    catch case t: Throwable =>
      s"could not resolve (${t.getClass.getSimpleName}: ${t.getMessage}) — the suite runs on regardless"

  /** Run the resolved binary for one fact. Capped and piped: an unbounded call in `beforeAll` would
    * hang the suite rather than report, and inherited stderr would scatter the toolchain's own chatter
    * through the banner. */
  private def probe(bin: java.nio.file.Path, args: String*): String =
    try
      val r = os.proc(bin.toString +: args).call(
        check = false, timeout = 15_000, stdout = os.Pipe, stderr = os.Pipe)
      val out = r.out.text().trim
      if out.nonEmpty then out else "(empty)"
    catch case t: Throwable => s"(unavailable: ${t.getClass.getSimpleName})"

  /** The third input that decides this suite's result, and the one that actually caused issue 050's
    * green/red split — a GLOBAL scala-cli config key, outside the repo, invisible in `scala-cli
    * version`, and mentioned by nothing a bug report would quote. `set` here means the advisory this
    * suite filters is suppressed before it is ever written. */
  private def suppressState(bin: java.nio.file.Path): String =
    probe(bin, "config", "suppress-warning.directives-in-multiple-files") match
      case "(empty)" => "unset (advisory is emitted, and filtered by ToolchainNoise)"
      case other     => s"$other (advisory suppressed at source)"

  // Announce the resolved tools dir ONCE, and fail fast on a stale/partial one. The ember records a
  // 6-file copy resolved via cwd walk-up that produced ~123 phantom failures; this turns that whole
  // confusing class into ONE clear message before any test runs (beforeAll throwing aborts the suite).
  override def beforeAll(): Unit =
    val toolFiles = os.list(toolsDir)
      .filter(p => os.isFile(p) && p.ext == "scala")
      .filter(p => os.read.lines(p).exists(_.startsWith("@main ")))
      .map(_.baseName).filterNot(_ == "dispatch").toSet
    println(s"[CliSuite] tools dir: $toolsDir — ${toolFiles.size} @main tool files, dispatch table expects ${Dispatch.verbs.size}")
    println(s"[CliSuite] runner:    $resolvedRunner")
    val missing = Dispatch.verbs.toSet -- toolFiles
    require(missing.isEmpty,
      s"STALE/partial tools dir: $toolsDir holds ${toolFiles.size} @main tool files but the dispatch table " +
        s"expects ${Dispatch.verbs.size}; missing ${missing.toVector.sorted.mkString("{", ", ", "}")}. " +
        "Likely the wrong dir resolved via cwd walk-up — pass -Dtt.tools=<abs tools>.")

  private val startedMs = System.currentTimeMillis

  /** Close by restating the runner NEXT TO the elapsed time, which is the pairing BR asked for on
    * issue 050: "recording, next to the timing, which binary won and what kind it is".
    *
    * The two belong on one line because the open question they answer is a comparison. This suite
    * spawns a subprocess per assertion, so per-invocation launcher cost is multiplied by a few
    * hundred — which is the standing hypothesis for why the same suite, same version, same repo was
    * timed at 220s on one machine and ~780s on another. Neither run recorded which binary it used or
    * what kind it was, so the hypothesis could not be tested from the reports that existed. One line
    * that carries elapsed time, path and kind together makes the next pair of reports comparable
    * without anyone having to ask. */
  override def afterAll(): Unit =
    val secs = (System.currentTimeMillis - startedMs) / 1000.0
    println(f"[CliSuite] $secs%.1fs elapsed, through $resolvedRunner")

  // --- text ---
  test("text count: number of regex matches") {
    val f = os.temp(contents = "foo\nbar\nfoo baz foo\n", suffix = ".txt")
    try
      val (code, out, _) = run("text", "count", f.toString, "foo")
      assertEquals(code, 0)
      assertEquals(out, "3")
    finally os.remove(f)
  }
  test("text match: prints matching lines, skips non-matches") {
    val f = os.temp(contents = "alpha\nBETA\ngamma\n", suffix = ".txt")
    try
      val (_, out, _) = run("text", "match", f.toString, "a")
      assert(clue(out).contains("alpha"))
      assert(clue(out).contains("gamma"))
      assert(!clue(out).contains("BETA")) // no lowercase 'a'
    finally os.remove(f)
  }
  test("text cols: extract 1-based fields, tab-joined") {
    val f = os.temp(contents = "a,b,c\n1,2,3\n", suffix = ".csv")
    try
      val (_, out, _) = run("text", "cols", f.toString, ",", "1", "3")
      assert(clue(out).contains("a\tc"))
      assert(clue(out).contains("1\t3"))
    finally os.remove(f)
  }
  test("text grepr: recurse, honour extension filter") {
    val d = os.temp.dir()
    try
      os.write(d / "hit.scala", "val target = 1\n")
      os.write(d / "skip.txt", "target\n") // wrong extension → ignored
      val (_, out, _) = run("text", "grepr", d.toString, ".scala", "target")
      assert(clue(out).contains("hit.scala"))
      assert(!clue(out).contains("skip.txt"))
    finally TestFs.removeAllForce(d)
  }
  // --- doc ---
  test("doc: prints a doc verbatim by name (tries .txt/.md)") {
    val d = os.temp.dir()
    try
      os.write(d / "hello.txt", "line one\nline two\n")
      val (code, out, _) = run("doc", "--docs", d.toString, "hello")
      assertEquals(code, 0)
      assertEquals(out, "line one\nline two")
    finally TestFs.removeAllForce(d)
  }
  test("doc: bare (no name) lists md/txt docs, skips others") {
    val d = os.temp.dir()
    try
      os.write(d / "a.md", "x")
      os.write(d / "b.txt", "y")
      os.write(d / "skip.log", "z")
      val (code, out, _) = run("doc", "--docs", d.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("a.md"))
      assert(clue(out).contains("b.txt"))
      assert(!clue(out).contains("skip.log"))
    finally TestFs.removeAllForce(d)
  }
  test("doc: unknown name exits 2 with a message") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("doc", "--docs", d.toString, "nope")
      assertEquals(code, 2)
      assert(clue(err).contains("no such doc"))
    finally TestFs.removeAllForce(d)
  }
  test("doc: rejects a traversal / path name") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("doc", "--docs", d.toString, "../secret")
      assertEquals(code, 2)
      assert(clue(err).contains("invalid"))
    finally TestFs.removeAllForce(d)
  }

  // --- mode (declared joint state-of-mind) ---
  test("mode: add (idempotent) then list shows one per line, in order") {
    val d = os.temp.dir()
    try
      val f = (d / "modes").toString
      run("mode", "--file", f, "add", "hot-harvest")
      run("mode", "--file", f, "add", "hot-harvest") // idempotent: no duplicate
      run("mode", "--file", f, "add", "token-spend")
      val (code, out, _) = run("mode", "--file", f)
      assertEquals(code, 0)
      assertEquals(out, "hot-harvest\ntoken-spend")
    finally TestFs.removeAllForce(d)
  }
  test("mode: rm removes one label; clear empties") {
    val d = os.temp.dir()
    try
      val f = (d / "modes").toString
      run("mode", "--file", f, "add", "a")
      run("mode", "--file", f, "add", "b")
      run("mode", "--file", f, "rm", "a")
      val (_, out1, _) = run("mode", "--file", f)
      assertEquals(out1, "b")
      run("mode", "--file", f, "clear")
      val (_, out2, _) = run("mode", "--file", f)
      assertEquals(out2, "(no active modes)")
    finally TestFs.removeAllForce(d)
  }
  test("mode: invalid label (spaces) exits 2") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("mode", "--file", (d / "modes").toString, "add", "has space")
      assertEquals(code, 2)
      assert(clue(err).contains("invalid label"))
    finally TestFs.removeAllForce(d)
  }

  // --- statusline mode line ---
  test("statusline --mode-line: renders declared modes as a second line") {
    val d = os.temp.dir()
    try
      val f = (d / "modes").toString
      run("mode", "--file", f, "add", "hot-harvest")
      val (code, out, _) = run("statusline", "--no-status", "--mode-line", "--modes-file", f, "{}")
      assertEquals(code, 0)
      assert(clue(out).contains("gs mode set"))
      assert(clue(out).contains("hot-harvest"))
      assert(!clue(out).contains(" & ")) // one mode -> no separator
    finally TestFs.removeAllForce(d)
  }
  test("statusline: no --mode-line means no mode line") {
    val (code, out, _) = run("statusline", "{}")
    assertEquals(code, 0)
    assert(!clue(out).contains(" & "))
  }

  test("text context: prints a match with N lines of context, excludes beyond N") {
    val f = os.temp(contents = "l1\nl2\nNEEDLE\nl4\nl5\n", suffix = ".txt")
    try
      val (code, out, _) = run("text", "context", f.toString, "NEEDLE", "1")
      assertEquals(code, 0)
      assert(clue(out).contains("NEEDLE"))
      assert(clue(out).contains("l2")) // 1 before
      assert(clue(out).contains("l4")) // 1 after
      assert(!clue(out).contains("l1")) // 2 before — outside N=1
      assert(!clue(out).contains("l5")) // outside
    finally os.remove(f)
  }
  test("text context: separates non-contiguous match groups with --") {
    val f = os.temp(contents = "HIT\nx\nx\nx\nx\nHIT\n", suffix = ".txt")
    try
      val (_, out, _) = run("text", "context", f.toString, "HIT", "1")
      assert(clue(out).contains("--")) // two groups with a gap between
    finally os.remove(f)
  }
  test("text with no args prints usage (does not crash)") {
    val (code, out, _) = run("text")
    assert(clue(out).toLowerCase.contains("count")) // usage lists subcommands
    assertEquals(code, 2) // issue 261011: a usage after a parse failure never exits 0
  }
  // Issue 261011: a wished-for flag must be refused, never dropped into a normal-looking answer.
  test("unknown flags are refused with exit 2 and named on stderr (chrono, which, text)") {
    val f = os.temp(contents = "0 0\n", suffix = ".txt")
    try
      for (cmd, name) <- Seq(
          (Seq("chrono", "now", "--utc"), "--utc"),
          (Seq("chrono", "report", "--bogus"), "--bogus"),
          (Seq("which", "ls", "--bogus"), "--bogus"),
          (Seq("text", "count", f.toString, "0", "--bogus"), "--bogus"),
          (Seq("text", "context", f.toString, "0", "--bogus"), "--bogus")) do
        val (code, _, err) = run(cmd.head, cmd.tail*)
        assertEquals(code, 2, s"${cmd.mkString(" ")} should exit 2")
        assert(clue(err).contains(name), s"${cmd.mkString(" ")} should name $name on stderr")
      val (code, out, _) = run("text", "count", f.toString, "0")
      assertEquals((code, out.trim), (0, "2")) // the flagless call still works
    finally os.remove(f)
  }
  test("text grepr warns (stderr) on a grep-BRE escaped pipe — the Java-regex silent-empty footgun") {
    val d = os.temp.dir()
    try
      os.write(d / "f.scala", "alpha\nbeta\n")
      val (_, _, err) = run("text", "grepr", d.toString, ".scala", "alpha\\|beta") // grep-BRE `\|`
      assert(clue(err).contains("grep-BRE"))
      assert(clue(err).contains("Java regex"))
    finally TestFs.removeAllForce(d)
  }
  test("text count reads UTF-8 (Swedish å/ä/ö not mangled) — regression for the latin1 bug") {
    val f = os.temp(contents = "Björn\nRegnell\n", suffix = ".txt")
    try
      // The pattern is the ASCII regex escape for ö, so this tests FILE decoding only, on every
      // platform; the non-ASCII ARGUMENT has its own test below (issue 261207-windows-nonascii-argv).
      val (code, out, _) = run("text", "count", f.toString, "\\u00f6")
      assertEquals(code, 0)
      assertEquals(out, "1") // read as latin1 the UTF-8 ö byte-pair would NOT match the char 'ö' → 0
    finally os.remove(f)
  }
  test("a non-ASCII ARGUMENT reaches the tool intact") {
    assume(!isWindows, "issue 261207-windows-nonascii-argv: the Windows native exe mangles non-ASCII argv")
    val f = os.temp(contents = "Björn\nRegnell\n", suffix = ".txt")
    try
      val (code, out, _) = run("text", "count", f.toString, "ö")
      assertEquals((code, out), (0, "1"))
    finally os.remove(f)
  }
  test("text match preserves UTF-8 Swedish characters in its output (no mojibake)") {
    val f = os.temp(contents = "Björn\nabc\n", suffix = ".txt")
    try
      val (_, out, _) = run("text", "match", f.toString, "B")
      assert(clue(out).contains("Björn")) // not "BjÃ¶rn"
    finally os.remove(f)
  }

  // --- files ---
  test("files --count: counts files by extension") {
    val d = os.temp.dir()
    try
      os.write(d / "a.scala", "x")
      os.write(d / "b.scala", "y")
      os.write(d / "c.txt", "z")
      val (_, out, _) = run("files", d.toString, ".scala", "--count")
      assert(clue(out).contains("2 files"))
    finally TestFs.removeAllForce(d)
  }
  test("files with content regex: filters by body match") {
    val d = os.temp.dir()
    try
      os.write(d / "yes.scala", "has NEEDLE here")
      os.write(d / "no.scala", "nothing")
      val (_, out, _) = run("files", d.toString, ".scala", "NEEDLE")
      assert(clue(out).contains("1 files"))
      assert(clue(out).contains("yes.scala"))
    finally TestFs.removeAllForce(d)
  }

  test("files prunes hidden subtrees like its sibling find; --all includes them (issue-017)") {
    // Before the shared walker, tt files had NO pruning at all: a .scala-build cache dominated
    // every scan (253 of 258 hits measured on this repo) and generated build copies listed as
    // plain sources. The siblings now share Lib.walkPruned, so they cannot drift apart.
    val d = os.temp.dir()
    try
      os.write(d / "real.scala", "object A")
      os.makeDir(d / ".scala-build")
      os.write(d / ".scala-build" / "generated.scala", "object B")
      os.write(d / ".hidden.scala", "object C")
      val (_, out, _) = run("files", d.toString, ".scala")
      assert(clue(out).contains("1 files"))
      assert(clue(out).contains("real.scala"))
      assert(!clue(out).contains("generated.scala"))
      val (_, outAll, _) = run("files", d.toString, ".scala", "--all", "--count")
      assert(clue(outAll).contains("3 files"))
    finally TestFs.removeAllForce(d)
  }
  // issue-017 enhancement half: curated skip-set + repeatable --exclude, exclusion always DISCLOSED.
  test("files skips curated build dirs by default and discloses it on the count line (issue-017)") {
    val d = os.temp.dir()
    try
      os.write(d / "real.scala", "object A")
      os.makeDir.all(d / "target")
      os.write(d / "target" / "translations-GENERATED.scala", "object B")
      os.makeDir.all(d / "node_modules" / "pkg")
      os.write(d / "node_modules" / "pkg" / "index.scala", "object C")
      val (code, out, _) = run("files", d.toString, ".scala")
      assertEquals(code, 0)
      assert(clue(out).contains("1 files (2 excluded: node_modules, target)"))
      assert(clue(out).contains("real.scala"))
      assert(!clue(out).contains("GENERATED"))
      assert(!clue(out).contains("index.scala"))
      // --all restores everything, plain line again
      val (_, outAll, _) = run("files", d.toString, ".scala", "--all", "--count")
      assert(clue(outAll).contains("3 files"))
      assert(!clue(outAll).contains("excluded"))
    finally TestFs.removeAllForce(d)
  }
  test("files --exclude glob drops a whole subtree with disclosure (issue-017)") {
    val d = os.temp.dir()
    try
      os.makeDir.all(d / "src")
      os.write(d / "src" / "a.scala", "object A")
      os.makeDir.all(d / "seeds")
      os.write(d / "seeds" / "b.scala", "object B")
      val (_, out, _) = run("files", d.toString, ".scala", "--exclude", "seeds/**")
      assert(clue(out).contains("1 files (1 excluded: seeds/**)"))
      assert(clue(out).contains("a.scala"))
      assert(!clue(out).contains("b.scala"))
    finally TestFs.removeAllForce(d)
  }
  test("files: nested curated dirs are pruned and disclosed once by name (issue-017)") {
    val d = os.temp.dir()
    try
      os.makeDir.all(d / "src")
      os.write(d / "src" / "Main.scala", "object M")
      os.makeDir.all(d / "project" / "target")
      os.write(d / "project" / "target" / "active.json", "{}")
      os.makeDir.all(d / "target")
      os.write(d / "target" / "x.json", "{}")
      val (_, out, _) = run("files", d.toString, ".json", "--count")
      assert(clue(out).contains("0 files (2 excluded: target)")) // two pruned subtrees, one distinct name
    finally TestFs.removeAllForce(d)
  }
  test("files: plain count line when nothing was excluded; flag errors exit 2 (issue-017)") {
    val d = os.temp.dir()
    try
      os.write(d / "a.scala", "x")
      os.write(d / "b.scala", "y")
      val (_, out, _) = run("files", d.toString, ".scala", "--count")
      assert(clue(out).contains("2 files"))
      assert(!clue(out).contains("excluded"))
      val (code1, _, err1) = run("files", d.toString, ".scala", "--exclude")
      assertEquals(code1, 2)
      assert(clue(err1).contains("--exclude needs a glob"))
      val (code2, _, err2) = run("files", d.toString, ".scala", "--exclude", "[")
      assertEquals(code2, 2)
      assert(clue(err2).contains("bad --exclude glob"))
    finally TestFs.removeAllForce(d)
  }

  // --- find (typed safe enumeration, read-half) ---
  private def findFixture(): os.Path =
    val d = os.temp.dir()
    os.write(d / "a.scala", "x")
    os.write(d / "b.scala", "y")
    os.write(d / "c.txt", "z")
    os.makeDir(d / "sub")
    os.write(d / "sub" / "deep.scala", "q")
    d

  test("find --ext + default type f: recurses, counts regular files by extension") {
    val d = findFixture()
    try
      val (_, out, _) = run("find", d.toString, "--ext", ".scala", "--count")
      assert(clue(out).contains("3 matches"))
      assert(!clue(out).contains("a.scala"))            // --count suppresses the path list
      val (_, out2, _) = run("find", d.toString, "--count")
      assert(clue(out2).contains("4 matches"))          // every regular file: a, b, c.txt, sub/deep
    finally TestFs.removeAllForce(d)
  }
  test("find --name: filters by filename glob") {
    val d = findFixture()
    try
      val (_, out, _) = run("find", d.toString, "--name", "*.scala")
      assert(clue(out).contains("3 matches"))
      assert(clue(out).contains("deep.scala"))
      val (_, out2, _) = run("find", d.toString, "--name", "a.scala", "--count")
      assert(clue(out2).contains("1 matches"))
    finally TestFs.removeAllForce(d)
  }
  test("find --type d: lists directories including the root") {
    val d = findFixture()
    try
      val (_, out, _) = run("find", d.toString, "--type", "d", "--count")
      assert(clue(out).contains("2 matches"))           // root + sub
    finally TestFs.removeAllForce(d)
  }
  test("find --max-depth: bounds the descent") {
    val d = findFixture()
    try
      val (_, out, _) = run("find", d.toString, "--ext", ".scala", "--max-depth", "1", "--count")
      assert(clue(out).contains("2 matches"))           // sub/deep.scala (depth 2) is excluded
    finally TestFs.removeAllForce(d)
  }
  test("find --max-depth semantics agree for --type f and --type d (issue-014)") {
    // GNU-find accounting on one fixture: root = depth 0, entries directly inside it = depth 1.
    // Pinned for BOTH types because the defect was an asymmetry: boundary-depth directories were
    // delivered to visitFile, leaking into --type f output and missing from --type d.
    val d = os.temp.dir()
    try
      os.write(d / "f1.md", "x")
      os.write(d / "f2.md", "y")
      os.makeDir(d / "s1")
      os.makeDir(d / "s2")
      os.makeDir(d / "s1" / "inner")
      val (_, d0, _) = run("find", d.toString, "--type", "d", "--max-depth", "0", "--count")
      assert(clue(d0).contains("1 matches"))            // the root itself (root = 0)
      val (_, d1, _) = run("find", d.toString, "--type", "d", "--max-depth", "1", "--count")
      assert(clue(d1).contains("3 matches"))            // root + s1 + s2
      val (_, d2, _) = run("find", d.toString, "--type", "d", "--max-depth", "2", "--count")
      assert(clue(d2).contains("4 matches"))            // + s1/inner
      val (_, f1, _) = run("find", d.toString, "--type", "f", "--max-depth", "1")
      assert(clue(f1).contains("2 matches"))            // f1.md + f2.md — and no directory leak:
      assert(!clue(f1).contains("s1"))
      val (_, f0, _) = run("find", d.toString, "--type", "f", "--max-depth", "0", "--count")
      assert(clue(f0).contains("0 matches"))            // the root is not a regular file
    finally TestFs.removeAllForce(d)
  }
  test("find on a nonexistent root: exit 2, no such path") {
    val d = findFixture()
    try
      val (code, _, err) = run("find", (d / "nope").toString)
      assertEquals(code, 2)
      assert(clue(err).contains("no such path"))
    finally TestFs.removeAllForce(d)
  }
  test("files on a nonexistent root: exit 2, find's wording — a typo is not a true negative (issue 031)") {
    val d = findFixture()
    try
      val (code, _, err) = run("files", (d / "nope").toString, ".scala")
      assertEquals(code, 2)
      assert(clue(err).contains("no such path"))
    finally TestFs.removeAllForce(d)
  }
  test("files on a file root: exit 2, not a directory (issue 031)") {
    val d = findFixture()
    try
      val (code, _, err) = run("files", (d / "a.scala").toString, ".scala")
      assertEquals(code, 2)
      assert(clue(err).contains("not a directory"))
    finally TestFs.removeAllForce(d)
  }
  test("files on an existing empty dir still reports 0 files, exit 0 (the true negative survives 031)") {
    val d = os.temp.dir()
    try
      val (code, out, _) = run("files", d.toString, ".scala")
      assertEquals(code, 0)
      assert(clue(out).contains("0 files"))
    finally TestFs.removeAllForce(d)
  }
  test("text verbs on a missing file: classified error, exit 2, no stack trace (issue 027)") {
    val d = os.temp.dir()
    try
      val missing = (d / "nope.md").toString
      for args <- List(
          List("count", missing, "x"), List("match", missing, "x"), List("context", missing, "x"),
          List("freq", missing, "x"), List("cols", missing, ",", "1"))
      do
        val (code, _, err) = run("text", args*)
        assertEquals(clue(code), 2, clue(args.mkString(" ")))
        assert(clue(err).contains("not a readable file"), clue(args.head))
        assert(!clue(err).contains("Exception in thread"), clue(args.head))
    finally TestFs.removeAllForce(d)
  }
  test("text count on a directory: distinct is-a-directory reason, exit 2 (issue 027)") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("text", "count", d.toString, ".")
      assertEquals(code, 2)
      assert(clue(err).contains("is a directory"))
      assert(!clue(err).contains("Exception in thread"))
    finally TestFs.removeAllForce(d)
  }
  test("find --help: elaborate help, exit 0") {
    val (code, out, _) = run("find", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("tt find"))
    assert(clue(out).contains("read-half"))
  }
  test("find skips hidden entries by default; --all includes them") {
    val d = os.temp.dir()
    try
      os.write(d / "visible.scala", "x")
      os.makeDir(d / ".hidden")
      os.write(d / ".hidden" / "buried.scala", "y")
      os.write(d / ".dotfile.scala", "z")
      val (_, out, _) = run("find", d.toString, "--ext", ".scala", "--count")
      assert(clue(out).contains("1 matches"))         // only visible.scala (hidden dir + dotfile skipped)
      val (_, outAll, _) = run("find", d.toString, "--ext", ".scala", "--all", "--count")
      assert(clue(outAll).contains("3 matches"))       // + .hidden/buried.scala + .dotfile.scala
    finally TestFs.removeAllForce(d)
  }
  // issue-017 enhancement half on the find side (shared walker, so behaviour mirrors files).
  test("find skips curated build dirs by default and discloses it on the matches line (issue-017)") {
    // The issue's own misleading case: the ONLY .json is a build artifact.
    val d = os.temp.dir()
    try
      os.makeDir.all(d / "src")
      os.write(d / "src" / "Main.scala", "object M")
      os.makeDir.all(d / "project" / "target")
      os.write(d / "project" / "target" / "active.json", "{}")
      val (_, out, _) = run("find", d.toString, "--ext", ".json")
      assert(clue(out).contains("0 matches (1 excluded: target)"))
      val (_, outAll, _) = run("find", d.toString, "--ext", ".json", "--all", "--count")
      assert(clue(outAll).contains("1 matches"))
      assert(!clue(outAll).contains("excluded"))
    finally TestFs.removeAllForce(d)
  }
  test("find --exclude glob prunes the subtree root early, with disclosure (issue-017)") {
    val d = os.temp.dir()
    try
      os.write(d / "a.md", "x")
      os.makeDir.all(d / "seeds" / "deep")
      os.write(d / "seeds" / "deep" / "b.md", "y")
      val (_, out, _) = run("find", d.toString, "--ext", ".md", "--exclude", "seeds/**")
      assert(clue(out).contains("1 matches (1 excluded: seeds/**)"))
      assert(!clue(out).contains("b.md"))
      // the directory `seeds` itself is pruned by the trailing-double-star prefix rule
      val (_, outD, _) = run("find", d.toString, "--type", "d", "--exclude", "seeds/**", "--count")
      assert(clue(outD).contains("1 matches (1 excluded: seeds/**)")) // just the root survives
    finally TestFs.removeAllForce(d)
  }
  test("find plain matches line when nothing excluded (no-noise regression, issue-017)") {
    val d = findFixture()
    try
      val (_, out, _) = run("find", d.toString, "--ext", ".scala", "--count")
      assert(clue(out).contains("3 matches"))
      assert(!clue(out).contains("excluded"))
    finally TestFs.removeAllForce(d)
  }

  // --- which (typed "what is this command?"; born from the command -v guard stall 2026-07-24) ---
  test("which: a bash builtin resolves honestly, exit 0") {
    val (code, out, _) = run("which", "cd")
    assertEquals(code, 0)
    assert(clue(out).contains("bash builtin"))
  }
  test("which: an unknown name exits 2 and says not found") {
    val (code, out, _) = run("which", "zzz-no-such-command-zzz")
    assertEquals(code, 2)
    assert(clue(out).contains("not found in PATH"))
  }
  test("which: a '/' name is inspected as a path — script kind, shebang line shown") {
    val d = os.temp.dir()
    try
      val f = d / "myscript"
      os.write(f, "#!/usr/bin/env bash\necho hi\n")
      val (code, out, _) = run("which", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("script"))
      assert(clue(out).contains("#!/usr/bin/env bash"))
    finally TestFs.removeAllForce(d)
  }
  test("which --help: elaborate help, exit 0") {
    val (code, out, _) = run("which", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("tt which"))
    assert(clue(out).contains("never runs the target"))
  }
  test("WhichTool.kindOf: magic-byte classification (PURE)") {
    assertEquals(WhichTool.kindOf(Array(0x7f, 'E', 'L', 'F', 2).map(_.toByte)), "ELF binary (64-bit)")
    assertEquals(WhichTool.kindOf("#!/bin/sh\nbody".getBytes), "script  #!/bin/sh")
    assertEquals(WhichTool.kindOf("plain words\n".getBytes), "text (no shebang)")
    assertEquals(WhichTool.kindOf(Array.emptyByteArray), "empty file")
    assertEquals(WhichTool.kindOf(Array(0x00, 0x01).map(_.toByte)), "data (unknown magic)")
  }
  test("WhichTool.chainOf: follows a relative symlink hop; cycle-guarded") {
    val d = os.temp.dir()
    try
      os.write(d / "real", "x")
      java.nio.file.Files.createSymbolicLink((d / "link").toNIO, java.nio.file.Path.of("real"))
      // NIO paths, not strings: os.Path renders `C:/…` on Windows, java.nio `C:\…` (v0.10.4 release build)
      assertEquals(WhichTool.chainOf((d / "link").toNIO).map(_.toString), Vector((d / "real").toNIO.toString))
      assertEquals(WhichTool.chainOf((d / "real").toNIO), Vector.empty) // not a link -> no hops
    finally TestFs.removeAllForce(d)
  }
  test("WhichTool.human: size formatting") {
    assertEquals(WhichTool.human(512L), "512B")
    assertEquals(WhichTool.human(3175L), "3.1K")
    assertEquals(WhichTool.human(142_000_000L), "135.4M")
  }

  // --- limit (human-DECLARED usage limits; born from the f5 gap 2026-07-24) ---
  test("limit: set + list roundtrip via --file; ~ marks declared") {
    val d = os.temp.dir()
    try
      val f = (d / "limits.json").toString
      val (c1, out1, _) = run("limit", "--file", f, "set", "f5", "84", "--resets-in", "3d20h")
      assertEquals(c1, 0)
      assert(clue(out1).contains("declared f5 ~84%"))
      val (c2, out2, _) = run("limit", "--file", f)
      assertEquals(c2, 0)
      assert(clue(out2).contains("f5"))
      assert(clue(out2).contains("~84%"))
      assert(clue(out2).contains("3d left"))
    finally TestFs.removeAllForce(d)
  }
  test("limit: update keeps the anchor; first set without --resets-in exits 2") {
    val d = os.temp.dir()
    try
      val f = (d / "limits.json").toString
      val (cFirst, _, errFirst) = run("limit", "--file", f, "set", "f5", "84")
      assertEquals(cFirst, 2)                       // no anchor to keep yet
      assert(clue(errFirst).contains("--resets-in"))
      run("limit", "--file", f, "set", "f5", "84", "--resets-in", "2d")
      val (cUpd, out, _) = run("limit", "--file", f, "set", "f5", "91") // newer banner, same window
      assertEquals(cUpd, 0)
      assert(clue(out).contains("~91%"))
      assert(clue(out).contains("1d left"))          // anchor kept (2d minus epsilon rounds to 1d)
    finally TestFs.removeAllForce(d)
  }
  test("limit: rm removes; bad duration and bad label exit 2") {
    val d = os.temp.dir()
    try
      val f = (d / "limits.json").toString
      run("limit", "--file", f, "set", "f5", "84", "--resets-in", "1d")
      val (cRm, _, _) = run("limit", "--file", f, "rm", "f5")
      assertEquals(cRm, 0)
      assert(clue(run("limit", "--file", f)._2).contains("no declared limits"))
      assertEquals(run("limit", "--file", f, "set", "f5", "84", "--resets-in", "soon")._1, 2)
      assertEquals(run("limit", "--file", f, "set", "F5!", "84", "--resets-in", "1d")._1, 2)
    finally TestFs.removeAllForce(d)
  }
  test("LimitStore.durToMs: parses compound durations, rejects junk (PURE)") {
    assertEquals(LimitStore.durToMs("3d20h"), Some(3L * 86400_000L + 20L * 3600_000L))
    assertEquals(LimitStore.durToMs("90m"), Some(90L * 60_000L))
    assertEquals(LimitStore.durToMs("5h"), Some(5L * 3600_000L))
    assertEquals(LimitStore.durToMs("soon"), None)
    assertEquals(LimitStore.durToMs(""), None)
  }
  test("statusline: a declared limit renders as label·~P%·countdown in the lim block; expired DROPS") {
    val d = os.temp.dir()
    try
      val now = 1_000_000_000_000L
      val future = now + 3L * 86400_000L + 4L * 3600_000L
      val past = now - 60_000L
      os.write(d / "limits.json",
        s"""{"f5":{"used_percentage":84,"resets_at_ms":$future,"declared_at_ms":$now},""" +
        s""""dead":{"used_percentage":50,"resets_at_ms":$past,"declared_at_ms":$now}}""")
      val (code, out, _) = run("statusline", "{}", "--now-ms", now.toString, "--limits-file", (d / "limits.json").toString)
      assertEquals(code, 0)
      assert(clue(out).contains("lim·%·res·"))       // declared alone lights the legend
      assert(clue(out).contains("f5·~84%·3d"))       // ~ marks HUMAN-DECLARED; countdown live
      assert(clue(out).contains("38;5;203mf5"))      // 84% >= warn 80 -> the declared cluster reds too
      assert(!clue(out).contains("dead"))            // past its declared reset -> auto-dropped, cannot lie
    finally TestFs.removeAllForce(d)
  }

  // --- plugin version chip (issue 261210-statusline-plugin-version) ---
  private val pluginsJson =
    """{"version":2,"plugins":{"genscalator@bjornregnell":[
      |{"scope":"user","version":"0.9.2","installPath":"/x/0.9.2"},
      |{"scope":"project","version":"0.10.3","projectPath":"/home/u/proj"},
      |{"scope":"project","version":"0.10.4","projectPath":"/home/u/proj/sub"}],
      |"other@mk":[{"scope":"user","version":"9.9.9"}]}}""".stripMargin
  test("statusline PluginVersion.select: longest project-scope prefix of cwd wins, else user scope (PURE)") {
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, None), Some("0.9.2"))
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, Some("/elsewhere")), Some("0.9.2"))
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, Some("/home/u/proj")), Some("0.10.3"))
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, Some("/home/u/proj/deep/er")), Some("0.10.3"))
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, Some("/home/u/proj/sub/x")), Some("0.10.4"))
    assertEquals(StatuslineTool.PluginVersion.select(pluginsJson, Some("/home/u/project")), Some("0.9.2")) // prefix, not substring
    assertEquals(StatuslineTool.PluginVersion.select("""{"plugins":{"other@mk":[{"scope":"user","version":"1"}]}}""", None), None)
    assertEquals(StatuslineTool.PluginVersion.select("not json", None), None)
  }
  test("statusline PluginVersion.chip: dark brand green when equal or tools unknown, orange plugin≠tools on drift (PURE)") {
    val same = StatuslineTool.PluginVersion.chip(Some("0.10.4"), Some("v0.10.4")).get
    assert(clue(same).contains("38;5;29mv0.10.4")); assert(!same.contains("≠"))
    assert(!same.contains("38;5;245"))         // must not share the silence gap's dim grey (issue 261210-clock-gap-fused)
    assert(clue(StatuslineTool.PluginVersion.chip(Some("0.10.4"), None).get).contains("38;5;29mv0.10.4"))
    assert(clue(StatuslineTool.PluginVersion.chip(Some("0.9.2"), Some("0.10.4")).get).contains("38;5;214mv0.9.2≠0.10.4"))
    assertEquals(StatuslineTool.PluginVersion.chip(None, Some("0.10.4")), None)
  }
  test("statusline: the plugin version rides line 1 after the clock; drift turns it orange; no record, no chip") {
    val d = os.temp.dir()
    try
      os.write(d / "installed_plugins.json", pluginsJson)
      val json = """{"workspace":{"current_dir":"/home/u/proj/sub"},"model":{"display_name":"Opus"}}"""
      val (c1, out1, _) = run("statusline", json, "--plugins-file", (d / "installed_plugins.json").toString, "--tools-version", "0.10.4")
      assertEquals(c1, 0)
      assert(clue(out1).contains("v0.10.4")); assert(!out1.contains("≠"))
      // directly after the brand, one space, before the clock (BR, issue 261210-clock-gap-fused)
      assert(clue(out1).contains("genscalator" + StatuslineTool.ESC + "[0m " + StatuslineTool.ESC + "[38;5;29mv0.10.4"))
      assert(out1.indexOf("v0.10.4") < out1.indexOf("Opus"))
      val (_, out2, _) = run("statusline", """{"model":{"display_name":"Opus"}}""",
        "--plugins-file", (d / "installed_plugins.json").toString, "--tools-version", "0.10.4")
      assert(clue(out2).contains("v0.9.2≠0.10.4"))   // no cwd -> user scope 0.9.2, drift flagged
      val (_, out3, _) = run("statusline", json, "--plugins-file", (d / "absent.json").toString, "--tools-version", "0.10.4")
      assert(!clue(out3).contains("v0.10.4"))        // no plugin record -> no chip
    finally TestFs.removeAllForce(d)
  }

  // --- skillcheck (SM070: expected-skill manifest from disk; warn on the silent skill outage) ---
  private def skillsFixture(): os.Path =
    val d = os.temp.dir()
    os.makeDir(d / "alpha"); os.write(d / "alpha" / "SKILL.md", "# alpha\n")
    os.makeDir(d / "beta");  os.write(d / "beta" / "SKILL.md", "# beta\n")
    os.makeDir(d / "notaskill"); os.write(d / "notaskill" / "README.md", "no skill here\n")
    d

  test("skillcheck list mode: names the expected skills from disk, excludes dirs without SKILL.md") {
    val d = skillsFixture()
    try
      val (code, out, _) = run("skillcheck", "--skills", d.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("expected genscalator skills"))
      assert(clue(out).contains("alpha"))
      assert(clue(out).contains("beta"))
      assert(!clue(out).contains("notaskill"))            // no SKILL.md → not an expected skill
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck --active with all expected present: OK, exit 0") {
    val d = skillsFixture()
    try
      val (code, out, _) = run("skillcheck", "--skills", d.toString, "--active", "alpha", "beta")
      assertEquals(code, 0)
      assert(clue(out).contains("OK: all 2 expected"))
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck --active reports an unexpected active skill as info, still exit 0") {
    val d = skillsFixture()
    try
      val (code, out, _) = run("skillcheck", "--skills", d.toString, "--active", "alpha", "beta", "gamma")
      assertEquals(code, 0)
      assert(clue(out).contains("active but not in the genscalator set"))
      assert(clue(out).contains("gamma"))
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck --active missing one: WARNING naming the missing skill, exit 1") {
    val d = skillsFixture()
    try
      val (code, _, err) = run("skillcheck", "--skills", d.toString, "--active", "alpha")
      assertEquals(code, 1)                               // the silent-outage signal, made loud
      assert(clue(err).contains("NOT active"))
      assert(clue(err).contains("beta"))
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck --active with NONE active (the /skills said 'No skills found' case): exit 1, all missing") {
    val d = skillsFixture()
    try
      val (code, _, err) = run("skillcheck", "--skills", d.toString, "--active")
      assertEquals(code, 1)
      assert(clue(err).contains("alpha"))
      assert(clue(err).contains("beta"))
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck on a missing skills dir: exit 2 with the native-install recovery hint (issue-015)") {
    // The native install ships no skills/ by design (D4), so the bare session-start reflex used to die
    // with a bare error. The error must now name the --skills escape hatch and the D4 reason, so the
    // reflex is recoverable from the message alone.
    val d = os.temp.dir()
    try
      val (code, _, err) = run("skillcheck", "--skills", (d / "no-such-skills").toString)
      assertEquals(code, 2)
      assert(clue(err).contains("not a skills directory"))
      assert(clue(err).contains("--skills"))
      assert(clue(err).contains("by design"))
    finally TestFs.removeAllForce(d)
  }
  test("skillgrants on a missing skills dir: exit 2 with the same recovery hint (issue-015 twin)") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("skillgrants", "--skills", (d / "no-such-skills").toString)
      assertEquals(code, 2)
      assert(clue(err).contains("not a skills directory"))
      assert(clue(err).contains("--skills"))
    finally TestFs.removeAllForce(d)
  }
  test("skillcheck --help: elaborate help, exit 0") {
    val (code, out, _) = run("skillcheck", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("tt skillcheck"))
    assert(clue(out).contains("phenomenology") || clue(out).contains("cannot FEEL"))
  }

  // --- prd (SM065: read + navigate PRD.md; structural FUTURE summary, no LLM) ---
  private def prdFixture(): os.Path =
    val d = os.temp.dir()
    val f = d / "PRD.md"
    os.write(f,
      """|# PRD
         |
         |## FUTURE
         |
         |### Release v1.0.0 — first
         |
         |* Feature: fooTool has
         |  * Gist: does the foo thing
         |  * Spec: some detail about foo
         |* Feature: fooTool helps Goal: bar
         |
         |* Goal: someGoal has
         |  * Gist: the goal gist
         |
         |### Release v2.0.0 — later
         |
         |* Feature: bazTool has
         |  * Gist: does baz
         |
         |## PAST
         |
         |### IMPLEMENTED
         |* Feature: oldTool has
         |  * Gist: shipped already
         |""".stripMargin)
    f

  test("prd summarize: extracts FUTURE Feature/Goal gists by release, excludes PAST") {
    val f = prdFixture()
    try
      val (code, out, _) = run("prd", "--prd", f.toString, "summarize")
      assertEquals(code, 0)
      assert(clue(out).contains("fooTool — does the foo thing"))
      assert(clue(out).contains("someGoal — the goal gist"))
      assert(clue(out).contains("bazTool — does baz"))
      assert(clue(out).contains("### Release v1.0.0 — first"))
      assert(clue(out).contains("### Release v2.0.0 — later"))
      assert(!clue(out).contains("oldTool"))               // PAST is excluded
      assert(!clue(out).contains("some detail about foo"))  // Spec lines are not gists
    finally TestFs.removeAllForce(f / os.up)
  }
  test("prd find: case-insensitive line match tagged with the nearest heading") {
    val f = prdFixture()
    try
      val (code, out, _) = run("prd", "--prd", f.toString, "find", "BAZ")
      assertEquals(code, 0)
      assert(clue(out).contains("does baz"))
      assert(clue(out).contains("Release v2.0.0"))          // heading context
    finally TestFs.removeAllForce(f / os.up)
  }
  test("prd find: no match exits 1") {
    val f = prdFixture()
    try
      val (code, out, _) = run("prd", "--prd", f.toString, "find", "zzznotthere")
      assertEquals(code, 1)
      assert(clue(out).contains("no line matches"))
    finally TestFs.removeAllForce(f / os.up)
  }
  test("prd show: prints the whole PRD verbatim") {
    val f = prdFixture()
    try
      val (code, out, _) = run("prd", "--prd", f.toString, "show")
      assertEquals(code, 0)
      assert(clue(out).contains("## FUTURE"))
      assert(clue(out).contains("## PAST"))
      assert(clue(out).contains("shipped already"))
    finally TestFs.removeAllForce(f / os.up)
  }
  test("prd: unknown verb and bare invocation error with exit 2") {
    val f = prdFixture()
    try
      val (c1, _, e1) = run("prd", "--prd", f.toString, "wat")
      assertEquals(c1, 2)
      assert(clue(e1).contains("unknown verb"))
      val (c2, _, e2) = run("prd", "--prd", f.toString)
      assertEquals(c2, 2)
      assert(clue(e2).contains("usage"))
    finally TestFs.removeAllForce(f / os.up)
  }
  test("prd --help: elaborate help, exit 0") {
    val (code, out, _) = run("prd", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("tt prd"))
    assert(clue(out).contains("never LLM-generated"))
  }

  // --- verify (allowlist safety) ---
  test("verify refuses a non-allowlisted executable with exit 2, never running it") {
    // `ls` is harmless AND not in the builtin allowlist {scala-cli, tt, scalex} → must be rejected pre-exec.
    val (code, _, err) = run("verify", "--", "ls")
    assertEquals(code, 2)
    assert(clue(err).contains("not an allowed executable"))
  }
  test("verify usage error (no command) exits 2") {
    val (code, _, err) = run("verify")
    assertEquals(code, 2)
    assert(clue(err).toLowerCase.contains("usage"))
  }
  test("verify --timeout rejects zero and non-integers, exit 2 before any child (issue 025)") {
    val (c0, _, e0) = run("verify", "--timeout", "0", "--", "tt", "chrono", "now")
    assertEquals(c0, 2)
    assert(clue(e0).contains("--timeout needs a positive integer"))
    val (c1, _, e1) = run("verify", "--timeout", "x", "--", "tt", "chrono", "now")
    assertEquals(c1, 2)
    assert(clue(e1).contains("--timeout needs a positive integer"))
  }
  test("verify --help documents --tee and --timeout (issue 025)") {
    val (code, out, _) = run("verify", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("--tee"))
    assert(clue(out).contains("--timeout"))
  }

  /** Run a tool subprocess with an explicit cwd (newtool writes tools/<name>.scala RELATIVE to cwd). */
  private def runIn(cwd: os.Path, tool: String, args: String*): (Int, String, String) =
    val r = os.proc(ScalaCli, "run", (toolsDir / s"$tool.scala").toString, "--", args)
      .call(cwd = cwd, check = false, stdout = os.Pipe, stderr = os.Pipe)
    (r.exitCode, normalizeEol(r.out.text()), normalizeErr(r.err.text()))

  // --- parsereqt (reqT-lang parse + lint over the vendored parser) ---
  // Fixtures use verified reqT-lang syntax; behaviors were confirmed against `tt parsereqt` before encoding here.
  test("parsereqt parse: reports a top-level elem count, exit 0") {
    val f = os.temp(contents = "* Feature: alpha\n* Feature: beta requires Feature: alpha\n", suffix = ".md")
    try
      val (code, out, _) = run("parsereqt", "parse", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("reqt parse:"))
      assert(clue(out).contains("top-level elems"))
    finally os.remove(f)
  }
  test("parsereqt lint: a clean model reports 0 fall-throughs") {
    val f = os.temp(contents = "* Feature: alpha\n* Feature: beta requires Feature: alpha\n", suffix = ".md")
    try
      val (code, out, _) = run("parsereqt", "lint", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("0 unknown-concept fall-through"))
    finally os.remove(f)
  }
  test("parsereqt lint REGRESSION: a relation under `has` is flagged as LOST to Text") {
    // The silent-data-loss case reqT/reqT-lang#15 targets: a relation keyword written as an indented bullet
    // under a `has` block degrades to a Text attr (the relation is LOST). This locks the lint detection so a
    // future parser/wrapper change can't silently stop catching it. Verified live: `tt parsereqt lint` emits
    // "relation 'requires' LOST to Text" for exactly this input.
    val f = os.temp(contents = "* Feature: alpha has\n    * requires: Feature: beta\n", suffix = ".md")
    try
      val (code, out, _) = run("parsereqt", "lint", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("relation 'requires' LOST to Text"))
      assert(clue(out).contains("1 unknown-concept fall-through"))
    finally os.remove(f)
  }
  test("parsereqt lint: a Capitalized typo is flagged as an unknown concept") {
    val f = os.temp(contents = "* Feautre: alpha\n", suffix = ".md")
    try
      val (_, out, _) = run("parsereqt", "lint", f.toString)
      assert(clue(out).contains("unknown concept 'Feautre'"))
    finally os.remove(f)
  }
  test("parsereqt with no args prints usage and exits 2") {
    val (code, out, _) = run("parsereqt")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }

  // --- log (build/run log analyzer) ---
  test("log summary: counts errors and warnings with a verdict") {
    val f = os.temp(contents = "[error] boom\n[warn] careful\nall good\n", suffix = ".log")
    try
      val (code, out, _) = run("log", "summary", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("1 errors, 1 warnings"))
    finally os.remove(f)
  }
  test("log errors: shows only the error bucket") {
    val f = os.temp(contents = "[error] boom\n[warn] careful\n", suffix = ".log")
    try
      val (_, out, _) = run("log", "errors", f.toString)
      assert(clue(out).contains("=== errors: 1"))
      assert(clue(out).contains("boom"))
    finally os.remove(f)
  }
  test("log --error: a custom pattern adds matches on top of the defaults") {
    val f = os.temp(contents = "kaboom here\nfine line\n", suffix = ".log")
    try
      val (_, out, _) = run("log", "errors", f.toString, "--error", "kaboom")
      assert(clue(out).contains("=== errors: 1"))
      assert(clue(out).contains("kaboom"))
    finally os.remove(f)
  }
  test("log --cap with a non-integer exits 2") {
    val f = os.temp(contents = "[error] x\n", suffix = ".log")
    try
      val (code, _, err) = run("log", "summary", f.toString, "--cap", "notanint")
      assertEquals(code, 2)
      assert(clue(err).toLowerCase.contains("cap"))
    finally os.remove(f)
  }
  test("log with no file argument exits 2") {
    val (code, _, err) = run("log")
    assertEquals(code, 2)
    assert(clue(err).nonEmpty)
  }
  test("log verdict distinguishes empty input from a clean-looking run (issue-018)") {
    val f = os.temp(contents = "", suffix = ".log")
    try
      val (code, out, _) = run("log", "summary", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("EMPTY input"))
      assert(!clue(out).contains("0 errors, 0 warnings")) // an empty log must not read as a pass
    finally os.remove(f)
  }
  test("log verdict flags a file with no recognised markers instead of passing it (issue-018)") {
    val f = os.temp(contents = "{ \"model\": \"opus\", \"permissions\": [] }\n", suffix = ".json")
    try
      val (code, out, _) = run("log", "summary", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("no log markers recognised in 1 lines"))
      assert(clue(out).contains("0 errors, 0 warnings")) // the counts substring stays, additively
    finally os.remove(f)
  }
  test("log verdict carries a lines-scanned count when markers hit (issue-018)") {
    val f = os.temp(contents = "[error] boom\n[warn] careful\nall good\n", suffix = ".log")
    try
      val (_, out, _) = run("log", "summary", f.toString)
      assert(clue(out).contains("1 errors, 1 warnings (3 lines scanned)"))
    finally os.remove(f)
  }
  // issue-018 enhancement half: positive success markers + the --require-markers gate.
  private val cleanSbtLog =
    "[info] welcome to sbt 1.10.0\n[info] compiling 2 Scala sources to /tmp/x/target/classes ...\n" +
      "[info] done compiling\n[success] Total time: 57 s\n"
  test("log summary counts success markers and upgrades the zero-hit verdict (issue-018)") {
    val f = os.temp(contents = cleanSbtLog, suffix = ".log")
    try
      val (code, out, _) = run("log", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("=== errors: 0"))
      assert(clue(out).contains("=== warnings: 0"))
      assert(clue(out).contains("=== success markers: 2"))
      assert(clue(out).contains("=== verdict: 0 errors, 0 warnings, 2 success markers (4 lines scanned)"))
    finally os.remove(f)
  }
  test("log --require-markers gates a non-log file and EMPTY input with exit 1 (issue-018)") {
    val f = os.temp(contents = "{ \"theme\": \"dark\", \"fontSize\": 12 }\n", suffix = ".json")
    val e = os.temp(contents = "", suffix = ".log")
    try
      val (code1, out1, _) = run("log", f.toString, "--require-markers")
      assertEquals(code1, 1)
      assert(clue(out1).contains("no log markers recognised in 1 lines"))
      val (code2, out2, _) = run("log", e.toString, "--require-markers")
      assertEquals(code2, 1)
      assert(clue(out2).contains("=== verdict: EMPTY input (0 bytes)"))
    finally { os.remove(f); os.remove(e) }
  }
  test("log --require-markers passes when any marker is recognised (issue-018)") {
    // The gate is about RECOGNITION, not cleanliness: error markers satisfy it too.
    val clean = os.temp(contents = cleanSbtLog, suffix = ".log")
    val err = os.temp(contents = "[error] boom\n", suffix = ".log")
    try
      val (code1, out1, _) = run("log", clean.toString, "--require-markers")
      assertEquals(code1, 0)
      assert(clue(out1).contains("=== success markers: 2"))
      val (code2, out2, _) = run("log", err.toString, "--require-markers")
      assertEquals(code2, 0)
      assert(clue(out2).contains("=== errors: 1"))
    finally { os.remove(clean); os.remove(err) }
  }
  test("log success markers ignore zero-count tally lines (issue-018)") {
    val f = os.temp(contents = "Tests: 0 passed, 0 total\n", suffix = ".log")
    try
      val (_, out, _) = run("log", f.toString)
      assert(clue(out).contains("=== success markers: 0"))
      assert(clue(out).contains("no log markers recognised in 1 lines"))
    finally os.remove(f)
  }
  test("log on a directory adds the gitinfo hint and keeps exit 2 (issue-020)") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("log", d.toString)
      assertEquals(code, 2)
      assert(clue(err).contains("log: not a readable file:"))
      assert(clue(err).contains("for git history see: tt gitinfo <repo>"))
      val (code2, _, err2) = run("log", (d / "nope.log").toString)
      assertEquals(code2, 2)
      assert(!clue(err2).contains("gitinfo")) // the hint fires only for directories
    finally TestFs.removeAllForce(d)
  }

  // --- newtool (scaffold generator; writes tools/<name>.scala relative to cwd) ---
  test("newtool: scaffolds a tool from the template into tools/ under cwd") {
    val work = os.temp.dir()
    try
      os.makeDir.all(work / "tools")
      os.write(work / "tools" / "template.scala.txt", "// __NAME__ tool\n@main def __NAME__() = println(\"__NAME__\")\n")
      val (code, out, _) = runIn(work, "newtool", "mytool")
      assertEquals(code, 0)
      val made = work / "tools" / "mytool.scala"
      assert(os.exists(made))
      assert(clue(os.read(made)).contains("mytool"))
      assert(!clue(os.read(made)).contains("__NAME__")) // placeholder substituted
    finally TestFs.removeAllForce(work)
  }
  test("newtool: refuses to overwrite an existing tool file (exit 1)") {
    val work = os.temp.dir()
    try
      os.makeDir.all(work / "tools")
      os.write(work / "tools" / "template.scala.txt", "// __NAME__\n")
      os.write(work / "tools" / "dup.scala", "// already here\n")
      val (code, _, err) = runIn(work, "newtool", "dup")
      assertEquals(code, 1)
      assert(clue(err).contains("refusing"))
    finally TestFs.removeAllForce(work)
  }
  test("newtool: rejects a non-identifier tool name") {
    val work = os.temp.dir()
    try
      os.makeDir.all(work / "tools")
      os.write(work / "tools" / "template.scala.txt", "// __NAME__\n")
      val (code, _, err) = runIn(work, "newtool", "9bad")
      assert(clue(code) != 0)
      assert(clue(err).contains("bad tool name"))
    finally TestFs.removeAllForce(work)
  }

  // --- guardcheck (flags guard-trip / banned-reflex patterns; the "prosthetic perception" of guard feedback) ---
  // Trap inputs are safe here: they are Scala string literals passed via os.proc, never a Bash-tool shell arg.
  test("guardcheck cmd: flags an && command chain (exit 1)") {
    val (code, out, _) = run("guardcheck", "cmd", "git add . && git commit")
    assertEquals(code, 1)
    assert(clue(out).contains("&& command chain"))
  }
  test("guardcheck cmd: a clean git -C fallback shape passes (exit 0)") {
    // diff is the exemplar on purpose (issue 024): a shape the typed tt git subset does NOT cover,
    // so the suite certifies the sanctioned fallback, not the digest's named reflex-slip.
    val (code, out, _) = run("guardcheck", "cmd", "git -C /tmp/x diff")
    assertEquals(code, 0)
    assert(clue(out).contains("clean"))
  }
  test("guardcheck cmd: flags command substitution") {
    val (code, out, _) = run("guardcheck", "cmd", "x=$(find .)")
    assertEquals(code, 1)
    assert(clue(out).contains("command substitution"))
  }
  test("guardcheck cmd: flags a pipe to head") {
    val (_, out, _) = run("guardcheck", "cmd", "ps aux | head")
    assert(clue(out).contains("pipe to head"))
  }
  test("guardcheck cmd: flags a pipe to tee (MED, the output-keeping family member)") {
    val (code, out, _) = run("guardcheck", "cmd", "tt verify -- scala-cli test tools | tee /tmp/x.log")
    assertEquals(code, 1)
    assert(clue(out).contains("pipe to tee"))
    assert(clue(out).contains("[MED]"))
  }
  test("guardcheck cmd: raw git log --grep gets the NOTE nudge toward tt git log") {
    val (code, out, _) = run("guardcheck", "cmd", "git log --grep=issue-012")
    assertEquals(code, 1)
    assert(clue(out).contains("raw git commit-log search"))
    assert(clue(out).contains("[NOTE]"))
  }
  test("guardcheck cmd: tt git log itself stays clean (flagging the fix would be self-defeating)") {
    val (code, out, _) = run("guardcheck", "cmd", "tt git log /tmp/x --grep issue-012")
    assertEquals(code, 0)
    assert(clue(out).contains("clean"))
  }
  test("guardcheck msg: flags a line-leading # (newline-then-#)") {
    val (code, out, _) = run("guardcheck", "msg", "#8017 harvest done")
    assertEquals(code, 1)
    assert(clue(out).contains("line-leading #"))
  }
  test("guardcheck msg: clean prose passes (exit 0)") {
    val (code, out, _) = run("guardcheck", "msg", "harvest turn 8017 done")
    assertEquals(code, 0)
    assert(clue(out).contains("clean"))
  }
  test("guardcheck with no args prints usage and exits 2") {
    val (code, out, _) = run("guardcheck")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }

  // --- typo (keyboard-aware typo classifier for the fatigue gauge; tests keyed to BR's real typos) ---
  test("typo adjacent: i and o are Swedish-QWERTY neighbors") {
    val (code, out, _) = run("typo", "adjacent", "i", "o")
    assertEquals(code, 0)
    assertEquals(out, "yes")
  }
  test("typo adjacent: q and p are not neighbors") {
    val (_, out, _) = run("typo", "adjacent", "q", "p")
    assertEquals(out, "no")
  }
  test("typo classify: identofy->identify is an adjacency slip (i->o, BR's real typo)") {
    val (_, out, _) = run("typo", "classify", "identofy", "identify")
    assertEquals(out, "adjacency")
  }
  test("typo classify: tierd->tired is a transposition (BR's real typo)") {
    val (_, out, _) = run("typo", "classify", "tierd", "tired")
    assertEquals(out, "transposition")
  }
  test("typo classify: compedium->compendium is a deletion (BR's real typo)") {
    val (_, out, _) = run("typo", "classify", "compedium", "compendium")
    assertEquals(out, "deletion")
  }
  test("typo with no args prints usage and exits 2") {
    val (code, out, _) = run("typo")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("classify"))
  }

  // --- htmltext (strip a saved HTML page to readable text) ---
  test("htmltext: strips head/script/tags, decodes entities, keeps body text") {
    val f = os.temp(
      contents = "<html><head><title>t</title><style>.x{}</style></head><body><script>var a=1;</script>" +
        "<h1>Hello</h1><p>World &amp; more</p></body></html>",
      suffix = ".html")
    try
      val (code, out, _) = run("htmltext", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("Hello"))
      assert(clue(out).contains("World & more")) // entity decoded
      assert(!clue(out).contains("var a=1")) // script body dropped
      assert(!clue(out).contains(".x{}")) // style dropped
      assert(!clue(out).contains("<h1>")) // tags removed
    finally os.remove(f)
  }
  test("htmltext with no args prints usage and exits 2") {
    val (code, out, _) = run("htmltext")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }
  // issue-016: --cap on the stdout branch, mirroring tt log's flag; truncation is never silent.
  private def capFixture(): os.Path = os.temp(
    contents = "<html><head><title>t</title></head><body><p>alpha</p><p>bravo</p><p>charlie</p>" +
      "<p>delta</p><p>echo</p><p>foxtrot</p></body></html>",
    suffix = ".html") // 6 paragraphs -> 11 output lines (blank line between each)
  test("htmltext --cap truncates with a non-silent notice showing true totals (issue-016)") {
    val f = capFixture()
    try
      val (code, out, _) = run("htmltext", f.toString, "--cap", "4")
      assertEquals(code, 0)
      assert(clue(out).contains("alpha"))
      assert(clue(out).contains("bravo"))
      assert(clue(out).contains("=== truncated: showing 4 of 11 lines"))
      assert(!clue(out).contains("charlie"))
      assert(!clue(out).contains("foxtrot"))
    finally os.remove(f)
  }
  test("htmltext --cap larger than the output prints everything and no notice") {
    val f = capFixture()
    try
      val (_, out, _) = run("htmltext", f.toString, "--cap", "100")
      assert(clue(out).contains("alpha"))
      assert(clue(out).contains("foxtrot"))
      assert(!clue(out).contains("=== truncated"))
    finally os.remove(f)
  }
  test("htmltext --cap rejects non-integer and negative values with exit 2") {
    val f = capFixture()
    try
      val (code1, out1, err1) = run("htmltext", f.toString, "--cap", "many")
      assertEquals(code1, 2)
      assert(clue(err1).contains("htmltext: --cap needs a non-negative integer, got 'many'"))
      assert(!clue(out1).contains("alpha"))
      val (code2, _, err2) = run("htmltext", f.toString, "--cap", "-3")
      assertEquals(code2, 2)
      assert(clue(err2).contains("got '-3'"))
      val (code3, _, err3) = run("htmltext", f.toString, "--cap")
      assertEquals(code3, 2)
      assert(clue(err3).contains("--cap is missing its argument"))
    finally os.remove(f)
  }
  test("htmltext default stays uncapped with no notice") {
    val f = capFixture()
    try
      val (code, out, _) = run("htmltext", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("alpha"))
      assert(clue(out).contains("foxtrot"))
      assert(!clue(out).contains("=== truncated"))
    finally os.remove(f)
  }

  // --- chrono (stopwatch) — fmt is the pure formatter; now/usage are the CLI contract ---
  test("chrono fmt: formats ms as a compact duration") {
    assertEquals(run("chrono", "fmt", "1000")._2, "1.00s")
    assertEquals(run("chrono", "fmt", "45000")._2, "45s")
    assertEquals(run("chrono", "fmt", "65000")._2, "1m 5s")
    assertEquals(run("chrono", "fmt", "78000")._2, "1m 18s")
  }
  test("chrono now: prints a timestamp, exit 0") {
    val (code, out, _) = run("chrono", "now")
    assertEquals(code, 0)
    assert(clue(out).matches("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d"""))
  }
  test("chrono with no args prints usage and exits 2") {
    val (code, out, _) = run("chrono")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }
  test("chrono think: parses a relayed think-time to ms") {
    assertEquals(run("chrono", "think", "30s")._2, "30000")
    assertEquals(run("chrono", "think", "1m18s")._2, "78000")
    assertEquals(run("chrono", "think", "1m")._2, "60000")
    assertEquals(run("chrono", "think", "90")._2, "90000")
  }
  test("chrono report: runs and summarises (exit 0)") {
    val (code, out, _) = run("chrono", "report")
    assertEquals(code, 0)
    assert(clue(out).toLowerCase.contains("report"))
  }

  // --- git (safe git helper) — show: read-only file-content-at-ref extraction ---
  /** Fixture: init a git repo in d with one commit containing name→content. Returns nothing; throws on failure. */
  private def gitFixture(d: os.Path, name: String, content: String): Unit =
    def g(args: String*) = os.proc("git" +: "-C" +: d.toString +: args)
      .call(stdout = os.Pipe, stderr = os.Pipe)
    g("init", "-q")
    g("config", "user.email", "test@example.org")
    g("config", "user.name", "Test Fixture")
    os.write(d / os.SubPath(name), content, createFolders = true)
    g("add", name)
    g("commit", "-q", "-m", "add fixture file")

  test("git show: prints the committed content at HEAD, not the working tree") {
    val d = os.temp.dir()
    try
      gitFixture(d, "f.txt", "hello at ref\n")
      os.write.over(d / "f.txt", "DIRTY working tree\n") // must NOT leak into show output
      val (code, out, _) = run("git", "show", "--repo", d.toString, "--ref", "HEAD", "--path", "f.txt")
      assertEquals(code, 0)
      assertEquals(out, "hello at ref") // run() trims; exactness incl. newline is the --out test below
    finally TestFs.removeAllForce(d)
  }
  test("git show: --out writes the byte-exact content to the given file") {
    val d = os.temp.dir()
    try
      gitFixture(d, "sub/dir/data.md", "# Title\n\nBjörn läser åäö.\n")
      val outFile = d / "extracted.md"
      val (code, out, _) = run("git", "show", "--repo", d.toString, "--ref", "HEAD",
        "--path", "sub/dir/data.md", "--out", outFile.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("wrote"))
      assertEquals(os.read(outFile), "# Title\n\nBjörn läser åäö.\n") // byte-exact incl. trailing newline + UTF-8
    finally TestFs.removeAllForce(d)
  }
  test("git show: a bad ref exits non-zero with a clear error (no empty success)") {
    val d = os.temp.dir()
    try
      gitFixture(d, "f.txt", "x\n")
      val (code, out, err) = run("git", "show", "--repo", d.toString, "--ref", "nosuchref", "--path", "f.txt")
      assert(clue(code) != 0)
      assertEquals(out, "") // nothing on stdout — never a partial/empty success
      assert(clue(err).contains("nosuchref"))
    finally TestFs.removeAllForce(d)
  }
  test("git show: a bad path exits non-zero and does not create the --out file") {
    val d = os.temp.dir()
    try
      gitFixture(d, "f.txt", "x\n")
      val outFile = d / "should-not-exist.txt"
      val (code, _, err) = run("git", "show", "--repo", d.toString, "--ref", "HEAD",
        "--path", "missing.txt", "--out", outFile.toString)
      assert(clue(code) != 0)
      assert(clue(err).contains("missing.txt"))
      assert(!os.exists(outFile))
    finally TestFs.removeAllForce(d)
  }
  test("git show: missing required flags exit non-zero with guidance") {
    val d = os.temp.dir()
    try
      gitFixture(d, "f.txt", "x\n")
      val (code, _, err) = run("git", "show", "--repo", d.toString, "--ref", "HEAD") // no --path
      assert(clue(code) != 0)
      assert(clue(err).contains("--path"))
    finally TestFs.removeAllForce(d)
  }
  test("git --help mentions the show subcommand") {
    val (code, out, _) = run("git", "--help")
    assertEquals(code, 0)
    assert(clue(out).contains("show"))
    assert(clue(out).contains("--ref"))
  }

  // --- git log (read-only commit-log search, SM217) ---
  /** Fixture: a repo with three commits — plain, one carrying a Co-Authored-By trailer, one by another author. */
  private def gitLogFixture(d: os.Path): Unit =
    def g(args: String*) = os.proc("git" +: "-C" +: d.toString +: args).call(stdout = os.Pipe, stderr = os.Pipe)
    g("init", "-q")
    g("config", "user.email", "test@example.org")
    g("config", "user.name", "Test Fixture")
    os.write(d / "a.txt", "a\n"); g("add", "a.txt"); g("commit", "-q", "-m", "add alpha")
    os.write(d / "b.txt", "b\n"); g("add", "b.txt")
    g("commit", "-q", "-m", "fix beta", "-m", "Co-authored-by: Robot Helper <robot@example.org>")
    os.write(d / "c.txt", "c\n"); g("add", "c.txt")
    g("commit", "-q", "--author", "Other Dev <other@example.org>", "-m", "add gamma")

  test("git log: lists commits as sha TAB email TAB subject with a trailing count") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      val (code, out, _) = run("git", "log", "--repo", d.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("add alpha"))
      assert(clue(out).contains("add gamma"))
      assert(clue(out).contains("test@example.org"))
      assert(clue(out).contains("\t")) // tab-separated columns
      assert(clue(out).contains("=== 3 commit(s)"))
    finally TestFs.removeAllForce(d)
  }
  test("git log --grep filters by commit message") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      val (code, out, _) = run("git", "log", "--repo", d.toString, "--grep", "beta")
      assertEquals(code, 0)
      assert(clue(out).contains("fix beta"))
      assert(!clue(out).contains("add alpha"))
      assert(clue(out).contains("=== 1 commit(s)"))
    finally TestFs.removeAllForce(d)
  }
  test("git log --co-author matches the Co-Authored-By trailer") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      val (code, out, _) = run("git", "log", "--repo", d.toString, "--co-author", "Robot")
      assertEquals(code, 0)
      assert(clue(out).contains("fix beta")) // the only commit carrying the trailer
      assert(clue(out).contains("=== 1 commit(s)"))
    finally TestFs.removeAllForce(d)
  }
  test("git log: multiple message-patterns must ALL match (--all-match)") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      // 'fix beta' carries the Robot trailer → matches both; 'add alpha' has no trailer → must be excluded (AND, not OR)
      val (code, out, _) = run("git", "log", "--repo", d.toString, "--grep", "beta", "--co-author", "Robot")
      assertEquals(code, 0)
      assert(clue(out).contains("fix beta"))
      assert(clue(out).contains("=== 1 commit(s)"))
      // AND semantics: a message-pattern with no co-author match yields nothing (OR would have matched 'add alpha')
      val (_, out2, _) = run("git", "log", "--repo", d.toString, "--grep", "alpha", "--co-author", "Robot")
      assert(clue(out2).contains("(no matching commits)"))
    finally TestFs.removeAllForce(d)
  }
  test("git log --author filters by author") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      val (code, out, _) = run("git", "log", "--repo", d.toString, "--author", "other@example.org")
      assertEquals(code, 0)
      assert(clue(out).contains("add gamma"))
      assert(!clue(out).contains("add alpha"))
    finally TestFs.removeAllForce(d)
  }
  test("git log --limit caps output and flags the cap in the count line") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      val (code, out, _) = run("git", "log", "--repo", d.toString, "--limit", "1")
      assertEquals(code, 0)
      assertEquals(clue(out).linesIterator.count(_.contains("\t")), 1) // exactly one commit row
      assert(clue(out).contains("hit --limit 1"))
    finally TestFs.removeAllForce(d)
  }
  test("git log: a bad --limit exits 2 before running git") {
    val d = os.temp.dir()
    try
      gitLogFixture(d)
      assertEquals(run("git", "log", "--repo", d.toString, "--limit", "0")._1, 2)
      assertEquals(run("git", "log", "--repo", d.toString, "--limit", "x")._1, 2)
    finally TestFs.removeAllForce(d)
  }
  test("git log: no --repo exits 2") {
    assertEquals(run("git", "log")._1, 2)
  }
  test("git --help mentions the log subcommand and --co-author") {
    val (_, out, _) = run("git", "--help")
    assert(clue(out).contains("log"))
    assert(clue(out).contains("--co-author"))
  }

  // --- guardcheck (the prosthetic habit as a tool: cmd/msg checks + the PreToolUse hook mode) ---
  test("guardcheck cmd: a clean typed command exits 0") {
    val (code, out, _) = run("guardcheck", "cmd", "tt git commit --repo /x --message-file /x/m.txt --add /x/f --push")
    assertEquals(code, 0)
    assert(clue(out).toLowerCase.contains("clean"))
  }
  test("guardcheck cmd: flags /dev/stdin commit sink (exit 1)") {
    val (code, out, _) = run("guardcheck", "cmd", "tt git commit --message-file /dev/stdin")
    assertEquals(code, 1)
    assert(clue(out).contains("/dev/stdin"))
  }
  test("guardcheck cmd: flags heredoc and here-string (<<)") {
    assertEquals(run("guardcheck", "cmd", "tt git commit --message-file - <<EOF")._1, 1)
    val (code, out, _) = run("guardcheck", "cmd", "grep foo <<< bar")
    assertEquals(code, 1)
    assert(clue(out.toLowerCase).contains("heredoc"))
  }
  test("guardcheck cmd: flags grep context flags -A/-B/-C") {
    assertEquals(run("guardcheck", "cmd", "grep -nA4 foo file")._1, 1)
    assertEquals(run("guardcheck", "cmd", "grep -B2 foo file")._1, 1)
    assertEquals(run("guardcheck", "cmd", "grep -C3 foo file")._1, 1)
  }
  // PURE (no subprocess): TWO different causes fire the one `>` check — a real redirect, and a `>` inside a quoted
  // pattern arg (the guard scans raw bytes, not the unquoted skeleton). Pin that the fix text teaches the hex
  // escape for the second cause: it fired twice in 3 days, and a fix naming only redirects did not apply, so the
  // agent bounced off it. See wr-data prohibition-does-not-arm-the-reflex-use-a-hex-escape-2026-07-16.
  test("guardcheck: the > check fires on a quoted pattern arg, and its fix teaches the hex escape") {
    val redirect = Guardcheck.cmdChecks.find(_.name == "output redirect (>)").get
    val quotedPattern = """tt text grepr /home/x scala "^//> using file""""
    assert(clue(redirect.hit(quotedPattern)))                     // fires with NO redirect present
    assert(clue(redirect.hit("scala-cli compile tools > out.txt"))) // still fires on the real thing
    assert(clue(redirect.fix).contains("\\x3E"))                  // teaches the escape
    assert(clue(redirect.fix).contains("\\x28"))                  // warns: do not escape a metachar you meant
  }
  // --- SM121 hangover? chip (PURE) ---
  // isoToEpochMs is hand-rolled WITHOUT java.time (Scala Native has not ported it; statusline is the native target),
  // so it is checked against java.time.Instant as an INDEPENDENT oracle — the one place a date bug would hide.
  test("isoToEpochMs: matches java.time across leap years, century rules and epoch") {
    for iso <- Seq("2026-07-16T11:07:58.421Z", "1970-01-01T00:00:00.000Z", "2024-02-29T23:59:59.999Z",
                   "2000-02-29T12:00:00.000Z", "1999-12-31T23:59:59.000Z", "2100-03-01T00:00:00.000Z") do
      assertEquals(clue(StatuslineTool.isoToEpochMs(iso)), Some(java.time.Instant.parse(iso).toEpochMilli), clue(iso))
    assertEquals(StatuslineTool.isoToEpochMs("not a date"), None)
    assertEquals(StatuslineTool.isoToEpochMs(""), None)
  }
  test("formatGapFixed: largest unit only, ALWAYS two digits + unit (issue 261210-clock-gap-fused)") {
    val cases = Seq(0L -> "00s", 9L -> "09s", 42L -> "42s", 59L -> "59s", 60L -> "01m", 303L -> "05m",
      3599L -> "59m", 3600L -> "01h", 41865L -> "11h", 86399L -> "23h", 86400L -> "01d",
      3L * 86400 -> "03d", 99L * 86400 -> "99d", 500L * 86400 -> "99d", -5L -> "00s")
    cases.foreach((sec, want) => assertEquals(StatuslineTool.formatGapFixed(sec), want, clue(sec)))
    assert(cases.forall((sec, _) => StatuslineTool.formatGapFixed(sec).length == 3)) // fixed width: never reflows
  }
  test("TranscriptStats: tracks the last timestamp for the silent gap") {
    val lines = Seq(
      """{"type":"user","timestamp":"2026-07-16T10:00:00.000Z","message":{"content":"hi"}}""",
      """{"type":"queue-operation"}""",                                   // no timestamp -> ignored, not a crash
      """{"type":"assistant","timestamp":"2026-07-16T10:00:12.000Z","message":{"usage":{"output_tokens":30}}}"""
    )
    val s = StatuslineTool.TranscriptStats.of(lines)
    assertEquals(s.lastStampMs, StatuslineTool.isoToEpochMs("2026-07-16T10:00:12.000Z").get)
    assertEquals(s.agentTokens, 30L)
  }
  // --- the two-line contract (BR 2026-07-17). LINE 1 = MEASURED by a mechanism; LINE 2 = DECLARED by someone.
  // The split makes the SURFACE encode the provenance, which is why these tests pin WHICH LINE a thing lands on,
  // not just its text. `silent` replaces the retired `hangover?` chip, which fused a measurement with an inference
  // and so rendered the HUMAN's thinking pause as the AGENT's state.
  // RENAMED `idle` -> `silent` (BR, 2026-07-17) and the name is load-bearing, so it is pinned by a test: `idle`
  // attributes a STATE to an unnamed SUBJECT, and was wrong in BOTH directions within one session — the agent was
  // making tool calls while BR ate (not idle), and BR thinks while the agent waits (not idle either). `silent`
  // names the MEASUREMENT (the feed has no new records), so there is no subject to misattribute.
  // 2026-12-10 (issue 261210-clock-gap-fused): the gap is now `(+42s)` FUSED onto the clock. The word `silent` is
  // gone too: `(+42s)` names no subject at all, which is where the idle -> silent rename was heading.
  test("render: the silence gap rides LINE 1 — counted, NO `?`, no threshold, names no subject") {
    val line = StatuslineTool.render("""{"model":{"display_name":"Opus"}}""", 1_000_000_000L, silentSec = Some(42L))
    assert(clue(line).contains("(+42s)"))
    assert(!clue(line).contains("?)"))         // `?` marks an INFERRED PROXY (cf. rot?); this is COUNTED, like tot
    assert(!clue(line).contains("hangover"))   // the inference moved to line 2 as a DECLARED mode
    assert(!clue(line).contains("idle"))       // the retired NAME must not come back: it named a subject, and lied
  }
  test("render: the silence gap shows at ALL sizes — no threshold, because nothing is being guessed") {
    // the retired chip SHOWED NOTHING below 60s, which is what let it pose as a judgment. A readout never hides.
    assert(clue(StatuslineTool.render("""{}""", 1_000_000_000L, silentSec = Some(0L))).contains("(+00s)"))
    assert(clue(StatuslineTool.render("""{}""", 1_000_000_000L, silentSec = Some(3L))).contains("(+03s)"))
    assert(clue(StatuslineTool.render("""{}""", 1_000_000_000L, silentSec = Some(41865L))).contains("(+11h)"))
    // absent only when there is genuinely nothing to measure (a fresh transcript, no timestamped record)
    assert(!clue(StatuslineTool.render("""{}""", 1_000_000_000L, silentSec = None)).contains("(+"))
  }
  test("render: the gap is FUSED onto the clock (no space), before the model (BR's layout)") {
    val now = 1_000_000_000L
    val line = StatuslineTool.render("""{"model":{"display_name":"Opus"}}""", now, silentSec = Some(42L))
    // clock text, its SGR reset, then directly the dim gap's SGR: no space between the two time facts
    assert(clue(line).contains(StatuslineTool.clock(now) + StatuslineTool.ESC + "[0m" + StatuslineTool.ESC + "[38;5;245m(+42s)"))
    assert(clue(line).indexOf("(+42s)") < clue(line).indexOf("Opus"))
  }
  test("renderModes: `hangover` is a DECLARED mode — no `?`, and it leads the agent-state group") {
    val line = StatuslineTool.renderModes(Seq("Solo", "RotVigil", "Hangover"))
    assert(clue(line).contains("Hangover"))                               // a chip like any other declared mode (no padding)
    assert(!clue(line).contains("Hangover?"))                             // declared = a judgment with an OWNER, not a proxy
    assert(clue(line).indexOf("Hangover") < clue(line).indexOf("RotVigil"))
    assert(clue(StatuslineTool.renderModes(Nil)).contains("no active mode labels"))
  }

  // --- quote-aware cmd checks (PURE). The guard scans raw bytes, so a metachar inside a quoted ARG fired with no
  // shell operator present. Policy is "no shell redirects"; the shell parses redirections BEFORE expansion, so a
  // quoted > is a literal argument and can never redirect => the flag was an implementation bug, not a margin.
  // These tests pin BOTH directions: the false positive is gone AND every real shape still fires.
  test("maskQuoted: strips quoted spans to a space, keeps the unquoted skeleton") {
    assertEquals(Guardcheck.maskQuoted("""tt text grepr /d scala "^//> using""""), Some("tt text grepr /d scala  "))
    assertEquals(Guardcheck.maskQuoted("""echo "a" > f"""), Some("echo   > f"))   // the REAL redirect survives
    assertEquals(Guardcheck.maskQuoted("""a 'b"c' d"""), Some("a   d"))            // " inside '...' is literal
    assertEquals(Guardcheck.maskQuoted("""x "a\"b" y"""), Some("x   y"))           // \" is not the closer
  }
  test("maskQuoted: an UNBALANCED quote yields None so the caller scans RAW (ambiguity fails toward flagging)") {
    assertEquals(Guardcheck.maskQuoted("""echo "unterminated"""), None)
    assert(clue(Guardcheck.cmdFindings("""scala-cli test | tail -40 "oops""")).nonEmpty) // unbalanced: still caught
  }
  test("quote-aware: the false-positive class is GONE (a metachar inside a quoted arg is inert)") {
    assertEquals(clue(Guardcheck.cmdFindings("""tt text grepr /d scala "^//> using file"""")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("""tt git commit -m "fix > thing"""")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("""tt text grepr /d scala "grep -r foo"""")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("""tt guardcheck cmd "git log | head -5"""")), Nil)
  }
  test("quote-aware: every REAL shape still fires — masking must not create a false negative") {
    assert(clue(Guardcheck.cmdFindings("scala-cli test tools | tail -40")).nonEmpty)
    assert(clue(Guardcheck.cmdFindings("echo hi > /tmp/f")).nonEmpty)
    assert(clue(Guardcheck.cmdFindings("grep -r foo .")).nonEmpty)
    assert(clue(Guardcheck.cmdFindings("cd repo && git add -A")).nonEmpty)
    // masking with a SPACE can only ADD token boundaries, so a pathological split still collapses to a hit
    assert(clue(Guardcheck.cmdFindings("""grep" "-r foo .""")).nonEmpty)
  }
  test("quote-aware: HIGH checks keep scanning RAW, so a lexer bug can cost at most a missed MED") {
    // each HIGH shape hidden inside quotes must STILL be flagged — HIGH never consults the mask
    assert(clue(Guardcheck.cmdFindings("""tt x "a && b"""")).exists(_.severity == "HIGH"))
    assert(clue(Guardcheck.cmdFindings("""tt x "a ; b"""")).exists(_.severity == "HIGH"))
    assert(clue(Guardcheck.cmdFindings("""tt x "$(whoami)"""")).exists(_.severity == "HIGH"))
    assert(clue(Guardcheck.cmdFindings("""tt x "/dev/stdin"""")).exists(_.severity == "HIGH"))
  }
  // --- SM252: the raw-binary NOTE. The shape checks could not see `grep -n x f` (no cd, no pipe, no
  // redirect, not recursive), so it was reached for six times in one hour with `tt text match` available.
  // This tier is keyed on the BINARY NAME instead. False positives are the binding constraint, so the
  // negative direction is pinned harder than the positive one — a nag people learn to ignore is worse
  // than no nag, and flagging the FIX would be self-defeating.
  test("raw-binary NOTE: the bare reaches that no shape check could see now fire") {
    def note(c: String) = Guardcheck.cmdFindings(c).filter(_.severity == "NOTE")
    assert(clue(note("""grep -n "def " tools/zip.scala""")).nonEmpty)  // the actual SM252 reach
    assert(clue(note("find . -name '*.tmp'")).nonEmpty)
    assert(clue(note("curl -s https://example.com/x")).nonEmpty)
    assert(clue(note("which scala-cli")).nonEmpty)
    assert(clue(note("command -v pdftk")).nonEmpty)
  }
  test("raw-binary NOTE: never flags the typed verb it recommends, nor a sanctioned raw shape") {
    // Flagging the fix is the self-defeating failure recorded at bulkCredentialReadRx.
    assertEquals(clue(Guardcheck.cmdFindings("tt which scala-cli")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("tt web get https://example.com/x")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("tt files /home/x/tools scala")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("tt text grepr /home/x/tools scala foo")), Nil)
    // Commit-log search HAS a typed verb since 2026-07-28 (`tt git log`, issue 034) — this comment
    // itself carried the stale "no typed verb (SM217)" claim until the 034 sweep, a fourth carrier.
    // The raw shape is no longer silent: it gets exactly ONE NOTE (never a raw-binary finding — the
    // start-anchor still guarantees `grep` here is never the command, which is what this pin pins).
    val gl = Guardcheck.cmdFindings("git log --grep=ember")
    assertEquals(clue(gl).map(_.name), List("raw git commit-log search where tt git log exists"))
    assertEquals(clue(gl).map(_.severity), List("NOTE"))
  }

  test("guardcheck hook: HIGH finding → deny decision JSON") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"tt git commit --message-file /dev/stdin"}}"""
    val (code, out, _) = runStdin("guardcheck", json, "hook")
    assertEquals(code, 0)
    assert(clue(out).contains("\"permissionDecision\":\"deny\""))
    assert(clue(out).contains("PreToolUse"))
  }
  test("guardcheck hook: MED-only finding → ask decision JSON") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"grep -A4 foo file"}}"""
    val (_, out, _) = runStdin("guardcheck", json, "hook")
    assert(clue(out).contains("\"permissionDecision\":\"ask\""))
  }
  // --- NOTE tier: tool choice, never a decision (SM230) ---
  // The safety property is the point of these: a nudge must never cost an approval click and must never
  // grant one. If a refactor ever makes a NOTE emit permissionDecision, these fail.
  test("NOTE: reaching for jq or python json tooling is flagged, and named as tool choice") {
    val jqF = Guardcheck.cmdFindings("jq .name package.json")
    assert(clue(jqF).exists(f => f.severity == "NOTE" && f.name.contains("json")))
    assert(clue(jqF).exists(_.fix.contains("tt json")))
    assert(Guardcheck.cmdFindings("python3 -m json.tool settings.json").exists(_.severity == "NOTE"))
  }
  test("NOTE: the SM228 specimen itself is now caught") {
    // the exact shape that tripped nothing and got reached around
    val f = Guardcheck.cmdFindings("python3 -m json.tool /home/x/.claude/settings.local.json --indent 2")
    assert(clue(f).exists(_.severity == "NOTE"), "the specimen must be flagged")
    assert(!clue(f).exists(_.severity == "HIGH"), "and it is genuinely not a HIGH — no cd, pipe or redirect")
  }
  test("NOTE: general-purpose interpreters are flagged; the fix admits a one-off is legitimate") {
    for cmd <- List("python3 script.py", "perl -pe s/a/b/", "ruby -e puts", "node build.js") do
      assert(clue(Guardcheck.cmdFindings(cmd)).exists(_.severity == "NOTE"), cmd)
    val fix = Guardcheck.cmdFindings("python3 script.py").find(_.severity == "NOTE").get.fix
    assert(fix.contains("one-off"), fix) // not a prohibition — over-compliance is its own failure
  }
  test("NOTE scans the MASKED skeleton, so an interpreter NAME inside a quoted pattern does not nag") {
    assert(Guardcheck.cmdFindings("""tt text grepr /d scala "python3|jq"""").forall(_.severity != "NOTE"))
  }
  test("NOTE never fires on ordinary tt usage, and node_modules is not `node`") {
    assert(Guardcheck.cmdFindings("tt json check /a/b.json").isEmpty)
    assert(Guardcheck.cmdFindings("tt files /a/node_modules js").isEmpty)
  }
  // --- WR223: unquoted regex metachars in a tt pattern arg. The minion specimens: a naked | split
  // the command (ask-prompt + exit 127), naked brackets globbed. Quoted patterns must stay silent —
  // this check inverts maskQuoted's usual role: quoting HIDES metachars from it, which is correct.
  test("NOTE: unquoted regex metachars in a tt pattern arg fire; quoted ones stay silent") {
    assert(clue(Guardcheck.cmdFindings("tt text match /f.md SM26[0-9]")).exists(_.severity == "NOTE"))
    assert(clue(Guardcheck.cmdFindings("tt text grepr /d md SM263|SM264")).exists(_.severity == "NOTE"))
    assertEquals(clue(Guardcheck.cmdFindings("tt text match /f.md 'SM263|SM26[45]'")), Nil)
    assertEquals(clue(Guardcheck.cmdFindings("""tt text grepr /d scala "split\(.:.\)"""")), Nil)
    assert(Guardcheck.cmdFindings("tt files /a/dir scala").isEmpty)   // no pattern, no nag
    assert(Guardcheck.cmdFindings("tt forge pr-files o/r 2 --gh").isEmpty) // other tt verbs exempt
  }
  test("guardcheck hook: NOTE-only emits systemMessage and NO permissionDecision") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"jq .a b.json"}}"""
    val (code, out, _) = runStdin("guardcheck", json, "hook")
    assertEquals(code, 0)
    assert(clue(out).contains("systemMessage"), "the nudge must be visible")
    // Precise, not a bare `contains("allow")`: the fix text legitimately says `permissions.allow.3`
    // as an example dot-path, so the crude substring check fails on its own documentation.
    assert(!clue(out).contains("permissionDecision"), "a NOTE must NEVER carry a decision")
    assert(!clue(out).contains("\"permissionDecision\":\"allow\""),
      "and must never emit allow — it may tighten, never loosen")
  }
  test("guardcheck hook: a NOTE alongside a HIGH does not downgrade the deny") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"jq .a b.json && rm x"}}"""
    val (_, out, _) = runStdin("guardcheck", json, "hook")
    assert(clue(out).contains("\"permissionDecision\":\"deny\""))
  }
  test("guardcheck hook: a NOTE alongside a MED still asks") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"python3 x.py | head -5"}}"""
    val (_, out, _) = runStdin("guardcheck", json, "hook")
    assert(clue(out).contains("\"permissionDecision\":\"ask\""))
  }
  // links: the CLI contract, end to end through the launcher path. Per SM229 a new tool is covered by
  // NOTHING until it has a case here — the whole-directory suite can stay green while the single-file
  // path is broken, which is exactly how json.scala shipped a missing include.
  test("links check: reports a dangling link, stays quiet about a good one, exits 1") {
    val d = os.temp.dir()
    try
      os.write(d / "a.md", "[fine](b.md) and [broken](nope.md)\n")
      os.write(d / "b.md", "hi\n")
      val (code, out, _) = run("links", "check", d.toString)
      assertEquals(code, 1)
      assert(clue(out).contains("nope.md"))
      assert(!clue(out).contains("-> b.md"), "a resolving link must not be reported")
    finally TestFs.removeAllForce(d)
  }
  test("links check: a clean tree exits 0") {
    val d = os.temp.dir()
    try
      os.write(d / "a.md", "[fine](b.md)\n")
      os.write(d / "b.md", "hi\n")
      val (code, out, _) = run("links", "check", d.toString)
      assertEquals(clue(code), 0)
      assert(clue(out).contains("0 dangling"))
    finally TestFs.removeAllForce(d)
  }
  test("links reach: --unreachable names what no root points at") {
    val d = os.temp.dir()
    try
      os.write(d / "root.md", "see [b](b.md)\n")
      os.write(d / "b.md", "and `c.md` in prose\n")
      os.write(d / "c.md", "reached only through prose\n")
      os.write(d / "orphan.md", "nobody links here\n")
      val (code, out, _) = run("links", "reach", d.toString, "--root", "root.md", "--unreachable")
      assertEquals(clue(code), 0)
      assert(clue(out).contains("orphan.md"))
      assert(!clue(out).contains("c.md"), "a prose citation must keep a file OUT of the move list")
    finally TestFs.removeAllForce(d)
  }
  test("links reach: a --leaf is kept itself but stops propagating what it merely mentions") {
    // The 2026-07-26 case in miniature: `archive.md` is a frozen record that MENTIONS `pinned.md`.
    // Without --leaf the mention keeps pinned.md forever; with it, the archive stays and the mention
    // is released. Guards the WIRING — the pure predicate is covered in LinksSuite, which is exactly
    // the split that let an untested code path ship before (SM229).
    val d = os.temp.dir()
    try
      os.write(d / "root.md", "see [archive](archive.md)\n")
      os.write(d / "archive.md", "a past audit mentioned `pinned.md` in passing\n")
      os.write(d / "pinned.md", "nothing alive depends on me\n")
      val (c0, out0, _) = run("links", "reach", d.toString, "--root", "root.md", "--unreachable")
      assertEquals(clue(c0), 0)
      assert(!clue(out0).contains("pinned.md"), "without --leaf the archive's mention keeps it")
      val (c1, out1, _) =
        run("links", "reach", d.toString, "--root", "root.md", "--leaf", "archive.md", "--unreachable")
      assertEquals(clue(c1), 0)
      assert(clue(out1).contains("pinned.md"), "with --leaf the mention no longer keeps it")
      assert(!clue(out1).contains("archive.md"), "the leaf itself is still KEPT, not orphaned")
    finally TestFs.removeAllForce(d)
  }

  test("links check: a .links.ignore entry WITH a reason excuses a by-design dangling link (issue-011)") {
    // The wiring end to end; the pure parse/match halves are covered in LinksSuite (the SM229 split).
    val d = os.temp.dir()
    try
      os.write(d / "a.md", "[built later](gen.html)\n")
      os.write(d / ".links.ignore", "a.md -> gen.html  # generated by the build step\n")
      val (code, out, _) = run("links", "check", d.toString)
      assertEquals(clue(code), 0)
      assert(clue(out).contains("0 dangling"))
      assert(clue(out).contains("ignored by design"), "an exemption must be disclosed, not silent")
      // and WITHOUT a reason the file is rejected loudly: exit 2, a config error, not a link error
      os.write.over(d / ".links.ignore", "a.md -> gen.html\n")
      val (code2, _, err2) = run("links", "check", d.toString)
      assertEquals(clue(code2), 2)
      assert(clue(err2).contains("no reason"))
    finally TestFs.removeAllForce(d)
  }

  // REGRESSION PIN (2026-07-25). The NOTE tier was built that morning for guard-invisible tool-choice
  // mistakes and still missed a bare `printenv` that leaked two live tokens, because it listed
  // interpreters rather than the class. These pin the class, and pin that the FIX is not flagged.
  test("NOTE: bulk environment reads are flagged, and point at tt env") {
    val f = Guardcheck.cmdFindings("printenv")
    assert(clue(f).exists(_.severity == "NOTE"), "the exact shape that leaked must be caught")
    assert(clue(f).exists(_.fix.contains("tt env")), "and it must name the replacement")
    assert(Guardcheck.cmdFindings("env").exists(_.severity == "NOTE"), "a bare env dump")
    assert(Guardcheck.cmdFindings("printenv GITHUB_TOKEN").exists(_.severity == "NOTE"))
  }
  test("NOTE: reading a credentials file is the same class") {
    assert(Guardcheck.cmdFindings("cat /home/x/.netrc").exists(_.severity == "NOTE"))
    assert(Guardcheck.cmdFindings("cat .env").exists(_.severity == "NOTE"))
  }
  // WIDENING PIN (2026-07-26). The 07-25 cut listed printenv, a bare `env` and three credential files.
  // Probed live before widening: `set`, `export -p` and a read of ~/.aws/credentials all came back CLEAN,
  // i.e. the check written to cover the class still under-covered it. Each case below was a real miss.
  test("NOTE: the other whole-environment dumps are the same class") {
    for cmd <- List("set", "export -p", "declare -x", "declare -p", "typeset -x") do
      assert(clue(Guardcheck.cmdFindings(cmd)).exists(_.severity == "NOTE"), cmd)
  }
  test("NOTE: an env dump is still a dump when piped or redirected somewhere") {
    assert(Guardcheck.cmdFindings("env | grep TOKEN").exists(_.severity == "NOTE"))
    assert(Guardcheck.cmdFindings("env > /home/x/e.txt").exists(_.severity == "NOTE"))
  }
  test("NOTE: more credential files, and more ways to read one") {
    for cmd <- List("cat /home/x/.aws/credentials", "head /home/x/.pgpass", "base64 /home/x/.ssh/id_rsa",
                    "cat /home/x/.npmrc", "less /home/x/.kube/config", "cat -n /home/x/.env") do
      assert(clue(Guardcheck.cmdFindings(cmd)).exists(_.severity == "NOTE"), cmd)
  }
  test("NOTE: the dump forms anchor at the command start, so ordinary commands never nag") {
    // `set` and friends ARE the dump only as the whole command; as a trailing word they are data.
    assert(Guardcheck.cmdFindings("tt mode set").forall(_.severity != "NOTE"), "a trailing word 'set'")
    assert(Guardcheck.cmdFindings("set -euo pipefail").forall(_.severity != "NOTE"), "a shell option")
    assert(Guardcheck.cmdFindings("export GITHUB_TOKEN=x").forall(_.severity != "NOTE"), "a plain export")
    // a PUBLIC key is not a secret; a nag people learn to ignore is worse than no nag
    assert(Guardcheck.cmdFindings("cat /home/x/.ssh/id_rsa.pub").forall(_.severity != "NOTE"))
  }
  test("NOTE: the FIX is never flagged, nor is a dir-scoped env run") {
    assert(Guardcheck.cmdFindings("tt env list CLAUDE").isEmpty, "flagging tt env would be self-defeating")
    assert(Guardcheck.cmdFindings("tt env get GITHUB_TOKEN").isEmpty)
    assert(Guardcheck.cmdFindings("tt env has GITHUB_TOKEN").isEmpty)
    // `env --chdir=<abs> <cmd>` is a legitimate dir-scoped run, not a dump
    assert(Guardcheck.cmdFindings("env --chdir=/home/x sbt compile").forall(_.severity != "NOTE"))
  }
  test("a bulk env read still carries NO decision — it nudges, never blocks") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"printenv"}}"""
    val (_, out, _) = runStdin("guardcheck", json, "hook")
    assert(clue(out).contains("systemMessage"))
    assert(!clue(out).contains("permissionDecision"))
  }

  test("rank orders HIGH before MED before NOTE") {
    assert(Guardcheck.rank("HIGH") < Guardcheck.rank("MED"))
    assert(Guardcheck.rank("MED") < Guardcheck.rank("NOTE"))
  }

  test("guardcheck hook: a clean command emits nothing (allow)") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"tt chrono now"}}"""
    val (code, out, _) = runStdin("guardcheck", json, "hook")
    assertEquals(code, 0)
    assertEquals(out, "")
  }
  test("guardcheck with no args prints usage and exits 2") {
    val (code, out, _) = run("guardcheck")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }

  // --- wr stamp (transcript-timestamp retrofit lookup) ---
  test("wr stamp: finds a match and prints timestamp + type + session + snippet") {
    val d = os.temp.dir()
    try
      os.write(d / "abc12345.jsonl",
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T16:48:35.656Z\",\"message\":{\"content\":\"giving ok to mv star THAT I REALLY DO NOT WANT\"}}\n" +
        "{\"type\":\"assistant\",\"timestamp\":\"2026-07-06T16:49:00.000Z\",\"message\":{\"content\":\"noted\"}}\n")
      val (code, out, _) = run("wr", "stamp", d.toString, "REALLY DO NOT WANT")
      assertEquals(code, 0)
      assert(clue(out).contains("2026-07-06T16:48:35.656Z"))
      assert(clue(out).contains("[user]"))
      assert(clue(out).contains("abc12345"))
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp: --user skips non-user entries (exit 1 when only an assistant matches)") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl", "{\"type\":\"assistant\",\"timestamp\":\"2026-07-06T00:00:00Z\",\"message\":{\"content\":\"noted here\"}}\n")
      val (code, out, _) = run("wr", "stamp", d.toString, "noted", "--user")
      assertEquals(code, 1)
      assert(clue(out).toLowerCase.contains("no match"))
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp: sorts matches earliest-first") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl",
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T10:00:00Z\",\"message\":{\"content\":\"beta marker\"}}\n" +
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T09:00:00Z\",\"message\":{\"content\":\"alpha marker\"}}\n")
      val (_, out, _) = run("wr", "stamp", d.toString, "marker")
      assert(clue(out).indexOf("09:00:00") < clue(out).indexOf("10:00:00"))
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp --human keeps a genuine human-typed string line") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl",
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T09:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"UNIQUEPHRASE from BR\"}}\n")
      val (code, out, _) = run("wr", "stamp", d.toString, "UNIQUEPHRASE", "--human")
      assertEquals(code, 0)
      assert(clue(out).contains("2026-07-06T09:00:00Z"))
      assert(clue(out).contains("[user]"))
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp --human DROPS a tool_result echo (type==user but has toolUseResult) that --user would keep") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl",
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T09:00:00Z\",\"toolUseResult\":{\"stdout\":\"x\"}," +
          "\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t1\",\"content\":\"ECHOMARK back\"}]}}\n")
      // --human filters the echo out entirely → no matches (exit 1)
      val (codeH, outH, _) = run("wr", "stamp", d.toString, "ECHOMARK", "--human")
      assertEquals(codeH, 1)
      assert(clue(outH.toLowerCase).contains("no match"))
      // the coarse --user WOULD keep it (the very footgun --human fixes)
      assertEquals(run("wr", "stamp", d.toString, "ECHOMARK", "--user")._1, 0)
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp --human drops isMeta chrome and <command-name> wrappers") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl",
        "{\"type\":\"user\",\"isMeta\":true,\"timestamp\":\"2026-07-06T09:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"METAMARK ctx\"}}\n" +
          "{\"type\":\"user\",\"timestamp\":\"2026-07-06T09:01:00Z\",\"message\":{\"role\":\"user\",\"content\":\"<command-name>/context</command-name> CMDMARK\"}}\n")
      assertEquals(run("wr", "stamp", d.toString, "METAMARK", "--human")._1, 1) // meta dropped
      assertEquals(run("wr", "stamp", d.toString, "CMDMARK", "--human")._1, 1)  // command wrapper dropped
    finally TestFs.removeAllForce(d)
  }
  test("wr stamp --human keeps an array text block (image+text style paste)") {
    val d = os.temp.dir()
    try
      os.write(d / "s.jsonl",
        "{\"type\":\"user\",\"timestamp\":\"2026-07-06T09:00:00Z\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"ARRTEXTMARK here\"}]}}\n")
      val (code, out, _) = run("wr", "stamp", d.toString, "ARRTEXTMARK", "--human")
      assertEquals(code, 0)
      assert(clue(out).contains("[user]"))
    finally TestFs.removeAllForce(d)
  }
  test("wr with no args prints usage and exits 2") {
    val (code, out, _) = run("wr")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }

  // --- svg (textual sequence-diagram spec → self-contained, theme-aware SVG for blogs & reports) ---
  test("svg sequence: renders an <svg> with lifeline labels and a message label to stdout") {
    val f = os.temp(contents = "actor Alice\nactor Bob\nAlice -> Bob: hello\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).startsWith("<svg"))
      assert(clue(out).contains("Alice"))
      assert(clue(out).contains("Bob"))
      assert(clue(out).contains("hello"))
      assert(clue(out).contains("</svg>"))
    finally os.remove(f)
  }
  test("svg --sequence-diagram alias works and includes the title") {
    val f = os.temp(contents = "title: My Flow\nA -> B: x\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "--sequence-diagram", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("My Flow"))
      assert(clue(out).contains("class=\"title\""))
    finally os.remove(f)
  }
  test("svg: a return arrow (-->) is dashed and XML metacharacters are escaped") {
    val f = os.temp(contents = "A --> B: a < b & c\n", suffix = ".txt")
    try
      val (_, out, _) = run("svg", "sequence", f.toString)
      assert(clue(out).contains("class=\"ret\"")) // dashed return line
      assert(clue(out).contains("a &lt; b &amp; c")) // escaped, not raw
      assert(!clue(out).contains("a < b & c"))
    finally os.remove(f)
  }
  test("svg: a self-message (A -> A) draws a loop path and does not crash") {
    val f = os.temp(contents = "A -> A: think\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("think"))
      assert(clue(out).contains("<path")) // the loop
    finally os.remove(f)
  }
  test("svg output is well-formed XML (title/message/note metachars all escaped)") {
    val f = os.temp(contents = "title: T & U\nactor A\nA -> A: x < y\nnote over A: n > m\n", suffix = ".txt")
    try
      val (_, out, _) = run("svg", "sequence", f.toString)
      val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(java.io.ByteArrayInputStream(out.getBytes("UTF-8")))
      assertEquals(doc.getDocumentElement.getTagName, "svg") // parses without throwing
    finally os.remove(f)
  }
  test("svg sequence writes to a file when an out path is given") {
    val d = os.temp.dir()
    try
      val in = d / "s.txt"; os.write(in, "A -> B: hi\n")
      val outp = d / "s.svg"
      val (code, out, _) = run("svg", "sequence", in.toString, outp.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("wrote auto/opaque sequence diagram"))
      assert(os.exists(outp))
      assert(clue(os.read(outp)).contains("<svg"))
    finally TestFs.removeAllForce(d)
  }
  test("svg with no args prints usage and exits 2") {
    val (code, out, _) = run("svg")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
    assert(clue(out).toLowerCase.contains("sequence"))
  }
  test("svg: a message whose text begins with ':' spawns no phantom lifeline (leading-colon regression)") {
    // seqspec bug: `to` was `\S+` (colon is \S), so `A -> B: :Z cue` captured to="B:" — a 3rd, phantom lifeline.
    val d = os.temp.dir()
    try
      val in = d / "s.txt"; os.write(in, "actor A\nactor B\nA -> B: :Z cue tired\n")
      val outp = d / "s.svg"
      val (code, out, _) = run("svg", "sequence", in.toString, outp.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("2 lifelines")) // A and B only, not a phantom "B:"
      assert(clue(os.read(outp)).contains(":Z cue tired")) // the colon-led text still renders
    finally TestFs.removeAllForce(d)
  }
  test("svg --dark emits a fixed dark palette and no media query") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "sequence", f.toString, "--dark")
      assertEquals(code, 0)
      assert(clue(out).contains("--fg:#e6e6f0")) // dark foreground
      assert(!clue(out).contains("prefers-color-scheme")) // tailored theme has no media query
    finally os.remove(f)
  }
  test("svg --light emits a fixed light palette and no media query") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (_, out, _) = run("svg", "sequence", f.toString, "--light")
      assert(clue(out).contains("--fg:#1b1b2b")) // light foreground
      assert(!clue(out).contains("prefers-color-scheme"))
    finally os.remove(f)
  }
  test("svg default theme is auto (adapts via prefers-color-scheme)") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (_, out, _) = run("svg", "sequence", f.toString)
      assert(clue(out).contains("prefers-color-scheme")) // media query present
      assert(clue(out).contains("--fg:#1b1b2b")) // with the light base
    finally os.remove(f)
  }
  test("svg default background is opaque (a theme-coloured canvas rect + --bg var)") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("class=\"canvas\"")) // background rect present by default
      assert(clue(out).contains("--bg:")) // theme background colour var
    finally os.remove(f)
  }
  test("svg --transparent omits the background rect") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (code, out, _) = run("svg", "sequence", f.toString, "--transparent")
      assertEquals(code, 0)
      assert(!clue(out).contains("class=\"canvas\"")) // no background rect
    finally os.remove(f)
  }

  // --- ascii (SAME spec as svg, shared via seqspec.scala → monospace box-drawing art) ---
  test("ascii sequence: renders lifelines, a message label, and box-drawing glyphs") {
    val f = os.temp(contents = "actor Alice\nactor Bob\nAlice -> Bob: hello\n", suffix = ".txt")
    try
      val (code, out, _) = run("ascii", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("Alice"))
      assert(clue(out).contains("Bob"))
      assert(clue(out).contains("hello"))
      assert(clue(out).contains("│")) // box-drawing lifeline
      assert(clue(out).contains("▶")) // filled arrowhead
    finally os.remove(f)
  }
  test("ascii --pure uses strict 7-bit ASCII (no box-drawing glyphs)") {
    val f = os.temp(contents = "A -> B: x\n", suffix = ".txt")
    try
      val (code, out, _) = run("ascii", "sequence", f.toString, "--pure")
      assertEquals(code, 0)
      assert(clue(out).contains("|")) // ascii lifeline
      assert(clue(out).contains(">")) // ascii arrowhead
      assert(!clue(out).contains("│")) // no unicode lifeline
      assert(!clue(out).contains("▶"))
    finally os.remove(f)
  }
  test("ascii self-message and note render without crashing") {
    val f = os.temp(contents = "actor A\nA -> A: think\nnote over A: hmm\n", suffix = ".txt")
    try
      val (code, out, _) = run("ascii", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("think"))
      assert(clue(out).contains("hmm"))
    finally os.remove(f)
  }
  test("ascii writes to a file when an out path is given") {
    val d = os.temp.dir()
    try
      val in = d / "s.txt"; os.write(in, "A -> B: hi\n")
      val outp = d / "s.art"
      val (code, out, _) = run("ascii", "sequence", in.toString, outp.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("wrote"))
      assert(os.exists(outp))
    finally TestFs.removeAllForce(d)
  }
  test("ascii with no args prints usage and exits 2") {
    val (code, out, _) = run("ascii")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }

  // --- gvdot (SAME spec → graphviz DOT rendered via `dot`; the DOT-gen path needs no `dot` installed) ---
  test("gvdot sequence: emits valid-looking DOT with headers, lifelines, and a message edge") {
    val f = os.temp(contents = "actor Alice\nactor Bob\nAlice -> Bob: hello\n", suffix = ".txt")
    try
      val (code, out, _) = run("gvdot", "sequence", f.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("digraph seq"))
      assert(clue(out).contains("Alice"))
      assert(clue(out).contains("Bob"))
      assert(clue(out).contains("hello"))
      assert(clue(out).contains("->")) // edges present
    finally os.remove(f)
  }
  test("gvdot: a note renders as a note-shaped node") {
    val f = os.temp(contents = "actor A\nnote over A: hmm\n", suffix = ".txt")
    try
      val (_, out, _) = run("gvdot", "sequence", f.toString)
      assert(clue(out).contains("shape=note"))
      assert(clue(out).contains("hmm"))
    finally os.remove(f)
  }
  test("gvdot escapes double-quotes in labels (valid DOT, no injection)") {
    val f = os.temp(contents = "A -> B: say \"hi\"\n", suffix = ".txt")
    try
      val (_, out, _) = run("gvdot", "sequence", f.toString)
      assert(clue(out).contains("\\\"hi\\\"")) // quotes escaped for DOT
    finally os.remove(f)
  }
  test("gvdot with no args prints usage and exits 2") {
    val (code, out, _) = run("gvdot")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("usage"))
  }
  /** Is graphviz `dot` on PATH? Probed HERE via os.proc (not imported from the tool) — the suite runs tools as
    * subprocesses and deliberately does not import them, so it can't call `Gvdot.dotAvailable` directly. */
  private lazy val dotAvailable: Boolean =
    try os.proc("dot", "-V").call(check = false, stdout = os.Pipe, stderr = os.Pipe).exitCode == 0
    catch case _: Throwable => false
  test("gvdot RENDER path: with an out path, shells to `dot` and writes a non-empty image (guarded by dot present)") {
    // The effectful driver (spawn `dot`, write a file) — the tool's whole point — had zero coverage; the pure
    // DOT-gen path above needs no `dot`. Guarded by `assume` so the suite still passes where graphviz is absent.
    assume(dotAvailable, "graphviz `dot` not on PATH — skipping the effectful render-path test")
    val d = os.temp.dir()
    try
      val in = d / "s.txt"; os.write(in, "actor Alice\nactor Bob\nAlice -> Bob: hello\n")
      val outp = d / "s.svg" // svg format is textual + self-contained; easy to assert non-empty
      val (code, out, err) = run("gvdot", "sequence", in.toString, outp.toString)
      assertEquals(code, 0, clue(err))
      assert(clue(out).contains("wrote svg via graphviz dot"))
      assert(os.exists(outp))
      assert(clue(os.size(outp)) > 0L)
    finally TestFs.removeAllForce(d)
  }

  // --- statusline (format the CC statusLine stdin JSON into one line; SM039) ---
  test("statusline: formats model + cost + context + rate limits into one line") {
    val now = 1_000_000_000_000L
    val resetsSec = now / 1000L + 3 * 86400 // 3 days later, in SECONDS
    val json = s"""{"model":{"display_name":"Opus 4.8","id":"opus"},"cost":{"total_cost_usd":12.34},""" +
      s""""context_window":{"used_percentage":41},"rate_limits":{"five_hour":{"used_percentage":30},""" +
      s""""seven_day":{"used_percentage":14,"resets_at":$resetsSec}}}"""
    val (code, out, _) = runStdin("statusline", json, "--now-ms", now.toString)
    assertEquals(code, 0)
    assert(clue(out).contains("genscalator")) // brand prefix
    assert(clue(out).contains("o4.8")) // model label compacted: Opus 4.8 -> o4.8 (lower-case o, no ctx here)
    assert(clue(out).contains("$12")) // whole dollars, no cents (12.34 -> 12); bare $ since the 2026-07-24 diet
    assert(!clue(out).contains("$12.34")) // cents dropped
    assert(!clue(out).contains("cost")) // the "cost" label is gone ($ self-labels)
    assert(clue(out).contains("ctx·41%")) // dieted from ctx-fill + middot-glued 2026-07-24
    assert(clue(out).contains("lim·%·res·"))  // the gray legend mirrors label·%·countdown, WELDED to its first cluster
    assert(!clue(out).contains("lim·reset")) // the old long legend must not come back
    assert(clue(out).contains("5h·30%"))       // 5h cluster (no resets_at provided here)
    assert(clue(out).contains("w·14%·3d"))    // weekly cluster (wk->w): label·%·reset all middot-glued
  }
  test("statusline: missing rate_limits degrades gracefully (shows what's present, no crash)") {
    // --limits-file to a nonexistent path: this test asserts lim-block ABSENCE, so it must be hermetic
    // against the DEFAULT ~/.claude/gs-limits.json (a live `tt limit` declaration would light the block —
    // caught by the buildnative parity run 2026-07-24, first live specimen of the leak).
    val (code, out, _) = runStdin("statusline", """{"model":{"id":"haiku"},"cost":{"total_cost_usd":0.5}}""",
      "--limits-file", "/nonexistent/gs-limits.json")
    assertEquals(code, 0)
    assert(clue(out).contains("haiku"))
    assert(clue(out).contains("$0")) // 0.50 truncates to whole dollars -> $0
    assert(!clue(out).contains("w·")) // no rate_limits → no weekly cluster
    assert(!clue(out).contains("lim·")) // legend suppressed when neither limit is present
  }
  test("statusline: empty/invalid JSON prints an empty line at exit 0 (never breaks the prompt)") {
    val (code, out, _) = runStdin("statusline", "not json at all")
    assertEquals(code, 0)
    assertEquals(out, "")
  }
  test("statusline: resets_at given in MILLISECONDS is auto-detected (not multiplied again)") {
    val now = 1_000_000_000_000L
    val resetsMs = now + 2 * 86400_000L // 2 days later, already in MS (> 1e12)
    val json = s"""{"rate_limits":{"seven_day":{"used_percentage":50,"resets_at":$resetsMs}}}"""
    val (_, out, _) = runStdin("statusline", json, "--now-ms", now.toString)
    assert(clue(out).contains("w·50%·2d")) // % and reset joined; MS resets_at auto-detected to 2d
    assert(clue(out).contains("lim·%·res")) // legend present
  }
  test("statusline: five_hour resets_at counts down largest-unit-only (2026-07-24 diet; relResetFine retired)") {
    val now = 1_000_000_000_000L
    val resetSec = now / 1000L + (2 * 3600 + 34 * 60) // 2h34m later, in SECONDS
    val json = s"""{"rate_limits":{"five_hour":{"used_percentage":68,"resets_at":$resetSec}}}"""
    val (_, out, _) = runStdin("statusline", json, "--now-ms", now.toString)
    assert(clue(out).contains("5h·68%·2h")) // largest unit only, like the weekly cluster
    assert(!clue(out).contains("2h34m"))    // the fine h+m form is retired
  }
  test("statusline: an EXTRA rate_limits window (future per-model weekly) renders with a dieted label") {
    // CC 2.1.218 sends only five_hour + seven_day (verified live 2026-07-24); this pins the future-proofing:
    // the day CC adds a per-model weekly window, it lights up as e.g. `f5 77%·3d` with zero code changes.
    val now = 1_000_000_000_000L
    val resetsSec = now / 1000L + 3 * 86400
    val json = s"""{"rate_limits":{"seven_day":{"used_percentage":41,"resets_at":$resetsSec},""" +
      s""""seven_day_fable":{"used_percentage":77,"resets_at":$resetsSec}}}"""
    val (_, out, _) = runStdin("statusline", json, "--now-ms", now.toString)
    assert(clue(out).contains("w·41%·3d"))  // the known weekly cluster still renders
    assert(clue(out).contains("f5·77%·3d")) // the unknown window: window words dropped, model word compacted
  }
  test("statusline: a usage limit at/above the warn threshold turns BOTH its % and its reset red") {
    val now = 1_000_000_000_000L
    val resetSec = now / 1000L + 3600 // 1h later
    val json = s"""{"rate_limits":{"five_hour":{"used_percentage":85,"resets_at":$resetSec}}}"""
    val (_, out, _) = runStdin("statusline", json, "--now-ms", now.toString)
    assert(clue(out).contains("38;5;203m5h·85%·1h")) // % AND reset sit inside ONE red span (reset reddens with its limit)
  }
  test("statusline: --warn makes the threshold configurable (85% stays non-red under --warn 90)") {
    val now = 1_000_000_000_000L
    val resetSec = now / 1000L + 3600
    val json = s"""{"rate_limits":{"five_hour":{"used_percentage":85,"resets_at":$resetSec}}}"""
    val (_, out, _) = runStdin("statusline", json, "--now-ms", now.toString, "--warn", "90")
    assert(clue(out).contains("38;5;214m5h·85%·1h")) // 85% is orange (>=70) but NOT red under --warn 90; reset shares the hue
    assert(!clue(out).contains("38;5;203m5h"))       // the 5h cluster (incl its reset) is not red
  }
  test("statusline: ctx reds at the dumb-zone threshold (Z, default 30%), oranges at 0.8*Z, green below") {
    val now = 1_000_000_000_000L
    val (_, outHi, _)  = runStdin("statusline", """{"context_window":{"used_percentage":35}}""", "--now-ms", now.toString)
    assert(clue(outHi).contains("38;5;203mctx·35%"))  // 35% >= 30% (Z) -> red (dumb-zone risk)
    val (_, outMid, _) = runStdin("statusline", """{"context_window":{"used_percentage":26}}""", "--now-ms", now.toString)
    assert(clue(outMid).contains("38;5;214mctx·26%")) // 26% >= 24% (0.8*Z compact trigger) -> orange
    val (_, outLo, _)  = runStdin("statusline", """{"context_window":{"used_percentage":15}}""", "--now-ms", now.toString)
    assert(clue(outLo).contains("38;5;114mctx·15%"))  // 15% -> healthy green (well inside the smart zone)
    assert(!clue(outLo).contains("38;5;203mctx"))      // and not red at 90%-style thresholds
  }
  test("statusline: --ctx-warn makes the dumb-zone threshold configurable (35% non-red under --ctx-warn 40)") {
    val now = 1_000_000_000_000L
    val (_, out, _) = runStdin("statusline", """{"context_window":{"used_percentage":35}}""", "--now-ms", now.toString, "--ctx-warn", "40")
    assert(!clue(out).contains("38;5;203mctx")) // 35% < 40% raised threshold -> not red
  }
  test("statusline: ctx past dumb-zone (75%) -> bold bright-red + dumb-zone flag") {
    val (_, out, _) = runStdin("statusline", """{"context_window":{"used_percentage":80}}""", "--now-ms", "1000000000000")
    assert(clue(out).contains("1;38;5;196mctx·80% dumb-zone"))
  }
  test("statusline: ctx past auto-compact (92%) -> bold reverse-red + auto-compact flag (supersedes dumb-zone)") {
    val (_, out, _) = runStdin("statusline", """{"context_window":{"used_percentage":95}}""", "--now-ms", "1000000000000")
    assert(clue(out).contains("7;1;38;5;196mctx·95% auto-compact!"))
    assert(!clue(out).contains("dumb-zone"))
  }
  test("statusline: --dumb-zone / --auto-compact thresholds are configurable") {
    val (_, out, _) = runStdin("statusline", """{"context_window":{"used_percentage":65}}""", "--now-ms", "1000000000000", "--dumb-zone", "60")
    assert(clue(out).contains("ctx·65% dumb-zone"))
  }
  test("statusline: prepends a HH:MM:SS wall clock, and abbreviates the model label") {
    val (_, out, _) = runStdin("statusline", """{"model":{"display_name":"Fable 5 (1M context)"}}""", "--now-ms", "1000000000000")
    assert("""\d\d:\d\d:\d\d""".r.findFirstIn(out).isDefined, clue(out)) // a HH:MM:SS clock is present
    assert(clue(out).contains("f5·1M")) // Fable 5 (1M context) -> f5·1M (compact SM117 form; middot 2026-07-19)
    val (_, out2, _) = runStdin("statusline",
      """{"model":{"display_name":"Fable 5"},"context_window":{"used_percentage":11,"context_window_size":1000000}}""",
      "--now-ms", "1000000000000")
    assert(clue(out2).contains("f5·1M")) // measured context_window_size feeds the suffix even with a bare name (2026-07-19)
  }

  // --- SM117 status-line gauges: pure helpers + transcript parsing + tok/tired? segments ---
  test("statusline SM117 pure helpers: shortModel / formatTokens / tokGauge") {
    import StatuslineTool.*
    assertEquals(shortModel("Opus 4.8 (1M context)"), "o4.8·1M")
    assertEquals(shortModel("Fable 5"), "f5")
    assertEquals(shortModel("Sonnet 5"), "s5")
    assertEquals(shortModel("Haiku 4.5"), "h4.5")
    // measured ctx size (context_window.context_window_size) beats the name-parse; name stays the fallback.
    // Regression 2026-07-19: F5's display_name is bare "Fable 5", so the name-parsed "/1M" vanished at the warp.
    assertEquals(shortModel("Fable 5", Some(1_000_000L)), "f5·1M")
    assertEquals(shortModel("Fable 5", Some(200_000L)), "f5·200k")
    assertEquals(shortModel("Opus 4.8 (1M context)", Some(200_000L)), "o4.8·200k") // measured wins over the name
    assertEquals(formatCtxSize(1_000_000L), "1M")   // nameplate: round millions stay whole, not "1.0M"
    assertEquals(formatCtxSize(1_500_000L), "1.5M")
    assertEquals(formatCtxSize(200_000L), "200k")
    assertEquals(formatTokens(5008654L), "5.0M")
    assertEquals(formatTokens(178118L), "178k")
    assertEquals(formatTokens(950L), "950")
    assertEquals(formatTokens(1_000_000L), "1.0M")
    assertEquals(tokGauge(1_000_000L, 3_000_000L, 6_000_000L), "38;5;42")  // green base
    assertEquals(tokGauge(4_000_000L, 3_000_000L, 6_000_000L), "38;5;214") // orange past warn
    assertEquals(tokGauge(7_000_000L, 3_000_000L, 6_000_000L), Red)        // red past danger
  }

  test("statusline SM163 box line: pure parsers + renderBox severity lead") {
    import StatuslineTool.*
    import BoxStats.*
    assertEquals(parseMemInfo("MemTotal:       32505856 kB\nMemFree:         1234 kB\nMemAvailable:   12582912 kB\n"),
                 Some((32505856L, 12582912L)))
    assertEquals(parseLoadAvg("3.50 2.10 1.00 2/1234 5678\n"), Some(3.5))
    assertEquals(parseVmRssKb("Name:\tjava\nVmPeak:\t1 kB\nVmRSS:\t 8493465 kB\nThreads:\t99\n"), Some(8493465L))
    // low: all segments under their orange thresholds -> green "box health: good" lead
    val healthy = BoxInfo(memUsedKb = 10485760L, memTotalKb = 32505856L, load1 = 2.0, cores = 8,
                          tempC = Some(55), jvmCount = 2, jvmRssKb = 1048576L, bloopRssKb = None)
    val outH = renderBox(healthy)
    assert(clue(outH).contains("box health: good"))
    assert(clue(outH).contains("mem 32%·10.0G·31.0G")) // leading % = the number the colour grades on; G on both (BR)
    assert(clue(outH).contains("load 25%·2.0avg·8cores")) // label stays `load`: it IS loadavg over cores, not a cpu%; every number self-describes
    assert(clue(outH).contains("temp 55C"))
    assert(clue(outH).contains("jvm 2x1.0G"))
    assert(!clue(outH).contains("bloop"))
    // one orange segment (a 2G+ bloop) flips the lead to "box health: fair"
    val huffing = healthy.copy(bloopRssKb = Some(3145728L), jvmRssKb = 4194304L, jvmCount = 3)
    val outW = renderBox(huffing)
    assert(clue(outW).contains("box health: fair"))
    assert(clue(outW).contains("bloop 3.0G"))
    // any red segment (the lived 10.4GB bloop, or mem >= 90%) flips the lead to "box health: poor"
    val swamped = healthy.copy(bloopRssKb = Some(10905190L))
    assert(clue(renderBox(swamped)).contains("box health: poor"))
    assert(clue(renderBox(healthy.copy(memUsedKb = 30408704L))).contains("box health: poor"))
    // jvm VOTES on COUNT (BR 2026-09-11), never on RSS — those bytes are already graded by `mem`, and
    // letting them vote twice would redden the lead twice for one cause. 4 JVMs is orange, 6 is red.
    assert(clue(renderBox(healthy.copy(jvmCount = 3))).contains("box health: good"))
    assert(clue(renderBox(healthy.copy(jvmCount = 4))).contains("box health: fair"))
    assert(clue(renderBox(healthy.copy(jvmCount = 6))).contains("box health: poor"))
    // and a big RSS on FEW jvms must NOT move the lead: that is mem's job, not this segment's
    assert(clue(renderBox(healthy.copy(jvmCount = 2, jvmRssKb = 20971520L))).contains("box health: good"))
    // disk segment: leading % is USED (grades the colour), the absolute is FREE; joins the severity vote
    val withDisk = healthy.copy(diskFreeKb = 115343360L, diskTotalKb = 524288000L) // 110G free of 500G = 78% used
    val outD = renderBox(withDisk)
    assert(clue(outD).contains("disk 78%·110Gfree")) // whole G, no decimal (BR)
    assert(clue(outD).contains("box health: good"))                     // 78% < 80 stays green
    assert(clue(renderBox(healthy.copy(diskFreeKb = 78643200L, diskTotalKb = 524288000L)))
      .contains("box health: fair"))                                 // 85% used -> orange flips the lead
    assert(!clue(outH).contains("disk"))                             // no disk data -> no segment
    // The three leads are PADDED to one width so the first segment cannot jitter sideways as the
    // verdict changes. That width is no longer "genscalator".length: the wording could not fit 11,
    // and a stable column within the row was worth more than the cross-row rule (BR 2026-09-11).
    val leads = Vector(outH, outW, renderBox(swamped)).map(_.replaceAll("\\[[0-9;]*m", ""))
    assertEquals(leads.map(_.indexOf(" mem ")).distinct.size, 1, clue(leads))
  }

  test("bloop T3: signature predicate + the red-only restart? hint on the box line") {
    import BoxStats.isBloopCmdline
    // signature: classpath entries under ~/.cache/bloop match; a plain JVM does not
    assert(isBloopCmdline("java -cp /home/x/.cache/bloop/semanticdb.jar x.Main"))
    assert(isBloopCmdline("java -Xmx4G bloop.BloopServer"))
    assert(!isBloopCmdline("java -cp /opt/app/app.jar com.example.Main"))
    // the 2026-07-19 live catch: Metals embeds bloop jars, so a bare substring matched 2 Metals JVMs;
    // killing those would take down the editor's language server. Any metals mention excludes.
    assert(!isBloopCmdline("java -cp /home/x/.cache/metals/bloop-frontend.jar scala.meta.metals.Main"))
    // advisory hint: RED bloop (>=6G) says restart?, orange (>=2G) does not; render path never acts
    val base = BoxStats.BoxInfo(memUsedKb = 8388608L, memTotalKb = 33554432L, load1 = 1.0,
      cores = 8, tempC = None, jvmCount = 1, jvmRssKb = 1048576L, bloopRssKb = Some(7L * 1048576))
    assert(clue(StatuslineTool.renderBox(base)).contains("restart?"))
    assert(!clue(StatuslineTool.renderBox(base.copy(bloopRssKb = Some(3L * 1048576)))).contains("restart?"))
  }
  test("bloop T3 cli: --help exits 0, unknown verb aborts loudly with exit 2") {
    val (hc, hout, _) = run("bloop", "--help")
    assertEquals(hc, 0)
    assert(clue(hout).contains("tt bloop"))
    val (wc, _, werr) = run("bloop", "wat")
    assertEquals(wc, 2)
    assert(clue(werr).contains("unknown arguments"))
  }
  test("statusline SM119 sortModes: stable canonical order regardless of +/- add/remove history") {
    import StatuslineTool.*
    // same SET, different insertion orders -> identical render order (the whole point of SM119)
    val a = sortModes(Seq("Solo", "Afk", "RotVigil"))
    val b = sortModes(Seq("RotVigil", "Afk", "Solo"))
    assertEquals(a, b)
    assertEquals(a, Seq("Afk", "Solo", "RotVigil"))                       // session frame first, agent-vigilance after
    assertEquals(sortModes(Seq("zzz", "TokSpend", "aaa")),                // unknowns sort alphabetically AFTER known
                 Seq("TokSpend", "aaa", "zzz"))
    assertEquals(sortModes(Seq("DumbZone?", "DumbZone")),                 // ?-inferred sorts just after its base (SM118)
                 Seq("DumbZone", "DumbZone?"))
  }

  test("statusline SM128 TranscriptStats.of: agentTokens (excl sidechain), humanChars, sinceWarpTokens (reset at compact_boundary)") {
    val lines = List(
      """{"type":"assistant","isSidechain":false,"message":{"usage":{"output_tokens":100}}}""",
      """{"type":"assistant","isSidechain":true,"message":{"usage":{"output_tokens":50}}}""",  // sidechain: excluded
      """{"type":"user","message":{"role":"user","content":"hello"}}""",                        // 5 human chars
      """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","content":"x"}]}}""", // tool result: excluded
      """{"type":"system","subtype":"compact_boundary"}""",                                     // WARP: resets sinceWarp
      """{"type":"assistant","isSidechain":false,"message":{"usage":{"output_tokens":30}}}""",  // after the warp
      """{bad json""",                                                                          // skipped
      """{"type":"system","message":{}}"""
    )
    val s = StatuslineTool.TranscriptStats.of(lines)
    assertEquals(s.agentTokens, 130L)    // 100 + 30 (50 sidechain excluded); cumulative ACROSS the warp
    assertEquals(s.humanChars, 5L)       // "hello"; the array-content (tool-result) user excluded
    assertEquals(s.sinceWarpTokens, 30L) // only the 30 after the last compact_boundary
  }

  test("statusline SM128 render: rot?/tot gauges + showTot toggle (pure, no COLUMNS dependency)") {
    import StatuslineTool.*
    val withTot = render("{}", 1000000000000L, rotTokens = Some(400000L), totTokens = Some(6500000L), showTot = true)
    assert(clue(withTot).contains("rot?↑400k"))  // ↑ marks output-flow (vs ctx's % occupancy); `·` glues states, `↑` glues flows
    assert(clue(withTot).contains("tot↑6.5M"))
    val noTot = render("{}", 1000000000000L, rotTokens = Some(400000L), totTokens = Some(6500000L), showTot = false)
    assert(clue(noTot).contains("rot?↑400k"))
    assert(!clue(noTot).contains("tot"))          // tot dropped when showTot=false
  }

  test("statusline SM128: rot? segment appears from the transcript; --rot-only drops tot") {
    val tmp = java.nio.file.Files.createTempFile("tt-transcript", ".jsonl")
    java.nio.file.Files.writeString(tmp,
      """{"type":"assistant","isSidechain":false,"message":{"usage":{"output_tokens":1500000}}}""" + "\n")
    val json = s"""{"context_window":{"used_percentage":20},"transcript_path":"${jsonEscape(tmp.toString)}"}"""
    val (code, out, _) = runStdin("statusline", json, "--now-ms", "1000000000000")
    assertEquals(code, 0)
    assert(clue(out).contains("rot?↑1.5M")) // since-warp == cumulative here (no compact_boundary in this transcript)
    val (_, rotOnly, _) = runStdin("statusline", json, "--now-ms", "1000000000000", "--rot-only")
    assert(clue(rotOnly).contains("rot?↑1.5M"))
    assert(!clue(rotOnly).contains("tot"))
    java.nio.file.Files.deleteIfExists(tmp)
  }

  test("statusline SM117: tired? nudge is OPT-IN (off by default, on past --tired-chars)") {
    val tmp = java.nio.file.Files.createTempFile("tt-transcript2", ".jsonl")
    java.nio.file.Files.writeString(tmp,
      """{"type":"user","message":{"content":"aaaaaaaaaa"}}""" + "\n") // 10 human chars
    val json = s"""{"transcript_path":"${jsonEscape(tmp.toString)}"}"""
    val (_, off, _) = runStdin("statusline", json, "--now-ms", "1000000000000")
    assert(!clue(off).contains("tired?")) // off without a threshold
    val (_, on, _) = runStdin("statusline", json, "--now-ms", "1000000000000", "--tired-chars", "5")
    assert(clue(on).contains("tired?")) // 10 >= 5 -> gentle nudge
    java.nio.file.Files.deleteIfExists(tmp)
  }

  // --- --help across tools (elaborate, human-friendly per-tool help; 2026-07-13) ---
  test("--help prints elaborate help (tagline + Full reference), exits 0, across tools + insertion shapes") {
    // one per batch + each structurally-distinct insertion: block sys.exit (chrono), stdin-precedence
    // (statusline), the `--` caveat (verify), seqspec dep (svg), top-level Help val (text), return 0
    // (harden), expression-style dispatch (wr), quoted-arg-safe contains (guardcheck).
    val tools = List("chrono", "statusline", "verify", "svg", "text", "harden", "wr", "guardcheck")
    for tool <- tools do
      val (code, out, _) = run(tool, "--help")
      assertEquals(code, 0, s"$tool --help should exit 0")
      assert(out.contains(s"tt $tool —"), s"$tool --help missing tagline; got:\n$out")
      assert(out.contains("Full reference:"), s"$tool --help missing 'Full reference:'; got:\n$out")
  }
  test("statusline --help does not block on stdin (help check precedes the stdin read)") {
    val (code, out, _) = run("statusline", "--help") // no stdin provided; must not hang
    assertEquals(code, 0)
    assert(out.contains("statusLine"), clue(out))
  }
  test("-h short form also prints help and exits 0") {
    val (code, out, _) = run("chrono", "-h")
    assertEquals(code, 0)
    assert(out.contains("tt chrono —"), clue(out))
  }

  // --- json (SM228: read a JSON file — the verb whose absence let a raw python3 reflex through) ---
  // These matter beyond their assertions: this suite runs each tool through `scala-cli run
  // tools/<t>.scala`, the SAME single-file path the tt launcher falls back to whenever the native
  // binary is stale. json.scala depends on minijson.scala, and without a `//> using file` directive it
  // compiled fine under `scala-cli test tools` (whole-directory) while failing with 41 errors on that
  // path. A tool absent from this suite is a tool whose real launcher path nothing checks.
  private val jsonFixture =
    """{"name":"gs","version":3,"permissions":{"allow":["a","b","c"]},"hooks":[{"matcher":"Bash"}]}"""

  test("json check: well-formed file exits 0 and names the root kind") {
    val f = os.temp(contents = jsonFixture, suffix = ".json")
    try
      val (code, out, _) = run("json", "check", f.toString)
      assertEquals(code, 0)
      assert(out.contains("ok:") && out.contains("object"), clue(out))
    finally os.remove(f)
  }
  test("json check: malformed file exits 2 and says so") {
    val f = os.temp(contents = """{"a": }""", suffix = ".json")
    try
      val (code, _, err) = run("json", "check", f.toString)
      assertEquals(code, 2)
      assert(err.contains("malformed json"), clue(err))
    finally os.remove(f)
  }
  test("json get: dot path with a numeric array index prints the scalar unquoted") {
    val f = os.temp(contents = jsonFixture, suffix = ".json")
    try
      assertEquals(run("json", "get", f.toString, "name"), (0, "gs", ""))
      assertEquals(run("json", "get", f.toString, "permissions.allow.2")._2, "c")
      assertEquals(run("json", "get", f.toString, "hooks.0.matcher")._2, "Bash")
      assertEquals(run("json", "get", f.toString, "version")._2, "3") // whole number, no decimal tail
    finally os.remove(f)
  }
  test("json keys: object keys sorted; array reports its size") {
    val f = os.temp(contents = jsonFixture, suffix = ".json")
    try
      assertEquals(run("json", "keys", f.toString)._2.linesIterator.toList,
        List("hooks", "name", "permissions", "version"))
      assertEquals(run("json", "keys", f.toString, "permissions.allow")._2, "[array of 3]")
    finally os.remove(f)
  }
  test("json pretty: output re-parses, so the renderer emits valid json") {
    val f = os.temp(contents = jsonFixture, suffix = ".json")
    try
      val (code, out, _) = run("json", "pretty", f.toString)
      assertEquals(code, 0)
      assert(MiniJson.parse(out).isDefined, clue(out))
    finally os.remove(f)
  }
  test("json: a bad path and a missing file both exit 2 with a locating message") {
    val f = os.temp(contents = jsonFixture, suffix = ".json")
    try
      val (c1, _, e1) = run("json", "get", f.toString, "nope")
      assertEquals(c1, 2); assert(e1.contains("no such key"), clue(e1))
      val (c2, _, e2) = run("json", "get", f.toString, "permissions.allow.9")
      assertEquals(c2, 2); assert(e2.contains("out of bounds"), clue(e2))
      val (c3, _, e3) = run("json", "check", "/no/such/file.json")
      assertEquals(c3, 2); assert(e3.contains("cannot read"), clue(e3))
    finally os.remove(f)
  }
  test("json: unknown verb and missing args are usage errors, not silent defaults") {
    assertEquals(run("json", "frobnicate", "/x")._1, 2)
    assertEquals(run("json")._1, 2)
  }

  // --- sbt (SM226: run sbt in an explicit dir, no shell cd) ---
  // Only the REJECTION paths are exercised: every case here must fail BEFORE any sbt process starts,
  // which is the whole safety claim. Nothing in this suite may spawn a build.
  test("sbt: --dir must be absolute, and must come first so no sbt arg can shadow it") {
    assertEquals(run("sbt", "--dir", "relative/path")._1, 2)
    assertEquals(run("sbt", "--dir", "../up")._1, 2)
    assertEquals(run("sbt", "compile", "--dir", "/tmp")._1, 2)
    val (_, _, err) = run("sbt", "--dir", "relative/path")
    assert(err.contains("ABSOLUTE"), clue(err))
  }
  test("sbt: missing --dir value, and no args at all, are usage errors") {
    assertEquals(run("sbt", "--dir")._1, 2)
    assertEquals(run("sbt")._1, 2)
  }
  test("sbt: a nonexistent dir is refused before anything is spawned") {
    val (code, _, err) = run("sbt", "--dir", "/no/such/dir/at/all")
    assertEquals(code, 2)
    assert(err.contains("not a directory"), clue(err))
  }
  test("sbt: a real dir that is not an sbt build is refused (no stray sbt session)") {
    val d = os.temp.dir()
    try
      val (code, _, err) = run("sbt", "--dir", d.toString)
      assertEquals(code, 2)
      assert(err.contains("not an sbt build"), clue(err))
    finally TestFs.removeAllForce(d)
  }

  // --- env (SM231: the typed printenv replacement, born from a real token leak 2026-07-25) ---
  // The safety property under test: NO invocation of this tool can emit a credential value. If a future
  // refactor adds a whole-environment verb, or stops redacting, these fail.
  test("env list: prints names and NEVER a value") {
    val (code, out, err) = run("env", "list", "PATH")
    assertEquals(code, 0)
    assert(clue(out).linesIterator.forall(l => !l.contains("=")), "a name listing must not contain values")
    assert(clue(out).contains("PATH"), clue(out))
    assert(clue(err).contains("withheld by design"), clue(err))
  }
  test("env has: silent, and signals only through the exit code") {
    val (c1, o1, _) = run("env", "has", "PATH")
    assertEquals(c1, 0); assertEquals(o1, "", "has must print nothing at all")
    val (c2, o2, _) = run("env", "has", "NO_SUCH_VARIABLE_XYZZY")
    assertEquals(c2, 1); assertEquals(o2, "")
  }
  test("env get: an ordinary variable prints plainly") {
    val (code, out, _) = run("env", "get", "PATH")
    assertEquals(code, 0)
    assert(clue(out).startsWith("PATH="), clue(out))
  }
  test("env get: a credential-named variable is redacted (the leak this tool exists to prevent)") {
    // set a fake secret in the child process env, then read it back through the tool
    val fake = "gho_1111111111111111111111111111111111"
    val r = os.proc(ScalaCli, "run", (toolsDir / "env.scala").toString, "--", "get", "FAKE_GITHUB_TOKEN")
      .call(check = false, stdout = os.Pipe, stderr = os.Pipe, env = Map("FAKE_GITHUB_TOKEN" -> fake))
    assertEquals(r.exitCode, 0)
    val out = normalizeEol(r.out.text())
    assert(!out.contains("1111111111111111111111111111111111"), s"VALUE LEAKED: $out")
    assert(out.contains("redacted"), out)
  }
  test("env get --reveal: shows the value, but only when asked for that one variable") {
    val fake = "gho_2222222222222222222222222222222222"
    val r = os.proc(ScalaCli, "run", (toolsDir / "env.scala").toString, "--", "get", "FAKE_GITHUB_TOKEN", "--reveal")
      .call(check = false, stdout = os.Pipe, stderr = os.Pipe, env = Map("FAKE_GITHUB_TOKEN" -> fake))
    assert(r.out.text().contains(fake), "an explicit --reveal must actually reveal")
  }
  test("env: there is no whole-environment dump verb, and asking for one is refused") {
    for bad <- List("all", "dump", "printenv") do
      val (code, out, err) = run("env", bad)
      assertEquals(code, 2, s"'$bad' must not be a verb")
      assertEquals(out, "", "a refused verb must print nothing to stdout")
      assert(clue(err).contains("no whole-environment dump"), clue(err))
    assertEquals(run("env")._1, 2)
  }
  test("env get: an unset variable is an error, not a silent empty value") {
    val (code, _, err) = run("env", "get", "NO_SUCH_VARIABLE_XYZZY")
    assertEquals(code, 2)
    assert(clue(err).contains("not set"), clue(err))
  }

  // --- tsv (RT056 gap 5: the toolbox writes tmp/tt-perf.tsv on every call and could not read it) ---
  private val tsvFixture = "key\tvalue\nsame\tsame\npå rad\tpå rad\nprogram\tprogram\nhej\thello\n"

  test("tsv cols: names the columns and counts the data rows") {
    val f = os.temp(contents = tsvFixture, suffix = ".tsv")
    try
      val (code, out, _) = run("tsv", "cols", f.toString)
      assertEquals(code, 0)
      assert(out.contains("key") && out.contains("value"), clue(out))
      assert(out.contains("rows: 4"), clue(out))
    finally os.remove(f)
  }
  test("tsv count: --same-as finds the key==value rows") {
    val f = os.temp(contents = tsvFixture, suffix = ".tsv")
    try assertEquals(run("tsv", "count", f.toString, "--col", "key", "--same-as", "value")._2, "3")
    finally os.remove(f)
  }
  test("tsv count: ANDing --same-as with --matches is the introprog#960 predicate") {
    val f = os.temp(contents = tsvFixture, suffix = ".tsv")
    try
      // identical AND Swedish -> only "på rad"; "program" is identical but must NOT be selected
      val (_, out, _) = run("tsv", "count", f.toString,
        // ASCII regex escapes for [åäöÅÄÖ]: a literal non-ASCII argv is mangled on Windows (issue 261207-windows-nonascii-argv)
        "--col", "key", "--same-as", "value", "--col", "value", "--matches", "[\\u00e5\\u00e4\\u00f6\\u00c5\\u00c4\\u00d6]")
      assertEquals(out, "1")
    finally os.remove(f)
  }
  test("tsv rows: prints matches and honours --limit") {
    val f = os.temp(contents = tsvFixture, suffix = ".tsv")
    try
      val (_, out, _) = run("tsv", "rows", f.toString, "--col", "key", "--same-as", "value", "--limit", "2")
      assertEquals(out.linesIterator.size, 2)
    finally os.remove(f)
  }
  test("tsv drop: writes the NON-matching rows to a new file and leaves the input untouched") {
    val d = os.temp.dir()
    try
      val src = d / "in.tsv"
      os.write(src, tsvFixture)
      val out = d / "out.tsv"
      val (code, msg, _) = run("tsv", "drop", src.toString, "--col", "key", "--same-as", "value", "--out", out.toString)
      assertEquals(code, 0)
      assert(msg.contains("dropped 3"), clue(msg))
      assertEquals(os.read(src), tsvFixture, "the input file must be byte-identical afterwards")
      val kept = os.read.lines(out)
      assertEquals(kept.head, "key\tvalue")          // header preserved
      assert(kept.exists(_.startsWith("hej")), kept.mkString("|"))
    finally TestFs.removeAllForce(d)
  }
  test("tsv drop: refuses an existing --out, and refuses to run with no filter") {
    val d = os.temp.dir()
    try
      val src = d / "in.tsv"; os.write(src, tsvFixture)
      val existing = d / "taken.tsv"; os.write(existing, "x")
      val (c1, _, e1) = run("tsv", "drop", src.toString, "--col", "key", "--same-as", "value", "--out", existing.toString)
      assertEquals(c1, 2); assert(e1.contains("already exists"), clue(e1))
      val (c2, _, e2) = run("tsv", "drop", src.toString, "--out", (d / "new.tsv").toString)
      assertEquals(c2, 2); assert(e2.contains("filter"), clue(e2))
    finally TestFs.removeAllForce(d)
  }
  test("tsv: unknown column, unknown verb and a missing file all exit 2") {
    val f = os.temp(contents = tsvFixture, suffix = ".tsv")
    try
      assertEquals(run("tsv", "count", f.toString, "--col", "nope", "--eq", "x")._1, 2)
      assertEquals(run("tsv", "frobnicate", f.toString)._1, 2)
      assertEquals(run("tsv", "cols", "/no/such/file.tsv")._1, 2)
    finally os.remove(f)
  }

  // --- guardcheck posthook (the only channel that reaches CLAUDE without stalling; SM230) ---
  test("guardcheck posthook: a NOTE becomes additionalContext, with no permission decision") {
    val json = """{"tool_name":"Bash","tool_input":{"command":"jq .a b.json"}}"""
    val (code, out, _) = runStdin("guardcheck", json, "posthook")
    assertEquals(code, 0)
    assert(clue(out).contains("PostToolUse"), "must be tagged as the PostToolUse event")
    assert(clue(out).contains("additionalContext"), "this is the field Claude actually reads")
    assert(!clue(out).contains("permissionDecision"), "post-hoc: there is no decision left to make")
  }
  test("guardcheck posthook: stays silent on a clean command and on HIGH/MED-only") {
    assertEquals(run("guardcheck", "posthook", """{"tool_input":{"command":"tt chrono now"}}""")._2, "")
    // HIGH already spoke pre-execution via deny; repeating it after the fact is noise
    assertEquals(run("guardcheck", "posthook", """{"tool_input":{"command":"a && b"}}""")._2, "")
    assertEquals(run("guardcheck", "posthook", """{"tool_input":{"command":"git log | head -5"}}""")._2, "")
  }

  // --- issue (in-repo issue workflow; close PREVIEWS by default; --yes only ever touches a temp fixture) ---
  /** A minimal reqts/issues tree: open legacy 004 and dated 261011-dated-one, closed legacy 002 and
    * dated 260901-done-thing; READMEs would be ignored. */
  private def issueFixture(): os.Path =
    val root = os.temp.dir(prefix = "tt-issue-")
    os.makeDir.all(root / "reqts" / "issues" / "open")
    os.makeDir.all(root / "reqts" / "issues" / "closed")
    os.write(root / "reqts" / "issues" / "open" / "issue-004-a-defect.md",
      "# Issue 004: a defect\n\n> status: open · labels: toolbox · summary: something is wrong\n\n## Description\nbody\n")
    os.write(root / "reqts" / "issues" / "open" / "issue-261011-dated-one.md",
      "# Issue 261011-dated-one: dated\n\n> status: open 2026-10-11 · labels: meta · summary: a dated issue\n\n## Description\nbody\n")
    os.write(root / "reqts" / "issues" / "closed" / "issue-002-old.md",
      "# Issue 002: old\n\n> status: done (2026-07-21) · labels: x · summary: s\n\n## Description\nbody\n")
    os.write(root / "reqts" / "issues" / "closed" / "issue-260901-done-thing.md",
      "# Issue 260901-done-thing: done\n\n> status: closed 2026-09-02, wontfix · labels: x · summary: s\n\n## Description\nbody\n")
    root
  test("issue next is retired (issue 073): nothing on stdout, exit 1, points at `issue new`") {
    val root = issueFixture()
    try
      val (code, out, err) = run("issue", "next", "--repo", root.toString)
      assertEquals(code, 1)
      assertEquals(out, "")   // a script capturing stdout gets nothing it could mistake for a number
      assert(clue(err).contains("tt issue new <slug>"))
      assert(clue(err).contains("issue 073"))
    finally os.remove.all(root)
  }
  test("issue new --date mints issue-YYMMDD-slug.md in open/; same day + same slug refused; another slug succeeds") {
    val root = issueFixture()
    try
      val open = root / "reqts" / "issues" / "open"
      val (code, out, _) = run("issue", "new", "fresh-idea", "--title", "a fresh idea", "--date", "2026-10-05", "--repo", root.toString)
      assertEquals(code, 0)
      assertEquals(out, (open / "issue-261005-fresh-idea.md").toString)
      val text = os.read(open / "issue-261005-fresh-idea.md")
      assert(clue(text).startsWith("# Issue 261005-fresh-idea: a fresh idea\n"))
      assert(clue(text).contains("> status: open 2026-10-05 · labels: · summary:"))
      val (c2, _, e2) = run("issue", "new", "fresh-idea", "--date", "2026-10-05", "--repo", root.toString)
      assertEquals(c2, 1)
      assert(clue(e2).contains("already exists"))
      assertEquals(os.read(open / "issue-261005-fresh-idea.md"), text)   // the refusal touched nothing
      val (c3, out3, _) = run("issue", "new", "other-idea", "--date", "2026-10-05", "--repo", root.toString)
      assertEquals(c3, 0)
      assert(clue(out3).endsWith("issue-261005-other-idea.md"))
    finally os.remove.all(root)
  }
  test("issue new without --date uses a 6-digit UTC date; refuses a bad slug and an ID already in closed/") {
    val root = issueFixture()
    try
      val (code, out, _) = run("issue", "new", "today-thing", "--repo", root.toString)
      assertEquals(code, 0)
      val made = os.Path(out)
      assertEquals(made / os.up, root / "reqts" / "issues" / "open")
      assert(clue(made.last).matches("issue-\\d{6}-today-thing\\.md"))
      assert(os.exists(made))
      val (c2, _, e2) = run("issue", "new", "Bad_Slug", "--repo", root.toString)
      assertEquals(c2, 1)
      assert(clue(e2).contains("bad slug"))
      val (c3, _, e3) = run("issue", "new", "done-thing", "--date", "2026-09-01", "--repo", root.toString)
      assertEquals(c3, 1)
      assert(clue(e3).contains("closed/issue-260901-done-thing.md"))
    finally os.remove.all(root)
  }
  test("issue close --yes works on a dated YYMMDD-slug ID") {
    val root = issueFixture()
    try
      val base = root / "reqts" / "issues"
      val (code, _, _) = run("issue", "close", "261011-dated-one", "--as", "wontfix", "--date", "2026-10-12", "--yes", "--repo", root.toString)
      assertEquals(code, 0)
      assert(!os.exists(base / "open" / "issue-261011-dated-one.md"))
      assert(clue(os.read(base / "closed" / "issue-261011-dated-one.md")).contains("> status: closed 2026-10-12, wontfix · labels: meta"))
    finally os.remove.all(root)
  }
  test("issue close previews by default: nothing moves, nothing is rewritten") {
    val root = issueFixture()
    try
      val open = root / "reqts" / "issues" / "open" / "issue-004-a-defect.md"
      val (code, out, _) = run("issue", "close", "4", "--fixed-by", "abc1234", "--date", "2026-08-16", "--repo", root.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("PREVIEW"))
      assert(clue(out).contains("closed 2026-08-16, fixed by `abc1234`"))
      assert(os.exists(open), "preview must not move the file")
      assert(os.read(open).contains("> status: open"), "preview must not rewrite the status")
    finally os.remove.all(root)
  }
  test("issue close --yes rewrites the status AND moves the file as one operation") {
    val root = issueFixture()
    try
      val base = root / "reqts" / "issues"
      val (code, _, _) = run("issue", "close", "004", "--fixed-by", "abc1234", "--date", "2026-08-16", "--yes", "--repo", root.toString)
      assertEquals(code, 0)
      assert(!os.exists(base / "open" / "issue-004-a-defect.md"))
      val moved = os.read(base / "closed" / "issue-004-a-defect.md")
      assert(clue(moved).contains("> status: closed 2026-08-16, fixed by `abc1234` · labels: toolbox"))
    finally os.remove.all(root)
  }
  test("issue close refuses an already-closed number, exit 1") {
    val root = issueFixture()
    try
      val (code, _, err) = run("issue", "close", "2", "--fixed-by", "abc", "--repo", root.toString)
      assertEquals(code, 1)
      assert(clue(err).contains("already closed"))
    finally os.remove.all(root)
  }
  test("issue list --state all: one line per issue, number then state") {
    val root = issueFixture()
    try
      val (code, out, _) = run("issue", "list", "--state", "all", "--repo", root.toString)
      assertEquals(code, 0)
      assert(clue(out).contains("002  done"))
      assert(clue(out).contains("004  open"))
      // legacy block first (by number, across open/ and closed/), then dated ones, each with an age
      val ids = out.linesIterator.map(_.takeWhile(_ != ' ')).toVector
      assertEquals(ids, Vector("002", "004", "260901-done-thing", "261011-dated-one"))
      assert(clue(out).matches("(?s).*261011-dated-one \\(\\d+d\\)  open.*"))
    finally os.remove.all(root)
  }

  // --- bloop clean (reclaim .scala-build caches; DRY RUN unless --yes) ---
  // Every case here either refuses, or reports without deleting. No test may pass --yes.
  test("bloop clean: dry run finds a .scala-build dir, reports it, and deletes NOTHING") {
    val d = os.temp.dir()
    try
      val cache = d / "sub" / ".scala-build"
      os.makeDir.all(cache)
      os.write(cache / "artifact.bin", "x" * 2048)
      val (code, out, _) = run("bloop", "clean", "--dir", d.toString)
      assertEquals(code, 0)
      assert(out.contains("would remove"), clue(out))
      assert(out.contains("DRY RUN"), clue(out))
      assert(os.exists(cache), "dry run must not delete anything")
    finally TestFs.removeAllForce(d)
  }
  test("bloop clean: reports plainly when there is nothing to reclaim") {
    val d = os.temp.dir()
    try
      val (code, out, _) = run("bloop", "clean", "--dir", d.toString)
      assertEquals(code, 0)
      assert(out.contains("no .scala-build"), clue(out))
    finally TestFs.removeAllForce(d)
  }
  test("bloop clean: refuses a relative dir, the filesystem root, and a too-shallow dir") {
    assertEquals(run("bloop", "clean", "--dir", "relative")._1, 2)
    assertEquals(run("bloop", "clean", "--dir", "/")._1, 2)
    assertEquals(run("bloop", "clean", "--dir", "/home")._1, 2)
    assertEquals(run("bloop", "clean", "--dir", System.getProperty("user.home"))._1, 2)
  }
  test("bloop clean: refuses with no --dir rather than sweeping the cwd") {
    val (code, _, err) = run("bloop", "clean")
    assertEquals(code, 2)
    assert(err.contains("--dir"), clue(err))
  }

  // --- harden (Layer-1 deterministic secret scanner; SM042) ---
  test("harden egress: flags AWS key + high-entropy assignment + PEM + sensitive filename; gates placeholders; redacts") {
    val d = os.temp.dir()
    try
      os.write(d / "config.txt",
        "aws_key = AKIAIOSFODNN7EXAMPLE\n" +
          "api_key = aB3xK9mZ2pQ7rT5vW8yDdF1gH4jL6nP\n" +
          "-----BEGIN RSA PRIVATE KEY-----\n" +
          "password = your-placeholder-here\n")
      os.write(d / ".netrc", "machine x login y password z\n")
      val (code, out, _) = run("harden", "egress", d.toString)
      assertEquals(code, 1) // candidates found
      assert(clue(out).contains("aws-access-key"))
      assert(clue(out).contains("secret-assignment(api_key)"))
      assert(clue(out).contains("pem-private-key"))
      assert(clue(out).contains("sensitive-filename"))
      assert(clue(out).contains("AKIA")) // redacted prefix shown
      assert(!clue(out).contains("AKIAIOSFODNN7EXAMPLE")) // the RAW secret is NEVER printed
      assert(!clue(out).contains("your-placeholder")) // low-entropy placeholder gated out
    finally TestFs.removeAllForce(d)
  }
  test("harden egress: a clean dir reports 0 candidates at exit 0 (the word 'password' in prose is not a hit)") {
    val d = os.temp.dir()
    try
      os.write(d / "readme.md", "# hello\njust some prose mentioning the word password in passing\n")
      val (code, out, _) = run("harden", "egress", d.toString)
      assertEquals(code, 0)
      assert(clue(out).toLowerCase.contains("clean"))
    finally TestFs.removeAllForce(d)
  }
  test("harden with no args prints usage and exits 2") {
    val (code, out, _) = run("harden")
    assertEquals(code, 2)
    assert(clue(out).toLowerCase.contains("harden"))
  }

  // --- forge release-edit (arg contract; the effectful PATCH path needs a live forge, so only arg errors here) ---
  test("forge release-edit without a repo or tag prints usage and exits 2 (before any token/network)") {
    assertEquals(run("forge", "release-edit")._1, 2)            // no repo
    assertEquals(run("forge", "release-edit", "foo/bar")._1, 2) // repo but no tag
  }

  // --- forge release-create dialects (arg contract; the effectful POST needs a live forge + token, so only the
  //     env-independent guards that die BEFORE any token/network are asserted here) ---
  test("forge release-create without a repo or tag prints usage and exits 2 (before any token/network)") {
    assertEquals(run("forge", "release-create")._1, 2)             // no repo
    assertEquals(run("forge", "release-create", "foo/bar")._1, 2)  // repo but no tag
  }
  test("forge release-create --gh with --url exits 2 (GitHub root is fixed; token can't be redirected)") {
    val (code, _, err) = run("forge", "release-create", "foo/bar", "v1", "--gh", "--url", "https://example.com")
    assertEquals(code, 2)
    assert(clue(err).toLowerCase.contains("fixed"))
  }
  test("forge release-create --gl rejects --prerelease/--draft (GitLab has no such flag) with exit 2 before network") {
    assertEquals(run("forge", "release-create", "foo/bar", "v1", "--gl", "--prerelease")._1, 2)
    assertEquals(run("forge", "release-create", "foo/bar", "v1", "--gl", "--draft")._1, 2)
  }

  // --- forge pr-commits / pr-merge (issues 029/030; arg contracts only — live paths need a forge) ---
  test("forge pr-commits with missing or bad args exits 2 before any network") {
    assertEquals(run("forge", "pr-commits")._1, 2)                                  // no repo
    assertEquals(run("forge", "pr-commits", "foo/bar")._1, 2)                       // no PR number
    assertEquals(run("forge", "pr-commits", "foo/bar", "3", "--limit", "0")._1, 2)  // bad limit
  }
  test("forge pr-merge arg contract: bad args exit 2 before any token/network") {
    assertEquals(run("forge", "pr-merge")._1, 2)                                    // no repo
    assertEquals(run("forge", "pr-merge", "foo/bar")._1, 2)                         // no PR number
    assertEquals(run("forge", "pr-merge", "foo/bar", "3", "--method", "octopus")._1, 2) // bad method
  }
  test("forge pr-merge --gh with --url exits 2 (GitHub root is fixed; token can't be redirected)") {
    val (code, _, err) = run("forge", "pr-merge", "foo/bar", "3", "--gh", "--url", "https://example.com")
    assertEquals(code, 2)
    assert(clue(err).contains("drop --url"))
  }
  test("forge pr-merge --gl exits 2 with a stated-rather-than-faked message") {
    val (code, _, err) = run("forge", "pr-merge", "foo/bar", "3", "--gl")
    assertEquals(code, 2)
    assert(clue(err).contains("not implemented for GitLab"))
  }
  test("forge pr-merge with a missing --body-file exits 2 before any network") {
    assertEquals(run("forge", "pr-merge", "foo/bar", "3", "--body-file", "tmp/no-such-file.md")._1, 2)
  }
  test("forge whoami --gh with --url exits 2 (fixed GitHub root, checked before any token lookup)") {
    val (code, _, err) = run("forge", "whoami", "--gh", "--url", "https://example.com")
    assertEquals(code, 2)
    assert(clue(err).contains("drop --url"))
  }
  test("forge --help mentions pr-commits and pr-merge") {
    val (_, out, _) = run("forge", "--help")
    assert(clue(out).contains("pr-commits") && clue(out).contains("pr-merge"))
  }

  // --- forge issue/PR/protection READ verbs (arg contract; live reads need a network, so only arg errors here) ---
  // --- forge contributors (SM217; --gh/--gl only — arg contract + the Gitea-default guard, no network) ---
  test("forge contributors --gitea exits 2 with a use-gh/gl message (no endpoint, no network)") {
    val (code, _, err) = run("forge", "contributors", "foo/bar", "--gitea") // GitHub is the default since 261114
    assertEquals(code, 2)
    assert(clue(err).contains("--gh"))
    assert(clue(err).contains("--gl"))
  }
  test("forge contributors: missing repo or bad --limit exits 2 before any network") {
    assertEquals(run("forge", "contributors")._1, 2)                          // no repo
    assertEquals(run("forge", "contributors", "foo/bar", "--gh", "--limit", "0")._1, 2)  // bad limit
    assertEquals(run("forge", "contributors", "foo/bar", "--gl", "--limit", "x")._1, 2)  // non-numeric limit
  }
  test("forge: --gitea with --gh is a usage error before any network") {
    val (code, _, err) = run("forge", "whoami", "--gitea", "--gh")
    assertEquals(code, 2)
    assert(clue(err).contains("--gitea"))
  }
  test("forge --help says GitHub is the default and documents --gitea") {
    val (_, out, _) = run("forge", "--help")
    assert(clue(out).contains("GitHub (default)") && clue(out).contains("--gitea"))
  }
  test("forge --help mentions the contributors verb") {
    val (_, out, _) = run("forge", "--help")
    assert(clue(out).contains("contributors"))
  }

  test("forge issues/prs/issue/pr/protection with missing or bad args exit 2 before any network") {
    assertEquals(run("forge", "issues")._1, 2)                    // no repo
    assertEquals(run("forge", "prs", "--state", "weird")._1, 2)   // bad --state value
    assertEquals(run("forge", "issue", "foo/bar")._1, 2)          // no issue number
    assertEquals(run("forge", "pr", "foo/bar", "xyz")._1, 2)      // non-numeric PR number
    assertEquals(run("forge", "protection", "foo/bar")._1, 2)     // no branch
  }
