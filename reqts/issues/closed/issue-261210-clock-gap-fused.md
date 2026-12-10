# Issue 261210-clock-gap-fused: fuse clock and silence into fixed-width 17:12:08(+09s), give the version chip a dim brand green

> status: closed 2026-12-10, fixed by `f5ed706` · labels: statusline, hspace, layout · summary: line 1's `14:23:07 silent·42s` costs
> 1 + 7..10 characters and changes width as it counts. Fuse the gap onto the clock as a fixed-width dim `(+09s)`,
> move the plugin version chip to directly after the brand (`genscalator v0.10.4`), and colour it a darker brand
> green instead of the gap's dim grey.

## Description

Measured against genscalator v0.10.4-7-g6281b6a (git checkout), Linux, 2026-12-10. Proposed by BR in session.

Three line-1 changes, one issue because they all touch the brand/clock lead:

1. **Fused, fixed-width gap.** `14:23:07 silent·42s` becomes `14:23:07(+42s)`: no space, two digits plus a unit
   letter always (`(+09s)`, `(+05m)`, `(+11h)`, `(+03d)`, capped `(+99d)`), so the chip is 6 characters and the
   rest of the line no longer shifts while it counts. The `+` reads as "time added since", i.e. elapsed silence,
   often the human's thinking time. The parentheses and the unit letter are load-bearing: bare `14:23:07+09`
   reads as an ISO-8601 zone offset.
2. **The word `silent` goes.** Its job (2026-07-17 rename from `idle`) was to name the measurement without
   naming a subject. `(+42s)` names no subject at all, so it finishes that lesson. The legend carries the meaning.
3. **Version chip after the brand, in brand green.** `genscalator v0.10.4 14:23:07(+42s)`: name and version
   read as one fact. Its colour moves from dim grey 245 (the same as the gap) to 38;5;29, a darker shade of the
   brand's bold 38;5;42, so it groups with the brand. Drift stays orange (`v0.9.2≠0.10.4`).

**Accepted cost (BR's call, asked and answered in session):** with the version in the lead, the clock no longer
sits in column 2 under lines 2-3 (their 11-character leads), and an orange drift chip shifts it further right.

## How to reproduce it

Look at line 1 for a minute: `silent·9s` → `silent·10s` → `silent·1m` changes width, and every segment to its
right moves.

## Acceptance sketch

* `formatGapFixed` returns exactly three characters for every input, with pure tests at each unit boundary,
  the cap, and a negative input.
* Line 1 renders `<clock>(+NNu)` with no space between the two, dim grey gap.
* The version chip sits directly after `genscalator` (one space), 38;5;29, orange on drift; it does not use the
  gap's 245 grey.
* `--help`, `docs/gs-status-legend.txt` and `docs/statusline-manual.md` describe the new forms.
* Native binary rebuilt so the status line runs the new code without the scala-cli fallback.

## Discussion

### Comment by bjornregnell at 2026-12-10 17:35

Done in `f5ed706`, all acceptance points met.

Verified:

* Full suite green, 44 suites with 0 failures (CliSuite 302/302), run outside the sandbox so the Bloop-spawning
  PayloadLayoutSuite ran too. Tests changed: `formatGapFixed` checked at every unit boundary, the 99d cap and a
  negative input, all exactly three characters; the gap fused onto the clock with no space; the version chip
  directly after the brand in 38;5;29 and never in the gap's 245.
* Live render with this session's transcript and the real `installed_plugins.json`:
  `genscalator v0.10.4 17:32:45(+13s)  o5.5  rot?↑145k·tot↑317k`.
* Native binary rebuilt with `deploy/buildnative.sc --root <repo>`: build 104 s, parity suite through the
  candidate 25 s with 0 failures, swapped. `tt` no longer reports a stale native binary.

Note for the next run of the build script from outside the repo: it needs `--root <abs>`; it refuses a
non-root cwd (exit 2) rather than guessing, which is the right behaviour.
