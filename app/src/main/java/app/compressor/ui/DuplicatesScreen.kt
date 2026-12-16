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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.AsyncImage
import app.compressor.AppTrash
import app.compressor.DuplicateGroup
import app.compressor.DuplicatesTab
import app.compressor.DuplicatesViewModel
import app.compressor.LibraryItem
import app.compressor.Originals
import app.compressor.Thumbnail
import app.compressor.formatSize
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val COLUMNS = 4

/**
 * Groups of identical files, and in their own tab of similar ones. Every copy shows its name, folder and date, opens full screen from its thumbnail, and
 * can be looked up in its own folder to see what was saved around it. The user ticks the copies to delete.
 */
@RequiresApi(Build.VERSION_CODES.R) // Android's trash
@Composable
fun DuplicatesScreen(vm: DuplicatesViewModel, imageLoader: ImageLoader, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val similar = vm.tab == DuplicatesTab.SIMILAR
    val lists = DuplicatesTab.entries.map { rememberLazyListState() }
    val pager = rememberPagerState(vm.tab.ordinal) { DuplicatesTab.entries.size }
    LaunchedEffect(pager) {
        snapshotFlow { DuplicatesTab.entries[pager.currentPage] }.collect { if (it != vm.tab) vm.open(it) }
    }
    // The copy whose folder is open, and the files shown full screen (with the one to start at).
    var locating by remember { mutableStateOf<LibraryItem?>(null) }
    var viewing by remember { mutableStateOf<Pair<List<LibraryItem>, Int>?>(null) }
    var confirm by remember { mutableStateOf<List<Uri>?>(null) }
    var showIgnored by remember { mutableStateOf(false) }
    // The group of repeated screenshots shown in full, by its id: it stays open while some of its files are deleted.
    var reviewingId by remember { mutableStateOf<String?>(null) }
    val reviewing = reviewingId?.let { id -> vm.groups?.firstOrNull { it.id == id } }
    // Height of the bar at the bottom, for placing messages right above it.
    var barHeight by remember { mutableIntStateOf(0) }

    var allowed by remember { mutableStateOf(Originals.hasReadPermission(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = Originals.hasReadPermission(context)
        if (allowed) vm.scan()
    }
    val askAccess = {
        val location = android.Manifest.permission.ACCESS_MEDIA_LOCATION
        permission.launch(if (allowed) arrayOf(location) else Originals.READ_PERMISSIONS + location)
    }
    LaunchedEffect(Unit) {
        // Location access makes the comparison see each file's exact bytes. A search that went on while the screen was
        // closed is left to finish.
        if (allowed && Originals.canReadLocation(context)) vm.scanIfIdle() else askAccess()
    }
    // The long searches go on in the background, with a notification saying how far they are; asked for once.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(vm.tab, allowed) {
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (vm.tab != DuplicatesTab.EXACT && allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED && vm.askNotificationsOnce()
        ) notifications.launch(permission)
    }

    var afterRequest by remember { mutableStateOf<(() -> Unit)?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) afterRequest?.invoke() else vm.message = "Nothing changed"
        afterRequest = null
    }
    fun setTrashed(uris: List<Uri>, trashed: Boolean, then: () -> Unit) {
        afterRequest = then
        val pi = MediaStore.createTrashRequest(context.contentResolver, uris, trashed)
        request.launch(IntentSenderRequest.Builder(pi.intentSender).build())
    }
    val trash = { uris: List<Uri> -> setTrashed(uris, true) { AppTrash.add(context, uris); vm.onTrashed(uris) } }
    val startDelete: () -> Unit = {
        scope.launch {
            val uris = vm.checkedForDeletion()
            when {
                uris.size < vm.marked.size -> {
                    vm.message = "Files changed. Rescanning…"
                    vm.scan()
                }
                uris.isEmpty() -> {}
                // Android asks by itself unless "manage media" is on. Losing every copy of a file is always asked here.
                Originals.canManageMedia(context) || vm.wipedBy(uris).isNotEmpty() -> confirm = uris
                else -> trash(uris)
            }
        }
    }

    LaunchedEffect(vm.message) { vm.message?.let { snackbar.showSnackbar(it); vm.message = null } }
    LaunchedEffect(vm.lastTrashed) {
        val uris = vm.lastTrashed
        if (uris.isEmpty()) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        val r = snackbar.showSnackbar("Moved ${files(uris.size)} to the trash", actionLabel = "Undo", duration = SnackbarDuration.Short)
        vm.lastTrashed = emptyList()
        if (r == SnackbarResult.ActionPerformed) setTrashed(uris, false) { AppTrash.remove(context, uris); vm.scan() }
    }

    LaunchedEffect(vm.lastDismissed) {
        val group = vm.lastDismissed ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        val r = snackbar.showSnackbar("Dismissed ${group.copies.size} versions", actionLabel = "Undo", duration = SnackbarDuration.Short)
        vm.lastDismissed = null
        if (r == SnackbarResult.ActionPerformed) vm.undoDismiss(group)
    }

    BackHandler {
        when {
            locating != null -> locating = null
            reviewing != null -> reviewingId = null
            showIgnored -> showIgnored = false
            vm.marked.isNotEmpty() -> vm.marked.clear()
            else -> onBack()
        }
    }

    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            val groups = vm.groups
            val copy = locating
            if (copy != null) {
                // Rebuilt from scratch for each copy, so the grid, the details and the tick box always mean the same file.
                key(copy.uri) {
                    FolderView(
                        vm, copy, imageLoader,
                        onSwitch = { locating = it },
                        onOpen = { items, i -> viewing = items to i },
                        onIgnore = { locating = null; vm.ignore(copy.dir) },
                        onDelete = startDelete,
                        onBarHeight = { barHeight = it },
                        onBack = { locating = null },
                    )
                }
            } else if (reviewing != null) {
                key(reviewing.id) {
                    RepeatedGrid(
                        vm, reviewing, imageLoader,
                        onOpen = { items, i -> viewing = items to i },
                        onDelete = startDelete,
                        onBarHeight = { barHeight = it },
                        onBack = { reviewingId = null },
                    )
                }
            } else if (showIgnored) {
                IgnoredFoldersScreen(vm, imageLoader, onBack = { showIgnored = false })
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (vm.marked.isNotEmpty()) {
                            // While selecting, the top bar shows what is selected.
                            IconButton(onClick = { vm.marked.clear() }) { Icon(Icons.Filled.Close, "Clear selection") }
                            Column(Modifier.weight(1f)) {
                                Text("${vm.marked.size} selected", style = MaterialTheme.typography.titleMedium)
                                Small(formatSize(vm.markedBytes))
                            }
                        } else {
                            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                            Column(Modifier.weight(1f)) {
                                Text("Duplicates", style = MaterialTheme.typography.titleMedium)
                                if (!groups.isNullOrEmpty()) Small(
                                    if (vm.tab == DuplicatesTab.SCREENSHOTS) "${groups.sumOf { it.copies.size }} lock screen screenshots · ${formatSize(groups.sumOf { it.extraBytes })}"
                                    else "${groups.size} ${if (similar) "similar " else ""}${if (groups.size == 1) "item" else "items"} · ${formatSize(groups.sumOf { it.extraBytes })}"
                                )
                            }
                            IconButton(onClick = { showIgnored = true }) { Icon(Icons.Filled.FolderOff, "Ignored folders") }
                            // While scanning, a stop button inside a spinner.
                            if (vm.searchingFor != null) IconButton(onClick = { vm.cancelSearch() }) {
                                Box(contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                                    Icon(Icons.Filled.Stop, "Cancel scan", Modifier.size(18.dp))
                                }
                            }
                            else IconButton(onClick = { vm.scan() }, enabled = allowed) { Icon(Icons.Filled.Refresh, "Scan again") }
                        }
                    }
                    // Not below the tabs, where it looks like part of the line under the open one.
                    // Stays when it is full. Its place is kept free before that, so nothing moves.
                    Box(Modifier.fillMaxWidth().height(12.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        if (vm.hasProgress) SearchProgressBar({ vm.progress })
                    }
                    TabRow(selectedTabIndex = vm.tab.ordinal, containerColor = Color.Transparent) {
                        DuplicatesTab.entries.forEach { t ->
                            Tab(
                                selected = vm.tab == t, onClick = { scope.launch { pager.animateScrollToPage(t.ordinal) } }, modifier = Modifier.height(42.dp),
                                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) { Text(t.label, style = MaterialTheme.typography.labelLarge) }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                            // Not necessarily the open tab: both are in view while swiping.
                            val t = DuplicatesTab.entries[page]
                            TabPage(
                                t, vm, imageLoader, lists[page], allowed, askAccess,
                                onView = { items, i -> viewing = items to i },
                                onLocate = { locating = it },
                                onReview = { reviewingId = it.id },
                            )
                        }
                        // Clear and Delete float over the list, clear of Android's navigation. A quick fade in place;
                        // fading in is the fade-out played backwards.
                        Box(
                            Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeight = it.height }
                                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.mandatorySystemGestures).only(WindowInsetsSides.Bottom)),
                        ) {
                            androidx.compose.animation.AnimatedVisibility(
                                vm.marked.isNotEmpty(),
                                enter = fadeIn(tween(150, easing = { 1f - FastOutSlowInEasing.transform(1f - it) })),
                                exit = fadeOut(tween(150)),
                            ) {
                                Surface(
                                    shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp,
                                    modifier = Modifier.padding(bottom = 12.dp),
                                ) {
                                    Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = { vm.marked.clear() }, contentPadding = PaddingValues(horizontal = 20.dp), modifier = Modifier.height(40.dp)) { Text("Clear") }
                                        Spacer(Modifier.width(4.dp))
                                        Button(
                                            onClick = startDelete, enabled = !vm.scanning,
                                            contentPadding = PaddingValues(horizontal = 24.dp), modifier = Modifier.height(40.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.Black),
                                        ) { Text("Delete") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            viewing?.let { (items, start) ->
                ViewerScreen(
                    items = items, startIndex = start, selected = vm.marked,
                    onClose = { viewing = null },
                    showPath = true,
                    canSelect = { vm.groupOf(it.uri) != null },
                    onToggle = vm::toggle,
                )
            }
            // Floats like Clear and Delete, above those or the bar at the bottom if there is one.
            val aboveBar = viewing == null && (locating != null || reviewing != null || (!showIgnored && vm.marked.isNotEmpty()))
            SnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).then(
                    if (aboveBar) Modifier.padding(bottom = with(LocalDensity.current) { barHeight.toDp() })
                    // Clear of the strip at the bottom where Android takes touches for its own navigation.
                    else Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.mandatorySystemGestures).only(WindowInsetsSides.Bottom)),
                ),
            ) { data ->
                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp) {
                        Row(Modifier.padding(start = 16.dp, end = if (data.visuals.actionLabel == null) 16.dp else 4.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false).padding(vertical = 6.dp))
                            data.visuals.actionLabel?.let {
                                TextButton(onClick = { data.performAction() }, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.height(40.dp)) { Text(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    confirm?.let { uris ->
        val wiped = remember(uris) { vm.wipedBy(uris) }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (wiped.isEmpty()) "Delete ${files(uris.size)}?" else if (similar) "Delete all versions?" else "Delete all copies?") },
            text = {
                Column {
                    if (wiped.isNotEmpty()) {
                        Text(if (similar) "You won't have any version left of:" else "You won't have any copies left of:")
                        Spacer(Modifier.height(4.dp))
                        wiped.take(5).forEach { Small(it.copies.first().name) }
                        if (wiped.size > 5) Small("and ${wiped.size - 5} more")
                        Spacer(Modifier.height(12.dp))
                    }
                    Text("Deleted files stay in the trash for 30 days.")
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = null; trash(uris) }) { Text(if (wiped.isEmpty()) "Delete" else "Delete ${files(uris.size)}", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** What was found for one of the tabs. */
@Composable
private fun TabPage(
    tab: DuplicatesTab,
    vm: DuplicatesViewModel,
    imageLoader: ImageLoader,
    listState: LazyListState,
    allowed: Boolean,
    askAccess: () -> Unit,
    onView: (List<LibraryItem>, Int) -> Unit,
    onLocate: (LibraryItem) -> Unit,
    onReview: (DuplicateGroup) -> Unit,
) {
    val groups = vm.groupsIn(tab)
    val marked = vm.markedIn(tab)
    val similar = tab == DuplicatesTab.SIMILAR
    val screenshots = tab == DuplicatesTab.SCREENSHOTS
    val dismissible = tab != DuplicatesTab.EXACT
    Box(Modifier.fillMaxSize()) {
        when {
            !allowed -> Column(Modifier.padding(24.dp)) {
                Text("Allow access to find duplicates.")
                Spacer(Modifier.height(16.dp))
                Button(onClick = askAccess) { Text("Allow access") }
            }
            // Canceled.
            groups == null && vm.searchingFor == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Scan canceled")
                    TextButton(onClick = { vm.resume() }) { Text("Start scan") }
                }
            }
            groups == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val other = vm.searchingFor.takeIf { it != null && it != DuplicatesTab.EXACT && it != tab }
                    Small(
                        when {
                            other != null -> "Scan starts after ${if (other == DuplicatesTab.SIMILAR) "similar" else "lock screen"} scan is finished"
                            similar -> "Comparing photos and videos…"
                            screenshots -> "Reading screenshots…"
                            else -> "Scanning…"
                        }
                    )
                    if (dismissible && other == null) Small("Keeps running in the background")
                }
            }
            groups.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (similar) "No similar files found" else if (screenshots) "No lock screen screenshots found" else "No duplicates found")
                    if (vm.ignored.isNotEmpty()) Small("${vm.ignored.size} ${if (vm.ignored.size == 1) "folder" else "folders"} ignored")
                    if (dismissible && vm.dismissedCount > 0) DismissedRow(vm)
                }
            }
            else -> {
                val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                // The last copy can always be scrolled clear of the floating buttons.
                val underButtons by animateDpAsState(if (marked.isNotEmpty()) 64.dp else 0.dp, tween(150), label = "list end")
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 28.dp, bottom = navBar + 16.dp + underButtons), // end: the scroll bar
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // Not animated: every jump with the scroll bar would fade the cards in again.
                    items(groups, key = { it.id }) { g ->
                        if (g.repeated) RepeatedCard(
                            g, vm, marked, imageLoader,
                            onView = { i -> onView(g.copies, i) },
                            onReview = { onReview(g) },
                        )
                        else GroupCard(
                            g, vm, marked, imageLoader,
                            onView = { i -> onView(g.copies, i) },
                            onLocate = onLocate,
                        )
                    }
                    if (dismissible && vm.dismissedCount > 0) item(key = "dismissed") { DismissedRow(vm, Modifier.fillMaxWidth()) }
                }
                // A group's title, its "Original" label and the gap below it are a bit over half as high as one copy.
                // A card of repeated screenshots is about as high as three copies.
                val dismissed = dismissible && vm.dismissedCount > 0
                val heights = remember(groups, dismissed) {
                    groups.map { if (it.repeated) 3f else it.copies.size + 0.6f } +
                        if (dismissed) listOf(0.5f) else emptyList()
                }
                ListScrollbar(
                    listState, heights,
                    Modifier.align(Alignment.CenterEnd).padding(top = 8.dp, bottom = navBar + 8.dp),
                )
            }
        }
    }
}

/** How many similar finds were dismissed, with a way to get them back. */
@Composable
private fun DismissedRow(vm: DuplicatesViewModel, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Small("${vm.dismissedCount} dismissed")
        TextButton(onClick = { vm.showDismissed() }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Show again") }
    }
}

/**
 * [content] with [bar] on top of its lower end, whose current height it is given. Content stays drawn behind the bar, so
 * when the bar gets lower what it uncovers is already there instead of still loading.
 */
@Composable
private fun UnderBar(modifier: Modifier, bar: @Composable () -> Unit, content: @Composable BoxScope.(Dp) -> Unit) {
    Scaffold(modifier, bottomBar = bar, containerColor = Color.Transparent, contentColor = LocalContentColor.current, contentWindowInsets = WindowInsets(0)) { covered ->
        Box(Modifier.fillMaxSize()) { content(covered.calculateBottomPadding()) }
    }
}

/** What is ticked in all folders together, with the button to delete it. */
@Composable
private fun SelectionRow(vm: DuplicatesViewModel, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    // Once nothing is ticked the row is on its way out; it keeps its last texts meanwhile instead of flashing "0 selected".
    val last = remember { arrayOf("", "") }
    if (vm.marked.isNotEmpty()) {
        last[0] = "${vm.marked.size} selected"
        last[1] = " · " + formatSize(vm.markedBytes)
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(last[0], style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Box(Modifier.weight(1f)) { Small(last[1]) }
        TextButton(onClick = { vm.marked.clear() }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(32.dp)) { Text("Clear") }
        Button(
            onClick = onDelete, enabled = !vm.scanning, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(32.dp),
            colors = ButtonDefaults.buttonColors(containerColor = ErrorRed, contentColor = Color.Black),
        ) { Text("Delete") }
    }
}

@Composable
private fun GroupCard(
    group: DuplicateGroup,
    vm: DuplicatesViewModel,
    marked: List<Uri>,
    imageLoader: ImageLoader,
    onView: (Int) -> Unit,
    onLocate: (LibraryItem) -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!group.similar) Text(
                formatSize(group.copies.first().size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
            Spacer(Modifier.weight(1f))
            // Not the same after all, or all worth keeping.
            if (group.similar) TextButton(onClick = { vm.dismiss(group) }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(34.dp)) {
                Icon(Icons.Filled.Close, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Dismiss", style = MaterialTheme.typography.labelMedium)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        group.copies.forEachIndexed { i, item ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 94.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest)
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = if (i == 0) 2.dp else 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Copies are listed oldest first, versions best first.
                    if (i == 0) Box(Modifier.heightIn(min = 16.dp), contentAlignment = Alignment.Center) {
                        Text(
                            if (group.similar) "Best quality" else "Original", maxLines = 1, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp),
                        )
                    }
                    Box(Modifier.size(76.dp).clip(RoundedCornerShape(8.dp)).clickable { onView(i) }) { Thumb(item, imageLoader) }
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (group.similar) Text("${pixels(item)} · ${formatSize(item.size)}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    Small(folderPath(item), maxLines = 2)
                    Small(dateText(item))
                    TextButton(onClick = { onLocate(item) }, contentPadding = PaddingValues(end = 8.dp), modifier = Modifier.height(26.dp)) {
                        Icon(Icons.Filled.PhotoLibrary, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("See in folder", style = MaterialTheme.typography.labelMedium)
                    }
                }
                SelectButton(item, item.uri in marked) { if (marked === vm.marked) vm.toggle(item) } // not while swiping away
            }
        }
    }
}

/** Thumbnails of the group's screenshots spread over when they were taken, so it is clear at a glance what they all show. */
private const val SAMPLES = 4

/** How a screenshot is shown in full: as tall as it is, or a phone's usual shape until it is known. */
private fun shape(item: LibraryItem): Float = if (item.width > 0 && item.height > 0) item.width.toFloat() / item.height else 9f / 20f

/** A group of repeated screenshots: how many there are and when, a few of them, and buttons to tick all or look at every one. */
@Composable
private fun RepeatedCard(
    group: DuplicateGroup,
    vm: DuplicatesViewModel,
    marked: List<Uri>,
    imageLoader: ImageLoader,
    onView: (Int) -> Unit,
    onReview: () -> Unit,
) {
    val n = group.copies.size
    val ticked = remember(group, marked.size) { marked.toSet().let { m -> group.copies.count { it.uri in m } } }
    val active = marked === vm.marked // not while swiping away
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text("$n screenshots · ${formatSize(group.extraBytes)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                // Newest first, so the last one is the oldest.
                Small("${dayText(group.copies.last())} – ${dayText(group.copies.first())}")
            }
            // Screenshots of the same screen worth keeping.
            TextButton(onClick = { vm.dismiss(group) }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(34.dp)) {
                Icon(Icons.Filled.Close, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Dismiss", style = MaterialTheme.typography.labelMedium)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val samples = remember(group) { (0 until SAMPLES).map { it * (n - 1) / (SAMPLES - 1) }.distinct() }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            samples.forEach { i ->
                val item = group.copies[i]
                Box(Modifier.weight(1f).aspectRatio(shape(item)).clip(RoundedCornerShape(6.dp)).clickable { onView(i) }) {
                    Thumb(item, imageLoader)
                    if (item.uri in marked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReview, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Filled.PhotoLibrary, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("See all $n")
            }
            Spacer(Modifier.weight(1f))
            if (ticked in 1 until n) Small("$ticked selected")
            TextButton(onClick = { if (active) vm.toggleAll(group) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text(if (ticked == n) "Unselect all" else "Select all")
            }
        }
    }
}

/**
 * Every screenshot of a group, newest first, to untick the odd one worth keeping before deleting the rest. A tap ticks
 * or unticks one, long-press and drag a range; the corner icon opens it full screen.
 */
@Composable
private fun RepeatedGrid(
    vm: DuplicatesViewModel,
    group: DuplicateGroup,
    imageLoader: ImageLoader,
    onOpen: (List<LibraryItem>, Int) -> Unit,
    onDelete: () -> Unit,
    onBarHeight: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val items = group.copies
    val ticked = remember(group, vm.marked.size) { vm.markedCount(group) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to screenshots") }
            Column(Modifier.weight(1f)) {
                Text("${items.size} screenshots", style = MaterialTheme.typography.titleMedium)
                Small("${formatSize(group.extraBytes)} · newest first")
            }
            TextButton(onClick = { vm.toggleAll(group) }) { Text(if (ticked == items.size) "Unselect all" else "Select all") }
        }
        val grid = rememberLazyGridState()
        val haptics = LocalHapticFeedback.current
        val drag = remember(items, grid) { DragSelect(grid, items, vm.marked) }
        LaunchedEffect(drag.autoScroll) {
            while (drag.autoScroll != 0f) {
                grid.scrollBy(drag.autoScroll)
                drag.update()
                delay(16)
            }
        }
        UnderBar(
            Modifier.weight(1f),
            bar = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp,
                    modifier = Modifier.onSizeChanged { onBarHeight(it.height) },
                ) {
                    Box(Modifier.fillMaxWidth().navigationBarsPadding().heightIn(min = 44.dp).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), contentAlignment = Alignment.CenterStart) {
                        if (vm.marked.isNotEmpty()) SelectionRow(vm, onDelete)
                        else Small("Tap to select. Long-press and drag to select many.")
                    }
                }
            },
        ) { covered ->
            LazyVerticalGrid(
                state = grid,
                userScrollEnabled = !drag.active,
                columns = GridCells.Fixed(COLUMNS),
                contentPadding = PaddingValues(start = 2.dp, top = 2.dp, end = 2.dp, bottom = covered + 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().pointerInput(drag) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { if (drag.start(it)) haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onDrag = { change, _ ->
                            change.consume()
                            drag.move(change.position, size.height.toFloat() - grid.layoutInfo.afterContentPadding, 64.dp.toPx())
                        },
                        onDragEnd = { drag.end() },
                        onDragCancel = { drag.end() },
                    )
                },
            ) {
                // A long-press already ticked the item; its release must not also count as a tap.
                fun tap(action: () -> Unit) { if (drag.swallowTap) drag.swallowTap = false else action() }
                items(items, key = { it.uri.toString() }) { item ->
                    val marked = item.uri in vm.marked
                    Box(
                        Modifier.aspectRatio(shape(item))
                            .toggleable(marked, role = Role.Checkbox) { tap { vm.toggle(item) } }
                            .semantics { contentDescription = "Select ${item.name}" },
                    ) {
                        Thumb(item, imageLoader)
                        if (marked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                        SelectionMark(marked, Modifier.align(Alignment.TopStart).padding(5.dp).size(22.dp))
                        ExpandIcon(Modifier.align(Alignment.BottomEnd)) { tap { onOpen(items, items.indexOf(item)) } }
                    }
                }
            }
            GridScrollbar(grid, COLUMNS, Modifier.align(Alignment.TopEnd).padding(top = 2.dp, bottom = covered + 2.dp))
        }
    }
}

/**
 * The copy's own folder as the gallery shows it, opened at the copy (outlined), so it is clear whether it belongs to a
 * series saved in order. Neighbours that also have duplicates glow and are badged (a run of them is usually a re-saved series) and can be
 * ticked for deletion too; files without duplicates can't.
 */
@Composable
private fun FolderView(
    vm: DuplicatesViewModel,
    copy: LibraryItem,
    imageLoader: ImageLoader,
    onSwitch: (LibraryItem) -> Unit,
    onOpen: (List<LibraryItem>, Int) -> Unit,
    onIgnore: () -> Unit,
    onDelete: () -> Unit,
    onBarHeight: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val items = remember(vm.library, copy.folderId) { vm.library.filter { it.folderId == copy.folderId } }
    val duplicated = remember(vm.groups) { vm.groups.orEmpty().flatMap { g -> g.copies.map { it.uri } }.toSet() }
    // The first of each group: the oldest copy, or the best version.
    val originals = remember(vm.groups) { vm.groups.orEmpty().map { it.copies.first().uri }.toSet() }
    val copies = remember(vm.groups, copy.uri) { vm.groupOf(copy.uri)?.copies ?: listOf(copy) }
    val found = items.indexOfFirst { it.uri == copy.uri }
    val present = found >= 0 // until it is deleted from here; the rest of the folder stays open
    val index = found.coerceAtLeast(0)
    val number = copies.indexOfFirst { it.uri == copy.uri }.coerceAtLeast(0)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to duplicates") }
            Column(Modifier.weight(1f)) {
                Text(copy.folderName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Small(if (present) "${index + 1} of ${items.size} · newest first" else "${files(items.size)} · newest first")
            }
            Column {
                Legend(if (vm.tab == DuplicatesTab.SIMILAR) "has similar" else "has duplicates", MaterialTheme.colorScheme.onSurfaceVariant)
                Legend(if (vm.tab == DuplicatesTab.SIMILAR) "best quality" else "original", OriginalGold)
            }
        }
        // Opens with a few rows of earlier neighbours above the copy.
        val grid = rememberLazyGridState(initialFirstVisibleItemIndex = ((index / COLUMNS - 2) * COLUMNS).coerceAtLeast(0))
        // Long-press and drag ticks (or unticks) a range, as in the picker; files without duplicates are passed over.
        val haptics = LocalHapticFeedback.current
        val drag = remember(items, grid) { DragSelect(grid, items, vm.marked, vm::withRange) }
        // The selection row comes and goes only between drags: the grid changing height would move its edge under the finger.
        val shownBefore = remember { booleanArrayOf(false) }
        val showSelection = if (drag.active) shownBefore[0] else vm.marked.isNotEmpty()
        SideEffect { shownBefore[0] = showSelection }
        LaunchedEffect(drag.autoScroll) {
            while (drag.autoScroll != 0f) {
                grid.scrollBy(drag.autoScroll)
                drag.update()
                delay(16)
            }
        }
        UnderBar(
            Modifier.weight(1f),
            bar = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp,
                    modifier = Modifier.onSizeChanged { onBarHeight(it.height) },
                ) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 2.dp)) {
                        // On top, so the file's tick box and the copy arrows below stay where they are.
                        AnimatedVisibility(showSelection, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                            Column {
                                SelectionRow(vm, onDelete, Modifier.padding(end = 8.dp, bottom = 5.dp))
                                HorizontalDivider(Modifier.padding(end = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        if (present) Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(copy.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Small(folderPath(copy), maxLines = 2)
                                Small(listOfNotNull(dateText(copy), pixels(copy), formatSize(copy.size)).joinToString(" · "))
                            }
                            if (copy.uri in duplicated) SelectButton(copy, copy.uri in vm.marked) { vm.toggle(copy) }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = onIgnore, contentPadding = PaddingValues(end = 12.dp), modifier = Modifier.height(32.dp)) {
                                Icon(Icons.Filled.FolderOff, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Ignore folder")
                            }
                            Spacer(Modifier.weight(1f))
                            // Jump between the places the same file is saved in.
                            if (present && copies.size > 1) {
                                IconButton(onClick = { onSwitch(copies[(number + copies.size - 1) % copies.size]) }, modifier = Modifier.size(44.dp, 32.dp)) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous copy") }
                                Text("${if (vm.tab == DuplicatesTab.SIMILAR) "Version" else "Copy"} ${number + 1} of ${copies.size}", style = MaterialTheme.typography.labelLarge)
                                IconButton(onClick = { onSwitch(copies[(number + 1) % copies.size]) }, modifier = Modifier.size(44.dp, 32.dp)) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next copy") }
                            }
                        }
                    }
                }
            },
        ) { covered ->
            LazyVerticalGrid(
                state = grid,
                userScrollEnabled = !drag.active,
                columns = GridCells.Fixed(COLUMNS),
                contentPadding = PaddingValues(start = 2.dp, top = 2.dp, end = 2.dp, bottom = covered + 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().pointerInput(drag) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { if (drag.start(it)) haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onDrag = { change, _ ->
                            change.consume()
                            drag.move(change.position, size.height.toFloat() - grid.layoutInfo.afterContentPadding, 64.dp.toPx())
                        },
                        onDragEnd = { drag.end() },
                        onDragCancel = { drag.end() },
                    )
                },
            ) {
                // A long-press already ticked the item; its release must not also count as a tap.
                fun tap(action: () -> Unit) { if (drag.swallowTap) drag.swallowTap = false else action() }
                items(items, key = { it.uri.toString() }) { item ->
                    val here = item.uri == copy.uri
                    val selectable = item.uri in duplicated
                    val marked = selectable && item.uri in vm.marked
                    val open = { tap { onOpen(items, items.indexOf(item)) } }
                    Box(
                        // Files without duplicates can't be ticked, so a tap opens those.
                        Modifier.aspectRatio(1f)
                            .then(
                                if (selectable) Modifier.toggleable(marked, role = Role.Checkbox) { tap { vm.toggle(item) } }.semantics { contentDescription = "Select ${item.name}" }
                                else Modifier.clickable(onClick = open),
                            )
                            .then(if (here) Modifier.border(4.dp, MaterialTheme.colorScheme.primary) else Modifier),
                    ) {
                        Box(Modifier.fillMaxSize().padding(if (here) 4.dp else 0.dp)) { Thumb(item, imageLoader) }
                        if (selectable) {
                            if (!here && !marked) Glow()
                            val original = item.uri in originals
                            val label = if (!original) "Has duplicates" else if (vm.tab == DuplicatesTab.SIMILAR) "Best quality" else "Original"
                            Badge(Icons.Filled.ContentCopy, label, if (original) OriginalGold else Color.White, Modifier.align(Alignment.TopEnd))
                            if (marked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                            SelectionMark(marked, Modifier.align(Alignment.TopStart).padding(5.dp).size(22.dp))
                        }
                        ExpandIcon(Modifier.align(Alignment.BottomEnd), open)
                    }
                }
            }
            GridScrollbar(grid, COLUMNS, Modifier.align(Alignment.TopEnd).padding(top = 2.dp, bottom = covered + 2.dp))
        }
    }
}

@Composable
internal fun Thumb(item: LibraryItem, imageLoader: ImageLoader) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        AsyncImage(
            model = Thumbnail(item.uri, item.modifiedSec), imageLoader = imageLoader, contentDescription = "View ${item.name}",
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        if (item.durationMs > 0) Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(24.dp))
    }
}

@Composable
private fun SelectButton(item: LibraryItem, selected: Boolean, onToggle: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).toggleable(selected, role = Role.Checkbox) { onToggle() }.semantics { contentDescription = "Select ${item.name}" },
        contentAlignment = Alignment.Center,
    ) { SelectionMark(selected, Modifier.size(24.dp)) }
}

/** What the color of a file's icon means. */
@Composable
private fun Legend(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.ContentCopy, null, Modifier.size(14.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Small(text)
    }
}

/** A soft blue edge that fades out towards the middle. */
@Composable
private fun Glow() {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val line = 1.dp.toPx()
        val lines = 12
        for (i in 0 until lines) {
            val strength = 1 - i / lines.toFloat()
            val inset = (i + 0.5f) * line
            drawRect(color.copy(alpha = 0.85f * strength * strength), Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(line))
        }
    }
}

@Composable
private fun Badge(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color, modifier: Modifier) {
    Box(modifier.padding(5.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp)).padding(3.dp)) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(14.dp))
    }
}

@Composable
internal fun Small(text: String, maxLines: Int = 1) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

internal fun files(n: Int) = if (n == 1) "1 file" else "$n files"

/** "4000×3000", or null if it isn't known. */
internal fun pixels(item: LibraryItem): String? = if (item.width > 0) "${item.width}×${item.height}" else null

private fun dateText(item: LibraryItem): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.date))

private fun dayText(item: LibraryItem): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.date))

/** The folder a file is in, as file managers show it: "DCIM/Camera", or "SD card/DCIM/Camera". */
internal fun folderPath(item: LibraryItem): String = folderPath(item.dir).ifEmpty { item.folderName }

internal fun folderPath(dir: String): String {
    val internal = "/storage/emulated/0"
    return when {
        dir == internal -> "Internal storage"
        dir.startsWith("$internal/") -> dir.removePrefix("$internal/")
        dir.startsWith("/storage/") -> "SD card/" + dir.removePrefix("/storage/").substringAfter('/', "")
        else -> dir
    }
}
