package dev.jdtech.tubedroid.desktop.jrwi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.SharedSettings
import dev.jdtech.jellyfin.jrwi.JrwiShow
import dev.jdtech.tubedroid.desktop.AppGraph
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image

/** A show's two colours: the page's, and the accent for its stripe, its count and its fade. */
data class ShowColours(val main: Color, val accent: Color)

/**
 * The JRWI site's look, kept on this PC (archiver contract v0.39, `site_look`):
 * - the dice pattern the site lays under its pages, while the archiver's web app shows it;
 * - each show's picture, kept in Winchivist's own folder once read, so it shows at once and without
 *   the archiver, read again once a run and swapped in only when it changed;
 * - each show's colours, worked out from its picture, or as picked on the phone and shared through
 *   the coordinator (`jrwi_show_color.<show>`).
 *
 * A token goes only to the archiver's own address, as the pictures' own loader does.
 */
class JrwiLook(private val app: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val folder =
        File(
            System.getenv("LOCALAPPDATA") ?: System.getProperty("java.io.tmpdir"),
            "Winchivist/jrwi-look",
        )
    private val client = OkHttpClient()

    /** The site's pattern, while the archiver's web app shows it. */
    var pattern by mutableStateOf<ImageBitmap?>(null)
        private set

    private val pictures = mutableStateMapOf<String, File>()
    private val shapes = mutableStateMapOf<String, Float>()
    private val derived = mutableStateMapOf<String, ShowColours>()
    private val picked = mutableStateMapOf<String, Pair<Color?, Color?>>()

    /** The shows whose picture was read again this run, with the picture's address then. */
    private val readThisRun = mutableMapOf<String, String>()
    private var started = false

    // The page renders' look, which asks nothing
    @Volatile private var preview = false

    /** Shows what's kept from before, then asks the archiver and the coordinator. */
    fun start(events: Flow<CoordinatorEvent>) {
        if (started) return
        started = true
        scope.launch { keptFromBefore() }
        scope.launch { readSite() }
        scope.launch { readPicked() }
        scope.launch {
            events.collect { event ->
                val change = event.settingsChange ?: return@collect
                change.keys
                    .filter { SharedSettings.jrwiShowId(it) != null }
                    .forEach { key -> takePicked(key, change.settings[key]) }
            }
        }
    }

    /** What a show's picture is shown from: the copy on this PC, else its address. */
    fun pictureOf(show: JrwiShow): Any? {
        pictures[show.id]?.let {
            return it
        }
        return pictureAddress(show)?.let { app.jrwi.api.fileUrl(it) }
    }

    /** The picture's width over its height, once it has been read; null until then. */
    fun shapeOf(showId: String): Float? = shapes[showId]

    /** The show's colours: as picked on the phone, else from its picture; null until known. */
    fun coloursOf(showId: String): ShowColours? {
        val own = derived[showId]
        val chosen = picked[showId]
        val main = chosen?.first ?: own?.main ?: return null
        val accent = chosen?.second ?: own?.accent ?: lighter(main)
        return ShowColours(main, accent)
    }

    /** Reads the shows' pictures again, once a run each, or when a show's picture has moved. */
    fun follow(shows: List<JrwiShow>) {
        if (preview) return
        shows.forEach { show ->
            val address = pictureAddress(show) ?: return@forEach
            if (readThisRun[show.id] == address) return@forEach
            readThisRun[show.id] = address
            scope.launch { readPicture(show.id, address) }
        }
    }

    /** For the page renders, which have no archiver to ask. */
    fun showForPreview(pattern: ImageBitmap?, colours: Map<String, ShowColours>) {
        preview = true
        this.pattern = pattern
        derived.clear()
        derived.putAll(colours)
    }

    private fun pictureAddress(show: JrwiShow): String? = show.image ?: show.poster ?: show.banner

    // What's kept

    private suspend fun keptFromBefore() {
        val read =
            withContext(Dispatchers.IO) {
                folder.listFiles().orEmpty().mapNotNull { file ->
                    val name = file.name.takeIf { it.startsWith(SHOW_PREFIX) && '.' !in it }
                    val showId = name?.let { showIdOf(it.removePrefix(SHOW_PREFIX)) }
                    when {
                        name == null -> null
                        // A copy an older version kept under the show's own ID: read again anew
                        showId == null || SHOW_PREFIX + fileNameOf(showId) != name -> {
                            file.delete()
                            null
                        }
                        else -> showId to file
                    }
                }
            }
        read.forEach { (showId, file) -> takePicture(showId, file) }
        if (pattern == null) {
            val site = File(folder, SITE_FILE)
            val on = File(folder, SITE_ON_FILE).exists()
            if (on && site.isFile)
                pattern = decode(withContext(Dispatchers.IO) { site.readBytes() })
        }
    }

    private suspend fun takePicture(showId: String, file: File) {
        val bytes = withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
        val image = bytes?.let { decode(it) } ?: return
        pictures[showId] = file
        shapes[showId] = image.width.toFloat() / image.height.coerceAtLeast(1)
        withContext(Dispatchers.Default) { coloursFrom(image) }?.let { derived[showId] = it }
    }

    // The archiver

    private suspend fun readSite() {
        val api = app.jrwi.api
        if (!api.isConfigured || preview) return
        try {
            if (api.has(SITE_LOOK) != true) return
            val site = withContext(Dispatchers.IO) { api.getSite() }
            val background = site.background
            val onFile = File(folder, SITE_ON_FILE)
            if (!site.backgroundOn || background == null) {
                withContext(Dispatchers.IO) { onFile.delete() }
                pattern = null
                return
            }
            val siteFile = File(folder, SITE_FILE)
            val urlFile = File(folder, SITE_URL_FILE)
            // Its address changes only with a new picture
            val kept = withContext(Dispatchers.IO) { urlFile.takeIf { it.isFile }?.readText() }
            if (kept != background.url || !siteFile.isFile) {
                val bytes = fetch(api.fileUrl(background.url))?.bytes ?: return
                withContext(Dispatchers.IO) {
                    folder.mkdirs()
                    siteFile.writeBytes(bytes)
                    urlFile.writeText(background.url)
                }
            }
            withContext(Dispatchers.IO) {
                folder.mkdirs()
                onFile.writeText("on")
            }
            pattern = decode(withContext(Dispatchers.IO) { siteFile.readBytes() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("Couldn't read the JRWI site's look: $e")
        }
    }

    private suspend fun readPicture(showId: String, address: String) {
        val file = File(folder, SHOW_PREFIX + fileNameOf(showId))
        // Asked with what the kept copy was sent with, so an unchanged picture isn't sent again
        val tagFile = File(folder, file.name + ".tag")
        val kept = withContext(Dispatchers.IO) { tagFile.takeIf { it.isFile }?.readText() }
        val fetched =
            fetch(
                app.jrwi.api.fileUrl(address),
                kept?.takeIf { file.isFile && pictures[showId] != null },
            ) ?: return
        val bytes = fetched.bytes ?: return
        withContext(Dispatchers.IO) {
            folder.mkdirs()
            if (fetched.tag != null) tagFile.writeText(fetched.tag) else tagFile.delete()
        }
        val same =
            withContext(Dispatchers.IO) {
                file.isFile &&
                    file.length() == bytes.size.toLong() &&
                    digest(file.readBytes()) == digest(bytes)
            }
        if (same && pictures[showId] != null) return
        withContext(Dispatchers.IO) {
            folder.mkdirs()
            val part = File(folder, file.name + ".part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) {
                file.delete()
                part.renameTo(file)
            }
        }
        // A new file, so the picture loader doesn't show what it kept of the old one
        pictures.remove(showId)
        takePicture(showId, file)
    }

    /**
     * What a fetch got: the picture, or null when it's unchanged, and what to ask with next time.
     */
    private class Fetched(val bytes: ByteArray?, val tag: String?)

    /**
     * Fetches a picture of at most [MAX_BYTES], asking with [tag] (a kept ETag or date) whether it
     * changed. Null when it couldn't be had.
     */
    private suspend fun fetch(url: String?, tag: String? = null): Fetched? {
        if (url == null) return null
        val api = app.jrwi.api
        return try {
            withContext(Dispatchers.IO) {
                val request =
                    Request.Builder()
                        .url(url)
                        .apply {
                            val target = url.toHttpUrlOrNull()
                            // The archiver's token only to the archiver's own address
                            if (target != null && api.isArchiverUrl(target)) {
                                api.authHeader?.let { header("Authorization", it) }
                            }
                            when {
                                tag == null -> {}
                                tag.startsWith(ETAG) ->
                                    header("If-None-Match", tag.removePrefix(ETAG))
                                tag.startsWith(DATE) ->
                                    header("If-Modified-Since", tag.removePrefix(DATE))
                            }
                        }
                        .build()
                client.newCall(request).execute().use { response ->
                    if (response.code == 304) return@use Fetched(null, tag)
                    if (!response.isSuccessful) return@use null
                    // A picture far bigger than any show's is refused rather than held in memory
                    if (response.body.contentLength() > MAX_BYTES) return@use null
                    val bytes = response.body.byteStream().readNBytes(MAX_BYTES + 1)
                    if (bytes.size > MAX_BYTES) return@use null
                    val next =
                        response.header("ETag")?.let { ETAG + it }
                            ?: response.header("Last-Modified")?.let { DATE + it }
                    Fetched(bytes, next)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // The colours picked on the phone, shared through the coordinator

    private suspend fun readPicked() {
        val coordinator = app.coordinator
        if (!coordinator.isConfigured || preview) return
        try {
            if (!coordinator.has(CoordinatorFeature.SETTINGS)) return
            val settings = withContext(Dispatchers.IO) { coordinator.api.getSettings() }
            settings.settings.forEach { (key, value) ->
                if (SharedSettings.jrwiShowId(key) != null) takePicked(key, value)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The picture's own colours, then
        }
    }

    private fun takePicked(key: String, value: kotlinx.serialization.json.JsonElement?) {
        val showId = SharedSettings.jrwiShowId(key) ?: return
        val chosen = SharedSettings.showColor(value)
        val main = chosen?.main?.let(::hexColour)
        val accent = chosen?.accent?.let(::hexColour)
        if (main == null && accent == null) picked.remove(showId)
        else picked[showId] = main to accent
    }

    companion object {
        private const val SITE_LOOK = "site_look"
        private const val SHOW_PREFIX = "show-"
        private const val MAX_BYTES = 20 * 1024 * 1024
        private const val ETAG = "etag:"
        private const val DATE = "date:"

        // A show's ID as a file name: the archiver's word, so written in letters a name can hold
        private fun fileNameOf(showId: String): String =
            java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(showId.toByteArray(Charsets.UTF_8))

        private fun showIdOf(name: String): String? = runCatching {
            String(java.util.Base64.getUrlDecoder().decode(name), Charsets.UTF_8)
        }
            .getOrNull()

        private const val SITE_FILE = "site-pattern"
        private const val SITE_URL_FILE = "site-pattern.url"
        private const val SITE_ON_FILE = "site-pattern.on"

        private fun digest(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }

        private fun decode(bytes: ByteArray): ImageBitmap? = runCatching {
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }
            .getOrNull()

        private fun hexColour(hex: String): Color? {
            val digits = hex.removePrefix("#")
            if (digits.length != 6) return null
            return digits.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
        }

        /**
         * A show's colours from its picture, as a desktop palette would pick them: the page's from
         * the hue that most of the picture is, kept dark so white reads on it, and the accent from
         * its most vivid hue, kept bright. A picture that's near grey (saturation under 0.15) stays
         * grey rather than being given a hue.
         */
        fun coloursFrom(image: ImageBitmap): ShowColours? {
            val pixels = image.toPixelMap()
            val step = maxOf(1, (maxOf(image.width, image.height) / 96))
            val weight = DoubleArray(BINS)
            val satSum = DoubleArray(BINS)
            val hueX = DoubleArray(BINS)
            val hueY = DoubleArray(BINS)
            var seen = 0
            var colourful = 0.0
            var lightness = 0.0
            val hsv = FloatArray(3)
            var y = 0
            while (y < image.height) {
                var x = 0
                while (x < image.width) {
                    val c = pixels[x, y]
                    if (c.alpha >= 0.5f) {
                        seen++
                        java.awt.Color.RGBtoHSB(
                            (c.red * 255).roundToInt(),
                            (c.green * 255).roundToInt(),
                            (c.blue * 255).roundToInt(),
                            hsv,
                        )
                        lightness += hsv[2]
                        if (hsv[1] >= GREY && hsv[2] >= 0.15f) {
                            val w = (hsv[1] * hsv[2]).toDouble()
                            val bin = (hsv[0] * BINS).toInt().coerceIn(0, BINS - 1)
                            weight[bin] += w
                            satSum[bin] += hsv[1] * w
                            val angle = hsv[0] * 2 * Math.PI
                            hueX[bin] += Math.cos(angle) * w
                            hueY[bin] += Math.sin(angle) * w
                            colourful += w
                        }
                    }
                    x += step
                }
                y += step
            }
            if (seen == 0) return null
            if (colourful / seen < 0.05) {
                // Near grey: grey, a little lighter or darker by the picture
                val v = (lightness / seen).toFloat()
                return ShowColours(
                    main = hsvColour(0f, 0f, (0.12f + v * 0.12f)),
                    accent = hsvColour(0f, 0f, 0.82f),
                )
            }
            fun around(bin: Int) =
                weight[(bin + BINS - 1) % BINS] * 0.5 + weight[bin] + weight[(bin + 1) % BINS] * 0.5
            fun hueOf(bin: Int): Float {
                val a = Math.atan2(hueY[bin], hueX[bin])
                return (((a / (2 * Math.PI)) + 1.0) % 1.0).toFloat()
            }
            fun satOf(bin: Int) = (satSum[bin] / weight[bin].coerceAtLeast(1e-9)).toFloat()
            val mainBin = (0 until BINS).maxBy(::around)
            val vividBin =
                (0 until BINS)
                    .filter { weight[it] >= colourful * 0.04 }
                    .maxByOrNull { weight[it] * satOf(it) * satOf(it) } ?: mainBin
            val mainSat = satOf(mainBin)
            val main =
                if (mainSat < GREY) hsvColour(0f, 0f, 0.16f)
                else hsvColour(hueOf(mainBin), mainSat.coerceIn(0.3f, 0.62f), 0.24f)
            val accent = hsvColour(hueOf(vividBin), satOf(vividBin).coerceIn(0.55f, 0.85f), 0.9f)
            return ShowColours(main, accent)
        }

        private const val BINS = 36
        private const val GREY = 0.15f

        private fun hsvColour(h: Float, s: Float, v: Float): Color =
            Color(java.awt.Color.HSBtoRGB(h, s, v) or 0xFF000000.toInt())

        private fun lighter(colour: Color): Color {
            val hsv = FloatArray(3)
            val argb = colour.toArgb()
            java.awt.Color.RGBtoHSB(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF, hsv)
            return hsvColour(hsv[0], hsv[1].coerceAtMost(0.8f), 0.88f)
        }
    }
}

/**
 * Draws the site's pattern as the site lays it: tiles as wide as the window, one under the other
 * from the window's top, centred, so neighbouring blocks line up. Every colour in it is moved by as
 * much as [pageColour] differs from the site's own page colour, so its lines keep their contrast on
 * a show's colour.
 */
fun DrawScope.drawSitePattern(
    pattern: ImageBitmap,
    inWindow: Offset,
    windowWidth: Float,
    pageColour: Color = JrwiColors.Background,
    alpha: Float = 1f,
) {
    if (windowWidth <= 0f) return
    val tileWidth = windowWidth
    val tileHeight = tileWidth * pattern.height / pattern.width.coerceAtLeast(1)
    if (tileHeight < 1f) return
    val base = JrwiColors.Background
    val shift =
        ColorMatrix(
            floatArrayOf(
                1f,
                0f,
                0f,
                0f,
                (pageColour.red - base.red) * 255f,
                0f,
                1f,
                0f,
                0f,
                (pageColour.green - base.green) * 255f,
                0f,
                0f,
                1f,
                0f,
                (pageColour.blue - base.blue) * 255f,
                0f,
                0f,
                0f,
                1f,
                0f,
            )
        )
    val filter = ColorFilter.colorMatrix(shift)
    val left = -inWindow.x
    var top = -inWindow.y
    // The first tile that reaches into this block
    if (top < 0) top += ((-top) / tileHeight).toInt() * tileHeight
    while (top < size.height) {
        drawImage(
            image = pattern,
            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
            dstSize = IntSize(tileWidth.roundToInt(), tileHeight.roundToInt() + 1),
            colorFilter = filter,
            alpha = alpha,
        )
        top += tileHeight
    }
}

/** Where a block is in the window, for laying the pattern in line with its neighbours. */
@Composable fun rememberWindowSpot(): WindowSpot = remember { WindowSpot() }

class WindowSpot {
    var offset by mutableStateOf(Offset.Zero)
}

/** Keeps [spot] up to date with where this block is in the window. */
fun Modifier.windowSpot(spot: WindowSpot): Modifier = onGloballyPositioned {
    spot.offset = it.positionInWindow()
}

/** The window's width in pixels, for the pattern's tiles. */
@Composable fun windowWidthPx(): Float = LocalWindowInfo.current.containerSize.width.toFloat()
