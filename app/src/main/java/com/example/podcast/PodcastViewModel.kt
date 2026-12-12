package com.example.podcast

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.data.local.UserPreferencesRepository
import com.example.util.SacredCalendar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class PodcastSleepTimerOption(val label: String, val durationSeconds: Int?) {
    OFF("Off", null),
    TEN_MINUTES("10m", 10 * 60),
    FIFTEEN_MINUTES("15m", 15 * 60),
    END_OF_EPISODE("End of Ep", null)
}

data class PodcastUiState(
    val isLoadingCatalog: Boolean = true,
    val manifestInfo: ManifestInfo? = null,
    val monthlyPlaylists: List<MonthlyAudioPlaylist> = emptyList(),
    val selectedMonthNumber: Int = SacredCalendar.today().monthNumber,
    val todayDayOfYear: Int = SacredCalendar.today().dayOfYear365,
    val selectedTrack: PlayablePodcastTrack? = null,
    val isFullPlayerExpanded: Boolean = false,
    val dialogueTurns: List<PodcastDialogueTurn> = emptyList(),
    val activeTurnIndex: Int = 0,
    val playbackStatus: PodcastPlaybackStatus = PodcastPlaybackStatus.IDLE,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val activePresenter: PodcastHost = PodcastHost.forDayOfYear(SacredCalendar.today().dayOfYear365),
    val cachedTurnIndices: Set<Int> = emptySet(),
    val isPreparingTrack: Boolean = false,
    val prepareProgress: Float = 0f,
    val turnProgressFraction: Float = 0f,
    val isMurfConfigured: Boolean = false,
    val listenedTrackIds: Set<String> = emptySet(),
    val lastPlayedTrackId: String = "",
    val lastPlayedTurnIndex: Int = 0,
    val sleepTimerOption: PodcastSleepTimerOption = PodcastSleepTimerOption.OFF,
    val sleepTimerRemainingSec: Int = 0,
    val errorMessage: String? = null,
    val statusBanner: String? = null
) {
    val selectedMonthPlaylist: MonthlyAudioPlaylist?
        get() = monthlyPlaylists.firstOrNull { it.monthNumber == selectedMonthNumber }
            ?: monthlyPlaylists.firstOrNull()

    val todayDailyTrack: PlayablePodcastTrack.DailyEpisode?
        get() {
            for (playlist in monthlyPlaylists) {
                val match = playlist.dailyPodcasts.firstOrNull { it.dayOfYear == todayDayOfYear }
                if (match != null) {
                    return PlayablePodcastTrack.DailyEpisode(playlist = playlist, daily = match)
                }
            }
            val firstMonth = monthlyPlaylists.firstOrNull() ?: return null
            val firstDay = firstMonth.dailyPodcasts.firstOrNull() ?: return null
            return PlayablePodcastTrack.DailyEpisode(playlist = firstMonth, daily = firstDay)
        }

    val resumeTrack: PlayablePodcastTrack?
        get() {
            if (lastPlayedTrackId.isBlank() || lastPlayedTrackId in listenedTrackIds) return null
            for (playlist in monthlyPlaylists) {
                if (playlist.monthlyOrientationPodcast.trackId == lastPlayedTrackId) {
                    return PlayablePodcastTrack.MonthlyOrientation(playlist)
                }
                val dailyMatch = playlist.dailyPodcasts.firstOrNull { it.trackId == lastPlayedTrackId }
                if (dailyMatch != null) {
                    return PlayablePodcastTrack.DailyEpisode(playlist = playlist, daily = dailyMatch)
                }
            }
            return null
        }

    val activeTurn: PodcastDialogueTurn?
        get() = dialogueTurns.getOrNull(activeTurnIndex)
}

class PodcastViewModel(
    private val appContext: Context,
    private val podcastRepository: PodcastRepository,
    private val murfAudioRepository: MurfAudioRepository,
    private val preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        PodcastUiState(
            isMurfConfigured = murfAudioRepository.isApiKeyConfigured()
        )
    )
    val uiState: StateFlow<PodcastUiState> = _uiState.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controllerDeferred = CompletableDeferred<MediaController?>()
    private var activeMediaController: MediaController? = null
    private var fallbackExoPlayer: ExoPlayer? = null
    private var playingBundledFullAudio: Boolean = false
    private var activePlaySessionId: Long = 0L

    private val currentPlayer: Player?
        get() = activeMediaController ?: fallbackExoPlayer

    private var playbackJob: Job? = null
    private var prefetchJob: Job? = null
    private var progressJob: Job? = null
    private var prepareAllJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val current = _uiState.value
            if (current.selectedTrack == null) return
            val player = currentPlayer
            if (isPlaying) {
                val dur = player?.duration?.coerceAtLeast(0L) ?: current.durationMs
                val pos = player?.currentPosition?.coerceAtLeast(0L) ?: current.currentPositionMs
                _uiState.update {
                    it.copy(
                        playbackStatus = PodcastPlaybackStatus.PLAYING,
                        durationMs = dur,
                        currentPositionMs = pos,
                        turnProgressFraction = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f,
                        errorMessage = null
                    )
                }
                startProgressTicker()
            } else if (current.playbackStatus == PodcastPlaybackStatus.PLAYING) {
                val state = player?.playbackState
                if (state != Player.STATE_ENDED && state != Player.STATE_IDLE) {
                    progressJob?.cancel()
                    _uiState.update { it.copy(playbackStatus = PodcastPlaybackStatus.PAUSED) }
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = currentPlayer ?: return
            val dur = player.duration.coerceAtLeast(0L)
            val pos = player.currentPosition.coerceAtLeast(0L)

            when (playbackState) {
                Player.STATE_READY -> {
                    _uiState.update {
                        it.copy(
                            durationMs = dur,
                            currentPositionMs = pos,
                            turnProgressFraction = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    progressJob?.cancel()
                    handleSegmentCompleted()
                }
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            progressJob?.cancel()
            _uiState.update {
                it.copy(
                    playbackStatus = PodcastPlaybackStatus.ERROR,
                    errorMessage = error.localizedMessage ?: "Audio playback error."
                )
            }
        }
    }

    init {
        initMediaController()
        loadAudioManifest()
        observeListeningPreferences()
    }

    private fun observeListeningPreferences() {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update {
                    it.copy(
                        listenedTrackIds = prefs.listenedPodcastIds,
                        lastPlayedTrackId = prefs.lastPodcastTrackId,
                        lastPlayedTurnIndex = prefs.lastPodcastTurnIndex
                    )
                }
            }
        }
    }

    private fun initMediaController() {
        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, PodcastPlaybackService::class.java)
        )
        val future = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }
                    .onSuccess { controller ->
                        fallbackExoPlayer?.let { local ->
                            local.removeListener(playerListener)
                            local.release()
                            fallbackExoPlayer = null
                        }
                        activeMediaController = controller
                        controller.addListener(playerListener)
                        controller.setPlaybackSpeed(_uiState.value.playbackSpeed)
                        if (!controllerDeferred.isCompleted) {
                            controllerDeferred.complete(controller)
                        }
                    }
                    .onFailure {
                        if (!controllerDeferred.isCompleted) {
                            controllerDeferred.complete(null)
                        }
                    }
            },
            ContextCompat.getMainExecutor(appContext)
        )
    }

    @OptIn(UnstableApi::class)
    private fun getOrCreateFallbackPlayer(): Player {
        fallbackExoPlayer?.let { return it }
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA)
            .build()
        return ExoPlayer.Builder(appContext)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(15_000L)
            .setSeekForwardIncrementMs(15_000L)
            .build()
            .also { player ->
                player.addListener(playerListener)
                player.setPlaybackSpeed(_uiState.value.playbackSpeed)
                fallbackExoPlayer = player
            }
    }

    private suspend fun awaitActivePlayer(): Player {
        activeMediaController?.let { return it }
        val boundController = withTimeoutOrNull(3_500L) {
            controllerDeferred.await()
        }
        return boundController ?: getOrCreateFallbackPlayer()
    }

    private fun loadAudioManifest() {
        viewModelScope.launch {
            runCatching { podcastRepository.loadManifest() }
                .onSuccess { manifest ->
                    val today = SacredCalendar.today()
                    _uiState.update {
                        it.copy(
                            isLoadingCatalog = false,
                            manifestInfo = manifest.manifestInfo,
                            monthlyPlaylists = manifest.monthlyPlaylists,
                            selectedMonthNumber = today.monthNumber,
                            todayDayOfYear = today.dayOfYear365,
                            activePresenter = PodcastHost.forDayOfYear(today.dayOfYear365),
                            isMurfConfigured = murfAudioRepository.isApiKeyConfigured(),
                            errorMessage = null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingCatalog = false,
                            errorMessage = err.message ?: "Unable to load audio playlist manifest."
                        )
                    }
                }
        }
    }

    fun selectMonth(monthNumber: Int) {
        _uiState.update { it.copy(selectedMonthNumber = monthNumber.coerceIn(1, 12)) }
    }

    /**
     * Launches the exact matching Daily Podcast for any day number (1..365),
     * bridging the Today devotional screen directly to its audio counterpart.
     */
    fun openDailyEpisodeByDayOfYear(dayNumber: Int, autoPlay: Boolean = true) {
        val clamped = dayNumber.coerceIn(1, 365)
        val playlists = _uiState.value.monthlyPlaylists
        for (playlist in playlists) {
            val dailyMatch = playlist.dailyPodcasts.firstOrNull { it.dayOfYear == clamped }
            if (dailyMatch != null) {
                _uiState.update { it.copy(selectedMonthNumber = playlist.monthNumber) }
                openTrack(
                    track = PlayablePodcastTrack.DailyEpisode(playlist = playlist, daily = dailyMatch),
                    autoPlay = autoPlay
                )
                return
            }
        }
    }

    /**
     * Resumes the listener's most recently played unfinished episode at the exact chapter
     * they left off.
     */
    fun resumeLastPlayedEpisode() {
        val state = _uiState.value
        val track = state.resumeTrack ?: return
        val resumeTurn = state.lastPlayedTurnIndex
        openTrack(track = track, autoPlay = true, startTurnIndex = resumeTurn)
    }

    fun openTrack(
        track: PlayablePodcastTrack,
        autoPlay: Boolean = false,
        startTurnIndex: Int = 0
    ) {
        val current = _uiState.value
        if (current.selectedTrack?.trackId == track.trackId && current.dialogueTurns.isNotEmpty()) {
            _uiState.update { it.copy(isFullPlayerExpanded = true) }
            if (autoPlay && current.playbackStatus != PodcastPlaybackStatus.PLAYING &&
                current.playbackStatus != PodcastPlaybackStatus.SYNTHESIZING
            ) {
                togglePlayPause()
            }
            return
        }

        stopPlaybackInternal()
        prepareAllJob?.cancel()

        val assignedPresenter = PodcastHost.presenterForTrack(track)
        val turns = PodcastScriptBuilder.buildDialogueTurns(track, assignedPresenter)
        val cached = murfAudioRepository.getCachedTurnIndices(track.trackId, turns)
        val safeStartTurn = startTurnIndex.coerceIn(0, (turns.size - 1).coerceAtLeast(0))

        _uiState.update {
            it.copy(
                selectedTrack = track,
                isFullPlayerExpanded = true,
                activePresenter = assignedPresenter,
                dialogueTurns = turns,
                activeTurnIndex = safeStartTurn,
                playbackStatus = PodcastPlaybackStatus.IDLE,
                currentPositionMs = 0L,
                durationMs = 0L,
                cachedTurnIndices = cached,
                isPreparingTrack = false,
                prepareProgress = 0f,
                turnProgressFraction = 0f,
                errorMessage = null,
                statusBanner = if (safeStartTurn > 0) {
                    "Resuming at Chapter ${safeStartTurn + 1}."
                } else {
                    null
                }
            )
        }

        if (autoPlay) {
            playTurn(safeStartTurn)
        }
    }

    fun minimizePlayer() {
        _uiState.update { it.copy(isFullPlayerExpanded = false) }
    }

    fun expandPlayer() {
        if (_uiState.value.selectedTrack != null) {
            _uiState.update { it.copy(isFullPlayerExpanded = true) }
        }
    }

    fun dismissPlayer() {
        stopPlaybackInternal()
        prepareAllJob?.cancel()
        cancelSleepTimer()
        _uiState.update {
            it.copy(
                selectedTrack = null,
                isFullPlayerExpanded = false,
                dialogueTurns = emptyList(),
                activeTurnIndex = 0,
                playbackStatus = PodcastPlaybackStatus.IDLE,
                currentPositionMs = 0L,
                durationMs = 0L,
                isPreparingTrack = false,
                prepareProgress = 0f,
                turnProgressFraction = 0f,
                errorMessage = null,
                statusBanner = null
            )
        }
    }

    fun setSleepTimer(option: PodcastSleepTimerOption) {
        sleepTimerJob?.cancel()
        val seconds = option.durationSeconds
        _uiState.update {
            it.copy(
                sleepTimerOption = option,
                sleepTimerRemainingSec = seconds ?: 0,
                statusBanner = when (option) {
                    PodcastSleepTimerOption.OFF -> "Sleep timer turned off."
                    PodcastSleepTimerOption.END_OF_EPISODE -> "Sleep timer set for end of episode."
                    else -> "Sleep timer set for ${option.label}."
                }
            )
        }

        if (seconds != null && seconds > 0) {
            sleepTimerJob = viewModelScope.launch {
                var remaining = seconds
                while (remaining > 0 && isActive) {
                    delay(1_000L)
                    remaining--
                    _uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
                }
                if (isActive) {
                    currentPlayer?.pause()
                    progressJob?.cancel()
                    _uiState.update {
                        it.copy(
                            playbackStatus = if (it.playbackStatus == PodcastPlaybackStatus.PLAYING) {
                                PodcastPlaybackStatus.PAUSED
                            } else {
                                it.playbackStatus
                            },
                            sleepTimerOption = PodcastSleepTimerOption.OFF,
                            sleepTimerRemainingSec = 0,
                            statusBanner = "Sleep timer finished. Rest in peace tonight."
                        )
                    }
                }
            }
        }
    }

    private fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _uiState.update {
            it.copy(
                sleepTimerOption = PodcastSleepTimerOption.OFF,
                sleepTimerRemainingSec = 0
            )
        }
    }

    fun cyclePresenterForCurrentTrack() {
        val nextPresenter = _uiState.value.activePresenter.next()
        val track = _uiState.value.selectedTrack ?: return
        val wasPlaying = _uiState.value.playbackStatus == PodcastPlaybackStatus.PLAYING ||
            _uiState.value.playbackStatus == PodcastPlaybackStatus.SYNTHESIZING
        val currentIdx = _uiState.value.activeTurnIndex

        stopPlaybackInternal()
        prepareAllJob?.cancel()

        val rebuiltTurns = PodcastScriptBuilder.buildDialogueTurns(track, nextPresenter)
        val cached = murfAudioRepository.getCachedTurnIndices(track.trackId, rebuiltTurns)
        _uiState.update {
            it.copy(
                activePresenter = nextPresenter,
                dialogueTurns = rebuiltTurns,
                cachedTurnIndices = cached,
                playbackStatus = PodcastPlaybackStatus.IDLE,
                currentPositionMs = 0L,
                durationMs = 0L,
                isPreparingTrack = false,
                prepareProgress = 0f,
                turnProgressFraction = 0f,
                statusBanner = "Presenter switched to ${nextPresenter.displayName} (${nextPresenter.roleLabel})."
            )
        }
        if (wasPlaying) {
            playTurn(currentIdx)
        }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        val player = currentPlayer
        when (state.playbackStatus) {
            PodcastPlaybackStatus.PLAYING -> {
                player?.pause()
                progressJob?.cancel()
                _uiState.update { it.copy(playbackStatus = PodcastPlaybackStatus.PAUSED) }
            }
            PodcastPlaybackStatus.PAUSED -> {
                if (player != null && player.mediaItemCount > 0) {
                    player.setPlaybackSpeed(state.playbackSpeed)
                    player.play()
                    _uiState.update { it.copy(playbackStatus = PodcastPlaybackStatus.PLAYING) }
                    startProgressTicker()
                } else {
                    playTurn(state.activeTurnIndex)
                }
            }
            PodcastPlaybackStatus.SYNTHESIZING -> {
                stopPlaybackInternal()
                _uiState.update { it.copy(playbackStatus = PodcastPlaybackStatus.IDLE) }
            }
            PodcastPlaybackStatus.IDLE,
            PodcastPlaybackStatus.ERROR -> {
                playTurn(state.activeTurnIndex)
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val player = currentPlayer ?: return
        val dur = player.duration.coerceAtLeast(_uiState.value.durationMs).coerceAtLeast(1L)
        val target = positionMs.coerceIn(0L, dur)
        player.seekTo(target)
        _uiState.update {
            it.copy(
                currentPositionMs = target,
                turnProgressFraction = (target.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            )
        }
    }

    fun skipForward15() {
        val player = currentPlayer ?: return
        player.seekForward()
        syncPositionFromPlayer(player)
    }

    fun skipBack15() {
        val player = currentPlayer ?: return
        player.seekBack()
        syncPositionFromPlayer(player)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        currentPlayer?.setPlaybackSpeed(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun playNextTurn() {
        val state = _uiState.value
        val nextIndex = state.activeTurnIndex + 1
        if (nextIndex < state.dialogueTurns.size) {
            playTurn(nextIndex)
        } else {
            val track = state.selectedTrack
            stopPlaybackInternal()
            if (track != null) {
                viewModelScope.launch {
                    preferencesRepository.markPodcastListened(track.trackId)
                }
            }
            _uiState.update {
                it.copy(
                    playbackStatus = PodcastPlaybackStatus.IDLE,
                    turnProgressFraction = 1f,
                    statusBanner = "Episode complete. Take the next step in grace."
                )
            }
        }
    }

    fun playPreviousTurn() {
        val prevIndex = (_uiState.value.activeTurnIndex - 1).coerceAtLeast(0)
        playTurn(prevIndex)
    }

    fun playTurn(turnIndex: Int) {
        val state = _uiState.value
        val track = state.selectedTrack ?: return
        val turn = state.dialogueTurns.getOrNull(turnIndex) ?: return

        stopPlaybackInternal()
        val sessionId = ++activePlaySessionId
        playingBundledFullAudio = false

        viewModelScope.launch {
            preferencesRepository.saveLastPodcastPlayback(track.trackId, turnIndex)
        }

        _uiState.update {
            it.copy(
                activeTurnIndex = turnIndex,
                playbackStatus = PodcastPlaybackStatus.SYNTHESIZING,
                currentPositionMs = 0L,
                durationMs = 0L,
                turnProgressFraction = 0f,
                errorMessage = null,
                statusBanner = null
            )
        }

        playbackJob = viewModelScope.launch {
            val basePath = state.manifestInfo?.specs?.audioBasePath ?: "media/audio/v1/"
            val bundledFullAudio = if (turnIndex == 0) {
                murfAudioRepository.resolveBundledTrackAsset(
                    audioBasePath = basePath,
                    relativeAudioFile = track.audioFile,
                    trackId = track.trackId
                )
            } else {
                null
            }

            if (bundledFullAudio != null) {
                if (sessionId != activePlaySessionId) return@launch
                playingBundledFullAudio = true
                _uiState.update {
                    it.copy(cachedTurnIndices = state.dialogueTurns.indices.toSet())
                }
                startMedia3Playback(
                    file = bundledFullAudio,
                    track = track,
                    turn = turn,
                    sessionId = sessionId
                )
                return@launch
            }

            val result = murfAudioRepository.getOrSynthesizeTurn(track.trackId, turn)
            if (sessionId != activePlaySessionId) return@launch

            result.onSuccess { audioFile ->
                _uiState.update {
                    it.copy(cachedTurnIndices = it.cachedTurnIndices + turn.index)
                }

                prefetchNextTurn(track.trackId, state.dialogueTurns, turnIndex + 1)

                startMedia3Playback(
                    file = audioFile,
                    track = track,
                    turn = turn,
                    sessionId = sessionId
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        playbackStatus = PodcastPlaybackStatus.ERROR,
                        errorMessage = err.message ?: "Unable to synthesize Murf.ai voice audio."
                    )
                }
            }
        }
    }

    private suspend fun startMedia3Playback(
        file: File,
        track: PlayablePodcastTrack,
        turn: PodcastDialogueTurn,
        sessionId: Long
    ) {
        val player = awaitActivePlayer()
        if (sessionId != activePlaySessionId) return

        val mediaItem = MediaItem.Builder()
            .setMediaId("${track.trackId}_ch_${turn.index}")
            .setUri(Uri.fromFile(file))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist("${turn.host.displayName} · Sacred Steps to Redemption")
                    .setAlbumTitle(track.subtitle)
                    .setSubtitle("${turn.timestampLabel} · ${turn.sectionLabel}")
                    .build()
            )
            .build()

        player.setMediaItem(mediaItem)
        player.setPlaybackSpeed(_uiState.value.playbackSpeed)
        player.prepare()
        player.play()
    }

    private fun handleSegmentCompleted() {
        val latest = _uiState.value
        val track = latest.selectedTrack ?: return
        val nextIdx = latest.activeTurnIndex + 1

        if (!playingBundledFullAudio && nextIdx < latest.dialogueTurns.size) {
            val sessionId = activePlaySessionId
            playbackJob = viewModelScope.launch {
                delay(250L)
                if (sessionId == activePlaySessionId &&
                    _uiState.value.selectedTrack?.trackId == track.trackId
                ) {
                    playTurn(nextIdx)
                }
            }
        } else {
            val wasEndOfEpTimer = latest.sleepTimerOption == PodcastSleepTimerOption.END_OF_EPISODE
            if (wasEndOfEpTimer) {
                cancelSleepTimer()
            }
            viewModelScope.launch {
                preferencesRepository.markPodcastListened(track.trackId)
            }
            _uiState.update {
                it.copy(
                    playbackStatus = PodcastPlaybackStatus.IDLE,
                    currentPositionMs = it.durationMs,
                    turnProgressFraction = 1f,
                    statusBanner = if (wasEndOfEpTimer) {
                        "${track.title} complete. Sleep timer finished — rest in peace."
                    } else {
                        "${track.title} complete. Take the next step."
                    }
                )
            }
        }
    }

    fun prepareFullTrackOffline() {
        val state = _uiState.value
        val track = state.selectedTrack ?: return
        val turns = state.dialogueTurns
        if (turns.isEmpty() || state.isPreparingTrack) return

        prepareAllJob?.cancel()
        prepareAllJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isPreparingTrack = true,
                    prepareProgress = 0f,
                    errorMessage = null,
                    statusBanner = "Preparing ${state.activePresenter.displayName}'s voice for ${track.title}..."
                )
            }

            var completed = 0
            for (turn in turns) {
                val res = murfAudioRepository.getOrSynthesizeTurn(track.trackId, turn)
                if (res.isFailure) {
                    _uiState.update {
                        it.copy(
                            isPreparingTrack = false,
                            errorMessage = res.exceptionOrNull()?.message
                                ?: "Stopped preparing audio for ${track.title}.",
                            statusBanner = null
                        )
                    }
                    return@launch
                }
                completed++
                _uiState.update {
                    it.copy(
                        cachedTurnIndices = it.cachedTurnIndices + turn.index,
                        prepareProgress = completed.toFloat() / turns.size.toFloat()
                    )
                }
            }

            _uiState.update {
                it.copy(
                    isPreparingTrack = false,
                    prepareProgress = 1f,
                    statusBanner = "All ${turns.size} chapters cached for offline listening."
                )
            }
        }
    }

    private fun prefetchNextTurn(
        trackId: String,
        turns: List<PodcastDialogueTurn>,
        nextIndex: Int
    ) {
        val nextTurn = turns.getOrNull(nextIndex) ?: return
        if (murfAudioRepository.isTurnCached(trackId, nextTurn)) return
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            murfAudioRepository.getOrSynthesizeTurn(trackId, nextTurn)
                .onSuccess {
                    _uiState.update { state ->
                        if (state.selectedTrack?.trackId == trackId) {
                            state.copy(cachedTurnIndices = state.cachedTurnIndices + nextTurn.index)
                        } else {
                            state
                        }
                    }
                }
        }
    }

    private fun syncPositionFromPlayer(player: Player) {
        val dur = player.duration.coerceAtLeast(0L)
        val pos = player.currentPosition.coerceAtLeast(0L)
        _uiState.update {
            it.copy(
                currentPositionMs = pos,
                durationMs = dur,
                turnProgressFraction = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
            )
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (isActive) {
                val player = currentPlayer
                if (player == null || !player.isPlaying) {
                    break
                }
                syncPositionFromPlayer(player)
                delay(250L)
            }
        }
    }

    private fun stopPlaybackInternal() {
        activePlaySessionId++
        playbackJob?.cancel()
        prefetchJob?.cancel()
        progressJob?.cancel()
        currentPlayer?.let { player ->
            runCatching {
                player.stop()
                player.clearMediaItems()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopPlaybackInternal()
        prepareAllJob?.cancel()
        sleepTimerJob?.cancel()
        activeMediaController?.removeListener(playerListener)
        activeMediaController = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        fallbackExoPlayer?.let { local ->
            local.removeListener(playerListener)
            local.release()
        }
        fallbackExoPlayer = null
    }

    companion object {
        fun provideFactory(
            appContext: Context,
            podcastRepository: PodcastRepository,
            murfAudioRepository: MurfAudioRepository,
            preferencesRepository: UserPreferencesRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PodcastViewModel(
                    appContext = appContext.applicationContext,
                    podcastRepository = podcastRepository,
                    murfAudioRepository = murfAudioRepository,
                    preferencesRepository = preferencesRepository
                ) as T
            }
        }
    }
}
