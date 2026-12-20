# mihon/feature/devlog — the dev build's persistent log (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. How to read the log off a phone, and what lines to look
for: [`build-and-install.md`](../../../../../../../.agent/processes/build-and-install.md)
→ "Logs" and [`triage-bug.md`](../../../../../../../.agent/processes/triage-bug.md).

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `PersistentLog.kt` | `PersistentLog.install`, `files`, `totalBytes`, `sync`, `clear`, `directory`; private `DailyLogWriter`, `FileLogcatLogger`; `Redactor` | Installed from `App.kt` in debug builds only. Writes every `logcat { }` line at or above the app's threshold to `files/devlog/mangalens-<date>.log`, and the process's own Android log at WARN and up (a `logcat --pid` child) to `system-<date>.log`. On start, one `PreviousExit` line per way the last process ended. One background thread, every line flushed, a day's file capped at 64 MB, nothing deleted except by `clear`. `Redactor` masks API keys before a line is written. |
| `DevLogSettings.kt` | `devLogPreferences()` | The Settings → Advanced entries (share, clear), spread into `SettingsAdvancedScreen` by one call-out line; empty when the log is not installed. |

## Rules here

- **Debug builds only.** Release builds must not write this file; the switch is
  the `BuildConfig.DEBUG` check in `App.kt`.
- **Everything goes through `Redactor`.** The file is meant to be emailed; a new
  credential (a new cloud key, a key in a URL) needs a pattern there and a case
  in `app/src/test/java/mihon/feature/devlog/RedactorTest.kt`.
- **Never delete automatically.** Keeping a week of history is the point; only
  the user's Clear button empties it.
- Never block the caller: writes go to the writer's thread.
