package com.studyplanner.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.studyplanner.app.data.VaultItem

@Composable
fun VaultScreen(vm: MainViewModel, onOpenCamera: () -> Unit, modifier: Modifier) {
    val items by vm.vaultItems.collectAsStateValue()
    // The image being shown, decrypted in memory only. A failed decode shows the "couldn't open" card.
    var viewing by remember { mutableStateOf<Bitmap?>(null) }
    var viewFailed by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<VaultItem?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) vm.importFiles(uris) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val item = pendingExport
        if (uri != null && item != null) vm.exportItem(item, uri) {}
        pendingExport = null
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SmallFloatingActionButton(
                    onClick = onOpenCamera,
                    containerColor = Bento.Lemon,
                    contentColor = Bento.Ink,
                ) { Icon(Icons.Default.PhotoCamera, contentDescription = "Take a photo") }
                FloatingActionButton(
                    onClick = { vm.expectPickerTrip(); importLauncher.launch(arrayOf("*/*")) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) { Icon(Icons.Default.Add, contentDescription = "Add files") }
            }
        },
    ) { inner ->
        LazyColumn(
            Modifier.padding(inner).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ScreenTitle("Vault", "Encrypted on this phone. Images open here; other files can be exported.")
            }
            if (items.isEmpty()) {
                item {
                    Text(
                        "Vault is empty. Tap + to add images or files, or the camera to take a photo straight into the vault.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(items, key = { it.id }) { item ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (item.isImage) Icons.Default.Image else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(item.name, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(
                                formatSize(item.sizeBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (item.isImage) {
                            IconButton(onClick = { vm.openImage(item) { b -> viewing = b; viewFailed = b == null } }) {
                                Icon(Icons.Default.Visibility, contentDescription = "View")
                            }
                        }
                        IconButton(onClick = { pendingExport = item; vm.expectPickerTrip(); exportLauncher.launch(item.name) }) {
                            Icon(Icons.Default.Download, contentDescription = "Export")
                        }
                        IconButton(onClick = { vm.deleteVaultItem(item) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                }
            }
        }
    }

    if (viewing != null || viewFailed) {
        ImageViewerDialog(viewing) {
            viewing = null
            viewFailed = false
        }
    }
}

@Composable
private fun ImageViewerDialog(bitmap: Bitmap?, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        GlassCard {
            if (bitmap != null) {
                Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.padding(8.dp))
            } else {
                Text("Couldn't open image", Modifier.padding(24.dp))
            }
        }
    }
}
