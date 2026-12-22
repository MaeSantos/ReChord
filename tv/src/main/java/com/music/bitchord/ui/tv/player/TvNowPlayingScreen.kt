package com.music.bitchord.ui.tv.player

import com.music.bitchord.data.lyrics.lyricsArtist

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.model.AutoplayMode
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.TrackMutationTarget
import com.music.bitchord.data.model.resolveMutationTarget
import com.music.bitchord.data.settings.AppMode
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.NowPlayingLayout
import com.music.bitchord.data.settings.TvLyricsMode
import com.music.bitchord.data.settings.TvSettings
import com.music.bitchord.data.settings.effectiveTvLyricsMode
import com.music.bitchord.data.settings.tvPlayerLayoutSummary
import com.music.bitchord.data.settings.tvSpeakerAppearance
import com.music.bitchord.data.settings.tvTapeDeckAppearance
import com.music.bitchord.data.settings.tvVinylAppearance
import com.music.bitchord.playback.PlayerState
import com.music.bitchord.playback.refreshAutoplayMode
import com.music.bitchord.playback.toggleAutoplay
import com.music.bitchord.playback.toggleShuffle
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.player.rememberTvLyricsTranslation
import com.music.bitchord.ui.player.rememberTvSpeakerAccent
import com.music.bitchord.ui.theme.rememberArtworkPlayerAnalysis
import com.music.bitchord.ui.tv.dialogs.TvPlayerLayoutDialog
import com.music.bitchord.ui.tv.dialogs.TvSongActionMenuDialog
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The accent for a song whose cover gives none. */
private val DefaultAccent = Color(0xFF8E95A5)

/** How long the transport stays up after the last key press. */
private const val ControlsTimeoutMs = 5_000L

/** One D-pad press on the scrubber. */
private const val ScrubStepMs = 10_000L

/** How long the scrubber waits for more presses before it actually seeks. */
private const val ScrubCommitDelayMs = 650L

private enum class PlayerSheet { Menu, Layout }

/**
 * Now Playing, as Apple Music has it on Apple TV.
 *
 * The screen is the song: the artwork-coloured backdrop, the cover and — when
 * there are lyrics — the lyrics beside it. The transport (title, buttons and
 * scrubber) rises on any press and steps away after a few idle seconds. Down
 * from the scrubber opens Up Next. Back closes Up Next, then the transport,
 * then the player.
 *
 * The playhead is read only inside [TvScrubber]'s draw pass and its once-a-second
 * time labels, so playback ticks recompose nothing else on this screen.
 */
@Composable
fun TvNowPlayingScreen(
    viewModel: MainViewModel,
    mediaController: MediaController?,
    playerState: PlayerState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val song = playerState.song
    if (song == null) {
        BackHandler(onBack = onBack)
        TvNothingPlaying(onBrowse = onBack, modifier = modifier)
        return
    }

    val scope = rememberCoroutineScope()
    val isPlaying = playerState.isPlaying

    // Keep the TV awake (no screensaver) while a song plays on this screen.
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(isPlaying) {
        view.keepScreenOn = isPlaying
        onDispose { view.keepScreenOn = false }
    }
    val position = playerState.position
    val durationMs = playerState.durationMs

    val lyrics by viewModel.lyrics.collectAsState()
    val lyricsChecked by viewModel.lyricsChecked.collectAsState()
    val likeStatuses by viewModel.likeStatuses.collectAsState()
    val offlineLiked by OfflinePlaylists.liked.collectAsState()
    val signedIn by viewModel.signedIn.collectAsState()
    val appMode by AppSettings.appMode.collectAsState()
    val likeTarget = song.resolveMutationTarget(signedIn = signedIn, localOnlyMode = appMode == AppMode.LOCAL_ONLY)
    val isLiked = when (likeTarget) {
        TrackMutationTarget.OFFLINE -> OfflinePlaylists.likeKey(song)?.let { it in offlineLiked } == true
        TrackMutationTarget.YOUTUBE -> likeStatuses[song.videoId] == LikeStatus.LIKE
        TrackMutationTarget.NONE -> false
    }
    val toggleLike: () -> Unit = {
        when (likeTarget) {
            TrackMutationTarget.OFFLINE -> OfflinePlaylists.toggleLike(song)
            TrackMutationTarget.YOUTUBE -> viewModel.toggleLike(song.videoId, song)
            TrackMutationTarget.NONE -> Unit
        }
    }
    val shuffle by com.music.bitchord.playback.QueueShuffle.enabled.collectAsState()
    val autoplay by AppSettings.autoplay.collectAsState()
    val autoplayMode by AppSettings.autoplayMode.collectAsState()
    val playerStyle by TvSettings.tvPlayerStyle.collectAsState()
    val playerLayout by TvSettings.tvPlayerLayout.collectAsState()
    val explicitLyricsMode by TvSettings.tvLyricsMode.collectAsState()
    val vinylFullDisc by TvSettings.tvVinylFullDisc.collectAsState()
    val vinylColorMode by TvSettings.tvVinylColorMode.collectAsState()
    val vinylFinish by TvSettings.tvVinylFinish.collectAsState()
    val posterVisualizer by TvSettings.tvPosterVisualizer.collectAsState()
    val posterAnimatedArtwork by TvSettings.tvPosterAnimatedArtwork.collectAsState()
    val tapeDeckWholeReels by TvSettings.tvTapeDeckWholeReels.collectAsState()
    val tapeDeckReelsLevel by TvSettings.tvTapeDeckReelsLevel.collectAsState()
    val tapeDeckReelFinish by TvSettings.tvTapeDeckReelFinish.collectAsState()
    val tapeDeckColorMode by TvSettings.tvTapeDeckColorMode.collectAsState()
    val tapeDeckTapeColor by TvSettings.tvTapeDeckTapeColor.collectAsState()
    val tapeDeckReelCover by TvSettings.tvTapeDeckReelCover.collectAsState()
    val speakerFull by TvSettings.tvSpeakerFull.collectAsState()
    val speakerConeFinish by TvSettings.tvSpeakerConeFinish.collectAsState()
    val speakerColorMode by TvSettings.tvSpeakerColorMode.collectAsState()
    val speakerMoveWithMusic by TvSettings.tvSpeakerMoveWithMusic.collectAsState()
    val reduceMotion by AppSettings.reduceAnimation.collectAsState()
    val reduceBlur by AppSettings.reduceDynamicBlur.collectAsState()
    val interactiveLyrics = effectiveTvLyricsMode(playerLayout, explicitLyricsMode) == TvLyricsMode.INTERACTIVE
    val artworkAnalysis = rememberArtworkPlayerAnalysis(song.thumbnailUrl, 512)
    val accent = if (playerLayout == NowPlayingLayout.SPEAKER) {
        rememberTvSpeakerAccent(song, artworkAnalysis.accent, artworkAnalysis.unavailable, DefaultAccent)
    } else {
        artworkAnalysis.accent ?: DefaultAccent
    }

    LaunchedEffect(song.videoId, durationMs) {
        viewModel.loadLyrics(
            videoId = song.videoId,
            title = song.title,
            artist = song.lyricsArtist(),
            durationMs = durationMs.coerceAtLeast(0L),
            album = song.albumName,
            localUri = song.localUri,
        )
    }

    var lyricsHidden by rememberSaveable { mutableStateOf(false) }
    val hasLyrics = !lyrics.isNullOrEmpty()
    val showLyrics = hasLyrics && !lyricsHidden
    val lyricsTranslation = rememberTvLyricsTranslation(
        trackId = song.videoId,
        lyrics = lyrics,
        lyricsUnavailable = lyricsChecked && lyrics.isNullOrEmpty(),
    )
    val lyricsSubAlpha = if (lyricsTranslation.showingRomanization) 0.74f else 0.56f

    var controlsVisible by remember { mutableStateOf(true) }
    var upNextOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<PlayerSheet?>(null) }
    var lastInput by remember { mutableLongStateOf(0L) }
    var flash by remember { mutableStateOf<TvFlash?>(null) }
    var flashTick by remember { mutableIntStateOf(0) }
    // A scrub in progress: where the playhead will go once the presses stop.
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var scrubJob by remember { mutableStateOf<Job?>(null) }

    val stageFocus = remember { FocusRequester() }
    val scrubberFocus = remember { FocusRequester() }
    val upNextFocus = remember { FocusRequester() }

    val togglePlay: () -> Unit = {
        mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
    }
    val showFlash: (TvFlash) -> Unit = {
        flash = it
        flashTick++
    }
    val skipNext: () -> Unit = {
        mediaController?.seekToNextMediaItem()
        if (!controlsVisible) showFlash(TvFlash.Next)
    }
    val skipPrevious: () -> Unit = {
        mediaController?.seekToPrevious()
        if (!controlsVisible) showFlash(TvFlash.Previous)
    }
    val commitScrub: () -> Unit = {
        scrubJob?.cancel()
        scrubTarget?.let { mediaController?.seekTo(it) }
        scrubTarget = null
    }
    val scrubBy: (Long) -> Unit = { delta ->
        val from = scrubTarget ?: position.positionMs
        scrubTarget = (from + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
        scrubJob?.cancel()
        scrubJob = scope.launch {
            delay(ScrubCommitDelayMs)
            commitScrub()
        }
    }
    val revealControls: () -> Unit = { controlsVisible = true }
    val hideControls: () -> Unit = {
        upNextOpen = false
        controlsVisible = false
    }

    // The transport steps away after a few idle seconds — never while Up Next
    // or a sheet is open, a scrub is pending, or the music is paused.
    LaunchedEffect(controlsVisible, lastInput, upNextOpen, sheet, isPlaying, scrubTarget) {
        if (controlsVisible && !upNextOpen && sheet == null && isPlaying && scrubTarget == null) {
            delay(ControlsTimeoutMs)
            hideControls()
        }
    }
    // Focus follows what's on screen: the scrubber when the transport rises,
    // the stage (which takes the remote's presses) when it goes.
    LaunchedEffect(controlsVisible) {
        delay(60)
        runCatching { if (controlsVisible) scrubberFocus.requestFocus() else stageFocus.requestFocus() }
    }
    LaunchedEffect(upNextOpen) {
        if (upNextOpen) {
            delay(60)
            runCatching { upNextFocus.requestFocus() }
        } else if (controlsVisible) {
            runCatching { scrubberFocus.requestFocus() }
        }
    }

    BackHandler(enabled = sheet == null) {
        when {
            upNextOpen -> upNextOpen = false
            controlsVisible -> hideControls()
            else -> onBack()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                lastInput = System.nanoTime()
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                        togglePlay()
                        if (!controlsVisible) showFlash(if (isPlaying) TvFlash.Pause else TvFlash.Play)
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> { mediaController?.play(); true }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> { mediaController?.pause(); true }
                    KeyEvent.KEYCODE_MEDIA_NEXT -> { skipNext(); true }
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { skipPrevious(); true }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { revealControls(); scrubBy(ScrubStepMs); true }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> { revealControls(); scrubBy(-ScrubStepMs); true }
                    else -> false
                }
            },
    ) {
        TvPlayerBackground(
            artworkUrl = song.thumbnailUrl,
            style = playerStyle,
            layout = playerLayout,
            accent = accent,
        )

        // The stage: takes the remote while the transport is down. Select or a
        // vertical press brings the transport up; left and right change track.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(stageFocus)
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown || controlsVisible) return@onKeyEvent false
                    when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { revealControls(); true }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { skipPrevious(); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { skipNext(); true }
                        else -> false
                    }
                }
                .focusable(),
        )

        val dim by animateFloatAsState(if (upNextOpen) 0.12f else 1f, tween(280), label = "stageDim")
        when (playerLayout) {
            NowPlayingLayout.DEFAULT -> TvNowPlayingStage(
                song = song,
                isPlaying = isPlaying,
                position = position,
                lyrics = lyricsTranslation.primaryLines,
                subLines = lyricsTranslation.subLines,
                subAlpha = lyricsSubAlpha,
                showLyrics = showLyrics,
                lyricsLoading = !lyricsChecked && lyrics == null && !lyricsHidden,
                interactiveLyrics = interactiveLyrics,
                accent = accent,
                controlsVisible = controlsVisible,
                onSeek = { mediaController?.seekTo(it) },
                modifier = Modifier.graphicsLayer { alpha = dim },
            )
            NowPlayingLayout.VINYL -> TvVinylNowPlayingStage(
                song = song,
                isPlaying = isPlaying,
                position = position,
                durationMs = durationMs,
                scrubTargetMs = scrubTarget,
                lyrics = lyricsTranslation.primaryLines,
                subLines = lyricsTranslation.subLines,
                subAlpha = lyricsSubAlpha,
                showLyrics = showLyrics,
                lyricsLoading = !lyricsChecked && lyrics == null && !lyricsHidden,
                interactiveLyrics = interactiveLyrics,
                fullDisc = vinylFullDisc,
                vinylAppearance = tvVinylAppearance(vinylColorMode, vinylFinish),
                accent = accent,
                reduceMotion = reduceMotion,
                reduceBlur = reduceBlur,
                controlsVisible = controlsVisible,
                onSeek = { mediaController?.seekTo(it) },
                modifier = Modifier.graphicsLayer { alpha = dim },
            )
            NowPlayingLayout.POSTER -> TvPosterNowPlayingStage(
                song = song,
                isPlaying = isPlaying,
                position = position,
                durationMs = durationMs,
                scrubTargetMs = scrubTarget,
                lyrics = lyricsTranslation.primaryLines,
                subLines = lyricsTranslation.subLines,
                subAlpha = lyricsSubAlpha,
                showLyrics = showLyrics,
                lyricsHidden = lyricsHidden,
                lyricsLoading = !lyricsChecked && lyrics == null && !lyricsHidden,
                interactiveLyrics = interactiveLyrics,
                visualizerEnabled = posterVisualizer,
                posterAnimatedArtwork = posterAnimatedArtwork,
                accent = accent,
                reduceMotion = reduceMotion,
                controlsVisible = controlsVisible,
                onSeek = { mediaController?.seekTo(it) },
                modifier = Modifier.graphicsLayer { alpha = dim },
            )
            NowPlayingLayout.TAPE_DECK -> TvTapeDeckNowPlayingStage(
                song = song,
                isPlaying = isPlaying,
                position = position,
                durationMs = durationMs,
                scrubTargetMs = scrubTarget,
                lyrics = lyricsTranslation.primaryLines,
                subLines = lyricsTranslation.subLines,
                subAlpha = lyricsSubAlpha,
                showLyrics = showLyrics,
                lyricsLoading = !lyricsChecked && lyrics == null && !lyricsHidden,
                interactiveLyrics = interactiveLyrics,
                wholeReels = tapeDeckWholeReels,
                reelsLevel = tapeDeckReelsLevel,
                tapeDeckAppearance = tvTapeDeckAppearance(
                    finish = tapeDeckReelFinish,
                    colorMode = tapeDeckColorMode,
                    tape = tapeDeckTapeColor,
                    cover = tapeDeckReelCover,
                ),
                accent = accent,
                reduceMotion = reduceMotion,
                controlsVisible = controlsVisible,
                onSeek = { mediaController?.seekTo(it) },
                modifier = Modifier.graphicsLayer { alpha = dim },
            )
            NowPlayingLayout.SPEAKER -> TvSpeakerNowPlayingStage(
                song = song,
                isPlaying = isPlaying,
                position = position,
                durationMs = durationMs,
                scrubTargetMs = scrubTarget,
                lyrics = lyricsTranslation.primaryLines,
                subLines = lyricsTranslation.subLines,
                subAlpha = lyricsSubAlpha,
                showLyrics = showLyrics,
                lyricsLoading = !lyricsChecked && lyrics == null && !lyricsHidden,
                interactiveLyrics = interactiveLyrics,
                speakerAppearance = tvSpeakerAppearance(
                    finish = speakerConeFinish,
                    colorMode = speakerColorMode,
                    fullSpeaker = speakerFull,
                    moveWithMusic = speakerMoveWithMusic,
                ),
                accent = accent,
                reduceMotion = reduceMotion,
                controlsVisible = controlsVisible,
                onSeek = { mediaController?.seekTo(it) },
                modifier = Modifier.graphicsLayer { alpha = dim },
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(240)) + slideInVertically(tween(320)) { it / 6 },
            exit = fadeOut(tween(320)) + slideOutVertically(tween(320)) { it / 6 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            TvTransport(
                song = song,
                isPlaying = isPlaying,
                isLoading = playerState.isLoading,
                position = position,
                durationMs = durationMs,
                scrubTarget = scrubTarget,
                isLiked = isLiked,
                canLike = likeTarget != TrackMutationTarget.NONE,
                lyricsAvailable = hasLyrics,
                lyricsOn = showLyrics,
                upNextOpen = upNextOpen,
                scrubberFocus = scrubberFocus,
                onScrub = scrubBy,
                onSelectOnScrubber = {
                    if (scrubTarget != null) commitScrub() else togglePlay()
                },
                onOpenUpNext = { upNextOpen = true },
                onToggleLike = toggleLike,
                onToggleLyrics = { lyricsHidden = !lyricsHidden },
                onToggleUpNext = { upNextOpen = !upNextOpen },
                onMore = { sheet = PlayerSheet.Menu },
                upNext = {
                    TvUpNext(
                        queue = playerState.queue,
                        currentIndex = playerState.queueIndex,
                        shuffle = shuffle,
                        repeatMode = playerState.repeatMode,
                        autoplay = autoplay,
                        autoplayMode = autoplayMode,
                        firstCardFocus = upNextFocus,
                        onJump = { index ->
                            mediaController?.seekToDefaultPosition(index)
                            mediaController?.play()
                        },
                        onToggleShuffle = { mediaController?.toggleShuffle() },
                        onCycleRepeat = {
                            mediaController?.let {
                                val next = when (it.repeatMode) {
                                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                    else -> Player.REPEAT_MODE_OFF
                                }
                                AppSettings.setRepeatMode(next)
                                it.repeatMode = next
                            }
                        },
                        onToggleAutoplay = { mediaController?.toggleAutoplay() },
                        onToggleAutoplayMode = {
                            val next = if (autoplayMode == AutoplayMode.FAMILIAR) {
                                AutoplayMode.DISCOVERY
                            } else {
                                AutoplayMode.FAMILIAR
                            }
                            AppSettings.setAutoplayMode(next)
                            mediaController?.refreshAutoplayMode()
                        },
                    )
                },
            )
        }

        TvFlashGlyph(
            flash = flash,
            tick = flashTick,
            modifier = Modifier.align(Alignment.Center),
        )
    }

    when (sheet) {
        PlayerSheet.Menu -> TvSongActionMenuDialog(
            song = song,
            isLiked = isLiked,
            viewModel = viewModel,
            mediaController = mediaController,
            onToggleLike = toggleLike,
            onOpenPlayerLayout = { sheet = PlayerSheet.Layout },
            playerLayoutSummary = tvPlayerLayoutSummary(
                playerLayout,
                vinylFullDisc,
                tapeDeckWholeReels,
                tapeDeckReelsLevel,
                speakerFull,
            ),
            onToggleTranslation = if (hasLyrics) ({ lyricsTranslation.toggleTranslation(); sheet = null }) else null,
            showingTranslation = lyricsTranslation.showingTranslation,
            onToggleRomanization = if (hasLyrics) ({ lyricsTranslation.toggleRomanization(); sheet = null }) else null,
            showingRomanization = lyricsTranslation.showingRomanization,
            onDismiss = { sheet = null },
        )
        PlayerSheet.Layout -> TvPlayerLayoutDialog(
            onDismiss = { sheet = null },
        )
        null -> Unit
    }
}
