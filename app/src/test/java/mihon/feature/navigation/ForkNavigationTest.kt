package mihon.feature.navigation

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.serialization.serializerOrNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Navigation 3 writes the open screens down by their serializers whenever the app is left or the phone is turned: one
 * without a serializer opens as it should, and takes the app down then.
 */
class ForkNavigationTest {

    /** The screens [forkEntries] registers, by their names in the source: a new one is here by itself. */
    private val screens: List<Class<*>> by lazy {
        val source = File("src/main/java/mihon/feature/navigation/ForkNavigation.kt").readText()
        val imports = Regex("""^import ([\w.]+)$""", RegexOption.MULTILINE).findAll(source).map { it.groupValues[1] }
            .associateBy { it.substringAfterLast('.') }
        Regex("""\bentry<(\w+)>""").findAll(source).map { it.groupValues[1] }
            .map { name -> Class.forName(imports[name] ?: "mihon.feature.navigation.$name") }
            .toList()
    }

    @Test
    fun `every screen of the fork can be saved with the back stack`() {
        screens.map { it.simpleName } shouldContain "SettingsTranslationScreen"
        for (screen in screens) {
            withClue(screen.simpleName) { serializerOrNull(screen).shouldNotBeNull() }
        }
    }
}
