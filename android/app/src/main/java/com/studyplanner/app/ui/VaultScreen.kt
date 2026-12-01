package com.studyplanner.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.studyplanner.app.ai.local.Prompts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.studyplanner.app.data.VaultItem
import com.studyplanner.app.vault.VaultFilter
import com.studyplanner.app.vault.VaultKind
import com.studyplanner.app.vault.VaultKinds
import com.studyplanner.app.vault.VaultSort
import kotlinx.coroutines.launch

/**
 * The vault, laid out like a gallery: images and videos as thumbnails, notes with their opening lines, other files as
 * tiles, with filters by type and a sort order. Tapping an image opens a full-screen viewer (swipe between images,
 * pinch or double-tap to zoom), tapping a note opens it to read and edit, and tapping anything else shows what can be
 * done with it. Long-pressing starts a selection, to export or delete several at once. Everything shown is decrypted
 * into memory only.
 */
@Composable
fun VaultScreen(vm: MainViewModel, onOpenCamera: () -> Unit, modifier: Modifier) {
    val items by vm.vaultItems.collectAsStateValue()
    val adding by vm.vaultAdding.collectAsStateValue()
    var filter by rememberSaveable { mutableStateOf(VaultFilter.All) }
    var sort by rememberSaveable { mutableStateOf(VaultSort.Newest) }
    var sortMenu by remember { mutableStateOf(false) }
    val shown = remember(items, filter, sort) { VaultKinds.arrange(items, filter, sort) }
    val counts = remember(items) { VaultKinds.counts(items) }
    // The viewer swipes through the images among what's shown, in the same order.
    val images = remember(shown) { shown.filter { VaultKinds.kindOf(it) == VaultKind.Image } }

    var viewing by remember { mutableStateOf<VaultItem?>(null) }
    var actionsFor by remember { mutableStateOf<VaultItem?>(null) }
    var confirmDelete by remember { mutableStateOf<VaultItem?>(null) }
    var pendingExport by remember { mutableStateOf<VaultItem?>(null) }
    // The note open in the editor: Note(null) is a new one.
    var editing by remember { mutableStateOf<NoteTarget?>(null) }

    // Several items picked with a long press, to export or delete together.
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    val selecting = selected.isNotEmpty()
    LaunchedEffect(items) {
        val ids = items.map { it.id }.toSet()
        if (!ids.containsAll(selected)) selected = selected intersect ids
    }
    BackHandler(enabled = selecting) { selected = emptySet() }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    fun selectedItems() = items.filter { it.id in selected }
    fun toggle(item: VaultItem) {
        selected = if (item.id in selected) selected - item.id else selected + item.id
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importFiles(uris)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val item = pendingExport
        pendingExport = null
        if (uri != null && item != null) {
            vm.exportItem(item, uri) { ok -> scope.launch { snackbar.showSnackbar(if (ok) "Exported ${item.name}" else "Couldn't export ${item.name}") } }
        }
    }
    fun export(item: VaultItem) {
        pendingExport = item
        vm.expectPickerTrip()
        exportLauncher.launch(item.name)
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val chosen = selectedItems()
        if (folder != null && chosen.isNotEmpty()) {
            vm.exportItemsToFolder(chosen, folder) { n ->
                if (n == chosen.size) selected = emptySet()
                scope.launch {
                    snackbar.showSnackbar(
                        when (n) {
                            chosen.size -> if (n == 1) "Exported 1 item" else "Exported $n items"
                            0 -> "Couldn't export them"
                            else -> "Exported $n of ${chosen.size}. The rest are still selected."
                        },
                    )
                }
            }
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (selecting) {
                SelectionBar(
                    count = selected.size,
                    allSelected = shown.isNotEmpty() && shown.all { it.id in selected },
                    onClose = { selected = emptySet() },
                    onSelectAll = { selected = selected + shown.map { it.id } },
                    onExport = { vm.expectPickerTrip(); folderLauncher.launch(null) },
                    onDelete = { confirmDeleteSelected = true },
                )
            }
        },
        floatingActionButton = {
            if (!selecting) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SmallFloatingActionButton(onClick = { editing = NoteTarget(null) }, containerColor = Bento.Mint, contentColor = Bento.Ink) {
                    Icon(Icons.Default.EditNote, contentDescription = "Write a note")
                }
                SmallFloatingActionButton(onClick = onOpenCamera, containerColor = Bento.Lemon, contentColor = Bento.Ink) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = "Take a photo or video")
                }
                FloatingActionButton(
                    onClick = { vm.expectPickerTrip(); importLauncher.launch(arrayOf("*/*")) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) { Icon(Icons.Default.Add, contentDescription = "Add files") }
            }
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.padding(inner).fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "header") {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BentoHeader("Vault", if (items.size == 1) "1 item" else "${items.size} items")
                    Text(
                        "Encrypted on this phone. Only you can open it.",
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            VaultFilter.entries.forEach { f ->
                                Pill("${f.label} ${counts[f] ?: 0}", selected = filter == f, onClick = { filter = f }, hPad = 13.dp)
                            }
                        }
                        Box {
                            IconButton(onClick = { sortMenu = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort: ${sort.label}")
                            }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                VaultSort.entries.forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text(s.label, fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal) },
                                        onClick = { sort = s; sortMenu = false },
                                    )
                                }
                            }
                        }
                    }
                    if (adding > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                if (adding == 1) "Adding 1 file…" else "Adding $adding files…",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    Text(
                        when {
                            items.isEmpty() -> "The vault is empty. Tap + to add images or files, the camera to take a photo or video straight into the vault, or the pen to write a note."
                            else -> "No ${filter.label.lowercase()} in the vault."
                        },
                        Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(shown, key = { it.id }) { item ->
                VaultCell(
                    vm, item,
                    selected = if (selecting) item.id in selected else null,
                    onOpen = {
                        when {
                            selecting -> toggle(item)
                            VaultKinds.kindOf(item) == VaultKind.Image -> viewing = item
                            VaultKinds.kindOf(item) == VaultKind.Note -> editing = NoteTarget(item)
                            else -> actionsFor = item
                        }
                    },
                    onLongPress = { toggle(item) },
                )
            }
        }
    }

    // Deleting the last image (or filtering images out) closes the viewer.
    LaunchedEffect(images.isEmpty()) { if (images.isEmpty()) viewing = null }
    viewing?.let { start ->
        if (images.isNotEmpty()) {
            ImageViewer(
                vm, images, startIndex = images.indexOfFirst { it.id == start.id }.coerceAtLeast(0),
                onClose = { viewing = null },
                onExport = ::export,
                onDelete = { confirmDelete = it },
            )
        }
    }
    actionsFor?.let { item ->
        ItemActions(
            item,
            onView = if (VaultKinds.kindOf(item) == VaultKind.Image) ({ actionsFor = null; viewing = item }) else null,
            onExport = { actionsFor = null; export(item) },
            onDelete = { actionsFor = null; confirmDelete = item },
            onDismiss = { actionsFor = null },
        )
    }
    editing?.let { target ->
        NoteEditor(
            vm, target.item,
            onClose = { editing = null },
            onDelete = target.item?.let { item -> { editing = null; confirmDelete = item } },
            onSaveFailed = { scope.launch { snackbar.showSnackbar("Couldn't save the note") } },
        )
    }
    if (confirmDeleteSelected) {
        val n = selected.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text(if (n == 1) "Delete 1 item?" else "Delete $n items?") },
            text = { Text("They're removed from the vault for good. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSelected = false
                    vm.deleteVaultItems(selectedItems())
                    selected = emptySet()
                    scope.launch { snackbar.showSnackbar(if (n == 1) "Deleted 1 item" else "Deleted $n items") }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") } },
        )
    }
    confirmDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${item.name}?") },
            text = { Text("It's removed from the vault for good. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    vm.deleteVaultItem(item)
                    scope.launch { snackbar.showSnackbar("Deleted ${item.name}") }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** Which note the editor has open; [item] is null for a new note. */
private data class NoteTarget(val item: VaultItem?)

/** The bar shown in place of nothing while items are selected. */
@Composable
private fun SelectionBar(
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp))
            .background(Bento.Lemon).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Stop selecting", tint = Bento.Ink) }
        Text("$count selected", Modifier.weight(1f), color = Bento.Ink, fontWeight = FontWeight.ExtraBold)
        if (!allSelected) IconButton(onClick = onSelectAll) { Icon(Icons.Default.SelectAll, contentDescription = "Select all shown", tint = Bento.Ink) }
        IconButton(onClick = onExport) { Icon(Icons.Default.Download, contentDescription = "Export to a folder", tint = Bento.Ink) }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Bento.Ink) }
    }
}

/**
 * One square in the grid: an image's or video's thumbnail, a note's opening lines, or a tile naming the file.
 * [selected] is null when not selecting, else whether this one is picked.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultCell(vm: MainViewModel, item: VaultItem, selected: Boolean?, onOpen: () -> Unit, onLongPress: () -> Unit) {
    val kind = VaultKinds.kindOf(item)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(if (kind == VaultKind.Note) Bento.Mint else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress, onClickLabel = "Open ${item.name}", onLongClickLabel = "Select"),
    ) {
        val thumb = if (kind == VaultKind.Image || kind == VaultKind.Video) {
            produceState(vm.cachedThumbnail(item), item.id) { if (value == null) value = vm.thumbnail(item) }.value
        } else {
            null
        }
        when {
            thumb != null -> {
                Image(thumb.asImageBitmap(), contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (kind == VaultKind.Video) {
                    Icon(
                        Icons.Default.PlayCircle, contentDescription = null, tint = Color.White,
                        modifier = Modifier.align(Alignment.Center).size(36.dp),
                    )
                }
            }
            kind == VaultKind.Image -> Icon(
                Icons.Default.Image, contentDescription = item.name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center),
            )
            kind == VaultKind.Note -> {
                // Keyed by the file, which changes on every save, so an edited note shows its new opening at once.
                val preview = produceState<String?>(null, item.encPath) { value = vm.cachedNotePreview(item) ?: vm.notePreview(item) }.value
                val lines = preview?.trim()?.lines().orEmpty()
                Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        lines.firstOrNull()?.ifBlank { null } ?: "Note",
                        Modifier.padding(end = if (selected != null) 22.dp else 0.dp),
                        color = Bento.Ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        lines.drop(1).joinToString("\n").trim(),
                        Modifier.weight(1f),
                        color = Bento.Ink.copy(alpha = 0.75f), style = MaterialTheme.typography.labelSmall,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(agoText(item.addedAt), color = Bento.Ink.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
            else -> Column(Modifier.fillMaxSize().padding(10.dp)) {
                Icon(
                    if (kind == VaultKind.Video) Icons.Default.PlayCircle else Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = if (kind == VaultKind.Video) Bento.Coral else Bento.Blue,
                )
                Spacer(Modifier.weight(1f))
                val ext = VaultKinds.extensionOf(item.name)
                if (ext.isNotEmpty()) Text(ext.uppercase(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold)
                Text(item.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(formatSize(item.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (selected != null) {
            if (selected) Box(Modifier.fillMaxSize().background(Bento.Lemon.copy(alpha = 0.35f)))
            Icon(
                if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = if (selected) "Selected" else "Not selected",
                tint = if (selected) Bento.Ink else Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                    .clip(CircleShape).background(if (selected) Bento.Lemon else Color.Black.copy(alpha = 0.35f)),
            )
        }
    }
}

/**
 * A note, full screen, to read and edit. The first line is its title. It is decrypted into memory to show and saved,
 * encrypted, when closed (back or the close button) if anything changed. A new note left empty isn't kept.
 */
@Composable
private fun NoteEditor(
    vm: MainViewModel,
    item: VaultItem?,
    onClose: () -> Unit,
    onDelete: (() -> Unit)?,
    onSaveFailed: () -> Unit,
) {
    // null until the note is decrypted; a new note starts empty at once.
    var original by remember(item?.id) { mutableStateOf(if (item == null) "" else null) }
    var text by remember(item?.id) { mutableStateOf("") }
    var unreadable by remember(item?.id) { mutableStateOf(false) }
    LaunchedEffect(item?.id) {
        if (item == null) return@LaunchedEffect
        val loaded = vm.readNote(item)
        if (loaded == null) unreadable = true else { original = loaded; text = loaded }
    }
    var closed by remember(item?.id) { mutableStateOf(false) }
    fun close() {
        closed = true
        val before = original
        if (before != null && text != before) vm.saveNote(item, text) { ok -> if (!ok) onSaveFailed() }
        onClose()
    }
    // The editor can also vanish without being closed: the app locks when it leaves the screen, or on a shake. The
    // text is saved then too (encrypting needs only the public key, so it works though the vault has just locked).
    val latestText by rememberUpdatedState(text)
    val latestOriginal by rememberUpdatedState(original)
    val latestClosed by rememberUpdatedState(closed)
    DisposableEffect(item?.id) {
        onDispose {
            val before = latestOriginal
            if (!latestClosed && before != null && latestText != before) vm.saveNoteOnLeave(item, latestText)
        }
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::close) { Icon(Icons.Default.Close, contentDescription = "Save and close") }
                Column(Modifier.weight(1f)) {
                    Text(if (item == null) "New note" else "Note", fontWeight = FontWeight.Bold)
                    Text(
                        "Encrypted in the vault · first line is the title",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onDelete != null) IconButton(onClick = { closed = true; onDelete() }) { Icon(Icons.Default.Delete, contentDescription = "Delete note") }
            }
            // The note's words go to the model on this phone and nowhere else; the answer lives only in this editor.
            val aiOn by vm.aiNotesOn.collectAsStateValue()
            if (aiOn && original != null && !unreadable) NoteAiBar(vm, text)
            when {
                unreadable -> Text("This note couldn't be opened.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error)
                original == null -> CircularProgressIndicator(Modifier.padding(20.dp))
                else -> {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { if (item == null) focus.requestFocus() }
                    BasicTextField(
                        value = text,
                        onValueChange = { if (it.length <= MAX_NOTE_CHARS) text = it },
                        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp).focusRequester(focus)
                            .navigationBarsPadding(),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        decorationBox = { field ->
                            if (text.isEmpty()) {
                                Text("Title\nWrite anything. Only you can open it.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            field()
                        },
                    )
                }
            }
        }
    }
}

/**
 * Summarize / Ask about this note, shown in the note editor only when the on-phone AI and its notes helper are on. The note's
 * text is handed to the model from memory as it stands in the editor; the answer is kept only in [AiRun], which ends with the
 * editor (and with the lock), and nothing is stored or logged.
 */
@Composable
private fun NoteAiBar(vm: MainViewModel, noteText: String) {
    val run = rememberAiRun(vm)
    var asking by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { run.start(Prompts.note(noteText)) }, enabled = noteText.isNotBlank() && !run.loading) { Text("Summarize") }
            TextButton(onClick = { asking = !asking }, enabled = noteText.isNotBlank()) { Text("Ask about this note") }
        }
        if (asking) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassField(question, { question = it }, "Your question", Modifier.weight(1f))
                Button(
                    onClick = { run.start(Prompts.askNote(noteText, question)); asking = false },
                    enabled = question.isNotBlank() && noteText.isNotBlank() && !run.loading,
                ) { Text("Ask") }
            }
        }
        Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) { AiAnswer(run) }
    }
}

/** What can be done with an item: view (images), export, delete. */
@Composable
private fun ItemActions(item: VaultItem, onView: (() -> Unit)?, onExport: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Text(
                "${formatSize(item.sizeBytes)} · added ${agoText(item.addedAt)}" +
                    if (VaultKinds.kindOf(item) == VaultKind.Image) "" else "\nOpen it in another app by exporting a copy.",
            )
        },
        confirmButton = {
            Row {
                if (onView != null) TextButton(onClick = onView) { Text("View") }
                TextButton(onClick = onExport) { Text("Export") }
            }
        },
        dismissButton = { TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
    )
}

/** Full-screen images: swipe between them, pinch or double-tap to zoom. */
@Composable
private fun ImageViewer(
    vm: MainViewModel,
    images: List<VaultItem>,
    startIndex: Int,
    onClose: () -> Unit,
    onExport: (VaultItem) -> Unit,
    onDelete: (VaultItem) -> Unit,
) {
    val pager = rememberPagerState(initialPage = startIndex) { images.size }
    var zoomed by remember { mutableStateOf(false) }
    // Edge to edge, so the black reaches behind the status bar like a gallery's viewer.
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                pager,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = !zoomed,
                key = { images[it].id },
            ) { page ->
                ZoomableImage(vm, images[page], onZoomChange = { if (page == pager.currentPage) zoomed = it })
            }
            val current = images.getOrNull(pager.currentPage)
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().background(Color.Black.copy(alpha = 0.45f)).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(current?.name.orEmpty(), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    Text("${pager.currentPage + 1} of ${images.size}", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                }
                if (current != null) {
                    IconButton(onClick = { onExport(current) }) { Icon(Icons.Default.Download, contentDescription = "Export", tint = Color.White) }
                    IconButton(onClick = { onDelete(current) }) { Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.White) }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(vm: MainViewModel, item: VaultItem, onZoomChange: (Boolean) -> Unit) {
    // The thumbnail shows at once; the full image replaces it when decrypted.
    val bitmap: Bitmap? by produceState(vm.cachedThumbnail(item), item.id) { vm.fullImage(item)?.let { value = it } }
    var scale by remember(item.id) { mutableFloatStateOf(1f) }
    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(scale > 1f) { onZoomChange(scale > 1f) }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(item.id) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = DOUBLE_TAP_ZOOM
                })
            }
            .pointerInput(item.id) {
                // Pinch zooms; one finger pans only while zoomed in, so at normal size a swipe goes to the pager.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers > 1 || scale > 1f) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                            val maxX = size.width * (scale - 1f) / 2f
                            val maxY = size.height * (scale - 1f) / 2f
                            val moved = offset + event.calculatePan()
                            offset = if (scale <= 1f) Offset.Zero else Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val shown = bitmap
        if (shown != null) {
            Image(
                shown.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
        } else {
            CircularProgressIndicator(color = Color.White)
        }
    }
}

private const val DOUBLE_TAP_ZOOM = 2.5f
// Kept well under what the vault reads back for a note (VaultFileStore.MAX_NOTE_BYTES), even in 4-byte characters.
private const val MAX_NOTE_CHARS = 200_000
private const val MAX_ZOOM = 5f
