package com.ashmeet07.auroramusic

import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@UnstableApi
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var primaryPlayer: ExoPlayer? = null
    private var transitionPlayer: ExoPlayer? = null
    private var audioAttributes: AudioAttributes? = null
    private var audioSessionId: Int = 0
    private var audioEqualizer: Equalizer? = null
    private var lastEqualizerLevels: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private var crossfadeEnabled = false
    private var pauseAtEndEnabled = false
    private var preparedNextIndex = C.INDEX_UNSET
    private var preparedNextUri: android.net.Uri? = null
    private var crossfadeNextIndex = C.INDEX_UNSET
    private var crossfadeStartedAt = 0L
    private var crossfadeDurationMs = 2_000L
    private var crossfadeActive = false
    private var handoffActive = false
    private var handoffRunnable: Runnable? = null

    private val preferences by lazy { getSharedPreferences("aurora_library", MODE_PRIVATE) }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "eq_enabled" || key == "eq_levels") {
            handler.post { applyEqualizerPreferences() }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateCrossfade()
            val active = (crossfadeEnabled && primaryPlayer?.isPlaying == true) || crossfadeActive
            handler.postDelayed(this, if (active) 50L else 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(AudioManager::class.java)
        audioSessionId = manager.generateAudioSessionId()
        if (audioSessionId != AudioManager.ERROR) {
            getSharedPreferences("aurora_library", MODE_PRIVATE).edit()
                .putInt("audio_session_id", audioSessionId).apply()
        }

        audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(audioAttributes!!, true)
            setHandleAudioBecomingNoisy(true)
            if (audioSessionId != AudioManager.ERROR) setAudioSessionId(audioSessionId)
        }
        primaryPlayer = player
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        crossfadeEnabled = preferences.getBoolean("fade_transition", false)
        initializeEqualizer()
        mediaSession = MediaSession.Builder(this, player).build()

        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (!handoffActive) {
                    if (crossfadeActive) cancelCrossfade()
                    prepareNextItem()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (handoffActive) {
                    val expectedUri = transitionPlayer?.currentMediaItem?.localConfiguration?.uri
                    val incomingUri = mediaItem?.localConfiguration?.uri
                    if (incomingUri != expectedUri) cancelCrossfade()
                } else {
                    if (crossfadeActive) cancelCrossfade()
                    prepareNextItem()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    if (crossfadeActive && transitionPlayer?.isPlaying == true) {
                        finishCrossfadeHandoff()
                    } else {
                        val nextIndex = player.nextMediaItemIndex
                        if (nextIndex != C.INDEX_UNSET) {
                            player.setPauseAtEndOfMediaItems(false)
                            pauseAtEndEnabled = false
                            player.seekToNextMediaItem()
                            player.play()
                        }
                    }
                } else if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    if (crossfadeActive) cancelCrossfade()
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                runCatching { transitionPlayer?.setPlaybackParameters(playbackParameters) }
                if (crossfadeActive) {
                    crossfadeDurationMs = (2_000f / playbackParameters.speed.coerceAtLeast(0.1f))
                        .toLong().coerceAtLeast(250L)
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                cancelCrossfade()
            }
        })

        handler.post(ticker)
    }

    private fun initializeEqualizer() {
        if (audioSessionId == AudioManager.ERROR) return
        runCatching {
            val effect = Equalizer(0, audioSessionId)
            audioEqualizer = effect
            val count = effect.numberOfBands.toInt()
            val range = effect.bandLevelRange
            val labels = (0 until count).map { band ->
                val hz = effect.getCenterFreq(band.toShort()) / 1000
                if (hz >= 1000) "${hz / 1000f} kHz" else "${hz} Hz"
            }
            val defaults = (0 until count).map { band -> effect.getBandLevel(band.toShort()).toInt() }
            val stored = preferences.getString("eq_levels", null)
                ?.split(",")?.mapNotNull { it.toIntOrNull() }
            val levels = (0 until count).map { band -> stored?.getOrNull(band) ?: defaults[band] }
            val levelsString = levels.joinToString(",")
            lastEqualizerLevels = levelsString
            preferences.edit()
                .putInt("eq_band_count", count)
                .putInt("eq_min", range[0].toInt())
                .putInt("eq_max", range[1].toInt())
                .putString("eq_band_labels", labels.joinToString("|"))
                .putString("eq_levels", levelsString)
                .apply()
            effect.enabled = preferences.getBoolean("eq_enabled", false)
            applyEqualizerLevels(levels)
        }.onFailure {
            runCatching { audioEqualizer?.release() }
            audioEqualizer = null
            preferences.edit().putInt("eq_band_count", 0).apply()
        }
    }

    private fun applyEqualizerPreferences() {
        val effect = audioEqualizer ?: return
        runCatching {
            effect.enabled = preferences.getBoolean("eq_enabled", false)
            val raw = preferences.getString("eq_levels", "") ?: ""
            if (raw != lastEqualizerLevels) {
                val levels = raw.split(",").mapNotNull { it.toIntOrNull() }
                applyEqualizerLevels(levels)
                lastEqualizerLevels = raw
            }
        }
    }

    private fun applyEqualizerLevels(levels: List<Int>) {
        val effect = audioEqualizer ?: return
        val count = effect.numberOfBands.toInt()
        val range = effect.bandLevelRange
        levels.take(count).forEachIndexed { index, level ->
            effect.setBandLevel(index.toShort(), level.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
        }
    }

    private fun updateCrossfade() {
        val player = primaryPlayer ?: return
        val preferences = getSharedPreferences("aurora_library", MODE_PRIVATE)
        val sleepDeadline = preferences.getLong("sleep_timer_deadline", 0L)
        if (sleepDeadline > 0L && System.currentTimeMillis() >= sleepDeadline) {
            preferences.edit().putLong("sleep_timer_deadline", 0L).apply()
            player.pause()
            transitionPlayer?.pause()
            cancelCrossfade()
            return
        }
        val enabled = preferences.getBoolean("fade_transition", false)
        if (enabled != crossfadeEnabled) {
            crossfadeEnabled = enabled
            if (!enabled && crossfadeActive) cancelCrossfade()
        }

        val nextIndex = player.nextMediaItemIndex
        val canCrossfade = crossfadeEnabled &&
            !player.shuffleModeEnabled &&
            player.repeatMode != Player.REPEAT_MODE_ONE &&
            nextIndex != C.INDEX_UNSET &&
            nextIndex != player.currentMediaItemIndex

        if (pauseAtEndEnabled != canCrossfade) {
            player.setPauseAtEndOfMediaItems(canCrossfade)
            pauseAtEndEnabled = canCrossfade
        }

        if (!canCrossfade) {
            if (crossfadeActive) cancelCrossfade()
            else if (preparedNextIndex != C.INDEX_UNSET) clearTransitionPlayer()
            return
        }
        if (!player.isPlaying || handoffActive) return

        if (!crossfadeActive) {
            prepareNextItem()
            val remaining = player.duration - player.currentPosition
            val next = transitionPlayer
            if (remaining in 1_800L..2_000L &&
                preparedNextIndex == nextIndex &&
                next?.playbackState == Player.STATE_READY
            ) {
                beginCrossfade(nextIndex)
            }
        }

        if (crossfadeActive) {
            val fraction = ((SystemClock.elapsedRealtime() - crossfadeStartedAt) /
                crossfadeDurationMs.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
            val angle = fraction * (PI / 2.0)
            player.volume = cos(angle).toFloat()
            transitionPlayer?.volume = sin(angle).toFloat()
        }
    }

    private fun prepareNextItem() {
        val player = primaryPlayer ?: return
        if (!crossfadeEnabled || player.shuffleModeEnabled || player.repeatMode == Player.REPEAT_MODE_ONE) return
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex == player.currentMediaItemIndex) {
            clearTransitionPlayer()
            return
        }
        val item = player.getMediaItemAt(nextIndex)
        val uri = item.localConfiguration?.uri
        if (preparedNextIndex == nextIndex && preparedNextUri == uri &&
            transitionPlayer?.playbackState != Player.STATE_IDLE
        ) return

        val secondary = transitionPlayer ?: ExoPlayer.Builder(this).build().also { created ->
            audioAttributes?.let { created.setAudioAttributes(it, false) }
            created.setHandleAudioBecomingNoisy(false)
            if (audioSessionId != AudioManager.ERROR) created.setAudioSessionId(audioSessionId)
            runCatching { created.setPlaybackParameters(primaryPlayer?.playbackParameters ?: androidx.media3.common.PlaybackParameters.DEFAULT) }
            created.volume = 0f
            transitionPlayer = created
        }

        runCatching {
            secondary.stop()
            secondary.clearMediaItems()
            secondary.volume = 0f
            secondary.setMediaItem(item)
            secondary.prepare()
            preparedNextIndex = nextIndex
            preparedNextUri = uri
        }.onFailure {
            clearTransitionPlayer()
        }
    }

    private fun beginCrossfade(nextIndex: Int) {
        val secondary = transitionPlayer ?: return
        runCatching {
            secondary.seekTo(0L)
            secondary.volume = 0f
            secondary.play()
            crossfadeNextIndex = nextIndex
            val speed = primaryPlayer?.playbackParameters?.speed ?: 1f
            crossfadeDurationMs = (2_000f / speed.coerceAtLeast(0.1f)).toLong().coerceAtLeast(250L)
            crossfadeStartedAt = SystemClock.elapsedRealtime()
            crossfadeActive = true
        }.onFailure {
            cancelCrossfade()
        }
    }

    private fun finishCrossfadeHandoff() {
        val player = primaryPlayer ?: return
        val secondary = transitionPlayer ?: return
        val nextIndex = crossfadeNextIndex
        if (nextIndex !in 0 until player.mediaItemCount) {
            cancelCrossfade()
            return
        }

        val playlist = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        val nextPosition = secondary.currentPosition.coerceAtLeast(0L)
        handoffActive = true
        runCatching {
            player.setMediaItems(playlist, nextIndex, nextPosition)
            player.prepare()
            player.volume = 0f
            player.play()
            val startHandoff = {
                val startedAt = SystemClock.elapsedRealtime()
                val handoff = object : Runnable {
                    override fun run() {
                        val fraction = ((SystemClock.elapsedRealtime() - startedAt) / 250f).coerceIn(0f, 1f)
                        player.volume = fraction
                        secondary.volume = 1f - fraction
                        if (fraction < 1f) {
                            handler.postDelayed(this, 20L)
                        } else {
                            secondary.pause()
                            secondary.clearMediaItems()
                            secondary.volume = 0f
                            crossfadeActive = false
                            handoffActive = false
                            preparedNextIndex = C.INDEX_UNSET
                            preparedNextUri = null
                            crossfadeNextIndex = C.INDEX_UNSET
                            handoffRunnable = null
                            player.volume = 1f
                            prepareNextItem()
                        }
                    }
                }
                if (handoffActive) {
                    handoffRunnable?.let(handler::removeCallbacks)
                    handoffRunnable = handoff
                    handler.post(handoff)
                }
            }
            if (player.playbackState == Player.STATE_READY) {
                startHandoff()
            } else {
                val readyListener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            player.removeListener(this)
                            startHandoff()
                        }
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        player.removeListener(this)
                        handoffActive = false
                        cancelCrossfade()
                        player.setPauseAtEndOfMediaItems(false)
                        // The primary timeline already points at nextIndex; retry that item
                        // rather than advancing again and accidentally skipping a track.
                        player.seekTo(nextIndex, 0L)
                        player.prepare()
                        player.play()
                    }
                }
                player.addListener(readyListener)
            }
        }.onFailure {
            handoffActive = false
            cancelCrossfade()
        }
    }

    private fun cancelCrossfade() {
        val player = primaryPlayer
        handoffRunnable?.let(handler::removeCallbacks)
        handoffRunnable = null
        runCatching {
            transitionPlayer?.pause()
            transitionPlayer?.clearMediaItems()
            transitionPlayer?.volume = 0f
            player?.volume = 1f
        }
        crossfadeActive = false
        handoffActive = false
        preparedNextIndex = C.INDEX_UNSET
        preparedNextUri = null
        crossfadeNextIndex = C.INDEX_UNSET
    }

    private fun clearTransitionPlayer() {
        runCatching {
            transitionPlayer?.stop()
            transitionPlayer?.clearMediaItems()
            transitionPlayer?.volume = 0f
        }
        preparedNextIndex = C.INDEX_UNSET
        preparedNextUri = null
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        cancelCrossfade()
        audioEqualizer?.release()
        audioEqualizer = null
        transitionPlayer?.release()
        transitionPlayer = null
        mediaSession?.release()
        mediaSession = null
        primaryPlayer?.release()
        primaryPlayer = null
        super.onDestroy()
    }
}
