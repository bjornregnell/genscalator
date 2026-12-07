# Issue 261207-tt-rm-trash: tt rm, a bounded and recoverable delete for untracked and ignored paths

> status: open 2026-12-07 · labels: tt, guard, verbs, security · summary: `tt git rm` deletes tracked files only,
> so deleting an untracked or gitignored path (a stale scratch clone under `tmp/`, a misnamed draft) still takes a
> raw `rm` or `gio trash` the guard cannot check. Add a typed `tt rm` that moves to the trash by default.

## Description

On 2026-12-07 a stale, clean introprog clone under the work repo's gitignored `tmp/` had to go. `tt` has no
verb for that: `tt git rm` takes only tracked, non-directory paths. The agent used a raw `gio trash <dir>`, which
is recoverable but untyped, so the guard could not check its scope. The same gap has come up before: renaming
files (write new, delete old), and removing gitignored `.bak` backups.

Proposal:

- `tt rm <path> [--repo <dir>]`: remove ONE path per call. No globs, no variadic list.
- **Recoverable by default**: move the path to the desktop trash (freedesktop trash spec, the same place
  `gio trash` uses), never `unlink`. A directory is allowed only through the trash route.
- **Git-aware**: a tracked file goes through `git rm` semantics (staged deletion, as `tt git rm` does today); the
  tool prints the path's standing, `tracked`, `untracked` or `ignored`, so nobody has to infer it from
  `git status` silence (which cannot tell tracked-clean from ignored).
- **Path scope**: resolve the canonical path; refuse `..` escapes, paths outside the repo, `.git/`, and the repo
  root itself.
- **Refuse a dirty git clone**: if the target is a directory holding a git work tree with uncommitted changes or
  unpushed commits, refuse and report them. That is exactly the check done by hand before deleting the clone
  above.
- `tt move <src> <dst>`: the sibling, refusing to clobber an existing `dst`; `git mv` semantics for tracked files.

### Permission lane

Delete stays destructive even when bounded, so the default lane is `ask`. A later setting could list
routine-delete places (`tmp/`, scratch dirs) where `tt rm` runs without a prompt; outside them it stays `ask`.
That is a policy call for the maintainer, not part of the first cut.

### Out of scope

- Permanent deletion (emptying the trash).
- Recursive deletion outside the trash route.

## How to reproduce it

Try to delete an untracked directory under a repo's `tmp/` with only `tt`: `tt git rm` refuses it and there is
no other verb.

## Acceptance sketch

- Deleting the stale clone above needs zero raw shell calls, and the clone can be restored from the trash.
- Tests in a temporary repo for each refusal: `..` escape, `.git/`, repo root, dirty clone, clone with unpushed
  commits, `move` onto an existing file; and the standing report for tracked, untracked and ignored paths.
