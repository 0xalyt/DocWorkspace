package com.docworkspace.app.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.OnboardingStep
import com.docworkspace.app.core.PairingPayloadParser
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.PinnedCertificateChange
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First run, kept deliberately short: one page that shows the product, the real
 * pairing handshake, then a verified next-step page. Progress is persisted after
 * every move, so an interrupted setup resumes where it stopped.
 */
@Composable
fun OnboardingScreen(controller: AppController, pairingRecovery: Boolean = false) {
    if (pairingRecovery) {
        BackHandler { controller.cancelPairingRecovery() }
    }
    val start = remember { controller.onboardingStep() }
    var step by remember {
        mutableStateOf(
            if (pairingRecovery) {
                OnboardingStep.CONNECT
            } else if (start == OnboardingStep.DONE) {
                OnboardingStep.READY
            } else {
                start
            },
        )
    }
    var pairedHost by remember { mutableStateOf(controller.host) }
    var startWithManual by remember { mutableStateOf(false) }

    fun go(next: OnboardingStep) {
        step = next
        controller.rememberOnboardingStep(next)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(DocColors.Background)
            .safeDrawingPadding(),
    ) {
        AmbientBackdrop()
        // One readable column on every device: on a tablet the intro and the
        // pairing form stay centred instead of stretching to the full width.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                when (step) {
                    OnboardingStep.WELCOME -> WelcomePage(
                        onConnect = { manual ->
                            startWithManual = manual
                            go(OnboardingStep.CONNECT)
                        },
                    )

                    OnboardingStep.CONNECT -> PairPage(
                        controller = controller,
                        startWithManual = startWithManual,
                        pairingRecovery = pairingRecovery,
                        onCancel = if (pairingRecovery) controller::cancelPairingRecovery else null,
                        onPaired = { host ->
                            pairedHost = host
                            go(OnboardingStep.READY)
                        },
                    )

                    OnboardingStep.READY, OnboardingStep.DONE -> ReadyPage(
                        controller = controller,
                        host = pairedHost ?: controller.host,
                        pairingRecovery = pairingRecovery,
                        onOpen = {
                            if (pairingRecovery) controller.finishPairingRecovery() else controller.completeIntro()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomePage(onConnect: (manual: Boolean) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        BrandLockup()
        Spacer(Modifier.height(20.dp))
        Text(
            "Your PC's documents,\nin your pocket.",
            style = MaterialTheme.typography.displayLarge,
            color = DocColors.Foreground,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Browse documents from your Windows PC and edit text documents right here. " +
                "Your PC keeps the originals and nothing is copied to a cloud.",
            style = MaterialTheme.typography.bodyMedium,
            color = DocColors.Muted,
        )

        Spacer(Modifier.height(20.dp))
        ProductPreview()

        Spacer(Modifier.height(18.dp))
        PrepLine(DocIconKind.Shield, "Only the folders you share on the PC")
        PrepLine(DocIconKind.Sync, "Edits save here first, then your PC confirms them")
        PrepLine(DocIconKind.Cloud, "No DocWorkspace account, cloud copy or subscription")

        Spacer(Modifier.height(24.dp))
        PrimaryButton("Connect my PC", Modifier.fillMaxWidth(), onClick = { onConnect(false) })
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            QuietButton("Enter details by hand") { onConnect(true) }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Pairs once. Keep DocWorkspace open on the PC; it takes about a minute.",
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Faint,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** A small, honest picture of the product instead of an abstract illustration. */
@Composable
private fun ProductPreview() {
    CardSurface(elevated = true, padding = 14) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(3) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(DocColors.BorderStrong),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "PREVIEW",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("Documents", style = MaterialTheme.typography.titleSmall, color = DocColors.Foreground)
            Spacer(Modifier.height(2.dp))
            PreviewFile("Project brief.docx", "Documents / Work")
            PreviewFile("Meeting notes.md", "Documents")

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(1.dp).weight(1f).background(DocColors.Border))
                Row(
                    Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DocIcon(DocIconKind.Shield, DocColors.Faint, size = 13.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Preview · after you pair",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
                Box(Modifier.height(1.dp).weight(1f).background(DocColors.Border))
            }
            Spacer(Modifier.height(10.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(DocColors.Subtle)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(DocColors.Elevated),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Folder, DocColors.Accent, size = 15.dp)
                }
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Meeting notes.md",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Foreground,
                        maxLines = 1,
                    )
                    Text(
                        "Edits wait here until your PC confirms them",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                        maxLines = 1,
                    )
                }
                Text(
                    "SAMPLE",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
            }
        }
    }
}

@Composable
private fun PreviewFile(name: String, location: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(DocColors.Subtle),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(DocIconKind.Document, DocColors.Muted, size = 14.dp)
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                location,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
                maxLines = 1,
            )
        }
        Text("On PC", style = MaterialTheme.typography.labelSmall, color = DocColors.Faint)
    }
}

@Composable
private fun PrepLine(icon: DocIconKind, text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DocIcon(icon, DocColors.Success, size = 15.dp)
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
    }
}

@Composable
private fun PairPage(
    controller: AppController,
    startWithManual: Boolean = false,
    pairingRecovery: Boolean = false,
    onCancel: (() -> Unit)? = null,
    onPaired: (HostEntity) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("Checking your PC…") }
    var failure by remember { mutableStateOf<HostFailure?>(null) }
    var approvedCertificateChange by remember { mutableStateOf<PinnedCertificateChange?>(null) }
    var confirmingCertificateChange by remember { mutableStateOf<PinnedCertificateChange?>(null) }
    var showManual by remember { mutableStateOf(startWithManual) }
    var showCameraRationale by remember { mutableStateOf(false) }
    var cameraBlocked by remember { mutableStateOf(false) }

    fun pasteFingerprint() {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        if (text.isNotBlank()) fingerprint = normalizeFingerprint(text)
    }

    fun submit(
        routes: List<String>? = null,
        routeInterfaces: Map<String, String> = emptyMap(),
        approvedChange: PinnedCertificateChange? = null,
    ) {
        if (busy) return
        failure = null
        val candidates = routes ?: listOf(url)
        busy = true
        busyLabel = if (candidates.size > 1) {
            "Trying ${candidates.size} PC addresses…"
        } else {
            "Checking your PC…"
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                controller.repo.pair(
                    baseUrl = url,
                    code = code,
                    fingerprint = fingerprint,
                    candidateRoutes = candidates,
                    routeInterfaces = routeInterfaces,
                    approvedCertificateChange = approvedChange ?: approvedCertificateChange,
                )
            }
            busy = false
            result.onSuccess { host ->
                onPaired(host)
            }.onFailure {
                failure = HostFailure.from(it)
            }
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents.isNullOrBlank()) return@rememberLauncherForActivityResult
        val payload = PairingPayloadParser.parse(contents)
        if (payload == null) {
            failure = HostFailure(
                kind = FailureKind.ACCESS,
                title = "That code is not a DocWorkspace pairing code",
                detail = "The QR code belongs to something else, so nothing was changed on either device.",
                action = "On the PC, open Devices and show the pairing code again.",
                canRetry = true,
            )
        } else {
            url = payload.url
            code = payload.code
            fingerprint = payload.fingerprint
            submit(payload.routes, payload.routeInterfaces)
        }
    }

    fun launchScanner() {
        scanner.launch(
            ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt("Point at the code on your PC")
                setBeepEnabled(false)
                setOrientationLocked(false)
            },
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchScanner()
        } else {
            cameraBlocked = true
            failure = HostFailure(
                kind = FailureKind.ACCESS,
                title = "Camera access is off",
                detail = "DocWorkspace needs the camera only to read the pairing code. " +
                    "Nothing is recorded, and the camera is not used anywhere else in the app.",
                action = "You can allow camera access in Android settings, or enter the code by hand.",
                canRetry = true,
            )
        }
    }

    fun scan() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        when {
            granted -> launchScanner()
            cameraBlocked -> Unit
            else -> showCameraRationale = true
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        BrandLockup()
        Spacer(Modifier.height(22.dp))
        Text(
            if (pairingRecovery) "Pair again with your PC" else "Pair with your PC",
            style = MaterialTheme.typography.displaySmall,
            color = DocColors.Foreground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (pairingRecovery) {
                "Only the key the PC uses to trust this phone is replaced. Offline copies, drafts and saved routes stay here."
            } else {
                "Your files stay on the PC. Pairing links this phone to that one machine — " +
                    "no DocWorkspace account or cloud copy."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = DocColors.Muted,
        )

        if (!showManual) {
            Spacer(Modifier.height(22.dp))
            CardSurface(elevated = true, padding = 16) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(DocColors.AccentSoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            DocIcon(DocIconKind.Scan, DocColors.Accent, size = 22.dp)
                        }
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Scan the pairing code",
                                style = MaterialTheme.typography.titleLarge,
                                color = DocColors.Foreground,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "On the PC: Devices → Pair a phone. Codes expire after five minutes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton(
                        text = if (busy) busyLabel else "Open the scanner",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        icon = DocIconKind.Scan,
                        onClick = { scan() },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            CardSurface(padding = 14) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DocIcon(DocIconKind.Cloud, DocColors.Accent, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Pairing away from home",
                            style = MaterialTheme.typography.titleSmall,
                            color = DocColors.Foreground,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Both devices first need the same private network, such as Tailscale or WireGuard. " +
                                "The PC's code can carry that address too; the pinned certificate still proves it is your PC.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                    }
                }
            }

            if (cameraBlocked) {
                Spacer(Modifier.height(10.dp))
                Banner(
                    title = "Camera permission is off",
                    body = "Android will not ask again from here. Open app settings to allow it, or enter the details below.",
                    tone = Tone.WARNING,
                    actionLabel = "Open app settings",
                    onAction = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                        context.startActivity(intent)
                    },
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(1.dp).weight(1f).background(DocColors.Border))
                Text(
                    "  or add them by hand  ",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
                Box(Modifier.height(1.dp).weight(1f).background(DocColors.Border))
            }
            Spacer(Modifier.height(12.dp))

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton("Enter details by hand") { showManual = true }
            }

        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton("Use the scanner instead") { showManual = false }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (showManual) {
            val manualAddressFocus = rememberTypingFocus()
            val focusManager = LocalFocusManager.current
            val manualReady = code.length == 6 && url.length > 8 && fingerprint.length == 64
            CardSurface {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("PC address") },
                        supportingText = { Text("Address and port from the PC. The https:// prefix is added for you; pasting a full address works too.") },
                        placeholder = { Text("192.168.1.20:47821") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(manualAddressFocus),
                        colors = fieldColors(),
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { typed -> code = typed.filter { it.isDigit() }.take(6) },
                        label = { Text("Six-digit code") },
                        placeholder = { Text("123456") },
                        supportingText = { Text("Printed above the QR code on the PC") },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(),
                    )
                    OutlinedTextField(
                        value = fingerprint,
                        onValueChange = { pasted -> fingerprint = normalizeFingerprint(pasted) },
                        label = { Text("PC fingerprint") },
                        placeholder = { Text("64 characters, printed under the code") },
                        enabled = !busy,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = {
                                if (manualReady) submit() else focusManager.clearFocus()
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${fingerprint.length}/64 characters",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (fingerprint.length == 64) DocColors.Success else DocColors.Faint,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "Paste",
                            style = MaterialTheme.typography.labelLarge,
                            color = DocColors.Accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .pressable(label = "Paste fingerprint", onClick = { pasteFingerprint() })
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                    Text(
                        "The fingerprint proves this phone is talking to your PC and not to another " +
                            "device on the network. Groups, spaces and dashes are ignored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    Text(
                        "Away from home, use the PC's private-network address. " +
                            "Both devices need the same private network, such as Tailscale or WireGuard.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    PrimaryButton(
                        text = if (busy) busyLabel else "Pair",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && manualReady,
                        onClick = { submit() },
                    )
                }
            }
        }

        if (busy) {
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = DocColors.Muted,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text(busyLabel, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
            }
        }

        val shown = failure
        if (shown != null) {
            Spacer(Modifier.height(18.dp))
            Banner(
                title = shown.title,
                body = shown.detail,
                detail = shown.action,
                tone = Tone.DANGER,
                actionLabel = when {
                    shown.certificateChange != null -> "I checked this PC"
                    shown.canRetry -> "Try again"
                    else -> "Scan a new code"
                },
                onAction = {
                    val change = shown.certificateChange
                    if (change != null) {
                        confirmingCertificateChange = change
                    } else {
                        failure = null
                        if (shown.canRetry) submit() else scan()
                    }
                },
                onDismiss = { failure = null },
            )
        }

        Spacer(Modifier.height(26.dp))

        Row(verticalAlignment = Alignment.Top) {
            DocIcon(DocIconKind.Shield, DocColors.Faint, size = 15.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "Your documents stay on your own devices. The phone checks the PC's certificate " +
                    "before it sends anything, and there is no DocWorkspace account or cloud copy.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
            )
        }
        if (onCancel != null) {
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QuietButton("Not now", enabled = !busy, onClick = onCancel)
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    confirmingCertificateChange?.let { change ->
        CertificateTrustDialog(
            change = change,
            onTrust = {
                approvedCertificateChange = change
                failure = null
                confirmingCertificateChange = null
                submit(approvedChange = change)
            },
            onCancel = { confirmingCertificateChange = null },
        )
    }

    if (showCameraRationale) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showCameraRationale = false },
            shape = RoundedCornerShape(22.dp),
            containerColor = DocColors.Elevated,
            title = { Text("Use the camera to pair?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "The camera is used once, to read the pairing code on your PC screen. " +
                        "The app never records video and never uses the camera again after pairing.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showCameraRationale = false
                    permissionLauncher.launch(Manifest.permission.CAMERA)
                }) {
                    Text("Continue", style = MaterialTheme.typography.labelLarge, color = DocColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCameraRationale = false
                    showManual = true
                }) {
                    Text("Type instead", style = MaterialTheme.typography.labelLarge, color = DocColors.Muted)
                }
            },
        )
    }
}

@Composable
private fun CertificateTrustDialog(
    change: PinnedCertificateChange,
    onTrust: () -> Unit,
    onCancel: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onCancel,
        shape = RoundedCornerShape(22.dp),
        containerColor = DocColors.Elevated,
        title = { Text("Trust this PC key?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(
                    "The PC now presents this fingerprint:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    groupedFingerprint(change.nextFingerprint),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "Before pairing, this phone trusted:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    groupedFingerprint(change.previousFingerprint),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "Continue only if you opened DocWorkspace on the PC yourself and the full fingerprint above matches its pairing screen. " +
                        "Offline copies, drafts and saved routes stay on this phone. If you do not know why the key changed, cancel.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onTrust) {
                Text("Trust this PC key", style = MaterialTheme.typography.labelLarge, color = DocColors.Danger)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onCancel) {
                Text("Cancel", style = MaterialTheme.typography.labelLarge, color = DocColors.Muted)
            }
        },
    )
}

private fun groupedFingerprint(fingerprint: String): String =
    fingerprint.uppercase().chunked(8).joinToString("  ")

/** Keeps only the hex digits, so a pasted fingerprint with groups still works. */
private fun normalizeFingerprint(raw: String): String =
    raw.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }.lowercase().take(64)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = DocColors.Ink,
    unfocusedBorderColor = DocColors.BorderStrong,
    focusedLabelColor = DocColors.Foreground,
    unfocusedLabelColor = DocColors.Muted,
    cursorColor = DocColors.Accent,
)

@Composable
private fun ReadyPage(
    controller: AppController,
    host: HostEntity?,
    pairingRecovery: Boolean,
    onOpen: () -> Unit,
) {
    var sharedFolders by remember(host?.id) { mutableStateOf<Int?>(null) }
    var foldersChecked by remember(host?.id) { mutableStateOf(false) }

    LaunchedEffect(host?.id) {
        if (host == null) return@LaunchedEffect
        val count = withContext(Dispatchers.IO) {
            controller.repo.roots().getOrNull()?.size
        }
        sharedFolders = count
        foldersChecked = true
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(DocColors.SuccessSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(DocIconKind.Check, DocColors.Success, size = 25.dp, strokeWidth = 2f)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Connected to ${host?.name ?: "your PC"}",
            style = MaterialTheme.typography.headlineSmall,
            color = DocColors.Foreground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (pairingRecovery) {
                "This phone is paired again. Offline copies, drafts and saved routes were kept."
            } else {
                "This phone is paired. Home shows the connection, your recent documents and " +
                    "anything waiting to sync."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = DocColors.Muted,
        )
        val fingerprint = host?.fingerprint
        if (fingerprint != null && fingerprint.length >= 16) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Verified key  ${fingerprint.take(8).uppercase()} · ${fingerprint.takeLast(8).uppercase()}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = DocColors.Faint,
            )
        }

        Spacer(Modifier.height(22.dp))
        CardSurface {
            Column {
                Text(
                    "NEXT STEPS",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
                Spacer(Modifier.height(4.dp))
                NextStep(
                    DocIconKind.Folder,
                    when {
                        !foldersChecked -> "Checking shared folders"
                        sharedFolders == null -> "Could not check shared folders"
                        (sharedFolders ?: 0) > 0 -> "Folder shared"
                        else -> "Share a folder on the PC"
                    },
                    when {
                        !foldersChecked ->
                            "Looking for folders this PC already shares with you…"
                        sharedFolders == null ->
                            "The PC did not answer. Check that DocWorkspace is open on the PC, then tap Files."
                        (sharedFolders ?: 0) > 0 ->
                            "${sharedFolders} folder${if (sharedFolders == 1) "" else "s"} available. Tap Files to browse them."
                        else ->
                            "On the PC, open Files and choose Share a folder. Only that folder appears here."
                    },
                    done = (sharedFolders ?: 0) > 0,
                )
                val routeMeta = host?.let { HostAddress.decodeRouteMeta(it.routeMeta) } ?: emptyMap()
                val hasPrivateRoute = host?.let {
                    HostAddress.routes(it.baseUrl, it.routes).any { route ->
                        HostAddress.routeKind(route, routeMeta[route]) == HostAddress.RouteKind.PRIVATE_OVERLAY
                    }
                } == true
                NextStep(
                    DocIconKind.Cloud,
                    if (hasPrivateRoute) "Away-from-home route saved" else "Optional: use it away from home",
                    if (hasPrivateRoute) {
                        "A private-network route came with pairing. The phone will still prove it with the pinned certificate before relying on it."
                    } else {
                        "When you want access outside Wi-Fi, open Settings → Away from home and follow the private-network checklist."
                    },
                    done = hasPrivateRoute,
                )
                NextStep(
                    DocIconKind.Document,
                    "Open a document on this phone",
                    "Tap Files, open a supported document, and edit it as you normally would.",
                )
                NextStep(
                    DocIconKind.Sync,
                    "Watch the save become confirmed",
                    "Your edit saves here first. The PC commits it and the status changes to saved to Windows.",
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        PrimaryButton(
            if (pairingRecovery) "Back to my workspace" else "Open my workspace",
            Modifier.fillMaxWidth(),
            onClick = onOpen,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.Top) {
            DocIcon(DocIconKind.Shield, DocColors.Faint, size = 14.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "No DocWorkspace account or cloud copy. The PC issued this phone its own key, and you can " +
                    "remove it any time from Devices on the PC. Optional remote access uses your own private network.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun NextStep(icon: DocIconKind, title: String, body: String, done: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (done) DocColors.SuccessSoft else DocColors.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(
                if (done) DocIconKind.Check else icon,
                if (done) DocColors.Success else DocColors.Accent,
                size = 16.dp,
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = DocColors.Foreground)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
        }
    }
}
