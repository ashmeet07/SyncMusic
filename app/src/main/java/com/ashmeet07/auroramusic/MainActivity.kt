package com.ashmeet07.auroramusic

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: Uri
)

class MainActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private val tracks = mutableStateListOf<Track>()
    private var currentTrack by mutableStateOf<Track?>(null)
    private var isPlaying by mutableStateOf(false)
    private var permissionGranted by mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) scanMusic()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = ExoPlayer.Builder(this).build()
        permissionGranted = hasAudioPermission()
        setContent {
            AuroraApp(
                tracks = tracks,
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                onScan = { requestOrScan() },
                onPlay = { playTrack(it) },
                onToggle = { togglePlayback() },
                onNext = { playNext() },
                onPrevious = { playPrevious() }
            )
        }
        if (permissionGranted) scanMusic() else requestOrScan()
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestOrScan() {
        if (hasAudioPermission()) {
            permissionGranted = true
            scanMusic()
        } else {
            val permission = if (Build.VERSION.SDK_INT >= 33)
                Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
            permissionLauncher.launch(permission)
        }
    }

    private fun scanMusic() {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val found = mutableListOf<Track>()
        contentResolver.query(
            collection, projection, selection, null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        )?.use { cursor: Cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                found += Track(
                    id,
                    cursor.getString(titleCol) ?: "Unknown title",
                    cursor.getString(artistCol) ?: "Unknown artist",
                    cursor.getString(albumCol) ?: "Unknown album",
                    cursor.getLong(durationCol),
                    ContentUris.withAppendedId(collection, id)
                )
            }
        }
        tracks.clear()
        tracks.addAll(found)
    }

    private fun playTrack(track: Track) {
        currentTrack = track
        player.setMediaItem(MediaItem.fromUri(track.uri))
        player.prepare()
        player.play()
        isPlaying = true
    }

    private fun togglePlayback() {
        if (player.isPlaying) player.pause() else if (currentTrack != null) player.play()
        isPlaying = player.isPlaying
    }

    private fun playNext() {
        val index = tracks.indexOf(currentTrack)
        if (tracks.isNotEmpty()) playTrack(tracks[(index + 1).mod(tracks.size)])
    }

    private fun playPrevious() {
        val index = tracks.indexOf(currentTrack)
        if (tracks.isNotEmpty()) playTrack(tracks[(index - 1).mod(tracks.size)])
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }
}

private enum class AuroraTab { LIBRARY, LIKED, SETTINGS }

@Composable
private fun AuroraApp(
    tracks: List<Track>, currentTrack: Track?, isPlaying: Boolean,
    onScan: () -> Unit, onPlay: (Track) -> Unit, onToggle: () -> Unit,
    onNext: () -> Unit, onPrevious: () -> Unit
) {
    var dark by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf(AuroraTab.LIBRARY) }
    var sortByTitle by remember { mutableStateOf(true) }
    var showDuration by remember { mutableStateOf(true) }
    val likedIds = remember { mutableStateListOf<Long>() }

    val background = if (dark) Color(0xFF08090D) else Color(0xFFF5F6F8)
    val panel = if (dark) Color(0xFF151720) else Color.White
    val foreground = if (dark) Color(0xFFF5F6FA) else Color(0xFF171923)
    val secondary = if (dark) Color(0xFF969BA8) else Color(0xFF697080)
    val accent = Color(0xFF9B8CFF)
    val divider = if (dark) Color(0xFF292D38) else Color(0xFFE6E8ED)

    val filtered = tracks.filter { track ->
        val matchesQuery = query.isBlank() ||
            track.title.contains(query, ignoreCase = true) ||
            track.artist.contains(query, ignoreCase = true) ||
            track.album.contains(query, ignoreCase = true)
        val matchesTab = selectedTab != AuroraTab.LIKED || likedIds.contains(track.id)
        matchesQuery && matchesTab
    }
    val visibleTracks = if (sortByTitle) filtered.sortedBy { it.title.lowercase() }
        else filtered.sortedByDescending { it.duration }

    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = background) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                when (selectedTab) {
                    AuroraTab.LIBRARY, AuroraTab.LIKED -> {
                        Column(Modifier.weight(1f)) {
                            Spacer(Modifier.height(26.dp))
                            Text("A U R O R A", color = accent, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, letterSpacing = 3.5.sp)
                            Text(
                                if (selectedTab == AuroraTab.LIKED) "Your favourites" else "Sound, without limits.",
                                color = foreground, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            Text(
                                if (selectedTab == AuroraTab.LIKED) visibleTracks.size.toString() + " liked tracks"
                                else tracks.size.toString() + " songs on this device",
                                color = secondary, fontSize = 13.sp,
                                modifier = Modifier.padding(top = 5.dp, bottom = 18.dp)
                            )
                            OutlinedTextField(
                                value = query, onValueChange = { query = it },
                                modifier = Modifier.fillMaxWidth(), singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                placeholder = { Text("Search songs, artists, albums…", color = secondary) },
                                leadingIcon = { Text("🔎", fontSize = 17.sp) },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent, unfocusedBorderColor = divider,
                                    focusedTextColor = foreground, unfocusedTextColor = foreground,
                                    cursorColor = accent
                                )
                            )
                            Row(
                                Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (selectedTab == AuroraTab.LIKED) "LIKED TRACKS" else "YOUR LIBRARY",
                                    color = secondary, fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { sortByTitle = !sortByTitle }) {
                                    Text(if (sortByTitle) "A–Z ↕" else "Duration ↕", color = accent)
                                }
                            }
                            if (visibleTracks.isEmpty()) {
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(if (selectedTab == AuroraTab.LIKED) "💜" else "🎧", fontSize = 38.sp)
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            if (selectedTab == AuroraTab.LIKED) "No favourites yet" else "Your library is waiting",
                                            color = foreground, fontWeight = FontWeight.SemiBold, fontSize = 17.sp
                                        )
                                        Text(
                                            if (selectedTab == AuroraTab.LIKED) "Tap the heart on a track to save it here."
                                            else "Allow audio access, then scan your device.",
                                            color = secondary, fontSize = 12.sp
                                        )
                                        if (selectedTab == AuroraTab.LIBRARY) {
                                            Spacer(Modifier.height(14.dp))
                                            Button(onClick = onScan,
                                                colors = ButtonDefaults.buttonColors(containerColor = accent)) {
                                                Text("Scan music", color = Color.White)
                                            }
                                        }
                                    }
                                }
                            } else {
                                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                                    items(visibleTracks, key = { it.id }) { track ->
                                        val selected = currentTrack?.id == track.id
                                        Row(
                                            Modifier.fillMaxWidth().clickable { onPlay(track) }.padding(vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                Modifier.size(48.dp).background(
                                                    Brush.linearGradient(listOf(Color(0xFF5146A5), Color(0xFFB27BCE), Color(0xFF397D91))),
                                                    RoundedCornerShape(13.dp)
                                                ), contentAlignment = Alignment.Center
                                            ) { Text(if (selected && isPlaying) "🎶" else "🎵", fontSize = 21.sp) }
                                            Column(Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
                                                Text(track.title, color = if (selected) accent else foreground,
                                                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(track.artist, color = secondary, fontSize = 12.sp,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (showDuration) Text(formatDuration(track.duration), color = secondary, fontSize = 11.sp)
                                            TextButton(
                                                onClick = {
                                                    if (likedIds.contains(track.id)) likedIds.remove(track.id)
                                                    else likedIds.add(track.id)
                                                },
                                                contentPadding = PaddingValues(horizontal = 7.dp)
                                            ) {
                                                Text(if (likedIds.contains(track.id)) "♥" else "♡",
                                                    color = if (likedIds.contains(track.id)) accent else secondary, fontSize = 19.sp)
                                            }
                                        }
                                        HorizontalDivider(color = divider)
                                    }
                                }
                            }
                        }
                    }
                    AuroraTab.SETTINGS -> {
                        Column(Modifier.weight(1f)) {
                            Spacer(Modifier.height(26.dp))
                            Text("A U R O R A", color = accent, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, letterSpacing = 3.5.sp)
                            Text("Preferences", color = foreground, fontSize = 28.sp,
                                fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                            Text("Make your listening space yours.", color = secondary,
                                fontSize = 13.sp, modifier = Modifier.padding(top = 5.dp, bottom = 24.dp))
                            PreferenceRow("🌙", "Dark appearance", "Use Aurora's low-light theme", foreground, secondary, panel) {
                                Switch(checked = dark, onCheckedChange = { dark = it })
                            }
                            PreferenceRow("⏱️", "Track duration", "Show song length in your library", foreground, secondary, panel) {
                                Switch(checked = showDuration, onCheckedChange = { showDuration = it })
                            }
                            PreferenceRow("🔤", "Sort by title", if (sortByTitle) "Alphabetical order (A–Z)" else "Sorted by duration", foreground, secondary, panel) {
                                Switch(checked = sortByTitle, onCheckedChange = { sortByTitle = it })
                            }
                            PreferenceRow("🎼", "Music library", tracks.size.toString() + " audio tracks detected", foreground, secondary, panel) {
                                TextButton(onClick = onScan) { Text("Rescan", color = accent) }
                            }
                            Spacer(Modifier.height(18.dp))
                            Text("ABOUT", color = secondary, fontSize = 10.sp,
                                fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                            Text("Aurora Music", color = foreground, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 10.dp))
                            Text("A native offline music player. Your local music stays on your device.",
                                color = secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }

                if (currentTrack != null) {
                    PlayerBar(track = currentTrack, isPlaying = isPlaying,
                        onToggle = onToggle, onNext = onNext, onPrevious = onPrevious,
                        panel = panel, foreground = foreground, secondary = secondary)
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp)
                        .background(panel, RoundedCornerShape(22.dp)).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BottomTab("🎧", "Library", selectedTab == AuroraTab.LIBRARY, accent, secondary) {
                        selectedTab = AuroraTab.LIBRARY
                    }
                    BottomTab("💜", "Liked", selectedTab == AuroraTab.LIKED, accent, secondary) {
                        selectedTab = AuroraTab.LIKED
                    }
                    BottomTab("⚙️", "Settings", selectedTab == AuroraTab.SETTINGS, accent, secondary) {
                        selectedTab = AuroraTab.SETTINGS
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomTab(
    emoji: String, label: String, selected: Boolean, accent: Color, secondary: Color, onClick: () -> Unit
) {
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(emoji, fontSize = 19.sp)
        Text(label, color = if (selected) accent else secondary, fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun PreferenceRow(
    emoji: String, title: String, subtitle: String,
    foreground: Color, secondary: Color, panel: Color,
    trailing: @Composable () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp)
            .background(panel, RoundedCornerShape(17.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(emoji, fontSize = 21.sp)
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(title, color = foreground, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(subtitle, color = secondary, fontSize = 11.sp)
        }
        trailing()
    }
}

@Composable
private fun PlayerBar(
    track: Track, isPlaying: Boolean, onToggle: () -> Unit,
    onNext: () -> Unit, onPrevious: () -> Unit,
    panel: Color, foreground: Color, secondary: Color
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)
            .background(Brush.horizontalGradient(listOf(Color(0xFF272044), panel)), RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(43.dp).background(
            Brush.linearGradient(listOf(Color(0xFF9B8CFF), Color(0xFF397D91))),
            RoundedCornerShape(11.dp)
        ), contentAlignment = Alignment.Center) { Text("🎧", fontSize = 20.sp) }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(track.title, color = foreground, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = secondary, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onPrevious, contentPadding = PaddingValues(4.dp)) { Text("⏮", color = foreground, fontSize = 18.sp) }
        TextButton(onClick = onToggle, contentPadding = PaddingValues(4.dp)) { Text(if (isPlaying) "⏸" else "▶️", fontSize = 20.sp) }
        TextButton(onClick = onNext, contentPadding = PaddingValues(4.dp)) { Text("⏭", color = foreground, fontSize = 18.sp) }
    }
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
