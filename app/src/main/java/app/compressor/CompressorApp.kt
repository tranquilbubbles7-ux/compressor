package app.compressor

import android.app.Application
import android.os.Build
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Holds view models that live as long as the app rather than the screen, so a long search goes on when the app is
 * closed with Back or sent to the background (and its results are there when it is opened again).
 */
class CompressorApp : Application(), ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) AutoDelete.start(this)
    }
}
