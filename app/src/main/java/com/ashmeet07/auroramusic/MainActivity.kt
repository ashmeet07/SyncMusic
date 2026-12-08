package com.ashmeet07.auroramusic

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import coil.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import org.json.JSONArray
import org.json.JSONObject
import com.google.common.util.concurrent.ListenableFuture

private val SyncBlue = Color(0xFF4D8DFF)
private val SyncCyan = Color(0xFF32D6C0)

data class MusicPlaylist(val name: String, val trackIds: List<Long>)
data class LyricLine(val timeMs: Long, val text: String)

internal fun parseLrc(content: String): List<LyricLine> {
    val timestampPattern = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?]")
    return content.lineSequence().flatMap { line ->
        val matches = timestampPattern.findAll(line).toList()
        val lyricText = timestampPattern.replace(line, "").trim()
        matches.asSequence().map { match ->
            val minutes = match.groupValues[1].toLongOrNull() ?: 0L
            val seconds = match.groupValues[2].toLongOrNull() ?: 0L
            val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            LyricLine((minutes * 60L + seconds) * 1000L + fraction, lyricText)
        }
    }.filter { it.text.isNotBlank() }.sortedBy { it.timeMs }.toList()
}

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val uri: Uri,
    val artworkUri: Uri? = null,
    val folder: String = "Unknown folder"
)

private enum class Destination(val label: String) {
    HOME("Preview"), SEARCH("Search"), LIBRARY("Library"), PLAYLISTS("Playlists"), SETTINGS("Settings")
}

private fun musicFolderLabel(uriString: String?): String {
    if (uriString.isNullOrBlank()) return "Choose a music folder"
    return runCatching {
        DocumentsContract.getTreeDocumentId(Uri.parse(uriString))
            .substringAfter(':').trim('/')
            .ifBlank { "All music folders" }
    }.getOrDefault("Selected folder")
}

class MainActivity : ComponentActivity() {
    private var player: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var pendingTrack: Track? = null
    private var tracks by mutableStateOf<List<Track>>(emptyList())
    private val queueTracks = mutableStateListOf<Track>()
    private val mediaItemCache = mutableMapOf<Long, MediaItem>()
    private var favoriteIds by mutableStateOf<Set<Long>>(emptySet())
    private var currentTrack by mutableStateOf<Track?>(null)
    private var isPlaying by mutableStateOf(false)
    private var fadeTransitionEnabled by mutableStateOf(false)
    private val currentPositionState = mutableLongStateOf(0L)
    private var currentPosition by currentPositionState
    private var shuffleEnabled by mutableStateOf(false)
    private var repeatModeState by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private var lyricLines by mutableStateOf<List<LyricLine>>(emptyList())
    private var plainLyrics by mutableStateOf("")
    private var lyricsForTrackId: Long? = null
    private var visualizerBars by mutableStateOf(List(28) { 0f })
    private var audioVisualizer: Visualizer? = null
    private var eqEnabled by mutableStateOf(false)
    private var eqBandLevels by mutableStateOf<List<Int>>(emptyList())
    private var eqBandLabels by mutableStateOf<List<String>>(emptyList())
    private var eqMin by mutableIntStateOf(-1500)
    private var eqMax by mutableIntStateOf(1500)
    private var permissionGranted by mutableStateOf(false)
    private var playbackSpeed by mutableStateOf(1f)
    private var spatialAudioStatus by mutableStateOf("Checking device support…")
    private var playCount by mutableStateOf(0)
    private var selectedMusicFolder by mutableStateOf<String?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scanJob: Job? = null
    private var lyricsJob: Job? = null
    private val progressTask = object : Runnable {
        override fun run() {
            val controller = player ?: return
            currentPosition = controller.currentPosition.coerceAtLeast(0L)
            if (controller.isPlaying) mainHandler.postDelayed(this, 400L)
        }
    }

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let {
            try { contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            selectedMusicFolder?.takeIf { previous -> previous != it.toString() }?.let { previous ->
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(previous), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            selectedMusicFolder = it.toString()
            getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putString("music_folder", it.toString()).apply()
            if (hasAudioPermission()) scanMusic()
        }
    }
    private val lyricsPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            try { contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            val prefs = getSharedPreferences("aurora_library", MODE_PRIVATE)
            val trackId = currentTrack?.id
            if (trackId != null) {
                val mappings = runCatching { JSONObject(prefs.getString("lyrics_uris", "{}") ?: "{}") }.getOrDefault(JSONObject())
                mappings.put(trackId.toString(), it.toString())
                prefs.edit().putString("lyrics_uris", mappings.toString()).apply()
            } else {
                prefs.edit().putString("lyrics_uri", it.toString()).apply()
            }
            loadLyrics(it, trackId)
        }
    }
    private val backupPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            val prefs = getSharedPreferences("aurora_library", MODE_PRIVATE)
            val backup = JSONObject()
                .put("favorites", JSONArray(favoriteIds.map { id -> id.toString() }))
                .put("playlists", prefs.getString("playlists", "[]"))
                .put("playbackSpeed", playbackSpeed)
                .put("playCount", playCount)
                .put("themeDark", prefs.getBoolean("theme_dark", true))
                .put("fadeTransition", fadeTransitionEnabled)
                .put("eqLevels", prefs.getString("eq_levels", ""))
                .put("eqEnabled", prefs.getBoolean("eq_enabled", false))
                .put("lyricsUri", prefs.getString("lyrics_uri", ""))
                .put("lyricsUris", prefs.getString("lyrics_uris", "{}"))
                .put("musicFolder", prefs.getString("music_folder", ""))
                .put("metadataOverrides", prefs.getString("metadata_overrides", "{}"))
            try {
                val output = contentResolver.openOutputStream(it) ?: throw IllegalStateException("Unable to create backup file")
                output.bufferedWriter().use { writer -> writer.write(backup.toString(2)) }
                android.widget.Toast.makeText(this, "Backup exported", android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                android.widget.Toast.makeText(this, "Backup export failed", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private val restorePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            try {
                val backup = contentResolver.openInputStream(it)?.bufferedReader()?.use { reader ->
                    JSONObject(reader.readText())
                } ?: throw IllegalStateException("Unable to read backup")
                val restoredFavorites = backup.optJSONArray("favorites")?.let { array ->
                    (0 until array.length()).mapNotNull { index -> array.optString(index).toLongOrNull() }.toSet()
                } ?: emptySet()
                val restoredPlaylists = backup.optString("playlists", "[]")
                val prefs = getSharedPreferences("aurora_library", MODE_PRIVATE)
                playbackSpeed = backup.optDouble("playbackSpeed", 1.0).toFloat().coerceIn(0.5f, 2f)
                eqEnabled = backup.optBoolean("eqEnabled", false)
                playCount = backup.optInt("playCount", 0).coerceAtLeast(0)
                fadeTransitionEnabled = backup.optBoolean("fadeTransition", false)
                favoriteIds = restoredFavorites
                prefs.edit()
                    .putStringSet("favorites", restoredFavorites.map { id -> id.toString() }.toSet())
                    .putString("playlists", restoredPlaylists)
                    .putFloat("playback_speed", playbackSpeed)
                    .putInt("play_count", playCount)
                    .putBoolean("theme_dark", backup.optBoolean("themeDark", true))
                    .putBoolean("fade_transition", fadeTransitionEnabled)
                    .putString("eq_levels", backup.optString("eqLevels", ""))
                    .putBoolean("eq_enabled", eqEnabled)
                    .putString("lyrics_uri", backup.optString("lyricsUri", "").takeIf { it.isNotBlank() })
                    .putString("lyrics_uris", backup.optString("lyricsUris", "{}"))
                    .putString("music_folder", backup.optString("musicFolder", "").takeIf { it.isNotBlank() })
                    .putString("metadata_overrides", backup.optString("metadataOverrides", "{}"))
                    .apply()
                android.widget.Toast.makeText(this, "Backup restored", android.widget.Toast.LENGTH_SHORT).show()
                recreate()
            } catch (_: Exception) {
                android.widget.Toast.makeText(this, "This backup file could not be restored", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openVisualizer() {
        if (player == null || player?.isPlaying != true) {
            android.widget.Toast.makeText(this, "Start playing a song to use the visualizer", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startAudioVisualizer()
        else visualizerPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startAudioVisualizer() {
        val sessionId = getSharedPreferences("aurora_library", MODE_PRIVATE).getInt("audio_session_id", 0)
        if (sessionId == 0) {
            android.widget.Toast.makeText(this, "Audio visualizer is unavailable for this playback session", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        var candidate: Visualizer? = null
        runCatching {
            audioVisualizer?.release()
            candidate = Visualizer(sessionId)
            val visualizer = candidate ?: error("Visualizer initialization failed")
            visualizer.captureSize = Visualizer.getCaptureSizeRange()[1]
            visualizer.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(visualizer: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                    val data = waveform ?: return
                    val bars = List(28) { index ->
                        val start = index * data.size / 28
                        val end = ((index + 1) * data.size / 28).coerceAtMost(data.size)
                        var total = 0.0
                        for (sample in start until end) {
                            val amplitude = (data[sample].toInt() and 0xFF) - 128
                            total += amplitude.toDouble() * amplitude
                        }
                        if (end > start) (kotlin.math.sqrt(total / (end - start)) / 128.0).toFloat().coerceIn(0.04f, 1f) else 0.04f
                    }
                    mainHandler.post { visualizerBars = bars }
                }
                override fun onFftDataCapture(visualizer: Visualizer?, fft: ByteArray?, samplingRate: Int) = Unit
            }, (Visualizer.getMaxCaptureRate() / 2).coerceAtLeast(1), true, false)
            visualizer.enabled = true
            audioVisualizer = visualizer
        }.onFailure {
            runCatching { candidate?.release() }
            audioVisualizer = null
            android.widget.Toast.makeText(this, "Live visualizer could not start on this device", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun stopAudioVisualizer() {
        runCatching { audioVisualizer?.enabled = false; audioVisualizer?.release() }
        audioVisualizer = null
        visualizerBars = List(28) { 0f }
    }

    private fun readSpatialAudioStatus(): String {
        if (Build.VERSION.SDK_INT < 32) return "Requires Android 12L or newer"
        return runCatching {
            val manager = getSystemService(android.media.AudioManager::class.java)
            val spatializer = manager.spatializer
            when {
                !spatializer.isAvailable -> "Not available on this device or output route"
                spatializer.isEnabled -> "Android spatial audio is enabled"
                else -> "Supported • enable in Android sound settings"
            }
        }.getOrElse { "Spatial audio status unavailable" }
    }

    private fun openSystemEqualizer() {
        val prefs = getSharedPreferences("aurora_library", MODE_PRIVATE)
        val sessionId = prefs.getInt("audio_session_id", 0)
        if (sessionId == 0) {
            android.widget.Toast.makeText(this, "Start playback before opening the equalizer", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val count = prefs.getInt("eq_band_count", 0)
        if (count <= 0) {
            android.widget.Toast.makeText(this, "In-app equalizer is unavailable on this device", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        eqMin = prefs.getInt("eq_min", -1500)
        eqMax = prefs.getInt("eq_max", 1500)
        eqBandLabels = prefs.getString("eq_band_labels", "").orEmpty()
            .split("|").filter { it.isNotBlank() }
        val saved = prefs.getString("eq_levels", null)?.split(",")?.mapNotNull { it.toIntOrNull() }
        eqBandLevels = (0 until count).map { band ->
            (saved?.getOrNull(band) ?: 0).coerceIn(eqMin, eqMax)
        }
    }

    private fun setEqualizerEnabled(enabled: Boolean) {
        eqEnabled = enabled
        getSharedPreferences("aurora_library", MODE_PRIVATE).edit()
            .putBoolean("eq_enabled", enabled).apply()
    }

    private fun setEqualizerBand(band: Int, level: Int) {
        if (band !in eqBandLevels.indices) return
        val safeLevel = level.coerceIn(eqMin, eqMax)
        eqBandLevels = eqBandLevels.toMutableList().also { it[band] = safeLevel }
        getSharedPreferences("aurora_library", MODE_PRIVATE).edit()
            .putString("eq_levels", eqBandLevels.joinToString(",")).apply()
    }

    private val visualizerPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startAudioVisualizer()
        else android.widget.Toast.makeText(this, "Microphone permission is required for live audio visualization", android.widget.Toast.LENGTH_LONG).show()
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) scanMusic()
        }

    override fun onResume() {
        super.onResume()
        spatialAudioStatus = readSpatialAudioStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            try {
                player = controllerFuture?.get()
                player?.setPlaybackSpeed(playbackSpeed)
                player?.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                        mainHandler.removeCallbacks(progressTask)
                        if (playing) mainHandler.post(progressTask) else {
                            currentPosition = player?.currentPosition ?: currentPosition
                        }
                    }
                    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                        shuffleEnabled = shuffleModeEnabled
                    }
                    override fun onRepeatModeChanged(repeatMode: Int) {
                        repeatModeState = repeatMode
                    }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val uri = mediaItem?.localConfiguration?.uri ?: return
                        currentTrack = queueTracks.firstOrNull { it.uri == uri } ?: tracks.firstOrNull { it.uri == uri }
                        currentPosition = player?.currentPosition ?: 0L
                        loadLyricsForTrack(currentTrack)
                    }
                })
                pendingTrack?.let { playTrack(it, resetQueue = false) }
                pendingTrack = null
                isPlaying = player?.isPlaying == true
                currentPosition = player?.currentPosition ?: 0L
                if (isPlaying) mainHandler.post(progressTask)
                shuffleEnabled = player?.shuffleModeEnabled == true
                repeatModeState = player?.repeatMode ?: Player.REPEAT_MODE_OFF
                syncQueueFromPlayer()
            } catch (_: Exception) { }
        }, ContextCompat.getMainExecutor(this))
        playbackSpeed = getSharedPreferences("aurora_library", MODE_PRIVATE).getFloat("playback_speed", 1f)
        fadeTransitionEnabled = getSharedPreferences("aurora_library", MODE_PRIVATE).getBoolean("fade_transition", false)
        spatialAudioStatus = readSpatialAudioStatus()
        playCount = getSharedPreferences("aurora_library", MODE_PRIVATE).getInt("play_count", 0)
        eqEnabled = getSharedPreferences("aurora_library", MODE_PRIVATE).getBoolean("eq_enabled", false)
        selectedMusicFolder = getSharedPreferences("aurora_library", MODE_PRIVATE).getString("music_folder", null)
        getSharedPreferences("aurora_library", MODE_PRIVATE).getString("lyrics_uri", null)?.let { saved -> runCatching { loadLyrics(Uri.parse(saved)) } }
        favoriteIds = getSharedPreferences("aurora_library", MODE_PRIVATE).getStringSet("favorites", emptySet())
            ?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        permissionGranted = hasAudioPermission()
        setContent {
            MusicPlayerApp(
                tracks = tracks,
                favorites = favoriteIds,
                onFavorite = { id ->
                    favoriteIds = if (id in favoriteIds) favoriteIds - id else favoriteIds + id
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit()
                        .putStringSet("favorites", favoriteIds.map { it.toString() }.toSet()).apply()
                },
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                onScan = { requestOrScan() },
                onPlay = { track ->
                    playCount += 1
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putInt("play_count", playCount).apply()
                    playTrack(track)
                },
                onPlayQueueTrack = { track ->
                    playCount += 1
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putInt("play_count", playCount).apply()
                    playTrack(track, resetQueue = false)
                },
                onPlayInList = { list, track ->
                    playCount += 1
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putInt("play_count", playCount).apply()
                    playTracks(list, track)
                },
                onSaveMetadata = { id, title, artist, album -> saveTrackMetadata(id, title, artist, album) },
                onPlayPlaylist = { selected ->
                    if (selected.isNotEmpty()) {
                        playCount += 1
                        getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putInt("play_count", playCount).apply()
                        playTracks(selected)
                    }
                },
                onToggle = { togglePlayback() },
                onNext = { playNext() },
                onPrevious = { playPrevious() },
                onSeek = { position -> player?.seekTo(position); currentPosition = position },
                onShuffle = { player?.shuffleModeEnabled = !(player?.shuffleModeEnabled ?: false) },
                onRepeat = { player?.repeatMode = when (player?.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } },
                onMoveQueueItem = { from, to -> moveQueueItem(from, to) },
                onRemoveQueueItem = { index -> removeQueueItem(index) },
                playbackSpeed = playbackSpeed,
                onSpeedChange = { speed ->
                    playbackSpeed = speed
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putFloat("playback_speed", speed).apply()
                    player?.setPlaybackSpeed(speed)
                },
                playCount = playCount,
                spatialAudioStatus = spatialAudioStatus,
                visualizerBars = visualizerBars,
                onVisualizer = { openVisualizer() },
                onStopVisualizer = { stopAudioVisualizer() },
                fadeTransitionEnabled = fadeTransitionEnabled,
                onFadeTransitionChange = { enabled ->
                    fadeTransitionEnabled = enabled
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putBoolean("fade_transition", enabled).apply()
                },
                eqBandLevels = eqBandLevels,
                eqBandLabels = eqBandLabels,
                eqMin = eqMin,
                eqMax = eqMax,
                onEqBandChange = { band, level -> setEqualizerBand(band, level) },
                eqEnabled = eqEnabled,
                onEqEnabledChange = { enabled -> setEqualizerEnabled(enabled) },
                queueTracks = queueTracks,
                currentPositionState = currentPositionState,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatModeState,
                lyricLines = lyricLines,
                plainLyrics = plainLyrics,
                selectedMusicFolder = selectedMusicFolder,
                onChooseFolder = { folderPicker.launch(null) },
                onClearFolder = {
                    selectedMusicFolder = null
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit().remove("music_folder").apply()
                    if (hasAudioPermission()) scanMusic()
                },
                onEqualizer = { openSystemEqualizer() },
                onLyrics = { lyricsPicker.launch(arrayOf("text/*", "application/octet-stream")) },
                onBackup = { backupPicker.launch("music-player-backup.json") },
                onRestore = { restorePicker.launch(arrayOf("application/json", "text/*")) },
                onSleepTimer = { minutes ->
                    val deadline = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
                    getSharedPreferences("aurora_library", MODE_PRIVATE).edit()
                        .putLong("sleep_timer_deadline", deadline).apply()
                }
            )
        }
        if (permissionGranted) scanMusic() else requestOrScan()
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestOrScan() {
        if (hasAudioPermission()) {
            permissionGranted = true
            scanMusic()
        } else {
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
            permissionLauncher.launch(permission)
        }
    }

    private fun scanMusic() {
        scanJob?.cancel()
        scanJob = lifecycleScope.launch {
            val folderUri = selectedMusicFolder
            val found = try {
                withContext(Dispatchers.IO) {
                val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val projection = if (Build.VERSION.SDK_INT >= 29) {
                    arrayOf(
                        MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
                        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID,
                        MediaStore.Audio.Media.RELATIVE_PATH
                    )
                } else {
                    arrayOf(
                        MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
                        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID
                    )
                }
                val folderPath = if (Build.VERSION.SDK_INT >= 29 && folderUri != null) {
                    runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(folderUri)).substringAfter(':', "").trim('/') }
                        .getOrNull()?.takeIf { it.isNotBlank() }
                } else null
                val selection = if (folderPath != null) {
                    "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
                } else "${MediaStore.Audio.Media.IS_MUSIC} != 0"
                val args = if (folderPath != null) arrayOf("$folderPath/%") else null
                val result = mutableListOf<Track>()
                contentResolver.query(
                    collection, projection, selection, args,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC, ${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
                )?.use { cursor: Cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    val folderCol = if (Build.VERSION.SDK_INT >= 29) cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        result += Track(
                            id, cursor.getString(titleCol) ?: "Unknown title",
                            cursor.getString(artistCol) ?: "Unknown artist",
                            cursor.getString(albumCol) ?: "Unknown album",
                            cursor.getLong(durationCol), ContentUris.withAppendedId(collection, id),
                            Uri.parse("content://media/external/audio/albumart/${cursor.getLong(albumIdCol)}"),
                            if (folderCol >= 0) cursor.getString(folderCol)?.trimEnd('/') ?: "Unknown folder" else "Device storage"
                        )
                    }
                }
                result
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                android.widget.Toast.makeText(this@MainActivity, "Could not scan the music library. Check media permission and try again.", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val overrides = runCatching {
                JSONObject(getSharedPreferences("aurora_library", MODE_PRIVATE).getString("metadata_overrides", "{}") ?: "{}")
            }.getOrDefault(JSONObject())
            val mergedTracks = found.map { track ->
                val override = overrides.optJSONObject(track.id.toString()) ?: return@map track
                track.copy(
                    title = override.optString("title", track.title),
                    artist = override.optString("artist", track.artist),
                    album = override.optString("album", track.album)
                )
            }
            mediaItemCache.clear()
            tracks = mergedTracks
            syncQueueFromPlayer()
        }
    }

    private fun saveTrackMetadata(trackId: Long, title: String, artist: String, album: String) {
        val safeTitle = title.trim().ifBlank { "Unknown title" }
        val safeArtist = artist.trim().ifBlank { "Unknown artist" }
        val safeAlbum = album.trim().ifBlank { "Unknown album" }
        val overrides = runCatching {
            JSONObject(getSharedPreferences("aurora_library", MODE_PRIVATE).getString("metadata_overrides", "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        overrides.put(trackId.toString(), JSONObject()
            .put("title", safeTitle).put("artist", safeArtist).put("album", safeAlbum))
        getSharedPreferences("aurora_library", MODE_PRIVATE).edit().putString("metadata_overrides", overrides.toString()).apply()
        val updatedTrack = tracks.firstOrNull { it.id == trackId }?.copy(
            title = safeTitle, artist = safeArtist, album = safeAlbum
        ) ?: return
        val updatedMediaItem = buildMediaItem(updatedTrack)
        mediaItemCache[trackId] = updatedMediaItem
        tracks.indexOfFirst { it.id == trackId }.takeIf { it >= 0 }?.let { index ->
            tracks = tracks.toMutableList().also { it[index] = updatedTrack }
        }
        queueTracks.indexOfFirst { it.id == trackId }.takeIf { it >= 0 }?.let { queueTracks[it] = updatedTrack }
        if (currentTrack?.id == trackId) currentTrack = updatedTrack
        runCatching {
            player?.let { controller ->
                for (index in 0 until controller.mediaItemCount) {
                    if (controller.getMediaItemAt(index).localConfiguration?.uri == updatedTrack.uri) {
                        controller.replaceMediaItem(index, updatedMediaItem)
                    }
                }
            }
        }
    }

    private fun syncQueueFromPlayer() {
        val controller = player ?: return
        val tracksByUri = tracks.associateBy { it.uri }
        val restored = (0 until controller.mediaItemCount).mapNotNull { index ->
            val uri = controller.getMediaItemAt(index).localConfiguration?.uri ?: return@mapNotNull null
            tracksByUri[uri]
        }
        if (restored.isNotEmpty()) {
            queueTracks.clear()
            queueTracks.addAll(restored)
            val currentUri = controller.currentMediaItem?.localConfiguration?.uri
            currentTrack = currentUri?.let(tracksByUri::get) ?: currentTrack
            currentPosition = controller.currentPosition.coerceAtLeast(0L)
            loadLyricsForTrack(currentTrack)
        }
    }

    private fun buildMediaItem(track: Track): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album)
            .setArtworkUri(track.artworkUri).build()
        return MediaItem.Builder().setUri(track.uri).setMediaMetadata(metadata).build()
    }

    private fun mediaItemFor(track: Track): MediaItem =
        mediaItemCache.getOrPut(track.id) { buildMediaItem(track) }

    private fun playTrack(track: Track, resetQueue: Boolean = true) {
        if (resetQueue) {
            queueTracks.clear()
            queueTracks.addAll(tracks)
        }
        currentTrack = track
        val controller = player
        if (controller == null) { pendingTrack = track; return }
        val sourceQueue = queueTracks.ifEmpty { tracks }
        val queue = sourceQueue.map(::mediaItemFor)
        val startIndex = sourceQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        controller.setMediaItems(queue, startIndex, 0L)
        controller.prepare()
        controller.play()
        isPlaying = true
    }

    private fun playTracks(selectedTracks: List<Track>, startTrack: Track? = null) {
        if (selectedTracks.isEmpty()) return
        queueTracks.clear()
        queueTracks.addAll(selectedTracks)
        val startIndex = selectedTracks.indexOfFirst { it.id == startTrack?.id }.takeIf { it >= 0 } ?: 0
        currentTrack = selectedTracks[startIndex]
        val controller = player ?: run { pendingTrack = selectedTracks[startIndex]; return }
        controller.setMediaItems(selectedTracks.map(::mediaItemFor), startIndex, 0L)
        controller.prepare()
        controller.play()
        isPlaying = true
    }

    private fun moveQueueItem(from: Int, to: Int) {
        if (from !in queueTracks.indices || to !in queueTracks.indices || from == to) return
        player?.moveMediaItem(from, to)
        val item = queueTracks.removeAt(from)
        queueTracks.add(to, item)
    }

    private fun removeQueueItem(index: Int) {
        if (index !in queueTracks.indices) return
        player?.removeMediaItem(index)
        queueTracks.removeAt(index)
        if (queueTracks.isEmpty()) {
            player?.pause()
            player?.clearMediaItems()
            currentTrack = null
            isPlaying = false
            currentPosition = 0L
        }
    }

    private fun loadLyricsForTrack(track: Track?) {
        val prefs = getSharedPreferences("aurora_library", MODE_PRIVATE)
        val mappings = runCatching { JSONObject(prefs.getString("lyrics_uris", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val uriString = track?.let { mappings.optString(it.id.toString()).takeIf(String::isNotBlank) }
            ?: prefs.getString("lyrics_uri", null)
        if (track?.id == lyricsForTrackId && uriString != null) return
        if (uriString.isNullOrBlank()) {
            lyricsJob?.cancel()
            lyricsForTrackId = track?.id
            lyricLines = emptyList()
            plainLyrics = ""
        } else {
            loadLyrics(Uri.parse(uriString), track?.id)
        }
    }

    private fun loadLyrics(uri: Uri, trackId: Long? = null) {
        lyricsForTrackId = trackId
        lyricLines = emptyList()
        plainLyrics = ""
        lyricsJob?.cancel()
        lyricsJob = lifecycleScope.launch {
            val content = try {
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                }
            } catch (_: SecurityException) {
                android.widget.Toast.makeText(this@MainActivity, "Permission to read this lyrics file was lost", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            } catch (_: java.io.IOException) {
                android.widget.Toast.makeText(this@MainActivity, "Could not read this lyrics file", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val parsed = parseLrc(content)
            lyricLines = parsed
            plainLyrics = if (parsed.isEmpty()) content else ""
            android.widget.Toast.makeText(this@MainActivity, if (parsed.isEmpty()) "Lyrics loaded" else "Synced lyrics loaded", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlayback() {
        val controller = player ?: return
        if (controller.isPlaying) controller.pause() else if (currentTrack != null) controller.play()
        isPlaying = controller.isPlaying
    }

    private fun playNext() {
        player?.seekToNextMediaItem()
    }

    private fun playPrevious() {
        val controller = player ?: return
        if (controller.currentPosition > 3_000L) controller.seekTo(0L)
        else controller.seekToPreviousMediaItem()
    }

    override fun onDestroy() {
        scanJob?.cancel()
        lyricsJob?.cancel()
        mainHandler.removeCallbacks(progressTask)
        stopAudioVisualizer()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        player = null
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicPlayerApp(
    tracks: List<Track>,
    favorites: Set<Long>,
    onFavorite: (Long) -> Unit,
    currentTrack: Track?,
    isPlaying: Boolean,
    onScan: () -> Unit,
    onPlay: (Track) -> Unit,
    onPlayQueueTrack: (Track) -> Unit,
    onPlayInList: (List<Track>, Track) -> Unit,
    onSaveMetadata: (Long, String, String, String) -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPlaylist: (List<Track>) -> Unit,
    playbackSpeed: Float,
    onSpeedChange: (Float) -> Unit,
    onSleepTimer: (Long) -> Unit,
    playCount: Int,
    spatialAudioStatus: String,
    visualizerBars: List<Float>, onVisualizer: () -> Unit, onStopVisualizer: () -> Unit,
    fadeTransitionEnabled: Boolean, onFadeTransitionChange: (Boolean) -> Unit,
    eqBandLevels: List<Int>, eqBandLabels: List<String>, eqMin: Int, eqMax: Int,
    onEqBandChange: (Int, Int) -> Unit,
    eqEnabled: Boolean, onEqEnabledChange: (Boolean) -> Unit,
    queueTracks: List<Track>, currentPositionState: State<Long>, shuffleEnabled: Boolean, repeatMode: Int,
    lyricLines: List<LyricLine>, plainLyrics: String,
    onSeek: (Long) -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit, onRemoveQueueItem: (Int) -> Unit,
    selectedMusicFolder: String?,
    onChooseFolder: () -> Unit,
    onClearFolder: () -> Unit,
    onEqualizer: () -> Unit,
    onLyrics: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    var dark by remember { mutableStateOf(context.getSharedPreferences("aurora_library", Context.MODE_PRIVATE).getBoolean("theme_dark", true)) }
    var destination by remember { mutableStateOf(Destination.HOME) }
    var query by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
    var showQueue by remember { mutableStateOf(false) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var editingTrack by remember { mutableStateOf<Track?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    val bg = if (dark) Color(0xFF080C15) else Color(0xFFF5F7FC)
    val surface = if (dark) Color(0xCC172235) else Color(0xDDFDFFFF)
    val foreground = if (dark) Color(0xFFF6F8FC) else Color(0xFF111827)
    val secondary = if (dark) Color(0xFFA8B5C9) else Color(0xFF687386)
    val divider = if (dark) Color(0x3D8295B4) else Color(0x6695A5BD)
    val accent = if (dark) Color(0xFF79A7FF) else Color(0xFF315FC5)
    val ambientTransition = rememberInfiniteTransition(label = "ambient-colour-flow")
    val ambientPhase by ambientTransition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = tween(9000), repeatMode = RepeatMode.Reverse
        ), label = "ambient-phase"
    )
    val ambientTint = androidx.compose.ui.graphics.lerp(
        if (dark) Color(0xFF16335A) else Color(0xFFDCEAFF),
        if (dark) Color(0xFF164B49) else Color(0xFFDDF4ED), ambientPhase
    )

    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    MaterialTheme(colorScheme = if (dark) darkColorScheme(
        background = bg, surface = surface, primary = accent, onPrimary = Color.White,
        secondary = SyncCyan, onBackground = foreground, onSurface = foreground,
        surfaceVariant = Color(0xFF1B2636), onSurfaceVariant = secondary
    ) else lightColorScheme(
        background = bg, surface = surface, primary = accent, onPrimary = Color.White,
        secondary = Color(0xFF168F88), onBackground = foreground, onSurface = foreground,
        surfaceVariant = Color(0xFFE8EEF8), onSurfaceVariant = secondary
    )) {
        Surface(Modifier.fillMaxSize(), color = bg) {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(ambientTint.copy(alpha = 0.72f), bg, if (dark) Color(0xFF241B45).copy(alpha = 0.35f) else Color(0xFFECE2FF).copy(alpha = 0.55f))))) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    Header(
                        dark = dark, foreground = foreground, secondary = secondary,
                        onTheme = {
                            dark = !dark
                            context.getSharedPreferences("aurora_library", Context.MODE_PRIVATE).edit().putBoolean("theme_dark", dark).apply()
                        }, onScan = onScan
                    )
                    when (destination) {
                        Destination.HOME -> HomeScreen(
                            tracks, currentTrack, isPlaying, favorites, foreground, secondary,
                            surface, divider, accent, onPlay,
                            onFavorite = onFavorite,
                            onShowQueue = { showQueue = true }, onScan = onScan,
                            onOpenPlayer = { showFullPlayer = true },
                            onOpenAll = { selectedFilter = "All"; destination = Destination.LIBRARY },
                            onOpenFavorites = { selectedFilter = "Favorites"; destination = Destination.LIBRARY },
                            onOpenAlbums = { selectedFilter = "Albums"; destination = Destination.LIBRARY }
                        )
                        Destination.SEARCH -> SearchScreen(
                            tracks, query, { query = it }, foreground, secondary, surface,
                            onPlay, onPlayInList, favorites, onFavorite
                        )
                        Destination.LIBRARY -> LibraryScreen(
                            tracks, favorites, selectedFilter, { selectedFilter = it },
                            foreground, secondary, divider, onPlay, onFavorite, onPlayPlaylist, onPlayInList
                        )
                        Destination.PLAYLISTS -> PlaylistsScreen(tracks, foreground, secondary, surface, onPlayPlaylist, onPlayInList)
                        Destination.SETTINGS -> SettingsScreen(
                            dark, { value -> dark = value; context.getSharedPreferences("aurora_library", Context.MODE_PRIVATE).edit().putBoolean("theme_dark", value).apply() }, foreground, secondary, surface, divider, accent,
                            playbackSpeed, onSpeedChange, onSleepTimer, playCount,
                            spatialAudioStatus, visualizerBars, onVisualizer, onStopVisualizer,
                            fadeTransitionEnabled, onFadeTransitionChange,
                            eqBandLevels, eqBandLabels, eqMin, eqMax, onEqBandChange, eqEnabled, onEqEnabledChange,
                            if (lyricLines.isNotEmpty()) "Synchronized LRC lyrics loaded" else if (plainLyrics.isNotBlank()) "Text lyrics loaded" else "Choose a local lyrics file",
                            selectedMusicFolder, onChooseFolder, onClearFolder, onEqualizer, onLyrics, onBackup, onRestore
                        )
                    }
                }
                if (currentTrack != null) {
                    MiniPlayer(
                        track = currentTrack, playing = isPlaying, foreground = foreground,
                        secondary = secondary, surface = surface, accent = accent,
                        currentPositionState = currentPositionState, onToggle = onToggle, onNext = onNext,
                        onOpen = { showFullPlayer = true }
                    )
                }
                NavigationBar(
                    selected = destination, dark = dark, surface = surface,
                    accent = accent, onSelect = { destination = it }
                )
            }
            if (showQueue) {
                ModalBottomSheet(
                    onDismissRequest = { showQueue = false },
                    containerColor = surface,
                    contentColor = foreground
                ) {
                    Text("Up next", fontSize = 23.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 22.dp))
                    Text("${queueTracks.size} tracks in the playback queue", color = secondary,
                        modifier = Modifier.padding(start = 22.dp, top = 4.dp, bottom = 12.dp))
                    if (queueTracks.isEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.QueueMusic, null, tint = secondary, modifier = Modifier.size(34.dp))
                            Spacer(Modifier.height(10.dp))
                            Text("Your queue is empty", color = foreground, fontWeight = FontWeight.SemiBold)
                            Text("Play a song or playlist to add tracks here.", color = secondary, fontSize = 12.sp)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxHeight(0.7f)) {
                            itemsIndexed(queueTracks, key = { _, track -> track.id }) { index, track ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f)) {
                                        TrackRow(track, currentTrack?.id == track.id, foreground, secondary, divider,
                                            onClick = { onPlayQueueTrack(track) }, trailing = {})
                                    }
                                    IconButton(onClick = { if (index > 0) onMoveQueueItem(index, index - 1) }, enabled = index > 0) {
                                        Icon(Icons.Default.KeyboardArrowUp, "Move up")
                                    }
                                    IconButton(onClick = { if (index < queueTracks.lastIndex) onMoveQueueItem(index, index + 1) }, enabled = index < queueTracks.lastIndex) {
                                        Icon(Icons.Default.KeyboardArrowDown, "Move down")
                                    }
                                    IconButton(onClick = { onRemoveQueueItem(index) }) { Icon(Icons.Default.Close, "Remove from queue") }
                                }
                            }
                        }
                    }
                }
            }
            if (editingTrack != null) {
                AlertDialog(
                    onDismissRequest = { editingTrack = null },
                    title = { Text("Edit track details") },
                    text = {
                        Column {
                            OutlinedTextField(value = editTitle, onValueChange = { editTitle = it }, label = { Text("Title") }, singleLine = true)
                            OutlinedTextField(value = editArtist, onValueChange = { editArtist = it }, label = { Text("Artist") }, singleLine = true)
                            OutlinedTextField(value = editAlbum, onValueChange = { editAlbum = it }, label = { Text("Album") }, singleLine = true)
                            Text("These changes affect the display and backup only; original audio file tags are not changed.", color = secondary, fontSize = 10.sp)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            editingTrack?.let { onSaveMetadata(it.id, editTitle, editArtist, editAlbum) }
                            editingTrack = null
                        }) { Text("Save") }
                    },
                    dismissButton = { TextButton(onClick = { editingTrack = null }) { Text("Cancel") } }
                )
            }
            if (showFullPlayer && currentTrack != null) {
                FullPlayerScreen(
                    track = currentTrack, playing = isPlaying, positionState = currentPositionState,
                    queueSize = queueTracks.size, lyrics = lyricLines, plainLyrics = plainLyrics,
                    foreground = foreground, muted = secondary, surface = surface, background = bg, accent = accent,
                    shuffleEnabled = shuffleEnabled, repeatMode = repeatMode,
                    onBack = { showFullPlayer = false }, onToggle = onToggle,
                    onNext = onNext, onPrevious = onPrevious, onSeek = onSeek,
                    onShuffle = onShuffle, onRepeat = onRepeat, onQueue = { showFullPlayer = false; showQueue = true },
                    onEditMetadata = {
                        editingTrack = currentTrack
                        editTitle = currentTrack.title
                        editArtist = currentTrack.artist
                        editAlbum = currentTrack.album
                    }
                )
            }
            }
        }
    }
}

@Composable
private fun FullPlayerScreen(
    track: Track, playing: Boolean, positionState: State<Long>, queueSize: Int,
    lyrics: List<LyricLine>, plainLyrics: String,
    foreground: Color, muted: Color, surface: Color, background: Color, accent: Color,
    shuffleEnabled: Boolean, repeatMode: Int,
    onBack: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit,
    onSeek: (Long) -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit, onQueue: () -> Unit,
    onEditMetadata: () -> Unit
) {
    val position = positionState.value
    val activeLyric = lyrics.lastOrNull { it.timeMs <= position }
    var isSeeking by remember(track.id) { mutableStateOf(false) }
    var seekFraction by remember(track.id) { mutableFloatStateOf(if (track.duration > 0) position.toFloat() / track.duration else 0f) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(background).windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        val artworkHeight = (maxHeight * 0.38f).coerceIn(130.dp, 300.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.KeyboardArrowDown, "Close player", tint = foreground) }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text("NOW PLAYING", color = muted, fontSize = 10.sp, letterSpacing = 2.sp)
                if (playing) MusicMotionBars(accent, Modifier.height(16.dp).padding(start = 9.dp), barCount = 5)
            }
            IconButton(onClick = onEditMetadata) { Icon(Icons.Default.Edit, "Edit track details", tint = foreground) }
            IconButton(onClick = onQueue) { Icon(Icons.Default.QueueMusic, "Open queue", tint = foreground) }
        }
        Spacer(Modifier.height(18.dp))
        TrackArtwork(track, Modifier.fillMaxWidth().height(artworkHeight), RoundedCornerShape(24.dp))
        Spacer(Modifier.height(18.dp))
        Text(track.title, color = foreground, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(track.artist, color = muted, fontSize = 14.sp, maxLines = 1)
        Spacer(Modifier.height(14.dp))
        Slider(
            value = if (isSeeking) seekFraction.coerceIn(0f, 1f) else if (track.duration > 0) (position.toFloat() / track.duration).coerceIn(0f, 1f) else 0f,
            onValueChange = { isSeeking = true; seekFraction = it },
            onValueChangeFinished = {
                onSeek((seekFraction.coerceIn(0f, 1f) * track.duration).toLong())
                isSeeking = false
            },
            enabled = track.duration > 0
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(position), color = muted, fontSize = 11.sp)
            Text(formatDuration(track.duration), color = muted, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onShuffle) { Icon(Icons.Default.Shuffle, "Toggle shuffle", tint = if (shuffleEnabled) accent else muted) }
            IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, "Previous", tint = foreground, modifier = Modifier.size(34.dp)) }
            FilledIconButton(onClick = onToggle, modifier = Modifier.size(64.dp)) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", modifier = Modifier.size(34.dp))
            }
            IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, "Next", tint = foreground, modifier = Modifier.size(34.dp)) }
            IconButton(onClick = onRepeat) {
                Icon(if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    "Change repeat mode", tint = if (repeatMode == Player.REPEAT_MODE_OFF) muted else accent)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (lyrics.isNotEmpty()) {
            Text(activeLyric?.text ?: "Lyrics will appear here", color = accent, fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth())
        } else if (plainLyrics.isNotBlank()) {
            Text(plainLyrics, color = muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        } else {
            Text("No lyrics loaded • Add an LRC or text file in Settings", color = muted, fontSize = 11.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        Text("$queueSize tracks in queue", color = muted, fontSize = 10.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp))
        }
    }
}


@Composable
private fun MusicMotionBars(
    color: Color,
    modifier: Modifier = Modifier,
    barCount: Int = 5
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(barCount) { index ->
            val motion = rememberInfiniteTransition(label = "equalizer-bar-$index")
            val heightFactor by motion.animateFloat(
                initialValue = 0.18f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 380 + index * 95, delayMillis = index * 55),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "equalizer-height-$index"
            )
            Box(
                Modifier
                    .width(3.dp)
                    .height((5f + 17f * heightFactor).dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(color.copy(alpha = 0.72f + heightFactor * 0.28f))
            )
        }
    }
}

@Composable
private fun Header(
    dark: Boolean, foreground: Color, secondary: Color, onTheme: () -> Unit, onScan: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                .background(Brush.linearGradient(listOf(SyncBlue, SyncCyan))),
            contentAlignment = Alignment.Center
        ) { MusicMotionBars(Color.White, Modifier.height(24.dp)) }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text("Your music", color = foreground, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
            Text("MUSIC THAT MOVES WITH YOU", color = secondary, fontSize = 8.sp, letterSpacing = 1.25.sp)
        }
        IconButton(onClick = onScan, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Refresh, "Rescan music library", tint = secondary)
        }
        IconButton(onClick = onTheme, modifier = Modifier.size(48.dp)) {
            Icon(if (dark) Icons.Default.LightMode else Icons.Default.DarkMode, "Toggle appearance", tint = foreground)
        }
    }
}

@Composable
private fun HomeScreen(
    tracks: List<Track>, current: Track?, playing: Boolean, favorites: Set<Long>,
    fg: Color, muted: Color, surface: Color, divider: Color, accent: Color,
    onPlay: (Track) -> Unit, onFavorite: (Long) -> Unit,
    onShowQueue: () -> Unit, onScan: () -> Unit, onOpenPlayer: () -> Unit,
    onOpenAll: () -> Unit, onOpenFavorites: () -> Unit, onOpenAlbums: () -> Unit
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("YOUR MUSIC SPACE", color = muted, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                    Text("Made for listening.", color = fg, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
                    Text("Your library, always within reach.", color = muted, fontSize = 12.sp)
                }
                FilledTonalIconButton(onClick = onShowQueue, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.QueueMusic, "Open playback queue")
                }
            }
        }
        item {
            Surface(
                color = surface,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = 0.62f), SyncCyan.copy(alpha = 0.28f), Color.White.copy(alpha = 0.10f))), RoundedCornerShape(26.dp))
                    .clickable(onClick = if (current != null) onOpenPlayer else onOpenAll)
            ) {
                Box(Modifier.background(
                    Brush.linearGradient(listOf(accent.copy(alpha = 0.20f), SyncCyan.copy(alpha = 0.10f), surface))
                ).padding(18.dp)) {
                    if (current != null) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("LISTENING PREVIEW", color = accent, fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.weight(1f))
                                Surface(color = accent.copy(alpha = 0.14f), shape = CircleShape) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                    if (playing) MusicMotionBars(accent, Modifier.height(13.dp), barCount = 4)
                                    Text(if (playing) "NOW PLAYING" else "PAUSED", color = accent, fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 6.dp))
                                }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TrackArtwork(current, Modifier.size(104.dp), RoundedCornerShape(18.dp))
                                Column(Modifier.weight(1f).padding(start = 15.dp)) {
                                    Text(current.title, color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(4.dp))
                                    Text(current.artist, color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(Modifier.height(12.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.GraphicEq, null, tint = accent, modifier = Modifier.size(17.dp))
                                        Text("Open full player", color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(start = 6.dp))
                                    }
                                }
                            }
                        }
                    } else {
                        Column {
                            Text("LISTEN YOUR WAY", color = accent, fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            Text("A better place\nfor your music.", color = fg, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.ExtraBold)
                            Spacer(Modifier.height(8.dp))
                            Text("Play what you love. Keep it all on your device.", color = muted, fontSize = 12.sp)
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = onOpenAll, shape = RoundedCornerShape(14.dp)) {
                                    Icon(Icons.Default.LibraryMusic, null, modifier = Modifier.size(17.dp))
                                    Text(" Explore library", modifier = Modifier.padding(start = 5.dp))
                                }
                                OutlinedButton(onClick = onScan, shape = RoundedCornerShape(14.dp)) {
                                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(17.dp))
                                    Text(" Scan", modifier = Modifier.padding(start = 5.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickTile("All songs", Icons.Default.MusicNote, tracks.size.toString(), surface, fg, muted, Modifier.weight(1f), onOpenAll)
                QuickTile("Favorites", Icons.Default.Favorite, favorites.size.toString(), surface, fg, muted, Modifier.weight(1f), onOpenFavorites)
                QuickTile("Albums", Icons.Default.Album, "Browse", surface, fg, muted, Modifier.weight(1f), onOpenAlbums)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Recently added", color = fg, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("${tracks.size} tracks in your library", color = muted, fontSize = 11.sp)
                }
                TextButton(onClick = onOpenAll) { Text("SEE ALL", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
            }
        }
        if (tracks.isEmpty()) {
            item {
                Surface(color = surface, shape = RoundedCornerShape(22.dp)) {
                    Column(Modifier.fillMaxWidth().padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.LibraryMusic, null, tint = accent, modifier = Modifier.size(42.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("Your library is waiting", color = fg, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("Scan your device to find locally stored music.", color = muted, fontSize = 12.sp)
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onScan, shape = RoundedCornerShape(14.dp)) { Text("Scan music") }
                    }
                }
            }
        } else {
            items(tracks.take(12), key = { it.id }) { track ->
                TrackRow(track, current?.id == track.id, fg, muted, divider,
                    onClick = { onPlay(track) },
                    trailing = {
                        IconButton(onClick = { onFavorite(track.id) }) {
                            Icon(Icons.Default.Favorite, "Toggle favorite",
                                tint = if (track.id in favorites) Color(0xFFFF6482) else muted)
                        }
                    })
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, action: String, fg: Color, muted: Color, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(action, color = muted, fontSize = 9.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold,
            modifier = if (onAction != null) Modifier.clickable { onAction() }.sizeIn(minHeight = 48.dp).padding(8.dp) else Modifier)
    }
}

@Composable
private fun PlayerHero(
    track: Track, playing: Boolean, fg: Color, muted: Color, surface: Color, accent: Color,
    onClick: () -> Unit
) {
    Surface(color = surface, shape = RoundedCornerShape(23.dp), modifier = Modifier.fillMaxWidth().border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = 0.58f), SyncCyan.copy(alpha = 0.25f))), RoundedCornerShape(23.dp)).clickable(onClick = onClick)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            TrackArtwork(track, Modifier.fillMaxWidth().height(190.dp), RoundedCornerShape(16.dp))
            Spacer(Modifier.height(14.dp))
            Text(track.title, color = fg, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (playing) "PLAYING" else "PAUSED", color = accent, fontSize = 9.sp, letterSpacing = 1.7.sp)
                Spacer(Modifier.weight(1f))
                Text(formatDuration(track.duration), color = muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun QuickTile(
    title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, value: String,
    surface: Color, fg: Color, muted: Color, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    Surface(modifier.clickable(onClick = onClick), color = surface, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(12.dp)) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(19.dp))
            Spacer(Modifier.height(13.dp))
            Text(value, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(title, color = muted, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun TrackArtwork(track: Track, modifier: Modifier = Modifier, shape: RoundedCornerShape = RoundedCornerShape(10.dp)) {
    Box(modifier.clip(shape).background(Color(0xFF202020)), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = track.artworkUri,
            contentDescription = "Album artwork for ${track.album}",
            contentScale = ContentScale.Crop,
            error = painterResource(android.R.drawable.ic_media_play),
            modifier = Modifier.fillMaxSize()
        )
        if (track.artworkUri == null) {
            Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun SearchScreen(
    tracks: List<Track>, query: String, onQuery: (String) -> Unit,
    fg: Color, muted: Color, surface: Color, onPlay: (Track) -> Unit,
    onPlayInList: (List<Track>, Track) -> Unit,
    favorites: Set<Long>, onFavorite: (Long) -> Unit
) {
    val trackSnapshot = tracks
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Search", color = fg, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("Find a song in your offline library", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Songs, artists, albums…") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, "Clear") } },
            singleLine = true, shape = RoundedCornerShape(18.dp)
        )
        Spacer(Modifier.height(12.dp))
        var filtered by remember(trackSnapshot) { mutableStateOf(trackSnapshot) }
        LaunchedEffect(trackSnapshot, query) {
            val searchTerm = query.trim()
            if (searchTerm.isBlank()) {
                filtered = trackSnapshot
            } else {
                delay(120L)
                filtered = withContext(Dispatchers.Default) {
                    trackSnapshot.filter {
                        it.title.contains(searchTerm, true) ||
                            it.artist.contains(searchTerm, true) ||
                            it.album.contains(searchTerm, true)
                    }
                }
            }
        }
        if (filtered.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.SearchOff, null, tint = muted, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text(if (query.isBlank()) "No music found yet" else "No matching songs", color = fg, fontWeight = FontWeight.SemiBold)
                Text(if (query.isBlank()) "Scan your device to build your library." else "Try another song, artist or album name.", color = muted, fontSize = 12.sp)
            }
        } else {
            LazyColumn {
                items(filtered, key = { it.id }) { track ->
                    TrackRow(track, false, fg, muted, Color.Transparent, { onPlayInList(filtered, track) }, {
                        IconButton(onClick = { onFavorite(track.id) }) {
                            Icon(Icons.Default.Favorite, "Toggle favorite", tint = if (track.id in favorites) Color(0xFFFF6B86) else muted)
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    tracks: List<Track>, favorites: Set<Long>, filter: String, onFilter: (String) -> Unit,
    fg: Color, muted: Color, divider: Color, onPlay: (Track) -> Unit,
    onFavorite: (Long) -> Unit, onPlayGroup: (List<Track>) -> Unit,
    onPlayInList: (List<Track>, Track) -> Unit
) {
    val trackSnapshot = tracks
    val artistCounts = remember(trackSnapshot) { trackSnapshot.groupingBy { it.artist }.eachCount() }
    val folderCounts = remember(trackSnapshot) { trackSnapshot.groupingBy { it.folder }.eachCount() }
    val albumGroups = remember(trackSnapshot) { trackSnapshot.groupBy { "${it.album.lowercase()}|${it.artist.lowercase()}" } }
    val artistGroups = remember(trackSnapshot) { trackSnapshot.groupBy { it.artist.lowercase() } }
    val folderGroups = remember(trackSnapshot) { trackSnapshot.groupBy { it.folder.lowercase() } }
    var selectedGroup by remember(filter) { mutableStateOf<String?>(null) }
    val groupTracks = remember(trackSnapshot, filter, selectedGroup) {
        when (filter) {
            "Albums" -> selectedGroup?.let { albumGroups[it] }.orEmpty()
            "Artists" -> selectedGroup?.let { artistGroups[it.lowercase()] }.orEmpty()
            "Folders" -> selectedGroup?.let { folderGroups[it.lowercase()] }.orEmpty()
            else -> emptyList()
        }
    }
    val shown = remember(trackSnapshot, favorites, filter) {
        when (filter) {
            "Favorites" -> trackSnapshot.filter { it.id in favorites }
            "Albums" -> trackSnapshot.distinctBy { "${it.album.lowercase()}|${it.artist.lowercase()}" }
            "Artists" -> trackSnapshot.distinctBy { it.artist.lowercase() }
            "Folders" -> trackSnapshot.distinctBy { it.folder.lowercase() }
            else -> trackSnapshot
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Library", color = fg, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("Everything stored on this device", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(15.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Favorites", "Albums", "Artists", "Folders").forEach { option ->
                FilterChip(selected = filter == option, onClick = { selectedGroup = null; onFilter(option) }, label = { Text(option) })
            }
        }
        Spacer(Modifier.height(8.dp))
        if (selectedGroup != null && filter in listOf("Albums", "Artists", "Folders")) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { selectedGroup = null }) {
                    Icon(Icons.Default.ArrowBack, "Back to groups", tint = fg)
                }
                Column(Modifier.weight(1f)) {
                    val groupTitle = when (filter) {
                        "Albums" -> groupTracks.firstOrNull()?.album
                        "Artists" -> groupTracks.firstOrNull()?.artist
                        else -> groupTracks.firstOrNull()?.folder
                    } ?: selectedGroup.orEmpty()
                    val groupSubtitle = when (filter) {
                        "Albums" -> "${groupTracks.firstOrNull()?.artist.orEmpty()} • ${groupTracks.size} tracks"
                        else -> "${groupTracks.size} tracks"
                    }
                    Text(groupTitle, color = fg, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(groupSubtitle, color = muted, fontSize = 11.sp)
                }
                IconButton(onClick = { onPlayGroup(groupTracks) }, enabled = groupTracks.isNotEmpty()) {
                    Icon(Icons.Default.PlayArrow, "Play group", tint = fg)
                }
            }
            LazyColumn {
                items(groupTracks, key = { it.id }) { track ->
                    TrackRow(track, false, fg, muted, divider, { onPlayInList(groupTracks, track) }, {
                        IconButton(onClick = { onFavorite(track.id) }) {
                            Icon(Icons.Default.Favorite, "Toggle favorite", tint = if (track.id in favorites) Color(0xFFFF6B86) else muted)
                        }
                    })
                }
            }
        } else if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.LibraryMusic, null, tint = muted, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text(if (filter == "Favorites") "No favorites yet" else "Nothing in this view yet", color = fg, fontWeight = FontWeight.SemiBold)
                Text(if (filter == "Favorites") "Tap the heart on a song to save it here." else "Scan your device or choose another library filter.", color = muted, fontSize = 12.sp)
            }
        } else {
            LazyColumn {
                items(shown, key = { it.id }) { track ->
                    val title = when (filter) {
                        "Albums" -> track.album
                        "Artists" -> track.artist
                        "Folders" -> track.folder.substringAfterLast('/').ifBlank { track.folder }
                        else -> null
                    }
                    val subtitle = when (filter) {
                        "Albums" -> "${albumGroups["${track.album.lowercase()}|${track.artist.lowercase()}"]?.size ?: 0} tracks • ${track.artist}"
                        "Artists" -> "${artistCounts[track.artist] ?: 0} tracks"
                        "Folders" -> "${track.folder} • ${folderCounts[track.folder] ?: 0} tracks"
                        else -> null
                    }
                    val groupedTracks = when (filter) {
                        "Albums" -> albumGroups["${track.album.lowercase()}|${track.artist.lowercase()}"].orEmpty()
                        "Artists" -> artistGroups[track.artist.lowercase()].orEmpty()
                        "Folders" -> folderGroups[track.folder.lowercase()].orEmpty()
                        else -> emptyList()
                    }
                    val isGroup = filter in listOf("Albums", "Artists", "Folders")
                    TrackRow(track, false, fg, muted, divider,
                        onClick = { if (isGroup) selectedGroup = when (filter) {
                            "Albums" -> "${track.album.lowercase()}|${track.artist.lowercase()}"
                            "Artists" -> track.artist
                            else -> track.folder
                        } else onPlayInList(shown, track) },
                        trailing = {
                            if (isGroup) {
                                IconButton(onClick = { onPlayGroup(groupedTracks) }, enabled = groupedTracks.isNotEmpty()) {
                                    Icon(Icons.Default.PlayArrow, "Play group", tint = fg)
                                }
                            } else {
                                IconButton(onClick = { onFavorite(track.id) }) {
                                    Icon(Icons.Default.Favorite, "Toggle favorite", tint = if (track.id in favorites) Color(0xFFFF6B86) else muted)
                                }
                            }
                        },
                        displayTitle = title, displaySubtitle = subtitle
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistsScreen(
    tracks: List<Track>, fg: Color, muted: Color, surface: Color,
    onPlayPlaylist: (List<Track>) -> Unit,
    onPlayInList: (List<Track>, Track) -> Unit
) {
    val context = LocalContext.current
    var playlists by remember { mutableStateOf(readPlaylists(context)) }
    var expandedPlaylists by remember { mutableStateOf(setOf<String>()) }
    var showCreate by remember { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<MusicPlaylist?>(null) }
    var playlistName by remember { mutableStateOf("") }
    var playlistError by remember { mutableStateOf<String?>(null) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    val trackMap = remember(tracks) { tracks.associateBy { it.id } }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Playlists", color = fg, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("Your collections, saved on this device", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(18.dp))
        Surface(color = surface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().clickable {
            editingPlaylist = null
            playlistName = ""
            playlistError = null
            selectedIds = emptySet()
            showCreate = true
        }) {
            Row(Modifier.padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Add, null, tint = fg, modifier = Modifier.size(26.dp))
                Column(Modifier.padding(start = 13.dp)) {
                    Text("Create playlist", color = fg, fontWeight = FontWeight.SemiBold)
                    Text("Choose songs from your library", color = muted, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (playlists.isEmpty()) {
            Text("No playlists yet. Create one and add your favourite tracks.", color = muted, fontSize = 13.sp)
        } else {
            LazyColumn {
                playlists.forEach { playlist ->
                    val songs = playlist.trackIds.mapNotNull(trackMap::get)
                    item(key = "playlist:${playlist.name}") {
                        Surface(
                            color = surface,
                            shape = RoundedCornerShape(15.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    expandedPlaylists = if (playlist.name in expandedPlaylists) {
                                        expandedPlaylists - playlist.name
                                    } else {
                                        expandedPlaylists + playlist.name
                                    }
                                }.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.QueueMusic, null, tint = fg, modifier = Modifier.size(25.dp))
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(playlist.name, color = fg, fontWeight = FontWeight.SemiBold)
                                    Text("${songs.size} songs", color = muted, fontSize = 11.sp)
                                }
                                IconButton(onClick = {
                                    editingPlaylist = playlist
                                    playlistName = playlist.name
                                    playlistError = null
                                    selectedIds = playlist.trackIds.toSet()
                                    showCreate = true
                                }) { Icon(Icons.Default.Edit, "Edit playlist", tint = muted) }
                                IconButton(onClick = { onPlayPlaylist(songs) }, enabled = songs.isNotEmpty()) {
                                    Icon(Icons.Default.PlayArrow, "Play playlist", tint = fg)
                                }
                                IconButton(onClick = {
                                    playlists = playlists.filterNot { it.name == playlist.name }
                                    expandedPlaylists = expandedPlaylists - playlist.name
                                    savePlaylists(context, playlists)
                                }) { Icon(Icons.Default.DeleteOutline, "Delete playlist", tint = muted) }
                                Icon(
                                    if (playlist.name in expandedPlaylists) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    if (playlist.name in expandedPlaylists) "Collapse playlist" else "Expand playlist",
                                    tint = muted
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                        }
                    }
                    if (playlist.name in expandedPlaylists) {
                        items(songs, key = { track -> "track:${playlist.name}:${track.id}" }) { track ->
                            Box(Modifier.padding(start = 12.dp, end = 4.dp)) {
                                TrackRow(track, false, fg, muted, Color.Transparent, { onPlayInList(songs, track) }, {
                                    IconButton(onClick = {
                                        playlists = playlists.map { item ->
                                            if (item.name == playlist.name) item.copy(trackIds = item.trackIds - track.id) else item
                                        }
                                        savePlaylists(context, playlists)
                                    }) { Icon(Icons.Default.RemoveCircleOutline, "Remove from playlist", tint = muted) }
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text(if (editingPlaylist == null) "New playlist" else "Edit playlist") },
            text = {
                Column {
                    OutlinedTextField(value = playlistName, onValueChange = { playlistName = it; playlistError = null },
                        label = { Text("Playlist name") }, singleLine = true)
                    playlistError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    Spacer(Modifier.height(10.dp))
                    Text("Select songs", fontWeight = FontWeight.SemiBold)
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        items(tracks, key = { it.id }) { track ->
                            Row(Modifier.fillMaxWidth().clickable {
                                selectedIds = if (track.id in selectedIds) selectedIds - track.id else selectedIds + track.id
                            }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = track.id in selectedIds, onCheckedChange = { checked ->
                                    selectedIds = if (checked) selectedIds + track.id else selectedIds - track.id
                                })
                                Column(Modifier.weight(1f)) {
                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(track.artist, color = muted, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = playlistName.trim()
                    if (name.isNotEmpty()) {
                        val originalName = editingPlaylist?.name
                        val withoutOriginal = if (originalName != null) playlists.filterNot { it.name == originalName } else playlists
                        if (withoutOriginal.none { it.name.equals(name, true) }) {
                            playlists = withoutOriginal + MusicPlaylist(name, selectedIds.toList())
                            savePlaylists(context, playlists)
                            expandedPlaylists = expandedPlaylists + name
                            editingPlaylist = null
                            playlistError = null
                            showCreate = false
                        } else {
                            playlistError = "A playlist with this name already exists."
                        }
                    }
                }, enabled = playlistName.isNotBlank()) { Text(if (editingPlaylist == null) "Create" else "Save") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } }
        )
    }
}

private fun readPlaylists(context: Context): List<MusicPlaylist> {
    val raw = context.getSharedPreferences("aurora_library", Context.MODE_PRIVATE).getString("playlists", "[]") ?: "[]"
    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val ids = item.optJSONArray("tracks") ?: JSONArray()
            MusicPlaylist(item.optString("name"), (0 until ids.length()).map { ids.optLong(it) })
        }
    } catch (_: Exception) { emptyList() }
}

private fun savePlaylists(context: Context, playlists: List<MusicPlaylist>) {
    val array = JSONArray()
    playlists.forEach { playlist ->
        val ids = JSONArray()
        playlist.trackIds.forEach { ids.put(it) }
        array.put(JSONObject().put("name", playlist.name).put("tracks", ids))
    }
    context.getSharedPreferences("aurora_library", Context.MODE_PRIVATE).edit()
        .putString("playlists", array.toString()).apply()
}

@Composable
private fun SettingsScreen(
    dark: Boolean, onDark: (Boolean) -> Unit, fg: Color, muted: Color,
    surface: Color, divider: Color, accent: Color,
    playbackSpeed: Float, onSpeedChange: (Float) -> Unit, onSleepTimer: (Long) -> Unit,
    playCount: Int, spatialAudioStatus: String,
    visualizerBars: List<Float>, onVisualizer: () -> Unit, onStopVisualizer: () -> Unit,
    fadeTransitionEnabled: Boolean, onFadeTransitionChange: (Boolean) -> Unit,
    eqBandLevels: List<Int>, eqBandLabels: List<String>, eqMin: Int, eqMax: Int,
    onEqBandChange: (Int, Int) -> Unit, eqEnabled: Boolean, onEqEnabledChange: (Boolean) -> Unit,
    lyricsStatus: String,
    selectedMusicFolder: String?, onChooseFolder: () -> Unit, onClearFolder: () -> Unit,
    onEqualizer: () -> Unit, onLyrics: () -> Unit, onBackup: () -> Unit, onRestore: () -> Unit
 ) {
    val context = LocalContext.current
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }
    var showVisualizerDialog by remember { mutableStateOf(false) }
    var showEqualizerDialog by remember { mutableStateOf(false) }
    var showStatsDialog by remember { mutableStateOf(false) }
    var showAudioInfo by remember { mutableStateOf(false) }
    LaunchedEffect(visualizerBars) { if (visualizerBars.any { it > 0f }) showVisualizerDialog = true }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        item {
            Text("Settings", color = fg, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("Personalise your listening experience", color = muted, fontSize = 12.sp)
            Spacer(Modifier.height(18.dp))
            SettingsGroup("APPEARANCE", surface, fg, muted) {
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DarkMode, null, tint = accent)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Dark appearance", color = fg, fontWeight = FontWeight.Medium)
                        Text("Switch between dark and light interface", color = muted, fontSize = 11.sp)
                    }
                    Switch(checked = dark, onCheckedChange = onDark)
                }
                SettingLine(Icons.Default.AutoAwesome, "Live visualizer", "Real-time waveform from the playing track • Tap to open", fg, muted) { showVisualizerDialog = true; onVisualizer() }
            }
            Spacer(Modifier.height(14.dp))
            SettingsGroup("PLAYBACK", surface, fg, muted) {
                SettingLine(Icons.Default.GraphicEq, "Equalizer", "Adjust playback frequency bands", fg, muted) { showEqualizerDialog = true; onEqualizer() }
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Sync, null, tint = accent)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Crossfade", color = fg, fontWeight = FontWeight.Medium)
                        Text("2-second overlapping transition • disabled in shuffle/repeat-one", color = muted, fontSize = 11.sp)
                    }
                    Switch(checked = fadeTransitionEnabled, onCheckedChange = onFadeTransitionChange)
                }
                SettingLine(Icons.Default.SpatialAudio, "Spatial audio", spatialAudioStatus, fg, muted) {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)
                    if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
                    else android.widget.Toast.makeText(context, "Android sound settings are unavailable", android.widget.Toast.LENGTH_SHORT).show()
                }
                SettingLine(Icons.Default.SpatialAudio, "Dolby Atmos & head tracking", "Atmos and head tracking are managed by Android and supported device audio systems.", fg, muted) {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)
                    if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
                    else android.widget.Toast.makeText(context, "Device audio settings are unavailable", android.widget.Toast.LENGTH_SHORT).show()
                }
                SettingLine(Icons.Default.HighQuality, "Lossless & Hi-Res audio", "Playback depends on source format and Android device decoders; no upsampling", fg, muted) { showAudioInfo = true }
                SettingLine(Icons.Default.Speed, "Playback speed", "${playbackSpeed}× • Tap to change", fg, muted) { showSpeedDialog = true }
                SettingLine(Icons.Default.Bedtime, "Sleep timer", "Stop playback automatically • Tap to set", fg, muted) { showTimerDialog = true }
            }
            Spacer(Modifier.height(14.dp))
            SettingsGroup("LIBRARY & PRIVACY", surface, fg, muted) {
                SettingLine(Icons.Default.Folder, "Music folders", musicFolderLabel(selectedMusicFolder), fg, muted, onChooseFolder)
                if (selectedMusicFolder != null) {
                    SettingLine(Icons.Default.FolderOff, "Use all folders", "Remove the selected folder filter", fg, muted, onClearFolder)
                }
                SettingLine(Icons.Default.Lyrics, "Lyrics", lyricsStatus, fg, muted, onLyrics)
                SettingLine(Icons.Default.BarChart, "Listening statistics", "$playCount play actions recorded on this device", fg, muted) { showStatsDialog = true }
                SettingLine(Icons.Default.Backup, "Export backup", "Save favorites, playlists and settings", fg, muted, onBackup)
                SettingLine(Icons.Default.Restore, "Restore backup", "Import a previously exported backup", fg, muted, onRestore)
            }
            Spacer(Modifier.height(18.dp))
            Text("MUSIC PLAYER  •  VERSION 0.3.0", color = muted, fontSize = 9.sp,
                letterSpacing = 1.5.sp, modifier = Modifier.padding(bottom = 22.dp))
        }
    }
    if (showAudioInfo) {
        AlertDialog(
            onDismissRequest = { showAudioInfo = false },
            title = { Text("Lossless and Hi-Res playback") },
            text = { Text("The player uses supported local audio formats using the Android device's available decoders. Actual sample rate, bit depth and output quality depend on the source file, Android audio path and connected hardware. The app does not upsample or claim bit-perfect output.", color = muted, fontSize = 12.sp) },
            confirmButton = { TextButton(onClick = { showAudioInfo = false }) { Text("Got it") } }
        )
    }
    if (showStatsDialog) {
        AlertDialog(
            onDismissRequest = { showStatsDialog = false },
            title = { Text("Listening statistics") },
            text = {
                Column {
                    Text("$playCount play actions", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("This counter records track and playlist play actions on this device. It does not estimate listening time or stream counts.", color = muted, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { showStatsDialog = false }) { Text("Close") } }
        )
    }
    if (showEqualizerDialog) {
        AlertDialog(
            onDismissRequest = { showEqualizerDialog = false },
            title = { Text("Equalizer") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Equalizer enabled", color = fg, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Switch(checked = eqEnabled, onCheckedChange = onEqEnabledChange)
                    }
                    if (eqBandLevels.isEmpty()) {
                        Text("Start playback to initialize the device equalizer.", color = muted, fontSize = 12.sp)
                    } else {
                        eqBandLevels.forEachIndexed { index, level ->
                            Text(eqBandLabels.getOrElse(index) { "Band ${index + 1}" }, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Slider(value = level.toFloat(), valueRange = eqMin.toFloat()..eqMax.toFloat(),
                                enabled = eqEnabled,
                                onValueChange = { onEqBandChange(index, it.toInt()) })
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showEqualizerDialog = false }) { Text("Done") } }
        )
    }
    if (showVisualizerDialog) {
        AlertDialog(
            onDismissRequest = { showVisualizerDialog = false; onStopVisualizer() },
            title = { Text("Live visualizer") },
            text = {
                if (visualizerBars.none { it > 0.05f }) {
                    Text("Start playback and allow audio capture to see the live spectrum.", color = muted, fontSize = 12.sp)
                } else {
                    Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                        visualizerBars.forEach { level ->
                            Box(Modifier.weight(1f).height((8f + level * 108f).dp).clip(RoundedCornerShape(4.dp)).background(accent))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showVisualizerDialog = false; onStopVisualizer() }) { Text("Close") } }
        )
    }
    if (showSpeedDialog) {
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            title = { Text("Playback speed") },
            text = {
                Column {
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { speed ->
                        Row(Modifier.fillMaxWidth().clickable {
                            onSpeedChange(speed)
                            showSpeedDialog = false
                        }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${speed}×", modifier = Modifier.weight(1f))
                            if (playbackSpeed == speed) Icon(Icons.Default.Check, null)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSpeedDialog = false }) { Text("Close") } }
        )
    }
    if (showTimerDialog) {
        AlertDialog(
            onDismissRequest = { showTimerDialog = false },
            title = { Text("Sleep timer") },
            text = {
                Column {
                    listOf(0L, 5L, 10L, 15L, 30L, 45L, 60L).forEach { minutes ->
                        TextButton(onClick = {
                            onSleepTimer(minutes)
                            showTimerDialog = false
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (minutes == 0L) "Cancel timer" else "$minutes minutes")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTimerDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun SettingsGroup(
    title: String, surface: Color, fg: Color, muted: Color, content: @Composable ColumnScope.() -> Unit
) {
    Text(title, color = muted, fontSize = 9.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Surface(color = surface, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 5.dp), content = content)
    }
}

@Composable
private fun SettingLine(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String,
    fg: Color, muted: Color, onClick: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 64.dp)
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                .background(SyncBlue.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = SyncBlue, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f).padding(start = 13.dp, end = 8.dp)) {
            Text(title, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = muted, fontSize = 10.sp, lineHeight = 14.sp)
        }
        if (onClick != null) Icon(Icons.Default.ChevronRight, null, tint = muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TrackRow(
    track: Track, selected: Boolean, fg: Color, muted: Color, divider: Color,
    onClick: () -> Unit, trailing: @Composable () -> Unit,
    displayTitle: String? = null, displaySubtitle: String? = null
) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TrackArtwork(track, Modifier.size(52.dp), RoundedCornerShape(9.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
                Text(displayTitle ?: track.title, color = if (selected) SyncBlue else fg,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(displaySubtitle ?: track.artist, color = muted, fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(formatDuration(track.duration), color = muted, fontSize = 10.sp)
            trailing()
        }
        if (divider != Color.Transparent) HorizontalDivider(color = divider, thickness = 0.6.dp)
    }
}

@Composable
private fun MiniPlayer(
    track: Track, playing: Boolean, foreground: Color, secondary: Color,
    surface: Color, accent: Color, currentPositionState: State<Long>,
    onToggle: () -> Unit, onNext: () -> Unit, onOpen: () -> Unit
 ) {
    val currentPosition = currentPositionState.value
    Surface(color = surface, shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp), modifier = Modifier.fillMaxWidth().border(1.dp, Brush.horizontalGradient(listOf(accent.copy(alpha = 0.65f), SyncCyan.copy(alpha = 0.35f))), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).clickable(onClick = onOpen)) {
        Column {
            LinearProgressIndicator(
                progress = { if (track.duration > 0) (currentPosition.toFloat() / track.duration).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth().height(2.dp),
                color = accent, trackColor = surface
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 15.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackArtwork(track, Modifier.size(42.dp), RoundedCornerShape(7.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(track.title, color = foreground, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = secondary, fontSize = 10.sp, maxLines = 1)
                }
                IconButton(onClick = onToggle) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = foreground)
                }
                IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, "Next track", tint = foreground) }
            }
        }
    }
}

@Composable
private fun NavigationBar(
    selected: Destination, dark: Boolean, surface: Color, accent: Color, onSelect: (Destination) -> Unit
) {
    val items = listOf(
        Destination.HOME to Icons.Default.PlayCircle,
        Destination.SEARCH to Icons.Default.Search,
        Destination.LIBRARY to Icons.Default.LibraryMusic,
        Destination.PLAYLISTS to Icons.Default.QueueMusic,
        Destination.SETTINGS to Icons.Default.Settings
    )
    NavigationBar(containerColor = surface, tonalElevation = 0.dp) {
        items.forEach { (destination, icon) ->
            NavigationBarItem(
                selected = selected == destination,
                onClick = { onSelect(destination) },
                icon = { Icon(icon, contentDescription = destination.label) },
                label = { Text(destination.label, fontSize = 9.sp) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = accent,
                    selectedTextColor = accent,
                    unselectedIconColor = if (dark) Color(0xFF818B9A) else Color(0xFF7B8492),
                    unselectedTextColor = if (dark) Color(0xFF818B9A) else Color(0xFF7B8492),
                    indicatorColor = accent.copy(alpha = 0.12f)
                )
            )
        }
    }
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
