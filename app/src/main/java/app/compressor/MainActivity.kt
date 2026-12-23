package app.compressor

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import app.compressor.ui.AppTheme
import app.compressor.ui.CompareScreen
import app.compressor.ui.DuplicatesScreen
import app.compressor.ui.HomeScreen
import app.compressor.ui.PickerScreen
import app.compressor.ui.TrashScreen

internal const val ACTION_OPEN_TRASH = "app.compressor.OPEN_TRASH"

class MainActivity : ComponentActivity() {

    // Lives as long as the app, not this screen, so compressing goes on while the app is in the background or closed with Back.
    private val vm: CompressorViewModel by lazy {
        ViewModelProvider(application as CompressorApp, ViewModelProvider.AndroidViewModelFactory.getInstance(application))[CompressorViewModel::class.java]
    }
    // Lives as long as the app, not this screen, so a search goes on while the app is in the background or closed with Back.
    private val duplicates: DuplicatesViewModel by lazy {
        ViewModelProvider(application as CompressorApp, ViewModelProvider.AndroidViewModelFactory.getInstance(application))[DuplicatesViewModel::class.java]
    }

    private val trash: TrashViewModel by viewModels()

    /** Counts shares received while the app was already open. */
    private var shares by mutableIntStateOf(0)
    /** Counts taps on the search's notification, which opens the duplicates. */
    private var openDuplicates by mutableIntStateOf(0)
    /** Counts taps on the notification of auto-deleted screenshots, which opens the trash. */
    private var openTrash by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so keep the status/navigation bar icons light even when the phone is in light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            handleShare(intent)
            if (intent.action == ScanService.ACTION_OPEN_DUPLICATES) openDuplicates++
            if (intent.action == ACTION_OPEN_TRASH) openTrash++
        }

        val imageLoader = ImageLoader.Builder(this)
            .components {
                add(VideoFrameDecoder.Factory())
                add(ThumbnailFetcher.Factory())
                add(ThumbnailKeyer())
            }
            .crossfade(true)
            .build()

        setContent {
            AppTheme {
                var compareId by rememberSaveable { mutableStateOf<Long?>(null) }
                // What the picker is open for; null when closed.
                var picking by rememberSaveable { mutableStateOf<PickKind?>(null) }
                var showDuplicates by rememberSaveable { mutableStateOf(false) }
                var showTrash by rememberSaveable { mutableStateOf(false) }
                // Files shared while another screen is open: go to the list they were added to.
                LaunchedEffect(shares) {
                    if (shares > 0) { compareId = null; picking = null; showDuplicates = false; showTrash = false }
                }
                LaunchedEffect(openDuplicates) {
                    if (openDuplicates > 0) { compareId = null; picking = null; showTrash = false; showDuplicates = true }
                }
                LaunchedEffect(openTrash) {
                    if (openTrash > 0) { compareId = null; picking = null; showDuplicates = false; showTrash = true }
                }
                val running = vm.isRunning
                LaunchedEffect(running) {
                    // Keep the screen awake while a batch is compressing.
                    if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }

                val entry = compareId?.let { id -> vm.find(id) }
                val pickKind = picking
                // The main screen fades out with its button still reacting to the tap, instead of being cut off.
                // 0: the main screen (or one opened from it in place), 1: duplicates, 2: trash.
                AnimatedContent(
                    if (showDuplicates) 1 else if (showTrash) 2 else 0,
                    transitionSpec = {
                        val side = if (targetState > initialState) 1 else -1
                        (fadeIn(tween(220, delayMillis = 60)) + slideInHorizontally(tween(280)) { side * it / 10 }) togetherWith
                            (fadeOut(tween(120)) + slideOutHorizontally(tween(280)) { -side * it / 10 })
                    },
                    label = "duplicates",
                ) { screen ->
                    if (screen == 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        DuplicatesScreen(duplicates, remember { imageLoader }, onBack = { showDuplicates = false })
                    } else if (screen == 2 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        TrashScreen(trash, remember { imageLoader }, onBack = { showTrash = false })
                    } else if (pickKind != null) {
                        PickerScreen(
                            kind = pickKind,
                            imageLoader = remember { imageLoader },
                            onDone = { vm.add(it); picking = null },
                            onCancel = { picking = null },
                        )
                    } else if (entry != null && entry.hasResult) {
                        BackHandler { compareId = null }
                        CompareScreen(entry = entry, onBack = { compareId = null })
                    } else {
                        HomeScreen(vm = vm, imageLoader = remember { imageLoader }, onCompare = { compareId = it }, onPick = { picking = it }, onDuplicates = { showDuplicates = true }, onTrash = { showTrash = true })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (handleShare(intent)) shares++
        if (intent.action == ScanService.ACTION_OPEN_DUPLICATES) openDuplicates++
        if (intent.action == ACTION_OPEN_TRASH) openTrash++
    }

    override fun onStart() {
        super.onStart()
        ScanStatus.visible = true
    }

    override fun onStop() {
        super.onStop()
        ScanStatus.visible = false
    }

    /** Accepts photos/videos shared to the app from a gallery or file manager. False if nothing was shared. */
    private fun handleShare(intent: Intent): Boolean {
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        vm.add(uris)
        return uris.isNotEmpty()
    }
}
