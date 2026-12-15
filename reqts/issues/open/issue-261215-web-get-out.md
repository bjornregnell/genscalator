# Issue 261215-web-get-out: tt web get cannot save a download to a file

> status: open 2026-12-15 · labels: tool-gap, web · summary: `tt web get` only prints the body, so downloading a binary file needs raw `curl -o`, which the guard flags.

## Description

`tt web get <url>` is the guard-clean way to fetch a URL, but it can only print the response
body to stdout (capped by `--max-bytes`). There is no way to save the body to a file. A shell
redirect (`> file`) is forbidden by the guard rules, so the only way to download a PDF or a zip
is a raw `curl -o <file> <url>`. The guard's PostToolUse note then flags every such call as a
raw fetch where a typed verb exists, but the typed verb cannot do the job.

Specimen (2026-12-15): moving course files to a new host needed 9 binary downloads (8 exam PDFs
and a map PDF). Each was a raw `curl -fsS -o`, followed by `file` to check that a PDF arrived and
not an HTML login page.

`tt forge file` already has `--out F` for one repo file, so the shape exists in the toolbox.

## How to reproduce it

1. Pick any public PDF URL.
2. `tt web get <url> --out /tmp/x.pdf`: there is no such flag (usage error).
3. `tt web get <url>` prints binary bytes to the terminal, truncated at the default cap.

## Acceptance sketch

- `tt web get <url> --out <file>` streams the body to `<file>` (no size cap unless
  `--max-bytes` is given), keeps the same safety rules (GET only, no credential headers,
  classified failures), and prints one line: status, content type, bytes written, path.
- It refuses to overwrite an existing file unless `--force` is given.
- A non-2xx status writes nothing and exits non-zero, so an error page never lands as `x.pdf`.
- Optional: `--expect pdf|zip` checks the magic bytes and fails if they do not match, which
  covers the "VPN login page saved as a PDF" case.
- CliSuite tests: write to a temp file, refuse to overwrite, non-2xx writes nothing.

## Discussion

The missing verb is exactly where the raw-interpreter/raw-binary reach happens (see the tripwire
in the guard-clean digest). Name follows the noun: it is still `web get`, only with a sink.
