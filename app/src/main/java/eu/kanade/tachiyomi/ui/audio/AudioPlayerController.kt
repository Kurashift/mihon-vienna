package eu.kanade.tachiyomi.ui.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.view.TextureView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.data.audio.AudioHistoryEntry
import eu.kanade.tachiyomi.data.audio.AudioHistoryStore
import eu.kanade.tachiyomi.data.audio.AudioPlayItem
import eu.kanade.tachiyomi.data.audio.AudioQualityMode
import eu.kanade.tachiyomi.data.audio.AudioRepeatMode
import eu.kanade.tachiyomi.data.audio.AudioSubtitleState
import eu.kanade.tachiyomi.data.audio.KikoeruApi
import eu.kanade.tachiyomi.data.audio.LyricLine
import eu.kanade.tachiyomi.data.audio.RecommenderFeedbackTracker
import eu.kanade.tachiyomi.data.audio.SubtitleParser
import eu.kanade.tachiyomi.data.audio.buildAudioTrackCatalog
import eu.kanade.tachiyomi.data.audio.download.AudioLocalMedia
import eu.kanade.tachiyomi.data.audio.download.AudioOfflineMediaResolver
import eu.kanade.tachiyomi.data.audio.downloadKey
import eu.kanade.tachiyomi.data.audio.fileExtension
import eu.kanade.tachiyomi.data.audio.isVideoSource
import eu.kanade.tachiyomi.data.audio.recommenderUuid
import eu.kanade.tachiyomi.data.audio.toWorkSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.io.File
import java.io.IOException

data class AudioPlayerState(
    val item: AudioPlayItem? = null,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val bufferedPositionMs: Long = 0,
    val durationMs: Long = 0,
    val error: String? = null,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val index: Int = 0,
    val totalCount: Int = 0,
    val repeatMode: AudioRepeatMode = AudioRepeatMode.OFF,
    val playbackSpeed: Float = 1f,
    /** Set while the picture is held down: the speed actually playing, not the chosen one. */
    val boostedSpeed: Float? = null,
    val sleepTimerRemainingMs: Long = 0,
    val mediaVolume: Int = 0,
    val maxMediaVolume: Int = 1,
    val isMediaVolumeFixed: Boolean = false,
    val audioQuality: AudioQualityMode = AudioQualityMode.FLUENT_FIRST,
    val lyrics: List<LyricLine> = emptyList(),
    val subtitleState: AudioSubtitleState = AudioSubtitleState.NOT_AVAILABLE,
    /** The current track carries a picture. True from the file name until the tracks arrive. */
    val hasVideo: Boolean = false,
    /** Width / height of the picture, 0 while unknown. */
    val videoAspectRatio: Float = 0f,
    /** The first frame has been drawn, so the cover behind the picture can step aside. */
    val videoReady: Boolean = false,
    /** The track has a picture this device cannot decode; only the sound is played. */
    val videoUnsupported: Boolean = false,
) {
    val isBuffering: Boolean
        get() = isLoading && !isPlaying
}

/**
 * App-wide streaming audio player. Media3 reads through the app's OkHttp stack and keeps a
 * bounded on-disk cache, so playback can start after buffering a small prefix instead of waiting
 * for an entire track to download.
 */
@UnstableApi
class AudioPlayerController(
    private val context: Context,
    private val historyStore: AudioHistoryStore,
    client: OkHttpClient,
    private val api: KikoeruApi,
    private val basePreferences: BasePreferences,
    private val offlineResolver: AudioOfflineMediaResolver? = null,
) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    var state by mutableStateOf(
        AudioPlayerState(
            audioQuality = AudioQualityMode.fromPreference(basePreferences.audioQuality.get()),
        ),
    )
        private set

    var readerControlsVisible by mutableStateOf(false)
        private set

    /**
     * Whether the full player screen is the page the user is reading right now.
     *
     * Floating subtitles step aside while it is, because there the same line is already laid out
     * inside the page itself. It is deliberately not a mirror of the app being in the foreground:
     * any other page, and the background, are all reasons for the window to be shown.
     */
    var playerScreenVisible by mutableStateOf(false)
        private set

    /** Invoked on playback-state changes so the foreground service can refresh its notification. */
    var onStateChanged: ((AudioPlayerState) -> Unit)? = null

    init {
        refreshSystemVolume(notifyService = false)
        restoreLastSession()
    }

    /** Restores the most recent history entry so the persistent mini player is not blank. */
    private fun restoreLastSession() {
        val latest = historyStore.load().firstOrNull() ?: return
        state = state.copy(
            item = latest.item,
            // Where the track would start if it were opened again: one that was heard through is
            // not waiting at its last second for the rest of the session.
            positionMs = historyStore.resumePositionMs(latest.item) ?: 0L,
            durationMs = latest.item.durationMs,
            totalCount = 1,
            // Known from the file name alone, so a restored video track shows its stage before
            // anything is played instead of a square cover.
            hasVideo = latest.item.isVideoSource,
        )
    }

    private var items: List<AudioPlayItem> = emptyList()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val feedbackTracker = RecommenderFeedbackTracker()
    private var progressJob: Job? = null
    private var subtitleJob: Job? = null

    /** Identifies the subtitle [subtitleJob] is working on, so a track is never fetched twice. */
    private var subtitleRequestKey: String? = null
    private var bufferingStartedAt = 0L
    private var playbackRetryJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var volumeProtectionVerificationJob: Job? = null
    private var playbackRetryCount = 0
    private var sleepTimerEndsAt = 0L
    private var lastPeriodicHistoryAt = 0L
    private var headphonesWarningToast: Toast? = null
    private var startGeneration = 0

    /**
     * Stops playback when the headphones are unplugged, so the track never jumps out of the
     * speaker. Registered only while something is actually audible: ExoPlayer handles audio focus
     * on our behalf, so the only thing it does not cover is the output device going away.
     */
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            pause()
        }
    }
    private var becomingNoisyRegistered = false

    internal val mediaCache = SimpleCache(
        File(context.cacheDir, AUDIO_CACHE_DIRECTORY),
        LeastRecentlyUsedCacheEvictor(AUDIO_CACHE_MAX_BYTES),
        StandaloneDatabaseProvider(context),
    )

    /**
     * The playback stack reads media through its own client, stripped of the disk cache the JSON
     * calls rely on.
     *
     * The CDN answers media with a four hour `max-age`, so that 20 MiB cache was filling with
     * multi-megabyte audio and pushing the work and track trees it was sized for straight back out
     * — the opposite of what it is for. Media is cached once, by the 512 MiB `SimpleCache` below,
     * which is the copy playback actually reads again.
     */
    private val playbackClient = client.newBuilder()
        .cache(null)
        .addInterceptor { chain ->
            val token = basePreferences.audioAuthToken.get()
            val request = if (token.isBlank()) {
                chain.request()
            } else {
                chain.request().newBuilder()
                    .header("Authorization", "Bearer $token")
                    .build()
            }
            var response = chain.proceed(request)
            var retryCount = 0
            while (response.code in RETRYABLE_HTTP_CODES && retryCount < MAX_INLINE_HTTP_RETRIES) {
                response.close()
                Thread.sleep(INLINE_HTTP_RETRY_BACKOFF_MS shl retryCount)
                retryCount++
                response = chain.proceed(request)
            }
            response
        }
        .build()
    private val upstreamFactory = OkHttpDataSource.Factory(playbackClient)
        .setUserAgent(USER_AGENT)
    private val cacheDataSourceFactory = CacheDataSource.Factory()
        .setCache(mediaCache)
        .setUpstreamDataSourceFactory(upstreamFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val audioSourceFactory = DefaultMediaSourceFactory(cacheDataSourceFactory)

    /**
     * Video is read straight from the network, without the disk cache.
     *
     * The cache is 512 MiB and the section it belongs to is audio: one 1 GiB work would evict
     * every track the user has been listening to and still not fit. The picture is watched once
     * and streamed anyway, so there is nothing worth keeping.
     */
    private val videoSourceFactory = ProgressiveMediaSource.Factory(upstreamFactory)
    private val localSourceFactory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))
    private val activeLocalMedia = mutableMapOf<String, AudioLocalMedia>()

    @Volatile
    private var currentLocalMedia: AudioLocalMedia? = null
    private val localFallbackTriedKeys = mutableSetOf<String>()
    private val player = ExoPlayer.Builder(context)
        .setMediaSourceFactory(audioSourceFactory)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                )
                .build(),
        )
        .build()
        .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true,
            )
            // Nothing draws the picture until a player page attaches a surface, and a video track
            // decoded into nothing is pure battery. Attaching turns it back on.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
            addListener(PlayerListener())
        }

    /**
     * Owner of the picture currently on screen.
     *
     * A player page can be pushed twice — the queue and the mini bar both open it — and the one
     * leaving must not tear the output away from the one that is still showing. Every attach
     * carries the caller as a token and only that token can detach.
     */
    private var videoOwner: Any? = null
    private var videoView: TextureView? = null

    /** Address the codec fallback has already run for, so a broken file cannot loop it. */
    private var videoFallbackUrl: String? = null

    /** Speed to put back when the picture is released after a hold-to-speed-up. */
    private var speedBeforeBoost: Float? = null

    /**
     * Whether the video track type is currently selected.
     *
     * Needed because a switched-off track type can be left out of [Tracks] altogether, and that
     * looks exactly like a file without a picture.
     */
    private var videoTrackEnabled = false

    /**
     * Shows the picture of the current track in [view].
     *
     * The video track is only decoded while a surface is attached: in the reader, in the queue
     * and with the screen off there is nowhere to draw it, and decoding into nothing costs
     * battery for frames nobody sees. Audio is unaffected either way.
     */
    fun attachVideoOutput(owner: Any, view: TextureView) {
        if (videoOwner === owner && videoView === view) return
        videoOwner = owner
        videoView = view
        player.setVideoTextureView(view)
        setVideoTrackEnabled(true)
    }

    /** Stops drawing into [owner]'s view, leaving playback (sound included) running. */
    fun detachVideoOutput(owner: Any) {
        if (videoOwner !== owner) return
        videoOwner = null
        videoView = null
        player.clearVideoSurface()
        setVideoTrackEnabled(false)
        // The surface went away with its last frame, so the next attach starts from nothing: the
        // cover has to come back rather than sit behind an empty texture.
        if (state.videoReady) publish(state.copy(videoReady = false))
    }

    private fun setVideoTrackEnabled(enabled: Boolean) {
        val parameters = player.trackSelectionParameters
        if (parameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == enabled) {
            player.trackSelectionParameters = parameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
                .build()
        }
        videoTrackEnabled = enabled
    }

    fun isPlayingLocalFile(dirName: String, relativePath: String): Boolean {
        val local = currentLocalMedia ?: return false
        return local.dirName == dirName && local.relativePath == relativePath
    }

    /**
     * Builds the source for one queue entry.
     *
     * Downloaded tracks are read straight from local storage (bypassing both network and the
     * 512 MiB LRU cache). For streamed entries, the backend labels every file `audio/mpeg`, so
     * video containers are named explicitly from the file extension.
     */
    private fun mediaSourceFor(item: AudioPlayItem, forceRemote: Boolean = false): MediaSource {
        val local = if (forceRemote) null else offlineResolver?.resolvePlayableMedia(item)
        if (local != null) {
            activeLocalMedia[item.downloadKey] = local
            val mediaItem = MediaItem.Builder()
                .setUri(local.mediaUri)
                .apply {
                    if (local.isVideo || item.isVideoSource) {
                        videoMimeTypeForExtension(local.formatExtension)?.let(::setMimeType)
                            ?: item.videoMimeType()?.let(::setMimeType)
                    }
                }
                .build()
            return localSourceFactory.createMediaSource(mediaItem)
        }
        activeLocalMedia.remove(item.downloadKey)
        if (!item.isVideoSource) {
            return audioSourceFactory.createMediaSource(MediaItem.fromUri(item.mediaStreamUrl))
        }
        val mediaItem = MediaItem.Builder()
            .setUri(item.mediaStreamUrl)
            .apply { item.videoMimeType()?.let(::setMimeType) }
            .build()
        return videoSourceFactory.createMediaSource(mediaItem)
    }

    fun start(
        newItems: List<AudioPlayItem>,
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean = true,
    ) {
        if (newItems.isEmpty()) return
        if (state.item == null) readerControlsVisible = true
        val requestedItems = newItems.distinctBy { it.mediaStreamUrl }
        val targetIndex = startIndex.coerceIn(requestedItems.indices)
        val generation = ++startGeneration
        stopPlaybackRetry()
        playbackRetryCount = 0
        localFallbackTriedKeys.clear()
        recordHistory()
        // A caller that knows better keeps the position it asked for: the history screen opening a
        // specific entry, or a quality switch carrying the live position across. Every other entry
        // point — playlist, quick sheet, work details, the skip controls — passes 0 and means
        // "pick this track up where I left it".
        val resolvedStartPositionMs = startPositionMs.takeIf { it > 0 }
            ?: resumePositionFor(requestedItems[targetIndex])

        val hasLocalTarget = offlineResolver?.resolvePlayableMedia(requestedItems[targetIndex]) != null
        if (!hasLocalTarget && requestedItems[targetIndex].needsLegacyStreamResolution()) {
            player.stop()
            player.clearMediaItems()
            items = requestedItems
            // player.stop() reset currentPosition to 0, so the position has to be carried over
            // explicitly: it is where beginPlayback will resume, and reading it back from the
            // state later would otherwise restart the track from the beginning.
            updateCurrentItem(
                targetIndex,
                loading = true,
                positionMs = resolvedStartPositionMs.coerceAtLeast(0),
            )
            startProgressLoop()
            scope.launch {
                val resolvedItems = runCatching {
                    resolveLegacyWorkStreams(requestedItems, targetIndex)
                }.getOrDefault(requestedItems)
                if (generation != startGeneration) return@launch
                beginPlayback(resolvedItems, targetIndex, resolvedStartPositionMs, playWhenReady)
            }
            return
        }

        beginPlayback(requestedItems, targetIndex, resolvedStartPositionMs, playWhenReady)
    }

    /** Where [item] was last left, or the start of the track when there is nothing to resume. */
    private fun resumePositionFor(item: AudioPlayItem?): Long {
        return item?.let { historyStore.resumePositionMs(it) } ?: 0L
    }

    /**
     * Moves the track that just became current back to where it was last left.
     *
     * Only for playback that moved on by itself: ExoPlayer starts such a track from its beginning,
     * so a half-heard track would otherwise restart every time the one before it ran out. The skip
     * controls and [start] place the position themselves, and must not be second-guessed here.
     */
    private fun resumeCurrentTrack() {
        val positionMs = resumePositionFor(state.item)
        if (positionMs <= 0) return
        player.seekTo(player.currentMediaItemIndex, positionMs)
        // ExoPlayer applies the seek on its internal thread, so currentPosition still reads as the
        // old one here: without this the bar and the notification snap back to 0 for a moment.
        publish(state.copy(positionMs = positionMs))
    }

    fun cycleAudioQuality() {
        setAudioQuality(state.audioQuality.next())
    }

    fun setAudioQuality(quality: AudioQualityMode) {
        if (quality == state.audioQuality) return
        basePreferences.audioQuality.set(quality.preferenceValue)
        publish(state.copy(audioQuality = quality))

        val current = state.item ?: return
        if (currentLocalMedia != null) return
        val workId = current.workId
        val work = current.toWorkSnapshot()
        val oldIndex = player.currentMediaItemIndex
        val oldPosition = player.currentPosition.coerceAtLeast(0)
        val playWhenReady = player.playWhenReady
        val generation = startGeneration

        scope.launch {
            val nodes = runCatching { api.fetchTracks(workId) }
                .onFailure { logcat(LogPriority.WARN, it) { "Failed to reload audio tracks for quality $quality" } }
                .getOrNull()
                ?: return@launch
            if (generation != startGeneration || state.item?.workId != workId) return@launch
            val rebuiltItems = replaceWorkTracks(
                existingItems = items,
                workId = workId,
                refreshedTracks = nodes.buildAudioTrackCatalog(work, quality).tracks,
            )
            if (rebuiltItems.isEmpty() || generation != startGeneration) return@launch
            start(
                newItems = rebuiltItems,
                startIndex = oldIndex.coerceIn(rebuiltItems.indices),
                startPositionMs = oldPosition,
                playWhenReady = playWhenReady,
            )
        }
    }

    private fun beginPlayback(
        newItems: List<AudioPlayItem>,
        startIndex: Int,
        startPositionMs: Long,
        playWhenReady: Boolean = true,
    ) {
        items = newItems
        applyVolumeProtection()
        applyRepeatMode()
        player.setMediaSources(
            items.map { mediaSourceFor(it) },
            startIndex,
            startPositionMs.coerceAtLeast(0),
        )
        updateCurrentItem(startIndex, loading = true)
        player.prepare()
        player.playWhenReady = playWhenReady
        markBufferingStarted()
        startProgressLoop()
    }

    private suspend fun resolveLegacyWorkStreams(
        requestedItems: List<AudioPlayItem>,
        targetIndex: Int,
    ): List<AudioPlayItem> {
        val target = requestedItems[targetIndex]
        val nodes = api.fetchTracks(target.workId)
        return withContext(Dispatchers.Default) {
            val refreshedTracks = nodes.buildAudioTrackCatalog(target.toWorkSnapshot(), state.audioQuality).tracks
            replaceWorkTracks(requestedItems, target.workId, refreshedTracks)
        }
    }

    private fun replaceWorkTracks(
        existingItems: List<AudioPlayItem>,
        workId: Long,
        refreshedTracks: List<AudioPlayItem>,
    ): List<AudioPlayItem> {
        val replacements = refreshedTracks
            .groupBy { it.trackTitle }
            .mapValues { (_, tracks) -> ArrayDeque(tracks) }
        return existingItems.map { item ->
            if (item.workId == workId) {
                replacements[item.trackTitle]?.removeFirstOrNull() ?: item
            } else {
                item
            }
        }
    }

    fun togglePlay() {
        if (player.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        if (player.isPlaying) return
        // Nothing is loaded yet, even though the UI and the media session already show a track:
        // it was only restored from history, or its stream address is still being resolved.
        // Loading it has to happen here and not just behind the in-app button, because the media
        // session (notification, lock screen, headset) calls [play] directly and used to be
        // silently dropped on that branch.
        if (!startIfNothingLoaded()) return
        applyVolumeProtection()
        if (player.playerError != null || player.playbackState == Player.STATE_IDLE) player.prepare()
        if (player.playbackState == Player.STATE_ENDED) {
            // ExoPlayer stays parked at the end once a track has finished, so resume from the top.
            player.seekTo(0)
        }
        player.play()
    }

    fun pause() {
        if (player.isPlaying) player.pause()
    }

    fun seekTo(ms: Long) {
        val duration = currentDuration()
        val target = (if (duration > 0) ms.coerceIn(0, duration) else ms.coerceAtLeast(0))
        if (player.mediaItemCount > 0) {
            player.seekTo(target)
        }
        // ExoPlayer applies the seek on its internal thread, so currentPosition is still the old
        // one here: publishing it would snap the thumb back until the progress loop catches up.
        publish(state.copy(positionMs = target))
        recordHistory()
    }

    fun seekBy(deltaMs: Long) {
        seekTo(player.currentPosition + deltaMs)
    }

    fun next() = skipBy(step = 1)

    fun previous() = skipBy(step = -1)

    /**
     * Steps through the queue by [step], wrapping around at either end: from the last track the
     * next button goes to the first one, and from the first track the previous button goes to the
     * last one. Skipping never replays the track it was pressed on.
     *
     * The target index is worked out here instead of being left to ExoPlayer's own skip, because
     * that one follows the repeat mode rather than the queue: in single-track repeat "next"
     * replays the track it is already on, and at the end of the queue the press is silently
     * dropped. Neither is what the button claims to do. Repeat mode is left to decide what
     * happens when a track runs out on its own, which is the only thing it is about.
     */
    private fun skipBy(step: Int) {
        if (!startIfNothingLoaded(offset = step)) return
        // A queue of one has nowhere to skip to, and wrapping there would replay the track in
        // place — the one thing the button must never do.
        if (items.size <= 1) return
        val current = player.currentMediaItemIndex
            .takeIf { player.mediaItemCount > 0 }
            ?: state.index
        val target = (current + step + items.size) % items.size
        player.seekTo(target, resumePositionFor(items.getOrNull(target)))
        play()
    }

    /**
     * Loads the queue when ExoPlayer has nothing in it yet, and reports whether the caller can
     * carry on with whatever is loaded.
     *
     * Every transport control has to go through this: the media session (notification, lock
     * screen, headset button) calls them directly, and there is a state where the UI and the
     * session both advertise a track while the player is still empty — after [restoreLastSession]
     * rebuilt the state from history, and during the moment a legacy item's stream address is
     * still being resolved. Without this the controls silently did nothing there.
     *
     * [offset] is applied to the current track for the skip controls, so pressing next or previous
     * lands on the intended neighbour even though nothing is loaded yet.
     *
     * Returns false when playback was just started instead, so the caller does not also act on a
     * player that is still empty.
     */
    private fun startIfNothingLoaded(offset: Int = 0): Boolean {
        if (player.mediaItemCount > 0) return true
        val item = state.item ?: return false
        // [items] is the queue handed to start(), which is already known while a legacy item's
        // address is still being resolved. Rebuilding the queue from the current track alone
        // would throw every other track away, so keep it whenever it is there.
        val knownItems = items.takeIf { it.isNotEmpty() } ?: listOf(item)
        val current = knownItems.indexOfFirst { it.mediaStreamUrl == item.mediaStreamUrl }
            .coerceAtLeast(0)
        // Wraps the same way [skipBy] does, so skipping at either end of a queue that is not
        // loaded yet lands where it lands once it is.
        val target = if (knownItems.size > 1) {
            (current + offset + knownItems.size) % knownItems.size
        } else {
            current
        }
        // Resume where the state left off when the request could not move anywhere, which is the
        // single-track case; a track that was actually skipped to starts from its beginning.
        val startPosition = if (target == current) state.positionMs else 0L
        start(knownItems, target, startPosition, playWhenReady = true)
        return false
    }

    fun cycleRepeatMode() {
        publish(state.copy(repeatMode = state.repeatMode.next()))
        applyRepeatMode()
    }

    /** Hands the current mode to ExoPlayer, which is what actually replays a track. */
    private fun applyRepeatMode() {
        player.repeatMode = when (state.repeatMode) {
            AudioRepeatMode.OFF -> Player.REPEAT_MODE_OFF
            AudioRepeatMode.ONE -> Player.REPEAT_MODE_ONE
            AudioRepeatMode.ALL -> Player.REPEAT_MODE_ALL
        }
    }

    fun cyclePlaybackSpeed() {
        val currentIndex = PLAYBACK_SPEEDS.indexOfFirst { it == state.playbackSpeed }
        val speed = PLAYBACK_SPEEDS[(currentIndex + 1).mod(PLAYBACK_SPEEDS.size)]
        player.setPlaybackSpeed(speed)
        publish(state.copy(playbackSpeed = speed))
    }

    /**
     * Speeds the picture up while the finger stays down, the way every video player does it.
     *
     * Kept out of the state on purpose: the speed chip shows what the user chose, not the
     * temporary boost, and nothing else needs to react to it.
     */
    fun boostPlaybackSpeed() {
        if (speedBeforeBoost != null) return
        val current = player.playbackParameters.speed
        speedBeforeBoost = current
        val boosted = (current * 2f).coerceAtMost(MAX_BOOST_SPEED)
        player.setPlaybackSpeed(boosted)
        publish(state.copy(boostedSpeed = boosted))
    }

    /** Puts the chosen speed back when the finger lifts. */
    fun restorePlaybackSpeed() {
        val previous = speedBeforeBoost ?: return
        speedBeforeBoost = null
        player.setPlaybackSpeed(previous)
        publish(state.copy(boostedSpeed = null))
    }

    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndsAt = 0L
        if (minutes == null) {
            publish(state.copy(sleepTimerRemainingMs = 0))
            return
        }
        val durationMs = minutes * 60_000L
        sleepTimerEndsAt = SystemClock.elapsedRealtime() + durationMs
        publish(state.copy(sleepTimerRemainingMs = durationMs))
        sleepTimerJob = scope.launch {
            delay(durationMs)
            player.pause()
            sleepTimerEndsAt = 0L
            publish(state.copy(sleepTimerRemainingMs = 0))
        }
    }

    fun setMediaVolume(volume: Int) {
        val manager = audioManager ?: return
        val snapshot = readSystemVolume()
        if (snapshot.isFixed) return
        val target = volume.coerceIn(0, snapshot.maximum)
        volumeProtectionVerificationJob?.cancel()
        volumeProtectionVerificationJob = null
        runCatching {
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
        player.volume = 1f
        if (player.mediaItemCount > 0) {
            volumeProtectionApplied = true
            lastActiveAt = SystemClock.elapsedRealtime()
        } else {
            volumeProtectionApplied = false
            lastActiveAt = 0L
        }
        refreshSystemVolume()
    }

    fun refreshSystemVolume() {
        refreshSystemVolume(notifyService = false)
    }

    fun showReaderControls() {
        if (state.item != null) readerControlsVisible = true
    }

    fun hideReaderControls() {
        readerControlsVisible = false
    }

    /**
     * Says whether the full player screen is the page being read, so the floating subtitles know
     * when to stay out of the way. Only that one page hides them; everything else shows them.
     */
    fun notifyPlayerScreenVisibility(visible: Boolean) {
        playerScreenVisible = visible
    }

    fun release() {
        startGeneration++
        stopProgressLoop()
        stopSubtitleLoad()
        clearBufferingState()
        stopPlaybackRetry()
        setBecomingNoisyReceiverRegistered(false)
        recordHistory()
        player.stop()
        player.clearMediaItems()
        player.volume = 1f
        player.setPlaybackSpeed(1f)
        items = emptyList()
        activeLocalMedia.clear()
        currentLocalMedia = null
        localFallbackTriedKeys.clear()
        flushDeferredLocalDeletes()
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndsAt = 0L
        volumeProtectionVerificationJob?.cancel()
        volumeProtectionVerificationJob = null
        speedBeforeBoost = null
        lastPeriodicHistoryAt = 0L
        volumeProtectionApplied = false
        lastActiveAt = 0L
        readerControlsVisible = false
        publish(
            AudioPlayerState(
                audioQuality = AudioQualityMode.fromPreference(basePreferences.audioQuality.get()),
            ),
        )
        refreshSystemVolume(notifyService = false)
    }

    private fun updateCurrentItem(
        index: Int,
        loading: Boolean = state.isLoading,
        positionMs: Long = player.currentPosition.coerceAtLeast(0),
    ) {
        val item = items.getOrNull(index) ?: return
        val previousLocal = currentLocalMedia
        val nextLocal = activeLocalMedia[item.downloadKey]
        currentLocalMedia = nextLocal
        if (previousLocal != null && previousLocal != nextLocal) {
            flushDeferredLocalDeletes()
        }
        // READY lands here on every re-prepare, and a re-prepare is what a surface hand-off
        // causes. Resetting the picture's state on each of those put the cover back over a
        // playing video, so it is only reset when the track itself changes.
        val sameItem = state.item?.mediaStreamUrl == item.mediaStreamUrl
        publish(
            state.copy(
                item = item,
                isLoading = loading,
                positionMs = positionMs,
                bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0),
                durationMs = currentDuration().takeIf { it > 0 } ?: item.durationMs,
                error = null,
                // Both skip buttons walk the whole queue and wrap around, so they are either
                // available throughout or not at all. That keeps them out of the state of the
                // track being played, which is what made the next button vanish part-way through
                // a session and shift the buttons that were left.
                hasPrevious = items.size > 1,
                hasNext = items.size > 1,
                index = index,
                totalCount = items.size,
                // Optimistic, and corrected by onTracksChanged a moment later: the page should not
                // collapse back to the cover and grow again on every advance, and a file whose name
                // promises a picture is right far more often than not.
                hasVideo = nextLocal?.isVideo ?: item.isVideoSource,
                videoReady = if (sameItem) state.videoReady else false,
                videoUnsupported = if (sameItem) state.videoUnsupported else false,
            ),
        )
        loadSubtitles(item)
    }

    private fun currentDuration(): Long {
        return player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
    }

    /**
     * Fetches and parses the transcript of [item].
     *
     * Subtitles belong to the track rather than to a screen: the floating subtitle window has to
     * keep following playback after the player screen is gone, so the controller owns them.
     * Requests are keyed by the subtitle URLs, so re-entering the same track (or any of the
     * repeated [updateCurrentItem] calls playback makes) reuses what is already loaded.
     *
     * These updates never reach the notification: nothing there shows the transcript, and the
     * two extra rebuilds per track would be pure overhead.
     */
    private fun loadSubtitles(item: AudioPlayItem, force: Boolean = false) {
        val key = item.subtitleKey
        if (!force && subtitleRequestKey == key) return
        subtitleJob?.cancel()
        subtitleJob = null
        subtitleRequestKey = key
        val remoteUrl = item.subtitleUrl
            ?.takeIf { it.isNotBlank() && !it.startsWith(LOCAL_SUBTITLE_SCHEME) }
        if (remoteUrl == null && offlineResolver == null) {
            publish(
                state.copy(lyrics = emptyList(), subtitleState = AudioSubtitleState.NOT_AVAILABLE),
                notifyService = false,
            )
            return
        }
        if (remoteUrl != null) {
            publish(
                state.copy(lyrics = emptyList(), subtitleState = AudioSubtitleState.LOADING),
                notifyService = false,
            )
        }
        subtitleJob = scope.launch {
            try {
                val localSubtitle = withIOContext { offlineResolver?.readLocalSubtitle(item) }
                if (localSubtitle != null) {
                    val parsed = withContext(Dispatchers.Default) {
                        SubtitleParser.parse(localSubtitle.first, localSubtitle.second)
                    }
                    publishSubtitleResult(parsed)
                    return@launch
                }
                if (remoteUrl == null) {
                    publish(
                        state.copy(lyrics = emptyList(), subtitleState = AudioSubtitleState.NOT_AVAILABLE),
                        notifyService = false,
                    )
                    return@launch
                }
                val parsed = withIOContext {
                    val content = api.fetchSubtitle(remoteUrl, item.subtitleFallbackUrl)
                    SubtitleParser.parse(content, remoteUrl)
                }
                publishSubtitleResult(parsed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                publish(
                    state.copy(lyrics = emptyList(), subtitleState = AudioSubtitleState.ERROR),
                    notifyService = false,
                )
            }
        }
    }

    private fun publishSubtitleResult(parsed: List<LyricLine>) {
        publish(
            state.copy(
                lyrics = parsed,
                subtitleState = if (parsed.isEmpty()) {
                    AudioSubtitleState.EMPTY
                } else {
                    AudioSubtitleState.READY
                },
            ),
            notifyService = false,
        )
    }

    private fun flushDeferredLocalDeletes() {
        val resolver = offlineResolver ?: return
        scope.launch {
            withIOContext {
                resolver.flushDeferredDeletes { dirName, relativePath ->
                    isPlayingLocalFile(dirName, relativePath)
                }
            }
        }
    }

    /** Loads the current track's subtitles when they are not already loaded or in flight. */
    fun ensureSubtitlesLoaded() {
        state.item?.let { loadSubtitles(it) }
    }

    /** Re-runs the subtitle request after a failure, from the retry button on the player screen. */
    fun retrySubtitles() {
        state.item?.let { loadSubtitles(it, force = true) }
    }

    private fun stopSubtitleLoad() {
        subtitleJob?.cancel()
        subtitleJob = null
        subtitleRequestKey = null
    }

    private fun publish(newState: AudioPlayerState, notifyService: Boolean = true) {
        state = newState
        if (notifyService) onStateChanged?.invoke(newState)
    }

    private fun startProgressLoop() {
        stopProgressLoop()
        progressJob = scope.launch {
            while (isActive) {
                delay(PROGRESS_INTERVAL_MS)
                if (player.mediaItemCount == 0) continue
                val duration = currentDuration()
                val volume = readSystemVolume()
                syncPlayerVolumeWithSystem(volume)
                publish(
                    state.copy(
                        positionMs = player.currentPosition.coerceAtLeast(0),
                        bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0),
                        durationMs = duration.takeIf { it > 0 } ?: state.item?.durationMs ?: 0,
                        sleepTimerRemainingMs = if (sleepTimerEndsAt > 0) {
                            (sleepTimerEndsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0)
                        } else {
                            0
                        },
                        mediaVolume = volume.current,
                        maxMediaVolume = volume.maximum,
                        isMediaVolumeFixed = volume.isFixed,
                    ),
                    notifyService = false,
                )
                checkBufferingTimeout(SystemClock.elapsedRealtime())
                // Ticked every loop, playing or not: a pause has to be seen by the tracker, or the
                // time spent paused would be counted as listening on the next playing tick.
                val now = SystemClock.elapsedRealtime()
                val playing = player.isPlaying
                reportListenMilestones(now, playing)
                if (playing) {
                    lastActiveAt = now
                    if (now - lastPeriodicHistoryAt >= PERIODIC_HISTORY_INTERVAL_MS) {
                        recordHistory()
                        lastPeriodicHistoryAt = now
                    }
                }
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun markBufferingStarted() {
        if (bufferingStartedAt == 0L) bufferingStartedAt = SystemClock.elapsedRealtime()
    }

    private fun clearBufferingState() {
        bufferingStartedAt = 0L
    }

    private fun checkBufferingTimeout(now: Long) {
        if (bufferingStartedAt == 0L || player.playbackState != Player.STATE_BUFFERING) {
            return
        }
        // A video work is a single file that can be a gigabyte, with its index at the end: the
        // first frame takes a tail request the player has to make before it can even start.
        val timeoutMs = if (state.hasVideo && !state.videoReady) {
            VIDEO_STARTUP_TIMEOUT_MS
        } else {
            BUFFERING_TIMEOUT_MS
        }
        if (now - bufferingStartedAt < timeoutMs) {
            return
        }

        clearBufferingState()
        if (state.hasVideo) {
            // Unlike a song, a slow video is worth waiting for: skipping it would quietly drop the
            // track the user opened. Report the wait and let the load keep running.
            publish(
                state.copy(
                    isLoading = false,
                    error = context.stringResource(MR.strings.audio_buffer_timeout),
                ),
            )
            return
        }
        if (canAdvanceToAnotherTrack()) {
            seekToIndex(player.currentMediaItemIndex + 1)
            player.play()
            markBufferingStarted()
        } else {
            player.stop()
            publish(
                state.copy(
                    isLoading = false,
                    isPlaying = false,
                    error = context.stringResource(MR.strings.audio_buffer_timeout),
                ),
            )
        }
    }

    /**
     * Whether playback is allowed to move on to a *different* track of the queue.
     *
     * ExoPlayer's own hasNextMediaItem() answers from the repeat mode rather than from the queue,
     * so it is true under either repeat mode even though the "next" item is one the player is
     * already going to come back to. That is right for a transport control and wrong for a
     * give-up path: both callers here have to end somewhere, and would otherwise re-enter
     * themselves forever on the same broken track — a buffer timeout restarting the track that
     * just timed out, every twenty seconds, with the error never reaching the screen.
     */
    private fun canAdvanceToAnotherTrack(): Boolean {
        if (player.repeatMode != Player.REPEAT_MODE_OFF) return false
        return player.mediaItemCount > 1 && player.currentMediaItemIndex < player.mediaItemCount - 1
    }

    /**
     * Jumps to [index] without going through ExoPlayer's skip, for the same reason [skipBy]
     * does not: the skip follows the repeat mode, and a give-up path has to land somewhere else.
     */
    private fun seekToIndex(index: Int) {
        val target = index.coerceIn(0, (player.mediaItemCount - 1).coerceAtLeast(0))
        player.seekTo(target, 0)
    }

    private fun retryOrSkipPlayback(error: PlaybackException) {
        val expectedUri = player.currentMediaItem?.localConfiguration?.uri
        if (error.isTransientNetworkError() && playbackRetryCount < MAX_PLAYBACK_RETRIES) {
            playbackRetryCount++
            val retryDelayMs = PLAYBACK_RETRY_BASE_DELAY_MS * (1L shl (playbackRetryCount - 1))
            publish(state.copy(isLoading = true, isPlaying = false, error = null))
            stopPlaybackRetry()
            playbackRetryJob = scope.launch {
                delay(retryDelayMs)
                if (player.currentMediaItem?.localConfiguration?.uri != expectedUri) return@launch
                player.prepare()
                player.play()
                markBufferingStarted()
            }
            return
        }

        if (canAdvanceToAnotherTrack()) {
            seekToIndex(player.currentMediaItemIndex + 1)
            player.prepare()
            player.play()
            markBufferingStarted()
            return
        }

        publish(
            state.copy(
                isLoading = false,
                isPlaying = false,
                error = error.errorCodeName,
            ),
        )
    }

    private fun stopPlaybackRetry() {
        playbackRetryJob?.cancel()
        playbackRetryJob = null
    }

    /**
     * Re-resolves the current work once when its stream has simply stopped answering.
     *
     * A resolve step now reads a tree that can be up to `AudioTrackCache.MAX_AGE` old, so a track
     * can be handed an address the backend has since replaced. That is the one failure a retry
     * cannot fix by repeating itself: every attempt would rebuild the same address from the same
     * tree. Dropping the tree and asking again is the only way out, and it keeps the track the user
     * asked for instead of moving them on to the next one.
     *
     * Only for a response that says the address is gone — 404/410, and 403 once a signed URL has
     * expired. Transport failures and server errors are [retryOrSkipPlayback]'s business: those are
     * the backend being unavailable, not the tree being wrong, and re-resolving would only add a
     * request to a call that is already going to be retried.
     *
     * Returns false when this was not that kind of failure, so the caller carries on as before.
     */
    private fun recoverFromStaleTrackTree(error: PlaybackException): Boolean {
        val item = state.item ?: return false
        if (playbackRetryCount > 0) return false
        val responseCode = error.responseCodeOrNull() ?: return false
        if (responseCode !in GONE_RESPONSE_CODES) return false

        // Only worth another resolve when the address came from a tree that may have been reused:
        // one that was fetched for this very start has already failed on its own merits, and asking
        // again would repeat that failure instead of fixing it.
        if (!api.invalidateTracks(item.workId)) return false
        playbackRetryCount++
        publish(state.copy(isLoading = true, isPlaying = false, error = null))
        val startIndex = player.currentMediaItemIndex
        // Read the position off the state rather than the player: the player has just failed and
        // has nothing to report, while the progress loop has been publishing where the track was.
        val startPositionMs = state.positionMs.coerceAtLeast(0)
        val playWhenReady = player.playWhenReady
        val generation = startGeneration
        scope.launch {
            // No URI guard here, unlike the retry above: the point of this path is that the address
            // may come back different, and a resolve that lands on the same one is still the answer
            // worth acting on — the tree behind it has been replaced since.
            val resolvedItems = runCatching {
                resolveLegacyWorkStreams(items.takeIf { it.isNotEmpty() } ?: listOf(item), startIndex)
            }.getOrNull()
            if (generation != startGeneration) return@launch
            if (resolvedItems.isNullOrEmpty()) {
                retryOrSkipPlayback(error)
                return@launch
            }
            beginPlayback(resolvedItems, startIndex, startPositionMs, playWhenReady)
        }
        return true
    }

    /** The status of the failing request, or null when the request never got one. */
    private fun PlaybackException.responseCodeOrNull(): Int? {
        var current: Throwable? = cause
        while (current != null) {
            if (current is HttpDataSource.InvalidResponseCodeException) return current.responseCode
            current = current.cause
        }
        return null
    }

    private fun PlaybackException.isTransientNetworkError(): Boolean {
        var current: Throwable? = cause
        var hasIoCause = false
        while (current != null) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return current.responseCode == 408 || current.responseCode == 429 || current.responseCode in 500..599
            }
            if (current is IOException) hasIoCause = true
            current = current.cause
        }
        return hasIoCause
    }

    private fun AudioPlayItem.needsLegacyStreamResolution(): Boolean {
        return mediaStreamUrl.isLegacyRawStream() ||
            mediaStreamUrl.isLowQualityStream() ||
            subtitleUrl.isLegacySubtitleDownload()
    }

    private fun String.isLegacyRawStream(): Boolean {
        return startsWith(LEGACY_RAW_STREAM_PREFIX, ignoreCase = true)
    }

    private fun String.isLowQualityStream(): Boolean {
        return startsWith(LOW_QUALITY_STREAM_PREFIX, ignoreCase = true)
    }

    private val AudioPlayItem.subtitleKey: String
        get() = "$downloadKey|$subtitleUrl|$subtitleFallbackUrl"

    private fun String?.isLegacySubtitleDownload(): Boolean {
        return this != null &&
            startsWith(LEGACY_RAW_STREAM_PREFIX, ignoreCase = true) &&
            contains("/media/download/", ignoreCase = true)
    }

    private fun applyVolumeProtection() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastActiveAt >= VOLUME_PROTECTION_IDLE_WINDOW_MS) {
            volumeProtectionApplied = false
        }
        if (hasHeadphones()) {
            volumeProtectionVerificationJob?.cancel()
            volumeProtectionVerificationJob = null
            player.volume = 1f
            volumeProtectionApplied = false
        } else if (!volumeProtectionApplied) {
            val systemVolumeLowered = lowerSystemMediaVolumeForSafety()
            player.volume = if (systemVolumeLowered) 1f else SAFE_FALLBACK_PLAYER_VOLUME
            volumeProtectionApplied = true
            showHeadphonesWarning()
            scheduleVolumeProtectionVerification()
        }
        lastActiveAt = now
        refreshSystemVolume(notifyService = false)
    }

    private fun lowerSystemMediaVolumeForSafety(): Boolean {
        val audioManager = audioManager ?: return false
        return runCatching {
            val minimumVolume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
            } else {
                0
            }
            val safeVolume = maxOf(minimumVolume, 1)
                .coerceAtMost(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (currentVolume > safeVolume) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, safeVolume, 0)
            }
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) <= safeVolume
        }.getOrDefault(false)
    }

    private fun scheduleVolumeProtectionVerification() {
        volumeProtectionVerificationJob?.cancel()
        volumeProtectionVerificationJob = scope.launch {
            VOLUME_PROTECTION_VERIFY_DELAYS_MS.forEach { delayMs ->
                delay(delayMs)
                if (hasHeadphones()) {
                    player.volume = 1f
                    volumeProtectionApplied = false
                    return@launch
                }
                val systemVolumeLowered = lowerSystemMediaVolumeForSafety()
                player.volume = if (systemVolumeLowered) 1f else SAFE_FALLBACK_PLAYER_VOLUME
                volumeProtectionApplied = true
            }
        }
    }

    private fun hasHeadphones(): Boolean {
        val audioManager = audioManager ?: return false
        return runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY,
                    -> true
                    else -> false
                }
            }
        }.getOrDefault(false)
    }

    private fun setBecomingNoisyReceiverRegistered(registered: Boolean) {
        if (becomingNoisyRegistered == registered) return
        becomingNoisyRegistered = registered
        runCatching {
            if (registered) {
                val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.registerReceiver(becomingNoisyReceiver, filter)
                }
            } else {
                context.unregisterReceiver(becomingNoisyReceiver)
            }
        }
    }

    private fun showHeadphonesWarning() {
        headphonesWarningToast?.cancel()
        headphonesWarningToast = Toast.makeText(
            context,
            context.stringResource(MR.strings.audio_headphones_warning),
            Toast.LENGTH_SHORT,
        ).also { it.show() }
    }

    private fun refreshSystemVolume(notifyService: Boolean) {
        val volume = readSystemVolume()
        publish(
            state.copy(
                mediaVolume = volume.current,
                maxMediaVolume = volume.maximum,
                isMediaVolumeFixed = volume.isFixed,
            ),
            notifyService = notifyService,
        )
    }

    private fun readSystemVolume(): SystemVolume {
        val manager = audioManager ?: return SystemVolume(current = 0, maximum = 1, isFixed = true)
        return runCatching {
            val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            SystemVolume(
                current = manager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maximum),
                maximum = maximum,
                isFixed = manager.isVolumeFixed,
            )
        }.getOrDefault(SystemVolume(current = 0, maximum = 1, isFixed = true))
    }

    private fun syncPlayerVolumeWithSystem(volume: SystemVolume) {
        if (player.volume >= 1f) return
        val headphonesConnected = hasHeadphones()
        val userChangedSystemVolume = volume.current != state.mediaVolume
        if (!headphonesConnected && !userChangedSystemVolume) return
        volumeProtectionVerificationJob?.cancel()
        volumeProtectionVerificationJob = null
        player.volume = 1f
        volumeProtectionApplied = !headphonesConnected
    }

    /**
     * Reports how deep this listen has gone, once per milestone.
     *
     * The backend keys its profile by the account's recommender UUID, so a milestone sent while
     * signed out would build a second profile nobody reads. Those ticks still advance the tracker
     * and the milestone is dropped, which keeps a later sign-in from replaying the backlog of a
     * listen that had already happened.
     */
    private fun reportListenMilestones(nowMs: Long, playing: Boolean) {
        val workId = state.item?.workId
        val due = feedbackTracker.onTick(workId, workId?.let(::workTotalMs) ?: 0L, nowMs, playing)
        if (workId == null || due.isEmpty()) return
        if (basePreferences.audioAuthToken.get().isBlank()) {
            logcat(LogPriority.DEBUG) { "Audio listen feedback skipped: signed out" }
            return
        }
        val uuid = basePreferences.recommenderUuid()
        due.forEach { milestone ->
            scope.launch {
                try {
                    api.sendFeedback(milestone.wireValue, uuid, workId)
                    logcat(LogPriority.DEBUG) { "Audio listen feedback sent: ${milestone.wireValue} $workId" }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.DEBUG, e) { "Audio listen feedback failed" }
                }
            }
        }
    }

    /**
     * The length of the whole work [workId], summed from the queue.
     *
     * The percentage milestones are a share of the work rather than of the track: a five-track work
     * would otherwise report "heard it out" once per track.
     */
    private fun workTotalMs(workId: Long): Long {
        var total = 0L
        for (item in items) {
            if (item.workId == workId) total += item.durationMs
        }
        return total
    }

    private fun recordHistory() {
        val item = state.item ?: return
        historyStore.upsert(
            AudioHistoryEntry(
                item = item,
                positionMs = state.positionMs,
                lastPlayedAt = System.currentTimeMillis(),
            ),
        )
    }

    private inner class PlayerListener : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            stopPlaybackRetry()
            playbackRetryCount = 0
            recordHistory()
            updateCurrentItem(
                player.currentMediaItemIndex,
                loading = player.playbackState == Player.STATE_IDLE ||
                    player.playbackState == Player.STATE_BUFFERING,
            )
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                resumeCurrentTrack()
            }
            markBufferingStarted()
        }

        /**
         * Settles what the optimistic guess in [updateCurrentItem] got wrong.
         *
         * An `.mp4` can be a sound file, and a container can carry a codec this device has no
         * decoder for. Both are only known once the media has been read, and both have to fold
         * back to the cover rather than leave a black rectangle behind.
         */
        override fun onTracksChanged(tracks: Tracks) {
            val video = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            // A surface hand-off re-prepares the renderer, and the tracks go empty while that
            // happens. Folding the page back to the cover for those frames is what made the
            // picture look frozen, so "there is no video" is only believed once the player is
            // ready to say so.
            val settled = player.playbackState == Player.STATE_READY
            val declared = state.item?.isVideoSource == true
            val hasVideo = when {
                video != null -> true
                // With the video track switched off the group can be missing from the tracks
                // entirely — the reader and the background both run that way. That says nothing
                // about the file, and the name is the only thing that still knows.
                !videoTrackEnabled -> declared
                !settled -> state.hasVideo
                else -> false
            }
            publish(
                state.copy(
                    hasVideo = hasVideo,
                    videoUnsupported = video != null && !video.isSupported,
                ),
            )
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            // The size is reported before rotation metadata is applied, so a phone video shot in
            // portrait arrives as a landscape one.
            val rotated = if (videoSize.unappliedRotationDegrees % 180 == 90) 1f / ratio else ratio
            if (rotated.isFinite() && rotated > 0f) {
                publish(state.copy(videoAspectRatio = rotated))
            }
        }

        override fun onRenderedFirstFrame() {
            if (!state.videoReady) publish(state.copy(videoReady = true))
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    publish(state.copy(isLoading = true, error = null))
                    markBufferingStarted()
                }
                Player.STATE_READY -> {
                    clearBufferingState()
                    stopPlaybackRetry()
                    playbackRetryCount = 0
                    updateCurrentItem(player.currentMediaItemIndex, loading = false)
                    recordHistory()
                }
                Player.STATE_ENDED -> {
                    clearBufferingState()
                    publish(
                        state.copy(
                            isLoading = false,
                            isPlaying = false,
                            positionMs = state.durationMs,
                        ),
                    )
                    recordHistory()
                }
                Player.STATE_IDLE -> clearBufferingState()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publish(
                state.copy(
                    isPlaying = isPlaying,
                    isLoading = state.isLoading && !isPlaying,
                ),
            )
            recordHistory()
            // Only worth watching for the headphones being pulled out while audio is audible.
            setBecomingNoisyReceiverRegistered(isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            clearBufferingState()
            logcat(LogPriority.ERROR, error) { "Audio playback failed for ${state.item?.trackTitle}" }
            // Local file may have been removed externally; drop stale index and fall back to remote stream.
            if (recoverFromMissingLocalFile(error)) return
            // A picture this device cannot decode must not cost the user the sound of the track.
            // This runs before anything that could skip the entry, which is what the generic path
            // would do to a codec failure.
            if (recoverFromVideoCodecFailure(error)) return
            // Stale-tree recovery is tried first and only once: it is a fix, whereas the path below
            // either retries the same address or moves the user on to another track.
            if (recoverFromStaleTrackTree(error)) return
            retryOrSkipPlayback(error)
        }
    }

    private fun recoverFromMissingLocalFile(error: PlaybackException): Boolean {
        if (currentLocalMedia == null) return false
        val item = state.item ?: return false
        if (!error.hasIoCause()) return false
        if (!localFallbackTriedKeys.add(item.downloadKey)) return false

        activeLocalMedia.remove(item.downloadKey)
        currentLocalMedia = null
        scope.launch {
            withIOContext {
                offlineResolver?.onLocalPlaybackMissing(item)
            }
        }

        if (!item.mediaStreamUrl.startsWith("http", ignoreCase = true)) {
            return false
        }
        val index = player.currentMediaItemIndex
        if (index !in 0 until player.mediaItemCount) return false
        val startPositionMs = state.positionMs.coerceAtLeast(0)
        val playWhenReady = player.playWhenReady
        player.removeMediaItem(index)
        player.addMediaSource(index, mediaSourceFor(item, forceRemote = true))
        player.seekTo(index, startPositionMs)
        publish(state.copy(isLoading = true, error = null))
        player.prepare()
        player.playWhenReady = playWhenReady
        markBufferingStarted()
        return true
    }

    private fun PlaybackException.hasIoCause(): Boolean {
        var current: Throwable? = cause
        while (current != null) {
            if (current is IOException) return true
            current = current.cause
        }
        return false
    }

    /**
     * Drops the picture and keeps the sound when the video renderer is what failed.
     *
     * Returns false for every other failure, so the ordinary retry and skip paths still see it.
     * Runs at most once per address: re-preparing a file whose codec is missing would fail the
     * same way forever, and the point of the fallback is to end up playing something.
     */
    private fun recoverFromVideoCodecFailure(error: PlaybackException): Boolean {
        val cause = error as? ExoPlaybackException ?: return false
        if (cause.type != ExoPlaybackException.TYPE_RENDERER) return false
        // The renderer reports the format it choked on; a sound failure must keep its own path.
        if (cause.rendererFormat?.sampleMimeType?.startsWith("video/") != true) return false
        val item = state.item ?: return false
        if (videoFallbackUrl == item.mediaStreamUrl) return false
        videoFallbackUrl = item.mediaStreamUrl

        setVideoTrackEnabled(false)
        publish(
            state.copy(
                hasVideo = false,
                videoUnsupported = true,
                videoReady = false,
                isLoading = true,
                error = null,
            ),
        )
        player.prepare()
        player.play()
        return true
    }

    private data class SystemVolume(
        val current: Int,
        val maximum: Int,
        val isFixed: Boolean,
    )

    private companion object {
        const val AUDIO_CACHE_DIRECTORY = "audio_media"
        const val AUDIO_CACHE_MAX_BYTES = 512L * 1024 * 1024
        const val MIN_BUFFER_MS = 10_000
        const val MAX_BUFFER_MS = 60_000
        const val BUFFER_FOR_PLAYBACK_MS = 750
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_500
        const val BUFFERING_TIMEOUT_MS = 20_000L

        /** Longer than [BUFFERING_TIMEOUT_MS]: a video work is one big file with a tail index. */
        const val VIDEO_STARTUP_TIMEOUT_MS = 60_000L
        const val MAX_PLAYBACK_RETRIES = 3
        const val PLAYBACK_RETRY_BASE_DELAY_MS = 500L
        const val MAX_INLINE_HTTP_RETRIES = 2
        const val INLINE_HTTP_RETRY_BACKOFF_MS = 120L
        const val LEGACY_RAW_STREAM_PREFIX = "https://raw.kiko-play-niptan.one/"
        const val LOW_QUALITY_STREAM_PREFIX = "https://fast.kiko-play-niptan.one/"
        const val LOCAL_SUBTITLE_SCHEME = "local-subtitle://"
        const val PROGRESS_INTERVAL_MS = 500L
        const val PERIODIC_HISTORY_INTERVAL_MS = 15_000L
        const val SAFE_FALLBACK_PLAYER_VOLUME = 0.08f
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
        const val VOLUME_PROTECTION_IDLE_WINDOW_MS = 10 * 60 * 1000L
        val VOLUME_PROTECTION_VERIFY_DELAYS_MS = listOf(150L, 500L, 1_000L)
        val PLAYBACK_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

        /** Ceiling for the hold-to-speed-up gesture, so 2× chosen speed cannot become 4×. */
        const val MAX_BOOST_SPEED = 3f
        val RETRYABLE_HTTP_CODES = setOf(408, 429) + (500..599)

        /**
         * Responses that mean the address itself is gone rather than the backend being busy.
         * See [recoverFromStaleTrackTree].
         */
        val GONE_RESPONSE_CODES = setOf(403, 404, 410)

        private var volumeProtectionApplied = false
        private var lastActiveAt = 0L
    }
}

/**
 * Container hint handed to the player for [mediaSourceFor].
 *
 * The address already carries the suffix, but the backend serves every file as `audio/mpeg` and
 * a mirror is free to rewrite the path; naming the container here keeps the extractor choice
 * independent of both.
 */
private fun AudioPlayItem.videoMimeType(): String? = videoMimeTypeForExtension(mediaStreamUrl.fileExtension())

private fun videoMimeTypeForExtension(extension: String): String? = when (extension.lowercase()) {
    "mp4", "m4v", "mov" -> MimeTypes.VIDEO_MP4
    "mkv" -> MimeTypes.VIDEO_MATROSKA
    "webm" -> MimeTypes.VIDEO_WEBM
    else -> null
}
