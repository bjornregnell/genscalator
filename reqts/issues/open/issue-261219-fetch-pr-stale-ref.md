# Issue 261219-fetch-pr-stale-ref: tt git fetch --pr trusts refs/pull/N/head, which GitHub can leave stale

> status: open 2026-12-19 · labels: git, forge, correctness · summary: `tt git fetch --pr N` fetches GitHub's `refs/pull/N/head`, which can lag the PR's real head for days, so a batch merge silently uses an old commit and the PR is left unmerged.

## Description

`tt git fetch --repo <dir> --pr N` fetches `refs/pull/N/head` from the remote. On GitHub that ref
is normally updated when the contributor pushes, but it can go stale. When it does, the fetch
succeeds without a warning and the merge that follows uses an OLD commit of the PR.

Specimen (2026-12-19, introprog batch merge of 27 PRs): PR #1089's head according to the API
(`gh pr view 1089 --json headRefOid`) was `f44bfece`, pushed 2026-12-17. `refs/pull/1089/head`,
both via `tt git fetch --pr 1089` and `git ls-remote origin refs/pull/1089/head`, still returned
the previous commit `237b688a`, two days later. A sandbox trial merge built on it passed every
gate, because the old commit was valid on its own; the missing commit was only noticed by
comparing every PR's API head SHA against the trial branch. Pushed as is, GitHub would have
left #1089 open and Hans's 12-17 fix out of master. Fetching the SHA directly from origin
(`git fetch origin f44bfece…`) worked, since GitHub serves fork objects through the parent.

## How to reproduce it

Hard to trigger on purpose: it needs GitHub to lag. To check for it at any time:
1. `gh pr view N --repo O/R --json headRefOid` gives the API head.
2. `git ls-remote https://github.com/O/R.git refs/pull/N/head` gives the ref's SHA.
3. If they differ, `tt git fetch --pr N` fetches the wrong commit and says nothing.

## Acceptance sketch

- After fetching `refs/pull/N/head`, `tt git fetch --pr N` asks the forge API for the PR's
  `head.sha` (same token machinery as `tt forge`, read-only) and compares.
- If they differ, it fetches `head.sha` directly from the remote, points the local `prN` branch
  at it, and prints one loud line: `pr N: refs/pull/N/head is stale (<old>), using API head <new>`.
- If that direct fetch fails, it exits non-zero and leaves no `prN` branch, never a silently old one.
- `--no-verify` skips the API check (offline use), and says so in its output.
- The line it prints on success always shows the SHA it fetched, so a log of a batch merge records
  exactly which commit of each PR went in.
- Optional: a `tt forge pr-heads <o>/<r>` that lists number + API head SHA for all open PRs,
  for checking a whole batch branch in one call.
- Tests: the compare/decide logic as a pure function over (refSha, apiSha) with a stub forge.

## Discussion

The PR-batch flow (`tt git fetch --pr`, `branch`, `merge`) is meant to be the guard-clean way to
trial-merge many PRs. A stale ref turns it into a silent correctness failure that no gate can
catch, because the stale commit is internally consistent. The check that found it, every PR's API
head SHA against the merged branch, is cheap and belongs in the tool, not in an agent's memory.
Related: issue 261219-git-conflicts-verb (same session, same batch).
