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

    fun intent(context: Context, kind: PickKind): Intent? {
        val video = kind == PickKind.VIDEOS
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val base = Intent(Intent.ACTION_PICK)
            .setDataAndType(collection, if (video) "video/*" else if (kind == PickKind.GIFS) "image/gif" else "image/*")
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

    /** What can be picked from the files view: every format the app compresses. */
    private val FILE_TYPES = arrayOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/gif", "video/mp4", "video/*")

    /**
     * Android's files view, for files the in-app gallery doesn't list. It also lists the gallery apps
     * (under "Browse files in other apps"), which hand what is picked there back here.
     */
    fun filesIntent(context: Context, kind: PickKind): Intent {
        // Sent to the files app itself: newer Android versions otherwise show the photo picker for photos and videos.
        val files = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PackageManager.MATCH_SYSTEM_ONLY,
        ).firstOrNull()?.activityInfo?.packageName
        return Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(when (kind) { PickKind.VIDEOS -> "video/*"; PickKind.GIFS -> "image/gif"; PickKind.PHOTOS -> "image/*" })
            .putExtra(Intent.EXTRA_MIME_TYPES, if (kind == PickKind.GIFS) arrayOf("image/gif") else FILE_TYPES)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .apply { if (files != null) setPackage(files) }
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
