# Issue 261207-windows-nonascii-argv: the Windows native tt receives a non-ASCII argument mangled, so a Swedish pattern silently matches nothing

> status: open 2026-12-07 · labels: native, windows, encoding, silent-wrong · measured against: v0.10.4
> (`c1515cc`), the native-release run 47905521557 on `windows-latest` · summary: on the Windows x86_64
> release build, `tt text count <file> ö` on a file containing `Björn` printed `0`, and a tsv
> `--matches [åäöÅÄÖ]` counted 0 where 1 is right. A sibling test that READS and PRINTS `Björn` with
> an ASCII argument passed, so file decoding and output are fine; the non-ASCII ARGUMENT is what
> arrives wrong. The same tests passed on the v0.10.3 build (run 41342635111) with no change to the
> tool or its dependencies, so the runner environment changed under us.

## Description

The v0.10.4 release build proves each binary with the full suite run THROUGH that binary. On
`windows-latest` two tests failed with `expected 1, obtained 0`:

- `CliSuite` "text count reads UTF-8 (Swedish å/ä/ö not mangled)", argument `ö`;
- `CliSuite` "tsv count: ANDing --same-as with --matches is the introprog#960 predicate", argument
  `[åäöÅÄÖ]`.

`text match <file> B` on a file holding `Björn` passed and printed `Björn`, which rules out the
file-reading and stdout halves. What is left is argv decoding in the native executable on Windows
(the ANSI code page, not UTF-8, is the usual suspect). `diff e110b8f v0.10.4` over `tools/project.scala`
and `tools/test/testsupport.test.scala` is empty.

For a user this is the silent-wrong class: a Swedish search pattern returns "0 matches" with exit 0.
Issue 065 (the same `text count` test flaking once on Linux) may or may not share a cause.

## How to reproduce it

On Windows, with the native `tt.exe` from a v0.10.4 build: write `Björn` to a file, run
`tt text count <file> ö`. Observed in CI: `0`. Expected: `1`.

## Acceptance sketch

- Establish what argv the native exe receives for `ö` (print the code points).
- Fix it in the dispatcher, for example by reading the UTF-16 command line on Windows, so every verb
  benefits.
- Un-skip `CliSuite` "a non-ASCII ARGUMENT reaches the tool intact" on Windows; it is the test for this.

## Discussion

### Comment by bjornregnell at 2026-12-07

To get the v0.10.4 release out, the two tests now pass the pattern as an ASCII regex escape
(`ö`), which keeps their stated purpose (UTF-8 FILE reading) on every platform, and a new test
covers the non-ASCII argument itself, skipped on Windows with this issue's ID as the reason. The
shipped Windows binary has this bug; the release notes should say so.

Agent disclosure: diagnosed and drafted by an AI agent (Claude Opus 5.5) on my go.
