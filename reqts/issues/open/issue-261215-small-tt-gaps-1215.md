# Issue 261215-small-tt-gaps-1215: small tt gaps: text match --limit, web get --grep, a Pages build status verb

> status: open 2026-12-15 · labels: tool-gap, low-priority · summary: three small missing flags/verbs met in one session; each has a workaround, none blocked work.

## Description

Met while moving course files to GitHub Pages and checking the deploys (2026-12-15):

1. **`tt text match <file> <regex>` has no `--limit N`.** Peeking at the first rows of a large
   generated file (a 977-row Scala table) printed a usage error. Workaround: the Read tool with a
   line limit. A `--limit` would match `tt git log --limit` and `tt forge … --limit`.
2. **`tt web get` has no `--grep <regex>`.** Checking which links a deployed 4 MB `main.js`
   contains needed: fetch in the background (output to a task file), then `tt text freq` on that
   file. Two calls and a large file each time. `--grep` (print only matching lines or a match
   count) would make it one bounded call. Related: issue 261215-web-get-out (save to a file).
3. **No verb for GitHub Pages build status.** After a push, the live file was still old; the
   question "is Pages still building this commit?" needed a raw `gh api …/pages/builds/latest
   --jq …`, which guardcheck flags as JSON through an interpreter. A read-only
   `tt forge pages <owner>/<repo>` (status, commit, updated) would answer it.

## How to reproduce it

1. `tt text match <file> '<regex>' --limit 8` → "unknown flag or misplaced argument '--limit'".
2. `tt web get <url> --grep '<regex>'` → "unknown/incomplete flag '--grep'".
3. `tt forge` usage lists no pages verb.

## Acceptance sketch

- `tt text match … --limit N` prints at most N matches and says how many more there were.
- `tt web get <url> --grep <regex> [--count]` streams the body and prints only matching lines
  (or the count), so a large body never lands in the context.
- `tt forge pages <owner>/<repo>` prints `status commit updated_at` of the latest Pages build.
- CliSuite tests for each.

## Discussion

Low priority: each has a workaround. Item 3 is the one that produced a guard note (interpreter
reach), which the toolbox's own rule says marks a missing verb.
