package app.compressor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import app.compressor.DuplicatesViewModel
import app.compressor.LibraryItem
import app.compressor.formatSize

/** [dir] with its newest file as cover; an ignored folder that is empty or gone by now has none. */
private class Folder(val dir: String, val count: Int, val cover: LibraryItem?) {
    val name = dir.substringAfterLast('/').let { if (dir == "/storage/emulated/0") "Internal storage" else it }
}

/**
 * Settings for the duplicate search: the saved scan results, which can be cleared, and the folders left out of the
 * search, followed by all others so they can be added.
 */
@Composable
internal fun ScanOptionsScreen(vm: DuplicatesViewModel, imageLoader: ImageLoader, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.measureScanData() }
    var confirmClear by remember { mutableStateOf(false) }
    val all = remember(vm.library) { vm.library.groupBy { it.dir }.mapValues { (dir, files) -> Folder(dir, files.size, files.first()) } }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var focusSearch by remember { mutableStateOf(false) }
    val search = query.text.trim()
    val matches = { f: Folder -> search.isEmpty() || f.name.contains(search, ignoreCase = true) || folderPath(f.dir).contains(search, ignoreCase = true) }
    // Back closes a search first.
    val goBack = { if (searching) { searching = false; query = TextFieldValue() } else onBack() }
    BackHandler(onBack = goBack)

    val order = compareBy(String.CASE_INSENSITIVE_ORDER, Folder::name)
    val ignored = remember(all, vm.ignored, search) { vm.ignored.map { all[it] ?: Folder(it, 0, null) }.filter(matches).sortedWith(order) }
    val others = remember(all, vm.ignored, search) { all.values.filter { it.dir.isNotEmpty() && it.dir !in vm.ignored && matches(it) }.sortedWith(order) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to duplicates") }
            if (searching) {
                SearchField(query, { query = it }, "Search folders", focusSearch, { focusSearch = false }, Modifier.weight(1f))
            } else {
                Text("Scan options", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { focusSearch = true; searching = true }) { Icon(Icons.Filled.Search, "Search folders") }
            }
        }
        // Its place is kept free, so nothing moves when it comes and goes.
        Box(Modifier.fillMaxWidth().height(4.dp)) { if (vm.scanning) ProgressBar(progress = { vm.progress }, modifier = Modifier.fillMaxWidth()) }
        LazyColumn(contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp), modifier = Modifier.fillMaxSize()) {
            if (search.isEmpty()) item(key = "scan data") {
                Column {
                    Heading("Saved scan results")
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(vm.scanDataBytes?.let(::formatSize) ?: "…", style = MaterialTheme.typography.bodyMedium)
                            Small("Lets Similar and Lock screen scans skip files they've already read", maxLines = 2)
                        }
                        OutlinedButton(onClick = { confirmClear = true }, enabled = (vm.scanDataBytes ?: 0) > 0) { Text("Clear") }
                    }
                }
            }
            if (ignored.isNotEmpty() || search.isEmpty()) item(key = "ignored") { Heading("Ignored folders") }
            if (ignored.isEmpty() && search.isEmpty()) item(key = "none") {
                Box(Modifier.animateItem().padding(horizontal = 16.dp, vertical = 8.dp)) { Small("None") }
            }
            items(ignored, key = { it.dir }) { f ->
                FolderRow(f, imageLoader, Modifier.animateItem()) { TextButton(onClick = { vm.unignore(f.dir) }) { Text("Remove") } }
            }
            if (ignored.isEmpty() && others.isEmpty() && search.isNotEmpty()) item(key = "no match") {
                Box(Modifier.padding(16.dp)) { Small("No matches") }
            }
            if (others.isNotEmpty()) item(key = "others") { Heading("Other folders", Modifier.animateItem()) }
            items(others, key = { it.dir }) { f ->
                FolderRow(f, imageLoader, Modifier.animateItem()) { TextButton(onClick = { vm.ignore(f.dir) }) { Text("Ignore") } }
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear saved scan results?") },
        text = { Text("The next Similar and Lock screen scans will read every file again.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearScanData() }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun FolderRow(folder: Folder, imageLoader: ImageLoader, modifier: Modifier, action: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            if (folder.cover != null) Thumb(folder.cover, imageLoader)
            else Icon(Icons.Filled.FolderOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(folder.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Small(folderPath(folder.dir), maxLines = 2)
            Small(files(folder.count))
        }
        action()
    }
}
