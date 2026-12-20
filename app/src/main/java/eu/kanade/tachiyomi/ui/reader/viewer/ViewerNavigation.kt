package eu.kanade.tachiyomi.ui.reader.viewer

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Tap zones of a viewer. [isReversed] is set for right to left books, where the right side of the
 * screen goes back.
 */
abstract class ViewerNavigation(
    val invertMode: ReaderPreferences.TappingInvertMode,
    val isReversed: Boolean,
) {

    enum class Action { MENU, FORWARD, BACKWARD }

    sealed class NavigationRegion(val nameRes: StringResource, val color: Color) {
        data object MENU : NavigationRegion(MR.strings.action_menu, Color(0xCC95818D))
        data object PREV : NavigationRegion(MR.strings.nav_zone_prev, Color(0xCCFF7733))
        data object NEXT : NavigationRegion(MR.strings.nav_zone_next, Color(0xCC84E296))
        data object LEFT : NavigationRegion(MR.strings.nav_zone_left, Color(0xCC7D1128))
        data object RIGHT : NavigationRegion(MR.strings.nav_zone_right, Color(0xCCA6CFD5))
    }

    data class Region(
        val rect: Rect,
        val type: NavigationRegion,
    ) {
        fun invert(invertMode: ReaderPreferences.TappingInvertMode): Region {
            val horizontal = invertMode.shouldInvertHorizontal
            val vertical = invertMode.shouldInvertVertical
            if (!horizontal && !vertical) return this
            return copy(
                rect = Rect(
                    left = if (horizontal) 1f - rect.right else rect.left,
                    top = if (vertical) 1f - rect.bottom else rect.top,
                    right = if (horizontal) 1f - rect.left else rect.right,
                    bottom = if (vertical) 1f - rect.top else rect.bottom,
                ),
            )
        }
    }

    protected abstract val regionList: List<Region>

    private val readerPreferences: ReaderPreferences by lazy { Injekt.get<Context>().appGraph.readerPreferences }

    /**
     * Returns regions with the user's per-axis tap-zone sizes applied
     * (regions scale about the screen center: below 100% they shrink toward
     * the edges, enlarging the menu area) and inversion applied.
     */
    fun getRegions(): List<Region> {
        val widthFactor = 100f / readerPreferences.navigationTapZoneWidth.get().coerceIn(30, 150)
        val heightFactor = 100f / readerPreferences.navigationTapZoneHeight.get().coerceIn(30, 150)
        return regionList
            .map { region -> region.copy(rect = region.rect.scaleAboutCenter(widthFactor, heightFactor)) }
            .map { it.invert(invertMode) }
    }

    private fun Rect.scaleAboutCenter(widthFactor: Float, heightFactor: Float): Rect {
        // Edges already at the screen border stay pinned to it
        fun map(v: Float, factor: Float) =
            if (v <= 0f || v >= 1f) v else (0.5f + (v - 0.5f) * factor).coerceIn(0f, 1f)
        return Rect(map(left, widthFactor), map(top, heightFactor), map(right, widthFactor), map(bottom, heightFactor))
    }

    fun getAction(pos: Offset): Action {
        val region = getRegions().find { pos in it.rect } ?: return Action.MENU
        return actionOf(region.type)
    }

    fun actionOf(region: NavigationRegion): Action = when (region) {
        NavigationRegion.MENU -> Action.MENU
        NavigationRegion.NEXT -> Action.FORWARD
        NavigationRegion.PREV -> Action.BACKWARD
        NavigationRegion.RIGHT -> if (isReversed) Action.BACKWARD else Action.FORWARD
        NavigationRegion.LEFT -> if (isReversed) Action.FORWARD else Action.BACKWARD
    }

    override fun equals(other: Any?): Boolean =
        other is ViewerNavigation &&
            other.javaClass == javaClass &&
            other.invertMode == invertMode &&
            other.isReversed == isReversed

    override fun hashCode(): Int = (31 * javaClass.hashCode() + invertMode.hashCode()) * 31 + isReversed.hashCode()
}
