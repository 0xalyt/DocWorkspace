package com.docworkspace.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Width classes follow the Material guidance (600 / 840) without pulling in an
 * extra adaptive dependency: the app only needs to know how much room it has,
 * not which device it is running on.
 */
enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }

@Immutable
data class WindowLayout(
    val width: Dp,
    val height: Dp,
    val widthClass: WindowWidthClass,
) {
    val isCompact: Boolean get() = widthClass == WindowWidthClass.COMPACT
    val isExpanded: Boolean get() = widthClass == WindowWidthClass.EXPANDED

    /** Phone landscape: wide but short, so vertical chrome has to stay lean. */
    val isShort: Boolean get() = height < 480.dp

    /** A vertical rail replaces the bottom bar as soon as there is side room. */
    val showRail: Boolean get() = widthClass != WindowWidthClass.COMPACT

    /** True when a list and a detail pane fit side by side. */
    val supportsTwoPane: Boolean get() = width >= 1000.dp
}

private val LocalWindowLayout = staticCompositionLocalOf {
    WindowLayout(width = 360.dp, height = 720.dp, widthClass = WindowWidthClass.COMPACT)
}

object DocLayout {
    val current: WindowLayout @Composable @ReadOnlyComposable get() = LocalWindowLayout.current
}

/**
 * Measures the real window once, above the app shell, so every screen answers
 * the same question and rotation or a foldable resize recomposes in place.
 */
@Composable
fun ProvideWindowLayout(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val info = WindowLayout(
            width = maxWidth,
            height = maxHeight,
            widthClass = when {
                maxWidth < 600.dp -> WindowWidthClass.COMPACT
                maxWidth < 840.dp -> WindowWidthClass.MEDIUM
                else -> WindowWidthClass.EXPANDED
            },
        )
        CompositionLocalProvider(LocalWindowLayout provides info, content = content)
    }
}
