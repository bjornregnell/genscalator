# Issue 261210-statusline-plugin-version: show the loaded plugin version in status row 1, flag drift from the tools

> status: closed 2026-12-10, fixed by `a651486` · labels: statusline, plugin, versioning · summary: line 1 of `tt statusline` names
> nothing about which genscalator is loaded. Add a chip with the plugin version Claude Code has installed for the
> session, read from `installed_plugins.json`, dim when it matches the tools' `VERSION.txt` and orange
> `v<plugin>≠<tools>` when the skills and the toolbox have drifted.

## Description

Measured against genscalator v0.10.4-5-g0bf5e95 (git checkout), Linux, 2026-12-10.

On the maintainer's box the plugin Claude Code loaded (skills, gs commands, help text) was 0.9.2 from July,
while `tt` ran from a 0.10.4 checkout. Nothing on screen showed it; it was found by chance from a skill's base
directory path. `tt update` does not catch it either (issue 261210-update-ignores-plugin).

The status line is the one surface the human sees on every turn, and line 1 is for what a mechanism MEASURES.
Claude Code records each plugin install in `~/.claude/plugins/installed_plugins.json` (`scope`, `version`,
`projectPath` for project-scope installs), so the version is measured, not declared, and cheap to read.

Design:

* **Which install:** the project- or local-scope entry whose `projectPath` is the longest prefix of the session's
  `workspace.current_dir` (falling back to `cwd`), else the user-scope entry. Any marketplace
  (`genscalator@<anything>`).
* **Where:** its own segment after the fused clock and `silent`, so the clock keeps column 2 (the 11-char lead
  alignment across lines 1-3) and `silent` stays glued to the clock.
* **Drift:** compare with the tools' `VERSION.txt`, located like `Lib.rootDir` (GENSCALATOR_HOME, checkout,
  `~/.genscalator`), `v` prefix ignored. Equal or unknown: dim `v0.10.4`. Different: orange `v0.9.2≠0.10.4`.
* **Config dir:** honour `CLAUDE_CONFIG_DIR` (issue 067).
* **Never breaks the prompt:** missing or malformed file, no genscalator entry: no chip.

## How to reproduce it

1. Install the plugin from the marketplace at an older release; keep a checkout at a newer one.
2. Look at the status line: nothing names either version.

## Acceptance sketch

* Line 1 shows `v<plugin>` after the clock/silent segment when a genscalator plugin install applies to the session.
* Orange `v<plugin>≠<tools>` when the plugin and the tools' `VERSION.txt` differ.
* Project-scope selection by longest `projectPath` prefix (a path prefix, not a substring), else user scope.
* `--plugins-file` and `--tools-version` make it testable without the real files; pure tests for selection and the
  chip, a CLI test for the rendered line.
* The `tt statusline --help` segment list and `docs/gs-status-legend.txt` describe the chip.

## Discussion

### Comment by bjornregnell at 2026-12-10 17:12

Done in `a651486`, all acceptance points met.

Verified:

* Test suite green: CliSuite 302/302, including three new tests (pure `PluginVersion.select` with longest-prefix
  and prefix-not-substring cases, pure `PluginVersion.chip`, and a CLI test of the rendered line with
  `--plugins-file` / `--tools-version`). Every other suite green; PayloadLayoutSuite's two tests failed only
  inside a sandbox that cannot spawn Bloop and passed 11/11 when rerun outside it.
* Live against the real `installed_plugins.json` (plugin 0.10.4 after a marketplace update, checkout 0.10.4):
  `genscalator 17:10:53  v0.10.4  o5.5` (dim). With `--tools-version 0.11.0`: `v0.10.4≠0.11.0` (orange).

Not done here: the native binary is stale after this edit, so `tt statusline` runs through the scala-cli
fallback until `scala-cli run deploy/buildnative.sc` is run. Issue 261210-update-ignores-plugin stays open:
the chip shows drift, but `tt update` still does not read the plugin record.
