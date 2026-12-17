package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.player.Pick
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.player.playbackSource

/**
 * Tries going through a JRWI show for real, against the made-up archive: after an episode's video,
 * what's up next and what then plays has to be the show's next episode as the archive lists them,
 * nothing at the show's end, with the audio and a TubeArchivist playlist going on as they did.
 * [fromPlaylist] is a video of the made-up TubeArchivist's, played from a playlist. The build on
 * GitHub runs it with the page renders. It throws at the first thing that isn't so.
 */
internal suspend fun checkThroughShow(graph: AppGraph, fromPlaylist: PlayerRequest.Ta) {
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
    // "Where to next?" at the end of every episode, the next one in the version it follows in: a
    // version on this PC first, else as Settings says, with the other version offered too
    val settings = graph.settings
    val before = settings.jrwiNextAs
    try {
        settings.jrwiNextAs = AppSettings.NEXT_AS_VIDEO
        val nextAsAudio = graph.jrwi.followsAsAudio(episodes[2]) == true
        val asked = playbackSource(graph, PlayerRequest.Jrwi(episodes[1].id, audio = false))
        val watched = asked.first()
        val choice = asked.afterChoice(watched)
        expect(choice?.next?.title == episodes[2].title && choice.otherVersion) {
            "the next episode is offered at a video's end, in both versions: $choice"
        }
        expect(choice?.next?.elsewhere == nextAsAudio) {
            "the next episode plays as audio only when that's its version on this PC: $choice"
        }
        val toAudio = asked.handOff(watched, if (nextAsAudio) Pick.NEXT else Pick.NEXT_OTHER)
        expect(
            toAudio is PlayerRequest.Jrwi &&
                toAudio.audio &&
                toAudio.postId == episodes[2].audio?.postId
        ) {
            "the next episode's audio goes to the audio player, and it's $toAudio"
        }
        if (!nextAsAudio) {
            // The audio's next as video, in the video player
            val heard = playbackSource(graph, PlayerRequest.Jrwi(episodes[1].id, audio = true))
            val sound = heard.first()
            expect(heard.upNext(sound)?.elsewhere == true && heard.next(sound) == null) {
                "after the audio, the next episode is up next in the video player"
            }
            expect(heard.handOff(sound, null) != null) {
                "the audio hands the next episode's video to the video player"
            }
        }
        // An episode's audio goes through the show as audio, with Settings saying so
        settings.jrwiNextAs = AppSettings.NEXT_AS_AUDIO
        if (graph.jrwi.followsAsAudio(episodes[2]) == true) {
            val audio = playbackSource(graph, PlayerRequest.Jrwi(episodes[1].id, audio = true))
            val heard = audio.first()
            val heardNext = audio.next(heard)
            expect(
                heardNext != null && heardNext.jrwi?.id == episodes[2].id && heardNext.jrwiAudio
            ) {
                "the audio goes on to the next episode's audio"
            }
        }
    } finally {
        settings.jrwiNextAs = before
    }
    // A TubeArchivist playlist keeps its own order
    val listed = playbackSource(graph, fromPlaylist)
    val video = listed.first()
    expect(listed.isPlaylist && video.id == fromPlaylist.videoId) {
        "a playlist's video plays from its playlist"
    }
    println(
        "Show check passed: a video goes on to the show's next episode, stops at the show's " +
            "end, the next episode is offered in either version at a video's end, the audio's " +
            "next goes to the player of its version, and a playlist goes on as before"
    )
}

private inline fun expect(holds: Boolean, what: () -> String) {
    check(holds) { "Show check: expected that ${what()}" }
}
