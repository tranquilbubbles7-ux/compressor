package app.compressor

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** All-time totals, persisted across app launches. */
class Stats(context: Context) {
    private val prefs = context.getSharedPreferences("stats", Context.MODE_PRIVATE)

    var totalSaved by mutableLongStateOf(prefs.getLong(KEY_SAVED, 0))
        private set
    var totalOriginal by mutableLongStateOf(prefs.getLong(KEY_ORIGINAL, 0))
        private set
    var totalFiles by mutableIntStateOf(prefs.getInt(KEY_FILES, 0))
        private set

    val totalPercent: Double
        get() = if (totalOriginal > 0) totalSaved * 100.0 / totalOriginal else 0.0

    fun add(originalBytes: Long, savedBytes: Long, files: Int) {
        totalSaved = (totalSaved + savedBytes).coerceAtLeast(0)
        totalOriginal = (totalOriginal + originalBytes).coerceAtLeast(0)
        totalFiles = (totalFiles + files).coerceAtLeast(0)
        persist()
    }

    fun reset() {
        totalSaved = 0; totalOriginal = 0; totalFiles = 0
        persist()
    }

    private fun persist() {
        prefs.edit()
            .putLong(KEY_SAVED, totalSaved)
            .putLong(KEY_ORIGINAL, totalOriginal)
            .putInt(KEY_FILES, totalFiles)
            .apply()
    }

    private companion object {
        const val KEY_SAVED = "saved"
        const val KEY_ORIGINAL = "original"
        const val KEY_FILES = "files"
    }
}
