package dev.jdtech.tubedroid.desktop.preview

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.jdtech.jellyfin.coordinator.CoordinatorConfig
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorWriteTarget
import dev.jdtech.jellyfin.coordinator.SharedSettings
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.CoordinatorTokenRefused
import dev.jdtech.tubedroid.desktop.coordinator.Links
import dev.jdtech.tubedroid.desktop.coordinator.NotACoordinator
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.coordinator.SharedSettingsSync
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Instant
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.prefs.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tries the coordinator's client for real against made-up servers on this computer, as the contract
 * (v0.2) has the ping: the token goes in `Authorization` to the coordinator's own address and
 * nowhere else, a turned-down token, a feed reader's token and a server that isn't the coordinator
 * are each told apart, and a redirect never takes the token along. The build on GitHub runs it with
 * the page renders. It throws at the first thing that isn't so.
 */
internal suspend fun checkCoordinator() {
    val told = Collections.synchronizedList(mutableListOf<String>())
    val elsewhere = Collections.synchronizedList(mutableListOf<String>())
    // Another server, which a redirect would send the token to
    val other = server { exchange ->
        elsewhere += "${exchange.requestURI} ${exchange.requestHeaders.getFirst("Authorization")}"
        // Another media coordinator, which doesn't know whose token this is: none came with the ask
        answer(exchange, 200, pingOf(null))
    }
    val coordinator = server { exchange ->
        val auth = exchange.requestHeaders.getFirst("Authorization")
        told += "${exchange.requestMethod} ${exchange.requestURI} $auth"
        when (auth) {
            "Bearer $APP_TOKEN" -> answer(exchange, 200, pingOf("app"))
            "Bearer $FEEDS_TOKEN" -> answer(exchange, 200, pingOf("feeds"))
            "Bearer $MOVED_TOKEN" -> {
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:${other.address.port}/api/ping",
                )
                answer(exchange, 302, "")
            }
            else -> answer(exchange, 401, """{"error": "bad token", "code": "bad_token"}""")
        }
    }
    val archiver = server { exchange ->
        answer(exchange, 200, """{"name": "jrwi-archiver", "version": "0.14.17"}""")
    }
    try {
        val address = "http://127.0.0.1:${coordinator.address.port}/"
        val client = Coordinator(Config(null, null))

        val ping = client.check(address, " $APP_TOKEN ")
        expect(ping.device?.name == "Desktop" && ping.contract == "0.2") {
            "the ping names this PC's device and the contract"
        }
        expect(told.lastOrNull() == "GET /api/ping Bearer $APP_TOKEN") {
            "the token goes to /api/ping in Authorization, and it went as \"${told.lastOrNull()}\""
        }
        expect(told.none { "mc_" in it.split(' ')[1] }) { "the token is never in the address" }

        expectThrows<CoordinatorTokenRefused>(
            "a token the coordinator doesn't know is turned down"
        ) {
            client.check(address, "mc_unknown")
        }
        expectThrows<CoordinatorTokenRefused>("the feed reader's token isn't taken for an app's") {
            client.check(address, FEEDS_TOKEN)
        }
        expectThrows<NotACoordinator>("the archiver's address isn't taken for the coordinator's") {
            client.check("http://127.0.0.1:${archiver.address.port}", APP_TOKEN)
        }
        // The library's client follows a redirect, and OkHttp leaves the token behind when the
        // port, host or scheme changes, so the other server can't say whose token it is
        expectThrows<CoordinatorTokenRefused>(
            "a redirect elsewhere isn't taken for the coordinator"
        ) {
            client.check(address, MOVED_TOKEN)
        }
        expect(elsewhere.none { "mc_" in it }) {
            "the token never reaches the address a redirect points to, and it went as $elsewhere"
        }
        expectThrows<IllegalArgumentException>("an address with a query isn't taken") {
            client.check("$address?token=$APP_TOKEN", APP_TOKEN)
        }
        expectThrows<IllegalArgumentException>("an address that isn't the web's isn't taken") {
            client.check("ftp://127.0.0.1:${coordinator.address.port}", APP_TOKEN)
        }

        // As kept in Settings: the ping says what the coordinator has
        val kept = Coordinator(Config(address.trimEnd('/'), APP_TOKEN))
        expect(
            kept.has(CoordinatorFeature.TA_BLOCKED) &&
                kept.has(CoordinatorFeature.JELLYFIN_EVENTS, fresh = true) &&
                !kept.has(CoordinatorFeature.SUBSCRIPTION_EVENTS) &&
                !kept.has("links")
        ) {
            "the coordinator's features are as its ping lists them"
        }
        val unset = Coordinator(Config(null, null))
        expect(!unset.has(CoordinatorFeature.TA_BLOCKED)) {
            "a coordinator that isn't set up has nothing"
        }
    } finally {
        coordinator.stop(0)
        other.stop(0)
        archiver.stop(0)
    }
    println(
        "Coordinator check passed: the ping with the token in Authorization, a turned-down " +
            "token, a feed reader's token, another server and a redirect"
    )
}

private const val APP_TOKEN = "mc_appTokenForThisPc0123456789abcdefghijklmnop"
private const val FEEDS_TOKEN = "mc_feedsTokenForTheReader0123456789abcdefghijk"
private const val MOVED_TOKEN = "mc_movedElsewhere0123456789abcdefghijklmnopqrs"

private fun pingOf(kind: String?) =
    """{"name": "media-coordinator", "version": "0.6.0", "contract": "0.2",
        "features": ["devices", "events", "stream", "video_events", "ta_blocked",
                     "jellyfin_events"],
        ${if (kind == null) "" else """"device": {"name": "${if (kind == "app") "Desktop" else "ta-feedwatch"}",
                   "kind": "$kind", "created": "2026-12-02T01:30:00+00:00"},"""}
        "later": "a field the app doesn't know"}"""

private class Config(override val url: String?, override val token: String?) : CoordinatorConfig

private fun server(handle: (HttpExchange) -> Unit): HttpServer {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
        try {
            exchange.setAttribute("body", exchange.requestBody.readBytes().decodeToString())
            handle(exchange)
        } finally {
            exchange.close()
        }
    }
    server.start()
    return server
}

private fun answer(exchange: HttpExchange, code: Int, body: String) {
    val bytes = body.toByteArray()
    exchange.responseHeaders.add("Content-Type", "application/json")
    exchange.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
    if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
}

private suspend inline fun <reified T : Throwable> expectThrows(
    what: String,
    block: () -> Unit,
) {
    val thrown =
        try {
            block()
            null
        } catch (e: Throwable) {
            e
        }
    check(thrown is T) { "Coordinator check: expected that $what, and got ${thrown ?: "no error"}" }
}

private inline fun expect(holds: Boolean, what: () -> String) {
    check(holds) { "Coordinator check: expected that ${what()}" }
}

/**
 * Tries the coordinator's link table (v0.3) as Winchivist asks it: an answer counts only once the
 * coordinator has read the server it's about whole, a link nobody has is known as missing, and a
 * coordinator without `links` or out of reach leaves the lookup to Winchivist.
 */
internal suspend fun checkLinks() {
    var jellyfinRead: String? = null
    var features = """["links"]"""
    val asked = Collections.synchronizedList(mutableListOf<String>())
    val coordinator = server { exchange ->
        val path = exchange.requestURI.path
        when {
            exchange.requestHeaders.getFirst("Authorization") != "Bearer $APP_TOKEN" ->
                answer(exchange, 401, """{"error": "bad token", "code": "bad_token"}""")
            path == "/api/ping" ->
                answer(
                    exchange,
                    200,
                    """{"name": "media-coordinator", "version": "0.7.0", "contract": "0.3",
                        "features": $features}""",
                )
            path == "/api/links" -> {
                val body = exchange.getAttribute("body") as String
                asked += body
                val link =
                    if ("TAonly" in body) {
                        """{"for": {"youtube_id": "TAonly0001a"}, "youtube_id": "TAonly0001a",
                            "tubearchivist": {"youtube_id": "TAonly0001a"}, "jellyfin": [
                            {"id": "8f2c1e2d3c4b4a5f9e8d7c6b5a493827", "type": "Episode",
                             "source": "tubearchivist", "youtube_id": "TAonly0001a"}]}"""
                    } else {
                        """{"for": {"jrwi_post": 298}, "youtube_id": null, "jellyfin": []}"""
                    }
                answer(
                    exchange,
                    200,
                    """{"links": [$link], "indexed": {"jellyfin": ${jellyfinRead?.let { "\"$it\"" }},
                        "jrwi": "2026-12-02T08:40:05+00:00"}}""",
                )
            }
            else -> answer(exchange, 404, "{}")
        }
    }
    try {
        val links =
            Links(Coordinator(Config("http://127.0.0.1:${coordinator.address.port}", APP_TOKEN)))
        expect(links.one(Links.Needs.JELLYFIN, youtubeId = "TAonly0001a") == null) {
            "Winchivist looks Jellyfin up itself while the coordinator hasn't read it whole"
        }
        jellyfinRead = "2026-12-02T08:40:00+00:00"
        val found = links.one(Links.Needs.JELLYFIN, youtubeId = "TAonly0001a")?.link
        expect(
            found?.jellyfinFromTa?.id?.let { Links.jellyfinId(it) }.toString() ==
                "8f2c1e2d-3c4b-4a5f-9e8d-7c6b5a493827"
        ) {
            "TubeArchivist's copy on Jellyfin is read from the link, and it was $found"
        }
        expect("youtube_ids" in asked.last() && "TAonly0001a" in asked.last()) {
            "the YouTube ID is asked as POST /api/links, and it went as ${asked.last()}"
        }
        val none = links.one(Links.Needs.JRWI, jrwiPost = 298)
        expect(none != null && none.link == null) {
            "a link no server has is known as missing, without a lookup of Winchivist's own"
        }
        features = """["events"]"""
        val without =
            Links(Coordinator(Config("http://127.0.0.1:${coordinator.address.port}", APP_TOKEN)))
        expect(without.one(Links.Needs.JRWI, jrwiPost = 298) == null) {
            "a coordinator without links leaves the lookup to Winchivist"
        }
        val away = Links(Coordinator(Config("http://127.0.0.1:9", APP_TOKEN)))
        expect(away.one(Links.Needs.JRWI, jrwiPost = 298) == null) {
            "a coordinator out of reach leaves the lookup to Winchivist"
        }
        expect(Links.jellyfinId("not-an-id") == null) { "only a Jellyfin ID is read as one" }
    } finally {
        coordinator.stop(0)
    }
    println(
        "Links check passed: TubeArchivist's copy on Jellyfin from the table, a missing link, and " +
            "Winchivist's own lookup while Jellyfin isn't read, without links or out of reach"
    )
}

/**
 * Tries the coordinator's side of progress (v0.4 to v0.6) as the players use it: saves go with the
 * player's ID, Winchivist's own writes are reported while the coordinator compares and not once it
 * writes itself, another tab's newer save is told apart from this player's own, and a save the
 * coordinator couldn't take waits on this PC with its time and goes later.
 */
internal suspend fun checkProgress() {
    val writes = AtomicReference("log")
    val down = AtomicBoolean(false)
    val saves = Collections.synchronizedList(mutableListOf<String>())
    val reported = Collections.synchronizedList(mutableListOf<String>())
    val coordinator = server { exchange ->
        val path = exchange.requestURI.path
        val body = exchange.getAttribute("body") as String
        when {
            down.get() -> exchange.close()
            exchange.requestHeaders.getFirst("Authorization") != "Bearer $APP_TOKEN" ->
                answer(exchange, 401, """{"error": "bad token", "code": "bad_token"}""")
            path == "/api/ping" ->
                answer(
                    exchange,
                    200,
                    """{"name": "media-coordinator", "version": "0.8.2", "contract": "0.6",
                        "features": ["progress", "progress_compare"],
                        "progress_writes": "${writes.get()}"}""",
                )
            path == "/api/progress" && exchange.requestMethod == "PUT" -> {
                saves += body
                answer(
                    exchange,
                    200,
                    """{"youtube_id": "TAonly0001a", "position": 120.0,
                        "updated_at": "2026-12-04T10:00:00+00:00", "player": "mine"}""",
                )
            }
            path == "/api/progress" ->
                answer(
                    exchange,
                    200,
                    """{"progress": [{"youtube_id": "TAonly0001a", "position": 300.0,
                        "updated_at": "2026-12-04T10:05:00+00:00", "device": "Pixel",
                        "player": "other"}]}""",
                )
            path == "/api/progress/writes" -> {
                reported += body
                answer(exchange, 200, """{"kept": 1}""")
            }
            else -> answer(exchange, 404, "{}")
        }
    }
    val folder = Files.createTempDirectory("progress-check").toFile()
    try {
        val sync =
            ProgressSync(
                Coordinator(Config("http://127.0.0.1:${coordinator.address.port}", APP_TOKEN)),
                null,
                folder,
            )
        expect(sync.keeps() && !sync.coordinatorWrites(fresh = true)) {
            "the coordinator keeps places and leaves writing them to the apps in log"
        }
        val kept = sync.save(youtubeId = "TAonly0001a", position = 120.0, player = "mine")
        expect(kept?.updatedAt == "2026-12-04T10:00:00+00:00") { "a save gives back what's kept" }
        expect("\"player\":\"mine\"" in saves.last() && "updated_at" !in saves.last()) {
            "a save goes with the player's ID and the coordinator's clock, as ${saves.last()}"
        }

        sync.wrote(CoordinatorWriteTarget.TUBEARCHIVIST, "TAonly0001a", 120.0, null, "mine")
        sync.sendWaiting()
        expect(reported.size == 1 && "\"target\":\"tubearchivist\"" in reported.single()) {
            "Winchivist's own write is reported for the comparison, as $reported"
        }

        val newer = sync.newer("TAonly0001a", null, "mine", "2026-12-04T10:00:00+00:00")
        expect(newer?.position == 300.0) { "another device's later save counts as newer" }
        expect(sync.newer("TAonly0001a", null, "other", "2026-12-04T10:00:00+00:00") == null) {
            "the player's own save isn't another device's"
        }
        expect(sync.newer("TAonly0001a", null, "mine", "2026-12-04T10:06:00+00:00") == null) {
            "a save older than this player's own isn't newer"
        }

        down.set(true)
        sync.save(youtubeId = "TAonly0001a", position = 150.0, player = "mine")
        val held = File(folder, "coordinator-held.json")
        expect(held.isFile && "updatedAt" in held.readText()) {
            "a save the coordinator couldn't take waits on this PC with when it was made"
        }
        down.set(false)
        val before = saves.size
        sync.sendWaiting()
        expect(saves.size == before + 1 && "\"updated_at\"" in saves.last() && !held.exists()) {
            "what waited goes with its own time once the coordinator is back"
        }

        writes.set("on")
        expect(sync.coordinatorWrites(fresh = true)) { "at on, the coordinator writes places" }
        sync.wrote(CoordinatorWriteTarget.JELLYFIN, "8f2c", 10.0, null, "mine")
        sync.sendWaiting()
        expect(reported.size == 1) { "nothing is reported once the coordinator writes itself" }
    } finally {
        coordinator.stop(0)
        folder.deleteRecursively()
    }
    println(
        "Progress check passed: saves with the player, writes reported in log and not at on, " +
            "another tab's newer save, and a save held while the coordinator was away"
    )
}

/**
 * The settings shared with the phone (contract v0.8), against a made-up coordinator that keeps them
 * as the real one does, the newer change of each key winning: the first meeting asked, the
 * coordinator's chosen, a change here sent, one made elsewhere taken, and a group kept here alone.
 */
internal suspend fun checkSharedSettings() {
    val held = Collections.synchronizedMap(linkedMapOf<String, JsonElement>())
    val times = Collections.synchronizedMap(linkedMapOf<String, String>())
    held[SharedSettings.ACCENT_COLOR] = JsonPrimitive("#AA5CC3")
    held[SharedSettings.AUTOPLAY] = JsonPrimitive(false)
    times[SharedSettings.ACCENT_COLOR] = "2026-12-15T10:00:00Z"
    times[SharedSettings.AUTOPLAY] = "2026-12-15T10:00:00Z"
    val json = Json
    fun settingsJson(applied: List<String> = emptyList(), kept: List<String> = emptyList()) =
        buildJsonObject {
            put("settings", JsonObject(synchronized(held) { held.toMap() }))
            put(
                "updated",
                JsonObject(synchronized(times) { times.mapValues { JsonPrimitive(it.value) } }),
            )
            put("applied", JsonArray(applied.map(::JsonPrimitive)))
            put("kept", JsonArray(kept.map(::JsonPrimitive)))
        }
        .toString()
    val coordinator = server { exchange ->
        val path = exchange.requestURI.path
        val body = exchange.getAttribute("body") as String
        when {
            path == "/api/ping" ->
                answer(
                    exchange,
                    200,
                    """{"name": "media-coordinator", "version": "0.10.0", "contract": "0.8",
                        "features": ["settings"]}""",
                )
            path == "/api/settings" && exchange.requestMethod == "PATCH" -> {
                val sent = json.parseToJsonElement(body).jsonObject
                val values = sent["settings"]!!.jsonObject
                val at = sent["updated"]?.jsonObject.orEmpty()
                val applied = mutableListOf<String>()
                val kept = mutableListOf<String>()
                for ((key, value) in values) {
                    val time = at[key]?.jsonPrimitive?.content ?: "2026-12-15T12:00:00Z"
                    val before = times[key]
                    if (before == null || Instant.parse(time) >= Instant.parse(before)) {
                        if (value is JsonNull) held.remove(key) else held[key] = value
                        times[key] = time
                        applied += key
                    } else kept += key
                }
                answer(exchange, 200, settingsJson(applied, kept))
            }
            path == "/api/settings" -> answer(exchange, 200, settingsJson())
            else -> answer(exchange, 404, "{}")
        }
    }
    val node = Preferences.userRoot().node("tubedroid-shared-settings-check")
    node.clear()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
        val settings =
            AppSettings(node).apply {
                coordinatorUrl = "http://127.0.0.1:${coordinator.address.port}"
                coordinatorToken = APP_TOKEN
            }
        val sync = SharedSettingsSync(settings, Coordinator(settings.coordinator), scope)
        sync.start(emptyFlow())

        sync.sync()
        expect(sync.asking && settings.accent == "tubearchivist" && settings.autoplay) {
            "a coordinator holding settings is asked about first, and nothing is taken"
        }

        sync.keepCoordinator()
        waitFor { settings.accent == "jellyfin_purple" }
        expect(settings.accent == "jellyfin_purple" && !settings.autoplay) {
            "the coordinator's settings are taken: a preset's colour as that preset, " +
                "and it was ${settings.accent}"
        }
        expect(held[SharedSettings.SEEK_BACK_MS] == JsonPrimitive(10_000L)) {
            "a key the coordinator never had is sent from here, and it holds " +
                "${held[SharedSettings.SEEK_BACK_MS]}"
        }

        settings.seekBackSeconds = 5
        waitFor { held[SharedSettings.SEEK_BACK_MS] == JsonPrimitive(5_000L) }
        expect(held[SharedSettings.SEEK_BACK_MS] == JsonPrimitive(5_000L)) {
            "a change here goes to the coordinator by itself"
        }

        held[SharedSettings.AUTOPLAY] = JsonPrimitive(true)
        times[SharedSettings.AUTOPLAY] = Instant.now().plusSeconds(60).toString()
        sync.sync()
        expect(settings.autoplay) { "a change made on another device is taken here" }

        sync.keepLocal(SharedSettingsSync.Group.ACCENT, keep = true)
        held[SharedSettings.ACCENT_COLOR] = JsonPrimitive("#123456")
        times[SharedSettings.ACCENT_COLOR] = Instant.now().plusSeconds(60).toString()
        sync.sync()
        expect(settings.accent == "jellyfin_purple") {
            "a group kept for this PC alone doesn't follow the coordinator"
        }
        expect(
            SharedSettingsSync.accentIn("#123456") == "#123456" &&
                SharedSettingsSync.accentOut("tubearchivist") == "default"
        ) {
            "an own colour is kept as it is, and TubeArchivist's as the phone's default"
        }
        println(
            "Shared settings check passed: asked first, the coordinator's taken, changes " +
                "sent and taken, a group kept here"
        )
    } finally {
        scope.cancel()
        coordinator.stop(0)
        node.removeNode()
    }
}

private suspend fun waitFor(done: () -> Boolean) {
    repeat(100) {
        if (done()) return
        delay(100)
    }
}
