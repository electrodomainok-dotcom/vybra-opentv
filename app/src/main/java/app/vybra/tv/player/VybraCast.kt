package app.vybra.tv.player

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Vybra v42 fluida: sin Cast. Stub sin dependencias Cast/mediarouter. */
class VybraCast(@Suppress("UNUSED_PARAMETER") context: Context) {
    val casting: StateFlow<Boolean> = MutableStateFlow(false)
    val deviceName: StateFlow<String?> = MutableStateFlow(null)
    val error: StateFlow<String?> = MutableStateFlow(null)
    val available: Boolean get() = false
    var onSessionStarted: (() -> Unit)? = null
    var onSessionEnded: (() -> Unit)? = null
    fun load(title: String, url: String, logoUrl: String?): Boolean = false
    fun togglePause() = Unit
    fun setVolume(delta: Double) = Unit
    fun clearError() = Unit
}
