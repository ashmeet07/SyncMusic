package com.ashmeet07.auroramusic

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContentUris
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowInsetsControllerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ElectricBlue = Color(0xFF009EFF)
private val BrightCyan = Color(0xFF00EAFF)
private val NeonGreen = Color(0xFF00FF88)
private val SignalOrange = Color(0xFFFF4800)
private val Ink = Color(0xFF080B10)
private val RaisedInk = Color(0xFF111821)
private val MainText = Color(0xFFF3F8FC)
private val MutedText = Color(0xFF8997A6)

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: Uri
)

private enum class LibraryView { ALL, FAVORITES, PLAYLISTS, QUEUE }

class MainActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private val tracks = mutableStateListOf<Track>()
    private val queuedTracks = mutableStateListOf<Track>()
    private var currentTrack by mutableStateOf<Track?>(null)
    private var isPlaying by mutableStateOf(false)
    private var shuffleEnabled by mutableStateOf(false)
    private var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private val playbackPositionMs = mutableLongStateOf(0L)
    private var permissionGranted by mutableStateOf(false)
    private var isScanning = false
    private var scanAgainAfterCurrent = false
    private var isLibraryLoading by mutableStateOf(false)
    private var libraryError by mutableStateOf<String?>(null)
    private var selectedFolderUri by mutableStateOf<Uri?>(null)
    private var selectedFolderName by mutableStateOf<String?>(null)

    private val folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            selectedFolderUri = uri
            selectedFolderName = DocumentFile.fromTreeUri(this, uri)?.name ?: "Selected folder"
            getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE).edit()
                .putString("music_folder_uri", uri.toString())
                .putString("music_folder_name", selectedFolderName)
                .apply()
            scanMusic()
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) scanMusic() else libraryError = "Music access is required to scan audio on this device."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        player = ExoPlayer.Builder(this).build()
        player.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlayingNow: Boolean) {
                isPlaying = isPlayingNow
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                shuffleEnabled = shuffleModeEnabled
            }

            override fun onRepeatModeChanged(repeatModeNow: Int) {
                repeatMode = repeatModeNow
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                playbackPositionMs.longValue = 0L
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && playQueuedTrackIfAvailable()) {
                    return
                }
                val playingUri = mediaItem?.localConfiguration?.uri
                tracks.firstOrNull { it.uri == playingUri }?.let { currentTrack = it }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    playQueuedTrackIfAvailable()
                }
            }
        })
        lifecycleScope.launch {
            while (true) {
                if (player.isPlaying) {
                    val latestPosition = player.currentPosition.coerceAtLeast(0L)
                    if (kotlin.math.abs(latestPosition - playbackPositionMs.longValue) >= 900L) {
                        playbackPositionMs.longValue = latestPosition
                    }
                }
                delay(1_000L)
            }
        }
        getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE).getString("music_folder_uri", null)?.let { saved ->
            selectedFolderUri = Uri.parse(saved)
            selectedFolderName = getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE).getString("music_folder_name", "Selected folder")
        }
        permissionGranted = hasAudioPermission() || selectedFolderUri != null
        setContent {
            SyncMusicApp(
                tracks = tracks,
                queuedTracks = queuedTracks,
                isLibraryLoading = isLibraryLoading,
                libraryError = libraryError,
                selectedFolderName = selectedFolderName,
                onChooseFolder = { folderPickerLauncher.launch(selectedFolderUri) },
                onClearFolder = {
                    selectedFolderUri = null
                    selectedFolderName = null
                    getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE).edit()
                        .remove("music_folder_uri").remove("music_folder_name").apply()
                    scanMusic()
                },
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                playbackPositionMs = playbackPositionMs,
                onSeekTo = { player.seekTo(it); playbackPositionMs.longValue = it },
                onToggleShuffle = {
                    shuffleEnabled = !shuffleEnabled
                    player.shuffleModeEnabled = shuffleEnabled
                },
                onCycleRepeat = {
                    repeatMode = when (repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    player.repeatMode = repeatMode
                },
                onScan = { requestOrScan() },
                onPlay = { playTrack(it) },
                onQueue = { track -> if (queuedTracks.none { it.id == track.id }) queuedTracks.add(track) },
                onRemoveFromQueue = { track -> queuedTracks.remove(track) },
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
        if (selectedFolderUri != null || hasAudioPermission()) {
            permissionGranted = true
            scanMusic()
        } else {
            val permission = if (Build.VERSION.SDK_INT >= 33)
                Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
            permissionLauncher.launch(permission)
        }
    }

    private fun scanMusic() {
        if (isScanning) { scanAgainAfterCurrent = true; return }
        selectedFolderUri?.let { scanSelectedFolder(it); return }
        isScanning = true
        isLibraryLoading = true
        libraryError = null
        lifecycleScope.launch(Dispatchers.IO) {
            try {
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
                (contentResolver.query(
                    collection, projection, selection, null,
                    "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
                ) ?: throw IllegalStateException("MediaStore returned no cursor")).use { cursor: Cursor ->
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
                            cursor.getLong(durationCol).coerceAtLeast(0L),
                            ContentUris.withAppendedId(collection, id)
                        )
                    }
                }
                withContext(Dispatchers.Main) {
                    tracks.clear()
                    tracks.addAll(found)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                withContext(Dispatchers.Main) {
                    permissionGranted = false
                    libraryError = "Music access was revoked. Allow access and try scanning again."
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    libraryError = "Couldn't scan your music library. Please try again."
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isScanning = false
                    isLibraryLoading = false
                    if (scanAgainAfterCurrent) {
                        scanAgainAfterCurrent = false
                        scanMusic()
                    }
                }
            }
        }
    }

    private fun scanSelectedFolder(treeUri: Uri) {
        if (isScanning) { scanAgainAfterCurrent = true; return }
        isScanning = true
        isLibraryLoading = true
        libraryError = null
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val root = DocumentFile.fromTreeUri(this@MainActivity, treeUri)
                    ?: throw IllegalStateException("Selected folder is no longer available")
                val found = mutableListOf<Track>()
                val pending = ArrayDeque<DocumentFile>()
                pending.add(root)
                while (pending.isNotEmpty()) {
                    val directory = pending.removeLast()
                    directory.listFiles().forEach { file ->
                        if (file.isDirectory) {
                            pending.add(file)
                        } else if (file.isFile && (
                                file.type?.startsWith("audio/") == true ||
                                file.name?.substringAfterLast('.', "")?.lowercase()?.let { extension ->
                                    extension in setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma")
                                } == true
                            )) {
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(this@MainActivity, file.uri)
                                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                                    ?: file.name?.substringBeforeLast('.') ?: "Unknown title"
                                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Unknown artist"
                                val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "Unknown album"
                                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                found += Track(file.uri.toString().hashCode().toLong(), title, artist, album, duration, file.uri)
                            } catch (_: Exception) {
                                // Skip unreadable files without aborting the whole folder scan.
                            } finally {
                                runCatching { retriever.release() }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    tracks.clear()
                    tracks.addAll(found.sortedBy { it.title.lowercase() })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                withContext(Dispatchers.Main) {
                    libraryError = "Folder access expired. Choose the music folder again."
                    selectedFolderUri = null
                    selectedFolderName = null
                    getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE).edit()
                        .remove("music_folder_uri").remove("music_folder_name").apply()
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    libraryError = "Couldn't read this folder. Choose another music folder or rescan."
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isScanning = false
                    isLibraryLoading = false
                }
            }
        }
    }

    private fun playTrack(track: Track) {
        currentTrack = track
        val startIndex = tracks.indexOfFirst { it.id == track.id }
        if (startIndex >= 0) {
            val libraryItems = tracks.map { MediaItem.fromUri(it.uri) }
            player.setMediaItems(libraryItems, startIndex, 0L)
        } else {
            // The track may have been removed since the last library scan.
            player.setMediaItem(MediaItem.fromUri(track.uri))
        }
        player.shuffleModeEnabled = shuffleEnabled
        player.repeatMode = repeatMode
        player.prepare()
        player.play()
        // The Player.Listener owns isPlaying; audio focus may delay actual playback.
    }

    private fun playQueuedTrackIfAvailable(): Boolean {
        if (queuedTracks.isEmpty()) return false
        val next = queuedTracks.removeAt(0)
        playTrack(next)
        return true
    }

    private fun togglePlayback() {
        if (player.isPlaying) {
            player.pause()
        } else if (currentTrack != null) {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekToDefaultPosition()
                player.prepare()
            }
            player.play()
        }
        isPlaying = player.isPlaying
    }

    private fun playNext() {
        if (queuedTracks.isNotEmpty()) {
            val next = queuedTracks.removeAt(0)
            playTrack(next)
            return
        }
        if (player.mediaItemCount > 0 && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        }
    }

    private fun playPrevious() {
        if (player.mediaItemCount > 0 && player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else if (tracks.isNotEmpty()) {
            player.seekTo(0, 0L)
        }
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }
}

@Composable
private fun SyncMusicApp(
    tracks: List<Track>,
    queuedTracks: List<Track>,
    isLibraryLoading: Boolean,
    libraryError: String?,
    selectedFolderName: String?,
    onChooseFolder: () -> Unit,
    onClearFolder: () -> Unit,
    currentTrack: Track?,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    playbackPositionMs: androidx.compose.runtime.State<Long>,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onScan: () -> Unit,
    onPlay: (Track) -> Unit,
    onQueue: (Track) -> Unit,
    onRemoveFromQueue: (Track) -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedView by remember { mutableStateOf(LibraryView.ALL) }
    var selectedPlaylist by remember { mutableStateOf<String?>(null) }
    var sortByTitle by remember { mutableStateOf(true) }
    var showDuration by remember { mutableStateOf(true) }
    var showSettings by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var menuTrack by remember { mutableStateOf<Track?>(null) }
    var playlistTrack by remember { mutableStateOf<Track?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val preferences = remember(context) { context.getSharedPreferences("syncmusic_library", Context.MODE_PRIVATE) }
    val darkTheme = systemDark
    val Ink = if (darkTheme) Color(0xFF000000) else Color(0xFFF2EBDD)
    val RaisedInk = if (darkTheme) Color(0xFF0B0B0B) else Color(0xFFFAF6EE)
    val MainText = if (darkTheme) Color(0xFFF5F5F5) else Color(0xFF28231B)
    val MutedText = if (darkTheme) Color(0xFF9A9A9A) else Color(0xFF817767)
    val likedIds = remember(preferences) {
        mutableStateListOf<Long>().apply {
            addAll(preferences.getStringSet("favorites", mutableSetOf()).orEmpty().mapNotNull { it.toLongOrNull() })
        }
    }
    val playlistNames = remember(preferences) {
        mutableStateListOf<String>().apply {
            addAll(preferences.getStringSet("playlist_names", mutableSetOf()).orEmpty().sorted())
        }
    }
    val playlistContents = remember(preferences) {
        mutableStateMapOf<String, List<Long>>().apply {
            playlistNames.forEach { name ->
                this[name] = preferences.getStringSet("playlist_$name", mutableSetOf()).orEmpty()
                    .mapNotNull { it.toLongOrNull() }
            }
        }
    }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val visibleTracks by remember {
        derivedStateOf {
            if (selectedView == LibraryView.QUEUE) {
                queuedTracks.filter {
                    query.isBlank() ||
                        it.title.contains(query, ignoreCase = true) ||
                        it.artist.contains(query, ignoreCase = true)
                }
            } else {
                val filtered = tracks.filter { track ->
                    val matchesQuery = query.isBlank() ||
                        track.title.contains(query, ignoreCase = true) ||
                        track.artist.contains(query, ignoreCase = true) ||
                        track.album.contains(query, ignoreCase = true)
                    val matchesView = when (selectedView) {
                        LibraryView.ALL -> true
                        LibraryView.FAVORITES -> likedIds.contains(track.id)
                        LibraryView.PLAYLISTS -> selectedPlaylist?.let { playlistContents[it]?.contains(track.id) == true } == true
                        LibraryView.QUEUE -> false
                    }
                    matchesQuery && matchesView
                }
                if (sortByTitle) filtered.sortedBy { it.title.lowercase() }
                else filtered.sortedByDescending { it.duration }
            }
        }
    }

    val scheme = if (darkTheme) darkColorScheme(
        primary = ElectricBlue, onPrimary = Color.White,
        secondary = BrightCyan, onSecondary = Color(0xFF00202A),
        tertiary = NeonGreen, onTertiary = Color(0xFF002015),
        background = Ink, onBackground = MainText,
        surface = RaisedInk, onSurface = MainText,
        surfaceVariant = Color(0xFF151515), onSurfaceVariant = Color(0xFFBDBDBD),
        outline = Color.Transparent
    ) else lightColorScheme(
        primary = Color(0xFF007ACB), onPrimary = Color.White,
        secondary = Color(0xFF008C9B), onSecondary = Color.White,
        tertiary = Color(0xFF008A55), onTertiary = Color.White,
        background = Ink, onBackground = MainText,
        surface = RaisedInk, onSurface = MainText,
        surfaceVariant = Color(0xFFE8DFD0), onSurfaceVariant = Color(0xFF62594D),
        outline = Color.Transparent
    )
    SideEffect {
        val window = (context as? Activity)?.window
        window?.let {
            WindowInsetsControllerCompat(it, it.decorView).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
            it.statusBarColor = android.graphics.Color.TRANSPARENT
            it.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }
    MaterialTheme(colorScheme = scheme) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            val landscape = maxWidth > maxHeight && maxWidth >= 480.dp
            val horizontalPadding = when {
                maxWidth < 360.dp -> 14.dp
                landscape -> 24.dp
                maxWidth >= 600.dp -> 32.dp
                else -> 20.dp
            }
            val compactHeight = maxHeight < 700.dp
            Column(
                Modifier
                    .widthIn(max = if (landscape) 1100.dp else 760.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .align(Alignment.TopCenter)
                    .imePadding()
                    .padding(
                        start = horizontalPadding,
                        end = horizontalPadding,
                        top = if (landscape) 5.dp else if (compactHeight) 10.dp else 16.dp,
                        bottom = if (landscape) 4.dp else 10.dp
                    )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        Modifier.weight(1f).height(48.dp)
                             .clip(RoundedCornerShape(50))
                            .background(RaisedInk.copy(alpha = if (darkTheme) 0.82f else 0.86f))
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = "Search", tint = MutedText, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text("Search music", color = MutedText, fontSize = 14.sp, fontWeight = FontWeight.Normal)
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(color = MainText, fontSize = 14.sp),
                                cursorBrush = Brush.verticalGradient(listOf(ElectricBlue, BrightCyan)),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = MutedText, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                    Box {
                        IconButton(onClick = { showQuickMenu = true }, modifier = Modifier.size(42.dp)) {
                            Icon(Icons.Filled.Tune, contentDescription = "Library options", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
                        }
                        DropdownMenu(
                            expanded = showQuickMenu,
                            onDismissRequest = { showQuickMenu = false },
                            modifier = Modifier.background(RaisedInk)
                        ) {
                            DropdownMenuItem(
                                text = { Text("Favourites", color = MainText) },
                                leadingIcon = { Icon(Icons.Filled.Favorite, null, tint = NeonGreen) },
                                onClick = { selectedView = LibraryView.FAVORITES; selectedPlaylist = null; showQuickMenu = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Playlists", color = MainText) },
                                leadingIcon = { Icon(Icons.Filled.QueueMusic, null, tint = BrightCyan) },
                                onClick = { selectedView = LibraryView.PLAYLISTS; selectedPlaylist = null; showQuickMenu = false }
                            )
                            DropdownMenuItem(
                                text = { Text("Queue", color = MainText) },
                                leadingIcon = { Icon(Icons.Filled.PlaylistPlay, null, tint = SignalOrange) },
                                onClick = { selectedView = LibraryView.QUEUE; selectedPlaylist = null; showQuickMenu = false }
                            )
                            DropdownMenuItem(
                                text = { Text("New playlist", color = MainText) },
                                leadingIcon = { Icon(Icons.Filled.Add, null, tint = ElectricBlue) },
                                onClick = { showCreatePlaylist = true; showQuickMenu = false }
                            )
                        }
                    }
                    IconButton(onClick = { showSettings = true }, modifier = Modifier.size(42.dp)) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
                    }
                }

                libraryError?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(if (landscape) 6.dp else if (compactHeight) 10.dp else 18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (selectedView) {
                                LibraryView.ALL -> "Your library"
                                LibraryView.FAVORITES -> "Your favourites"
                                LibraryView.PLAYLISTS -> selectedPlaylist ?: "Your playlists"
                                LibraryView.QUEUE -> "Up next"
                            },
                            color = MainText, fontSize = if (landscape || compactHeight) 21.sp else 24.sp, fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.35).sp
                        )
                        Text(
                            when (selectedView) {
                                LibraryView.ALL -> "${tracks.size} songs ${selectedFolderName?.let { "in $it" } ?: "on this device"}"
                                LibraryView.FAVORITES -> "${visibleTracks.size} saved tracks"
                                LibraryView.PLAYLISTS -> if (selectedPlaylist == null)
                                    "${playlistNames.size} playlists" else "${visibleTracks.size} tracks"
                                LibraryView.QUEUE -> "${queuedTracks.size} tracks in queue"
                            },
                            color = MutedText, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    if (selectedView == LibraryView.PLAYLISTS && selectedPlaylist != null) {
                        IconButton(onClick = { selectedPlaylist = null }) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = "All playlists", tint = BrightCyan)
                        }
                    }
                    if (selectedView == LibraryView.ALL || selectedView == LibraryView.FAVORITES) {
                        TextButton(onClick = { sortByTitle = !sortByTitle }) {
                            Icon(
                                if (sortByTitle) Icons.Filled.SortByAlpha else Icons.Filled.Schedule,
                                contentDescription = null,
                                tint = ElectricBlue,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(if (sortByTitle) "A–Z" else "Length", color = ElectricBlue, fontSize = 12.sp)
                        }
                    }
                }

                Spacer(Modifier.height(if (landscape) 5.dp else 12.dp))

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.fillMaxSize()) {
                    if (selectedView == LibraryView.PLAYLISTS && selectedPlaylist == null) {
                        if (playlistNames.isEmpty()) {
                            EmptyState(
                                title = "No playlists yet",
                                subtitle = "Create a playlist from any song's options.",
                                actionLabel = "Create playlist",
                                onAction = { showCreatePlaylist = true }
                            )
                        } else {
                            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (landscape) 132.dp else 236.dp)) {
                                items(playlistNames, key = { it }) { name ->
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                                            .background(RaisedInk.copy(alpha = 0.42f))
                                            .clickable { selectedPlaylist = name }
                                            .padding(horizontal = 12.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            Modifier .size(48.dp).clip(RoundedCornerShape(20.dp))
                                                .background(Brush.linearGradient(listOf(ElectricBlue, BrightCyan))),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.QueueMusic, contentDescription = null, tint = Ink)
                                        }
                                        Column(Modifier.weight(1f).padding(start = 13.dp)) {
                                            Text(name, color = MainText, fontWeight = FontWeight.SemiBold)
                                            Text("${playlistContents[name]?.size ?: 0} songs", color = MutedText, fontSize = 12.sp)
                                        }
                                        Icon(Icons.Filled.ChevronRight, contentDescription = "Open playlist", tint = MutedText)
                                    }
                                }
                            }
                        }
                    } else if (visibleTracks.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            EmptyState(
                                title = when (selectedView) {
                                    LibraryView.FAVORITES -> "Nothing saved yet"
                                    LibraryView.QUEUE -> "Your queue is clear"
                                    LibraryView.PLAYLISTS -> "This playlist is empty"
                                    else -> "No music found"
                                },
                                subtitle = when (selectedView) {
                                    LibraryView.FAVORITES -> "Use a track's menu to add it to favourites."
                                    LibraryView.QUEUE -> "Open a song's menu and add it to the queue."
                                    LibraryView.PLAYLISTS -> "Add songs using the track options menu."
                                    else -> "Allow music access or try another search."
                                },
                                actionLabel = if (selectedView == LibraryView.ALL) "Rescan library" else null,
                                onAction = onScan
                            )
                        }
                    } else {
                        Row(Modifier.weight(1f)) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = if (landscape) 132.dp else if (compactHeight) 216.dp else 236.dp)
                            ) {
                                items(visibleTracks, key = { "${selectedView.name}-${it.id}" }) { track ->
                                    TrackRow(
                                        track = track,
                                        isCurrent = currentTrack?.id == track.id,
                                        isPlaying = isPlaying,
                                        isLiked = likedIds.contains(track.id),
                                        showDuration = showDuration,
                                        onClick = { onPlay(track) },
                                        onMore = { menuTrack = track }
                                    )
                                }
                            }
                            if (sortByTitle && selectedView != LibraryView.QUEUE) {
                                AlphabetRail(
                                    width = if (landscape) 18.dp else 24.dp,
                                    onLetter = { letter ->
                                        val index = visibleTracks.indexOfFirst {
                                            it.title.trim().firstOrNull()?.uppercaseChar() == letter
                                        }
                                        if (index >= 0) {
                                            coroutineScope.launch { listState.animateScrollToItem(index) }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    }

                    Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                        AnimatedVisibility(
                            visible = currentTrack != null,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
                            exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut()
                        ) {
                            currentTrack?.let { activeTrack ->
                                PlayerBar(
                                    track = activeTrack,
                                    isPlaying = isPlaying,
                                    onToggle = onToggle,
                                    onNext = onNext,
                                    onPrevious = onPrevious,
                                    shuffleEnabled = shuffleEnabled,
                                    repeatMode = repeatMode,
                                    playbackPositionMs = playbackPositionMs,
                                    onSeekTo = onSeekTo,
                                    onToggleShuffle = onToggleShuffle,
                                    onCycleRepeat = onCycleRepeat
                                )
                            }
                        }
                    }
                }
            }

            if (isLibraryLoading) {
                Row(
                    Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
                        .clip(RoundedCornerShape(50)).background(RaisedInk.copy(alpha = 0.94f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = ElectricBlue)
                    Spacer(Modifier.width(8.dp))
                    Text("Loading your music…", color = MainText, fontSize = 11.sp)
                }
            }
        }
    }

    menuTrack?.let { track ->
        AlertDialog(
            onDismissRequest = { menuTrack = null },
            containerColor = RaisedInk,
            title = {
                Column {
                    Text(track.title, color = MainText, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = MutedText, fontSize = 12.sp)
                }
            },
            text = {
                Column {
                    TextButton(
                        onClick = {
                            if (likedIds.contains(track.id)) likedIds.remove(track.id) else likedIds.add(track.id)
                            preferences.edit().putStringSet("favorites", likedIds.map { it.toString() }.toMutableSet()).apply()
                            menuTrack = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Favorite, null, tint = NeonGreen)
                        Spacer(Modifier.width(12.dp))
                        Text(if (likedIds.contains(track.id)) "Remove from favourites" else "Add to favourites", color = MainText)
                    }
                    if (selectedView == LibraryView.QUEUE) {
                        TextButton(
                            onClick = { onRemoveFromQueue(track); menuTrack = null },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.RemoveCircleOutline, null, tint = SignalOrange)
                            Spacer(Modifier.width(12.dp))
                            Text("Remove from queue", color = MainText)
                        }
                    }
                    TextButton(
                        onClick = { playlistTrack = track; menuTrack = null },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.PlaylistAdd, null, tint = BrightCyan)
                        Spacer(Modifier.width(12.dp))
                        Text("Add to playlist", color = MainText)
                    }
                    TextButton(
                        onClick = { onQueue(track); menuTrack = null },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.QueueMusic, null, tint = SignalOrange)
                        Spacer(Modifier.width(12.dp))
                        Text("Add to queue", color = MainText)
                    }
                    TextButton(
                        onClick = { onPlay(track); menuTrack = null },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, tint = ElectricBlue)
                        Spacer(Modifier.width(12.dp))
                        Text("Play now", color = MainText)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { menuTrack = null }) { Text("Close", color = BrightCyan) }
            }
        )
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = RaisedInk,
            title = { Text("Settings", color = MainText, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("Appearance follows your device theme", color = MutedText, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("Music source", color = MainText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(selectedFolderName ?: "All music on this device", color = MutedText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.FolderOpen, null, tint = BrightCyan)
                        Spacer(Modifier.width(8.dp))
                        Text(if (selectedFolderName == null) "Choose music folder" else "Change music folder", color = BrightCyan)
                    }
                    if (selectedFolderName != null) {
                        TextButton(onClick = onClearFolder, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.LibraryMusic, null, tint = MutedText)
                            Spacer(Modifier.width(8.dp))
                            Text("Use all device music", color = MutedText)
                        }
                    }
                    SettingSwitch("Show track duration", showDuration, { showDuration = it })
                    SettingSwitch("Sort songs alphabetically", sortByTitle, { sortByTitle = it })
                    SettingSwitch("Shuffle playback", shuffleEnabled, { onToggleShuffle() })
                    Text("Repeat mode: ${when (repeatMode) { Player.REPEAT_MODE_ALL -> "All"; Player.REPEAT_MODE_ONE -> "One"; else -> "Off" }}", color = MutedText, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onCycleRepeat).padding(vertical = 8.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable { onScan() }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Refresh, null, tint = BrightCyan)
                        Text("Rescan music library", color = MainText, modifier = Modifier.padding(start = 12.dp))
                    }
                    Text("SyncMusic · Native offline player", color = MutedText, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettings = false }) {
                    Text("Done", color = BrightCyan)
                }
            }
        )
    }

    playlistTrack?.let { track ->
        AlertDialog(
            onDismissRequest = { playlistTrack = null; newPlaylistName = "" },
            containerColor = RaisedInk,
            title = { Text("Add to playlist", color = MainText) },
            text = {
                Column {
                    if (playlistNames.isNotEmpty()) {
                        playlistNames.forEach { name ->
                            TextButton(
                                onClick = {
                                    val old = playlistContents[name].orEmpty()
                                    val updated = (old + track.id).distinct()
                                    playlistContents[name] = updated
                                    preferences.edit().putStringSet("playlist_$name", updated.map { it.toString() }.toMutableSet()).apply()
                                    playlistTrack = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(name, color = BrightCyan)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        placeholder = { Text("New playlist name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedTextColor = MainText,
                            unfocusedTextColor = MainText
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistName.isNotBlank(),
                    onClick = {
                        val name = newPlaylistName.trim()
                        if (name.isNotEmpty()) {
                            if (!playlistNames.contains(name)) playlistNames.add(name)
                            preferences.edit().putStringSet("playlist_names", playlistNames.toMutableSet()).apply()
                            val updated = (playlistContents[name].orEmpty() + track.id).distinct()
                            playlistContents[name] = updated
                            preferences.edit().putStringSet("playlist_$name", updated.map { it.toString() }.toMutableSet()).apply()
                        }
                        playlistTrack = null
                        newPlaylistName = ""
                    }
                ) { Text("Create & add", color = BrightCyan) }
            },
            dismissButton = {
                TextButton(onClick = { playlistTrack = null; newPlaylistName = "" }) {
                    Text("Cancel", color = MutedText)
                }
            }
        )
    }

    if (showCreatePlaylist) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false; newPlaylistName = "" },
            containerColor = RaisedInk,
            title = { Text("Create playlist", color = MainText) },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("Playlist name") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = MainText,
                        unfocusedTextColor = MainText
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newPlaylistName.isNotBlank(),
                    onClick = {
                        val name = newPlaylistName.trim()
                        if (name.isNotEmpty() && !playlistNames.contains(name)) {
                            playlistNames.add(name)
                            preferences.edit().putStringSet("playlist_names", playlistNames.toMutableSet()).apply()
                            playlistContents[name] = emptyList()
                            preferences.edit().putStringSet("playlist_$name", mutableSetOf()).apply()
                        }
                        selectedView = LibraryView.PLAYLISTS
                        selectedPlaylist = null
                        showCreatePlaylist = false
                        newPlaylistName = ""
                    }
                ) { Text("Create", color = BrightCyan) }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylist = false; newPlaylistName = "" }) {
                    Text("Cancel", color = MutedText)
                }
            }
        )
    }
}

@Composable
private fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLiked: Boolean,
    showDuration: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(19.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            if (isCurrent) ElectricBlue else Color(0xFF163247),
                            if (isCurrent) BrightCyan else Color(0xFF17252D)
                        )
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isCurrent && isPlaying) {
                PlayingTrackEqualizer(tint = Ink)
            } else {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = if (isCurrent) Ink else BrightCyan,
                    modifier = Modifier.size(23.dp)
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
            Text(
                track.title,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                track.artist,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
        if (isLiked) {
            Icon(Icons.Filled.Favorite, contentDescription = "Favourite", tint = NeonGreen, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(8.dp))
        }
        if (showDuration) {
            Text(formatDuration(track.duration), color = MutedText, fontSize = 11.sp)
            Spacer(Modifier.width(2.dp))
        }
        IconButton(onClick = onMore, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Track options", tint = MutedText)
        }
    }
}

@Composable
private fun PlayingTrackEqualizer(tint: Color) {
    val transition = rememberInfiniteTransition(label = "track_playing_equalizer")
    Row(
        modifier = Modifier.size(width = 24.dp, height = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(4) { index ->
            val height by transition.animateFloat(
                initialValue = 5f,
                targetValue = 21f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 420 + index * 65,
                        delayMillis = index * 90,
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "track_equalizer_bar_$index"
            )
            Box(
                Modifier
                    .width(3.dp)
                    .height(height.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(tint)
            )
        }
    }
}

@Composable
private fun AlphabetRail(width: androidx.compose.ui.unit.Dp = 22.dp, onLetter: (Char) -> Unit) {
    val letters = ('A'..'Z').toList() + '#'
    Column(
        Modifier
            .width(width)
            .heightIn(max = 286.dp)
            .fillMaxHeight()
            .padding(vertical = 8.dp)
            .pointerInput(onLetter) {
                detectDragGestures { change, _ ->
                    val fraction = (change.position.y / size.height).coerceIn(0f, 0.999f)
                    val index = (fraction * letters.size).toInt().coerceIn(0, letters.lastIndex)
                    onLetter(letters[index])
                    change.consume()
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        letters.forEachIndexed { index, letter ->
            val curve = kotlin.math.sin((index.toFloat() / (letters.lastIndex).coerceAtLeast(1)) * Math.PI).toFloat()
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .offset(x = (curve * 5f).dp)
                    .clickable { onLetter(letter) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    letter.toString(),
                    color = if (letter == '#') SignalOrange else ElectricBlue,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun EmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {}
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
    ) {
        Icon(Icons.Filled.LibraryMusic, contentDescription = null, tint = ElectricBlue, modifier = Modifier.size(42.dp))
        Spacer(Modifier.height(14.dp))
        Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        if (actionLabel != null) {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onAction) { Text(actionLabel, color = BrightCyan) }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PlayerBar(
    track: Track,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    playbackPositionMs: androidx.compose.runtime.State<Long>,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wideLayout = maxWidth >= 560.dp
        val currentPositionMs = playbackPositionMs.value
        val safeDuration = track.duration.coerceAtLeast(1L)
        val progress = (currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
        var sliderProgress by remember(track.id) { mutableFloatStateOf(progress) }
        var isDraggingSlider by remember(track.id) { mutableStateOf(false) }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
                .padding(top = 8.dp, bottom = 6.dp)
                .shadow(16.dp, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 28.dp, bottomEnd = 28.dp))
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 28.dp, bottomEnd = 28.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            (if (MaterialTheme.colorScheme.background == Color.Black) Color(0xFF161616) else Color(0xFFFFFCF5)).copy(alpha = 0.90f),
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                            (if (MaterialTheme.colorScheme.background == Color.Black) Color(0xFF252525) else Color(0xFFE8DDCA)).copy(alpha = 0.72f)
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (wideLayout) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackNowPlayingInfo(track, Modifier.weight(1f))
                    IconButton(
                        onClick = onToggle,
                        modifier = Modifier.size(46.dp).clip(CircleShape).background(ElectricBlue)
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    PlaybackControls(
                        shuffleEnabled = shuffleEnabled,
                        repeatMode = repeatMode,
                        isPlaying = isPlaying,
                        onToggle = onToggle,
                        onNext = onNext,
                        onPrevious = onPrevious,
                        onToggleShuffle = onToggleShuffle,
                        onCycleRepeat = onCycleRepeat,
                        modifier = Modifier.width(230.dp)
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackNowPlayingInfo(track, Modifier.weight(1f))
                    IconButton(
                        onClick = onToggle,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(ElectricBlue)
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                PlaybackControls(
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    isPlaying = isPlaying,
                    onToggle = onToggle,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeat = onCycleRepeat,
                    compact = false,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.24f),
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                            )
                        )
                    )
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
            Slider(
                value = if (isDraggingSlider) sliderProgress else progress,
                onValueChange = {
                    sliderProgress = it
                    isDraggingSlider = true
                },
                onValueChangeFinished = {
                    onSeekTo((sliderProgress * safeDuration).toLong())
                    isDraggingSlider = false
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp),
                colors = SliderDefaults.colors(
                    thumbColor = ElectricBlue,
                    activeTrackColor = BrightCyan,
                    inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                )
            )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    formatDuration(if (isDraggingSlider) (sliderProgress * safeDuration).toLong() else currentPositionMs),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp
                )
                Text(
                    formatDuration(track.duration),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun TrackNowPlayingInfo(track: Track, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(ElectricBlue, BrightCyan))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = Color(0xFF00131B), modifier = Modifier.size(24.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 11.dp, end = 8.dp)
        ) {
            Text(
                track.title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                track.artist,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PlaybackControls(
    shuffleEnabled: Boolean,
    repeatMode: Int,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onToggleShuffle, modifier = Modifier.size(if (compact) 40.dp else 36.dp)) {
            Icon(
                Icons.Filled.Shuffle,
                contentDescription = "Toggle shuffle",
                tint = if (shuffleEnabled) NeonGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp)
            )
        }
        IconButton(onClick = onPrevious, modifier = Modifier.size(if (compact) 42.dp else 36.dp)) {
            Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(23.dp))
        }
        if (compact) {
            IconButton(
                onClick = onToggle,
                modifier = Modifier.size(42.dp).clip(CircleShape).background(ElectricBlue)
            ) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(23.dp)
                )
            }
        }
        IconButton(onClick = onNext, modifier = Modifier.size(if (compact) 42.dp else 36.dp)) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(23.dp))
        }
        IconButton(onClick = onCycleRepeat, modifier = Modifier.size(if (compact) 40.dp else 36.dp)) {
            Icon(
                if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                contentDescription = "Repeat ${when (repeatMode) { Player.REPEAT_MODE_ALL -> "all"; Player.REPEAT_MODE_ONE -> "one"; else -> "off" }}",
                tint = if (repeatMode == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant else BrightCyan,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}


@Composable
private fun SyncMusicSplash(darkTheme: Boolean, isLoading: Boolean) {
    val background = if (darkTheme) Color(0xFF000000) else Color(0xFFF2EBDD)
    val foreground = if (darkTheme) Color(0xFFF5F5F5) else Color(0xFF28231B)
    val infinite = rememberInfiniteTransition(label = "splash_equalizer")
    val bars = (0..4).map { index ->
        infinite.animateFloat(
            initialValue = 0.28f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 520, delayMillis = index * 85, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "splash_bar_$index"
        ).value
    }
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(
                colors = if (darkTheme) listOf(Color(0xFF10212B), background, background)
                else listOf(Color(0xFFFFF9ED), background, background),
                radius = 900f
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(94.dp).clip(RoundedCornerShape(30.dp))
                    .background(Brush.linearGradient(listOf(ElectricBlue, BrightCyan))),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.GraphicEq, contentDescription = "SyncMusic", tint = Color(0xFF00131B), modifier = Modifier.size(54.dp))
            }
            Spacer(Modifier.height(22.dp))
            Text("SyncMusic", color = foreground, fontSize = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
            Text(
                if (isLoading) "Finding your music" else "Your music. Your atmosphere.",
                color = if (darkTheme) Color(0xFF9A9A9A) else Color(0xFF817767),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 7.dp)
            )
            Spacer(Modifier.height(28.dp))
            Row(
                Modifier.height(28.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                bars.forEach { level ->
                    Box(
                        Modifier.width(4.dp).height((8f + level * 19f).dp)
                            .clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(BrightCyan, ElectricBlue)))
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryLoadingPopup(darkTheme: Boolean) {
    val panel = if (darkTheme) Color(0xFF171717) else Color(0xFFFFFCF5)
    val text = if (darkTheme) Color(0xFFF5F5F5) else Color(0xFF28231B)
    Dialog(onDismissRequest = {}) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                .background(
                    Brush.linearGradient(
                        if (darkTheme) listOf(Color(0xFF202020), panel)
                        else listOf(Color(0xFFFFFEFA), Color(0xFFE8DFD0))
                    )
                )
                .padding(horizontal = 28.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(38.dp),
                color = ElectricBlue,
                strokeWidth = 3.dp
            )
            Spacer(Modifier.height(18.dp))
            Text("Preparing your library", color = text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Scanning music stored on this device…",
                color = if (darkTheme) Color(0xFFAAAAAA) else Color(0xFF817767),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 7.dp)
            )
        }
    }
}
