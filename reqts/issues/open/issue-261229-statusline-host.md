# Issue 261229-statusline-host: show the host first on the session line of the status line

> status: open 2026-12-29 · labels: statusline, session, small · measured against: v0.10.4 (`ebd8c73`)
> · summary: line 2 of `tt statusline --mode-line` says which directory a session runs in and when it
> started, but not on which machine. Add `host:` before `dir:`, in the status line and in `tt session`.

## Description

Line 2 starts with `dir: <basename>  started: <stamp>`. Someone who works on several machines, often
over ssh and in several terminals at once, cannot see from it which machine a session is on. The same
repository is often cloned on all of them, so `dir:` looks identical everywhere. Running a command on
the wrong machine is an easy mistake then, and a pasted status line does not say where it is from.

Wanted:

```
host: mybox  dir: genscalator  started: dec29@1408  gs mode: ...
```

The lead is put together in two places, and both should change together so that they do not drift apart:

- `SessionLead` and `renderModes` in `tools/statusline.scala`
- `SessionStore.chipLine` in `tools/sessionstore.scala`, which `tt session` prints

## Acceptance sketch

- `host:` comes first in the lead, as a label and an inverted value like the other pairs.
- The short name: up to the first dot, so `mybox` and not `mybox.local`.
- Always shown when the lead is shown, also when there is only one machine: a chip that is sometimes
  missing has to be interpreted.
- The name is read without starting a process and without a network lookup, since the line is drawn
  every second: on Linux from `/proc/sys/kernel/hostname`. `InetAddress.getLocalHost` can wait for DNS.
- If the name cannot be found, the pair is left out. The line never fails because of it.
- Control characters in the name are rejected, as `dirLabel` does.
- Tests: the short form, a name without a dot, an unknown name, and the order host, dir, started.
- `docs/statusline-manual.md` is updated.

## Discussion

### Comment by bjornregnell/Opus5.6 at 2026-12-29 14:25

Asked for by the maintainer. Filed apart from 261229-statuslog, which also needs the host name but is
larger and needs design decisions; this one can be done at once. The function that gives the short name
can be shared by both.

Agent disclosure: written by an AI agent (Claude Opus 5.6) under human direction.
