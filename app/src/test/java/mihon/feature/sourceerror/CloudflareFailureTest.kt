package mihon.feature.sourceerror

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.io.IOException

/**
 * The manga screen offers WebView only for a Cloudflare check the app could
 * not pass; any other error must keep the plain snackbar.
 */
@Execution(ExecutionMode.CONCURRENT)
class CloudflareFailureTest {

    private val bypassMessage = "Failed to bypass Cloudflare"

    // The real private class from core/common, so a rename upstream fails here
    private fun bypassException(): Throwable = Class.forName(CLOUDFLARE_BYPASS_EXCEPTION)
        .getDeclaredConstructor()
        .apply { isAccessible = true }
        .newInstance() as Throwable

    @Test
    fun `the interceptor's own failure is recognized`() {
        bypassException().isCloudflareBypassFailure(bypassMessage) shouldBe true
        IOException(bypassMessage, bypassException()).isCloudflareBypassFailure(bypassMessage) shouldBe true
    }

    @Test
    fun `a failure nested in causes is recognized`() {
        val wrapped = RuntimeException("source error", IllegalStateException("parse", bypassException()))
        wrapped.isCloudflareBypassFailure(bypassMessage) shouldBe true
    }

    @Test
    fun `the message alone is enough, in case a source rethrows it`() {
        RuntimeException("wrapper", IOException(bypassMessage)).isCloudflareBypassFailure(bypassMessage) shouldBe true
    }

    @Test
    fun `an unrelated IOException is not`() {
        IOException("timeout").isCloudflareBypassFailure(bypassMessage) shouldBe false
        IOException("HTTP error 403", IOException("closed")).isCloudflareBypassFailure(bypassMessage) shouldBe false
    }

    @Test
    fun `null is not`() {
        (null as Throwable?).isCloudflareBypassFailure(bypassMessage) shouldBe false
    }

    @Test
    fun `a cause chain that loops ends`() {
        val first = IOException("first")
        val second = IOException("second", first)
        first.initCause(second)
        first.isCloudflareBypassFailure(bypassMessage) shouldBe false
    }
}
