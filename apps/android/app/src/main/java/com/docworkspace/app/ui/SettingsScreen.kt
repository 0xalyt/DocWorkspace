package com.docworkspace.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.docworkspace.app.BuildConfig
import com.docworkspace.app.core.BackupFacts
import com.docworkspace.app.core.BackupStatusCopy
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.RemoteAccessGuide
import com.docworkspace.app.core.RemoteAccessStep
import com.docworkspace.app.core.RemotePhoneAccess
import com.docworkspace.app.core.RouteQrParser
import com.docworkspace.app.core.SyncIssueCopy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.Diagnostics
import com.docworkspace.app.net.BackupStateDto
import com.docworkspace.app.net.HostFailure
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(controller: AppController) {
    val scope = rememberCoroutineScope()
    var confirmUnpair by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var diagnosticsBusy by remember { mutableStateOf(false) }
    var diagnosticsReport by remember { mutableStateOf<String?>(null) }
    var diagnosticsFile by remember { mutableStateOf<File?>(null) }
    var showSecurity by remember { mutableStateOf(false) }
    var showAddress by remember { mutableStateOf(false) }
    var addressDraft by remember { mutableStateOf("") }
    var confirmRemoveRoute by remember { mutableStateOf<String?>(null) }
    var showLicenses by remember { mutableStateOf(false) }
    var backupState by remember { mutableStateOf<BackupStateDto?>(null) }
    var backupLoading by remember { mutableStateOf(false) }
    var backupProblem by remember { mutableStateOf<String?>(null) }
    var backupActionBusy by remember { mutableStateOf(false) }
    var backupToggleBusy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val relayPrefs = remember { context.getSharedPreferences("docworkspace", android.content.Context.MODE_PRIVATE) }
    var relayAddress by remember { mutableStateOf(relayPrefs.getString("relay_address", null).orEmpty()) }
    var showRelay by remember { mutableStateOf(false) }
    var relayDraftInvalid by remember { mutableStateOf(false) }
    var relayDraft by remember { mutableStateOf("") }
    val routeScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val scanned = result.contents?.let(RouteQrParser::parse)
        if (scanned != null) {
            addressDraft = scanned
        } else if (!result.contents.isNullOrBlank()) {
            controller.setNotice(
                "That is not a route code",
                "Scan the remote-access route QR shown on the PC, or enter the address by hand.",
                Tone.WARNING,
            )
        }
    }

    fun launchRouteScanner() {
        routeScanner.launch(
            ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt("Point at the remote-access QR on your PC")
                setBeepEnabled(false)
                setOrientationLocked(false)
            },
        )
    }
    val routeCameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchRouteScanner()
        } else {
            controller.setNotice(
                "Camera permission was not allowed",
                "You can still enter the PC address by hand.",
                Tone.WARNING,
            )
        }
    }
    val fontLicense = remember {
        runCatching {
            context.assets.open("fonts/OFL.txt").bufferedReader().use { it.readText() }
        }.getOrNull()
    }
    val host = controller.host
    fun loadBackupState() {
        if (host == null || backupLoading) return
        backupLoading = true
        scope.launch {
            val result = controller.repo.backupState()
            backupLoading = false
            result.onSuccess {
                backupState = it
                backupProblem = null
            }.onFailure { error ->
                backupProblem = (error as? HostFailure)?.let { failure ->
                    if (failure.action.isBlank()) failure.title else "${failure.title}. ${failure.action}"
                } ?: "Backup state is unavailable while the PC cannot be reached."
            }
        }
    }
    fun runBackupNow() {
        if (host == null || backupActionBusy) return
        backupActionBusy = true
        scope.launch {
            val result = controller.repo.runBackupNow()
            backupActionBusy = false
            result.onSuccess {
                backupState = it
                backupProblem = null
                controller.showTransient("Backup started on the PC", Tone.SUCCESS)
            }.onFailure { error ->
                val failure = error as? HostFailure
                controller.setNotice(
                    failure?.title ?: "Backup did not start",
                    failure?.action ?: "Check the backup settings on the PC, then try again.",
                    Tone.WARNING,
                )
            }
        }
    }
    fun setBackupEnabled(enabled: Boolean) {
        if (host == null || backupToggleBusy || backupActionBusy) return
        backupToggleBusy = true
        scope.launch {
            val result = controller.repo.setBackupEnabled(enabled)
            backupToggleBusy = false
            result.onSuccess {
                backupState = it
                backupProblem = null
                controller.showTransient(
                    if (enabled) "Automatic backups resumed" else "Future backups paused",
                    Tone.SUCCESS,
                )
            }.onFailure { error ->
                val failure = error as? HostFailure
                controller.setNotice(
                    failure?.title ?: "Backup setting did not change",
                    failure?.action ?: "Check the backup settings on the PC, then try again.",
                    Tone.WARNING,
                )
            }
        }
    }
    LaunchedEffect(host?.id, controller.connection) {
        if (host != null && backupState == null && !backupLoading) loadBackupState()
    }
    LaunchedEffect(backupState?.running) {
        if (backupState?.running == true) {
            while (true) {
                delay(4_000)
                val result = controller.repo.backupState()
                val next = result.getOrNull()
                if (next == null) break
                backupState = next
                backupProblem = null
                if (!next.running) break
            }
        }
    }
    val syncDetailsRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(controller.syncDetailsFocusGeneration) {
        if (controller.syncDetailsFocusGeneration > 0) syncDetailsRequester.bringIntoView()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader(
            eyebrow = "DocWorkspace",
            title = "Settings",
            subtitle = host?.name ?: "Not paired",
        )

        Column(
            Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel("Sync", modifier = Modifier.padding(start = 0.dp, top = 2.dp, bottom = 0.dp))
            CardSurface(padding = 0, flat = true) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val dot = when (controller.connection) {
                            Connection.ONLINE -> DocColors.Success
                            Connection.CHECKING -> DocColors.Muted
                            Connection.OFFLINE -> DocColors.Warning
                            Connection.ACCESS_REFUSED, Connection.CERTIFICATE_REFUSED -> DocColors.Danger
                        }
                        val label = controller.connectionLabel()
                        StatusDot(dot)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = DocColors.Muted,
                        )
                        Spacer(Modifier.weight(1f))
                        val last = controller.lastSyncedAt
                        if (last != null) {
                            Text(
                                "Synced ${SimpleDateFormat("HH:mm", Locale.US).format(Date(last))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = DocColors.Faint,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        controller.connectionExplanation(),
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    controller.connectionAction()?.let { action ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            action,
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Accent,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    val compactSyncButtons = LocalConfiguration.current.screenWidthDp < 360 ||
                        LocalConfiguration.current.fontScale >= 1.5f
                    if (compactSyncButtons) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            PrimaryButton(
                                text = if (controller.syncing) "Syncing…" else "Sync now",
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !controller.syncing && host != null,
                                onClick = { controller.syncNow(force = true, manual = true) },
                            )
                            QuietButton(
                                if (controller.connection == Connection.CHECKING) "Checking…" else "Check connection",
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !controller.syncing,
                            ) { controller.checkConnection() }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton(
                                text = if (controller.syncing) "Syncing…" else "Sync now",
                                enabled = !controller.syncing && host != null,
                                onClick = { controller.syncNow(force = true, manual = true) },
                            )
                            QuietButton(
                                if (controller.connection == Connection.CHECKING) "Checking…" else "Check connection",
                                enabled = !controller.syncing,
                            ) { controller.checkConnection() }
                        }
                    }
                    if (controller.connection == Connection.ACCESS_REFUSED ||
                        controller.connection == Connection.CERTIFICATE_REFUSED
                    ) {
                        Spacer(Modifier.height(10.dp))
                        QuietButton(
                            if (controller.connection == Connection.CERTIFICATE_REFUSED) {
                                "Check PC key"
                            } else {
                                "Pair again safely"
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !controller.syncing,
                        ) { controller.startPairingRecovery() }
                    }
                    Spacer(Modifier.height(12.dp))
                    DividerLine()
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Automatic sync",
                                style = MaterialTheme.typography.labelLarge,
                                color = DocColors.Foreground,
                            )
                            if (controller.syncPaused) {
                                Text(
                                    "Paused. Edits stay here until you resume.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DocColors.Muted,
                                )
                            }
                        }
                        Switch(
                            checked = !controller.syncPaused,
                            onCheckedChange = { controller.setSyncPause(!it) },
                            modifier = Modifier.semantics { contentDescription = "Automatic sync" },
                        )
                    }
                    if (controller.pendingCount > 0 || controller.conflictCount > 0) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (controller.conflictCount > 0) {
                                if (controller.conflictCount == 1) {
                                    "1 document needs your decision before it can sync."
                                } else {
                                    "${controller.conflictCount} documents need your decision before they can sync."
                                }
                            } else {
                                "${controller.pendingCount} edit${if (controller.pendingCount == 1) "" else "s"} saved here, waiting for the PC."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (controller.conflictCount > 0) DocColors.Warning else DocColors.Muted,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (controller.conflictCount > 0) {
                                Chip(
                                    text = "Review ${controller.conflictCount}",
                                    active = true,
                                    icon = DocIconKind.Alert,
                                    onClick = { controller.selectTab(Tab.CONFLICTS) },
                                )
                            }
                            if (controller.pendingCount > 0) {
                                Chip(
                                    text = "See offline work",
                                    active = false,
                                    icon = DocIconKind.Cloud,
                                    onClick = { controller.selectTab(Tab.OFFLINE) },
                                )
                            }
                        }
                    }
                }
            }

            if (host != null) {
                val knownRoutes = (listOf(host.baseUrl) + host.routes.split('|'))
                    .filter { it.isNotBlank() }
                    .distinct()
                val routeMeta = HostAddress.decodeRouteMeta(host.routeMeta)
                val manualRoutes = HostAddress.routeList(host.manualRoutes).toSet()
                val privateRoutes = knownRoutes.filter {
                    HostAddress.routeKind(it, routeMeta[it]) == HostAddress.RouteKind.PRIVATE_OVERLAY
                }
                val customRoutes = knownRoutes.filter {
                    HostAddress.routeKind(it, routeMeta[it]) == HostAddress.RouteKind.CUSTOM_ROUTE
                }
                val remoteFacts = controller.remotePhoneFacts
                val relayAnswering = controller.activeRouteKind == HostAddress.RouteKind.RELAY
                val remoteStep = RemoteAccessGuide.nextStep(
                    privateRouteAnswering = controller.activeRouteKind == HostAddress.RouteKind.PRIVATE_OVERLAY,
                    privateRouteProvenBefore = controller.remoteAccessProof != null,
                    hasPrivateRoute = privateRoutes.isNotEmpty(),
                    tailscaleInstalled = remoteFacts?.tailscaleInstalled == true,
                    vpnActive = remoteFacts?.vpnActive == true,
                    relayAnswering = relayAnswering,
                    hasRelay = relayAddress.isNotBlank(),
                )

                SectionLabel("Away from home", modifier = Modifier.padding(start = 0.dp, top = 10.dp, bottom = 0.dp))
                CardSurface(padding = 0, flat = true) {
                    Column {
                        val stepTitle = when (remoteStep) {
                            RemoteAccessStep.WORKING_NOW ->
                                if (relayAnswering) "The relay is carrying remote access now" else "Private route is answering now"
                            RemoteAccessStep.PROVEN_BEFORE -> "Remote route has answered before"
                            RemoteAccessStep.RELAY_READY -> "The relay is set up"
                            RemoteAccessStep.INSTALL_TAILSCALE -> "Set up remote access"
                            RemoteAccessStep.CONNECT_VPN -> "Connect the private network"
                            RemoteAccessStep.ADD_PRIVATE_ROUTE -> "Add the PC's private address"
                            RemoteAccessStep.CHECK_PRIVATE_ROUTE -> "Check the private route"
                        }
                        val stepBody = when (remoteStep) {
                            RemoteAccessStep.WORKING_NOW ->
                                if (relayAnswering) {
                                    "This phone is reaching the PC through the relay with the pinned certificate. The relay cannot read anything it carries."
                                } else {
                                    "This phone is reaching the PC through a private-network route with the pinned certificate."
                                }
                            RemoteAccessStep.RELAY_READY ->
                                "When no direct route exists, this phone reaches the PC through the relay — nothing more to install. The relay only ever carries encrypted bytes."
                            RemoteAccessStep.PROVEN_BEFORE ->
                                "A private-network route passed an authenticated pinned-certificate check earlier."
                            RemoteAccessStep.INSTALL_TAILSCALE ->
                                "Install Tailscale here and on the Windows PC, then sign both devices into the same tailnet."
                            RemoteAccessStep.CONNECT_VPN ->
                                "Open Tailscale, sign in, and connect."
                            RemoteAccessStep.ADD_PRIVATE_ROUTE ->
                                "On Windows open Devices → Remote access, then scan the route QR or copy the private address here."
                            RemoteAccessStep.CHECK_PRIVATE_ROUTE ->
                                "Keep the PC awake with DocWorkspace running and both devices online, then check the route."
                        }
                        Text(stepTitle, style = MaterialTheme.typography.titleMedium, color = DocColors.Foreground)
                        Spacer(Modifier.height(4.dp))
                        Text(stepBody, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
                        Spacer(Modifier.height(10.dp))
                        if (!relayAnswering && relayAddress.isBlank()) {
                            Text(
                                when {
                                    remoteFacts == null -> "Checking Tailscale and VPN state…"
                                    else -> (if (remoteFacts.tailscaleInstalled) "Tailscale installed" else "Tailscale not installed") +
                                        (if (remoteFacts.vpnActive) " · VPN active" else " · no VPN detected")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (remoteFacts?.vpnActive == true) DocColors.Success else DocColors.Faint,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when (remoteStep) {
                                RemoteAccessStep.INSTALL_TAILSCALE -> PrimaryButton(
                                    text = "Install Tailscale",
                                    onClick = {
                                        if (!RemotePhoneAccess.openTailscaleInstall(context)) {
                                            controller.setNotice(
                                                "Could not open the store",
                                                "Install Tailscale from the Play Store, then return here.",
                                                Tone.WARNING,
                                            )
                                        }
                                    },
                                )
                                RemoteAccessStep.CONNECT_VPN -> PrimaryButton(
                                    text = "Open Tailscale",
                                    onClick = {
                                        if (!RemotePhoneAccess.openTailscale(context)) {
                                            controller.setNotice(
                                                "Tailscale did not open",
                                                "Open it from the app list, sign in, then return here.",
                                                Tone.WARNING,
                                            )
                                        }
                                    },
                                )
                                RemoteAccessStep.ADD_PRIVATE_ROUTE -> PrimaryButton(
                                    text = "Add PC address",
                                    onClick = {
                                        addressDraft = ""
                                        showAddress = true
                                    },
                                )
                                RemoteAccessStep.RELAY_READY -> PrimaryButton(
                                    text = "Check the connection",
                                    onClick = { controller.checkConnection() },
                                )
                                RemoteAccessStep.CHECK_PRIVATE_ROUTE,
                                RemoteAccessStep.WORKING_NOW,
                                RemoteAccessStep.PROVEN_BEFORE -> {
                                    if (relayAnswering || relayAddress.isNotBlank()) {
                                        PrimaryButton(
                                            text = "Check the connection",
                                            onClick = { controller.checkConnection() },
                                        )
                                    } else {
                                        PrimaryButton(
                                            text = if (controller.testingRoute == null) "Check private route" else "Checking…",
                                            enabled = controller.testingRoute == null,
                                            onClick = {
                                                privateRoutes.firstOrNull()?.let { controller.testHostRoute(it) }
                                            },
                                        )
                                    }
                                }
                            }
                            QuietButton(
                                text = "Refresh",
                                onClick = {
                                    controller.refreshRemotePhoneFacts()
                                    controller.checkConnection()
                                },
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Relay",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                )
                                Text(
                                    if (relayAddress.isBlank()) "Not configured" else relayAddress,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (relayAddress.isBlank()) DocColors.Faint else DocColors.Foreground,
                                )
                            }
                            Text(
                                if (relayAddress.isBlank()) "Set up" else "Change",
                                style = MaterialTheme.typography.labelMedium,
                                color = DocColors.Accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DocRadii.sm))
                                    .pressable(label = "Change relay") {
                                        relayDraft = relayAddress
                                        showRelay = true
                                    }
                                    .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
                            )
                        }
                        Text(
                            "A relay carries the encrypted connection when no direct route exists. It can never read your files.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                    }
                }

                SectionLabel("Your PC", modifier = Modifier.padding(start = 0.dp, top = 10.dp, bottom = 0.dp))
                CardSurface(padding = 0, flat = true) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Routes to your PC",
                                style = MaterialTheme.typography.labelSmall,
                                color = DocColors.Faint,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Add route",
                                style = MaterialTheme.typography.labelMedium,
                                color = DocColors.Accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DocRadii.sm))
                                    .pressable(label = "Add route to PC") {
                                        addressDraft = ""
                                        showAddress = true
                                    }
                                    .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "A VPN can move private routes earlier. Every address must prove the same pinned certificate.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                        knownRoutes.forEachIndexed { index, route ->
                            val active = controller.activeRoute == route
                            val kind = HostAddress.routeKind(route, routeMeta[route])
                            val kindLabel = when (kind) {
                                HostAddress.RouteKind.LOCAL_NETWORK -> "local-network address"
                                HostAddress.RouteKind.PRIVATE_OVERLAY -> "private-network address"
                                HostAddress.RouteKind.CUSTOM_ROUTE -> "custom route"
                                HostAddress.RouteKind.RELAY -> "relay route"
                            }
                            val labels = mutableListOf(kindLabel)
                            if (route in manualRoutes) labels += "added on this phone"
                            if (index == 0) labels += "preferred first"
                            if (active) labels += "answering now"
                            Spacer(Modifier.height(11.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        route,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = DocColors.Foreground,
                                    )
                                    Text(
                                        labels.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) DocColors.Success else DocColors.Muted,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(
                                            if (controller.testingRoute == route) "Checking…" else "Check",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (controller.testingRoute == null) DocColors.Accent else DocColors.Faint,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(DocRadii.sm))
                                                .pressable(
                                                    label = "Check $route",
                                                    enabled = controller.testingRoute == null,
                                                ) { controller.testHostRoute(route) }
                                                .padding(top = 6.dp, bottom = 6.dp),
                                        )
                                        if (knownRoutes.size > 1 && !active) {
                                            Text(
                                                "Remove",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = DocColors.Danger,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(DocRadii.sm))
                                                    .pressable(label = "Remove $route") { confirmRemoveRoute = route }
                                                    .padding(top = 6.dp, bottom = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        DividerLine()
                        Spacer(Modifier.height(10.dp))
                        val manualPrivateRoutes = privateRoutes.filter { it in manualRoutes }
                        val proof = controller.remoteAccessProof
                        when {
                            controller.activeRouteKind == HostAddress.RouteKind.PRIVATE_OVERLAY -> Text(
                                "A private-network route is answering now with the pinned certificate. This is strong evidence remote access can work; it is still not a guarantee that every future network will allow it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Success,
                            )
                            proof != null -> Text(
                                "A private-network route last answered ${SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date(proof.verifiedAt))}: ${proof.route}. This is evidence, not a promise that it answers right now.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Success,
                            )
                            manualPrivateRoutes.isNotEmpty() -> Text(
                                "A private-network address you added is saved. It has not proven remote reachability until it answers with the pinned certificate.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Warning,
                            )
                            privateRoutes.isNotEmpty() -> Text(
                                "Private-network route saved: ${privateRoutes.first()}. The phone can try it away from home.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Success,
                            )
                            manualRoutes.isNotEmpty() -> Text(
                                "A route added on this phone is saved. If it is meant for remote access, test it away from home; DocWorkspace cannot prove future reachability.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Warning,
                            )
                            customRoutes.isNotEmpty() -> Text(
                                "A custom route is saved, but DocWorkspace cannot prove it reaches the PC away from home. Prefer a private-network route.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Warning,
                            )
                            else -> Text(
                                "No route is known to be a private network. Add the PC's private-network address after both devices join a network such as Tailscale.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Warning,
                            )
                        }
                    }
                }
            }

            SectionLabel("PC protection", modifier = Modifier.padding(start = 0.dp, top = 10.dp, bottom = 0.dp))
            CardSurface(padding = 0, flat = true) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Backups on the PC",
                            style = MaterialTheme.typography.titleMedium,
                            color = DocColors.Foreground,
                        )
                        Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    when {
                        backupState == null && backupLoading -> Text(
                            "Checking backup state…",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                        backupState == null -> Text(
                            backupProblem ?: "Backup state has not been loaded yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (backupProblem == null) DocColors.Muted else DocColors.Warning,
                        )
                        else -> {
                            val state = backupState!!
                            val presentation = BackupStatusCopy.present(
                                BackupFacts(
                                    enabled = state.enabled,
                                    configured = state.configured,
                                    running = state.running,
                                    nextDueAt = state.nextDueAt,
                                    lastSuccessAt = state.lastSuccessAt,
                                    lastErrorAt = state.lastErrorAt,
                                    documents = state.documents,
                                    versions = state.versions,
                                ),
                                now = System.currentTimeMillis(),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusDot(
                                    when (presentation.tone) {
                                        Tone.SUCCESS -> DocColors.Success
                                        Tone.WARNING -> DocColors.Warning
                                        Tone.DANGER -> DocColors.Danger
                                        else -> DocColors.Muted
                                    },
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    presentation.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = when (presentation.tone) {
                                        Tone.SUCCESS -> DocColors.Success
                                        Tone.WARNING -> DocColors.Warning
                                        Tone.DANGER -> DocColors.Danger
                                        else -> DocColors.Foreground
                                    },
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                presentation.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                            val intervalText = if (state.intervalHours == 1L) "every hour" else "every ${state.intervalHours} hours"
                            val retentionText = if (state.retentionCount == 1L) "keeps 1 copy" else "keeps ${state.retentionCount} copies"
                            val facts = listOfNotNull(
                                state.directoryName?.let { "Folder: $it" },
                                if (state.configured) intervalText else null,
                                if (state.configured) retentionText else null,
                            ).joinToString(" · ")
                            if (facts.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    facts,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                )
                            }
                            state.settingsError?.let {
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    "Backup settings need attention on the PC.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DocColors.Warning,
                                )
                            }
                            state.lastWarning?.let {
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DocColors.Warning,
                                )
                            }
                            if (state.lastErrorAt > state.lastSuccessAt) {
                                state.lastError?.let {
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Warning,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (state.configured && state.enabled) {
                                    QuietButton(
                                        if (state.running) "Running…" else if (backupActionBusy) "Starting…" else "Run now",
                                        enabled = !state.running && !backupActionBusy && !backupToggleBusy,
                                    ) { runBackupNow() }
                                }
                                if (state.configured) {
                                    QuietButton(
                                        if (backupToggleBusy) "Changing…" else if (state.enabled) "Pause" else "Resume",
                                        enabled = !backupToggleBusy && !backupActionBusy,
                                    ) { setBackupEnabled(!state.enabled) }
                                }
                                QuietButton(
                                    if (backupLoading) "Checking…" else "Refresh",
                                    enabled = host != null && !backupLoading,
                                ) { loadBackupState() }
                            }
                        }
                    }
                }
            }

            SectionLabel("This phone", modifier = Modifier.padding(start = 0.dp, top = 10.dp, bottom = 0.dp))
            CardSurface(padding = 0, flat = true, onClick = { controller.selectTab(Tab.STORAGE) }) {
                Row(
                    Modifier.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(DocColors.AccentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(DocIconKind.Storage, DocColors.Accent, size = 16.dp)
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Storage on this phone",
                            style = MaterialTheme.typography.titleSmall,
                            color = DocColors.Foreground,
                        )
                        Text(
                            "Offline copies, cached documents and cleanup",
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Muted,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
                }
            }

            val issues = controller.syncIssues
            LaunchedEffect(controller.pendingCount, controller.syncing) {
                controller.refreshSyncIssues()
            }
            DividerLine()

            CardSurface(padding = 0, flat = true, modifier = Modifier.bringIntoViewRequester(syncDetailsRequester)) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Sync details",
                            style = MaterialTheme.typography.titleMedium,
                            color = DocColors.Foreground,
                        )
                        Spacer(Modifier.weight(1f))
                        if (issues.isNotEmpty()) {
                            QuietButton(
                                if (controller.syncing) "Working…" else "Retry",
                                enabled = !controller.syncing,
                            ) { controller.retrySync() }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (issues.isEmpty()) {
                            "No edits are waiting. The PC and this phone agree."
                        } else {
                            "${issues.size} edit${if (issues.size == 1) "" else "s"} still owed to the PC. " +
                                "Each line is one real operation; nothing here is discarded."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    issues.take(5).forEach { issue ->
                        Spacer(Modifier.height(10.dp))
                        DividerLine()
                        Spacer(Modifier.height(10.dp))
                        Text(
                            issue.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = DocColors.Foreground,
                        )
                        Text(
                            issue.stage,
                            style = MaterialTheme.typography.labelSmall,
                            color = when (issue.state) {
                                "UNKNOWN", "FAILED" -> DocColors.Warning
                                "ACKNOWLEDGED" -> DocColors.Success
                                else -> DocColors.Muted
                            },
                        )
                        issue.detail?.let {
                            Text(
                                SyncIssueCopy.userDetail(it),
                                style = MaterialTheme.typography.labelSmall,
                                color = DocColors.Faint,
                            )
                        }
                        Text(
                            "Attempt ${issue.attempts}",
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Faint,
                        )
                    }
                }
            }

            DividerLine()

            CardSurface(padding = 0, flat = true) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .pressable(
                                label = if (showSecurity) "Hide security details" else "Show security details",
                                onClick = { showSecurity = !showSecurity },
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(DocColors.Subtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            DocIcon(DocIconKind.Shield, DocColors.Muted, size = 16.dp)
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Secure connection",
                                style = MaterialTheme.typography.titleMedium,
                                color = DocColors.Foreground,
                            )
                            Text(
                                "Only the PC you paired with, over your local network",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        DocIcon(
                            DocIconKind.Chevron,
                            DocColors.Faint,
                            modifier = Modifier.graphicsLayer { rotationZ = if (showSecurity) 90f else 0f },
                            size = 15.dp,
                        )
                    }
                    AnimatedVisibility(visible = showSecurity) {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            DividerLine()
                            Spacer(Modifier.height(10.dp))
                            KeyValueRow("Address", host?.baseUrl ?: "—", mono = true)
                            KeyValueRow(
                                "Paired",
                                host?.pairedAt?.let {
                                    SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(it))
                                } ?: "—",
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Certificate fingerprint",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                host?.fingerprint?.chunked(32)?.joinToString("\n") ?: "—",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = DocColors.Foreground,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Each request is compared against this fingerprint. A different certificate is refused, never trusted.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Faint,
                            )
                        }
                    }
                }
            }

            DividerLine()

            CardSurface(padding = 0, flat = true) {
                Column {
                    Text(
                        "Device",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(6.dp))
                    KeyValueRow("Model", android.os.Build.MODEL ?: "Android device")
                    KeyValueRow("Android", android.os.Build.VERSION.RELEASE ?: "—")
                    KeyValueRow("App", "${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}")
                    Spacer(Modifier.height(8.dp))
                    QuietButton("Font license") { showLicenses = true }
                }
            }

            DividerLine()

            CardSurface(padding = 0, flat = true) {
                Column {
                    Text(
                        "Diagnostics",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Export a plain-text support report. It excludes document contents, file listings, tokens and pairing codes; user paths are redacted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    QuietButton(if (diagnosticsBusy) "Preparing…" else "Export diagnostics", enabled = !diagnosticsBusy) {
                        diagnosticsBusy = true
                        scope.launch {
                            val result = Diagnostics.get(context).export(
                                connectionLabel = controller.connectionLabel(),
                                activeRoute = controller.activeRoute,
                            )
                            diagnosticsBusy = false
                            result.onSuccess { file ->
                                val text = runCatching { file.readText() }.getOrNull()
                                if (text == null) {
                                    controller.setNotice(
                                        "Diagnostics could not be reviewed",
                                        "The report was written, but Android could not read it back for review.",
                                        Tone.WARNING,
                                    )
                                } else {
                                    diagnosticsFile = file
                                    diagnosticsReport = text
                                }
                            }.onFailure { error ->
                                controller.setNotice(
                                    "Diagnostics could not be exported",
                                    error.message ?: "The report could not be written on this phone.",
                                    Tone.DANGER,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Nothing is sent automatically. Review the report before sharing it.",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
            }

            if (showAddress && host != null) {
                AlertDialog(
                    onDismissRequest = { showAddress = false },
                    shape = RoundedCornerShape(DocRadii.xl),
                    containerColor = DocColors.Elevated,
                    title = { Text("Add a route to your PC", style = MaterialTheme.typography.titleLarge) },
                    text = {
                        Column {
                            OutlinedTextField(
                                value = addressDraft,
                                onValueChange = { addressDraft = it },
                                singleLine = true,
                                label = { Text("https://address:port") },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                                ),
                                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                    onDone = {
                                        if (addressDraft.isNotBlank()) {
                                            showAddress = false
                                            controller.addHostRoute(addressDraft)
                                        }
                                    },
                                ),
                                modifier = Modifier.fillMaxWidth().focusRequester(rememberTypingFocus()),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Leave the port off to use 47821. The phone checks the route now when possible. " +
                                    "If it does not answer, it can still be saved for another network; a wrong certificate is never saved.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                            Spacer(Modifier.height(10.dp))
                            QuietButton(
                                text = "Scan route QR from PC",
                                onClick = {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                        launchRouteScanner()
                                    } else {
                                        routeCameraPermission.launch(Manifest.permission.CAMERA)
                                    }
                                },
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = addressDraft.isNotBlank(),
                            onClick = {
                                showAddress = false
                                controller.addHostRoute(addressDraft)
                            },
                        ) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showAddress = false }) { Text("Cancel") }
                    },
                )
            }

            if (showRelay) {
                AlertDialog(
                    onDismissRequest = { showRelay = false },
                    shape = RoundedCornerShape(DocRadii.xl),
                    containerColor = DocColors.Elevated,
                    title = { Text("Relay for remote access", style = MaterialTheme.typography.titleLarge) },
                    text = {
                        Column {
                            OutlinedTextField(
                                value = relayDraft,
                                onValueChange = {
                                    relayDraft = it
                                    relayDraftInvalid = false
                                },
                                singleLine = true,
                                isError = relayDraftInvalid,
                                supportingText = if (relayDraftInvalid) {
                                    { Text("Use host:port — for example relay.example.com:7900") }
                                } else {
                                    null
                                },
                                label = { Text("host:port") },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                                ),
                                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                    onDone = {
                                        val candidate = relayDraft.trim()
                                        val parts = candidate.split(':')
                                        val port = parts.getOrNull(1)?.toIntOrNull()
                                        if (parts.size == 2 && parts[0].isNotBlank() && port in 1..65535) {
                                            relayAddress = candidate
                                            relayPrefs.edit().putString("relay_address", candidate).apply()
                                            showRelay = false
                                            controller.checkConnection()
                                        } else {
                                            relayDraftInvalid = true
                                        }
                                    },
                                ),
                                modifier = Modifier.fillMaxWidth().focusRequester(rememberTypingFocus()),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "The relay only moves encrypted bytes between this phone and your pinned PC. Pairing with your PC again fills this in automatically. Clear the field to stop using a relay.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val candidate = relayDraft.trim()
                                if (candidate.isEmpty()) {
                                    relayAddress = ""
                                    relayPrefs.edit().remove("relay_address").apply()
                                    showRelay = false
                                } else {
                                    val parts = candidate.split(':')
                                    val port = parts.getOrNull(1)?.toIntOrNull()
                                    if (parts.size == 2 && parts[0].isNotBlank() && port in 1..65535) {
                                        relayAddress = candidate
                                        relayPrefs.edit().putString("relay_address", candidate).apply()
                                        showRelay = false
                                        controller.checkConnection()
                                    } else {
                                        relayDraftInvalid = true
                                    }
                                }
                            },
                        ) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showRelay = false }) { Text("Cancel") }
                    },
                )
            }

            confirmRemoveRoute?.let { route ->
                AlertDialog(
                    onDismissRequest = { confirmRemoveRoute = null },
                    shape = RoundedCornerShape(DocRadii.xl),
                    containerColor = DocColors.Elevated,
                    title = { Text("Remove this route?", style = MaterialTheme.typography.titleLarge) },
                    text = {
                        Text(
                            "$route will no longer be tried. The pairing and pinned certificate stay unchanged. Add it again later if you want it back." +
                                if (controller.activeRoute == route) {
                                    " This is the route answering now; the phone will try the remaining routes."
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = DocColors.Foreground,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRemoveRoute = null
                            controller.removeHostRoute(route)
                        }) { Text("Remove") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmRemoveRoute = null }) { Text("Cancel") }
                    },
                )
            }

            DividerLine()

            val rescueFolders = remember { controller.repo.rescueFolders() }
            if (rescueFolders.isNotEmpty()) {
                CardSurface(
                    padding = 0,
                    flat = true,
                    onClick = {
                        scope.launch {
                            val shared = withContext(Dispatchers.IO) {
                                shareRescue(context, rescueFolders.first())
                            }
                            if (!shared) {
                                controller.setNotice(
                                    "Nothing exported",
                                    "The rescued files could not be shared from this phone.",
                                    Tone.WARNING,
                                )
                            }
                        }
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Rescued work",
                                style = MaterialTheme.typography.titleMedium,
                                color = DocColors.Foreground,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "Edits and copies rescued before a PC was unpaired. Share the newest rescue anywhere — nothing here syncs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        DocIcon(DocIconKind.Chevron, DocColors.Muted, size = 18.dp)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            CardSurface(
                padding = 0,
                flat = true,
                onClick = if (host != null && !busy) ({ confirmUnpair = true }) else null,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Unpair this PC",
                            style = MaterialTheme.typography.titleMedium,
                            color = DocColors.Danger,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Forgets this PC and removes offline documents and drafts from active use. Unsent edits and kept copies are first rescued into private storage on this phone — nothing you wrote is silently destroyed. Files on the PC are never touched.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    DocIcon(DocIconKind.Chevron, DocColors.Danger, size = 18.dp)
                }
            }

            Text(
                "DocWorkspace keeps your documents on your own devices. There is no DocWorkspace account or cloud copy.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (diagnosticsReport != null) {
        AlertDialog(
            onDismissRequest = {
                diagnosticsReport = null
                diagnosticsFile = null
            },
            shape = RoundedCornerShape(DocRadii.xl),
            containerColor = DocColors.Elevated,
            title = { Text("Review diagnostics", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column {
                    Text(
                        "Nothing has been sent. Read the report, then choose whether to share it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .clip(RoundedCornerShape(DocRadii.md))
                            .background(DocColors.Subtle)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                    ) {
                        Text(
                            diagnosticsReport ?: "",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = DocColors.Foreground,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val file = diagnosticsFile
                    diagnosticsReport = null
                    diagnosticsFile = null
                    if (file != null) {
                        runCatching {
                            context.startActivity(Diagnostics.shareIntent(context, file))
                        }.onFailure {
                            controller.setNotice(
                                "Share sheet unavailable",
                                "The report exists, but Android could not open the share sheet on this device.",
                                Tone.WARNING,
                            )
                        }
                    }
                }) { Text("Share report") }
            },
            dismissButton = {
                TextButton(onClick = {
                    diagnosticsReport = null
                    diagnosticsFile = null
                }) { Text("Close") }
            },
        )
    }

    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            shape = RoundedCornerShape(DocRadii.xl),
            containerColor = DocColors.Elevated,
            title = { Text("Font license", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        fontLicense ?: "The license file could not be read on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenses = false }) { Text("Close") }
            },
        )
    }

    if (confirmUnpair) {
        ConfirmDialog(
            title = "Unpair this PC?",
            body = "The pairing is removed. Unsent edits and copies you kept are first rescued into private storage on this phone, so nothing you wrote is silently destroyed — you can export or delete them afterwards. This cannot be undone.",
            confirmLabel = "Unpair",
            destructive = true,
            onConfirm = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { controller.repo.unpair() }
                    busy = false
                    controller.closeEditor()
                    controller.clearConnectionEvidence()
                    controller.refreshHost()
                    controller.setNotice(
                        "Unpaired",
                        "This phone no longer holds the token. Anything you had written or kept was rescued into private storage — find it in Settings under Rescued work. Pair again from the PC when you are ready.",
                        Tone.INFO,
                    )
                }
            },
            onDismiss = { confirmUnpair = false },
        )
    }
}
/**
 * Zips a rescue folder into the cache and hands it to the system share
 * sheet — the person chooses where their own work goes; the app does not
 * guess destinations for rescued bytes.
 */
internal fun shareRescue(context: android.content.Context, folder: java.io.File): Boolean {
    return runCatching {
        val zipFile = java.io.File(context.cacheDir, "${folder.name}.zip")
        java.util.zip.ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
            folder.walkTopDown().filter { it.isFile }.forEach { file ->
                zip.putNextEntry(java.util.zip.ZipEntry(file.relativeTo(folder).path))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            zipFile,
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(
            android.content.Intent.createChooser(intent, "Share the rescued work")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}
