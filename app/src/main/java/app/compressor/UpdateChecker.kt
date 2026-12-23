package app.compressor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Looks up the newest GitHub release and reports it if it is newer than the installed app. */
object UpdateChecker {

    data class Update(val version: String, val downloadUrl: String, val pageUrl: String)

    private var lastCheck = 0L

    /** [check], but skipped if one ran in the last minute (the app re-checks each time it returns to the foreground). */
    suspend fun checkThrottled(): Update? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastCheck != 0L && now - lastCheck < 60_000) return null
        lastCheck = now
        return latest()
    }

    /** Offline or rate-limited: just try again later. */
    private suspend fun latest(): Update? = checkNow().getOrNull()

    /** The newer release, or null if there is none; a failure if GitHub couldn't be asked. */
    suspend fun checkNow(): Result<Update?> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            check(conn.responseCode == 200)
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = json.getString("tag_name").removePrefix("v")
            if (!isNewer(version, BuildConfig.VERSION_NAME)) return@runCatching null
            val assets = json.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") }
                ?: return@runCatching null
            Update(version, apk.getString("browser_download_url"), json.getString("html_url"))
        }
    }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }
}
