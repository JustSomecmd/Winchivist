package dev.jdtech.tubedroid.desktop.coordinator

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorSettings
import dev.jdtech.jellyfin.coordinator.SharedSettings
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.jellyfin.Languages
import dev.jdtech.tubedroid.desktop.ui.accentFromHex
import dev.jdtech.tubedroid.desktop.ui.accentSeeds
import dev.jdtech.tubedroid.desktop.ui.toHex
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * The settings Winchivist shares with the phone through the media coordinator (contract v0.8), the
 * keys both apps agree on in [SharedSettings]. Each is kept here as before; the coordinator holds
 * the account's copy, and per key the change made last wins, whichever device made it.
 *
 * This PC keeps what it last agreed with the coordinator for each key, so a change made here is
 * told from one taken from there: a change here goes out a moment later with the time it was made,
 * and one made elsewhere is taken when the coordinator is read (at the start, every 10 minutes and
 * on its `settings_changed`). A group kept for this PC alone ([sharedSettingsLocal]) is neither
 * sent nor taken. The first time this PC meets a coordinator that already holds settings, nothing
 * goes either way until [keepThisPc] or [keepCoordinator] is chosen; one that holds none takes this
 * PC's.
 */
class SharedSettingsSync(
    private val settings: AppSettings,
    private val coordinator: Coordinator,
    private val scope: CoroutineScope,
) {
    /** A group of shared settings, kept for this PC alone or shared as a whole. */
    enum class Group(val label: String, val description: String) {
        ACCENT("Accent colour", "The colour of buttons and highlights"),
        PLAYER(
            "Player",
            "Seek steps, autoplay, coloured player buttons, chapter marks on the seek bar and " +
                "the question to delete a watched download",
        ),
        LANGUAGES(
            "Languages and skipping",
            "Sound and subtitle languages, SponsorBlock, intros and credits",
        ),
    }

    // One shared key: how it's read from and written to this PC's settings, by their stored keys
    private class Shared(
        val key: String,
        val group: Group,
        val stored: String,
        val read: (AppSettings) -> JsonElement,
        // False when the value isn't one this PC can take
        val write: (AppSettings, JsonElement) -> Boolean,
    )

    private val shared =
        listOf(
            Shared(
                SharedSettings.ACCENT_COLOR,
                Group.ACCENT,
                "accent",
                { JsonPrimitive(accentOut(it.accent)) },
                { s, v -> accentIn(SharedSettings.string(v))?.also { s.accent = it } != null },
            ),
            Shared(
                SharedSettings.SEEK_BACK_MS,
                Group.PLAYER,
                "seek_back_seconds",
                { JsonPrimitive(it.seekBackSeconds * 1000L) },
                { s, v -> seconds(v)?.also { s.seekBackSeconds = it } != null },
            ),
            Shared(
                SharedSettings.SEEK_FORWARD_MS,
                Group.PLAYER,
                "seek_forward_seconds",
                { JsonPrimitive(it.seekForwardSeconds * 1000L) },
                { s, v -> seconds(v)?.also { s.seekForwardSeconds = it } != null },
            ),
            Shared(
                SharedSettings.AUTOPLAY,
                Group.PLAYER,
                "autoplay",
                { JsonPrimitive(it.autoplay) },
                { s, v -> SharedSettings.boolean(v)?.also { s.autoplay = it } != null },
            ),
            Shared(
                SharedSettings.AUTOPLAY_JRWI,
                Group.PLAYER,
                "autoplay_jrwi",
                { JsonPrimitive(it.autoplayJrwi) },
                { s, v -> SharedSettings.boolean(v)?.also { s.autoplayJrwi = it } != null },
            ),
            Shared(
                SharedSettings.OFFER_DELETE_DOWNLOADS,
                Group.PLAYER,
                "offer_delete_downloads",
                { JsonPrimitive(it.offerDeleteDownloads) },
                { s, v -> SharedSettings.boolean(v)?.also { s.offerDeleteDownloads = it } != null },
            ),
            Shared(
                SharedSettings.ACCENT_CONTROLS,
                Group.PLAYER,
                "accent_controls",
                { JsonPrimitive(it.accentControls) },
                { s, v -> SharedSettings.boolean(v)?.also { s.accentControls = it } != null },
            ),
            Shared(
                SharedSettings.CHAPTER_MARKERS,
                Group.PLAYER,
                "chapter_marks",
                { JsonPrimitive(it.chapterMarks) },
                { s, v -> SharedSettings.boolean(v)?.also { s.chapterMarks = it } != null },
            ),
            Shared(
                SharedSettings.AUDIO_LANGUAGE,
                Group.LANGUAGES,
                "audio_language",
                { language(it.audioLanguage) },
                { s, v ->
                    languageIn(v).let { (ok, code) ->
                        if (ok) s.audioLanguage = code
                        ok
                    }
                },
            ),
            Shared(
                SharedSettings.SUBTITLE_LANGUAGE,
                Group.LANGUAGES,
                "subtitle_language",
                { language(it.subtitleLanguage) },
                { s, v ->
                    languageIn(v).let { (ok, code) ->
                        if (ok) s.subtitleLanguage = code
                        ok
                    }
                },
            ),
            Shared(
                SharedSettings.SPONSORBLOCK,
                Group.LANGUAGES,
                "sponsorblock",
                { JsonPrimitive(it.sponsorBlock) },
                { s, v -> skip(v)?.also { s.sponsorBlock = it } != null },
            ),
            Shared(
                SharedSettings.JELLYFIN_SEGMENTS,
                Group.LANGUAGES,
                "media_segments",
                { JsonPrimitive(it.mediaSegments) },
                { s, v -> skip(v)?.also { s.mediaSegments = it } != null },
            ),
        )

    private val byStored = shared.associateBy { it.stored }

    @Serializable
    private data class State(
        // The coordinator's address this was agreed with
        val coordinator: String? = null,
        // Whether "which settings to keep?" was answered for it
        val answered: Boolean = false,
        // Per key, the value last agreed, as JSON text ("null" for taken away)
        val agreed: Map<String, String> = emptyMap(),
        // Per key, when it was changed here and not yet taken by the coordinator
        val changed: Map<String, String> = emptyMap(),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var state = readState()

    /**
     * True while this PC and the coordinator both hold settings and it isn't settled whose to keep:
     * asked over the window and in Settings.
     */
    var asking by mutableStateOf(false)
        private set

    /** The groups kept for this PC alone. */
    var local by mutableStateOf(readLocal())
        private set

    // Set while a value from the coordinator is written here, so it isn't taken for a change
    @Volatile private var applying = false
    private var sending: Job? = null

    /** Starts listening for changes here and on the coordinator. */
    fun start(events: Flow<dev.jdtech.jellyfin.coordinator.CoordinatorEvent>) {
        settings.onChange = ::changedHere
        scope.launch {
            delay(START_DELAY_MS)
            while (true) {
                sync()
                delay(EVERY_MS)
            }
        }
        scope.launch {
            events.collect { event ->
                if (event.type == CoordinatorEventType.SETTINGS_CHANGED) sync()
            }
        }
    }

    /** Keeps [group] for this PC alone, or shares it again, sending this PC's values. */
    fun keepLocal(group: Group, keep: Boolean) {
        local = if (keep) local + group else local - group
        settings.sharedSettingsLocal = local.joinToString(",") { it.name }
        if (!keep) {
            val now = Instant.now().toString()
            update { it.copy(changed = it.changed + group.keys().associateWith { now }) }
            scope.launch { sync() }
        }
    }

    /** Settles the first meeting with this PC's settings, sent to the coordinator. */
    fun keepThisPc() {
        val now = Instant.now().toString()
        update {
            it.copy(answered = true, changed = it.changed + shared.associate { s -> s.key to now })
        }
        asking = false
        scope.launch { sync() }
    }

    /** Settles the first meeting with the coordinator's settings, taken here. */
    fun keepCoordinator() {
        update { it.copy(answered = true, agreed = emptyMap(), changed = emptyMap()) }
        asking = false
        scope.launch { sync(takeAll = true) }
    }

    private fun Group.keys() = shared.filter { it.group == this }.map { it.key }

    private fun changedHere(stored: String) {
        if (applying) return
        val key = byStored[stored]?.key ?: return
        update { it.copy(changed = it.changed + (key to Instant.now().toString())) }
        // A moment later, so a run of changes (a slider, typing) goes as one
        sending?.cancel()
        sending = scope.launch {
            delay(SEND_DELAY_MS)
            sync()
        }
    }

    /**
     * Brings this PC and the coordinator together, as the class says. With [takeAll], every key the
     * coordinator holds is taken here, as when its settings were chosen to keep.
     */
    suspend fun sync(takeAll: Boolean = false) {
        if (!coordinator.has(CoordinatorFeature.SETTINGS)) return
        lock.withLock {
            try {
                syncLocked(takeAll)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("Couldn't bring the shared settings in step: $e")
            }
        }
    }

    private suspend fun syncLocked(takeAll: Boolean, again: Boolean = false) {
        val address = settings.coordinatorUrl ?: return
        // Another coordinator: met for the first time
        if (state.coordinator != address) update { State(coordinator = address) }
        val remote = coordinator.api.getSettings()
        if (!state.answered) {
            if (remote.updated.isNotEmpty() && remote.settings.isNotEmpty()) {
                asking = true
                return
            }
            // A coordinator holding nothing takes this PC's without asking
            val now = Instant.now().toString()
            update { it.copy(answered = true, changed = shared.associate { s -> s.key to now }) }
        }
        asking = false
        val send = mutableMapOf<String, JsonElement>()
        val times = mutableMapOf<String, String>()
        for (s in shared) {
            if (s.group in local) continue
            val mine = s.read(settings)
            val agreed = state.agreed[s.key]
            val theirs = remote.settings[s.key] ?: JsonNull
            val known = s.key in remote.updated
            val changedAt = state.changed[s.key]
            when {
                takeAll && known -> take(s, theirs)
                changedAt != null -> {
                    send[s.key] = mine
                    times[s.key] = changedAt
                }
                !known -> {
                    send[s.key] = mine
                    times[s.key] = Instant.now().toString()
                }
                agreed != null && text(theirs) != agreed -> take(s, theirs)
                agreed != null && text(mine) != agreed -> {
                    send[s.key] = mine
                    times[s.key] = Instant.now().toString()
                }
                agreed == null -> take(s, theirs)
            }
        }
        if (send.isEmpty()) return
        val answer = coordinator.api.changeSettings(send, updated = times)
        settle(send, times, answer)
        // Changed here while that was on its way: it goes too
        if (
            !again &&
                state.changed.keys.any { key -> shared.any { it.key == key && it.group !in local } }
        ) {
            syncLocked(takeAll = false, again = true)
        }
    }

    // What the coordinator did with what was sent: taken, or kept its newer value
    private fun settle(
        sent: Map<String, JsonElement>,
        times: Map<String, String>,
        answer: CoordinatorSettings,
    ) {
        val applied = answer.applied.toSet()
        for ((key, value) in sent) {
            val s = shared.firstOrNull { it.key == key } ?: continue
            // A change made here while this was sent stays to be sent itself
            val since = { state: State -> state.changed[key]?.takeIf { it != times[key] } }
            if (key in applied) {
                update {
                    it.copy(
                        agreed = it.agreed + (key to text(value)),
                        changed =
                            since(it)?.let { at -> it.changed + (key to at) } ?: (it.changed - key),
                    )
                }
            } else if (key in answer.kept && since(state) == null) {
                update { it.copy(changed = it.changed - key) }
                take(s, answer.settings[key] ?: JsonNull)
            }
        }
    }

    // The coordinator's value written here, and agreed
    private fun take(s: Shared, value: JsonElement) {
        applying = true
        val ok =
            try {
                if (value is JsonNull) nullable(s) else s.write(settings, value)
            } finally {
                applying = false
            }
        if (ok)
            update {
                it.copy(agreed = it.agreed + (s.key to text(value)), changed = it.changed - s.key)
            }
    }

    // Taking a key away means "none" for the languages; the others keep their value
    private fun nullable(s: Shared): Boolean =
        when (s.key) {
            SharedSettings.AUDIO_LANGUAGE -> true.also { settings.audioLanguage = null }
            SharedSettings.SUBTITLE_LANGUAGE -> true.also { settings.subtitleLanguage = null }
            else -> false
        }

    private fun text(value: JsonElement) = json.encodeToString(JsonElement.serializer(), value)

    @Synchronized
    private fun update(change: (State) -> State) {
        state = change(state)
        settings.sharedSettingsState = json.encodeToString(State.serializer(), state)
    }

    private fun readState(): State =
        settings.sharedSettingsState?.let {
            runCatching { json.decodeFromString(State.serializer(), it) }.getOrNull()
        } ?: State()

    private fun readLocal(): Set<Group> =
        settings.sharedSettingsLocal
            .split(',')
            .mapNotNull { name -> Group.entries.firstOrNull { it.name == name } }
            .toSet()

    companion object {
        private const val START_DELAY_MS = 5_000L
        private const val EVERY_MS = 10 * 60_000L
        private const val SEND_DELAY_MS = 1_500L

        // This PC's accent as the phone keeps it: "default" for TubeArchivist's, else the colour
        fun accentOut(accent: String): String =
            when {
                accent == "tubearchivist" -> "default"
                accentFromHex(accent) != null -> accent.uppercase()
                else -> accentSeeds[accent]?.toHex() ?: "default"
            }

        // The phone's accent as this PC keeps it: a preset of the same colour, else the colour
        fun accentIn(value: String?): String? {
            if (value == null) return null
            if (value == "default") return "tubearchivist"
            val color = accentFromHex(value) ?: return null
            return accentSeeds.entries.firstOrNull { it.value == color }?.key ?: value.uppercase()
        }

        private fun seconds(value: JsonElement): Int? =
            SharedSettings.long(value)
                ?.takeIf { it > 0 }
                ?.let { ((it + 500) / 1000).toInt() }
                ?.coerceAtLeast(1)

        private fun language(code: String?): JsonElement =
            Languages.code(code)?.let(::JsonPrimitive) ?: JsonNull

        private fun languageIn(value: JsonElement): Pair<Boolean, String?> {
            val text = SharedSettings.string(value) ?: return false to null
            val code = Languages.code(text) ?: return false to null
            return true to code
        }

        private fun skip(value: JsonElement): String? =
            SharedSettings.string(value)?.takeIf {
                it == SharedSettings.SKIP_BUTTON ||
                    it == SharedSettings.SKIP_AUTO ||
                    it == SharedSettings.SKIP_OFF
            }
    }
}
