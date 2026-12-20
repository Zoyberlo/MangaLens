# mihon/feature/devlog — the persistent debug log (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. How to read the log off a phone, and what lines to look
for: [`build-and-install.md`](../../../../../../../.agent/processes/build-and-install.md)
→ "Logs" and [`triage-bug.md`](../../../../../../../.agent/processes/triage-bug.md).

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `PersistentLog.kt` | `PersistentLog.start`, `setEnabled`, `isRunning`, `files`, `totalBytes`, `sync`, `clear`, `directory`; private `DailyLogWriter`, `FileLogcatLogger`, `SystemLogCapture`; `Redactor` | Started from `App.kt` in every build; writes only while `DevLogPreferences.keepLog` is on, and `setEnabled` starts or stops it without a restart (off closes the writers and ends the `logcat` child; the files stay; on mid-session starts the child at that moment, `-T`, since without it the child replays the whole process log still buffered). Writes every `logcat { }` line at or above the app's threshold to `files/devlog/mangalens-<date>.log`, and the process's own Android log at WARN and up (a `logcat --pid` child) to `system-<date>.log`. On start, one `PreviousExit` line per way the last process ended. One background thread, every line flushed, a day's file capped at 64 MB, nothing deleted except by `clear`. `Redactor` masks API keys before a line is written. |
| `DevLogPreferences.kt` | `DevLogPreferences.keepLog`, `DevLogGraph` | The "Keep a debug log" switch: default `BuildConfig.DEBUG`, an app-state key so it never goes into a backup. |
| `DevLogSettings.kt` | `devLogPreferences()` | The Settings → Advanced entries, spread into `SettingsAdvancedScreen` by one call-out line: the switch always; share and clear while the log runs or any file is left. |

## Rules here

- **Opt-in in release, on by default in debug.** A release install writes
  nothing until its user turns "Keep a debug log" on; never make the release
  default `true`, and keep the key app-state so a backup cannot turn it on
  ([`decisions.md`](../../../../../../../.agent/context/decisions.md)).
- **Off stops writing, never deletes.** Share and Clear stay while files exist.
- **Everything goes through `Redactor`.** The file is meant to be emailed; a new
  credential (a new cloud key, a key in a URL) needs a pattern there and a case
  in `app/src/test/java/mihon/feature/devlog/RedactorTest.kt`.
- **Never delete automatically.** Keeping a week of history is the point; only
  the user's Clear button empties it.
- Never block the caller: writes go to the writer's thread.
