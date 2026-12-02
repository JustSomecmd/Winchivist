package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorLink
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * The coordinator's link table (contract v0.3): what a video or episode is on TubeArchivist,
 * Jellyfin and the JRWI archiver, from any one of its IDs, in one request. Winchivist asks it in
 * place of its own lookups (searching Jellyfin by title and going through a show's episodes, or
 * searching the archive for a YouTube ID) while the coordinator lists `links` and has read the
 * server the answer is about whole. Otherwise, and when it can't be reached, the answer is null and
 * Winchivist looks it up itself as before.
 */
class Links(private val coordinator: Coordinator) {
    /** Which server's part of a link an answer has to rest on. */
    enum class Needs {
        JELLYFIN,
        JRWI,
    }

    /**
     * The link for one of [youtubeId], [jellyfinId] or [jrwiPost], or null to look it up the own
     * way. A [Linked] whose [Linked.link] is null means the coordinator knows nothing of it.
     */
    suspend fun one(
        needs: Needs,
        youtubeId: String? = null,
        jellyfinId: String? = null,
        jrwiPost: Long? = null,
    ): Linked? {
        if (!coordinator.isConfigured) return null
        return try {
            if (!coordinator.has(CoordinatorFeature.LINKS)) return null
            val answer =
                coordinator.api.getLinks(
                    youtubeIds = listOfNotNull(youtubeId),
                    jellyfinIds = listOfNotNull(jellyfinId),
                    jrwiPosts = listOfNotNull(jrwiPost),
                )
            val read =
                when (needs) {
                    Needs.JELLYFIN -> answer.indexed.jellyfin
                    Needs.JRWI -> answer.indexed.jrwi
                }
            // Not read whole yet, so what it lacks isn't known to be missing
            if (read == null) return null
            Linked(answer.links.firstOrNull()?.takeUnless { it.isEmpty })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("Couldn't ask the coordinator's links: $e")
            null
        }
    }

    /** The coordinator's answer: [link] is null when no server it reads has the thing asked. */
    class Linked(val link: CoordinatorLink?)

    companion object {
        /** A Jellyfin item ID as the coordinator gives it (no dashes, as Jellyfin's API has it). */
        fun jellyfinId(id: String): UUID? {
            val plain = id.replace("-", "")
            if (plain.length != 32 || plain.any { Character.digit(it, 16) < 0 }) return null
            return UUID.fromString(
                "${plain.substring(0, 8)}-${plain.substring(8, 12)}-${plain.substring(12, 16)}-" +
                    "${plain.substring(16, 20)}-${plain.substring(20)}"
            )
        }

        /** A Jellyfin item ID as the coordinator is asked it. */
        fun jellyfinId(id: UUID): String = id.toString().replace("-", "")
    }
}
