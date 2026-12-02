# Winchivist

A Windows app for [TubeArchivist](https://www.tubearchivist.com) and [Jellyfin](https://jellyfin.org), the desktop
companion of [Tubedroid](https://github.com/JustSomecmd/findroid). Videos play with mpv, the same player Jellyfin's own
desktop app uses.

- Browse your TubeArchivist channels, videos and playlists, and search them
- Download videos and playlists on the server, and follow the download queue
- Download TubeArchivist's videos and the JRWI archive's episodes to this PC: in a queue that pauses, goes on where
  it stopped and survives a restart, as files under `TubeArchivist/<Channel>/` and `JRWI/<Show>/` in the downloads
  folder. The players use the copy on the PC, and each service has an "On this PC" page
- Use what's on the PC while a server can't be reached: a download keeps its page, comments, picture, subtitles and
  transcript with it, so it opens and plays from "On this PC". Where it's played to waits on the PC, and the server is
  told once it's back
- Watch with Jellyfin-style controls over the video: chapters, subtitle and audio tracks, speed, skip buttons for
  SponsorBlock segments and Jellyfin's intros and credits, and Jellyfin's preview pictures on the seek bar.
  They fade, with the mouse pointer, three seconds after the mouse last moved or one of the player's keys was used
- The seek bar says what's under the mouse, and under the knob while it's dragged: the time and the chapter's name
- A SponsorBlock segment is said in a small note at the bottom left of the video: that it was skipped, or that Enter
  skips it
- A JRWI show plays on: after an episode, its video or its audio, the show's next episode is up next, with Play now
  and Cancel in the last seconds, and plays by itself when Autoplay is on
- TubeArchivist Home's Watch Later tile says how many of its videos are left to watch
- Its own bar along the top of the window, in the app's colours, in place of Windows' white one. Settings can bring
  Windows' own back
- Tabs in that bar, as a browser's: each has its own pages and its own video. `+` or Ctrl+T opens one, the middle
  mouse button or Ctrl+click on a card opens it in a new one, Ctrl+W closes one and Ctrl+Tab goes through them.
  A video goes on playing while another tab shows, and starting something else pauses it: one thing plays at a time
- A mini player: the video in a small box in a corner of the window while you use the pages, and whole again with a
  click. A video can loop, and the volume stays where you left it for whatever plays next
- Coming back to the window with something paused, the player asks the server whether another device went on with it
  and goes to that place
- Pick up where you left off, and carry on with playlists where you stopped, also when you stopped on the phone:
  what was played last comes first, on whichever device that was
- Jellyfin's movies and shows, played straight from the server's files, with its libraries, collections, playlists,
  favourites and search
- A JRWI archive, when a [JRWI archiver](https://github.com/JustSomecmd/jrwi-archiver) is set up: its feed, shows and
  posts with their comments and files, an audio player beside the video player, transcripts that follow what plays,
  and the archiver's status and controls
- Windows notifications when Jellyfin adds a movie or an episode and when YouTube's bot detection stops a
  TubeArchivist task. Two switches, off at first, keep Winchivist in the tray and start it with Windows
- A compute box: this PC can hear episodes for the JRWI archiver's timed transcripts, by running the archiver's own
  `jrwi_hear.py` with a Python on the PC that has faster-whisper. The program is fetched from the archiver whenever
  its version changes. Unless changed, a card in the window asks first whether now is a good time, and nothing is
  heard before the answer is yes

## Install and update

Download the `.msi` from the [Releases](https://github.com/JustSomecmd/Winchivist/releases) page and run it. Winchivist
checks for new versions itself and installs them when you agree; running a newer `.msi` over an older install works
too. Settings are kept either way.

Versions up to 1.0.x were released from the Tubedroid repository. From 1.1 on, they come from here.

## Building

Every push to `main` builds the installer on GitHub and publishes it as a release. Pictures of each page, drawn with
sample data, go to the `screens` branch.

To run it yourself, you need JDK 17. On Windows, download an mpv-dev-x86_64 build (for example from
[zhongfly/mpv-winbuild](https://github.com/zhongfly/mpv-winbuild/releases)) and put its `libmpv-2.dll` in
`app/resources/windows-x64`, then:

```
./gradlew :app:run
```

TubeArchivist's and the JRWI archiver's API clients and models come from
[media-clients-kotlin](https://github.com/JustSomecmd/media-clients-kotlin), the library Winchivist shares with
Tubedroid, through JitPack. Both apps talk to the two servers the same way, and a change is made once, in the library.

Settings, Servers, "Media coordinator" connects Winchivist to the media coordinator on the server, with a device token
from its Devices page. Winchivist uses each part of it as it comes, and works as before without one.

`app/src/main/resources/hear/jrwi_hear.py` is a
copy of the JRWI archiver's PC program (`jrwi/pc/jrwi_hear.py` there), for an archiver older than 0.14.10; a newer one
hands out its own copy, which Winchivist fetches and runs in its place.

## License

GPL-3.0, like Tubedroid and Findroid, which it grew out of. See [LICENSE](LICENSE).
