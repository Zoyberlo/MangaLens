# mihon/feature/navigation — the fork's Navigation 3 routes (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. Since the 2026-12 merge of Mihon `main`, screens are
Navigation 3 `NavKey` routes (Voyager is gone).

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `ForkNavigation.kt` | `WhatsNewRoute`, `MigrateFromAppRoute`, `MigrateRestoreRoute(uri)`, `forkEntries()` | The fork's routes, and the entries for every fork screen: What's new, the two migrate-from-app screens, and Settings → Translation / → Text recognition (those two are their own `NavKey`s). |

## Rules here

- **A new fork screen is registered here**, never in upstream's `AppRoutes` /
  `appEntries()`. The only upstream line is the `forkEntries()` call at the end
  of `appEntries()` in `mihon/core/navigation/AppNavGraph.kt`; keep it one line.
- **Routes are `@Serializable`** and carry only plain values (a URI as a
  `String`), since the back stack is saved and restored.
- Navigate with `LocalNavigator.current` (`push`, `pop`), as the screens do.
- A new route's screen is part of the device checklist in
  [`verify.md`](../../../../../../../.agent/processes/verify.md) → "The fork's
  Navigation 3 screens": add it there.
