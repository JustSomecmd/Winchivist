package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.player.playbackSource

/**
 * Tries going through a JRWI show for real, against the made-up archive: after an episode's video,
 * what's up next and what then plays has to be the show's next episode as the archive lists them,
 * nothing at the show's end, with the audio and a TubeArchivist playlist going on as they did. The
 * build on GitHub runs it with the page renders. It throws at the first thing that isn't so.
 */
internal suspend fun checkThroughShow(graph: AppGraph) {
    val episodes = SampleArchive.episodes
    // An episode's video straight from the archive, which nothing followed before
    val source = playbackSource(graph, PlayerRequest.Jrwi(episodes[1].id, audio = false))
    val first = source.first()
    expect(first.jrwi?.id == episodes[1].id && !first.jrwiAudio) {
        "the episode's video plays as the archive's episode"
    }
    val card = source.upNext(first)
    expect(card?.title == episodes[2].title) {
        "the show's next episode is up next after a video, and it's \"${card?.title}\""
    }
    val next = source.next(first)
    expect(next != null && next.jrwi?.id == episodes[2].id && !next.jrwiAudio) {
        "the show's next episode plays after a video, as its video"
    }
    val after = source.upNext(next!!)
    expect(after?.title == episodes[3].title) {
        "it goes on from the second episode to the third, and it's \"${after?.title}\""
    }
    // The show's end
    val last = playbackSource(graph, PlayerRequest.Jrwi(episodes.last().id, audio = false))
    val lastVideo = last.first()
    expect(last.upNext(lastVideo) == null && last.next(lastVideo) == null) {
        "nothing follows the show's last episode"
    }
    // An episode's audio went through the show already, and still does, as audio
    val audio = playbackSource(graph, PlayerRequest.Jrwi(episodes[1].id, audio = true))
    val heard = audio.first()
    val heardNext = audio.next(heard)
    expect(heardNext != null && heardNext.jrwi?.id == episodes[2].id && heardNext.jrwiAudio) {
        "the audio goes on to the next episode's audio"
    }
    // A TubeArchivist playlist keeps its own order
    val playlist = SampleData.playlists[1]
    val listed =
        playbackSource(
            graph,
            PlayerRequest.Ta(videoId = SampleData.videos[2].youtubeId, playlistId = playlist.id),
        )
    val video = listed.first()
    expect(listed.isPlaylist && video.id == SampleData.videos[2].youtubeId) {
        "a playlist's video plays from its playlist"
    }
    println(
        "Show check passed: a video goes on to the show's next episode, stops at the show's " +
            "end, and the audio and a playlist go on as before"
    )
}

private inline fun expect(holds: Boolean, what: () -> String) {
    check(holds) { "Show check: expected that ${what()}" }
}
