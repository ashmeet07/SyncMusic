# SyncMusic

SyncMusic is a native Android offline music player built with Kotlin, Jetpack Compose, and AndroidX Media3 ExoPlayer.

## Current features

- Discovers local audio through Android MediaStore with runtime permission handling.
- Lets users select a music folder through Android's Storage Access Framework, remembers the folder permission, and scans audio files inside nested subfolders.
- Can switch back to scanning all device music at any time.
- Searches tracks by title, artist, and album.
- Plays local audio with play/pause, previous/next, seeking, shuffle, and repeat.
- Supports a play queue, including advancing to queued tracks when the current track finishes.
- Saves favourites and user-created playlists locally with SharedPreferences.
- Provides A–Z library navigation, title/duration sorting, and an optional duration display.
- Follows the Android system light/dark appearance.
- Adapts the library and player layout to portrait, landscape, and wider screens.
- Handles audio focus through Media3 and displays a scanning error if local library access fails.

## Technology

- Kotlin
- Jetpack Compose and Material 3
- AndroidX Media3 ExoPlayer
- Android SDK 35; minimum Android SDK 26
- Java 17

The app is a native Android application. It does not use a WebView.

## Build locally

1. Install Android Studio and Android SDK Platform 35.
2. Install JDK 17.
3. Open this repository in Android Studio and allow Gradle sync to finish.
4. Build the debug APK:

```bash
gradle :app:assembleDebug
```

The APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

To install on a connected Android device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## GitHub Actions

The Android workflow runs Android Lint, unit tests, and the debug APK build for pull requests targeting `main` or `master`. The generated debug APK is uploaded as the `syncmusic-debug-apk` workflow artifact.

Open the repository's **Actions** tab, select the latest **Android APK build** run, and download the artifact after the run succeeds.

## Current limitations

This is still an actively developed local-player build, not a finished production release.

- Playback is currently owned by the Activity; a dedicated `MediaSessionService` and persistent notification controls are not implemented. Background playback and lock-screen/headset controls therefore need further implementation and device testing.
- Queue, playback position, and current playback state are kept in memory and are not restored after the process is killed.
- Favourites and playlist definitions are stored locally with SharedPreferences rather than a database.
- Audio visualizer DSP, equalizer processing, lyrics, crossfade, Android Auto, and licensed Dolby Atmos decoding are not implemented.
- Physical-device testing is required across Android versions and manufacturers. Automated builds and lint cannot replace playback, permission, audio-focus, orientation, and battery testing on real devices.

## Release readiness

The debug APK is intended for testing. Before public distribution, add a background media service, complete device testing, configure secure release signing, and build a signed release APK or Android App Bundle. Never commit signing keys or passwords to the repository.
