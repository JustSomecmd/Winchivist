package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorChannelSizes
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorProgress

/**
 * The coordinator's lists that save the app a request per channel or per video (contract v0.14),
 * each behind its feature: every channel's size with its newest download and kept subscriber count,
 * and Continue watching with TubeArchivist's video on each entry. Winchivist read these with a
 * client of its own until the shared library had them (0.18.0); they now come through the library's
 * client, which sends the token to the coordinator's own address alone.
 */
class CoordinatorExtras(private val coordinator: Coordinator) {
    /**
     * Every channel's size, newest download and subscribers (contract v0.10 and v0.14), or null
     * without `channel_sizes` or before its first count.
     */
    suspend fun channelSizes(): CoordinatorChannelSizes? {
        if (!coordinator.has(CoordinatorFeature.CHANNEL_SIZES)) return null
        return coordinator.api.getChannelSizes(sort = "name").takeIf { it.indexed != null }
    }

    /**
     * Continue watching with TubeArchivist's video on each entry (v0.14), or null without
     * `progress` and `video_objects`.
     */
    suspend fun continueWithVideos(limit: Int): List<CoordinatorProgress>? {
        if (!coordinator.has(CoordinatorFeature.PROGRESS)) return null
        if (!coordinator.has(CoordinatorFeature.VIDEO_OBJECTS)) return null
        return coordinator.api.getContinue(limit = limit, video = true)
    }
}
