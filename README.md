# Aurora Music

Aurora Music is a native Android offline music player built with Kotlin, Jetpack Compose and AndroidX Media3.

## Implemented in the current feature branch

### Music library
- Scans local audio with Android MediaStore and keeps the scan off the UI thread.
- Supports a selected music folder on Android 10+ and can rescan after folder changes.
- Search by song, artist and album; All, Favorites, Albums, Artists and Folders views, with group drill-down and play-group actions.
- Local album artwork with a fallback image.
- Editable local title/artist/album display overrides from the full player; original audio file tags are not rewritten.
- Persistent favorites and editable local playlists, including play-all, add/remove tracks and delete.

### Playback
- Media3 ExoPlayer with a MediaSessionService for background playback and Android media notification controls.
- Play/pause, next/previous, seeking, queue reorder/removal, shuffle, repeat and playback speed.
- Mini-player and full-screen player.
- Sleep timer, audio-focus handling and automatic pause when headphones are disconnected.
- Optional speed-aware 2-second overlapping crossfade using a secondary Media3 player, with equal-power volume ramps and a short decoder handoff. It is disabled during shuffle and repeat-one modes and falls back to normal playlist transitions if the next decoder is not ready.

### Audio and visual experience
- Pure-black AMOLED dark theme and pure-white light theme, plus Aurora teal/blue/violet accents.
- Two selectable launcher icon styles.
- Live waveform visualizer using Android's audio visualizer API. Android may require microphone permission and some devices may restrict capture.
- In-app equalizer band controls using Android's Equalizer effect; availability and bands depend on the device audio session.
- Android spatializer availability/enabled status is reported when the OS exposes it; a shortcut opens Android sound settings.
- Local LRC lyrics are synchronized against playback position; plain text lyric files are displayed without timing.

### Settings and data
- Persistent playback speed, theme, launcher icon, crossfade and equalizer bands.
- Listening play-action counter.
- JSON backup and restore for favorites, playlists, local metadata overrides and supported preferences.

## Device and licensing boundaries

- Aurora does not include a Dolby Atmos decoder or Dolby license. Atmos rendering, head tracking and spatial effects are available only when supported and enabled by the Android version, device, audio route and licensed system software. The app reports Android spatializer status instead of claiming Atmos support.
- Lossless and high-resolution file playback depends on the source file and Android/device decoders. Aurora does not upsample audio or claim bit-perfect output.
- Crossfade is currently disabled during shuffle and repeat-one modes; the player falls back to normal transitions if the secondary decoder cannot prepare in time. Physical-device validation is required for audio-session/equalizer behavior during overlapping playback.
- ReplayGain, writing metadata tags into the original audio files, Android Auto, home-screen widgets and smart playlists are not implemented in this branch.
- Physical-device testing is required for background playback, audio effects, permissions, launcher icon refresh and device-specific audio behavior.

## Build and install

1. Install Android Studio, Android SDK Platform 35, JDK 17 and Gradle 8.9 (the CI build uses Gradle 8.9).
2. Open this repository in Android Studio and allow Gradle sync.
3. Build the debug APK with:

```bash
gradle :app:assembleDebug
```

4. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
5. Install on a connected device with:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions also builds the debug APK and uploads it as the `aurora-music-debug-apk` workflow artifact.

## Release readiness

This is an actively developed application. A successful debug build confirms compilation, not device-level correctness. Follow [TESTING.md](TESTING.md) to verify playback, crossfade, permissions, audio effects, folder-picker, backup/restore and launcher-icon flows on the target Android phone before treating a release as production-ready. Use a separately managed signing key for release builds; never commit keystore files or passwords.
