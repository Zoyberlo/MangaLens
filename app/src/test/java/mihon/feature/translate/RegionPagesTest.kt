package mihon.feature.translate

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.awt.Polygon
import java.awt.geom.Area
import java.awt.geom.PathIterator
import java.io.File
import kotlin.math.abs

/**
 * The text finder on the regression set's page images against the Python it was
 * measured with (`translation-pages/regions/`, outside git). Runs with
 * [RereadPagesTest], and like it needs the desktop ONNX Runtime.
 */
@EnabledIfSystemProperty(named = "translation.reread", matches = "true")
class RegionPagesTest {

    @Test
    fun `finds the lines where the Python finds them`() {
        val file = File(RegressionSet.pageFolder, "regions/regions-known.json")
        assumeTrue(file.exists(), "no regions in ${file.path}")
        val reader = RegionReader { File("src/main/assets/paddle_det.onnx").readBytes() }
        var alike = 0
        var total = 0
        var found = 0
        for ((name, stored) in Json.parseToJsonElement(file.readText()).jsonObject) {
            val expected = stored.jsonArray.map { entry ->
                val (corners, score) = entry as JsonArray
                TextRegion(corners.jsonArray.map { it.jsonPrimitive.float }, score.jsonPrimitive.float)
            }.let(TextRegions::withoutDoubles)
            val image = RegressionSet.read(RegressionSet.pageImage(name) ?: continue)
            val page = Pixels(
                image.getRGB(0, 0, image.width, image.height, null, 0, image.width),
                image.width,
                image.height,
            )
            if (RegionReader.stripWidth(page.width, page.height) != null) continue
            val started = System.nanoTime()
            val regions = reader.find(page)
            val took = (System.nanoTime() - started) / 1_000_000
            val missed = expected.filter { region -> regions.none { overlapOf(it, region) >= 0.8 } }
            alike += expected.size - missed.size
            total += expected.size
            found += regions.size
            println("$name ${page.width}x${page.height}: ${regions.size} regions in $took ms, ${missed.size} differ")
            for (region in missed) {
                println("    ${region.box} ${region.score}, best ${regions.maxOfOrNull { overlapOf(it, region) }}")
            }
        }
        println("Regions as in Python: $alike of $total; found $found")
        withClue("regions as in Python") { alike.toDouble() / total shouldBeGreaterThanOrEqual 0.95 }
    }

    /** The two regions' common area by the area of both together. */
    private fun overlapOf(a: TextRegion, b: TextRegion): Double {
        val common = areaOf(Area(a.outline()).apply { intersect(Area(b.outline())) })
        return common / (areaOf(Area(a.outline())) + areaOf(Area(b.outline())) - common)
    }

    private fun TextRegion.outline() = Polygon(
        IntArray(4) { (corners[2 * it] * 8).toInt() },
        IntArray(4) { (corners[2 * it + 1] * 8).toInt() },
        4,
    )

    private fun areaOf(area: Area): Double {
        var sum = 0.0
        val path = area.getPathIterator(null)
        val at = DoubleArray(6)
        var start = 0.0 to 0.0
        var last = start
        while (!path.isDone) {
            val next = when (path.currentSegment(at)) {
                PathIterator.SEG_MOVETO -> (at[0] to at[1]).also {
                    start = it
                    last = it
                }
                PathIterator.SEG_CLOSE -> start
                else -> at[0] to at[1]
            }
            sum += last.first * next.second - next.first * last.second
            last = next
            path.next()
        }
        return abs(sum) / 2
    }
}
