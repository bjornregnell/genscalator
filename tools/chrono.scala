//> using file project.scala
//> using jvm 21

// chrono — a simple stopwatch for timing work spans (a human-agent-human round, or any manual span).
// The running start is held in an ephemeral state file; each completed span is appended to a TSV log.
// (Stateful/IO by nature — that's the point — unlike the pure text/typo tools.)
//   tt chrono start [label]   record a start time (label optional)
//   tt chrono stop            report elapsed since the last start + append it to the log
//   tt chrono now             print the current timestamp
import java.nio.file.{Files, Path, StandardOpenOption}
import java.time.{Instant, ZoneId}
import java.time.format.DateTimeFormatter

// Helpers (fmt/iso/parseThinkMs, the state/log paths) scoped in this object so their generic names don't
// collide with other tools when the toolbox compiles together. Only the @main entry is top-level.
object Chrono {
  val stateFile = Path.of(sys.props.getOrElse("tt.chrono.state",
    System.getProperty("java.io.tmpdir") + "/tt-chrono-state.tsv"))
  // Log path resolution (SM255 audit: this was ONE hard-coded absolute path into BR's old berg
  // clone, so `tt chrono stop` crashed on every other machine). Order: the -Dtt.chrono.log
  // override wins; else the legacy path IF its directory exists, so an accumulated log keeps
  // growing where it always lived; else a per-user default under ~/.genscalator, whose parent is
  // created before the first append so the tool works out of the box for a fresh tester.
  private val legacyLog =
    Path.of("/home/bjornr/git/berg/bjornregnell/genscalator/research/wr-data/chrono-log.tsv")
  val logFile = sys.props.get("tt.chrono.log").map(Path.of(_)).getOrElse {
    if Files.isDirectory(legacyLog.getParent) then legacyLog
    else Path.of(System.getProperty("user.home"), ".genscalator", "chrono-log.tsv")
  }

  /** Format a millisecond duration compactly: "0.42s", "45s", "1m 18s". Pure. */
  def fmt(ms: Long): String =
    if ms < 10_000 then f"${ms / 1000.0}%.2fs"
    else
      val s = ms / 1000
      if s < 60 then s"${s}s" else s"${s / 60}m ${s % 60}s"

  def iso(ms: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

  /** Parse a relayed think-time — "30s", "1m18s", "1m", or bare seconds "90" — into ms. Pure. */
  def parseThinkMs(s: String): Long =
    val c = s.trim.toLowerCase
    val min = "(\\d+)\\s*m".r.findFirstMatchIn(c).map(_.group(1).toLong).getOrElse(0L)
    val sec = "(\\d+)\\s*s".r.findFirstMatchIn(c).map(_.group(1).toLong).getOrElse(0L)
    if min == 0 && sec == 0 then
      val digits = c.filter(_.isDigit)
      if digits.isEmpty then 0L else digits.toLong * 1000
    else (min * 60 + sec) * 1000

  private val Help: String =
    """tt chrono — a stopwatch for timing work spans
      |
      |Times a human-agent-human round (or any manual span). The running start is held in an
      |ephemeral state file; each completed span is appended to a TSV log (chrono-log.tsv).
      |
      |Usage:
      |  chrono start [label]            record a start time (label = optional free text)
      |  chrono stop [--think <dur>]     report elapsed since the last start + append it to the log
      |  chrono now                      print the current timestamp
      |  chrono fmt <ms>                 format a millisecond duration (debug/test util)
      |  chrono think <dur>              parse a think-duration to ms (debug/test util)
      |  chrono report                   summarise the log: rounds, mean/median, think/human split
      |
      |Flags:
      |  --think <dur>                   (stop only) also record the relayed agent think-time —
      |                                  "30s", "1m18s", "1m", or bare seconds "90" — and print
      |                                  the round = think + human split
      |
      |Examples:
      |  tt chrono start review-round    # start timing, labelled "review-round"
      |  tt chrono stop --think 45s      # stop: log the span + record 45s of agent think-time
      |  tt chrono report                # rounds so far: mean/median round + think/human means
      |
      |Full reference: tools/README.md""".stripMargin

  def dispatch(args: String*): Unit =
    if args.contains("--help") || args.contains("-h") then
      println(Help)
      sys.exit(0)
    val now = System.currentTimeMillis()
    // Issue 261011: an unknown flag is refused, never dropped. `chrono now --utc` used to print local
    // time with exit 0, and a session read that as "the UTC conversion is broken".
    val Usage = "usage: chrono start [label] | stop [--think <dur>] | now | fmt <ms> | think <dur> | report"
    def refuse(what: String): Nothing =
      System.err.println(s"chrono: unknown flag or argument '$what'")
      println(Usage)
      sys.exit(2)
    args.toList match
      case "start" :: rest if rest.exists(_.startsWith("--")) => refuse(rest.find(_.startsWith("--")).get)
      case "stop" :: rest if rest.nonEmpty && !(rest.size == 2 && rest.head == "--think") => refuse(rest.head)
      case ("now" | "report") :: extra :: _ => refuse(extra)
      case ("fmt" | "think") :: _ :: extra :: _ => refuse(extra)
      case "start" :: rest =>
        val label = rest.mkString(" ")
        Files.writeString(stateFile, s"$now\t$label")
        println(s"chrono: started at ${iso(now)}${if label.nonEmpty then s"  [$label]" else ""}")
      case "stop" :: rest =>
        if !Files.exists(stateFile) then
          println("chrono: no start recorded (run `tt chrono start` first)")
          sys.exit(1)
        val thinkMs = rest.sliding(2).collectFirst { case Seq("--think", v) => parseThinkMs(v) }.getOrElse(-1L)
        val parts = Files.readString(stateFile).split("\t", 2)
        val start = parts(0).trim.toLong
        val label = if parts.length > 1 then parts(1).trim else ""
        val elapsed = now - start
        if !Files.exists(logFile) then
          if logFile.getParent != null then Files.createDirectories(logFile.getParent)
          Files.writeString(logFile, "start\tstop\telapsed_ms\tlabel\tthink_ms\n")
        Files.writeString(logFile, s"${iso(start)}\t${iso(now)}\t$elapsed\t$label\t${if thinkMs >= 0 then thinkMs else ""}\n", StandardOpenOption.APPEND)
        Files.deleteIfExists(stateFile)
        println(s"chrono: elapsed ${fmt(elapsed)}${if label.nonEmpty then s"  [$label]" else ""} (logged)")
        if thinkMs >= 0 then
          println(s"        = think ${fmt(thinkMs)} + human ${fmt(math.max(0, elapsed - thinkMs))}")
      case "now" :: _ =>
        println(iso(now))
      case "fmt" :: ms :: _ => // format a duration in ms (debug/test util for the pure formatter)
        println(fmt(ms.toLong))
      case "think" :: v :: _ => // parse a think-duration to ms (debug/test util, inverse of fmt)
        println(parseThinkMs(v).toString)
      case "report" :: _ => // summarise the round log: n, mean/median round, and think/human split where recorded
        if !Files.exists(logFile) then println("chrono report: no log yet")
        else
          val rows = Files.readString(logFile).linesIterator.drop(1).filter(_.trim.nonEmpty)
            .map(_.split("\t", -1)).filter(_.length >= 3).toList
          def mean(xs: Seq[Long]): Long = if xs.isEmpty then 0L else xs.sum / xs.size
          val elapsed = rows.flatMap(a => a(2).toLongOption)
          val n = elapsed.size
          val median = if n == 0 then 0L else elapsed.sorted.apply(n / 2)
          val thinkPairs = rows.filter(a => a.length > 4 && a(4).trim.nonEmpty)
            .flatMap(a => for e <- a(2).toLongOption; t <- a(4).toLongOption yield (e, t))
          println(s"chrono report: $n rounds")
          if n > 0 then println(s"  round: mean ${fmt(mean(elapsed))}, median ${fmt(median)}")
          if thinkPairs.nonEmpty then
            println(s"  think: mean ${fmt(mean(thinkPairs.map(_._2)))} (n=${thinkPairs.size} with --think)")
            println(s"  human: mean ${fmt(mean(thinkPairs.map((e, t) => math.max(0, e - t))))} (round - think)")
      case _ =>
        println(Usage)
        sys.exit(2)
}

@main def chronoStopwatch(args: String*): Unit = Chrono.dispatch(args*)
