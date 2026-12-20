# mihon/feature/extensionswap — replacing extensions no repo can update (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. An installed extension signed with a key none of the
user's repos uses (it came from a repo they no longer have, or from the app
they migrated from) can never update, because Android installs an update only
over the same key. This feature finds such extensions and swaps each for the
same package from a repo that can update it. Related background: extension
trust after a migration, in
[`deferred-work.md`](../../../../../../../.agent/context/deferred-work.md) →
"Extension trust after migration".

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `ExtensionReplacement.kt` | `ExtensionReplacement`, `findReplacements` | Pure pairing: each loaded extension no configured repo can update, with a listing that can replace it: same package, a repo key the installed copy is not signed with, and every source id the library reads from. Covered by `ExtensionReplacementTest`. |
| `ExtensionReplacer.kt` | `candidates`, `replace`, `progress`; `ExtensionSwapGraph`, `Context.extensionReplacer` | Does the swap: checks the new APK is reachable, uninstalls the old package, installs the new one, reports progress and failures. Reached through its Metro graph interface. |
| `ExtensionReplacementBanner.kt` | `LazyListScope.extensionReplacementItem()` | The banner and confirm dialog at the top of Browse → Extensions; shown only when something can be replaced. `ExtensionsScreen` calls it in one line. |

## Rules here

- **Never swap if a library source would be lost.** Library entries hold a
  source id, not the extension; a replacement must offer every source id the
  library uses, which `findReplacements` checks. Keep that check and its test.
- **Check before you remove.** Between uninstall and install the sources are
  missing; the new APK is verified reachable first so a failed download does not
  leave the library unreadable.
- Signing trust is upstream's (`TrustExtension`); this feature does not grant
  trust, it only installs from repos the user already has.
- Tests: `.\gradlew.bat :app:testDebugUnitTest --tests "mihon.feature.extensionswap.*"`.
