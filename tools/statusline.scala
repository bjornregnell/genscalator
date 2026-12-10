//> using file project.scala
//> using jvm 21
//> using file minijson.scala
//> using file boxstats.scala
//> using file limitstore.scala
//> using file sessionstore.scala

// statusline — format the Claude Code `statusLine` stdin JSON into ONE compact line (SM039).
// Claude Code pipes a JSON object to the configured statusLine command's stdin each turn; this reads it and prints:
//   genscalator v0.10.4 14:23:07(+42s)  o4.8·1M  ctx·41%  rot?↑120k·tot↑180k  lim·%·res·5h·30%·2h|w·14%·3d  $12
//   (leading HH:MM:SS wall clock; ANSI-coloured segments; two-space separators; ctx is a FILL gauge, 5h/w LIMITs;
//   space diet 2026-07-24, BR: `·` is the universal label·value glue for states/levels (`↑` stays exclusively the
//   rot?/tot output-flow marker), clock+silent fused by ONE space, ctx-fill->ctx, lim·reset->lim·res, wk->w, the
//   lim block welded with gray `|` between clusters, cost dropped to a bare $N, countdowns largest-unit-only)
// Every segment is INDEPENDENTLY GUARDED: a field absent from the JSON simply omits its segment, so the tool
// degrades gracefully across CC versions / subscription tiers (rate_limits are Claude Pro/Max only) and NEVER
// crashes the prompt — a bad/empty stdin prints an empty line, exit 0.
// Wire it (BR — human-gated settings step): add to .claude/settings.json:
//   "statusLine": { "type": "command", "command": "tt statusline" }
// Fields consumed (per https://code.claude.com/docs/en/statusline.md — confirm against a real invocation):
//   model.display_name|model.id · cost.total_cost_usd · context_window.used_percentage ·
//   rate_limits.five_hour.{used_percentage,resets_at} · rate_limits.seven_day.{used_percentage,resets_at}
// Reads stdin by default; also accepts the JSON as a positional arg + `--now-ms N` (both for deterministic tests).
// `--warn N` sets the usage-limit warn threshold (default 80): a 5h/w limit at/above it turns its % AND its
// reset countdown RED (the ambient slice of the SM022b usage-limit WARNING). Context-fill has a 3-step warn
// ladder: `--ctx-warn N` = the smart-zone ceiling Z (default 30; ctx reds at/above, oranges at 0.8*Z);
// `--dumb-zone N` = most-likely-rotted (default 75; bold bright-red + a "dumb-zone" flag); `--auto-compact N`
// = the harness is about to auto-compact (default 92 - a GUESS; the real trigger is UNDOCUMENTED/opaque, the
// 90% warning is a separate alert, observed ~90-95%; bold reverse red +
// "auto-compact!"). Configure in the settings command string, e.g.
// "command": "tt statusline --warn 85 --ctx-warn 28 --dumb-zone 70 --auto-compact 90".
object StatuslineTool: // NB not "Statusline" — that collides case-only with the `statusLine` @main on case-insensitive FS
  def pct(v: Double): String = s"${v.round.toInt}%"

  // --- ANSI colour (SM039 polish). Each SEGMENT is wrapped as a WHOLE so its plain text stays a substring
  // (the tests match on `contains("ctx 41%")` etc.), and a bad/empty stdin still yields "" with no codes.
  // 256-colour; on a terminal without 256-colour support the sequences degrade to plain text.
  val ESC: Char = 27.toChar // the ANSI escape byte (0x1B); explicit to avoid any \u-escape ambiguity
  def sgr(code: String, s: String): String = s"${ESC}[${code}m${s}${ESC}[0m"
  val sep: String = "  " // two spaces between parts (the middot was dropped to save horizontal space)
  val Red: String = "38;5;203" // shared "danger" red (the gauge cap AND the usage-limit warn colour)
  /** Gauge colour by level: a distinct healthy hue per part, escalating to orange >= 70% and red >= 90%. */
  def gauge(p: Double, healthy: String): String =
    if p >= 90 then Red else if p >= 70 then "38;5;214" else healthy
  /** For a usage LIMIT: RED at/above the configurable warn threshold (default 80%), else the normal gauge.
   *  This is the ambient slice of the usage-limit WARNING (SM022b): a limit past the threshold turns red so
   *  an approaching cap is seen before it blocks — and its reset countdown reddens with it (see render). */
  def limGauge(p: Double, warn: Double, healthy: String): String =
    if p >= warn then Red else gauge(p, healthy)
  /** For CONTEXT FILL: reds at ctxWarn — the smart-zone ceiling Z, i.e. the point of risking the "dumb zone"
   *  (context rot) — and oranges at the compact-dance trigger 0.8*Z. Tied to the compact-dance math, NOT the
   *  generic 90% cap: a context window well below any hard limit is already rot-risky, so it must warn early. */
  def ctxGauge(p: Double, ctxWarn: Double, dumbZone: Double, autoCompact: Double): String =
    if p >= autoCompact then "7;1;38;5;196"      // near auto-compact: bold + reverse + bright red (loudest)
    else if p >= dumbZone then "1;38;5;196"       // most likely dumb-zone: bold bright red
    else if p >= ctxWarn then Red                 // past Z: rot-risk red
    else if p >= 0.8 * ctxWarn then "38;5;214"    // compact-dance trigger: orange
    else "38;5;114"                               // healthy green

  /** ISO-8601 UTC ("2026-07-16T11:07:58.421Z") -> epoch-ms. None if unparseable. PURE.
    *
    * HAND-ROLLED WITHOUT java.time, ON PURPOSE — same reason as `clock` below: Scala Native 0.5.12 has not ported
    * java.time (research/052), and statusline is the hot native target. `HangoverTool.parseInstantMs` does the same
    * job with `java.time.Instant.parse`, which is fine there (a JVM-only hook) but would re-break native HERE.
    * DELIBERATE DUPLICATION (scala-style §5): the two copies differ by the constraint that motivates them; the DRY
    * move is a shared transcript reader, already noted as debt in hangover.scala.
    * Days-from-civil is the standard Hinnant algorithm (era arithmetic; correct across leap years/centuries). */
  def isoToEpochMs(iso: String): Option[Long] =
    def daysFromCivil(y: Int, m: Int, d: Int): Long =
      val yy  = if m <= 2 then y - 1 else y
      val era = (if yy >= 0 then yy else yy - 399) / 400
      val yoe = yy - era * 400                                     // [0, 399]
      val doy = (153 * (if m > 2 then m - 3 else m + 9) + 2) / 5 + d - 1
      val doe = yoe.toLong * 365 + yoe / 4 - yoe / 100 + doy       // [0, 146096]
      era.toLong * 146097L + doe - 719468L                         // shift epoch from 0000-03-01 to 1970-01-01
    scala.util.Try {
      val y  = iso.substring(0, 4).toInt
      val mo = iso.substring(5, 7).toInt
      val d  = iso.substring(8, 10).toInt
      val h  = iso.substring(11, 13).toInt
      val mi = iso.substring(14, 16).toInt
      val s  = iso.substring(17, 19).toInt
      val ms = if iso.length >= 23 && iso.charAt(19) == '.' then iso.substring(20, 23).toInt else 0
      daysFromCivil(y, mo, d) * 86_400_000L + h * 3_600_000L + mi * 60_000L + s * 1000L + ms
    }.toOption

  /** Seconds -> a FIXED-WIDTH gap, always two digits + a unit letter, so the chip never changes width while it
    * counts (issue 261210-clock-gap-fused): "09s", "42s", "05m", "11h", "03d", capped at "99d". Largest unit
    * only. A negative input (clock skew) reads as "00s". PURE. */
  def formatGapFixed(sec: Long): String =
    val s = math.max(0L, sec)
    val (n, u) =
      if s < 60 then (s, "s") else if s < 3600 then (s / 60, "m") else if s < 86400 then (s / 3600, "h")
      else (math.min(99L, s / 86400), "d")
    f"$n%02d$u"

  // RETIRED 2026-07-17: `hangoverGauge` + `hangoverChip` are GONE, with their thresholds and their blink gate.
  // Not a refactor — the construct was wrong. The chip fused a MEASUREMENT (the transcript gap) with an INFERENCE
  // (the agent is cold), so it rendered the HUMAN's 1-minute thinking pause as the AGENT's state, twice in 90
  // minutes (wr-data: nobody-dropped-the-hangover-chip / hangover-chip-fires-on-the-humans-thinking-pause).
  // BR's fix SPLITS them, and each half loses its `?`:
  //   * the MEASUREMENT -> `silent` on LINE 1 (see render): counted, no threshold, no colour, subject = the FEED.
  //   * the INFERENCE   -> `hangover` on LINE 2: a DECLARED mode, owned by whoever declares it.
  // The graded-blink restraint the gauge encoded (an alarm is a budget, SM129) is not lost — it is MOOT: a readout
  // never alarms, so it can never cry wolf. Thresholds existed only to guess a hangover; nothing guesses now.
  // The whole 10s-vs-60s noise-floor calibration question dies with them. History: `git log tools/statusline.scala`.

  /** Compact human-readable token count (SM117): 5008654 -> "5.0M", 178118 -> "178k", 950 -> "950". PURE. */
  def formatTokens(n: Long): String =
    if n >= 1_000_000 then f"${n / 1e6}%.1fM"
    else if n >= 1_000 then s"${n / 1000}k"
    else n.toString
  /** Colour for the cumulative-token rot gauge: green base, orange past `warn`, red past `danger`. The agent's
    * processing-volume rot signal (tokens, not #msg or wall-clock). Thresholds are GUESSES, configurable. PURE. */
  def tokGauge(t: Long, warn: Long, danger: Long): String =
    if t >= danger then Red else if t >= warn then "38;5;214" else "38;5;42"

  /** Cumulative session stats parsed from the Claude Code transcript JSONL (SM117). PURE + guarded: a line that
    * fails to parse or lacks the expected shape is skipped, never throws. Field paths verified against a live
    * transcript 2026-07-15 (see research note / probe):
    *   agentTokens = sum of assistant `message.usage.output_tokens`, EXCLUDING sub-agent sidechains
    *                 (`isSidechain:true`) so the gauge reflects THIS conversation's processing volume.
    *   humanChars  = sum of the LENGTH of user `message.content` when it is a plain STRING — a genuine typed
    *                 prompt; tool-result user records carry an array and are (correctly) excluded.
    *   sinceWarpTokens = like agentTokens but RESET at each {type:system, subtype:compact_boundary} marker
    *                 (SM128) — output tokens since the last warp (compact/clear) = the current-window rot? signal. */
  object TranscriptStats:
    def of(lines: IterableOnce[String]): (agentTokens: Long, humanChars: Long, sinceWarpTokens: Long, lastStampMs: Long) =
      var tok = 0L
      var chars = 0L
      var sinceWarp = 0L // SM128: agent output tokens since the last warp (compact_boundary) = the rot? signal
      var lastStamp = 0L // SM121: epoch-ms of the LAST timestamped record -> now - this = the hangover gap
      lines.iterator.foreach: line =>
        try
          val o = MiniJson.parse(line).flatMap(_.obj).get // .get throws on malformed -> caught below -> line skipped
          // SM121: any record carrying a timestamp advances the "last activity" mark (same single scan — no second
          // pass, no second file read; the parse is already paid for here).
          o.get("timestamp").flatMap(_.str).flatMap(isoToEpochMs).foreach(ms => if ms > lastStamp then lastStamp = ms)
          o.get("type").flatMap(_.str) match
            case Some("assistant") if !o.get("isSidechain").flatMap(_.bool).getOrElse(false) =>
              o.get("message").flatMap(_.obj).flatMap(_.get("usage")).flatMap(_.obj)
                .flatMap(_.get("output_tokens")).flatMap(_.num).foreach: n =>
                  tok += n.toLong
                  sinceWarp += n.toLong
            case Some("user") =>
              o.get("message").flatMap(_.obj).flatMap(_.get("content")).flatMap(_.str)
                .foreach(s => chars += s.length)
            case Some("system") if o.get("subtype").flatMap(_.str).contains("compact_boundary") =>
              sinceWarp = 0L // a warp (compact) resets the current-window rot count (SM128)
            case _ =>
        catch case _: Throwable => () // skip unparseable / unexpected lines — never crash the prompt
      (tok, chars, sinceWarp, lastStamp)

  /** Local wall-clock HH:MM:SS from an epoch-ms (from --now-ms in tests, else System.currentTimeMillis). PURE.
    * Hand-rolled WITHOUT java.time — Scala Native 0.5.12 has not ported java.time (research/052), and this is the
    * one function that blocked statusline from compiling native. Uses java.util.TimeZone for the local, DST-aware
    * offset, then pure arithmetic; `floorMod` guards a pre-epoch nowMs. */
  def clock(nowMs: Long): String =
    val offsetMs = java.util.TimeZone.getDefault.getOffset(nowMs) // local offset incl. DST; no java.time
    val secOfDay = math.floorMod((nowMs + offsetMs) / 1000L, 86400L)
    f"${secOfDay / 3600}%02d:${(secOfDay % 3600) / 60}%02d:${secOfDay % 60}%02d"

  /** Compact ctx-window SIZE for the model tag's "·1M" suffix: 1000000 -> "1M", 200000 -> "200k". Round
    * millions stay whole ("1M", not "1.0M" — it is a nameplate capacity, not a measurement of flow). PURE. */
  def formatCtxSize(n: Long): String =
    if n >= 1_000_000 then
      if n % 1_000_000 == 0 then s"${n / 1_000_000}M" else f"${n / 1e6}%.1fM"
    else s"${n / 1000}k"

  /** Compact model tag (SM117): "Opus 4.8 (1M context)" -> "o4.8·1M"; "Fable 5" -> "f5"; "Sonnet 5" -> "s5";
    * "Haiku 4.5" -> "h4.5". The family initial is LOWER-CASE so "o" does not read as a zero (BR). The context
    * window becomes a "·1M" suffix (middot, not '/': it is a capacity tag, not a ratio — BR 2026-07-19),
    * PREFERRING the MEASURED `context_window.context_window_size` from the
    * status JSON (`ctxSize`) over a "(1M ...)" parsed from the display name. Why (2026-07-19): Opus announced
    * itself as "Opus 4.8 (1M context)" so the name-parse worked, but Fable's display_name is bare "Fable 5"
    * and the suffix silently vanished at the model-warp — a nameplate fact should come from the measured field
    * when the harness provides one (line-1 provenance), with the name-parse kept as the fallback. Falls back
    * to the first char for an unrecognised family (e.g. a bare model id). PURE. */
  def shortModel(name: String, ctxSize: Option[Long] = None): String =
    val fam = name.toLowerCase
    val letter =
      if      fam.contains("opus")   then "o"
      else if fam.contains("sonnet") then "s"
      else if fam.contains("fable")  then "f"
      else if fam.contains("haiku")  then "h"
      else name.trim.headOption.map(_.toLower.toString).getOrElse("?")
    val ver = raw"(\d+(?:\.\d+)?)".r.findFirstIn(name).getOrElse("")
    val ctx = ctxSize.map(formatCtxSize)
      .orElse(raw"\((\d+[MmKk])\b".r.findFirstMatchIn(name).map(_.group(1).toUpperCase))
    if ver.isEmpty then name.trim // no version to compact (e.g. a bare id like "haiku") — keep it recognisable
    else ctx.map(c => s"$letter${ver}·$c").getOrElse(s"$letter$ver") // ${ver} braced: '·' is a legal Scala identifier char and would glue onto a bare $ver

  /** Relative "time until reset" from an epoch that may be in SECONDS or MILLISECONDS (auto-detected). PURE. */
  def relReset(resetsAt: Long, nowMs: Long): String =
    val resetMs = if resetsAt < 1000000000000L then resetsAt * 1000L else resetsAt // <1e12 ⇒ seconds
    val deltaMs = resetMs - nowMs
    if deltaMs <= 0 then "now"
    else
      val mins = deltaMs / 60000L
      if mins < 60 then s"${mins}m"
      else if mins < 1440 then s"${mins / 60}h"
      else s"${mins / 1440}d"

  // relResetFine (h+m countdown for the 5h window) RETIRED 2026-07-24 (BR space diet): every window now
  // counts down largest-unit-only via relReset, at the cost of near-reset precision on the 5h window.

  /** The session directory as the HARNESS states it on stdin: `workspace.current_dir`, then top-level `cwd`.
    * Why `current_dir` and not its neighbours `project_dir` / `repo` (issue 064): the mode-line chip answers
    * "which directory is this session in", which is what the stamped cwd means too; the others answer different
    * questions and would make the fallback disagree with the stamp it stands in for. Blank values are ignored.
    * Verified present in a live capture on 2026-12-10. None on any problem. PURE. */
  def jsonDir(json: String): Option[String] =
    val o = MiniJson.parse(json).flatMap(_.obj)
    o.flatMap(_.get("workspace")).flatMap(_.obj).flatMap(_.get("current_dir")).flatMap(_.str).map(_.trim).filter(_.nonEmpty)
      .orElse(o.flatMap(_.get("cwd")).flatMap(_.str).map(_.trim).filter(_.nonEmpty))

  /** The mode-line chip's directory (issue 064): the STAMPED cwd wins wherever it exists, because orphan recovery
    * after an id re-mint matches on it (SessionStore.ensureCwd); otherwise the harness's stdin JSON. Statusline
    * still never STAMPS: writers stay the only stampers, so the stamp keeps meaning "a writer touched this". The
    * fallback is not dimmed, matching `started`, which also falls back unmarked. PURE. */
  def sessionDir(stamped: Option[String], json: String): Option[String] =
    stamped.map(_.trim).filter(_.nonEmpty).orElse(jsonDir(json))

  // ---------- plugin version chip (issue 261210-statusline-plugin-version) ----------
  // The skills and gs commands Claude Code loads come from the PLUGIN install; `tt` runs from a checkout or a
  // binary install. The two can drift for months unnoticed (0.9.2 skills over 0.10.4 tools, 2026-12-10), and
  // `tt update` only looks at the checkout (issue 261210-update-ignores-plugin). So line 1 names the plugin
  // version Claude Code recorded, and flags it when it differs from the tools' VERSION.txt.
  object PluginVersion:
    /** Strip the tag spelling so `v0.10.4` and `0.10.4` compare equal. PURE. */
    def norm(v: String): String = v.trim.stripPrefix("v")

    /** From the text of `installed_plugins.json`, the genscalator install that applies to `cwd`: the
      * project- or local-scope entry whose `projectPath` is the longest prefix of `cwd`, else the user-scope
      * entry. Matches any marketplace (`genscalator@<anything>`). None on any problem. PURE. */
    def select(installedJson: String, cwd: Option[String]): Option[String] =
      try
        val entries = MiniJson.parse(installedJson).flatMap(_.obj).flatMap(_.get("plugins")).flatMap(_.obj)
          .map(_.toVector.filter((k, _) => k.startsWith("genscalator@")).flatMap((_, v) => v.arr.getOrElse(Vector.empty)))
          .getOrElse(Vector.empty).flatMap(_.obj)
        def ver(e: Map[String, Json]) = e.get("version").flatMap(_.str).map(_.trim).filter(_.nonEmpty)
        def scope(e: Map[String, Json]) = e.get("scope").flatMap(_.str).getOrElse("")
        def under(dir: String, path: String) =
          val d = dir.stripSuffix("/")
          path == d || path.startsWith(d + "/")
        val project = cwd.toVector.flatMap: c =>
          entries.flatMap(e => e.get("projectPath").flatMap(_.str).filter(p => scope(e) != "user" && under(p, c)).map(p => (p.length, e)))
        project.sortBy(-_._1).headOption.map(_._2).flatMap(ver)
          .orElse(entries.find(scope(_) == "user").flatMap(ver))
      catch case _: Throwable => None

    /** Brand-family green, darker than the bold `genscalator` (38;5;42), so the chip groups with the brand and
      * does not share the gap's dim grey (issue 261210-clock-gap-fused). A 256-colour shade, not SGR 2 (faint),
      * which some terminals ignore. */
    val Colour: String = "38;5;29"
    /** The chip: dim-green `v0.10.4` when plugin and tools agree (or the tools version is unknown), orange
      * `v0.9.2≠0.10.4` (plugin first) when they differ. None without a plugin version. PURE. */
    def chip(plugin: Option[String], tools: Option[String]): Option[String] =
      plugin.map(norm).filter(_.nonEmpty).map: p =>
        tools.map(norm).filter(t => t.nonEmpty && t != p) match
          case Some(t) => sgr("38;5;214", s"v$p≠$t")
          case None    => sgr(Colour, s"v$p")

    /** EFFECTFUL: the tools' VERSION.txt, located in the same order as `Lib.rootDir` (GENSCALATOR_HOME, then
      * the checkout via -Dtt.tools or a cwd walk-up, then ~/.genscalator). DELIBERATE DUPLICATION (scala-style
      * §5, like isoToEpochMs above): this file does not include lib.scala, and the statusline runs every
      * second, so it reads one small file and nothing else. */
    def toolsVersion(): Option[String] =
      import java.nio.file.{Files, Path}
      def dir(p: Path): Option[Path] = Option.when(Files.isDirectory(p))(p)
      val toolsDir = sys.props.get("tt.tools").map(Path.of(_)).filter(d => Files.exists(d.resolve("tt")))
        .orElse(Iterator.iterate(Path.of("").toAbsolutePath)(_.getParent).takeWhile(_ != null).take(8)
          .find(d => Files.exists(d.resolve("tools").resolve("tt"))).map(_.resolve("tools")))
      val root = sys.env.get("GENSCALATOR_HOME").map(Path.of(_)).flatMap(dir)
        .orElse(toolsDir.map(_.getParent))
        .orElse(dir(Path.of(sys.props.getOrElse("user.home", "."), ".genscalator")))
      try root.map(_.resolve("VERSION.txt")).filter(Files.isRegularFile(_)).map(Files.readString(_).trim).filter(_.nonEmpty)
      catch case _: Throwable => None

    /** Default location of Claude Code's plugin record, honouring CLAUDE_CONFIG_DIR (issue 067). */
    def defaultFile: java.nio.file.Path =
      sys.env.get("CLAUDE_CONFIG_DIR").filter(_.nonEmpty).map(java.nio.file.Path.of(_))
        .getOrElse(java.nio.file.Path.of(sys.props.getOrElse("user.home", "."), ".claude"))
        .resolve("plugins").resolve("installed_plugins.json")

  /** PURE: statusLine JSON + current time → the one-line status ("" if nothing usable / not JSON). */
  def render(json: String, nowMs: Long, warn: Double = 80, ctxWarn: Double = 30, dumbZone: Double = 75, autoCompact: Double = 92,
             rotTokens: Option[Long] = None, totTokens: Option[Long] = None, showTot: Boolean = true, humanChars: Option[Long] = None,
             tokWarn: Long = 200_000L, tokDanger: Long = 500_000L, tiredChars: Option[Long] = None,
             silentSec: Option[Long] = None,
             declaredLimits: Seq[(label: String, usedP: Double, resetsAtMs: Long)] = Nil,
             pluginVer: Option[String] = None, toolsVer: Option[String] = None): String =
    val o = MiniJson.parse(json).flatMap(_.obj) match
      case Some(m) => m
      case None    => return "" // nothing usable / not an object → empty line, exit 0 (never crash the prompt)
    val segs = scala.collection.mutable.ArrayBuffer[String]()
    // Brand + clock are ONE segment joined by a SINGLE space (BR 2026-07-19): all three lines carry an
    // 11-char lead ("genscalator" / "gs mode set") + one space, so column 2 aligns across
    // lines 1-3 — saves hspace and gives the stacked lines their aligned left edge.
    // The plugin version rides INSIDE the brand segment, `genscalator v0.10.4 17:12:08` (BR, issue
    // 261210-clock-gap-fused): name + version read as one fact. Accepted cost, BR's call: the clock no longer
    // sits in column 2 under lines 2-3, and an orange drift chip (v0.9.2≠0.10.4) shifts it further right.
    val brandVer = sgr("1;38;5;42", "genscalator") + PluginVersion.chip(pluginVer, toolsVer).map(" " + _).getOrElse("")
    val brandClock = brandVer + " " + sgr("38;5;250", clock(nowMs))
    // `silent` — feed inactivity, riding just after the clock (BR, 2026-07-17). LINE-1 CONTRACT: this row is for what
    // a MECHANISM MEASURES; line 2 is for what someone DECLARES. So the SURFACE encodes the provenance and no
    // provenance field is needed — the line IS the field.
    //
    // NO `?`, deliberately: the `?` marks an INFERRED PROXY (see rot? below). This is COUNTED — `now - the last
    // timestamped transcript record` — both terms exactly known, no inference. `tot` is counted and carries no `?`;
    // so does this. (BR asked whether it could be measured reliably. It can; the `?` was dropped on that basis.)
    //
    // NO thresholds, NO grading, NO alarm — dim, like `tot`. It is a READOUT, not a gauge, and that restraint is
    // what makes it honest: it replaces `hangover?`, which fused a MEASUREMENT (the gap) with an INFERENCE (the
    // agent is cold) and so misattributed the HUMAN's thinking pause as the AGENT's state (wr-data 2026-07-17).
    // The inference now lives on line 2 as a DECLARED `hangover` mode, owned by whoever declares it.
    //
    // Subject: `silent` describes the FEED, and that is the whole point of the NAME (BR renamed it from `idle`
    // 2026-07-17, and the rename is not cosmetic). `idle` attributed a STATE to an unnamed SUBJECT — and got it
    // wrong exactly when it mattered: while BR was away eating, the agent was NOT idle, it was making tool calls;
    // and when the agent waits, BR is often NOT idle, he is thinking. `silent` names the MEASUREMENT instead: the
    // feed has no new records. No subject, so nothing to misattribute. ⭐ The old name needed a comment defending
    // what it did not mean ("nobody is idle; the feed is") — a name that needs a paragraph of defence is the wrong
    // name. This one needs none: the feed IS silent. Same lesson as `human-stress` (the only mode that names its
    // subject and the only one that never went wrong), pushed one step further: do not name the subject correctly,
    // REMOVE it — the feed is the subject. (wr-data: modes-dont-say-whose-state-2026-07-17.)
    //
    // HONEST LIMIT, recorded at the code: a running command writes NO transcript record, so agent-busy time counts
    // as silence (the measured 18s specimen). The feed IS silent, the pair is not. Tolerable ONLY because there is
    // no threshold and no colour: a readout may say "nothing has landed for 18s"; an alarm may not. ⚠️ Note the
    // limit SURVIVES the rename and is not fixed by it — `silent` is honest about the feed, and the feed is still
    // an imperfect proxy for the pair. It just no longer LIES about whose state it is.
    // FUSED onto the clock with NO space, as `17:12:08(+09s)` (BR, issue 261210-clock-gap-fused, 2026-12-10).
    // Supersedes the 2026-07-24 `14:23:07 silent·42s` form. What changed and why:
    //   * WIDTH: the gap is fixed-width (formatGapFixed: two digits + unit), so the line no longer reflows while
    //     it counts, and the chip is 6 chars instead of 1 + 7..10.
    //   * THE WORD `silent` IS GONE, and that is the rename lesson above taken to its end: the word existed to
    //     name the measurement without naming a subject. `(+09s)` names nothing at all; it reads as "this much
    //     time has passed since the clock's last news". The legend (gs status) carries the meaning.
    //   * GLYPHS: parentheses + the trailing unit letter are load-bearing. Bare `17:12:08+09` reads as an ISO-8601
    //     zone offset; `(+09s)` cannot. The `+` says "added since", i.e. elapsed silence (often thinking time).
    // Everything above about the measurement (counted, no `?`, no threshold, dim, the busy-command limit) holds.
    segs += silentSec.map(s => brandClock + sgr("38;5;245", s"(+${formatGapFixed(s)})")).getOrElse(brandClock)
    // measured ctx-window SIZE (docs: context_window.context_window_size, 200000 default / 1000000 extended) —
    // feeds the model tag's "/1M" suffix so it survives a display_name that omits it (see shortModel).
    val ctxSize = o.get("context_window").flatMap(_.obj).flatMap(_.get("context_window_size")).flatMap(_.num).map(_.toLong)
    o.get("model").flatMap(_.obj).foreach: m =>
      m.get("display_name").orElse(m.get("id")).flatMap(_.str).foreach(n => segs += sgr("38;5;45", shortModel(n, ctxSize))) // un-bold so the bold genscalator prefix is the only bold thing
    o.get("context_window").flatMap(_.obj).flatMap(_.get("used_percentage")).flatMap(_.num)
      .foreach(p => segs += sgr(ctxGauge(p, ctxWarn, dumbZone, autoCompact),
        s"ctx·${pct(p)}${if p >= autoCompact then " auto-compact!" else if p >= dumbZone then " dumb-zone" else ""}")) // escalates green->orange->red(Z)->dumb-zone(D)->auto-compact(A); label dieted from ctx-fill + middot-glued 2026-07-24 (colour carries the fill-vs-limit distinction; the alarm flags keep their space — they are words, not values)
    // rot?/tot token gauges (SM128): rot? = tokens since the last warp (compact/clear) = the CURRENT-window rot
    // signal, COLOURED by threshold; the `?` marks it an inferred proxy (SM118). tot = cumulative lifetime tokens,
    // dim (context only, no threshold meaning), and DROPPED on a narrow terminal (showTot). rot? is the star.
    // The `↑` marks these as OUTPUT-FLOW (agent tokens GENERATED), a different KIND of quantity from ctx's
    // window OCCUPANCY (%): a flow-count vs a level, decoupled, never expected to reconcile. The glyph stops a
    // glancer grouping `2k` with `4%` on one axis (wr-data 2026-07-17, confirmed against TranscriptStats).
    // rot?·tot welded into ONE segment by a dim middot (BR 2026-07-24): related gauges join with `·`,
    // same move as the lim block. Each half keeps its own colour; either half absent -> no orphan dot.
    val tokSegs = List(
      rotTokens.map(r => sgr(tokGauge(r, tokWarn, tokDanger), s"rot?↑${formatTokens(r)}")),
      (if showTot then totTokens else None).map(t => sgr("38;5;245", s"tot↑${formatTokens(t)}"))
    ).flatten
    if tokSegs.nonEmpty then segs += tokSegs.mkString(sgr("38;5;245", "·"))
    val rl = o.get("rate_limits").flatMap(_.obj)
    // Compact rate-limit cluster (BR 2026-07-17): factor the twice-repeated "lim"/"reset" words into ONE gray
    // legend `lim·%·res` (dieted+shaped from `lim·reset` 2026-07-24), whose middots MIRROR the cluster
    // shape label·used%·countdown — the legend IS the column header.
    // (Separator changed '/'→'·' 2026-07-19, BR: the middot reads easier and '/' wrongly suggests division/"per";
    // same sweep across the model tag and the box line.) Each
    // window's whole cluster (`5h P%·reset`, `w P%·reset`) takes its own gauge colour, so a near-cap limit reds as
    // one solid block (the reset reddens WITH its limit, for free) and all of one window's info shares a hue. Both
    // halves stay independently guarded: a missing % or reset simply drops from the cluster (no orphan separator).
    def limCluster(label: String, base: String, usedP: Option[Double], reset: Option[String]): Option[String] =
      Option.when(usedP.isDefined || reset.isDefined):
        val body = (usedP.map(pct), reset) match // label·%·countdown all middot-glued (BR 2026-07-24): position
          case (Some(p), Some(r)) => s"${label}·${p}·$r" // carries the meaning — the % anchors the middle, so the
          case (Some(p), None)    => s"${label}·$p"      // window label sits before it, the countdown after (both
          case (None, Some(r))    => s"${label}·$r"      // may end in 'h': 5h·14%·4h). CC sent no %: ungraded.
          case (None, None)       => label               // unreachable under the Option.when guard
          // every interpolant before a '·' is BRACED: '·' is a legal Scala identifier char and would glue onto a bare $name
        sgr(usedP.map(p => limGauge(p, warn, base)).getOrElse("38;5;245"), body)
    val m5  = rl.flatMap(_.get("five_hour")).flatMap(_.obj)
    val mWk = rl.flatMap(_.get("seven_day")).flatMap(_.obj)
    // FUTURE-PROOF extra windows (SM210): CC 2.1.218 sends ONLY five_hour + seven_day — the per-model weekly
    // limit BR reads in /usage (e.g. Fable at 77%) is NOT in the feed (verified live via the raw capture AND
    // the statusline docs, 2026-07-24). If a CC version ever adds one (say "seven_day_fable"), it renders here
    // with a dieted label (window words dropped — the countdown already disambiguates; model words compacted
    // like shortModel: "f5 77%·3d") with zero further work. Until then this renders nothing.
    def extraLabel(key: String): String =
      val wordMap = Map("opus" -> "o", "fable" -> "f5", "sonnet" -> "s", "haiku" -> "h")
      val drop = Set("five", "hour", "seven", "day", "week", "weekly", "rolling", "")
      val l = key.split('_').toVector.filterNot(drop).map(w => wordMap.getOrElse(w, w.take(2))).mkString
      if l.isEmpty then key.take(3) else l
    val extras = rl.map(_.toVector).getOrElse(Vector.empty)
      .filter((k, _) => k != "five_hour" && k != "seven_day")
      .flatMap((k, v) => v.obj.map(m => (extraLabel(k), m)))
    val clusters = (List(
      limCluster("5h", "38;5;176", // rolling 5-hour window; countdown largest-unit-only since 2026-07-24
        m5.flatMap(_.get("used_percentage")).flatMap(_.num),
        m5.flatMap(_.get("resets_at")).flatMap(_.num).map(r => relReset(r.toLong, nowMs))),
      limCluster("w", "38;5;99", // weekly window, blue-violet base (BR 2026-07-24: 174 rose sat too close to 5h's 176 pink; 99 is clearly apart from BOTH the pink and the declared 139 dusty purple); label dieted wk->w 2026-07-24
        mWk.flatMap(_.get("used_percentage")).flatMap(_.num),
        mWk.flatMap(_.get("resets_at")).flatMap(_.num).map(r => relReset(r.toLong, nowMs)))
    ) ++ extras.map((label, m) =>
      limCluster(label, "38;5;168", // a future per-model window, its own rose hue
        m.get("used_percentage").flatMap(_.num),
        m.get("resets_at").flatMap(_.num).map(r => relReset(r.toLong, nowMs))))).flatten
    // DECLARED limits (tt limit, 2026-07-24 — the f5 case): clusters the feed cannot carry, declared by
    // the HUMAN from /usage or a warning banner. The `~` marks the % as declared (the line-1 provenance
    // exception, marked at the value itself); the countdown stays LIVE (computed from the declared reset
    // anchor vs measured now); a declaration whose reset has PASSED renders NOTHING — auto-expiry is what
    // keeps a stale declaration from lying on. Same gauge colours, so a declared 84% reds like a measured.
    val declaredClusters = declaredLimits.filter(_.resetsAtMs > nowMs).map: d =>
      sgr(limGauge(d.usedP, warn, "38;5;139"), s"${d.label}·~${pct(d.usedP)}·${relReset(d.resetsAtMs, nowMs)}")
    val allClusters = clusters ++ declaredClusters
    // The whole lim block welds into ONE visual unit (BR 2026-07-24): legend middot-glued to the first
    // cluster, clusters joined by a legend-gray `|` (same width as the space it replaced, but connective)
    // while each window keeps its own hue as a clean block: lim·res·5h·14%·4h|w·42%·3d
    // legend `lim·%·res` mirrors the FULL three-part cluster shape label·used%·countdown (BR 2026-07-24)
    if allClusters.nonEmpty then segs += sgr("38;5;245", "lim·%·res·") + allClusters.mkString(sgr("38;5;245", "|"))
    // cost LAST (least interesting on a fixed monthly plan) + blue, un-graded (no threshold meaning here)
    o.get("cost").flatMap(_.obj).flatMap(_.get("total_cost_usd")).flatMap(_.num)
      .foreach(c => segs += sgr("38;5;39", s"$$${c.toLong}")) // whole dollars, TRUNCATED (cents are noise on a fixed monthly plan; never overstates); the "cost" label dropped 2026-07-24 — $ is self-labeling
    // human-fatigue NUDGE (SM117): the human's char-count is an INTERNAL gauge (showing the raw number can itself
    // stress — BR); only a gentle `tired?` surfaces, and ONLY when a threshold is explicitly set (opt-in, default
    // off). Calm lavender, NEVER red — a nudge, not an alarm. The `?` marks it INFERRED (the agent cannot know the
    // human is tired). NB this display does NOT engage any mode — auto-mode-engagement is JOINT co-design (SM116/SM118).
    (humanChars, tiredChars) match
      case (Some(c), Some(thr)) if c >= thr => segs += sgr("38;5;147", "tired?")
      case _                                =>
    segs.mkString(sep)

  // ---------- mode line (v0.10.0): a second line labelling the joint state-of-mind ----------
  // A "mode" is a label stuck on the shared human<->agent state; MANY can be active at once. Auto-derived
  // modes come from the same status JSON this tool already reads; declared modes come from a state file (read
  // by the @main). Each label renders REVERSE-video + bold in its own colour, joined by a plain " & "
  // (non-inverted, non-bold), prefixed "genscalator". Toggled INDEPENDENTLY of the status line above.

  /** Curated colours for well-known modes; an unknown label gets a stable colour by hash.
    * Labels are CamelCase (BR 2026-07-19): they will map 1:1 onto the future `enum ModeChips` case names,
    * so the rendered chip IS the enum case — no label<->case mapping to drift. */
  val knownModeColors: Map[String, String] = Map(
    "TokSpend" -> "38;5;214", "TokenSaving" -> "38;5;42", "HighContext" -> "38;5;208",
    "DumbZone" -> "38;5;203", "HotHarvest" -> "38;5;215", "Solo" -> "38;5;75",
    "HumanStress" -> "38;5;203", "RotVigil" -> "38;5;220", "Racing" -> "38;5;170",
    "LimitNear" -> "38;5;203", "Delegation" -> "38;5;111",
    // `hangover` (BR 2026-07-17): DECLARED, never derived — the agent is still warming after a warp/compact and is
    // reading itself hot. Orange echoes the retired chip's "a real break" band, but nothing grades it now: it is
    // on/off because a person judged it, not a number that crossed a line.
    "Hangover" -> "38;5;209",
    // `ColdStart` + `SmartZone` (BR 2026-07-19): the warp ember's declaration is `-RotVigil +ColdStart
    // +SmartZone` — a fresh instance is un-rotted AND un-calibrated (icy blue), and demonstrably at low fill
    // (bright green, the Z-axis opposite of DumbZone). ColdStart's clear-condition is UNSETTLED (2026-07-20:
    // hygiene-done self-clear tried and reverted, the human clears it; SM118 owns the question); SmartZone's
    // clearing should become fill-derived (SM117).
    "ColdStart" -> "38;5;81", "SmartZone" -> "38;5;82"
  )
  def modeColor(label: String): String =
    knownModeColors.getOrElse(label, {
      val palette = Vector("38;5;170", "38;5;114", "38;5;180", "38;5;75", "38;5;215", "38;5;150", "38;5;210", "38;5;111")
      palette(math.floorMod(label.hashCode, palette.size))
    })
  /** One mode label: reverse-video (7) + bold (1) + its colour, PADDED one space each side —
    * ` ColdStart ` not `ColdStart` (BR 2026-07-28, reversing his 2026-07-19 no-padding call: the
    * bare blocks read cramped, and line 2 has horizontal room the other lines lack). PURE. */
  def renderMode(label: String): String = sgr(s"7;1;${modeColor(label)}", s" $label ")
  /** SM119: a STABLE render order so a given SET of active modes always renders the same regardless of the
    * +/- add/remove history (the state file records insertion order, which reshuffles the line on every toggle).
    * First-cut canonical priority, grouped by frame; tune freely — it is only a DISPLAY order, no behaviour
    * depends on it. Any label not listed sorts alphabetically AFTER the known ones, so unknown modes stay stable
    * too. A `?`-suffixed inferred mode (SM118) sorts with its confirmed base, just after it. */
  val modeOrder: Vector[String] = Vector(
    "Afk", "Solo", "Delegation", "Racing",   // session frame (who/how we are working)
    "HumanStress", "Tired",                  // human state
    "ColdStart", "Hangover", "RotVigil",     // agent state + vigilance (ColdStart LEADS: even more transient than
    "SmartZone", "DumbZone",                 //   Hangover; the zone pair sits together as the two ends of the Z-axis)
    "HighContext", "LimitNear",              // context / limits
    "TokSpend", "TokenSaving",               // token budget
    "HotHarvest"                             // task
  )
  /** Order `modes` by `modeOrder` (known first, in that order), then alphabetically for the rest. PURE. */
  def sortModes(modes: Seq[String]): Seq[String] =
    val rank = modeOrder.zipWithIndex.toMap
    modes.sortBy: label =>
      val base = label.stripSuffix("?")                 // ?-inferred sorts with its confirmed base (SM118)
      (rank.getOrElse(base, Int.MaxValue), base, label) // known-by-rank, else alphabetical; plain before ?
  /** The mode line: brand prefix + the active DECLARED modes (each reverse+bold, own colour), joined by " & ". PURE.
    * Nothing active -> a dim placeholder, so the line is still recognisable as the (empty) mode line.
    *
    * LINE-2 CONTRACT (BR, 2026-07-17): **everything here was DECLARED by someone** — the agent, the human (`+afk`),
    * or a negotiated `discuss-mode-dance`. Measured things belong on line 1. The split is what makes the SURFACE
    * encode the provenance: on line 1 a mechanism measured it; here, someone said it. No provenance field needed.
    *
    * NOTE THE SIGNATURE: there is deliberately NO `derived` parameter. It had one (SM121's `hangover?` chip rode
    * here), and dropping it makes the declared-only contract STRUCTURAL rather than documentary — you cannot put a
    * derived thing on line 2 because there is nowhere to put it. A comment saying "declared only" would rot; an
    * absent parameter cannot. (The day's load-bearing finding, applied to this function.)
    *
    * `hangover` still exists — as a DECLARED mode, no `?`, owned by whoever declares it. A `?` marks an inferred
    * proxy; a declaration is not a proxy, it is a judgment with an owner. BR usually declares it, because the agent
    * is the unreliable narrator of its own warmth: the rule is that the declarer is whoever can OBSERVE the state,
    * which is sometimes the other party. */
  /** The line-2 lead: where this session runs, when it started, and any subject a human gave it.
    * Every part is DERIVED from the session store except `subject` (issue 056). */
  case class SessionLead(dir: String, stamp: String, subject: Option[String] = None)

  def renderModes(modes: Seq[String], session: Option[SessionLead] = None): String =
    // Line-2 GRAMMAR (BR 2026-09-11): the whole row is LABEL: ⟨value⟩ pairs — the label plain, the
    // value INVERTED. That was already true of the mode chips (renderMode uses SGR 7), so this is
    // the line's existing rule applied to the new lead rather than a new convention.
    //
    // ⚠ WHAT INVERSION MEANS CHANGED, deliberately. SM259 used it for provenance: the inverted run
    // was free text the HUMAN chose. Under 056 the name is derived, so that marker had almost
    // nothing left to mark. Inversion now means VALUE, and provenance moved into the labels, where
    // `subject:` is the one a human wrote. That is the more robust carrier: a label survives a
    // screenshot, a copy-paste, a terminal without inverse video and a reader who cannot see it.
    val brand = session match
      case Some(s) =>
        def pair(label: String, value: String): String =
          sgr("1;38;5;42", label) + " " + sgr("1;7;38;5;42", s" $value ")
        val parts = Vector(pair("dir:", s.dir), pair("started:", s.stamp)) ++
          s.subject.map(pair("subject:", _))
        parts.mkString("  ") + "  " + sgr("1;38;5;42", "gs mode:")
      case None => sgr("1;38;5;42", "gs mode set")
    val chips = sortModes(modes).map(renderMode)
    if chips.isEmpty then s"$brand ${sgr("38;5;245", "clear: no active mode labels")}"
    else s"$brand ${chips.mkString(" & ")}"
  // ---------- box line (SM163): a third MEASURED row — box health at a glance ----------
  // Rationale: this box OOM-crashes GNOME and bloop wedges silently ([[blixten-box-flaky]], SM146/SM150), and
  // the human was watching it with gnome-system-monitor at 2.2GB RSS. This line is a passive readout of the
  // same facts for ~zero marginal cost: a few /proc and /sys FILE READS per tick, NO subprocess spawned.
  // LINE-1 FAMILY (line-1-measured / line-2-declared contract): everything here is MEASURED by a mechanism.
  // The LEAD CHIP is the one aggregate: "box health: good" / "fair" / "poor" (BR 2026-09-11, replacing
  // healthy/huffing/swamped — 7-letter words picked to hit an 11-char width rather than for clarity;
  // the new wording is LABEL: VALUE, the grammar line 2 adopted in issue 056, and each is 16 chars so the
  // first segment holds its column without padding) = the WORST severity across the segments,
  // computed from the SAME thresholds that colour them — a lift of the existing colour semantics into the
  // name, not a new inference (precedent: ctx's "dumb-zone" flag). Inferred proxies would carry `?`;
  // none do yet (`wedge?` detection is SM146b, deferred).
  // Linux-only by data source (/proc, /sys); EVERY reader is guarded, so on any other OS gather() yields None
  // and the line simply does not print — alpha-tester-safe degradation.
  // BoxStats MOVED to boxstats.scala (shared with `tt bloop` per the research/038 shared-helper pattern;
  // the bloop signature needed ONE home the moment a second tool consumed it). Rendering stays here.

  /** The box line. Severity 0/1/2 (green/orange/red) per segment from explicit thresholds; the lead chip is
    * the MAX severity, so `box health:` flips good -> fair -> poor exactly when a segment leaves green.
    * ⚠ ONE bad segment decides the lead: it is a worst-case verdict, never an average, so a full disk on an
    * otherwise idle box still reads `high` — which is the point, since the row exists to be glanced at.
    * All thresholds are first-cut GUESSES (mem/load reuse the 70/90 gauge; temp 70/85 °C; bloop 2G/6G from the
    * lived 10.4GB specimen); tune against reality. PURE — testable with a synthetic BoxInfo. */
  def renderBox(b: BoxStats.BoxInfo): String =
    def gb(kb: Long): String = f"${kb / 1048576.0}%.1fG"
    def sev(p: Double): Int = if p >= 90 then 2 else if p >= 70 then 1 else 0
    def colour(s: Int, healthy: String): String = s match
      case 2 => Red
      case 1 => "38;5;214"
      case _ => healthy
    val memPct   = 100.0 * b.memUsedKb / b.memTotalKb
    val loadPct  = 100.0 * b.load1 / b.cores
    val tempSev  = b.tempC.map(t => if t >= 85 then 2 else if t >= 70 then 1 else 0).getOrElse(0)
    val bloopSev = b.bloopRssKb.map(r => if r >= 6L * 1048576 then 2 else if r >= 2L * 1048576 then 1 else 0).getOrElse(0)
    val diskPct  = if b.diskTotalKb > 0 then 100.0 * (b.diskTotalKb - b.diskFreeKb) / b.diskTotalKb else 0.0
    val diskSev  = if diskPct >= 90 then 2 else if diskPct >= 80 then 1 else 0 // disks run fuller than mem: 80/90
    // jvm VOTES (BR 2026-09-11), and on COUNT, not on RSS. Its bytes are already graded by `mem`, so a
    // memory threshold here would let the same memory vote twice and redden the lead for one cause twice
    // over. The count is the thing `mem` cannot see: stray build servers (bloop, scala-cli, sbt) that
    // leak one process at a time and sit idle, cheap in RAM until they are not. A handful is normal on a
    // dev box; a dozen means something stopped cleaning up. Thresholds are GUESSES in the same spirit as
    // the rest of this function — tune against reality.
    val jvmSev   = if b.jvmCount >= 6 then 2 else if b.jvmCount >= 4 then 1 else 0
    val overall  = List(sev(memPct), sev(loadPct), tempSev, bloopSev, diskSev, jvmSev).max
    // LABEL: VALUE, the same grammar line 2 uses (issue 056), replacing healthy/huffing/swamped (BR:
    // "huffing is a bit strange" — and it was a 7-letter word picked to hit a width, not the clearest
    // word available). `health:` is the noun this row has always used in its own docs.
    //
    // ⚠ THE VALUES ARE good/fair/poor, NOT low/medium/high, and the reason is POLARITY. `load: low`
    // means good while `health: low` would mean bad, so keeping low/medium/high under a `health:`
    // label would silently invert the reading direction of a row where every other gauge is
    // "higher is worse". good/fair/poor carries its own direction and cannot be misread.
    // `load:` was also tried and rejected: the row already has a `load` SEGMENT (the loadavg), so the
    // word would have appeared twice on one line meaning two different things (BR caught it).
    //
    // The three are each exactly 16 chars, so the first segment holds its column with no padding.
    // That width is not 11, so line 3's column 2 no longer aligns with "genscalator" / "gs mode set":
    // no wording of this shape fits 11, and stability within the row beat the cross-row rule.
    val lead = overall match
      case 2 => sgr("1;38;5;203", "box health: poor")
      case 1 => sgr("1;38;5;214", "box health: fair")
      case _ => sgr("1;38;5;114", "box health: good")
    val segs = scala.collection.mutable.ArrayBuffer[String]()
    // leading % = the exact number the colour thresholds on (BR 2026-07-19: make the grading transparent);
    // label stays `load` NOT `cpu` — the measurement is the 1-min loadavg over cores, and the name must say
    // what the mechanism measures (the idle->silent lesson). A true cpu% needs a 2-sample /proc/stat delta.
    // Lead + first segment join with a SINGLE space (BR 2026-07-19): 11-char lead + one space = column 2
    // aligns with lines 1-2 (same rule as the brand+clock join on line 1).
    segs += lead + " " + sgr(colour(sev(memPct), "38;5;114"), s"mem ${pct(memPct)}·${gb(b.memUsedKb)}·${gb(b.memTotalKb)}")
    segs += sgr(colour(sev(loadPct), "38;5;110"), f"load ${pct(loadPct)}·${b.load1}%.1favg·${b.cores}cores") // every number self-describes (BR asked twice what the middle one was); NOT "(8tot)" — `tot` is taken by line 1's token count
    b.tempC.foreach(t => segs += sgr(colour(tempSev, "38;5;114"), s"temp ${t}C"))
    // leading % = USED (what the colour grades on); the absolute is FREE (what the human thinks in) — BR 2026-07-19
    if b.diskTotalKb > 0 then segs += sgr(colour(diskSev, "38;5;114"), s"disk ${pct(diskPct)}·${b.diskFreeKb / 1048576}Gfree") // whole G, truncated (never overstates free) — BR: no .x precision here
    // The COUNT is graded (see jvmSev); the RSS stays a dim readout, because those bytes are `mem`'s to grade.
    if b.jvmCount > 0 then segs += sgr(colour(jvmSev, "38;5;245"), s"jvm ${b.jvmCount}x${gb(b.jvmRssKb)}")
    // At RED the segment carries an advisory `restart?` — the `?` per the SM118 grammar: an INFERRED
    // suggestion from a threshold proxy, never an action (a render path must not kill; T3 design). The
    // declared action is `tt bloop restart`, run by a human or agent who saw the hint.
    b.bloopRssKb.foreach(r => segs += sgr(colour(bloopSev, "38;5;245"),
      s"bloop ${gb(r)}" + (if bloopSev == 2 then " restart?" else "")))
    segs.mkString(sep)

  private val Help: String =
    """tt statusline — format Claude Code's statusLine JSON into one compact coloured line
      |
      |Claude Code pipes a JSON object to the configured statusLine command's stdin each
      |turn; this tool reads it and prints one ANSI-coloured line. Every segment is
      |independently guarded: a field absent from the JSON simply omits its segment, and a
      |bad/empty stdin prints an empty line (exit 0) — it never crashes the prompt.
      |
      |Segments (left to right):
      |  genscalator         brand prefix
      |  v0.10.4             the genscalator PLUGIN version Claude Code has installed for this
      |                      session (project-scope install for the cwd, else user scope), read from
      |                      installed_plugins.json. Dark brand green when it matches the tools'
      |                      VERSION.txt; ORANGE v<plugin>≠<tools> when the skills and the toolbox
      |                      have drifted. Absent when no genscalator plugin is installed.
      |  HH:MM:SS            local wall clock
      |  (+NNu)              fused onto the clock, no space: feed silence = now - the last
      |                      timestamped transcript record, fixed width (two digits + s/m/h/d,
      |                      e.g. 17:12:08(+09s), (+05m), (+11h), capped (+99d)). COUNTED, not
      |                      inferred, so no `?`; no threshold, dim, never hidden — a READOUT, not a
      |                      gauge. It names no subject (nobody is "idle"; the feed is silent). NB a
      |                      running command writes no record, so agent-busy time counts as silence.
      |  o4.8·1M             abbreviated model (Opus/Sonnet/Fable/Haiku -> o/s/f/h, ·ctx suffix)
      |  ctx·N%              context-window FILL (label dieted from ctx-fill 2026-07-24); orange at
      |                      the compact-dance trigger (0.8*Z), red at Z = dumb-zone (--ctx-warn).
      |                      NB the glue glyphs carry KIND: `·` joins a label to a state/level;
      |                      `↑` (rot?/tot only) marks an output-FLOW count — different axes
      |  rot?↑N·tot↑N        rot? = agent tokens SINCE the last warp (compact/clear) = current-window rot,
      |                      coloured by threshold (the `?` marks it an inferred proxy); tot = cumulative
      |                      lifetime tokens (dim; dropped if the terminal is narrow or --rot-only). Both from
      |                      the transcript; --no-tok skips the read entirely.
      |  lim·%·res·5h·P%·R|w·P%·R   usage limits (Claude Pro/Max only), welded into one block:
      |                      per window label·used%·reset-countdown, gray `|` between windows
      |                      (5h rolling / w weekly; countdowns largest-unit-only; the % anchors
      |                      the middle, so label reads before it, countdown after). Both the %
      |                      and countdown turn RED at/above --warn. Any EXTRA rate_limits window
      |                      a future CC adds (e.g. per-model weekly -> f5·77%·3d) renders too,
      |                      with a compacted label — nothing extra shows today (feed = 5h + w).
      |                      A `~` before a % marks a HUMAN-DECLARED cluster (`tt limit`,
      |                      e.g. f5·~84%·3d from a /usage reading the feed cannot carry);
      |                      its countdown is live and it AUTO-DROPS once its reset passes.
      |  $N                  total cost in whole dollars, last (least interesting on a
      |                      fixed monthly plan; the "cost" label was dropped — $ self-labels)
      |
      |Usage:
      |  statusline [flags]             read the JSON from stdin (how Claude Code calls it)
      |  statusline '<json>' [flags]    JSON as a positional arg (for deterministic tests)
      |Flags:
      |  --warn N            usage-limit warn threshold in % (default 80)
      |  --ctx-warn N        context-fill dumb-zone threshold Z in % (default 30)
      |  --now-ms N          fixed "now" as epoch-ms (for deterministic tests)
      |  --mode-line         ALSO emit the mode line (line 2: the declared joint state-of-mind,
      |                      read from the state file `tt mode` writes)
      |  --box-line          ALSO emit the box line (line 3, SM163: MEASURED box health from
      |                      /proc + /sys — lead chip "box health: good"/"fair"/"poor"
      |                      = worst segment severity; mem used/total, 1-min load / cores, max
      |                      thermal temp, root-disk used% + free space, JVM count + total RSS,
      |                      a bloop chip when a bloop JVM is present. Linux-only; silently
      |                      absent elsewhere)
      |  --no-status         suppress line 1 (e.g. show ONLY the mode line)
      |  --modes-file F      the declared-modes state file (default ~/.claude/gs-modes)
      |  --limits-file F     the declared-limits store (default ~/.claude/gs-limits.json)
      |  --plugins-file F    Claude Code's plugin record (default
      |                      $CLAUDE_CONFIG_DIR or ~/.claude, then plugins/installed_plugins.json)
      |  --tools-version V   use V as the tools version instead of reading VERSION.txt (tests)
      |  --dumb-zone N       context-fill DUMB-ZONE threshold in % (default 75; distinct from
      |                      --ctx-warn, which is the lower RISK threshold)
      |  --auto-compact N    context-fill near-auto-compact threshold in % (default 92)
      |  --tok-warn N        rot? (since-warp) orange threshold in tokens (default 200000)
      |  --tok-danger N      rot? (since-warp) red threshold in tokens (default 500000)
      |  --tired-chars N     human-char tired? nudge threshold (default OFF; opt-in)
      |  --no-tok            skip the transcript read entirely (no tok gauge)
      |  --rot-only          keep rot? but drop the secondary tot gauge
      |
      |Wire it up (human-gated settings step) in .claude/settings.json:
      |  "statusLine": { "type": "command", "command": "tt statusline --warn 85 --ctx-warn 28" }
      |
      |Full reference: docs/statusline-manual.md""".stripMargin

  /** Read the declared-modes state file (one label per line); empty if absent/unreadable. Kept in sync with
    * what `tt mode` writes — it is the recorded joint state-of-mind the mode line renders. */
  def readModes(file: java.nio.file.Path): Seq[String] =
    try
      if java.nio.file.Files.isRegularFile(file) then
        String(java.nio.file.Files.readAllBytes(file), "UTF-8").linesIterator.map(_.trim).filter(_.nonEmpty).toVector.distinct
      else Seq.empty
    catch case _: Throwable => Seq.empty
  def defaultModesFile: java.nio.file.Path =
    java.nio.file.Path.of(sys.props.getOrElse("user.home", "."), ".claude", "gs-modes")

  def dispatch(args: List[String]): Int =
    if args.contains("--help") || args.contains("-h") then { println(Help); return 0 }
    var nowMs   = System.currentTimeMillis()
    var warn    = 80.0 // usage-limit warn threshold (%); set via `--warn N` in the settings command string
    var ctxWarn = 30.0 // context-fill RISK threshold (%, the smart-zone ceiling Z); set via `--ctx-warn N`
    var dumbZone    = 75.0 // context-fill DUMB-ZONE threshold (%): most likely rotted; set via `--dumb-zone N`
    var autoCompact = 92.0 // context-fill NEAR-AUTO-COMPACT threshold (%): harness about to compact; `--auto-compact N` (real value ~90-95%, a guess)
    var modeLine  = false // --mode-line: also emit the mode line (line 2)
    var boxLine   = false // --box-line: also emit the box line (line 3, SM163 — measured box health)
    var noStatus  = false // --no-status: suppress line 1 (e.g. to show ONLY the mode line)
    var modesFile = defaultModesFile // the MACHINE store (budget chips); --modes-file overrides (tests)
    var sessionsRoot = SessionStore.defaultRoot // per-session chip/name store (SM208); --sessions-root overrides (tests)
    var limitsFile = LimitStore.defaultFile // human-declared limits store (tt limit); --limits-file overrides (tests)
    var pluginsFile = PluginVersion.defaultFile // Claude Code's installed_plugins.json; --plugins-file overrides (tests)
    var toolsVerArg: Option[String] = None      // --tools-version overrides the VERSION.txt lookup (tests)
    var tokWarn    = 200_000L // rot? (since-warp) orange threshold (GUESS for one window, configurable via --tok-warn)
    var tokDanger  = 500_000L // rot? (since-warp) red threshold (GUESS for one window, configurable via --tok-danger)
    var tiredChars: Option[Long] = None // human-char `tired?` nudge threshold; None = OFF (opt-in via --tired-chars)
    var noTok      = false // --no-tok: skip the transcript read entirely (no tok gauge)
    var rotOnly    = false // --rot-only: show rot? but DROP the secondary tot gauge (also auto-dropped if narrow)
    // RETIRED 2026-07-17 with the chip: hangoverSec/Warn/Danger (60s/5min/1h) + their --hangover-* flags. `silent`
    // has NO threshold, so there is nothing left to tune. Safe to drop: the live config is `tt statusline
    // --mode-line` and never passed them (checked, not assumed).
    //
    // PRESERVING WHAT THE DELETED COMMENT HELD, because it was a real finding and this was its home: the pair's
    // WORKING NOISE FLOOR is ~60s, not 10s — "an 18s gap was just a command running", so a 10s gate never clears;
    // a compact is ~140s MEASURED (compact-timing.log, 7 pairs: 124-162s). SM132's audit established that this
    // comment was that finding's ENGINEERING home and that it had no RESEARCH home. It has one now:
    // research/wr-data/hangover-chip-fires-on-the-humans-thinking-pause-2026-07-17.md (§ the TWO noise floors —
    // the 60s calibration only ever sampled gaps the AGENT makes, never the human's 1-3min thinking pauses, which
    // is why the chip fired on BR composing a message). The rationale dies with its constant; the measurement does
    // not.
    val pos = scala.collection.mutable.ArrayBuffer[String]()
    val a = args.toVector
    var i = 0
    while i < a.length do
      a(i) match
        case "--now-ms"     if i + 1 < a.length => nowMs     = a(i + 1).toLongOption.getOrElse(nowMs); i += 2
        case "--warn"       if i + 1 < a.length => warn      = a(i + 1).toDoubleOption.getOrElse(warn); i += 2
        case "--ctx-warn"     if i + 1 < a.length => ctxWarn     = a(i + 1).toDoubleOption.getOrElse(ctxWarn); i += 2
        case "--dumb-zone"    if i + 1 < a.length => dumbZone    = a(i + 1).toDoubleOption.getOrElse(dumbZone); i += 2
        case "--auto-compact" if i + 1 < a.length => autoCompact = a(i + 1).toDoubleOption.getOrElse(autoCompact); i += 2
        case "--modes-file" if i + 1 < a.length => modesFile = java.nio.file.Path.of(a(i + 1)); i += 2
        case "--sessions-root" if i + 1 < a.length => sessionsRoot = java.nio.file.Path.of(a(i + 1)); i += 2
        case "--limits-file" if i + 1 < a.length => limitsFile = java.nio.file.Path.of(a(i + 1)); i += 2
        case "--plugins-file" if i + 1 < a.length => pluginsFile = java.nio.file.Path.of(a(i + 1)); i += 2
        case "--tools-version" if i + 1 < a.length => toolsVerArg = Some(a(i + 1)); i += 2
        case "--tok-warn"    if i + 1 < a.length => tokWarn    = a(i + 1).toLongOption.getOrElse(tokWarn); i += 2
        case "--tok-danger"  if i + 1 < a.length => tokDanger  = a(i + 1).toLongOption.getOrElse(tokDanger); i += 2
        case "--tired-chars" if i + 1 < a.length => tiredChars = a(i + 1).toLongOption; i += 2
        case "--no-tok"                         => noTok     = true; i += 1
        case "--rot-only"                       => rotOnly   = true; i += 1
        case "--mode-line"                      => modeLine  = true; i += 1
        case "--box-line"                       => boxLine   = true; i += 1
        case "--no-status"                      => noStatus  = true; i += 1
        case other                              => pos += other; i += 1
    // SM128: drop the secondary `tot` gauge on a narrow terminal. Claude Code sets $COLUMNS before running the
    // statusline (there is NO width field in the JSON — claude-code-guide 2026-07-16); --rot-only forces tot off.
    val cols = Option(System.getenv("COLUMNS")).flatMap(_.toIntOption)
    val showTot = !rotOnly && cols.forall(_ >= 90)
    val json = pos.headOption.getOrElse(scala.io.Source.stdin.mkString)
    // Raw-capture facility (SM209): iff ~/.claude/gs-statusline-dump-on exists, tee the raw stdin JSON to
    // ~/.claude/gs-statusline-last.json. This is the recall-free way to "confirm fields against a real
    // invocation" (header) when a CC version adds/renames fields — touch the marker, read the file, remove
    // the marker. No settings change, no flag in the wired command; absent marker costs one exists() check.
    try
      val dir = java.nio.file.Path.of(sys.props.getOrElse("user.home", "."), ".claude")
      if java.nio.file.Files.exists(dir.resolve("gs-statusline-dump-on")) then
        java.nio.file.Files.writeString(dir.resolve("gs-statusline-last.json"), json)
    catch case _: Throwable => () // capture is best-effort; never break the prompt

    // Transcript-derived cumulative stats (SM117): the statusline JSON carries `transcript_path`; parse the JSONL
    // for the agent-token rot gauge (+ the internal human-char fatigue gauge feeding `tired?`). Fully guarded — any
    // failure yields no gauge, never a broken prompt. Reads the transcript on EACH render; --no-tok opts out.
    // PERF: on a large transcript this file read/parse is the tool's dominant cost — a cache/incremental read and
    // the SM112 native build are the follow-ups; --no-tok is the escape hatch meanwhile.
    val stats: Option[(agentTokens: Long, humanChars: Long, sinceWarpTokens: Long, lastStampMs: Long)] =
      if noTok then None
      else
        try
          MiniJson.parse(json).flatMap(_.obj).flatMap(_.get("transcript_path")).flatMap(_.str)
            .map(java.nio.file.Path.of(_))
            .filter(java.nio.file.Files.isRegularFile(_))
            .map: p =>
              val src = scala.io.Source.fromFile(p.toFile, "UTF-8")
              try TranscriptStats.of(src.getLines()) finally src.close()
        catch case _: Throwable => None
    // SM121: gap = now - the last timestamped record. Only a POSITIVE gap from a real record counts (lastStampMs 0
    // = no timestamped records = a fresh transcript = nothing to say).
    val gapSec: Option[Long] =
      stats.map(_.lastStampMs).filter(_ > 0L).map(ms => math.max(0L, (nowMs - ms) / 1000L))
    // Each println is a SEPARATE status row (Claude Code renders multi-line statuslines).
    // Human-DECLARED limits (tt limit): read the global store on each render, fully guarded (read()
    // returns empty on any problem). Expiry filtering happens inside render (it owns nowMs logic).
    val declared = LimitStore.read(limitsFile).map(d => (label = d.label, usedP = d.usedP, resetsAtMs = d.resetsAtMs))
    // Plugin version (issue 261210-statusline-plugin-version): which install applies depends on the session's
    // working directory (a project-scope install wins over the user-scope one). Fully guarded: None on any problem.
    val pluginVer: Option[String] =
      try
        if !java.nio.file.Files.isRegularFile(pluginsFile) then None
        else
          PluginVersion.select(java.nio.file.Files.readString(pluginsFile), jsonDir(json))
      catch case _: Throwable => None
    val toolsVer = if pluginVer.isEmpty then None else toolsVerArg.orElse(PluginVersion.toolsVersion())
    if !noStatus then println(render(json, nowMs, warn, ctxWarn, dumbZone, autoCompact,
      rotTokens = stats.map(_.sinceWarpTokens), totTokens = stats.map(_.agentTokens), showTot = showTot,
      humanChars = stats.map(_.humanChars), tokWarn = tokWarn, tokDanger = tokDanger, tiredChars = tiredChars,
      silentSec = gapSec, declaredLimits = declared, pluginVer = pluginVer, toolsVer = toolsVer))
    // LINE 2 is DECLARED-ONLY (BR 2026-07-17): the gap now rides line 1 as `silent`, and there is no derived-chip
    // argument left to pass — see renderModes.
    // SM208 SESSION SCOPING (uniform, BR 2026-07-28): the chips shown are THIS session's chips, keyed on
    // the stdin JSON's `session_id`, unioned with the legacy/bare-shell global file. The session lead renders the display name
    // (timestamp part from the store's `started` stamp when a writer created one, else the transcript
    // file's creation time — a READ, keeping this tool's write-nothing contract). A JSON without
    // `session_id` (old harness, tests) renders exactly the pre-scoping line.
    if modeLine then
      val sid: Option[String] =
        try MiniJson.parse(json).flatMap(_.obj).flatMap(_.get("session_id")).flatMap(_.str)
          .map(_.trim).filter(_.nonEmpty).filter(_.matches("[A-Za-z0-9-]+"))
        catch case _: Throwable => None
      val sessionChips = sid.map(id => SessionStore.readChips(SessionStore.modesFile(sessionsRoot, id)))
        .getOrElse(Vector.empty)
      val allChips = (readModes(modesFile) ++ sessionChips).distinct
      val sessionLead: Option[SessionLead] = sid.map: id =>
        val started = SessionStore.readStarted(sessionsRoot, id)
          .orElse:
            try MiniJson.parse(json).flatMap(_.obj).flatMap(_.get("transcript_path")).flatMap(_.str)
              .map(java.nio.file.Path.of(_)).filter(java.nio.file.Files.isRegularFile(_))
              .map(p => java.nio.file.Files.readAttributes(p, classOf[java.nio.file.attribute.BasicFileAttributes])
                .creationTime().toMillis)
            catch case _: Throwable => None
          .getOrElse(nowMs)
        // DERIVED from the store the same way `tt session` derives it — the directory from the cwd
        // stamp, the stamp from the clock — so the two surfaces cannot drift apart. Issue 064: the dir now has a
        // fallback chain like `started` above (stamp -> the harness's stdin JSON -> `?`); see sessionDir.
        SessionLead(
          SessionStore.dirLabel(sessionDir(SessionStore.readCwd(sessionsRoot, id), json)).getOrElse("?"),
          SessionStore.friendlyStamp(started),
          SessionStore.readName(sessionsRoot, id))
      println(renderModes(allChips, sessionLead))
    // LINE 3 (SM163): measured box health; gather() is None off-Linux so the row is silently absent there.
    if boxLine then BoxStats.gather().foreach(b => println(renderBox(b)))
    0

@main def statusLine(args: String*): Unit = sys.exit(StatuslineTool.dispatch(args.toList))
