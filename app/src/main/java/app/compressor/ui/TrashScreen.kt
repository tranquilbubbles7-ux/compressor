package app.compressor.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.compressor.AppTrash
import app.compressor.Originals
import app.compressor.TrashViewModel
import app.compressor.formatSize
import coil.ImageLoader
import kotlinx.coroutines.delay

private const val TRASH_COLUMNS = 4

/** The photos and videos this app moved to Android's trash. Ticked files can be restored, or deleted for good. */
@RequiresApi(Build.VERSION_CODES.R)
@Composable
fun TrashScreen(vm: TrashViewModel, imageLoader: ImageLoader, onBack: () -> Unit) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var allowed by remember { mutableStateOf(Originals.hasReadPermission(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = Originals.hasReadPermission(context)
        if (allowed) vm.load()
    }
    LaunchedEffect(Unit) { if (allowed) vm.load() else permission.launch(Originals.READ_PERMISSIONS) }
    LaunchedEffect(vm.message) { vm.message?.let { snackbar.showSnackbar(it); vm.message = null } }

    // Android asks before restoring or deleting, unless the app may manage media.
    var after by remember { mutableStateOf<(() -> Unit)?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) after?.invoke() else vm.message = "Nothing changed"
        after = null
    }
    fun restore(uris: List<Uri>) {
        after = { AppTrash.remove(context, uris); vm.onDone(uris, restored = true) }
        request.launch(IntentSenderRequest.Builder(MediaStore.createTrashRequest(context.contentResolver, uris, false).intentSender).build())
    }
    fun deleteForGood(uris: List<Uri>) {
        after = { AppTrash.remove(context, uris); vm.onDone(uris, restored = false) }
        request.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender).build())
    }
    var confirm by remember { mutableStateOf<List<Uri>?>(null) }
    var viewing by remember { mutableStateOf<Int?>(null) }

    BackHandler {
        when {
            viewing != null -> viewing = null
            vm.selected.isNotEmpty() -> vm.selected.clear()
            else -> onBack()
        }
    }

    val items = vm.items
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (vm.selected.isNotEmpty()) {
                        IconButton(onClick = { vm.selected.clear() }) { Icon(Icons.Filled.Close, "Clear selection") }
                        Column(Modifier.weight(1f)) {
                            Text("${vm.selected.size} selected", style = MaterialTheme.typography.titleMedium)
                            Small(formatSize(vm.selectedBytes))
                        }
                        TextButton(onClick = {
                            vm.selected.clear()
                            vm.selected.addAll(items.orEmpty().map { it.item.uri })
                        }) { Text("Select all") }
                    } else {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                        Column(Modifier.weight(1f)) {
                            Text("Trash", style = MaterialTheme.typography.titleMedium)
                            if (!items.isNullOrEmpty()) Small("${files(items.size)} · ${formatSize(items.sumOf { it.item.size })}")
                        }
                        if (!items.isNullOrEmpty()) TextButton(onClick = { confirm = items.map { it.item.uri } }) { Text("Empty", color = ErrorRed) }
                    }
                }
                when {
                    !allowed -> Column(Modifier.padding(24.dp)) {
                        Text("Allow access to see the trash.")
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { permission.launch(Originals.READ_PERMISSIONS) }) { Text("Allow access") }
                    }
                    items == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Small("Loading…") }
                    items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Trash is empty") }
                    else -> TrashGrid(vm, imageLoader, Modifier.weight(1f), onOpen = { viewing = it })
                }
                // Restore and Delete for what is ticked.
                AnimatedVisibility(vm.selected.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
                        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { restore(vm.selected.toList()) }) { Text("Restore") }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { confirm = vm.selected.toList() },
                                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.Black),
                                ) { Text("Delete") }
                            }
                        }
                    }
                }
            }

            viewing?.let { start ->
                ViewerScreen(items = items.orEmpty().map { it.item }, startIndex = start, selected = vm.selected, onClose = { viewing = null })
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (vm.selected.isNotEmpty()) 64.dp else 0.dp))
        }
    }

    confirm?.let { uris ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (uris.size == items.orEmpty().size) "Empty the trash?" else "Delete ${files(uris.size)}?") },
            text = { Text("They can't be restored afterwards.") },
            confirmButton = { TextButton(onClick = { confirm = null; deleteForGood(uris) }) { Text("Delete", color = ErrorRed) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** The trashed files, with how many days each has left. A tap ticks one, long-press and drag a range. */
@Composable
private fun TrashGrid(vm: TrashViewModel, imageLoader: ImageLoader, modifier: Modifier, onOpen: (Int) -> Unit) {
    val items = vm.items.orEmpty()
    val files = remember(items) { items.map { it.item } }
    val grid = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    val drag = remember(files, grid) { DragSelect(grid, files, vm.selected) }
    LaunchedEffect(drag.autoScroll) {
        while (drag.autoScroll != 0f) {
            grid.scrollBy(drag.autoScroll)
            drag.update()
            delay(16)
        }
    }
    val now = System.currentTimeMillis() / 1000
    Box(modifier.fillMaxWidth()) {
        LazyVerticalGrid(
            state = grid,
            userScrollEnabled = !drag.active,
            columns = GridCells.Fixed(TRASH_COLUMNS),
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
            fun tap(action: () -> Unit) { if (drag.swallowTap) drag.swallowTap = false else action() }
            items(items, key = { it.item.uri.toString() }) { t ->
                val item = t.item
                val marked = item.uri in vm.selected
                Box(
                    Modifier.aspectRatio(1f)
                        .toggleable(marked, role = Role.Checkbox) { tap { if (!vm.selected.remove(item.uri)) vm.selected.add(item.uri) } }
                        .semantics { contentDescription = "Select ${item.name}" },
                ) {
                    Thumb(item, imageLoader)
                    if (marked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                    SelectionMark(marked, Modifier.align(Alignment.TopStart).padding(5.dp).size(22.dp))
                    val days = ((t.expiresSec - now + 86_399) / 86_400).coerceAtLeast(0)
                    Text(
                        if (days == 1L) "1 day" else "$days days",
                        style = MaterialTheme.typography.labelSmall, color = Color.White,
                        modifier = Modifier.align(Alignment.BottomStart).padding(5.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                    ExpandIcon(Modifier.align(Alignment.BottomEnd)) { tap { onOpen(items.indexOf(t)) } }
                }
            }
        }
        GridScrollbar(grid, TRASH_COLUMNS, Modifier.align(Alignment.TopEnd).padding(vertical = 2.dp))
    }
}
