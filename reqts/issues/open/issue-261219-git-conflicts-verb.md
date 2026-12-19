# Issue 261219-git-conflicts-verb: tt git conflicts: list merge-conflict hunks without a guard-tripping marker regex

> status: open 2026-12-19 · labels: tool-gap, git, guard · summary: after a merge there is no typed way to list conflicted files and hunks, so agents search for `<<<<<<<` markers by regex, and those patterns trip the guard: a literal `<<` is denied as a heredoc even inside single quotes, and an unquoted `^[<=>]{7}` is flagged as a redirect.

## Description

Trial-merging a batch of PRs (the introprog PR review flow, `tt git fetch --pr` + `tt git merge`)
leaves conflicts to inspect and resolve. `tt git` has no verb that lists them. The natural reach is
a marker search such as `tt text match <file> ^[<=>]{7}` or a literal `^<<<<<<<` pattern.
Probed with `tt guardcheck` on 2026-12-19:
- `'^<<<<<<<'` (single-quoted literal): HIGH heredoc, the PreToolUse hook DENIES the call. The
  guard is not quote-aware for `<<`.
- `^[<=>]{7}` (unquoted): MED output redirect plus a NOTE about the naked metachars, so a
  confirmation stall.
- `'^[<=>]{7}'` or `"^[<=>]{7}"` (quoted class): clean.
So only one of the three spellings is safe, and which one has to be recalled at the instant of action. The documented workaround is
hex escapes (`'^[\x3C=\x3E]{7}'`), but it has to be recalled at the instant of action, and a
sub-agent's brief rarely carries it.

Specimen (2026-12-19): a sandbox sub-agent trial-merging 26 introprog PRs produced 6 HIGH heredoc
and 2 MED redirect findings, all from conflict-marker searches in `autotranslate/Overrides.scala`
and `override-orphans-baseline.txt`. A sibling read-only review agent in the same session produced
none. Counted afterwards with `tt text freq` on the sub-agent transcript.

## How to reproduce it

1. In a throwaway clone, merge two branches that both append to the end of one file.
2. Ask the guard about `tt text match f.scala` with the single-quoted pattern `'^<<<<<<<'`: HIGH
   heredoc (the hook even denies the `tt guardcheck cmd` call that carries it). With the unquoted
   pattern `^[<=>]{7}`: MED redirect.
3. `tt git --help`: no verb lists the conflicted files or hunks.

## Acceptance sketch

- `tt git conflicts --repo <dir>`: lists the unmerged paths (as `git diff --name-only
  --diff-filter=U` would), and for each one, every conflict hunk with its line range and the
  number of lines on the ours / base / theirs side.
- `--path <relpath>`: only that file. `--show`: print each hunk's ours and theirs text, labelled
  and capped (`--max-lines N`), so resolving needs no marker regex at all.
- It is read-only. It exits 0 when there are no conflicts (and says so), and 1 when there are some,
  so scripts can branch on it.
- It also catches markers left in a file that is already staged or committed (a keep-both
  resolution that missed one hunk). Possible flag: `--scan` checks the working tree for leftover
  marker lines in tracked files.
- CliSuite tests: a two-branch append conflict, a clean merge (exit 0), and a leftover marker
  after `git add`.

## Discussion

This is the "missing verb" pattern (guard-clean digest tripwire): no typed shape, so an agent
reaches for a raw-looking regex the guard cannot tell apart from shell syntax. It fits next to the
2026-12-07 `tt git fetch --pr`, `branch` and `merge` verbs, which made the PR-batch flow
guard-clean up to the first conflict. A small, separate guard fix would also help: the guard
could treat `<<` inside a single-quoted argument as inert, the way it already does for a quoted
`>`, `|`, `[ ]` and `( )`.
