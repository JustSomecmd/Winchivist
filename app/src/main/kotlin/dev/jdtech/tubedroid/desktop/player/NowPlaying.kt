package dev.jdtech.tubedroid.desktop.player

import dev.jdtech.tubedroid.desktop.AppGraph
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Gives mpv the picture of what plays, as cover art, which mpv shows in Windows' media controls:
 * the media flyout, the lock screen and the taskbar's preview. Windows reads the picture itself, so
 * it's handed over as a file of the app's own rather than as an address, which for the archive and
 * TubeArchivist would need their token. The picture is added without being picked, so a video plays
 * on as it was.
 */
internal fun showCover(app: AppGraph, session: PlayerSession, scope: CoroutineScope) {
    val item = session.item ?: return
    val address = item.picture ?: return
    scope.launch {
        val file =
            withContext(Dispatchers.IO) { runCatching { fetchCover(app, address) }.getOrNull() }
                ?: return@launch
        if (session.item?.id != item.id) return@launch
        session.player?.command("video-add", file.path, "auto", "Cover", "", "yes")
    }
}

private val pictures by lazy {
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

// Each player's picture stays while the newest few are kept, as several tabs can play at once
private const val COVERS_KEPT = 12

/** Saves the picture at [address] in the app's own folder. */
private fun fetchCover(app: AppGraph, address: String): File? {
    val url = address.toHttpUrlOrNull() ?: return null
    val tubeArchivist = app.api.baseUrl?.toHttpUrlOrNull()
    // Each server's token only ever goes to that server
    val header =
        when {
            tubeArchivist != null &&
                url.scheme == tubeArchivist.scheme &&
                url.host == tubeArchivist.host &&
                url.port == tubeArchivist.port -> app.api.authHeader
            app.jrwi.api.isArchiverUrl(url) -> app.jrwi.api.authHeader
            else -> null
        }
    val request =
        Request.Builder().url(url).apply { header?.let { header("Authorization", it) } }.build()
    val folder =
        File(
            System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir"),
            "Winchivist/now-playing",
        )
    folder.mkdirs()
    val extension =
        url.encodedPath.substringAfterLast('.', "").takeIf { it.length in 3..4 } ?: "jpg"
    val file = File(folder, "cover-${address.hashCode().toUInt()}.$extension")
    if (!file.isFile) {
        pictures.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            file.outputStream().use { out -> response.body.byteStream().use { it.copyTo(out) } }
        }
    }
    file.setLastModified(System.currentTimeMillis())
    folder
        .listFiles()
        ?.sortedByDescending { it.lastModified() }
        ?.drop(COVERS_KEPT)
        ?.forEach { it.delete() }
    return file
}
