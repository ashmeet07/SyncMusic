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

@Composable
private fun AuroraApp(
    tracks: List<Track>,
    currentTrack: Track?,
    isPlaying: Boolean,
    onScan: () -> Unit,
    onPlay: (Track) -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit
) {
    var dark by remember { mutableStateOf(true) }
    val background = if (dark) Color(0xFF050609) else Color(0xFFF5F6F8)
    val foreground = if (dark) Color(0xFFF7F8FA) else Color(0xFF101216)
    val secondary = if (dark) Color(0xFF9CA3AF) else Color(0xFF626873)
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = background) {
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("AURORA", color = foreground, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                        Text("Your music, offline.", color = secondary, fontSize = 12.sp)
                    }
                    IconButton(onClick = { dark = !dark }) {
                        Icon(if (dark) Icons.Default.LightMode else Icons.Default.DarkMode, "Toggle theme", tint = foreground)
                    }
                    IconButton(onClick = onScan) {
                        Icon(Icons.Default.Refresh, "Rescan music", tint = foreground)
                    }
                }

                Text("UP NEXT", color = secondary, fontSize = 11.sp, letterSpacing = 2.sp)
                Text("${tracks.size} songs on this device", color = foreground, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 5.dp, bottom = 14.dp))

                if (tracks.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.LibraryMusic, null, tint = secondary, modifier = Modifier.size(44.dp))
                            Spacer(Modifier.height(12.dp))
                            Text("No local music found", color = foreground, fontWeight = FontWeight.Medium)
                            Text("Allow audio access, then scan your device.", color = secondary, fontSize = 12.sp)
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(onClick = onScan) { Text("Scan device") }
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(tracks, key = { it.id }) { track ->
                            val selected = currentTrack?.id == track.id
                            Row(
                                Modifier.fillMaxWidth().clickable { onPlay(track) }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(46.dp).background(
                                        Brush.linearGradient(listOf(Color(0xFF0D9488), Color(0xFF2563EB), Color(0xFF7C3AED))),
                                        RoundedCornerShape(10.dp)
                                    ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.MusicNote, null, tint = Color.White)
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                                    Text(track.title, color = if (selected) Color(0xFF5EEAD4) else foreground, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(track.artist, color = secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(formatDuration(track.duration), color = secondary, fontSize = 11.sp)
                            }
                            HorizontalDivider(color = if (dark) Color(0xFF20242B) else Color(0xFFE1E4E8))
                        }
                    }
                }

                currentTrack?.let { track ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xFF102B31), Color(0xFF111827), background)
                                ),
                                RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
                            )
                            .padding(16.dp)
                    ) {
                        Text("NOW PLAYING", color = Color(0xFF5EEAD4), fontSize = 10.sp, letterSpacing = 2.sp)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = foreground, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artist, color = secondary, fontSize = 12.sp)
                            }
                            IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, "Previous", tint = foreground) }
                            IconButton(onClick = onToggle) {
                                Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = foreground, modifier = Modifier.size(32.dp))
                            }
                            IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, "Next", tint = foreground) }
                        }
                    }
                } ?: Spacer(Modifier.height(12.dp))
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
