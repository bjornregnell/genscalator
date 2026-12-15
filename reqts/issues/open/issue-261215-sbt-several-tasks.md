# Issue 261215-sbt-several-tasks: tt sbt --client passes several tasks as one command and sbt rejects it

> status: open 2026-12-15 · labels: tool-gap, sbt · summary: `tt sbt --dir D --client a b c` fails with an sbt parse error; the guard blocks `;` chains, so each task needs its own call.

## Description

`sbt --client` sends ONE command line to the running sbt server. When `tt sbt` is given several
tasks, they arrive as one command (`a b c`) and sbt fails to parse it. The usual sbt way to chain
tasks is `"a; b; c"`, but the guard trips on `;` anywhere in a command, even inside quotes. So
the only guard-clean way today is one `tt sbt` call per task, waiting for each to finish (they
cannot run in parallel on the same server).

Specimen (2026-12-15), in a LaTeX-plus-sbt build:

```
tt sbt --dir <repo> --client pdfCompendium1En pdfCompendium2En pdfSlidesEn
[error] Expected whitespace character
[error] Expected '/'
[error] pdfCompendium1En pdfCompendium2En pdfSlidesEn
[error]                  ^
```

The three tasks then needed three separate background calls, each started only after the
previous one's completion notice.

## How to reproduce it

1. In any sbt project with two tasks `a` and `b`: `tt sbt --dir <repo> --client a b`.
2. sbt reports a parse error, and neither task runs.

## Acceptance sketch

- `tt sbt --dir D --client --task a --task b --task c` (or a similar explicit form) runs the
  tasks in order against the same server, stops at the first failure, and prints one summary line
  per task with exit status and elapsed time.
- Input tasks with arguments stay possible, e.g. `--task "pdfSlides w01 w02"`, passed as one
  sbt command each.
- The plain positional form keeps its current meaning (one sbt command line), so existing calls
  do not change behaviour; the help text says so.
- CliSuite tests: argument building for one and several `--task`, stop-at-first-failure.

## Discussion

Alternative: let `tt sbt` join the `--task` values with `;` itself, so the guard never sees a `;`
in the command. That keeps one sbt round trip but makes failure reporting per task harder. Either
way the point is that the chain is built by the tool, not typed into the shell.
