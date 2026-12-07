# Aurora Music — Android starter project

A native Kotlin + Jetpack Compose starter for the offline music-player product described in the product requirements. This ZIP is a **buildable MVP foundation**, not the completed production application.

## Included in this starter

- Native Android project using Kotlin and Jetpack Compose
- Local audio discovery through Android MediaStore
- Runtime permission handling for local audio access
- Local playback using AndroidX Media3 ExoPlayer
- Song list with title, artist and duration
- Basic play, pause, next and previous controls
- Dark/light theme toggle
- GitHub Actions workflow that builds and uploads a debug APK

## Build locally

1. Install Android Studio (current stable) and Android SDK Platform 35.
2. Install JDK 17.
3. Unzip this project.
4. Open the unzipped `aurora_offline_music_player` folder in Android Studio.
5. Allow Gradle sync to finish.
6. Connect an Android phone with USB debugging enabled, or start an emulator.
7. Press **Run** in Android Studio.

To build from a terminal with Gradle 8.9 installed:

```bash
gradle :app:assembleDebug
```

APK output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install it on a connected phone:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Build using GitHub Actions

1. Create a new empty GitHub repository, for example `aurora-offline-music`.
2. Extract this ZIP on your computer.
3. Open a terminal inside the extracted project folder and run:

```bash
git init
git add .
git commit -m "Initial Aurora Music Android project"
git branch -M main
git remote add origin https://github.com/YOUR_USERNAME/aurora-offline-music.git
git push -u origin main
```

4. On GitHub, open the repository and select **Actions**.
5. The `Android APK build` workflow should start after the push. You can also run it using **Actions → Android APK build → Run workflow**.
6. Open the completed workflow run.
7. Under **Artifacts**, download `aurora-music-debug-apk`.
8. Extract the downloaded artifact ZIP. It contains `app-debug.apk`.
9. Transfer the APK to your Android phone, open it, and allow installation from that source if Android asks.

## What is not implemented yet

The current starter does not yet include a production background `MediaSessionService`, persistent Room database, DataStore preferences, queue reordering, crossfade, audio visualizer analysis, full Aurora renderer, equalizer DSP, lyrics, smart playlists, metadata editor, launcher aliases, Android Auto, spatializer integration, or licensed Dolby Atmos decoding. These should be developed and tested as separate milestones. The app currently plays local tracks while its activity is active; it is not yet a complete background music player.

## Suggested development milestones

1. **Playback foundation:** MediaSessionService, notification controls, queue, repeat, shuffle, audio focus and persistence.
2. **Library and data:** Room, playlists, favorites, history, artwork and metadata.
3. **Premium interface:** player screen, mini-player, theme system, launcher icon aliases and Aurora visualizer.
4. **Audio features:** crossfade, equalizer/DSP, ReplayGain, audio information and device capability reporting.
5. **Advanced experience:** local lyrics, statistics, sleep timer, widgets and Android Auto.
6. **Validation and release:** real-device testing, performance/battery checks, signed release APK and Play Store preparation.

## Release APK

A debug APK is suitable for personal testing. Before public distribution, configure a release signing key securely (never commit keystore files or passwords to GitHub), build a signed release APK or Android App Bundle, and test it on physical devices.
