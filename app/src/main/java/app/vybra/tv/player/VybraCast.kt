package app.vybra.tv.player

import android.content.Context
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Receptor por defecto de Google (sin registro): reproduce HLS/MP4 en Chromecast/Android TV. */
class VybraCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId("CC1AD845")
            .build()

    override fun getAdditionalSessionProviders(context: Context) = null
}

/**
 * Transmitir a la TV desde el celular. El receptor baja el stream directo de
 * internet (no pasa por el celular): los canales HTTP sin cifrar y los que
 * exigen headers especiales pueden no andar en la tele, y eso se avisa.
 */
class VybraCast(context: Context) {
    private val castContext: CastContext? = try {
        CastContext.getSharedInstance(context.applicationContext)
    } catch (_: Exception) {
        null
    }

    private val _casting = MutableStateFlow(false)
    val casting: StateFlow<Boolean> = _casting
    private val _deviceName = MutableStateFlow<String?>(null)
    val deviceName: StateFlow<String?> = _deviceName
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    var onSessionStarted: (() -> Unit)? = null
    var onSessionEnded: (() -> Unit)? = null

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            _casting.value = true
            _deviceName.value = session.castDevice?.friendlyName
            onSessionStarted?.invoke()
        }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            _casting.value = true
            _deviceName.value = session.castDevice?.friendlyName
        }
        override fun onSessionEnded(session: CastSession, error: Int) {
            _casting.value = false
            _deviceName.value = null
            onSessionEnded?.invoke()
        }
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            _error.value = "No se pudo conectar con la TV. Revisá que esté en la misma Wi-Fi."
        }
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) {}
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    init {
        castContext?.sessionManager?.addSessionManagerListener(listener, CastSession::class.java)
        val current = castContext?.sessionManager?.currentCastSession
        if (current?.isConnected == true) {
            _casting.value = true
            _deviceName.value = current.castDevice?.friendlyName
        }
    }

    val available: Boolean get() = castContext != null

    private fun remote(): RemoteMediaClient? =
        castContext?.sessionManager?.currentCastSession?.remoteMediaClient

    /** Manda el canal a la TV. Devuelve false si el formato no es transmisible. */
    fun load(title: String, url: String, logoUrl: String?): Boolean {
        val client = remote() ?: return false
        val lower = url.lowercase()
        val contentType = when {
            ".m3u8" in lower -> "application/x-mpegURL"
            ".mpd" in lower -> "application/dash+xml"
            ".mp4" in lower -> "video/mp4"
            else -> {
                _error.value = "Este canal no se puede transmitir a la TV por su formato. Sigue en el celular."
                return false
            }
        }
        if (lower.startsWith("http://")) {
            _error.value = "Este canal viaja sin cifrar (HTTP) y muchas teles lo rechazan. Si no se ve, sigue en el celular."
        }
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, title)
            if (!logoUrl.isNullOrBlank()) addImage(WebImage(Uri.parse(logoUrl)))
        }
        val mediaInfo = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .setContentType(contentType)
            .setMetadata(metadata)
            .build()
        client.load(
            MediaLoadRequestData.Builder()
                .setMediaInfo(mediaInfo)
                .setAutoplay(true)
                .build(),
        )
        return true
    }

    fun togglePause() {
        val client = remote() ?: return
        if (client.isPaused) client.play() else client.pause()
    }

    fun volume(delta: Double) {
        val session = castContext?.sessionManager?.currentCastSession ?: return
        try {
            session.setVolume((session.volume + delta).coerceIn(0.0, 1.0))
        } catch (_: Exception) {
        }
    }

    fun disconnect() {
        castContext?.sessionManager?.endCurrentSession(true)
    }

    fun clearError() { _error.value = null }
}
