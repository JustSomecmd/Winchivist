package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.jellyfin.tubearchivist.TaPlayer
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.PageChanges

/**
 * Tries how a change reaches the pages: a mark made here shows on the video at once, before
 * TubeArchivist's copy has it, and goes again when it didn't go through; the areas it touches are
 * counted, so the pages showing them read again; a place saved every few seconds of play doesn't
 * make them read again until the mark changes. The build on GitHub runs it with the page renders.
 */
internal fun checkPageChanges() {
    val changes = PageChanges()
    val id = "dQw4w9WgXcQ"
    val video =
        TaVideo(
            youtubeId = id,
            title = "A video",
            player = TaPlayer(watched = false, duration = 600.0, progress = 50.0, position = 300.0),
        )
    val pages = listOf(Area.VIDEOS)
    val channels = listOf(Area.CHANNELS)

    val before = changes.count(pages)
    changes.marked(id, watched = true)
    expect(changes.apply(video).player?.watched == true) {
        "a video marked watched here shows watched before TubeArchivist has it"
    }
    expect(changes.count(pages) > before) { "marking a video tells the pages that show videos" }
    expect(changes.count(channels) == 0L) { "marking a video leaves the channels as they are" }

    changes.marked(id, watched = false)
    val unwatched = changes.apply(video).player
    expect(unwatched?.watched == false && unwatched.position == 0.0) {
        "a video marked unwatched shows from its start, and it's at ${unwatched?.position}"
    }

    changes.unmarked(id)
    expect(changes.apply(video) == video) { "a mark that didn't go through shows TubeArchivist's" }

    changes.placed(id, 120.0, finished = false)
    val playing = changes.count(pages)
    changes.placed(id, 130.0, finished = false)
    expect(changes.count(pages) == playing) {
        "a place saved every few seconds doesn't make the pages read again"
    }
    expect(changes.apply(video).player?.position == 130.0) { "the place shows as it's saved" }
    changes.placed(id, null, finished = true)
    expect(changes.count(pages) > playing && changes.apply(video).player?.watched == true) {
        "played to its end, it shows watched and the pages read again"
    }

    changes.marked("not an id", watched = true)
    expect(changes.apply(video.copy(youtubeId = "not an id")).player?.watched == false) {
        "something that isn't a YouTube ID is never marked"
    }

    println(
        "Page changes check passed: a mark shows at once and goes when refused, the areas it " +
            "touches are counted, and play reads pages again only when the mark changes"
    )
}

private inline fun expect(holds: Boolean, what: () -> String) {
    if (!holds) throw IllegalStateException("Page changes check: ${what()}")
}
