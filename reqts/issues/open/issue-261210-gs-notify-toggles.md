# Issue 261210-gs-notify-toggles: gs notify: one place to see and toggle notifications

> status: open 2026-12-10 · labels: gs-dwim, notifications, settings, docs · summary: desktop notifications come
> from scattered places (a hand-added `Notification` hook, the compact bing-bing sentinel, Claude Code's own
> terminal notice), and no `gs` command shows or toggles them all. Add a `gs notify` group that lists every
> source, says which file and key each one lives in, and turns each on or off.

## Description

Measured against genscalator v0.10.4 (plugin cache 0.9.2), Linux, 2026-12-10.

A user annoyed by "Claude Code is idle" popups asked `gs turn off gnome notifications on idle`. No `gs` command
covered it, and the source had to be found by grepping `~/.claude`: a hand-added user-level hook in
`~/.claude/settings.json`,

```json
"Notification": [ { "matcher": "",
  "hooks": [ { "type": "command",
    "command": "notify-send -u critical 'Claude Code' 'is idle' && canberra-gtk-play -i complete" } ] } ]
```

An empty matcher fires on every Notification event, including `idle_prompt` (about 60 s of waiting for input)
and `permission_prompt`. The fix was to set the matcher to `permission_prompt`, which keeps the alert when the
agent is blocked on an approval and drops the idle one.

The same session then turned off the compact bing-bing with `gs compact notify off`. That command exists, but
the user did not remember it, and nothing in `gs help` groups it with the other notification sources. Turning
it off deleted `~/.claude/compact-notify.enabled`, a 377-byte file, without anyone reading what was in it.

So today:

* **Sources are scattered:** the `Notification` hook (user settings, often hand-added), the compact
  bing-bing (sentinel file plus Pre/PostCompact hooks to `compact-wake.sh`), and Claude Code's built-in
  terminal notification.
* **Defaults are not documented in one place.** On a fresh install the plugin ships no notification hooks, so
  there is no idle popup, and the compact bing-bing is off. A user cannot tell from `gs help` which of their
  notifications came from genscalator and which they added themselves.
* **Scope is not stated.** A change in `~/.claude/settings.json` holds across every session and project; a
  change in a project's `.claude/settings*.json` does not. The help should say which file each toggle edits.

## How to reproduce it

1. Add the `Notification` hook above to `~/.claude/settings.json` and leave a session idle for a minute: a
   critical desktop popup appears.
2. Ask `gs help`, or a DWIM phrasing such as `gs turn off idle notifications`: no command matches, and nothing
   points at the hook.

## Acceptance sketch

* `gs notify` (bare): lists every notification source, whether it is on, and the file and key behind it
  (user or project settings, the sentinel path), plus the fresh-install default for each.
* `gs notify idle on|off` and `gs notify permission on|off`: edit the `Notification` hook's matcher
  (`idle_prompt`, `permission_prompt`). A settings edit, so it is shown and human-gated, like
  `gs status line on|off`, and the reply says the scope (user-level holds across sessions) and that `/hooks`
  or a new session reloads it.
* `gs notify compact on|off`: today's `gs compact notify`, kept as a synonym.
* `off` for the compact sentinel shows or preserves the file's contents before removing it, or the sentinel
  becomes an empty marker file so removing it loses nothing.
* `docs/gs-help.txt`, the gs-dwim skill and its synonym crib list the group, with DWIM phrasings such as
  "turn off idle notifications", "stop the popups", "notify me when you need permission".

## Discussion
