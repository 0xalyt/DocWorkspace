package com.docworkspace.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.docworkspace.app.core.AccessibilityScale
import com.docworkspace.app.R
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.Tone

/** Rename selection follows platform file-manager behaviour: the base name, not the extension. */
/** Display form of a file name: identical letters, but hyphens and
 * underscores gain an invisible break opportunity so a wrapping name breaks at
 * word boundaries instead of mid-word. Presentation only — never stored,
 * never sent to the PC. */
fun breakingName(name: String): String = name
    .replace("-", "-​")
    .replace("_", "_​")

internal fun renameSelectionEnd(name: String): Int {
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1) dot else name.length
}

/**
 * Text-entry sheets should open ready for typing. The requester retries across
 * the first sheet/dialog layout frames instead of relying on animation timing.
 */
@Composable
fun rememberTypingFocus(enabled: Boolean = true): FocusRequester {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        var focused = false
        repeat(4) {
            if (!focused) {
                focused = runCatching {
                    requester.requestFocus()
                    true
                }.getOrDefault(false)
                if (focused) keyboard?.show() else kotlinx.coroutines.delay(50)
            }
        }
    }
    return requester
}

/** Press feedback: rows and cards sink slightly under the finger. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressable(
    enabled: Boolean = true,
    label: String? = null,
    onLongClick: (() -> Unit)? = null,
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
        // Every interactive label must be physically reachable, not merely
        // visible. Material's minimum is 48dp in both dimensions; rows and
        // cards already exceed it, while small text actions inherit it here
        // instead of each screen remembering to pad them correctly.
        .minimumInteractiveComponentSize()
        .combinedClickable(
            interactionSource = interaction,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onClickLabel = label,
            onLongClick = onLongClick,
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
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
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

/**
 * Every screen opens the same way: an optional small caps line that says which
 * part of the product you are in, then the page name in the serif face, then one
 * quiet line of fact under it. The title is the only serif on the screen, so it
 * sets the hierarchy without a single divider or box.
 */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    eyebrow: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = DocSpacing.xl,
                end = DocSpacing.md,
                top = DocSpacing.md,
                bottom = DocSpacing.md,
            ),
    ) {
        val narrow = LocalConfiguration.current.screenWidthDp < 380
        if (narrow && trailing != null) {
            if (eyebrow != null) {
                Text(
                    text = eyebrow.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                trailing.invoke()
            }
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                if (leading != null) {
                    leading.invoke()
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (eyebrow != null) {
                        Text(
                            text = eyebrow.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                            color = DocColors.Faint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.displaySmall,
                        color = DocColors.Foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                trailing?.invoke()
            }
        }
        if (subtitle != null) {
            // Actions belong beside the title, but the state sentence belongs to
            // the whole screen. Keeping it in the leftover width used to orphan
            // one word ("PC") under four toolbar icons on narrow phones.
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
 * The one raised sheet in the app. It sits flat on the page — a hairline
 * separates groups, space makes the hierarchy, and shadow belongs only to
 * layers that float (menus, sheets). [glow] is accepted for call sites that
 * still pass it and is now ignored: colour never decorates a card.
 */
@Composable
fun CardSurface(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    onClick: (() -> Unit)? = null,
    elevated: Boolean = false,
    tint: Color? = null,
    glow: Color? = null,
    flat: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(if (flat) 0.dp else DocRadii.lg)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (flat) Color.Transparent else tint ?: DocColors.Elevated)
            .then(if (flat) Modifier else Modifier.border(1.dp, DocColors.Border, shape))
            .then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier)
            .padding(padding.dp),
    ) { content() }
}

/**
 * Flat paper behind scrolling content. The redesign removes the ambient
 * gradients: the page colour itself is the depth, and cards separate by
 * hairline. Kept as a no-op so screens that still compose it keep working.
 */
@Composable
fun AmbientBackdrop(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(DocColors.Background))
}

/** Scale compact chrome text down just enough to keep one-word captions whole. */
@Composable
fun TextUnit.withMaximumFontScale(maximumEffectiveScale: Float): TextUnit =
    this * AccessibilityScale.compensation(
        fontScale = LocalConfiguration.current.fontScale,
        maximumEffectiveScale = maximumEffectiveScale,
    )

/** One number in a glance strip. */
data class GlanceItem(
    val value: String,
    val label: String,
    val icon: DocIconKind,
    val tint: Color,
    val onClick: (() -> Unit)? = null,
)

/**
 * Three figures inside one panel, divided by hairlines. One panel reads as an
 * instrument; three separate boxes read as three equal demands for attention.
 * The number is set in the serif face at heading size, so the figure is the
 * thing you see and the label is the caption under it.
 */
@Composable
fun GlanceStrip(items: List<GlanceItem>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(DocRadii.lg)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DocColors.Elevated)
            .border(1.dp, DocColors.Border, shape)
            .padding(vertical = DocSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                Box(
                    Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(DocColors.Border),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .then(
                        if (item.onClick != null) {
                            Modifier.pressable(label = item.label, onClick = item.onClick)
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        horizontal = if (LocalConfiguration.current.fontScale >= 1.5f) 8.dp else DocSpacing.lg,
                    ),
            ) {
                Text(
                    item.value,
                    style = MaterialTheme.typography.headlineLarge,
                    color = DocColors.Foreground,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(RoundedCornerShape(DocRadii.pill))
                            .background(item.tint),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        item.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                        maxLines = if (LocalConfiguration.current.fontScale >= 1.5f) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
    // A full pill separates an action from the 16dp cards it sits on, so the
    // two shapes never read as the same object at a glance.
    val shape = RoundedCornerShape(DocRadii.pill)
    Row(
        modifier
            .heightIn(min = DocSizes.primaryButton)
            .clip(shape)
            .background(container)
            .pressable(enabled = enabled, label = text, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 13.dp),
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
    destructive: Boolean = false,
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
            color = if (!enabled) DocColors.Faint else if (destructive) DocColors.Danger else DocColors.Accent,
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
    container: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(TouchTarget)
            .clip(RoundedCornerShape(DocRadii.md))
            .then(
                if (container) Modifier.background(DocColors.Subtle.copy(alpha = 0.6f)) else Modifier,
            )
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
            .clip(RoundedCornerShape(DocRadii.md))
            .background(DocColors.Elevated)
            .border(1.dp, DocColors.BorderStrong, RoundedCornerShape(DocRadii.md))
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
            val keyboard = LocalSoftwareKeyboardController.current
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = DocColors.Foreground,
                ),
                cursorBrush = SolidColor(DocColors.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { keyboard?.hide() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder },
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
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(DocColors.Subtle),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    SkeletonBlock(height = 11, widthFraction = if (index % 3 == 1) 0.5f else 0.68f)
                    SkeletonBlock(height = 9, widthFraction = 0.28f)
                }
                // Browse rows normally end in two 48dp touch actions. Reserving
                // that space keeps the text measure from jumping sideways when
                // the real cloud and overflow controls arrive.
                repeat(2) {
                    Box(
                        Modifier.size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(DocRadii.pill))
                                .background(DocColors.Subtle),
                        )
                    }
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
            .padding(horizontal = DocSpacing.lg, vertical = 7.dp),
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

/** Quiet inverse-pill confirmation. It is live-region polite without taking focus. */
@Composable
fun TransientNoticeOverlay(controller: AppController, modifier: Modifier = Modifier) {
    var lastNotice by remember { mutableStateOf<TransientNotice?>(null) }
    controller.transientNotice?.let { lastNotice = it }
    val reduceMotion = DocMotionSettings.reduceMotion
    val enterDuration = if (reduceMotion) 0 else DocMotion.MEDIUM
    val exitDuration = if (reduceMotion) 0 else DocMotion.FAST
    AnimatedVisibility(
        visible = controller.transientNotice != null,
        enter = fadeIn(tween(enterDuration, easing = DocMotion.EASE)) +
            slideInVertically(tween(enterDuration, easing = DocMotion.EASE)) { it / 4 },
        exit = fadeOut(tween(exitDuration, easing = DocMotion.EASE)) +
            slideOutVertically(tween(exitDuration, easing = DocMotion.EASE)) { it / 4 },
        modifier = modifier,
    ) {
        val note = controller.transientNotice ?: lastNotice ?: return@AnimatedVisibility
        val dot = when (note.tone) {
            Tone.SUCCESS -> DocColors.Success
            Tone.WARNING -> DocColors.Warning
            Tone.DANGER -> DocColors.Danger
            Tone.INFO -> DocColors.Accent
            Tone.MUTED -> DocColors.Faint
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(DocRadii.pill))
                .background(DocColors.Ink)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = note.text
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(dot)
            Spacer(Modifier.width(7.dp))
            Text(
                note.text,
                style = MaterialTheme.typography.labelLarge,
                color = DocColors.OnInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
