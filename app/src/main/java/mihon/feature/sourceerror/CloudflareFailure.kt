package mihon.feature.sourceerror

/**
 * Upstream's `CloudflareInterceptor` throws `IOException(<bypass message>)`
 * caused by this private class when its WebView could not pass a challenge on
 * its own. Matched by name because the class is private to `core/common`, and
 * names survive release builds (`-dontobfuscate` in `proguard-rules.pro`).
 * `CloudflareFailureTest` loads the real class, so a rename upstream fails it.
 */
internal const val CLOUDFLARE_BYPASS_EXCEPTION = "eu.kanade.tachiyomi.network.interceptor.CloudflareBypassException"

// Causes are walked no deeper than this, in case a chain loops
private const val MAX_CAUSES = 16

/**
 * Whether this error, or any of its causes, is a Cloudflare challenge the app
 * could not pass. [bypassMessage] is the app's `information_cloudflare_bypass_failure`
 * text, the message of the exception the interceptor throws: a second way to
 * recognize it, should a source wrap it in an exception of its own.
 */
fun Throwable?.isCloudflareBypassFailure(bypassMessage: String): Boolean =
    generateSequence(this) { it.cause }
        .take(MAX_CAUSES)
        .any { it.javaClass.name == CLOUDFLARE_BYPASS_EXCEPTION || it.message == bypassMessage }
