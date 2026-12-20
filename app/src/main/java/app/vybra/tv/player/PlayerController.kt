/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.vybra.tv.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.vybra.tv.core.AppSettings
import app.vybra.tv.core.BufferPreset
import app.vybra.tv.core.DecoderPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Owns the single [ExoPlayer] instance and everything about switching what it is playing.
 *
 * ## Why one player, reused
 *
 * The obvious implementation of "change channel" is release the player and build a new one.
 * On a low-end TV box that takes long enough that a user pressing channel-up four times in a
 * row can queue four constructions and four teardowns, and the codec ends up in a state where
 * nothing plays until the app is killed. That is the "changing channels too quickly causes
 * streams to fail" class of bug, and it is entirely self-inflicted.
 *
 * Vybra TV keeps exactly one player for the lifetime of its owning playback session and only ever
 * swaps its media item. Requests are debounced, and an in-flight switch is cancelled the moment a
 * newer one arrives, so holding channel-up costs one actual tune — the one the user stopped on.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    context: Context,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient,
    subtitlesEnabled: Boolean = true,
    /**
     * Tunes the player for the guide's muted preview pane: a shallow start buffer so a highlighted
     * channel shows a frame quickly, and a longer switch debounce so scrolling the channel list
     * does not tune to every channel passed over. The full-screen players leave this false and keep
     * the deep buffer that rides out a twitchy IPTV source.
     */
    private val preview: Boolean = false,
    /**
     * Turns the live player into a shallow DVR: a retained back-buffer so the viewer can pause and
     * rewind live TV within the last few minutes. Off by default because holding minutes of video
     * in memory is a real cost on a cheap box; the recording player and preview never set it.
     */
    private val dvr: Boolean = false,
    /**
     * When set, `smb://` media (a recording on a NAS) is read through this source so it plays and
     * seeks in-app. Null for the live/VOD players, which never see an smb URI.
     */
    smbDataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
    /**
     * When set, `optvrec://<id>` media (a recording still being written) is read through this
     * tail-following source so it can be watched while it records. Null everywhere except the
     * recording player.
     */
    growingDataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
    /**
     * Playing a recording that is still being written (watch-while-recording). Playback is held a
     * cushion *behind* the file's growing edge (see the LIVE_REC_* constants) so the bursty arrival
     * of an IPTV source — worst when the recording is read back over SMB from a NAS, where each read
     * is a network round-trip — rides over the gaps instead of stalling on every one.
     */
    private val liveRecording: Boolean = false,
    /**
     * When set, everything this player does is observed and written down for the playback
     * diagnostics (stalls, provider drops, arrival rate). Purely a listener: it changes nothing
     * about how streams are played. Only the main live player sets it.
     */
    private val diagnostics: app.vybra.tv.diagnostics.StreamHealthRecorder? = null,
    /**
     * How much video to keep buffered. Read once per playback session, so changing the
     * setting never tears down a player that is running; it applies the next time a
     * playback session opens.
     */
    bufferPreset: BufferPreset = AppSettings.get(context).bufferPreset.value,
) {

    /** Channel-surf debounce for this controller — longer for the preview so browsing is calm. */
    private val switchDebounceMillis = if (preview) PREVIEW_SWITCH_DEBOUNCE_MILLIS else SWITCH_DEBOUNCE_MILLIS

    sealed interface State {
        data object Idle : State
        data class Buffering(val title: String) : State
        data class Playing(val title: String) : State
        data object Ended : State
        /** Playback stopped and retries are exhausted. [message] is written for humans. */
        data class Error(val title: String, val message: String, val canRetry: Boolean) : State
    }

    data class Request(
        val url: String,
        val title: String,
        val userAgent: String,
        /** Live streams are never resumed; VOD is. */
        val startPositionMillis: Long = 0L,
        val isLive: Boolean = true,
        /** Which catalogue channel this is, for the playback diagnostics. 0 when it is not one. */
        val channelId: Long = 0,
        val sourceId: Long = 0,
        val groupKey: String = "",
        val externalSubtitleUri: Uri? = null,
        val externalSubtitleMimeType: String? = null,
        val externalSubtitleLabel: String? = null,
        /**
         * VYBRA: señales suplentes (`vybra-backup` de la lista), en orden. Si la
         * principal falla al abrir o se corta, se prueban solas en orden; el
         * próximo zapping a este canal vuelve a arrancar por la principal.
         */
        val backupUrls: List<String> = emptyList(),
    )

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The current stream's tracks (audio/text/video), for the in-player pickers. */
    private val _tracks = MutableStateFlow(Tracks.EMPTY)
    val tracks: StateFlow<Tracks> = _tracks.asStateFlow()

    private var switchJob: Job? = null
    private var timeoutJob: Job? = null
    private var current: Request? = null

    /** VYBRA: orden de prueba principal → suplentes del canal actual. */
    private var failover: VybraFailover? = null

    /**
     * True while the current channel has backup signals left to try. Read by the
     * load-error policy (on the player's loading thread), which must give up on a
     * dead primary quickly instead of retrying it for a minute when a backup is
     * waiting.
     */
    @Volatile
    private var failoverArmed = false

    /** Incremented on every tune, so a stale startup timeout cannot kill a newer channel. */
    private var tuneGeneration = 0
    private var consecutiveFailures = 0
    private var currentLiveTargetMillis = AdaptiveLivePolicy.DEFAULT_TARGET_MILLIS
    private var currentReachedReady = false
    private var stallJob: Job? = null
    private var trackCheckJob: Job? = null
    private var stallRecoveries = 0
    private val rebufferTimestamps = mutableListOf<Long>()

    private val liveTargetPreferences = context.getSharedPreferences(
        LIVE_TARGET_PREFERENCES,
        Context.MODE_PRIVATE,
    )

    /**
     * Media3 already moves its target after a rebuffer. Five seconds reacts quickly enough for
     * IPTV segment-publication gaps; the stock 500 ms step can require many visible stalls.
     */
    private val livePlaybackSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
        .setTargetLiveOffsetIncrementOnRebufferMs(AdaptiveLivePolicy.REBUFFER_STEP_MILLIS)
        .build()

    /**
     * Held so the User-Agent can be swapped per source before each tune.
     *
     * Providers commonly 403 any client whose UA they do not recognise, and the workaround —
     * "try a different User-Agent" — is useless unless the setting actually reaches the
     * player's HTTP layer. Setting it on the factory applies it to data sources created for
     * subsequent loads, which is exactly the granularity we need.
     */
    private val httpFactory = OkHttpDataSource.Factory(httpClient).apply {
        setDefaultRequestProperties(mapOf("User-Agent" to DEFAULT_USER_AGENT))
        if (diagnostics != null) setTransferListener(diagnostics)
    }

    private val dataSourceFactory: androidx.media3.datasource.DataSource.Factory =
        DefaultDataSource.Factory(context, httpFactory).let { default ->
            val custom = buildMap<String, androidx.media3.datasource.DataSource.Factory> {
                if (smbDataSourceFactory != null) put("smb", smbDataSourceFactory)
                if (growingDataSourceFactory != null) put("optvrec", growingDataSourceFactory)
            }
            if (custom.isEmpty()) default else RoutingDataSourceFactory(default, custom)
        }

    /**
     * DRM for protected channels (#13). A licence server goes through Media3's own provider, over
     * the same HTTP stack as the stream; ClearKey keys written into the playlist are answered
     * locally, with no server at all. The keys ride on the item as its tag (see [play]).
     */
    private val drmProvider = object : DrmSessionManagerProvider {
        private val remote = DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(httpFactory) }

        override fun get(mediaItem: MediaItem): DrmSessionManager {
            val localKeys = mediaItem.localConfiguration?.tag as? ClearKeySet
                ?: return remote.get(mediaItem)
            return DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(LocalMediaDrmCallback(localKeys.json.toByteArray(Charsets.UTF_8)))
        }
    }

    /** ClearKey keys from the playlist, carried on a media item to [drmProvider]. */
    private class ClearKeySet(val json: String)

    /**
     * Retry policy tuned for IPTV rather than for CDNs.
     *
     * A provider under load returns 403, 429 or 500 for a few seconds and then serves the
     * stream perfectly well. ExoPlayer's default is to give up almost immediately on those,
     * which surfaces to the user as a channel that "doesn't work" but plays fine on the
     * second try. We retry them with backoff instead. 401 and 404 are not retried — those
     * genuinely will not fix themselves.
     */
    private val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val statusCode =
                (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode

            return when (statusCode) {
                401, 404, 410 -> C_TIME_UNSET
                403, 405, 429, 500, 502, 503, 504 -> backoffFor(info.errorCount)
                null -> backoffFor(info.errorCount) // network blips
                else -> super.getRetryDelayMsFor(info)
            }
        }

        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
            if (failoverArmed) FAILOVER_LOAD_RETRIES else MAX_LOAD_RETRIES

        private fun backoffFor(errorCount: Int): Long {
            // VYBRA: con una suplente esperando, insistir 12 veces con backoff de
            // hasta 8 s en una principal muerta es un minuto de pantalla negra.
            // Dos reintentos cortos y el error sube al failover.
            if (failoverArmed) {
                return if (errorCount > FAILOVER_LOAD_RETRIES) C_TIME_UNSET
                else minOf(INITIAL_BACKOFF_MILLIS * (1L shl (errorCount - 1)), FAILOVER_MAX_BACKOFF_MILLIS)
            }
            return if (errorCount > MAX_LOAD_RETRIES) C_TIME_UNSET
            else minOf(INITIAL_BACKOFF_MILLIS * (1L shl (errorCount - 1)), MAX_BACKOFF_MILLIS)
        }
    }

    /**
     * Held so captions can be turned on and off at runtime. Prefer the device language when
     * captions are on; [setSubtitlesEnabled] flips the text renderer off entirely.
     */
    private val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setPreferredTextLanguage(java.util.Locale.getDefault().language)
            .setSelectUndeterminedTextLanguage(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
            .build()
    }

    /**
     * Which decoder the player reaches for. Read once per playback session, so changing it
     * never tears down a player that is running.
     */
    private val decoderPreference: DecoderPreference = AppSettings.get(context).decoderPreference.value

    /**
     * The buffer this player uses.
     *
     * The guide preview, the DVR window and a recording still being written keep their own
     * tuning: each of those is measured for what it does, and a user-chosen buffer would
     * make the preview hoard memory or the DVR lose the headroom it rides on.
     */
    private val playbackBuffer =
        if (preview || dvr || liveRecording) BufferPreset.DEFAULT else bufferPreset

    /**
     * The renderers factory, and with it the decoder choice.
     *
     * Only built when the user asked for the software decoder: the default factory is
     * ExoPlayer's, and a custom one has to be told to keep the decoder fallback on so a
     * codec that refuses to start is not the end of the road.
     */
    private val renderersFactory: DefaultRenderersFactory? =
        if (decoderPreference == DecoderPreference.SOFTWARE_FIRST) {
            DefaultRenderersFactory(context)
                .setMediaCodecSelector(SoftwareFirstCodecSelector())
                .setEnableDecoderFallback(true)
        } else {
            null
        }

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setBandwidthMeter(
            DefaultBandwidthMeter.Builder(context)
                .setInitialBitrateEstimate(4_000_000L)
                .build(),
        )
        .setSeekBackIncrementMs(SEEK_INCREMENT_MILLIS)
        .setSeekForwardIncrementMs(SEEK_INCREMENT_MILLIS)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(dataSourceFactory)
                .setDrmSessionManagerProvider(drmProvider)
                .setLoadErrorHandlingPolicy(loadErrorPolicy),
        )
        .setTrackSelector(trackSelector)
        .setLivePlaybackSpeedControl(livePlaybackSpeedControl)
        .apply { renderersFactory?.let { setRenderersFactory(it) } }
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    if (preview) PREVIEW_MIN_BUFFER_MILLIS else playbackBuffer.minBufferMillis,
                    when {
                        preview -> PREVIEW_MAX_BUFFER_MILLIS
                        dvr -> DVR_MAX_BUFFER_MILLIS
                        liveRecording -> LIVE_REC_MAX_BUFFER_MILLIS
                        else -> playbackBuffer.maxBufferMillis
                    },
                    when {
                        preview -> PREVIEW_BUFFER_FOR_PLAYBACK_MILLIS
                        liveRecording -> LIVE_REC_BUFFER_FOR_PLAYBACK_MILLIS
                        else -> playbackBuffer.playbackBufferMillis
                    },
                    when {
                        preview -> PREVIEW_BUFFER_AFTER_REBUFFER_MILLIS
                        liveRecording -> LIVE_REC_BUFFER_AFTER_REBUFFER_MILLIS
                        else -> playbackBuffer.rebufferMillis
                    },
                )
                // VYBRA: que mande el tiempo y no el tamaño en bytes. Sin esto, un
                // canal de bitrate alto llena el tope de bytes del allocator mucho
                // antes de juntar los 45-120 s de colchón anti-pausas.
                .setPrioritizeTimeOverSizeThresholds(true)
                // Retain the last few minutes so pause/rewind of live TV has something to seek into.
                .apply { if (dvr) setBackBuffer(DVR_BACK_BUFFER_MILLIS, true) }
                .build(),
        )
        .build()
        .apply {
            addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    _tracks.value = tracks
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val title = current?.title.orEmpty()
                    if (
                        playbackState == Player.STATE_BUFFERING &&
                        currentReachedReady &&
                        !preview &&
                        !dvr &&
                        current?.let(::usesAdaptiveHlsPolicy) == true
                    ) {
                        // VYBRA v42: señal inestable (3 recargas en 1 min) -> suplente sola.
                        if (failover?.hasNext == true &&
                            StallPolicy.recordRebuffer(rebufferTimestamps, System.currentTimeMillis())
                        ) {
                            rebufferTimestamps.clear()
                            advanceFailover()
                            return
                        }
                        val learnedTarget = AdaptiveLivePolicy.targetAfterRebuffer(currentLiveTargetMillis)
                        if (learnedTarget != currentLiveTargetMillis) {
                            currentLiveTargetMillis = learnedTarget
                            current?.channelId?.takeIf { it != 0L }?.let { channelId ->
                                liveTargetPreferences.edit()
                                    .putLong(liveTargetKey(channelId), learnedTarget)
                                    .apply()
                            }
                        }
                    }
                    _state.value = when (playbackState) {
                        Player.STATE_BUFFERING -> State.Buffering(title)
                        Player.STATE_READY -> {
                            consecutiveFailures = 0
                            currentReachedReady = true
                            // VYBRA v43: si esta señal abrió sin audio usable
                            // (o sin video) y queda suplente, saltar sola.
                            scheduleSignalQualityCheck(tuneGeneration)
                            State.Playing(title)
                        }
                        Player.STATE_IDLE -> _state.value
                        Player.STATE_ENDED -> {
                            // VYBRA: un vivo que "termina" se cortó. Si hay
                            // suplente, se prueba sola en vez de declarar el fin.
                            if (current?.isLive == true && advanceFailover()) {
                                State.Buffering(title)
                            } else {
                                State.Ended
                            }
                        }
                        else -> _state.value
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    // VYBRA: primero la suplente, sin mostrar error ni esperar al
                    // cliente. Recién cuando se acaban las señales aparece el
                    // error y entra la recuperación silenciosa de siempre.
                    if (advanceFailover()) return
                    consecutiveFailures++
                    val request = current
                    _state.value = State.Error(
                        title = request?.title.orEmpty(),
                        message = PlaybackErrors.describe(error),
                        canRetry = consecutiveFailures < MAX_AUTO_RESTARTS,
                    )
                    // One silent restart covers the common case of a provider dropping the
                    // connection when another device on the account starts streaming.
                    // It replays the candidate that was on (a backup stays a backup);
                    // only a fresh zap or a manual retry goes back to the primary.
                    if (consecutiveFailures < MAX_AUTO_RESTARTS && request != null) {
                        val generation = tuneGeneration
                        scope.launch {
                            delay(AUTO_RESTART_DELAY_MILLIS)
                            if (current == request && tuneGeneration == generation) {
                                tuneCandidate(restart = true)
                            }
                        }
                    }
                }
            })
        }

    init {
        diagnostics?.attach(player)
    }

    /**
     * Switches playback.
     *
     * @param debounce when true (the default for channel surfing) the switch waits briefly so
     * that rapid presses collapse into a single tune. Pass false for a deliberate selection.
     */
    fun play(
        request: Request,
        debounce: Boolean = true,
        debounceMillis: Long? = null,
    ) = play(request, debounce, debounceMillis, restart = false)

    /** @param restart true only for the silent recovery after an error: same viewing, new connection. */
    private fun play(request: Request, debounce: Boolean, debounceMillis: Long?, restart: Boolean) {
        // Cancelling here is what makes fast channel-changing safe: the previous switch never
        // reaches the player, so we never stack prepares.
        switchJob?.cancel()
        timeoutJob?.cancel()
        stallJob?.cancel()
        // Audio "Off" is a per-stream choice: a channel that came up silent with no hint why
        // would look broken, so tuning to a different stream brings audio back.
        if (current?.url != request.url && isAudioDisabled) enableAudio()
        current = request
        // VYBRA: cada sintonía arranca por la principal; las suplentes quedan
        // en orden por si esta señal falla.
        failover = VybraFailover(request.url, request.backupUrls)
        rebufferTimestamps.clear()
        stallRecoveries = 0
        failoverArmed = request.backupUrls.isNotEmpty()
        app.vybra.tv.diagnostics.PlaybackBusy.set(this, true)

        switchJob = scope.launch {
            if (debounce) delay(debounceMillis ?: switchDebounceMillis)
            consecutiveFailures = 0
            tuneCandidate(restart)
        }
    }

    /**
     * VYBRA: pasa a la siguiente señal suplente y la sintoniza ya. Devuelve
     * false cuando no quedan suplentes (ahí manda el error de siempre).
     */
    private fun advanceFailover(): Boolean {
        val tracker = failover ?: return false
        if (current == null) return false
        tracker.advance() ?: return false
        consecutiveFailures = 0
        rebufferTimestamps.clear()
        tuneCandidate(restart = false)
        return true
    }

    /**
     * VYBRA v43: cadena completa también por calidad de señal. Unos segundos
     * después de READY (para que las pistas terminen de aparecer), si la
     * señal actual no tiene audio usable o no tiene video y todavía queda
     * una suplente, se avanza a la siguiente: principal → suplente 1 → 2 → …
     * hasta encontrar una con imagen y sonido o agotar la cadena.
     */
    private fun scheduleSignalQualityCheck(generation: Int) {
        if (preview || dvr || liveRecording) return
        if (current?.isLive != true || failover?.hasNext != true) return
        trackCheckJob?.cancel()
        trackCheckJob = scope.launch {
            delay(TRACK_CHECK_DELAY_MILLIS)
            if (tuneGeneration != generation || !currentReachedReady) return@launch
            if (player.playbackState != Player.STATE_READY) return@launch
            val groups = _tracks.value.groups
            val hasUsableVideo = groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSupported }
            val hasUsableAudio = groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
            if (SignalQualityPolicy.shouldAdvance(
                    isLive = current?.isLive == true,
                    hasNextBackup = failover?.hasNext == true,
                    hasUsableVideo = hasUsableVideo,
                    hasUsableAudio = hasUsableAudio,
                    audioDisabledByUser = isAudioDisabled,
                )
            ) {
                advanceFailover()
            }
        }
    }

    /** Sintoniza la candidata actual (principal o suplente) en el mismo reproductor. */
    private fun tuneCandidate(restart: Boolean) {
        val request = current ?: return
        val candidateUrl = failover?.currentUrl ?: request.url
        val generation = ++tuneGeneration
        timeoutJob?.cancel()
        diagnostics?.onPlayRequested(request.copy(url = candidateUrl), restart)
        currentReachedReady = false
        // A playlist can give a channel its own headers and licence, after a `|` on the URL.
        val spec = StreamSpec.parse(candidateUrl)
        httpFactory.setDefaultRequestProperties(spec.requestHeaders(request.userAgent))
        _state.value = State.Buffering(request.title)

        val adaptiveHls = usesAdaptiveHlsPolicy(request.copy(url = candidateUrl))
        val savedLiveTarget = request.channelId.takeIf { adaptiveHls && it != 0L }?.let { channelId ->
            val key = liveTargetKey(channelId)
            if (liveTargetPreferences.contains(key)) liveTargetPreferences.getLong(key, 0L) else null
        }
        currentLiveTargetMillis = AdaptiveLivePolicy.targetFor(savedLiveTarget)

        val mediaItem = MediaItem.Builder()
            .setUri(spec.url)
            .apply {
                drmConfigurationFor(spec)?.let(::setDrmConfiguration)
                if (spec.isClearKey && !spec.licenseIsUrl) spec.clearKeyJson()?.let { setTag(ClearKeySet(it)) }
                if (adaptiveHls) {
                    setLiveConfiguration(
                        MediaItem.LiveConfiguration.Builder()
                            .setTargetOffsetMs(currentLiveTargetMillis)
                            .build(),
                    )
                }
                val subtitleUri = request.externalSubtitleUri
                val subtitleMimeType = request.externalSubtitleMimeType
                if (subtitleUri != null && subtitleMimeType != null) {
                    val subtitle = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                        .setMimeType(subtitleMimeType)
                        .setLanguage("und")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .apply { request.externalSubtitleLabel?.let(::setLabel) }
                        .build()
                    setSubtitleConfigurations(listOf(subtitle))
                }
            }
            .build()

        with(player) {
            // stop() rather than release(): keeps the codec and the surface alive.
            stop()
            clearMediaItems()
            setMediaItem(mediaItem)
            if (!request.isLive && request.startPositionMillis > 0) {
                seekTo(request.startPositionMillis)
            }
            playWhenReady = true
            prepare()
        }

        startStallWatchdog(generation)

        // A stream that never starts — a licence that never answers, a server that holds the
        // connection open — would otherwise leave the spinner up for good. Give up cleanly so
        // Back and the channel list keep working. (#13)
        // VYBRA: si queda una suplente por probar, el plazo es corto: a los 12 s
        // sin imagen se pasa a la siguiente señal en vez de esperar 45 s.
        val hasBackupLeft = failover?.hasNext == true
        val timeoutMillis =
            if (hasBackupLeft) FAILOVER_STARTUP_TIMEOUT_MILLIS else STARTUP_TIMEOUT_MILLIS
        timeoutJob = scope.launch {
            delay(timeoutMillis)
            if (tuneGeneration == generation && !currentReachedReady &&
                _state.value is State.Buffering
            ) {
                if (!advanceFailover()) {
                    player.stop()
                    _state.value = State.Error(
                        title = request.title,
                        message = "This channel didn't start. It may be offline, or protected in a way " +
                            "this device can't play.",
                        canRetry = true,
                    )
                }
            }
        }
    }

    /**
     * VYBRA: precalienta DNS + conexión TCP de los canales vecinos (anterior y
     * siguiente) para que el zapping no pague la resolución ni el handshake.
     * Solo abre y cierra un socket: no pide el stream, así que no consume una
     * conexión del proveedor ni toca su límite de pantallas. La precarga real
     * del video vecino necesitaría un segundo reproductor y una segunda
     * conexión al proveedor — en una TV barata y con límite de conexiones eso
     * rompe más de lo que ayuda.
     */
    fun preconnect(urls: List<String>) {
        val currentHost = failover?.currentUrl?.let { hostOf(it) }
        val hosts = urls.mapNotNull { url ->
            val spec = StreamSpec.parse(url)
            val host = hostOf(spec.url) ?: return@mapNotNull null
            val port = portOf(spec.url)
            if (host == currentHost) null else host to port
        }.distinct()
        if (hosts.isEmpty()) return
        val now = System.currentTimeMillis()
        val fresh = hosts.filter { (host, _) ->
            val last = preconnectedHosts[host] ?: 0L
            if (now - last < PRECONNECT_COOLDOWN_MILLIS) false
            else {
                preconnectedHosts[host] = now
                true
            }
        }
        if (fresh.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            fresh.forEach { (host, port) ->
                runCatching {
                    // DNS lookup through the same resolver OkHttp will use, then a
                    // bare TCP connect. Both results are cached by the system, so
                    // the real tune skips straight to TLS/HTTP.
                    httpClient.dns.lookup(host)
                    java.net.Socket().use { socket ->
                        socket.connect(java.net.InetSocketAddress(host, port), 1_500)
                    }
                }
            }
        }
    }

    private val preconnectedHosts = HashMap<String, Long>()

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url).host }.getOrNull()

    private fun portOf(url: String): Int {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return 80
        if (uri.port > 0) return uri.port
        return if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    }

    /**
     * VYBRA v42 anti-tilde: un vivo que queda BUFFERING o con la posición
     * congelada 8 s (sin error que dispare el failover) pasa solo a la
     * suplente; sin suplente se re-sintoniza la misma señal en silencio.
     */
    private fun startStallWatchdog(generation: Int) {
        stallJob?.cancel()
        if (preview || dvr || liveRecording) return
        stallJob = scope.launch {
            var lastPosition = -1L
            var lastAdvanceAt = System.currentTimeMillis()
            var bufferingSince = 0L
            while (tuneGeneration == generation) {
                delay(1_000)
                val req = current ?: break
                if (!req.isLive || !currentReachedReady || !player.playWhenReady) {
                    lastAdvanceAt = System.currentTimeMillis()
                    bufferingSince = 0L
                    continue
                }
                val now = System.currentTimeMillis()
                val pos = player.currentPosition
                if (pos != lastPosition) { lastPosition = pos; lastAdvanceAt = now }
                if (player.playbackState == Player.STATE_BUFFERING) {
                    if (bufferingSince == 0L) bufferingSince = now
                } else bufferingSince = 0L
                val bufferingMs = if (bufferingSince == 0L) 0L else now - bufferingSince
                if (StallPolicy.isStalled(bufferingMs, now - lastAdvanceAt)) {
                    if (advanceFailover()) break
                    if (stallRecoveries >= StallPolicy.MAX_STALL_RECOVERIES) break
                    stallRecoveries++
                    tuneCandidate(restart = true)
                    break
                }
            }
        }
    }

    fun retry() {
        current?.let { play(it, debounce = false) }
    }

    /** Whether [request] is already the media item prepared by this player. */
    fun canReuse(request: Request): Boolean {
        val preparedUri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        // VYBRA: si estamos en una suplente, esa es la señal preparada.
        val expectedUrl = failover?.currentUrl ?: request.url
        return current?.url == request.url &&
            preparedUri == StreamSpec.parse(expectedUrl).url &&
            (_state.value is State.Buffering || _state.value is State.Playing)
    }

    /** Adds an external subtitle and resumes the current VOD item from its current position. */
    fun setExternalSubtitle(uri: Uri, mimeType: String, label: String?) {
        val request = current ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        play(
            request.copy(
                startPositionMillis = player.currentPosition.coerceAtLeast(0L),
                externalSubtitleUri = uri,
                externalSubtitleMimeType = mimeType,
                externalSubtitleLabel = label,
            ),
            debounce = false,
        )
    }

    /**
     * The quick captions toggle. On is *not* merely "allow the text renderer" — that leaves it
     * to the selector to guess a language, which for a lot of IPTV streams guesses nothing and
     * the user sees no captions even though they turned them on. So On explicitly selects the
     * first available subtitle track; Off disables text entirely.
     */
    fun setSubtitlesEnabled(enabled: Boolean) {
        if (!enabled) {
            disableText()
            return
        }
        val firstText = _tracks.value.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        if (firstText != null) {
            selectTrack(firstText, firstSupportedIndex(firstText))
        } else {
            // Nothing to select yet — allow the renderer so a track that arrives later can be
            // picked up, and re-assert once tracks change.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
        }
    }

    /** Force a specific audio or text track on (used by the in-player pickers). */
    fun selectTrack(group: Tracks.Group, trackIndex: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .setTrackTypeDisabled(group.type, false)
            .build()
    }

    /** Turn subtitles off entirely. */
    fun disableText() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    /**
     * Turn audio off entirely (the "Off" entry in the audio picker). Unlike a mute this drops the
     * audio renderer, so nothing is decoded; it is undone by picking a track or by [enableAudio].
     */
    fun disableAudio() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
    }

    /** Let the selector pick an audio track again. */
    fun enableAudio() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
    }

    val isAudioDisabled: Boolean
        get() = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)

    fun seekBackward() {
        if (player.isCurrentMediaItemSeekable) player.seekBack()
    }

    fun seekForward() {
        if (player.isCurrentMediaItemSeekable) player.seekForward()
    }

    val isSeekable: Boolean get() = player.isCurrentMediaItemSeekable

    /**
     * How far back live TV can be rewound: the retained back buffer, zero when the shallow
     * DVR is off.
     *
     * This is the *client-side* window — ExoPlayer holds the last couple of minutes of
     * live TV in memory so a paused picture can be scrubbed. It is not the provider's
     * archive: that is a different thing entirely, reached through the catch-up URL.
     */
    val backBufferMillis: Long get() = if (dvr) DVR_BACK_BUFFER_MILLIS.toLong() else 0L

    /**
     * Back to the live edge.
     *
     * The edge is where the stream is being produced, not where playback is: a live player
     * deliberately rides a few seconds behind it so it can absorb a hiccup. ExoPlayer's
     * default position is exactly that point, and for a live window it is the live edge
     * minus the target offset — which is where the picture belongs.
     */
    fun seekToLive() {
        player.seekToDefaultPosition()
    }

    private fun firstSupportedIndex(group: Tracks.Group): Int {
        for (i in 0 until group.length) if (group.isTrackSupported(i)) return i
        return 0
    }

    fun stop() {
        switchJob?.cancel()
        timeoutJob?.cancel()
        stallJob?.cancel()
        trackCheckJob?.cancel()
        tuneGeneration++
        current = null
        failover = null
        failoverArmed = false
        app.vybra.tv.diagnostics.PlaybackBusy.set(this, false)
        diagnostics?.onStopped()
        player.stop()
        player.clearMediaItems()
        _state.value = State.Idle
    }

    fun release() {
        switchJob?.cancel()
        timeoutJob?.cancel()
        stallJob?.cancel()
        trackCheckJob?.cancel()
        tuneGeneration++
        failover = null
        failoverArmed = false
        app.vybra.tv.diagnostics.PlaybackBusy.set(this, false)
        diagnostics?.onStopped()
        player.release()
        // Drop the shared NAS playback connection when the player goes away.
        runCatching { app.vybra.tv.recording.SmbClient.releaseReadCache() }
    }

    private companion object {
        const val DEFAULT_USER_AGENT = "VybraTV/1.0 (Android)"

        /** ExoPlayer's "do not retry" sentinel. */
        const val C_TIME_UNSET = androidx.media3.common.C.TIME_UNSET

        const val SWITCH_DEBOUNCE_MILLIS = 80L // Vybra: zapping fluido, debounce mínimo
        const val SEEK_INCREMENT_MILLIS = 15_000L
        const val INITIAL_BACKOFF_MILLIS = 500L
        const val MAX_BACKOFF_MILLIS = 8_000L
        const val MAX_LOAD_RETRIES = 12 // Vybra: más reintentos ante caídas de la fuente
        const val MAX_AUTO_RESTARTS = 8 // Vybra: recuperación automática más persistente
        const val STARTUP_TIMEOUT_MILLIS = 45_000L // Vybra: fuentes lentas tienen más margen

        // VYBRA failover: con suplentes, la principal muerta se abandona rápido.
        const val FAILOVER_LOAD_RETRIES = 2
        const val FAILOVER_MAX_BACKOFF_MILLIS = 2_000L
        const val FAILOVER_STARTUP_TIMEOUT_MILLIS = 8_000L
        const val TRACK_CHECK_DELAY_MILLIS = 4_000L // VYBRA v43: gracia para que aparezcan las pistas
        const val PRECONNECT_COOLDOWN_MILLIS = 60_000L
        const val AUTO_RESTART_DELAY_MILLIS = 1_500L
        const val LIVE_TARGET_PREFERENCES = "adaptive_live_targets_v1"

        /**
         * Larger than ExoPlayer's defaults. IPTV sources are much twitchier than a CDN, and a
         * deeper buffer is the difference between a momentary hiccup and a visible stall.
         */
        const val MIN_BUFFER_MILLIS = 15_000
        const val MAX_BUFFER_MILLIS = 60_000
        const val BUFFER_FOR_PLAYBACK_MILLIS = 2_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MILLIS = 5_000

        // DVR mode (pause & rewind live TV): keep a couple of minutes behind the live edge to seek
        // into, and let the forward buffer grow to match so a pause of up to a couple of minutes
        // resumes cleanly. Deliberately bounded — this is memory the box has to find.
        const val DVR_BACK_BUFFER_MILLIS = 120_000
        const val DVR_MAX_BUFFER_MILLIS = 120_000

        // Watch-while-recording: hold playback a cushion *behind* the file's growing edge rather than
        // right on it. IPTV sources arrive in bursts, so a shallow buffer drains to nothing between
        // bursts and the picture stalls every second or two — worst over SMB to a NAS, where every
        // read is a network round-trip. Waiting for ~8s of reservoir before playback (and rebuilding
        // it after any stall) rides straight over those gaps; because playback and the recorder both
        // advance at 1x, that cushion holds without ever catching the edge again.
        const val LIVE_REC_MAX_BUFFER_MILLIS = 60_000
        const val LIVE_REC_BUFFER_FOR_PLAYBACK_MILLIS = 8_000
        const val LIVE_REC_BUFFER_AFTER_REBUFFER_MILLIS = 8_000

        // Guide-preview tuning: start fast and don't hoard buffer (the preview is muted and
        // low-stakes), and debounce channel-surfing harder so scrolling the list doesn't tune to
        // every channel in passing. Kept within DefaultLoadControl's constraints: min >= both
        // playback thresholds, max >= min.
        const val PREVIEW_MIN_BUFFER_MILLIS = 5_000
        const val PREVIEW_MAX_BUFFER_MILLIS = 15_000
        const val PREVIEW_BUFFER_FOR_PLAYBACK_MILLIS = 1_000
        const val PREVIEW_BUFFER_AFTER_REBUFFER_MILLIS = 1_500
        const val PREVIEW_SWITCH_DEBOUNCE_MILLIS = 700L

    }

    private fun liveTargetKey(channelId: Long): String = "channel_$channelId"

    private fun usesAdaptiveHlsPolicy(request: Request): Boolean =
        AdaptiveLivePolicy.appliesTo(request.isLive, StreamSpec.parse(request.url).url)

    /**
     * What Media3 needs to know about a protected stream. ClearKey keys in the playlist still
     * need a configuration, so the media source asks [drmProvider] for a session at all.
     */
    private fun drmConfigurationFor(spec: StreamSpec): MediaItem.DrmConfiguration? {
        val uuid = when {
            spec.isClearKey -> C.CLEARKEY_UUID
            spec.isWidevine -> C.WIDEVINE_UUID
            else -> return null
        }
        return MediaItem.DrmConfiguration.Builder(uuid)
            .apply {
                if (spec.licenseIsUrl) {
                    setLicenseUri(spec.licenseKey)
                    setLicenseRequestHeaders(spec.headers)
                }
            }
            .build()
    }
}
