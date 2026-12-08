# Music Player device QA checklist

Run this checklist on the target Android phone after installing `MusicPlayer.apk`. CI compilation is not a substitute for real audio-device testing.

## First launch and layout
- [ ] Grant audio/media permission and verify the library populates.
- [ ] Verify the black theme is truly black and the light theme is white.
- [ ] Toggle theme from the header and Settings; check status/navigation bar icon contrast.
- [ ] Check the Preview tab's listening card with playback active and idle.
- [ ] Verify the mini-player, queue shortcut, bottom navigation and settings rows are easy to reach and tap.
- [ ] Rotate the device and test portrait/landscape, gesture navigation, display cutouts and keyboard visibility.
- [ ] Confirm the launcher displays a generic music-note icon and the app label is Music Player.

## Library and playlists
- [ ] Search by title, artist and album; clear search.
- [ ] Open All and Favorites; toggle favorites from Preview, Search and Library.
- [ ] Open Albums, Artists and Folders groups; enter a group, play one track and play the whole group.
- [ ] Choose a music folder and confirm the library filters to it after rescan; clear the filter.
- [ ] Create, rename, edit, play and delete a playlist; add and remove songs.
- [ ] Edit title/artist/album in the full player and confirm the display and MediaSession metadata update. Confirm original file tags remain unchanged.

## Playback and audio
- [ ] Play/pause, seek, previous, next, queue selection, queue reorder and queue removal.
- [ ] Test shuffle and all repeat modes.
- [ ] Enable Crossfade with at least two long tracks; verify the next track overlaps for approximately two seconds.
- [ ] Verify Crossfade falls back to normal transitions in shuffle/repeat-one modes and when the next decoder is not ready.
- [ ] Change playback speed during playback and verify the crossfade remains aligned.
- [ ] Lock the phone and test notification, lock-screen and Bluetooth media controls.
- [ ] Disconnect wired/Bluetooth headphones and confirm playback pauses.
- [ ] Test sleep timer, background the app or recreate the Activity, and confirm playback still pauses when the deadline expires.
- [ ] Adjust each equalizer band and verify the sound changes; test after changing tracks and during crossfade.
- [ ] Grant audio-capture permission and verify the live waveform responds to music; close the visualizer and confirm capture stops.
- [ ] Load an LRC file with multiple timestamps on one line and confirm lyric timing; load plain text lyrics.
- [ ] Check Android spatial-audio status and the device sound-settings shortcut. Atmos/head tracking availability is controlled by the device and system software.

## Automated tests
- Run `gradle :app:testDebugUnitTest` and confirm the LRC timestamp parser tests pass.

## Backup and recovery
- [ ] Export a JSON backup to device storage.
- [ ] Change favorites, playlists, metadata overrides and settings.
- [ ] Restore the backup and verify supported preferences and local data return.
- [ ] Confirm invalid backup files show an error instead of crashing.

## Performance and stability
- [ ] Test with a large library and monitor scroll/search responsiveness.
- [ ] Reopen the app while audio is already playing; verify current track, queue and progress restore.
- [ ] Background the app for several minutes and verify playback and controls remain stable.
- [ ] Repeat theme, folder, equalizer, visualizer and crossfade changes without crashes.
