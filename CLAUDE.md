# Jellyfin Tentacle: Android TV

The Tentacle client for Android TV and Fire TV. A fork of
[Moonfin Android TV](https://github.com/Moonfin-Client/AndroidTV-FireTV)
(itself an enhanced fork of the official Jellyfin Android TV app) with the
[Tentacle](https://github.com/lucas-romanenko/jellyfin-tentacle) plugin
integration: curated home rows, a TMDB Discover tab, an Activity tab
(downloads and upcoming releases), an episode picker and following.
Without the plugin it behaves like the stock Moonfin home.

This repo is public and other people install its APKs: never put
credentials, tokens, internal IPs or server paths in it.

- Default branch `master`. It moves only through a pull request whose
  `Build` check passed; pull requests merge by squash.
- The previous app (a custom fork of the official client) is
  jellyfin-tentacle-androidtv-legacy, for reference only.

## Reference

| File | What |
|---|---|
| [docs/agents/tentacle-integration.md](docs/agents/tentacle-integration.md) | the Tentacle parts: repository, screens, the plugin endpoints it calls |
| [docs/agents/releasing.md](docs/agents/releasing.md) | versioning, App / Release, release notes, checking a release |
| [docs/agents/startup.md](docs/agents/startup.md) | cold start: measuring it (bench build, `HomeTiming`), compile state, the start-up profile |
| [docs/FEATURES.md](docs/FEATURES.md) | user-facing feature list |
| [docs/EMBY_SUPPORT.md](docs/EMBY_SUPPORT.md) | Emby support (inherited from Moonfin) |

## Build and check

Builds run in CI, never on the workbench (a local build exhausts it; only
if Lucas asks): App / Build (`app-build.yaml`, `./gradlew assembleDebug`, then
the JVM unit tests `testDebugUnitTest :app:testGithubDebugUnitTest`) on every
branch push and pull request. Pushing a branch is the way to check it:

```
gh run list -R lucas-romanenko/jellyfin-tentacle-androidtv --branch <branch> -L 1
```

- Unit tests (kotest, `app/src/test/kotlin`) cover pure helpers: put logic
  worth testing in a pure function so CI can check it. Don't drive a
  fragment's private methods through a relaxed mockk with `callOriginal()`:
  it flaked with a ClassCastException in CI.
- Debug APKs are attached to pull requests only: to try a change on the TV,
  open a draft PR and use its run's `build-artifacts`. A coding task on the
  app ends with a TV test (the workbench's tv-test skill) when the TV is
  available.

With an SDK (elsewhere):

```
./gradlew assembleDebug            # github + playstore debug APKs
./gradlew assembleGithubRelease    # release APK (needs keystore.properties)
```

APKs land in `app/build/outputs/apk/{flavor}/{buildType}/`, named
`tentacle-androidtv-v{version}`.

- Toolchain: JDK 21 (`.tools-versions`), Kotlin 2.3.10, Compose, Leanback
  1.2.0, Jellyfin SDK 1.8.6, Media3 1.9.2, Koin 4.1.1, Coil 3.3.0, Ktor
  3.0.3, kotlinx.serialization 1.10.0 (`gradle/libs.versions.toml`).
- Flavors: `github` (self-update from GitHub releases) and `playstore`
  (no self-update).
- App id `org.jellyfin.tentacle` ("Tentacle"); debug adds `.debug`
  ("Tentacle Debug") so both install side by side. The Kotlin namespace stays
  `org.jellyfin.androidtv`. Client name sent to Jellyfin: "Tentacle Android
  TV" (`di/AppModule.kt`, `di/AuthModule.kt`).
- Bench: CI also builds `assembleGithubBench` for pull requests, the release
  build as a side-by-side "Tentacle Bench" app (`.bench`, debug key): time
  start-up and scrolling on it, never on the debug build
  ([docs/agents/startup.md](docs/agents/startup.md)).
- R8: release minifies and shrinks; debug doesn't (fast builds, readable
  stack traces). So a bug can exist only in the release APK: test the
  release build before calling a change done. Keep rules are package-wide
  in `app/proguard-rules.pro` (`org.jellyfin.androidtv.**`,
  `org.jellyfin.playback.**`, `org.jellyfin.preference.**`,
  `org.jellyfin.design.**`, `org.tentacle.**`), because R8 full mode breaks
  Koin, kotlinx.serialization and Compose.
- Version: `tentacle.version` in `gradle.properties`; how a release sets it
  and the version code: [docs/agents/releasing.md](docs/agents/releasing.md).

## Modules

```
app/               the Android TV app (org.jellyfin.androidtv)
design/            design system (Compose tokens, typography)
server/core        server-agnostic interfaces (org.tentacle.*)
server/jellyfin    Jellyfin implementation
server/emby        Emby implementation (+ EmbyCompatInterceptor)
playback/core      playback abstraction; playback/jellyfin, playback/emby
playback/media3/   exoplayer and session integration
preference/        preferences library
buildSrc/          Gradle helpers (VersionUtils.kt, Properties.kt)
```

Key files under `app/src/main/java/org/jellyfin/androidtv/`:

```
JellyfinApplication.kt                  entry point, Koin init
di/AppModule.kt, di/AuthModule.kt       DI: SDK, repositories, image loader, ViewModels; auth
data/repository/TentacleRepository.kt   the only client of the Tentacle plugin (OkHttp)
ui/home/HomeFragment.kt                 home: Compose overlay (navbar, hero, media bar) over Leanback rows
ui/home/HomeRowsFragment.kt             Tentacle sections, or the stock rows without the plugin
ui/home/HomeFragmentTentacleRow.kt      a Tentacle playlist row
ui/discover/                            Discover tab, detail modal, EpisodePickerDialog
ui/activity/ActivityFragment.kt         Activity tab
ui/navigation/Destinations.kt           routes
ui/shared/toolbar/Navbar.kt             top navbar (buttons from the Tentacle dashboard)
constant/HomeSectionType.kt             Jellyfin built-in home section ids
auth/repository/SessionRepository.kt    multi-server session state
auth/repository/ServerRepository.kt     known servers (Jellyfin 10.8+, Emby 4.8+)
auth/store/AuthenticationStore.kt       stored credentials (server -> user -> token)
```

Inherited from Moonfin and still here: Emby support and multi-server
aggregation (`MultiServerRepository`), MDBList ratings, trailer previews
(NewPipe Extractor, SponsorBlock), SyncPlay, screensaver, folder view,
self-update (github flavor). Not in this app: Jellyseerr/Seerr and the
seasonal effects.

## Gotchas

- Settings are minimal on purpose ([docs/FEATURES.md](docs/FEATURES.md)): customising
  happens in Tentacle, the look is fixed (`preference/FixedLook.kt`). Don't add TV-side
  look or customisation options; a new person-level choice belongs in Tentacle.
- Tentacle calls use OkHttp directly with `?userId=&api_key=` (the user's
  own Jellyfin token); the plugin checks the token is that user's. Any new
  endpoint must be user-scoped on the plugin side, and admin-only ones
  (`/Tentacle/Refresh`) fail with 403 for ordinary users.
- The hero is a Compose overlay on a Leanback `RowsSupportFragment`: two UI
  toolkits share `HomeFragment`; set backgrounds in both (the Compose
  `background` token, `colors.xml`, `theme_jellyfin.xml`, the activity
  layouts).
- Tentacle row images come from Jellyfin's image API (the items are plain
  `BaseItemDto`); Discover images come from the TMDB CDN.
- Jellyfin user ids have dashes; the Tentacle server stores them without.
- Player errors (`ui/playback/PlayerErrorPolicy.kt`, `PlaybackController.onError`):
  live TV first re-prepares the same stream; an ended playlist or 20 s
  without progress is a stream error for live TV; a live retry waits for
  the previous stop report before reopening, or Jellyfin leaves the tuner
  stream open. Retries reset only after playback ran again. Never close
  a live stream id with `LiveStreams/Close`: a recording may share it.
- A recording still recording (`ui/playback/GrowingRecording.kt`, #239): Jellyfin offers it
  under another media source id, so never send the item's own id to PlaybackInfo (that was
  #229's NoCompatibleStream); and never report a position for it, or Jellyfin marks it watched
  with position 0 (no runtime = "watched to the end"). Stop is reported `Failed`, the
  position saved on its own. It plays the plugin's byte-range list
  (`/Tentacle/Recordings/{id}/growing.m3u8`, #253) where the remux would copy every stream;
  a 404, an older plugin or a player error on it keeps Jellyfin's remux, all waits included.
- Refresh rate (`ui/playback/DisplayModeSwitch.kt`): the player asks for a display mode
  (`preferredDisplayModeId`) when the TV's "Match content frame rate" is Always. Media3's
  own `Surface.setFrameRate` is seamless-only, which over HDMI never leaves 60 Hz, so
  don't rely on it. Every way out of the player gives the mode back (0): `closePlayer`, and
  Next Up / Still Watching unless they play on. `DisplayModeSwitchTests` covers the choice.
- Item details Play (`ui/itemdetail/v2/ItemDetailsFragment.kt`, `handlePlay`):
  on a series or season it picks an episode (Next Up, the season's first
  unplayed one, else the first episode) and starts it at its own resume
  point via `resumeStartMs`, the same math as Resume. Play on a movie or
  episode is Restart: 0:00. Starting a half-watched item at 0:00 makes
  Jellyfin overwrite its resume point for every client, so never pass 0
  where the user didn't ask to restart. `SeriesPlayResumeTests` covers the
  episode choice (`playEpisode`) and `resumeStartMs` as pure functions.
- Adds to Radarr/Sonarr send `quality_profile_override` only for a profile
  the user picked; the server ignores `quality_profile_id`.
- The Android TV launcher caches banner images hard: a new banner needs
  uninstall, reboot, reinstall.
- NewPipe Extractor comes in as a non-transitive jar (`pipeExtractorJar`,
  for the `Utils.class` shadow), so its runtime deps are listed by hand in
  `gradle/libs.versions.toml` (`pipeextractor-*`). On every extractor bump,
  compare them with its POM: a missing one only fails on the TV, as
  NoClassDefFoundError in trailer resolution (#101).
- Never fall back to a raw Jellyfin delete after Tentacle refuses or fails
  a delete of a title it knows (TMDB id): after a failed Radarr/Sonarr
  delete Tentacle keeps its record, and a Jellyfin delete then removes the
  file while Radarr still has the movie, so it is downloaded again (#69).

## Releases

Releases (APKs on other people's TVs) are the maintainer's (approval rules:
~/homelab/workflow.md "Approval"). Pushes to master publish nothing. A
session that changed something user-visible ends with draft release notes
and "ready to release vX.Y.Z": format and the release steps in
[docs/agents/releasing.md](docs/agents/releasing.md). GitHub issues and pull
requests go through the workbench's github-triage skill (Dev's GitHub
pickup, one chat per item): bugs are reproduced on the maintainer's TV
(tv-test skill, CI's debug APK) before code changes; a contributed pull
request is read and judged on its CI, never built or run here; features
wait for Lucas's "Build it" in the item's chat or his `approved` label
(labels `needs-info`, `needs-lucas`, `approved`).
