package com.docworkspace.app.core

/**
 * Compact navigation chrome cannot multiply its width when system text grows.
 * This factor lets a small caption keep growing, but caps the effective scale
 * where a larger caption would otherwise clip or break one-word labels.
 */
object AccessibilityScale {
    fun compensation(fontScale: Float, maximumEffectiveScale: Float): Float {
        if (fontScale <= 0f || maximumEffectiveScale <= 0f) return 1f
        if (fontScale <= maximumEffectiveScale) return 1f
        return maximumEffectiveScale / fontScale
    }
}
