package com.docworkspace.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docworkspace.app.R
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.Tone

/** Press feedback: rows and cards sink slightly under the finger. */
fun Modifier.pressable(
    enabled: Boolean = true,
    label: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduce = DocMotionSettings.reduceMotion
    // Down is immediate; up settles on a spring. A tween in both directions
    // reads as a fade, which is why a tap can feel like nothing happened.
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduce) 0.972f else 1f,
        animationSpec = if (pressed) tween(90, easing = DocMotion.EASE) else DocMotion.PRESS_SPRING,
        label = "press",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interaction,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onClickLabel = label,
            onClick = onClick,
        )
}

@Composable
fun StatusPill(state: DocState, modifier: Modifier = Modifier) {
    val tone = DocumentStateResolver.tone(state)
    val palette = DocColors.palette()
    val fg = when (tone) {
        Tone.SUCCESS -> palette.success
        Tone.WARNING -> palette.warning
        Tone.DANGER -> palette.danger
        Tone.INFO -> palette.info
        Tone.MUTED -> palette.muted
    }
    val bg = when (tone) {
        Tone.SUCCESS -> palette.successSoft
        Tone.WARNING -> palette.warningSoft
        Tone.DANGER -> palette.dangerSoft
        Tone.INFO -> palette.infoSoft
        Tone.MUTED -> palette.subtle
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(DocRadii.pill))
            .background(bg)
            .padding(horizontal = DocSpacing.md, vertical = DocSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).clip(RoundedCornerShape(999.dp)).background(fg))
        Text(
            text = DocumentStateResolver.label(state),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
        )
    }
}

/** A sentence-sized status line used in headers and cards. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(DocSpacing.md)
            .clip(RoundedCornerShape(DocRadii.pill))
            .background(color),
    )
}

@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = DocSpacing.xxl,
                end = DocSpacing.md,
                top = DocSpacing.xl,
                bottom = DocSpacing.md,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall,
                color = DocColors.Foreground,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Small all-caps label that breaks a long screen into readable groups. */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = DocSpacing.sm, vertical = DocSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.9.sp),
            color = DocColors.Faint,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (action != null && onAction != null) {
            Text(
                action,
                style = MaterialTheme.typography.labelMedium,
                color = DocColors.Accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(DocRadii.sm))
                    .pressable(label = action, onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * The one card in the app. Grouping comes from the gap between cards and a
 * single hairline; shadow is reserved for genuinely floating layers, so a screen
 * of cards still reads as one calm surface. [glow] adds an off-screen radial
 * tint — enough colour to mark the card as the hero, never enough to be "a
 * gradient card".
 */
@Composable
fun CardSurface(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    onClick: (() -> Unit)? = null,
    elevated: Boolean = false,
    tint: Color? = null,
    glow: Color? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(DocRadii.xl)
    val dark = DocColors.palette().isDark
    Box(
        modifier
            .fillMaxWidth()
            .then(
                if (elevated) {
                    Modifier.shadow(
                        elevation = if (dark) DocElevation.float else DocElevation.card,
                        shape = shape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (dark) 0.42f else 0.05f),
                        spotColor = Color.Black.copy(alpha = if (dark) 0.48f else 0.08f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(tint ?: DocColors.Elevated)
            .then(
                if (glow == null) {
                    Modifier
                } else {
                    Modifier.drawBehind {
                        val centre = Offset(size.width * 0.98f, size.height * -0.16f)
                        val radius = size.width * 0.86f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    glow.copy(alpha = if (dark) 0.30f else 0.16f),
                                    Color.Transparent,
                                ),
                                center = centre,
                                radius = radius,
                            ),
                            radius = radius,
                            center = centre,
                        )
                    }
                },
            )
            .border(1.dp, if (dark) DocColors.Border.copy(alpha = 0.92f) else DocColors.Border, shape)
            .then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier)
            .padding(padding.dp),
    ) { content() }
}

/**
 * The ambient wash behind a screen's scrolling content: two off-canvas radial
 * tints, both far below text contrast. It replaces flat grey with depth and
 * costs no layout, no image and no extra node.
 */
@Composable
fun AmbientBackdrop(modifier: Modifier = Modifier) {
    val palette = DocColors.palette()
    val dark = palette.isDark
    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(
                            palette.accent.copy(alpha = if (dark) 0.20f else 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.02f),
                        radius = size.width * 0.95f,
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(
                            palette.amber.copy(alpha = if (dark) 0.10f else 0.07f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.04f, size.height * 0.34f),
                        radius = size.width * 0.82f,
                    ),
                )
            },
    )
}

/** One number in a glance strip. */
data class GlanceItem(
    val value: String,
    val label: String,
    val icon: DocIconKind,
    val tint: Color,
    val onClick: (() -> Unit)? = null,
)

/**
 * A row of three tappable figures between the hero card and the list. It answers
 * "what is the state of my workspace?" in one glance instead of making the user
 * open three screens to count things.
 */
@Composable
fun GlanceStrip(items: List<GlanceItem>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(DocRadii.lg)
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DocSpacing.md),
    ) {
        items.forEach { item ->
            Column(
                Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(DocColors.Elevated)
                    .border(1.dp, DocColors.Border, shape)
                    .then(
                        if (item.onClick != null) {
                            Modifier.pressable(label = item.label, onClick = item.onClick)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = DocSpacing.lg, vertical = DocSpacing.lg),
            ) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(DocRadii.sm))
                        .background(item.tint.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(item.icon, item.tint, size = 14.dp, strokeWidth = 1.9f)
                }
                Spacer(Modifier.height(9.dp))
                Text(
                    item.value,
                    style = MaterialTheme.typography.headlineSmall,
                    color = DocColors.Foreground,
                    maxLines = 1,
                )
                Text(
                    item.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The product lockup used above first-run screens: the mark, the name, and one
 * quiet line of context. It replaces a bare heading with something that reads
 * as an app rather than a form.
 */
@Composable
fun BrandLockup(
    modifier: Modifier = Modifier,
    subtitle: String = "Your PC, on this phone",
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(DocSizes.brandMark)
                .clip(RoundedCornerShape(DocRadii.sm))
                .background(DocColors.Elevated)
                .border(1.dp, DocColors.Border, RoundedCornerShape(DocRadii.sm)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_brand_mark),
                contentDescription = null,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.width(11.dp))
        Column {
            Text(
                "DocWorkspace",
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f))
            trailing()
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: DocIconKind? = null,
    onClick: () -> Unit,
) {
    val container by animateColorAsState(
        if (enabled) DocColors.Ink else DocColors.Subtle,
        tween(DocMotion.MEDIUM),
        label = "btn-bg",
    )
    val shape = RoundedCornerShape(DocRadii.pill)
    Row(
        modifier
            .heightIn(min = DocSizes.primaryButton)
            .then(
                if (enabled) {
                    Modifier.shadow(
                        elevation = 8.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = DocColors.Ink.copy(alpha = 0.18f),
                        spotColor = DocColors.Ink.copy(alpha = 0.28f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(container)
            // A 1-stop sheen: the top edge catches light, the fill stays honest.
            .then(
                if (enabled) {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                        ),
                    )
                } else {
                    Modifier
                },
            )
            .pressable(enabled = enabled, label = text, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            DocIcon(
                kind = icon,
                tint = if (enabled) DocColors.OnInk else DocColors.Faint,
                size = 17.dp,
                strokeWidth = 1.9f,
            )
            Spacer(Modifier.width(9.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) DocColors.OnInk else DocColors.Faint,
        )
    }
}

@Composable
fun QuietButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = TouchTarget),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) DocColors.Accent else DocColors.Faint,
        )
    }
}

/** Compact icon action used in headers. Always a 48dp target. */
@Composable
fun IconAction(
    icon: DocIconKind,
    label: String,
    enabled: Boolean = true,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(TouchTarget)
            .clip(RoundedCornerShape(DocRadii.md))
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .pressable(enabled = enabled, label = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        DocIcon(
            kind = icon,
            tint = tint ?: if (enabled) DocColors.Muted else DocColors.Faint,
            size = 20.dp,
        )
    }
}

@Composable
fun KeyValueRow(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Muted,
            modifier = Modifier.width(112.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = DocColors.Foreground,
            modifier = Modifier.weight(1f),
            fontFamily = if (mono) androidx.compose.ui.text.font.FontFamily.Monospace else null,
        )
    }
}

@Composable
fun Meter(fraction: Float, color: Color? = null) {
    val reduce = DocMotionSettings.reduceMotion
    val animated by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(if (reduce) 0 else DocMotion.SLOW),
        label = "meter",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .height(7.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(DocColors.Subtle),
    ) {
        if (animated > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(animated)
                    .height(7.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color ?: DocColors.Ink),
            )
        }
    }
}

@Composable
fun Banner(
    title: String,
    body: String,
    tone: Tone = Tone.INFO,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val palette = DocColors.palette()
    val fg = when (tone) {
        Tone.DANGER -> palette.danger
        Tone.WARNING -> palette.warning
        Tone.SUCCESS -> palette.success
        else -> palette.info
    }
    val bg = when (tone) {
        Tone.DANGER -> palette.dangerSoft
        Tone.WARNING -> palette.warningSoft
        Tone.SUCCESS -> palette.successSoft
        else -> palette.infoSoft
    }
    val glyph = when (tone) {
        Tone.DANGER, Tone.WARNING -> DocIconKind.Alert
        Tone.SUCCESS -> DocIconKind.Check
        else -> DocIconKind.Shield
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DocRadii.lg))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.22f), RoundedCornerShape(DocRadii.lg))
            .padding(
                start = DocSpacing.lg,
                end = DocSpacing.md,
                top = DocSpacing.lg,
                bottom = DocSpacing.lg,
            ),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(DocRadii.sm))
                .background(fg.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(glyph, fg, size = 15.dp, strokeWidth = 1.9f)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = fg)
            Spacer(Modifier.height(3.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = fg.copy(alpha = 0.92f),
            )
            if (detail != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = fg.copy(alpha = 0.75f),
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = fg,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(label = actionLabel, onClick = onAction)
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                )
            }
        }
        if (onDismiss != null) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(label = "Dismiss", onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(DocIconKind.Close, fg.copy(alpha = 0.7f), size = 14.dp, strokeWidth = 2f)
            }
        }
    }
}

/**
 * The one search field: elevated surface, leading glyph, 44dp minimum height
 * and an explicit clear action. Used by the file browser.
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(DocRadii.pill))
            .background(DocColors.Subtle)
            .border(1.dp, DocColors.Border, RoundedCornerShape(DocRadii.pill))
            .padding(start = DocSpacing.lg, end = DocSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DocIcon(DocIconKind.Search, DocColors.Faint, size = 16.dp)
        Spacer(Modifier.width(DocSpacing.md))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Faint,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = DocColors.Foreground,
                ),
                cursorBrush = SolidColor(DocColors.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            IconAction(
                icon = DocIconKind.Close,
                label = "Clear search",
                tint = DocColors.Faint,
                onClick = { onValueChange("") },
            )
        }
    }
}

@Composable
fun EmptyState(
    icon: DocIconKind,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = DocSpacing.section, vertical = DocSpacing.huge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DocSpacing.md),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(DocRadii.lg))
                .background(DocColors.Subtle),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(icon, DocColors.Faint, size = 24.dp, strokeWidth = 1.6f)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = DocColors.Foreground,
        )
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Muted,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(10.dp))
            PrimaryButton(actionLabel, onClick = onAction)
        }
    }
}

/**
 * Neutral placeholder block used by loading states. It breathes instead of
 * sitting still: a slow opacity cycle tells the eye "work in progress" without
 * a spinner competing with the header.
 */
@Composable
fun SkeletonBlock(height: Int = 12, widthFraction: Float = 1f, modifier: Modifier = Modifier) {
    val reduce = DocMotionSettings.reduceMotion
    val alpha = if (reduce) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "skeleton")
        val pulse by transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = DocMotion.EASE),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeleton-alpha",
        )
        pulse
    }
    Box(
        modifier
            .fillMaxWidth(widthFraction)
            .height(height.dp)
            .clip(RoundedCornerShape(DocRadii.xs))
            .background(DocColors.Subtle.copy(alpha = alpha)),
    )
}

/** Skeletons shaped like file rows, so loading does not reflow the page. */
@Composable
fun SkeletonRows(rows: Int = 4) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        repeat(rows) { index ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(DocRadii.sm))
                        .background(DocColors.Subtle),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    SkeletonBlock(height = 11, widthFraction = if (index % 3 == 1) 0.5f else 0.68f)
                    SkeletonBlock(height = 9, widthFraction = 0.28f)
                }
            }
        }
    }
}

@Composable
fun Chip(
    text: String,
    active: Boolean,
    icon: DocIconKind? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(DocRadii.pill))
            .background(if (active) DocColors.Ink else DocColors.Elevated)
            .border(
                1.dp,
                if (active) DocColors.Ink else DocColors.Border,
                RoundedCornerShape(DocRadii.pill),
            )
            .pressable(label = text, onClick = onClick)
            .padding(horizontal = DocSpacing.lg, vertical = DocSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            DocIcon(
                kind = icon,
                tint = if (active) DocColors.OnInk else DocColors.Muted,
                size = 14.dp,
            )
        }
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) DocColors.OnInk else DocColors.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Inline progress with a label; used for downloads and syncs. */
@Composable
fun ProgressLine(label: String, fraction: Float?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DocSpacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                modifier = Modifier.weight(1f),
            )
            if (fraction != null) {
                Text(
                    "${(fraction * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Muted,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    color = DocColors.Muted,
                    strokeWidth = 1.6.dp,
                )
            }
        }
        Meter(fraction ?: 0.35f, DocColors.Accent)
    }
}

@Composable
fun DividerLine(insetStart: Int = 0) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = insetStart.dp)
            .height(1.dp)
            .background(DocColors.Border),
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(DocRadii.xl),
        containerColor = DocColors.Elevated,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium, color = DocColors.Muted) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(
                    confirmLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (destructive) DocColors.Danger else DocColors.Accent,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = DocColors.Muted)
            }
        },
    )
}
