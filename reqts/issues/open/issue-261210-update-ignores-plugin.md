# Issue 261210-update-ignores-plugin: tt update says up to date while the installed plugin is months behind

> status: open 2026-12-10 · labels: update, plugin, versioning, gs-dwim · summary: `tt update` (and so `gs update`
> and the `gs warm` update check) compares only the genscalator git checkout it runs from with its remote. It never
> reads which plugin version Claude Code has installed, so on a box with an up-to-date checkout it reports "up to
> date" while the skills and gs commands Claude Code loads come from a plugin release five months old.

## Description

Measured against genscalator v0.10.4-4-g52fad3f (git checkout), Linux, 2026-12-10.

On the maintainer's box `gs update` printed:

```
genscalator: /home/bjornr/git/hub/bjornregnell/genscalator
  installed: v0.10.4-4-g52fad3f
  up to date with origin/main.
```

while `~/.claude/plugins/installed_plugins.json` records the plugin Claude Code actually loads as:

```json
"genscalator@bjornregnell": [
  { "scope": "user",    "version": "0.9.2", "gitCommitSha": "5addd5a7...",
    "installPath": ".../plugins/cache/bjornregnell/genscalator/0.9.2", "lastUpdated": "2026-07-27T15:50:28.979Z" },
  { "scope": "project", "version": "0.9.2", "projectPath": "<project 1>", ... },
  { "scope": "project", "version": "0.9.2", "projectPath": "<project 2>", ... } ]
```

and `.claude-plugin/marketplace.json` on `main` pins the plugin source to `v0.10.4`. So the gs-dwim skill, the
help text and every other skill in the session were 0.9.2, while `tt` itself ran 0.10.4. The gap only surfaced
because the agent happened to notice the cache path `genscalator/0.9.2` in a skill's base directory.

**Why it matters.**

1. **The check answers a different question than the one asked.** `gs update` is documented (gs-dwim skill) as
   "check whether the installed genscalator is behind". For a plugin user, "installed" means the plugin; for a
   checkout user who also has the plugin enabled, there are two installs, and `tt update` reports on the one that
   is least likely to be stale.
2. **Skills and tools drift apart silently.** A 0.9.2 skill steering a 0.10.4 toolbox can name verbs, flags and
   doc files that have since changed. Nothing on the box flags it.
3. **The data is present and cheap to read.** `installed_plugins.json` lists every install with `version`,
   `gitCommitSha`, `scope` and `projectPath`; `marketplace.json` names the current release. No tool reads either
   (`tt text grepr tools scala 'installed_plugins|plugins/cache'` finds nothing).
4. **The update steps it prints may be incomplete.** `tt update`'s ManualSteps say `/plugin marketplace update
   bjornregnell` plus `/reload-plugins`. Issue 045's field test found that the marketplace update does not update
   the installed plugin; a second verb, `claude plugin update genscalator@bjornregnell`, is needed. This needs
   re-checking against the current harness before the steps are changed.

Related: issue 045 (the plugin version string does not identify the tree; now pinned to tag and sha) is about what
a version *means*; this issue is about whether the update check *looks at* the plugin at all. Issue 003 extends
`tt update` for native builds.

## How to reproduce it

1. Keep a genscalator checkout up to date with `origin/main`.
2. Have the plugin installed from the marketplace at an older release (here 0.9.2) and do not update it.
3. Run `tt update` (or `gs update`): it reports "up to date with origin/main".
4. Read `~/.claude/plugins/installed_plugins.json`: the plugin entries name the older version.

## Acceptance sketch

* `tt update` reads `installed_plugins.json` (under `CLAUDE_CONFIG_DIR` if set; see issue 067) and reports each
  genscalator plugin install: scope, project path, version, commit, and whether it is behind the release pinned in
  `marketplace.json` (or the latest release tag).
* It says plainly when the checkout and the plugin differ, e.g. `tools: v0.10.4 (checkout) · skills: 0.9.2 (plugin,
  user scope) — behind v0.10.4`.
* `--brief` (the `gs warm` path) speaks when any plugin install is behind, in one line, under the same throttle.
* The printed update steps are re-verified against the current harness and include the plugin update verb if the
  marketplace update alone does not move the installed version.
* `gs update` in the gs-dwim skill and `docs/gs-help.txt` describe both carriers.

## Discussion

### Comment by bjornregnell at 2026-12-10 17:12

Correction to point 4 of the Description. On this box (Claude Code, 2026-12-10), `/plugin marketplace update
bjornregnell` followed by `/reload-plugins` DID move the installed plugin from 0.9.2 to 0.10.4, with no separate
`/plugin update`. So `tt update`'s printed steps were sufficient here; issue 045's two-verb finding came from the
`claude plugin` CLI on Windows in August and may reflect an older harness. Keep the re-verification in the
acceptance sketch, but this point is weaker than the Description states.

Partial relief: issue 261210-statusline-plugin-version (`a651486`) puts the plugin version on status line 1,
orange when it differs from the tools, so drift is now visible every turn even though `tt update` still does not
read the plugin record.
