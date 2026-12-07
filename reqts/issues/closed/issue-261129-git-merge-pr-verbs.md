# Issue 261129-git-merge-pr-verbs: tt git merge, fetch --pr and branch verbs for PR batch-merging in a sandbox

> status: closed 2026-12-07, fixed by `80ea0b9` · labels: tt-git, guard, verbs · summary: merging contributor PRs from a throwaway
> sandbox clone takes raw `git -C` calls for fetch-PR-heads, branch, merge, abort and push-to-another-name. Add
> bounded verbs so the flow stays in the typed lane. Measured against genscalator v0.10.3.

## Description

On 2026-11-29, 20 contributor PRs were merged into introprog from a throwaway sandbox clone. `tt git` has no
verbs for that flow, so the agent made about 25 raw `git -C <sandbox> ...` calls. The guard cannot check those,
so each one was either a prompt or a reach past the typed toolbox (the "missing verb causes invisible
interpreter reach" pattern). Two follow-up pushes the same day needed one more raw call each.

The raw calls fell into five shapes:

1. `git fetch origin master pull/N/head:prN ...` (fetch PR heads into local branches)
2. `git switch -c easy-batch origin/master` (start a batch branch)
3. `git merge --no-ff -m "Merge PR N from user/branch" prN` (one per PR)
4. `git merge --abort` (once, after a merge driver was set too late)
5. `git push origin easy-batch:master` (land the batch; `tt git push` only pushes to the upstream of the same
   name)

Proposal:

- `tt git fetch --repo <dir> --pr N [--pr N]...`: fetch `pull/N/head` into a local branch `prN` for each N.
  GitHub ref shape for now; GitLab's `merge-requests/N/head` can follow the same flag. Refuses to overwrite an
  existing `prN` that is not an ancestor of the fetched head, unless `--force-pr`.
- `tt git branch --repo <dir> --new <name> --from <ref>`: create and switch to a new branch. Refuses if the
  working tree is dirty or the name exists.
- `tt git merge --repo <dir> --ref <ref> --message-file <path>`: always `--no-ff`, so every merge is one
  revertable commit. Refuses on a dirty tree. On conflict it reports the conflicted paths and leaves the tree
  as it is, so the agent can resolve or abort. Never `-X ours/theirs`, never squash.
- `tt git merge --repo <dir> --abort`: run `git merge --abort` only when a merge is in progress, else refuse.
- `tt git push --repo <dir> --refspec <src:dst>`: push a local branch to a differently named remote branch.
  Fast-forward only, never `--force`.

### The "merge is off by design" line

`tt git --help` lists merge among the verbs kept off because they can destroy work. That holds for an
unrestricted `git merge`. The shape above cannot:

- It refuses a dirty tree, so no uncommitted work is ever at stake.
- `--no-ff` always gives a single merge commit that `git revert -m 1` undoes.
- A conflicted merge stops before committing, and `--abort` restores the pre-merge state exactly.

The help text would then say "unbounded merge is off; the bounded merge is on", as it already does for `rm`.

### Out of scope

- Conflict resolution itself (a union merge driver via `.git/info/attributes` was enough for append-only Scala
  Maps; maybe a later `--union <path>` flag).
- Merging on the forge side: `tt forge pr-merge` already does that, but a batch that needs local verification
  (compile gate, duplicate keys) must be merged locally first.

## How to reproduce it

Merge two or more PRs locally in a clone with only `tt git`: there is no verb to fetch a PR head, create the
batch branch, merge, or push the branch to `master` under another name.

## Acceptance sketch

- Replaying the 2026-11-29 introprog batch (14 + 6 PRs) needs zero raw `git -C` calls.
- Tests in a temporary repo for each refusal: dirty tree, existing branch, abort with no merge in progress, and
  a non-fast-forward push.

## Discussion

### Comment by bjornregnell at 2026-11-29 17:03

First filed on the GitHub tracker as #31 by mistake, instead of in-repo as the issue process says; moved here
and the forge copy removed. Within the same second of filing, #31 got a bot comment that paraphrased the issue
and linked a Windows "patch" zip from an unrelated account (malware lure; reported to GitHub, comment deleted).
One more reason to keep the tracker an inbox and the issues in the repo.
