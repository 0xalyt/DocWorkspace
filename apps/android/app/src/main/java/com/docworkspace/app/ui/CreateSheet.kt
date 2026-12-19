package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.DocumentTemplates
import com.docworkspace.app.core.NewItemName
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.data.OutboxEntity

/**
 * A durable create that the PC has not confirmed yet. It is shown separately
 * from real files so the list never claims a file exists before it does.
 */
@Composable
fun PendingCreateRow(
    op: OutboxEntity,
    destination: String,
    onRetry: () -> Unit,
    onRename: () -> Unit,
    onDiscard: () -> Unit,
) {
    val folder = op.kind == "create_folder"
    val struggling = op.state == "FAILED" || op.state == "UNKNOWN"
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(DocColors.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(
                if (folder) DocIconKind.Folder else DocIconKind.Document,
                DocColors.Accent,
                size = 18.dp,
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                breakingName(op.fileName.ifBlank { "New item" }),
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                destination,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (op.payloadBytes > 0) {
                val sizeText = StoragePolicy.formatBytes(op.payloadBytes)
                val progressText = if (op.payloadSentBytes > 0 && op.payloadSentBytes < op.payloadBytes) {
                    "$sizeText · ${StoragePolicy.formatBytes(op.payloadSentBytes)} confirmed by the PC"
                } else {
                    sizeText
                }
                Text(
                    progressText,
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
            }
            Text(
                when (op.state) {
                    "QUEUED" -> if (op.payloadSentBytes > 0) "Paused — resumes from confirmed bytes" else "Waiting for the PC"
                    "SYNCING" -> if (op.payloadSentBytes > 0) "Uploading to the PC…" else "Creating on the PC…"
                    "ACKNOWLEDGED" -> "Confirmed — finishing here"
                    "UNKNOWN" -> "Checking the result with the PC"
                    "FAILED" -> "Not created"
                    else -> op.state
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (struggling) DocColors.Warning else DocColors.Muted,
            )
            if (op.state == "FAILED" && !op.lastError.isNullOrBlank()) {
                Text(
                    op.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val recoveryHint = when (op.lastErrorCode) {
                    "READ_ONLY" -> "Ask Windows to allow editing on this share; renaming will not fix it."
                    "RESOURCE_UNAVAILABLE" -> "Restore or unpause the share on Windows, then check again."
                    "NOT_A_FOLDER" -> "Share a folder from Windows instead; renaming will not fix this."
                    "DIRECTORY_NOT_FOUND" -> "Restore the destination folder on Windows, then check again."
                    "NAME_TAKEN" -> "Rename this queued item, or change the existing item on the PC first."
                    else -> null
                }
                if (recoveryHint != null) {
                    Text(
                        recoveryHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (op.state == "FAILED") {
                val renameUseful = op.lastErrorCode in setOf("NAME_TAKEN", "INVALID_NAME") ||
                    (op.lastErrorCode.isBlank() && op.lastError.orEmpty().contains("name", ignoreCase = true))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (renameUseful) QuietButton("Rename", onClick = onRename)
                    QuietButton(if (op.lastErrorCode == "READ_ONLY") "Check again" else "Retry", onClick = onRetry)
                }
            }
        }
        if (op.state == "FAILED" || op.state == "QUEUED") {
            IconAction(
                icon = DocIconKind.Close,
                label = if (op.state == "QUEUED") "Cancel this creation" else "Discard this failed creation",
                onClick = onDiscard,
            )
        }
    }
}

/**
 * Renaming a refused creation changes user intent, so it must become a new PC
 * operation rather than mutating the rejected operation id in place.
 */
@Composable
fun RenameCreateDialog(
    op: OutboxEntity,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var name by remember(op.opId) {
        mutableStateOf(TextFieldValue(op.fileName, selection = TextRange(0, renameSelectionEnd(op.fileName))))
    }
    val folder = op.kind == "create_folder"
    val trimmed = name.text.trim()
    val problem = if (trimmed == op.fileName) null else NewItemName.problem(trimmed, folder)
    val unchanged = trimmed == op.fileName
    val canSubmit = trimmed.isNotBlank() && problem == null && !unchanged

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(DocRadii.xl),
        containerColor = DocColors.Elevated,
        title = {
            Text(
                if (folder) "Rename before creating folder" else "Rename before creating file",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column {
                Text(
                    "The refused operation stays in history on the PC. This queues a fresh create with the new name; the saved bytes do not need to be copied again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(if (folder) "Folder name" else "File name") },
                    singleLine = true,
                    isError = problem != null,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onDone = { if (canSubmit) onRename(trimmed) },
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(rememberTypingFocus()),
                )
                if (problem != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        problem,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = { onRename(trimmed) },
            ) {
                Text("Rename and queue", color = if (canSubmit) DocColors.Accent else DocColors.Faint)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = DocColors.Muted)
            }
        },
    )
}

/**
 * Name + extension + optional starting text, or a real file imported from the
 * phone. The destination is always the folder currently open, stated in words
 * so the user can see where it lands. Imports are copied byte-for-byte before
 * they are queued; nothing points back at another app's document.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateSheet(
    rootName: String,
    folderPath: String,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onCreate: (isFolder: Boolean, fullName: String, content: String) -> Unit,
    onImport: () -> Unit,
) {
    var mode by remember { mutableStateOf("file") }
    var baseName by remember { mutableStateOf("") }
    var extension by remember { mutableStateOf("") }
    var customExtension by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }

    val presets = listOf("", ".txt", ".md", ".docx", ".xlsx", ".pptx", ".pdf", ".json", ".csv")
    val normalizedExtension = NewItemName.extension(extension, customExtension)
    val fullName = NewItemName.compose(baseName, extension, customExtension)
    val folder = mode == "folder"
    val importing = mode == "import"
    val candidateName = if (folder) baseName.trim() else fullName
    val nameProblem = if (baseName.isBlank() || importing) null else NewItemName.problem(candidateName, folder)
    val duplicateName = !importing && candidateName.isNotBlank() && existingNames.any { it.equals(candidateName, ignoreCase = true) }
    val canCreate = importing || (baseName.isNotBlank() && nameProblem == null && !duplicateName)
    val textLike = normalizedExtension.lowercase() in
        setOf("", ".txt", ".md", ".markdown", ".json", ".xml", ".csv", ".log")
    val templateLabel = if (!folder) DocumentTemplates.labelForName(fullName) else null
    val nameFocus = rememberTypingFocus(!importing)
    val customExtensionFocus = rememberTypingFocus(extension == "custom" && !importing && !folder)

    fun submit() {
        when {
            importing -> onImport()
            folder -> onCreate(true, baseName.trim(), "")
            else -> onCreate(false, fullName, content)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DocColors.Elevated,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                "New on your PC",
                style = MaterialTheme.typography.headlineSmall,
                color = DocColors.Foreground,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "In $rootName" + (if (folderPath.isBlank()) "" else " / $folderPath") +
                    ". It is saved on this phone first and created on the PC when it confirms — offline is fine.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            Spacer(Modifier.height(16.dp))

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chip(
                    text = "File",
                    active = mode == "file",
                    icon = DocIconKind.Document,
                    onClick = { mode = "file" },
                )
                Chip(
                    text = "Folder",
                    active = folder,
                    icon = DocIconKind.Folder,
                    onClick = { mode = "folder" },
                )
                Chip(
                    text = "Import",
                    active = importing,
                    icon = DocIconKind.Cloud,
                    onClick = { mode = "import" },
                )
            }
            Spacer(Modifier.height(14.dp))

            if (!importing) OutlinedTextField(
                value = baseName,
                onValueChange = { baseName = it },
                label = { Text(if (folder) "Folder name" else "File name") },
                placeholder = { Text(if (folder) "Invoices" else "Report") },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onDone = { if (canCreate) submit() },
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
            )

            if (!importing && !folder) {
                Spacer(Modifier.height(12.dp))
                SectionLabel("Extension")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    presets.forEach { preset ->
                        Chip(
                            text = if (preset.isEmpty()) "None" else preset,
                            active = extension == preset,
                            onClick = { extension = preset },
                        )
                    }
                    Chip(
                        text = "Custom",
                        active = extension == "custom",
                        onClick = { extension = "custom" },
                    )
                }
                if (extension == "custom") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customExtension,
                        onValueChange = { customExtension = it },
                        label = { Text("Any extension") },
                        placeholder = { Text(".docx") },
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onDone = { if (canCreate) submit() },
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(customExtensionFocus),
                    )
                }
            }

            if (importing) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Choose files from this phone. Each is copied into DocWorkspace first, so the import still survives " +
                        "if the original disappears. Large files resume from the bytes your PC has confirmed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Nothing is claimed as created until Windows confirms it.",
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Foreground,
                )
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        folder && baseName.isBlank() -> "Name the folder to create it"
                        folder -> "Folder: $baseName"
                        baseName.isBlank() -> "Name the file to create it"
                        else -> "Will be created as \"$fullName\""
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (baseName.isBlank()) DocColors.Muted else DocColors.Foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (duplicateName) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Something with this name is already in this folder. Choose another name instead of waiting for the PC to refuse it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
                if (nameProblem != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        nameProblem,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Danger,
                    )
                }
            }

            if (!importing && !folder && !textLike) {
                Spacer(Modifier.height(10.dp))
                Text(
                    if (templateLabel != null) {
                        "Creates a valid blank $templateLabel. After it reaches the PC, open it from Files to edit it in an app that understands the format."
                    } else {
                        "Creates an empty file with this extension. Some apps may refuse it until it contains data in the format they expect."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
            }

            if (!importing && !folder && textLike) {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Start with some text (optional)") },
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            }
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuietButton("Cancel", onClick = onDismiss)
                Spacer(Modifier.weight(1f))
                PrimaryButton(
                    text = when {
                        importing -> "Choose files"
                        folder -> "Create folder"
                        else -> "Create file"
                    },
                    enabled = canCreate,
                    icon = DocIconKind.Plus,
                    onClick = { submit() },
                )
            }
        }
    }
}
