package dev.jdtech.tubedroid.desktop.preview

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.jdtech.jellyfin.coordinator.CoordinatorConfig
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.CoordinatorTokenRefused
import dev.jdtech.tubedroid.desktop.coordinator.NotACoordinator
import java.net.InetSocketAddress
import java.util.Collections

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
            exchange.requestBody.readBytes()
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
