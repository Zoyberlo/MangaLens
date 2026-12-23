package mihon.feature.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RegionReaderTest {

    @Test
    fun `an image over twice as high as wide is a long strip`() {
        RegionReader.stripWidth(720, 5242) shouldBe 720
        RegionReader.stripWidth(1000, 2001) shouldBe 1000
        // Pages, a spread, and a strip cut into slices
        RegionReader.stripWidth(1000, 2000) shouldBe null
        RegionReader.stripWidth(1845, 2623) shouldBe null
        RegionReader.stripWidth(3688, 2623) shouldBe null
        RegionReader.stripWidth(800, 1280) shouldBe null
    }
}
