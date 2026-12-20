package app.vybra.tv.player

/**
 * VYBRA: orden de prueba de las señales de un canal — la principal primero y
 * después las suplentes que la lista declara con `vybra-backup="url1|url2"`.
 *
 * Es lógica pura, sin Android ni ExoPlayer, para poder probarla en tests
 * unitarios: el [PlayerController] la consulta cuando una señal falla al
 * abrir o se corta, y sintoniza la siguiente candidata sin que el cliente
 * toque nada. Cada zapping crea un tracker nuevo, así que al volver al canal
 * siempre se arranca por la principal.
 */
internal class VybraFailover(primaryUrl: String, backupUrls: List<String>) {

    /** Principal + suplentes, sin blancos ni repetidas, en orden de prueba. */
    val candidates: List<String> =
        (listOf(primaryUrl) + backupUrls)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /** Índice de la candidata que se está probando ahora. */
    var index: Int = 0
        private set

    val currentUrl: String get() = candidates[index]

    /** True si todavía queda una suplente sin probar. */
    val hasNext: Boolean get() = index < candidates.lastIndex

    /** True si ya no estamos en la señal principal. */
    val isOnBackup: Boolean get() = index > 0

    /**
     * Avanza a la siguiente suplente y la devuelve, o null si ya se probaron
     * todas (en ese caso el canal se declara caído).
     */
    fun advance(): String? =
        if (hasNext) {
            index++
            candidates[index]
        } else {
            null
        }

    /** Vuelve a la principal (reintento manual del cliente). */
    fun reset() {
        index = 0
    }

    companion object {
        /**
         * Parsea el valor crudo de `vybra-backup`: URLs separadas por `|`.
         * También acepta los atributos numerados `vybra-backup-1`, `-2`, …
         * que el parser junta antes de llamar acá. Las suplentes son URLs
         * peladas: no llevan headers estilo Kodi (`url|Name=value`), porque
         * el `|` es el separador de la lista de suplentes.
         */
        fun parseBackups(raw: String?, primaryUrl: String): List<String> =
            raw?.split('|')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && it != primaryUrl.trim() }
                ?.distinct()
                ?: emptyList()
    }
}

/**
 * VYBRA v43: una señal que abre pero sin audio usable (o sin video) también
 * es una señal mala: el cliente ve el canal mudo o la pantalla negra y el
 * failover por error nunca se dispara porque no hay error. Si queda una
 * suplente sin probar, se salta a la siguiente de la cadena; si era la
 * última, se deja como está (video mudo es mejor que pantalla de error).
 * Si el cliente apagó el audio a propósito, no se toca nada.
 */
internal object SignalQualityPolicy {
    fun shouldAdvance(
        isLive: Boolean,
        hasNextBackup: Boolean,
        hasUsableVideo: Boolean,
        hasUsableAudio: Boolean,
        audioDisabledByUser: Boolean,
    ): Boolean {
        if (!isLive || !hasNextBackup) return false
        if (!hasUsableVideo) return true
        return !hasUsableAudio && !audioDisabledByUser
    }
}
