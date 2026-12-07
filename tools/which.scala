//> using file project.scala
//> using jvm 21

// which — typed, read-only "WHAT IS THIS COMMAND?": the guard-clean composite of the whole bash reflex
// family `command -v` / `which` / `which -a` / `type` / `file` / `readlink -f` / `ls -l`, in ONE call.
// Born from a real guard stall (wr-data command-v-tt-raw-shell-slip-15min-after-digest-load-2026-07-24):
// the agent's actual question is never just the path — it is "does X exist, WHICH file actually runs,
// and is it a script or a native binary?" — so answering it raw takes three trippy calls. This answers
// it in one, purely: PATH walk + symlink chain + magic-byte kind + size/mode/mtime. It never EXECUTES
// the target (no `X --version` probing) — that is the line that keeps it allowlistable.
//   scala-cli run tools/which.scala -- <name> [<name> ...]
import java.nio.file.{Files, Path}

private val WhichHelp: String =
  """tt which — typed, read-only "what is this command?" (pure PATH+file inspection)
    |
    |For each <name>: every $PATH hit in order (the FIRST is what a shell runs; later ones are
    |shadowed), the symlink chain hop by hop, the file kind from magic bytes (ELF / script with
    |its shebang line / jar / text), plus size, mode and mtime. Knows the bash BUILTINS so
    |`tt which cd` answers honestly. Reach for it instead of `command -v` / `which` / `type` /
    |`file` / `readlink -f` — and note it never runs the target (no --version probing).
    |
    |Usage:
    |  which <name> [<name> ...]      report each name (a name with '/' is inspected as a path)
    |
    |Notes:
    |  Exit 0 when every name resolved (builtin or file), 2 when any was not found — scriptable.
    |  Builtin knowledge is a static bash list; a subprocess can NEVER see your interactive
    |  shell's aliases or functions, so those are invisible here (that part of `type` cannot
    |  be ported). Empty $PATH entries (= cwd in POSIX) are skipped, deliberately.
    |
    |Examples:
    |  tt which tt                    script or binary? symlinked from where?
    |  tt which cd echo               builtin honesty (echo is BOTH builtin and file)
    |  tt which scala-cli sbt java    batch-check a toolchain
    |
    |Full reference: tools/README.md""".stripMargin

object WhichTool:
  val isWindows: Boolean = System.getProperty("os.name", "").toLowerCase.contains("win")

  /** bash builtins (static list, bash 5.x `enable -a` + `[`): the honest half of `type`. */
  val bashBuiltins: Set[String] = Set(
    ".", ":", "[", "alias", "bg", "bind", "break", "builtin", "caller", "cd", "command",
    "compgen", "complete", "compopt", "continue", "declare", "dirs", "disown", "echo",
    "enable", "eval", "exec", "exit", "export", "false", "fc", "fg", "getopts", "hash",
    "help", "history", "jobs", "kill", "let", "local", "logout", "mapfile", "popd",
    "printf", "pushd", "pwd", "read", "readarray", "readonly", "return", "set", "shift",
    "shopt", "source", "suspend", "test", "times", "trap", "true", "type", "typeset",
    "ulimit", "umask", "unalias", "unset", "wait")

  /** Symlink chain from p to its final target: p itself excluded, each hop resolved against its
    * parent (relative targets), capped + cycle-guarded. PURE except readSymbolicLink. */
  def chainOf(p: Path): Vector[Path] =
    var cur = p
    val hops = Vector.newBuilder[Path]
    val seen = scala.collection.mutable.Set(p.toAbsolutePath.normalize)
    var n = 0
    while Files.isSymbolicLink(cur) && n < 20 do
      val raw = Files.readSymbolicLink(cur)
      cur = (if raw.isAbsolute then raw else cur.getParent.resolve(raw)).normalize
      if !seen.add(cur) then n = 20 else { hops += cur; n += 1 }
    hops.result()

  /** File kind from leading magic bytes; for a script, includes its shebang line. PURE given the bytes. */
  def kindOf(bytes: Array[Byte]): String =
    def b(i: Int): Int = if i < bytes.length then bytes(i) & 0xff else -1
    if b(0) == 0x7f && b(1) == 'E' && b(2) == 'L' && b(3) == 'F' then
      s"ELF binary (${if b(4) == 2 then "64" else "32"}-bit)"
    else if b(0) == '#' && b(1) == '!' then
      val line = new String(bytes, "ISO-8859-1").takeWhile(c => c != '\n' && c != '\r').trim
      s"script  $line"
    else if b(0) == 'M' && b(1) == 'Z' then "PE executable"
    else if b(0) == 'P' && b(1) == 'K' && b(2) == 3 && b(3) == 4 then "zip archive (jar?)"
    else if b(0) == 0xca && b(1) == 0xfe && b(2) == 0xba && b(3) == 0xbe then "java class / universal binary"
    else if bytes.nonEmpty && bytes.forall(x => x >= 0x20 || x == '\n' || x == '\r' || x == '\t') then
      "text (no shebang)"
    else if bytes.isEmpty then "empty file"
    else "data (unknown magic)"

  def human(n: Long): String =
    if n < 1024 then s"${n}B"
    else if n < 1024 * 1024 then f"${n / 1024.0}%.1fK"
    else f"${n / (1024.0 * 1024)}%.1fM"

  /** The one-line fact row for a resolved file: kind, size, mode, mtime (FileTime ISO, minute cut). */
  def factsOf(p: Path): String =
    val kind = kindOf:
      try
        val in = Files.newInputStream(p)
        try in.readNBytes(256) finally in.close()
      catch case _: Throwable => Array.emptyByteArray
    val size = try human(Files.size(p)) catch case _: Throwable => "?"
    val mode =
      try java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(p))
      catch
        case _: UnsupportedOperationException => "n/a" // non-POSIX filesystem (NTFS): no mode bits exist
        case _: Throwable => "?"
    val mtime = try Files.getLastModifiedTime(p).toString.take(16) catch case _: Throwable => "?"
    s"$kind  $size  $mode  $mtime"

  /** Split a raw PATH string on the given separator. PURE, so the Windows ';' case is unit-testable
    * on any platform — the previous hard-coded ':' shredded drive-lettered Windows entries, doubling
    * the reported dir count and stripping drive letters (issue-022). */
  def splitPathString(raw: String, sep: Char): Vector[String] =
    raw.split(sep).toVector.filter(_.nonEmpty) // empty entry = POSIX cwd; skipped on purpose (see help)

  def pathDirs: Vector[Path] =
    splitPathString(Option(System.getenv("PATH")).getOrElse(""), java.io.File.pathSeparatorChar).map(Path.of(_))

  /** Executable extensions to probe AFTER the verbatim name: Windows PATHEXT (shell resolution the
    * JVM does not do), empty elsewhere. PURE given the raw env value. */
  def pathExts(rawPathext: Option[String], windows: Boolean): Vector[String] =
    if !windows then Vector.empty
    else rawPathext.map(_.split(';').toVector.map(_.trim).filter(_.nonEmpty))
      .filter(_.nonEmpty).getOrElse(Vector(".COM", ".EXE", ".BAT", ".CMD"))

  /** What a PATH scan found: distinct INSTALLS, and the paths that merely re-reach one of them.
    *
    * The split exists because "how many copies of this command are on PATH" and "how many ways can
    * PATH name one copy" are different questions, and only the first is about installs. */
  final case class PathScan(installs: Vector[Path], aliases: Vector[(Path, Path)])

  /** The real file behind a path, for IDENTITY rather than for display.
    *
    * ⚠ Falls back to the normalised path when the filesystem cannot answer — a dangling symlink or an
    * unreadable directory must degrade this lookup, never abort it. Two unresolvable paths then
    * compare as distinct, which is the safe direction: a phantom extra install is a smaller lie than
    * silently merging two real ones. EFFECTFUL: one filesystem read. */
  def realKey(p: Path): Path =
    try p.toRealPath() catch case _: Throwable => p.toAbsolutePath.normalize

  /** Scan PATH for `name`, separating distinct files from re-reachings of the same file.
    *
    * ⚠ WHY THE REAL FILE DECIDES (issue 261011-which-merged-usr-duplicates). On a merged-/usr system
    * `/bin` is a symlink to `/usr/bin`, so when both are on PATH the same file is found twice and
    * de-duplicating on the path STRING keeps both. `tt which time` then reported `/usr/bin/time` and
    * `/bin/time (shadowed)` — one file, described as two installs. For a distro-packaged tool that is
    * a phantom shadowed install, and it misleads in exactly the direction a reader cares about: "which
    * copy wins" has no answer when there is only one copy.
    *
    * The DISPLAY path stays the one PATH resolution would use — the first hit, in dir-then-ext order —
    * so nothing about resolution order changes. Only identity moved from the name to the file. */
  def scanPath(name: String, dirs: Vector[Path], exts: Vector[String] = Vector.empty): PathScan =
    // Dir order first, then ext order within a dir — the shell's own resolution order. The bare
    // word is accepted; the file actually found (e.g. tt.exe) is what gets reported.
    val raw = dirs.flatMap { d =>
      (name +: exts.map(name + _)).map(d.resolve)
        .find(p => Files.isRegularFile(p) && Files.isExecutable(p))
    }
    val seen = scala.collection.mutable.LinkedHashMap.empty[Path, Path]  // realKey -> first path seen
    val aliases = Vector.newBuilder[(Path, Path)]
    raw.foreach: p =>
      val k = realKey(p)
      seen.get(k) match
        case Some(first) => if first != p then aliases += ((p, first))  // same file, another name
        case None        => seen(k) = p
    PathScan(seen.values.toVector, aliases.result())

  /** Distinct installs of `name` on PATH, in resolution order. One entry per real FILE. */
  def hitsFor(name: String, dirs: Vector[Path], exts: Vector[String] = Vector.empty): Vector[Path] =
    scanPath(name, dirs, exts).installs

  /** A token given as a path (vs a bare command word): '/' anywhere, or on Windows also '\' or a
    * drive-letter prefix — so `tt which C:\dir\tt.exe` is inspected as a path, not mislabelled
    * "in PATH". Windows-gated because '\' is a legal POSIX filename character. */
  def looksLikePath(name: String): Boolean =
    name.contains('/') || (isWindows && (name.contains('\\') || (name.length >= 2 && name(1) == ':')))

  /** Report one file hit: absolute path, then the symlink chain, then the facts of the FINAL target. */
  def reportHit(p: Path, label: String): Unit =
    println(s"  $p$label")
    val chain = chainOf(p)
    chain.foreach(t => println(s"    -> $t"))
    println(s"    ${factsOf(chain.lastOption.getOrElse(p))}")

  /** Report one name; true iff it resolved to something (builtin counts). */
  def report(name: String, dirs: Vector[Path], exts: Vector[String] = Vector.empty): Boolean =
    if looksLikePath(name) then
      val p = Path.of(name).toAbsolutePath.normalize
      if Files.isRegularFile(p) then { println(s"$name:"); reportHit(p, ""); true }
      else { println(s"$name: no such file"); false }
    else
      val builtin = bashBuiltins(name)
      val scan = scanPath(name, dirs, exts)
      val hits = scan.installs
      if builtin && hits.isEmpty then println(s"$name: bash builtin (no file; aliases/functions are invisible here)")
      else if builtin then println(s"$name: bash builtin AND ${hits.size} in PATH (interactive bash runs the BUILTIN)")
      else if hits.isEmpty then
        // The bash clause points at the wrong universe on a box with no bash — omit it there.
        val builtinClause = if isWindows then "" else "; not a bash builtin either"
        println(s"$name: not found in PATH (${dirs.size} dirs$builtinClause)")
      else println(s"$name: ${hits.size} in PATH${if hits.size > 1 then " (first wins)" else ""}")
      hits.zipWithIndex.foreach: (p, i) =>
        reportHit(p, if i == 0 && !builtin then "" else " (shadowed)")
      // An alias is NOT an install, but dropping it silently would hide a real fact about this PATH:
      // two entries reach one file. Naming it beats both a phantom "(shadowed)" and saying nothing.
      scan.aliases.foreach: (alias, first) =>
        println(s"  also reachable as $alias (same file as $first)")
      builtin || hits.nonEmpty

@main def which(args: String*): Unit =
  if args.contains("--help") || args.contains("-h") then { println(WhichHelp); sys.exit(0) }
  val usage = "usage: which <name> [<name> ...]   (what is this command: PATH hits, symlink chain, kind)"
  // Issue 261011: which takes no flags besides --help, so a `--x` is refused, never dropped (it used
  // to be filtered out silently, and the normal report came back with exit 0).
  args.find(_.startsWith("--")).foreach { f =>
    System.err.println(s"which: unknown flag '$f'"); println(usage); sys.exit(2)
  }
  val names = args.toVector
  if names.isEmpty then
    println(usage)
    sys.exit(2)
  val dirs = WhichTool.pathDirs
  val exts = WhichTool.pathExts(Option(System.getenv("PATHEXT")), WhichTool.isWindows)
  val allFound = names.map(WhichTool.report(_, dirs, exts)).forall(identity)
  if !allFound then sys.exit(2)
