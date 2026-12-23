package app.compressor.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import kotlinx.coroutines.launch
import coil.compose.AsyncImage
import app.compressor.BuildConfig
import app.compressor.CompressorViewModel
import app.compressor.Originals
import app.compressor.SaveMode
import app.compressor.UpdateChecker
import app.compressor.UpdateInstaller
import app.compressor.GifOutput
import app.compressor.PickKind
import app.compressor.ImageFormat
import app.compressor.ItemStatus
import app.compressor.MediaEntry
import app.compressor.MediaKind
import app.compressor.VideoCodec
import app.compressor.VideoQuality
import app.compressor.VideoResolution
import app.compressor.formatSize
import app.compressor.formatPercent
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: CompressorViewModel, imageLoader: ImageLoader, onCompare: (Long) -> Unit, onPick: (PickKind) -> Unit, onDuplicates: () -> Unit, onTrash: () -> Unit) {
    val context = LocalContext.current

    val scope = rememberCoroutineScope()
    // Android's own "Allow Compressor to modify these items?" prompt.
    // What to do once Android allows modifying the originals: compress (Replace mode) or replace chosen items.
    var afterWriteAllowed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val writeRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) afterWriteAllowed?.invoke()
        else vm.message = "Permission declined"
        afterWriteAllowed = null
    }
    fun askToWrite(uris: List<android.net.Uri>, then: () -> Unit) {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            vm.message = "Replacing needs Android 11. Use Keep original."
            return
        }
        afterWriteAllowed = then
        val pi = MediaStore.createWriteRequest(context.contentResolver, uris)
        writeRequest.launch(IntentSenderRequest.Builder(pi.intentSender).build())
    }
    // Android can skip that prompt for apps the user trusts with it (a switch in Android's settings). Offered once,
    // before the first Replace; afterwards it stays available in the settings card.
    var canManageMedia by remember { mutableStateOf(Originals.canManageMedia(context)) }
    var afterManageMedia by remember { mutableStateOf<(() -> Unit)?>(null) }
    var offerManageMedia by remember { mutableStateOf(false) }
    val manageMediaSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        canManageMedia = Originals.canManageMedia(context)
        afterManageMedia?.invoke()
        afterManageMedia = null
    }
    fun openManageMedia() {
        val page = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${context.packageName}"))
        try {
            manageMediaSettings.launch(page)
        } catch (_: ActivityNotFoundException) {
            vm.message = "Not available on this phone"
            afterManageMedia?.invoke()
            afterManageMedia = null
        }
    }
    fun askToReplace(uris: List<Uri>, then: () -> Unit) {
        if (Originals.canOfferManageMedia && !Originals.canManageMedia(context) && !vm.manageMediaOffered) {
            vm.manageMediaOffered = true
            afterManageMedia = { askToWrite(uris, then) }
            offerManageMedia = true
        } else {
            askToWrite(uris, then)
        }
    }
    // Asked before several files are dealt with at once, if some are videos that become MP4.
    var confirmTypes by remember { mutableStateOf<Pair<List<String>, () -> Unit>?>(null) }
    fun warnTypes(changes: List<String>, then: () -> Unit) {
        if (changes.isEmpty()) then() else confirmTypes = changes to then
    }
    // What a file not compressed yet will turn into with these settings.
    fun planned(e: MediaEntry): String? = when {
        e.becomesMp4 -> "${e.typeName} → MP4"
        e.mime == "image/png" && vm.imageSettings.format == ImageFormat.AUTO -> "PNG → WebP"
        e.kind == MediaKind.GIF && vm.gifSettings.output != GifOutput.GIF -> "GIF → ${vm.gifSettings.output.label}"
        else -> null
    }
    // "Decide after": replace the originals of the given waiting items.
    val replaceChosen: (List<Long>) -> Unit = { ids ->
        scope.launch {
            val uris = vm.prepareChosenReplace(ids)
            if (uris.isEmpty()) vm.message = "Original not found"
            else askToReplace(uris) { vm.replaceChosen(ids) }
        }
    }
    fun startCompress() {
        if (vm.saveMode != SaveMode.REPLACE) {
            vm.compressAll(vm.saveMode)
            return
        }
        warnTypes(vm.items.filter { it.status == ItemStatus.PENDING || it.status == ItemStatus.FAILED }.mapNotNull(::planned)) {
            scope.launch {
                val uris = vm.prepareReplace()
                if (uris.isEmpty()) {
                    vm.compressAll(SaveMode.REPLACE) // Items report why they can't be replaced.
                } else {
                    askToReplace(uris) { vm.compressAll(SaveMode.REPLACE) }
                }
            }
        }
    }
    // Originals left broken by a replace that was cut short: put them back.
    fun restoreInterrupted() {
        scope.launch {
            val uris = vm.prepareRestore()
            if (uris.isEmpty()) vm.restoreInterrupted() else askToWrite(uris) { vm.restoreInterrupted() }
        }
    }
    // Photo access lets the app read each original's name, folder and dates (asked once).
    val mediaPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startCompress() }
    val listState = rememberLazyListState()
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateChecker.Update?>(null) }
    val proceed = {
        val location = android.Manifest.permission.ACCESS_MEDIA_LOCATION
        when {
            !Originals.hasReadPermission(context) -> mediaPermission.launch(Originals.READ_PERMISSIONS + location)
            // Needed for an exact backup before replacing. Android grants it along with photo access.
            vm.saveMode != SaveMode.COPY && !Originals.canReadLocation(context) -> mediaPermission.launch(arrayOf(location))
            else -> startCompress()
        }
    }

    // For the notification showing how far compressing is while the app is in the background; asked for once.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { proceed() }
    val onCompress = {
        settingsOpen = false
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        val prefs = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notifications", false) &&
            context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            notifications.launch(permission)
        } else {
            proceed()
        }
    }

    // Pulling the list down looks for an update.
    var checking by remember { mutableStateOf(false) }
    fun checkForUpdate() {
        checking = true
        scope.launch {
            UpdateChecker.checkNow()
                .onSuccess { found ->
                    if (found == null) vm.message = "You're up to date"
                    else { update = found; listState.animateScrollToItem(0) }
                }
                .onFailure { vm.message = "Couldn't check for updates" }
            checking = false
        }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        vm.message?.let { snackbar.showSnackbar(it); vm.message = null }
    }
    var confirmReset by remember { mutableStateOf(false) }
    // Check whenever the app comes back to the foreground (not just on a cold start), at most once a minute.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canManageMedia = Originals.canManageMedia(context)
            if (update == null) UpdateChecker.checkThrottled()?.let { update = it }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("Compressor", fontWeight = FontWeight.SemiBold)
                            Text(
                                " v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, bottom = 3.dp),
                            )
                        }
                        // All-time savings, kept small; tap for details and reset.
                        Text(
                            "Saved ${formatSize(vm.stats.totalSaved)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .clickable { confirmReset = true }
                                .padding(horizontal = 10.dp, vertical = 2.dp),
                        )
                    }
                },
                actions = {
                    // Both go through Android's trash, which needs Android 11.
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        IconButton(onClick = onTrash) { Icon(Icons.Outlined.Delete, "Trash") }
                        FilledTonalButton(
                            onClick = onDuplicates, enabled = !vm.isRunning,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.padding(end = 12.dp).height(36.dp),
                        ) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Find duplicates", maxLines = 1, softWrap = false) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            BottomActions(
                vm, onCompress,
                onReplaceAll = {
                    val waiting = vm.items.filter { it.awaitingChoice }
                    warnTypes(waiting.mapNotNull { e -> e.newType?.let { "${e.typeName} → $it" } }) { replaceChosen(waiting.map { it.id }) }
                },
                onRedo = {
                    // Queue the files again and bring up the settings, so they can be changed before compressing.
                    vm.resetFinished()
                    settingsOpen = true
                    scope.launch { listState.animateScrollToItem(if (update != null) 2 else 1) }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(isRefreshing = checking, onRefresh = ::checkForUpdate, modifier = Modifier.fillMaxSize().padding(padding)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            update?.let { u -> item { UpdateBanner(u, onDismiss = { update = null }) } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = { onPick(PickKind.PHOTOS) },
                        modifier = Modifier.weight(1f), enabled = !vm.isRunning, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) { Icon(Icons.Filled.Image, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Images", maxLines = 1, softWrap = false) }
                    FilledTonalButton(
                        onClick = { onPick(PickKind.VIDEOS) },
                        modifier = Modifier.weight(1f), enabled = !vm.isRunning, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) { Icon(Icons.Filled.Movie, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Videos", maxLines = 1, softWrap = false) }
                    FilledTonalButton(
                        onClick = { onPick(PickKind.GIFS) },
                        modifier = Modifier.weight(1f), enabled = !vm.isRunning, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) { Icon(Icons.Filled.Gif, null, Modifier.size(22.dp)); Spacer(Modifier.width(4.dp)); Text("GIFs", maxLines = 1, softWrap = false) }
                }
            }
            // The key keeps the card open and in place when the update banner appears above it.
            item(key = "settings") {
                SettingsCard(
                    vm, settingsOpen, onToggle = { settingsOpen = !settingsOpen },
                    canManageMedia = canManageMedia, onManageMedia = ::openManageMedia,
                )
            }
            items(vm.items, key = { it.id }) { entry ->
                ItemRow(
                    entry, imageLoader, canEdit = !vm.isRunning,
                    onRemove = { vm.remove(entry.id) },
                    onCompare = { onCompare(entry.id) },
                    onReplace = { replaceChosen(listOf(entry.id)) },
                    onKeepBoth = { vm.keepBoth(entry.id) },
                    onDelete = { vm.deleteCompressed(entry.id) },
                    onRetry = {
                        vm.retry(entry.id)
                        settingsOpen = true
                        scope.launch { listState.animateScrollToItem(if (update != null) 2 else 1) }
                    },
                )
            }
        }
        }
    }

    confirmTypes?.let { (changes, then) ->
        AlertDialog(
            onDismissRequest = { confirmTypes = null },
            title = { Text(if (changes.size == 1) "1 file will change type" else "${changes.size} files will change type") },
            text = {
                Column {
                    changes.groupingBy { it }.eachCount().forEach { (change, n) -> Text("$n × $change") }
                    Spacer(Modifier.height(8.dp))
                    Muted("Replaced originals go to the trash.")
                }
            },
            confirmButton = { TextButton(onClick = { confirmTypes = null; then() }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { confirmTypes = null }) { Text("Cancel") } },
        )
    }

    if (offerManageMedia) {
        val notNow = {
            offerManageMedia = false
            afterManageMedia?.invoke()
            afterManageMedia = null
        }
        AlertDialog(
            onDismissRequest = notNow,
            title = { Text("Stop asking each time?") },
            text = {
                Text(
                    "Turn on media management for Compressor on the next screen.",
                )
            },
            confirmButton = { TextButton(onClick = { offerManageMedia = false; openManageMedia() }) { Text("Open settings") } },
            dismissButton = { TextButton(onClick = notNow) { Text("Not now") } },
        )
    }

    if (vm.interrupted.isNotEmpty()) {
        val n = vm.interrupted.size
        AlertDialog(
            onDismissRequest = {},
            title = { Text(if (n == 1) "Restore 1 original?" else "Restore $n originals?") },
            text = {
                Column {
                    Text("Replacing was interrupted. These originals were backed up:")
                    Spacer(Modifier.height(8.dp))
                    vm.interrupted.take(5).forEach { Muted(it.name) }
                    if (n > 5) Muted("and ${n - 5} more")
                }
            },
            confirmButton = { TextButton(onClick = { restoreInterrupted() }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = vm::postponeRestore) { Text("Later") } },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Total space saved") },
            text = {
                Column {
                    Text(formatSize(vm.stats.totalSaved), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("${vm.stats.totalFiles} file(s) · ${formatPercent(vm.stats.totalPercent)} smaller overall")
                    Spacer(Modifier.height(8.dp))
                    Muted("Reset only clears this counter.")
                }
            },
            confirmButton = { TextButton(onClick = { confirmReset = false }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { vm.stats.reset(); confirmReset = false }) { Text("Reset") } },
        )
    }
}

/** The image format that will be used: replacing only does Auto or Same, whatever was chosen for copies. */
private fun usedFormat(vm: CompressorViewModel): ImageFormat {
    val chosen = vm.imageSettings.format
    return if (vm.saveMode == SaveMode.COPY || chosen == ImageFormat.AUTO) chosen else ImageFormat.SAME
}

/** A setting's name and its values, in the collapsed settings card. */
@Composable
private fun SummaryRow(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(60.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsCard(
    vm: CompressorViewModel,
    open: Boolean,
    onToggle: () -> Unit,
    canManageMedia: Boolean,
    onManageMedia: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Settings", style = MaterialTheme.typography.titleSmall)
                val i = vm.imageSettings
                val v = vm.videoSettings
                val g = vm.gifSettings
                // One line per kind of file, so each reads on its own.
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    SummaryRow("Saving", vm.saveMode.label)
                    SummaryRow(
                        "Images",
                        "Quality ${i.quality}, ${if (i.maxDimension == 0) "full size" else "max ${i.maxDimension} px"}, " +
                            when (usedFormat(vm)) {
                                ImageFormat.AUTO -> "PNG as WebP"
                                ImageFormat.SAME -> "same format"
                                else -> "as ${i.format.label}"
                            },
                    )
                    SummaryRow(
                        "Videos",
                        "${if (v.resolution == VideoResolution.ORIGINAL) "original size" else v.resolution.label}, ${v.quality.label.lowercase()}, ${v.codec.label}, as MP4",
                    )
                    SummaryRow(
                        "GIFs",
                        listOfNotNull(
                            if (g.output == GifOutput.GIF) "${g.colors} colors" else "as ${g.output.label}",
                            g.maxFps.takeIf { it > 0 }?.let { "$it fps" },
                            g.maxWidth.takeIf { it > 0 }?.let { "max $it px" },
                        ).joinToString(", "),
                    )
                }
            }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("SAVING", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                OptionRow(SaveMode.entries, enabled = !vm.isRunning, selected = { m -> vm.saveMode == m }, label = { m -> m.chip }) { m ->
                    vm.saveMode = m
                }
                Text(
                    when (vm.saveMode) {
                        SaveMode.ASK ->
                            "Compare first, then replace the original, keep both or discard."
                        SaveMode.REPLACE ->
                            "Replaces the original. Keeps its name, folder and dates." + if (canManageMedia) "" else " Android asks each time."
                        SaveMode.COPY ->
                            "Saves a copy in Pictures/Compressor or Movies/Compressor."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (vm.saveMode != SaveMode.COPY && Originals.canOfferManageMedia && !canManageMedia) {
                    FilledTonalButton(onClick = onManageMedia, contentPadding = PaddingValues(horizontal = 16.dp)) {
                        Icon(Icons.Filled.TaskAlt, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Stop asking each time")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("IMAGES", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("Quality: ${vm.imageSettings.quality}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = vm.imageSettings.quality.toFloat(),
                    onValueChange = { vm.imageSettings = vm.imageSettings.copy(quality = it.roundToInt()) },
                    valueRange = 10f..100f, steps = 17, enabled = !vm.isRunning,
                )
                Text(
                    "Lower = smaller file. 70–80 looks close to the original.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Longest side", style = MaterialTheme.typography.bodyMedium)
                OptionRow(listOf(0, 4096, 2560, 1920, 1280), enabled = !vm.isRunning, selected = { d -> vm.imageSettings.maxDimension == d }, label = { d -> if (d == 0) "Original" else "$d" }) { d ->
                    vm.imageSettings = vm.imageSettings.copy(maxDimension = d)
                }
                Text("Output format", style = MaterialTheme.typography.bodyMedium)
                // Replacing can't turn files into a chosen type, so those are grayed out; the choice made for copies is kept.
                val copies = vm.saveMode == SaveMode.COPY
                OptionRow(
                    ImageFormat.entries, enabled = !vm.isRunning, selected = { f -> usedFormat(vm) == f }, label = { f -> f.label },
                    available = { f -> copies || f == ImageFormat.AUTO || f == ImageFormat.SAME },
                ) { f ->
                    vm.imageSettings = vm.imageSettings.copy(format = f)
                }
                Text(
                    when (usedFormat(vm)) {
                        ImageFormat.AUTO -> "PNG becomes WebP. JPEG and WebP keep their type."
                        ImageFormat.SAME -> "Keeps the type. Quality has no effect on PNG."
                        ImageFormat.JPEG -> "Everything becomes JPEG."
                        ImageFormat.WEBP -> "Everything becomes WebP."
                    } + if (copies) "" else " JPEG and WebP options and HEIC photos need Keep original.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))
                Text("VIDEOS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("Output resolution", style = MaterialTheme.typography.bodyMedium)
                OptionRow(VideoResolution.entries, enabled = !vm.isRunning, selected = { r -> vm.videoSettings.resolution == r }, label = { r -> r.label }) { r ->
                    vm.videoSettings = vm.videoSettings.copy(resolution = r)
                }
                Text("Quality", style = MaterialTheme.typography.bodyMedium)
                OptionRow(VideoQuality.entries, enabled = !vm.isRunning, selected = { q -> vm.videoSettings.quality == q }, label = { q -> q.label }) { q ->
                    vm.videoSettings = vm.videoSettings.copy(quality = q)
                }
                run {
                    // Example bitrate for this quality, at the chosen resolution (1080p for Original), 30 fps, 16:9.
                    val short = vm.videoSettings.resolution.shortSide.takeIf { it > 0 } ?: 1080
                    val mbps = short * short * 16.0 / 9 * 30 * vm.videoSettings.quality.bitsPerPixel / 1_000_000
                    Text(
                        "About ${String.format(java.util.Locale.US, "%.1f", mbps)} Mbps at ${short}p, 30 fps. Max 85% of the original.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Codec", style = MaterialTheme.typography.bodyMedium)
                OptionRow(VideoCodec.entries, enabled = !vm.isRunning, selected = { c -> vm.videoSettings.codec == c }, label = { c -> c.label }) { c ->
                    vm.videoSettings = vm.videoSettings.copy(codec = c)
                }
                Text(
                    "H.265: smaller. H.264: plays everywhere.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))
                Text("GIFS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                val g = vm.gifSettings
                Text("Save as", style = MaterialTheme.typography.bodyMedium)
                OptionRow(GifOutput.entries, enabled = !vm.isRunning, selected = { o -> g.output == o }, label = { o -> o.label }) { o ->
                    vm.gifSettings = g.copy(output = o)
                }
                // Always two lines, so switching doesn't change the height and move the list.
                Text(
                    when (g.output) {
                        GifOutput.GIF -> "Keeps the GIF format."
                        GifOutput.WEBP -> "Smaller than GIFs and still loops. Uses image quality setting."
                        GifOutput.MP4 -> "Smallest file size. Uses video quality and codec settings."
                    },
                    minLines = 2,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Max width", style = MaterialTheme.typography.bodyMedium)
                OptionRow(listOf(0, 640, 480, 320), enabled = !vm.isRunning, selected = { w -> g.maxWidth == w }, label = { w -> if (w == 0) "Original" else "$w px" }) { w ->
                    vm.gifSettings = g.copy(maxWidth = w)
                }
                // Stays in place for WebP and MP4, faded: taking it away would change the height and move the list.
                val gif = g.output == GifOutput.GIF
                // Dimming is the fade-in played backwards, so both look as long: with the same curve, dimming's slow end
                // would fall on the dark side, where it can't be seen. "(GIF only)" comes and goes with it.
                val dim by updateTransition(!gif, label = "colors").animateFloat(
                    transitionSpec = {
                        if (targetState) tween(200, easing = { 1f - FastOutSlowInEasing.transform(1f - it) }) else tween(200, easing = FastOutSlowInEasing)
                    },
                    label = "dim",
                ) { if (it) 1f else 0f }
                Column(Modifier.alpha(1f - 0.62f * dim), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row {
                        Text("Colors", style = MaterialTheme.typography.bodyMedium)
                        Text(" (GIF only)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.alpha(dim))
                    }
                    OptionRow(listOf(256, 128, 64, 32), enabled = !vm.isRunning && gif, selected = { c -> g.colors == c }, label = { c -> "$c" }) { c ->
                        vm.gifSettings = g.copy(colors = c)
                    }
                }
                Text("Frame rate", style = MaterialTheme.typography.bodyMedium)
                OptionRow(listOf(0, 20, 15, 10), enabled = !vm.isRunning, selected = { f -> g.maxFps == f }, label = { f -> if (f == 0) "Original" else "$f fps" }) { f ->
                    vm.gifSettings = g.copy(maxFps = f)
                }
                Text(
                    if (g.output == GifOutput.GIF) "Fewer colors and frames = smaller file." else "Fewer frames = smaller file.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemRow(
    entry: MediaEntry,
    imageLoader: ImageLoader,
    canEdit: Boolean,
    onRemove: () -> Unit,
    onCompare: () -> Unit,
    onReplace: () -> Unit,
    onKeepBoth: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().clickable(enabled = entry.hasResult, onClick = onCompare),
    ) {
        Row(Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp))) {
                AsyncImage(
                    model = entry.uri, imageLoader = imageLoader, contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
                if (entry.kind == MediaKind.GIF) {
                    Text(
                        "GIF", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.BottomStart).padding(3.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 3.dp),
                    )
                }
                if (entry.kind == MediaKind.VIDEO) {
                    Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(24.dp))
                }
            }
            Column(Modifier.weight(1f).padding(start = 10.dp, end = 2.dp)) {
                Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                when (entry.status) {
                    ItemStatus.PENDING -> Muted("${formatSize(entry.originalSize)} · waiting")
                    ItemStatus.RUNNING -> {
                        Muted("${formatSize(entry.originalSize)} · compressing…")
                        Spacer(Modifier.height(6.dp))
                        // Videos and GIFs report how far they are, from zero on: the moving bar in its place until the first
                        // figure looked like a second bar that started over. Photos report nothing.
                        if (entry.kind != MediaKind.IMAGE) {
                            ProgressBar(progress = { entry.progress }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    ItemStatus.DONE -> {
                        Muted(
                            "${formatSize(entry.originalSize)} → ${formatSize(entry.compressedSize)}" +
                                if (entry.replaced) { entry.newType?.let { " · replaced with $it" } ?: " · original replaced" } else if (entry.savedUri != null) " · both kept" else ""
                        )
                        Resolution(entry)
                        Text(
                            (if (entry.awaitingChoice) "Saves " else "Saved ") +
                                "${formatSize(entry.savedBytes)} (${formatPercent(entry.savedPercent)})",
                            color = SavedColor, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                        )
                        entry.error?.let { Text(it, color = ErrorRed, style = MaterialTheme.typography.bodySmall) } // a failed replace
                        if (entry.awaitingChoice) {
                            Spacer(Modifier.height(6.dp))
                            // On a narrow screen or with large text, the second button goes below instead of being cut off.
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val padding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                FilledTonalButton(onClick = onReplace, enabled = canEdit, contentPadding = padding, modifier = Modifier.height(32.dp)) {
                                    Text(entry.newType?.let { "Replace with $it" } ?: "Replace original", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                                FilledTonalButton(onClick = onKeepBoth, enabled = canEdit, contentPadding = padding, modifier = Modifier.height(32.dp)) {
                                    Text("Keep both", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
                        }
                    }
                    ItemStatus.NO_GAIN -> {
                        Muted("${formatSize(entry.originalSize)} → ${formatSize(entry.compressedSize)}")
                        Resolution(entry)
                        Text(
                            "No space saved",
                            color = WarnAmber, style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(6.dp))
                        FilledTonalButton(
                            onClick = onRetry, enabled = canEdit,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(32.dp),
                        ) { Text("Retry with new settings", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                    }
                    ItemStatus.FAILED -> {
                        Muted(formatSize(entry.originalSize))
                        Text("Failed: ${entry.error}", color = ErrorRed, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    }
                }
            }
            if (entry.hasResult) {
                // One above the other, which leaves the width to the buttons beside them.
                Column {
                    IconButton(onClick = onCompare) { Icon(Icons.Filled.Compare, "Compare") }
                    if (entry.canDelete) {
                        IconButton(onClick = onDelete, enabled = canEdit) {
                            Icon(Icons.Filled.Delete, "Delete compressed version", tint = ErrorRed)
                        }
                    }
                }
            } else if (canEdit) {
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Remove") }
            }
        }
    }
}

/** The size in pixels before and after, on the line under the change in file size. */
@Composable
private fun Resolution(entry: MediaEntry) {
    resolutionChange(entry)?.let { Muted(it) }
    if (entry.audioConverted) Muted("Audio converted")
    // Replaced files say so on the line above.
    if (!entry.replaced && entry.status == ItemStatus.DONE) entry.newType?.let {
        Text("${entry.typeName} → $it", style = MaterialTheme.typography.bodySmall, color = WarnAmber)
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BottomActions(vm: CompressorViewModel, onCompress: () -> Unit, onReplaceAll: () -> Unit, onRedo: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            if (vm.batchOriginal > 0) {
                Text(
                    (if (vm.awaitingCount > 0) "This batch: can save " else "This batch: saved ") +
                        "${formatSize(vm.batchSaved)} (${formatPercent(vm.batchSaved * 100.0 / vm.batchOriginal)})",
                    color = SavedColor,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (vm.isRunning) {
                    val done = vm.items.count { it.status == ItemStatus.DONE || it.status == ItemStatus.NO_GAIN || it.status == ItemStatus.FAILED }
                    Text("Working… $done/${vm.items.size}", modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = vm::cancel) { Text("Cancel") }
                } else {
                    val pending = vm.pendingCount
                    val finished = vm.items.any { it.hasResult }
                    val awaiting = vm.awaitingCount
                    OutlinedButton(onClick = vm::clear, enabled = vm.items.isNotEmpty()) { Text("Clear") }
                    if (pending == 0 && awaiting > 0) {
                        // "Decide after": everything is compressed; one tap replaces all the waiting originals.
                        Spacer(Modifier.weight(1f))
                        Button(onClick = onReplaceAll) { Text("Replace all $awaiting") }
                        return@Row
                    }
                    if (pending == 0 && finished) {
                        // Nothing to compress until the files are queued again, so this takes the Compress button's place.
                        OutlinedButton(onClick = onRedo, modifier = Modifier.weight(1f)) {
                            Text("Change settings", maxLines = 1, softWrap = false)
                        }
                        return@Row
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onCompress, enabled = pending > 0) {
                        Text(if (pending > 0) "Compress $pending" else "Compress")
                    }
                }
            }
        }
    }
}

/** "Update available" card: one tap downloads the new APK and starts Android's installer. */
@Composable
private fun UpdateBanner(u: UpdateChecker.Update, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var status by remember { mutableStateOf("You have v${BuildConfig.VERSION_NAME}") }

    fun start() {
        progress = 0f
        status = "Downloading…"
        scope.launch {
            try {
                UpdateInstaller.downloadAndInstall(context, u.downloadUrl) { p -> progress = p }
                status = "Installing…"
            } catch (e: Exception) {
                status = "Update failed: ${e.message}"
            }
            progress = null
        }
    }

    // Android requires a one-time "Install unknown apps" permission for Compressor; continue right after.
    val allowInstalls = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (UpdateInstaller.canInstall(context)) start() else status = "Allow installs to update"
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    // Opens the release's page on GitHub, with what's new.
                    Text(
                        "Update available: v${u.version}", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClickLabel = "Open release page") {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.pageUrl)))
                            } catch (_: ActivityNotFoundException) {
                                status = "No browser found"
                            }
                        }.padding(vertical = 4.dp),
                    )
                    Muted(status)
                }
                if (progress == null) {
                    TextButton(onClick = onDismiss) { Text("Later") }
                    Button(onClick = {
                        if (UpdateInstaller.canInstall(context)) {
                            start()
                        } else {
                            allowInstalls.launch(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                            )
                        }
                    }) { Text("Update") }
                }
            }
            progress?.let { p ->
                Spacer(Modifier.height(6.dp))
                ProgressBar(progress = { p }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
            }
        }
    }
}

/**
 * A row of equal-width choices that always fits on one line (no wrapping), for settings with a few options.
 */
@Composable
private fun <T> OptionRow(
    options: List<T>,
    enabled: Boolean,
    selected: (T) -> Boolean,
    label: (T) -> String,
    /** Choices that don't go with another setting are grayed out. */
    available: (T) -> Boolean = { true },
    onSelect: (T) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o ->
            val on = selected(o)
            Surface(
                onClick = { onSelect(o) },
                enabled = enabled && available(o),
                shape = RoundedCornerShape(8.dp),
                color = if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                contentColor = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                border = if (on) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.weight(1f).height(34.dp).alpha(if (available(o)) 1f else 0.3f),
            ) {
                Box(Modifier.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    Text(
                        label(o),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
