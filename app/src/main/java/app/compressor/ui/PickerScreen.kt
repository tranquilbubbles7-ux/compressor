package app.compressor.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Abc
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import coil.ImageLoader
import coil.compose.AsyncImage
import app.compressor.GalleryPicker
import app.compressor.PickKind
import app.compressor.LibraryItem
import app.compressor.MediaLibrary
import app.compressor.Originals
import app.compressor.Thumbnail
import app.compressor.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Folder id meaning "every photo/video", like the gallery's Pictures tab. */
private const val ALL = "\u0000all"

private enum class PickerSort(val label: String) { NEWEST("Newest first"), OLDEST("Oldest first"), LARGEST("Largest first") }

/**
 * In-app photo/video picker: folders, the size of every file on its thumbnail, multi-select,
 * and a running total of what is selected.
 */
@Composable
fun PickerScreen(
    kind: PickKind,
    imageLoader: ImageLoader,
    onDone: (List<Uri>) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    // Android's files view is available from the header, with the phone's own gallery app in its side menu.
    val pickGallery = rememberLauncherForActivityResult(GalleryPicker.Contract()) { if (it.isNotEmpty()) onDone(it) }
    val pickVisual = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) onDone(it) }
    val onUseGalleryApp = {
        val intent = GalleryPicker.intent(context, kind)
        try {
            if (intent != null) pickGallery.launch(intent) else throw ActivityNotFoundException()
        } catch (_: ActivityNotFoundException) {
            pickVisual.launch(
                PickVisualMediaRequest(
                    when (kind) {
                        PickKind.VIDEOS -> ActivityResultContracts.PickVisualMedia.VideoOnly
                        PickKind.GIFS -> ActivityResultContracts.PickVisualMedia.SingleMimeType("image/gif")
                        PickKind.PHOTOS -> ActivityResultContracts.PickVisualMedia.ImageOnly
                    }
                )
            )
        }
    }
    val onBrowseFiles = {
        try {
            pickGallery.launch(GalleryPicker.filesIntent(context, kind))
        } catch (_: ActivityNotFoundException) {
            onUseGalleryApp()
        }
    }
    var allowed by remember { mutableStateOf(Originals.hasReadPermission(context)) }
    var asked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = Originals.hasReadPermission(context)
        asked = true
    }
    LaunchedEffect(Unit) { if (!allowed) permission.launch(Originals.READ_PERMISSIONS) }

    var items by remember { mutableStateOf<List<LibraryItem>?>(null) }
    LaunchedEffect(allowed) {
        if (allowed) items = withContext(Dispatchers.IO) { MediaLibrary.load(context, kind) }
    }
    // Album order: the usual one, or largest total size first. Remembered between visits.
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var largestAlbums by remember { mutableStateOf(prefs.getBoolean("picker_largest_albums", false)) }
    val folders = remember(items, largestAlbums) {
        val usual = items?.let(MediaLibrary::folders).orEmpty()
        if (largestAlbums) usual.sortedByDescending { it.totalSize } else usual
    }
    // null = album list (the default view); otherwise the open album, or ALL.
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(PickerSort.NEWEST) }
    val selected = remember { mutableStateListOf<Uri>() }
    // Index into the open album's items of the file shown full screen, if any.
    var viewing by remember { mutableStateOf<Int?>(null) }
    val sizes = remember(items) { items.orEmpty().associate { it.uri to it.size } }

    // Search by file name inside the open album.
    var searchingItems by rememberSaveable { mutableStateOf(false) }
    var itemQuery by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val itemSearch = itemQuery.text.trim()

    val shown = remember(items, folderId, sort, itemSearch) {
        val inFolder = if (folderId == null) emptyList() else items.orEmpty().filter {
            (folderId == ALL || it.folderId == folderId) && (itemSearch.isEmpty() || it.name.contains(itemSearch, ignoreCase = true))
        }
        when (sort) {
            PickerSort.NEWEST -> inFolder
            PickerSort.OLDEST -> inFolder.reversed()
            PickerSort.LARGEST -> inFolder.sortedByDescending { it.size }
        }
    }

    // Back closes a search first, then returns from an open album to the album list, then leaves the picker.
    var searching by rememberSaveable { mutableStateOf(false) }
    // Kept as a TextFieldValue so the cursor position survives opening an album and coming back.
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // Set when a search icon is tapped. A search that is merely shown again (back from an album) must not take the keyboard.
    var focusSearch by remember { mutableStateOf(false) }
    val openFolder = { id: String ->
        // An empty search is closed; one with text is still there on the way back.
        if (query.text.isBlank()) { searching = false; query = TextFieldValue() }
        folderId = id
    }
    val goBack = {
        when {
            searchingItems -> { searchingItems = false; itemQuery = TextFieldValue() }
            folderId != null -> folderId = null
            searching -> { searching = false; query = TextFieldValue() }
            else -> onCancel()
        }
    }
    BackHandler(onBack = goBack)
    val folderName = when (folderId) {
        null -> null
        ALL -> folderName(ALL, kind)
        else -> folders.firstOrNull { it.id == folderId }?.name ?: "Album"
    }

    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            // Header
            Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                if (folderId == null && searching) {
                    SearchField(query, { query = it }, "Search albums", focusSearch, { focusSearch = false }, Modifier.weight(1f))
                } else if (folderId != null && searchingItems) {
                    SearchField(itemQuery, { itemQuery = it }, "Search in ${folderName ?: "album"}", focusSearch, { focusSearch = false }, Modifier.weight(1f))
                } else {
                    Text(
                        folderName ?: kind.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { focusSearch = true; if (folderId == null) searching = true else searchingItems = true }) {
                        Icon(Icons.Filled.Search, if (folderId == null) "Search albums" else "Search by name")
                    }
                }
                // Album order toggle; the icon shows the order a tap switches to.
                if (folderId == null) IconButton(
                    onClick = {
                        largestAlbums = !largestAlbums
                        prefs.edit().putBoolean("picker_largest_albums", largestAlbums).apply()
                    },
                ) {
                    if (largestAlbums) Icon(Icons.Filled.Abc, "Sort albums by name", Modifier.size(36.dp)) // its letters only fill a small part of it
                    else Icon(Icons.Filled.SdStorage, "Sort albums by size")
                }
                var sortOpen by remember { mutableStateOf(false) }
                if (folderId != null) Box {
                    IconButton(onClick = { sortOpen = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                    DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                        PickerSort.entries.forEach { s ->
                            DropdownMenuItem(
                                text = { Text(s.label, fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal) },
                                onClick = { sort = s; sortOpen = false },
                            )
                        }
                    }
                }
                IconButton(onClick = onBrowseFiles) { Icon(Icons.Filled.FolderOpen, "Browse files") }
            }

            if (!allowed) {
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                    Text(
                        if (asked) "Allow access to your photos and videos."
                        else "Waiting for photo access…",
                    )
                    Spacer(Modifier.height(16.dp))
                    if (asked) {
                        Button(onClick = { permission.launch(Originals.READ_PERMISSIONS) }) { Text("Allow access") }
                        TextButton(onClick = onUseGalleryApp) { Text("Use gallery app instead") }
                    }
                }
                return@Column
            }
            val all = items
            if (all == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                return@Column
            }

            Box(Modifier.weight(1f)) {
                if (folderId == null) {
                    // Album list, like the gallery's Albums tab.
                    val selectedSet = selected.toSet()
                    val selectedPerFolder = remember(selectedSet, all) {
                        all.filter { it.uri in selectedSet }.groupingBy { it.folderId }.eachCount()
                    }
                    val q = query.text.trim()
                    val shownFolders = if (q.isEmpty()) folders else folders.filter { it.name.contains(q, ignoreCase = true) }
                    LazyVerticalGrid(
                        // A new order or search starts at the top, also once the search is deleted.
                        state = key(largestAlbums, q) { rememberLazyGridState() },
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (all.isNotEmpty() && q.isEmpty()) item(key = ALL) {
                            FolderTile(
                                name = folderName(ALL, kind),
                                count = all.size, totalSize = all.sumOf { it.size }, cover = all.first().uri,
                                selectedCount = selectedSet.size, imageLoader = imageLoader,
                            ) { openFolder(ALL) }
                        }
                        items(shownFolders, key = { it.id }) { f ->
                            FolderTile(
                                name = f.name, count = f.count, totalSize = f.totalSize, cover = f.cover,
                                selectedCount = selectedPerFolder[f.id] ?: 0, imageLoader = imageLoader,
                            ) { openFolder(f.id) }
                        }
                    }
                    if (q.isNotEmpty() && shownFolders.isEmpty()) {
                        Text("No albums match \"$q\".", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                    }
                    if (all.isEmpty()) {
                        Text(
                            "Nothing here. For limited access, tap the folder icon.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                } else {
                    // Tap toggles one item; long-press and drag selects (or unselects) a range, scrolling at the edges.
                    // A new sort order or search starts at the top; a kept state would follow the old first item to its new place.
                    val gridState = key(sort, itemSearch) { rememberLazyGridState() }
                    val haptics = LocalHapticFeedback.current
                    val drag = remember(shown, gridState) { DragSelect(gridState, shown, selected) }
                    LaunchedEffect(drag.autoScroll) {
                        while (drag.autoScroll != 0f) {
                            gridState.scrollBy(drag.autoScroll)
                            drag.update()
                            delay(16)
                        }
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        userScrollEnabled = !drag.active,
                        columns = GridCells.Fixed(4),
                        contentPadding = PaddingValues(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize().pointerInput(drag) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { if (drag.start(it)) haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onDrag = { change, _ ->
                                    change.consume()
                                    drag.move(change.position, size.height.toFloat(), 64.dp.toPx())
                                },
                                onDragEnd = { drag.end() },
                                onDragCancel = { drag.end() },
                            )
                        },
                    ) {
                        items(shown, key = { it.uri.toString() }) { item ->
                            val isSelected = item.uri in selected
                            Cell(
                                item, isSelected, selectionMode = selected.isNotEmpty(), imageLoader,
                                onOpen = { focusManager.clearFocus(); viewing = shown.indexOf(item) },
                            ) {
                                // A long-press already selected this item; don't let its release toggle it back.
                                if (drag.swallowTap) drag.swallowTap = false
                                else if (isSelected) selected.remove(item.uri) else selected.add(item.uri)
                            }
                        }
                    }
                    GridScrollbar(gridState, 4, Modifier.align(Alignment.TopEnd).padding(vertical = 2.dp))
                    if (itemSearch.isNotEmpty() && shown.isEmpty()) {
                        Text("No files match \"$itemSearch\".", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                    }
                }
            }

            // Selection bar
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${selected.size} selected", style = MaterialTheme.typography.titleSmall)
                        Text(
                            formatSize(selected.sumOf { sizes[it] ?: 0L }),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val allShownSelected = shown.isNotEmpty() && shown.all { it.uri in selected }
                    if (folderId != null) OutlinedButton(onClick = {
                        if (allShownSelected) selected.removeAll(shown.map { it.uri }.toSet())
                        else shown.forEach { if (it.uri !in selected) selected.add(it.uri) }
                    }, enabled = shown.isNotEmpty()) { Text(if (allShownSelected) "Unselect all" else "Select all") }
                    Button(onClick = { onDone(selected.toList()) }, enabled = selected.isNotEmpty()) { Text("Add") }
                }
            }
        }
        viewing?.let { start ->
            if (folderId != null && start in shown.indices) {
                ViewerScreen(
                    items = shown,
                    startIndex = start,
                    selected = selected,
                    onClose = { viewing = null },
                )
            } else viewing = null
        }
    }
}

/** The header's search box, with a button to clear it. Takes the keyboard when it appears only if [takeFocus]. */
@Composable
internal fun SearchField(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    hint: String,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    modifier: Modifier,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (takeFocus) { focus.requestFocus(); onFocusTaken() } }
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }), // results are already shown
        modifier = modifier.focusRequester(focus),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.text.isEmpty()) {
                    Text(
                        hint, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
    if (value.text.isNotEmpty()) IconButton(onClick = { onChange(TextFieldValue()); focus.requestFocus() }) { Icon(Icons.Filled.Close, "Clear search") }
}

private fun folderName(id: String, kind: PickKind) = if (id == ALL) kind.all else id

/** An album: rounded square cover (its newest item) with its total size on it, then name and item count; plus how many are selected. */
@Composable
private fun FolderTile(
    name: String,
    count: Int,
    totalSize: Long,
    cover: Uri,
    selectedCount: Int,
    imageLoader: ImageLoader,
    onOpen: () -> Unit,
) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            AsyncImage(
                model = Thumbnail(cover),
                imageLoader = imageLoader,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Album size, styled like the per-file size badge.
            Text(
                formatSize(totalSize),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
            if (selectedCount > 0) {
                Row(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                        .padding(start = 4.dp, end = 7.dp, top = 1.dp, bottom = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
                    Text("$selectedCount", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
        // Name, then the item count in a lighter tone, on one line.
        Row(Modifier.padding(start = 2.dp, top = 5.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                "  $count",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * One photo/video. Selection circles appear (top-left) only once something is selected; a selected item is
 * darkened and gets a filled circle with a check.
 */
@Composable
private fun Cell(
    item: LibraryItem,
    selected: Boolean,
    selectionMode: Boolean,
    imageLoader: ImageLoader,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onToggle),
    ) {
        AsyncImage(
            model = Thumbnail(item.uri, item.modifiedSec),
            imageLoader = imageLoader,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        ExpandIcon(Modifier.align(Alignment.BottomEnd), onOpen)
        // File size, always visible.
        Text(
            formatSize(item.size),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(3.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
        if (item.durationMs > 0 || item.isGif) {
            val s = item.durationMs / 1000
            Text(
                if (item.isGif) "GIF" else String.format(Locale.US, "%d:%02d", s / 60, s % 60),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        // Selection mark, only while selecting.
        SelectionMark(selected, Modifier.align(Alignment.TopStart).padding(5.dp).size(22.dp), visible = selectionMode)
    }
}

/** Opens a file full screen: a bare icon tucked into the bottom right corner, with a faint shadow so it reads on light photos. */
@Composable
internal fun ExpandIcon(modifier: Modifier, onOpen: () -> Unit) {
    Box(
        modifier
            .size(32.dp)
            .clickable(onClick = onOpen)
            .padding(end = 2.dp, bottom = 2.dp),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Icon(Icons.Filled.OpenInFull, null, tint = Color.Black.copy(alpha = 0.45f), modifier = Modifier.size(17.dp).offset(x = 1.dp, y = 1.dp))
        Icon(Icons.Filled.OpenInFull, "View full screen", tint = Color.White, modifier = Modifier.size(17.dp))
    }
}

/** A circle that fills while its check is drawn, like a checkbox. Kept while not [visible], so the first selection is animated too. */
@Composable
internal fun SelectionMark(selected: Boolean, modifier: Modifier, visible: Boolean = true) {
    val fill by animateFloatAsState(if (selected) 1f else 0f, tween(100), label = "fill")
    val check by animateFloatAsState(if (selected) 1f else 0f, tween(if (selected) 200 else 100), label = "check")
    if (!visible && fill == 0f) return
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier) {
        drawCircle(lerp(Color.Black.copy(alpha = 0.3f), accent, fill))
        val edge = 1.5.dp.toPx()
        drawCircle(Color.White, radius = (size.width - edge) / 2, style = Stroke(edge))
        if (check > 0f) {
            val whole = Path().apply {
                // Both strokes at exactly 45 degrees.
                moveTo(size.width * 0.28f, size.height * 0.51f)
                lineTo(size.width * 0.43f, size.height * 0.66f)
                lineTo(size.width * 0.73f, size.height * 0.36f)
            }
            val measure = PathMeasure().apply { setPath(whole, false) }
            val drawn = Path()
            measure.getSegment(0f, measure.length * check, drawn, true)
            drawPath(drawn, onAccent, style = Stroke(size.width * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/**
 * Long-press-and-drag range selection over the item grid. The item where the drag starts decides whether the
 * range is being selected or unselected; dragging back shrinks the range and restores what was there before.
 */
internal class DragSelect(
    private val grid: LazyGridState,
    private val items: List<LibraryItem>,
    private val selected: MutableList<Uri>,
    /** What is selected once a range (given from where the drag started) is added to what was selected before. */
    private val add: (before: List<Uri>, range: List<Uri>) -> List<Uri> = { b, range -> b.toSet().let { s -> b + range.filter { it !in s } } },
) {
    var autoScroll by mutableFloatStateOf(0f)
        private set
    /** True while a drag-select is in progress; the grid's own scrolling is paused so it can't steal the drag. */
    var active by mutableStateOf(false)
        private set
    private var anchor = -1
    private var current = -1
    private var adding = true
    private var before: List<Uri> = emptyList()
    private var pointer = Offset.Zero
    /** Set when a long-press selects; the cell's tap handler sees the same finger lift first and skips it. */
    var swallowTap = false

    private fun indexAt(p: Offset): Int? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }?.index

    fun start(p: Offset): Boolean {
        val i = indexAt(p) ?: return false
        anchor = i; current = i; pointer = p
        active = true
        swallowTap = true
        before = selected.toList()
        adding = items[i].uri !in before
        apply()
        return true
    }

    fun move(p: Offset, height: Float, edge: Float) {
        if (anchor < 0) return
        pointer = p
        autoScroll = when {
            p.y < edge -> -(edge - p.y).coerceAtMost(edge) / 2f
            p.y > height - edge -> (p.y - (height - edge)).coerceAtMost(edge) / 2f
            else -> 0f
        }
        update()
    }

    /** Re-reads the item under the finger (also after an auto-scroll step). */
    fun update() {
        if (anchor < 0) return
        val i = indexAt(pointer) ?: return
        if (i != current) { current = i; apply() }
    }

    fun end() { anchor = -1; autoScroll = 0f; active = false; swallowTap = false }

    private fun apply() {
        val range = items.subList(minOf(anchor, current), maxOf(anchor, current) + 1).map { it.uri }
        val target = if (adding) add(before, if (current < anchor) range.reversed() else range)
        else range.toSet().let { r -> before.filter { it !in r } }
        selected.clear()
        selected.addAll(target)
    }
}
