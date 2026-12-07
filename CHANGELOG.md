# Changelog

All notable changes to genscalator. Versions follow the git tags (`vX.Y.Z`); the `version` field in
`.claude-plugin/plugin.json` + `marketplace.json` and the version line in `AGENTS.md` track the same number.

Updating genscalator is a **human-reviewed** step — see [`docs/updating.md`](docs/updating.md). Skim this
file before adopting a new version: it changes the agent's operating rules, so review beats blind pull.

## Unreleased

## v0.10.4: typed PR batch-merging and a dated git log

A small release of fixes found in daily use. Merging a batch of contributor PRs now stays inside
`tt git`, `tt git log` can answer "when", and three verbs stop dropping unknown flags. Behaviour
changes that could surprise are marked ⚠.

- **Behaviour change: `tt forge` talks to GitHub by default.** Before, a call without a dialect flag went to
  Codeberg (Gitea/Forgejo). genscalator has no Codeberg repo any more, so a forgotten `--gh` asked the wrong
  host and got a 404 that read like a missing release. `--gh` still works and is now a no-op. Use the new
  `--gitea` flag for Gitea/Forgejo at codeberg.org, or `--url BASE` (without `--gl`) for another Gitea/Forgejo
  forge, as before. (issue 261114-forge-default-github)
- The Codeberg mirror is dropped. GitHub is the public home, GitLab a public mirror, and coursegit a closed
  backup. (issue 261114-drop-codeberg-mirror)
- **`tt git` can batch-merge PRs in a sandbox clone with no raw git.** New: `fetch --pr N` (PR heads into
  local `prN`, fast-forward only), `branch --new <name> --from <ref>`, a bounded `merge --ref <ref>` (always
  `--no-ff`, clean tree only, stops on conflicts and commits nothing) with `merge --abort`, and
  `push --refspec <src:dst>` (no `+`, no wildcards, no deletions). This moves `merge` from "off by design"
  to "bounded", the same way `rm` was added: an allowlist grant of `Bash(tt git *)` now also covers it.
  (issue 261129-git-merge-pr-verbs)
- **`tt git log` answers "when".** New `--until D` beside `--since D`, and each row now carries the
  author date: `<sha>⇥<date>⇥<email>⇥<subject>`. ⚠ The row gained a column, so a script that splits on
  tabs must shift by one. A bare `YYYY-MM-DD` in `--since`/`--until` now means 00:00 that day; plain git
  reads it as that date at the current time of day, which gave plausible wrong dates in the v0.10.3
  CHANGELOG. (issue 261101-git-log-date-gaps)
- ⚠ **Relative paths in `tt git` resolve against `--repo`**, not the cwd: `--message-file` and
  `show --out` now follow `--add` and `--path`, matching every help example. A message file that exists
  only under the cwd is still used, with a printed note. (issue 261113-message-file-cwd-relative)
- **Unknown flags are refused, not dropped**, in `tt chrono`, `tt which` and `tt text`: `tt chrono now --utc`
  used to print local time with exit 0. A usage text printed after bad arguments now always exits 2. The
  same sweep over the other verbs is still open. `tt issue new` now says how many words a too-long slug
  has. (issue 261011-unknown-flags-silently-ignored)
- ⚠ **Known issue, Windows binary:** a non-ASCII command-line argument reaches the native `tt.exe`
  mangled, so `tt text count f ö` counts 0. A regex escape (`ö`) works around it. Found by this
  release's Windows build, whose runner changed since v0.10.3; the tests that caught it now pass the
  pattern as an escape, and a new test for the argument itself is skipped on Windows until the fix.
  (issue 261207-windows-nonascii-argv)

## v0.10.3: improved tooling and test suite

A large release in two parts. The maintainer-workflow wave gave routine repo work its typed verbs
(`tt issue`, the `tt forge pr-*` family, `tt git log --path`, `tt version`). Since then, contributor
PRs, the move to the Scala 3.9.0 LTS and the typed-verb gaps found in daily use filled in the rest,
and the test suite runs green in default mode for the first time. Behaviour changes that could
surprise are marked ⚠.

**About the tag**: v0.10.3 was first tagged at `4899f06`, but its Windows release build failed on test
portability: no `.gitattributes`, so CRLF checkouts broke multi-line string literals, and one suite ran
bare `scala-cli` where Windows needs `scala-cli.bat` (fixed in `e110b8f`, which also skips the issue
053 links test on Windows until issue 048 is fixed). No binaries were ever attached to the first tag,
so it was moved to `e110b8f` (2026-11-01) instead of cutting a new version.

**The maintainer-workflow wave**

- **`tt --version` / `tt version` / `-v`** (issue-028): one identifying line — tag-spelled version,
  carrier kind (git checkout / source copy / native install), root, entry path, platform — answered
  on both code paths (bash launcher without a JVM start; dispatcher via the new mainless
  `versionlib.scala`). Offline always. The v-prefix half of 028 closed works-as-designed.
- **Version-stamped policy carriers** (issue-036): `CONTRIBUTING.md` and `reqts/issues/README.md`
  carry the AGENTS.md-style version banner, gated by VersionSuite, plus a check-your-version line in
  the contributor path and a state-your-baseline line in the issue checklist.
- **`tt issue` — the in-repo issue workflow gets its typed verb** (issue-032): `next` prints the next
  free NNN computed across `open/` AND `closed/` (numbers never reused); `list` prints one line per
  issue (number, state, labels, summary — with a ⚠ when a preamble disagrees with its directory);
  `close <NNN> --fixed-by <ref>` (or `--as wontfix|duplicate|...`) rewrites the `> status:` line and
  moves the file as ONE operation, so the two can never disagree — preview by default, `--yes` to
  apply, date from the system clock, never invented. Local clone only; staging and committing stay
  with the caller (stage both paths and git records the rename). The standalone move primitive stayed
  OUT, answering issue-032's design question: verb sprawl for a shape only this workflow uses.
  ⚠ **Superseded 2026-10-11 by issue 073**: `next` is retired; new issues are minted with
  `tt issue new` (see the issue 073 entry below).
- **`tt forge pr-commits`** (issue-029): list a PR's commits (short sha, date, author, headline) with
  `Co-Authored-By:`/"Generated with" lines surfaced under their commit and a one-line verdict — the
  CONTRIBUTING.md no-assistant-credit check now runs inside the lane.
- **`tt forge pr-merge`** (issue-030): the first effectful verb in the `pr-*` family. Previews by
  default and merges only with `--yes`; composes the merge subject `Merge PR #<n>: <title>` from PR
  metadata, takes the body from `--body-file` only, refuses an unmergeable/draft/closed PR by name,
  and never deletes the source branch.
- **`tt forge whoami --gh/--gl`** (issue-035, first item): the auth-check verb can now check the
  GitHub and GitLab tokens the other verbs use, with each dialect's own guard; the token-source line
  also names the keyring/`gh auth token` instead of `env ?`.
- **`tt verify` can watch a long run** (issue-025): `--tee` streams the child's output live while
  still capturing it for checks (line-callback sinks, not os.Inherit, so `--out` checks keep
  working), and `--timeout N` bounds a wedged child; the silent default stays and is now documented
  as deliberate.
- **Missing files fail like grown-ups across the read path** (issue-027): the five `tt text` verbs
  and the previously-tracing direct readers get a shared classified guard (`not a readable file` /
  `is a directory`, exit 2) instead of a raw stack trace, via the new `Lib.requireReadableFile`.
- **`tt files` on a missing root is an error, not a silent zero** (issue-031): `files: no such
  path:` exit 2, matching `tt find`'s wording, and a not-a-directory root is rejected too — a
  mistyped path can no longer read as a true negative.
- **`tt git log --path <relpath>`** (issue-038, repeatable): only commits that touched the given
  repo-root-relative path(s), passed to git after a `--` separator so a path can never be parsed as
  a ref — "which commits touched this file" now has a typed answer.
- **`tt git fetch` reports evidence, not reassurance** (issue-026): the false all-clear
  `fetch: up to date` is gone — fetch names the ONE remote it contacted, distinguishes "no new
  refs" from "you are current" (upstream ahead/behind standing when the fetched remote hosts it),
  lists remotes NOT fetched, and takes a repeatable `--remote <name>`.
- **`tt session list` is a read, and a rename announces itself** (issue-037): read-shaped lone words
  (list/ls/show/status/current/get/name) are reserved like adopt — list/ls print a roster of every
  session recorded for this directory (newest first, current starred), the rest print the display
  name, and none can ever set a name; an exact-lowercase read word with arguments is a usage error,
  exit 2. `tt session <Name>` is unchanged, but a name write now prints `session: renamed <old> ->
  <new>` on stderr, so a write can no longer pass as a read; stdout stays byte-stable.
- **guardcheck tells the truth about its own coverage** (issues 033/034/024): a `pipe to tee` MED
  check (the closed list read as complete and was not; the fix line differs because a tee caller
  wants output kept); the stale SM217 sanction of raw `git log --grep` corrected, and the retired
  shape now gets a NOTE nudge toward `tt git log`; the git-lane carriers across AGENTS.md, skills
  and docs now say typed-verbs-first with `git -C` as the named fallback.
- **`tt links check` learns its exceptions, and CI finally runs it** (issue-011): a checked-in
  `.links.ignore` at the scanned root records by-design dangling links, one `from -> target  #
  reason` per line with the reason MANDATORY (malformed file = exit 2), excused links disclosed with
  their reason and kept off the exit code, unused entries noted but never fatal. The six known cases
  recorded, and the new `links-check` workflow gates every push and PR — strict links only, no
  network.
- **`docs/allowlist.md` says which `tt` wins** (issue-019): the `tt which tt` ritual first, the
  three field-evidenced arrangements named, and the Windows version caveat — landing in the same
  cut as 022's verified fix per the standing ordering rule.

**Since the wave: contributor PRs, the 3.9.0 LTS, and the typed-verb gaps**

- **A bare `payloadsync --staged` now fails the release gate instead of passing it** (issue 054,
  2026-11-01): `sliding(2)` could not tell an absent flag from a flag without a value, so `--staged`
  as the last token silently ran the weaker workflow-parser check, printed `payload layout OK` and
  exited 0, without ever listing the staged tree. A flag that expects a value now dies with exit 2
  when the value is missing (`PayloadLib.valueOf`, also used for `--root`), and `Files.list` is closed
  via `Using.resource`. Not triggered so far: `native-release.yml` always passes `--staged staging`.
  Three tests, one of which runs the real script with a bare `--staged` and requires a non-zero exit;
  it was checked against the pre-fix script, which exits 0.

- **`tt which` counts files, not paths, and `CliSuite` says which scala-cli it ran against** (PR #26,
  merged `87fff68`, 2026-11-01; closes `261011-which-merged-usr-duplicates` and the banner half of
  issue 061): on a merged-/usr system `/bin` is a symlink to `/usr/bin`, so with both on PATH
  `tt which time` reported one file as an install plus a "(shadowed)" second install. Identity is now
  the real file (`WhichTool.scanPath`): the display path is still the one PATH resolution uses, a
  second route to the same file is printed as `also reachable as …`, and a path the filesystem cannot
  resolve degrades to its normalised form instead of aborting the lookup. `CliSuite` now prints, at
  the start and again beside the elapsed time, which scala-cli PATH resolved (path, version, file
  facts) and the global `suppress-warning.directives-in-multiple-files` config key, the input that
  split issue 050's readings into green and red. It cannot fail a run: every failure degrades to a
  printed reason. ⚠ Issue 061 stays open for its other half, the suites that lack the tools-locate
  fallback (decided on the issue: share the fallback, do not gate).

- **Research topic RT058: when a test result depends on something not in the repo** (PR #30, merged
  `cfa9277`, 2026-11-01): the issue-050 split, in which two people ran the same suite on the same
  commit and got opposite results, written up so that someone who was not there can follow it. It
  traces the arc across issues 050, 061, 062, 065, 066 and `261011-which-merged-usr-duplicates`,
  including the near-miss where the obvious repair would have deleted the suite's only check of its
  kind. In `research/topics/`, listed in `research/README.md`.

- **Issues get coordination-free IDs: `tt issue new`, and `next` is retired** (issue 073, PR #29,
  merged `e43cf09`, 2026-10-11): issues were numbered by a global counter, so two branches could mint
  the same number and an open PR reserved one invisibly to a file scan. An issue ID is now
  `YYMMDD-slug`: the UTC date it was conceived plus 1 to 4 kebab-case words, which any writer on any
  branch can mint alone. `tt issue new <slug> [--title <text>] [--date YYYY-MM-DD]` creates
  `reqts/issues/open/issue-YYMMDD-slug.md` from the house template, computing the UTC date in-process,
  and refuses (exit 1) a bad slug, an ID that already exists in `open/` or `closed/`, or a future
  `--date`. The legacy numbers 000 to 073 are frozen; `list` and `close` take both forms, `list`
  shows the age in days of a dated ID and sorts the legacy block first. ⚠ **Behaviour change**:
  `tt issue next` now prints a pointer to `new` with an EMPTY stdout and exit 1, so a script that
  captures it fails loudly instead of filing under a stale counter. `CONTRIBUTING.md`,
  `reqts/issues/README.md` and Issue Zero describe the new scheme. The first issue filed under it is
  `261011-unknown-flags-silently-ignored`.
- **`scala-cli test tools` is green in default mode for the first time** (issue 050, 2026-09-23):
  **`CliSuite` 0 failed of 292**, where it had been 1 failed since 2026-08-29. The failure was never
  the `json` test it named: every tool carries `//> using file project.scala` deliberately, so
  scala-cli answers with a "Using directives detected in multiple files" advisory on **stderr**, and
  the suite's **one** exhaustive stderr assertion is the only thing it could break. The obvious repair
  — weakening that line to `._2` like its 40 neighbours — would have deleted the only check across 46
  verbs able to notice a verb that starts writing something unexpected to stderr on a *success* path.
  Instead the toolchain's own lines are filtered at the capture point, so `stderr == ""` recovers its
  real meaning: **the tool wrote nothing**.
  `ToolchainNoise.strip` is **shared**, in `tools/test/testsupport.test.scala`, beside
  `TestFs.removeAllForce` — which lives there for the same reason, one bug presenting as many
  unrelated failures. That needed no exception to the deliberate no-DRY position
  (`ability.test.scala:26`); it joins one the project had already made. Applied at **every** capture
  point rather than one, because a filter at a single site relocates the blind spot instead of closing
  it: `cli.test.scala`'s `run`/`runStdin`/`runIn` via one `normalizeErr` (stderr ONLY — stdout is the
  tool's channel), `session.test.scala`, and `dispatch.test.scala` through a documented `errOf`
  accessor, since `runDispatcher` must keep returning the raw result its callers read `exitCode` and
  `out` from.
  ⚠ **The suppression flag was deliberately NOT used.** An unknown CLI option is a hard error, so
  pinning the suite to `--suppress-directives-in-multiple-files-warning` would reintroduce a
  dependency on the toolchain version — the axis this issue is about — and it cannot suppress
  `Compiling project` on a cold build anyway. The filter is version-independent and was verified on a
  **cold** build, which is the case a fresh checkout meets first.
  `ToolchainNoiseSuite` (6 tests) guards the guard, because a filter is the one piece of test support
  that can *hide* a failure: an unrecognised line inside the advisory block ends it and survives, and a
  **reworded** advisory is not stripped, so a scala-cli wording change fails toward **red**.
  `AbilitySuite` is covered too: issue 041's Phase 1 merged while this was being built, so its `run`
  became the sixth capture point and is handled here rather than left as a follow-up.
  ⚠ NOT fixed: `cli.test.scala:274`, the UTF-8 latin1 regression test, failed once and passed once on
  identical code during this work — filed as issue 065 rather than glossed, since it is a flake in a
  test guarding a real encoding bug, and its signature is indistinguishable from that bug's.

- **Scala 3.9.0, the new LTS** (2026-09-18): bumped from the `3.9.0-RC4` release candidate. The
  toolbox needed ONE edit, in `tools/project.scala`, because every tool includes that file rather
  than naming a version — the arrangement built after the 3.8.4 → RC4 bump had to touch 78 sites,
  and this is the first bump to collect on it. Verified before pushing: **40 suites, 795 tests, 0
  failed, 0 ignored** (`CliSuite` 292/292, `ScalaVersionSuite` 5/5), then `buildnative.sc` end to
  end — build, parity suite through the candidate, swap on exit 0 — so source, tests and the shipped
  binary were each confirmed rather than inferred from one another.
  ⚠ **The first commit (`7d7e70b`) missed six carriers OUTSIDE the toolbox, and one was a real bug**
  (`35e0973` fixes them): the crud seed's `template/build.sbt` still pinned RC4 while the same commit
  moved the seed server's client-JS path to `client/target/scala-3` — correct only for a FINAL
  release, since sbt names that directory after the binary version and an RC is not binary compatible
  with anything. With the pin left on RC4 the seeded app could not find `main.js`, so the seed was
  left worse than it was found while its docs advertised 3.9.0. Also missed: the four `deploy/*.sc`
  scripts and a second RC4 inside a `README.md` link. **The cause was the method** — the carrier sweep
  used extension-scoped searches over `.scala` and `.md`, so `.sbt` and `.sc` were never looked at.
  An extension-scoped search cannot enumerate carriers unless the extension list is itself derived.
  Found by the exit-side ember audit, not by the suite, not by CI. Same drift class as issues 041/055.
  ⚠ **NOT verified: neither seed has been BUILT on 3.9.0**; both `Status` blocks say so and name the
  command to re-run. Dated records naming RC4 (issue preambles, `DESIGN.md`, research reports) are
  left as written — they record what was measured.
  **Correction, 2026-09-23: both seeds are now BUILT on 3.9.0, and the build disproved the reasoning
  above** (`cbc9bbd`, `d80fac1`). sbt named the client directory `scala-3.9.0`, the FULL version, not
  `scala-3`, so the seeded server answered 404 for `/main.js` although the client had built. The crud
  seed's server now LOOKS for `client/target/scala-*/todo-client-fastopt/main.js` (newest wins;
  `TODO_CLIENT_JS` still overrides), so the path cannot drift on the next bump. Measured on a clean
  copy: `sbt compile` exit 0 with no warnings, `client/fastLinkJS` exit 0, `server/test` 6 passed,
  `GET /main.js` 200. `ServerCrudSuite` gained a regression test that finds the client by walking
  `client/target` rather than reusing the server's lookup, and it was mutation-checked: the old
  hardcoded path turns it red. The serverless seed was re-verified the same day
  (`scala-cli package --js`, exit 0, 1.2 MB `main.js` that contains the app). Why sbt used the full
  version is NOT established; the fix does not depend on it. The `tt sub` worked example in
  `tools/README.md` and `sub --help` now shows this bump (RC4 to 3.9.0) instead of the previous one
  (`ac09bcc`).

- **A session needs no naming: its name is derived** (issue 056, 2026-09-11, closed `7750280`):
  `tt session` used to expect a human-chosen suffix, and in practice sessions took the next letter of
  a NATO-alphabet sequence that nothing on disk records (`tt session list` is directory-scoped and
  pruned; a repo with four prior named sessions listed one). An ember then carried "OSCAR is next"
  and the next session obeyed it, with no check able to catch a wrong letter. The display name is now
  `<dir>-YYMMDD@HHMM`, from the working directory and the clock (`@` rather than `:`, which Windows
  forbids in filenames, and which reads aloud: "the 1408 session"). A bare `tt session` also prints
  `in: <dir>  started: aug11@1408` on stderr, so stdout stays one parseable line. `tt session <words>`
  remains for a session with a real subject, never expected. The statusline mode line now reads as
  `LABEL: value` pairs, label plain and value inverted: `dir:`, `started:`, an optional `subject:`,
  then `gs mode:` and the chips (`800b826`, `42bb138`). ⚠ **Behaviour change**: inversion used to
  mark text a human wrote; it now marks a value, and provenance moved into the labels (`subject:` is
  the human one). EMBER-TEMPLATE v0.6 forbids an ember from carrying a "next name" hint.

- **The box line says `box health: good | fair | poor`, and every segment votes** (2026-09-11,
  `499e414`): the lead verdict was `healthy | huffing | swamped`. It is now the same `LABEL: value`
  grammar as line 2, and always the WORST segment, never an average, so a full disk on an idle box
  reads `poor`. Not low/medium/high, because under a `health:` label "low" would mean bad, inverting a
  row where every other gauge reads higher-is-worse. `jvm` now votes on its COUNT (orange 4, red 6),
  not its memory, which `mem` already grades; the count catches stray build servers leaking one at a
  time. Disk grades at 80/90 because disks run fuller than memory. A missing sensor grades green, so
  "good" can also mean "not measured". Every threshold is a first-cut guess, not a measured optimum.
  `tools/README.md` gains a section on what each of the three status lines tells you, and
  `scala-cli run deploy/previewstatusline.sc` renders line 2 from source without a native rebuild or
  touching the files the live status line reads (`c9b96b2`). ⚠ Issue 057 stays open: the line
  diagnoses but does not yet say what to do.

- **The uninstaller's payload layout is derived from the staging step, not typed** (issue 040,
  2026-08-26): `get-genscalator.sc`'s pre-manifest fallback held a hand-written list of the payload's
  top-level entries, and it had drifted in **both** directions. It missed `reqts`, so `reqts/PRD.md`
  survived `--uninstall --force` and the `kept:` line then explained it as a file "this uninstaller did
  not put there" — one command after the installer put it there. And it claimed `skills`, `tools` and
  `plugins`, which the staging step has never staged and the installer never creates; the fallback
  *walks* a listed directory and takes every regular file under it, so a user's own
  `~/.genscalator/tools/` was destroyed **two lines below a printed promise that it would not be
  touched**. The over-clean is the data-loss half and it reached a release unreproduced; it was finally
  reproduced by hand on Linux on 2026-08-26, where all three surplus entries took a file. The leftover
  half was reproduced on Windows on 2026-08-21 (report 088).
  The list is now a **generated region** in the script, derived from `native-release.yml`'s staging
  step by the new `deploy/payloadsync.sc` (`--check` / `--write` / `--staged <dir>`) over the pure
  `tools/payloadlib.scala`. Two gates that share no code keep it honest: `PayloadLayoutSuite`
  regenerates and diffs the committed region, and the release workflow compares that region against
  the **real `staging/` tree** between staging and archiving — the only check that cannot be fooled by
  a mistake in the parser, and it fails the release rather than the install. The warning text now
  renders from the same vector instead of restating it (the fourth carrier), says out loud that
  everything under a claimed path is removed *including files you put there*, and the `kept:` line
  says the weaker thing that is actually true. Derive rather than assert was BR's ruling on the issue;
  the release-history check that made deriving from *current* staging safe is in its Discussion.
  Issue 042's version misreport is deliberately **not** in this change.
  ⚠ **The release-time gate had a hole, closed in this release** (issue 054): `payloadsync.sc --staged`
  given NO directory silently ran the weaker parser-based check and exited 0. No release was
  affected, since the one caller, `native-release.yml:179`, passes `staging`; see the issue 054 entry
  above.

- **A verb's description is PROJECTED from one declaration, for the six that had drifted** (issue 041,
  2026-08-29): every `tt` verb hand-maintained its description in THREE carriers — the
  `### <verb> — <tagline>` heading in `tools/README.md` (the source `gs help tt` reads), its own
  `--help` string, and the `case _ =>` usage block printed on bad arguments — with nothing relating
  them. All six verbs carrying all three disagreed, and four (`guardcheck`, `harden`, `typo`, `wr`)
  dropped the PURE/EFFECTFUL classification from the third **entirely** — the most safety-relevant
  fact about a verb, missing from the string `guardcheck` prints when you get its arguments wrong.
  `harden -` and `wr -` opened with an ASCII hyphen, and `text` called itself `texttool` and had lost
  `cut/uniq`. Those six now declare themselves ONCE in `object <Tool>.ability`
  (`tools/ability.scala`), and both the `--help` tagline and the usage block render from it — one
  string where there were two. The effect class is a **value** (`Pure` / `PureByDefault` /
  `Effectful`) rather than an adjective in a markdown heading, so the claim the allowlist rests on can
  be consumed by code rather than read. **Derive, not assert**, per the decision on the issue: an
  agreement test has to be *told* which strings are carriers, which is the same enumeration that
  produced the drift — the six were found by a sweep, so six is a floor and the total is unknown.
  `AbilitySuite` runs all six on **both** paths and compares the tagline exactly (`cli.test.scala`
  ran `--help` only, asserting shape over 8 of 46 verbs, and `harden -`/`wr -` would have failed even
  that had it reached them). ⚠ **Two of the three carriers derive; the third is gated.** The `--help`
  tagline and the usage block are produced from the declaration at run time and so cannot disagree
  with it. The `tools/README.md` heading has no generator — nothing writes it, and `AbilitySuite` is
  its only reader — so it is *checked* against the declaration rather than rendered from it, which is
  the weaker of the two forms issue 041 left open. The headings are byte-identical to before. Named
  `Ability` rather than `Capability` to stay clear of Scala 3.9's capture-checking
  `scala.caps.Capability` (probed: no name collision, but the concepts are adjacent enough to
  mislead) and to match the `@ability` prior art the issue cites. **Phase 1 only** — 6 of 46 verbs,
  sequenced deliberately rather than one 46-verb mechanical diff; Phase 2 (a parameter schema for
  `Feature: mcpServer`) stays gated on a typed layer beneath `args: String*`.

- **`links check` no longer scans a nested git worktree** (2026-08-29, revised 2026-09-14 and
  2026-09-19, issue 053): Claude Code's worktree isolation puts a full second checkout of the repo at
  `.claude/worktrees/<branch>`, and the checker descended into it. Re-measured on the tree this lands
  on, 2026-09-19, with one worktree present: **6 dangling of 698 links in 686 files, exit 1**, against
  **0 of 349 in 343** without it. The **doubling is the invariant** — 698 = 2 × 349 and 686 = 2 × 343 —
  and it is the invariant rather than the absolute counts that identifies the symptom, since the file
  count grows with the repo (it was 334 when this was first measured on 2026-09-14). Every one of the
  six is the worktree's copy of a link already excused, unrecognised because excuses key on
  repo-relative paths. Worse than a wrong number: `links-check.yml` runs on a fresh clone, so CI can
  never see it, and a contributor whose agent sessions use isolation meets a red check that has nothing
  to do with their change (issue 050's asymmetry, in a second tool).

  The fix is **structural, not a name on the skip list**: any directory holding a `.git` entry is the
  root of its own checkout and is not descended into. Both shapes count — a worktree's and a submodule's
  `.git` is a FILE holding a `gitdir:` pointer, a plain clone's is a directory — so `Links.holdsGitEntry`
  tests for the entry's existence, not its type, and needs no git binary: `links` stays a read → compute
  → print tool that still works on the non-repo trees it is pointed at (`links check out/`). The scanned
  root is exempt, since a repo root holds `.git` and is the canonical thing to point at. One decision
  (`Links.skipDir`) now serves both the scan and the inventory, which matters because the two are
  compared against each other.

  Denylisting `.claude` was the first attempt and was **rejected in review**: `tt links` is
  project-agnostic, and in a repo that TRACKS `.claude/` — committing the agent and skill markdown there
  is common practice — a name on the list fails in both directions at once, hiding a real broken link
  inside `.claude/` and inventing a dangling one for a valid link pointing in. The structural rule also
  closes what the denylist never could: a worktree at `tmp-wt-elsewhere/` is skipped too (verified).
  `LinksSuite` gained three fixture tests that build real trees in a temp dir — nested worktree, nested
  clone, exempt root, and the tracked-`.claude/` case in both directions — because a member assertion on
  the skip list cannot see whether the walk descends.

- **`tt git --help` now describes the tool it belongs to** (2026-08-25): the dispatch table has had
  eight verbs since `diff` and `rm` landed on 2026-08-22, and the help documented six. Worse than an
  omission: the safety paragraph listed `rm` among the verbs "not on the tool, by design", and that
  sentence is the stated argument for allowlisting `Bash(tt git *)`. `rm` is in fact present and safe
  by a *different* argument — it is bounded to files with a committed copy, so what it removes is
  restorable — which the paragraph now says instead, along with a pointer to the narrow read-only
  grants for review-shaped work. `diff` and `rm` gain usage lines, flag notes and examples. A new
  `GitHelpCoverageSuite` **derives** the verb set from the dispatch table and fails if any verb lacks
  a usage line, or if the safety paragraph denies a verb that is dispatched — so this cannot drift
  back. An instance of issue 041's class, found in the tool whose grants that very claim gates.

- **`tt ssg` puts the publication byline where it belongs, and quotes keep their paragraphs**
  (2026-08-25, `fd0e279`, `f624c24`, `78ec67b`): the byline anchored on the first bold span anywhere
  in a post's preamble, so on blog 000 the date landed in the middle of the Audience sentence on the
  live site. It now follows a LEADING `**Author: ...**` span and otherwise opens the quote. A bare `>`
  line inside a blockquote is now a paragraph break (standard markdown): `tt ssg` renders one `<p>`
  per paragraph inside one `<blockquote>`, and `tt md-fmt` keeps the break instead of reflowing it
  away. Trimming is per paragraph, so a Status-only first line keeps its own byline. Tests in
  `ssg.test.scala` and `md-fmt.test.scala`.

- **Skill grants: the blanket `git -C` is gone, and review-time git is read-only** (2026-08-25):
  `skills/scala-code-review` declared `Bash(git -C *)` — a do-anything grant on a do-anything binary,
  which also auto-approved `push --force` and `reset --hard` in any directory, inside a skill whose job
  is to read a diff and re-run tests. It was the only skill declaring it, so `Bash(git -C *)` no longer
  appears anywhere in the cross-skill union (`tt skillgrants` audits this). That skill now declares the
  read-only four — `tt git show` / `log` / `diff` and `tt gitinfo` — instead of `Bash(tt git *)`, and its
  body was migrated off the two raw `git -C` invocations it still instructed: the diff step now uses
  `tt git diff --repo <repo> --ref <base>`, which is exactly the gap that verb was added to close.
  `skills/tt-toolbox` gains the same read-only four. **`in-session-experiment` deliberately keeps
  `Bash(tt git *)`**: its method is "commit + push per atomic unit", because the commits ARE the
  objective before-data, so narrowing it would break the skill rather than harden it.

- **The plugin channel now ships the RELEASED tree, pinned by tag AND sha** (issue 045, 2026-08-24):
  `marketplace.json`'s plugin source was `"./"`, so the plugin installed whatever `main` was at
  update time while declaring the last release's version number — a number that agreed with every
  carrier and identified none of them. The source is now
  `{github, bjornregnell/genscalator, ref: v0.10.2, sha: ...}`, making the two channels honest:
  **plugin = released, checkout = bleeding edge**. A new `version.test.scala` gate asserts the `ref`
  equals `v` + `VERSION` and a `sha` is present, so a release cut that bumps `VERSION` without
  moving the pin goes red. Release ritual gains one step: update `ref` + `sha` with `VERSION`.

- **`CONTRIBUTING.md` has a checklist for issue-only and docs-only PRs** (2026-08-24, `e8778c8`):
  the existing checklist was for tool PRs only, while issues and reports are sanctioned
  contributions. The new one asks for the version measured against, claims executed rather than
  reasoned (and unverified ones labelled), append-only Discussion comments, and no assistant-credit
  trailers. Its "next free NNN, count numbers claimed by open PRs too" line (and the matching note in
  `reqts/issues/README.md`, `7b580f0`) was replaced by the issue 073 ID scheme above.

- **`tt git diff`** (2026-08-22): the most-cited gap in the toolbox. With no typed diff, answering
  "what did that commit change" forced either raw `git -C` or a `tt git show --out` plus an external
  `diff` — both outside what the guard can inspect. READ-ONLY and CAPPED like `log` (`--limit`,
  default 200) with truncation ALWAYS announced, so it never wants a `| head`; the pipe is what makes
  a tool un-allowlistable, and a silently truncated diff that looks complete is worse than none.
  Modes: no ref = all uncommitted work, `--staged` = the index, `--ref A` = what commit A changed
  (routed through `show`, so a root commit works where `A~1 A` fails), `--ref A --ref2 B` = between
  refs; `--path` repeatable, `--stat` for the summary alone. Bad combinations are refused, not ignored.
- **`tt git rm`** (2026-08-22): retiring a generated file whose owner moved to another repo had no
  typed shape at all, and a missing verb is exactly what makes an agent reach for raw `rm`, which the
  guard cannot see. Safe by CONSTRUCTION rather than by care: it removes only files git already has a
  committed copy of, so every removal is recoverable. Refuses untracked files (nothing to restore them
  from), directories, globs, absolute paths and `..`; validates every path before removing any; stages
  rather than commits. ⚠ **This makes `Bash(tt git *)` no longer purely non-destructive — pair a
  blanket `tt` allow with an `ask` rule for `Bash(tt git rm *)`.**
- **The v0.10.1 fixes are re-verified on real Windows** (report 088, PRs #10 and #11, 2026-08-21):
  issues 014 to 022 were re-run against the released v0.10.2 on Windows 10, and issue 022 closed with
  all six components demonstrated (`352f2e6`). This was the open item v0.10.2 named. The same run
  reproduced the uninstaller's leftover half that became issue 040.
- **`tt gitinfo --files`** (issue-004): the paths behind the change COUNT, one per line, each labelled
  `staged` / `unstaged` / `both` / `untracked` / `conflict` with its raw porcelain code, grouped
  conflicts-first and untracked-last. Closes the gap that made a bare `git status --short` the only
  move at the step that decides what enters history — the 2026-07-27 near-miss where the tenth changed
  file was a human's, held under an edit baton. A rename reports its DESTINATION (the path you would
  `--add`); porcelain is read unTRIMMED (a leading space is a status column) and with
  `core.quotePath=false` so non-ASCII paths stay usable as `--add` arguments.
- **`tt parsereqt lint` skips fenced code blocks** (issue-010): a grammar illustration such as
  `ENT: id` is metasyntax, not a mistake, and `reqts/PRD.md` reported the same 5 unknown-concept hits
  forever — which teaches every reader to ignore the number. The lint now drops findings whose bullet
  sits inside a ``` or ~~~ block and PRINTS the skipped count rather than swallowing it; PRD.md lints
  to 0, pinned by a test. Lint-only: the vendored parser's handling of fences is untouched, so
  `reqt-vendored/` stays diff-clean. The PRD's illustration is now fenced, which is what it always was.
- **`tt forge asset-rm` + `release-upload --clobber`** (issue-006): replacing or removing ONE release
  asset had no typed shape, and `release-upload`'s duplicate-name refusal told the caller to "delete it
  first" when nothing in the toolbox could. `asset-rm` follows `release-delete`'s contract exactly
  (preview by default, `--yes`, plus `--allow-published` for a live release, whose download URL may sit
  in someone's install script); `--clobber` replaces bytes under the same name behind a loud audit line.
  The refusal message now names verbs that exist.
- **`tt forge file`** (issue-007): read ONE file's contents out of a repo — the remote sibling of
  `tt git show`. `release-download` fetches only assets and `tt web get` never sends credentials by
  design, so a single file in a private repo previously forced a raw curl-with-token or a whole clone.
  GitHub (`contents` + raw Accept), Gitea (raw endpoint) and GitLab (files API), `--ref`, `--out`, and a
  5 MB print cap; same fixed-env token machinery, fixed GitHub root and trusted-host guard as the
  effectful verbs. A read that carries a credential is exactly where the typed shape IS the safety.
- **`tt forge contributors`** (issue-009): shipped in the v0.10.3 wave itself and verified here —
  `login⇥contributions⇥type` on GitHub, `name⇥email⇥commits` on GitLab. Recorded because the wave's
  close sweep missed it.
- **Uninstall exists** (issue-039): `get-genscalator.sc --uninstall` previews what it would remove and
  `--force` applies, so `install → test → uninstall → reinstall` — the loop every version-comparing
  alpha tester runs — is finally closed. The installer writes an `INSTALL-MANIFEST.txt`, the uninstaller
  removes exactly what it lists and then prunes only the directories it emptied; a pre-manifest install
  falls back to well-known paths and says so. Shell-rc PATH blocks and Claude `settings.json` entries
  are PRINTED with exact instructions, never edited — the installer added them, but the files belong to
  the human. It lives on the bootstrap script, not in `tt`, because `tt` excludes destructive verbs by
  design and a freshly-fetched script can reverse an install whose own binary is gone.
- **reqT round-trip degradation is now stated by the build** (issue-005, item 1 of 3): a property test
  for `norm(norm(x)) == norm(x)` over `reqts/`, marked expected-to-fail, plus characterisation tests for
  the mechanism (one emphasis marker consumed per pass). Zero downstream cascade — it changes no
  behaviour — and it turns red the day reqT-lang is fixed, which is the point. The fix itself is an
  upstream candidate to be timed with a reqT desktop release.

**From Hans's PRs #12 to #26, and #30**: the fixes for issues 040 (payload layout), 041 (projected
verb descriptions), 050 (suite green in default mode), 053 (nested worktrees) and
`261011-which-merged-usr-duplicates`, the scala-cli banner for issue 061, and research topic RT058,
each recorded above, plus the filings and measurements behind issues 042, 051, 052, 055, 058, 061, 062
and 065, and the Windows confirmations of 040 and 042 (PR #12). Thank you @hmiddelk!

**Still open**: the other half of issue 061, the suites that lack the tools-locate fallback; 065, the
UTF-8 regression test that flaked once; 066, the native swap not checking its inputs are unchanged;
042 to 044, the uninstaller's version line, the README's uninstall promise and the installer ignoring
unknown flags; 051, `tt session help` still setting a name; and 052, the native fast path disarmed by
mtime. Issues 067 to 072 and the date-named `261011-unknown-flags-silently-ignored` and
`261101-git-log-date-gaps` were filed in this release and are not yet worked.

## v0.10.2 — 2026-08-11 — the polish pool, and the release gate proven

The enhancement half of the alpha harvest: the six items the v0.10.1 triage parked as polish rather
than defects, plus the tag-input validation that release cut left open. Nothing here changes what an
existing command means; the two behaviour changes that could surprise are called out below.

- **`tt files` and `tt find` prune build output, and say so** (issue-017, enhancement half): the
  shared walker now takes a prune policy and returns a report. A curated skip-set (`target`, `out`,
  `build`, `node_modules`) is pruned like dot-names, `--exclude <glob>` is repeatable on both tools
  (root-relative, a trailing double-star glob pruning the subtree before the walk descends), and
  every non-dot exclusion is DISCLOSED on the count line — formatted in one shared place so the
  siblings cannot drift. `--all` now means everything: hidden entries and the curated skips.
  ⚠ **Behaviour change**: a scan that no longer reports a build directory is correct, not broken.
  A pruned subtree counts as one entry, because counting its contents would cost exactly the walk
  the pruning saved. Gitignore awareness is deliberately NOT here: the repo-level ignore convention
  stays with issue-011, where links-check, files and find can settle one dialect together.
- **`tt log` can tell a pass from a silence** (issue-018, enhancement half): a curated success-marker
  taxonomy (sbt, scala-cli/bloop, munit, scalatest, pytest, maven/gradle) built on the mirror image
  of the tally-line rule — wherever a count appears it must be non-zero, so "0 passed" cannot fake a
  pass. The summary gains `=== success markers: N`, the zero-hit verdict distinguishes a clean-looking
  run from no-markers-at-all, and `--require-markers` exits 1 when nothing of any kind is recognised
  (empty input included) — the gate the Windows empty-file data point argued for.
- **`tt htmltext` can cap its output** (issue-016): `--cap N` on the stdout branch, mirroring
  `tt log`'s flag name, validation and error wording. Uncapped by default; truncation is never silent
  (`=== truncated: showing N of M lines`, with the true total); write-to-file mode is unchanged and
  always uncapped.
- **`tt help` exists, and exits 0** (issue-020): `help`/`--help`/`-h` print the usage line with the
  full tool list on both code paths — the bash launcher (answered without a JVM launch) and the
  dispatcher — each still deriving its own list, so there is no second hand-maintained copy. The
  installer's closing `then run: tt help` instruction is therefore now true. Unknown tools still
  exit 2. Also in this issue: `tt log` given a directory points at `tt gitinfo` instead of failing
  blankly, and the guard-clean digest names `tt find` with the division of labour (files = CONTENT
  search, find = STRUCTURE search).
- **`tt session adopt` re-attaches state orphaned by a harness bg/fg round trip** (issue-023): the
  store now stamps a `cwd` per entry — it keyed on session id alone, so same-directory matching had
  nothing to match on until this. One same-directory orphan is adopted (chips unioned, the original
  `started` stamp restored); SEVERAL candidates are LISTED newest-first and you pick with
  `adopt <id>`, because one of them may be another live session in the same directory. Auto-adopt
  stayed out by design. `tt mode`/`tt session` print one stderr hint when a recent orphan exists;
  stdout stays byte-identical. Two honest limits: orphans written before the `cwd` stamp existed are
  invisible to adopt, and the statusline deliberately got nothing (its stdout is parsed and it has no
  stderr a human reads).
- **The release workflow validates its tag input before anything trusts it** (issue-012): shape, then
  existence asked of the REMOTE via `git ls-remote --exit-code` (fetch-independent, so a well-shaped
  typo dies in seconds instead of `--clobber`-ing assets on whatever release it names), then the
  v0.10.1 carrier match. The tag reaches the script as an environment variable and is never
  template-expanded into the run block, so a crafted input is inert data rather than shell source.
  A blank tag still means build-only.

**Still open, and honestly so**: the real-Windows verification of the v0.10.1 `tt which` fix
(issue-022) has not been run on hardware — it is scheduled for v0.10.3, and 019's allowlist doc waits
with it. issue-011 (links-check ignore rules + the shared exclude convention) stays open by the same
reasoning as 017's gitignore note above.

## v0.10.1 — 2026-08-07 — the alpha's bug harvest, fixed

**The honest note first**: v0.10.0 shipped with every in-repo version declaration still reading 0.9.2
and no CHANGELOG section (issue-021) — `/plugin` reported 0.9.2 for a v0.10.0 install, and there were
no release notes to skim. The tag is immutable, so the record is repaired rather than the tag: the
backfilled v0.10.0 section below is that repair, and this release adds the gate that stops a recurrence
(the `VersionSuite` carrier tests plus a release-workflow step refusing to build for a tag that does not
match `VERSION.txt`; the `v` prefix belongs to the tag alone, carriers stay bare).

**Fixes, from the alpha field tests** (Hans's Linux + Windows 10 reports, PR #2 — issues 014–022 filed
with two-platform evidence; six triaged as defects for this release):
- **`tt find` depth accounting matches GNU find** (issue-014): boundary-depth directories were delivered
  as if files — leaking into `--type f` output and missing from `--type d`, so the tool's own `--help`
  example returned only the root. A type-aware visitor branch fixes both; a contract test pins the
  semantics for both types on one fixture.
- **`tt which` works on Windows** (issue-022): PATH was split on a hard-coded `':'`, shredding
  drive-lettered entries — dir counts doubled and a bare `tt which tt` said "not found" while `tt` was
  running. Now splits on the platform separator, resolves bare words through PATHEXT, recognises the
  `MZ` magic as a PE executable, and prints `n/a` for mode bits that do not exist on NTFS. All POSIX
  no-ops, unit-tested with `';'` on every platform.
- **`tt log` cannot pass off silence as success** (issue-018, defect half): a clean build, an empty file
  and a JSON settings file used to produce byte-identical verdicts. Empty and marker-less input now get
  distinct verdicts, and every verdict carries a lines-scanned count.
- **`tt skillcheck`/`tt skillgrants` explain the native-install failure** (issue-015): a native install
  ships no `skills/` by design (D4 — the plugin owns those), so the bare session-start reflex died at
  step 1 with an unexplained exit 2. Both tools now name the `--skills` escape hatch, the D4 reason, and
  the plugin-cache candidates found on the machine (a hint, never a silent fallback — a stale cache
  would yield a wrong expected set).
- **`tt files` prunes like its sibling** (issue-017, defect half): it walked raw, so dot-dir build
  caches dominated every scan (253 of 258 `.json` hits on this repo were cache internals). The pruning
  visitor is shared (`Lib.walkPruned`) with `--all` for parity; the curated non-dot skip-set and
  `--exclude` stay in the next release.
- **munit 1.3.3 → 1.3.4** across the test suites (issue-013).

**Also in this release:** `tt forge pr-files` + `pr-diff` typed PR content reads; guardcheck NOTEs
unquoted regex metachars in `tt` pattern args (the quoting rule joins the guard-clean digest);
contribution conventions forced into words by the first external PR — PR review threads land in-repo
(the forge is transport, not storage), field reports live in `research/reports/` with issues standing
alone, and the copyright email joins the PR checklist; issue-023 filed (per-session state orphaned on
a harness bg/fg round trip).

## v0.10.0 — 2026-07-29 — the alpha release *(entry backfilled 2026-08-07; see v0.10.1's honest note)*
Cut for the alpha field testers; ground truth is the git range `v0.9.2..v0.10.0`. Headlines: the
zero-dependency bootstrap installer (`get-genscalator.sc`) and `tt update --native` (self-replacing,
refuses rather than guesses); `tt zip` + release-asset verbs with a shared containment guard;
per-session mode scoping + `tt session`; the installer-first README restructure; the SECURITY-MODEL
credentials policy; `out/` as a mirror of the deployed site with the api wired in. Also in this span:
`research/RAW-DATA.md` and its miner moved to the closed work repo — the raw ledger is verbatim session
excerpts, so the raw corpus is private; what stays public is the layer readable without transcripts
(`research/METHODOLOGY.md`, the coded `research/wr-data/` notes, the topics), with pointers updated in
`research/README.md`, `docs/foundations.md` and `skills/research-methods/SKILL.md`. Dated accounts of
the earlier `L → Z` sweep (the v0.8.0 entry below, `research/topics/RT022-…`) keep their old paths on
purpose: they record what was true then.

## v0.9.2 — 2026-07-24 — native fast path, typed scala/which, statusline diet
Speced in reqT-lang BEFORE the cut for once (see `reqts/PRD.md`, re-engineered from the real
`v0.9.1..HEAD` range) — the first release where FUTURE → PAST is a same-day move, not archaeology.

**New tools + capabilities:**
- **Native fast path (tt-graalify), DEFAULT-ON** — the `tt` launcher runs a GraalVM native-image dispatcher
  binary (~10–30 ms per call vs ~600 ms JVM startup) and falls back to scala-cli when the binary is stale
  (degrades to slow, never to wrong). Rebuild only via the `deploy/buildnative.sc` ritual: build → the FULL
  CLI-contract suite THROUGH the candidate (parity mode) → atomic swap. See `docs/native.md`.
- **`tt scala`** — typed driver over scala-cli (`test`/`compile`/`run`/`package-js` on a DIRECTORY target;
  no `-e` eval, no arbitrary script path, no flag passthrough) so the blanket `Bash(scala-cli *)` interpreter
  allow can be deleted from settings; per-verb allowlistable. Paired with the new SECURITY-MODEL section
  "When the tool's job is to run code".
- **`tt which`** — typed read-only "what is this command?": every `$PATH` hit in order (shadowing flagged),
  the symlink chain, magic-byte kind (ELF / script+shebang / jar / text), size/mode/mtime, bash-builtin
  honesty — absorbing the `command -v`/`which`/`type`/`file`/`readlink -f` raw-shell reflex family in one
  call that never executes the target.
- **`tt forge`** issue / PR / branch-protection READ verbs + a GitHub dialect.
- **`serverless-spa-seed`** — client-only Scala.js + Laminar todo seed (scala-cli, localStorage), the
  zero-server sibling of the crud seed.

**Statusline:**
- **Space diet under a two-glue ruling**: `·` glues a label to a state/level (`silent·3s`, `ctx·41%`),
  `↑` stays exclusively the output-flow marker (`rot?↑120k·tot↑180k`, now welded by a dim middot); the
  limit block welds into one unit under a shape-mirroring legend — `lim·%·res·5h·30%·2h|w·14%·3d`; `wk`→`w`,
  bare `$N` cost, countdowns largest-unit-only.
- **Marker-gated raw capture** (`~/.claude/gs-statusline-dump-on`) — the recall-free way to confirm the CC
  feed's fields against a real invocation. First use verified CC 2.1.218 sends only `five_hour`+`seven_day`.
- **Future-proof extra limit windows** — if a CC version ever adds a per-model weekly window it renders
  automatically with a compacted label (`f5·77%·3d`), test-pinned via simulation.

**Testing:** CLI-suite native **parity mode** (`-Dtt.native.bin`) gates the native swap; fail-fast on a
stale/partial tools dir; suite green (CliSuite 171).

**Repo shape:** `reqts/` born with insourced issues (issue-000), `HUMANS.md` built out as the extended
README, `deploy/` gathers transport, `work/NOW.md` as the tracked present.

## v0.9.1 — 2026-07-21 — snapshot release *(entry backfilled 2026-07-24)*
A plugin-snapshot release cut mid-stream (the changelog entry lagged; this is the honest backfill).
Carried the quote-aware guardcheck, skills/docs accretion, and the wr-data/research growth of 2026-07-12
→ 07-21; ground truth is the git range `v0.9.0..v0.9.1`.

## v0.9.0 — 2026-07-11 — the toolbox + onboarding release
The biggest release yet: **~14 new `tt` tools**, a **web-app seed skill**, guardcheck's auto-firing **hook mode**, and
a large docs/research/blog accretion. Operating rules touched (the `L → Z` rename, new dances, agentic-SE/RE terms) →
version bump. Human review pending (see [`HUMANS.md`](HUMANS.md)). *(reqT-lang `PRD.md` was re-engineered to specify
these as forward-looking requirements — honestly post-hoc mined from the substrate, as a worked Agentic-RE example.)*

**New tools (since v0.8.0):**
- **`tt harden`** — Layer-1 deterministic secret scanner (`repo`/`egress`): signature regexes + a Shannon-entropy
  gate + sensitive-filename detection; **redacted** output (never prints a secret); exit 1 on candidates for semantic
  (Layer-2) triage. Pure JDK; deliberately no bare-blob detection (false-positive control). (SM042)
- **`tt statusline`** — formats the Claude Code `statusLine` stdin JSON into one line (model · $ · context% · rate
  limits · reset); every segment independently guarded so it degrades gracefully and never breaks the prompt. Ends the
  `/cost` / `/usage` paste step of the token-usage dance. (SM039)
- **`tt wr stamp`** — retrofit the real timestamp of an utterance/event from the session `.jsonl` transcripts;
  **`--human`** filters to genuinely human-typed prose (drops tool_result echoes / meta / slash-command wrappers). (SM044)
- **`tt gitinfo`** — read-only git status/overview + remote sync-check (retires raw `git status`/`log`/`ls-remote`).
- **`tt git`** — typed **safe** git helper: add/commit/push + ff-only pull/fetch, commit message from a FILE; no
  reset/rebase/force/rm/clean.
- **`tt web`** — safe read-only HTTP GET (no credential headers, size-capped, optional `--host` allowlist), retiring
  the dual-use `curl` reflex. **`tt forge`** — typed Forgejo/Gitea (Codeberg) client: read releases/tags + an
  env-token `release-create` (token never via a flag, only a human-set env var).
- **`tt ssg`** — hand-rolled static-site generator (GFM subset → self-contained HTML; footnotes + Scala highlighting).
  **`tt serv`** — loopback-only static-file preview server. **`tt md-fmt`** — markdown-aware line reflow
  (structure-preserving, idempotent). **`tt box`** — host-pinned safe remote-ops (fixed verbs, no shell passthrough).
- The three sequence-diagram tools **`tt svg`** / **`tt ascii`** / **`tt gvdot`** (one shared spec parser) — detailed
  below.

**Enhancements:**
- **`tt guardcheck` gained a PreToolUse hook mode** + four new command-hygiene checks (`/dev/stdin`, heredoc,
  here-string, `grep -A/-B/-C`) — the structural half of the confirmation-guard prosthetic (SM007c). *(Wiring the
  settings hook itself stays a human step.)*
- **`tt ssg`** footnotes + Scala syntax highlighting; **`tt parsereqt`** lint hardening.

**New skill — `crud-web-app-seed`:**
- Seeds a complete, runnable Scala web app into a directory of the user's choice: a shared datamodel + a tiny
  dependency-free JSON codec, a **JDK-only** HTTP server, and a **Scala.js + Laminar** client — plus a reqT-lang
  `PRD.md` (with `verifies`-traceability) and a beginner test suite. Build + `sbt test` verified (sbt 1.x, Scala
  3.9.0-RC1). A concrete newcomer on-ramp; see the README's *Try it* section.

**Docs / foundations:**
- **Agentic software engineering / agentic RE** glossary terms (align + cite emerging prior art, not coin); the
  **plan-mode / p-word** convention; the evidence-timestamp pin-dance clause; the acronym-amortization rule + adopted
  Swedish-loanword set in the `blog-assistant` skill.

**Research / blog:** a large accretion — the ChatGPT cross-model experiment (SM040) → blog 014; the TE-efficiency,
usage/cost, and secret-scan investigations (SM039/042/044/045); many wr-data findings (cost snapshots, harness-UX /
trust nits, command-hygiene regressions, sub-agent confabulation, the surf-AFK lesson); blog stubs 015–019; the Bill
Venners "Quality from GenAI" convergence note (SM046). See `research/README.md` + `blog/`.

---

Detail from the 2026-06-30 → 2026-07-05 window (docs/research + the sequence-diagram tools):
- **New tool `tt gvdot --sequence-diagram`** — the graphviz sibling: renders the **same** spec by generating **DOT**
  and shelling to **`dot`** (auto-layout → pdf/png/svg). Effectful driver; **needs graphviz** (`sudo apt install
  graphviz`) for the render path, else prints DOT source. Safe: `dot` run as **argv, no shell**, DOT fed on stdin
  (spec can't inject). 4 CLI tests (DOT-gen path). Docs: https://graphviz.org/ , `dot -h` , `man dot`.
- **New tool `tt ascii --sequence-diagram`** — the plaintext sibling of `tt svg`: renders the **same** spec (grammar
  now shared in `tools/seqspec.scala`, a no-`@main` helper both tools `//> using file`) to a **good-looking
  monospace/box-drawing diagram** for terminals, PR/commit comments, and plaintext reports. Default Unicode
  box-drawing (`│ ─ ┌ ┐ ┬ ┴ ┼ ▶ ◀`); **`--pure`** for strict 7-bit ASCII. 5 CLI-contract tests. (`svg` refactored
  onto the shared parser — no behaviour change; its tests still pass.)
- **New tool `tt svg --sequence-diagram` (aka `tt svg sequence <in.txt> [out.svg]`)** — renders a tiny textual
  sequence-diagram spec (PlantUML/mermaid-flavoured: `actor`, `A -> B: msg`, `A --> B: reply`, `note over`) to a
  **self-contained SVG** for blogs and human-facing reports. **Theme:** default `auto` (adapts via
  `prefers-color-scheme`) or a fixed **`--light` / `--dark`** palette for predictable embedding. **Background:**
  opaque + theme-coloured by default (transparent SVG bg renders badly in Markdown), **`--transparent`** to drop it.
  Pure (JDK-only, no dep); 12 CLI-contract tests incl. a well-formed-XML parse check. Design rationale (why a bespoke spec, not
  reqT-lang: reqT is conceptually a *bag* — order not semantic, though reqT-lang preserves source order; a sequence's
  order *is* its meaning) in
  [`research/037-svg-sequence-diagram-tool.md`](research/topics/RT037-svg-sequence-diagram-tool.md). First real figure:
  [`media/blog/figures/seq-compact-dance.svg`](media/blog/figures/seq-compact-dance.svg) (candidate for blog 005).
- **`docs/foundations.md` glossary — new agent-introspection concepts:** **Context rot**, **Token velocity**,
  **Token acceleration**, **Smart-zone ceiling (Z)** (usable working-context ratio before the dumb zone),
  **Communication bandwidth (human↔agent)** (per-direction language/TE channel), **Compact dance** (the
  save→prompt→compact→paste hand-off ritual, with a committed-files-are-the-guarantee recovery invariant),
  **Compact trigger** (propose the dance at fill ≥ 0.8·Z).
- **New research notes:** `005-instrumentation-by-default.md`, `007-token-budget-awareness.md`, `006-smart-zone-ceiling.md`,
  `002-communication-bandwidth.md`, `004-instructions-for-claude.md` (the global custom-instructions field; includes
  BR's current instructions as a worked example), `003-instruction-surfaces-precedence.md` (how AGENTS.md /
  CLAUDE.md / SKILL.md / MEMORY.md / global instructions compose, conflict, and rank). `research/README.md`
  index updated for all.
- **`research/wr-data/WR001-introprog-autotranslate.md`** — appended friction events (count/status aggregation gaps,
  GPU/job probe, pipe-to-grep noise suppression, git-commit & repo-overview cd/&&/echo regressions) feeding
  candidate `tt` tools.
- **Human-agent collaboration research notes:** `008-instruction-adherence-decay.md` (why the agent regresses to
  dynamic shell — trained-prior reflex, fix is structural), `010-task-autonomy-negotiation.md` (ralph-loop vs
  ballgame per-task triage by verifiability), `009-shared-file-editing-protocol.md` (non-destructive shared-file
  editing; Opt A/B/C trade-offs; the HUMANS.md/HUMANS.inbox.md split), `011-human-state-and-joint-zone.md` (model
  the human's smart/dumb zone + the joint (human,agent) 2x2; agent-as-stabilizer; thriller state; rest dance).
  Plus the **HUMANS.md + HUMANS.inbox.md** collaboration protocol (Opt A file-level partition).
- **Notation rename `L → Z`** — the smart-zone ceiling symbol is now **Z** (smart-**Z**one ceiling; a lone `Z`
  is visually salient and reads as *sitting between* the smart and dumb zones, where a lone `L` was noise).
  Renamed repo-wide (`docs/foundations.md`, `006-smart-zone-ceiling.md`, `011-human-state-and-joint-zone.md`,
  `research/README.md`, `HUMANS.md`, `PRD.md`, this file) — **except `research/RAW-DATA.md`**, now declared
  **append-only** (a change of mind is logged as new data, never a retro-patch of raw datapoints).
- **New research note** `022-proactive-compaction-point.md` — lazy-vs-proactive compaction; a durability-gated
  *consolidation point* as a second (proactive) compact trigger beside the reactive `fill ≥ 0.8·Z` brake; the
  "compaction should be sleep, not collapse" framing. Plus **RQ** (research question) added to the
  comms-shorthand glossary.
- **Cue split `note:` / `pin:` + the dances family (2026-07-04/05).** The durable-save cue (briefly `etch`,
  renamed to **`pin`** to avoid the *echt*/*etch* near-anagram) is now distinct from `note:` (notice / keep-fluent
  + pin-candidate). New dances defined with a **dance-bar** criterion (≥2 interlocking steps, ≥1 human + ≥1 agent):
  **go** (autonomy handoff), **hardening**, **rest**, **consistency-sweep**. Propagated across `docs/foundations.md`,
  `blog/005-dancing-with-agents.md`, and memory.
- **`docs/foundations.md` reorganized for findability** — a group map + A→Z index + themed subsections; new terms
  (agent **CO4/CF5**, **AT**, authority anchor, ballgame, corroboration asymmetry, thriller state, go / hardening /
  rest dances); "Roles and work strands" reframed to **Roles and cases**, grounded in *Case Study Research in SE*
  §3.2.3.
- **New `research-methods` skill + two public book summaries.** `skills/research-methods/SKILL.md` (strategy
  chooser, case-study + experiment checklists, validity cheat-sheet) points at `summary-case-study-research.md` and
  `summary-experimentation.md` — original, copyright-clean distillations of BR's two co-authored methods books; the
  closed-repo PDFs are the depth fallback only.
- **Open `HUMANS.md` slimmed to a community template.** Reframed as the lean, reusable **inbox-harvest** variant of
  the `AGENTS.md`/`HUMANS.md`/`HUMANS.inbox.md` protocol (agent proposes → human harvests), with a contribute
  pointer; personal working backlog moved off to a private pinboard.
- **`research/README.md` index rebuilt** — every note now listed under thematic subsections, with an **Experiments**
  subsection and `RAW-DATA.md` linked under Data (index-rot fix).
- **More research notes** — agent-psyche literature review + cross-model method, learning-barrier RQs,
  agent-affective-analogs, ssg-scoping, steering-doc-design-tension, guard-probe + guardcheck-hook +
  recommended-plugin-settings, references-summary-enum-design, model-capability-and-leverage,
  experiment-prioritization, and more. See the refreshed `research/README.md` for the full, current index.

## v0.8.0 — 2026-07-03
- **Comms shorthand (human↔agent)** — a shared vocabulary of standard chat/dev acronyms (BRB, AFK, WDYT,
  LGTM/SGTM, ACK/NACK, TL;DR, PTAL, AFAICT, IIRC, WRT, WIP, repro, PR …) both roles emit and parse *without
  expansion*, as a communication-bandwidth + TE lever. New **`docs/foundations.md`** glossary entry (four
  groups: presence/status, opinion/agreement, meta/reference, dev-flavored; distinct from the project's
  coined terms CF/TE/Z/WR/AT/BHH) **plus** an always-on **`AGENTS.md`** section (18 inline acronyms for
  zero-load use, pointing at the full glossary list). Operating-rules change → version bump.

## v0.7.0 — 2026-06-27
- **New tool `tt verify`** — run-and-verify driver and the toolbox's first **effectful** tool (os-lib).
  Runs an allowed command **directly as argv (no shell)**, captures exit/stdout/stderr, checks them
  (`--exit`/`--out`/`--out-re`/`--err`/`--err-re`, all must pass), and prints an audit line + PASS/FAIL.
  Replaces the `cd && … > log; echo $?` bundle with one allowlistable call (`Bash(tt verify *)` is safe to
  blanket-allow). Safe-by-design exec allowlist: `scala-cli`, `tt`, `scalex` + the human-set
  `TT_VERIFY_ALLOW` env var (the agent can't widen it via a flag). Prototypes the `--audit` roadmap flag and
  closes the run-and-verify WR-data candidate.

## v0.6.0 — 2026-06-27
- **New tool `tt log`** — build/run-log analyzer (two buckets: errors, warnings + a verdict). Curated
  markers span the logs agents actually read: compiler/build, test runners / CI (`FAIL`, `##[error]`),
  runtime leveled logs (`ERROR`/`FATAL`/`CRITICAL`, logfmt `level=error`, JSON `"level":"error"`), Python
  `Traceback`, Go `panic:`, `npm ERR!`, and LaTeX — all targeted so tally lines ("0 errors") don't
  false-positive. Customizable per log: `--error`/`--warn` (repeatable) extend the defaults, `--no-defaults`
  replaces them, `--cap N` bounds output. Pure, JDK-only. First of the case-study-driven "more generic
  tools" roadmap item.
- **New skill `contribute-tool`** — the recipe to generalize a scratch tool into a toolbox-worthy `tt`
  tool before proposing it (start specific → general class → sane defaults + customization → verify with
  adversarial fixtures → strip specifics → propose; human ships). Sibling to `scala-style`; distilled from
  the `tt log` generalization. Wired into `AGENTS.md` (self-monitoring) and `CONTRIBUTING.md`.

## v0.5.0 — 2026-06-27
- **New skill `scala-style`** — how to *write* a tool: direct style, pragmatic immutability (safety ↔
  token-efficiency ↔ performance as a conscious balance), Safe-mode-ready, effects isolated to drivers.
- **`research/` folder** — open investigation log; first investigation: self-conscious evolution of the
  `scala-style` skill. Includes `research/wr-data/` (Workflow Research: confirmation events that are
  candidates for new safe-by-design `tt` tools).
- **`tt text grepr` enhanced** — multi-extension scan (`.scala,.java` in one call) and friendly one-line
  errors (+ exit 2) on a bad/relative dir instead of a raw stack trace. Single-ext form unchanged.
- Install docs restructured for newcomers (clone step, `$PWD` context, verify); companion installs for
  scalex + Metals MCP in the plugin section.

## v0.4.0 — 2026-06-26
- **Metals MCP** adopted as the compiler-grade complement above scalex: explicit escalation ladder
  (`tt` → scalex → Metals) and a read-only-vs-effectful safety split. Install UX improvements.

## v0.3.0 — 2026-06-26
- **scalex integration** — `docs/tool-selection.md` (which tool for which question) + companion docs;
  scalex recommended as the symbol-aware Scala-navigation companion (integrated, not bundled).

## v0.2.0 — 2026-06-26
- **Claude Code plugin packaging** — repo doubles as its own marketplace; `bin/tt` + the `tt-toolbox`
  skill ship as a plugin. Human/agent contribution workflow.

## v0.1.0 — 2026-06-26
- Initial release: the `tt` toolbox (`text`, `files`, `newtool` + shared `lib`),
  `docs/foundations.md` (goals, stakeholders, glossary), `docs/confirmations-method.md`.
