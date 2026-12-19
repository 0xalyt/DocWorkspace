package com.docworkspace.app.ui

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.R
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.Tone

/**
 * The open editor is navigation state, not a transient composition detail. It is
 * saved so a process death can return to the same document; the durable journal
 * and the caret preference restore the rest.
 */
private val EditTargetSaver = listSaver<EditTarget?, String>(
    save = { target ->
        target?.let {
            listOf(it.fileId, it.name, it.rootId, it.relPath, it.editable.toString(), it.capability)
        } ?: emptyList()
    },
    restore = { values ->
        if (values.size < 6) {
            null
        } else {
            EditTarget(
                fileId = values[0],
                name = values[1],
                rootId = values[2],
                relPath = values[3],
                editable = values[4].toBoolean(),
                capability = values[5],
            )
        }
    },
)

@Composable
fun DocWorkspaceApp(controller: AppController) {
    val appContext = LocalContext.current.applicationContext
    DisposableEffect(appContext) {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        var initialAvailability = true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Registration immediately reports the network that already
                // existed. Startup probes that itself; only later transitions
                // are reconnection events.
                if (initialAvailability) {
                    initialAvailability = false
                } else {
                    controller.onNetworkChanged()
                }
            }
            override fun onLost(network: Network) = controller.onNetworkChanged()
        }
        manager?.registerDefaultNetworkCallback(callback)
        onDispose {
            if (manager != null) {
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
        }
    }

    var restoredTarget by rememberSaveable(stateSaver = EditTargetSaver) {
        mutableStateOf<EditTarget?>(null)
    }
    // Deliberately not saved: after process death the saved target must be
    // restored. A configuration change keeps the live controller.editing value.
    var restoreAttempted by remember { mutableStateOf(false) }
    LaunchedEffect(controller.editing) {
        if (controller.editing != null) {
            restoredTarget = controller.editing
        } else if (restoreAttempted) {
            restoredTarget = null
        }
    }
    LaunchedEffect(controller.host, restoredTarget) {
        if (!restoreAttempted && controller.host != null) {
            restoreAttempted = true
            if (controller.editing == null) {
                restoredTarget?.let { controller.openEditor(it) }
            }
        }
    }

    DocTheme {
        ProvideWindowLayout {
            Surface(Modifier.fillMaxSize(), color = DocColors.Background) {
                val editing = controller.editing
                val viewing = controller.viewing
                when {
                    !controller.hostLoaded && !controller.introDone -> OnboardingOpening()
                    !controller.hostLoaded -> WorkspaceOpening()
                    controller.host == null || controller.pairingRecovery ->
                        OnboardingScreen(controller, pairingRecovery = controller.pairingRecovery)
                    viewing != null -> ViewerScreen(controller, viewing)
                    editing != null -> EditorScreen(controller, editing)
                    else -> MainShell(controller)
                }
            }
        }

        ShareInboxSheet(controller)

        val blockedShare = controller.blockedShareRetry
        if (blockedShare != null) {
            AlertDialog(
                onDismissRequest = { controller.dismissBlockedShareRetry() },
                shape = RoundedCornerShape(DocRadii.xl),
                containerColor = DocColors.Elevated,
                title = { Text("That share was already handled", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        "Android delivered the same file share again. DocWorkspace did not duplicate it. Receive it again only if you intentionally want another copy.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Muted,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { controller.receiveBlockedShareAnyway() }) {
                        Text("Receive again", style = MaterialTheme.typography.labelLarge, color = DocColors.Accent)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { controller.dismissBlockedShareRetry() }) {
                        Text("Not now", style = MaterialTheme.typography.labelLarge, color = DocColors.Muted)
                    }
                },
            )
        }

        val notice = controller.notice
        if (notice != null) {
            val accent = when (notice.tone) {
                Tone.DANGER -> DocColors.Danger
                Tone.WARNING -> DocColors.Warning
                Tone.SUCCESS -> DocColors.Success
                else -> DocColors.Accent
            }
            AlertDialog(
                onDismissRequest = { controller.dismissNotice() },
                shape = RoundedCornerShape(DocRadii.xl),
                containerColor = DocColors.Elevated,
                title = { Text(notice.title, style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        notice.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Muted,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val action = notice.action
                        controller.dismissNotice()
                        action?.invoke()
                    }) {
                        Text(
                            notice.actionLabel ?: "OK",
                            style = MaterialTheme.typography.labelLarge,
                            color = accent,
                        )
                    }
                },
                dismissButton = if (notice.actionLabel == null) {
                    null
                } else {
                    {
                        TextButton(onClick = { controller.dismissNotice() }) {
                            Text(
                                "Later",
                                style = MaterialTheme.typography.labelLarge,
                                color = DocColors.Muted,
                            )
                        }
                    }
                },
            )
        }
    }
}


@Composable
private fun OnboardingOpening() {
    // Before the first durable host lookup finishes, a new phone must not flash
    // the workspace shell or bottom navigation. Reserve the quieter first-run
    // shape instead; paired phones still use the workspace-shaped opening above.
    Column(
        Modifier
            .fillMaxSize()
            .background(DocColors.Background)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        SkeletonBlock(height = 28, widthFraction = 0.38f)
        Spacer(Modifier.height(22.dp))
        SkeletonBlock(height = 42, widthFraction = 0.86f)
        Spacer(Modifier.height(8.dp))
        SkeletonBlock(height = 42, widthFraction = 0.58f)
        Spacer(Modifier.height(14.dp))
        SkeletonBlock(height = 14, widthFraction = 0.92f)
        Spacer(Modifier.height(7.dp))
        SkeletonBlock(height = 14, widthFraction = 0.72f)
        Spacer(Modifier.height(22.dp))
        SkeletonBlock(height = 126, widthFraction = 0.96f)
        Spacer(Modifier.height(22.dp))
        SkeletonBlock(height = 12, widthFraction = 0.72f)
        Spacer(Modifier.height(10.dp))
        SkeletonBlock(height = 12, widthFraction = 0.82f)
        Spacer(Modifier.height(10.dp))
        SkeletonBlock(height = 12, widthFraction = 0.78f)
        Spacer(Modifier.height(26.dp))
        SkeletonBlock(height = 50)
    }
}

@Composable
private fun WorkspaceOpening() {
    // This is not a splash screen: it is the shell measured before data arrives,
    // so the first real screen lands in the same place instead of replacing a
    // brand-centric interstitial with a jump.
    val layout = DocLayout.current
    if (layout.showRail) {
        Row(
            Modifier
                .fillMaxSize()
                .background(DocColors.Background)
                .safeDrawingPadding(),
        ) {
            OpeningRailSkeleton()
            OpeningHomeSkeleton(Modifier.weight(1f))
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .background(DocColors.Background)
                .safeDrawingPadding(),
        ) {
            OpeningHomeSkeleton(Modifier.weight(1f))
            OpeningTabSkeleton()
        }
    }
}

@Composable
private fun OpeningHomeSkeleton(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 880.dp)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            SkeletonBlock(height = 24, widthFraction = 0.34f)
            Spacer(Modifier.height(10.dp))
            SkeletonBlock(height = 12, widthFraction = 0.52f)
            Spacer(Modifier.height(24.dp))
            SkeletonBlock(height = 74, widthFraction = 0.96f)
            Spacer(Modifier.height(14.dp))
            SkeletonRows(rows = 4)
        }
    }
}

@Composable
private fun OpeningTabSkeleton() {
    Column(Modifier.fillMaxWidth().background(DocColors.Background)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(DocColors.Border))
        Row(
            Modifier
                .fillMaxWidth()
                .background(DocColors.Elevated)
                .padding(horizontal = 5.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(Tab.values().count { it.visible }) {
                Column(
                    Modifier.weight(1f).padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(DocRadii.sm))
                            .background(DocColors.Subtle),
                    )
                    Spacer(Modifier.height(5.dp))
                    Box(
                        Modifier
                            .width(34.dp)
                            .height(7.dp)
                            .clip(RoundedCornerShape(DocRadii.xs))
                            .background(DocColors.Subtle),
                    )
                }
            }
        }
    }
}

@Composable
private fun OpeningRailSkeleton() {
    Column(
        Modifier
            .width(DocSizes.rail)
            .fillMaxHeight()
            .background(DocColors.Elevated)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(27.dp)
                .clip(RoundedCornerShape(DocRadii.sm))
                .background(DocColors.Subtle),
        )
        Spacer(Modifier.height(20.dp))
        repeat(Tab.values().count { it.visible }) {
            Box(
                Modifier
                    .padding(vertical = 5.dp)
                    .size(34.dp)
                    .clip(RoundedCornerShape(DocRadii.sm))
                    .background(DocColors.Subtle),
            )
        }
    }
}

/**
 * One shell, two arrangements. Phones keep the thumb-reachable bottom bar; from
 * 600dp the same five destinations move to a left rail, and the working column
 * stops growing past a readable measure instead of stretching cards edge to edge.
 */
@Composable
private fun MainShell(controller: AppController) {
    val layout = DocLayout.current
    val density = LocalDensity.current
    val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
    BindDocHaptics()

    if (layout.showRail) {
        Row(
            Modifier
                .fillMaxSize()
                .background(DocColors.Background)
                .safeDrawingPadding(),
        ) {
            NavigationRail(controller)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                IncomingShareStrip(controller)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ShellContent(controller)
                }
            }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .background(DocColors.Background)
                .safeDrawingPadding(),
        ) {
            IncomingShareStrip(controller)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ShellContent(controller)
            }
            // Phone navigation is not useful while the keyboard is open: it
            // costs a full row of search/editor content exactly when vertical
            // space is scarcest. It returns unchanged when the keyboard closes.
            if (!keyboardVisible) TabBar(controller)
        }
    }
}

@Composable
private fun ShellContent(controller: AppController) {
    val reduceMotion = DocMotionSettings.reduceMotion
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = controller.tab,
            transitionSpec = {
                if (reduceMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    // Tabs sit in a fixed order, so the movement carries direction:
                    // moving right slides in from the right. A plain cross-fade gave
                    // no sense of which way you went.
                    val step = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(DocMotion.PAGE, easing = DocMotion.EASE)) { width ->
                        step * width / 14
                    } + fadeIn(tween(DocMotion.MEDIUM, easing = DocMotion.EASE)))
                        .togetherWith(
                            slideOutHorizontally(tween(DocMotion.MEDIUM, easing = DocMotion.EASE)) { width ->
                                -step * width / 14
                            } + fadeOut(tween(DocMotion.FAST, easing = DocMotion.EASE)),
                        )
                }
            },
            label = "tab",
        ) { tab ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(
                    Modifier
                        .widthIn(max = if (tab == Tab.BROWSE) 1180.dp else 880.dp)
                        .fillMaxSize(),
                ) {
                    when (tab) {
                        Tab.HOME -> HomeScreen(controller)
                        Tab.BROWSE -> BrowseScreen(controller, controller.repo)
                        Tab.OFFLINE -> OfflineScreen(controller)
                        Tab.CONFLICTS -> ConflictsScreen(controller)
                        Tab.STORAGE -> StorageScreen(controller)
                        Tab.SETTINGS -> SettingsScreen(controller)
                    }
                }
            }
        }
        TransientNoticeOverlay(
            controller = controller,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
        )
    }
}

private fun tabAccessibilityLabel(tab: Tab, badge: Int): String {
    if (badge <= 0) return tab.label
    return when (tab) {
        Tab.OFFLINE -> "${tab.label}, $badge not yet confirmed"
        Tab.CONFLICTS -> "${tab.label}, $badge to review"
        else -> "${tab.label}, $badge"
    }
}

@Composable
private fun NavigationRail(controller: AppController) {
    Row {
        Column(
            Modifier
                .width(DocSizes.rail)
                .fillMaxHeight()
                .background(DocColors.Elevated)
                .padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_brand_mark),
                contentDescription = "DocWorkspace",
                modifier = Modifier.size(27.dp),
            )
            Spacer(Modifier.height(20.dp))

            Tab.values().filter { it.visible }.forEach { tab ->
                RailTabItem(
                    tab = tab,
                    active = controller.tab == tab ||
                        (tab == Tab.SETTINGS && controller.tab == Tab.STORAGE),
                    badge = when (tab) {
                        Tab.OFFLINE -> controller.pendingCount
                        Tab.CONFLICTS -> controller.conflictCount
                        else -> 0
                    },
                    // A tab change is a selection, so it earns the lightest tick
                    // in the vocabulary — and only when it actually moves.
                    onClick = {
                        if (controller.tab != tab) DocHaptics.tick()
                        controller.selectTab(tab)
                    },
                )
            }

            Spacer(Modifier.weight(1f))
            RailStatus(controller)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(DocColors.Border))
    }
}

@Composable
private fun compactCaptionStyle(fontWeight: FontWeight? = null) =
    MaterialTheme.typography.labelSmall.copy(
        fontWeight = fontWeight ?: MaterialTheme.typography.labelSmall.fontWeight,
        // One-word navigation captions cannot wrap meaningfully in compact
        // chrome. They still grow at large text, but are capped before clipping.
        fontSize = MaterialTheme.typography.labelSmall.fontSize.withMaximumFontScale(1.45f),
    )

@Composable
private fun RailTabItem(tab: Tab, active: Boolean, badge: Int, onClick: () -> Unit) {
    val tint by animateColorAsState(
        if (active) DocColors.Ink else DocColors.Faint,
        tween(DocMotion.MEDIUM, easing = DocMotion.EASE),
        label = "rail-tint",
    )
    val label = tabAccessibilityLabel(tab, badge)
    Column(
        modifier = Modifier
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(DocRadii.md))
            .background(if (active) DocColors.AccentSoft else DocColors.Elevated)
            .semantics {
                contentDescription = label
                role = Role.Tab
                selected = active
            }
            .pressable(label = label, onClick = onClick)
            .padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            DocIcon(kind = tab.navigationIcon(badge), tint = tint, size = 21.dp)
            if (badge > 0) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (tab == Tab.CONFLICTS) DocColors.Danger else DocColors.Ink)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text(
                        if (badge > 9) "9+" else "$badge",
                        style = compactCaptionStyle(),
                        color = DocColors.OnInk,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            tab.label,
            style = compactCaptionStyle(),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RailStatus(controller: AppController) {
    val (dot, label) = when (controller.connection) {
        Connection.ONLINE -> DocColors.Success to when (controller.activeRouteKind) {
            HostAddress.RouteKind.LOCAL_NETWORK -> "LAN"
            HostAddress.RouteKind.PRIVATE_OVERLAY -> "Private"
            HostAddress.RouteKind.CUSTOM_ROUTE -> "Custom"
            HostAddress.RouteKind.RELAY -> "Relay"
            null -> "Live"
        }
        Connection.CHECKING -> DocColors.Faint to "Checking"
        Connection.OFFLINE -> DocColors.Warning to "Away"
        Connection.ACCESS_REFUSED -> DocColors.Danger to "Refused"
        Connection.CERTIFICATE_REFUSED -> DocColors.Danger to "Cert"
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconAction(
            icon = DocIconKind.Sync,
            label = "Sync now",
            enabled = !controller.syncing && controller.host != null,
            onClick = { controller.syncNow(force = true, manual = true) },
        )
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(dot)
            Spacer(Modifier.width(5.dp))
            Text(
                label,
                style = compactCaptionStyle(),
                color = DocColors.Faint,
                maxLines = 1,
            )
        }
    }
}

/**
 * A docked bar on the page colour, separated by one hairline. The active tab
 * is a quiet tinted pill; nothing floats, and the content above keeps its
 * full height.
 */
@Composable
private fun TabBar(controller: AppController) {
    Column(Modifier.fillMaxWidth().background(DocColors.Background)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(DocColors.Border),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .background(DocColors.Elevated)
                .padding(horizontal = 5.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.values().filter { it.visible }.forEach { tab ->
                TabItem(
                    tab = tab,
                    active = controller.tab == tab ||
                        (tab == Tab.SETTINGS && controller.tab == Tab.STORAGE),
                    badge = when (tab) {
                        Tab.OFFLINE -> controller.pendingCount
                        Tab.CONFLICTS -> controller.conflictCount
                        else -> 0
                    },
                    onClick = {
                        if (controller.tab != tab) DocHaptics.tick()
                        controller.selectTab(tab)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TabItem(
    tab: Tab,
    active: Boolean,
    badge: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint by animateColorAsState(
        if (active) DocColors.Ink else DocColors.Faint,
        tween(DocMotion.MEDIUM, easing = DocMotion.EASE),
        label = "tab-tint",
    )
    val label = tabAccessibilityLabel(tab, badge)
    // The indicator wraps the icon only. A tinted block behind the label too
    // made the bar read as five buttons rather than one navigation surface.
    Column(
        modifier = modifier
            .semantics {
                contentDescription = label
                role = Role.Tab
                selected = active
            }
            .pressable(label = label, onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(DocRadii.sm))
                .background(if (active) DocColors.Subtle else Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(contentAlignment = Alignment.Center) {
                DocIcon(kind = tab.navigationIcon(badge), tint = tint, size = 21.dp)
                if (badge > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (tab == Tab.CONFLICTS) DocColors.Danger else DocColors.Ink)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            if (badge > 9) "9+" else "$badge",
                            style = compactCaptionStyle(),
                            color = DocColors.OnInk,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            tab.label,
            style = compactCaptionStyle(if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = tint,
            maxLines = 1,
        )
    }
}
