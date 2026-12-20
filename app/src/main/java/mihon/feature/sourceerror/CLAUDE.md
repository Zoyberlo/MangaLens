# mihon/feature/sourceerror — source errors the user can act on (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. What the user does about a Cloudflare failure, and how
to read one in the log: [`triage-bug.md`](../../../../../../../.agent/processes/triage-bug.md)
→ section 4.

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `CloudflareFailure.kt` | `Throwable?.isCloudflareBypassFailure`, `CLOUDFLARE_BYPASS_EXCEPTION` | Pure: whether an error or any of its causes is the challenge upstream's `CloudflareInterceptor` could not pass, by the private exception's class name or by the localized `information_cloudflare_bypass_failure` message. Tests: `app/src/test/java/mihon/feature/sourceerror/CloudflareFailureTest.kt`, which loads the real class. |
| `SourceErrorSnackbar.kt` | `SourceErrorSnackbar.show`, `OpenWebViewOnRequest` | The manga screen's snackbar for a failed refresh: an "Open in WebView" action for a Cloudflare failure, plain text for anything else. `MangaViewModel.fetchAllFromSource` calls `show`; `ui/manga/MangaScreen.kt` calls `OpenWebViewOnRequest`, which opens the manga as the globe does. |

## Rules here

- **Never make upstream's `CloudflareBypassException` public** to match it by
  type: that is an edit in `core/common`. The name constant works because the
  app is built with `-dontobfuscate`; the test fails if upstream renames it.
- **No refresh on returning from WebView.** The user pulls to refresh, as
  upstream does after its own WebView button.
- `MangaViewModel` gets one property and one call; `MangaScreen` one line.
  Logic stays here.
