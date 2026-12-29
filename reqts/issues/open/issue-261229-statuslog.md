# Issue 261229-statuslog: tt statuslog and tt usage: keep the facts that the status line throws away

> status: open 2026-12-29 · labels: statusline, tool-gap, usage-limits, multi-profile, privacy ·
> measured against: v0.10.4 (`ebd8c73`)
> · summary: the 5-hour and weekly limits, context fill, rot and box health are shown once a second and
> then lost, so neither an agent nor a human can ask what they are or how they got there. Add an opt-in
> writer, `tt statuslog`, that sits before `tt statusline` in the pipe, and a reader, `tt usage`.

## Description

Claude Code gives the usage limits (`rate_limits`) only to the status line command, on stdin. `tt
statusline` shows them and forgets them. Two things follow:

- **An agent cannot see the limits.** Before it starts something large, such as a batch of sessions, it has
  to ask the human to read the number off the screen. That happened on 2026-12-29 and is the origin of
  this issue. `tt limit` only holds what a human has typed in.
- **Nobody can look back.** What used up the 5-hour window? How did context fill and rot develop before a
  session went wrong? Was the box in poor health when the tests failed? The facts were on the screen,
  but are gone. The studies of context rot would get such data for free.

## Decided by the maintainer (2026-12-29)

- **Writing and reading are separate tools.** `tt statusline` keeps its contract to write nothing.
- **Opt-in.** Nothing is logged unless the user has wired it in.
- **The account is stored as a short hash**, never as a name or e-mail address.
- **The host is stored**, since one person may use several machines.
- **The number of days to keep is configurable.**

## Sketch: the writer

```
"command": "tt statuslog | tt statusline --mode-line --box-line"
```

- `tt statuslog` reads the JSON on stdin, writes a line when there is reason to, and passes the input on
  unchanged. Being in the pipe is the opt-in; there is no other setting to keep in step.
- **It never harms the status line.** The input is passed on first, and also if the store cannot be written,
  the disk is full or the JSON is odd.
- **When:** at most one line per minute and session, and only when something has changed noticeably, such as a
  whole percentage point. Load and temperature change all the time, and are not a reason by themselves.
  A line at least every ten minutes while the session is open, so that "nothing changed" can be told from
  "nothing ran".
- **What:** time (UTC, ISO 8601), host, account hash and label, session id, model, context fill, rot and total
  tokens, 5-hour and weekly percentage, each with its reset *as a point in time*, cost, and box health with
  memory, load, temperature and disk.
- **Where:** JSON Lines, one file per day and host, such as `gs-statuslog/2026-12-29-mybox.jsonl` in the config
  home. Files from several machines can then be put in one folder without conflicts. Collecting them is not
  a task for genscalator.
- **Size:** about 250 bytes per line, so at most about 150 kB for ten hours of one session. Files older than
  `--keep-days N` (default 30) are deleted, when the first line of a new day is written.

## Sketch: the reader

- `tt usage now`: the latest value of each limit per account, **with its age**, since an old number looks
  like a fresh one otherwise. Exit code 1 if there is none that is fresh enough, so that a script can tell.
- `tt usage log --since 5h`: how it has developed, one line per change. `--session`, `--account`, `--host` filter.
- `tt usage label <hash> <label>`: give an account a label of your own, such as `work`.
- The percentages belong to the account, so the latest line from any host is the one that holds. Context, rot
  and box health belong to the session and the host.

## Account and profile

- The hash is made from `oauthAccount.accountUuid` in Claude Code's own config file. This is the first time
  that genscalator reads account data. The rest of that record (name, e-mail, organization) is not touched.
  Issue 069 asks if genscalator may read account metadata at all; for this purpose the answer is yes.
- The profile name that issue 069 derives from `CLAUDE_CONFIG_DIR` is not enough here: after a login with
  another account in the same config home the profile is the same, but the limits are others.
- Issue 067 (`CLAUDE_CONFIG_DIR` is ignored) should be fixed first or at the same time. Otherwise the log of
  one account ends up in the config home of another.

## Open questions

1. Rot is computed inside `tt statusline`, from the transcript. That computation has to be shared, not copied.
   May the writer do it once a minute only, to keep the cost down?
2. Two processes a second instead of one. With the native binary each takes some milliseconds, but with the
   plugin launcher it is a JVM start each (issue 068). Refuse, or warn, when it is not native?
3. Several sessions on one host write to the same file. Is one append per line enough, or one file per session?
4. Where is "last written" kept, so that the limit of one line per minute holds between processes?
5. Does `tt usage` also show what `tt limit` holds, marked as declared?

## Acceptance sketch

- With `statuslog` in the pipe, `tt statusline` prints exactly what it prints without it, also for empty, broken
  and very large input, and when the store is read-only.
- Tests with a fixed time: no second line within a minute, a line when a percentage changes, a line after ten
  minutes without change, and old files deleted but not those of other hosts.
- No name, e-mail address or organization in any line, tested with a made-up account record.
- `tt usage now` says how old the value is, and does not present a window that has been reset since as current.
- `docs/statusline-manual.md` says what is stored, where, for how long, and how to turn it off and delete it.

## Discussion

### Comment by bjornregnell/Opus5.6 at 2026-12-29 14:25

From a discussion with the maintainer, who suggested the log, the account and host in it, and the split into a
writer and a reader. The sections "Sketch" are the agent's suggestions, and nothing is tried yet. The field
names in `oauthAccount` were read from a live config file on Claude Code 2.1.358, without the values.

Agent disclosure: written by an AI agent (Claude Opus 5.6) under human direction.
