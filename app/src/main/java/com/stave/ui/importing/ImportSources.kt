package com.stave.ui.importing

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.domain.model.SourceType
import com.stave.ui.components.SubtleText
import com.stave.ui.components.staveFieldColors

/** Ways into the library. SCREEN is handled by the caller (it starts the capture overlay). Backup restore joins in its own phase. */
/** The + menu's choices. WRITE starts a new score in the notation editor rather than importing. */
enum class ImportKind { CAMERA, PHOTOS, FILES, LINK, SCREEN, WRITE }

class ImportLauncher internal constructor(private val open: (ImportKind) -> Unit) {
    fun launch(kind: ImportKind) = open(kind)
}

/**
 * Owns the system pickers and the small dialogs around them (combine-or-separate, paste a link).
 * Each finished pick becomes an [ImportRequest] handed to [onRequest].
 */
@Composable
fun rememberImportLauncher(onRequest: (ImportRequest) -> Unit, onError: (String) -> Unit): ImportLauncher {
    val context = LocalContext.current
    // Several images picked at once: ask whether they're one piece or many.
    var pendingImages by remember { mutableStateOf<List<Uri>?>(null) }
    // Gallery photos are trimmed to the music; picked image files are kept as they are.
    var pendingCrop by remember { mutableStateOf(false) }
    var askingLink by rememberSaveable { mutableStateOf(false) }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)) { uris ->
        when {
            uris.isEmpty() -> Unit
            uris.size == 1 -> onRequest(request(uris, autoCrop = true))
            else -> { pendingImages = uris; pendingCrop = true }
        }
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val allImages = uris.all { context.contentResolver.getType(it)?.startsWith("image/") == true }
        if (allImages && uris.size > 1) { pendingImages = uris; pendingCrop = false } else onRequest(request(uris))
    }
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages?.map { it.imageUri }.orEmpty()
        if (pages.isNotEmpty()) onRequest(request(pages, combine = true, type = SourceType.CAMERA))
    }

    pendingImages?.let { uris ->
        CombineDialog(
            count = uris.size,
            onCombine = { pendingImages = null; onRequest(request(uris, combine = true, autoCrop = pendingCrop)) },
            onSeparate = { pendingImages = null; onRequest(request(uris, autoCrop = pendingCrop)) },
            onDismiss = { pendingImages = null },
        )
    }
    if (askingLink) {
        LinkDialog(
            onDismiss = { askingLink = false },
            onImport = { url -> askingLink = false; onRequest(ImportRequest(listOf(ImportSource(url, isUrl = true)))) },
        )
    }

    return remember(context) {
        ImportLauncher { kind ->
            try {
                when (kind) {
                    ImportKind.PHOTOS -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    // .stave files (setlists, backups) usually arrive as zip or octet-stream.
                    ImportKind.FILES -> documents.launch(arrayOf("application/pdf", "image/*", "application/zip", "application/octet-stream", "application/vnd.recordare.musicxml+xml", "application/vnd.recordare.musicxml", "application/xml", "text/xml", "audio/midi", "audio/x-midi", "audio/mid"))
                    ImportKind.LINK -> askingLink = true
                    ImportKind.CAMERA -> startScanner(context, onError) { sender -> scanner.launch(IntentSenderRequest.Builder(sender).build()) }
                    ImportKind.SCREEN, ImportKind.WRITE -> Unit // handled by the library screen
                }
            } catch (e: ActivityNotFoundException) {
                onError("No app on this device can do that")
            }
        }
    }
}

private fun request(uris: List<Uri>, combine: Boolean = false, type: SourceType? = null, autoCrop: Boolean = false) =
    ImportRequest(uris.map { ImportSource(it.toString()) }, combine = combine, sourceType = type, autoCrop = autoCrop)

private fun startScanner(context: Context, onError: (String) -> Unit, launch: (android.content.IntentSender) -> Unit) {
    val activity = context as? Activity ?: return onError("The scanner needs an open window")
    val options = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setPageLimit(MAX_PICK)
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        // Full mode: edge detection, perspective fix, crop, rotate, and cleanup filters
        // (including black and white) before the pages come back.
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        .build()
    GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
        .addOnSuccessListener { launch(it) }
        .addOnFailureListener { onError("The camera scanner isn't available. It needs Google Play services.") }
}

@Composable
private fun CombineDialog(count: Int, onCombine: () -> Unit, onSeparate: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$count images", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                "Are these pages of one piece, or separate pieces? You can reorder pages before saving.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = { TextButton(onClick = onCombine) { Text("One score, $count pages") } },
        dismissButton = { TextButton(onClick = onSeparate) { Text("$count scores") } },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

@Composable
private fun LinkDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    val context = LocalContext.current
    var url by rememberSaveable { mutableStateOf("") }
    val valid = url.trim().let { (it.startsWith("http://") || it.startsWith("https://")) && it.length > 10 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import from a link", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text("Paste the address of a PDF or image. Stave downloads its own copy.", style = SubtleText)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    singleLine = true,
                    placeholder = { Text("https://…") },
                    shape = MaterialTheme.shapes.small,
                    colors = staveFieldColors(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (valid) onImport(url.trim()) }),
                    trailingIcon = {
                        IconButton(onClick = {
                            val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                            clip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.let { url = it }
                        }) { Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onImport(url.trim()) }, enabled = valid) { Text("Download") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}

private const val MAX_PICK = 100
