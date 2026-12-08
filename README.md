# Music Player

A native Android offline music player built with Kotlin, Jetpack Compose and AndroidX Media3.

## Interface

- Preview screen with current listening state, recently added tracks and shortcuts to the library, favorites, albums and queue.
- Search across song titles, artists and albums, with debounced filtering on a background dispatcher.
- All songs, Favorites, Albums, Artists and Folders library views, with group drill-down and contextual play queues.
- Local album artwork, persistent favorites and editable local playlists.
- Dark and light themes, adaptive layouts and a persistent mini-player.

## Playback

- Media3 ExoPlayer with a MediaSessionService for background playback and Android media notification controls.
- Play/pause, next/previous, seeking, queue reorder/removal, shuffle, repeat and playback speed.
- Responsive full-screen player with synchronized local LRC lyrics and plain-text lyric support.
- Sleep timer, audio-focus handling and automatic pause when headphones are disconnected.
- Optional speed-aware overlapping crossfade, with normal-transition fallback when the secondary decoder cannot prepare.

## Audio and settings

- Device-backed equalizer band controls and a live waveform visualizer, subject to Android audio-effect and permission support.
- Android spatializer status and a shortcut to device sound settings. Atmos/head tracking remain device and OS managed.
- Selectable music folder, local lyrics import, listening statistics, JSON backup and restore.
- Settings controls use larger touch targets and provide explanatory information for device-dependent playback quality.

## Platform boundaries

- Dolby Atmos decoding and head tracking are not implemented by the player; rendering depends on supported Android devices, system software, output route and licensing.
- Lossless/Hi-Res playback depends on the source file and Android/device decoders. The player does not upsample or claim bit-perfect output.
- Android Auto, home-screen widgets, ReplayGain, writing metadata tags into original files and smart playlists are not implemented.
- Physical-device testing remains necessary for background playback, crossfade, permissions, audio effects and device-specific audio routes.

## Build and install

1. Install Android Studio, Android SDK Platform 35, JDK 17 and Gradle 8.9.
2. Open this repository in Android Studio and allow Gradle sync.
3. Build the debug APK:

```bash
gradle :app:testDebugUnitTest :app:assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/debug/MusicPlayer.apk
```

4. Install it with:

```bash
adb install -r app/build/outputs/apk/debug/MusicPlayer.apk
```

GitHub Actions uploads the build as the `Music-Player-APK` artifact containing `MusicPlayer.apk`.

## Release readiness

A successful debug build confirms compilation, not device-level correctness. Follow [TESTING.md](TESTING.md) to verify playback, crossfade, permissions, audio effects, folder-picker and backup/restore on the target Android phone. Use a separately managed signing key for release builds; never commit keystore files or passwords.
