package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.NewItemName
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
                op.fileName.ifBlank { "New item" },
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                destination,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (op.state) {
                    "QUEUED" -> "Waiting for the PC"
                    "SYNCING" -> "Creating on the PC…"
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
            }
        }
        if (op.state == "FAILED") {
            QuietButton("Retry", onClick = onRetry)
            IconAction(
                icon = DocIconKind.Close,
                label = "Discard this failed creation",
                onClick = onDiscard,
            )
        }
    }
}

/**
 * Name + extension + optional starting text. The destination is always the
 * folder currently open, stated in words so the user can see where it lands.
 * Extensions are free text: .pdf, .txt, .md or anything else.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateSheet(
    rootName: String,
    folderPath: String,
    onDismiss: () -> Unit,
    onCreate: (isFolder: Boolean, fullName: String, content: String) -> Unit,
) {
    var folder by remember { mutableStateOf(false) }
    var baseName by remember { mutableStateOf("") }
    var extension by remember { mutableStateOf("") }
    var customExtension by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }

    val presets = listOf("", ".txt", ".md", ".pdf", ".json", ".csv")
    val normalizedExtension = NewItemName.extension(extension, customExtension)
    val fullName = NewItemName.compose(baseName, extension, customExtension)
    val nameProblem = if (baseName.isBlank()) null else NewItemName.problem(fullName, folder)
    val canCreate = baseName.isNotBlank() && nameProblem == null
    val textLike = normalizedExtension.lowercase() in
        setOf("", ".txt", ".md", ".markdown", ".json", ".xml", ".csv", ".log")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DocColors.Elevated,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(
                    text = "File",
                    active = !folder,
                    icon = DocIconKind.Document,
                    onClick = { folder = false },
                )
                Chip(
                    text = "Folder",
                    active = folder,
                    icon = DocIconKind.Folder,
                    onClick = { folder = true },
                )
            }
            Spacer(Modifier.height(14.dp))

            OutlinedTextField(
                value = baseName,
                onValueChange = { baseName = it },
                label = { Text(if (folder) "Folder name" else "File name") },
                placeholder = { Text(if (folder) "Invoices" else "Report") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (!folder) {
                Spacer(Modifier.height(12.dp))
                SectionLabel("Extension")
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(presets) { preset ->
                        Chip(
                            text = if (preset.isEmpty()) "None" else preset,
                            active = extension == preset,
                            onClick = { extension = preset },
                        )
                    }
                    item {
                        Chip(
                            text = "Custom",
                            active = extension == "custom",
                            onClick = { extension = "custom" },
                        )
                    }
                }
                if (extension == "custom") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customExtension,
                        onValueChange = { customExtension = it },
                        label = { Text("Any extension") },
                        placeholder = { Text(".docx") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                if (folder) "Folder: $baseName" else "Will be created as \"$fullName\"",
                style = MaterialTheme.typography.labelLarge,
                color = DocColors.Foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (nameProblem != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    nameProblem,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Danger,
                )
            }

            if (!folder && textLike) {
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

            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuietButton("Cancel", onClick = onDismiss)
                Spacer(Modifier.weight(1f))
                PrimaryButton(
                    text = if (folder) "Create folder" else "Create file",
                    enabled = canCreate,
                    icon = DocIconKind.Plus,
                    onClick = {
                        if (folder) onCreate(true, baseName.trim(), "") else onCreate(false, fullName, content)
                    },
                )
            }
        }
    }
}
