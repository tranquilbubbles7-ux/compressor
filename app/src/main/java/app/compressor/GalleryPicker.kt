package app.compressor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract

/**
 * Opens the phone's own gallery app (Samsung Gallery, Google Photos, ...) for multi-select, instead of the
 * system photo picker, so you can browse albums/folders the way you normally do.
 */
object GalleryPicker {

    /** Packages that are the system photo picker rather than a real gallery app. */
    private fun isSystemPicker(pkg: String) =
        pkg.contains("photopicker") || pkg.endsWith("providers.media.module") || pkg == "com.android.providers.media" ||
            pkg == "com.android.documentsui" || pkg == "com.google.android.documentsui"

    /** Galleries with folder browsing, tried before Google Photos when nothing is set as default. */
    private val PREFERRED = listOf(
        "com.sec.android.gallery3d", // Samsung
        "com.miui.gallery", // Xiaomi
        "com.coloros.gallery3d", "com.oneplus.gallery", "com.oplus.gallery", // Oppo / OnePlus / Realme
        "com.huawei.photos", "com.android.gallery3d", "com.motorola.gallery",
        "com.google.android.apps.photos",
    )

    fun intent(context: Context, video: Boolean): Intent? {
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val base = Intent(Intent.ACTION_PICK)
            .setDataAndType(collection, if (video) "video/*" else "image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val pm = context.packageManager
        val galleries: List<ActivityInfo> = pm.queryIntentActivities(base, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo }
            .filter { !isSystemPicker(it.packageName) }
        if (galleries.isEmpty()) return null

        val defaultPkg = pm.resolveActivity(base, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val chosen = galleries.firstOrNull { it.packageName == defaultPkg }
            ?: PREFERRED.firstNotNullOfOrNull { p -> galleries.firstOrNull { it.packageName == p } }
            ?: galleries.first()
        return Intent(base).setClassName(chosen.packageName, chosen.name)
    }

    /** Takes a ready-made intent and returns every uri the gallery handed back (one or many). */
    class Contract : ActivityResultContract<Intent, List<Uri>>() {
        override fun createIntent(context: Context, input: Intent) = input

        override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
            if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
            val uris = mutableListOf<Uri>()
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add) }
            if (uris.isEmpty()) intent.data?.let(uris::add)
            return uris
        }
    }
}
